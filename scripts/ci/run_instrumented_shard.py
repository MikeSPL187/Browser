#!/usr/bin/env python3
"""Runs one instrumented.yml shard against pre-built APKs using AndroidX Test Orchestrator.

Installs orchestrator, test-services, and pre-built debug/androidTest APKs over adb, discovers
the shard's test list with `-e log true`, calls ensure_device before every instrumentation run
(including the first), streams `am instrument -r` output with inactivity and total-budget timeouts
into JUnit XML compatible with scripts/ci/instrumented_summary.py, resumes incomplete shards after
adb drops or stalls, extracts per-failure logcat snippets, reruns new failures up to --rerun-limit,
and handles Shard 0 extension persistence phases and Shard 1 performance diagnostics APKs.
"""

from __future__ import annotations

import argparse
import os
import queue
import re
import shlex
import subprocess
import sys
import threading
import time
import xml.etree.ElementTree as ElementTree
from dataclasses import dataclass, replace
from pathlib import Path
from typing import Callable, Iterable, Optional

sys.path.insert(0, str(Path(__file__).resolve().parent))
import instrumented_summary  # noqa: E402

ORCHESTRATOR_COMPONENT = "androidx.test.orchestrator/.AndroidTestOrchestrator"
SHELL_MAIN_CLASS = "androidx.test.services.shellexecutor.ShellMain"
TEST_RUNNER_CLASS = "dev.sk2andy.materialbrowser.VolaTestRunner"
DEFAULT_VIDEO_CLASS = (
    "dev.sk2andy.materialbrowser.browser.gecko.GeckoPictureInPictureInstrumentedTest"
)
EXTENSION_PERSISTENCE_PREFIX = (
    "dev.sk2andy.materialbrowser.browser.gecko.GeckoExtensionPersistence"
)
DIAGNOSTICS_CLASSES = ("GeckoDomDiagnostics", "GeckoPerformanceDiagnostics")
SCREEN_WALK_CLASS = "AppScreenWalkInstrumentedTest"

DEFAULT_INACTIVITY_TIMEOUT_S = 300.0
DEFAULT_MAX_SHARD_SECONDS = 1800.0
DEFAULT_TOTAL_BUDGET_SECONDS = 1980.0
DISCOVERY_TIMEOUT_S = 120.0

FLAVOR_APP_IDS = {
    "Full": "io.github.mikespl187.vola.debug",
    "Systemwebview": "io.github.mikespl187.vola.systemwebview.debug",
}

OUTCOME_PRIORITY = {"passed": 0, "skipped": 1, "failed": 2}
INVALID_XML_CHARS = re.compile(r"[\x00-\x08\x0b\x0c\x0e-\x1f]")

STATUS_PREFIX = "INSTRUMENTATION_STATUS: "
STATUS_CODE_PREFIX = "INSTRUMENTATION_STATUS_CODE: "
RESULT_PREFIX = "INSTRUMENTATION_RESULT: "
CODE_PREFIX = "INSTRUMENTATION_CODE: "
FAILED_PREFIX = "INSTRUMENTATION_FAILED: "


@dataclass(frozen=True)
class CaseResult:
    class_name: str
    method: str
    seconds: float
    outcome: str  # "passed", "failed", or "skipped"
    message: str = ""
    details: str = ""


@dataclass(frozen=True)
class RunOutcome:
    cases: list[CaseResult]
    instrumentation_code: Optional[int]
    instrumentation_failed: Optional[str]
    result_fields: dict[str, str]
    runner_error: Optional[str]
    timed_out: bool = False
    timeout_reason: str = ""
    failed_to_start: bool = False


def did_run_complete_cleanly(outcome: RunOutcome) -> bool:
    return (
        not outcome.failed_to_start
        and not outcome.timed_out
        and outcome.instrumentation_code is not None
    )


def sanitize_xml_text(text: str) -> str:
    return INVALID_XML_CHARS.sub("", text)


def app_id_for_flavor(flavor: str) -> str:
    if flavor not in FLAVOR_APP_IDS:
        raise ValueError(f"Unsupported flavor {flavor!r}; expected one of {sorted(FLAVOR_APP_IDS)}")
    return FLAVOR_APP_IDS[flavor]


def parse_filters(filter_str: str) -> list[str]:
    cleaned = filter_str.replace(" ", "")
    if not cleaned:
        return [""]
    entries = [item for item in cleaned.split(",") if item]
    return entries or [""]


def filter_instrumentation_args(entry: str) -> list[tuple[str, str]]:
    if not entry:
        return []
    if re.fullmatch(r"[a-z0-9_.]+", entry):
        return [("package", entry)]
    return [("class", entry)]


def shard_instrumentation_args(
    shard: str,
    shards: int,
    video_shard: bool,
    video_class: str = DEFAULT_VIDEO_CLASS,
) -> list[tuple[str, str]]:
    if shard == "video":
        return [("class", video_class)]
    args = [("numShards", str(shards)), ("shardIndex", str(shard))]
    if video_shard:
        args.append(("notClass", video_class))
    return args


def build_orchestrator_args(
    *,
    flavor: str,
    clear_package_data: bool,
    timeout_msec: int,
    extra_args: Iterable[tuple[str, str]] = (),
) -> list[str]:
    target = f"{app_id_for_flavor(flavor)}.test/{TEST_RUNNER_CLASS}"
    args = [
        "am",
        "instrument",
        "-r",
        "-w",
        "-e",
        "targetInstrumentation",
        target,
        "-e",
        "clearPackageData",
        "true" if clear_package_data else "false",
        "-e",
        "timeout_msec",
        str(timeout_msec),
    ]
    for key, value in extra_args:
        args.extend(["-e", key, value])
    args.append(ORCHESTRATOR_COMPONENT)
    return args


def build_discovery_args(
    *,
    flavor: str,
    extra_args: Iterable[tuple[str, str]] = (),
) -> list[str]:
    target = f"{app_id_for_flavor(flavor)}.test/{TEST_RUNNER_CLASS}"
    args = [
        "am",
        "instrument",
        "-r",
        "-w",
        "-e",
        "log",
        "true",
    ]
    for key, value in extra_args:
        args.extend(["-e", key, value])
    args.append(target)
    return args


def build_shell_command(services_apk_path: str, instrument_args: list[str]) -> str:
    quoted_args = " ".join(shlex.quote(arg) for arg in instrument_args)
    return (
        f"CLASSPATH={shlex.quote(services_apk_path)} "
        f"app_process / {SHELL_MAIN_CLASS} {quoted_args}"
    )


def build_direct_shell_command(instrument_args: list[str]) -> str:
    return " ".join(shlex.quote(arg) for arg in instrument_args)


class InstrumentationStreamParser:
    def __init__(self, now_fn: Callable[[], float] = time.monotonic) -> None:
        self._now = now_fn
        self._current_fields: dict[str, list[str]] = {}
        self._current_key: Optional[str] = None
        self._result_fields_raw: dict[str, list[str]] = {}
        self._result_key: Optional[str] = None
        self.instrumentation_code: Optional[int] = None
        self.instrumentation_failed: Optional[str] = None
        self.runner_error: Optional[str] = None
        self._started_at: dict[tuple[str, str], float] = {}
        self._in_flight: dict[tuple[str, str], float] = {}
        self._cases: dict[tuple[str, str], CaseResult] = {}

    def _record_case(self, candidate: CaseResult) -> None:
        key = (candidate.class_name, candidate.method)
        previous = self._cases.get(key)
        if previous is None or OUTCOME_PRIORITY[candidate.outcome] > OUTCOME_PRIORITY[previous.outcome]:
            self._cases[key] = candidate

    def _finalize_status(self, code_text: str) -> None:
        self._current_key = None
        try:
            status_code = int(code_text.strip())
        except ValueError:
            self._current_fields = {}
            return
        fields = {k: "\n".join(v) for k, v in self._current_fields.items()}
        self._current_fields = {}

        class_name = fields.get("class", "").strip()
        test_name = fields.get("test", "").strip()
        stack = fields.get("stack", "").strip()
        stream = fields.get("stream", "").strip()
        error = fields.get("Error", "").strip()
        short_msg = fields.get("shortMsg", "").strip()
        long_msg = fields.get("longMsg", "").strip()

        if not class_name or not test_name:
            if status_code in (-1, -2):
                msg = stack or stream or error or short_msg or long_msg
                if msg:
                    self.runner_error = msg
            return

        key = (class_name, test_name)
        now = self._now()
        if status_code == 1:
            self._started_at[key] = now
            self._in_flight[key] = now
            return

        self._in_flight.pop(key, None)
        elapsed = max(0.0, now - self._started_at.get(key, now))
        if status_code == 0:
            candidate = CaseResult(
                class_name=class_name,
                method=test_name,
                seconds=elapsed,
                outcome="passed",
            )
        elif status_code in (-3, -4):
            candidate = CaseResult(
                class_name=class_name,
                method=test_name,
                seconds=elapsed,
                outcome="skipped",
            )
        elif status_code in (-1, -2):
            if stack.lstrip().startswith(instrumented_summary.ASSUMPTION_FAILURES):
                candidate = CaseResult(
                    class_name=class_name,
                    method=test_name,
                    seconds=elapsed,
                    outcome="skipped",
                )
            else:
                details = (
                    stack
                    or stream
                    or error
                    or short_msg
                    or f"Instrumentation error (status code {status_code})"
                )
                first_line = details.splitlines()[0].strip() if details else "test failed"
                candidate = CaseResult(
                    class_name=class_name,
                    method=test_name,
                    seconds=elapsed,
                    outcome="failed",
                    message=first_line,
                    details=details,
                )
        else:
            return

        self._record_case(candidate)

    def feed(self, raw_line: str) -> None:
        line = raw_line.rstrip("\r\n")
        if line.startswith(STATUS_PREFIX):
            payload = line[len(STATUS_PREFIX) :]
            if "=" in payload:
                key, value = payload.split("=", 1)
                self._current_fields.setdefault(key, []).append(value)
                self._current_key = key
                self._result_key = None
        elif line.startswith(STATUS_CODE_PREFIX):
            self._finalize_status(line[len(STATUS_CODE_PREFIX) :])
        elif line.startswith(RESULT_PREFIX):
            self._current_key = None
            payload = line[len(RESULT_PREFIX) :]
            if "=" in payload:
                key, value = payload.split("=", 1)
                self._result_fields_raw.setdefault(key, []).append(value)
                self._result_key = key
        elif line.startswith(CODE_PREFIX):
            self._current_key = None
            self._result_key = None
            try:
                self.instrumentation_code = int(line[len(CODE_PREFIX) :].strip())
            except ValueError:
                pass
        elif line.startswith(FAILED_PREFIX):
            self._current_key = None
            self._result_key = None
            self.instrumentation_failed = line[len(FAILED_PREFIX) :].strip()
        elif self._current_key is not None:
            self._current_fields.setdefault(self._current_key, []).append(line)
        elif self._result_key is not None:
            self._result_fields_raw.setdefault(self._result_key, []).append(line)

    def finalize(self, *, timed_out: bool = False, timeout_reason: str = "") -> RunOutcome:
        if timed_out:
            reason = timeout_reason or "Instrumentation timed out or stalled"
            now = self._now()
            for key, start_t in list(self._in_flight.items()):
                elapsed = max(0.0, now - start_t)
                self._record_case(
                    CaseResult(
                        class_name=key[0],
                        method=key[1],
                        seconds=elapsed,
                        outcome="failed",
                        message=reason,
                        details=reason,
                    )
                )
            self._in_flight.clear()

        result_fields = {k: "\n".join(v) for k, v in self._result_fields_raw.items()}
        return RunOutcome(
            cases=list(self._cases.values()),
            instrumentation_code=self.instrumentation_code,
            instrumentation_failed=self.instrumentation_failed,
            result_fields=result_fields,
            runner_error=self.runner_error,
            timed_out=timed_out,
            timeout_reason=timeout_reason,
        )


def parse_instrumentation_stream(
    lines: Iterable[str],
    now_fn: Callable[[], float] = time.monotonic,
) -> RunOutcome:
    parser = InstrumentationStreamParser(now_fn=now_fn)
    for raw_line in lines:
        parser.feed(raw_line)
    return parser.finalize()


def did_run_fail_to_start(outcome: RunOutcome, returncode: int) -> bool:
    if outcome.cases:
        return False
    if outcome.instrumentation_failed is not None or outcome.runner_error is not None:
        return True
    if any(k in outcome.result_fields for k in ("shortMsg", "longMsg", "Error", "error")):
        return True
    if outcome.timed_out or outcome.instrumentation_code is None:
        return True
    return returncode != 0


def merge_cases(merged: dict[tuple[str, str], CaseResult], new_cases: Iterable[CaseResult]) -> None:
    for case in new_cases:
        key = (case.class_name, case.method)
        previous = merged.get(key)
        if previous is None or OUTCOME_PRIORITY[case.outcome] > OUTCOME_PRIORITY[previous.outcome]:
            merged[key] = case


def build_resume_targets(
    discovered: list[tuple[str, str]],
    completed: set[tuple[str, str]],
    *,
    split_classes: set[str] | None = None,
    allow_whole_class: bool = True,
) -> list[tuple[str, str]]:
    """Returns ordered (label, class_arg) targets for unrun tests in discovered.

    AndroidTestOrchestrator only runs the first entry of a comma-separated -e class list, so when
    allow_whole_class is True (unsharded runs), we resume per whole class if every method of that
    class is unrun (excluding AppScreenWalkInstrumentedTest and any class in split_classes), and per
    class#method otherwise. For sharded runs, allow_whole_class must be False so resume never runs
    methods belonging to other shards.
    """
    remaining = [item for item in discovered if item not in completed]
    if not remaining:
        return []

    class_all_counts: dict[str, int] = {}
    for cls, _ in discovered:
        class_all_counts[cls] = class_all_counts.get(cls, 0) + 1

    class_rem_methods: dict[str, list[str]] = {}
    for cls, method in remaining:
        class_rem_methods.setdefault(cls, []).append(method)

    forced_split = split_classes or set()
    targets: list[tuple[str, str]] = []
    for cls, methods in class_rem_methods.items():
        is_screen_walk = cls == SCREEN_WALK_CLASS or cls.endswith(f".{SCREEN_WALK_CLASS}")
        if (
            allow_whole_class
            and len(methods) > 1
            and len(methods) == class_all_counts.get(cls, 0)
            and not is_screen_walk
            and cls not in forced_split
        ):
            targets.append((cls, cls))
        else:
            for method in methods:
                test_id = f"{cls}#{method}"
                targets.append((test_id, test_id))
    return targets


def write_junit_xml(cases: list[CaseResult], output_path: Path) -> None:
    output_path.parent.mkdir(parents=True, exist_ok=True)
    failures = sum(1 for c in cases if c.outcome == "failed")
    skipped = sum(1 for c in cases if c.outcome == "skipped")
    total_time = sum(c.seconds for c in cases)

    suite = ElementTree.Element(
        "testsuite",
        {
            "name": "dev.sk2andy.materialbrowser",
            "tests": str(len(cases)),
            "failures": str(failures),
            "errors": "0",
            "skipped": str(skipped),
            "time": f"{total_time:.3f}",
        },
    )
    for case in cases:
        attrs = {
            "name": sanitize_xml_text(case.method),
            "classname": sanitize_xml_text(case.class_name),
            "time": f"{case.seconds:.3f}",
        }
        el = ElementTree.SubElement(suite, "testcase", attrs)
        if case.outcome == "failed":
            failure = ElementTree.SubElement(
                el,
                "failure",
                {"message": sanitize_xml_text(case.message or "test failed")},
            )
            failure.text = sanitize_xml_text(case.details or case.message)
        elif case.outcome == "skipped":
            ElementTree.SubElement(el, "skipped")

    tree = ElementTree.ElementTree(suite)
    ElementTree.indent(tree, space="  ")
    tree.write(output_path, encoding="utf-8", xml_declaration=True)


def extract_failure_logcat(slice_text: str, class_name: str, method: str) -> str:
    lines = slice_text.splitlines()
    suffix = rf"(?:\({re.escape(class_name)}\)(?=$|\s)|(?=$|\s))"
    start_pattern = re.compile(rf"TestRunner\s*:\s*started:\s*{re.escape(method)}{suffix}")
    end_pattern = re.compile(rf"TestRunner\s*:\s*(?:finished|failed):\s*{re.escape(method)}{suffix}")
    any_started = re.compile(r"TestRunner\s*:\s*started:\s*")

    start_idx: Optional[int] = None
    for idx in range(len(lines) - 1, -1, -1):
        if start_pattern.search(lines[idx]):
            start_idx = idx
            break

    if start_idx is None:
        return "\n".join(lines[-500:])

    end_idx = len(lines)
    for idx in range(start_idx + 1, len(lines)):
        if end_pattern.search(lines[idx]):
            end_idx = idx + 1
            break
        if any_started.search(lines[idx]):
            end_idx = idx
            break
    return "\n".join(lines[start_idx:end_idx])


def write_failure_logcats(cases: Iterable[CaseResult], output_dir: Path, slice_text: str) -> None:
    if not slice_text:
        return
    for case in cases:
        if case.outcome != "failed":
            continue
        snippet = extract_failure_logcat(slice_text, case.class_name, case.method)
        if snippet:
            log_name = f"logcat-{case.class_name}-{case.method}.txt"
            (output_dir / log_name).write_text(snippet + "\n", encoding="utf-8")


class AdbDevice:
    def __init__(
        self,
        serial: Optional[str] = None,
        shard: str = "0",
        runner: Callable[..., subprocess.CompletedProcess] = subprocess.run,
        popen: Callable[..., subprocess.Popen] = subprocess.Popen,
        sleep_fn: Callable[[float], None] = time.sleep,
        monotonic_fn: Callable[[], float] = time.monotonic,
    ) -> None:
        self.serial = serial
        self.shard = shard
        self._run = runner
        self._popen = popen
        self._sleep = sleep_fn
        self._monotonic = monotonic_fn

    def _base_cmd(self) -> list[str]:
        return ["adb", "-s", self.serial] if self.serial else ["adb"]

    def adb(
        self,
        *args: str,
        timeout: Optional[float] = None,
        check: bool = False,
    ) -> subprocess.CompletedProcess:
        return self._run(
            [*self._base_cmd(), *args],
            stdin=subprocess.DEVNULL,
            capture_output=True,
            text=True,
            encoding="utf-8",
            errors="replace",
            timeout=timeout,
            check=check,
        )

    def _boot_and_activity_ready(self) -> bool:
        boot = self.adb("shell", "getprop", "sys.boot_completed", timeout=15)
        if boot.returncode != 0 or boot.stdout.strip() != "1":
            return False
        service = self.adb("shell", "service", "check", "activity", timeout=15)
        output = service.stdout.lower()
        return service.returncode == 0 and "found" in output and "not found" not in output

    def ensure_device(self, label: str) -> bool:
        online = False
        try:
            state = self.adb("get-state", timeout=15)
            online = state.returncode == 0 and state.stdout.strip() == "device"
            if online and self._boot_and_activity_ready():
                return True
        except subprocess.TimeoutExpired:
            online = False

        if not online:
            print(
                f"::warning::Shard {self.shard}: emulator offline before {label}, reconnecting adb",
                flush=True,
            )
            try:
                self.adb("reconnect", "offline", timeout=15)
            except subprocess.TimeoutExpired:
                pass

            try:
                self.adb("wait-for-device", timeout=120)
            except subprocess.TimeoutExpired:
                print(
                    f"::warning::Shard {self.shard}: emulator still not back for {label}",
                    flush=True,
                )
                return False
        else:
            print(
                f"::warning::Shard {self.shard}: emulator system services not ready before {label}, "
                "waiting for boot and activity service",
                flush=True,
            )

        deadline = self._monotonic() + 180.0
        while self._monotonic() < deadline:
            try:
                if self._boot_and_activity_ready():
                    return True
            except subprocess.TimeoutExpired:
                pass
            self._sleep(2.0)

        print(
            f"::warning::Shard {self.shard}: emulator still not back for {label}",
            flush=True,
        )
        return False

    def install_apk(
        self,
        apk_path: Path,
        *,
        force_queryable: bool = False,
        max_attempts: int = 3,
    ) -> None:
        args = ["install"]
        if force_queryable:
            args.append("--force-queryable")
        args.extend(["-r", "-t", str(apk_path)])
        last_error = ""
        for attempt in range(1, max_attempts + 1):
            try:
                result = self.adb(*args, timeout=180)
                if result.returncode == 0:
                    return
                last_error = f"{result.stdout.strip()} {result.stderr.strip()}".strip()
            except subprocess.TimeoutExpired:
                last_error = "adb install timed out"
            if attempt < max_attempts:
                print(
                    f"::warning::Shard {self.shard}: install {apk_path.name} failed "
                    f"(attempt {attempt}/{max_attempts}): {last_error}; retrying",
                    flush=True,
                )
                self._sleep(5.0)
                self.ensure_device(f"retrying install {apk_path.name}")
        raise RuntimeError(f"Failed to install {apk_path}: {last_error}")

    def resolve_services_apk(self) -> str:
        res = self.adb("shell", "pm", "path", "androidx.test.services", timeout=30)
        for line in res.stdout.splitlines():
            line = line.strip()
            if line.startswith("package:"):
                path = line[len("package:") :].strip()
                if path:
                    return path
        raise RuntimeError(
            f"androidx.test.services is not installed on device: {res.stdout.strip()} {res.stderr.strip()}"
        )

    def force_stop(self, package_name: str) -> None:
        self.adb("shell", "am", "force-stop", package_name, timeout=30)

    def run_instrument(
        self,
        remote_cmd: str,
        *,
        inactivity_timeout_s: float = DEFAULT_INACTIVITY_TIMEOUT_S,
        max_run_seconds: Optional[float] = None,
    ) -> tuple[RunOutcome, int]:
        proc = self._popen(
            [*self._base_cmd(), "shell", remote_cmd],
            stdin=subprocess.DEVNULL,
            stdout=subprocess.PIPE,
            stderr=subprocess.STDOUT,
            text=True,
            encoding="utf-8",
            errors="replace",
        )
        assert proc.stdout is not None
        line_queue: queue.Queue[Optional[str]] = queue.Queue()

        def _reader() -> None:
            try:
                assert proc.stdout is not None
                for line in proc.stdout:
                    line_queue.put(line)
            finally:
                line_queue.put(None)

        thread = threading.Thread(target=_reader, daemon=True)
        thread.start()

        parser = InstrumentationStreamParser(now_fn=self._monotonic)
        deadline = (self._monotonic() + max_run_seconds) if max_run_seconds is not None else None
        timed_out = False
        timeout_reason = ""

        while True:
            wait_s = inactivity_timeout_s
            if deadline is not None:
                remaining_budget = deadline - self._monotonic()
                if remaining_budget <= 0:
                    timed_out = True
                    timeout_reason = "Instrumentation timed out or stalled"
                    break
                wait_s = min(wait_s, remaining_budget)
            try:
                item = line_queue.get(timeout=max(0.001, wait_s))
            except queue.Empty:
                timed_out = True
                timeout_reason = "Instrumentation timed out or stalled"
                break
            if item is None:
                break
            parser.feed(item)

        if timed_out:
            terminate = getattr(proc, "terminate", None)
            kill = getattr(proc, "kill", None)
            if callable(terminate):
                try:
                    terminate()
                except OSError:
                    pass
            try:
                returncode = proc.wait(timeout=5)
            except (TypeError, subprocess.TimeoutExpired):
                if callable(kill):
                    try:
                        kill()
                    except OSError:
                        pass
                try:
                    returncode = proc.wait(timeout=5)
                except TypeError:
                    returncode = proc.wait()
            thread.join(timeout=2.0)
            while True:
                try:
                    leftover = line_queue.get_nowait()
                except queue.Empty:
                    break
                if leftover is not None:
                    parser.feed(leftover)
        else:
            thread.join(timeout=5.0)
            returncode = proc.wait()

        outcome = parser.finalize(timed_out=timed_out, timeout_reason=timeout_reason)
        return outcome, returncode


def discover_apks(apks_dir: Path) -> tuple[list[Path], Path, Path, Optional[tuple[Path, Path]]]:
    orch_dir = apks_dir / "orchestrator"
    orch_apks = sorted(orch_dir.glob("*.apk"))
    has_orch = any(p.name.startswith("orchestrator-") for p in orch_apks)
    has_services = any(p.name.startswith("test-services-") for p in orch_apks)
    if not (has_orch and has_services):
        raise FileNotFoundError(
            f"Missing orchestrator or test-services APK in {orch_dir}: {[p.name for p in orch_apks]}"
        )

    normal_dir = apks_dir / "normal"
    normal_app = normal_dir / "app-debug.apk"
    normal_test = normal_dir / "app-debug-androidTest.apk"
    if not normal_app.is_file() or not normal_test.is_file():
        raise FileNotFoundError(
            f"Missing normal APKs in {normal_dir} (expected app-debug.apk and app-debug-androidTest.apk)"
        )

    diag_dir = apks_dir / "diagnostics"
    diag_pair: Optional[tuple[Path, Path]] = None
    diag_app = diag_dir / "app-debug.apk"
    diag_test = diag_dir / "app-debug-androidTest.apk"
    if diag_app.is_file() and diag_test.is_file():
        diag_pair = (diag_app, diag_test)

    return orch_apks, normal_app, normal_test, diag_pair


def discover_tests(
    *,
    device: AdbDevice,
    label: str,
    flavor: str,
    extra_args: list[tuple[str, str]],
) -> list[tuple[str, str]]:
    device.ensure_device(f"discover {label}")
    args = build_discovery_args(flavor=flavor, extra_args=extra_args)
    remote_cmd = build_direct_shell_command(args)
    outcome, rc = device.run_instrument(
        remote_cmd,
        inactivity_timeout_s=DISCOVERY_TIMEOUT_S,
        max_run_seconds=DISCOVERY_TIMEOUT_S,
    )
    if did_run_fail_to_start(outcome, rc) or not outcome.cases:
        return []
    ordered: dict[tuple[str, str], None] = {}
    for case in outcome.cases:
        ordered[(case.class_name, case.method)] = None
    return list(ordered.keys())


def _read_logcat_slice(logcat_file: Optional[Path], offset: int) -> str:
    if not logcat_file or not logcat_file.is_file():
        return ""
    with logcat_file.open("r", encoding="utf-8", errors="replace") as handle:
        handle.seek(offset)
        return handle.read()


def execute_single_run(
    *,
    device: AdbDevice,
    label: str,
    services_apk: str,
    flavor: str,
    clear_package_data: bool,
    timeout_msec: int,
    extra_args: list[tuple[str, str]],
    output_dir: Path,
    logcat_file: Optional[Path] = None,
    inactivity_timeout_s: float = DEFAULT_INACTIVITY_TIMEOUT_S,
    max_run_seconds: Optional[float] = None,
) -> RunOutcome:
    device.ensure_device(label)
    logcat_offset = logcat_file.stat().st_size if logcat_file and logcat_file.is_file() else 0

    instrument_args = build_orchestrator_args(
        flavor=flavor,
        clear_package_data=clear_package_data,
        timeout_msec=timeout_msec,
        extra_args=extra_args,
    )
    remote_cmd = build_shell_command(services_apk, instrument_args)
    outcome, returncode = device.run_instrument(
        remote_cmd,
        inactivity_timeout_s=inactivity_timeout_s,
        max_run_seconds=max_run_seconds,
    )

    if did_run_fail_to_start(outcome, returncode):
        print(
            f"::warning::Shard {device.shard}: instrumentation did not complete for {label} "
            f"(rc={returncode}, failed={outcome.instrumentation_failed}, error={outcome.runner_error})",
            flush=True,
        )
        return replace(outcome, failed_to_start=True)

    output_dir.mkdir(parents=True, exist_ok=True)
    write_junit_xml(outcome.cases, output_dir / "TEST-emulator.xml")

    slice_text = _read_logcat_slice(logcat_file, logcat_offset)
    write_failure_logcats(outcome.cases, output_dir, slice_text)
    return outcome


def execute_shard_entry_with_resume(
    *,
    device: AdbDevice,
    label: str,
    services_apk: str,
    flavor: str,
    timeout_msec: int,
    extra_args: list[tuple[str, str]],
    output_dir: Path,
    logcat_file: Optional[Path],
    inactivity_timeout_s: float,
    main_deadline: float,
) -> bool:
    """Runs one shard/filter entry, discovering tests first and resuming on mid-run drops.

    Returns True when the entry completed cleanly, False when the run ended incomplete.
    """
    discovered = discover_tests(
        device=device,
        label=label,
        flavor=flavor,
        extra_args=extra_args,
    )

    budget = max(1.0, main_deadline - device._monotonic())
    outcome = execute_single_run(
        device=device,
        label=label,
        services_apk=services_apk,
        flavor=flavor,
        clear_package_data=True,
        timeout_msec=timeout_msec,
        extra_args=extra_args,
        output_dir=output_dir,
        logcat_file=logcat_file,
        inactivity_timeout_s=inactivity_timeout_s,
        max_run_seconds=budget,
    )

    merged: dict[tuple[str, str], CaseResult] = {}
    merge_cases(merged, outcome.cases)
    xml_path = output_dir / "TEST-emulator.xml"

    needs_resume = not did_run_complete_cleanly(outcome)
    if not needs_resume:
        return True

    if not discovered:
        return False

    is_sharded = any(key in ("numShards", "shardIndex") for key, _ in extra_args)
    singleton_attempts: dict[str, int] = {}
    split_classes: set[str] = set()
    discovered_set = set(discovered)
    consecutive_start_failures = 0
    max_consecutive_start_failures = 2

    while len(merged.keys() & discovered_set) < len(discovered_set):
        if device._monotonic() >= main_deadline:
            print(
                f"::warning::Shard {device.shard}: shard budget exhausted with "
                f"{len(discovered_set) - len(merged.keys() & discovered_set)} unrun test(s)",
                flush=True,
            )
            return False

        if not device.ensure_device("resuming incomplete shard"):
            return False

        targets = build_resume_targets(
            discovered,
            set(merged.keys()),
            split_classes=split_classes,
            allow_whole_class=not is_sharded,
        )
        pending_targets = [
            t for t in targets if singleton_attempts.get(t[1], 0) < 2
        ]
        if not pending_targets:
            return False

        progressed = False
        did_split = False
        retrying_transient = False
        for target_label, class_arg in pending_targets:
            if device._monotonic() >= main_deadline:
                return False

            step_budget = max(1.0, main_deadline - device._monotonic())
            logcat_offset = (
                logcat_file.stat().st_size if logcat_file and logcat_file.is_file() else 0
            )
            instrument_args = build_orchestrator_args(
                flavor=flavor,
                clear_package_data=True,
                timeout_msec=timeout_msec,
                extra_args=[("class", class_arg)],
            )
            remote_cmd = build_shell_command(services_apk, instrument_args)
            res_outcome, res_rc = device.run_instrument(
                remote_cmd,
                inactivity_timeout_s=inactivity_timeout_s,
                max_run_seconds=step_budget,
            )
            if did_run_fail_to_start(res_outcome, res_rc):
                consecutive_start_failures += 1
                print(
                    f"::warning::Shard {device.shard}: resume step {target_label} failed to start "
                    f"(rc={res_rc}, failed={res_outcome.instrumentation_failed}, error={res_outcome.runner_error})",
                    flush=True,
                )
                if "#" not in class_arg:
                    if class_arg not in split_classes:
                        split_classes.add(class_arg)
                        did_split = True
                else:
                    singleton_attempts[class_arg] = singleton_attempts.get(class_arg, 0) + 1
                if consecutive_start_failures > max_consecutive_start_failures:
                    return False
                retrying_transient = True
                device._sleep(2.0)
                break

            consecutive_start_failures = 0
            if "#" in class_arg:
                singleton_attempts[class_arg] = 2

            before = len(merged)
            merge_cases(merged, res_outcome.cases)
            if len(merged) > before:
                progressed = True
            output_dir.mkdir(parents=True, exist_ok=True)
            write_junit_xml(list(merged.values()), xml_path)
            slice_text = _read_logcat_slice(logcat_file, logcat_offset)
            write_failure_logcats(res_outcome.cases, output_dir, slice_text)

            if res_outcome.instrumentation_code is None or res_outcome.timed_out:
                if "#" not in class_arg:
                    if class_arg not in split_classes:
                        split_classes.add(class_arg)
                        did_split = True
                retrying_transient = True
                break
        else:
            if len(merged.keys() & discovered_set) >= len(discovered_set):
                return True

        if not progressed and not did_split and not retrying_transient:
            return False

    return True


def run_shard(
    *,
    apks_dir: Path,
    out_dir: Path,
    shard: str,
    shards: int,
    flavor: str,
    filter_str: str,
    video_shard: bool,
    video_class: str,
    baseline_path: Optional[Path],
    rerun_limit: int,
    logcat_file: Optional[Path],
    timeout_msec: int,
    device: AdbDevice,
    inactivity_timeout_s: float = DEFAULT_INACTIVITY_TIMEOUT_S,
    max_shard_seconds: float = DEFAULT_MAX_SHARD_SECONDS,
    total_budget_seconds: float = DEFAULT_TOTAL_BUDGET_SECONDS,
) -> int:
    orch_apks, normal_app, normal_test, diag_pair = discover_apks(apks_dir)

    start_time = device._monotonic()
    main_deadline = start_time + max_shard_seconds
    total_deadline = start_time + total_budget_seconds

    device.ensure_device("initial APK install")
    for apk in orch_apks:
        device.install_apk(apk, force_queryable=True)
    device.install_apk(normal_app)
    device.install_apk(normal_test)

    services_apk = device.resolve_services_apk()

    results_dir = out_dir / "results"
    results_dir.mkdir(parents=True, exist_ok=True)

    base_shard_args = shard_instrumentation_args(
        shard=shard,
        shards=shards,
        video_shard=video_shard,
        video_class=video_class,
    )

    had_incomplete_run = False
    filters = parse_filters(filter_str)
    for index, entry in enumerate(filters, start=1):
        label = f"filter entry {entry}" if entry else f"shard {shard} main run"
        extra_args = [*base_shard_args, *filter_instrumentation_args(entry)]
        completed_cleanly = execute_shard_entry_with_resume(
            device=device,
            label=label,
            services_apk=services_apk,
            flavor=flavor,
            timeout_msec=timeout_msec,
            extra_args=extra_args,
            output_dir=results_dir / str(index),
            logcat_file=logcat_file,
            inactivity_timeout_s=inactivity_timeout_s,
            main_deadline=main_deadline,
        )
        if not completed_cleanly:
            had_incomplete_run = True

    baseline = instrumented_summary.read_baseline(baseline_path)
    summary = instrumented_summary.collect([str(results_dir)])
    new_failures = sorted(
        {
            result.test_id
            for result in summary.results
            if result.outcome == "failed" and not instrumented_summary.is_known(result, baseline)
        }
    )

    if 0 < len(new_failures) <= rerun_limit and device._monotonic() < total_deadline:
        print(f"Rerunning {len(new_failures)} new failure(s) once:")
        for test_id in new_failures:
            print(test_id)
        retry_dir = out_dir / "retry"
        for index, test_id in enumerate(new_failures, start=1):
            if device._monotonic() >= total_deadline:
                break
            execute_single_run(
                device=device,
                label=f"the rerun of {test_id}",
                services_apk=services_apk,
                flavor=flavor,
                clear_package_data=True,
                timeout_msec=timeout_msec,
                extra_args=[("class", test_id)],
                output_dir=retry_dir / str(index),
                logcat_file=logcat_file,
                inactivity_timeout_s=inactivity_timeout_s,
                max_run_seconds=max(1.0, total_deadline - device._monotonic()),
            )

    if not filter_str and str(shard) == "0" and flavor == "Full":
        phases_dir = out_dir / "extension-phases"
        app_id = app_id_for_flavor(flavor)
        for phase in ("One", "Two"):
            if device._monotonic() >= total_deadline:
                print(
                    f"::warning::Shard {shard}: total budget exhausted before extension phase {phase}",
                    flush=True,
                )
                had_incomplete_run = True
                break
            phase_outcome = execute_single_run(
                device=device,
                label=f"extension phase {phase}",
                services_apk=services_apk,
                flavor=flavor,
                clear_package_data=False,
                timeout_msec=timeout_msec,
                extra_args=[("class", f"{EXTENSION_PERSISTENCE_PREFIX}Phase{phase}InstrumentedTest")],
                output_dir=phases_dir / phase,
                logcat_file=logcat_file,
                inactivity_timeout_s=inactivity_timeout_s,
                max_run_seconds=max(1.0, total_deadline - device._monotonic()),
            )
            device.force_stop(app_id)
            if not did_run_complete_cleanly(phase_outcome):
                had_incomplete_run = True

    if not filter_str and str(shard) == "1" and flavor == "Full":
        if device._monotonic() >= total_deadline:
            print(
                f"::warning::Shard {shard}: total budget exhausted before diagnostics extra runs",
                flush=True,
            )
            had_incomplete_run = True
        else:
            if diag_pair is None:
                raise FileNotFoundError(
                    f"Diagnostics APKs missing in {apks_dir / 'diagnostics'} for Shard 1 Full run"
                )
            diag_app, diag_test = diag_pair
            device.ensure_device("diagnostics APK install")
            device.install_apk(diag_app)
            device.install_apk(diag_test)

            extra_dir = out_dir / "extra-runs"
            for cls in DIAGNOSTICS_CLASSES:
                if device._monotonic() >= total_deadline:
                    print(
                        f"::warning::Shard {shard}: total budget exhausted before diagnostics-{cls}",
                        flush=True,
                    )
                    had_incomplete_run = True
                    break
                diag_outcome = execute_single_run(
                    device=device,
                    label=f"the extra run diagnostics-{cls}",
                    services_apk=services_apk,
                    flavor=flavor,
                    clear_package_data=True,
                    timeout_msec=timeout_msec,
                    extra_args=[
                        ("class", f"dev.sk2andy.materialbrowser.browser.gecko.{cls}InstrumentedTest")
                    ],
                    output_dir=extra_dir / f"diagnostics-{cls}",
                    logcat_file=logcat_file,
                    inactivity_timeout_s=inactivity_timeout_s,
                    max_run_seconds=max(1.0, total_deadline - device._monotonic()),
                )
                if not did_run_complete_cleanly(diag_outcome):
                    had_incomplete_run = True

    if not list(results_dir.rglob("*.xml")):
        print(f"::error::Shard {shard} produced no test results.", flush=True)
        return 1
    if had_incomplete_run:
        print(f"::error::Shard {shard} ended incomplete (adb dropped or timed out).", flush=True)
        return 1
    return 0


def parse_args(argv: Optional[list[str]] = None) -> argparse.Namespace:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--apks-dir", required=True, type=Path)
    parser.add_argument("--out-dir", required=True, type=Path)
    parser.add_argument("--shard", required=True)
    parser.add_argument("--shards", type=int, default=8)
    parser.add_argument("--flavor", default="Full", choices=sorted(FLAVOR_APP_IDS))
    parser.add_argument("--filter", default="")
    parser.add_argument("--video-shard", action="store_true")
    parser.add_argument("--video-class", default=DEFAULT_VIDEO_CLASS)
    parser.add_argument("--baseline", type=Path, default=None)
    parser.add_argument("--rerun-limit", type=int, default=15)
    parser.add_argument("--logcat-file", type=Path, default=None)
    parser.add_argument("--timeout-msec", type=int, default=120000)
    parser.add_argument("--inactivity-timeout", type=float, default=DEFAULT_INACTIVITY_TIMEOUT_S)
    parser.add_argument("--max-shard-seconds", type=float, default=DEFAULT_MAX_SHARD_SECONDS)
    parser.add_argument("--total-budget-seconds", type=float, default=DEFAULT_TOTAL_BUDGET_SECONDS)
    parser.add_argument("--serial", default=os.environ.get("ANDROID_SERIAL"))
    return parser.parse_args(argv)


def main(argv: Optional[list[str]] = None) -> int:
    args = parse_args(argv)
    device = AdbDevice(serial=args.serial, shard=str(args.shard))
    return run_shard(
        apks_dir=args.apks_dir,
        out_dir=args.out_dir,
        shard=str(args.shard),
        shards=args.shards,
        flavor=args.flavor,
        filter_str=args.filter,
        video_shard=args.video_shard,
        video_class=args.video_class,
        baseline_path=args.baseline,
        rerun_limit=args.rerun_limit,
        logcat_file=args.logcat_file,
        timeout_msec=args.timeout_msec,
        device=device,
        inactivity_timeout_s=args.inactivity_timeout,
        max_shard_seconds=args.max_shard_seconds,
        total_budget_seconds=args.total_budget_seconds,
    )


if __name__ == "__main__":
    sys.exit(main())

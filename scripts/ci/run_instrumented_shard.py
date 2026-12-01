#!/usr/bin/env python3
"""Runs one instrumented.yml shard against pre-built APKs using AndroidX Test Orchestrator.

Installs orchestrator, test-services, and pre-built debug/androidTest APKs over adb, calls
ensure_device before every instrumentation run (including the first), parses `am instrument -r`
output into JUnit XML compatible with scripts/ci/instrumented_summary.py, extracts per-failure
logcat snippets, reruns new failures up to --rerun-limit, and handles Shard 0 extension
persistence phases and Shard 1 performance diagnostics APKs.
"""

from __future__ import annotations

import argparse
import os
import re
import shlex
import subprocess
import sys
import time
import xml.etree.ElementTree as ElementTree
from dataclasses import dataclass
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


def build_shell_command(services_apk_path: str, instrument_args: list[str]) -> str:
    quoted_args = " ".join(shlex.quote(arg) for arg in instrument_args)
    return (
        f"CLASSPATH={shlex.quote(services_apk_path)} "
        f"app_process / {SHELL_MAIN_CLASS} {quoted_args}"
    )


def parse_instrumentation_stream(
    lines: Iterable[str],
    now_fn: Callable[[], float] = time.monotonic,
) -> RunOutcome:
    current_fields: dict[str, list[str]] = {}
    current_key: Optional[str] = None
    result_fields_raw: dict[str, list[str]] = {}
    result_key: Optional[str] = None
    instrumentation_code: Optional[int] = None
    instrumentation_failed: Optional[str] = None
    runner_error: Optional[str] = None

    started_at: dict[tuple[str, str], float] = {}
    cases: dict[tuple[str, str], CaseResult] = {}

    def finalize_status(code_text: str) -> None:
        nonlocal current_fields, current_key, runner_error
        current_key = None
        try:
            status_code = int(code_text.strip())
        except ValueError:
            current_fields = {}
            return
        fields = {k: "\n".join(v) for k, v in current_fields.items()}
        current_fields = {}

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
                    runner_error = msg
            return

        key = (class_name, test_name)
        now = now_fn()
        if status_code == 1:
            started_at[key] = now
            return

        elapsed = max(0.0, now - started_at.get(key, now))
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

        previous = cases.get(key)
        if previous is None or OUTCOME_PRIORITY[candidate.outcome] > OUTCOME_PRIORITY[previous.outcome]:
            cases[key] = candidate

    for raw_line in lines:
        line = raw_line.rstrip("\r\n")
        if line.startswith(STATUS_PREFIX):
            payload = line[len(STATUS_PREFIX) :]
            if "=" in payload:
                key, value = payload.split("=", 1)
                current_fields.setdefault(key, []).append(value)
                current_key = key
                result_key = None
        elif line.startswith(STATUS_CODE_PREFIX):
            finalize_status(line[len(STATUS_CODE_PREFIX) :])
        elif line.startswith(RESULT_PREFIX):
            current_key = None
            payload = line[len(RESULT_PREFIX) :]
            if "=" in payload:
                key, value = payload.split("=", 1)
                result_fields_raw.setdefault(key, []).append(value)
                result_key = key
        elif line.startswith(CODE_PREFIX):
            current_key = None
            result_key = None
            try:
                instrumentation_code = int(line[len(CODE_PREFIX) :].strip())
            except ValueError:
                pass
        elif line.startswith(FAILED_PREFIX):
            current_key = None
            result_key = None
            instrumentation_failed = line[len(FAILED_PREFIX) :].strip()
        elif current_key is not None:
            current_fields.setdefault(current_key, []).append(line)
        elif result_key is not None:
            result_fields_raw.setdefault(result_key, []).append(line)

    result_fields = {k: "\n".join(v) for k, v in result_fields_raw.items()}
    return RunOutcome(
        cases=list(cases.values()),
        instrumentation_code=instrumentation_code,
        instrumentation_failed=instrumentation_failed,
        result_fields=result_fields,
        runner_error=runner_error,
    )


def did_run_fail_to_start(outcome: RunOutcome, returncode: int) -> bool:
    if outcome.cases:
        return False
    if outcome.instrumentation_failed is not None or outcome.runner_error is not None:
        return True
    if any(k in outcome.result_fields for k in ("shortMsg", "longMsg", "Error", "error")):
        return True
    if outcome.instrumentation_code is None:
        return True
    return returncode != 0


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
    start_pattern = re.compile(
        rf"TestRunner\s*:\s*started:\s*{re.escape(method)}(?:\({re.escape(class_name)}\))?\b"
    )
    end_pattern = re.compile(
        rf"TestRunner\s*:\s*(?:finished|failed):\s*{re.escape(method)}(?:\({re.escape(class_name)}\))?\b"
    )
    any_started = re.compile(r"TestRunner\s*:\s*started:\s*")

    start_idx: Optional[int] = None
    for idx, line in enumerate(lines):
        if start_pattern.search(line):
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
            capture_output=True,
            text=True,
            encoding="utf-8",
            errors="replace",
            timeout=timeout,
            check=check,
        )

    def ensure_device(self, label: str) -> bool:
        try:
            state = self.adb("get-state", timeout=15)
            if state.returncode == 0 and state.stdout.strip() == "device":
                return True
        except subprocess.TimeoutExpired:
            pass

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

        deadline = self._monotonic() + 180.0
        while self._monotonic() < deadline:
            try:
                boot = self.adb("shell", "getprop", "sys.boot_completed", timeout=15)
                if boot.returncode == 0 and boot.stdout.strip() == "1":
                    return True
            except subprocess.TimeoutExpired:
                pass
            self._sleep(2.0)

        print(
            f"::warning::Shard {self.shard}: emulator still not back for {label}",
            flush=True,
        )
        return False

    def install_apk(self, apk_path: Path, *, force_queryable: bool = False) -> None:
        args = ["install"]
        if force_queryable:
            args.append("--force-queryable")
        args.extend(["-r", "-t", str(apk_path)])
        result = self.adb(*args, timeout=180)
        if result.returncode != 0:
            raise RuntimeError(
                f"Failed to install {apk_path}: {result.stdout.strip()} {result.stderr.strip()}"
            )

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

    def run_instrument(self, remote_cmd: str) -> tuple[RunOutcome, int]:
        proc = self._popen(
            [*self._base_cmd(), "shell", remote_cmd],
            stdout=subprocess.PIPE,
            stderr=subprocess.STDOUT,
            text=True,
            encoding="utf-8",
            errors="replace",
        )
        assert proc.stdout is not None
        outcome = parse_instrumentation_stream(proc.stdout, now_fn=self._monotonic)
        returncode = proc.wait()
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
    outcome, returncode = device.run_instrument(remote_cmd)

    if did_run_fail_to_start(outcome, returncode):
        print(
            f"::warning::Shard {device.shard}: instrumentation did not complete for {label} "
            f"(rc={returncode}, failed={outcome.instrumentation_failed}, error={outcome.runner_error})",
            flush=True,
        )
        return outcome

    output_dir.mkdir(parents=True, exist_ok=True)
    write_junit_xml(outcome.cases, output_dir / "TEST-emulator.xml")

    if logcat_file and logcat_file.is_file():
        failed_cases = [c for c in outcome.cases if c.outcome == "failed"]
        if failed_cases:
            with logcat_file.open("r", encoding="utf-8", errors="replace") as handle:
                handle.seek(logcat_offset)
                slice_text = handle.read()
            for case in failed_cases:
                snippet = extract_failure_logcat(slice_text, case.class_name, case.method)
                if snippet:
                    log_name = f"logcat-{case.class_name}-{case.method}.txt"
                    (output_dir / log_name).write_text(snippet + "\n", encoding="utf-8")

    return outcome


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
) -> int:
    orch_apks, normal_app, normal_test, diag_pair = discover_apks(apks_dir)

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

    filters = parse_filters(filter_str)
    for index, entry in enumerate(filters, start=1):
        label = f"filter entry {entry}" if entry else f"shard {shard} main run"
        extra_args = [*base_shard_args, *filter_instrumentation_args(entry)]
        execute_single_run(
            device=device,
            label=label,
            services_apk=services_apk,
            flavor=flavor,
            clear_package_data=True,
            timeout_msec=timeout_msec,
            extra_args=extra_args,
            output_dir=results_dir / str(index),
            logcat_file=logcat_file,
        )

    baseline = instrumented_summary.read_baseline(baseline_path)
    summary = instrumented_summary.collect([str(results_dir)])
    new_failures = sorted(
        {
            result.test_id
            for result in summary.results
            if result.outcome == "failed" and not instrumented_summary.is_known(result, baseline)
        }
    )

    if 0 < len(new_failures) <= rerun_limit:
        print(f"Rerunning {len(new_failures)} new failure(s) once:")
        for test_id in new_failures:
            print(test_id)
        retry_dir = out_dir / "retry"
        for index, test_id in enumerate(new_failures, start=1):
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
            )

    if not filter_str and str(shard) == "0" and flavor == "Full":
        phases_dir = out_dir / "extension-phases"
        app_id = app_id_for_flavor(flavor)
        for phase in ("One", "Two"):
            execute_single_run(
                device=device,
                label=f"extension phase {phase}",
                services_apk=services_apk,
                flavor=flavor,
                clear_package_data=False,
                timeout_msec=timeout_msec,
                extra_args=[("class", f"{EXTENSION_PERSISTENCE_PREFIX}Phase{phase}InstrumentedTest")],
                output_dir=phases_dir / phase,
                logcat_file=logcat_file,
            )
            device.force_stop(app_id)

    if not filter_str and str(shard) == "1" and flavor == "Full":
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
            execute_single_run(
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
            )

    if not list(results_dir.rglob("*.xml")):
        print(f"::error::Shard {shard} produced no test results.", flush=True)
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
    )


if __name__ == "__main__":
    sys.exit(main())

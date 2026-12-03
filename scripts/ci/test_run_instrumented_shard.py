#!/usr/bin/env python3
"""Unit tests for scripts/ci/run_instrumented_shard.py."""

from __future__ import annotations

import contextlib
import gzip
import io
import subprocess
import sys
import tempfile
import threading
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import instrumented_summary  # noqa: E402
import run_instrumented_shard as runner  # noqa: E402


class QuietTestCase(unittest.TestCase):
    """Captures stdout so synthetic ::warning:: / ::error:: annotations never leak into CI logs."""

    def setUp(self) -> None:
        super().setUp()
        self._stdout_buffer = io.StringIO()
        redirect = contextlib.redirect_stdout(self._stdout_buffer)
        redirect.__enter__()
        self.addCleanup(redirect.__exit__, None, None, None)


class BlockingFakePopen:
    """Popen test double whose stdout yields initial lines and optionally blocks until terminated."""

    def __init__(self, initial_lines: list[str], returncode: int = -15, *, block: bool = True) -> None:
        self._initial = list(initial_lines)
        self._block = block
        self._released = threading.Event()
        self._returncode = returncode
        self.terminated = False
        self.killed = False
        self.stdout = self._iter_lines()

    def _iter_lines(self):
        for line in self._initial:
            yield line
        if self._block:
            self._released.wait(timeout=5.0)

    def terminate(self) -> None:
        self.terminated = True
        self._released.set()

    def kill(self) -> None:
        self.killed = True
        self._released.set()

    def wait(self, timeout: float | None = None) -> int:
        return self._returncode


class FakeAdbDevice(runner.AdbDevice):
    """Test double recording every adb invocation and returning scripted instrument streams."""

    def __init__(
        self,
        *,
        shard: str = "0",
        scripted_runs: list[tuple[list[str], int]] | None = None,
        scripted_discovery: list[tuple[list[str], int]] | None = None,
        offline_once_on: int | None = None,
        offline_on_labels: set[str] | None = None,
        logcat_file: Path | None = None,
        logcat_chunks: list[str] | None = None,
    ) -> None:
        super().__init__(shard=shard, sleep_fn=lambda _: None)
        self.calls: list[tuple[str, ...]] = []
        self.ensure_labels: list[str] = []
        self.installed: list[tuple[Path, bool]] = []
        self.force_stopped: list[str] = []
        self.instrument_commands: list[str] = []
        self._scripted_runs = list(scripted_runs or [])
        self._scripted_discovery = (
            list(scripted_discovery) if scripted_discovery is not None else None
        )
        self._offline_once_on = offline_once_on
        self._offline_on_labels = set(offline_on_labels or set())
        self._ensure_count = 0
        self._logcat_file = logcat_file
        self._logcat_chunks = list(logcat_chunks or [])

    def ensure_device(self, label: str) -> bool:
        self._ensure_count += 1
        self.ensure_labels.append(label)
        if self._offline_once_on == self._ensure_count or label in self._offline_on_labels:
            responses = [
                subprocess.CompletedProcess(["adb", "get-state"], 1, "", "error: device offline"),
                subprocess.CompletedProcess(["adb", "reconnect", "offline"], 0, "", ""),
                subprocess.CompletedProcess(["adb", "wait-for-device"], 0, "", ""),
                subprocess.CompletedProcess(["adb", "shell", "getprop", "sys.boot_completed"], 0, "0\r\n", ""),
                subprocess.CompletedProcess(["adb", "shell", "getprop", "sys.boot_completed"], 0, "1\r\n", ""),
                subprocess.CompletedProcess(
                    ["adb", "shell", "service", "check", "activity"], 0, "Service activity: found\n", ""
                ),
            ]
            seen = []

            def fake_run(cmd, **_kwargs):
                seen.append(cmd)
                return responses.pop(0)

            orig_run = self._run
            self._run = fake_run
            try:
                ok = super().ensure_device(label)
            finally:
                self._run = orig_run
            self.calls.extend(tuple(c) for c in seen)
            return ok
        return True

    def install_apk(self, apk_path: Path, *, force_queryable: bool = False) -> None:
        self.installed.append((apk_path, force_queryable))

    def resolve_services_apk(self) -> str:
        return "/data/app/androidx.test.services/base.apk"

    def force_stop(self, package_name: str) -> None:
        self.force_stopped.append(package_name)

    def run_instrument(
        self,
        remote_cmd: str,
        *,
        inactivity_timeout_s: float = runner.DEFAULT_INACTIVITY_TIMEOUT_S,
        max_run_seconds: float | None = None,
    ) -> tuple[runner.RunOutcome, int]:
        self.instrument_commands.append(remote_cmd)
        if " -e log true " in f" {remote_cmd} " and self._scripted_discovery is not None:
            lines, rc = self._scripted_discovery.pop(0)
            return runner.parse_instrumentation_stream(lines), rc
        if " -e log true " in f" {remote_cmd} ":
            # Default empty discovery when a test did not explicitly script discovery.
            return runner.parse_instrumentation_stream(["INSTRUMENTATION_CODE: -1\n"]), 0
        if self._logcat_file is not None and self._logcat_chunks:
            chunk = self._logcat_chunks.pop(0)
            with self._logcat_file.open("a", encoding="utf-8") as handle:
                handle.write(chunk)
        lines, rc = self._scripted_runs.pop(0)
        return runner.parse_instrumentation_stream(lines), rc


class ArgumentAssemblyTest(unittest.TestCase):
    def test_full_and_systemwebview_target_instrumentation(self):
        full_args = runner.build_orchestrator_args(
            flavor="Full",
            clear_package_data=True,
            timeout_msec=120000,
            extra_args=[("numShards", "8"), ("shardIndex", "3")],
        )
        self.assertIn(
            "io.github.mikespl187.vola.debug.test/dev.sk2andy.materialbrowser.VolaTestRunner",
            full_args,
        )
        self.assertEqual("androidx.test.orchestrator/.AndroidTestOrchestrator", full_args[-1])

        wv_args = runner.build_orchestrator_args(
            flavor="Systemwebview",
            clear_package_data=False,
            timeout_msec=120000,
        )
        self.assertIn(
            "io.github.mikespl187.vola.systemwebview.debug.test/dev.sk2andy.materialbrowser.VolaTestRunner",
            wv_args,
        )
        idx = wv_args.index("clearPackageData")
        self.assertEqual("false", wv_args[idx + 1])

    def test_discovery_args_target_runner_directly(self):
        args = runner.build_discovery_args(
            flavor="Full",
            extra_args=[("numShards", "8"), ("shardIndex", "6")],
        )
        self.assertEqual(
            [
                "am",
                "instrument",
                "-r",
                "-w",
                "-e",
                "log",
                "true",
                "-e",
                "numShards",
                "8",
                "-e",
                "shardIndex",
                "6",
                "io.github.mikespl187.vola.debug.test/dev.sk2andy.materialbrowser.VolaTestRunner",
            ],
            args,
        )

    def test_shard_and_filter_args(self):
        self.assertEqual(
            [("numShards", "8"), ("shardIndex", "2"), ("notClass", runner.DEFAULT_VIDEO_CLASS)],
            runner.shard_instrumentation_args("2", 8, video_shard=True),
        )
        self.assertEqual(
            [("class", runner.DEFAULT_VIDEO_CLASS)],
            runner.shard_instrumentation_args("video", 8, video_shard=True),
        )
        self.assertEqual(
            [("package", "dev.sk2andy.materialbrowser.ui")],
            runner.filter_instrumentation_args("dev.sk2andy.materialbrowser.ui"),
        )
        self.assertEqual(
            [("class", "dev.sk2andy.materialbrowser.ui.TabsTest#closesTab")],
            runner.filter_instrumentation_args("dev.sk2andy.materialbrowser.ui.TabsTest#closesTab"),
        )

    def test_shell_command_quotes_special_characters(self):
        args = runner.build_orchestrator_args(
            flavor="Full",
            clear_package_data=True,
            timeout_msec=120000,
            extra_args=[("class", "dev.sk2andy.FooTest$Inner#testMethod")],
        )
        cmd = runner.build_shell_command("/data/app/test-services.apk", args)
        self.assertIn("CLASSPATH=/data/app/test-services.apk app_process / ", cmd)
        self.assertIn("'dev.sk2andy.FooTest$Inner#testMethod'", cmd)

    def test_resume_targets_group_whole_classes_and_split_partial_or_screen_walk(self):
        discovered = [
            ("pkg.ClassA", "m1"),
            ("pkg.ClassA", "m2"),
            ("pkg.ClassB", "m1"),
            ("pkg.ClassB", "m2"),
            ("pkg.ClassC", "only"),
            ("dev.sk2andy.materialbrowser.audit.AppScreenWalkInstrumentedTest", "walk1"),
            ("dev.sk2andy.materialbrowser.audit.AppScreenWalkInstrumentedTest", "walk2"),
        ]
        completed = {("pkg.ClassA", "m1")}
        targets = runner.build_resume_targets(discovered, completed)
        self.assertEqual(
            [
                ("pkg.ClassA#m2", "pkg.ClassA#m2"),
                ("pkg.ClassB", "pkg.ClassB"),
                ("pkg.ClassC#only", "pkg.ClassC#only"),
                (
                    "dev.sk2andy.materialbrowser.audit.AppScreenWalkInstrumentedTest#walk1",
                    "dev.sk2andy.materialbrowser.audit.AppScreenWalkInstrumentedTest#walk1",
                ),
                (
                    "dev.sk2andy.materialbrowser.audit.AppScreenWalkInstrumentedTest#walk2",
                    "dev.sk2andy.materialbrowser.audit.AppScreenWalkInstrumentedTest#walk2",
                ),
            ],
            targets,
        )

    def test_resume_targets_allow_whole_class_false_never_collapses(self):
        discovered = [
            ("pkg.ClassA", "m1"),
            ("pkg.ClassA", "m2"),
            ("pkg.ClassB", "m1"),
            ("pkg.ClassB", "m2"),
        ]
        completed = {("pkg.ClassA", "m1")}
        targets = runner.build_resume_targets(discovered, completed, allow_whole_class=False)
        self.assertEqual(
            [
                ("pkg.ClassA#m2", "pkg.ClassA#m2"),
                ("pkg.ClassB#m1", "pkg.ClassB#m1"),
                ("pkg.ClassB#m2", "pkg.ClassB#m2"),
            ],
            targets,
        )


class StdinAndTimeoutTest(QuietTestCase):
    def test_adb_and_run_instrument_pass_stdin_devnull(self):
        run_kwargs = []
        popen_kwargs = []

        def fake_run(cmd, **kwargs):
            run_kwargs.append(kwargs)
            if cmd[-1] == "get-state":
                return subprocess.CompletedProcess(cmd, 0, "device\n", "")
            if cmd[-1] == "sys.boot_completed":
                return subprocess.CompletedProcess(cmd, 0, "1\n", "")
            if cmd[-2:] == ["check", "activity"]:
                return subprocess.CompletedProcess(cmd, 0, "Service activity: found\n", "")
            return subprocess.CompletedProcess(cmd, 0, "", "")

        def fake_popen(cmd, **kwargs):
            popen_kwargs.append(kwargs)
            return BlockingFakePopen(["INSTRUMENTATION_CODE: -1\n"], returncode=0, block=False)

        device = runner.AdbDevice(shard="0", runner=fake_run, popen=fake_popen)
        self.assertTrue(device.ensure_device("initial"))
        outcome, rc = device.run_instrument("am instrument -r -w foo")
        self.assertEqual(0, rc)
        self.assertEqual(-1, outcome.instrumentation_code)
        self.assertEqual(subprocess.DEVNULL, run_kwargs[0]["stdin"])
        self.assertEqual(subprocess.DEVNULL, popen_kwargs[0]["stdin"])

    def test_inactivity_timeout_kills_process_and_marks_inflight_test_failed(self):
        blocking_proc = BlockingFakePopen([
            "INSTRUMENTATION_STATUS: class=dev.sk2andy.VideoTest\n",
            "INSTRUMENTATION_STATUS: test=playsFirst\n",
            "INSTRUMENTATION_STATUS_CODE: 1\n",
            "INSTRUMENTATION_STATUS: class=dev.sk2andy.VideoTest\n",
            "INSTRUMENTATION_STATUS: test=playsFirst\n",
            "INSTRUMENTATION_STATUS_CODE: 0\n",
            "INSTRUMENTATION_STATUS: class=dev.sk2andy.VideoTest\n",
            "INSTRUMENTATION_STATUS: test=stallsSecond\n",
            "INSTRUMENTATION_STATUS_CODE: 1\n",
        ])

        device = runner.AdbDevice(
            shard="video",
            popen=lambda *args, **kwargs: blocking_proc,
        )
        outcome, _ = device.run_instrument("am instrument -r -w video", inactivity_timeout_s=0.05)

        self.assertTrue(blocking_proc.terminated)
        self.assertTrue(outcome.timed_out)
        self.assertIsNone(outcome.instrumentation_code)
        self.assertEqual(2, len(outcome.cases))
        self.assertEqual("passed", outcome.cases[0].outcome)
        self.assertEqual("stallsSecond", outcome.cases[1].method)
        self.assertEqual("failed", outcome.cases[1].outcome)
        self.assertIn("Instrumentation timed out or stalled", outcome.cases[1].message)

        with tempfile.TemporaryDirectory() as tmp:
            xml_path = Path(tmp) / "TEST-emulator.xml"
            runner.write_junit_xml(outcome.cases, xml_path)
            parsed = instrumented_summary.read_results(xml_path)
            self.assertEqual(["passed", "failed"], [r.outcome for r in parsed])

    def test_between_tests_stall_saves_completed_cases_and_allows_resume(self):
        blocking_proc = BlockingFakePopen([
            "INSTRUMENTATION_STATUS: class=dev.sk2andy.VideoTest\n",
            "INSTRUMENTATION_STATUS: test=testOne\n",
            "INSTRUMENTATION_STATUS_CODE: 1\n",
            "INSTRUMENTATION_STATUS: class=dev.sk2andy.VideoTest\n",
            "INSTRUMENTATION_STATUS: test=testOne\n",
            "INSTRUMENTATION_STATUS_CODE: 0\n",
        ])

        device = runner.AdbDevice(
            shard="video",
            popen=lambda *args, **kwargs: blocking_proc,
        )
        outcome, _ = device.run_instrument("am instrument -r -w video", inactivity_timeout_s=0.05)

        self.assertTrue(blocking_proc.terminated)
        self.assertTrue(outcome.timed_out)
        self.assertIsNone(outcome.instrumentation_code)
        self.assertEqual(1, len(outcome.cases))
        self.assertEqual("passed", outcome.cases[0].outcome)
        self.assertEqual("testOne", outcome.cases[0].method)


class StreamParsingAndXmlTest(unittest.TestCase):
    def test_parses_pass_fail_skip_assumption_and_writes_valid_xml(self):
        stream = [
            "INSTRUMENTATION_STATUS: class=dev.sk2andy.MenuTest\n",
            "INSTRUMENTATION_STATUS: test=opensMenu\n",
            "INSTRUMENTATION_STATUS_CODE: 1\n",
            "INSTRUMENTATION_STATUS: class=dev.sk2andy.MenuTest\n",
            "INSTRUMENTATION_STATUS: test=opensMenu\n",
            "INSTRUMENTATION_STATUS_CODE: 0\n",
            "INSTRUMENTATION_STATUS: class=dev.sk2andy.TabsTest\n",
            "INSTRUMENTATION_STATUS: test=closesTab\n",
            "INSTRUMENTATION_STATUS_CODE: 1\n",
            "INSTRUMENTATION_STATUS: class=dev.sk2andy.TabsTest\n",
            "INSTRUMENTATION_STATUS: stack=java.lang.AssertionError: Expected <1> tabs\x00\n",
            "\tat dev.sk2andy.TabsTest.closesTab(TabsTest.kt:42)\n",
            "INSTRUMENTATION_STATUS: stream=\n",
            "Error in closesTab\n",
            "INSTRUMENTATION_STATUS: test=closesTab\n",
            "INSTRUMENTATION_STATUS_CODE: -2\n",
            "INSTRUMENTATION_STATUS: class=dev.sk2andy.MenuTest\n",
            "INSTRUMENTATION_STATUS: test=ignoredTest\n",
            "INSTRUMENTATION_STATUS_CODE: -3\n",
            "INSTRUMENTATION_STATUS: class=dev.sk2andy.MenuTest\n",
            "INSTRUMENTATION_STATUS: test=tabletOnly\n",
            "INSTRUMENTATION_STATUS_CODE: -4\n",
            "INSTRUMENTATION_RESULT: stream=\n",
            "FAILURES!!!\n",
            "INSTRUMENTATION_CODE: -1\n",
        ]
        ticks = iter([10.0, 12.5, 13.0, 14.0, 14.2, 14.5])
        outcome = runner.parse_instrumentation_stream(stream, now_fn=lambda: next(ticks))
        self.assertEqual(4, len(outcome.cases))
        self.assertFalse(runner.did_run_fail_to_start(outcome, 0))

        with tempfile.TemporaryDirectory() as tmp:
            xml_path = Path(tmp) / "TEST-emulator.xml"
            runner.write_junit_xml(outcome.cases, xml_path)
            parsed = instrumented_summary.read_results(xml_path)
            self.assertEqual(
                ["passed", "failed", "skipped", "skipped"],
                [r.outcome for r in parsed],
            )
            self.assertIn("Expected <1> tabs", parsed[1].message)
            self.assertIn("TabsTest.kt:42", parsed[1].details)
            self.assertAlmostEqual(2.5, parsed[0].seconds, places=2)

    def test_clean_zero_test_run_vs_failed_launch(self):
        clean_empty = runner.parse_instrumentation_stream([
            "INSTRUMENTATION_RESULT: stream=\n",
            "OK (0 tests)\n",
            "INSTRUMENTATION_CODE: -1\n",
        ])
        self.assertFalse(runner.did_run_fail_to_start(clean_empty, 0))

        crashed_launch = runner.parse_instrumentation_stream([
            "INSTRUMENTATION_FAILED: Process crashed\n",
        ])
        self.assertTrue(runner.did_run_fail_to_start(crashed_launch, 1))

        short_msg_fail = runner.parse_instrumentation_stream([
            "INSTRUMENTATION_RESULT: shortMsg=Process crashed.\n",
            "INSTRUMENTATION_CODE: 0\n",
        ])
        self.assertTrue(runner.did_run_fail_to_start(short_msg_fail, 0))

        status_error_fail = runner.parse_instrumentation_stream([
            "INSTRUMENTATION_STATUS: Error=Unable to find instrumentation info for: ComponentInfo{...}\n",
            "INSTRUMENTATION_STATUS_CODE: -1\n",
            "INSTRUMENTATION_CODE: 0\n",
        ])
        self.assertIsNotNone(status_error_fail.runner_error)
        self.assertTrue(runner.did_run_fail_to_start(status_error_fail, 0))


class EnsureDeviceTest(QuietTestCase):
    def test_reconnects_and_waits_for_boot_when_offline(self):
        responses = [
            subprocess.CompletedProcess(["adb", "get-state"], 1, "", "error: device offline"),
            subprocess.CompletedProcess(["adb", "reconnect", "offline"], 0, "", ""),
            subprocess.CompletedProcess(["adb", "wait-for-device"], 0, "", ""),
            subprocess.CompletedProcess(["adb", "shell", "getprop", "sys.boot_completed"], 0, "0\n", ""),
            subprocess.CompletedProcess(["adb", "shell", "getprop", "sys.boot_completed"], 0, "1\r\n", ""),
            subprocess.CompletedProcess(["adb", "shell", "service", "check", "activity"], 0, "Service activity: found\n", ""),
        ]
        commands = []

        def fake_run(cmd, **_kwargs):
            commands.append(cmd)
            return responses.pop(0)

        device = runner.AdbDevice(
            shard="3",
            runner=fake_run,
            sleep_fn=lambda _: None,
            monotonic_fn=iter([0.0, 1.0, 2.0]).__next__,
        )
        self.assertTrue(device.ensure_device("shard 3 main run"))
        self.assertEqual(
            [
                ["adb", "get-state"],
                ["adb", "reconnect", "offline"],
                ["adb", "wait-for-device"],
                ["adb", "shell", "getprop", "sys.boot_completed"],
                ["adb", "shell", "getprop", "sys.boot_completed"],
                ["adb", "shell", "service", "check", "activity"],
            ],
            commands,
        )

    def test_waits_for_activity_service_when_system_server_restarts_with_adb_online(self):
        responses = [
            subprocess.CompletedProcess(["adb", "get-state"], 0, "device\n", ""),
            subprocess.CompletedProcess(["adb", "shell", "getprop", "sys.boot_completed"], 0, "1\n", ""),
            subprocess.CompletedProcess(["adb", "shell", "service", "check", "activity"], 0, "Service activity: not found\n", ""),
            # Poll loop iteration 1: boot_completed temporarily 0 during Zygote soft reboot
            subprocess.CompletedProcess(["adb", "shell", "getprop", "sys.boot_completed"], 0, "0\n", ""),
            # Poll loop iteration 2: boot_completed 1 and activity service is back
            subprocess.CompletedProcess(["adb", "shell", "getprop", "sys.boot_completed"], 0, "1\n", ""),
            subprocess.CompletedProcess(["adb", "shell", "service", "check", "activity"], 0, "Service activity: found\n", ""),
        ]
        commands = []
        sleeps = []

        def fake_run(cmd, **_kwargs):
            commands.append(cmd)
            return responses.pop(0)

        device = runner.AdbDevice(
            shard="video",
            runner=fake_run,
            sleep_fn=sleeps.append,
            monotonic_fn=iter([0.0, 1.0, 3.0]).__next__,
        )
        self.assertTrue(device.ensure_device("resuming incomplete shard"))
        self.assertNotIn(["adb", "reconnect", "offline"], commands)
        self.assertEqual([2.0], sleeps)


class LogcatExtractionTest(QuietTestCase):
    def test_matches_parameterized_method_names_and_rejects_other_classes(self):
        logcat = "\n".join([
            "10-06 10:00:00.000  100  100 I TestRunner: started: walk[0](pkg.OtherTest)",
            "10-06 10:00:00.100  100  100 E WrongClass: should not match",
            "10-06 10:00:00.200  100  100 I TestRunner: finished: walk[0](pkg.OtherTest)",
            "10-06 10:00:01.000  100  100 I TestRunner: started: walk[0](pkg.AppScreenWalkInstrumentedTest)",
            "10-06 10:00:01.100  100  100 E TargetClass: real failure trace",
            "10-06 10:00:01.200  100  100 I TestRunner: failed: walk[0](pkg.AppScreenWalkInstrumentedTest)",
        ])
        snippet = runner.extract_failure_logcat(
            logcat,
            "pkg.AppScreenWalkInstrumentedTest",
            "walk[0]",
        )
        self.assertIn("real failure trace", snippet)
        self.assertNotIn("should not match", snippet)

    def test_rejects_other_class_with_same_word_method_name(self):
        logcat = "\n".join([
            "10-06 10:00:00.000  100  100 I TestRunner: started: opensTab(pkg.OtherTest)",
            "10-06 10:00:00.100  100  100 E Other: wrong slice",
            "10-06 10:00:00.200  100  100 I TestRunner: finished: opensTab(pkg.OtherTest)",
            "10-06 10:00:01.000  100  100 I TestRunner: started: opensTab(pkg.TargetTest)",
            "10-06 10:00:01.100  100  100 E Target: right slice",
            "10-06 10:00:01.200  100  100 I TestRunner: finished: opensTab(pkg.TargetTest)",
        ])
        snippet = runner.extract_failure_logcat(logcat, "pkg.TargetTest", "opensTab")
        self.assertIn("right slice", snippet)
        self.assertNotIn("wrong slice", snippet)

    def test_prefers_last_started_entry_over_earlier_discovery_lines(self):
        logcat = "\n".join([
            "10-06 10:00:00.000  100  100 I TestRunner: started: playsVideo(pkg.VideoTest)",
            "10-06 10:00:00.001  100  100 I TestRunner: finished: playsVideo(pkg.VideoTest)",
            "10-06 10:00:05.000  200  200 I TestRunner: started: playsVideo(pkg.VideoTest)",
            "10-06 10:00:06.000  200  200 F DEBUG   : Fatal signal 11 (SIGSEGV) in libxul.so",
            "10-06 10:00:07.000  200  200 I TestRunner: failed: playsVideo(pkg.VideoTest)",
        ])
        snippet = runner.extract_failure_logcat(logcat, "pkg.VideoTest", "playsVideo")
        self.assertIn("Fatal signal 11 (SIGSEGV)", snippet)


class InstallApkTest(QuietTestCase):
    def test_install_apk_retries_transient_failures_and_succeeds(self):
        sleeps = []
        commands = []
        responses = [
            subprocess.CompletedProcess(
                ["adb", "install"], 1, "Performing Streamed Install", "adb: failed to install"
            ),
            subprocess.CompletedProcess(["adb", "get-state"], 0, "device\n", ""),
            subprocess.CompletedProcess(["adb", "shell", "getprop", "sys.boot_completed"], 0, "1\n", ""),
            subprocess.CompletedProcess(["adb", "shell", "service", "check", "activity"], 0, "Service activity: found\n", ""),
            subprocess.CompletedProcess(
                ["adb", "install"], 1, "", "cmd: Can't find service: package"
            ),
            subprocess.CompletedProcess(["adb", "get-state"], 0, "device\n", ""),
            subprocess.CompletedProcess(["adb", "shell", "getprop", "sys.boot_completed"], 0, "1\n", ""),
            subprocess.CompletedProcess(["adb", "shell", "service", "check", "activity"], 0, "Service activity: found\n", ""),
            subprocess.CompletedProcess(["adb", "install"], 0, "Success\n", ""),
        ]

        def fake_run(cmd, **_kwargs):
            commands.append(cmd)
            return responses.pop(0)

        device = runner.AdbDevice(
            shard="4",
            runner=fake_run,
            sleep_fn=sleeps.append,
        )
        device.install_apk(Path("/tmp/orchestrator-1.6.1.apk"), force_queryable=True)
        self.assertEqual([5.0, 5.0], sleeps)
        self.assertEqual(
            [
                ["adb", "install", "--force-queryable", "-r", "-t", "/tmp/orchestrator-1.6.1.apk"],
                ["adb", "get-state"],
                ["adb", "shell", "getprop", "sys.boot_completed"],
                ["adb", "shell", "service", "check", "activity"],
                ["adb", "install", "--force-queryable", "-r", "-t", "/tmp/orchestrator-1.6.1.apk"],
                ["adb", "get-state"],
                ["adb", "shell", "getprop", "sys.boot_completed"],
                ["adb", "shell", "service", "check", "activity"],
                ["adb", "install", "--force-queryable", "-r", "-t", "/tmp/orchestrator-1.6.1.apk"],
            ],
            commands,
        )

    def test_install_apk_raises_after_exhausting_max_attempts(self):
        sleeps = []
        responses = [
            subprocess.CompletedProcess(["adb", "install"], 1, "", "failed 1"),
            subprocess.CompletedProcess(["adb", "get-state"], 0, "device\n", ""),
            subprocess.CompletedProcess(["adb", "shell", "getprop", "sys.boot_completed"], 0, "1\n", ""),
            subprocess.CompletedProcess(["adb", "shell", "service", "check", "activity"], 0, "Service activity: found\n", ""),
            subprocess.CompletedProcess(["adb", "install"], 1, "", "failed 2"),
            subprocess.CompletedProcess(["adb", "get-state"], 0, "device\n", ""),
            subprocess.CompletedProcess(["adb", "shell", "getprop", "sys.boot_completed"], 0, "1\n", ""),
            subprocess.CompletedProcess(["adb", "shell", "service", "check", "activity"], 0, "Service activity: found\n", ""),
            subprocess.CompletedProcess(["adb", "install"], 1, "", "failed 3"),
        ]

        device = runner.AdbDevice(
            shard="4",
            runner=lambda *_a, **_kw: responses.pop(0),
            sleep_fn=sleeps.append,
        )
        with self.assertRaises(RuntimeError) as ctx:
            device.install_apk(Path("/tmp/orchestrator-1.6.1.apk"), max_attempts=3)
        self.assertIn("failed 3", str(ctx.exception))
        self.assertEqual([5.0, 5.0], sleeps)


class ShardEndToEndTest(QuietTestCase):
    def _create_apks(self, root: Path, *, with_diagnostics: bool = True) -> Path:
        apks = root / "apks"
        (apks / "orchestrator").mkdir(parents=True)
        (apks / "orchestrator" / "orchestrator-1.6.1.apk").write_bytes(b"orch")
        (apks / "orchestrator" / "test-services-1.6.0.apk").write_bytes(b"svc")
        (apks / "normal").mkdir(parents=True)
        (apks / "normal" / "app-debug.apk").write_bytes(b"app")
        (apks / "normal" / "app-debug-androidTest.apk").write_bytes(b"test")
        if with_diagnostics:
            (apks / "diagnostics").mkdir(parents=True)
            (apks / "diagnostics" / "app-debug.apk").write_bytes(b"diag-app")
            (apks / "diagnostics" / "app-debug-androidTest.apk").write_bytes(b"diag-test")
        return apks

    @staticmethod
    def _status_pass(cls: str, method: str) -> list[str]:
        return [
            f"INSTRUMENTATION_STATUS: class={cls}\n",
            f"INSTRUMENTATION_STATUS: test={method}\n",
            "INSTRUMENTATION_STATUS_CODE: 1\n",
            f"INSTRUMENTATION_STATUS: class={cls}\n",
            f"INSTRUMENTATION_STATUS: test={method}\n",
            "INSTRUMENTATION_STATUS_CODE: 0\n",
            "INSTRUMENTATION_CODE: -1\n",
        ]

    @staticmethod
    def _status_fail(cls: str, method: str, msg: str) -> list[str]:
        return [
            f"INSTRUMENTATION_STATUS: class={cls}\n",
            f"INSTRUMENTATION_STATUS: test={method}\n",
            "INSTRUMENTATION_STATUS_CODE: 1\n",
            f"INSTRUMENTATION_STATUS: class={cls}\n",
            f"INSTRUMENTATION_STATUS: stack=java.lang.AssertionError: {msg}\n",
            f"\tat {cls}.{method}(Test.kt:10)\n",
            f"INSTRUMENTATION_STATUS: test={method}\n",
            "INSTRUMENTATION_STATUS_CODE: -2\n",
            "INSTRUMENTATION_CODE: -1\n",
        ]

    def test_shard_0_runs_ensure_before_first_retry_and_extension_phases(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            apks = self._create_apks(root, with_diagnostics=False)
            out_dir = root / "shard-0"
            logcat = root / "logcat.txt"
            baseline = root / "baseline.txt"
            baseline.write_text("dev.sk2andy.KnownFailTest#failsKnown\n", encoding="utf-8")

            main_stream = (
                self._status_fail("dev.sk2andy.FlakyTest", "flakyCase", "boom")[:-1]
                + self._status_fail("dev.sk2andy.KnownFailTest", "failsKnown", "known")[:-1]
                + ["INSTRUMENTATION_CODE: -1\n"]
            )
            rerun_stream = self._status_pass("dev.sk2andy.FlakyTest", "flakyCase")
            phase_one = self._status_pass(
                f"{runner.EXTENSION_PERSISTENCE_PREFIX}PhaseOneInstrumentedTest", "installs"
            )
            phase_two = self._status_pass(
                f"{runner.EXTENSION_PERSISTENCE_PREFIX}PhaseTwoInstrumentedTest", "persists"
            )

            logcat_chunks = [
                (
                    "10-06 05:20:00.000  1234  1234 I TestRunner: started: flakyCase(dev.sk2andy.FlakyTest)\n"
                    "10-06 05:20:01.000  1234  1240 E AndroidRuntime: FATAL EXCEPTION: main\n"
                    "10-06 05:20:02.000  1234  1240 E TestRunner: failed: flakyCase(dev.sk2andy.FlakyTest)\n"
                    "10-06 05:20:03.000  1234  1234 I TestRunner: run finished: 2 tests, 2 failed, 0 ignored\n"
                ),
                "10-06 05:20:10.000  1234  1234 I TestRunner: run finished: 1 tests, 0 failed, 0 ignored\n",
                "10-06 05:20:20.000  1234  1234 I TestRunner: run finished: 1 tests, 0 failed, 0 ignored\n",
                "10-06 05:20:30.000  1234  1234 I TestRunner: run finished: 1 tests, 0 failed, 0 ignored\n",
            ]

            device = FakeAdbDevice(
                shard="0",
                scripted_runs=[
                    (main_stream, 0),
                    (rerun_stream, 0),
                    (phase_one, 0),
                    (phase_two, 0),
                ],
                offline_on_labels={"shard 0 main run"},
                logcat_file=logcat,
                logcat_chunks=logcat_chunks,
            )

            rc = runner.run_shard(
                apks_dir=apks,
                out_dir=out_dir,
                shard="0",
                shards=8,
                flavor="Full",
                filter_str="",
                video_shard=True,
                video_class=runner.DEFAULT_VIDEO_CLASS,
                baseline_path=baseline,
                rerun_limit=15,
                logcat_file=logcat,
                timeout_msec=120000,
                device=device,
            )
            self.assertEqual(0, rc)
            self.assertEqual(
                [
                    "initial APK install",
                    "discover shard 0 main run",
                    "shard 0 main run",
                    "the rerun of dev.sk2andy.FlakyTest#flakyCase",
                    "extension phase One",
                    "extension phase Two",
                ],
                device.ensure_labels,
            )
            self.assertIn(["adb", "reconnect", "offline"], [list(c) for c in device.calls])
            self.assertEqual(
                [
                    "io.github.mikespl187.vola.debug",
                    "io.github.mikespl187.vola.debug",
                ],
                device.force_stopped,
            )
            # Extension phases keep clearPackageData=false.
            self.assertIn("clearPackageData false", device.instrument_commands[3])
            self.assertIn("clearPackageData false", device.instrument_commands[4])
            with gzip.open(out_dir / "logcat.txt.gz", "wt", encoding="utf-8") as gz:
                gz.write(logcat.read_text(encoding="utf-8"))
            summary = instrumented_summary.collect([str(out_dir)])
            lines, status = instrumented_summary.render(
                summary, instrumented_summary.read_baseline(baseline)
            )
            self.assertEqual(0, status)
            text = "\n".join(lines)
            self.assertIn("Flaky — failed, then passed on the rerun (1)", text)
            self.assertIn("FATAL EXCEPTION: main", text)

    def test_discovery_and_resume_after_partial_adb_drop(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            apks = self._create_apks(root, with_diagnostics=False)
            out_dir = root / "shard-6"

            discovered_stream = (
                self._status_pass("pkg.ClassA", "m1")[:-1]
                + self._status_pass("pkg.ClassA", "m2")[:-1]
                + self._status_pass("pkg.ClassB", "m1")[:-1]
                + self._status_pass("pkg.ClassB", "m2")[:-1]
                + ["INSTRUMENTATION_CODE: -1\n"]
            )
            # Main run completes only 1 of 4 tests and drops without INSTRUMENTATION_CODE.
            truncated_main = self._status_pass("pkg.ClassA", "m1")[:-1]
            # Sharded resume must run ClassA#m2, ClassB#m1, ClassB#m2 individually (never bare ClassB).
            resume_a2 = self._status_pass("pkg.ClassA", "m2")
            resume_b1 = self._status_pass("pkg.ClassB", "m1")
            resume_b2 = self._status_pass("pkg.ClassB", "m2")

            device = FakeAdbDevice(
                shard="6",
                scripted_discovery=[(discovered_stream, 0)],
                scripted_runs=[
                    (truncated_main, 255),
                    (resume_a2, 0),
                    (resume_b1, 0),
                    (resume_b2, 0),
                ],
                offline_on_labels={"resuming incomplete shard"},
            )

            rc = runner.run_shard(
                apks_dir=apks,
                out_dir=out_dir,
                shard="6",
                shards=8,
                flavor="Full",
                filter_str="",
                video_shard=True,
                video_class=runner.DEFAULT_VIDEO_CLASS,
                baseline_path=None,
                rerun_limit=15,
                logcat_file=None,
                timeout_msec=120000,
                device=device,
            )
            self.assertEqual(0, rc)
            self.assertIn("resuming incomplete shard", device.ensure_labels)
            self.assertIn(["adb", "reconnect", "offline"], [list(c) for c in device.calls])
            resume_cmds = device.instrument_commands[2:]
            self.assertEqual(3, len(resume_cmds))
            self.assertIn("pkg.ClassA#m2", resume_cmds[0])
            self.assertIn("pkg.ClassB#m1", resume_cmds[1])
            self.assertIn("pkg.ClassB#m2", resume_cmds[2])
            self.assertFalse(any(" -e class pkg.ClassB " in f" {cmd} " for cmd in resume_cmds))
            parsed = instrumented_summary.read_results(
                out_dir / "results" / "1" / "TEST-emulator.xml"
            )
            self.assertEqual(
                [
                    ("pkg.ClassA", "m1"),
                    ("pkg.ClassA", "m2"),
                    ("pkg.ClassB", "m1"),
                    ("pkg.ClassB", "m2"),
                ],
                [(r.class_name, r.method) for r in parsed],
            )

    def test_transient_resume_start_failure_recovers_after_ensure_device(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            apks = self._create_apks(root, with_diagnostics=False)
            out_dir = root / "shard-4"

            discovered_stream = (
                self._status_pass("pkg.ClassA", "m1")[:-1]
                + self._status_pass("pkg.ClassA", "m2")[:-1]
                + ["INSTRUMENTATION_CODE: -1\n"]
            )
            truncated_main = self._status_pass("pkg.ClassA", "m1")[:-1]
            transient_fail = (["INSTRUMENTATION_FAILED: device offline\n"], 1)
            recovered_a2 = self._status_pass("pkg.ClassA", "m2")

            device = FakeAdbDevice(
                shard="4",
                scripted_discovery=[(discovered_stream, 0)],
                scripted_runs=[
                    (truncated_main, 255),
                    transient_fail,
                    (recovered_a2, 0),
                ],
            )
            rc = runner.run_shard(
                apks_dir=apks,
                out_dir=out_dir,
                shard="4",
                shards=8,
                flavor="Full",
                filter_str="",
                video_shard=True,
                video_class=runner.DEFAULT_VIDEO_CLASS,
                baseline_path=None,
                rerun_limit=15,
                logcat_file=None,
                timeout_msec=120000,
                device=device,
            )
            self.assertEqual(0, rc)
            self.assertEqual(2, device.ensure_labels.count("resuming incomplete shard"))
            parsed = instrumented_summary.read_results(
                out_dir / "results" / "1" / "TEST-emulator.xml"
            )
            self.assertEqual(
                [("pkg.ClassA", "m1"), ("pkg.ClassA", "m2")],
                [(r.class_name, r.method) for r in parsed],
            )

    def test_persistent_resume_start_failure_stops_after_retry_limit(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            apks = self._create_apks(root, with_diagnostics=False)
            out_dir = root / "shard-4"

            discovered_stream = (
                self._status_pass("pkg.ClassA", "m1")[:-1]
                + self._status_pass("pkg.ClassA", "m2")[:-1]
                + ["INSTRUMENTATION_CODE: -1\n"]
            )
            truncated_main = self._status_pass("pkg.ClassA", "m1")[:-1]
            persistent_fail = (["INSTRUMENTATION_FAILED: device offline\n"], 1)

            device = FakeAdbDevice(
                shard="4",
                scripted_discovery=[(discovered_stream, 0)],
                scripted_runs=[
                    (truncated_main, 255),
                    persistent_fail,
                    persistent_fail,
                    persistent_fail,
                ],
            )
            rc = runner.run_shard(
                apks_dir=apks,
                out_dir=out_dir,
                shard="4",
                shards=8,
                flavor="Full",
                filter_str="",
                video_shard=True,
                video_class=runner.DEFAULT_VIDEO_CLASS,
                baseline_path=None,
                rerun_limit=15,
                logcat_file=None,
                timeout_msec=120000,
                device=device,
            )
            self.assertEqual(1, rc)
            self.assertEqual(3, device.ensure_labels.count("resuming incomplete shard"))

    def test_partial_drop_without_discovery_writes_partial_xml_and_fails_shard(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            apks = self._create_apks(root, with_diagnostics=False)
            out_dir = root / "shard-7"

            # Discovery fails to return any tests; main run produces 2 tests and drops (no code).
            truncated_main = (
                self._status_pass("pkg.ClassA", "m1")[:-1]
                + self._status_pass("pkg.ClassA", "m2")[:-1]
            )
            device = FakeAdbDevice(
                shard="7",
                scripted_discovery=[(["INSTRUMENTATION_FAILED: offline\n"], 1)],
                scripted_runs=[(truncated_main, 1)],
            )
            rc = runner.run_shard(
                apks_dir=apks,
                out_dir=out_dir,
                shard="7",
                shards=8,
                flavor="Full",
                filter_str="",
                video_shard=True,
                video_class=runner.DEFAULT_VIDEO_CLASS,
                baseline_path=None,
                rerun_limit=15,
                logcat_file=None,
                timeout_msec=120000,
                device=device,
            )
            self.assertEqual(1, rc)
            parsed = instrumented_summary.read_results(
                out_dir / "results" / "1" / "TEST-emulator.xml"
            )
            self.assertEqual(2, len(parsed))

    def test_shard_1_installs_diagnostics_apks_and_runs_extra_classes(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            apks = self._create_apks(root, with_diagnostics=True)
            out_dir = root / "shard-1"

            device = FakeAdbDevice(
                shard="1",
                scripted_runs=[
                    (self._status_pass("dev.sk2andy.NormalTest", "ok"), 0),
                    (
                        self._status_pass(
                            "dev.sk2andy.materialbrowser.browser.gecko.GeckoDomDiagnosticsInstrumentedTest",
                            "probesDom",
                        ),
                        0,
                    ),
                    (
                        self._status_pass(
                            "dev.sk2andy.materialbrowser.browser.gecko.GeckoPerformanceDiagnosticsInstrumentedTest",
                            "probesPerf",
                        ),
                        0,
                    ),
                ],
            )
            rc = runner.run_shard(
                apks_dir=apks,
                out_dir=out_dir,
                shard="1",
                shards=8,
                flavor="Full",
                filter_str="",
                video_shard=True,
                video_class=runner.DEFAULT_VIDEO_CLASS,
                baseline_path=None,
                rerun_limit=15,
                logcat_file=None,
                timeout_msec=120000,
                device=device,
            )
            self.assertEqual(0, rc)
            self.assertEqual(6, len(device.installed))
            self.assertEqual(apks / "diagnostics" / "app-debug.apk", device.installed[4][0])
            self.assertEqual(apks / "diagnostics" / "app-debug-androidTest.apk", device.installed[5][0])
            self.assertTrue((out_dir / "extra-runs" / "diagnostics-GeckoDomDiagnostics" / "TEST-emulator.xml").is_file())
            self.assertTrue((out_dir / "extra-runs" / "diagnostics-GeckoPerformanceDiagnostics" / "TEST-emulator.xml").is_file())

    def test_returns_nonzero_when_instrumentation_fails_to_start(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            apks = self._create_apks(root, with_diagnostics=False)
            out_dir = root / "shard-2"
            device = FakeAdbDevice(
                shard="2",
                scripted_runs=[(["INSTRUMENTATION_FAILED: unable to find runner\n"], 1)],
            )
            rc = runner.run_shard(
                apks_dir=apks,
                out_dir=out_dir,
                shard="2",
                shards=8,
                flavor="Systemwebview",
                filter_str="",
                video_shard=False,
                video_class=runner.DEFAULT_VIDEO_CLASS,
                baseline_path=None,
                rerun_limit=15,
                logcat_file=None,
                timeout_msec=120000,
                device=device,
            )
            self.assertEqual(1, rc)
            self.assertEqual([], list((out_dir / "results").rglob("*.xml")))

    def test_returns_nonzero_on_instrumentation_status_error_with_zero_exit(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            apks = self._create_apks(root, with_diagnostics=False)
            out_dir = root / "shard-2"
            device = FakeAdbDevice(
                shard="2",
                scripted_runs=[
                    (
                        [
                            "INSTRUMENTATION_STATUS: Error=Unable to find instrumentation target package\n",
                            "INSTRUMENTATION_STATUS_CODE: -1\n",
                            "INSTRUMENTATION_CODE: 0\n",
                        ],
                        0,
                    )
                ],
            )
            rc = runner.run_shard(
                apks_dir=apks,
                out_dir=out_dir,
                shard="2",
                shards=8,
                flavor="Full",
                filter_str="",
                video_shard=False,
                video_class=runner.DEFAULT_VIDEO_CLASS,
                baseline_path=None,
                rerun_limit=15,
                logcat_file=None,
                timeout_msec=120000,
                device=device,
            )
            self.assertEqual(1, rc)
            self.assertEqual([], list((out_dir / "results").rglob("*.xml")))

    def test_whitespace_filter_matches_workflow_and_skips_diagnostics(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            apks = self._create_apks(root, with_diagnostics=False)
            out_dir = root / "shard-1"
            device = FakeAdbDevice(
                shard="1",
                scripted_runs=[(self._status_pass("dev.sk2andy.NormalTest", "ok"), 0)],
            )
            rc = runner.run_shard(
                apks_dir=apks,
                out_dir=out_dir,
                shard="1",
                shards=8,
                flavor="Full",
                filter_str=" ",
                video_shard=False,
                video_class=runner.DEFAULT_VIDEO_CLASS,
                baseline_path=None,
                rerun_limit=15,
                logcat_file=None,
                timeout_msec=120000,
                device=device,
            )
            self.assertEqual(0, rc)
            self.assertFalse((out_dir / "extra-runs").exists())

    def test_resume_does_not_loop_when_whole_class_returns_zero_tests_after_prior_split(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            apks = self._create_apks(root, with_diagnostics=False)
            out_dir = root / "shard-video"

            discovered_stream = (
                self._status_pass("pkg.ClassA", "m1")[:-1]
                + self._status_pass("pkg.ClassA", "m2")[:-1]
                + self._status_pass("pkg.ClassB", "b1")[:-1]
                + self._status_pass("pkg.ClassB", "b2")[:-1]
                + ["INSTRUMENTATION_CODE: -1\n"]
            )
            truncated_main = ([], 255)
            resume_a_drop = (self._status_pass("pkg.ClassA", "m1")[:-1], 255)
            resume_a2_ok = (self._status_pass("pkg.ClassA", "m2"), 0)
            zero_tests_clean = (
                ["INSTRUMENTATION_RESULT: stream=\n", "OK (0 tests)\n", "INSTRUMENTATION_CODE: -1\n"],
                0,
            )

            test_case = self

            class BoundedDevice(FakeAdbDevice):
                def run_instrument(self, remote_cmd: str, **kwargs):
                    if len(self.instrument_commands) >= 10:
                        test_case.fail(
                            f"Infinite resume loop detected after {len(self.instrument_commands)} runs: {remote_cmd}"
                        )
                    return super().run_instrument(remote_cmd, **kwargs)

            device = BoundedDevice(
                shard="video",
                scripted_discovery=[(discovered_stream, 0)],
                scripted_runs=[
                    truncated_main,
                    resume_a_drop,
                    resume_a2_ok,
                    *[zero_tests_clean for _ in range(10)],
                ],
            )
            rc = runner.run_shard(
                apks_dir=apks,
                out_dir=out_dir,
                shard="video",
                shards=8,
                flavor="Full",
                filter_str="",
                video_shard=True,
                video_class="pkg.ClassA",
                baseline_path=None,
                rerun_limit=15,
                logcat_file=None,
                timeout_msec=120000,
                device=device,
            )
            self.assertEqual(1, rc)
            self.assertLessEqual(len(device.instrument_commands), 6)

    def test_multi_filter_fails_closed_when_one_entry_fails_to_start_with_code_zero(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            apks = self._create_apks(root, with_diagnostics=False)
            out_dir = root / "shard-2"
            device = FakeAdbDevice(
                shard="2",
                scripted_runs=[
                    (self._status_pass("pkg.FirstTest", "ok"), 0),
                    (
                        [
                            "INSTRUMENTATION_STATUS: Error=Unable to find instrumentation target package\n",
                            "INSTRUMENTATION_STATUS_CODE: -1\n",
                            "INSTRUMENTATION_CODE: 0\n",
                        ],
                        0,
                    ),
                ],
            )
            rc = runner.run_shard(
                apks_dir=apks,
                out_dir=out_dir,
                shard="2",
                shards=8,
                flavor="Full",
                filter_str="pkg.FirstTest,pkg.BrokenTest",
                video_shard=False,
                video_class=runner.DEFAULT_VIDEO_CLASS,
                baseline_path=None,
                rerun_limit=15,
                logcat_file=None,
                timeout_msec=120000,
                device=device,
            )
            self.assertEqual(1, rc)

    def test_shard_0_fails_closed_when_extension_phase_fails_to_start(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            apks = self._create_apks(root, with_diagnostics=False)
            out_dir = root / "shard-0"
            device = FakeAdbDevice(
                shard="0",
                scripted_runs=[
                    (self._status_pass("pkg.NormalTest", "ok"), 0),
                    (["INSTRUMENTATION_FAILED: Process crashed\n"], 1),
                    (self._status_pass("pkg.PhaseTwo", "ok"), 0),
                ],
            )
            rc = runner.run_shard(
                apks_dir=apks,
                out_dir=out_dir,
                shard="0",
                shards=8,
                flavor="Full",
                filter_str="",
                video_shard=False,
                video_class=runner.DEFAULT_VIDEO_CLASS,
                baseline_path=None,
                rerun_limit=15,
                logcat_file=None,
                timeout_msec=120000,
                device=device,
            )
            self.assertEqual(1, rc)

    def test_shard_1_fails_closed_when_diagnostics_skipped_for_budget(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            apks = self._create_apks(root, with_diagnostics=True)
            out_dir = root / "shard-1"

            clock_values = iter([0.0, 1.0, 1.0, 2000.0, 2000.0, 2000.0])

            class BudgetExhaustedDevice(FakeAdbDevice):
                def __init__(self, **kwargs):
                    super().__init__(**kwargs)
                    self._monotonic = lambda: next(clock_values, 2000.0)

            device = BudgetExhaustedDevice(
                shard="1",
                scripted_runs=[(self._status_pass("pkg.NormalTest", "ok"), 0)],
            )
            rc = runner.run_shard(
                apks_dir=apks,
                out_dir=out_dir,
                shard="1",
                shards=8,
                flavor="Full",
                filter_str="",
                video_shard=False,
                video_class=runner.DEFAULT_VIDEO_CLASS,
                baseline_path=None,
                rerun_limit=15,
                logcat_file=None,
                timeout_msec=120000,
                device=device,
                total_budget_seconds=100.0,
            )
            self.assertEqual(1, rc)


if __name__ == "__main__":
    unittest.main(buffer=True)

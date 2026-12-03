#!/usr/bin/env python3
"""Tests for capture_screenshots.py: import safety and state restoration."""

import sys
import tempfile
import unittest
from pathlib import Path
from unittest import mock

sys.path.insert(0, str(Path(__file__).resolve().parent))
import capture_screenshots as shots  # noqa: E402


class CaptureScreenshotsTest(unittest.TestCase):
    def test_module_imports_without_cli_args_and_has_no_dead_ui_v5_toggle(self):
        self.assertFalse(hasattr(shots, "set_ui_v5"))
        with tempfile.TemporaryDirectory() as tmp:
            out = Path(tmp) / "shots"
            shots.configure("io.github.mikespl187.vola.debug", out)
            self.assertEqual("io.github.mikespl187.vola.debug", shots.PACKAGE)
            self.assertTrue(out.is_dir())
            self.assertTrue((Path(tmp) / "ui-dumps").is_dir())

    def test_run_v5_tours_restores_light_mode_on_failure(self):
        calls = []

        def fake_adb(*args, **kwargs):
            calls.append(args)
            return b""

        with (
            mock.patch.object(shots, "adb", side_effect=fake_adb),
            mock.patch.object(shots, "launch", side_effect=RuntimeError("boom")),
        ):
            shots.PACKAGE = "io.github.mikespl187.vola.debug"
            with self.assertRaises(RuntimeError):
                shots.run_v5_tours()

        self.assertEqual(("shell", "cmd", "uimode", "night", "no"), calls[-1])
        self.assertFalse(any("vola_ui_v5.xml" in " ".join(c) for c in calls))

    def test_accessibility_pass_restores_font_scale_on_failure(self):
        calls = []

        def fake_adb(*args, **kwargs):
            calls.append(args)
            return b""

        with (
            mock.patch.object(shots, "adb", side_effect=fake_adb),
            mock.patch.object(shots, "launch", side_effect=RuntimeError("boom")),
        ):
            shots.PACKAGE = "io.github.mikespl187.vola.debug"
            with self.assertRaises(RuntimeError):
                shots.accessibility_pass()

        self.assertIn(("shell", "settings", "put", "system", "font_scale", "2.0"), calls)
        self.assertEqual(("shell", "settings", "put", "system", "font_scale", "1.0"), calls[-1])


if __name__ == "__main__":
    unittest.main()

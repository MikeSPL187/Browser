#!/usr/bin/env python3
"""Tests for scripts/workspace-icons/generate.py: commit pin, path sanitization, label validation."""

import importlib.util
import re
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
GEN_PATH = ROOT / "scripts/workspace-icons/generate.py"


def load_generator():
    spec = importlib.util.spec_from_file_location("workspace_icons_generate", GEN_PATH)
    module = importlib.util.module_from_spec(spec)
    assert spec.loader is not None
    spec.loader.exec_module(module)
    return module


class WorkspaceIconsGenerateTest(unittest.TestCase):
    def setUp(self):
        self.gen = load_generator()

    def test_url_pins_immutable_commit_sha_not_master(self):
        self.assertNotIn("/master/", self.gen.URL)
        self.assertRegex(self.gen.MATERIAL_ICONS_COMMIT, re.compile(r"^[0-9a-f]{40}$"))
        self.assertIn(self.gen.MATERIAL_ICONS_COMMIT, self.gen.URL)

    def test_validate_path_data_rejects_injection_characters(self):
        good = "m354-287 126-76 126 77-33-144 111-96.5Z"
        self.assertEqual(good, self.gen.validate_path_data("star", good))
        for bad in (
            "M0 0 ${evil()}",
            'M0 0" + hack',
            "M0 0\\n",
            "M0 0\nL10 10",
            "M0 0\rL10 10",
            "M0 0<script>",
        ):
            with self.subTest(bad=bad):
                with self.assertRaises(SystemExit):
                    self.gen.validate_path_data("star", bad)

    def test_escape_android_string_handles_xml_and_android_quotes(self):
        self.assertEqual(r"A &amp; B\'s \"C\" &lt;1&gt;", self.gen.escape_android_string('A & B\'s "C" <1>'))
        self.assertEqual(r"\@home", self.gen.escape_android_string("@home"))
        self.assertEqual(r"\?help", self.gen.escape_android_string("?help"))

    def test_parse_labels_rejects_malformed_rows_and_missing_icons(self):
        with self.assertRaises(SystemExit):
            self.gen.parse_labels("star\tStar\n", {"star"})
        with self.assertRaises(SystemExit):
            self.gen.parse_labels("star\tStar\tЗвезда\n", {"star", "home"})
        parsed = self.gen.parse_labels("star\tStar\tЗвезда\n", {"star"})
        self.assertEqual({"star": ("Star", "Звезда")}, parsed)

    def test_repo_labels_tsv_passes_validation(self):
        icons = [
            line.split()[0]
            for line in self.gen.ICONS.read_text(encoding="utf-8").splitlines()
            if line.strip()
        ]
        parsed = self.gen.parse_labels(self.gen.LABELS.read_text(encoding="utf-8"), set(icons))
        self.assertTrue(set(icons) <= set(parsed))

    def test_template_uses_thread_safe_lazy_vectors_not_unsynchronized_mutable_map(self):
        self.assertNotIn("mutableMapOf", self.gen.TEMPLATE)
        self.assertIn("private val vectors: Map<String, Lazy<ImageVector>> by lazy", self.gen.TEMPLATE)


if __name__ == "__main__":
    unittest.main()

#!/usr/bin/env python3
"""Checks that every translated Android string resource matches its English source.

Lint already reports missing translations; this adds the checks lint cannot do reliably for
Russian: identical format placeholders, safe apostrophes and quotes, and complete
one/few/many/other plural forms. It also catches a name defined twice, which only fails much
later, in the resource merge of the Gradle build.
"""

import re
import sys
import unittest
from collections import Counter
from pathlib import Path
from xml.etree import ElementTree

RES = Path(__file__).resolve().parent.parent / "app/src/main/res"
LOCALES = {"ru": ("one", "few", "many", "other")}
PLACEHOLDER = re.compile(r"%(?:\d+\$)?[-#+ 0,(]*\d*(?:\.\d+)?[sdfxXc%]")


def inner_text(element):
    text = element.text or ""
    for child in element:
        text += ElementTree.tostring(child, encoding="unicode")
    return text


def load(directory):
    strings, plurals = {}, {}
    for path in sorted(directory.glob("*.xml")):
        root = ElementTree.parse(path).getroot()
        for element in root:
            name = element.get("name")
            if element.get("translatable") == "false":
                continue
            if element.tag == "string":
                strings[name] = inner_text(element)
            elif element.tag == "plurals":
                plurals[name] = {item.get("quantity"): inner_text(item) for item in element}
    return strings, plurals


def duplicate_names(directory):
    """Resource names defined more than once among the directory's files, per resource type."""
    seen = Counter()
    for path in sorted(directory.glob("*.xml")):
        for element in ElementTree.parse(path).getroot():
            name = element.get("name")
            if name is not None:
                seen[(element.tag, name)] += 1
    return sorted(f"{tag} {name}" for (tag, name), count in seen.items() if count > 1)


class DuplicateNamesTest(unittest.TestCase):
    def test_no_name_is_defined_twice(self):
        for directory in [RES / "values", *(RES / f"values-{locale}" for locale in LOCALES)]:
            with self.subTest(directory=directory.name):
                self.assertEqual([], duplicate_names(directory))

    def test_a_twin_is_found(self):
        import tempfile

        with tempfile.TemporaryDirectory() as temporary:
            directory = Path(temporary)
            (directory / "strings.xml").write_text(
                '<resources><string name="a">A</string><string name="b">B</string>'
                '<string name="a">A again</string><plurals name="a"><item quantity="other">A</item></plurals>'
                "</resources>",
                encoding="utf-8",
            )
            self.assertEqual(["string a"], duplicate_names(directory))


class TranslationTest(unittest.TestCase):
    def setUp(self):
        self.strings, self.plurals = load(RES / "values")

    def test_locales(self):
        for locale, quantities in LOCALES.items():
            with self.subTest(locale=locale):
                self.check_locale(locale, quantities)

    def check_locale(self, locale, quantities):
        strings, plurals = load(RES / f"values-{locale}")
        problems = self.validate_locale_maps(strings, plurals, quantities)
        self.assertEqual([], problems, f"values-{locale}: " + "\n".join(problems))

    def validate_locale_maps(self, strings, plurals, quantities):
        problems = []
        problems += [f"missing string {name}" for name in self.strings.keys() - strings.keys()]
        problems += [f"unknown string {name}" for name in strings.keys() - self.strings.keys()]
        problems += [f"missing plurals {name}" for name in self.plurals.keys() - plurals.keys()]
        problems += [f"unknown plurals {name}" for name in plurals.keys() - self.plurals.keys()]
        for name, source in self.strings.items():
            if name in strings:
                problems += self.compare(name, source, strings[name])
        for name, source in self.plurals.items():
            translated = plurals.get(name, {})
            missing = [quantity for quantity in quantities if quantity not in translated]
            if missing:
                problems.append(f"plurals {name} lacks {missing}")
            for quantity, value in translated.items():
                problems += self.compare(f"{name}#{quantity}", source["other"], value)
        return problems

    def test_catches_plural_placeholder_mismatch_in_one_few_many_and_unknown_plurals(self):
        strings, plurals = load(RES / "values-ru")
        sample_name = next(
            name for name, items in self.plurals.items() if PLACEHOLDER.search(items["other"])
        )
        broken_plurals = {k: dict(v) for k, v in plurals.items()}
        broken_plurals[sample_name]["few"] = "без подстановки"
        broken_plurals["orphaned_plural_name"] = {"one": "1", "few": "2", "many": "5", "other": "0"}
        problems = self.validate_locale_maps(strings, broken_plurals, LOCALES["ru"])
        self.assertIn(f"{sample_name}#few: placeholders differ", problems)
        self.assertIn("unknown plurals orphaned_plural_name", problems)

    def compare(self, name, source, translated):
        problems = self.check_escaping(name, translated)
        if Counter(PLACEHOLDER.findall(source)) != Counter(PLACEHOLDER.findall(translated)):
            problems.append(f"{name}: placeholders differ")
        return problems

    @staticmethod
    def check_escaping(name, value):
        problems = []
        if re.search(r"(?<!\\)'", value):
            problems.append(f"{name}: unescaped apostrophe")
        if re.search(r'(?<!\\)"', value):
            problems.append(f"{name}: unescaped double quote")
        if value.startswith(("@", "?")):
            problems.append(f"{name}: starts with a resource reference character")
        return problems


if __name__ == "__main__":
    sys.exit(0 if unittest.main(exit=False).result.wasSuccessful() else 1)

#!/usr/bin/env python3
"""Tests for memory_budget.py: reading `dumpsys meminfo` and the memory budgets."""

import json
import sys
import tempfile
import unittest
from contextlib import redirect_stdout
from io import StringIO
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import memory_budget  # noqa: E402

PACKAGE = "io.github.mikespl187.vola.benchmark"
MEMINFO = f"""\
Applications Memory Usage (in Kilobytes):
Uptime: 123 Realtime: 123

Total PSS by process:
    210,000K: {PACKAGE} (pid 4100 / activities)
    150,500K: {PACKAGE}:tab0 (pid 4200)
     40,250K: {PACKAGE}:gpu (pid 4300)
    120,000K: com.android.systemui (pid 900)
     30,000K: {PACKAGE}.other (pid 5000)

Total PSS by OOM adjustment:
    999,999K: {PACKAGE} (pid 4100 / activities)
"""


class MemoryBudgetTest(unittest.TestCase):
    def test_sums_every_process_of_the_package_only(self):
        self.assertEqual(memory_budget.process_pss_kb(MEMINFO, PACKAGE), 400_750)

    def test_no_section_means_nothing(self):
        self.assertEqual(memory_budget.process_pss_kb("nothing here", PACKAGE), 0)

    def test_rounds_are_combined_by_median(self):
        with tempfile.TemporaryDirectory() as directory:
            paths = [Path(directory) / f"{index}.json" for index in range(3)]
            # The third round is the spike seen on #400 (747.8 against 647.7): the median ignores it.
            for path, browser, tab in zip(paths, (650.0, 660.0, 750.0), (2.0, -1.0, -21.0)):
                path.write_text(json.dumps({"browser_mb": browser, "per_tab_mb": tab}))
            self.assertEqual(memory_budget.combined([*paths, Path(directory) / "absent.json"]),
                             {"browser_mb": 660.0, "per_tab_mb": -1.0})
            self.assertEqual(memory_budget.combined([Path(directory) / "absent.json"]), {})

    def test_within_budget_passes(self):
        _, errors, warnings = memory_budget.compare({"browser_mb": 660, "per_tab_mb": 1},
                                                    {"browser_mb": 695, "per_tab_mb": 2}, approved=False)
        self.assertEqual((errors, warnings), ([], []))

    def test_browser_regression_only_warns_unless_enforced(self):
        base, head = {"browser_mb": 660, "per_tab_mb": 1}, {"browser_mb": 760, "per_tab_mb": 1}
        _, errors, warnings = memory_budget.compare(base, head, approved=False)
        self.assertEqual((errors, warnings), ([], ["browser with one page, MB went from 660.0 to 760.0"]))

    def test_enforced_regression_fails_unless_approved(self):
        base, head = {"browser_mb": 660, "per_tab_mb": 1}, {"browser_mb": 760, "per_tab_mb": 1}
        _, errors, _ = memory_budget.compare(base, head, approved=False, enforce=True)
        self.assertEqual(errors, ["browser with one page, MB went from 660.0 to 760.0"])
        self.assertEqual(memory_budget.compare(base, head, approved=True, enforce=True)[1], [])

    def test_noise_seen_in_calibration_is_not_a_regression(self):
        # #403 touched tests only and moved the browser by +74.9 MB on two rounds a build; the
        # threshold needs both the ratio and the absolute growth, so 10 % of a 300 MB browser is not enough.
        _, errors, warnings = memory_budget.compare({"browser_mb": 300, "per_tab_mb": 1},
                                                    {"browser_mb": 339, "per_tab_mb": 1}, approved=False,
                                                    enforce=True)
        self.assertEqual((errors, warnings), ([], []))

    def test_what_a_tab_adds_is_reported_but_never_flagged(self):
        # #400: -9.9 against 1.3 MB per tab flagged the old budget, though the tab's number is noise.
        lines, errors, warnings = memory_budget.compare({"browser_mb": 660, "per_tab_mb": -9.9},
                                                        {"browser_mb": 660, "per_tab_mb": 40.0},
                                                        approved=False, enforce=True)
        self.assertEqual((errors, warnings), ([], []))
        self.assertIn("| each further tab, MB | ≤ 40 | -9.9 | 40.0 | +49.9 |", lines)

    def test_missing_pull_request_result_fails(self):
        _, errors, _ = memory_budget.compare({"browser_mb": 200, "per_tab_mb": 30}, {}, approved=True)
        self.assertEqual(len(errors), 2)

    def test_missing_base_result_fails_closed(self):
        lines, errors, warnings = memory_budget.compare({}, {"browser_mb": 550.0, "per_tab_mb": 12.0},
                                                        approved=True, enforce=True)
        self.assertEqual(warnings, [])
        self.assertEqual(errors, [
            "no browser with one page, MB result for the base build",
            "no each further tab, MB result for the base build",
        ])
        self.assertIn("| browser with one page, MB | ≤ 250 | — | 550.0 | — |", lines)

    def test_compare_command_fails_when_base_files_do_not_exist(self):
        with tempfile.TemporaryDirectory() as directory:
            head = Path(directory) / "head.json"
            head.write_text(json.dumps({"browser_mb": 201.0, "per_tab_mb": 30.5}))
            output = StringIO()
            with redirect_stdout(output):
                status = memory_budget.main([
                    "compare", "--base", str(Path(directory) / "missing.json"),
                    "--head", str(head), "--enforce",
                ])
            self.assertEqual(status, 1)
            self.assertIn("no browser with one page, MB result for the base build", output.getvalue())

    def test_the_first_ci_run_does_not_fail(self):
        # Base 737 / 938 MB with negative growth per tab: noise the gate must not fail on yet.
        base = {"browser_mb": 838.0, "per_tab_mb": -12.7}
        head = {"browser_mb": 747.4, "per_tab_mb": -2.8}
        lines, errors, warnings = memory_budget.compare(base, head, approved=False)
        self.assertEqual((errors, warnings), ([], []))
        self.assertTrue(any(line.startswith("A regression only warns") for line in lines))

    def test_compare_command_prints_targets(self):
        with tempfile.TemporaryDirectory() as directory:
            base, head = Path(directory) / "base.json", Path(directory) / "head.json"
            base.write_text(json.dumps({"browser_mb": 200.0, "per_tab_mb": 30.0}))
            head.write_text(json.dumps({"browser_mb": 201.0, "per_tab_mb": 30.5}))
            output = StringIO()
            with redirect_stdout(output):
                status = memory_budget.main(["compare", "--base", str(base), "--head", str(head)])
            self.assertEqual(status, 0)
            self.assertIn("| browser with one page, MB | ≤ 250 | 200.0 | 201.0 | +1.0 |", output.getvalue())


    def test_lists_each_process_with_its_pid(self):
        self.assertEqual(
            memory_budget.package_processes(MEMINFO, PACKAGE),
            [(PACKAGE, 4100, 210_000), (f"{PACKAGE}:tab0", 4200, 150_500), (f"{PACKAGE}:gpu", 4300, 40_250)],
        )

    def test_reads_the_app_summary_of_one_process(self):
        process = """\
** MEMINFO in pid 4100 [io.github.mikespl187.vola.benchmark] **
                   Pss  Private  Private
 App Summary
                       Pss(KB)                        Rss(KB)
                        ------                         ------
           Java Heap:    24,512                          40,000
         Native Heap:    61,204                          63,000
                Code:    48,000                          90,000
               Stack:     1,200                           1,200
            Graphics:    30,720                          30,720
       Private Other:     5,000
              System:    39,364
             Unknown:                                    12,000

           TOTAL PSS:   210,000            TOTAL RSS:   250,000
"""
        self.assertEqual(memory_budget.app_summary_kb(process), {
            "Java Heap": 24_512, "Native Heap": 61_204, "Code": 48_000, "Stack": 1_200,
            "Graphics": 30_720, "Private Other": 5_000, "System": 39_364,
        })

    def test_breakdown_is_printed_for_the_median_round_biggest_process_first(self):
        with tempfile.TemporaryDirectory() as directory:
            def round_(name, browser, main_pss):
                path = Path(directory, name)
                path.write_text(json.dumps({"browser_mb": browser, "per_tab_mb": 0.0, "processes": [
                    {"process": ":tab0", "pss_mb": 100.0, "summary_mb": {"Java Heap": 20.0}},
                    {"process": "main", "pss_mb": main_pss, "summary_mb": {"Native Heap": 60.0}},
                ]}))
                return path

            rounds = [round_("a.json", 500.0, 300.0), round_("b.json", 400.0, 250.0), round_("c.json", 600.0, 350.0)]
            lines = memory_budget.breakdown_lines({}, memory_budget.median_round(rounds))
        text = "\n".join(lines)
        self.assertIn("What one page is made of — This PR", text)
        self.assertNotIn("— Base", text)
        self.assertLess(text.index("| main | 300.0"), text.index("| :tab0 | 100.0"))

    def test_reads_the_detailed_categories_above_the_app_summary(self):
        process = """\
** MEMINFO in pid 4100 [io.github.mikespl187.vola.benchmark] **
                   Pss  Private  Private  SwapPss      Rss     Heap     Heap     Heap
                 Total    Dirty    Clean    Dirty    Total     Size    Alloc     Free
                ------   ------   ------   ------   ------   ------   ------   ------
  Native Heap    18944    18900        0        0    20000    30000    25000     5000
       Ashmem     2048     2048        0        0     2100
   Other mmap   122880   120000      100        0   130000
     .so mmap    40960     1000    20000        0    90000
      Unknown    81920    81900        0        0    82000
        TOTAL   266752   223848    20100        0   324100    30000    25000     5000

 App Summary
                       Pss(KB)                        Rss(KB)
             Unknown:                                    12,000
"""
        self.assertEqual(memory_budget.categories_kb(process), {
            "Native Heap": 18_944, "Ashmem": 2_048, "Other mmap": 122_880, ".so mmap": 40_960, "Unknown": 81_920,
        })

    def test_categories_pair_gecko_processes_by_rank_not_by_number(self):
        def round_(tab_names, other_mmap):
            return {"processes": [
                {"process": "main", "pss_mb": 380.0, "categories_mb": {"Other mmap": other_mmap, "Ashmem": 0.4}},
                {"process": tab_names[0], "pss_mb": 80.0, "categories_mb": {"Unknown": 40.0}},
                {"process": tab_names[1], "pss_mb": 50.0, "categories_mb": {"Unknown": 20.0}},
            ]}

        lines = memory_budget.category_lines(round_([":tab_7", ":tab_3"], 100.0), round_([":tab_2", ":tab_9"], 120.0))
        self.assertIn("| main | Other mmap | 100.0 | 120.0 |", lines)
        self.assertIn("| :tab_2 | Unknown | 40.0 | 40.0 |", lines)
        self.assertIn("| :tab_9 | Unknown | 20.0 | 20.0 |", lines)
        self.assertFalse(any("Ashmem" in line for line in lines))
        self.assertEqual(memory_budget.category_lines({}, {"processes": [{"process": "main", "pss_mb": 1.0}]}), [])

    def test_measure_rejects_non_positive_tabs(self):
        with self.assertRaises(ValueError):
            memory_budget.measure(PACKAGE, "http://127.0.0.1:8080/", 0)
        with self.assertRaises(ValueError):
            memory_budget.measure(PACKAGE, "http://127.0.0.1:8080/", -2)

if __name__ == "__main__":
    unittest.main()

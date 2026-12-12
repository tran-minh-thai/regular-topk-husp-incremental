# SPDX-License-Identifier: MIT
"""Tests of tools/selector_path_cost.py on decisions written here, with values derived by hand."""

import pathlib
import sys
import unittest

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import selector_path_cost as spc  # noqa: E402


def decision(reexpand, ns, unchanged, touched):
    return {"reexpand": reexpand, "path_ns": str(ns), "path_unchanged_reads": str(unchanged),
            "path_touched_reads": str(touched)}


class RunRow(unittest.TestCase):

    def test_time_per_read_sums_every_read_of_each_path(self):
        rows = [decision("true", 1000, 80, 20), decision("true", 500, 50, 0),
                decision("false", 3000, 90, 10), decision("false", 600, 20, 0)]
        row = spc.run_row(rows)
        # re-expansion: 1500 ns over 150 reads = 10; per candidate: 3600 ns over 120 reads = 30; ratio 3
        self.assertEqual((2, 1500, 150, "10.000"), (row["reexpand_decisions"], row["reexpand_ns"],
                                                    row["reexpand_reads"], row["reexpand_ns_per_read"]))
        self.assertEqual((2, 3600, 120, "30.000"), (row["per_candidate_decisions"], row["per_candidate_ns"],
                                                    row["per_candidate_reads"], row["per_candidate_ns_per_read"]))
        self.assertEqual("3.0000", row["ratio_per_candidate_over_reexpand"])

    def test_the_line_over_decisions_splits_fixed_from_marginal_cost(self):
        # re-expansion: ns = 500 + 2 * reads; per candidate: ns = 100 + 8 * reads; marginal ratio 4
        rows = [decision("true", 500 + 2 * r, r, 0) for r in (100, 200, 400)]
        rows += [decision("false", 100 + 8 * r, r - 10, 10) for r in (50, 70, 90)]
        row = spc.run_row(rows)
        self.assertEqual(("2.000", "500.0", "8.000", "100.0", "4.0000"),
                         (row["reexpand_marginal_ns_per_read"], row["reexpand_fixed_ns_per_decision"],
                          row["per_candidate_marginal_ns_per_read"], row["per_candidate_fixed_ns_per_decision"],
                          row["marginal_ratio_per_candidate_over_reexpand"]))
        self.assertEqual("1.0000", row["reexpand_pearson_r"])

    def test_a_path_never_taken_has_no_value_and_no_ratio(self):
        row = spc.run_row([decision("true", 100, 10, 0)])
        self.assertEqual(("", ""), (row["per_candidate_ns_per_read"], row["ratio_per_candidate_over_reexpand"]))
        self.assertEqual(0, row["per_candidate_decisions"])


class CellRow(unittest.TestCase):

    def test_medians_over_runs_skip_empty_values(self):
        runs = [{"reexpand_ns_per_read": "10", "per_candidate_ns_per_read": "30", "ratio_per_candidate_over_reexpand": "3"},
                {"reexpand_ns_per_read": "20", "per_candidate_ns_per_read": "", "ratio_per_candidate_over_reexpand": ""},
                {"reexpand_ns_per_read": "40", "per_candidate_ns_per_read": "20", "ratio_per_candidate_over_reexpand": "0.5"},
                {"reexpand_ns_per_read": "10", "per_candidate_ns_per_read": "10", "ratio_per_candidate_over_reexpand": "1"}]
        for r, m in zip(runs, ("4", "", "2", "8")):
            r.update({"reexpand_marginal_ns_per_read": "1", "per_candidate_marginal_ns_per_read": m,
                      "reexpand_fixed_ns_per_decision": "100", "per_candidate_fixed_ns_per_decision": "10",
                      "marginal_ratio_per_candidate_over_reexpand": m})
        row = spc.cell_row(("D", "s", "10", "5"), runs)
        # marginal ratios 4, 2, 8 (one run empty): median 4, where the mean would be 4.67
        self.assertEqual(("4.0000", "2.0000", "8.0000"), (row["marginal_ratio_median"], row["marginal_ratio_min"],
                                                         row["marginal_ratio_max"]))
        self.assertEqual("100.000", row["reexpand_fixed_ns_per_decision_median"])
        self.assertEqual(4, row["runs"])
        self.assertEqual("15.000", row["reexpand_ns_per_read_median"])
        self.assertEqual("20.000", row["per_candidate_ns_per_read_median"])
        # ratios 3, 0.5, 1: median 1, where the mean would be 1.5
        self.assertEqual(("1.0000", "0.5000", "3.0000"), (row["ratio_median"], row["ratio_min"], row["ratio_max"]))


if __name__ == "__main__":
    unittest.main()

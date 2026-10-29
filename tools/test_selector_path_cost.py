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
        row = spc.cell_row(("D", "s", "10", "5"), runs)
        self.assertEqual(4, row["runs"])
        self.assertEqual("15.000", row["reexpand_ns_per_read_median"])
        self.assertEqual("20.000", row["per_candidate_ns_per_read_median"])
        # ratios 3, 0.5, 1: median 1, where the mean would be 1.5
        self.assertEqual(("1.0000", "0.5000", "3.0000"), (row["ratio_median"], row["ratio_min"], row["ratio_max"]))


if __name__ == "__main__":
    unittest.main()

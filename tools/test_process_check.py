# SPDX-License-Identifier: MIT
"""Tests of process_check: the registered rule on ratios built for each verdict, and the refusals."""

import pathlib
import sys
import unittest

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import process_check as pc  # noqa: E402


def rows(ratios, status="OK", differing="0"):
    out = []
    for p, r in enumerate(ratios, 1):
        for arm, t in ((pc.GATED, r), (pc.T3, 1.0)):
            out.append({"dataset": "D", "split": "s", "k": "1", "rho": "2", "arm": arm, "status": status,
                        "rounds_differing": differing, "update_s_median": str(t), "note": f"x arm={arm} process={p}"})
    return out


class Rule(unittest.TestCase):
    def test_cost(self):
        self.assertEqual(pc.verdict([1.05, 1.06, 1.04, 1.07, 1.01]), "cost")

    def test_cost_needs_four_processes(self):
        self.assertEqual(pc.verdict([1.05, 1.06, 1.04, 1.02, 1.01]), "open")

    def test_process_by_median(self):
        self.assertEqual(pc.verdict([1.00, 1.01, 1.02, 1.08, 1.03]), "process")

    def test_process_by_both_sides(self):
        self.assertEqual(pc.verdict([0.90, 0.95, 1.04, 1.05, 1.06]), "process")

    def test_open_below_the_band(self):
        self.assertEqual(pc.verdict([0.90, 0.91, 0.92, 0.93, 1.01]), "open")

    def test_ratio_is_gated_over_t3_paired_by_process(self):
        out, problems = pc.evaluate(rows([1.05, 1.06, 1.04, 1.07, 1.01]))
        self.assertEqual(problems, [])
        self.assertEqual(out[0]["ratios"], "1.050 1.060 1.040 1.070 1.010")
        self.assertEqual(out[0]["verdict"], "cost")

    def test_missing_run_unfinished_run_and_differing_round_are_problems(self):
        self.assertEqual(len(pc.evaluate(rows([1.0] * 5)[:-1])[1]), 1)
        self.assertGreater(len(pc.evaluate(rows([1.0] * 5, status="DNF_TIME"))[1]), 0)
        self.assertGreater(len(pc.evaluate(rows([1.0] * 5, differing="1"))[1]), 0)


if __name__ == "__main__":
    unittest.main()

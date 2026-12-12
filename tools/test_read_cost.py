# SPDX-License-Identifier: MIT
"""Tests of tools/read_cost.py on rounds written here, with the fitted values derived by hand."""

import pathlib
import sys
import unittest

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import read_cost as rc  # noqa: E402


def invariant(reads, statuses=None):
    statuses = statuses or ["OK"] * len(reads)
    # a quarter of the reads are of touched sequences, the rest of unchanged ones
    return [{"round": str(r), "status": s, "sequence_visits": str(v), "ldb_visits": str(v // 4),
             "ndb_visits": str(v - v // 4)} for r, (v, s) in enumerate(zip(reads, statuses))]


def timing(reps):
    """reps: one list of (status, ms) per repetition, indexed by round."""
    return [{"round": str(r), "status": s, "round_ms": str(ms)} for rounds in reps for r, (s, ms) in enumerate(rounds)]


class FittedRounds(unittest.TestCase):

    def test_round_zero_and_unfinished_rounds_are_left_out_and_times_are_medians(self):
        inv = invariant([9_000_000, 1_000_000, 2_000_000, 3_000_000, 4_000_000], ["OK", "OK", "OK", "DNF_TIME", "OK"])
        tim = timing([[("OK", 999), ("OK", 10), ("OK", 50), ("OK", 1), ("OK", 70)],
                      [("OK", 999), ("OK", 30), ("OK", 40), ("OK", 1), ("DNF_TIME", 1)],
                      [("OK", 999), ("OK", 80), ("OK", 60), ("OK", 1), ("DNF_TIME", 1)]])
        # round 1: median of 10, 30, 80 is 30 (the mean, 40, would differ); round 3 did not finish in the
        # invariant file; round 4 finished in one repetition only, median of [70]
        self.assertEqual([(1, 1_000_000, 30.0, 250_000, 750_000), (2, 2_000_000, 50.0, 500_000, 1_500_000),
                          (4, 4_000_000, 70.0, 1_000_000, 3_000_000)], rc.fitted_rounds(inv, tim))


class Fit(unittest.TestCase):

    def test_an_exact_line(self):
        # t = 5 + 30 v (v in millions): slope 30 ms per million reads, intercept 5 ms, r = 1
        points = [(1, 1_000_000, 35.0), (2, 2_000_000, 65.0), (3, 4_000_000, 125.0)]
        slope, intercept, r = rc.fit(points)
        self.assertAlmostEqual(30.0, slope, places=9)
        self.assertAlmostEqual(5.0, intercept, places=9)
        self.assertAlmostEqual(1.0, r, places=9)

    def test_too_few_rounds_or_constant_reads_give_no_line(self):
        self.assertIsNone(rc.fit([(1, 1, 1.0), (2, 2, 2.0)]))
        self.assertIsNone(rc.fit([(1, 5, 1.0), (2, 5, 2.0), (3, 5, 3.0)]))


class TwoKinds(unittest.TestCase):

    def test_an_exact_plane(self):
        # t = 7 + 100 touched + 20 unchanged (millions): four rounds that separate the two kinds
        rows = [(1, 0.0, 1.0), (2, 1.0, 0.0), (3, 1.0, 1.0), (4, 2.0, 3.0)]
        points = [(r, int((a + b) * 1e6), 7 + 100 * a + 20 * b, int(a * 1e6), int(b * 1e6)) for r, a, b in rows]
        c0, touched, unchanged = rc.fit_two_kinds(points)
        self.assertAlmostEqual(7.0, c0, places=6)
        self.assertAlmostEqual(100.0, touched, places=6)
        self.assertAlmostEqual(20.0, unchanged, places=6)

    def test_proportional_kinds_or_three_rounds_give_no_plane(self):
        proportional = [(r, 4 * r, 10.0 * r, r, 3 * r) for r in range(1, 6)]
        self.assertIsNone(rc.fit_two_kinds(proportional))
        # three rounds that separate the kinds (reads in millions, so the system is well conditioned): a plane of
        # three parameters fits any three rounds exactly, so it must not be reported
        m = 1_000_000
        three = [(1, m, 1.0, m, 0), (2, m, 2.0, 0, m), (3, 3 * m, 3.0, m, 2 * m)]
        self.assertIsNotNone(rc.solve3([[1, 1, 0], [1, 0, 1], [1, 1, 2]], [1.0, 2.0, 3.0]), "the three rounds are solvable")
        self.assertIsNone(rc.fit_two_kinds(three))


class Cell(unittest.TestCase):

    def test_ratios_cover_only_rounds_both_arms_finished(self):
        t3 = [(1, 1_000_000, 35.0), (2, 2_000_000, 65.0), (3, 4_000_000, 125.0)]
        remine = [(1, 4_000_000, 40.0), (2, 4_000_000, 40.0), (4, 4_000_000, 1000.0)]
        row = rc.cell_row(("D", "s", "10", "5"), t3, remine, rc.fit(t3), (10.0, 0.0, 1.0))
        # common rounds 1 and 2: reads 3M / 8M, time 80 / 100; slope 30 / 10; intercept 5 over mean T3 time 75
        self.assertEqual(2, row["rounds_fitted"])
        self.assertEqual("0.3750", row["reads_ratio_t3_remine"])
        self.assertEqual("0.800", row["time_ratio_remine_t3"])
        self.assertEqual("3.000", row["slope_ratio_t3_remine"])
        self.assertEqual("0.067", row["t3_intercept_share"])


if __name__ == "__main__":
    unittest.main()

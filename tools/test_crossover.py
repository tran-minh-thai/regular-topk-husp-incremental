# SPDX-License-Identifier: MIT
"""Tests of tools/crossover.py on hand-built records; every expected value is worked out in the test."""

import csv
import pathlib
import sys
import tempfile
import unittest

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import crossover  # noqa: E402


def write(path, header, rows):
    path.parent.mkdir(parents=True, exist_ok=True)
    with open(path, "w", newline="") as f:
        w = csv.writer(f)
        w.writerow(header)
        w.writerows(rows)


class RecordedCell(unittest.TestCase):
    """One cell: 4 sequences then one added per round; round r touches L_r sequences; times in ms."""

    def build(self, touched, t3, t1):
        tmp = pathlib.Path(tempfile.mkdtemp())
        inv, tim = tmp / "inv", tmp / "tim"
        head = ["dataset", "split", "k", "rho", "arm", "round", "status", "sequences", "batch_customers"]
        for arm, times, run in (("T3", t3, "20261001T000001"), ("T1", t1, "20261001T000002")):
            rows = [["D", "new-K9", 10, 20, arm, r, "OK", 4 + r, 4 if r == 0 else touched[r - 1]]
                    for r in range(len(touched) + 1)]
            write(inv / run / f"D__new-K9__k10__rho20__{arm}.csv", head, rows)
            trows = [[rep, r, "OK", times[r - 1] if r else 1.0] for rep in (1, 2) for r in range(len(touched) + 1)]
            write(tim / run / f"D__new-K9__k10__rho20__{arm}.csv", ["rep", "round", "status", "round_ms"], trows)
        return inv, tim

    def test_fraction_uses_the_sequences_after_the_batch(self):
        # Round 1: 1 touched of 4 + 1 = 5 sequences: 0.2, not 1 / 4.
        inv, tim = self.build([1, 1, 1], [1.0, 1.0, 1.0], [2.0, 2.0, 2.0])
        cells = crossover.collect(inv, tim)
        points = crossover.round_points(cells[("D", "new-K9", 10, 20)])
        self.assertAlmostEqual(0.2, points[0][1])
        self.assertAlmostEqual(2.0, points[0][4], msg="ratio is T1 over T3")

    def test_crossover_is_the_lowest_bin_from_which_mining_is_faster(self):
        # Sequences after the batch: 5, 6, 7, 8, 9, 10.
        touched = [1, 1, 1, 4, 5, 6]
        # fractions: 0.2, 0.167, 0.143, 0.5, 0.556, 0.6  -> bins [0.2,0.5):1  [0.1,0.2):2  [0.5,1.0]:3
        t3 = [1.0, 1.0, 1.0, 4.0, 4.0, 4.0]
        t1 = [2.0, 2.0, 2.0, 2.0, 2.0, 2.0]   # ratios 2, 2, 2, 0.5, 0.5, 0.5
        inv, tim = self.build(touched, t3, t1)
        pts = crossover.round_points(crossover.collect(inv, tim)[("D", "new-K9", 10, 20)])
        bins, edge, qualifier = crossover.crossover(pts)
        # Only [0.5, 1.0] holds 3 rounds; it is the smallest counted bin, so 'at or below 0.5'.
        self.assertEqual(0.5, edge)
        self.assertEqual("at or below", qualifier)

    def test_no_crossover_when_updating_wins_everywhere(self):
        pts = [(r, 0.03, 1.0, 3.0, 3.0) for r in range(1, 7)]
        self.assertEqual((None, "none"), crossover.crossover(pts)[1:])

    def test_a_faster_bin_below_a_slower_one_is_not_the_crossover(self):
        # bin [0.02, 0.05): ratio 0.8 (mining faster), bin [0.05, 0.1): ratio 1.5, bin [0.2, 0.5): ratio 0.5.
        pts = ([(r, 0.03, 1.0, 0.8, 0.8) for r in range(3)] + [(r, 0.07, 1.0, 1.5, 1.5) for r in range(3)]
               + [(r, 0.3, 1.0, 0.5, 0.5) for r in range(3)])
        bins, edge, qualifier = crossover.crossover(pts)
        self.assertEqual(0.2, edge)
        self.assertEqual("from", qualifier)

    def test_bins_with_fewer_than_three_rounds_do_not_count(self):
        pts = [(1, 0.03, 1.0, 3.0, 3.0), (2, 0.03, 1.0, 3.0, 3.0), (3, 0.3, 1.0, 0.5, 0.5),
               (4, 0.3, 1.0, 0.5, 0.5), (5, 0.3, 1.0, 0.5, 0.5)]
        bins, edge, qualifier = crossover.crossover(pts)
        self.assertEqual(0.2, edge)
        self.assertEqual("at or below", qualifier)


if __name__ == "__main__":
    unittest.main()

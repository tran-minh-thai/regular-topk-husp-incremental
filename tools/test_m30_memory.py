# SPDX-License-Identifier: MIT
"""Tests of the plan of m30_memory: three arms on fifteen cells, each finished in the final campaign."""

import pathlib
import sys
import unittest

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import ablation_counts  # noqa: E402
import m19_timing  # noqa: E402
import m30_memory as m  # noqa: E402


class Plan(unittest.TestCase):
    def test_every_cell_and_arm_once(self):
        plan = m.plan()
        self.assertEqual(len(plan), 15 * 3)
        self.assertEqual(len({n for n, _, _ in plan}), len(plan))
        self.assertEqual({a for _, _, a in plan}, {"remine", "T3", ablation_counts.METHOD})

    def test_cells_are_the_nine_at_k_10_and_six_at_k_1000(self):
        cells = m.cells()
        self.assertEqual(cells[:9], ablation_counts.cells())
        self.assertEqual({c[2] for c in cells[9:]}, {1000})
        self.assertEqual(len(cells[9:]), 6)
        small = {c[0]: c for c in cells[:9]}
        for dataset, split, _, rho in cells[9:]:
            self.assertEqual((split, rho), (small[dataset][1], small[dataset][3]))

    def test_every_cell_has_a_reference(self):
        for c in m.cells():
            self.assertIsNotNone(m19_timing.campaign_reference(c), c)

    def test_the_run_asks_for_the_retained_heap_and_one_repetition(self):
        source = pathlib.Path(m.__file__).read_text(encoding="utf-8")
        self.assertIn('"--retained-heap"', source)
        self.assertIn('"--reps", "1"', source)
        self.assertNotIn("--warmup-rounds", source)


if __name__ == "__main__":
    unittest.main()

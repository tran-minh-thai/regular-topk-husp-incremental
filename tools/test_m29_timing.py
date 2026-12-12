# SPDX-License-Identifier: MIT
"""Tests of the plan of m29_timing: every arm once in every cell, the method first, cells shortest first."""

import pathlib
import sys
import unittest

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import ablation_counts  # noqa: E402
import campaign  # noqa: E402
import m19_timing  # noqa: E402
import m29_timing as m  # noqa: E402


class Plan(unittest.TestCase):
    def test_every_cell_and_arm_once(self):
        plan = m.plan()
        self.assertEqual(len(plan), 9 * 8)
        self.assertEqual(len({n for n, _, _ in plan}), len(plan))
        self.assertEqual({c for _, c, _ in plan}, set(ablation_counts.cells()))
        self.assertEqual({a for _, _, a in plan},
                         {ablation_counts.METHOD} | {f"{ablation_counts.METHOD}-{s}" for s in ablation_counts.SUFFIXES})

    def test_arms_of_a_cell_are_adjacent_and_the_method_is_first(self):
        plan = m.plan()
        for i in range(0, len(plan), len(m.ARMS)):
            block = plan[i:i + len(m.ARMS)]
            self.assertEqual(len({c for _, c, _ in block}), 1)
            self.assertEqual(block[0][2], ablation_counts.METHOD)

    def test_cells_run_shortest_first(self):
        seconds = m.method_seconds()
        times = [seconds[c] for c in m.ordered_cells()]
        self.assertEqual(times, sorted(times))
        self.assertEqual(len(set(times)), len(times))

    def test_every_arm_is_known_to_the_runner_and_every_cell_has_a_reference(self):
        arm_source = (campaign.ROOT / "src/main/java/experiments/Arm.java").read_text(encoding="utf-8")
        for a in m.ARMS:
            self.assertIn(f'"{a}"', arm_source)
        for c in m.ordered_cells():
            self.assertIsNotNone(m19_timing.campaign_reference(c), c)


if __name__ == "__main__":
    unittest.main()

# SPDX-License-Identifier: MIT
"""Tests of the plan of m28_timing: both arms in every process of every cell, order swapped between processes."""

import pathlib
import sys
import unittest

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import m19_timing  # noqa: E402
import m28_timing as m  # noqa: E402


class Plan(unittest.TestCase):
    def test_every_cell_arm_and_process_once(self):
        plan = m.plan()
        self.assertEqual(len(plan), len(m.CELLS) * len(m.ARMS) * m.PROCESSES)
        self.assertEqual(len({n for n, _, _ in plan}), len(plan))

    def test_order_swaps_between_processes(self):
        plan = m.plan()
        for c in m.CELLS:
            firsts = [next(a for n, cc, a in plan if cc == c and n.endswith(f"process={p}"))
                      for p in range(1, m.PROCESSES + 1)]
            self.assertEqual(firsts, [m.ARMS[(p - 1) % 2] for p in range(1, m.PROCESSES + 1)])

    def test_every_cell_has_a_reference(self):
        for c in m.CELLS:
            self.assertIsNotNone(m19_timing.campaign_reference(c), c)


if __name__ == "__main__":
    unittest.main()

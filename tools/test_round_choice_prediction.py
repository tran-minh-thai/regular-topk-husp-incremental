# SPDX-License-Identifier: MIT
"""Tests of tools/round_choice_prediction.py: the replay of the rule, worked by hand."""

import pathlib
import sys
import unittest

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import round_choice_prediction as rcp  # noqa: E402


class Replay(unittest.TestCase):

    def test_the_rule_round_by_round(self):
        # rounds 0..3; initial full mining read 100 at 10 sequences
        sequences = [10, 10, 20, 20]
        t3_reads = [100, 60, 40, 50]
        t3_ms = [0, 1.0, 2.0, 4.0]
        remine_reads = [100, 100, 200, 200]
        remine_ms = [0, 10.0, 20.0, 30.0]
        # kappa 2: round 1 updates (no update yet), U = 60; round 2: 120 > 100 * 20 / 10 = 200? no, updates, U = 40;
        # round 3: 80 > 200? no, updates. Total 1 + 2 + 4 = 7
        self.assertEqual((0, 7.0), rcp.replay(2.0, sequences, t3_reads, t3_ms, remine_reads, remine_ms, 100, 10))
        # kappa 4: round 1 updates, U = 60; round 2: 240 > 200, mines (20 ms), S = 200 at 20; round 3: 240 > 200, mines
        # (30 ms). Total 1 + 20 + 30 = 51
        self.assertEqual((2, 51.0), rcp.replay(4.0, sequences, t3_reads, t3_ms, remine_reads, remine_ms, 100, 10))

    def test_a_round_mined_from_scratch_becomes_the_last_full_mining(self):
        # kappa 4, U = 60 after round 1; round 2: 240 > 100 * 20 / 10 = 200, mines, reading 400 at 20 sequences;
        # round 3: 240 > 400 * 20 / 20 = 400? no, updates. Had the first mining stayed the reference, round 3 would mine.
        mined, total = rcp.replay(4.0, [10, 10, 20, 20], [100, 60, 50, 50], [0, 1.0, 2.0, 4.0], [100, 100, 400, 400],
                                  [0, 10.0, 20.0, 30.0], 100, 10)
        self.assertEqual((1, 25.0), (mined, total))

    def test_the_last_full_mining_is_scaled_to_the_current_sequences(self):
        # kappa 3, U = 60 after round 1; round 2 at 20 sequences: 180 > 100 * 20 / 10 = 200? no. Without scaling it
        # would be 180 > 100 and mine.
        mined, _ = rcp.replay(3.0, [10, 10, 20], [100, 60, 10], [0, 1, 1], [100, 100, 200], [0, 5, 5], 100, 10)
        self.assertEqual(0, mined)


if __name__ == "__main__":
    unittest.main()

# SPDX-License-Identifier: MIT
"""Tests of tools/round_choice_counts_check.py: the comparison of the arm's rows with T3's."""

import pathlib
import sys
import unittest

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import round_choice_counts_check as rcc  # noqa: E402


def row(r, remined="no", **over):
    d = {c: "1" for c in rcc.COMPARED}
    d.update(round=str(r), remined=remined)
    d.update(over)
    return d


class Compare(unittest.TestCase):

    def test_identical_rows_have_no_difference(self):
        self.assertEqual([], rcc.compare([row(0), row(1)], [row(0), row(1)]))

    def test_a_round_mined_from_scratch_a_changed_counter_and_a_missing_round_are_named(self):
        diffs = rcc.compare([row(0), row(1, remined="yes"), row(2, sequence_visits="9")], [row(0), row(1), row(2), row(3)])
        self.assertEqual(["rows 3 against 4", "round 1: mined from scratch", "round 2: sequence_visits 9 against 1"], diffs)

    def test_round_zero_is_a_full_mining_by_definition(self):
        self.assertEqual([], rcc.compare([row(0, remined="yes")], [row(0)]))


if __name__ == "__main__":
    unittest.main()

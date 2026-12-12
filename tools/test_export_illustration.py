# SPDX-License-Identifier: MIT
"""Tests of export_illustration: the definitions it recomputes and the checks that refuse a record."""

import collections
import pathlib
import sys
import unittest

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import export_illustration as ex  # noqa: E402

# Three sequences; an event maps item -> utility. Hand-computed values are in the tests.
DB = [
    ("S1", [{1: 5, 2: 3}, {1: 7}, {2: 4, 3: 1}]),
    ("S2", [{2: 2}, {1: 1, 3: 6}]),
    ("S3", [{3: 9}]),
]


class Utility(unittest.TestCase):
    def test_single_item_takes_the_largest_occurrence(self):
        self.assertEqual(ex.utility_in_sequence([[1]], DB[0][1]), 7)
        # the largest occurrence comes first: a scan that keeps the last one would give 5
        self.assertEqual(ex.utility_in_sequence([[1]], [{1: 7}, {1: 5}]), 7)
        self.assertEqual(ex.utility_in_sequence([[1], [2]], [{1: 7}, {1: 5}, {2: 1}]), 8)

    def test_itemset_needs_every_item_in_one_event(self):
        self.assertEqual(ex.utility_in_sequence([[1, 2]], DB[0][1]), 8)
        self.assertIsNone(ex.utility_in_sequence([[1, 3]], DB[0][1]))

    def test_sequence_order_and_maximum_over_occurrences(self):
        # <(1)(2)> in S1: (5 or 7) then 4 -> 7 + 4 = 11; <(2)(1)> in S1: 3 then 7 -> 10
        self.assertEqual(ex.utility_in_sequence([[1], [2]], DB[0][1]), 11)
        self.assertEqual(ex.utility_in_sequence([[2], [1]], DB[0][1]), 10)

    def test_one_event_cannot_serve_two_itemsets(self):
        self.assertIsNone(ex.utility_in_sequence([[1], [1], [1]], DB[0][1]))
        self.assertEqual(ex.utility_in_sequence([[1], [1]], DB[0][1]), 12)


class Regularity(unittest.TestCase):
    def test_boundaries_are_counted(self):
        self.assertEqual(ex.regularity([2], 3), 2)       # gaps 2 (from 0) and 2 (to n + 1)
        self.assertEqual(ex.regularity([1], 3), 3)       # the gap to n + 1 decides
        self.assertEqual(ex.regularity([3], 3), 3)       # the gap from 0 decides
        self.assertEqual(ex.regularity([1, 2, 3], 3), 1)
        self.assertEqual(ex.regularity([1, 4], 5), 3)    # interior gap 3
        self.assertIsNone(ex.regularity([], 3))

    def test_measure_on_a_prefix(self):
        u, occ, reg = ex.measure([[3]], DB, 2)
        self.assertEqual((u, occ, reg), (7, [1, 2], 1))
        u, occ, reg = ex.measure([[3]], DB, 3)
        self.assertEqual((u, occ, reg), (16, [1, 2, 3], 1))


class RecordChecks(unittest.TestCase):
    def round(self, **change):
        e = {"rank": 1, "pattern": [[3]], "utility": 16, "sequences": 3, "first": 1, "last": 3, "occ": [1, 2, 3]}
        e.update(change)
        return {"round": 0, "n": 3, "topk": [e]}

    def run_check(self, rnd):
        problems, counts = [], collections.Counter()
        ex.check_round_entries(rnd, DB, problems, counts)
        return problems, counts

    def test_a_correct_record_passes_and_is_counted(self):
        problems, counts = self.run_check(self.round())
        self.assertEqual(problems, [])
        self.assertEqual((counts["patterns_recomputed"], counts["occurrence_lists_compared"]), (1, 1))

    def test_each_injected_fault_is_caught(self):
        for change in ({"utility": 15}, {"sequences": 2}, {"last": 2}, {"occ": [1, 3]}):
            problems, _ = self.run_check(self.round(**change))
            self.assertTrue(problems, change)


if __name__ == "__main__":
    unittest.main()

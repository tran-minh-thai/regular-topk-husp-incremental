# SPDX-License-Identifier: MIT
"""Tests of memo_closing_counts.compare: each kind of difference is caught, and only where it counts."""

import pathlib
import sys
import unittest

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import memo_closing_counts as mc  # noqa: E402


def rows(states, visits=100, digest="d", match="yes"):
    return [{"round": str(i), "status": "OK", "arm": "x", "memo_state": s, "sequence_visits": str(visits),
             "topk_digest": digest, "match_t1": match, "noted_irregular": "0", "skipped_known_irregular": "0"}
            for i, s in enumerate(states)]


def old(n, visits=100, digest="d"):
    return [{"round": str(i), "status": "OK", "arm": "y", "sequence_visits": str(visits), "topk_digest": digest,
             "match_t1": "yes"} for i in range(n)]


STATES = ["waiting", "waiting", "open", "open", "closed", "closed"]


class Compare(unittest.TestCase):
    def test_equal_arms_pass(self):
        diffs, columns = mc.compare(rows(STATES), old(6), old(6))
        self.assertEqual(diffs, [])
        self.assertGreater(columns, 0)

    def test_a_counter_differing_before_closing_is_caught(self):
        c = rows(STATES)
        c[3]["sequence_visits"] = "99"
        self.assertEqual(len(mc.compare(c, old(6), old(6))[0]), 1)

    def test_a_counter_differing_after_closing_is_allowed(self):
        c = rows(STATES)
        c[4]["sequence_visits"] = "99"
        self.assertEqual(mc.compare(c, old(6), old(6))[0], [])

    def test_never_closed_compares_every_round(self):
        c = rows(["waiting", "open", "open", "open", "open", "open"])
        c[5]["sequence_visits"] = "99"
        self.assertEqual(len(mc.compare(c, old(6), old(6))[0]), 1)

    def test_topk_differing_from_t3_is_caught_in_any_round(self):
        c = rows(STATES)
        c[5]["topk_digest"] = "e"
        self.assertEqual(len(mc.compare(c, old(6), old(6))[0]), 1)

    def test_a_round_differing_from_scratch_is_caught(self):
        c = rows(STATES)
        c[5]["match_t1"] = "no"
        self.assertEqual(len(mc.compare(c, old(6), old(6))[0]), 1)

    def test_round_of_closing(self):
        self.assertEqual(mc.closing_round(rows(STATES)), 4)
        self.assertEqual(mc.opening_round(rows(STATES)), 2)
        self.assertIsNone(mc.closing_round(rows(["waiting"] * 3)))


if __name__ == "__main__":
    unittest.main()

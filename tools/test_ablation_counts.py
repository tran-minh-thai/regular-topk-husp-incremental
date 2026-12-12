# SPDX-License-Identifier: MIT
"""Tests of ablation_counts: the comparisons catch each kind of difference, the sums take update rounds only."""

import pathlib
import sys
import unittest

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import ablation_counts as ac  # noqa: E402


def rows(n=4, visits=10, digest="d", match="yes", extra=None):
    out = []
    for i in range(n):
        r = {"round": str(i), "status": "OK", "arm": "x", "ndb_visits": str(visits), "sequence_visits": str(2 * visits),
             "projected_nodes": "3", "expanded_nodes": "2", "reexpanded_parents": "1", "topk_digest": digest,
             "match_t1": match}
        r.update(extra or {})
        out.append(r)
    return out


class Compare(unittest.TestCase):
    def test_equal_runs_pass_and_a_new_column_is_not_a_difference(self):
        self.assertEqual(ac.same_shared_columns(rows(extra={"memo_state": "open"}), rows()), [])

    def test_a_differing_counter_in_any_round_is_caught(self):
        new = rows()
        new[3]["ndb_visits"] = "11"
        self.assertEqual(len(ac.same_shared_columns(new, rows())), 1)

    def test_a_missing_round_is_caught(self):
        self.assertEqual(len(ac.same_shared_columns(rows(3), rows(4))), 1)

    def test_the_arm_label_is_not_compared(self):
        self.assertEqual(ac.same_shared_columns(rows(extra={"arm": "other"}), rows()), [])

    def test_exactness(self):
        self.assertEqual(ac.exactness(rows(), rows()), [])
        bad = rows()
        bad[2]["match_t1"] = "no"
        self.assertEqual(len(ac.exactness(bad, rows())), 1)
        other = rows()
        other[1]["topk_digest"] = "e"
        self.assertEqual(len(ac.exactness(other, rows())), 1)
        self.assertEqual(len(ac.exactness(rows(3), rows(4))), 1)

    def test_sums_leave_round_zero_out(self):
        r = rows(4, visits=10)
        r[0]["ndb_visits"] = "1000"
        self.assertEqual(ac.update_sum(r, "ndb_visits"), 30)
        self.assertEqual(ac.over(30, 20), "1.5000")
        self.assertEqual(ac.over(30, 0), "")


class Plan(unittest.TestCase):
    def test_nine_cells_nine_arms_and_every_label_is_an_arm_of_the_runner(self):
        self.assertEqual(len(ac.cells()), 9)
        self.assertEqual(len(ac.ARMS), 9)
        self.assertEqual(len(set(ac.ARMS)), 9)
        import campaign
        self.assertTrue(set(ac.ARMS) <= set(campaign.ARM_COST))
        for c in ac.cells():
            self.assertEqual((c[1], c[2]), ("new-K100", 10))


if __name__ == "__main__":
    unittest.main()

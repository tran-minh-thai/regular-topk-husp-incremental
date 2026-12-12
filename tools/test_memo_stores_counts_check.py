# SPDX-License-Identifier: MIT
"""Tests of tools/memo_stores_counts_check.py: each comparison must pass on equal rows and catch each kind of difference."""

import pathlib
import sys
import unittest

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import memo_stores_counts_check as m  # noqa: E402


def rows(arm, reexpanded, visits=None, digests=None, match=None):
    out = []
    for r, x in enumerate(reexpanded):
        out.append({"arm": arm, "round": str(r), "reexpanded_parents": str(x),
                    "sequence_visits": str(100 + r if visits is None else visits[r]),
                    "topk_digest": f"d{r}" if digests is None else digests[r],
                    "match_t1": "yes" if match is None else match[r]})
    return out


class UnboxedAgainstBoxed(unittest.TestCase):

    def test_equal_rows_pass_whatever_the_label(self):
        self.assertEqual([], m.same_rows(rows("A", [0, 1, 0]), rows("B", [0, 1, 0])))

    def test_a_differing_column_is_caught(self):
        self.assertEqual(1, len(m.same_rows(rows("A", [0, 1, 0]), rows("B", [0, 2, 0]))))

    def test_a_missing_round_is_caught(self):
        self.assertTrue(m.same_rows(rows("A", [0, 1]), rows("B", [0, 1, 0])))


class GatedAgainstT3(unittest.TestCase):

    def test_gate_round_is_the_first_update_round_that_reexpands(self):
        self.assertEqual(2, m.gate_round(rows("G", [5, 0, 3, 0])))  # round 0 does not count
        self.assertIsNone(m.gate_round(rows("G", [5, 0, 0])))

    def test_equal_until_the_gate_then_only_the_top_k(self):
        t3 = rows("T3", [0, 0, 3, 4, 4], visits=[1, 2, 3, 4, 5])
        gated = rows("G", [0, 0, 3, 1, 1], visits=[1, 2, 3, 0, 0])  # cheaper after round 2, same top-k
        diffs, closed, opened = m.gated_against_t3(gated, t3)
        self.assertEqual(([], 3, 2), (diffs, closed, opened))

    def test_a_difference_before_or_at_the_gate_is_caught(self):
        t3 = rows("T3", [0, 0, 3, 4], visits=[1, 2, 3, 4])
        gated = rows("G", [0, 0, 3, 4], visits=[1, 2, 9, 4])
        self.assertEqual(1, len(m.gated_against_t3(gated, t3)[0]))

    def test_a_top_k_difference_after_the_gate_is_caught(self):
        t3 = rows("T3", [0, 3, 0], digests=["a", "b", "c"])
        gated = rows("G", [0, 3, 0], digests=["a", "b", "x"])
        self.assertEqual(1, len(m.gated_against_t3(gated, t3)[0]))

    def test_a_gate_that_never_opens_compares_every_round(self):
        t3 = rows("T3", [0, 0, 0], visits=[1, 2, 3])
        gated = rows("G", [0, 0, 0], visits=[1, 2, 7])
        diffs, closed, opened = m.gated_against_t3(gated, t3)
        self.assertEqual((1, 3, 0), (len(diffs), closed, opened))


class Exactness(unittest.TestCase):

    def test_a_round_differing_from_mining_from_scratch_is_named(self):
        self.assertEqual(["1"], m.exact(rows("A", [0, 0, 0], match=["yes", "no", "na"])))

    def test_update_reads_leave_out_round_zero(self):
        self.assertEqual(5 + 7, m.update_reads(rows("A", [0, 0, 0], visits=[1000, 5, 7])))


if __name__ == "__main__":
    unittest.main()

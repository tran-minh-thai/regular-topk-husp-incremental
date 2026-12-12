# SPDX-License-Identifier: MIT
"""Tests of tools/selector_decisions.py on hand-made decision rows."""

import pathlib
import sys
import unittest

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import selector_decisions  # noqa: E402


def row(a, b, counted, children, reexpand, taken, before=-1, root=False, read_counted=None):
    return {"round": "1", "a": str(a), "b": str(b), "root": "true" if root else "false",
            "reexpand_reads_counted": str(counted), "reexpand_projected_children": str(children),
            "read_candidates_counted": str(b if read_counted is None else read_counted),
            "reexpand": "true" if reexpand else "false", "reads_taken": str(taken),
            "reexpand_reads_counted_before_taken": str(before)}


class Report(unittest.TestCase):

    def test_consistent_rows(self):
        # a = 3: known part 6; one candidate projected reading 3 more (9 <= 6 + 1 x 3). Reading: b = 2, took 2.
        o = selector_decisions.report([row(3, 2, 9, 1, False, 2), row(3, 8, 6, 0, True, 6, before=6),
                                       row(4, 9, 4, 0, False, 3, root=True)])
        self.assertEqual([], o["violations"])
        self.assertEqual((3, 2, 1, 1), (o["decisions"], o["fixed_exact"], o["children_bound_ok"], o["with_children"]))
        self.assertEqual((1, 2, 1), (o["taken_reexpand"], o["taken_read"], o["read_equal_b"]))
        # chosen: 2 + 6 + 9 = 17; cheaper: min(9, 2) + min(6, 8) + min(4, 9) = 12
        self.assertEqual((17, 12), (o["chosen_reads"], o["best_reads"]))

    def test_each_inconsistency_is_reported(self):
        cases = [row(3, 2, 7, 0, False, 2),             # no candidate projected, yet reads beyond the known part
                 row(3, 2, 5, 1, False, 2),             # below the known part
                 row(3, 2, 13, 1, False, 2),            # above known part + candidates x a
                 row(3, 2, 6, 0, False, 3),             # reading read more than b
                 row(3, 8, 6, 0, True, 7, before=6),    # re-expansion read differs from its count
                 row(3, 2, 6, 0, False, 2, read_counted=3)]  # reading counted other than b
        for c in cases:
            self.assertEqual(1, len(selector_decisions.report([c])["violations"]), c)


if __name__ == "__main__":
    unittest.main()

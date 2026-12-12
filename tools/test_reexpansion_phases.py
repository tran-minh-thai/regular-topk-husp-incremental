# SPDX-License-Identifier: MIT
"""Tests of tools/reexpansion_phases.py on decisions written here, with values derived by hand."""

import pathlib
import sys
import unittest

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import reexpansion_phases as rp  # noqa: E402


def decision(reexpand, ns, phases, candidates, created):
    d = {"reexpand": reexpand, "path_ns": str(ns), "candidates_collected": str(candidates), "nodes_created": str(created)}
    d.update({f"phase_{p}_ns": str(v) for p, v in zip(rp.PHASES, phases)})
    return d


class RunRow(unittest.TestCase):

    def test_shares_of_the_reexpansions_taken_only(self):
        rows = [decision("true", 100, (50, 20, 5, 15, 0), 3, 0), decision("true", 300, (100, 60, 15, 45, 60), 5, 2),
                decision("false", 999, (-1, -1, -1, -1, -1), -1, -1), decision("true", -1, (0, 0, 0, 0, 0), 0, 0)]
        row = rp.run_row(rows)
        # two re-expansions taken, 400 ns: projection 150, bounds 80, collect 20, candidates 60, subtrees 60, outside 30
        self.assertEqual((2, 400), (row["reexpansions"], row["path_ns"]))
        self.assertEqual(("0.3750", "0.2000", "0.0500", "0.1500", "0.1500", "0.0750"),
                         (row["projection_share"], row["bounds_share"], row["collect_share"], row["candidates_share"],
                          row["subtrees_share"], row["outside_phases_share"]))
        self.assertEqual((8, 2), (row["candidates_collected"], row["nodes_created"]))


class CellRow(unittest.TestCase):

    def test_medians_and_the_largest_count_of_created_nodes(self):
        runs = []
        for share, created in (("0.5", 0), ("0.9", 3), ("0.6", 1)):
            r = {f"{p}_share": "0.1" for p in rp.PHASES}
            r.update(projection_share=share, outside_phases_share="0.0", reexpansions=10, nodes_created=created)
            runs.append(r)
        row = rp.cell_row(("D", "s", "10", "5"), runs)
        # shares 0.5, 0.9, 0.6: median 0.6, mean 0.667; created 0, 3, 1: largest 3, sum 4
        self.assertEqual(("0.6000", 3, 3), (row["projection_share_median"], row["nodes_created_max"], row["runs"]))


if __name__ == "__main__":
    unittest.main()

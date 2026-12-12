# SPDX-License-Identifier: MIT
"""Tests of retained_memory: what a memory file must and must not carry, and the state as a difference by round."""

import pathlib
import sys
import unittest

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import retained_memory as rm  # noqa: E402


def rows(values, time="na", peak="na", status="OK"):
    return [{"round": str(i), "status": status, "round_ms": time, "peak_heap_mb": peak, "retained_heap_mb": v}
            for i, v in enumerate(values)]


class MemoryFile(unittest.TestCase):
    def test_a_clean_file_has_no_problem(self):
        self.assertEqual(rm.memory_problems(rows(["10.000", "12.500"])), [])

    def test_a_round_without_a_retained_heap_is_reported(self):
        self.assertEqual(len(rm.memory_problems(rows(["10.000", "na"]))), 1)

    def test_a_time_or_a_sampled_peak_is_reported(self):
        self.assertEqual(len(rm.memory_problems(rows(["10.000"], time="3.2"))), 1)
        self.assertEqual(len(rm.memory_problems(rows(["10.000"], peak="55.0"))), 1)

    def test_an_unfinished_round_and_an_empty_file_are_reported(self):
        self.assertEqual(len(rm.memory_problems(rows(["10.000"], status="DNF_TIME"))), 1)
        self.assertEqual(rm.memory_problems([]), ["no round"])


class State(unittest.TestCase):
    def test_the_state_is_the_difference_to_mining_from_scratch_round_by_round(self):
        memory = {"remine": rows(["10.000", "20.000", "40.000"]), "T3": rows(["11.000", "26.000", "44.000"]),
                  "T3-irregular-memo-gated": rows(["11.000", "25.000", "48.000"])}
        out = {r["arm"]: r for r in rm.cell_rows(("D", "new-K100", 10, 5), memory)}
        self.assertEqual(out["remine"]["state_max_mb"], "")
        self.assertEqual((out["T3"]["state_max_mb"], out["T3"]["state_last_mb"]), ("6.000", "4.000"))
        self.assertEqual(out["T3"]["state_last_over_scratch"], "0.1000")
        self.assertEqual((out["T3-irregular-memo-gated"]["state_max_mb"],
                          out["T3-irregular-memo-gated"]["state_last_mb"]), ("8.000", "8.000"))
        self.assertEqual((out["remine"]["first_round_mb"], out["remine"]["last_round_mb"], out["remine"]["max_mb"]),
                         ("10.000", "40.000", "40.000"))


if __name__ == "__main__":
    unittest.main()

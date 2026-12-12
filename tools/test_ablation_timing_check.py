# SPDX-License-Identifier: MIT
"""Tests of ablation_timing_check: the band, the registered predictions, and what makes the check fail."""

import pathlib
import sys
import unittest

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import ablation_timing_check as c  # noqa: E402


def rows(factors, status="OK", differing="0"):
    """Summary rows: the method takes 10 s on every cell; an arm takes factors.get((cell, suffix), 1.0) times that."""
    out = []
    for d in c.ALL:
        out.append({"dataset": d, "arm": c.METHOD, "status": status, "rounds_differing": differing,
                    "update_s_median": "10", "update_s_min": "9.9", "update_s_max": "10.2"})
        for s, arm in c.ARMS.items():
            out.append({"dataset": d, "arm": arm, "status": "OK", "rounds_differing": "0",
                        "update_s_median": str(10 * factors.get((d, s), 1.0)), "update_s_min": "1", "update_s_max": "99"})
    return out


class Band(unittest.TestCase):
    def test_edges_are_inside_the_band(self):
        self.assertEqual(c.outcome(0.923), "same")
        self.assertEqual(c.outcome(1.076), "same")
        self.assertEqual(c.outcome(1.077), "slower")
        self.assertEqual(c.outcome(0.922), "faster")


class Hypotheses(unittest.TestCase):
    def test_a_world_matching_every_prediction_makes_every_hypothesis_true(self):
        f = {}
        for h, (s, pred) in c.HYPOTHESES.items():
            for o, cells in pred.items():
                for d in cells:
                    f[d, s] = {"slower": 2.0, "faster": 0.5, "same": 1.0}[o]
        _, hyps, problems = c.evaluate(rows(f))
        self.assertEqual(problems, [])
        self.assertEqual([h["verdict"] for h in hyps], ["true"] * 7)

    def test_one_cell_off_makes_the_hypothesis_false_and_names_the_cell(self):
        f = {(d, "full-reexpansion"): 2.0 for d in c.ALL}
        f["BIBLE", "full-reexpansion"] = 1.0
        _, hyps, _ = c.evaluate(rows(f))
        h29 = hyps[0]
        self.assertEqual((h29["hypothesis"], h29["verdict"], h29["held"], h29["predicted_cells"]), ("H29", "false", 8, 9))
        self.assertIn("BIBLE", h29["wrong"])

    def test_cells_a_hypothesis_does_not_name_are_not_judged(self):
        f = {(d, "no-parent-filter"): 1.0 for d in c.ALL}
        f["TAFENG", "no-parent-filter"] = 5.0  # H35 names every cell but Ta-Feng
        _, hyps, _ = c.evaluate(rows(f))
        self.assertEqual(hyps[6]["verdict"], "true")


class Registered(unittest.TestCase):
    """The predictions as registered on 2026-11-10 in the internal write-up, before any ablation run on the measurement
    machine. Changing a prediction afterwards means changing it here too, in plain sight."""

    def test_the_predictions_are_the_registered_ones(self):
        dense = ["SIGN", "LEVIATHAN", "FIFA", "ONLINE_RETAIL_II_ALL", "TAFENG"]
        every = ["SIGN", "LEVIATHAN", "FIFA", "BIBLE", "BMS1", "KOSARAK10K", "C8T1S5I8N5K", "ONLINE_RETAIL_II_ALL", "TAFENG"]
        registered = {
            "H29": ("full-reexpansion", {"slower": every}),
            "H30": ("no-ldb-ndb", {"slower": every}),
            "H31": ("no-strategy-2", {"same": ["SIGN", "LEVIATHAN", "BIBLE", "BMS1", "C8T1S5I8N5K"],
                                      "slower": ["ONLINE_RETAIL_II_ALL"]}),
            "H32": ("always-reexpand", {"faster": dense, "slower": ["BMS1", "KOSARAK10K", "C8T1S5I8N5K", "BIBLE"]}),
            "H33": ("no-reset", {"slower": dense, "same": ["BMS1", "KOSARAK10K", "C8T1S5I8N5K", "BIBLE"]}),
            "H34": ("no-pair-filter", {"slower": ["KOSARAK10K", "ONLINE_RETAIL_II_ALL", "TAFENG"]}),
            "H35": ("no-parent-filter", {"same": [x for x in every if x != "TAFENG"]}),
        }
        self.assertEqual(c.HYPOTHESES, registered)
        self.assertEqual(c.BAND, (0.923, 1.076))


class Problems(unittest.TestCase):
    def test_an_unfinished_method_run_is_a_problem(self):
        self.assertTrue(any("status" in p for p in c.evaluate(rows({}, status="DNF_TIME"))[2]))

    def test_a_round_differing_from_scratch_is_a_problem(self):
        self.assertTrue(any("differ" in p for p in c.evaluate(rows({}, differing="2"))[2]))

    def test_a_missing_arm_is_a_problem_and_no_hypothesis_is_called_true_on_it(self):
        r = [x for x in rows({}) if not (x["dataset"] == "SIGN" and x["arm"] == c.ARMS["no-reset"])]
        _, hyps, problems = c.evaluate(r)
        self.assertTrue(any("SIGN" in p and "no-reset" in p for p in problems))
        self.assertEqual(next(h for h in hyps if h["hypothesis"] == "H33")["verdict"], "false")


if __name__ == "__main__":
    unittest.main()

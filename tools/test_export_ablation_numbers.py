# SPDX-License-Identifier: MIT
"""Tests of export_ablation_numbers: outcomes against the band, the counts per arm, the memory summary, and what refuses."""

import pathlib
import sys
import unittest

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import export_ablation_numbers as ex  # noqa: E402

M = ex.METHOD
BAND_T = (ex.D("0.923"), ex.D("1.076"))
DS = ["AAA", "BBB"]


def rows(ratios=None, status="OK", differing="0"):
    """Synthetic record rows for two data sets; ratios[(dataset, suffix)] is the time ratio, 1.000 otherwise."""
    ratios = ratios or {}
    ts, counts, tcells, memory = [], [], [], []
    for d in DS:
        for arm in [M] + [f"{M}-{s}" for s in ex.SUFFIXES]:
            ts.append({"dataset": d, "split": "new-K100", "k": "10", "rho": "5", "arm": arm, "status": status,
                       "rounds_differing": differing, "update_s_median": "10.000"})
            counts.append({"dataset": d, "arm": arm, "status": "OK", "ndb_visits_over_method": "1.5000",
                           "sequence_visits_over_method": "1.2000", "projected_nodes_over_method": "1.1000",
                           "expanded_nodes_over_method": "1.0000", "reexpanded_parents": "7"})
        for s in ex.SUFFIXES:
            x = ratios.get((d, s), 1.0)
            tcells.append({"dataset": d, "arm": s, "ratio": f"{x:.3f}", "outcome": ex.outcome(ex.D(f"{x:.3f}"), BAND_T),
                           "method_update_s": "10.000", "method_spread": "1.010"})
    for d in DS:
        for k, scratch, state in (("10", "100.000", "4.000"), ("50", "200.000", "0.000"), ("1000", "200.000", "-0.300")):
            for arm, last in (("remine", scratch), ("T3", f"{float(scratch) + float(state) - 0.5:.3f}"),
                              (M, f"{float(scratch) + float(state):.3f}")):
                memory.append({"dataset": d, "split": "new-K100", "k": k, "rho": "20", "arm": arm, "last_round_mb": last, "state_last_mb": state,
                               "state_max_mb": "5.000", "state_last_over_scratch": f"{float(state) / float(scratch):.4f}"})
    return counts, tcells, [{"hypothesis": "H29"}], ts, memory


class Outcomes(unittest.TestCase):
    def test_band_is_the_process_check_range_rounded_outward(self):
        doc = {"numbers": {"process_check": {"same_code_band": {"ratios": 15, "min": "0.923077", "max": "1.075758"}}}}
        self.assertEqual(ex.band_of(doc), (ex.D("0.923"), ex.D("1.076")))
        doc["numbers"]["process_check"]["same_code_band"].update(min="0.900001", max="1.100001")
        self.assertEqual(ex.band_of(doc), (ex.D("0.900"), ex.D("1.101")))

    def test_band_edges(self):
        self.assertEqual([ex.outcome(ex.D(x), BAND_T) for x in ("0.922", "0.923", "1.076", "1.077")],
                         ["faster", "same", "same", "slower"])


class Build(unittest.TestCase):
    def test_a_clean_set_has_no_problem_and_counts_outcomes_per_arm(self):
        n, problems = ex.build(*rows({("AAA", "no-reset"): 3.0, ("BBB", "no-reset"): 0.5, ("AAA", "full-reexpansion"): 2.0}), BAND_T)
        self.assertEqual(problems, [])
        r = n["arm_summary"]["no-reset"]
        self.assertEqual((r["slower"], r["same"], r["faster"], r["cells"]), (1, 0, 1, 2))
        self.assertEqual((r["time_ratio_min"], r["time_ratio_max"]), ("0.500", "3.000"))
        self.assertEqual(n["arm_summary"]["full-reexpansion"]["slower"], 1)
        self.assertEqual(n["cells"]["AAA"]["arms"]["no-reset"]["reads_ratio"], "1.5000")

    def test_arms_of_a_memory_cell_on_different_maxreg_are_a_problem(self):
        counts, tcells, h, ts, mem = rows()
        mem[0] = dict(mem[0], rho="21")
        self.assertTrue(any("different splits or maxReg" in p for p in ex.build(counts, tcells, h, ts, mem, BAND_T)[1]))

    def test_memory_summary(self):
        n, _ = ex.build(*rows(), BAND_T)
        m = n["memory"]["summary"]
        self.assertEqual((m["cells"], m["cells_state_negative"], m["state_last_mb_max"]), (6, 2, "4.000"))
        self.assertEqual(m["cells_share_below_5_percent"], 6)
        self.assertEqual(m["state_share_max"], "0.0400")
        self.assertEqual((m["memo_extra_mb_min"], m["memo_extra_mb_max"]), ("0.500", "0.500"))

    def test_an_unfinished_run_is_a_problem(self):
        self.assertTrue(any("status" in p for p in ex.build(*rows(status="DNF_TIME"), BAND_T)[1]))

    def test_a_round_differing_from_scratch_is_a_problem(self):
        self.assertTrue(any("differ" in p for p in ex.build(*rows(differing="1"), BAND_T)[1]))

    def test_an_outcome_disagreeing_with_its_ratio_is_a_problem(self):
        counts, tcells, h, ts, mem = rows()
        tcells[0]["ratio"] = "3.000"
        self.assertTrue(any("disagrees" in p for p in ex.build(counts, tcells, h, ts, mem, BAND_T)[1]))

    def test_a_missing_arm_or_memory_run_is_a_problem(self):
        counts, tcells, h, ts, mem = rows()
        self.assertTrue(ex.build(counts, tcells[1:], h, ts, mem, BAND_T)[1])
        self.assertTrue(any("memory" in p for p in ex.build(counts, tcells, h, ts, mem[1:], BAND_T)[1]))


class Records(unittest.TestCase):
    def test_the_exported_file_is_up_to_date_with_the_records(self):
        self.assertEqual(ex.main(["--check"]), 0)


if __name__ == "__main__":
    unittest.main()

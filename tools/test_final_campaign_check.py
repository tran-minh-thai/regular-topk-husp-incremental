# SPDX-License-Identifier: MIT
"""Tests of final_campaign_check: each hypothesis must break on a cell built to break it, and only on that cell."""

import pathlib
import sys
import unittest

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import final_campaign_check as fc  # noqa: E402


def rounds(reexpanded, extra=0):
    return [{"round": str(i), "status": "OK", "reexpanded_parents": str(x), "sequence_visits": str(100 + extra),
             "arm": "?"} for i, x in enumerate(reexpanded)]


def run(dataset, split, k, rho, arm, total, update, status="OK", differing=0):
    return {"dataset": dataset, "split": split, "k": k, "rho": rho, "arm": arm, "status": status,
            "total_s_median": "" if status != "OK" else str(total),
            "update_s_median": "" if status != "OK" else str(update),
            "rounds_compared": "3", "rounds_differing": str(differing), "record": f"{dataset}{split}{k}{arm}"}


def base_cells():
    """Every hypothesis holds: one closed-gate cell, four FIFA cells, the two Sign exceptions, a slow-remine cell."""
    rows = []
    def cell(d, s, k, rho, g, t, r, gt=None):
        rows.extend([run(d, s, k, rho, fc.GATED, g + 1, g), run(d, s, k, rho, fc.T3, t + 1, t),
                     run(d, s, k, rho, fc.REMINE, r, r - 1)])
    cell("BMS1", "new-K10", "10", "500", 1.0, 1.0, 11.0)
    for s in ("new-K10", "new-K20", "new-K50", "new-K100"):
        cell("FIFA", s, "10", "30", 4.0, 10.0, 50.0)
    cell("SIGN", "new-K10", "10", "20", 1.0, 1.0, 1.5)    # remine total 1.5 < G total 2.0: G slower
    cell("SIGN", "new-K20", "10", "20", 1.0, 1.0, 2.01)   # remine total 2.01 vs G total 2.0: tie
    cell("TAFENG", "new-K100", "10", "200", 1.0, 1.0, 20.0)
    return rows


def evaluate(rows, gate=None, counters=None):
    gate = gate or {}
    counters = counters or {}

    def rounds_of(row):
        cell = fc.key_of(row)
        if row["arm"] == fc.GATED and cell in counters:
            return counters[cell]
        return rounds(gate.get(cell, [0, 1, 1]))
    return fc.evaluate(fc.by_cell(rows), rounds_of, {})


CLOSED = ("BMS1", "new-K10", "10", "500")


class Hypotheses(unittest.TestCase):
    def setUp(self):
        self.gate = {CLOSED: [5, 0, 0]}

    def test_all_hold_on_the_base_cells(self):
        _, v, problems = evaluate(base_cells(), self.gate)
        self.assertEqual(problems, [])
        for h in ("H22", "H23", "H24", "H25"):
            self.assertTrue(v[h]["holds"], (h, v[h]))
        self.assertEqual(v["H23"]["cells_gate_closed"], 1)
        self.assertEqual(v["H25"]["g_faster"], 6)

    def test_h22_breaks_on_a_differing_round(self):
        rows = base_cells()
        rows[0]["rounds_differing"] = "1"
        _, v, _ = evaluate(rows, self.gate)
        self.assertFalse(v["H22"]["holds"])

    def test_h22_is_not_passed_on_zero_compared_rounds(self):
        rows = base_cells()
        for r in rows:
            r["rounds_compared"] = "0"
        _, v, _ = evaluate(rows, self.gate)
        self.assertFalse(v["H22"]["holds"])

    def test_h23_breaks_on_differing_counters_where_the_gate_is_closed(self):
        _, v, _ = evaluate(base_cells(), self.gate, {CLOSED: rounds([5, 0, 0], extra=1)})
        self.assertFalse(v["H23"]["holds"])
        self.assertEqual(len(v["H23"]["breaks"]), 1)

    def test_h23_breaks_on_time_outside_the_band_and_h24_with_it(self):
        rows = base_cells()
        rows[0]["update_s_median"] = "1.05"
        _, v, _ = evaluate(rows, self.gate)
        self.assertFalse(v["H23"]["holds"])
        self.assertFalse(v["H24"]["holds"])
        self.assertEqual(len(v["H24"]["breaks"]), 1)

    def test_h24_breaks_on_a_fifa_cell_above_its_cap_only(self):
        rows = base_cells()
        fifa = [r for r in rows if r["dataset"] == "FIFA" and r["arm"] == fc.GATED]
        fifa[2]["update_s_median"] = "6.0"   # 0.60 of T3: below 1.03, above 0.50
        _, v, _ = evaluate(rows, self.gate)
        self.assertFalse(v["H24"]["holds"])
        self.assertEqual(len(v["H24"]["breaks"]), 1)
        self.assertTrue(v["H23"]["holds"])

    def test_h25_breaks_when_an_unexpected_cell_is_slower(self):
        rows = base_cells()
        r = [x for x in rows if x["dataset"] == "TAFENG" and x["arm"] == fc.REMINE][0]
        r["total_s_median"] = "1.0"
        _, v, _ = evaluate(rows, self.gate)
        self.assertFalse(v["H25"]["holds"])

    def test_h25_breaks_when_an_expected_exception_is_faster(self):
        rows = base_cells()
        r = [x for x in rows if x["dataset"] == "SIGN" and x["split"] == "new-K10" and x["arm"] == fc.REMINE][0]
        r["total_s_median"] = "30.0"
        _, v, _ = evaluate(rows, self.gate)
        self.assertFalse(v["H25"]["holds"])

    def test_sign_exception_is_matched_by_split_not_by_k(self):
        rows = base_cells()
        for x in rows:
            if x["dataset"] == "SIGN" and x["split"] == "new-K20":
                x["split"] = "new-K100"   # same k=10, another split: no longer the registered tie cell
        _, v, _ = evaluate(rows, self.gate)
        self.assertFalse(v["H25"]["holds"])

    def test_dnf_cells_are_counted_apart(self):
        rows = base_cells()
        r = [x for x in rows if x["dataset"] == "TAFENG" and x["arm"] == fc.REMINE][0]
        r.update(status="DNF_TIME", total_s_median="", update_s_median="")
        _, v, _ = evaluate(rows, self.gate)
        self.assertEqual(v["H25"]["g_faster_remine_dnf"], 1)
        self.assertEqual(v["H25"]["untested"], [])
        for x in rows:
            if x["dataset"] == "TAFENG":
                x.update(status="DNF_MEMORY", total_s_median="", update_s_median="")
        _, v, _ = evaluate(rows, self.gate)
        self.assertEqual(len(v["H25"]["untested"]), 1)
        self.assertEqual(len(v["H24"]["untested"]), 1)

    def test_missing_arm_is_a_problem(self):
        rows = [r for r in base_cells() if not (r["dataset"] == "BMS1" and r["arm"] == fc.T3)]
        _, _, problems = evaluate(rows, self.gate)
        self.assertEqual(len(problems), 1)


if __name__ == "__main__":
    unittest.main()

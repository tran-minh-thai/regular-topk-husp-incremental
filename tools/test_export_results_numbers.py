# SPDX-License-Identifier: MIT
"""Tests of export_results_numbers: the derived ratios, outcomes, counts and the band, on rows built by hand."""

import decimal
import pathlib
import sys
import unittest

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import export_results_numbers as ex  # noqa: E402

D = decimal.Decimal


def run(dataset, split, arm, total, update, status="OK", differing="0"):
    ok = status == "OK"
    return {"dataset": dataset, "split": split, "k": "10", "rho": "5", "arm": arm, "status": status,
            "increments": split.rsplit("K", 1)[1], "rounds_finished": "3", "rounds_compared": "3",
            "rounds_differing": differing, "true_drop_rounds": "1", "reps": "5",
            "total_s_median": total if ok else "", "update_s_median": update if ok else ""}


def cell(dataset, split, m, t, r, **kw):
    return [run(dataset, split, ex.METHOD, *m, **kw.get("method", {})),
            run(dataset, split, ex.NO_MEMO, *t, **kw.get("no_memo", {})),
            run(dataset, split, ex.REMINE, *r, **kw.get("remine", {}))]


def check(rows, closed=()):
    cells = {ex.key_of(r) for r in rows}
    return [{"dataset": c[0], "split": c[1], "k": c[2], "rho": c[3], "gate_closed": str(c in set(closed))}
            for c in cells]


class Cells(unittest.TestCase):
    def test_ratios_come_from_the_recorded_strings(self):
        rows = cell("A", "new-K10", ("2.000", "1.000"), ("4.000", "3.000"), ("9.000", "8.000"))
        out, problems = ex.cell_rows(rows, check(rows))
        self.assertEqual(problems, [])
        c = out[0]
        self.assertEqual(c["remine_over_method"], "4.500000")
        self.assertEqual(c["remine_over_no_memo"], "2.250000")
        self.assertEqual(c["method_over_no_memo"], "0.333333")
        self.assertEqual(c["outcome"], "method_faster")
        self.assertEqual(c["rounds_compared"], 9)

    def test_outcomes(self):
        cases = {"tie": ("2.000", "2.050"), "method_slower": ("2.000", "1.900"), "method_faster": ("2.000", "2.100")}
        for expected, (m, r) in cases.items():
            rows = cell("A", "new-K10", (m, "1.000"), ("4.000", "3.000"), (r, "1.000"))
            self.assertEqual(ex.cell_rows(rows, check(rows))[0][0]["outcome"], expected)
        rows = cell("A", "new-K10", ("2.000", "1.000"), ("4.000", "3.000"), ("", ""), remine={"status": "DNF_TIME"})
        c = ex.cell_rows(rows, check(rows))[0][0]
        self.assertEqual((c["outcome"], c["remine_over_method"]), ("method_faster_remine_unfinished", None))
        rows = cell("A", "new-K10", ("", ""), ("", ""), ("", ""), method={"status": "DNF_MEMORY"},
                    no_memo={"status": "DNF_MEMORY"}, remine={"status": "DNF_TIME"})
        c = ex.cell_rows(rows, check(rows))[0][0]
        self.assertEqual((c["outcome"], c["method_over_no_memo"]), ("untested", None))

    def test_problems(self):
        rows = cell("A", "new-K10", ("2.000", "1.000"), ("4.000", "3.000"), ("9.000", "8.000"))
        self.assertEqual(len(ex.cell_rows(rows[:2], check(rows))[1]), 1)
        self.assertEqual(len(ex.cell_rows(rows, [])[1]), 1)
        bad = cell("A", "new-K10", ("2.000", "1.000"), ("4.000", "3.000"), ("9.000", "8.000"),
                   method={"differing": "1"})
        self.assertEqual(len(ex.cell_rows(bad, check(bad))[1]), 1)

    def test_cells_sort_by_number_of_increments(self):
        rows = (cell("A", "new-K100", ("2.000", "1.000"), ("4.000", "3.000"), ("9.000", "8.000"))
                + cell("A", "new-K20", ("2.000", "1.000"), ("4.000", "3.000"), ("9.000", "8.000")))
        self.assertEqual([c["split"] for c in ex.cell_rows(rows, check(rows))[0]], ["new-K20", "new-K100"])


class Aggregate(unittest.TestCase):
    def test_counts_and_medians(self):
        rows = (cell("A", "new-K10", ("2.000", "1.000"), ("4.000", "2.000"), ("8.000", "1.000"))
                + cell("A", "new-K20", ("2.000", "3.000"), ("4.000", "2.000"), ("4.000", "1.000"))
                + cell("A", "new-K50", ("2.000", "2.000"), ("4.000", "2.000"), ("", ""), remine={"status": "DNF_TIME"}))
        closed = [("A", "new-K20", "10", "5")]
        a = ex.aggregate(ex.cell_rows(rows, check(rows, closed))[0])
        self.assertEqual((a["cells"], a["cells_remine_and_method_finished"]), (3, 2))
        self.assertEqual(a["remine_over_method_median"], "3.000000")   # mean of 4 and 2
        self.assertEqual((a["remine_over_method_min"], a["remine_over_method_max"]), ("2.000000", "4.000000"))
        self.assertEqual((a["method_faster"], a["method_faster_remine_unfinished"], a["tie"]), (2, 1, 0))
        self.assertEqual((a["method_faster_than_no_memo"], a["method_and_no_memo_finished"]), (1, 3))  # equal is not faster
        self.assertEqual(a["gate_closed_cells"], 1)
        # remine over T3: 8/4 = 2 (T3 faster), 4/4 = 1 (tie); the third cell has no remine time
        self.assertEqual((a["remine_and_no_memo_finished"], a["no_memo_faster_than_remine"],
                          a["no_memo_tie_with_remine"], a["no_memo_slower_than_remine"]), (2, 1, 1, 0))

    def test_median(self):
        self.assertEqual(ex.median([D(3), D(1), D(2)]), D(2))
        self.assertEqual(ex.median([D(4), D(1), D(2), D(3)]), D("2.5"))
        self.assertIsNone(ex.median([]))


class ProcessCheck(unittest.TestCase):
    def rows(self, dataset, ratios):
        out = []
        for p, x in enumerate(ratios, 1):
            for arm, t in ((ex.METHOD, x), (ex.NO_MEMO, "1.000")):
                out.append({"dataset": dataset, "split": "new-K10", "k": "10", "rho": "5", "arm": arm, "status": "OK",
                            "rounds_differing": "0", "update_s_median": t, "note": f"x arm={arm} process={p}"})
        return out

    def cells(self, closed):
        return [{"dataset": d, "split": "new-K10", "k": 10, "rho": 5, "gate_closed": c, "method_over_no_memo": m,
                 "remine_over_method": None}
                for d, c, m in closed]

    def test_band_comes_from_closed_gate_cells_only(self):
        rows = self.rows("A", ["0.950", "1.000", "1.040", "1.010", "0.990"]) \
            + self.rows("B", ["1.500", "1.500", "1.500", "1.500", "1.500"])
        cells = self.cells([("A", True, "0.900000"), ("B", False, "1.020000"), ("C", False, "1.200000")])
        for c, r in zip(cells, ("0.940000", "1.030000", "9.000000")):
            c["remine_over_method"] = r
        out, problems = ex.process_check(rows, cells)
        self.assertEqual(problems, [])
        self.assertEqual(out["same_code_band"], {"ratios": 5, "min": "0.950000", "max": "1.040000"})
        self.assertEqual(out["campaign_cells_against_band"], {"below": 1, "within": 1, "above": 1, "cells": 3})
        self.assertEqual(out["cells"][1]["processes_method_slower"], 5)
        self.assertEqual(out["remine_over_method_against_band"], {"below": 1, "within": 1, "above": 1, "cells": 3})
        self.assertEqual((out["open_gate_cells"], out["open_gate_median_max"]), (1, "1.500000"))

    def test_cells_sort_by_k_as_a_number(self):
        rows = self.rows("A", ["1.000"] * 5)
        more = [dict(r, k="9") for r in rows]
        cells = self.cells([("A", True, "1.000000")]) + [dict(self.cells([("A", True, "1.000000")])[0], k=9)]
        self.assertEqual([c["k"] for c in ex.process_check(rows + more, cells)[0]["cells"]], [9, 10])

    def test_missing_process_and_no_closed_cell_are_problems(self):
        rows = self.rows("A", ["0.950", "1.000", "1.040", "1.010", "0.990"])
        self.assertGreater(len(ex.process_check(rows[:-1], self.cells([("A", True, "1.000000")]))[1]), 0)
        self.assertGreater(len(ex.process_check(rows, self.cells([("A", False, "1.000000")]))[1]), 0)


class Machine(unittest.TestCase):
    def test_current_declaration_only(self):
        text = ("host_id: hw-1\njava.runtime.version: 27+35\njava.vendor: Eclipse Adoptium\n"
                "# cpu: Apple M2 | physical cores: 8 | logical processors: 8\n# memory: 16.0 GiB (17179869184 bytes)\n"
                "# os: macOS 14.2 (build 23C64) | system: Darwin\n# replaced declaration, kept as it was:\n"
                "#   # cpu: Other | physical cores: 4\n")
        m = ex.machine(text)
        self.assertEqual((m["cpu"], m["physical_cores"], m["memory_bytes"], m["os"]),
                         ("Apple M2", 8, 17179869184, "macOS 14.2 (build 23C64)"))

    def test_a_field_missing_from_the_current_declaration_is_not_read_from_a_replaced_one(self):
        text = ("host_id: hw-1\njava.runtime.version: 27+35\njava.vendor: Eclipse Adoptium\n"
                "# memory: 16.0 GiB (17179869184 bytes)\n# os: macOS 14.2 | system: Darwin\n"
                "# replaced declaration, kept as it was:\n#   # cpu: Other | physical cores: 4\n")
        with self.assertRaises(SystemExit):
            ex.machine(text)



if __name__ == "__main__":
    unittest.main()


class Wilcoxon(unittest.TestCase):
    """Exact signed-rank test, checked against published table values, not against itself."""

    @staticmethod
    def ratios(ranks_positive, ranks_negative):
        # log ratio of magnitude r for rank r: positive ranks above 1, negative below
        import math
        return [math.exp(r) for r in ranks_positive] + [math.exp(-r) for r in ranks_negative]

    def test_all_above_one_gives_two_to_the_minus_n(self):
        t = ex.wilcoxon_signed_rank(self.ratios(range(1, 10), []), "greater")
        self.assertEqual((t["n"], t["w_plus"], t["p"]), (9, 45.0, "0.001953"))

    def test_table_value_n9_w_minus_8(self):
        # P(W- <= 8) for n = 9 is 25/512 = 0.048828 (standard table: one-sided 0.05 critical value T = 8)
        t = ex.wilcoxon_signed_rank(self.ratios([1, 2, 3, 4, 5, 6, 7, 9], [8]), "greater")
        self.assertEqual((t["w_plus"], t["p"]), (37.0, "0.048828"))

    def test_two_sided_doubles_the_smaller_tail_and_ratio_one_is_dropped(self):
        t = ex.wilcoxon_signed_rank(self.ratios([], range(1, 9)) + [1.0], "two-sided")
        self.assertEqual((t["n"], t["w_plus"], t["p"]), (8, 0.0, "0.007812"))

    def test_tied_magnitudes_take_average_ranks(self):
        # |log| values 1, 1, 2: ranks 1.5, 1.5, 3; one negative tie -> W+ = 4.5
        import math
        t = ex.wilcoxon_signed_rank([math.e, 1 / math.e, math.e ** 2], "greater")
        self.assertEqual(t["w_plus"], 4.5)

    def test_dataset_tests_leave_out_the_tafeng_subsets(self):
        cells = [{"dataset": d, "remine_over_method": "2.000000", "method_over_no_memo": "0.900000"}
                 for d in ("A", "B", "TAFENG", "TAFENG_C20")]
        out = ex.dataset_tests(cells)
        self.assertEqual(sorted(out["remine_over_method"]["dataset_medians"]), ["A", "B", "TAFENG"])

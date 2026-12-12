# SPDX-License-Identifier: MIT
"""Tests of tools/summarize_campaign.py on records written here, with values derived by hand."""

import json
import pathlib
import sys
import tempfile
import unittest

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import summarize_campaign as sc  # noqa: E402

INVARIANT_HEADER = ["dataset", "split", "increments", "k", "rho", "arm", "round", "status", "match_t1",
                    "true_drop_t1", "ndb_visits", "tree_size", "records"]
COLUMNS_UPDATE_MEDIAN = sc.COLUMNS.index("update_s_median")
TIMING_HEADER = ["dataset", "split", "k", "rho", "arm", "rep", "round", "status", "round_ms", "peak_heap_mb"]


def invariant(arm, statuses, matches, drops, ndb, increments=2):
    return [dict(zip(INVARIANT_HEADER, ["D", "new-K2", str(increments), "10", "5", arm, str(r), s, m, d, str(v),
                                        str(10 + r), str(r)]))
            for r, (s, m, d, v) in enumerate(zip(statuses, matches, drops, ndb))]


def timing(arm, reps):
    """reps: one list per repetition of (status, ms, peak) per round."""
    return [dict(zip(TIMING_HEADER, ["D", "new-K2", "10", "5", arm, str(i + 1), str(r), s, str(ms), str(peak)]))
            for i, rounds in enumerate(reps) for r, (s, ms, peak) in enumerate(rounds)]


class SummarizeRun(unittest.TestCase):

    def test_a_finished_run(self):
        inv = invariant("T3", ["OK"] * 3, ["yes", "no", "yes"], ["na", "yes", "no"], [0, 4, 6])
        tim = timing("T3", [[("OK", 1000, 50), ("OK", 200, 60), ("OK", 300, 55)],
                            [("OK", 1200, 52), ("OK", 100, 61), ("OK", 300, 70)],
                            [("OK", 900, 40), ("OK", 400, 45), ("OK", 500, 45)]])
        row = sc.summarize_run(inv, tim)
        self.assertEqual(("OK", 3, 3, 1, 1, 10), (row["status"], row["rounds_finished"], row["rounds_compared"],
                                                   row["rounds_differing"], row["true_drop_rounds"],
                                                   row["unchanged_visits_update_rounds"]))
        # totals 1.5, 1.6, 1.8 s; update rounds 0.5, 0.4, 0.9 s
        self.assertEqual(("1.600", "1.500", "1.800"), (row["total_s_median"], row["total_s_min"], row["total_s_max"]))
        self.assertEqual(("0.500", "0.400", "0.900"), (row["update_s_median"], row["update_s_min"], row["update_s_max"]))
        self.assertEqual((3, "70.0", "12", "2"), (row["reps"], row["peak_heap_mb_max"], row["tree_size_last"],
                                                  row["records_last"]))

    def test_a_run_that_did_not_finish_has_no_time(self):
        inv = invariant("remine", ["OK", "OK", "DNF_TIME"], ["yes", "yes", "na"], ["na", "no", "no"], [0, 1, 5])
        tim = timing("remine", [[("OK", 1000, 50), ("OK", 9000, 80), ("DNF_TIME", 7200000, 90)]])
        row = sc.summarize_run(inv, tim)
        self.assertEqual(("DNF_TIME", 2, 2, 0), (row["status"], row["rounds_finished"], row["rounds_compared"], row["reps"]))
        self.assertEqual(("", "", ""), (row["total_s_median"], row["update_s_median"], row["update_s_max"]))
        self.assertEqual("90.0", row["peak_heap_mb_max"], "the peak of an unfinished run is still reported")
        self.assertEqual(1, row["unchanged_visits_update_rounds"], "only finished rounds are summed")

    def test_mining_from_scratch_compares_nothing(self):
        inv = invariant("T1", ["OK"] * 3, ["reference"] * 3, ["na", "yes", "no"], ["na", "na", "na"])
        row = sc.summarize_run(inv, timing("T1", [[("OK", 1, 1)] * 3]))
        self.assertEqual((0, 0, 1), (row["rounds_compared"], row["rounds_differing"], row["true_drop_rounds"]))
        self.assertEqual("", row["unchanged_visits_update_rounds"], "not applicable, so empty, not 0")

    def test_a_repetition_missing_a_round_is_not_summed(self):
        inv = invariant("T3", ["OK"] * 3, ["yes"] * 3, ["na"] * 3, [0, 0, 0])
        tim = timing("T3", [[("OK", 1000, 1), ("OK", 1000, 1), ("OK", 1000, 1)], [("OK", 10, 1), ("OK", 10, 1)]])
        row = sc.summarize_run(inv, tim)
        self.assertEqual((1, "3.000"), (row["reps"], row["total_s_median"]))


class Collect(unittest.TestCase):

    def write(self, base, record, name, rows, commit):
        d = base / record
        d.mkdir(parents=True, exist_ok=True)
        (d / "run_meta.json").write_text(json.dumps({"git_commit": commit}), encoding="utf-8")
        with open(d / name, "w", encoding="utf-8") as f:
            f.write(",".join(rows[0].keys()) + "\n")
            for r in rows:
                f.write(",".join(r.values()) + "\n")

    def test_records_of_other_code_and_unpaired_runs_are_named(self):
        with tempfile.TemporaryDirectory() as d:
            inv_tree, tim_tree = pathlib.Path(d) / "inv", pathlib.Path(d) / "tim"
            ok = invariant("T3", ["OK"] * 3, ["yes"] * 3, ["na"] * 3, [0, 0, 0])
            self.write(inv_tree, "r1", "a.csv", ok, "c1")
            self.write(tim_tree, "r1", "a.csv", timing("T3", [[("OK", 1, 1)] * 3]), "c1")
            self.write(inv_tree, "r2", "b.csv", invariant("T1", ["OK"] * 3, ["reference"] * 3, ["na"] * 3, ["na"] * 3), "c1")
            self.write(inv_tree, "r3", "c.csv", ok, "old")
            original = sc.campaign.same_code
            sc.campaign.same_code = lambda a, b, repo=None: a == b
            try:
                rows, other, unpaired = sc.collect(inv_tree, tim_tree, "c1")
            finally:
                sc.campaign.same_code = original
            self.assertEqual(["r1", "r2"], [r["record"] for r in rows])
            self.assertEqual(["r3"], other)
            self.assertEqual(["r2/b.csv"], unpaired)


    def test_by_note_keeps_processes_of_one_cell_and_refuses_runs_without_a_note(self):
        with tempfile.TemporaryDirectory() as d:
            inv_tree, tim_tree, out = pathlib.Path(d) / "inv", pathlib.Path(d) / "tim", pathlib.Path(d) / "out"
            ok = invariant("T3", ["OK"] * 3, ["yes"] * 3, ["na"] * 3, [0, 0, 0])
            for record, ms in (("r1", 1), ("r2", 2)):
                self.write(inv_tree, record, "a.csv", ok, "c1")
                self.write(tim_tree, record, "a.csv", timing("T3", [[("OK", ms, 1)] * 3]), "c1")
                (inv_tree / record / "run_meta.json").write_text(
                    json.dumps({"git_commit": "c1", "note": f"cell arm=T3 process={record[1]}"}), encoding="utf-8")
            original = sc.campaign.same_code
            sc.campaign.same_code = lambda a, b, repo=None: a == b
            base = ["--invariant-tree", str(inv_tree), "--timing-tree", str(tim_tree), "--commit", "c1", "--out", str(out)]
            try:
                with self.assertRaises(SystemExit):
                    sc.main(base)  # the same cell twice is refused without --by-note
                self.assertEqual(0, sc.main(base + ["--by-note"]))
                lines = (out / "campaign-runs.csv").read_text(encoding="utf-8").splitlines()
                self.assertEqual("note", lines[0].split(",")[-1])
                self.assertEqual(["cell arm=T3 process=1", "cell arm=T3 process=2"],
                                 sorted(line.split(",")[-1] for line in lines[1:]))
                self.assertEqual(["0.002", "0.004"], sorted(line.split(",")[COLUMNS_UPDATE_MEDIAN] for line in lines[1:]))
                (inv_tree / "r2" / "run_meta.json").write_text(json.dumps({"git_commit": "c1"}), encoding="utf-8")
                with self.assertRaises(SystemExit):
                    sc.main(base + ["--by-note"])  # a run without a note cannot be told apart
            finally:
                sc.campaign.same_code = original

if __name__ == "__main__":
    unittest.main()

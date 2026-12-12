# SPDX-License-Identifier: MIT
"""Tests of tools/campaign.py: every expected value is worked out by hand in the test."""

import pathlib
import sys
import tempfile
import unittest

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import campaign  # noqa: E402


def sample(round_, ms, status="OK"):
    return {"round": str(round_), "ms": str(ms), "status": status}


def calibrated(**overrides):
    row = {"chain_status": "OK", "rounds_not_full": "0", "round0_irregular_items": "5",
           "scratch_chain_estimate_s": 10.0}
    row.update(overrides)
    return row


class ScratchChainEstimate(unittest.TestCase):

    def test_constant_time_sums_over_every_round(self):
        # 1 s in every one of rounds 0..100: 101 s.
        samples = [sample(r, 1000) for r in (0, 25, 50, 75, 100)]
        self.assertAlmostEqual(101.0, campaign.scratch_chain_estimate(samples, 100))

    def test_linear_time_is_exact(self):
        # t(r) = r / 100 s: the sum over r = 0..100 is 5050 / 100 = 50.5 s.
        samples = [sample(r, r * 10) for r in (0, 25, 50, 75, 100)]
        self.assertAlmostEqual(50.5, campaign.scratch_chain_estimate(samples, 100))

    def test_a_sample_that_did_not_finish_gives_no_estimate(self):
        samples = [sample(r, 1000) for r in (0, 25, 50, 75)] + [sample(100, 120000, "DNF_TIME")]
        self.assertIsNone(campaign.scratch_chain_estimate(samples, 100))

    def test_samples_not_covering_the_chain_give_no_estimate(self):
        samples = [sample(r, 1000) for r in (0, 25, 50, 75)]
        self.assertIsNone(campaign.scratch_chain_estimate(samples, 100))


class ThresholdRule(unittest.TestCase):

    def test_each_condition_fails_on_its_own(self):
        self.assertTrue(campaign.passes(calibrated())[0])
        self.assertFalse(campaign.passes(calibrated(chain_status="DNF_TIME"))[0])
        self.assertFalse(campaign.passes(calibrated(rounds_not_full="1"))[0])
        self.assertFalse(campaign.passes(calibrated(round0_irregular_items="0"))[0])
        self.assertFalse(campaign.passes(calibrated(scratch_chain_estimate_s=None))[0])
        self.assertFalse(campaign.passes(calibrated(scratch_chain_estimate_s=campaign.RHO_CHAIN_BUDGET_SECONDS + 1))[0])
        self.assertTrue(campaign.passes(calibrated(scratch_chain_estimate_s=campaign.RHO_CHAIN_BUDGET_SECONDS))[0])

    def test_levels_are_the_ends_and_the_one_nearest_their_geometric_mean(self):
        # sqrt(5 * 100) = 22.4: 20 is nearest in log scale.
        self.assertEqual([5, 20, 100], campaign.choose_levels([5, 10, 20, 50, 100]))
        # sqrt(10 * 100) = 31.6 lies exactly between 20 and 50 in log scale; the smaller is taken.
        self.assertEqual([10, 20, 100], campaign.choose_levels([10, 20, 50, 100]))
        self.assertEqual([2000, 5000], campaign.choose_levels([2000, 5000]))
        self.assertEqual([], campaign.choose_levels([]))


class SelectRho(unittest.TestCase):

    def write_record(self, tree, timing, run_id, dataset, split, rho):
        import csv, pathlib
        (pathlib.Path(tree) / run_id).mkdir(parents=True)
        (pathlib.Path(timing) / run_id).mkdir(parents=True)
        head = ["dataset", "split", "increments", "rho", "chain_status", "rounds_not_full", "round0_irregular_items",
                "round0_items", "k_th_utility_falls"]
        with open(pathlib.Path(tree) / run_id / "calibration.csv", "w", newline="") as f:
            w = csv.writer(f)
            w.writerow(head)
            w.writerow([dataset, split, 4, rho, "OK", 0, 1, 5, 0])
        with open(pathlib.Path(timing) / run_id / "calibration-timing.csv", "w", newline="") as f:
            w = csv.writer(f)
            w.writerow(["rho", "what", "round", "ms", "status"])
            w.writerow([rho, "drop_aware_chain", "", 10, "OK"])
            for r in (0, 4):
                w.writerow([rho, "scratch_round", r, 10, "OK"])

    def test_records_of_one_dataset_on_two_splits_are_refused(self):
        import tempfile, types
        with tempfile.TemporaryDirectory() as d:
            tree, timing = d + "/inv", d + "/tim"
            self.write_record(tree, timing, "20260101T000001", "R", "day-D19", 100)
            self.write_record(tree, timing, "20260101T000002", "R", "new-K100", 200)
            self.write_record(tree, timing, "20260101T000003", "A", "new-K100", 10)
            with self.assertRaises(SystemExit) as e:
                campaign.select_rho(types.SimpleNamespace(tree=tree, timing_dir=timing, write=False))
            self.assertIn("R: day-D19, new-K100", str(e.exception))
            self.assertNotIn("A:", str(e.exception))

    def test_records_of_one_split_are_selected(self):
        import tempfile, types
        with tempfile.TemporaryDirectory() as d:
            tree, timing = d + "/inv", d + "/tim"
            self.write_record(tree, timing, "20260101T000001", "R", "new-K100", 100)
            self.write_record(tree, timing, "20260101T000002", "R", "new-K100", 200)
            self.assertEqual(0, campaign.select_rho(types.SimpleNamespace(tree=tree, timing_dir=timing, write=False)))


class Cells(unittest.TestCase):

    CAMPAIGN = {
        "datasets": {
            "A": {"kind": "spmf", "split": "A/{protocol}-K{K}"},
            "R": {"kind": "real", "split": "R/day-D1"},
            "R20": {"kind": "real", "split": "R/day-D1-c20", "rho_from": "R"},
            "M": {"kind": "spmf", "split": "M/{protocol}-K{K}"},
        },
        "rho_levels": {"A": {"levels": [10, 20, 50]}, "R": {"levels": [100, 200, 400]}},
        "scenarios": {
            "S": {"datasets": ["A", "R", "R20"], "protocols": ["new", "mix", "time"], "K": [10, 100], "k": [10, 50],
                  "rho": "mid", "arms": ["T3", "T1"]},
            "ALL": {"datasets": ["A"], "protocols": ["new"], "K": [100], "k": [10], "rho": "all", "arms": ["T1"]},
            "MISSING": {"datasets": ["A", "M"], "protocols": ["new"], "K": [100], "k": [10], "rho": "mid",
                        "arms": ["T1"]},
        },
    }

    def test_cells_of_a_scenario(self):
        cells, problems = campaign.cells(self.CAMPAIGN, "S")
        self.assertEqual([], problems)
        # A: 2 protocols x 2 values of K x 2 values of k at the middle level 20; R and R20: 2 values of k at 200.
        self.assertEqual(8 + 2 + 2, len(cells))
        self.assertIn(("A", "A/mix-K10", 50, 20), cells)
        self.assertIn(("R20", "R/day-D1-c20", 10, 200), cells)
        self.assertFalse(any(c[1].startswith("A/time") for c in cells))

    def test_all_levels(self):
        cells, _ = campaign.cells(self.CAMPAIGN, "ALL")
        self.assertEqual([10, 20, 50], [c[3] for c in cells])

    def test_a_dataset_without_thresholds_is_reported(self):
        cells, problems = campaign.cells(self.CAMPAIGN, "MISSING")
        self.assertEqual(1, len(cells))
        self.assertEqual(1, len(problems))
        self.assertIn("M", problems[0])

    def test_fixed_levels_overrides_and_exclusions(self):
        c = dict(self.CAMPAIGN)
        c["datasets"] = dict(self.CAMPAIGN["datasets"], R20={"kind": "real", "split": "R/day-D1-c20", "rho_fixed": [80]},
                             X={"kind": "real", "split": "X/w", "excluded": "measured reason"})
        c["scenarios"] = {
            "F": {"datasets": ["R20"], "protocols": ["time"], "K": [100], "k": [10], "rho": "mid", "arms": ["T1"]},
            "O": {"datasets": ["R", "A"], "protocols": ["new", "time"], "K": [100], "k": [10], "rho": "all",
                  "rho_override": {"R": [100]}, "arms": ["T1"]},
            "E": {"datasets": ["X", "R"], "protocols": ["time"], "K": [100], "k": [10], "rho": "mid", "arms": ["T1"]},
        }
        cells, problems = campaign.cells(c, "F")
        self.assertEqual([("R20", "R/day-D1-c20", 10, 80)], cells)
        cells, _ = campaign.cells(c, "O")
        # R: only the override 100; A: all three levels.
        self.assertEqual([("R", "R/day-D1", 10, 100)], [x for x in cells if x[0] == "R"])
        self.assertEqual([10, 20, 50], [x[3] for x in cells if x[0] == "A"])
        cells, problems = campaign.cells(c, "E")
        self.assertEqual(1, len(problems))
        self.assertIn("excluded", problems[0])
        self.assertEqual([("R", "R/day-D1", 10, 200)], cells)

    def test_a_substituted_dataset_takes_the_scenario_over(self):
        # The scenario S on A alone: protocols new and mix (time does not apply), 2 values of K, 2 of k, level 20.
        cells, problems = campaign.cells(self.CAMPAIGN, "S", substitute="A")
        self.assertEqual([], problems)
        self.assertEqual(8, len(cells))
        self.assertTrue(all(c[0] == "A" for c in cells))
        # A scenario of time splits only, on a dataset split by protocol, runs protocol new.
        timed = dict(self.CAMPAIGN, scenarios={"T": {"datasets": ["R"], "protocols": ["time"], "K": [100], "k": [10],
                                                     "rho": "mid", "arms": ["T1"]}})
        cells, _ = campaign.cells(timed, "T", substitute="A")
        self.assertEqual([("A", "A/new-K100", 10, 20)], cells)

    def test_mining_from_scratch_runs_first(self):
        self.assertEqual(["T1", "T3", "T2a"], campaign.arm_order(["T3", "T1", "T2a"]))
        self.assertEqual(["T1", "T3"], campaign.arm_order(["T3"]))

    def test_repetitions_follow_the_run_book(self):
        self.assertEqual(15, campaign.repetitions_for(0.999))
        self.assertEqual(10, campaign.repetitions_for(1.0))
        self.assertEqual(5, campaign.repetitions_for(10.0))
        self.assertEqual(5, campaign.repetitions_for(120.0))
        self.assertEqual(3, campaign.repetitions_for(120.5))


class RecordedFiles(unittest.TestCase):
    """One run's two files: the invariant rows of rounds 0..K and the paired timing rows."""

    HEADER = "increments,round,status,match_t1,true_drop_t1,theta_k"
    THEADER = "rep,round,status,round_ms"

    def write(self, rounds, timing_rounds=None, empty=False, reps=2):
        tmp = pathlib.Path(tempfile.mkdtemp())
        record = tmp / "inv" / "20261001T000000"
        record.mkdir(parents=True)
        lines = [self.HEADER] + [f"2,{r},OK,yes,no,{'' if empty and r == 1 else 5}" for r in rounds]
        (record / "cell.csv").write_text("\n".join(lines) + "\n")
        if timing_rounds is not None:
            paired = tmp / "tim" / "20261001T000000"
            paired.mkdir(parents=True)
            tl = [self.THEADER] + [f"{rep},{r},OK,1.0" for rep in range(1, reps + 1) for r in timing_rounds]
            (paired / "cell.csv").write_text("\n".join(tl) + "\n")
        return record / "cell.csv", tmp / "tim"

    def test_a_complete_run(self):
        f, tim = self.write([0, 1, 2], [0, 1, 2])
        problems, summary = campaign.check_files(f, tim)
        self.assertEqual([], problems)
        self.assertIn("reps=2", summary)

    def test_round_zero_missing(self):
        f, tim = self.write([1, 2], [1, 2])
        self.assertTrue(campaign.check_files(f, tim)[0])

    def test_an_empty_field(self):
        f, tim = self.write([0, 1, 2], [0, 1, 2], empty=True)
        self.assertTrue(campaign.check_files(f, tim)[0])

    def test_no_paired_timing_file(self):
        f, tim = self.write([0, 1, 2], None)
        self.assertTrue(campaign.check_files(f, tim)[0])

    def test_timing_rounds_that_differ(self):
        f, tim = self.write([0, 1, 2], [0, 1])
        self.assertTrue(campaign.check_files(f, tim)[0])


class TrialFactors(unittest.TestCase):

    def test_factors_by_k_and_by_split(self):
        chains = {
            ("S", "new-K100", 10, 20, "T1"): 10.0, ("S", "new-K100", 1000, 20, "T1"): 30.0,
            ("S", "new-K100", 10, 100, "T1"): 20.0, ("S", "new-K100", 1000, 100, "T1"): 80.0,
            ("S", "new-K100", 10, 20, "T3"): 4.0, ("S", "ext-K100", 10, 20, "T3"): 12.0,
            ("S", "mix-K100", 10, 20, "T3"): 2.0,
        }
        by_k, by_split = campaign.trial_factors(chains, "S", "new-K100")
        # k = 1000 against k = 10: 3.0 at rho 20, 4.0 at rho 100; the larger is kept.
        self.assertAlmostEqual(4.0, by_k["scratch"][1000])
        # ext: 12 / 4 = 3; mix: 2 / 4 = 0.5, raised to 1.
        self.assertAlmostEqual(3.0, by_split["incremental"]["ext-K100"])
        self.assertAlmostEqual(1.0, by_split["incremental"]["mix-K100"])


class ArmCostModel(unittest.TestCase):
    """The estimate costs every arm from a table; an arm the table does not hold is refused."""

    ARM_SOURCE = pathlib.Path(__file__).resolve().parent.parent / "src/main/java/experiments/Arm.java"

    def java_labels(self):
        import re
        labels = re.findall(r'^\s+[A-Z0-9_]+\("([^"]+)", Kind\.', self.ARM_SOURCE.read_text(encoding="utf-8"), re.M)
        self.assertGreater(len(labels), 10, "the arm labels were not found in Arm.java")
        return labels

    def test_the_table_holds_every_arm_of_the_runner_and_nothing_else(self):
        labels = self.java_labels()
        self.assertEqual(sorted(labels), sorted(campaign.ARM_COST))

    def test_the_new_arms_are_costed_from_the_right_base(self):
        self.assertEqual("scratch", campaign.ARM_COST["remine"])
        self.assertEqual("incremental", campaign.ARM_COST["T3-floor"])

    def test_the_campaign_file_has_no_problem(self):
        self.assertEqual([], campaign.scenario_problems(campaign.load_campaign()))

    def test_an_unknown_arm_or_a_bad_probe_is_refused(self):
        bad = {"scenarios": {
            "U": {"datasets": ["A"], "arms": ["T1", "T9"]},
            "P": {"kind": campaign.PROBE_KIND, "config": "fast", "time_limit_seconds": 0, "arms": ["T1"]},
            "K": {"kind": "other"},
            "OK": {"kind": campaign.PROBE_KIND, "config": "baseline", "time_limit_seconds": 60},
        }, "batch_order": ["U", "P", "K", "OK"]}
        problems = campaign.scenario_problems(bad)
        self.assertEqual(5, len(problems), problems)
        self.assertTrue(any("T9" in p for p in problems))
        self.assertFalse(any(p.startswith("OK") for p in problems))

    def test_arm_factors_take_the_largest_ratio_to_the_base(self):
        # The larger ratio comes first, so keeping the last ratio instead of the largest gives another value.
        chains = {
            ("S", "new-K100", 10, 100, "T1"): 20.0, ("S", "new-K100", 10, 100, "remine"): 30.0,
            ("S", "new-K100", 10, 20, "T1"): 10.0, ("S", "new-K100", 10, 20, "remine"): 13.0,
            ("S", "new-K100", 10, 20, "T3"): 4.0, ("S", "new-K100", 10, 20, "T3-floor"): 5.0,
            ("S", "new-K100", 10, 50, "T3-floor"): 9.0,
        }
        f = campaign.arm_factors(chains)
        # remine: 13/10 = 1.3 and 30/20 = 1.5; T3-floor: 5/4 = 1.25, the rho 50 cell has no T3.
        self.assertEqual({"remine": 1.5, "T3-floor": 1.25}, f)
        with self.assertRaises(SystemExit):
            campaign.arm_factors({("S", "new-K100", 10, 20, "T9"): 1.0})

    def test_a_cell_timed_twice_costs_the_larger_time(self):
        with tempfile.TemporaryDirectory() as d:
            for sub, ms in (("a", 9000), ("b", 5000)):
                rec = pathlib.Path(d) / sub / "20261001T000000"
                rec.mkdir(parents=True)
                (rec / "c.csv").write_text(f"dataset,split,k,rho,arm,rep,round_ms\nS,new-K100,10,20,T1,1,{ms}\n")
            key = ("S", "new-K100", 10, 20, "T1")
            self.assertEqual({key: 9.0}, campaign.trial_chain_seconds([pathlib.Path(d) / "a"]))
            # Both orders: the larger time whichever directory comes first.
            self.assertEqual({key: 9.0}, campaign.trial_chain_seconds([pathlib.Path(d) / "a", pathlib.Path(d) / "b"]))
            self.assertEqual({key: 9.0}, campaign.trial_chain_seconds([pathlib.Path(d) / "b", pathlib.Path(d) / "a"]))


class RegularityFilterProbeScenario(unittest.TestCase):

    CAMPAIGN = {
        "datasets": {"A": {"kind": "spmf", "split": "A/{protocol}-K{K}"}, "B": {"kind": "spmf", "split": "B/{protocol}-K{K}"}},
        "rho_levels": {"A": {"levels": [10, 20, 50]}, "B": {"levels": [7]}},
        "scenarios": {"P": {"kind": campaign.PROBE_KIND, "datasets": ["A", "B"], "k": [10], "rho": "mid",
                            "config": "baseline", "time_limit_seconds": 60}},
    }

    def test_one_cell_per_dataset_on_the_whole_database(self):
        cells, problems = campaign.cells(self.CAMPAIGN, "P")
        self.assertEqual([], problems)
        self.assertEqual([("A", "A/full.csv", 10, 20), ("B", "B/full.csv", 10, 7)], cells)
        self.assertEqual([campaign.PROBE_ARM], campaign.scenario_arms(self.CAMPAIGN["scenarios"]["P"]))
        self.assertEqual("A__full__k10__rho20__regularity-filters.csv",
                         campaign.cell_file("A", "A/full.csv", 10, 20, campaign.PROBE_ARM))

    HEADER = ("dataset,k,max_reg,config,max_expansions,variant,status,expanded,projected,cut_pair_regularity,"
              "cut_parent_occurrence,cut_regularity,cut_bound,tree,top_k_agrees")

    def write(self, rows):
        f = pathlib.Path(tempfile.mkdtemp()) / "p.csv"
        f.write_text(self.HEADER + "\n" + "\n".join(rows) + "\n")
        return f

    def row(self, variant, status="done", expanded=630, projected=100, agrees="yes"):
        return f"A,10,20,baseline,0,{variant},{status},{expanded},{projected},1,2,3,4,633,{agrees}"

    def complete(self):
        return [self.row("no_filter", agrees="first"), self.row("pair_regularity"), self.row("parent_occurrences"),
                self.row("both")]

    def test_a_complete_probe_and_each_fault(self):
        self.assertEqual([], campaign.check_probe_file(self.write(self.complete()))[0])
        faults = {
            "a run stopped": lambda r: r[:1] + [self.row("pair_regularity", status="time_limit")] + r[2:],
            "expansions differ": lambda r: r[:3] + [self.row("both", expanded=631)],
            "top-k differ": lambda r: r[:3] + [self.row("both", agrees="no")],
            "a variant missing": lambda r: r[:3],
            "variants out of order": lambda r: [r[1], r[0]] + r[2:],
            "an empty field": lambda r: r[:3] + [self.row("both").replace(",633,", ",,")],
        }
        for what, fault in faults.items():
            self.assertTrue(campaign.check_probe_file(self.write(fault(self.complete())))[0], what)


class ChainCost(unittest.TestCase):
    """One run's cost: its own trial chain, else its base's trial chain or the calibration, times its factor."""

    CAL = {"scratch_chain_estimate_s": 100.0, "drop_aware_chain_ms": 20000.0}

    def cost(self, arm, cell, cal=None, chains=None, factors=None, by_k=None, by_split=None):
        notes, unmeasured = set(), set()
        t = campaign.chain_seconds(arm, cell, True, cal, chains or {}, factors or {}, by_k, by_split, notes, unmeasured)
        return t, notes, unmeasured

    def test_each_source_in_order(self):
        cell = ("S", "new-K100", 10, 20)
        # The calibration: T1 by the scratch estimate, T3 by the drop-aware chain.
        self.assertEqual(100.0, self.cost("T1", cell, self.CAL)[0])
        self.assertEqual(20.0, self.cost("T3", cell, self.CAL)[0])
        # An arm without a factor costs its base, flagged.
        t, _, unmeasured = self.cost("remine", cell, self.CAL)
        self.assertEqual((100.0, {"remine"}), (t, unmeasured))
        # With a factor: 100 x 0.5.
        self.assertEqual(50.0, self.cost("remine", cell, self.CAL, factors={"remine": 0.5})[0])
        # The base's trial chain at the cell replaces the calibration: 30 x 0.5.
        chains = {("S", "new-K100", 10, 20, "T1"): 30.0}
        self.assertEqual(15.0, self.cost("remine", cell, self.CAL, chains, {"remine": 0.5})[0])
        # The arm's own trial chain at the cell wins over everything.
        chains[("S", "new-K100", 10, 20, "remine")] = 7.0
        self.assertEqual(7.0, self.cost("remine", cell, self.CAL, chains, {"remine": 0.5})[0])

    def test_no_calibration_is_uncosted_unless_a_trial_chain_covers_the_cell(self):
        cell = ("C20", "new-K100", 10, 200)
        self.assertEqual(campaign.UNCOSTED, self.cost("T3", cell)[0])
        self.assertEqual(campaign.UNCOSTED, self.cost("T3-floor", cell)[0])
        chains = {("C20", "new-K100", 10, 200, "T3"): 8.0}
        self.assertEqual(8.0, self.cost("T3", cell, None, chains)[0])
        self.assertEqual(10.0, self.cost("T3-floor", cell, None, chains, {"T3-floor": 1.25})[0])

    def test_a_calibration_that_did_not_finish_is_a_predicted_dnf(self):
        cal = {"scratch_chain_estimate_s": None, "drop_aware_chain_ms": None}
        self.assertIsNone(self.cost("T1", ("S", "new-K100", 10, 20), cal)[0])

    def test_k_factors_apply_to_the_calibration_only(self):
        by_k = {"scratch": {50: 2.0}, "incremental": {}}
        by_split = {"scratch": {}, "incremental": {}}
        self.assertEqual(200.0, self.cost("T1", ("S", "new-K100", 50, 20), self.CAL, by_k=by_k, by_split=by_split)[0])
        chains = {("S", "new-K100", 50, 20, "T1"): 30.0}
        self.assertEqual(30.0, self.cost("T1", ("S", "new-K100", 50, 20), self.CAL, chains, by_k=by_k,
                                         by_split=by_split)[0])


class Batches(unittest.TestCase):
    """The rules of `campaign.py batch`, on a small campaign: the order of the runs, the factor of the machine, the
    budget, and the batch order every scenario must be named in."""

    CAMPAIGN = {
        "datasets": {"A": {"kind": "spmf", "split": "A/{protocol}-K{K}"}, "B": {"kind": "spmf", "split": "B/{protocol}-K{K}"}},
        "rho_levels": {"A": {"levels": [10, 20, 30]}, "B": {"levels": [5, 6, 7]}},
        "scenarios": {
            "X": {"datasets": ["A"], "protocols": ["new"], "K": [100], "k": [10], "rho": "mid", "arms": ["T1", "T3"]},
            "Y": {"datasets": ["A", "B"], "protocols": ["new"], "K": [100], "k": [10], "rho": "mid",
                  "arms": ["T3", "remine", "T1"]},
        },
        "batch_order": ["Y", "X"],
    }

    def test_runs_follow_the_batch_order_scratch_first_and_a_shared_run_once(self):
        runs = campaign.batch_runs(self.CAMPAIGN)
        self.assertEqual([
            ("Y", "A", "A/new-K100", 10, 20, "T1"), ("Y", "A", "A/new-K100", 10, 20, "T3"),
            ("Y", "A", "A/new-K100", 10, 20, "remine"),
            ("Y", "B", "B/new-K100", 10, 6, "T1"), ("Y", "B", "B/new-K100", 10, 6, "T3"),
            ("Y", "B", "B/new-K100", 10, 6, "remine"),
        ], runs, "scenario X adds nothing: both of its runs are runs of Y")

    def test_the_machine_factor_is_a_ratio_of_sums(self):
        self.assertEqual((1.0, 0), campaign.machine_factor([]))
        self.assertEqual((1.5, 2), campaign.machine_factor([(10.0, 10.0), (50.0, 30.0)]))
        self.assertEqual((2.0, 1), campaign.machine_factor([(4.0, 2.0), (9.0, None), (9.0, 0)]),
                         "a run without an estimate does not count")

    def test_the_budget(self):
        self.assertTrue(campaign.fits(0, 99999, 10, 0), "the first run of a batch always starts")
        self.assertTrue(campaign.fits(6, 4, 10, 1), "ending exactly at the budget fits")
        self.assertFalse(campaign.fits(6, 4.5, 10, 1))

    def test_a_batch_plan(self):
        runs = campaign.batch_runs(self.CAMPAIGN)
        est = {r[1:]: 100.0 for r in runs}
        est[runs[2][1:]] = None
        recorded = {runs[0]}
        start, left = campaign.plan_batch(runs, lambda r: r in recorded, est, 2.0, 1000.0, 300)
        # 200 + 200 + 600 (no estimate: one time limit of 300, times 2) = 1000, the budget; then nothing fits.
        self.assertEqual(runs[1:4], start)
        self.assertEqual(runs[4:], left)
        start, left = campaign.plan_batch(runs, lambda r: True, est, 2.0, 1000.0, 300)
        self.assertEqual(([], []), (start, left), "nothing left to run")
        start, left = campaign.plan_batch(runs, lambda r: False, {r[1:]: 5000.0 for r in runs}, 1.0, 1000.0, 300)
        self.assertEqual([runs[0]], start, "a run longer than the budget still runs, alone")

    def test_the_batch_order_must_name_every_scenario_once(self):
        for order in (["Y"], ["Y", "X", "Z"], ["Y", "X", "X"]):
            problems = campaign.scenario_problems(dict(self.CAMPAIGN, batch_order=order))
            self.assertTrue(any("batch_order" in p for p in problems), order)
        self.assertEqual([], [p for p in campaign.scenario_problems(self.CAMPAIGN) if "batch_order" in p])

    def test_the_campaign_batch_order_covers_every_scenario(self):
        c = campaign.load_campaign()
        self.assertEqual(sorted(c["scenarios"]), sorted(c["batch_order"]))
        self.assertEqual("KB3", c["batch_order"][-1], "KB3, three quarters of the campaign, runs last")

    def test_wall_seconds(self):
        self.assertEqual(90.0, campaign.wall_seconds({"started_at": "2026-10-17T10:00:00", "finished_at": "2026-10-17T10:01:30"}))
        self.assertIsNone(campaign.wall_seconds({"started_at": "2026-10-17T10:00:00"}))


class SameCode(unittest.TestCase):
    """Two commits run the same code when they differ only in the result trees."""

    def git(self, repo, *args):
        import subprocess
        out = subprocess.run(["git", *args], cwd=repo, capture_output=True, text=True, check=True)
        return out.stdout.strip()

    def commit(self, repo, path, text):
        (repo / path).parent.mkdir(parents=True, exist_ok=True)
        (repo / path).write_text(text)
        self.git(repo, "add", "-A")
        self.git(repo, "-c", "user.name=t", "-c", "user.email=t@t", "commit", "-q", "--no-verify", "-m", path)
        return self.git(repo, "rev-parse", "HEAD")

    def test_records_only_is_the_same_code_and_a_source_change_is_not(self):
        repo = pathlib.Path(tempfile.mkdtemp())
        self.git(repo, "init", "-q")
        c0 = self.commit(repo, "src/A.java", "class A {}")
        c1 = self.commit(repo, "results/r1/x.csv", "1")
        c2 = self.commit(repo, "results-invariant/r1/x.csv", "1")
        c3 = self.commit(repo, "src/A.java", "class A { int x; }")
        c4 = self.commit(repo, "results-probe/r2/x.csv", "2")
        self.assertTrue(campaign.same_code(c0, c0, repo))
        self.assertTrue(campaign.same_code(c0, c2, repo))
        self.assertTrue(campaign.same_code(c2, c0, repo))
        self.assertFalse(campaign.same_code(c2, c3, repo))
        self.assertTrue(campaign.same_code(c3, c4, repo))
        self.assertFalse(campaign.same_code(c0, c4, repo))
        self.assertFalse(campaign.same_code(c0, "0" * 40, repo))
        self.assertFalse(campaign.same_code(None, c0, repo))

    def test_a_tree_whose_name_only_starts_like_a_result_tree_is_code(self):
        repo = pathlib.Path(tempfile.mkdtemp())
        self.git(repo, "init", "-q")
        c0 = self.commit(repo, "src/A.java", "class A {}")
        c1 = self.commit(repo, "results-tools/t.py", "x = 1")
        self.assertFalse(campaign.same_code(c0, c1, repo))


if __name__ == "__main__":
    unittest.main()

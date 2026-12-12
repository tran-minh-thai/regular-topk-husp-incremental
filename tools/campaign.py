#!/usr/bin/env python3
# SPDX-License-Identifier: MIT
"""Plan and run the experiment campaign described in experiments/campaign.json.

Every run is generated from that file, never written by hand: a scenario names
datasets, protocols, numbers of batches K, values of k, which regularity
thresholds (all three calibrated levels, or the middle one) and arms. A cell is
(dataset, split, k, threshold); in every cell mining from scratch (arm T1) runs
first, because every other arm is compared with the file it writes.

Commands:

  select-rho CALIBRATION_TREE TIMING_DIR [--write]
      Reads the calibration records (checks.RegularityCalibration) and their
      paired timing records, and chooses three thresholds per dataset by the
      rule fixed below. With --write, stores them in campaign.json.

  plan SCENARIO [--datasets A,B] [--k K,...] [--substitute DATASET]
      Prints the runs of a scenario, and any split missing on disk.

  run SCENARIO --invariant-into DIR --timing-into DIR [--datasets A,B] [--k K,...] [--substitute DATASET]
      [--reps N|auto] [--timeout-seconds S] [--heap 8g] [--warmup-rounds N] [--force] [--dry-run]
      Runs them through tools/run_and_record.py. A run whose file already
      exists under DIR for the current commit is skipped (--force runs it
      again). A run of an exact arm that differs from mining from scratch
      stops the campaign; so does a run that is not deterministic.

  status SCENARIO --invariant-into DIR --timing-into DIR [--datasets A,B] [--substitute DATASET] [--any-commit]
      For every run the scenario generates: is it recorded (at the current commit, unless --any-commit),
      does its file hold one row per round 0..K with every column filled, does its paired timing file
      hold the same rounds for every repetition, did it finish, did it agree with mining from scratch.
      Exits non-zero when a run is missing or a file is incomplete.

  estimate CALIBRATION_TREE TIMING_DIR [--trial-timing DIR ... --trial-dataset NAME] [--ignore-trial-arm ARM ...]
      [--write-runs]
      The cost of every scenario on the machine the timings come from, from
      the calibration (and trial) timings; see the function for the model.
      With --write-runs, also writes the cost of every run to
      experiments/run_estimates.json, which batch reads.

  batch [--hours 5] [--dry-run] [--no-git]
      Runs the next runs of the whole campaign, scenario by scenario in the
      order of batch_order in campaign.json, for about the given hours, then
      commits the records and pushes them. Run the same command again for the
      next batch; recorded runs are skipped. See the function for the rules.

A scenario of kind regularity-filter-probe runs checks.RegularityFilterProbe instead of the arms: one static
mining of each dataset's whole database, four times (neither regularity filter applied before the projection,
each one, both), counting the projections built. Its runs complete or are reported as not finished, so what
they count does not depend on the machine, and they keep no timing.

The threshold rule (fixed before the calibration of all datasets was read):
a threshold passes when the drop-aware chain finished, the top-k (k = 10) is
full in every round, some item is not regular in the initial part, and the
estimated time of mining from scratch over the whole chain (trapezoid over the
five sampled rounds, all of which finished) is at most RHO_CHAIN_BUDGET_SECONDS
on the calibrating machine. The levels are the smallest passing threshold, the
largest, and the passing one closest to their geometric mean.
"""

import argparse
import csv
import json
import math
import os
import pathlib
import subprocess
import sys

ROOT = pathlib.Path(__file__).resolve().parent.parent
CAMPAIGN = ROOT / "experiments" / "campaign.json"
RHO_CHAIN_BUDGET_SECONDS = 3600
EXACT_FAILURE, DNF, NONDETERMINISTIC, REGULARITY_GAIN = 1, 3, 4, 5
NOT_AT_THE_SAME_POINT = 6

# Which measured chain the estimate costs an arm from: mining from scratch (T1, by the calibration's trapezoid
# estimate) or the drop-aware chain (T3, measured). An arm missing here is refused, never costed as a default:
# a new arm used to be costed silently as the drop-aware chain because its name was not T1. Must hold every
# label of experiments.Arm, and nothing else (checked by the tests).
ARM_COST = {
    "T1": "scratch", "T1-EUCS": "scratch", "remine": "scratch",
    "T3": "incremental", "T2a": "incremental", "T2a-certified": "incremental", "T2a-repaired": "incremental",
    "T2b": "incremental",
    "T3-full-reexpansion": "incremental", "T3-no-ldb-ndb": "incremental", "T3-no-reset": "incremental", "T3-no-pair-filter": "incremental",
    "T3-no-parent-filter": "incremental", "T3-always-reexpand": "incremental", "T3-no-strategy-2": "incremental",
    "T3-lookahead": "incremental", "T3-hybrid": "incremental", "T3-round-choice": "incremental", "T3-projection-cache": "incremental",
    "T3-round-choice-cache": "incremental", "T3-regular-records": "incremental",
    "T3-irregular-memo": "incremental", "T3-irregular-memo-unboxed": "incremental",
    "T3-irregular-memo-gated": "incremental", "T3-irregular-memo-gated-full-reexpansion": "incremental",
    "T3-irregular-memo-gated-no-ldb-ndb": "incremental", "T3-irregular-memo-gated-no-reset": "incremental",
    "T3-irregular-memo-gated-no-pair-filter": "incremental", "T3-irregular-memo-gated-no-parent-filter": "incremental",
    "T3-irregular-memo-gated-always-reexpand": "incremental", "T3-irregular-memo-gated-no-strategy-2": "incremental", "T3-irregular-memo-gated-closing": "incremental", "T3-kprime-1.5k": "incremental",
    "T3-kprime-2k": "incremental", "T3-floor": "incremental",
}
MEASURED_BASE = {"scratch": "T1", "incremental": "T3"}
PROBE_KIND = "regularity-filter-probe"
PROBE_ARM = "regularity-filters"
PROBE_VARIANTS = ["no_filter", "pair_regularity", "parent_occurrences", "both"]
PROBE_CONFIGS = ("baseline", "full")


def load_campaign():
    return json.loads(CAMPAIGN.read_text(encoding="utf-8"))


def scenario_problems(campaign):
    """Why scenarios of the campaign cannot be planned: an arm the cost model does not know, a probe scenario
    without its settings, a batch order that does not name every scenario exactly once. Empty when every scenario
    can."""
    out = []
    order = campaign.get("batch_order", [])
    if sorted(order) != sorted(campaign["scenarios"]):
        missing = sorted(set(campaign["scenarios"]) - set(order))
        extra = sorted(set(order) - set(campaign["scenarios"]))
        twice = sorted({s for s in order if order.count(s) > 1})
        out.append(f"batch_order must name every scenario once: missing {missing}, unknown {extra}, twice {twice}")
    for name, spec in campaign["scenarios"].items():
        if spec.get("kind") == PROBE_KIND:
            if spec.get("config") not in PROBE_CONFIGS:
                out.append(f"{name}: probe configuration {spec.get('config')!r} is not one of {', '.join(PROBE_CONFIGS)}")
            if not isinstance(spec.get("time_limit_seconds"), int) or spec["time_limit_seconds"] <= 0:
                out.append(f"{name}: probe needs a positive integer time_limit_seconds")
            if "arms" in spec:
                out.append(f"{name}: a probe scenario runs no arms, but names {spec['arms']}")
        elif "kind" in spec:
            out.append(f"{name}: unknown scenario kind {spec['kind']!r}")
        else:
            unknown = [a for a in spec["arms"] if a not in ARM_COST]
            if unknown:
                out.append(f"{name}: arm(s) {', '.join(unknown)} unknown to the cost model (ARM_COST in tools/campaign.py)")
    return out


def is_probe(spec):
    return spec.get("kind") == PROBE_KIND


def scenario_arms(spec):
    """What runs in every cell of a scenario: the probe, or the arms with mining from scratch first."""
    return [PROBE_ARM] if is_probe(spec) else arm_order(spec["arms"])


def shown(path):
    path = pathlib.Path(path).resolve()
    return path.relative_to(ROOT).as_posix() if path.is_relative_to(ROOT) else path.name


# ----------------------------------------------------------------------------------------------------
# threshold selection
# ----------------------------------------------------------------------------------------------------

def read_csv(path):
    with open(path, newline="", encoding="utf-8") as f:
        return list(csv.DictReader(f))


def calibration_rows(tree, timing_dir):
    """Rows of every calibration record, each with the estimated chain time of mining from scratch."""
    tree = pathlib.Path(tree)
    timing_dir = pathlib.Path(timing_dir)
    out = []
    for record in sorted(p for p in tree.iterdir() if p.is_dir()):
        counts = record / "calibration.csv"
        if not counts.is_file():
            sys.exit(f"refusing: {shown(counts)} does not exist")
        timing = timing_dir / record.name / "calibration-timing.csv"
        if not timing.is_file():
            sys.exit(f"refusing: no paired timing record {record.name} under {shown(timing_dir)}")
        times = read_csv(timing)
        for row in read_csv(counts):
            samples = [t for t in times if t["rho"] == row["rho"] and t["what"] == "scratch_round"]
            chain = [t for t in times if t["rho"] == row["rho"] and t["what"] == "drop_aware_chain"]
            row["record"] = record.name
            row["drop_aware_chain_ms"] = float(chain[0]["ms"]) if chain else None
            row["scratch_chain_estimate_s"] = scratch_chain_estimate(samples, int(row["increments"]))
            last = [s for s in samples if int(s["round"]) == int(row["increments"]) and s["status"] == "OK"]
            row["scratch_last_round_s"] = float(last[0]["ms"]) / 1000.0 if last else None
            out.append(row)
    return out


def scratch_chain_estimate(samples, increments):
    """Seconds over rounds 0..K by the trapezoid rule through the sampled rounds; None unless all finished."""
    if len(samples) < 2 or any(s["status"] != "OK" for s in samples):
        return None
    points = sorted((int(s["round"]), float(s["ms"]) / 1000.0) for s in samples)
    if points[0][0] != 0 or points[-1][0] != increments:
        return None
    total = 0.0
    for (r0, t0), (r1, t1) in zip(points, points[1:]):
        total += (r1 - r0) * (t0 + t1) / 2.0
    return total + (points[0][1] + points[-1][1]) / 2.0


def passes(row):
    """(passes, reason) for one calibrated threshold, by the rule in the module comment."""
    if row["chain_status"] != "OK":
        return False, "drop-aware chain " + row["chain_status"]
    if int(row["rounds_not_full"]) > 0:
        return False, f"top-k not full in {row['rounds_not_full']} rounds"
    if int(row["round0_irregular_items"]) == 0:
        return False, "no item irregular in the initial part"
    estimate = row["scratch_chain_estimate_s"]
    if estimate is None:
        return False, "a sample of mining from scratch did not finish"
    if estimate > RHO_CHAIN_BUDGET_SECONDS:
        return False, f"mining from scratch estimated {estimate:.0f} s over the chain"
    return True, "passes"


def choose_levels(passing):
    if not passing:
        return []
    low, high = min(passing), max(passing)
    target = math.sqrt(low * high)
    mid = min(passing, key=lambda r: (abs(math.log(r) - math.log(target)), r))
    return sorted({low, mid, high})


def select_rho(args):
    rows = calibration_rows(args.tree, args.timing_dir)
    by_dataset = {}
    for row in rows:
        by_dataset.setdefault(row["dataset"], []).append(row)
    mixed = {d: sorted({r["split"] for r in items}) for d, items in by_dataset.items()
             if len({r["split"] for r in items}) > 1}
    if mixed:
        # Thresholds calibrated on different splits of one dataset are not one calibration: choosing among
        # them would mix databases. Retire the superseded records to another tree first.
        sys.exit("refusing: calibration records of one dataset on several splits: "
                 + "; ".join(f"{d}: {', '.join(s)}" for d, s in sorted(mixed.items())))
    chosen = {}
    for dataset, items in sorted(by_dataset.items()):
        print(f"{dataset} ({items[0]['split']}, K={items[0]['increments']}):")
        passing = []
        for row in sorted(items, key=lambda r: int(r["rho"])):
            if row["chain_status"] == "SKIPPED":
                print(f"  rho={row['rho']:>6}: skipped by the calibration (a smaller threshold ran past both limits)")
                continue
            ok, reason = passes(row)
            est = row["scratch_chain_estimate_s"]
            print(f"  rho={row['rho']:>6}: {'PASS' if ok else 'fail'} -- {reason}; irregular items in the initial part "
                  f"{row['round0_irregular_items']}/{row['round0_items']}; k-th utility falls {row['k_th_utility_falls']}; "
                  f"scratch chain estimate {'n/a' if est is None else f'{est:.1f} s'} [record {row['record']}]")
            if ok:
                passing.append(int(row["rho"]))
        levels = choose_levels(passing)
        note = "" if len(levels) == 3 else f"  ONLY {len(levels)} LEVEL(S)"
        print(f"  levels: {levels}{note}")
        chosen[dataset] = {"levels": levels, "records": sorted({r["record"] for r in items})}
    if args.write:
        campaign = load_campaign()
        campaign["rho_levels"] = chosen
        CAMPAIGN.write_text(json.dumps(campaign, indent=2) + "\n", encoding="utf-8")
        print(f"written to {shown(CAMPAIGN)}")
    return 0


# ----------------------------------------------------------------------------------------------------
# planning
# ----------------------------------------------------------------------------------------------------

def levels_of(campaign, dataset, which):
    fixed = campaign["datasets"][dataset].get("rho_fixed")
    if fixed:
        levels = fixed
        if which == "all":
            return levels
        if which == "mid":
            return [levels[len(levels) // 2]]
        sys.exit(f"refusing: unknown threshold choice '{which}'")
    source = campaign["datasets"][dataset].get("rho_from", dataset)
    entry = campaign["rho_levels"].get(source)
    if not entry or not entry["levels"]:
        return None
    levels = entry["levels"]
    if which == "all":
        return levels
    if which == "mid":
        return [levels[len(levels) // 2]]
    sys.exit(f"refusing: unknown threshold choice '{which}'")


def cells(campaign, scenario, datasets_filter=None, k_filter=None, substitute=None):
    """(dataset, split path, k, rho) of a scenario, in order; missing thresholds are reported, not skipped.

    With substitute, the scenario runs on that one dataset instead of its own (a trial run); a scenario of
    time-split datasets only then uses protocol new on a dataset split by protocol.
    """
    spec = dict(campaign["scenarios"][scenario])
    if substitute and is_probe(spec):
        spec["datasets"] = [substitute]
    elif substitute:
        spec["datasets"] = [substitute]
        if campaign["datasets"][substitute]["kind"] == "spmf" and not set(spec["protocols"]) & {"new", "ext", "mix"}:
            spec["protocols"] = ["new"]
    out, problems = [], []
    for dataset in spec["datasets"]:
        if datasets_filter and dataset not in datasets_filter:
            continue
        d = campaign["datasets"][dataset]
        if d.get("excluded"):
            problems.append(f"{dataset}: excluded from the experiments ({d['excluded']})")
            continue
        override = spec.get("rho_override", {}).get(dataset)
        levels = override if override else levels_of(campaign, dataset, spec["rho"])
        if levels is None:
            problems.append(f"{dataset}: no calibrated thresholds in campaign.json")
            continue
        if is_probe(spec):
            splits = [f"{dataset}/full.csv"]
        elif d["kind"] == "spmf":
            splits = [d["split"].format(protocol=p, K=K) for p in spec["protocols"] if p in ("new", "ext", "mix")
                      for K in spec["K"]]
        else:
            splits = [d["split"]] if "time" in spec["protocols"] else []
        for split in splits:
            for k in spec["k"]:
                if k_filter and k not in k_filter:
                    continue
                for rho in levels:
                    out.append((dataset, split, k, rho))
    return out, problems


def arm_order(arms):
    return ["T1"] + [a for a in arms if a != "T1"]


def cell_file(dataset, split, k, rho, arm):
    if arm == PROBE_ARM:
        return f"{dataset}__full__k{k}__rho{rho}__{arm}.csv"
    return f"{dataset}__{pathlib.PurePosixPath(split).name}__k{k}__rho{rho}__{arm}.csv"


def head_commit():
    return subprocess.run(["git", "rev-parse", "HEAD"], capture_output=True, text=True, cwd=ROOT).stdout.strip()


# Trees that hold records, not code: a commit that only adds records there runs the same code.
RESULT_TREES = ("results", "results-invariant", "results-probe")
_same_code = {}


def same_code(a, b, repo=ROOT):
    """Whether two commits hold the same code: equal, or differing only under the result trees. Committing the
    records of one scenario moves HEAD; without this, every run recorded before that commit would count as made
    by other code, and a run shared with the next scenario would run again. An unknown commit is not the same."""
    if a == b:
        return True
    if not a or not b:
        return False
    key = (a, b, str(repo))
    if key not in _same_code:
        command = ["git", "diff", "--quiet", a, b, "--", "."] + [f":(exclude){t}" for t in RESULT_TREES]
        _same_code[key] = subprocess.run(command, cwd=repo, capture_output=True).returncode == 0
    return _same_code[key]


def existing(tree, name, commit):
    """Files with this name under tree/<run id>/ written by the code of this commit, newest first."""
    found = []
    tree = pathlib.Path(tree)
    if not tree.is_dir():
        return found
    for record in sorted((p for p in tree.iterdir() if p.is_dir()), reverse=True):
        meta = record / "run_meta.json"
        if (record / name).is_file() and meta.is_file():
            if same_code(json.loads(meta.read_text(encoding="utf-8")).get("git_commit"), commit):
                found.append(record / name)
    return found


def plan(args):
    campaign = load_campaign()
    root = pathlib.Path(os.path.expanduser(campaign["data_root"]))
    todo, problems = cells(campaign, args.scenario, args.datasets, args.k, args.substitute)
    arms = scenario_arms(campaign["scenarios"][args.scenario])
    for p in problems:
        print("PROBLEM:", p)
    missing = sorted({split for _, split, _, _ in todo if not (root / split).exists()})
    for m in missing:
        print("MISSING SPLIT:", m)
    for dataset, split, k, rho in todo:
        print(f"{args.scenario} {dataset} {split} k={k} rho={rho}: {' '.join(arms)}")
    print(f"{args.scenario}: {len(todo)} cells x {len(arms)} arms = {len(todo) * len(arms)} runs")
    return 1 if problems or missing else 0


def run_settings(campaign, args):
    """Repetitions, time limit, heap and warm-up rounds of a run: the command line's, else campaign.json's."""
    return {"reps": getattr(args, "reps", None) or campaign["reps"],
            "timeout": getattr(args, "timeout_seconds", None) or campaign["timeout_seconds"],
            "heap": getattr(args, "heap", None) or campaign["heap"],
            "warmup": campaign["warmup_rounds"] if getattr(args, "warmup_rounds", None) is None else args.warmup_rounds}


def run_one(campaign, scenario, key, settings, commit, invariant_into, timing_into, force=False, dry_run=False):
    """One run of a scenario, key = (dataset, split, k, rho, arm): (outcome, exit code).

    The outcome is "skipped" (recorded by this code already), "would-run" (dry run), "done", "dnf" (did not finish:
    the campaign goes on), or "stop" (the campaign must stop; the reason is printed). Runs through
    tools/run_and_record.py, with the paired timing record under timing_into unless the scenario is a probe.
    """
    dataset, split, k, rho, arm = key
    spec = campaign["scenarios"][scenario]
    root = pathlib.Path(os.path.expanduser(campaign["data_root"]))
    split_dir = root / split
    if not split_dir.exists():
        print(f"MISSING SPLIT {split}: stopping")
        return "stop", 2
    name = cell_file(dataset, split, k, rho, arm)
    if existing(invariant_into, name, commit) and not force:
        print(f"SKIP {name}: already recorded at this commit")
        return "skipped", 0
    heap, reps, warmup, timeout = settings["heap"], settings["reps"], settings["warmup"], settings["timeout"]
    if arm == PROBE_ARM:
        command = ["java", f"-Xmx{heap}", "-cp", "target/classes", "checks.RegularityFilterProbe",
                   "--config", spec["config"], "--dataset", dataset, "--csv", name, str(split_dir), str(k),
                   str(rho), str(spec["time_limit_seconds"])]
        wrapped = [sys.executable, str(ROOT / "tools" / "run_and_record.py"), "--into", str(invariant_into),
                   "--note", f"{scenario} {dataset} full k={k} rho={rho} {PROBE_ARM}", "--"] + command
    else:
        command = ["java", f"-Xmx{heap}", "-cp", "target/classes", "experiments.ExperimentRunner",
                   "--split", str(split_dir), "--dataset", dataset, "--k", str(k), "--rho", str(rho),
                   "--arm", arm, "--reps", str(reps), "--warmup-rounds", str(warmup),
                   "--timeout-seconds", str(timeout)]
        if arm == "T3-hybrid":
            if campaign.get("hybrid_threshold") is None:
                print("STOP: campaign.json has no hybrid_threshold; it is fixed from the cost model before a campaign")
                return "stop", 2
            command += ["--hybrid-threshold", str(campaign["hybrid_threshold"])]
        if arm != "T1":
            references = existing(invariant_into, cell_file(dataset, split, k, rho, "T1"), commit)
            if not references:
                if dry_run:
                    references = [pathlib.Path(invariant_into) / "<run id of T1>" / cell_file(dataset, split, k, rho, "T1")]
                else:
                    print(f"STOP: no file of mining from scratch for {name} at this commit")
                    return "stop", 2
            command += ["--reference", str(references[0])]
        wrapped = [sys.executable, str(ROOT / "tools" / "run_and_record.py"), "--into", str(invariant_into),
                   "--timing-into", str(timing_into),
                   "--note", f"{scenario} {dataset} {pathlib.PurePosixPath(split).name} k={k} rho={rho} arm={arm}",
                   "--"] + command
    if dry_run:
        print("WOULD RUN", " ".join(wrapped))
        return "would-run", 0
    print(f"RUN {name}", flush=True)
    code = subprocess.run(wrapped, cwd=ROOT, env=dict(os.environ, PYTHONDONTWRITEBYTECODE="1")).returncode
    if code == 0:
        return "done", 0
    if code == DNF:
        return "dnf", code
    if arm == PROBE_ARM and code == EXACT_FAILURE:
        print(f"STOP: in {name} the four runs report different top-k")
    elif arm == PROBE_ARM and code == NOT_AT_THE_SAME_POINT:
        print(f"STOP: in {name} the four runs stopped at different numbers of expansions")
    elif code == EXACT_FAILURE:
        print(f"STOP: {name} differs from mining from scratch; the record says in which round")
    elif code == NONDETERMINISTIC:
        print(f"STOP: {name} is not deterministic across repetitions")
    elif code == REGULARITY_GAIN:
        print(f"STOP: in {name} an item turned regular, which appending new sequences cannot do; report it")
    else:
        print(f"STOP: {name} exited {code}")
    return "stop", code


def run(args):
    campaign = load_campaign()
    todo, problems = cells(campaign, args.scenario, args.datasets, args.k, args.substitute)
    if problems:
        for p in problems:
            print("PROBLEM:", p)
        return 2
    commit = head_commit()
    arms = scenario_arms(campaign["scenarios"][args.scenario])
    settings = run_settings(campaign, args)
    done = skipped = dnf = 0
    for dataset, split, k, rho in todo:
        for arm in arms:
            if not same_code(head_commit(), commit):
                print(f"STOP: the code changed during the campaign (started at {commit[:7]}, now "
                      f"{head_commit()[:7]}); runs of one campaign must share one code, so the files they compare with "
                      f"are found. Run the rest from a checkout that does not move.")
                return 2
            outcome, code = run_one(campaign, args.scenario, (dataset, split, k, rho, arm), settings, commit,
                                    args.invariant_into, args.timing_into, args.force, args.dry_run)
            if outcome == "skipped":
                skipped += 1
            elif outcome in ("done", "dnf"):
                done += 1
                dnf += outcome == "dnf"
            elif outcome == "stop":
                return code if code != 0 else 2
    print(f"{args.scenario}: runs done {done}, skipped {skipped}, did not finish {dnf}")
    return 0


def check_files(invariant_file, timing_dir):
    """Problems of one recorded run's two files, and a short summary of what it recorded."""
    problems = []
    rows = read_csv(invariant_file)
    if not rows:
        return ["no rows"], ""
    increments = int(rows[0]["increments"])
    rounds = [int(r["round"]) for r in rows]
    finished = rows[-1]["status"] == "OK"
    if finished and rounds != list(range(increments + 1)):
        problems.append(f"rounds {rounds[:3]}... are not 0..{increments}")
    if not finished and rounds != list(range(len(rounds))):
        problems.append("rounds of an unfinished run are not 0..last")
    empty = [k for r in rows for k, v in r.items() if v in ("", None)]
    if empty:
        problems.append(f"empty fields: {sorted(set(empty))}")
    timing = pathlib.Path(timing_dir) / invariant_file.parent.name / invariant_file.name
    if not timing.is_file():
        problems.append(f"no paired timing file {timing.parent.name}/{timing.name}")
        reps = 0
    else:
        trows = read_csv(timing)
        reps = len({r["rep"] for r in trows})
        first = [int(r["round"]) for r in trows if r["rep"] == "1"]
        if first != rounds:
            problems.append("timing rounds of repetition 1 differ from the invariant rows")
        empty_t = [k for r in trows for k, v in r.items() if v in ("", None)]
        if empty_t:
            problems.append(f"empty timing fields: {sorted(set(empty_t))}")
    matches = [r["match_t1"] for r in rows]
    summary = (f"status={rows[-1]['status']} rounds={len(rows)} reps={reps} "
               f"no-match={matches.count('no')} no-reference={matches.count('no-reference')} "
               f"true-drops={[r['true_drop_t1'] for r in rows].count('yes')}")
    return problems, summary


def check_probe_file(probe_file):
    """Problems of one recorded probe run, and the projections of its four runs."""
    rows = read_csv(probe_file)
    problems = []
    if [r.get("variant") for r in rows] != PROBE_VARIANTS:
        return [f"variants {[r.get('variant') for r in rows]} are not {PROBE_VARIANTS}"], ""
    empty = sorted({k for r in rows for k, v in r.items() if v in ("", None)})
    if empty:
        problems.append(f"empty fields: {empty}")
    statuses = [r["status"] for r in rows]
    if any(s != "done" for s in statuses):
        problems.append(f"not every run completed: {statuses}")
    if len({r["expanded"] for r in rows}) != 1:
        problems.append(f"the runs expanded different numbers of nodes: {[r['expanded'] for r in rows]}")
    if any(r["top_k_agrees"] == "no" for r in rows):
        problems.append("the runs report different top-k")
    summary = "projected " + " ".join(f"{r['variant']}={r['projected']}" for r in rows)
    return problems, summary


def status(args):
    campaign = load_campaign()
    todo, problems = cells(campaign, args.scenario, args.datasets, None, args.substitute)
    for p in problems:
        print("PROBLEM:", p)
    commit = None if args.any_commit else head_commit()
    arms = scenario_arms(campaign["scenarios"][args.scenario])
    missing = incomplete = 0
    for dataset, split, k, rho in todo:
        for arm in arms:
            name = cell_file(dataset, split, k, rho, arm)
            found = existing_any(args.invariant_into, name) if commit is None else existing(args.invariant_into, name, commit)
            if not found:
                print(f"MISSING {name}")
                missing += 1
                continue
            if arm == PROBE_ARM:
                file_problems, summary = check_probe_file(found[0])
            else:
                file_problems, summary = check_files(found[0], args.timing_into)
            if file_problems:
                incomplete += 1
                print(f"INCOMPLETE {name} [{found[0].parent.name}]: {'; '.join(file_problems)}")
            else:
                print(f"ok {name} [{found[0].parent.name}] {summary}")
    total = len(todo) * len(arms)
    print(f"{args.scenario}: {total} runs planned, {total - missing} recorded, {missing} missing, {incomplete} incomplete")
    return 1 if missing or incomplete or problems else 0


def existing_any(tree, name):
    """Files with this name under tree/<run id>/, whatever the commit, newest first."""
    tree = pathlib.Path(tree)
    if not tree.is_dir():
        return []
    return [d / name for d in sorted((p for p in tree.iterdir() if p.is_dir()), reverse=True) if (d / name).is_file()]


# ----------------------------------------------------------------------------------------------------
# cost estimate
# ----------------------------------------------------------------------------------------------------

def repetitions_for(seconds):
    if seconds < 1:
        return 15
    if seconds < 10:
        return 10
    if seconds <= 120:
        return 5
    return 3


def trial_chain_seconds(trial_timing_dirs, ignore_arms=()):
    """Median over repetitions of the summed round times, per (dataset, split, k, rho, arm), from timing files.

    A cell timed in more than one record (two trials, or a trial run again at a later commit) costs the larger
    of its times, the reading least favourable to the campaign's duration; how many such cells there were is
    printed, so the rule is visible rather than silent.
    """
    out = {}
    timed_twice = set()
    if isinstance(trial_timing_dirs, (str, pathlib.Path)):
        trial_timing_dirs = [trial_timing_dirs]
    files = [f for d in trial_timing_dirs for f in sorted(pathlib.Path(d).glob("*/*.csv"))]
    ignored = 0
    for f in files:
        rows = read_csv(f)
        if not rows or "round_ms" not in rows[0]:
            continue
        if rows[0]["arm"] in ignore_arms:
            ignored += 1
            continue
        per_rep = {}
        for r in rows:
            per_rep[r["rep"]] = per_rep.get(r["rep"], 0.0) + float(r["round_ms"]) / 1000.0
        sums = sorted(per_rep.values())
        r0 = rows[0]
        key = (r0["dataset"], r0["split"], int(r0["k"]), int(r0["rho"]), r0["arm"])
        median = sums[len(sums) // 2]
        if key in out:
            timed_twice.add(key)
            median = max(median, out[key])
        out[key] = median
    if timed_twice:
        print(f"# {len(timed_twice)} trial cells timed more than once; each costs the larger time")
    if ignored:
        print(f"# {ignored} trial timing files of the ignored arm(s) {', '.join(sorted(ignore_arms))} not read")
    return out


def arm_factors(chains):
    """Per arm other than T1 and T3, the largest ratio of its chain time to its base arm's (ARM_COST) over the
    trial cells holding both; an arm with no such cell has no factor and is costed as its base, flagged."""
    out = {}
    for (ds, split, k, rho, arm), t in chains.items():
        if arm in MEASURED_BASE.values():
            continue
        if arm not in ARM_COST:
            sys.exit(f"refusing: trial timing of arm {arm!r}, unknown to the cost model")
        base = chains.get((ds, split, k, rho, MEASURED_BASE[ARM_COST[arm]]))
        if base:
            out[arm] = max(out.get(arm, 0.0), t / base)
    return out


def trial_factors(chains, dataset, calibrated_split):
    """Cost factors of one trial dataset, against its calibrated cell (k = 10): per arm kind, by k and by split.

    For each k the largest ratio over the thresholds is kept; a factor below 1 is raised to 1, so a factor
    never makes a cell cheaper than the calibrated one.
    """
    kinds = {"T1": "scratch", "T3": "incremental"}
    by_k = {"scratch": {}, "incremental": {}}
    by_split = {"scratch": {}, "incremental": {}}
    for (ds, split, k, rho, arm), t in chains.items():
        if ds != dataset or arm not in kinds:
            continue
        kind = kinds[arm]
        base = chains.get((ds, calibrated_split, 10, rho, arm))
        if not base:
            continue
        if split == calibrated_split and k != 10:
            by_k[kind][k] = max(by_k[kind].get(k, 1.0), t / base)
        if k == 10 and split != calibrated_split:
            by_split[kind][split.split("-")[0] + "-" + split.split("-")[1]] = max(1.0, t / base)
    return by_k, by_split


UNCOSTED = "uncosted"


def chain_seconds(arm, cell, spmf, cal, chains, factors, by_k, by_split, notes, unmeasured):
    """Estimated seconds of one repetition of an arm's chain at one cell (dataset, split name, k, rho); None when
    the calibration that costs it did not finish (a predicted DNF); UNCOSTED when nothing costs it. In order: the arm's own trial chain at exactly this cell; else its base arm's
    (ARM_COST) trial chain at this cell, or the calibration of the cell's threshold scaled by the k and split
    factors; then times the arm's factor, unless the arm is its own base."""
    dataset, split_name, k, rho = cell
    own = chains.get((dataset, split_name, k, rho, arm))
    if own is not None:
        notes.add("runs with a trial chain at their cell costed by it")
        return own
    kind = ARM_COST[arm]
    base_arm = MEASURED_BASE[kind]
    t = chains.get((dataset, split_name, k, rho, base_arm))
    if t is not None:
        notes.add(f"base arm {base_arm} costed by its trial chain at the cell")
    else:
        if cal is None:
            notes.add(f"no calibration at rho={rho}")
            return UNCOSTED
        if kind == "scratch":
            t = cal["scratch_chain_estimate_s"]
        else:
            t = cal["drop_aware_chain_ms"] / 1000.0 if cal["drop_aware_chain_ms"] else None
        if t is not None and by_k is not None:
            if k != 10:
                if k in by_k[kind]:
                    t *= by_k[kind][k]
                else:
                    notes.add(f"no factor for k={k}")
            if spmf and split_name != "new-K100":
                short = "-".join(split_name.split("-")[:2])
                if short in by_split[kind]:
                    t *= by_split[kind][short]
                else:
                    notes.add(f"no factor for {short}")
        elif by_k is None and (k != 10 or (spmf and split_name != "new-K100")):
            notes.add("k and split costed as the calibrated cell")
    if t is not None and arm != base_arm:
        if arm in factors:
            t *= factors[arm]
        else:
            unmeasured.add(arm)
    return t


def estimate(args):
    """Hours per scenario and dataset on the machine the timings come from (the development machine).

    Model, stated so it can be checked against the campaign's own records:
    * one run at a calibrated cell (dataset, threshold, k = 10, the calibrated split) costs: mining from scratch,
      the calibration's trapezoid estimate over the chain; the drop-aware chain, its measured time;
    * with --trial-timing, a run whose arm has a trial chain at exactly its cell costs that chain, and a run
      whose base arm (ARM_COST) has one costs it; other values of k and other splits (protocol, number of
      batches) are costed by the factors measured on the trial dataset (printed), and never below the
      calibrated cell; without it, as the calibrated cell, flagged;
    * an arm other than T1 and T3 costs its base times its factor measured in the trial timing (largest ratio
      to its base over the trial cells holding both), or its base when it has none, flagged; an arm ARM_COST
      does not know is refused;
    * a probe run costs four static minings of the whole database, each the calibration's last sampled round
      of mining from scratch, with no repetitions;
    * a run costs (repetitions by the run book + 5 warm-up rounds of 100) x its time; one whose time exceeds the
      timeout is a predicted DNF and costs one timeout; a run nothing costs is counted as uncosted and adds
      nothing to the hours, which are then a lower bound (flagged);
    * a run shared by several scenarios is costed once, under the first.
    """
    campaign = load_campaign()
    rows = calibration_rows(args.tree, args.timing_dir)
    calibrated = {(r["dataset"], int(r["rho"])): r for r in rows if r["chain_status"] not in ("SKIPPED",)}
    timeout = campaign["timeout_seconds"]
    problems = scenario_problems(campaign)
    if problems:
        sys.exit("refusing: " + "; ".join(problems))
    by_k = by_split = None
    factors = {}
    chains = {}
    if args.trial_timing:
        chains = trial_chain_seconds(args.trial_timing, args.ignore_trial_arm or ())
        factors = arm_factors(chains)
        if factors:
            print("# arm factors from the trial (largest ratio to the base arm): "
                  + " ".join(f"{a}:x{f:.2f}" for a, f in sorted(factors.items())))
        trial_split = campaign["datasets"][args.trial_dataset]["split"].format(protocol="new", K=100).split("/")[-1]
        by_k, by_split = trial_factors(chains, args.trial_dataset, trial_split)
        print(f"# factors from the trial on {args.trial_dataset} (k against k=10; split against {trial_split}):")
        for kind in ("scratch", "incremental"):
            ks = " ".join(f"k={k}:x{f:.2f}" for k, f in sorted(by_k[kind].items()))
            splits = " ".join(f"{s}:x{f:.2f}" for s, f in sorted(by_split[kind].items()))
            print(f"#   {kind}: {ks} | {splits}")
    seen = set()
    grand = 0.0
    grand_uncosted = 0
    per_run = []
    print("scenario,dataset,cells,runs,shared_runs,predicted_dnf_runs,uncosted_runs,hours,assumptions")
    for scenario, spec in campaign["scenarios"].items():
        for dataset in spec["datasets"]:
            source = campaign["datasets"][dataset].get("rho_from", dataset)
            todo, problems = cells(campaign, scenario, [dataset])
            if problems:
                print(f"{scenario},{dataset},,,,,,,{'; '.join(problems)}")
                continue
            seconds = 0.0
            runs = shared = dnf = uncosted = 0
            notes = set()
            spmf = campaign["datasets"][dataset]["kind"] == "spmf"
            unmeasured = set()
            for _, split, k, rho in todo:
                cal = calibrated.get((source, rho))
                if source != dataset and cal is not None:
                    notes.add(f"costed as {source}")
                split_name = pathlib.PurePosixPath(split).name
                for arm in scenario_arms(spec):
                    key = (dataset, split, k, rho, arm)
                    if key in seen:
                        shared += 1
                        continue
                    seen.add(key)
                    runs += 1
                    run_entry = {"dataset": dataset, "split": split, "k": k, "rho": rho, "arm": arm,
                                 "seconds": None, "predicted_dnf": False}
                    per_run.append(run_entry)
                    if arm == PROBE_ARM:
                        last = cal["scratch_last_round_s"] if cal else None
                        if cal is None:
                            notes.add(f"no calibration at rho={rho}")
                            uncosted += 1
                            continue
                        notes.add("costed as 4 static minings, each the last sampled round of mining from scratch")
                        if last is None or 4 * last > spec["time_limit_seconds"]:
                            dnf += 1
                            cost = 4 * spec["time_limit_seconds"]
                            run_entry["predicted_dnf"] = True
                        else:
                            cost = 4 * last
                        seconds += cost
                        run_entry["seconds"] = round(cost, 3)
                        continue
                    t = chain_seconds(arm, (dataset, split_name, k, rho), spmf, cal, chains, factors, by_k, by_split,
                                      notes, unmeasured)
                    if t == UNCOSTED:
                        uncosted += 1
                        continue
                    if t is None or t > timeout:
                        dnf += 1
                        seconds += timeout
                        run_entry.update(seconds=float(timeout), predicted_dnf=True)
                        continue
                    cost = (repetitions_for(t) + 0.05) * t
                    seconds += cost
                    run_entry["seconds"] = round(cost, 3)
            if unmeasured:
                notes.add("costed as their base arm, no trial timing: " + " ".join(sorted(unmeasured)))
            if uncosted:
                notes.add("hours are a lower bound: uncosted runs add nothing")
            grand += seconds
            grand_uncosted += uncosted
            print(f"{scenario},{dataset},{len(todo)},{runs},{shared},{dnf},{uncosted},{seconds / 3600:.2f},"
                  f"{'; '.join(sorted(notes))}")
    print(f"total,,,,,,{grand_uncosted},{grand / 3600:.2f},{'lower bound' if grand_uncosted else ''}")
    if args.write_runs:
        data = {"about": "Estimated seconds of every run of the campaign, by the model of tools/campaign.py estimate, "
                         "from timings of the DEVELOPMENT machine: a planning aid for batch, not a measurement. "
                         "seconds is null for a run nothing costs; a predicted DNF costs one time limit.",
                "estimated_at_commit": head_commit(),
                "runs": per_run}
        ESTIMATES.write_text(json.dumps(data, indent=1) + "\n", encoding="utf-8")
        print(f"# {len(per_run)} runs written to {shown(ESTIMATES)}")
    return 0


# ----------------------------------------------------------------------------------------------------
# batches: the campaign in pieces of a few hours, each committed and pushed when it ends
# ----------------------------------------------------------------------------------------------------

ESTIMATES = ROOT / "experiments" / "run_estimates.json"
BATCH_INVARIANT = "results-invariant/m05-campaign"
BATCH_TIMING = "results/m05-campaign"
CAMPAIGN_CODE = "CAMPAIGN_CODE.txt"


def read_estimates(path=ESTIMATES):
    """{(dataset, split, k, rho, arm): seconds or None} from the run table the estimate writes."""
    if not pathlib.Path(path).is_file():
        sys.exit(f"refusing: {shown(path)} does not exist; it is written by the estimate (--write-runs)")
    data = json.loads(pathlib.Path(path).read_text(encoding="utf-8"))
    return {(r["dataset"], r["split"], int(r["k"]), int(r["rho"]), r["arm"]): r["seconds"] for r in data["runs"]}


def batch_runs(campaign):
    """Every run of the campaign once, in the order of batch_order: (scenario, dataset, split, k, rho, arm). Within a
    cell, mining from scratch comes first, since the other arms are compared with its file; a run shared by two
    scenarios comes under the first."""
    out, seen = [], set()
    for scenario in campaign["batch_order"]:
        spec = campaign["scenarios"][scenario]
        todo, problems = cells(campaign, scenario)
        if problems:
            sys.exit(f"refusing: {scenario}: " + "; ".join(problems))
        for dataset, split, k, rho in todo:
            for arm in scenario_arms(spec):
                key = (dataset, split, k, rho, arm)
                if key not in seen:
                    seen.add(key)
                    out.append((scenario,) + key)
    return out


def machine_factor(pairs):
    """(factor, runs): measured seconds over estimated seconds, as a ratio of sums over the runs measured on this
    machine; (1.0, 0) before any."""
    pairs = [(m, e) for m, e in pairs if e]
    if not pairs:
        return 1.0, 0
    return sum(m for m, _ in pairs) / sum(e for _, e in pairs), len(pairs)


def fits(elapsed, predicted, budget, started_here):
    """Whether a run predicted to take `predicted` seconds may start `elapsed` seconds into a batch of `budget`.
    The first run of a batch always starts, or a run longer than the budget would never run."""
    return started_here == 0 or elapsed + predicted <= budget


def plan_batch(runs, recorded, estimates, factor, budget, timeout):
    """(runs a batch starts, runs left after it), each run taking its predicted time: the rule of batch, without
    running anything. runs are (scenario, dataset, split, k, rho, arm) in campaign order; recorded(run) tells a run
    already made by the campaign's code; a run without an estimate is predicted at one time limit."""
    start, elapsed = [], 0.0
    pending = [r for r in runs if not recorded(r)]
    for i, r in enumerate(pending):
        estimate_s = estimates.get(r[1:])
        predicted = factor * (estimate_s if estimate_s is not None else timeout)
        if not fits(elapsed, predicted, budget, len(start)):
            return start, pending[i:]
        start.append(r)
        elapsed += predicted
    return start, []


def wall_seconds(meta):
    started, finished = meta.get("started_at"), meta.get("finished_at")
    if not started or not finished:
        return None
    from datetime import datetime
    return (datetime.fromisoformat(finished) - datetime.fromisoformat(started)).total_seconds()


def measured_pairs(estimates, timing_into, commit):
    """(measured wall seconds, estimated seconds) of every run recorded under timing_into by the code of commit."""
    out = []
    tree = pathlib.Path(timing_into)
    if not tree.is_dir():
        return out
    for record in sorted(p for p in tree.iterdir() if p.is_dir()):
        meta_path = record / "run_meta.json"
        if not meta_path.is_file():
            continue
        meta = json.loads(meta_path.read_text(encoding="utf-8"))
        if not same_code(meta.get("git_commit"), commit):
            continue
        wall = wall_seconds(meta)
        for csv_file in record.glob("*.csv"):
            rows = read_csv(csv_file)
            if wall is None or not rows or "arm" not in rows[0]:
                continue
            r0 = rows[0]
            split = next((key[1] for key in estimates if key[0] == r0["dataset"]
                          and pathlib.PurePosixPath(key[1]).name == r0["split"]), None)
            est = estimates.get((r0["dataset"], split, int(r0["k"]), int(r0["rho"]), r0["arm"]))
            if est:
                out.append((wall, est))
    return out


def git(*arguments, check=False):
    result = subprocess.run(["git"] + list(arguments), cwd=ROOT, capture_output=True, text=True)
    if check and result.returncode != 0:
        sys.exit(f"refusing: git {' '.join(arguments)} failed: {(result.stderr or result.stdout).strip()}")
    return result


def finish_batch(started_stamp, done_names, use_git):
    """Commits the complete records (a record directory holding run_meta.json) of the result trees and pushes them.
    A directory without run_meta.json is a run that was cut short; it is left out and named."""
    if not use_git:
        return 0
    complete, partial = [], []
    for tree in (BATCH_INVARIANT, BATCH_TIMING):
        base = ROOT / tree
        if not base.is_dir():
            continue
        for record in sorted(p for p in base.iterdir() if p.is_dir()):
            (complete if (record / "run_meta.json").is_file() else partial).append(record.relative_to(ROOT).as_posix())
    pin = ROOT / BATCH_INVARIANT / CAMPAIGN_CODE
    paths = complete + ([pin.relative_to(ROOT).as_posix()] if pin.is_file() else [])
    for p in partial:
        print(f"left out, cut short (no run_meta.json): {p}")
    if paths:
        git("add", "--", *paths, check=True)
    if git("diff", "--cached", "--quiet").returncode == 0:
        print("nothing new to commit")
        return 0
    git("commit", "-q", "-m", f"Record: campaign batch started {started_stamp}, {len(done_names)} run(s)", check=True)
    if git("push", "-q").returncode != 0:
        git("pull", "-q", "--rebase", check=True)
        if git("push", "-q").returncode != 0:
            print("PUSH FAILED: the records are committed here; run `git push` by hand")
            return 1
    print(f"committed and pushed: {len(done_names)} run(s) of this batch")
    return 0


def batch(args):
    """The campaign in batches of about args.hours, each committed and pushed when it ends.

    Rules, so a batch can be checked against what it did:
    * order: the scenarios of batch_order in campaign.json, each in its own order (mining from scratch first in every
      cell); a run shared by two scenarios runs once; a run recorded by the campaign's code is skipped;
    * code: the first batch writes the commit it runs into results-invariant/m05-campaign/CAMPAIGN_CODE.txt; a later
      batch refuses to run code that differs from it outside the result trees, since the runs of one campaign share
      one code;
    * budget: a run starts only while the time elapsed in the batch plus its predicted time stays within the budget;
      the first run of a batch always starts. Its predicted time is its estimate (experiments/run_estimates.json,
      development machine) times the factor of this machine: the measured wall time over the estimate, as a ratio of
      sums over the runs already recorded here, 1 before any; a run without an estimate is predicted at one time limit;
    * a run that must stop the campaign (wrong result, not deterministic, an item turned regular, an error) ends the
      batch; what was recorded is still committed and pushed;
    * git: pulls first (fast-forward only) and refuses a working tree with changes outside new result records; at the
      end commits the complete records of the two campaign trees and pushes; --no-git skips both.
    """
    import datetime
    import time
    sys.path.insert(0, str(ROOT / "tools"))
    import run_and_record
    campaign = load_campaign()
    use_git = not args.no_git and not args.dry_run
    if use_git:
        git("pull", "-q", "--ff-only", check=True)
    state = run_and_record.tree_state(ROOT)
    if not state.startswith("clean"):
        sys.exit(f"refusing: the working tree is {state}; the records must name the code that ran")
    refusal = run_and_record.measurement_tree_refusal(ROOT / BATCH_TIMING, ROOT, ["java"])
    if refusal and not args.dry_run:
        sys.exit(f"refusing: {refusal}")
    head = head_commit()
    pin_file = ROOT / BATCH_INVARIANT / CAMPAIGN_CODE
    if pin_file.is_file():
        pin = pin_file.read_text(encoding="utf-8").split()[0]
        if not same_code(pin, head):
            sys.exit(f"refusing: the code changed since the campaign started at {pin[:7]} (now {head[:7]}); the runs of "
                     f"one campaign share one code. Ask the code side before going on.")
    else:
        pin = head
        if not args.dry_run:
            pin_file.parent.mkdir(parents=True, exist_ok=True)
            pin_file.write_text(head + "\n", encoding="utf-8")
    if not args.dry_run:
        compiled = subprocess.run(["mvn", "-q", "compile"], cwd=ROOT)
        if compiled.returncode != 0:
            sys.exit("refusing: mvn -q compile failed")
        if sys.platform == "darwin":
            subprocess.Popen(["caffeinate", "-dims", "-w", str(os.getpid())])
    estimates = read_estimates()
    factor, measured = machine_factor(measured_pairs(estimates, BATCH_TIMING, pin))
    print(f"machine factor x{factor:.2f} over {measured} run(s) measured here"
          + ("" if measured else " (none yet: the development machine's estimates are used as they are)"))
    budget = args.hours * 3600.0
    settings = run_settings(campaign, args)
    runs = batch_runs(campaign)
    stamp = datetime.datetime.now().strftime("%Y%m%dT%H%M%S")

    def recorded(r):
        return bool(existing(BATCH_INVARIANT, cell_file(r[1], r[2], r[3], r[4], r[5]), pin))

    if args.dry_run:
        start_list, remaining = plan_batch(runs, recorded, estimates, factor, budget, settings["timeout"])
        for r in start_list:
            est = estimates.get(r[1:])
            print(f"WOULD RUN {r[0]} {cell_file(*r[1:])}: about "
                  f"{(factor * (est if est is not None else settings['timeout'])) / 60:.1f} min")
        left = sum(factor * (estimates.get(r[1:]) or settings["timeout"]) for r in remaining)
        print(f"this batch would start {len(start_list)} run(s); after it: {len(remaining)} run(s) left, about "
              f"{left / 3600:.1f} hours on this machine")
        return 0
    start = time.monotonic()
    started_here, done_names, stop_code = 0, [], 0
    remaining = []
    for i, (scenario, dataset, split, k, rho, arm) in enumerate(runs):
        key = (dataset, split, k, rho, arm)
        if recorded(runs[i]):
            continue
        estimate_s = estimates.get(key)
        predicted = factor * (estimate_s if estimate_s is not None else settings["timeout"])
        if not fits(time.monotonic() - start, predicted, budget, started_here):
            remaining = [r for r in runs[i:] if not recorded(r)]
            break
        outcome, code = run_one(campaign, scenario, key, settings, pin, BATCH_INVARIANT, BATCH_TIMING)
        if outcome == "skipped":
            continue
        started_here += 1
        if outcome in ("done", "dnf"):
            done_names.append(cell_file(dataset, split, k, rho, arm))
        elif outcome == "stop":
            stop_code = code if code != 0 else 2
            print("STOPPED: report this to the code side with the record of the run above")
            remaining = [r for r in runs[i:] if not recorded(r)]
            break
    left = sum(factor * (estimates.get(r[1:]) or settings["timeout"]) for r in remaining)
    print(f"this batch: {started_here} run(s); after it: {len(remaining)} run(s) left, about {left / 3600:.1f} hours "
          f"on this machine")
    if not remaining and stop_code == 0:
        print("the campaign has no run left")
    pushed = finish_batch(stamp, done_names, use_git)
    return stop_code or pushed


def main(argv):
    parser = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    sub = parser.add_subparsers(dest="command", required=True)
    s = sub.add_parser("select-rho")
    s.add_argument("tree")
    s.add_argument("timing_dir")
    s.add_argument("--write", action="store_true")
    for name in ("plan", "run", "status"):
        p = sub.add_parser(name)
        p.add_argument("scenario")
        p.add_argument("--datasets", type=lambda v: v.split(","), default=None)
        p.add_argument("--k", type=lambda v: [int(x) for x in v.split(",")], default=None)
        p.add_argument("--substitute", default=None, help="run the scenario on this dataset instead (a trial)")
        if name in ("run", "status"):
            p.add_argument("--invariant-into", required=True)
            p.add_argument("--timing-into", required=True)
        if name == "status":
            p.add_argument("--any-commit", action="store_true")
        if name == "run":
            p.add_argument("--reps", default=None)
            p.add_argument("--timeout-seconds", type=int, default=None)
            p.add_argument("--heap", default=None)
            p.add_argument("--warmup-rounds", type=int, default=None)
            p.add_argument("--force", action="store_true")
            p.add_argument("--dry-run", action="store_true")
    e = sub.add_parser("estimate")
    e.add_argument("tree")
    e.add_argument("timing_dir")
    e.add_argument("--trial-timing", action="append", default=None,
                   help="timing records of a trial run, for the k, split and arm factors; may be given more than once")
    e.add_argument("--trial-dataset", default="SIGN")
    e.add_argument("--ignore-trial-arm", action="append", default=None,
                   help="trial timing files of this arm label are not read (a label that no longer means the same arm)")
    e.add_argument("--write-runs", action="store_true", help="write the cost of every run to experiments/run_estimates.json")
    b = sub.add_parser("batch")
    b.add_argument("--hours", type=float, default=5.0)
    b.add_argument("--dry-run", action="store_true", help="print the runs this batch would start; run and write nothing")
    b.add_argument("--no-git", action="store_true", help="no pull before, no commit and push after")
    args = parser.parse_args(argv[1:])
    if args.command == "batch":
        problems = scenario_problems(load_campaign())
        if problems:
            sys.exit("refusing: " + "; ".join(problems))
    if args.command in ("plan", "run", "status"):
        campaign = load_campaign()
        if args.scenario not in campaign["scenarios"]:
            sys.exit(f"refusing: unknown scenario '{args.scenario}'")
        problems = scenario_problems(campaign)
        if problems:
            sys.exit("refusing: " + "; ".join(problems))
    return {"select-rho": select_rho, "plan": plan, "run": run, "status": status,
            "estimate": estimate, "batch": batch}[args.command](args)


if __name__ == "__main__":
    sys.exit(main(sys.argv))

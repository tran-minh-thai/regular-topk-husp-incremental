#!/usr/bin/env python3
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

  estimate CALIBRATION_TREE TIMING_DIR [--trial-timing DIR --trial-dataset NAME]
      The cost of every scenario on the machine the timings come from, from
      the calibration (and trial) timings; see the function for the model.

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


def load_campaign():
    return json.loads(CAMPAIGN.read_text(encoding="utf-8"))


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
    if substitute:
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
        if d["kind"] == "spmf":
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
    return f"{dataset}__{pathlib.PurePosixPath(split).name}__k{k}__rho{rho}__{arm}.csv"


def head_commit():
    return subprocess.run(["git", "rev-parse", "HEAD"], capture_output=True, text=True, cwd=ROOT).stdout.strip()


def existing(tree, name, commit):
    """Files with this name under tree/<run id>/ written at this commit, newest first."""
    found = []
    tree = pathlib.Path(tree)
    if not tree.is_dir():
        return found
    for record in sorted((p for p in tree.iterdir() if p.is_dir()), reverse=True):
        meta = record / "run_meta.json"
        if (record / name).is_file() and meta.is_file():
            if json.loads(meta.read_text(encoding="utf-8")).get("git_commit") == commit:
                found.append(record / name)
    return found


def plan(args):
    campaign = load_campaign()
    root = pathlib.Path(os.path.expanduser(campaign["data_root"]))
    todo, problems = cells(campaign, args.scenario, args.datasets, args.k, args.substitute)
    arms = arm_order(campaign["scenarios"][args.scenario]["arms"])
    for p in problems:
        print("PROBLEM:", p)
    missing = sorted({split for _, split, _, _ in todo if not (root / split).is_dir()})
    for m in missing:
        print("MISSING SPLIT:", m)
    for dataset, split, k, rho in todo:
        print(f"{args.scenario} {dataset} {split} k={k} rho={rho}: {' '.join(arms)}")
    print(f"{args.scenario}: {len(todo)} cells x {len(arms)} arms = {len(todo) * len(arms)} runs")
    return 1 if problems or missing else 0


def run(args):
    campaign = load_campaign()
    root = pathlib.Path(os.path.expanduser(campaign["data_root"]))
    todo, problems = cells(campaign, args.scenario, args.datasets, args.k, args.substitute)
    if problems:
        for p in problems:
            print("PROBLEM:", p)
        return 2
    commit = head_commit()
    arms = arm_order(campaign["scenarios"][args.scenario]["arms"])
    reps = args.reps or campaign["reps"]
    timeout = args.timeout_seconds or campaign["timeout_seconds"]
    heap = args.heap or campaign["heap"]
    warmup = campaign["warmup_rounds"] if args.warmup_rounds is None else args.warmup_rounds
    done = skipped = dnf = 0
    for dataset, split, k, rho in todo:
        split_dir = root / split
        if not split_dir.is_dir():
            print(f"MISSING SPLIT {split}: stopping")
            return 2
        for arm in arms:
            if head_commit() != commit:
                print(f"STOP: the commit changed during the campaign (started at {commit[:7]}, now "
                      f"{head_commit()[:7]}); runs of one campaign must share one commit, so the files they compare with "
                      f"are found. Run the rest from a checkout that does not move.")
                return 2
            name = cell_file(dataset, split, k, rho, arm)
            if existing(args.invariant_into, name, commit) and not args.force:
                print(f"SKIP {name}: already recorded at this commit")
                skipped += 1
                continue
            command = ["java", f"-Xmx{heap}", "-cp", "target/classes", "experiments.ExperimentRunner",
                       "--split", str(split_dir), "--dataset", dataset, "--k", str(k), "--rho", str(rho),
                       "--arm", arm, "--reps", str(reps), "--warmup-rounds", str(warmup),
                       "--timeout-seconds", str(timeout)]
            if arm == "T3-hybrid":
                if campaign.get("hybrid_threshold") is None:
                    print("STOP: campaign.json has no hybrid_threshold; it is fixed from the cost model before a campaign")
                    return 2
                command += ["--hybrid-threshold", str(campaign["hybrid_threshold"])]
            if arm != "T1":
                references = existing(args.invariant_into, cell_file(dataset, split, k, rho, "T1"), commit)
                if not references:
                    print(f"STOP: no file of mining from scratch for {name} at this commit")
                    return 2
                command += ["--reference", str(references[0])]
            wrapped = [sys.executable, str(ROOT / "tools" / "run_and_record.py"), "--into", args.invariant_into,
                       "--timing-into", args.timing_into,
                       "--note", f"{args.scenario} {dataset} {pathlib.PurePosixPath(split).name} k={k} rho={rho} arm={arm}",
                       "--"] + command
            if args.dry_run:
                print("WOULD RUN", " ".join(wrapped))
                continue
            print(f"RUN {name}", flush=True)
            code = subprocess.run(wrapped, cwd=ROOT, env=dict(os.environ, PYTHONDONTWRITEBYTECODE="1")).returncode
            done += 1
            if code == DNF:
                dnf += 1
            elif code == EXACT_FAILURE:
                print(f"STOP: {name} differs from mining from scratch; the record says in which round")
                return 1
            elif code == NONDETERMINISTIC:
                print(f"STOP: {name} is not deterministic across repetitions")
                return 1
            elif code == REGULARITY_GAIN:
                print(f"STOP: in {name} an item turned regular, which appending new sequences cannot do; report it")
                return 1
            elif code != 0:
                print(f"STOP: {name} exited {code}")
                return code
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


def status(args):
    campaign = load_campaign()
    todo, problems = cells(campaign, args.scenario, args.datasets, None, args.substitute)
    for p in problems:
        print("PROBLEM:", p)
    commit = None if args.any_commit else head_commit()
    arms = arm_order(campaign["scenarios"][args.scenario]["arms"])
    missing = incomplete = 0
    for dataset, split, k, rho in todo:
        for arm in arms:
            name = cell_file(dataset, split, k, rho, arm)
            found = existing_any(args.invariant_into, name) if commit is None else existing(args.invariant_into, name, commit)
            if not found:
                print(f"MISSING {name}")
                missing += 1
                continue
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


def trial_chain_seconds(trial_timing_dir):
    """Median over repetitions of the summed round times, per (dataset, split, k, rho, arm), from timing files."""
    out = {}
    for f in sorted(pathlib.Path(trial_timing_dir).glob("*/*.csv")):
        rows = read_csv(f)
        if not rows or "round_ms" not in rows[0]:
            continue
        per_rep = {}
        for r in rows:
            per_rep[r["rep"]] = per_rep.get(r["rep"], 0.0) + float(r["round_ms"]) / 1000.0
        sums = sorted(per_rep.values())
        r0 = rows[0]
        out[(r0["dataset"], r0["split"], int(r0["k"]), int(r0["rho"]), r0["arm"])] = sums[len(sums) // 2]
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


def estimate(args):
    """Hours per scenario and dataset on the machine the timings come from (the development machine).

    Model, stated so it can be checked against the campaign's own records:
    * one run at a calibrated cell (dataset, threshold, k = 10, the calibrated split) costs: mining from scratch,
      the calibration's trapezoid estimate over the chain; the drop-aware chain, its measured time. Every other
      incremental arm is costed as the drop-aware chain, T1-EUCS as T1;
    * with --trial-timing, other values of k and other splits (protocol, number of batches) are costed by the
      factors measured on the trial dataset (printed), and never below the calibrated cell; without it, as the
      calibrated cell, flagged;
    * a run costs (repetitions by the run book + 5 warm-up rounds of 100) x its time; one whose time exceeds the
      timeout is a predicted DNF and costs one timeout;
    * a run shared by several scenarios is costed once, under the first.
    """
    campaign = load_campaign()
    rows = calibration_rows(args.tree, args.timing_dir)
    calibrated = {(r["dataset"], int(r["rho"])): r for r in rows if r["chain_status"] not in ("SKIPPED",)}
    timeout = campaign["timeout_seconds"]
    by_k = by_split = None
    if args.trial_timing:
        chains = trial_chain_seconds(args.trial_timing)
        trial_split = campaign["datasets"][args.trial_dataset]["split"].format(protocol="new", K=100).split("/")[-1]
        by_k, by_split = trial_factors(chains, args.trial_dataset, trial_split)
        print(f"# factors from the trial on {args.trial_dataset} (k against k=10; split against {trial_split}):")
        for kind in ("scratch", "incremental"):
            ks = " ".join(f"k={k}:x{f:.2f}" for k, f in sorted(by_k[kind].items()))
            splits = " ".join(f"{s}:x{f:.2f}" for s, f in sorted(by_split[kind].items()))
            print(f"#   {kind}: {ks} | {splits}")
    seen = set()
    grand = 0.0
    print("scenario,dataset,cells,runs,shared_runs,predicted_dnf_runs,hours,assumptions")
    for scenario, spec in campaign["scenarios"].items():
        for dataset in spec["datasets"]:
            source = campaign["datasets"][dataset].get("rho_from", dataset)
            todo, problems = cells(campaign, scenario, [dataset])
            if problems:
                print(f"{scenario},{dataset},,,,,,{'; '.join(problems)}")
                continue
            seconds = 0.0
            runs = shared = dnf = 0
            notes = set()
            spmf = campaign["datasets"][dataset]["kind"] == "spmf"
            for _, split, k, rho in todo:
                cal = calibrated.get((source, rho))
                if cal is None:
                    notes.add(f"no calibration at rho={rho}")
                    continue
                if source != dataset:
                    notes.add(f"costed as {source}")
                split_name = pathlib.PurePosixPath(split).name
                for arm in arm_order(spec["arms"]):
                    key = (dataset, split, k, rho, arm)
                    if key in seen:
                        shared += 1
                        continue
                    seen.add(key)
                    kind = "scratch" if arm in ("T1", "T1-EUCS") else "incremental"
                    if kind == "scratch":
                        t = cal["scratch_chain_estimate_s"]
                    else:
                        t = cal["drop_aware_chain_ms"] / 1000.0 if cal["drop_aware_chain_ms"] else None
                    runs += 1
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
                    if t is None or t > timeout:
                        dnf += 1
                        seconds += timeout
                        continue
                    seconds += (repetitions_for(t) + 0.05) * t
            grand += seconds
            print(f"{scenario},{dataset},{len(todo)},{runs},{shared},{dnf},{seconds / 3600:.2f},{'; '.join(sorted(notes))}")
    print(f"total,,,,,,{grand / 3600:.2f},")
    return 0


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
    e.add_argument("--trial-timing", default=None, help="timing records of a trial run, for the k and split factors")
    e.add_argument("--trial-dataset", default="SIGN")
    args = parser.parse_args(argv[1:])
    if args.command in ("plan", "run", "status") and args.scenario not in load_campaign()["scenarios"]:
        sys.exit(f"refusing: unknown scenario '{args.scenario}'")
    return {"select-rho": select_rho, "plan": plan, "run": run, "status": status,
            "estimate": estimate}[args.command](args)


if __name__ == "__main__":
    sys.exit(main(sys.argv))

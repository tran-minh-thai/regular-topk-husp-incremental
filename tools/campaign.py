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

  estimate CALIBRATION_TREE TIMING_DIR [--trial-tree DIR --trial-timing DIR]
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
EXACT_FAILURE, DNF, NONDETERMINISTIC = 1, 3, 4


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
        levels = levels_of(campaign, dataset, spec["rho"])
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


def estimate(args):
    """Seconds per scenario and dataset on the calibrating machine.

    Model, stated so it can be checked against the campaign's own records:
    * one run of mining from scratch over the chain at (dataset, threshold, k = 10, K = 100) costs the
      calibration's trapezoid estimate; one run of the drop-aware chain costs its measured time; every other
      incremental arm is costed as the drop-aware chain, and T1-EUCS as T1;
    * other values of k and K, and the protocols other than the calibrated one, cost as the calibrated cell:
      this is the weakest part of the model and is flagged in the output;
    * a run costs (repetitions by the run book + warm-up) x its time, the warm-up being 5 of 100 rounds;
    * a run whose single time exceeds the timeout is a predicted DNF and costs one timeout.
    """
    campaign = load_campaign()
    rows = calibration_rows(args.tree, args.timing_dir)
    calibrated = {(r["dataset"], int(r["rho"])): r for r in rows if r["chain_status"] != "SKIPPED"}
    timeout = campaign["timeout_seconds"]
    grand = 0.0
    print("scenario,dataset,cells,runs,predicted_dnf_runs,hours,assumptions")
    for scenario, spec in campaign["scenarios"].items():
        for dataset in spec["datasets"]:
            source = campaign["datasets"][dataset].get("rho_from", dataset)
            todo, problems = cells(campaign, scenario, [dataset])
            if problems:
                print(f"{scenario},{dataset},,,,,{'; '.join(problems)}")
                continue
            seconds = 0.0
            runs = dnf = 0
            notes = set()
            for _, split, k, rho in todo:
                cal = calibrated.get((source, rho))
                if cal is None:
                    notes.add(f"no calibration at rho={rho}")
                    continue
                if source != dataset:
                    notes.add(f"costed as {source}")
                if k != 10 or "K100" not in split and campaign["datasets"][dataset]["kind"] == "spmf":
                    notes.add("k or K costed as k=10, K=100")
                if "new-" not in split and campaign["datasets"][dataset]["kind"] == "spmf":
                    notes.add("protocol costed as new")
                for arm in arm_order(spec["arms"]):
                    if arm in ("T1", "T1-EUCS"):
                        t = cal["scratch_chain_estimate_s"]
                    else:
                        t = cal["drop_aware_chain_ms"] / 1000.0 if cal["drop_aware_chain_ms"] else None
                    runs += 1
                    if t is None or t > timeout:
                        dnf += 1
                        seconds += timeout
                        continue
                    seconds += (repetitions_for(t) + 0.05) * t
            grand += seconds
            print(f"{scenario},{dataset},{len(todo)},{runs},{dnf},{seconds / 3600:.2f},{'; '.join(sorted(notes))}")
    print(f"total,,,,,{grand / 3600:.2f},")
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
    args = parser.parse_args(argv[1:])
    if args.command in ("plan", "run", "status") and args.scenario not in load_campaign()["scenarios"]:
        sys.exit(f"refusing: unknown scenario '{args.scenario}'")
    return {"select-rho": select_rho, "plan": plan, "run": run, "status": status,
            "estimate": estimate}[args.command](args)


if __name__ == "__main__":
    sys.exit(main(sys.argv))

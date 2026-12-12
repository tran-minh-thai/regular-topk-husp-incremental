#!/usr/bin/env python3
# SPDX-License-Identifier: MIT
"""Counters of the method with exactly one component switched off, on one cell per data set.

The method is T3-irregular-memo-gated. Each ablation arm is the method with one option off (experiments.Arm, labels
T3-irregular-memo-gated-<suffix>): full-reexpansion (no selective re-expansion), no-ldb-ndb (none of the strategies
that narrow the scan to the new sequences), no-strategy-2, always-reexpand (no cost selector: a parent whose record
no longer cuts is always re-expanded), no-reset (such a parent is never re-expanded: its candidates are read one by
one), no-pair-filter, no-parent-filter. T3 (the method without the memo) runs too. Cells: K=100, k=10, the middle
regularity threshold of each of the nine data sets (scenario KB4 of the campaign). Counters do not depend on the
machine, so this runs anywhere.

  run    one counters-only run (one repetition, no warm-up, no timing) per cell and arm, through
         tools/run_and_record.py into results-invariant/m29-ablation-counts; a run already recorded by the same code
         is skipped.
  check  per cell:
           the method and T3 against their records of the final campaign (results-invariant/m26-final-campaign):
             every shared column equal in every round -- the arms already timed run as they did;
           every arm: the top-k digest equal to the method's in every round, and no round differing from mining
             from scratch (column match_t1).
         Writes ablation-cells.csv (one row per cell and arm: the sums over the update rounds, rounds >= 1, of the
         reads of unchanged sequences, all reads, projected nodes, expanded nodes and re-expanded parents, and each
         over the method's) under --out and prints the ratios. Exits 1 on any difference, on a missing record, or
         when nothing was compared.

Usage: ablation_counts.py {run,check} [--commit SHA] [--out DIR]
"""

import argparse
import csv
import json
import os
import pathlib
import subprocess
import sys

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import campaign  # noqa: E402
import final_campaign_check as fcc  # noqa: E402
import m19_timing  # noqa: E402

ROOT = campaign.ROOT
INTO = "results-invariant/m29-ablation-counts"
METHOD = "T3-irregular-memo-gated"
NO_MEMO = "T3"
SUFFIXES = ["full-reexpansion", "no-ldb-ndb", "no-strategy-2", "always-reexpand", "no-reset", "no-pair-filter",
            "no-parent-filter"]
ARMS = [METHOD, NO_MEMO] + [f"{METHOD}-{s}" for s in SUFFIXES]
FINAL_SUMMARY = ROOT / "results/m26-final-campaign-summary/20261109T173646/campaign-runs.csv"
COUNTERS = ["ndb_visits", "sequence_visits", "projected_nodes", "expanded_nodes", "reexpanded_parents"]
IGNORED = {"arm"}


def cells():
    """(dataset, split, k, rho) of scenario KB4: K=100, k=10, the middle threshold of every data set."""
    c = campaign.load_campaign()
    spec = c["scenarios"]["KB4"]
    if spec["K"] != [100] or spec["k"] != [10] or spec["rho"] != "mid":
        raise SystemExit(f"scenario KB4 is no longer K=100, k=10, middle threshold: {spec}")
    return [(d, "new-K100", 10, c["rho_levels"][d]["levels"][1]) for d in spec["datasets"]]


def note(cell, arm):
    dataset, split, k, rho = cell
    return f"ablation counters: {dataset} {split} k={k} rho={rho} arm={arm}"


def records(head):
    out = {}
    base = ROOT / INTO
    if base.is_dir():
        for d in sorted(p for p in base.iterdir() if p.is_dir()):
            meta = d / "run_meta.json"
            if meta.is_file() and list(d.glob("*.csv")):
                m = json.loads(meta.read_text(encoding="utf-8"))
                if m.get("exit_code") in (0, 3) and campaign.same_code(m.get("git_commit"), head):
                    out[m.get("note")] = d
    return out


def same_shared_columns(new, old):
    """[differences] between a run and an earlier run of the same arm: every shared column, every round."""
    out = []
    if len(new) != len(old):
        out.append(f"rows {len(new)} against {len(old)}")
    shared = (set(new[0]) & set(old[0])) - IGNORED if new and old else set()
    if not shared:
        out.append("no shared column")
    for a, b in zip(new, old):
        for col in sorted(shared):
            if a[col] != b[col]:
                out.append(f"round {a['round']}: {col} {a[col]} against {b[col]}")
                break
    return out


def exactness(rows, method_rows):
    """[differences]: a round differing from mining from scratch, or a top-k digest differing from the method's."""
    out = [f"round {r['round']} differs from mining from scratch" for r in rows if r["match_t1"] == "no"]
    if len(rows) != len(method_rows):
        out.append(f"rows {len(rows)} against the method's {len(method_rows)}")
    out += [f"round {a['round']}: top-k digest differs from the method's" for a, b in zip(rows, method_rows)
            if a["topk_digest"] != b["topk_digest"]]
    return out


def update_sum(rows, column):
    return sum(int(r[column]) for r in rows if int(r["round"]) >= 1 and r["status"] == "OK")


def over(value, base):
    return f"{value / base:.4f}" if base else ""


def final_rows(cell):
    rows = fcc.by_cell(fcc.read_csv(FINAL_SUMMARY))[tuple(str(x) for x in cell)]
    return {arm: fcc.read_csv(fcc.rounds_file(fcc.FINAL_INVARIANT, row)) for arm, row in rows.items()}


def check(head, out_dir):
    done = records(head)
    out, problems, missing, rounds = [], [], [], 0
    for cell in cells():
        ds = {arm: done.get(note(cell, arm)) for arm in ARMS}
        if any(d is None for d in ds.values()):
            missing += [note(cell, a) for a, d in ds.items() if d is None]
            continue
        runs = {arm: campaign.read_csv(next(d.glob("*.csv"))) for arm, d in ds.items()}
        earlier = final_rows(cell)
        name = "/".join(str(x) for x in cell)
        for arm in (METHOD, NO_MEMO):
            problems += [f"{name} {arm} against the final campaign: {p}"
                         for p in same_shared_columns(runs[arm], earlier[arm])]
        base = {c: update_sum(runs[METHOD], c) for c in COUNTERS}
        for arm in ARMS:
            problems += [f"{name} {arm}: {p}" for p in exactness(runs[arm], runs[METHOD])]
            rounds += len(runs[arm])
            row = {"dataset": cell[0], "split": cell[1], "k": cell[2], "rho": cell[3], "arm": arm,
                   "status": runs[arm][-1]["status"], "rounds": len(runs[arm])}
            for c in COUNTERS:
                value = update_sum(runs[arm], c)
                row[c] = value
                row[c + "_over_method"] = over(value, base[c])
            out.append(row)
    print(f"cells compared {len(out) // len(ARMS)} of {len(cells())}, arms {len(ARMS)}, rounds {rounds}; differences "
          f"{len(problems)}; runs without a record {len(missing)}")
    for r in out:
        print(f"  {r['dataset']:22s} {'(no memo)' if r['arm'] == NO_MEMO else r['arm'][len(METHOD):] or '(method)':20s} unchanged reads "
              f"{r['ndb_visits_over_method'] or '-':>9s}  projections {r['projected_nodes_over_method'] or '-':>9s}  "
              f"re-expanded parents {r['reexpanded_parents']}")
    for p in problems[:30]:
        print("  " + p)
    for m in missing[:30]:
        print("  no record: " + m)
    if out_dir and out:
        with open(pathlib.Path(out_dir) / "ablation-cells.csv", "w", newline="") as f:
            w = csv.DictWriter(f, fieldnames=list(out[0]))
            w.writeheader()
            w.writerows(out)
    return 1 if problems or missing or not out else 0


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    parser.add_argument("action", choices=["run", "check"])
    parser.add_argument("--commit")
    parser.add_argument("--out", default=os.environ.get("RUN_RECORD_DIR"))
    args = parser.parse_args(argv)
    if args.action == "run" and args.commit:
        sys.exit("refusing: run records the current code; --commit is for check only")
    head = args.commit or campaign.head_commit()
    if args.action == "check":
        return check(head, args.out)
    c = campaign.load_campaign()
    root = pathlib.Path(os.path.expanduser(c["data_root"]))
    done = records(head)
    todo = [(cell, arm) for cell in cells() for arm in ARMS if note(cell, arm) not in done]
    print(f"{len(todo)} of {len(cells()) * len(ARMS)} runs to make, code {head[:7]}", flush=True)
    failed = 0
    for i, (cell, arm) in enumerate(todo, 1):
        dataset, split, k, rho = cell
        reference = m19_timing.campaign_reference(cell)
        if reference is None:
            sys.exit(f"refusing: no campaign file of mining from scratch for {cell}")
        java = ["java", f"-Xmx{c['heap']}", "-cp", "target/classes", "experiments.ExperimentRunner",
                "--split", str(root / dataset / split), "--dataset", dataset, "--k", str(k), "--rho", str(rho),
                "--arm", arm, "--reps", "1", "--warmup-rounds", "0", "--timeout-seconds", str(c["timeout_seconds"]),
                "--reference", str(reference), "--no-timing"]
        print(f"[{i}/{len(todo)}] {note(cell, arm)}", flush=True)
        result = subprocess.run([sys.executable, "tools/run_and_record.py", "--into", INTO, "--note", note(cell, arm),
                                 "--"] + java, cwd=ROOT, stdout=subprocess.DEVNULL)
        if result.returncode not in (0, 3):
            failed += 1
            print(f"  run failed (exit {result.returncode})", flush=True)
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main())

#!/usr/bin/env python3
# SPDX-License-Identifier: MIT
"""Timing of the method with exactly one component switched off, on one cell per data set.

The method is T3-irregular-memo-gated; the seven other arms are the method with one option off (experiments.Arm,
see tools/ablation_counts.py for what each switches off). Cells: K=100, k=10, the middle regularity threshold of each
of the nine data sets (scenario KB4 of the campaign). Every arm runs once per cell, in one JVM process, the eight
arms of a cell one after another with the method first, so that each ratio to the method is taken within one
session. Cells run in the order of the method's total time in the final campaign, shortest first. Invariant records
under results-invariant/m29-ablation, timing under results/m29-ablation. The reference of mining from scratch is the
campaign's own file for the cell. A run that reaches the campaign's time limit is recorded as not finished.

Run on the measurement machine only (the recorder refuses another machine or another Java runtime):
    python3 tools/m29_timing.py run
It pulls, refuses a working tree with changes, compiles, keeps the Mac awake, runs every run not yet recorded by the
same code, and after each run commits its records and pushes; a failed push is reported and the next push carries
it. Running the same command again continues where it stopped.
    python3 tools/m29_timing.py status
prints, per run, whether it is recorded.
"""

import argparse
import json
import os
import pathlib
import subprocess
import sys

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import campaign  # noqa: E402
import ablation_counts  # noqa: E402
import m19_timing  # noqa: E402
import run_and_record  # noqa: E402

ROOT = campaign.ROOT
INVARIANT = "results-invariant/m29-ablation"
TIMING = "results/m29-ablation"
ARMS = [a for a in ablation_counts.ARMS if a != ablation_counts.NO_MEMO]


def method_seconds():
    """{cell: total seconds of the method in the final campaign}; a cell without a finished run is refused."""
    out = {}
    for r in campaign.read_csv(ablation_counts.FINAL_SUMMARY):
        if r["arm"] == ablation_counts.METHOD and r["status"] == "OK":
            out[(r["dataset"], r["split"], int(r["k"]), int(r["rho"]))] = float(r["total_s_median"])
    return out


def ordered_cells():
    seconds = method_seconds()
    cells = ablation_counts.cells()
    missing = [c for c in cells if c not in seconds]
    if missing:
        raise SystemExit(f"refusing: the final campaign holds no finished run of the method for {missing}")
    return sorted(cells, key=lambda c: seconds[c])


def note(cell, arm):
    dataset, split, k, rho = cell
    return f"ablation timing: {dataset} {split} k={k} rho={rho} arm={arm}"


def plan():
    return [(note(c, a), c, a) for c in ordered_cells() for a in ARMS]


def recorded(head):
    done = set()
    base = ROOT / INVARIANT
    if base.is_dir():
        for d in sorted(p for p in base.iterdir() if p.is_dir()):
            meta = d / "run_meta.json"
            if meta.is_file() and list(d.glob("*.csv")):
                m = json.loads(meta.read_text(encoding="utf-8"))
                if m.get("exit_code") in (0, 3) and campaign.same_code(m.get("git_commit"), head):
                    done.add(m.get("note"))
    return done


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    parser.add_argument("action", choices=["run", "status"])
    parser.add_argument("--no-git", action="store_true", help="neither pull nor commit nor push (for tests)")
    args = parser.parse_args(argv)
    if args.action == "run" and not args.no_git:
        campaign.git("pull", "-q", "--ff-only", check=True)
    head = campaign.head_commit()
    done = recorded(head)
    todo = [p for p in plan() if p[0] not in done]
    if args.action == "status":
        for p in plan():
            print(("recorded  " if p[0] in done else "to run    ") + p[0])
        print(f"{len(plan()) - len(todo)} of {len(plan())} runs recorded by code {head[:7]}")
        return 0
    state = run_and_record.tree_state(ROOT)
    if not state.startswith("clean"):
        sys.exit(f"refusing: the working tree is {state}; the records must name the code that ran")
    refusal = run_and_record.measurement_tree_refusal(ROOT / TIMING, ROOT, ["java"])
    if refusal:
        sys.exit(f"refusing: {refusal}")
    c = campaign.load_campaign()
    settings = {"heap": c["heap"], "reps": c["reps"], "warmup": c["warmup_rounds"], "timeout": c["timeout_seconds"]}
    root = pathlib.Path(os.path.expanduser(c["data_root"]))
    for _, cell, _ in todo:
        if not (root / cell[0] / cell[1]).is_dir():
            sys.exit(f"refusing: split directory {root / cell[0] / cell[1]} does not exist")
        if m19_timing.campaign_reference(cell) is None:
            sys.exit(f"refusing: no campaign file of mining from scratch for {cell}")
    if subprocess.run(["mvn", "-q", "compile"], cwd=ROOT).returncode != 0:
        sys.exit("refusing: mvn -q compile failed")
    if sys.platform == "darwin":
        subprocess.Popen(["caffeinate", "-dims", "-w", str(os.getpid())])
    print(f"{len(todo)} run(s) to make of {len(plan())}, code {head[:7]}")
    failed = 0
    for i, (n, cell, arm) in enumerate(todo, 1):
        print(f"[{i}/{len(todo)}] {n}", flush=True)
        dataset, split, k, rho = cell
        java = ["java", f"-Xmx{settings['heap']}", "-cp", "target/classes", "experiments.ExperimentRunner",
                "--split", str(root / dataset / split), "--dataset", dataset, "--k", str(k), "--rho", str(rho),
                "--arm", arm, "--reps", str(settings["reps"]), "--warmup-rounds", str(settings["warmup"]),
                "--timeout-seconds", str(settings["timeout"]), "--reference", str(m19_timing.campaign_reference(cell))]
        trees = [ROOT / INVARIANT, ROOT / TIMING]
        before = [{p.name for p in t.glob("*")} if t.is_dir() else set() for t in trees]
        result = subprocess.run([sys.executable, "tools/run_and_record.py", "--into", INVARIANT, "--timing-into", TIMING,
                                 "--note", n, "--"] + java, cwd=ROOT)
        new = [sorted({p.name for p in t.glob("*")} - b) if t.is_dir() else [] for t, b in zip(trees, before)]
        if result.returncode not in (0, 3) or any(len(x) != 1 for x in new):
            failed += 1
            print(f"  run failed (exit {result.returncode}); its record is left uncommitted for inspection", flush=True)
            continue
        if not args.no_git:
            campaign.git("add", "--", *[f"{t.relative_to(ROOT).as_posix()}/{x[0]}" for t, x in zip(trees, new)], check=True)
            campaign.git("commit", "-q", "-m", f"Record: {n}", check=True)
            pushed = campaign.git("push", "-q")
            if pushed.returncode != 0:
                print(f"  push failed, the next push carries it: {(pushed.stderr or pushed.stdout).strip()}", flush=True)
    left = [p for p in plan() if p[0] not in recorded(campaign.head_commit())]
    print(f"done: {len(plan()) - len(left)} of {len(plan())} runs recorded; {failed} failed in this pass"
          + ("; the timing has no run left" if not left else "; run the same command again"))
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main())

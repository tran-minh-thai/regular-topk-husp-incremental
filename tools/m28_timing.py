#!/usr/bin/env python3
# SPDX-License-Identifier: MIT
"""Timing of the gated memo and T3 in repeated JVM processes on the five cells where the final campaign found the
gated memo more than 3% slower than T3.

The final campaign (tools/m26_timing.py) ran each arm once per cell. On five cells the gated memo's update time was
1.034-1.157 times T3's: BMS1 rho=500 k=50 and k=100 and Ta-Feng rho=200 k=50, where the gate never opens and the two
arms run the same code with the same counters, and C8T1S5I8N5K K=20 k=10 rho=3000 and Online Retail II k=50 rho=60,
where it opens. Whether the gap is a cost of the method or a difference between JVM processes is the question; the
earlier m24 timing found the update time of one compiled code moving by several percent between processes. Here
T3-irregular-memo-gated and T3 run in five independent processes per cell, their order swapped from one process to
the next (gated first in odd processes). Invariant records under results-invariant/m28-process-check, timing under
results/m28-process-check. The reference of mining from scratch is the campaign's own file for the cell.

Run on the measurement machine only (the recorder refuses another machine or another Java runtime):
    python3 tools/m28_timing.py run
It pulls, refuses a working tree with changes, compiles, keeps the Mac awake, runs every run not yet recorded by the
same code, and after each run commits its records and pushes; a failed push is reported and the next push carries
it. Running the same command again continues where it stopped.
    python3 tools/m28_timing.py status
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
import m19_timing  # noqa: E402
import run_and_record  # noqa: E402

ROOT = campaign.ROOT
INVARIANT = "results-invariant/m28-process-check"
TIMING = "results/m28-process-check"
ARMS = ["T3-irregular-memo-gated", "T3"]
CELLS = [("BMS1", "new-K100", 50, 500), ("BMS1", "new-K100", 100, 500), ("TAFENG", "new-K100", 50, 200),
         ("C8T1S5I8N5K", "new-K20", 10, 3000), ("ONLINE_RETAIL_II_ALL", "new-K100", 50, 60)]
PROCESSES = 5


def note(cell, arm, process):
    dataset, split, k, rho = cell
    return f"process check timing: {dataset} {split} k={k} rho={rho} arm={arm} process={process}"


def plan():
    items = []
    for p in range(1, PROCESSES + 1):
        for c in CELLS:
            arms = ARMS if p % 2 == 1 else ARMS[::-1]
            items += [(note(c, a, p), c, a) for a in arms]
    return items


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

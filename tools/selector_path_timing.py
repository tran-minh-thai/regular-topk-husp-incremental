#!/usr/bin/env python3
# SPDX-License-Identifier: MIT
"""Time of the two paths of the cost selector, per read, on the measurement machine.

The cost selector of the drop-aware update (rule 2a <= b) chooses, for a parent whose record no longer cuts some
candidates, between re-expanding the parent and reading the candidates one by one. Both counts are reads of
unchanged sequences, but by different access paths: the projection of the parent, or the sequences holding the
parent and the candidate's item. Whether one read costs the same on both paths decides whether counting reads is
the right comparison. This driver runs the differential tool with the two-path measurement on (selector-decisions.csv
then holds, per decision, the time of the path taken and every read it made, at every depth) over the cells of CELLS,
REPS times each, one record per run under results/m18-selector-path-timing.

Run on the measurement machine only (the recorder refuses another machine or another Java runtime):
    python3 tools/selector_path_timing.py run
It pulls, refuses a working tree with changes, compiles, keeps the Mac awake, skips every run already recorded by
the same code (a run that was interrupted left no complete record and runs again), and after each run commits that
record and pushes; a failed push is reported and the next run goes on, the next push carrying it. Running the same
command again continues where it stopped.

    python3 tools/selector_path_timing.py status
prints, per run, whether it is recorded, without running anything.
"""

import argparse
import json
import os
import pathlib
import subprocess
import sys

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import campaign  # noqa: E402
import run_and_record  # noqa: E402

ROOT = campaign.ROOT
INTO = "results/m18-selector-path-timing"
REPS = 3
# (dataset, split, k, rho): the four FIFA cells where the update is slower than mining from scratch, the two Sign
# cells where it is too, and one Online Retail II cell where it is faster, for contrast.
CELLS = [
    ("FIFA", "new-K10", 10, 30), ("FIFA", "new-K20", 10, 30), ("FIFA", "new-K50", 10, 30), ("FIFA", "new-K100", 10, 30),
    ("SIGN", "new-K10", 10, 20), ("SIGN", "new-K20", 10, 20), ("ONLINE_RETAIL_II_ALL", "new-K100", 10, 60),
]


def note(cell, rep):
    dataset, split, k, rho = cell
    return f"selector path timing: {dataset} {split} k={k} rho={rho} rep {rep}"


def runs():
    return [(cell, rep) for cell in CELLS for rep in range(1, REPS + 1)]


def recorded(into, head):
    """Notes of the complete records made by the same code as head: exit code 0 or 3 (3: the run did not exercise
    a threshold drop, which does not matter for timing) and a decisions file."""
    out = set()
    base = ROOT / into
    if not base.is_dir():
        return out
    for d in sorted(p for p in base.iterdir() if p.is_dir()):
        meta = d / "run_meta.json"
        if not meta.is_file() or not (d / "selector-decisions.csv").is_file():
            continue
        m = json.loads(meta.read_text(encoding="utf-8"))
        if m.get("exit_code") in (0, 3) and campaign.same_code(m.get("git_commit"), head):
            out.add(m.get("note"))
    return out


def command(cell, heap):
    dataset, split, k, rho = cell
    split_dir = pathlib.Path(os.path.expanduser(campaign.load_campaign()["data_root"])) / dataset / split
    return ["java", f"-Xmx{heap}", "-cp", "target/classes", "checks.IncrementalAgainstScratch", str(split_dir),
            str(k), str(rho), str(k), "31", "baseline", "2a<=b", "measure"], split_dir


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    parser.add_argument("action", choices=["run", "status"])
    parser.add_argument("--no-git", action="store_true", help="neither pull nor commit nor push (for tests)")
    args = parser.parse_args(argv)
    head = campaign.head_commit()
    done = recorded(INTO, head)
    todo = [r for r in runs() if note(*r) not in done]
    if args.action == "status":
        for r in runs():
            print(("recorded  " if note(*r) in done else "to run    ") + note(*r))
        print(f"{len(runs()) - len(todo)} of {len(runs())} runs recorded by code {head[:7]}")
        return 0
    if not args.no_git:
        campaign.git("pull", "-q", "--ff-only", check=True)
        head = campaign.head_commit()
        done = recorded(INTO, head)
        todo = [r for r in runs() if note(*r) not in done]
    state = run_and_record.tree_state(ROOT)
    if not state.startswith("clean"):
        sys.exit(f"refusing: the working tree is {state}; the records must name the code that ran")
    refusal = run_and_record.measurement_tree_refusal(ROOT / INTO, ROOT, ["java"])
    if refusal:
        sys.exit(f"refusing: {refusal}")
    for cell, _ in todo:
        split_dir = command(cell, "1g")[1]
        if not split_dir.is_dir():
            sys.exit(f"refusing: split directory {split_dir} does not exist")
    if subprocess.run(["mvn", "-q", "compile"], cwd=ROOT).returncode != 0:
        sys.exit("refusing: mvn -q compile failed")
    if sys.platform == "darwin":
        subprocess.Popen(["caffeinate", "-dims", "-w", str(os.getpid())])
    heap = campaign.load_campaign()["heap"]
    print(f"{len(todo)} run(s) to make of {len(runs())}, code {head[:7]}")
    failed = 0
    for i, (cell, rep) in enumerate(todo, 1):
        print(f"[{i}/{len(todo)}] {note(cell, rep)}", flush=True)
        before = {p.name for p in (ROOT / INTO).glob("*")} if (ROOT / INTO).is_dir() else set()
        result = subprocess.run([sys.executable, "tools/run_and_record.py", "--into", INTO, "--note", note(cell, rep)]
                                + command(cell, heap)[0], cwd=ROOT)
        new = sorted({p.name for p in (ROOT / INTO).glob("*")} - before)
        if result.returncode not in (0, 3) or len(new) != 1:
            failed += 1
            print(f"  run failed (exit {result.returncode}); its record is left uncommitted for inspection", flush=True)
            continue
        if not args.no_git:
            path = f"{INTO}/{new[0]}"
            campaign.git("add", "--", path, check=True)
            campaign.git("commit", "-q", "-m", f"Record: {note(cell, rep)}", check=True)
            pushed = campaign.git("push", "-q")
            if pushed.returncode != 0:
                print(f"  push failed, the next push carries it: {(pushed.stderr or pushed.stdout).strip()}", flush=True)
    left = [r for r in runs() if note(*r) not in recorded(INTO, campaign.head_commit())]
    print(f"done: {len(runs()) - len(left)} of {len(runs())} runs recorded; {failed} failed in this pass"
          + ("; the timing has no run left" if not left else "; run the same command again"))
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main())

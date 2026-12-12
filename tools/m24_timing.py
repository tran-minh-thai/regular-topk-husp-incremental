#!/usr/bin/env python3
# SPDX-License-Identifier: MIT
"""Timing for the gated irregularity memo: the reverse arm order on FIFA and Sign, and repeated JVM processes.

Two parts, one code. (1) tools/m22_timing.py ran T3 before T3-irregular-memo-unboxed and T3-irregular-memo-gated in
every cell; on the four FIFA cells and the three Sign cells this driver runs T3-irregular-memo-gated,
T3-irregular-memo-unboxed, T3 in that reverse order. (2) The boxed memo's update time on Ta-Feng moved between JVM
processes of the same compiled code (tools/m23_timing.py), while the repetitions inside one process agree; so on
Online Retail II and Ta-Feng the four arms T3, T3-irregular-memo, T3-irregular-memo-unboxed, T3-irregular-memo-gated
run in five independent processes each, the arm order rotated by one place from one process to the next, so that
every arm takes every position at most twice. The Java code is that of the m22 timing. Invariant records under
results-invariant/m24-memo-gated, timing under results/m24-memo-gated. The reference of mining from scratch is the
campaign's own file for the cell.

Run on the measurement machine only (the recorder refuses another machine or another Java runtime):
    python3 tools/m24_timing.py run
It pulls, refuses a working tree with changes, compiles, keeps the Mac awake, runs every run not yet recorded by the
same code, and after each run commits its records and pushes; a failed push is reported and the next push carries
it. Running the same command again continues where it stopped.
    python3 tools/m24_timing.py status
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
import m21_timing  # noqa: E402
import run_and_record  # noqa: E402

ROOT = campaign.ROOT
INVARIANT = "results-invariant/m24-memo-gated"
TIMING = "results/m24-memo-gated"
REVERSE_ARMS = ["T3-irregular-memo-gated", "T3-irregular-memo-unboxed", "T3"]  # the m22 order of these three reversed
REVERSE_CELLS = [c for c in m21_timing.CELLS if c[0] in ("FIFA", "SIGN")]
PROCESS_ARMS = ["T3", "T3-irregular-memo", "T3-irregular-memo-unboxed", "T3-irregular-memo-gated"]
PROCESS_CELLS = [c for c in m21_timing.CELLS if c[0] in ("ONLINE_RETAIL_II_ALL", "TAFENG")]
PROCESSES = 5


def note(cell, arm, process=None):
    dataset, split, k, rho = cell
    if process is None:
        return f"gated memo reverse order timing: {dataset} {split} k={k} rho={rho} arm={arm}"
    return f"memo process timing: {dataset} {split} k={k} rho={rho} arm={arm} process={process}"


def rotated(arms, shift):
    shift %= len(arms)
    return arms[shift:] + arms[:shift]


def plan():
    items = [(note(c, a), c, a) for c in REVERSE_CELLS for a in REVERSE_ARMS]
    for p in range(1, PROCESSES + 1):
        for c in PROCESS_CELLS:
            items += [(note(c, a, p), c, a) for a in rotated(PROCESS_ARMS, p - 1)]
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

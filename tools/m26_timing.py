#!/usr/bin/env python3
# SPDX-License-Identifier: MIT
"""Timing of the final method (gated irregularity memo), T3 and mining from scratch on every cell of the campaign.

The main table of the paper needs one code for every number. The campaign of tools/campaign.py timed T3 and remine
under an older code, and the gated memo (T3-irregular-memo-gated) only on eleven cells; this driver runs the three
arms T3-irregular-memo-gated, T3 and remine on the 118 cells of the campaign where remine runs, under one code.
Within a cell the order of the three arms is rotated by one place from one cell to the next, so no arm always runs
first. Cells run in the order of their measured length in the campaign (T3 plus remine, shortest first), so a
failure in writing the records shows within minutes. Runs that reach the campaign's timeout (exit 3) count as
recorded, as in the campaign. Invariant records under results-invariant/m26-final-campaign, timing under
results/m26-final-campaign. The reference of mining from scratch is the campaign's own file for the cell.

Run on the measurement machine only (the recorder refuses another machine or another Java runtime):
    python3 tools/m26_timing.py run
It pulls, refuses a working tree with changes, compiles, keeps the Mac awake, runs every run not yet recorded by the
same code, and after each run commits its records and pushes; a failed push is reported and the next push carries
it. Running the same command again continues where it stopped.
    python3 tools/m26_timing.py status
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
INVARIANT = "results-invariant/m26-final-campaign"
TIMING = "results/m26-final-campaign"
ARMS = ["T3-irregular-memo-gated", "T3", "remine"]


def campaign_cells():
    """(dataset, split name, k, rho) of every cell where the campaign runs remine, in the campaign's order."""
    out = []
    for _, dataset, split, k, rho, arm in campaign.batch_runs(campaign.load_campaign()):
        if arm == "remine":
            out.append((dataset, pathlib.PurePosixPath(split).name, k, rho))
    return out


def measured_seconds():
    """Wall seconds of T3 plus remine per cell in the campaign's timing records; cells without both are absent."""
    seconds, arms = {}, {}
    base = ROOT / campaign.BATCH_TIMING  # the invariant records do not carry finished_at
    for meta in sorted(base.glob("*/run_meta.json")):
        m = json.loads(meta.read_text(encoding="utf-8"))
        wall = campaign.wall_seconds(m)
        for f in meta.parent.glob("*.csv"):
            rows = campaign.read_csv(f)
            if not rows or "arm" not in rows[0] or rows[0]["arm"] not in ("T3", "remine") or wall is None:
                continue
            r = rows[0]
            cell = (r["dataset"], r["split"], int(r["k"]), int(r["rho"]))
            seconds[cell] = seconds.get(cell, 0.0) + wall
            arms.setdefault(cell, set()).add(r["arm"])
    return {c: s for c, s in seconds.items() if arms[c] == {"T3", "remine"}}


def note(cell, arm):
    dataset, split, k, rho = cell
    return f"final campaign timing: {dataset} {split} k={k} rho={rho} arm={arm}"


def plan():
    cells = campaign_cells()
    length = measured_seconds()
    ordered = sorted(cells, key=lambda c: (c not in length, length.get(c, 0.0), cells.index(c)))
    items = []
    for i, c in enumerate(ordered):
        shift = i % len(ARMS)
        items += [(note(c, a), c, a) for a in ARMS[shift:] + ARMS[:shift]]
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

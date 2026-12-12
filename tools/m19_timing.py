#!/usr/bin/env python3
# SPDX-License-Identifier: MIT
"""Two timings on the measurement machine, in one command.

phases        where the fixed cost of a re-expansion goes: the differential tool with the two-path measurement on,
              which now also times the phases of each re-expansion taken (building the parent's projection, the bound
              pass, collecting candidates, projecting them, expanding kept subtrees). Same seven cells as
              tools/selector_path_timing.py, 3 runs each, records under results/m19-reexpansion-phases.
round-choice  the round-level choice between updating and mining from scratch (arm T3-round-choice, kappa fixed in
              experiments.Arm) against arms T3 and remine under the same code, on the nine cells where the prediction
              of tools/round_choice_prediction.py at that kappa mines at least one round from scratch. One run per cell
              and arm through experiments.ExperimentRunner (repetitions as the campaign: auto); invariant records under
              results-invariant/m19-round-choice, timing under results/m19-round-choice. The reference of mining from
              scratch is the campaign's own file for the cell (a top-k comparison, independent of machine and code).

Run on the measurement machine only (the recorder refuses another machine or another Java runtime):
    python3 tools/m19_timing.py run
It pulls, refuses a working tree with changes, compiles, keeps the Mac awake, runs every run not yet recorded by the
same code (phases first), and after each run commits its record(s) and pushes; a failed push is reported and the
next push carries it. Running the same command again continues where it stopped.
    python3 tools/m19_timing.py status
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
import run_and_record  # noqa: E402
import selector_path_timing as spt  # noqa: E402

ROOT = campaign.ROOT
PHASES_INTO = "results/m19-reexpansion-phases"
CHOICE_INVARIANT = "results-invariant/m19-round-choice"
CHOICE_TIMING = "results/m19-round-choice"
CHOICE_ARMS = ["T3", "remine", "T3-round-choice"]
# (dataset, split, k, rho): the cells where the prediction at kappa 2 mines at least one round from scratch
CHOICE_CELLS = [
    ("FIFA", "new-K10", 10, 30), ("FIFA", "new-K20", 10, 30), ("FIFA", "new-K50", 10, 30), ("FIFA", "new-K100", 10, 30),
    ("SIGN", "new-K10", 10, 20), ("SIGN", "new-K20", 10, 20), ("SIGN", "new-K100", 10, 100),
    ("BIBLE", "new-K10", 10, 1000), ("LEVIATHAN", "new-K10", 10, 200),
]


def phase_note(cell, rep):
    dataset, split, k, rho = cell
    return f"re-expansion phases: {dataset} {split} k={k} rho={rho} rep {rep}"


def choice_note(cell, arm):
    dataset, split, k, rho = cell
    return f"round choice: {dataset} {split} k={k} rho={rho} arm={arm}"


def plan():
    """[(note, kind, cell, extra)] in the order they run."""
    out = [(phase_note(c, r), "phases", c, r) for c in spt.CELLS for r in range(1, spt.REPS + 1)]
    out += [(choice_note(c, a), "choice", c, a) for c in CHOICE_CELLS for a in CHOICE_ARMS]
    return out


def recorded(head):
    """Notes of the complete records made by the same code as head."""
    done = set()
    for into, needs, codes in ((PHASES_INTO, "selector-decisions.csv", (0, 3)), (CHOICE_INVARIANT, "*.csv", (0, 3))):
        base = ROOT / into
        if not base.is_dir():
            continue
        for d in sorted(p for p in base.iterdir() if p.is_dir()):
            meta = d / "run_meta.json"
            if not meta.is_file() or not list(d.glob(needs)):
                continue
            m = json.loads(meta.read_text(encoding="utf-8"))
            if m.get("exit_code") in codes and campaign.same_code(m.get("git_commit"), head):
                done.add(m.get("note"))
    return done


def campaign_reference(cell):
    """The campaign's file of mining from scratch for the cell, or None."""
    dataset, split, k, rho = cell
    name = campaign.cell_file(dataset, split, k, rho, "T1")
    found = sorted((ROOT / campaign.BATCH_INVARIANT).glob(f"*/{name}"))
    return found[-1] if found else None


def command(kind, cell, extra, settings):
    dataset, split, k, rho = cell
    split_dir = pathlib.Path(os.path.expanduser(campaign.load_campaign()["data_root"])) / dataset / split
    if kind == "phases":
        java = ["java", f"-Xmx{settings['heap']}", "-cp", "target/classes", "checks.IncrementalAgainstScratch",
                str(split_dir), str(k), str(rho), str(k), "31", "baseline", "2a<=b", "measure"]
        return ["--into", PHASES_INTO], java, split_dir
    reference = campaign_reference(cell)
    java = ["java", f"-Xmx{settings['heap']}", "-cp", "target/classes", "experiments.ExperimentRunner",
            "--split", str(split_dir), "--dataset", dataset, "--k", str(k), "--rho", str(rho), "--arm", extra,
            "--reps", str(settings["reps"]), "--warmup-rounds", str(settings["warmup"]),
            "--timeout-seconds", str(settings["timeout"]), "--reference", str(reference)]
    return ["--into", CHOICE_INVARIANT, "--timing-into", CHOICE_TIMING], java, split_dir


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
    for tree in (PHASES_INTO, CHOICE_TIMING):
        refusal = run_and_record.measurement_tree_refusal(ROOT / tree, ROOT, ["java"])
        if refusal:
            sys.exit(f"refusing: {refusal}")
    c = campaign.load_campaign()
    settings = {"heap": c["heap"], "reps": c["reps"], "warmup": c["warmup_rounds"], "timeout": c["timeout_seconds"]}
    for note, kind, cell, extra in todo:
        if not command(kind, cell, extra, settings)[2].is_dir():
            sys.exit(f"refusing: split directory {command(kind, cell, extra, settings)[2]} does not exist")
        if kind == "choice" and campaign_reference(cell) is None:
            sys.exit(f"refusing: no campaign file of mining from scratch for {cell}")
    if subprocess.run(["mvn", "-q", "compile"], cwd=ROOT).returncode != 0:
        sys.exit("refusing: mvn -q compile failed")
    if sys.platform == "darwin":
        subprocess.Popen(["caffeinate", "-dims", "-w", str(os.getpid())])
    print(f"{len(todo)} run(s) to make of {len(plan())}, code {head[:7]}")
    failed = 0
    for i, (note, kind, cell, extra) in enumerate(todo, 1):
        print(f"[{i}/{len(todo)}] {note}", flush=True)
        into_args, java, _ = command(kind, cell, extra, settings)
        trees = [ROOT / into_args[1]] + ([ROOT / into_args[3]] if len(into_args) > 2 else [])
        before = [{p.name for p in t.glob("*")} if t.is_dir() else set() for t in trees]
        result = subprocess.run([sys.executable, "tools/run_and_record.py"] + into_args + ["--note", note, "--"] + java,
                                cwd=ROOT)
        new = [sorted({p.name for p in t.glob("*")} - b) if t.is_dir() else [] for t, b in zip(trees, before)]
        if result.returncode not in (0, 3) or any(len(n) != 1 for n in new):
            failed += 1
            print(f"  run failed (exit {result.returncode}); its record is left uncommitted for inspection", flush=True)
            continue
        if not args.no_git:
            paths = [f"{t.relative_to(ROOT).as_posix()}/{n[0]}" for t, n in zip(trees, new)]
            campaign.git("add", "--", *paths, check=True)
            campaign.git("commit", "-q", "-m", f"Record: {note}", check=True)
            pushed = campaign.git("push", "-q")
            if pushed.returncode != 0:
                print(f"  push failed, the next push carries it: {(pushed.stderr or pushed.stdout).strip()}", flush=True)
    left = [p for p in plan() if p[0] not in recorded(campaign.head_commit())]
    print(f"done: {len(plan()) - len(left)} of {len(plan())} runs recorded; {failed} failed in this pass"
          + ("; the timing has no run left" if not left else "; run the same command again"))
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main())

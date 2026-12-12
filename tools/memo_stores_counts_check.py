#!/usr/bin/env python3
# SPDX-License-Identifier: MIT
"""Check, by counters on the real cells, the two cheaper forms of the irregularity memo.

Arms, all under the current code: T3, T3-irregular-memo (codes in a boxed set), T3-irregular-memo-unboxed (same memo
in a primitive set) and T3-irregular-memo-gated (the unboxed memo, off until the end of the first update round that
re-expanded a parent). Cells: those of tools/m21_timing.py.

  run    runs each arm on each cell, counters only (one repetition, no warm-up, no timing), through
         tools/run_and_record.py into results-invariant/m22-memo-stores-counts; a run already recorded by the same code
         is skipped, so the command continues where it stopped.
  check  compares, per cell and round:
           unboxed against boxed  every column but the arm's label equal in every round (the store changes nothing
                                  else);
           gated against T3       every column but the label equal up to and including the gated arm's first update
                                  round with a re-expanded parent; after it, the top-k digest equal;
           every arm              the top-k equal to mining from scratch in every round (column match_t1).
         Prints the cells, rounds and columns compared, the rounds the gate was closed and open, and the reads of the
         update rounds of each arm over T3's; exits 1 on any difference or on a cell without all four records.

Usage: memo_stores_counts_check.py {run,check} [--commit SHA]
--commit names the code whose records are read (default: the current one); check needs it once the code has moved on.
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

ROOT = campaign.ROOT
INTO = "results-invariant/m22-memo-stores-counts"
ARMS = ["T3", "T3-irregular-memo", "T3-irregular-memo-unboxed", "T3-irregular-memo-gated"]
CELLS = m21_timing.CELLS
IGNORED = {"arm"}


def note(cell, arm):
    dataset, split, k, rho = cell
    return f"memo store counters: {dataset} {split} k={k} rho={rho} arm={arm}"


def records(head):
    """{note: record directory} of the complete records made by the same code as head."""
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


def same_rows(a_rows, b_rows, upto=None):
    """[differences] between two arms' rows, every column but IGNORED, in rounds <= upto (all rounds if None)."""
    out = []
    if len(a_rows) != len(b_rows):
        out.append(f"rows {len(a_rows)} against {len(b_rows)}")
    for a, b in zip(a_rows, b_rows):
        if upto is not None and int(a["round"]) > upto:
            break
        if set(a) != set(b):
            out.append(f"round {a['round']}: columns differ")
            continue
        for c in a:
            if c not in IGNORED and a[c] != b[c]:
                out.append(f"round {a['round']}: {c} {a[c]} against {b[c]}")
    return out


def gate_round(gated_rows):
    """The first update round in which the gated arm re-expanded a parent, or None."""
    for r in gated_rows:
        if int(r["round"]) >= 1 and int(r["reexpanded_parents"]) > 0:
            return int(r["round"])
    return None


def gated_against_t3(gated_rows, t3_rows):
    """[differences]: equal to T3 up to the gate round, same top-k after it. Returns (differences, closed, open)."""
    g = gate_round(gated_rows)
    out = same_rows(gated_rows, t3_rows, upto=g)
    opened = 0
    for a, b in zip(gated_rows, t3_rows):
        if g is not None and int(a["round"]) > g:
            opened += 1
            if a["topk_digest"] != b["topk_digest"]:
                out.append(f"round {a['round']}: topk_digest {a['topk_digest']} against {b['topk_digest']}")
    return out, len(gated_rows) - opened, opened


def exact(rows):
    """[rounds whose top-k differs from mining from scratch]."""
    return [r["round"] for r in rows if r["match_t1"] not in ("yes", "na")]


def update_reads(rows):
    return sum(int(r["sequence_visits"]) for r in rows if int(r["round"]) >= 1)


def check(head):
    done = records(head)
    cells, rounds, columns, closed, opened, problems, missing, lines = 0, 0, 0, 0, 0, [], [], []
    for cell in CELLS:
        ds = [done.get(note(cell, a)) for a in ARMS]
        if any(d is None for d in ds):
            missing.append(cell)
            continue
        t3, boxed, unboxed, gated = (campaign.read_csv(next(d.glob("*.csv"))) for d in ds)
        cells += 1
        rounds += len(t3)
        columns = len(t3[0]) - len(IGNORED)
        problems += [f"{cell} unboxed: {p}" for p in same_rows(unboxed, boxed)]
        diffs, c, o = gated_against_t3(gated, t3)
        problems += [f"{cell} gated: {p}" for p in diffs]
        closed += c
        opened += o
        for arm, rows in zip(ARMS, (t3, boxed, unboxed, gated)):
            problems += [f"{cell} {arm}: round {r} differs from mining from scratch" for r in exact(rows)]
        base = max(1, update_reads(t3))
        lines.append(f"  {cell[0]} {cell[1]}: gate round {gate_round(gated)}; update reads over T3: boxed "
                     f"{update_reads(boxed) / base:.3f}, unboxed {update_reads(unboxed) / base:.3f}, gated "
                     f"{update_reads(gated) / base:.3f}")
    print(f"cells compared {cells} of {len(CELLS)}, rounds {rounds}, columns {columns}; gated rounds closed {closed}, "
          f"open {opened}; differences {len(problems)}; cells without all records {len(missing)}")
    for line in lines:
        print(line)
    for p in problems[:30]:
        print("  " + p)
    for m in missing:
        print(f"  no record: {m}")
    return 1 if problems or missing or cells == 0 else 0


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    parser.add_argument("action", choices=["run", "check"])
    parser.add_argument("--commit")
    args = parser.parse_args(argv)
    if args.action == "run" and args.commit:
        sys.exit("refusing: run records the current code; --commit is for check only")
    head = args.commit or campaign.head_commit()
    if args.action == "check":
        return check(head)
    c = campaign.load_campaign()
    root = pathlib.Path(os.path.expanduser(c["data_root"]))
    done = records(head)
    todo = [(cell, arm) for cell in CELLS for arm in ARMS if note(cell, arm) not in done]
    print(f"{len(todo)} of {len(CELLS) * len(ARMS)} runs to make, code {head[:7]}", flush=True)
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

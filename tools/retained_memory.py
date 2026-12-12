#!/usr/bin/env python3
# SPDX-License-Identifier: MIT
"""Summary and check of the retained-memory runs (tools/m30_memory.py).

Per cell: the heap still in use after a full collection at the end of every round, for mining from scratch, T3 and
the method, and for the two incremental arms the difference to mining from scratch at the same round -- the memory
of the state kept for the next round. Checks, each with its count:
  every run finished every round, and every round carries a retained heap and no round time;
  the three arms of a cell have the same rounds;
  every shared column of the invariant record equals the final campaign's record of the same arm and cell in every
  round: reading the heap between rounds changed nothing the miner did.
Writes retained-memory-cells.csv under --out (one row per cell and arm: megabytes after the first round, after the
last round, the largest over the rounds; for an incremental arm the largest and the last difference to mining from
scratch, and that last difference over mining from scratch's own value). Exits 1 on any difference, on a missing
record, or when nothing was compared.

Usage: retained_memory.py summarize [--commit SHA] [--out DIR]
"""

import argparse
import csv
import json
import os
import pathlib
import sys

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import ablation_counts  # noqa: E402
import campaign  # noqa: E402
import m30_memory  # noqa: E402

ROOT = campaign.ROOT
BASE = "remine"
NA = "na"


def records(head):
    """{note: (invariant rows, memory rows)} of the runs recorded by this code."""
    out = {}
    base = ROOT / m30_memory.INVARIANT
    if base.is_dir():
        for d in sorted(p for p in base.iterdir() if p.is_dir()):
            meta = d / "run_meta.json"
            paired = ROOT / m30_memory.TIMING / d.name
            if meta.is_file() and list(d.glob("*.csv")) and paired.is_dir() and list(paired.glob("*.csv")):
                m = json.loads(meta.read_text(encoding="utf-8"))
                if m.get("exit_code") == 0 and campaign.same_code(m.get("git_commit"), head):
                    out[m.get("note")] = (campaign.read_csv(next(d.glob("*.csv"))),
                                          campaign.read_csv(next(paired.glob("*.csv"))))
    return out


def memory_problems(rows):
    """[problems] of one memory file: a round not finished, without a retained heap, or carrying a time."""
    out = []
    if not rows:
        return ["no round"]
    for r in rows:
        if r["status"] != "OK":
            out.append(f"round {r['round']}: status {r['status']}")
        elif r.get("retained_heap_mb", NA) == NA:
            out.append(f"round {r['round']}: no retained heap")
        if r["round_ms"] != NA or r["peak_heap_mb"] != NA:
            out.append(f"round {r['round']}: carries a time or a sampled peak")
    return out


def megabytes(rows):
    return [float(r["retained_heap_mb"]) for r in rows]


def cell_rows(cell, memory):
    """Rows of the summary for one cell; memory is {arm: memory rows}, every arm with the same rounds."""
    base = megabytes(memory[BASE])
    out = []
    for arm in m30_memory.ARMS:
        v = megabytes(memory[arm])
        row = {"dataset": cell[0], "split": cell[1], "k": cell[2], "rho": cell[3], "arm": arm, "rounds": len(v),
               "first_round_mb": f"{v[0]:.3f}", "last_round_mb": f"{v[-1]:.3f}", "max_mb": f"{max(v):.3f}",
               "state_max_mb": "", "state_last_mb": "", "state_last_over_scratch": ""}
        if arm != BASE:
            state = [a - b for a, b in zip(v, base)]
            row.update(state_max_mb=f"{max(state):.3f}", state_last_mb=f"{state[-1]:.3f}",
                       state_last_over_scratch=f"{state[-1] / base[-1]:.4f}")
        out.append(row)
    return out


def summarize(head, out_dir):
    done = records(head)
    out, problems, missing, rounds = [], [], [], 0
    for cell in m30_memory.cells():
        notes = {arm: m30_memory.note(cell, arm) for arm in m30_memory.ARMS}
        if any(n not in done for n in notes.values()):
            missing += [n for n in notes.values() if n not in done]
            continue
        name = "/".join(str(x) for x in cell)
        earlier = ablation_counts.final_rows(cell)
        memory = {}
        for arm, n in notes.items():
            invariant, memory[arm] = done[n]
            problems += [f"{name} {arm}: {p}" for p in memory_problems(memory[arm])]
            problems += [f"{name} {arm} against the final campaign: {p}"
                         for p in ablation_counts.same_shared_columns(invariant, earlier[arm])]
            rounds += len(invariant)
        if len({len(v) for v in memory.values()}) != 1:
            problems.append(f"{name}: the arms have different numbers of rounds")
            continue
        if any(memory_problems(v) for v in memory.values()):
            continue
        out += cell_rows(cell, memory)
    print(f"cells summarized {len(out) // len(m30_memory.ARMS)} of {len(m30_memory.cells())}; rounds compared with "
          f"the final campaign {rounds}; differences {len(problems)}; runs without a record {len(missing)}")
    for r in out:
        print(f"  {r['dataset']:22s} k={r['k']:<5} {r['arm']:24s} last round {r['last_round_mb']:>10s} MB  largest "
              f"{r['max_mb']:>10s} MB  state at the last round {r['state_last_mb'] or '-':>9s} MB "
              f"({r['state_last_over_scratch'] or '-'} of mining from scratch)")
    for p in problems[:30]:
        print("  " + p)
    for m in missing[:30]:
        print("  no record: " + m)
    if out_dir and out:
        with open(pathlib.Path(out_dir) / "retained-memory-cells.csv", "w", newline="") as f:
            w = csv.DictWriter(f, fieldnames=list(out[0]))
            w.writeheader()
            w.writerows(out)
    return 1 if problems or missing or not out else 0


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    parser.add_argument("action", choices=["summarize"])
    parser.add_argument("--commit")
    parser.add_argument("--out", default=os.environ.get("RUN_RECORD_DIR"))
    args = parser.parse_args(argv)
    return summarize(args.commit or campaign.head_commit(), args.out)


if __name__ == "__main__":
    sys.exit(main())

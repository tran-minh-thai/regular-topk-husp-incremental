#!/usr/bin/env python3
# SPDX-License-Identifier: MIT
"""Counters of the closing gate (arm T3-irregular-memo-gated-closing) on every cell of the final campaign.

Cells: those of the final campaign where its gated arm finished (116 of 118). The arm is the gated memo that closes for good once it has noted more extensions than it has saved looks
(FastIncrementalMiner.setIrregularMemoGatedClosing). Counters do not depend on the machine, so this runs anywhere.

  run    one counters-only run (one repetition, no warm-up, no timing) per cell, through tools/run_and_record.py into
         results-invariant/m27-memo-closing-counts; a run already recorded by the same code is skipped.
  check  compares, per cell, with the final campaign's records (results-invariant/m26-final-campaign, read through its
         summary):
           against the gated arm   every shared column but the arm equal in every round up to and including the
                                   round in which the memo closed (until then the two arms are one arm), all rounds
                                   when it never closed;
           against T3              the top-k digest equal in every round;
           every round             the top-k equal to mining from scratch (column match_t1).
         Prints, per cell, the round the memo opened and closed, its saved looks and noted extensions over the open
         rounds, and the update-round reads of the closing arm over T3 and over the gated arm. Exits 1 on any
         difference, on a cell without its record, or when nothing was compared.

Usage: memo_closing_counts.py {run,check} [--commit SHA] [--out DIR]
--out (check only) also writes memo-closing-cells.csv there (default RUN_RECORD_DIR when set).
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
import m26_timing  # noqa: E402

ROOT = campaign.ROOT
INTO = "results-invariant/m27-memo-closing-counts"
ARM = "T3-irregular-memo-gated-closing"
FINAL_SUMMARY = ROOT / "results/m26-final-campaign-summary/20261109T173646/campaign-runs.csv"
IGNORED = {"arm"}


def note(cell):
    dataset, split, k, rho = cell
    return f"memo closing counters: {dataset} {split} k={k} rho={rho} arm={ARM}"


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


def closing_round(rows):
    """The first round whose memo state is closed (the memo closed at the end of the round before), or None."""
    for r in rows:
        if r.get("memo_state") == "closed":
            return int(r["round"])
    return None


def opening_round(rows):
    for r in rows:
        if r.get("memo_state") == "open":
            return int(r["round"])
    return None


def compare(closing, gated, t3):
    """[differences] of one cell (see the module doc)."""
    out = []
    c = closing_round(closing)
    upto = (c - 1) if c is not None else None
    shared = (set(closing[0]) & set(gated[0])) - IGNORED if closing and gated else set()
    if len(closing) != len(gated) or len(closing) != len(t3):
        out.append(f"rows {len(closing)} against gated {len(gated)}, T3 {len(t3)}")
    for a, b in zip(closing, gated):
        if upto is not None and int(a["round"]) > upto:
            break
        for col in sorted(shared):
            if a[col] != b[col]:
                out.append(f"round {a['round']}: {col} {a[col]} against gated {b[col]}")
                break
    for a, b in zip(closing, t3):
        if a["status"] == "OK" and b["status"] == "OK" and a["topk_digest"] != b["topk_digest"]:
            out.append(f"round {a['round']}: topk_digest differs from T3")
    out += [f"round {r['round']} differs from mining from scratch" for r in closing if r["match_t1"] == "no"]
    return out, len(shared)


def update_reads(rows):
    return sum(int(r["sequence_visits"]) for r in rows if int(r["round"]) >= 1 and r["status"] == "OK")


def finished_cells():
    """Cells of the final campaign where its gated arm finished. Where it did not (Ta-Feng rho=10000 k=500, 1000: out of
    memory in round 0, as T3), the closing arm is the same arm until round 0 ends, so it cannot finish either, and a run
    would spend more than an hour per cell to say so."""
    rows = fcc.read_csv(FINAL_SUMMARY)
    ok = {fcc.key_of(r) for r in rows if r["arm"] == fcc.GATED and r["status"] == "OK"}
    return [c for c in m26_timing.campaign_cells() if tuple(str(x) for x in c) in ok]


def final_rows():
    """{cell: {arm: per-round rows}} of the final campaign."""
    cells = fcc.by_cell(fcc.read_csv(FINAL_SUMMARY))
    return {cell: {arm: fcc.read_csv(fcc.rounds_file(fcc.FINAL_INVARIANT, row)) for arm, row in arms.items()}
            for cell, arms in cells.items()}


def check(head, out_dir):
    done = records(head)
    final = final_rows()
    rows_out, problems, missing = [], [], []
    compared_rounds = 0
    expected = {tuple(str(x) for x in c) for c in finished_cells()}
    for cell in sorted(c for c in final if c in expected):
        d = done.get(note(cell))
        if d is None:
            missing.append(cell)
            continue
        closing = campaign.read_csv(next(d.glob("*.csv")))
        gated, t3 = final[cell][fcc.GATED], final[cell][fcc.T3]
        diffs, columns = compare(closing, gated, t3)
        problems += [f"{'/'.join(cell)}: {p}" for p in diffs]
        compared_rounds += len(closing)
        opened = [r for r in closing if r.get("memo_state") == "open"]
        base_t3, base_g = update_reads(t3), update_reads(gated)
        rows_out.append({
            "dataset": cell[0], "split": cell[1], "k": cell[2], "rho": cell[3], "status": closing[-1]["status"],
            "opened_round": opening_round(closing) if opening_round(closing) is not None else "",
            "closed_round": closing_round(closing) if closing_round(closing) is not None else "",
            "rounds_open": len(opened),
            "saved_looks_open": sum(int(r["skipped_known_irregular"]) for r in opened),
            "noted_open": sum(int(r["noted_irregular"]) for r in opened),
            "reads_over_t3": f"{update_reads(closing) / base_t3:.4f}" if base_t3 else "",
            "reads_over_gated": f"{update_reads(closing) / base_g:.4f}" if base_g else "",
            "shared_columns": columns,
        })
    opened = [r for r in rows_out if r["opened_round"] != ""]
    closed = [r for r in rows_out if r["closed_round"] != ""]
    print(f"cells compared {len(rows_out)} of {len(expected)} (final campaign: {len(final)}), rounds {compared_rounds}; memo opened in {len(opened)}, "
          f"closed in {len(closed)}; differences {len(problems)}; cells without a record {len(missing)}")
    for r in closed:
        print(f"  closed: {r['dataset']} {r['split']} k={r['k']} rho={r['rho']}: opened {r['opened_round']}, closed "
              f"{r['closed_round']}, saved looks {r['saved_looks_open']}, noted {r['noted_open']}, reads over T3 "
              f"{r['reads_over_t3']}, over gated {r['reads_over_gated']}")
    for p in problems[:30]:
        print("  " + p)
    for m in missing[:30]:
        print(f"  no record: {m}")
    if out_dir and rows_out:
        with open(pathlib.Path(out_dir) / "memo-closing-cells.csv", "w", newline="") as f:
            w = csv.DictWriter(f, fieldnames=list(rows_out[0]))
            w.writeheader()
            w.writerows(rows_out)
    return 1 if problems or missing or not rows_out else 0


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
    cells = finished_cells()
    todo = [cell for cell in cells if note(cell) not in done]
    print(f"{len(todo)} of {len(cells)} runs to make, code {head[:7]}", flush=True)
    failed = 0
    for i, cell in enumerate(todo, 1):
        dataset, split, k, rho = cell
        reference = m19_timing.campaign_reference(cell)
        if reference is None:
            sys.exit(f"refusing: no campaign file of mining from scratch for {cell}")
        java = ["java", f"-Xmx{c['heap']}", "-cp", "target/classes", "experiments.ExperimentRunner",
                "--split", str(root / dataset / split), "--dataset", dataset, "--k", str(k), "--rho", str(rho),
                "--arm", ARM, "--reps", "1", "--warmup-rounds", "0", "--timeout-seconds", str(c["timeout_seconds"]),
                "--reference", str(reference), "--no-timing"]
        print(f"[{i}/{len(todo)}] {note(cell)}", flush=True)
        result = subprocess.run([sys.executable, "tools/run_and_record.py", "--into", INTO, "--note", note(cell),
                                 "--"] + java, cwd=ROOT, stdout=subprocess.DEVNULL)
        if result.returncode not in (0, 3):
            failed += 1
            print(f"  run failed (exit {result.returncode})", flush=True)
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main())

#!/usr/bin/env python3
# SPDX-License-Identifier: MIT
"""Check, by counters, that the round-level choice runs exactly as T3 on the cells where its prediction mines nothing.

The rule of arm T3-round-choice depends on counts only, and before its first round mined from scratch the arm runs
the drop-aware update itself. So on a cell where replaying the rule over T3's own counts never mines, the arm must
make the same choices and the same reads as T3, round by round. This tool tests that directly:

  run    runs the arm, counters only (no timing, one repetition, no warm-up), on every cell of the prediction record
         (tools/round_choice_prediction.py) whose row at the given kappa mines no round; records under
         results-invariant/m19-round-choice-other-cells, one per cell; a cell already recorded by the same code is
         skipped, so the command continues where it stopped;
  check  compares each record with the campaign's file of arm T3 for the cell: no round mined from scratch, and the
         columns of COMPARED equal in every round. Prints the number of cells and rounds compared, and every difference;
         exits 1 if there is one, or if a cell of the prediction has no record.

Usage: round_choice_counts_check.py {run,check} --prediction FILE [--kappa 2.0] [--commit SHA]
--commit names the code whose records are read (default: the current one); check needs it once the code has moved on.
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

ROOT = campaign.ROOT
INTO = "results-invariant/m19-round-choice-other-cells"
ARM = "T3-round-choice"
COMPARED = ["status", "sequences", "topk_digest", "theta_k", "match_t1", "true_drop_t1", "sequence_visits", "ldb_visits",
            "ndb_visits", "expanded_nodes", "projected_nodes", "tree_size", "records", "reexpanded_parents"]


def cells(prediction, kappa):
    out = []
    for r in campaign.read_csv(prediction):
        if float(r["kappa"]) == kappa and int(r["rounds_mined"]) == 0:
            out.append((r["dataset"], r["split"], int(r["k"]), int(r["rho"])))
    return out


def note(cell):
    dataset, split, k, rho = cell
    return f"round choice counters: {dataset} {split} k={k} rho={rho} arm={ARM}"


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


def campaign_file(cell, arm):
    dataset, split, k, rho = cell
    found = sorted((ROOT / campaign.BATCH_INVARIANT).glob(f"*/{campaign.cell_file(dataset, split, k, rho, arm)}"))
    return found[-1] if found else None


def compare(arm_rows, t3_rows):
    """[differences] between the arm's rows and T3's, round by round."""
    out = []
    if len(arm_rows) != len(t3_rows):
        out.append(f"rows {len(arm_rows)} against {len(t3_rows)}")
    for a, b in zip(arm_rows, t3_rows):
        if a["remined"] != "no" and a["round"] != "0":
            out.append(f"round {a['round']}: mined from scratch")
        for c in COMPARED:
            if a[c] != b[c]:
                out.append(f"round {a['round']}: {c} {a[c]} against {b[c]}")
    return out


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    parser.add_argument("action", choices=["run", "check"])
    parser.add_argument("--prediction", required=True)
    parser.add_argument("--kappa", type=float, default=2.0)
    parser.add_argument("--commit")
    args = parser.parse_args(argv)
    if args.action == "run" and args.commit:
        sys.exit("refusing: run records the current code; --commit is for check only")
    head = args.commit or campaign.head_commit()
    todo = cells(pathlib.Path(args.prediction), args.kappa)
    done = records(head)
    if args.action == "run":
        c = campaign.load_campaign()
        root = pathlib.Path(os.path.expanduser(c["data_root"]))
        left = [cell for cell in todo if note(cell) not in done]
        print(f"{len(left)} of {len(todo)} cells to run, code {head[:7]}", flush=True)
        for i, cell in enumerate(left, 1):
            dataset, split, k, rho = cell
            reference = campaign_file(cell, "T1")
            if reference is None:
                print(f"  no campaign file of mining from scratch for {cell}; skipped", flush=True)
                continue
            java = ["java", f"-Xmx{c['heap']}", "-cp", "target/classes", "experiments.ExperimentRunner",
                    "--split", str(root / dataset / split), "--dataset", dataset, "--k", str(k), "--rho", str(rho),
                    "--arm", ARM, "--reps", "1", "--warmup-rounds", "0", "--timeout-seconds", str(c["timeout_seconds"]),
                    "--reference", str(reference), "--no-timing"]
            print(f"[{i}/{len(left)}] {note(cell)}", flush=True)
            subprocess.run([sys.executable, "tools/run_and_record.py", "--into", INTO, "--note", note(cell), "--"] + java,
                           cwd=ROOT, stdout=subprocess.DEVNULL)
        return 0
    cells_compared, rounds, problems, missing = 0, 0, [], []
    for cell in todo:
        d = done.get(note(cell))
        t3 = campaign_file(cell, "T3")
        if d is None or t3 is None:
            missing.append(cell)
            continue
        arm_rows = campaign.read_csv(next(d.glob("*.csv")))
        t3_rows = campaign.read_csv(t3)
        cells_compared += 1
        rounds += len(arm_rows)
        problems += [f"{cell}: {p}" for p in compare(arm_rows, t3_rows)]
    print(f"cells compared {cells_compared} of {len(todo)}, rounds {rounds}, columns {len(COMPARED)}; "
          f"differences {len(problems)}; cells without a record {len(missing)}")
    for p in problems[:20]:
        print("  " + p)
    for m in missing[:20]:
        print(f"  no record: {m}")
    return 1 if problems or missing else 0


if __name__ == "__main__":
    sys.exit(main())

#!/usr/bin/env python3
# SPDX-License-Identifier: MIT
"""Prediction of the round-level choice between updating and mining from scratch, from the campaign's records.

The rule (FastIncrementalMiner.setRemineWhenUpdateDearer): before round r, mine from scratch when
    kappa * U > S * n_r / n_S
where U is the sequence reads of the last round that updated, S the reads of the last full mining and n_S its number
of sequences, n_r the sequences after batch r. The first round after the initial mining updates.

For every cell holding both arms T3 and remine (campaign code only, as tools/summarize_campaign.py reads it), the rule
is replayed over the rounds with the measured counts (column sequence_visits) and times (median over repetitions of
round_ms): a round the rule updates costs T3's round, a round it mines costs remine's round and its reads become S.
This is a PREDICTION, not a measurement: an update round after a round mined from scratch starts from a fresh tree,
which the replay prices as T3's round from its own tree. Only a run of the arm itself measures it.

Usage: round_choice_prediction.py --kappa K [K ...] [--out DIR]   (default out: RUN_RECORD_DIR)
Output: round-choice-prediction.csv, one row per cell and kappa.
"""

import argparse
import csv
import json
import os
import pathlib
import statistics
import sys

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import campaign  # noqa: E402

COLUMNS = ["dataset", "split", "k", "rho", "kappa", "rounds", "rounds_mined", "t3_s", "remine_s", "predicted_s",
           "predicted_over_best"]


def replay(kappa, sequences, t3_reads, t3_ms, remine_reads, remine_ms, initial_reads, initial_sequences):
    """(rounds mined from scratch, predicted ms) over rounds 1..R; every list is indexed by round."""
    last_update, last_scratch, last_n = -1, initial_reads, initial_sequences
    mined, total = 0, 0.0
    for r in range(1, len(sequences)):
        dearer = last_update >= 0 and kappa * last_update > last_scratch * sequences[r] / last_n
        if dearer:
            mined += 1
            total += remine_ms[r]
            last_scratch, last_n = remine_reads[r], sequences[r]
        else:
            total += t3_ms[r]
            last_update = t3_reads[r]
    return mined, total


def medians(timing_rows):
    by = {}
    for r in timing_rows:
        if r["status"] == "OK":
            by.setdefault(int(r["round"]), []).append(float(r["round_ms"]))
    return {k: statistics.median(v) for k, v in by.items()}


def cells(invariant_tree, timing_tree, pin):
    runs = {}
    for record in sorted(p for p in pathlib.Path(invariant_tree).iterdir() if p.is_dir()):
        meta = record / "run_meta.json"
        if not meta.is_file() or not campaign.same_code(json.loads(meta.read_text(encoding="utf-8")).get("git_commit"), pin):
            continue
        for f in record.glob("*.csv"):
            rows = campaign.read_csv(f)
            if not rows or "sequence_visits" not in rows[0] or rows[0]["arm"] not in ("T3", "remine"):
                continue
            timing = pathlib.Path(timing_tree) / record.name / f.name
            if not timing.is_file():
                continue
            r0 = rows[0]
            runs[(r0["dataset"], r0["split"], r0["k"], r0["rho"], r0["arm"])] = (rows, medians(campaign.read_csv(timing)))
    out = {}
    for key in runs:
        cell = key[:4]
        if key[4] != "T3" or cell + ("remine",) not in runs:
            continue
        (t3, t3ms), (rm, rmms) = runs[cell + ("T3",)], runs[cell + ("remine",)]
        rounds = len(t3) - 1
        complete = (all(r["status"] == "OK" for r in t3 + rm) and len(rm) == len(t3)
                    and all(i in t3ms and i in rmms for i in range(rounds + 1)))
        if complete:
            out[cell] = dict(sequences=[int(r["sequences"]) for r in t3], t3_reads=[int(r["sequence_visits"]) for r in t3],
                             t3_ms=[t3ms[i] for i in range(rounds + 1)],
                             remine_reads=[int(r["sequence_visits"]) for r in rm],
                             remine_ms=[rmms[i] for i in range(rounds + 1)])
    return out


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    parser.add_argument("--kappa", type=float, nargs="+", required=True)
    parser.add_argument("--out", default=os.environ.get("RUN_RECORD_DIR"))
    args = parser.parse_args(argv)
    if not args.out:
        sys.exit("refusing: no --out and no RUN_RECORD_DIR; run it through tools/run_and_record.py or pass --out")
    root = campaign.ROOT
    pin = (root / campaign.BATCH_INVARIANT / campaign.CAMPAIGN_CODE).read_text(encoding="utf-8").split()[0]
    data = cells(root / campaign.BATCH_INVARIANT, root / campaign.BATCH_TIMING, pin)
    rows = []
    for cell in sorted(data, key=lambda c: (c[0], c[1], int(c[2]), int(c[3]))):
        d = data[cell]
        t3_s = sum(d["t3_ms"][1:]) / 1000
        rm_s = sum(d["remine_ms"][1:]) / 1000
        for kappa in args.kappa:
            mined, ms = replay(kappa, d["sequences"], d["t3_reads"], d["t3_ms"], d["remine_reads"], d["remine_ms"],
                               d["t3_reads"][0], d["sequences"][0])
            rows.append(dict(zip(["dataset", "split", "k", "rho"], cell), kappa=kappa, rounds=len(d["sequences"]) - 1,
                             rounds_mined=mined, t3_s=f"{t3_s:.3f}", remine_s=f"{rm_s:.3f}",
                             predicted_s=f"{ms / 1000:.3f}", predicted_over_best=f"{ms / 1000 / min(t3_s, rm_s):.4f}"))
    out = pathlib.Path(args.out)
    out.mkdir(parents=True, exist_ok=True)
    with open(out / "round-choice-prediction.csv", "w", newline="", encoding="utf-8") as f:
        writer = csv.DictWriter(f, fieldnames=COLUMNS, lineterminator="\n")
        writer.writeheader()
        writer.writerows(rows)
    print(f"campaign code {pin[:7]}: {len(data)} cells with both arms complete, {len(args.kappa)} value(s) of kappa")
    return 0


if __name__ == "__main__":
    sys.exit(main())

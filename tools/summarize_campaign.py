#!/usr/bin/env python3
# SPDX-License-Identifier: MIT
"""One row per recorded run of the measurement campaign, read from its records: the data the tables are made from.

Every value is read from the run's own files; none is typed or estimated:

* from the invariant file (results-invariant/...): status of the last round, rounds finished, rounds compared with
  mining from scratch and rounds that differ (column match_t1), rounds where the k-th utility truly fell (column
  true_drop_t1), unchanged-sequence visits over the update rounds (rounds >= 1), tree size and records in the last
  round;
* from the paired timing file (results/...): for every repetition, the summed round times over all rounds (total) and
  over the update rounds only (rounds >= 1); the median, smallest and largest over repetitions; the number of
  repetitions; the largest peak heap of any round.

A run counts only when its record was made by the code of the campaign (results-invariant/m05-campaign/
CAMPAIGN_CODE.txt, same code as tools/campaign.py compares it); other records in the trees are counted and named, not
read. Times of a repetition that did not finish every round are not summed: a run that did not finish reports its
status and how far it got, with empty time columns, so it can never be read as a fast run.

Usage, from the repository root:
    python3 tools/summarize_campaign.py [--invariant-tree DIR] [--timing-tree DIR] [--commit SHA] [--out DIR]
--commit reads the records of that code instead of the campaign's (for trees other than the campaign's).
--by-note adds the run's note as a last column and requires the notes, not the cells, to be distinct: for trees that
run the same cell and arm in several processes on purpose, each process with its own note.
The output is campaign-runs.csv under --out (default RUN_RECORD_DIR, the record the recorder made for this run).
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

COLUMNS = ["dataset", "split", "k", "rho", "arm", "status", "increments", "rounds_finished", "rounds_compared",
           "rounds_differing", "true_drop_rounds", "unchanged_visits_update_rounds", "tree_size_last", "records_last",
           "reps", "total_s_median", "total_s_min", "total_s_max", "update_s_median", "update_s_min", "update_s_max",
           "peak_heap_mb_max", "record"]


def summarize_run(invariant_rows, timing_rows):
    """The row of one run (without its key and record columns)."""
    last = invariant_rows[-1]
    finished = [r for r in invariant_rows if r["status"] == "OK"]
    compared = [r for r in invariant_rows if r["match_t1"] in ("yes", "no")]
    out = {
        "status": last["status"],
        "increments": int(last["increments"]),
        "rounds_finished": len(finished),
        "rounds_compared": len(compared),
        "rounds_differing": sum(r["match_t1"] == "no" for r in compared),
        "true_drop_rounds": sum(r["true_drop_t1"] == "yes" for r in invariant_rows),
        # "na" for mining from scratch, which has no unchanged sequences: written empty, never as 0.
        "unchanged_visits_update_rounds": ("" if any(r["ndb_visits"] == "na" for r in finished) else
                                           sum(int(r["ndb_visits"]) for r in finished if int(r["round"]) >= 1)),
        "tree_size_last": last["tree_size"],
        "records_last": last["records"],
    }
    rounds_needed = set(range(out["increments"] + 1))
    by_rep = {}
    for r in timing_rows or []:
        by_rep.setdefault(r["rep"], []).append(r)
    totals, updates, peak = [], [], None
    for rows in by_rep.values():
        for r in rows:
            if r["peak_heap_mb"] not in ("", None):
                peak = max(peak or 0.0, float(r["peak_heap_mb"]))
        if {int(r["round"]) for r in rows if r["status"] == "OK"} != rounds_needed:
            continue  # a repetition that did not finish every round is not summed
        totals.append(sum(float(r["round_ms"]) for r in rows) / 1000.0)
        updates.append(sum(float(r["round_ms"]) for r in rows if int(r["round"]) >= 1) / 1000.0)
    out["reps"] = len(totals)
    for name, values in (("total_s", totals), ("update_s", updates)):
        out[f"{name}_median"] = f"{statistics.median(values):.3f}" if values else ""
        out[f"{name}_min"] = f"{min(values):.3f}" if values else ""
        out[f"{name}_max"] = f"{max(values):.3f}" if values else ""
    out["peak_heap_mb_max"] = f"{peak:.1f}" if peak is not None else ""
    return out


def collect(invariant_tree, timing_tree, pin):
    rows, other_code, unpaired = [], [], []
    for record in sorted(p for p in pathlib.Path(invariant_tree).iterdir() if p.is_dir()):
        meta = record / "run_meta.json"
        if not meta.is_file():
            continue
        meta = json.loads(meta.read_text(encoding="utf-8"))
        if not campaign.same_code(meta.get("git_commit"), pin):
            other_code.append(record.name)
            continue
        for f in sorted(record.glob("*.csv")):
            invariant_rows = campaign.read_csv(f)
            if not invariant_rows or "match_t1" not in invariant_rows[0]:
                continue  # the regularity-filter probe has its own file shape and no timing
            timing = pathlib.Path(timing_tree) / record.name / f.name
            timing_rows = campaign.read_csv(timing) if timing.is_file() else None
            if timing_rows is None:
                unpaired.append(f"{record.name}/{f.name}")
            r0 = invariant_rows[0]
            row = {"dataset": r0["dataset"], "split": r0["split"], "k": r0["k"], "rho": r0["rho"], "arm": r0["arm"],
                   "record": record.name, "note": meta.get("note") or ""}
            row.update(summarize_run(invariant_rows, timing_rows))
            rows.append(row)
    return rows, other_code, unpaired


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    parser.add_argument("--invariant-tree", default=campaign.BATCH_INVARIANT)
    parser.add_argument("--timing-tree", default=campaign.BATCH_TIMING)
    parser.add_argument("--commit", help="the code whose records are read, instead of the campaign's pin")
    parser.add_argument("--out", default=os.environ.get("RUN_RECORD_DIR"))
    parser.add_argument("--by-note", action="store_true",
                        help="add the run's note and require distinct notes instead of distinct cells")
    args = parser.parse_args(argv)
    if not args.out:
        sys.exit("refusing: no --out and no RUN_RECORD_DIR; run it through tools/run_and_record.py or pass --out")
    root = campaign.ROOT
    pin_file = root / campaign.BATCH_INVARIANT / campaign.CAMPAIGN_CODE
    if args.commit:
        pin = args.commit
    elif not pin_file.is_file():
        sys.exit(f"refusing: {pin_file.relative_to(root).as_posix()} does not exist, so the campaign's code is unknown")
    else:
        pin = pin_file.read_text(encoding="utf-8").split()[0]
    rows, other_code, unpaired = collect(root / args.invariant_tree, root / args.timing_tree, pin)
    if args.by_note:
        unnamed = [r["record"] for r in rows if not r["note"]]
        if unnamed:
            sys.exit(f"refusing: --by-note, but {len(unnamed)} run(s) have no note, first {unnamed[0]}")
        keys = [r["note"] for r in rows]
    else:
        keys = [(r["dataset"], r["split"], r["k"], r["rho"], r["arm"]) for r in rows]
    twice = sorted({k for k in keys if keys.count(k) > 1})
    if twice:
        sys.exit(f"refusing: {len(twice)} run(s) recorded twice by the campaign's code, first {twice[0]}")
    out = pathlib.Path(args.out) / "campaign-runs.csv"
    out.parent.mkdir(parents=True, exist_ok=True)
    rows.sort(key=lambda r: (r["dataset"], r["split"], int(r["k"]), int(r["rho"]), r["arm"]))
    with open(out, "w", newline="", encoding="utf-8") as f:
        writer = csv.DictWriter(f, fieldnames=COLUMNS + (["note"] if args.by_note else []), extrasaction="ignore",
                                lineterminator="\n")
        writer.writeheader()
        writer.writerows(rows)
    not_ok = [r for r in rows if r["status"] != "OK"]
    differing = [r for r in rows if r["rounds_differing"]]
    print(f"campaign code {pin[:7]}: {len(rows)} runs written to {out.name}; {len(not_ok)} did not finish; "
          f"{len(differing)} with a round that differs from mining from scratch; {sum(r['rounds_compared'] for r in rows)} "
          f"rounds compared")
    print(f"records of other code, not read: {len(other_code)}" + (f" ({', '.join(other_code)})" if other_code else ""))
    print(f"runs without a paired timing file: {len(unpaired)}" + (f" (first {unpaired[0]})" if unpaired else ""))
    return 1 if unpaired else 0


if __name__ == "__main__":
    sys.exit(main())

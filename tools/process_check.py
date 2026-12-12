#!/usr/bin/env python3
# SPDX-License-Identifier: MIT
"""Apply the registered decision rule to the process-check timing (tools/m28_timing.py).

Input: the by-note summary of the runs (campaign-runs.csv of tools/summarize_campaign.py --by-note). Per cell and
process the ratio is the gated memo's median update time over T3's, the two runs paired by process number. Rule, as
registered before the runs:
  cost      ratio > 1.03 in at least 4 of the processes and the median ratio > 1.03;
  process   the median ratio within [0.97, 1.03], or at least 2 processes on each side of 1;
  open      neither.
Writes process-check-cells.csv (one row per cell: the ratios, their median, smallest and largest, the counts above
1.03, above 1 and below 1, the verdict) under --out and prints it. Exits 1 when a cell lacks a run of either arm in
some process, a run did not finish, or a round differs from mining from scratch.

Usage: process_check.py --summary CSV [--out DIR]
"""

import argparse
import csv
import os
import pathlib
import re
import statistics
import sys

GATED, T3 = "T3-irregular-memo-gated", "T3"
BAND = (0.97, 1.03)
PROCESSES = 5


def verdict(ratios):
    median = statistics.median(ratios)
    above = sum(r > BAND[1] for r in ratios)
    if above >= 4 and median > BAND[1]:
        return "cost"
    if BAND[0] <= median <= BAND[1] or (sum(r > 1 for r in ratios) >= 2 and sum(r < 1 for r in ratios) >= 2):
        return "process"
    return "open"


def evaluate(rows):
    cells, problems = {}, []
    for r in rows:
        m = re.search(r"process=(\d+)", r["note"])
        if not m:
            problems.append(f"no process number in note: {r['note']}")
            continue
        cell = (r["dataset"], r["split"], r["k"], r["rho"])
        cells.setdefault(cell, {})[(r["arm"], int(m.group(1)))] = r
        if r["status"] != "OK":
            problems.append(f"{r['note']}: status {r['status']}")
        if int(r["rounds_differing"]) != 0:
            problems.append(f"{r['note']}: {r['rounds_differing']} round(s) differ from mining from scratch")
    out = []
    for cell in sorted(cells):
        runs = cells[cell]
        missing = [(a, p) for p in range(1, PROCESSES + 1) for a in (GATED, T3) if (a, p) not in runs]
        if missing:
            problems.append(f"{'/'.join(cell)}: missing {missing}")
            continue
        if any(runs[k]["status"] != "OK" for k in runs):
            continue
        ratios = [float(runs[(GATED, p)]["update_s_median"]) / float(runs[(T3, p)]["update_s_median"])
                  for p in range(1, PROCESSES + 1)]
        out.append({"dataset": cell[0], "split": cell[1], "k": cell[2], "rho": cell[3],
                    "ratios": " ".join(f"{r:.3f}" for r in ratios), "median": f"{statistics.median(ratios):.3f}",
                    "min": f"{min(ratios):.3f}", "max": f"{max(ratios):.3f}",
                    "above_1.03": sum(r > BAND[1] for r in ratios), "above_1": sum(r > 1 for r in ratios),
                    "below_1": sum(r < 1 for r in ratios), "verdict": verdict(ratios)})
    return out, problems


def main(argv=None):
    p = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    p.add_argument("--summary", required=True)
    p.add_argument("--out", default=os.environ.get("RUN_RECORD_DIR", "."))
    a = p.parse_args(argv)
    with open(a.summary, newline="") as f:
        rows, problems = evaluate(list(csv.DictReader(f)))
    if rows:
        with open(pathlib.Path(a.out) / "process-check-cells.csv", "w", newline="") as f:
            w = csv.DictWriter(f, fieldnames=list(rows[0]))
            w.writeheader()
            w.writerows(rows)
    for r in rows:
        print(f"{r['dataset']} {r['split']} k={r['k']} rho={r['rho']}: {r['ratios']} | median {r['median']} | "
              f">1.03: {r['above_1.03']}, >1: {r['above_1']}, <1: {r['below_1']} | {r['verdict']}")
    for x in problems:
        print("problem: " + x)
    return 1 if problems or not rows else 0


if __name__ == "__main__":
    sys.exit(main())

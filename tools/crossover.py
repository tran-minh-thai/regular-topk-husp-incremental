#!/usr/bin/env python3
# SPDX-License-Identifier: MIT
"""Where updating stops paying: the cost of the drop-aware update (arm T3) against mining from scratch (arm T1)
as a function of the fraction of sequences a batch touches.

For every cell (dataset, split, k, rho) holding both arms, and every round r >= 1 whose batch is not empty:
  f_r     = touched sequences / sequences after the batch   (columns batch_customers / sequences of round r)
  ratio_r = t_T1(r) / t_T3(r)                                (median over repetitions of each round's time)
A ratio above 1 means updating was faster.

The crossover rule, fixed before the campaign: rounds are grouped by f into the bins of BIN_EDGES; a bin
counts when it holds at least MIN_ROUNDS rounds; the crossover is the lower edge of the smallest counted
bin whose median ratio is below 1 and above which every counted bin's median ratio is below 1 as well.
When no counted bin qualifies the crossover is reported as 'none' (updating was faster up to the largest
fraction observed); when the smallest counted bin already qualifies it is reported with the qualifier
'at or below'. The tool does not choose a threshold for any method; it writes data for the figures.

Output (written to --out, default RUN_RECORD_DIR): crossover-rounds.csv (one row per cell and round) and
crossover-cells.csv (one row per cell: its bins and its crossover). Both hold times and belong in a
machine-dependent record.

Usage: crossover.py INVARIANT_TREE TIMING_TREE [--out DIR] [--dataset NAME] [--split NAME]
"""

import argparse
import csv
import os
import pathlib
import statistics
import sys

BIN_EDGES = [0.0, 0.005, 0.01, 0.02, 0.05, 0.1, 0.2, 0.5, 1.0]
MIN_ROUNDS = 3


def read_csv(path):
    with open(path, newline="", encoding="utf-8") as f:
        return list(csv.DictReader(f))


def median_times(timing_file):
    by_round = {}
    for r in read_csv(timing_file):
        if r["status"] == "OK":
            by_round.setdefault(int(r["round"]), []).append(float(r["round_ms"]))
    return {k: statistics.median(v) for k, v in by_round.items()}


def collect(invariant_tree, timing_tree, dataset=None, split=None):
    """{(dataset, split, k, rho): {arm: (invariant rows by round, median times by round)}} for arms T1 and T3."""
    cells = {}
    for record in sorted(p for p in pathlib.Path(invariant_tree).iterdir() if p.is_dir()):
        for f in sorted(record.glob("*.csv")):
            rows = read_csv(f)
            if not rows or "arm" not in rows[0] or rows[0]["arm"] not in ("T1", "T3"):
                continue
            r0 = rows[0]
            if (dataset and r0["dataset"] != dataset) or (split and r0["split"] != split):
                continue
            timing = pathlib.Path(timing_tree) / record.name / f.name
            if not timing.is_file():
                continue
            key = (r0["dataset"], r0["split"], int(r0["k"]), int(r0["rho"]))
            cells.setdefault(key, {})[r0["arm"]] = ({int(r["round"]): r for r in rows if r["status"] == "OK"},
                                                    median_times(timing))
    return {k: v for k, v in cells.items() if "T1" in v and "T3" in v}


def round_points(arms):
    """(round, f, t_T3 ms, t_T1 ms, ratio) for every round both arms finished, the batch not empty."""
    rows3, t3 = arms["T3"]
    _, t1 = arms["T1"]
    out = []
    for r in sorted(rows3):
        if r < 1 or r not in t3 or r not in t1:
            continue
        touched = int(rows3[r]["batch_customers"])
        sequences = int(rows3[r]["sequences"])
        if touched == 0 or t3[r] <= 0:
            continue
        f = touched / sequences
        out.append((r, f, t3[r], t1[r], t1[r] / t3[r]))
    return out


def bin_index(f):
    for i in range(len(BIN_EDGES) - 1):
        last = i == len(BIN_EDGES) - 2
        if BIN_EDGES[i] <= f < BIN_EDGES[i + 1] or (last and f == BIN_EDGES[-1]):
            return i
    raise ValueError(f"fraction {f} outside [0, 1]")


def crossover(points):
    """(bins, crossover edge or None, qualifier) by the rule in the module comment."""
    groups = {}
    for _, f, _, _, ratio in points:
        groups.setdefault(bin_index(f), []).append(ratio)
    counted = sorted(i for i, v in groups.items() if len(v) >= MIN_ROUNDS)
    medians = {i: statistics.median(groups[i]) for i in counted}
    found = None
    for pos, i in enumerate(counted):
        if all(medians[j] < 1 for j in counted[pos:]):
            found = i
            break
    bins = [(BIN_EDGES[i], BIN_EDGES[i + 1], len(groups[i]), medians.get(i)) for i in sorted(groups)]
    if found is None:
        return bins, None, "none"
    return bins, BIN_EDGES[found], ("at or below" if found == counted[0] else "from")


def main(argv):
    parser = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    parser.add_argument("invariant_tree")
    parser.add_argument("timing_tree")
    parser.add_argument("--out", default=os.environ.get("RUN_RECORD_DIR"))
    parser.add_argument("--dataset", default=None)
    parser.add_argument("--split", default=None)
    args = parser.parse_args(argv[1:])
    if not args.out:
        sys.exit("no --out and no RUN_RECORD_DIR: run through tools/run_and_record.py or give --out")
    cells = collect(args.invariant_tree, args.timing_tree, args.dataset, args.split)
    if not cells:
        sys.exit("refusing: no cell holds both arm T1 and arm T3 with timing records")
    out = pathlib.Path(args.out)
    out.mkdir(parents=True, exist_ok=True)
    with open(out / "crossover-rounds.csv", "w", newline="", encoding="utf-8") as f:
        w = csv.writer(f, lineterminator="\n")
        w.writerow(["dataset", "split", "k", "rho", "round", "touched_fraction", "t3_ms", "t1_ms", "t1_over_t3"])
        for key in sorted(cells):
            for r, frac, t3, t1, ratio in round_points(cells[key]):
                w.writerow(list(key) + [r, f"{frac:.6f}", f"{t3:.3f}", f"{t1:.3f}", f"{ratio:.4f}"])
    with open(out / "crossover-cells.csv", "w", newline="", encoding="utf-8") as f:
        w = csv.writer(f, lineterminator="\n")
        w.writerow(["dataset", "split", "k", "rho", "rounds", "bins", "crossover", "qualifier"])
        for key in sorted(cells):
            pts = round_points(cells[key])
            bins, edge, qualifier = crossover(pts)
            text = " ".join(f"[{lo},{hi}):{n}:{'-' if med is None else f'{med:.3f}'}" for lo, hi, n, med in bins)
            w.writerow(list(key) + [len(pts), text, "" if edge is None else edge, qualifier])
            print(f"{key[0]} {key[1]} k={key[2]} rho={key[3]}: rounds={len(pts)} crossover="
                  f"{'none' if edge is None else f'{qualifier} {edge}'}")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))

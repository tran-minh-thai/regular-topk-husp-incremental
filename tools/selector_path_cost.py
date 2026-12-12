#!/usr/bin/env python3
# SPDX-License-Identifier: MIT
"""Cost per read of each path of the cost selector, from the records of tools/selector_path_timing.py.

Every decision of the selector takes one path: re-expanding the parent (reexpand = true) or reading the candidates
one by one (false). Its row in selector-decisions.csv holds the wall time of the path taken (path_ns) and every
sequence read it made, at every depth, split into unchanged (path_unchanged_reads) and touched (path_touched_reads)
sequences. Per run and path:

  ns_per_read = sum(path_ns) / sum(path_unchanged_reads + path_touched_reads)     over the decisions of that path

and per cell the median over the runs of each path's ns_per_read and of their ratio, per-candidate over re-expansion.
A path no decision of a run took has no value in that run.

The time of a path holds work proportional to its reads and work done once per decision (building a projection,
looping over candidates). To tell them apart, each run also holds, per path, the least-squares line over its
decisions

  path_ns = fixed_ns + marginal_ns_per_read * reads

(empty with fewer than 3 decisions or constant reads), and per cell the median of each and of the ratio of the
marginal costs, per candidate over re-expansion. The two paths are taken by different decisions, chosen by
the selector itself, so the ratio compares the reads the selector actually sends down each path, not one decision
done both ways.

Only records made by one code are read: the code of the newest record, or --commit; others are counted and named.

Usage, from the repository root:
    python3 tools/selector_path_cost.py [--tree DIR] [--commit SHA] [--out DIR]
Output: selector-path-runs.csv and selector-path-cells.csv under --out (default RUN_RECORD_DIR). Both hold times.
"""

import argparse
import csv
import json
import os
import pathlib
import re
import statistics
import sys

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import campaign  # noqa: E402

TREE = "results/m18-selector-path-timing"
NOTE = re.compile(r"^selector path timing: (\S+) (\S+) k=(\d+) rho=(\d+) rep (\d+)$")
PATHS = (("reexpand", "true"), ("per_candidate", "false"))
RUN_COLUMNS = ["dataset", "split", "k", "rho", "rep", "record"] + [
    f"{name}_{field}" for name, _ in PATHS for field in ("decisions", "ns", "reads", "ns_per_read", "marginal_ns_per_read",
                                                          "fixed_ns_per_decision", "pearson_r")] + [
    "ratio_per_candidate_over_reexpand", "marginal_ratio_per_candidate_over_reexpand"]
CELL_COLUMNS = ["dataset", "split", "k", "rho", "runs", "reexpand_ns_per_read_median",
                "per_candidate_ns_per_read_median", "ratio_median", "ratio_min", "ratio_max",
                "reexpand_marginal_ns_per_read_median", "per_candidate_marginal_ns_per_read_median",
                "reexpand_fixed_ns_per_decision_median", "per_candidate_fixed_ns_per_decision_median",
                "marginal_ratio_median", "marginal_ratio_min", "marginal_ratio_max"]


def run_row(decisions):
    """Per path: decisions, summed time, summed reads, time per read; and the ratio of the two times per read."""
    row = {}
    for name, flag in PATHS:
        taken = [d for d in decisions if d["reexpand"] == flag]
        ns = sum(int(d["path_ns"]) for d in taken)
        reads = sum(int(d["path_unchanged_reads"]) + int(d["path_touched_reads"]) for d in taken)
        row[f"{name}_decisions"] = len(taken)
        row[f"{name}_ns"] = ns
        row[f"{name}_reads"] = reads
        row[f"{name}_ns_per_read"] = f"{ns / reads:.3f}" if reads else ""
        x = [int(d["path_unchanged_reads"]) + int(d["path_touched_reads"]) for d in taken]
        y = [int(d["path_ns"]) for d in taken]
        line = statistics.linear_regression(x, y) if len(x) >= 3 and len(set(x)) > 1 else None
        row[f"{name}_marginal_ns_per_read"] = f"{line.slope:.3f}" if line else ""
        row[f"{name}_fixed_ns_per_decision"] = f"{line.intercept:.1f}" if line else ""
        row[f"{name}_pearson_r"] = f"{statistics.correlation(x, y):.4f}" if line and len(set(y)) > 1 else ""
    a, b = row["reexpand_ns_per_read"], row["per_candidate_ns_per_read"]
    row["ratio_per_candidate_over_reexpand"] = f"{float(b) / float(a):.4f}" if a and b and float(a) > 0 else ""
    ma, mb = row["reexpand_marginal_ns_per_read"], row["per_candidate_marginal_ns_per_read"]
    row["marginal_ratio_per_candidate_over_reexpand"] = (f"{float(mb) / float(ma):.4f}"
                                                         if ma and mb and float(ma) > 0 else "")
    return row


def cell_row(cell, rows):
    def values(key):
        return [float(r[key]) for r in rows if r[key] != ""]
    ratio = values("ratio_per_candidate_over_reexpand")
    out = dict(zip(["dataset", "split", "k", "rho"], cell), runs=len(rows))
    for key, col in (("reexpand_ns_per_read", "reexpand_ns_per_read_median"),
                     ("per_candidate_ns_per_read", "per_candidate_ns_per_read_median")):
        v = values(key)
        out[col] = f"{statistics.median(v):.3f}" if v else ""
    out["ratio_median"] = f"{statistics.median(ratio):.4f}" if ratio else ""
    out["ratio_min"] = f"{min(ratio):.4f}" if ratio else ""
    out["ratio_max"] = f"{max(ratio):.4f}" if ratio else ""
    for key in ("reexpand_marginal_ns_per_read", "per_candidate_marginal_ns_per_read", "reexpand_fixed_ns_per_decision",
                "per_candidate_fixed_ns_per_decision"):
        v = values(key)
        out[f"{key}_median"] = f"{statistics.median(v):.3f}" if v else ""
    marginal = values("marginal_ratio_per_candidate_over_reexpand")
    out["marginal_ratio_median"] = f"{statistics.median(marginal):.4f}" if marginal else ""
    out["marginal_ratio_min"] = f"{min(marginal):.4f}" if marginal else ""
    out["marginal_ratio_max"] = f"{max(marginal):.4f}" if marginal else ""
    return out


def collect(tree, commit=None):
    """(rows, commit used, records of other code). The newest record (by name) picks the code when none is given."""
    records = []
    for d in sorted(p for p in pathlib.Path(tree).iterdir() if p.is_dir()):
        meta, decisions = d / "run_meta.json", d / "selector-decisions.csv"
        if meta.is_file() and decisions.is_file():
            m = json.loads(meta.read_text(encoding="utf-8"))
            if m.get("exit_code") in (0, 3) and NOTE.match(m.get("note", "")):
                records.append((d, m))
    if not records:
        return [], commit, []
    commit = commit or records[-1][1]["git_commit"]
    rows, other = [], []
    for d, m in records:
        if not campaign.same_code(m["git_commit"], commit):
            other.append(d.name)
            continue
        dataset, split, k, rho, rep = NOTE.match(m["note"]).groups()
        row = {"dataset": dataset, "split": split, "k": k, "rho": rho, "rep": rep, "record": d.name}
        row.update(run_row(campaign.read_csv(d / "selector-decisions.csv")))
        rows.append(row)
    return rows, commit, other


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    parser.add_argument("--tree", default=TREE)
    parser.add_argument("--commit")
    parser.add_argument("--out", default=os.environ.get("RUN_RECORD_DIR"))
    args = parser.parse_args(argv)
    if not args.out:
        sys.exit("refusing: no --out and no RUN_RECORD_DIR; run it through tools/run_and_record.py or pass --out")
    tree = campaign.ROOT / args.tree
    if not tree.is_dir():
        sys.exit(f"refusing: {args.tree} does not exist; the timing has not been run or pulled")
    rows, commit, other = collect(tree, args.commit)
    if not rows:
        sys.exit(f"refusing: {args.tree} holds no complete timing record")
    keys = [(r["dataset"], r["split"], r["k"], r["rho"], r["rep"]) for r in rows]
    twice = sorted({k for k in keys if keys.count(k) > 1})
    if twice:
        sys.exit(f"refusing: {len(twice)} run(s) recorded twice by one code, first {twice[0]}")
    cells = sorted({k[:4] for k in keys}, key=lambda c: (c[0], c[1], int(c[2]), int(c[3])))
    cell_rows = [cell_row(c, [r for r in rows if (r["dataset"], r["split"], r["k"], r["rho"]) == c]) for c in cells]
    out = pathlib.Path(args.out)
    out.mkdir(parents=True, exist_ok=True)
    for name, columns, data in (("selector-path-runs.csv", RUN_COLUMNS, rows),
                                ("selector-path-cells.csv", CELL_COLUMNS, cell_rows)):
        with open(out / name, "w", newline="", encoding="utf-8") as f:
            writer = csv.DictWriter(f, fieldnames=columns, lineterminator="\n")
            writer.writeheader()
            writer.writerows(data)
    print(f"code {commit[:7]}: {len(rows)} runs over {len(cells)} cells; records of other code, not read: {len(other)}")
    return 0


if __name__ == "__main__":
    sys.exit(main())

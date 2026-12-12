#!/usr/bin/env python3
# SPDX-License-Identifier: MIT
"""Where the time of a re-expansion goes, from the records of tools/m19_timing.py (experiment phases).

Every re-expansion the cost selector took has, in selector-decisions.csv, its wall time (path_ns) and the time of its
phases at the parent's own level: building the parent's full projection, the bound pass, collecting the candidates,
projecting the candidates (their acceptance included), and expanding the subtrees of the children kept; with the
candidates it collected and the nodes it created. Per run: the re-expansions taken, the share of each phase in their
summed time, the share left outside the phases, the candidates and the nodes created. Per cell: the median of each
share over the runs.

Usage, from the repository root:
    python3 tools/reexpansion_phases.py [--tree DIR] [--commit SHA] [--out DIR]
Output: reexpansion-phases-runs.csv and reexpansion-phases-cells.csv under --out (default RUN_RECORD_DIR).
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

TREE = "results/m19-reexpansion-phases"
NOTE = re.compile(r"^re-expansion phases: (\S+) (\S+) k=(\d+) rho=(\d+) rep (\d+)$")
PHASES = ["projection", "bounds", "collect", "candidates", "subtrees"]
RUN_COLUMNS = (["dataset", "split", "k", "rho", "rep", "record", "reexpansions", "path_ns"]
               + [f"{p}_share" for p in PHASES] + ["outside_phases_share", "candidates_collected", "nodes_created"])
CELL_COLUMNS = (["dataset", "split", "k", "rho", "runs", "reexpansions"] + [f"{p}_share_median" for p in PHASES]
                + ["outside_phases_share_median", "nodes_created_max"])


def run_row(decisions):
    taken = [d for d in decisions if d["reexpand"] == "true" and int(d["path_ns"]) >= 0]
    total = sum(int(d["path_ns"]) for d in taken)
    row = {"reexpansions": len(taken), "path_ns": total}
    inside = 0
    for p in PHASES:
        ns = sum(int(d[f"phase_{p}_ns"]) for d in taken)
        inside += ns
        row[f"{p}_share"] = f"{ns / total:.4f}" if total else ""
    row["outside_phases_share"] = f"{(total - inside) / total:.4f}" if total else ""
    row["candidates_collected"] = sum(int(d["candidates_collected"]) for d in taken)
    row["nodes_created"] = sum(int(d["nodes_created"]) for d in taken)
    return row


def cell_row(cell, rows):
    out = dict(zip(["dataset", "split", "k", "rho"], cell), runs=len(rows),
               reexpansions=statistics.median(r["reexpansions"] for r in rows))
    for key in [f"{p}_share" for p in PHASES] + ["outside_phases_share"]:
        v = [float(r[key]) for r in rows if r[key] != ""]
        out[f"{key}_median"] = f"{statistics.median(v):.4f}" if v else ""
    out["nodes_created_max"] = max(r["nodes_created"] for r in rows)
    return out


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    parser.add_argument("--tree", default=TREE)
    parser.add_argument("--commit")
    parser.add_argument("--out", default=os.environ.get("RUN_RECORD_DIR"))
    args = parser.parse_args(argv)
    if not args.out:
        sys.exit("refusing: no --out and no RUN_RECORD_DIR; run it through tools/run_and_record.py or pass --out")
    records = []
    for d in sorted(p for p in (campaign.ROOT / args.tree).iterdir() if p.is_dir()):
        meta, decisions = d / "run_meta.json", d / "selector-decisions.csv"
        if meta.is_file() and decisions.is_file():
            m = json.loads(meta.read_text(encoding="utf-8"))
            if m.get("exit_code") in (0, 3) and NOTE.match(m.get("note", "")):
                records.append((d, m))
    if not records:
        sys.exit(f"refusing: {args.tree} holds no complete record")
    commit = args.commit or records[-1][1]["git_commit"]
    rows, other = [], 0
    for d, m in records:
        if not campaign.same_code(m["git_commit"], commit):
            other += 1
            continue
        dataset, split, k, rho, rep = NOTE.match(m["note"]).groups()
        row = {"dataset": dataset, "split": split, "k": k, "rho": rho, "rep": rep, "record": d.name}
        row.update(run_row(campaign.read_csv(d / "selector-decisions.csv")))
        rows.append(row)
    cells = sorted({(r["dataset"], r["split"], r["k"], r["rho"]) for r in rows}, key=lambda c: (c[0], c[1], int(c[2]), int(c[3])))
    cell_rows = [cell_row(c, [r for r in rows if (r["dataset"], r["split"], r["k"], r["rho"]) == c]) for c in cells]
    out = pathlib.Path(args.out)
    out.mkdir(parents=True, exist_ok=True)
    for name, columns, data in (("reexpansion-phases-runs.csv", RUN_COLUMNS, rows),
                                ("reexpansion-phases-cells.csv", CELL_COLUMNS, cell_rows)):
        with open(out / name, "w", newline="", encoding="utf-8") as f:
            writer = csv.DictWriter(f, fieldnames=columns, lineterminator="\n")
            writer.writeheader()
            writer.writerows(data)
    print(f"code {commit[:7]}: {len(rows)} runs over {len(cells)} cells; records of other code, not read: {other}")
    return 0


if __name__ == "__main__":
    sys.exit(main())

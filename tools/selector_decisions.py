#!/usr/bin/env python3
# SPDX-License-Identifier: MIT
"""Per-decision report of the cost selector, from the selector-decisions.csv files the differential tool writes under
the two-path measurement.

For every decision the two paths are compared with what is known when the choice is made:

* re-expanding the parent reads its known part, a for the root and 2a otherwise (building the projection, then the
  bound pass), plus the projection of every candidate that passes its bound, up to the first gap above maxReg. The
  error of the known part is the counted reads minus that part; it must be 0 when no candidate is projected, and at
  most (projected candidates) x a otherwise;
* reading the candidates reads b; when it is the path taken, the reads made are at most b (a candidate can be cut on
  its bound before it is read once the cut has risen);
* when re-expanding is the path taken, the reads it made equal the count made right before it.

A violation of any of these exits 1. Also printed: how often each path was cheaper by the counted reads, and the reads
of the path chosen against the cheaper one.

Usage: selector_decisions.py TREE [TREE ...]
"""

import csv
import json
import pathlib
import sys


def runs(trees):
    for tree in trees:
        for d in sorted(p for p in pathlib.Path(tree).iterdir() if p.is_dir()):
            f = d / "selector-decisions.csv"
            if f.is_file():
                command = json.loads((d / "run_meta.json").read_text())["command"]
                args = command[command.index("checks.IncrementalAgainstScratch") + 1:]
                yield d.name, pathlib.PurePosixPath(args[0]).parent.name, args[6] if len(args) > 6 else "?", f


def report(rows):
    """Counts and violations for one run's decisions."""
    out = {"decisions": 0, "fixed_exact": 0, "with_children": 0, "children_bound_ok": 0, "violations": [],
           "taken_reexpand": 0, "taken_read": 0, "read_equal_b": 0, "cheaper_reexpand": 0, "chosen_reads": 0,
           "best_reads": 0}
    for r in rows:
        a, b = int(r["a"]), int(r["b"])
        root = r["root"] == "true"
        fixed = a if root else 2 * a
        counted = int(r["reexpand_reads_counted"])
        children = int(r["reexpand_projected_children"])
        taken = int(r["reads_taken"])
        out["decisions"] += 1
        error = counted - fixed
        if error < 0:
            out["violations"].append(f"round {r['round']}: counted {counted} below the known part {fixed}")
        if children == 0:
            if error != 0:
                out["violations"].append(f"round {r['round']}: no candidate projected but error {error}")
            out["fixed_exact"] += 1
        else:
            out["with_children"] += 1
            if error <= children * a:
                out["children_bound_ok"] += 1
            else:
                out["violations"].append(f"round {r['round']}: error {error} above {children} x {a}")
        if int(r["read_candidates_counted"]) != b:
            out["violations"].append(f"round {r['round']}: reading counted {r['read_candidates_counted']}, b {b}")
        if r["reexpand"] == "true":
            out["taken_reexpand"] += 1
            if taken >= 0 and taken != int(r["reexpand_reads_counted_before_taken"]):
                out["violations"].append(f"round {r['round']}: re-expansion read {taken}, counted "
                                         f"{r['reexpand_reads_counted_before_taken']}")
            out["chosen_reads"] += counted
        else:
            out["taken_read"] += 1
            if taken > b:
                out["violations"].append(f"round {r['round']}: reading read {taken} > b {b}")
            out["read_equal_b"] += taken == b
            out["chosen_reads"] += b
        out["cheaper_reexpand"] += counted < b
        out["best_reads"] += min(counted, b)
    return out


def main(argv):
    if len(argv) < 2:
        sys.exit(__doc__)
    failures = 0
    print("run | dataset | rule | decisions | known part exact (no candidate projected) | within candidates x a | "
          "re-expand taken | read taken (= b) | re-expanding cheaper by count | reads chosen | reads of the cheaper path")
    for run_id, dataset, rule, f in runs(argv[1:]):
        with open(f, newline="", encoding="utf-8") as fh:
            o = report(list(csv.DictReader(fh)))
        print(f"{run_id} | {dataset} | {rule} | {o['decisions']} | {o['fixed_exact']} | {o['children_bound_ok']} of "
              f"{o['with_children']} | {o['taken_reexpand']} | {o['taken_read']} ({o['read_equal_b']}) | "
              f"{o['cheaper_reexpand']} | {o['chosen_reads']} | {o['best_reads']}")
        for v in o["violations"][:5]:
            print("  VIOLATION " + v)
        failures += len(o["violations"])
    print(f"violations: {failures}")
    return 1 if failures else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))

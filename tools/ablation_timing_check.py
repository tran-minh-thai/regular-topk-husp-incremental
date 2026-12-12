#!/usr/bin/env python3
# SPDX-License-Identifier: MIT
"""Apply the registered predictions H29-H35 to the ablation timing (tools/m29_timing.py).

Input: the summary of the runs (campaign-runs.csv of tools/summarize_campaign.py). Per cell and arm the ratio is the
arm's median update time over the method's (T3-irregular-memo-gated) in the same cell. A ratio inside the band
[0.923, 1.076] is "not distinguishable": the same code run in two JVM processes differs by that much (m28, 15 ratios).
Above the band the arm is slower, below it faster. The predictions below were registered in the internal write-up on
2026-11-10, before any ablation run on the measurement machine; each names the
cells it predicts and the outcome ("slower", "faster", "same"); cells it does not name are not judged by it.

Writes ablation-timing-cells.csv (one row per cell and arm: the ratio, the method's spread over repetitions, the
outcome) and ablation-timing-hypotheses.csv (one row per hypothesis: the cells predicted, those that came out as
predicted, the verdict). Exits 1 when a cell lacks a run of an arm, a run did not finish, or a round differs from
mining from scratch; a false hypothesis is a result, not a failure.

Usage: ablation_timing_check.py --summary CSV [--out DIR]
"""

import argparse
import csv
import os
import pathlib
import sys

METHOD = "T3-irregular-memo-gated"
BAND = (0.923, 1.076)
ARMS = {s: f"{METHOD}-{s}" for s in ["full-reexpansion", "no-ldb-ndb", "no-strategy-2", "always-reexpand", "no-reset",
                                     "no-pair-filter", "no-parent-filter"]}
DENSE = ["SIGN", "LEVIATHAN", "FIFA", "ONLINE_RETAIL_II_ALL", "TAFENG"]
ALL = ["SIGN", "LEVIATHAN", "FIFA", "BIBLE", "BMS1", "KOSARAK10K", "C8T1S5I8N5K", "ONLINE_RETAIL_II_ALL", "TAFENG"]
# hypothesis -> (arm suffix, {outcome: cells}); the text is the registration of 2026-11-10 in the internal write-up.
HYPOTHESES = {
    "H29": ("full-reexpansion", {"slower": ALL}),
    "H30": ("no-ldb-ndb", {"slower": ALL}),
    "H31": ("no-strategy-2", {"same": ["SIGN", "LEVIATHAN", "BIBLE", "BMS1", "C8T1S5I8N5K"],
                              "slower": ["ONLINE_RETAIL_II_ALL"]}),
    "H32": ("always-reexpand", {"faster": DENSE, "slower": ["BMS1", "KOSARAK10K", "C8T1S5I8N5K", "BIBLE"]}),
    "H33": ("no-reset", {"slower": DENSE, "same": ["BMS1", "KOSARAK10K", "C8T1S5I8N5K", "BIBLE"]}),
    "H34": ("no-pair-filter", {"slower": ["KOSARAK10K", "ONLINE_RETAIL_II_ALL", "TAFENG"]}),
    "H35": ("no-parent-filter", {"same": [c for c in ALL if c != "TAFENG"]}),
}


def outcome(ratio):
    return "slower" if ratio > BAND[1] else "faster" if ratio < BAND[0] else "same"


def evaluate(rows):
    """(cell rows, hypothesis rows, problems)."""
    problems, runs = [], {}
    for r in rows:
        runs[(r["dataset"], r["arm"])] = r
        if r["status"] != "OK":
            problems.append(f"{r['dataset']} {r['arm']}: status {r['status']}")
        if int(r["rounds_differing"]) != 0:
            problems.append(f"{r['dataset']} {r['arm']}: {r['rounds_differing']} round(s) differ from mining from scratch")
    cells, ratio = [], {}
    for d in ALL:
        if (d, METHOD) not in runs:
            problems.append(f"{d}: no run of the method")
            continue
        base = runs[d, METHOD]
        spread = float(base["update_s_max"]) / float(base["update_s_min"]) if base["update_s_min"] else None
        for suffix, arm in ARMS.items():
            if (d, arm) not in runs or not runs[d, arm]["update_s_median"] or not base["update_s_median"]:
                problems.append(f"{d}: no finished run of {arm}")
                continue
            x = float(runs[d, arm]["update_s_median"]) / float(base["update_s_median"])
            ratio[d, suffix] = x
            cells.append({"dataset": d, "arm": suffix, "ratio": f"{x:.3f}", "outcome": outcome(x),
                          "method_update_s": base["update_s_median"], "method_spread": f"{spread:.3f}" if spread else ""})
    hyps = []
    for h, (suffix, predicted) in HYPOTHESES.items():
        asked = [(c, o) for o, cs in predicted.items() for c in cs]
        held = [(c, o) for c, o in asked if (c, suffix) in ratio and outcome(ratio[c, suffix]) == o]
        wrong = [f"{c} ({ratio[c, suffix]:.3f}, predicted {o})" for c, o in asked if (c, o) not in held and (c, suffix) in ratio]
        hyps.append({"hypothesis": h, "arm": suffix, "predicted_cells": len(asked), "held": len(held),
                     "verdict": "true" if len(held) == len(asked) and asked else "false", "wrong": "; ".join(wrong)})
    return cells, hyps, problems


def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    ap.add_argument("--summary", required=True)
    ap.add_argument("--out", default=os.environ.get("RUN_RECORD_DIR"))
    a = ap.parse_args(argv)
    with open(a.summary, newline="") as f:
        rows = list(csv.DictReader(f))
    cells, hyps, problems = evaluate(rows)
    for h in hyps:
        print(f"{h['hypothesis']} {h['arm']:18s} {h['held']}/{h['predicted_cells']} cells as predicted: {h['verdict']}"
              + (f"  wrong: {h['wrong']}" if h["wrong"] else ""))
    print(f"cells {len(cells) // len(ARMS)} of {len(ALL)}; arms {len(ARMS)}; problems {len(problems)}")
    for p in problems:
        print("  " + p)
    if a.out and cells:
        for name, data in (("ablation-timing-cells.csv", cells), ("ablation-timing-hypotheses.csv", hyps)):
            with open(pathlib.Path(a.out) / name, "w", newline="") as f:
                w = csv.DictWriter(f, fieldnames=list(data[0]))
                w.writeheader()
                w.writerows(data)
    return 1 if problems or not cells else 0


if __name__ == "__main__":
    sys.exit(main())

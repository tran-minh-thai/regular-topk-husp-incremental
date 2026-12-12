#!/usr/bin/env python3
# SPDX-License-Identifier: MIT
"""Evaluate the hypotheses registered before the final campaign (tools/m26_timing.py) on its records.

Arms per cell: G = T3-irregular-memo-gated (the method), T3 (incremental update), R = remine (mining from scratch).
Inputs: the summary of the campaign (campaign-runs.csv written by tools/summarize_campaign.py), the per-round invariant
files of the campaign (results-invariant/m26-final-campaign/<record>/<cell file>) and, for the prediction of where the
gate stays closed, the summary and invariant files of the main campaign.

Per cell it writes one row of final-campaign-cells.csv:
  gate_closed       T3 re-expanded no parent in any update round (round >= 1) of this campaign, so G's gate never
                    opens;
  gate_predicted    the same test on T3's rounds in the main campaign;
  counters_equal    G and T3 agree on every per-round column but the arm's label, in every round both have (computed
                    for every cell, required only where the gate is closed);
  g_over_t3_update  G / T3, median update-round time (rounds >= 1); empty if either did not finish;
  r_over_g_total    R / G, median total chain time; empty if either did not finish;
  r_dnf_g_ok        R did not finish while G did (G faster, ratio only bounded below).
Hypotheses (as registered):
  H22  0 rounds differing from mining from scratch, over every finished round of every run;
  H23  where the gate is closed: counters_equal, and G/T3 within [0.97, 1.03];
  H24  G/T3 <= 1.03 in every cell; <= 0.50 in the four FIFA cells;
  H25  G faster than R in 116/118 cells, the two others Sign k=10 (G slower) and Sign k=20 (within +-3%);
       median R/G over total chain time within [8, 12].
For each hypothesis the verdict lists the cells it was tested on and the cells that break it; cells where it cannot be
tested (an arm did not finish) are listed apart, never counted as passing. final-campaign-verdicts.json holds it all.
Exits 1 when the inputs are incomplete (a cell without its three arms, a missing per-round file); a broken hypothesis
is a result and is reported, not an error.

Usage: final_campaign_check.py --summary CSV [--main-summary CSV] [--out DIR]
"""

import argparse
import csv
import json
import os
import pathlib
import statistics
import sys

ROOT = pathlib.Path(__file__).resolve().parent.parent
sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import campaign  # noqa: E402

GATED, T3, REMINE = "T3-irregular-memo-gated", "T3", "remine"
ARMS = (GATED, T3, REMINE)
FINAL_INVARIANT = ROOT / "results-invariant/m26-final-campaign"
MAIN_INVARIANT = ROOT / "results-invariant/m05-campaign"
MAIN_SUMMARY = ROOT / "results/m05-summary/20261029T184028/campaign-runs.csv"
IGNORED = {"arm"}
EQUAL_BAND = (0.97, 1.03)
CAP = 1.03
FIFA_CAP = 0.50
TIE = 0.03
MEDIAN_BAND = (8.0, 12.0)
# The two cells named in the registration ("Sign K = 10, 20": K is the number of increments, the split).
EXPECTED_EXCEPTIONS = {("SIGN", "new-K10", "10", "20"): "slower", ("SIGN", "new-K20", "10", "20"): "tie"}


def read_csv(path):
    with open(path, newline="") as f:
        return list(csv.DictReader(f))


def key_of(row):
    return (row["dataset"], row["split"], row["k"], row["rho"])


def by_cell(rows):
    cells = {}
    for r in rows:
        cells.setdefault(key_of(r), {})[r["arm"]] = r
    return cells


def rounds_file(tree, row):
    split = pathlib.PurePosixPath(row["split"]).name
    return pathlib.Path(tree) / row["record"] / campaign.cell_file(row["dataset"], split, row["k"], row["rho"], row["arm"])


def gate_closed(t3_rounds):
    """True when no update round re-expanded a parent; None when the run has no update round to judge."""
    update = [r for r in t3_rounds if int(r["round"]) >= 1 and r["status"] == "OK"]
    if not update:
        return None
    return all(int(r["reexpanded_parents"]) == 0 for r in update)


def counters_equal(a_rounds, b_rounds):
    """Number of rounds compared and the first round where a column other than the arm differs (None if none)."""
    n = min(len(a_rounds), len(b_rounds))
    for i in range(n):
        a, b = a_rounds[i], b_rounds[i]
        cols = (set(a) | set(b)) - IGNORED
        if any(a.get(c) != b.get(c) for c in cols):
            return n, a_rounds[i]["round"]
    return n, None


def number(x):
    return float(x) if x not in ("", None) else None


def ratio(num, den):
    return num / den if num is not None and den else None


def evaluate(cells, rounds_of, predicted_closed):
    """Per-cell rows and verdicts. rounds_of(row) returns the per-round rows of a run; predicted_closed maps a cell to
    the main campaign's gate test (or is missing for the cell)."""
    problems = []
    rows = []
    for cell in sorted(cells):
        arms = cells[cell]
        missing = [a for a in ARMS if a not in arms]
        if missing:
            problems.append(f"{'/'.join(cell)}: missing arm(s) {missing}")
            continue
        g, t, r = arms[GATED], arms[T3], arms[REMINE]
        g_rounds, t_rounds = rounds_of(g), rounds_of(t)
        compared, first_diff = counters_equal(g_rounds, t_rounds)
        g_ok, t_ok, r_ok = (x["status"] == "OK" for x in (g, t, r))
        rows.append({
            "dataset": cell[0], "split": cell[1], "k": cell[2], "rho": cell[3],
            "status_gated": g["status"], "status_t3": t["status"], "status_remine": r["status"],
            "gate_closed": gate_closed(t_rounds),
            "gate_predicted": predicted_closed.get(cell),
            "counter_rounds_compared": compared,
            "counters_equal": first_diff is None and compared > 0,
            "first_differing_round": first_diff if first_diff is not None else "",
            "g_over_t3_update": ratio(number(g["update_s_median"]), number(t["update_s_median"])) if g_ok and t_ok else None,
            "r_over_g_total": ratio(number(r["total_s_median"]), number(g["total_s_median"])) if g_ok and r_ok else None,
            "r_dnf_g_ok": g_ok and not r_ok,
            "rounds_differing": sum(int(x["rounds_differing"]) for x in (g, t, r)),
            "rounds_compared": sum(int(x["rounds_compared"]) for x in (g, t, r)),
        })
    return rows, verdicts(rows), problems


def cell_of(row):
    return (row["dataset"], row["split"], row["k"], row["rho"])


def name(row):
    return f"{row['dataset']} {row['split']} k={row['k']} rho={row['rho']}"


def verdicts(rows):
    out = {}
    compared = sum(r["rounds_compared"] for r in rows)
    differing = sum(r["rounds_differing"] for r in rows)
    out["H22"] = {"rounds_compared": compared, "rounds_differing": differing,
                  "holds": compared > 0 and differing == 0}

    closed = [r for r in rows if r["gate_closed"]]
    pred = [r for r in rows if r["gate_predicted"] is not None and r["gate_closed"] is not None]
    disagree = [name(r) for r in pred if r["gate_predicted"] != r["gate_closed"]]
    h23_breaks, h23_untested = [], []
    for r in closed:
        if not r["counters_equal"]:
            h23_breaks.append(f"{name(r)}: counters differ at round {r['first_differing_round']}")
        x = r["g_over_t3_update"]
        if x is None:
            h23_untested.append(name(r))
        elif not EQUAL_BAND[0] <= x <= EQUAL_BAND[1]:
            h23_breaks.append(f"{name(r)}: G/T3 = {x:.3f}")
    tested = [x for x in (r["g_over_t3_update"] for r in closed) if x is not None]
    out["H23"] = {"cells_gate_closed": len(closed), "cells_timed": len(tested),
                  "prediction_cells": len(pred), "prediction_disagreements": disagree,
                  "g_over_t3_min": min(tested) if tested else None, "g_over_t3_max": max(tested) if tested else None,
                  "untested": h23_untested, "breaks": h23_breaks, "holds": bool(tested) and not h23_breaks}

    timed = [r for r in rows if r["g_over_t3_update"] is not None]
    h24_breaks = [f"{name(r)}: G/T3 = {r['g_over_t3_update']:.3f}" for r in timed if r["g_over_t3_update"] > CAP]
    fifa = [r for r in timed if r["dataset"] == "FIFA"]
    h24_breaks += [f"{name(r)}: G/T3 = {r['g_over_t3_update']:.3f} (FIFA cap)" for r in fifa
                   if r["g_over_t3_update"] > FIFA_CAP]
    worst = max(timed, key=lambda r: r["g_over_t3_update"]) if timed else None
    out["H24"] = {"cells_timed": len(timed), "fifa_cells_timed": len(fifa),
                  "g_over_t3_max": worst["g_over_t3_update"] if worst else None,
                  "g_over_t3_max_cell": name(worst) if worst else None,
                  "fifa_g_over_t3": {name(r): round(r["g_over_t3_update"], 3) for r in fifa},
                  "untested": [name(r) for r in rows if r["g_over_t3_update"] is None],
                  "breaks": h24_breaks, "holds": len(timed) > 0 and not h24_breaks}

    both = [r for r in rows if r["r_over_g_total"] is not None]
    faster, slower, ties = [], [], []
    for r in both:
        x = r["r_over_g_total"]
        (ties if abs(x - 1) <= TIE else faster if x > 1 else slower).append(r)
    dnf_wins = [r for r in rows if r["r_dnf_g_ok"]]
    untested = [name(r) for r in rows if r["r_over_g_total"] is None and not r["r_dnf_g_ok"]]
    h25_breaks = []
    for r in slower + ties:
        expected = EXPECTED_EXCEPTIONS.get(cell_of(r))
        kind = "slower" if r in slower else "tie"
        if expected != kind:
            h25_breaks.append(f"{name(r)}: R/G = {r['r_over_g_total']:.3f} ({kind}, expected {expected or 'faster'})")
    for cell, kind in EXPECTED_EXCEPTIONS.items():
        for r in [r for r in both if cell_of(r) == cell]:
            if r in faster:
                h25_breaks.append(f"{name(r)}: R/G = {r['r_over_g_total']:.3f} (faster, expected {kind})")
    values = sorted(r["r_over_g_total"] for r in both)
    med_finished = statistics.median(values) if values else None
    # Cells where R did not finish are G wins with an unbounded ratio: ranked above every finished one.
    med_all = statistics.median(values + [float("inf")] * len(dnf_wins)) if values or dnf_wins else None
    med_ok = med_finished is not None and MEDIAN_BAND[0] <= med_finished <= MEDIAN_BAND[1]
    if med_finished is not None and not med_ok:
        h25_breaks.append(f"median R/G over finished cells = {med_finished:.2f}, outside {MEDIAN_BAND}")
    out["H25"] = {"cells_both_finished": len(both), "g_faster": len(faster) + len(dnf_wins),
                  "g_faster_remine_dnf": len(dnf_wins), "g_slower": [name(r) for r in slower],
                  "ties": [name(r) for r in ties], "untested": untested,
                  "median_r_over_g_finished": med_finished, "median_r_over_g_with_dnf": med_all,
                  "r_over_g_min": values[0] if values else None, "r_over_g_max": values[-1] if values else None,
                  "breaks": h25_breaks, "holds": bool(both) and not h25_breaks}
    return out


def predicted_from_main(main_summary):
    out = {}
    for row in read_csv(main_summary):
        if row["arm"] != T3:
            continue
        path = rounds_file(MAIN_INVARIANT, row)
        if path.exists():
            out[key_of(row)] = gate_closed(read_csv(path))
    return out


def main(argv=None):
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("--summary", required=True)
    p.add_argument("--main-summary", default=str(MAIN_SUMMARY))
    p.add_argument("--out", default=os.environ.get("RUN_RECORD_DIR", "."))
    a = p.parse_args(argv)

    missing_files = []

    def rounds_of(row):
        path = rounds_file(FINAL_INVARIANT, row)
        if not path.exists():
            missing_files.append(path.relative_to(ROOT).as_posix())
            return []
        return read_csv(path)

    rows, verdict, problems = evaluate(by_cell(read_csv(a.summary)), rounds_of, predicted_from_main(a.main_summary))
    problems += [f"missing per-round file {f}" for f in missing_files]
    out = pathlib.Path(a.out)
    with open(out / "final-campaign-cells.csv", "w", newline="") as f:
        w = csv.DictWriter(f, fieldnames=list(rows[0]) if rows else ["dataset"])
        w.writeheader()
        for r in rows:
            w.writerow({k: (f"{v:.4f}" if isinstance(v, float) else v) for k, v in r.items()})
    verdict["cells"] = len(rows)
    verdict["problems"] = problems
    (out / "final-campaign-verdicts.json").write_text(json.dumps(verdict, indent=2, default=str) + "\n")
    print(json.dumps(verdict, indent=2, default=str))
    return 1 if problems or not rows else 0


if __name__ == "__main__":
    sys.exit(main())

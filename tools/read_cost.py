#!/usr/bin/env python3
# SPDX-License-Identifier: MIT
"""What one sequence read costs on the drop-aware update (arm T3) and on mining from scratch (arm remine).

Why: on some cells T3 reads fewer sequences than remine and is still slower. The time of a round can come
from the reads or from work done once per round (tree upkeep, records, the queue). This tool separates the
two by a straight-line fit over the update rounds of one run:

  t_r = intercept + slope * v_r     (least squares over the rounds r >= 1 that finished)

where t_r is the median over repetitions of round r's time (results/...) and v_r the column sequence_visits
of round r (results-invariant/...). The slope is the time per million reads; the intercept the time a round
spends whatever it reads. Rounds are paired with their repetitions by round number; a round that did not
finish in the invariant file, or in no repetition, is left out of the fit.

Only records made by the campaign's code are read (results-invariant/m05-campaign/CAMPAIGN_CODE.txt, same
code as tools/campaign.py compares it); other records are counted and named.

Output (written to --out, default RUN_RECORD_DIR):
  read-cost-runs.csv  one row per cell and arm: rounds fitted, slope (ms per million reads), intercept (ms),
                      Pearson r, mean reads and mean time per round;
  read-cost-cells.csv one row per cell holding both arms: slope ratio T3/remine, reads ratio T3/remine
                      (summed over the fitted rounds), time ratio remine/T3 (summed over the same rounds),
                      and the share of T3's time the intercept accounts for.
Both hold times and belong in a machine-dependent record.

The reads are of two kinds: of the sequences the batch touched (column ldb_visits) and of the unchanged ones
(ndb_visits). read-cost-runs.csv also holds a fit on both kinds at once,

  t_r = c0 + c_touched * ldb_r + c_unchanged * ndb_r     (least squares, same rounds)

so a difference in cost per read between the arms can be placed on one kind. The two-kind fit is left empty
when the rounds cannot tell the kinds apart (fewer than 4 rounds, or the two columns proportional over them).

Usage, from the repository root:
    python3 tools/read_cost.py [--invariant-tree DIR] [--timing-tree DIR] [--out DIR]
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

ARMS = ("T3", "remine")
RUN_COLUMNS = ["dataset", "split", "k", "rho", "arm", "rounds_fitted", "slope_ms_per_million_reads", "intercept_ms",
               "pearson_r", "mean_reads_million", "mean_round_ms", "touched_ms_per_million", "unchanged_ms_per_million",
               "two_kind_intercept_ms", "touched_reads_share", "record"]
CELL_COLUMNS = ["dataset", "split", "k", "rho", "rounds_fitted", "slope_ratio_t3_remine", "reads_ratio_t3_remine",
                "time_ratio_remine_t3", "t3_intercept_share"]


def fitted_rounds(invariant_rows, timing_rows):
    """[(round, reads, median ms, touched reads, unchanged reads)] over the update rounds finished in the invariant
    file and in a repetition."""
    times = {}
    for r in timing_rows:
        if r["status"] == "OK":
            times.setdefault(int(r["round"]), []).append(float(r["round_ms"]))
    out = []
    for r in invariant_rows:
        rnd = int(r["round"])
        if rnd >= 1 and r["status"] == "OK" and rnd in times:
            out.append((rnd, int(r["sequence_visits"]), statistics.median(times[rnd]), int(r["ldb_visits"]),
                        int(r["ndb_visits"])))
    return out


def fit(points):
    """(slope in ms per million reads, intercept in ms, Pearson r) of the rounds; None when fewer than 3 rounds or
    the reads do not vary, so a line cannot be told from a point."""
    if len(points) < 3:
        return None
    x = [p[1] / 1e6 for p in points]
    y = [p[2] for p in points]
    if len(set(x)) < 2:
        return None
    line = statistics.linear_regression(x, y)
    r = statistics.correlation(x, y) if len(set(y)) > 1 else float("nan")
    return line.slope, line.intercept, r


def solve3(a, b):
    """The solution of the 3 x 3 system a x = b by Gaussian elimination with partial pivoting; None if singular."""
    m = [row[:] + [v] for row, v in zip(a, b)]
    for c in range(3):
        p = max(range(c, 3), key=lambda r: abs(m[r][c]))
        if abs(m[p][c]) < 1e-12 * max(1.0, max(abs(x) for row in a for x in row)):
            return None
        m[c], m[p] = m[p], m[c]
        for r in range(3):
            if r != c:
                f = m[r][c] / m[c][c]
                m[r] = [x - f * y for x, y in zip(m[r], m[c])]
    return [m[i][3] / m[i][i] for i in range(3)]


def fit_two_kinds(points):
    """(intercept ms, ms per million touched reads, ms per million unchanged reads); None when fewer than 4 rounds or
    the two kinds of reads cannot be told apart over them."""
    if len(points) < 4:
        return None
    xs = [(1.0, p[3] / 1e6, p[4] / 1e6) for p in points]
    ys = [p[2] for p in points]
    a = [[sum(x[i] * x[j] for x in xs) for j in range(3)] for i in range(3)]
    b = [sum(x[i] * y for x, y in zip(xs, ys)) for i in range(3)]
    # Centred columns proportional (or one constant) means the kinds cannot be told apart.
    t_mean, u_mean = statistics.mean(x[1] for x in xs), statistics.mean(x[2] for x in xs)
    tt = sum((x[1] - t_mean) ** 2 for x in xs)
    uu = sum((x[2] - u_mean) ** 2 for x in xs)
    tu = sum((x[1] - t_mean) * (x[2] - u_mean) for x in xs)
    if tt == 0 or uu == 0 or 1 - tu * tu / (tt * uu) < 1e-9:
        return None
    return solve3(a, b)


def collect(invariant_tree, timing_tree, pin):
    runs, other_code = {}, []
    for record in sorted(p for p in pathlib.Path(invariant_tree).iterdir() if p.is_dir()):
        meta = record / "run_meta.json"
        if not meta.is_file():
            continue
        if not campaign.same_code(json.loads(meta.read_text(encoding="utf-8")).get("git_commit"), pin):
            other_code.append(record.name)
            continue
        for f in sorted(record.glob("*.csv")):
            rows = campaign.read_csv(f)
            if not rows or "sequence_visits" not in rows[0] or rows[0]["arm"] not in ARMS:
                continue
            timing = pathlib.Path(timing_tree) / record.name / f.name
            if not timing.is_file():
                continue
            r0 = rows[0]
            key = (r0["dataset"], r0["split"], r0["k"], r0["rho"], r0["arm"])
            if key in runs:
                raise SystemExit(f"refusing: run {key} recorded twice by the campaign's code")
            runs[key] = (record.name, fitted_rounds(rows, campaign.read_csv(timing)))
    return runs, other_code


def run_row(key, record, points):
    row = dict(zip(["dataset", "split", "k", "rho", "arm"], key), record=record, rounds_fitted=len(points))
    line = fit(points)
    row["slope_ms_per_million_reads"] = f"{line[0]:.2f}" if line else ""
    row["intercept_ms"] = f"{line[1]:.2f}" if line else ""
    row["pearson_r"] = f"{line[2]:.4f}" if line else ""
    row["mean_reads_million"] = f"{statistics.mean(p[1] for p in points) / 1e6:.4f}" if points else ""
    row["mean_round_ms"] = f"{statistics.mean(p[2] for p in points):.2f}" if points else ""
    two = fit_two_kinds(points)
    row["two_kind_intercept_ms"] = f"{two[0]:.2f}" if two else ""
    row["touched_ms_per_million"] = f"{two[1]:.2f}" if two else ""
    row["unchanged_ms_per_million"] = f"{two[2]:.2f}" if two else ""
    reads = sum(p[1] for p in points)
    row["touched_reads_share"] = f"{sum(p[3] for p in points) / reads:.4f}" if reads else ""
    return row, line


def cell_row(cell, t3_points, remine_points, t3_line, remine_line):
    """Ratios over the rounds both arms finished, so the sums cover the same batches."""
    common = sorted({p[0] for p in t3_points} & {p[0] for p in remine_points})
    t3 = {p[0]: p for p in t3_points}
    rm = {p[0]: p for p in remine_points}
    row = dict(zip(["dataset", "split", "k", "rho"], cell), rounds_fitted=len(common))
    reads_t3, reads_rm = sum(t3[r][1] for r in common), sum(rm[r][1] for r in common)
    ms_t3, ms_rm = sum(t3[r][2] for r in common), sum(rm[r][2] for r in common)
    row["slope_ratio_t3_remine"] = (f"{t3_line[0] / remine_line[0]:.3f}"
                                    if t3_line and remine_line and remine_line[0] > 0 else "")
    row["reads_ratio_t3_remine"] = f"{reads_t3 / reads_rm:.4f}" if reads_rm else ""
    row["time_ratio_remine_t3"] = f"{ms_rm / ms_t3:.3f}" if ms_t3 else ""
    row["t3_intercept_share"] = (f"{t3_line[1] / statistics.mean(p[2] for p in t3_points):.3f}"
                                 if t3_line and t3_points else "")
    return row


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    parser.add_argument("--invariant-tree", default=campaign.BATCH_INVARIANT)
    parser.add_argument("--timing-tree", default=campaign.BATCH_TIMING)
    parser.add_argument("--out", default=os.environ.get("RUN_RECORD_DIR"))
    args = parser.parse_args(argv)
    if not args.out:
        sys.exit("refusing: no --out and no RUN_RECORD_DIR; run it through tools/run_and_record.py or pass --out")
    root = campaign.ROOT
    pin_file = root / campaign.BATCH_INVARIANT / campaign.CAMPAIGN_CODE
    if not pin_file.is_file():
        sys.exit(f"refusing: {pin_file.relative_to(root).as_posix()} does not exist, so the campaign's code is unknown")
    pin = pin_file.read_text(encoding="utf-8").split()[0]
    runs, other_code = collect(root / args.invariant_tree, root / args.timing_tree, pin)
    out = pathlib.Path(args.out)
    out.mkdir(parents=True, exist_ok=True)
    run_rows, lines = [], {}
    for key in sorted(runs, key=lambda k: (k[0], k[1], int(k[2]), int(k[3]), k[4])):
        row, line = run_row(key, *runs[key])
        run_rows.append(row)
        lines[key] = line
    cells = sorted({k[:4] for k in runs if all(k[:4] + (a,) in runs for a in ARMS)},
                   key=lambda c: (c[0], c[1], int(c[2]), int(c[3])))
    cell_rows = [cell_row(c, runs[c + ("T3",)][1], runs[c + ("remine",)][1], lines[c + ("T3",)],
                          lines[c + ("remine",)]) for c in cells]
    for name, columns, rows in (("read-cost-runs.csv", RUN_COLUMNS, run_rows),
                                ("read-cost-cells.csv", CELL_COLUMNS, cell_rows)):
        with open(out / name, "w", newline="", encoding="utf-8") as f:
            writer = csv.DictWriter(f, fieldnames=columns, lineterminator="\n")
            writer.writeheader()
            writer.writerows(rows)
    unfitted = [r for r in run_rows if not r["slope_ms_per_million_reads"]]
    print(f"campaign code {pin[:7]}: {len(run_rows)} runs of arms {', '.join(ARMS)}, {len(unfitted)} without a fit "
          f"(fewer than 3 rounds or constant reads); {len(cell_rows)} cells holding both arms")
    print(f"records of other code, not read: {len(other_code)}")
    return 0


if __name__ == "__main__":
    sys.exit(main())

#!/usr/bin/env python3
# SPDX-License-Identifier: MIT
"""Export the numbers of the component study (ablation and memory) as language-neutral JSON for the paper.

The paper must not carry numbers typed by hand. This tool reads, for nine cells (K=100, k=10, the middle threshold of
each data set) and the method with exactly one component switched off,
  * the counters of every arm (results-invariant/m29-ablation-check: reads of unchanged sequences, projections,
    expanded nodes, re-expanded parents, each over the method's; machine independent),
  * the update times (results/m29-ablation-summary: one run per cell and arm; results/m29-ablation-check: the ratio to
    the method, the outcome against the band (taken from experiments/results-numbers.json) and the verdict of each registered prediction H29-H35),
  * the memory kept between rounds (results/m30-retained-memory-summary: fifteen cells, mining from scratch, T3 and the
    method; the state is the difference to mining from scratch at the same round),
  * the declaration of the measurement machine and the run_meta.json of every timing and memory run,
and writes experiments/ablation-numbers.json. Every value is the string its record holds (the paper chooses how many
digits to print); counts are computed here from those strings.

The tool refuses (exit 1, nothing written) when a timing or memory run is not from the declared machine and Java
runtime with a clean tree, when a run did not finish, when a round differs from mining from scratch, when a cell lacks
an arm, or when an outcome in the check file disagrees with its ratio and the band.

    python3 tools/export_ablation_numbers.py            write experiments/ablation-numbers.json
    python3 tools/export_ablation_numbers.py --check    exit non-zero if that file is stale
"""

import argparse
import csv
import decimal
import io
import json
import pathlib
import sys

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import campaign  # noqa: E402
import export_results_numbers as base  # noqa: E402

ROOT = campaign.ROOT
OUTPUT = ROOT / "experiments" / "ablation-numbers.json"
COUNTS = "results-invariant/m29-ablation-check/20261110T135813/ablation-cells.csv"
TIMING_SUMMARY = "results/m29-ablation-summary/20261112T115615/campaign-runs.csv"
TIMING_CELLS = "results/m29-ablation-check/20261112T115728/ablation-timing-cells.csv"
HYPOTHESES = "results/m29-ablation-check/20261112T115728/ablation-timing-hypotheses.csv"
MEMORY = "results/m30-retained-memory-summary/20261111T121502/retained-memory-cells.csv"
RUN_TREES = ("results/m29-ablation", "results/m30-retained-memory")
METHOD = "T3-irregular-memo-gated"
SUFFIXES = ["full-reexpansion", "no-ldb-ndb", "no-strategy-2", "always-reexpand", "no-reset", "no-pair-filter",
            "no-parent-filter"]
RESULTS_NUMBERS = "experiments/results-numbers.json"
CAMPAIGN = "experiments/campaign.json"
D = decimal.Decimal


def band_of(results_numbers):
    """The band within which a time ratio does not distinguish two arms: the range of the ratios between two processes
    running the same code (process check), as exported in results-numbers.json, rounded outward to three decimals."""
    b = results_numbers["numbers"]["process_check"]["same_code_band"]
    return (D(b["min"]).quantize(D("0.001"), rounding=decimal.ROUND_FLOOR),
            D(b["max"]).quantize(D("0.001"), rounding=decimal.ROUND_CEILING))


def outcome(ratio, band):
    return "slower" if ratio > band[1] else "faster" if ratio < band[0] else "same"


def build(counts, tcells, hyps, tsummary, memory, band):
    """(numbers, problems) from the rows of the five record files."""
    problems = []
    for r in tsummary:
        if r["status"] != "OK":
            problems.append(f"{r['dataset']} {r['arm']}: status {r['status']}")
        if int(r["rounds_differing"]) != 0:
            problems.append(f"{r['dataset']} {r['arm']}: {r['rounds_differing']} round(s) differ from mining from scratch")
    for r in counts:
        if r["status"] != "OK":
            problems.append(f"counters {r['dataset']} {r['arm']}: status {r['status']}")
    datasets = list(dict.fromkeys(r["dataset"] for r in tsummary))
    count = {(r["dataset"], r["arm"]): r for r in counts}
    cell = {(r["dataset"], r["arm"]): r for r in tcells}
    run = {(r["dataset"], r["arm"]): r for r in tsummary}
    cells = {}
    for d in datasets:
        if (d, METHOD) not in run:
            problems.append(f"{d}: no timing run of the method")
            continue
        m = run[d, METHOD]
        arms = {}
        for s in SUFFIXES:
            arm = f"{METHOD}-{s}"
            if (d, s) not in cell or (d, arm) not in count:
                problems.append(f"{d}: no timing ratio or counters for {s}")
                continue
            t, c = cell[d, s], count[d, arm]
            if outcome(D(t["ratio"]), band) != t["outcome"]:
                problems.append(f"{d} {s}: outcome {t['outcome']} disagrees with ratio {t['ratio']} and the band")
            arms[s] = {"time_ratio": t["ratio"], "outcome": t["outcome"], "reads_ratio": c["ndb_visits_over_method"],
                       "all_reads_ratio": c["sequence_visits_over_method"],
                       "projections_ratio": c["projected_nodes_over_method"],
                       "expanded_ratio": c["expanded_nodes_over_method"],
                       "reexpanded_parents": c["reexpanded_parents"]}
        cells[d] = {"split": m["split"], "k": m["k"], "rho": m["rho"], "method_update_seconds": m["update_s_median"],
                    "method_update_spread": cell.get((d, SUFFIXES[0]), {}).get("method_spread", ""),
                    "method_reexpanded_parents": count[d, METHOD]["reexpanded_parents"] if (d, METHOD) in count else "",
                    "arms": arms}
    summary = {}
    for s in SUFFIXES:
        rs = [D(cells[d]["arms"][s]["time_ratio"]) for d in cells if s in cells[d]["arms"]]
        rd = [D(cells[d]["arms"][s]["reads_ratio"]) for d in cells if s in cells[d]["arms"] and
              cells[d]["arms"][s]["reads_ratio"]]
        summary[s] = {"cells": len(rs), **{o: sum(outcome(x, band) == o for x in rs) for o in ("slower", "same", "faster")},
                      "time_ratio_min": str(min(rs)) if rs else None, "time_ratio_max": str(max(rs)) if rs else None,
                      "reads_ratio_min": str(min(rd)) if rd else None, "reads_ratio_max": str(max(rd)) if rd else None}
    by_mem = {(r["dataset"], r["k"], r["arm"]): r for r in memory}
    mem_cells = []
    for d, k in dict.fromkeys((r["dataset"], r["k"]) for r in memory):
        try:
            sc, t3, me = by_mem[d, k, "remine"], by_mem[d, k, "T3"], by_mem[d, k, METHOD]
        except KeyError:
            problems.append(f"memory {d} k={k}: a run of an arm is missing")
            continue
        extra = D(me["last_round_mb"]) - D(t3["last_round_mb"])
        if len({(r["split"], r["rho"]) for r in (sc, t3, me)}) != 1:
            problems.append(f"memory {d} k={k}: the arms ran on different splits or maxReg")
        mem_cells.append({"dataset": d, "split": me["split"], "k": k, "rho": me["rho"], "scratch_last_mb": sc["last_round_mb"], "no_memo_last_mb": t3["last_round_mb"],
                          "method_last_mb": me["last_round_mb"], "state_last_mb": me["state_last_mb"],
                          "state_max_mb": me["state_max_mb"], "state_share_of_scratch": me["state_last_over_scratch"],
                          "memo_extra_mb": f"{extra:.3f}"})
    shares = [D(c["state_share_of_scratch"]) for c in mem_cells]
    extras = [D(c["memo_extra_mb"]) for c in mem_cells]
    states = [D(c["state_last_mb"]) for c in mem_cells]
    memory_summary = {"cells": len(mem_cells), "state_share_max": str(max(shares)) if shares else None,
                      "state_last_mb_max": str(max(states)) if states else None,
                      "cells_share_below_5_percent": sum(x < D("0.05") for x in shares),
                      "cells_state_negative": sum(x < 0 for x in states),
                      "memo_extra_mb_min": str(min(extras)) if extras else None,
                      "memo_extra_mb_max": str(max(extras)) if extras else None}
    numbers = {"band": {"low": str(band[0]), "high": str(band[1])}, "arms": SUFFIXES, "datasets": datasets,
               "cells": cells, "arm_summary": summary, "hypotheses": hyps,
               "memory": {"cells": mem_cells, "summary": memory_summary}}
    return numbers, problems


def read_rows(root, rel, used):
    data = (root / rel).read_bytes()
    used[rel] = base.sha256(data)
    return list(csv.DictReader(io.StringIO(data.decode("utf-8"))))


def export(root):
    used = {}
    rows = [read_rows(root, rel, used) for rel in (COUNTS, TIMING_CELLS, HYPOTHESES, TIMING_SUMMARY, MEMORY)]
    counts, tcells, hyps, tsummary, memory = rows
    raw = (root / RESULTS_NUMBERS).read_bytes()
    used[RESULTS_NUMBERS] = base.sha256(raw)
    numbers, problems = build(counts, tcells, hyps, tsummary, memory, band_of(json.loads(raw)))
    text = (root / base.MACHINE).read_bytes()
    used[base.MACHINE] = base.sha256(text)
    declared = base.machine(text.decode("utf-8"))
    trees, digest, p = base.run_environment(root, declared, RUN_TREES)
    problems += p
    used.update(digest)
    if problems:
        for x in problems[:40]:
            print("problem: " + x)
        raise SystemExit(f"refusing: {len(problems)} problem(s) in the records")
    raw = (root / CAMPAIGN).read_bytes()
    used[CAMPAIGN] = base.sha256(raw)
    levels = json.loads(raw)["rho_levels"]
    for c in numbers["memory"]["cells"]:
        lv = levels.get(c["dataset"], {}).get("levels", [])
        c["rho_level"] = lv.index(int(c["rho"])) + 1 if int(c["rho"]) in lv else None
        c["rho_levels"] = len(lv)
    numbers["environment"] = dict(declared, run_trees=trees)
    return {"generated_by": "tools/export_ablation_numbers.py", "inputs": dict(sorted(used.items())), "numbers": numbers}


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    parser.add_argument("--out", default=str(OUTPUT))
    parser.add_argument("--check", action="store_true", help="compare with --out instead of writing it")
    a = parser.parse_args(argv)
    data = base.render(export(ROOT))
    out = pathlib.Path(a.out)
    doc = json.loads(data)
    print(f"inputs read: {len(doc['inputs'])}; datasets {len(doc['numbers']['datasets'])}; "
          f"memory cells {doc['numbers']['memory']['summary']['cells']}")
    if a.check:
        if not out.exists():
            print(f"{out.name} does not exist")
            return 1
        if out.read_bytes() != data:
            print(f"{out.name} is stale or edited by hand")
            return 1
        print(f"{out.name} is up to date")
        return 0
    out.write_bytes(data)
    print(f"wrote {out.name}: {len(data)} bytes")
    return 0


if __name__ == "__main__":
    sys.exit(main())

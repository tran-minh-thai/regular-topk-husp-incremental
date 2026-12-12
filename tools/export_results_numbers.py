#!/usr/bin/env python3
# SPDX-License-Identifier: MIT
"""Export the result numbers a paper quotes, read from the records of the final campaign, as language-neutral JSON.

The paper must not carry numbers typed by hand. This tool reads
  * the summary of the final campaign (results/m26-final-campaign-summary: one row per run of the three arms
    T3-irregular-memo-gated = the method, T3 = the method without the irregularity memo, remine = mining from
    scratch after every increment),
  * its per-cell check (results/m26-final-campaign-check: where the gate of the memo stayed closed),
  * the by-note summary of the process check (results/m28-process-check-summary: method and T3 in five JVM
    processes on five cells),
  * the declaration of the measurement machine, the campaign settings, and the run_meta.json of every run,
and writes every number the result section needs into experiments/results-numbers.json. A time is written as the
string the record holds (seconds, three decimals). A ratio of two times is computed once, here, from those strings
with exact decimal arithmetic and written with six decimals; how many to print is the paper's choice. A median over
an even count is the mean of the two middle values.

Derived quantities, all over the median repetition of each run:
  remine_over_method        total chain time of remine over that of the method (cells where both finished);
  remine_over_no_memo       the same over T3;
  method_over_no_memo       update-round time (rounds >= 1) of the method over that of T3.
A cell counts as a tie between remine and the method when remine_over_method is within 1 +- 0.03, the band
registered before the campaign. A cell where remine did not finish and the method did is a win of the method without
a ratio. A cell where neither finished is listed as untested and enters no count.
The same band sorts T3 against remine (no_memo_faster_than_remine, no_memo_tie_with_remine,
no_memo_slower_than_remine).

The process check gives the band of a single-process comparison of the method with T3: on the cells where the gate
stays closed the two arms run the same code with the same counters, so the smallest and largest ratio over those
processes is the spread between processes alone. The campaign's cells are counted below, within and above it, for
method_over_no_memo and for remine_over_method. open_gate_median_max is the largest median ratio, over the five
processes, among the process-check cells where the gate opened.

The tool refuses (exit 1, nothing written) when the runs do not all come from the declared machine and Java runtime
with a clean tree, when a round differs from mining from scratch, or when a cell lacks one of its three runs.

    python3 tools/export_results_numbers.py            write experiments/results-numbers.json
    python3 tools/export_results_numbers.py --check    exit non-zero if that file is stale
"""

import argparse
import csv
import decimal
import hashlib
import io
import json
import pathlib
import re
import sys

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import campaign  # noqa: E402

ROOT = campaign.ROOT
OUTPUT = ROOT / "experiments" / "results-numbers.json"
SUMMARY = "results/m26-final-campaign-summary/20261109T173646/campaign-runs.csv"
INVARIANT_TREE = "results-invariant/m26-final-campaign"
CELLS = "results/m26-final-campaign-check/20261109T174030/final-campaign-cells.csv"
PROCESS_SUMMARY = "results/m28-process-check-summary/20261110T095027/campaign-runs.csv"
MACHINE = "results/MEASUREMENT_MACHINE.txt"
CAMPAIGN = "experiments/campaign.json"
RUN_TREES = ("results/m26-final-campaign", "results/m28-process-check")
METHOD, NO_MEMO, REMINE = "T3-irregular-memo-gated", "T3", "remine"
ARMS = (METHOD, NO_MEMO, REMINE)
TIE = decimal.Decimal("0.03")
SIX = decimal.Decimal("0.000001")
PROCESSES = 5
D = decimal.Decimal


def sha256(data):
    return hashlib.sha256(data).hexdigest()


def q(x):
    return None if x is None else str(x.quantize(SIX, rounding=decimal.ROUND_HALF_UP))


def median(values):
    s = sorted(values)
    n = len(s)
    if n == 0:
        return None
    return s[n // 2] if n % 2 else (s[n // 2 - 1] + s[n // 2]) / 2


def key_of(row):
    return (row["dataset"], row["split"], row["k"], row["rho"])


def ratio(num, den):
    """Exact ratio of two recorded times; None when either is missing."""
    if not num or not den:
        return None
    return D(num) / D(den)


def cell_rows(summary_rows, check_rows):
    """One dict per cell of the campaign, in the order dataset, split, k, rho; and the problems found."""
    by = {}
    for r in summary_rows:
        by.setdefault(key_of(r), {})[r["arm"]] = r
    closed = {key_of(r): r["gate_closed"] for r in check_rows}
    out, problems = [], []
    for cell in sorted(by, key=lambda c: (c[0], int(c[1].rsplit("K", 1)[1]), int(c[2]), int(c[3]))):
        arms = by[cell]
        missing = [a for a in ARMS if a not in arms]
        if missing:
            problems.append(f"{'/'.join(cell)}: no run of {missing}")
            continue
        if cell not in closed:
            problems.append(f"{'/'.join(cell)}: not in the per-cell check")
            continue
        for a in ARMS:
            if int(arms[a]["rounds_differing"]) != 0:
                problems.append(f"{'/'.join(cell)} {a}: {arms[a]['rounds_differing']} round(s) differ from mining "
                                "from scratch")
        m, t, r = arms[METHOD], arms[NO_MEMO], arms[REMINE]
        ok = {a: arms[a]["status"] == "OK" for a in ARMS}
        rm = ratio(r["total_s_median"], m["total_s_median"]) if ok[REMINE] and ok[METHOD] else None
        if rm is not None:
            outcome = "tie" if abs(rm - 1) <= TIE else "method_faster" if rm > 1 else "method_slower"
        elif ok[METHOD] and not ok[REMINE]:
            outcome = "method_faster_remine_unfinished"
        else:
            outcome = "untested"
        out.append({
            "dataset": cell[0], "split": cell[1], "increments": int(m["increments"]), "k": int(cell[2]),
            "rho": int(cell[3]),
            "status": {a: arms[a]["status"] for a in ARMS},
            "repetitions": {a: int(arms[a]["reps"]) for a in ARMS},
            "rounds_finished": {a: int(arms[a]["rounds_finished"]) for a in ARMS},
            "total_seconds": {a: arms[a]["total_s_median"] or None for a in ARMS},
            "update_seconds": {a: arms[a]["update_s_median"] or None for a in ARMS},
            "peak_heap_mb": {a: arms[a].get("peak_heap_mb_max") or None for a in ARMS},
            "rounds_compared": sum(int(arms[a]["rounds_compared"]) for a in ARMS),
            "true_drop_rounds": int(m["true_drop_rounds"]),
            "gate_closed": {"True": True, "False": False}.get(closed[cell]),
            "remine_over_method": q(rm),
            "remine_over_no_memo": q(ratio(r["total_s_median"], t["total_s_median"])
                                     if ok[REMINE] and ok[NO_MEMO] else None),
            "method_over_no_memo": q(ratio(m["update_s_median"], t["update_s_median"])
                                     if ok[METHOD] and ok[NO_MEMO] else None),
            "outcome": outcome,
        })
    return out, problems


def aggregate(cells):
    """The counts and medians of a list of cells."""
    def values(name):
        return [D(c[name]) for c in cells if c[name] is not None]
    rm = values("remine_over_method")
    count = lambda o: sum(c["outcome"] == o for c in cells)  # noqa: E731
    mn = values("method_over_no_memo")
    rn = values("remine_over_no_memo")
    return {
        "cells": len(cells), "cells_remine_and_method_finished": len(rm),
        "remine_over_method_median": q(median(rm)), "remine_over_method_min": q(min(rm)) if rm else None,
        "remine_over_method_max": q(max(rm)) if rm else None,
        "remine_over_no_memo_median": q(median(values("remine_over_no_memo"))),
        "method_over_no_memo_median": q(median(mn)), "method_over_no_memo_min": q(min(mn)) if mn else None,
        "method_over_no_memo_max": q(max(mn)) if mn else None,
        "method_faster": count("method_faster"), "method_faster_remine_unfinished":
            count("method_faster_remine_unfinished"), "tie": count("tie"), "method_slower": count("method_slower"),
        "untested": count("untested"),
        "method_faster_than_no_memo": sum(x < 1 for x in mn), "method_and_no_memo_finished": len(mn),
        "remine_and_no_memo_finished": len(rn), "no_memo_faster_than_remine": sum(x > 1 + TIE for x in rn),
        "no_memo_tie_with_remine": sum(abs(x - 1) <= TIE for x in rn),
        "no_memo_slower_than_remine": sum(x < 1 - TIE for x in rn),
        "gate_closed_cells": sum(c["gate_closed"] is True for c in cells),
        "rounds_compared": sum(c["rounds_compared"] for c in cells),
        "true_drop_rounds": sum(c["true_drop_rounds"] for c in cells),
    }


def process_check(rows, cells):
    """Per cell of the process check: the five ratios method/T3 on update time, paired by process."""
    by, problems = {}, []
    for r in rows:
        m = re.search(r"process=(\d+)", r["note"])
        if not m:
            problems.append(f"no process number in note: {r['note']}")
            continue
        by.setdefault(key_of(r), {})[(r["arm"], int(m.group(1)))] = r
        if r["status"] != "OK" or int(r["rounds_differing"]) != 0:
            problems.append(f"{r['note']}: status {r['status']}, rounds differing {r['rounds_differing']}")
    closed = {(c["dataset"], c["split"], str(c["k"]), str(c["rho"])): c["gate_closed"] for c in cells}
    out, same_code = [], []
    for cell in sorted(by, key=lambda c: (c[0], c[1], int(c[2]), int(c[3]))):
        runs = by[cell]
        if any((a, p) not in runs for a in (METHOD, NO_MEMO) for p in range(1, PROCESSES + 1)):
            problems.append(f"{'/'.join(cell)}: a process lacks a run")
            continue
        ratios = [D(runs[(METHOD, p)]["update_s_median"]) / D(runs[(NO_MEMO, p)]["update_s_median"])
                  for p in range(1, PROCESSES + 1)]
        if closed.get(cell) is True:
            same_code += ratios
        out.append({"dataset": cell[0], "split": cell[1], "k": int(cell[2]), "rho": int(cell[3]),
                    "gate_closed": closed.get(cell), "ratios": [q(x) for x in ratios], "median": q(median(ratios)),
                    "min": q(min(ratios)), "max": q(max(ratios)),
                    "processes_method_slower": sum(x > 1 for x in ratios)})
    if not same_code:
        problems.append("no process-check cell with a closed gate: the band between processes cannot be measured")
        return {"cells": out}, problems
    lo, hi = min(same_code), max(same_code)
    mn = [D(c["method_over_no_memo"]) for c in cells if c["method_over_no_memo"] is not None]
    rm = [D(c["remine_over_method"]) for c in cells if c["remine_over_method"] is not None]
    open_gate = [D(c["median"]) for c in out if c["gate_closed"] is False]
    return {"processes": PROCESSES, "cells": out,
            "open_gate_cells": len(open_gate), "open_gate_median_max": q(max(open_gate)) if open_gate else None,
            "remine_over_method_against_band": {"below": sum(x < lo for x in rm), "within": sum(lo <= x <= hi for x in rm),
                                                "above": sum(x > hi for x in rm), "cells": len(rm)},
            "same_code_band": {"ratios": len(same_code), "min": q(lo), "max": q(hi)},
            "campaign_cells_against_band": {"below": sum(x < lo for x in mn), "within": sum(lo <= x <= hi for x in mn),
                                            "above": sum(x > hi for x in mn), "cells": len(mn)}}, problems


def machine(text):
    """The current declaration: the lines before the first replaced declaration."""
    head = text.split("# replaced declaration")[0]
    def find(pattern):
        m = re.search(pattern, head)
        if not m:
            raise SystemExit(f"refusing: {MACHINE} has no line matching {pattern}")
        return m.group(1).strip()
    return {"host_id": find(r"host_id: (\S+)"), "java_runtime_version": find(r"java\.runtime\.version: (\S+)"),
            "java_vendor": find(r"java\.vendor: (.+)"), "cpu": find(r"# cpu: ([^|]+)"),
            "physical_cores": int(find(r"physical cores: (\d+)")), "memory_bytes": int(find(r"\((\d+) bytes\)")),
            "os": find(r"# os: ([^|]+)")}


def run_environment(root, declared, run_trees=RUN_TREES):
    """Counts of runs per tree and their compiled-code digests; problems when a run is off the declared environment."""
    trees, problems, digest = {}, [], {}
    for tree in run_trees:
        metas = sorted((root / tree).glob("*/run_meta.json"))
        h = hashlib.sha256()
        classes = set()
        for meta in metas:
            data = meta.read_bytes()
            h.update(meta.parent.name.encode() + b"\0" + sha256(data).encode() + b"\n")
            m = json.loads(data)
            classes.add(m.get("compiled_classes_sha256"))
            where = f"{tree}/{meta.parent.name}"
            if m.get("host_id") != declared["host_id"]:
                problems.append(f"{where}: host {m.get('host_id')}")
            if m.get("java_runtime_version") != declared["java_runtime_version"] or \
                    m.get("java_vendor") != declared["java_vendor"]:
                problems.append(f"{where}: Java {m.get('java_runtime_version')} {m.get('java_vendor')}")
            if m.get("git_tree") != "clean" or not str(m.get("git_tree_after_run", "")).startswith("clean"):
                problems.append(f"{where}: tree {m.get('git_tree')} / {m.get('git_tree_after_run')}")
            if m.get("exit_code") not in (0, 3):
                problems.append(f"{where}: exit code {m.get('exit_code')}")
        if len(classes) != 1:
            problems.append(f"{tree}: {len(classes)} compiled-code digests")
        trees[tree] = {"runs": len(metas), "compiled_classes_sha256": sorted(c for c in classes if c)}
        digest[f"{tree}/*/run_meta.json"] = h.hexdigest()
    return trees, digest, problems


def wilcoxon_signed_rank(ratios, alternative):
    """Exact Wilcoxon signed-rank test on the logarithms of the ratios (H0: median log ratio 0).

    Ratios equal to 1 are dropped; tied absolute values get average ranks. The null distribution of W+ is obtained by
    enumerating every assignment of signs to the ranks, so the p-value is exact for any n up to about 20.
    alternative: "greater" (ratios above 1) or "two-sided". Returns n, W+ and p."""
    import itertools
    import math
    d = [math.log(float(r)) for r in ratios if float(r) != 1.0]
    n = len(d)
    if n == 0:
        return {"n": 0, "w_plus": None, "p": None}
    order = sorted(range(n), key=lambda i: abs(d[i]))
    rank2 = [0] * n  # twice the rank, so averages stay integers
    i = 0
    while i < n:
        j = i
        while j + 1 < n and abs(d[order[j + 1]]) == abs(d[order[i]]):
            j += 1
        for t in range(i, j + 1):
            rank2[order[t]] = (i + 1) + (j + 1)
        i = j + 1
    observed = sum(r for r, x in zip(rank2, d) if x > 0)
    ge = le = 0
    for signs in itertools.product((0, 1), repeat=n):
        w = sum(r for r, sg in zip(rank2, signs) if sg)
        ge += w >= observed
        le += w <= observed
    total = 2 ** n
    p = ge / total if alternative == "greater" else min(1.0, 2 * min(ge, le) / total)
    return {"n": n, "w_plus": observed / 2, "p": f"{p:.6f}"}


def dataset_tests(cells):
    """One median ratio per dataset (the Ta-Feng subsets, which hold part of Ta-Feng, are left out), and the exact
    Wilcoxon test over those medians: re-mining over the method (one-sided, the method faster), and the method over
    the method without memo in the update rounds (two-sided)."""
    out = {}
    for key, alternative in (("remine_over_method", "greater"), ("method_over_no_memo", "two-sided")):
        medians = {}
        for d in sorted({c["dataset"] for c in cells if not c["dataset"].startswith("TAFENG_C")}):
            rs = [D(c[key]) for c in cells if c["dataset"] == d and c[key] is not None]
            if rs:
                medians[d] = q(median(rs))
        test = wilcoxon_signed_rank(list(medians.values()), alternative)
        out[key] = dict(test, alternative=alternative, dataset_medians=medians,
                        datasets_above_1=sum(D(v) > 1 for v in medians.values()))
    return out


def state_and_peak(root, cells, used):
    """Size of the method's tree over the rounds (from its per-round record) and the sampled peak heap of the method
    against re-mining. The peak is the heap in use sampled every 20 ms, objects not yet collected included."""
    trees = []
    for c in cells:
        name = f"{c['dataset']}__{c['split']}__k{c['k']}__rho{c['rho']}__{METHOD}.csv"
        files = sorted((root / INVARIANT_TREE).glob(f"*/{name}"))
        if len(files) != 1:
            raise SystemExit(f"expected one per-round record {name}, found {len(files)}")
        rel = files[0].relative_to(root).as_posix()
        rows = [r for r in read_rows(root, rel, used) if r["status"] == "OK" and r["tree_size"] not in ("", "NA")]
        if len(rows) < 2:
            continue
        sizes = [int(r["tree_size"]) for r in rows]
        trees.append({"round0": sizes[0], "max": max(sizes), "last": sizes[-1]})
    last = [D(t["last"]) / D(t["round0"]) for t in trees]
    peaks = [(D(c["peak_heap_mb"][METHOD]), D(c["peak_heap_mb"][REMINE])) for c in cells
             if c["peak_heap_mb"][METHOD] and c["peak_heap_mb"][REMINE]
             and c["status"][METHOD] == "OK" and c["status"][REMINE] == "OK"]
    ratios = [m / r for m, r in peaks]
    return {
        "tree": {"cells": len(trees), "cells_max_at_round0": sum(t["max"] == t["round0"] for t in trees),
                 "last_over_round0_median": q(median(last)), "last_over_round0_min": q(min(last)),
                 "last_over_round0_max": q(max(last)), "largest": max(t["max"] for t in trees)},
        "peak_heap": {"cells": len(ratios), "method_over_remine_median": q(median(ratios)),
                      "method_over_remine_min": q(min(ratios)), "method_over_remine_max": q(max(ratios)),
                      "method_higher": sum(x > 1 for x in ratios),
                      "method_max_mb": str(max(m for m, _ in peaks))},
    }


def read_rows(root, rel, used):
    data = (root / rel).read_bytes()
    used[rel] = sha256(data)
    return list(csv.DictReader(io.StringIO(data.decode("utf-8"))))


def export(root):
    used = {}
    summary = read_rows(root, SUMMARY, used)
    cells, problems = cell_rows(summary, read_rows(root, CELLS, used))
    check, p = process_check(read_rows(root, PROCESS_SUMMARY, used), cells)
    problems += p
    text = (root / MACHINE).read_bytes()
    used[MACHINE] = sha256(text)
    declared = machine(text.decode("utf-8"))
    settings_bytes = (root / CAMPAIGN).read_bytes()
    used[CAMPAIGN] = sha256(settings_bytes)
    settings = json.loads(settings_bytes)
    trees, digest, p = run_environment(root, declared)
    problems += p
    used.update(digest)
    if problems:
        for x in problems[:40]:
            print("problem: " + x)
        raise SystemExit(f"refusing: {len(problems)} problem(s) in the records")
    datasets = sorted({c["dataset"] for c in cells})
    unfinished = [{"dataset": c["dataset"], "split": c["split"], "k": c["k"], "rho": c["rho"], "arm": a,
                   "status": c["status"][a], "rounds_finished": c["rounds_finished"][a]}
                  for c in cells for a in ARMS if c["status"][a] != "OK"]
    numbers = {
        "arms": {"method": METHOD, "no_memo": NO_MEMO, "remine": REMINE},
        "tie_band": str(TIE),
        "environment": dict(declared, heap=settings["heap"], timeout_seconds=settings["timeout_seconds"],
                            warmup_rounds=settings["warmup_rounds"],
                            repetitions_by_chain_seconds=[{"below": 1, "repetitions": campaign.repetitions_for(0.5)},
                                                          {"below": 10, "repetitions": campaign.repetitions_for(5)},
                                                          {"up_to": 120, "repetitions": campaign.repetitions_for(60)},
                                                          {"above": 120, "repetitions": campaign.repetitions_for(121)}],
                            run_trees=trees),
        "overall": aggregate(cells),
        "datasets": {d: dict(aggregate([c for c in cells if c["dataset"] == d]),
                             increments=sorted({c["increments"] for c in cells if c["dataset"] == d}),
                             k=sorted({c["k"] for c in cells if c["dataset"] == d}),
                             rho=sorted({c["rho"] for c in cells if c["dataset"] == d})) for d in datasets},
        "unfinished_runs": unfinished,
        "process_check": check,
        "dataset_tests": dataset_tests(cells),
        "state_and_peak": state_and_peak(root, cells, used),
        "cells": cells,
    }
    return {"generated_by": "tools/export_results_numbers.py", "inputs": dict(sorted(used.items())),
            "numbers": numbers}


def render(document):
    return (json.dumps(document, indent=1, ensure_ascii=False) + "\n").encode("utf-8")


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    parser.add_argument("--out", default=str(OUTPUT))
    parser.add_argument("--check", action="store_true", help="compare with --out instead of writing it")
    a = parser.parse_args(argv)
    data = render(export(ROOT))
    out = pathlib.Path(a.out)
    document = json.loads(data)
    print(f"inputs read: {len(document['inputs'])}; cells {document['numbers']['overall']['cells']}")
    if a.check:
        if not out.exists():
            print(f"{out.name} does not exist")
            return 1
        current = out.read_bytes()
        if current != data:
            old = json.loads(current)["inputs"]
            changed = sorted(k for k in set(old) | set(document["inputs"]) if old.get(k) != document["inputs"].get(k))
            print(f"{out.name} is stale: inputs changed {changed}" if changed else
                  f"{out.name} differs from a fresh export although no input changed: edited by hand, or written by "
                  "another version of this tool")
            return 1
        print(f"{out.name} is up to date")
        return 0
    out.write_bytes(data)
    print(f"wrote {out.name}: {len(data)} bytes")
    return 0


if __name__ == "__main__":
    sys.exit(main())

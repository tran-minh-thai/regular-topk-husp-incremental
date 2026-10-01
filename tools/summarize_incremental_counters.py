#!/usr/bin/env python3
"""Summarise the per-round counters of recorded IncrementalAgainstScratch runs.

Three numbers are read straight from the records, so none is copied by hand:

* agreement: rounds compared and rounds that differ from mining from scratch,
  over every run of the differential tree;
* step A cost against the touched part of the database: for every round with a
  non-empty batch, the visits of step A are compared with |LDB| x touched (the
  bound as first stated) and with |LDB| x (2 x touched + 1) (the bound the code
  obeys: the root reads LDB once, and every touched node reads it twice, once
  to rebuild its projection and once to find its touched children). |LDB| is
  read from the manifest of the split, not from the run;
* unchanged-sequence visits with the unchanged-sequence strategies on (option
  mask 7) and off (mask 6), paired by dataset, split, k and regularity threshold.

The records must come from one build: every run must carry the same hash of the
compiled classes and a clean tree (clean code; result records of earlier runs
not yet committed are allowed), or the tool refuses. Denominators are
printed with every count. Exit code is non-zero on any refusal, on a round that
differs, or on a round above the corrected bound.

With --compare-reexpansions OLD_TREE NEW_TREE, the parents re-expanded in
step D are summed per run and the runs of the two trees are paired by
dataset, split, k, regularity threshold, k', option mask and configuration
(full when the command names none). Each tree must come from one build; a run
present in one tree only is listed, not dropped.

Usage, from the repository root:
    python3 tools/summarize_incremental_counters.py DIFFERENTIAL_TREE [STRATEGIES_TREE]
    python3 tools/summarize_incremental_counters.py --compare-reexpansions OLD_TREE[,OLD_TREE] NEW_TREE [NEW_TREE ...]
"""

import json
import pathlib
import re
import sys

ROOT = pathlib.Path(__file__).resolve().parent.parent
MANIFESTS = ROOT / "datasets" / "manifests"
PAIR = re.compile(r"(\w+)=([\w.\-]+)")


def shown(path):
    """A path as printed: relative to the repository when inside it, never with the home directory."""
    return path.relative_to(ROOT).as_posix() if path.is_relative_to(ROOT) else path.name


def load_runs(tree):
    tree = pathlib.Path(tree).resolve()
    if not tree.is_dir():
        sys.exit(f"refusing: {shown(tree)} is not a directory")
    runs = []
    for d in sorted(p for p in tree.iterdir() if p.is_dir()):
        meta_file = d / "run_meta.json"
        if not meta_file.is_file():
            sys.exit(f"refusing: {shown(meta_file)} does not exist")
        meta = json.loads(meta_file.read_text())
        command = meta["command"]
        if "checks.IncrementalAgainstScratch" not in command:
            sys.exit(f"refusing: {shown(d)} is not an IncrementalAgainstScratch run")
        args = command[command.index("checks.IncrementalAgainstScratch") + 1:]
        split = pathlib.PurePosixPath(args[0])
        header, rounds = None, []
        for line in (d / "stdout.txt").read_text().splitlines():
            kv = dict(PAIR.findall(line))
            if line.startswith("split="):
                header = kv
            elif line.startswith("round="):
                rounds.append(kv)
        if header is None or not rounds:
            sys.exit(f"refusing: {shown(d)} holds no header or no rounds")
        runs.append({
            "dir": shown(d),
            "meta": meta,
            "dataset": split.parent.name,
            "split": split.name,
            "k": args[1],
            "max_reg": args[2],
            "k_prime": args[3] if len(args) > 3 else args[1],
            "mask": args[4] if len(args) > 4 else "7",
            "config": args[5] if len(args) > 5 else "full",
            "rounds": rounds,
        })
    if not runs:
        sys.exit(f"refusing: {shown(tree)} holds no run")
    return runs


def check_one_build(runs):
    builds = {r["meta"].get("compiled_classes_sha256") for r in runs}
    dirty = [r["dir"] for r in runs if not str(r["meta"].get("git_tree", "")).startswith("clean")]
    if None in builds or len(builds) != 1:
        sys.exit(f"refusing: the runs come from {len(builds)} builds (or one has no build hash): {sorted(map(str, builds))}")
    if dirty:
        sys.exit(f"refusing: runs from a modified tree: {dirty}")
    return builds.pop()


def manifest_parts(dataset, split):
    path = MANIFESTS / dataset / f"{split}.json"
    if not path.is_file():
        sys.exit(f"refusing: no manifest at {path.relative_to(ROOT).as_posix()}")
    return json.loads(path.read_text())["parts"]


def compare_reexpansions(old_trees, new_trees):
    old = []
    for tree in old_trees.split(","):
        runs = load_runs(tree)
        print(f"old tree {tree}: {len(runs)} runs, build {check_one_build(runs)[:12]}")
        old.extend(runs)
    new = []
    for tree in new_trees:
        runs = load_runs(tree)
        print(f"new tree {tree}: {len(runs)} runs, build {check_one_build(runs)[:12]}")
        new.extend(runs)

    def key(r):
        return (r["dataset"], r["split"], r["k"], r["max_reg"], r["k_prime"], r["mask"], r["config"])

    def total(r):
        return sum(int(kv["reexpanded"]) for kv in r["rounds"] if kv["round"] != "0")

    old_by = {}
    for r in old:
        if key(r) in old_by:
            sys.exit(f"refusing: two old runs for {key(r)}")
        old_by[key(r)] = r
    new_by = {}
    for r in new:
        new_by.setdefault(key(r), []).append(r)
    paired = 0
    for k in sorted(set(old_by) | set(new_by)):
        label = f"{k[0]} {k[1]} k={k[2]} maxReg={k[3]} k'={k[4]} mask={k[5]} config={k[6]}"
        if k not in old_by or k not in new_by:
            print(f"  only in {'the new trees' if k not in old_by else 'the old tree'}: {label}")
            continue
        if len(new_by[k]) != 1:
            sys.exit(f"refusing: {len(new_by[k])} new runs for {label}")
        o, n = total(old_by[k]), total(new_by[k][0])
        change = f"{(n - o) / o * 100:+.1f}%" if o else "old is 0"
        print(f"  {label}: re-expanded parents old={o} new={n} change={change}")
        paired += 1
    print(f"re-expansion comparison: {paired} pairs")
    return 0


def main(argv):
    if len(argv) >= 4 and argv[1] == "--compare-reexpansions":
        return compare_reexpansions(argv[2], argv[3:])
    if len(argv) not in (2, 3):
        sys.exit(__doc__)
    failures = 0
    diff_runs = load_runs(argv[1])
    build = check_one_build(diff_runs)
    print(f"differential tree: {len(diff_runs)} runs, one build {build[:12]}, all trees clean")

    compared = sum(len(r["rounds"]) for r in diff_runs)
    differing = sum(1 for r in diff_runs for kv in r["rounds"] if kv.get("match") != "true")
    print(f"agreement: rounds={compared} differing={differing}")
    failures += differing > 0

    with_batch = empty = above_literal = above_corrected = 0
    worst = 0.0
    for r in diff_runs:
        parts = manifest_parts(r["dataset"], r["split"])
        for kv in r["rounds"]:
            i = int(kv["round"])
            if i == 0:
                continue
            ldb = parts[i]["new_sequences"] + parts[i]["extended_sequences"]
            if ldb == 0:
                empty += 1
                continue
            touched, visits = int(kv["touched"]), int(kv["stepAVisits"])
            corrected = ldb * (2 * touched + 1)
            with_batch += 1
            above_literal += visits > ldb * touched
            above_corrected += visits > corrected
            worst = max(worst, visits / corrected)
    print(f"step A: rounds with a non-empty batch={with_batch} (empty batches skipped={empty}); "
          f"above |LDB|*touched={above_literal}; above |LDB|*(2*touched+1)={above_corrected}; "
          f"largest visits/(|LDB|*(2*touched+1))={worst:.3f}")
    failures += above_corrected > 0

    if len(argv) == 3:
        strat_runs = load_runs(argv[2])
        if check_one_build(strat_runs) != build:
            sys.exit("refusing: the two trees come from different builds")
        groups = {}
        for r in strat_runs:
            key = (r["dataset"], r["split"], r["k"], r["max_reg"])
            groups.setdefault(key, {})[r["mask"]] = r
        print(f"unchanged-sequence strategies: {len(groups)} pairs from {len(strat_runs)} runs")
        for key, by_mask in sorted(groups.items()):
            if set(by_mask) != {"6", "7"}:
                sys.exit(f"refusing: {key} has masks {sorted(by_mask)}, needs 6 and 7")
            on, off = (sum(int(kv["ndbVisits"]) for kv in by_mask[m]["rounds"] if kv["round"] != "0")
                       for m in ("7", "6"))
            same = len(by_mask["7"]["rounds"]) == len(by_mask["6"]["rounds"]) and all(a.get("theta") == b.get("theta") and a.get("match") == b.get("match") == "true"
                       for a, b in zip(by_mask["7"]["rounds"], by_mask["6"]["rounds"]))
            print(f"  {key[0]} {key[1]} k={key[2]} maxReg={key[3]}: unchanged visits on={on} off={off} "
                  f"reduction={(1 - on / off) * 100:.1f}% same thresholds and matches in every round={same}")
            failures += not same
    return 1 if failures else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))

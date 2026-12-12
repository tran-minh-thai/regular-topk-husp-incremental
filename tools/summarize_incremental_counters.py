#!/usr/bin/env python3
# SPDX-License-Identifier: MIT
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
* unchanged-sequence visits under every option mask present, grouped by dataset,
  split, k, regularity threshold and configuration: the strategies on and off (masks 7 and 6,
  the code before strategy 2 and the cost selector), and since then the selector
  (31), the selector without strategy 2 (23), always re-expanding (15) and always
  reading the candidate (47). Every mask of a group must report the same
  thresholds and match mining from scratch in every round. The selector is
  compared with the better of the two pure paths (15, 47), and a group where it
  reads more unchanged sequences than that one is listed.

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
            # The rule matters only where the selector acts (masks 31 and 23); elsewhere the mask alone names the mode.
            "mask": (args[4] if len(args) > 4 else default_mask(d))
                    + (f" {args[6]}" if len(args) > 6 and (args[4] if len(args) > 4 else "") in ("31", "23") else ""),
            "config": args[5] if len(args) > 5 else "full",
            "rounds": rounds,
        })
    if not runs:
        sys.exit(f"refusing: {shown(tree)} holds no run")
    return runs


def default_mask(d):
    """The mask of a run that gave none: 7 before strategy 2 and the selector existed; after, refused."""
    first = (d / "stdout.txt").read_text().splitlines()[:3]
    if any("costSelector=" in line for line in first):
        sys.exit(f"refusing: {shown(d)} gives no option mask, and the default is no longer 7; give it explicitly")
    return "7"


MODES = {"31": "selector (default)", "23": "selector, strategy 2 off", "15": "always re-expand",
         "47": "always read the candidate", "7": "always re-expand, strategy 2 off (code before M10)",
         "6": "strategies off"}


def total(run, field):
    return sum(int(kv[field]) for kv in run["rounds"] if kv["round"] != "0" and field in kv)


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
            # The configuration is part of the group: runs of one mask under two configurations are two modes, and
            # comparing masks across configurations would compare two different searches.
            key = (r["dataset"], r["split"], r["k"], r["max_reg"], r["config"])
            first = groups.get(key, {}).get(r["mask"])
            if first is not None:
                if total(first, "ndbVisits") != total(r, "ndbVisits"):
                    sys.exit(f"refusing: {first['dir']} and {r['dir']} are runs of one mode, {key} mask {r['mask']}, "
                             f"with different unchanged visits")
                print(f"  repeated run of {key} mask {r['mask']}: {r['dir']} read as {first['dir']}, same counts")
                continue
            groups.setdefault(key, {})[r["mask"]] = r
        print(f"unchanged-sequence strategies: {len(groups)} groups from {len(strat_runs)} runs")
        worse = []
        compared = 0
        for key, by_mask in sorted(groups.items()):
            if len(by_mask) < 2:
                sys.exit(f"refusing: {key} has only mask {sorted(by_mask)}")
            reference = next(iter(by_mask.values()))
            same = all(len(r["rounds"]) == len(reference["rounds"]) and all(
                a.get("theta") == b.get("theta") and a.get("match") == b.get("match") == "true"
                for a, b in zip(r["rounds"], reference["rounds"])) for r in by_mask.values())
            print(f"  {key[0]} {key[1]} k={key[2]} maxReg={key[3]} config={key[4]}: same thresholds and matches in "
                  f"every round, every mask={same}")
            failures += not same
            for m in sorted(by_mask, key=lambda x: (int(x.split()[0]), x), reverse=True):
                r = by_mask[m]
                label = MODES.get(m, "") if " " not in m else f"selector, rule {m.split()[1]}" + (
                    ", strategy 2 off" if m.startswith("23") else "")
                print(f"    mask {m:>11} {label:<52} unchanged visits={total(r, 'ndbVisits'):>11} "
                      f"re-expanded={total(r, 'reexpanded'):>7} selector re-expand={total(r, 'selectorReexpand'):>6} "
                      f"read={total(r, 'selectorPerCandidate'):>6} a={total(r, 'selectorA'):>9} "
                      f"b={total(r, 'selectorB'):>9} strategy-2 candidates={total(r, 'strategy2Candidates'):>7}")
            if {"6", "7"} <= set(by_mask):
                on, off = total(by_mask["7"], "ndbVisits"), total(by_mask["6"], "ndbVisits")
                print(f"    strategies on (7) against off (6): reduction={(1 - on / off) * 100:.1f}%")
            if "6" in by_mask:
                off = total(by_mask["6"], "ndbVisits")
                for m in sorted(x for x in by_mask if x == "31" or x.startswith("31 ")):
                    on = total(by_mask[m], "ndbVisits")
                    print(f"    selector (mask {m}) against off (6): reduction={(1 - on / off) * 100:.1f}%")
            pure = {m: total(by_mask[m], "ndbVisits") for m in ("15", "47") if m in by_mask}
            selectors = [m for m in by_mask if m == "31" or m.startswith("31 ")]
            if len(pure) == 2 and selectors:
                best = min(pure, key=pure.get)
                for m in sorted(selectors):
                    selector = total(by_mask[m], "ndbVisits")
                    compared += 1
                    print(f"    selector (mask {m}) against the better pure path (mask {best}): {selector} against {pure[best]}")
                    if selector > pure[best]:
                        worse.append(f"{key[0]} k={key[2]} maxReg={key[3]} config={key[4]}: selector {m} {selector} > "
                                     f"mask {best} {pure[best]}")
        print(f"selector variants compared with the better pure path: {compared}; reading more than it: {len(worse)}")
        for w in worse:
            print("  " + w)
    return 1 if failures else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))

#!/usr/bin/env python3
"""Check the customer subsets of a dataset built with `build_batches.py tafeng --percent`.

Three things, each printed with its denominator; the exit code is non-zero on any failure or
when nothing was compared:

  lines    the subset of P% holds exactly the sequences S1..Sn named in its manifest;
  nesting  every sequence of a smaller subset is in the next larger one, row for row;
  whole    the 100% subset has the same parts, byte for byte, as the split of the whole
           dataset (same full file, same number of parts, same sha256 and size per part).

    python3 datasets/check_subsets.py --out ROOT [--dataset TAFENG] [--whole day-D19]

The reassembly of each subset's parts is checked by preprocessing.SplitCheck, not here.
"""

import argparse
import collections
import json
import pathlib
import re
import sys

MANIFESTS = pathlib.Path(__file__).resolve().parent / "manifests"


def sequences(path):
    """customer id -> list of row lines, in file order."""
    rows = collections.defaultdict(list)
    with open(path, encoding="utf-8", newline="") as f:
        next(f)
        for line in f:
            rows[line.split(",", 1)[0]].append(line)
    return rows


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--out", required=True, help="the output root the subsets were written under")
    parser.add_argument("--dataset", default="TAFENG")
    parser.add_argument("--whole", default="day-D19", help="label of the split of the whole dataset")
    parser.add_argument("--manifest-dir", default=str(MANIFESTS))
    a = parser.parse_args()
    root = pathlib.Path(a.out).expanduser()
    mdir = pathlib.Path(a.manifest_dir) / a.dataset
    pattern = re.compile(re.escape(a.whole) + r"-c(\d+)\.json")
    levels = sorted((int(m.group(1)), p) for p in mdir.glob("*.json") if (m := pattern.fullmatch(p.name)))
    if not levels:
        print(f"no subset manifest {a.whole}-c*.json under {mdir.as_posix()}")
        return 2
    failures = []
    loaded = []
    for percent, path in levels:
        manifest = json.loads(path.read_text(encoding="utf-8"))
        n = manifest["subset"]["sequences"]
        rows = sequences(root / manifest["source"]["full"]["file"])
        expected = {f"S{i}" for i in range(1, n + 1)}
        if set(rows) != expected:
            failures.append(f"c{percent}: {len(set(rows) - expected)} sequence(s) outside S1..S{n}, "
                            f"{len(expected - set(rows))} missing")
        loaded.append((percent, manifest, rows))
        print(f"lines   c{percent}: {len(rows)} sequences, manifest says {n}", flush=True)
    pairs = 0
    for (p_small, _, small), (p_large, _, large) in zip(loaded, loaded[1:]):
        pairs += 1
        differ = [c for c in small if large.get(c) != small[c]]
        print(f"nesting c{p_small} in c{p_large}: {len(small) - len(differ)} of {len(small)} sequences identical",
              flush=True)
        if differ:
            failures.append(f"c{p_small} in c{p_large}: {len(differ)} sequence(s) differ or are missing, "
                            f"first {differ[:3]}")
    whole_path = mdir / f"{a.whole}.json"
    full_level = [m for p, m, _ in loaded if p == 100]
    compared_parts = 0
    if not full_level:
        failures.append("no 100% subset to compare with the whole dataset")
    elif not whole_path.exists():
        failures.append(f"no manifest {whole_path.as_posix()}")
    else:
        whole = json.loads(whole_path.read_text(encoding="utf-8"))
        c100 = full_level[0]
        for key in ("bytes", "sha256"):
            if whole["source"]["full"][key] != c100["source"]["full"][key]:
                failures.append(f"c100 full file {key} differs from {a.whole}")
        if len(whole["parts"]) != len(c100["parts"]):
            failures.append(f"c100 has {len(c100['parts'])} parts, {a.whole} {len(whole['parts'])}")
        else:
            for x, y in zip(whole["parts"], c100["parts"]):
                compared_parts += 1
                if (x["sha256"], x["bytes"]) != (y["sha256"], y["bytes"]):
                    failures.append(f"c100 part {y['part']} differs from {a.whole}")
        print(f"whole   c100 against {a.whole}: {compared_parts} parts compared", flush=True)
    print(f"levels: {len(levels)}, nesting pairs: {pairs}, parts compared with the whole split: {compared_parts}, "
          f"failures: {len(failures)}")
    for f in failures[:20]:
        print("  " + f)
    return 0 if not failures and pairs > 0 and compared_parts > 0 else 1


if __name__ == "__main__":
    sys.exit(main())

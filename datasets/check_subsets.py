#!/usr/bin/env python3
"""Check the customer subsets of a dataset built with `build_batches.py tafeng --percent`.

Three things, each printed with its denominator; the exit code is non-zero on any failure or
when nothing was compared:

  order    the customer order file is what its manifest records, every digest is the SHA-256
           of its customer code, the rows ascend by digest, and the sequence ids S<line>
           follow the customer codes (the line order of the released file);
  members  the subset of P% holds exactly the first n customers of that order;
  nesting  every sequence of a smaller subset is in the next larger one, row for row;
  whole    the 100% subset has the same parts, byte for byte, as the split of the whole
           dataset (same full file, same number of parts, same sha256 and size per part).

    python3 datasets/check_subsets.py --out ROOT [--dataset TAFENG] [--whole day-D19]

The reassembly of each subset's parts is checked by preprocessing.SplitCheck, not here.
"""

import argparse
import collections
import hashlib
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


def check_order(path, record):
    """The rows of the order file as sequence ids in order, and the failures found in it."""
    failures = []
    data = path.read_bytes()
    if (len(data), hashlib.sha256(data).hexdigest()) != (record["bytes"], record["sha256"]):
        failures.append(f"{path.name} is not the file its manifest records")
    rows = [line.split(",") for line in data.decode("utf-8").splitlines()[1:]]
    ids = [r[1] for r in rows]
    if [int(r[0]) for r in rows] != list(range(1, len(rows) + 1)):
        failures.append("order ranks are not 1..N")
    bad_digest = sum(1 for r in rows if hashlib.sha256(r[2].encode("utf-8")).hexdigest() != r[3])
    if bad_digest:
        failures.append(f"{bad_digest} digest(s) are not the SHA-256 of their customer code")
    if any(a[3] >= b[3] for a, b in zip(rows, rows[1:])):
        failures.append("rows do not ascend strictly by digest")
    by_line = sorted(rows, key=lambda r: int(r[1][1:]))
    if [int(r[1][1:]) for r in by_line] != list(range(1, len(rows) + 1)) or \
            any(a[2] >= b[2] for a, b in zip(by_line, by_line[1:])):
        failures.append("sequence ids S<line> do not follow the customer codes")
    print(f"order   {len(rows)} customers; digests recomputed: {len(rows) - bad_digest} of {len(rows)} match",
          flush=True)
    return ids, failures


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
    first = json.loads(levels[0][1].read_text(encoding="utf-8"))["subset"]["order_file"]
    order, order_failures = check_order(root / first["file"], first)
    failures += order_failures
    for percent, path in levels:
        manifest = json.loads(path.read_text(encoding="utf-8"))
        n = manifest["subset"]["sequences"]
        if manifest["subset"]["order_file"] != first:
            failures.append(f"c{percent}: another customer order file than c{levels[0][0]}")
        rows = sequences(root / manifest["source"]["full"]["file"])
        expected = set(order[:n])
        if set(rows) != expected:
            failures.append(f"c{percent}: {len(set(rows) - expected)} sequence(s) outside the first {n} of the "
                            f"order, {len(expected - set(rows))} missing")
        loaded.append((percent, manifest, rows))
        print(f"members c{percent}: {len(rows)} sequences, manifest says {n}, "
              f"{len(set(rows) & expected)} among the first {n} of the order", flush=True)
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

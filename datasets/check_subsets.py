#!/usr/bin/env python3
# SPDX-License-Identifier: MIT
"""Check the Ta-Feng subsets built with `build_batches.py tafeng-subsets`.

Each check prints its denominator; the exit code is non-zero on any failure or when nothing was
compared:

  order    the customer order file is what the manifests record, every digest is the SHA-256 of
           its customer code, the rows ascend by digest, and the sequence ids S<line> follow the
           customer codes (the line order of the released file);
  members  the P% subset holds exactly the first n customers of that order;
  rows     every sequence of a subset has the rows it has in the whole database (TAFENG/full.csv),
           and the subset keeps the whole database's sequence order;
  nesting  every sequence of a smaller subset is in the next larger one, row for row;
  shape    the initial part holds n - 100 P sequences and every increment P new ones, none extended.

    python3 datasets/check_subsets.py --out ROOT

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
    parser.add_argument("--whole", default="TAFENG", help="the dataset the subsets are taken from")
    parser.add_argument("--split", default="new-K100", help="label of the subsets' split and of the whole one")
    parser.add_argument("--manifest-dir", default=str(MANIFESTS))
    a = parser.parse_args()
    root = pathlib.Path(a.out).expanduser()
    mdir = pathlib.Path(a.manifest_dir)
    pattern = re.compile(re.escape(a.whole) + r"_C(\d+)")
    levels = sorted((int(m.group(1)), d / f"{a.split}.json") for d in mdir.iterdir()
                    if (m := pattern.fullmatch(d.name)) and (d / f"{a.split}.json").is_file())
    if not levels:
        print(f"no subset manifest {a.whole}_C*/{a.split}.json under {mdir.as_posix()}")
        return 2
    whole_manifest = json.loads((mdir / a.whole / f"{a.split}.json").read_text(encoding="utf-8"))
    whole = sequences(root / whole_manifest["source"]["full"]["file"])
    whole_order = list(whole)
    failures = []
    loaded = []
    first = json.loads(levels[0][1].read_text(encoding="utf-8"))["subset"]["order_file"]
    order, order_failures = check_order(root / first["file"], first)
    failures += order_failures
    for percent, path in levels:
        manifest = json.loads(path.read_text(encoding="utf-8"))
        n = manifest["subset"]["sequences"]
        if manifest["subset"]["order_file"] != first:
            failures.append(f"C{percent}: another customer order file than C{levels[0][0]}")
        rows = sequences(root / manifest["source"]["full"]["file"])
        expected = set(order[:n])
        if set(rows) != expected:
            failures.append(f"C{percent}: {len(set(rows) - expected)} sequence(s) outside the first {n} of the "
                            f"order, {len(expected - set(rows))} missing")
        print(f"members C{percent}: {len(rows)} sequences, manifest says {n}, "
              f"{len(set(rows) & expected)} among the first {n} of the order", flush=True)
        differ = [c for c in rows if whole.get(c) != rows[c]]
        if differ:
            failures.append(f"C{percent}: {len(differ)} sequence(s) differ from the whole database, first {differ[:3]}")
        if list(rows) != [c for c in whole_order if c in rows]:
            failures.append(f"C{percent}: sequences are not in the whole database's order")
        print(f"rows    C{percent}: {len(rows) - len(differ)} of {len(rows)} sequences identical to {a.whole}; "
              f"order {'kept' if list(rows) == [c for c in whole_order if c in rows] else 'NOT kept'}", flush=True)
        parts = manifest["parts"]
        initial = n - 100 * percent
        shape = (parts[0]["new_sequences"] == initial and len(parts) == 101
                 and all(p["new_sequences"] == percent and p["extended_sequences"] == 0 for p in parts[1:]))
        if not shape:
            failures.append(f"C{percent}: not an initial part of {initial} and 100 increments of {percent} new sequences")
        print(f"shape   C{percent}: initial {parts[0]['new_sequences']} (expected {initial}), "
              f"{len(parts) - 1} increments; days {manifest.get('days')}", flush=True)
        loaded.append((percent, rows))
    pairs = 0
    for (p_small, small), (p_large, large) in zip(loaded, loaded[1:]):
        pairs += 1
        differ = [c for c in small if large.get(c) != small[c]]
        print(f"nesting C{p_small} in C{p_large}: {len(small) - len(differ)} of {len(small)} sequences identical",
              flush=True)
        if differ:
            failures.append(f"C{p_small} in C{p_large}: {len(differ)} sequence(s) differ or are missing, "
                            f"first {differ[:3]}")
    print(f"levels: {len(levels)}, nesting pairs: {pairs}, whole database: {len(whole)} sequences, "
          f"failures: {len(failures)}")
    for f in failures[:20]:
        print("  " + f)
    return 0 if not failures and pairs > 0 and whole else 1


if __name__ == "__main__":
    sys.exit(main())

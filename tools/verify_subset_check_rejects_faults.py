#!/usr/bin/env python3
# SPDX-License-Identifier: MIT
"""Check that datasets/check_subsets.py REJECTS tampered Ta-Feng subsets.

A copy of the subsets, the whole Ta-Feng file, the customer order and the manifests is made under
the data root; each fault is applied to a fresh copy and the checker must exit non-zero. The
untampered copy must pass, so a checker that rejects everything is caught too. Faults:

  row-changed       a row of a C20 customer changed in C40, so C20 is not nested in C40;
  outside-order     a C20 sequence renamed to a customer outside the first n of the order;
  line-order        the first two sequences of C20 swapped, so the release line order is not kept;
  order-swapped     two rows of the customer order swapped, the manifests re-recording the file;
  extended          an increment of C20 recorded as extending a sequence.

Usage, from the repository root:
    python3 tools/verify_subset_check_rejects_faults.py [--data ROOT]
"""

import argparse
import hashlib
import json
import pathlib
import shutil
import subprocess
import sys

ROOT = pathlib.Path(__file__).resolve().parent.parent
MANIFESTS = ROOT / "datasets" / "manifests"
LEVELS = (20, 40, 60, 80)


def prepare(data, work):
    if work.exists():
        shutil.rmtree(work)
    (work / "out" / "TAFENG").mkdir(parents=True)
    shutil.copy(data / "TAFENG" / "full.csv", work / "out" / "TAFENG" / "full.csv")
    shutil.copy(data / "TAFENG" / "customer-order.csv", work / "out" / "TAFENG" / "customer-order.csv")
    (work / "manifests" / "TAFENG").mkdir(parents=True)
    shutil.copy(MANIFESTS / "TAFENG" / "new-K100.json", work / "manifests" / "TAFENG" / "new-K100.json")
    for p in LEVELS:
        name = f"TAFENG_C{p}"
        (work / "out" / name).mkdir(parents=True)
        shutil.copy(data / name / "full.csv", work / "out" / name / "full.csv")
        (work / "manifests" / name).mkdir(parents=True)
        shutil.copy(MANIFESTS / name / "new-K100.json", work / "manifests" / name / "new-K100.json")


def lines(path):
    return path.read_text(encoding="utf-8").splitlines(keepends=True)


def first_customer(path):
    return lines(path)[1].split(",", 1)[0]


def row_changed(work):
    c = first_customer(work / "out" / "TAFENG_C20" / "full.csv")
    path = work / "out" / "TAFENG_C40" / "full.csv"
    rows = lines(path)
    for i, row in enumerate(rows[1:], start=1):
        f = row.rstrip("\n").split(",")
        if f[0] == c:
            f[3] = str(int(f[3]) + 1)
            rows[i] = ",".join(f) + "\n"
            break
    path.write_text("".join(rows), encoding="utf-8")


def outside_order(work):
    path = work / "out" / "TAFENG_C20" / "full.csv"
    c = first_customer(path)
    rows = lines(path)
    path.write_text("".join([rows[0]] + [("S99999," + r.split(",", 1)[1]) if r.split(",", 1)[0] == c else r
                                         for r in rows[1:]]), encoding="utf-8")


def line_order(work):
    path = work / "out" / "TAFENG_C20" / "full.csv"
    rows = lines(path)
    customers = []
    for r in rows[1:]:
        c = r.split(",", 1)[0]
        if not customers or customers[-1] != c:
            customers.append(c)
    a, b = customers[0], customers[1]
    block_a = [r for r in rows[1:] if r.split(",", 1)[0] == a]
    block_b = [r for r in rows[1:] if r.split(",", 1)[0] == b]
    rest = [r for r in rows[1:] if r.split(",", 1)[0] not in (a, b)]
    path.write_text("".join([rows[0]] + block_b + block_a + rest), encoding="utf-8")


def order_swapped(work):
    path = work / "out" / "TAFENG" / "customer-order.csv"
    rows = lines(path)
    x, y = rows[1].split(",", 1), rows[2].split(",", 1)
    rows[1], rows[2] = x[0] + "," + y[1], y[0] + "," + x[1]
    data = "".join(rows).encode("utf-8")
    path.write_bytes(data)
    for p in LEVELS:
        m = work / "manifests" / f"TAFENG_C{p}" / "new-K100.json"
        manifest = json.loads(m.read_text(encoding="utf-8"))
        manifest["subset"]["order_file"].update(bytes=len(data), sha256=hashlib.sha256(data).hexdigest())
        m.write_text(json.dumps(manifest, indent=1) + "\n", encoding="utf-8")


def extended(work):
    m = work / "manifests" / "TAFENG_C20" / "new-K100.json"
    manifest = json.loads(m.read_text(encoding="utf-8"))
    manifest["parts"][50]["extended_sequences"] = 1
    m.write_text(json.dumps(manifest, indent=1) + "\n", encoding="utf-8")


FAULTS = {"row-changed": row_changed, "outside-order": outside_order, "line-order": line_order,
          "order-swapped": order_swapped, "extended": extended}


def check(work):
    return subprocess.run([sys.executable, str(ROOT / "datasets" / "check_subsets.py"), "--out", str(work / "out"),
                           "--manifest-dir", str(work / "manifests")], capture_output=True, text=True)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--data", default=str(pathlib.Path.home() / "data-local/regular-topk-husp-incremental/splits"))
    a = parser.parse_args()
    data = pathlib.Path(a.data)
    work = data.parent / "subset-faults"
    prepare(data, work)
    clean = check(work)
    print(f"untampered copy: exit {clean.returncode} (must be 0)")
    caught = 0
    for name, fault in FAULTS.items():
        prepare(data, work)
        fault(work)
        result = check(work)
        failure_lines = [line.strip() for line in result.stdout.splitlines() if line.startswith("  ")]
        print(f"{'CAUGHT' if result.returncode else 'MISSED'} {name}: exit {result.returncode}; "
              f"{failure_lines[:2]}")
        caught += result.returncode != 0
    shutil.rmtree(work)
    print(f"faults caught: {caught} of {len(FAULTS)}; untampered copy {'passes' if clean.returncode == 0 else 'FAILS'}")
    return 0 if caught == len(FAULTS) and clean.returncode == 0 else 1


if __name__ == "__main__":
    sys.exit(main())

#!/usr/bin/env python3
# SPDX-License-Identifier: MIT
"""Run preprocessing.SplitCheck on every split under an output root.

Every split directory of every dataset is checked against the dataset's
full.csv on the Java path the experiments take. The counts are printed with
their denominator, and the exit code is non-zero when a split differs or when
nothing was found to check.

    python3 datasets/check_splits.py --out ROOT [--heap 8g]

Run after `mvn -o compile`; the classes are read from target/classes beside
this file's repository.
"""

import argparse
import pathlib
import subprocess
import sys

REPO = pathlib.Path(__file__).resolve().parent.parent


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--out", required=True)
    parser.add_argument("--heap", default="8g", help="Java heap per check; the measurement machine has 16 GB")
    a = parser.parse_args()
    root = pathlib.Path(a.out).expanduser()
    classes = REPO / "target" / "classes"
    if not (classes / "preprocessing" / "SplitCheck.class").exists():
        print(f"no compiled SplitCheck under {classes.as_posix()}; run mvn -o compile first")
        return 2
    if not root.is_dir():
        print(f"output root {root.as_posix()} does not exist")
        return 2
    checked = failed = 0
    for dataset in sorted(p for p in root.iterdir() if p.is_dir()):
        full = dataset / "full.csv"
        splits = sorted(p for p in dataset.iterdir() if p.is_dir())
        if not full.exists() or not splits:
            print(f"{dataset.name}: no full.csv or no split directory", flush=True)
            failed += 1
            continue
        for split in splits:
            checked += 1
            result = subprocess.run(["java", f"-Xmx{a.heap}", "-cp", str(classes), "preprocessing.SplitCheck",
                                     str(full), str(split)], capture_output=True, text=True)
            line = (result.stdout.strip() or result.stderr.strip()).splitlines()
            print(f"{dataset.name} {line[-1] if line else '(no output)'}", flush=True)
            if result.returncode != 0:
                failed += 1
    print(f"splits checked: {checked}, failed: {failed}")
    return 0 if checked > 0 and failed == 0 else 1


if __name__ == "__main__":
    sys.exit(main())

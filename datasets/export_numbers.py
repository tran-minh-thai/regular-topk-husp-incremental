#!/usr/bin/env python3
# SPDX-License-Identifier: MIT
"""Export the dataset numbers a paper quotes, read from the manifests, as language-neutral JSON.

The paper must not carry numbers typed by hand: a typed number does not follow when the data
changes. This tool reads the manifests of the splits the experiments use (every database grows
by new sequences, split new-K100) and writes every number the data section needs into one JSON
file. Ratios are written as a numerator and a denominator, never rounded: how many decimals to
print is the paper's choice.

    python3 datasets/export_numbers.py            write datasets/data-numbers.json
    python3 datasets/export_numbers.py --check    exit non-zero if that file is stale

Every input file is listed with its sha256 in the output, so a stale file can be told apart from
a changed input.
"""

import argparse
import hashlib
import json
import pathlib
import sys

HERE = pathlib.Path(__file__).resolve().parent
MANIFESTS = HERE / "manifests"
OUTPUT = HERE / "data-numbers.json"
DATASETS = ("SIGN", "LEVIATHAN", "FIFA", "BIBLE", "BMS1", "KOSARAK10K", "C8T1S5I8N5K", "ONLINE_RETAIL_II_ALL",
            "TAFENG")
SPLIT = "new-K100"
SUBSETS = ("TAFENG_C20", "TAFENG_C40", "TAFENG_C60", "TAFENG_C80")


def sha256_bytes(data):
    return hashlib.sha256(data).hexdigest()


class Inputs:
    """Reads input files and remembers each one with its digest."""

    def __init__(self, manifests):
        self.manifests = manifests
        self.used = {}

    def json(self, rel):
        data = (self.manifests / rel).read_bytes()
        self.used[f"manifests/{rel}"] = sha256_bytes(data)
        return json.loads(data)


def ratio(num, den):
    return {"num": num, "den": den}


def dataset(m):
    """The numbers of one split: sizes, the initial part, the increments."""
    parts = m["parts"]
    increments = parts[1:]
    if any(p["extended_sequences"] for p in parts):
        raise SystemExit(f"{m['dataset']}: a part extends a sequence; the experiments append new sequences only")
    rows = sum(p["rows"] for p in parts)
    per_increment = [p["new_sequences"] for p in increments]
    return {"release": m["source"].get("release"), "sequences": m["totals"]["sequences"],
            "events": m["totals"]["events"], "item_occurrences": rows, "utility": m["totals"]["utility"],
            "events_per_sequence": ratio(m["totals"]["events"], m["totals"]["sequences"]),
            "items_per_event": ratio(rows, m["totals"]["events"]),
            "distinct_items": m["totals"]["distinct_items"],
            "initial_sequences": m["initial"]["sequences"], "initial_events": m["initial"]["events"],
            "increments": m["increments"], "new_sequences_per_increment_min": min(per_increment),
            "new_sequences_per_increment_max": max(per_increment),
            "initial_share": ratio(m["initial"]["sequences"], m["totals"]["sequences"]),
            "merged_repeated_items": m["filters_and_drops"].get("repeated item in an event, quantities summed", 0)}


def subsets(inputs, whole):
    levels = []
    for name in SUBSETS:
        m = inputs.json(f"{name}/{SPLIT}.json")
        d = dataset(m)
        d.update({"percent": m["subset"]["percent"], "rule": m["subset"]["rule"],
                  "sequence_share": ratio(m["totals"]["sequences"], whole["totals"]["sequences"]),
                  "event_share": ratio(m["totals"]["events"], whole["totals"]["events"]),
                  "days": m["days"], "first_purchase_days": m["first_purchase_days"]})
        levels.append(d)
    return levels


def export(manifests):
    inputs = Inputs(manifests)
    datasets = {name: dataset(inputs.json(f"{name}/{SPLIT}.json")) for name in DATASETS}
    whole = inputs.json(f"TAFENG/{SPLIT}.json")
    numbers = {"split": SPLIT, "datasets": datasets, "tafeng_subsets": subsets(inputs, whole)}
    return {"generated_by": "datasets/export_numbers.py", "inputs": dict(sorted(inputs.used.items())),
            "numbers": numbers}


def render(document):
    return (json.dumps(document, indent=1, ensure_ascii=False) + "\n").encode("utf-8")


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--manifest-dir", default=str(MANIFESTS))
    parser.add_argument("--out", default=str(OUTPUT))
    parser.add_argument("--check", action="store_true", help="compare with --out instead of writing it")
    a = parser.parse_args()
    data = render(export(pathlib.Path(a.manifest_dir)))
    out = pathlib.Path(a.out)
    document = json.loads(data)
    print(f"inputs read: {len(document['inputs'])}")
    if a.check:
        if not out.exists():
            print(f"{out.name} does not exist")
            return 1
        current = out.read_bytes()
        if current != data:
            old_inputs = json.loads(current)["inputs"]
            changed = sorted(k for k in set(old_inputs) | set(document["inputs"])
                             if old_inputs.get(k) != document["inputs"].get(k))
            if changed:
                print(f"{out.name} is stale: {len(changed)} input(s) changed since it was written: {changed}")
            else:
                print(f"{out.name} differs from a fresh export although no input changed: it was edited by hand, "
                      "or written by another version of this tool")
            return 1
        print(f"{out.name} is up to date")
        return 0
    out.write_bytes(data)
    print(f"wrote {out.name}: {len(data)} bytes")
    return 0


if __name__ == "__main__":
    sys.exit(main())

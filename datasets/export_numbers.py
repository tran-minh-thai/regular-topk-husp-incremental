#!/usr/bin/env python3
"""Export the dataset numbers a paper quotes, read from the manifests, as language-neutral JSON.

The paper must not carry numbers typed by hand: a typed number does not follow when the data
changes. This tool reads the manifests (and the profiles written next to them), and writes
every number the data section needs into one JSON file. Ratios are written as a numerator and
a denominator, never rounded: how many decimals to print is the paper's choice.

Two groups of numbers need the split data itself, under --data:
  * the event share of each hash-order subset per increment is read from the manifests, but
  * the line-order subset (the first 20% of the released lines), which the paper quotes to
    say why that rule was not used, has no manifest any more; its numbers are recomputed
    from the parts of the whole split, after each part's sha256 is checked against the
    manifest.

    python3 datasets/export_numbers.py --data ROOT            write datasets/data-numbers.json
    python3 datasets/export_numbers.py --data ROOT --check    exit non-zero if that file is stale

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
SPMF = ("SIGN", "LEVIATHAN", "FIFA", "BIBLE", "BMS1", "KOSARAK10K", "C8T1S5I8N5K")
REAL = {"ONLINE_RETAIL_II": "week-W5", "COMPLETE_JOURNEY": "week-W11", "TAFENG": "day-D19"}
SUBSET_PERCENTS = (20, 40, 60, 80, 100)
LINE_ORDER_PERCENT = 20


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


def extreme(ratios, pick):
    """The smallest or largest of a list of ratios, compared exactly."""
    best = ratios[0]
    for r in ratios[1:]:
        if pick(r["num"] * best["den"], best["num"] * r["den"]):
            best = r
    return best


def real_dataset(inputs, name, label):
    m = inputs.json(f"{name}/{label}.json")
    period = m["protocol"]
    first, last_initial = (int(x) for x in m["initial"][f"{period}s"].split(".."))
    increments = m["parts"][1:]
    return {"period": period, "first_period": first, "last_initial_period": last_initial,
            "initial_periods": last_initial - first + 1, "increments": m["increments"],
            "empty_increments": sum(1 for p in increments if p["events"] == 0),
            "empty_increment_indices": [p["part"] for p in increments if p["events"] == 0],
            "initial_sequences": m["initial"]["sequences"], "initial_events": m["initial"]["events"],
            "sequences": m["totals"]["sequences"], "events": m["totals"]["events"]}


def with_k_increments(inputs, name, period, k):
    """From the profile: the initial part that k increments would leave."""
    profile = inputs.json(f"{name}/profile-{period}.json")
    rows = [r for r in profile["by_w0"] if r["increments"] == k]
    if len(rows) != 1:
        raise SystemExit(f"{name}: {len(rows)} profile rows with {k} increments")
    r = rows[0]
    return {"increments": k, "w0": r["w0"], "initial_periods": r["initial_periods"],
            "initial_sequences": r["initial_sequences"], "initial_events": r["initial_events"],
            "event_share": ratio(r["initial_events"], profile["events"])}


def checked_part_rows(data_root, part):
    path = data_root / part["file"]
    data = path.read_bytes()
    if (len(data), sha256_bytes(data)) != (part["bytes"], part["sha256"]):
        raise SystemExit(f"{part['file']} is not the file its manifest records")
    return data.decode("utf-8").splitlines()[1:]


def line_order_subset(whole, data_root, percent):
    """Event shares of the first `percent`% of the released lines, recomputed from the parts."""
    n = whole["totals"]["sequences"] * percent // 100
    inside = lambda customer: int(customer[1:]) <= n  # noqa: E731
    total = chosen = wholly_inside = 0
    shares = []
    for part in whole["parts"]:
        events = {tuple(row.split(",", 2)[:2]) for row in checked_part_rows(data_root, part)}
        if len(events) != part["events"]:
            raise SystemExit(f"{part['file']}: {len(events)} events, manifest says {part['events']}")
        mine = sum(1 for customer, _ in events if inside(customer))
        total += len(events)
        chosen += mine
        if part["part"] > 0:
            shares.append(ratio(mine, len(events)))
            wholly_inside += mine == len(events)
    return {"percent": percent, "sequences": n, "events": chosen, "event_share": ratio(chosen, total),
            "increment_share_min": extreme(shares, lambda a, b: a < b),
            "increment_share_max": extreme(shares, lambda a, b: a > b),
            "increments_wholly_inside": wholly_inside}


def tafeng_subsets(inputs, data_root):
    whole = inputs.json("TAFENG/day-D19.json")
    levels = []
    for percent in SUBSET_PERCENTS:
        m = inputs.json(f"TAFENG/day-D19-c{percent}.json")
        if len(m["parts"]) != len(whole["parts"]):
            raise SystemExit(f"c{percent}: {len(m['parts'])} parts, the whole split {len(whole['parts'])}")
        shares = [ratio(a["events"], b["events"]) for a, b in zip(m["parts"][1:], whole["parts"][1:])]
        events = [p["events"] for p in m["parts"][1:]]
        levels.append({"percent": percent, "sequences": m["subset"]["sequences"],
                       "initial_sequences": m["initial"]["sequences"], "initial_events": m["initial"]["events"],
                       "events": m["totals"]["events"], "utility": m["totals"]["utility"],
                       "increments": m["increments"], "empty_increments": m["empty_increments"],
                       "min_increment_events": min(events), "max_increment_events": max(events),
                       "event_share": ratio(m["totals"]["events"], whole["totals"]["events"]),
                       "increment_share_min": extreme(shares, lambda a, b: a < b),
                       "increment_share_max": extreme(shares, lambda a, b: a > b),
                       "increments_wholly_inside": sum(1 for r in shares if r["num"] == r["den"])})
    return {"customers": whole["totals"]["sequences"], "initial_days": real_dataset(inputs, "TAFENG", "day-D19")[
        "initial_periods"], "levels": levels,
            "line_order": line_order_subset(whole, data_root, LINE_ORDER_PERCENT)}


def export(manifests, data_root):
    inputs = Inputs(manifests)
    spmf = {}
    for name in SPMF:
        m = inputs.json(f"{name}/new-K100.json")
        spmf[name] = {"initial_sequences": m["initial"]["sequences"], "sequences": m["totals"]["sequences"],
                      "increments": m["increments"], "release": m["source"]["release"]}
    real = {name: real_dataset(inputs, name, label) for name, label in REAL.items()}
    real["COMPLETE_JOURNEY"]["with_100_increments"] = with_k_increments(inputs, "COMPLETE_JOURNEY", "week", 100)
    numbers = {"spmf": spmf, "real": real, "tafeng_subsets": tafeng_subsets(inputs, data_root)}
    return {"generated_by": "datasets/export_numbers.py", "inputs": dict(sorted(inputs.used.items())),
            "numbers": numbers}


def render(document):
    return (json.dumps(document, indent=1, ensure_ascii=False) + "\n").encode("utf-8")


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--data", required=True, help="the output root the splits were written under")
    parser.add_argument("--manifest-dir", default=str(MANIFESTS))
    parser.add_argument("--out", default=str(OUTPUT))
    parser.add_argument("--check", action="store_true", help="compare with --out instead of writing it")
    a = parser.parse_args()
    data = render(export(pathlib.Path(a.manifest_dir), pathlib.Path(a.data).expanduser()))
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

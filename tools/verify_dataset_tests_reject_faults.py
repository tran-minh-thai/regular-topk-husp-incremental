#!/usr/bin/env python3
# SPDX-License-Identifier: MIT
"""Check that the dataset unit tests REJECT wrong versions of the dataset tools.

The faults are the ways the reader could go wrong without anything looking
wrong: the days of a customer sorted as text (11/10 before 11/9), the
byte-for-byte comparison with the released files skipped, the release's
"profit at least 1" rule dropped, the release order kept instead of the order
of first purchase, and the day numbers counted from the wrong origin. Five
more concern the customer subsets: customers taken by first purchase or by
release line instead of by the hash of their code, the hash taken of the
sequence id instead of the code, a subset ending at its own last day, and days
without events merged away. One more starts ranges of periods at 0 although
The Complete Journey numbers its weeks from 1. Four more concern the number
export: the line-order boundary, the initial part's events, the extreme of a
list of ratios, and a part read without checking its digest. Two concern the comparison of a rebuild with the
repository's manifests. Each is injected in turn and the unit tests must fail.

The engine -- landing checks, restoring the sources, the report -- is the one
the Java suites use (fault_injection.py), with the Python tests as runner.

Usage, from the repository root:
    python3 tools/verify_dataset_tests_reject_faults.py [--report-dir DIR]
"""

import argparse
import os
import pathlib
import subprocess
import sys

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import fault_injection  # noqa: E402

SOURCES = "datasets/batching/sources.py"
PROTOCOLS = "datasets/batching/protocols.py"
EXPORT = "datasets/export_numbers.py"

INJECTIONS = [
    {
        "name": "quartile-rank-floored",
        "file": "datasets/batching/build.py",
        "find": "    pick = lambda num, den: v[max(0, -(-num * n // den) - 1)]",
        "replace": "    pick = lambda num, den: v[max(0, num * n // den)]",
        "expected_matches": 1,
        "what": "takes the value at rank floor(p * N) + 1 instead of ceil(p * N)",
    },
    {
        "name": "first-purchase-read-from-the-last-day",
        "file": "datasets/batching/build.py",
        "find": "            \"increments\": quartiles(days[c][0] for c in increments)}",
        "replace": "            \"increments\": quartiles(days[c][-1] for c in increments)}",
        "expected_matches": 1,
        "what": "reads the day of a customer's last event for the increments instead of its first",
    },
    {
        "name": "extended-split-exported",
        "file": EXPORT,
        "find": '    if any(p["extended_sequences"] for p in parts):',
        "replace": "    if False:",
        "expected_matches": 1,
        "what": "exports the numbers of a split that extends sequences",
    },
    {
        "name": "items-per-event-over-sequences",
        "file": EXPORT,
        "find": '            "items_per_event": ratio(rows, m["totals"]["events"]),',
        "replace": '            "items_per_event": ratio(rows, m["totals"]["sequences"]),',
        "expected_matches": 1,
        "what": "divides the item occurrences by the sequences instead of the events",
    },
    {
        "name": "initial-part-counted-as-an-increment",
        "file": EXPORT,
        "find": "    increments = parts[1:]",
        "replace": "    increments = parts",
        "expected_matches": 1,
        "what": "counts the initial part among the increments when reading their sizes",
    },
    {
        "name": "repeated-item-keeps-the-last-quantity",
        "file": SOURCES,
        "find": "                    quantities[item] = quantities.get(item, 0) + quantity",
        "replace": "                    quantities[item] = quantity",
        "expected_matches": 1,
        "what": "keeps only the last line's quantity of an item repeated in one event, losing utility",
    },
    {
        "name": "repeated-item-not-counted",
        "file": SOURCES,
        "find": '                        drops["repeated item in an event, quantities summed"] += 1',
        "replace": "                        pass",
        "expected_matches": 1,
        "what": "merges repeated items without counting them in the build's drops",
    },
    {
        "name": "days-sorted-as-text",
        "file": SOURCES,
        "find": "        trips = sorted(by_customer[customer], key=lambda t: t[0])",
        "replace": "        trips = sorted(by_customer[customer], key=lambda t: f'{t[0].month}/{t[0].day}/{t[0].year}')",
        "expected_matches": 1,
        "what": "orders a customer's days by their text as the log writes it, so 11/10 comes before 11/9",
    },
    {
        "name": "release-bytes-not-compared",
        "file": SOURCES,
        "find": '        if pathlib.Path(path).read_bytes() != text.encode("utf-8"):',
        "replace": "        if False:",
        "expected_matches": 1,
        "what": "trusts the log's days without checking that the log rebuilds the released files",
    },
    {
        "name": "zero-profit-not-raised",
        "file": SOURCES,
        "find": "    profit = {code: max(1, value) for code, value in rounded.items()}",
        "replace": "    profit = {code: max(0, value) for code, value in rounded.items()}",
        "expected_matches": 1,
        "what": "drops the release's rule that a profit is at least 1",
    },
    {
        "name": "release-order-kept",
        "file": SOURCES,
        "find": "    keyed.sort(key=lambda k: (k[0], k[1]))",
        "replace": "    pass",
        "expected_matches": 1,
        "what": "keeps the release's sequence order instead of the order of first purchase",
    },
    {
        "name": "day-origin-shifted",
        "file": SOURCES,
        "find": "            keyed.append(((date - first).days, line, event.items))",
        "replace": "            keyed.append(((date - first).days + 1, line, event.items))",
        "expected_matches": 1,
        "what": "counts days from the day before the first date of the log",
    },
    {
        "name": "subset-by-first-purchase",
        "file": SOURCES,
        "find": "    chosen = set(hash_order(codes)[:n])",
        "replace": "    chosen = {s.customer for s in database[:n]}",
        "expected_matches": 1,
        "what": "takes the first n customers to buy instead of the first n of the hash order",
    },
    {
        "name": "subset-by-release-line",
        "file": SOURCES,
        "find": "    chosen = set(hash_order(codes)[:n])",
        "replace": "    chosen = {f'S{i}' for i in range(1, n + 1)}",
        "expected_matches": 1,
        "what": "takes the first n release lines, the oldest customer codes",
    },
    {
        "name": "subset-reordered-by-hash",
        "file": SOURCES,
        "find": "    subset = [s for s in database if s.customer in chosen]",
        "replace": "    subset = [s for c in hash_order(codes)[:n] for s in database if s.customer == c]",
        "expected_matches": 1,
        "what": "puts the chosen customers in hash order instead of keeping the line order of the release",
    },
    {
        "name": "hash-of-the-sequence-id",
        "file": SOURCES,
        "find": "    return sorted(codes, key=lambda s: code_digest(codes[s]))",
        "replace": "    return sorted(codes, key=lambda s: code_digest(s))",
        "expected_matches": 1,
        "what": "hashes the sequence id S<line> instead of the customer code",
    },
    {
        "name": "subset-last-period-ignored",
        "file": PROTOCOLS,
        "find": "    if last is None:\n        last = max(e.week for s in database for e in s.events)",
        "replace": "    if True:\n        last = max(e.week for s in database for e in s.events)",
        "expected_matches": 1,
        "what": "ends a subset at its own last day, so its trailing empty increments disappear",
    },
    {
        "name": "empty-increments-dropped",
        "file": PROTOCOLS,
        "find": "        part.sort(key=lambda row: row[1].timestamp)\n    return parts",
        "replace": "        part.sort(key=lambda row: row[1].timestamp)\n    return [parts[0]] + [p for p in parts[1:] if p]",
        "expected_matches": 1,
        "what": "merges away the days without events instead of keeping them as empty increments",
    },
    {
        "name": "periods-counted-from-zero",
        "file": PROTOCOLS,
        "find": "    return min(e.week for s in database for e in s.events)",
        "replace": "    return 0",
        "expected_matches": 1,
        "what": "starts every range of periods at 0, so weeks numbered from 1 gain a week that does not exist",
    },
    {
        "name": "rebuilt-only-ignores-an-extra-rebuilt-split",
        "file": "datasets/compare_manifests.py",
        "find": "    only = sorted((set(a) ^ set(b)) - set(not_rebuilt))",
        "replace": "    only = sorted(set(a) & set(b) & set(not_rebuilt))",
        "expected_matches": 1,
        "what": "a rebuilt split the repository does not hold passes the comparison",
    },
    {
        "name": "rebuilt-only-skips-the-parts",
        "file": "datasets/compare_manifests.py",
        "find": "                if px[key] != py[key]:",
        "replace": "                if rebuilt_only is None and px[key] != py[key]:",
        "expected_matches": 1,
        "what": "the parts of two builds are never compared",
    },
]


def run_unit_tests():
    process = subprocess.run([sys.executable, "-m", "unittest", "batching.test_batching", "test_export_numbers",
                              "test_compare_manifests", "-v"],
                             cwd="datasets", capture_output=True, text=True,
                             env=dict(os.environ, PYTHONDONTWRITEBYTECODE="1"))
    return process.returncode, process.stdout + process.stderr


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--report-dir", default="results-invariant/dataset-fault-injection",
                        help="directory the report is written under")
    args = parser.parse_args()
    return fault_injection.verify(INJECTIONS, "datasets: python3 -m unittest batching.test_batching test_export_numbers",
                                  args.report_dir, __file__, runner=run_unit_tests)


if __name__ == "__main__":
    sys.exit(main())

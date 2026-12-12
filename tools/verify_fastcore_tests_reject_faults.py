#!/usr/bin/env python3
# SPDX-License-Identifier: MIT
"""Check that the test suite REJECTS wrong implementations of the fast core.

Each fault below breaks one thing the fast core must get right, and the whole
suite must fail for each of them:

* a candidate is cut when its bound EQUALS the threshold, which loses a
  pattern that ties with the k-th one;
* a candidate cut for its sequence-weighted utility gets no record;
* a pattern is accepted without its regularity being tested;
* the co-occurrence scan stops one entry early, dropping an extension whose
  pair value reaches the threshold (stopping one entry LATE would only add
  work and could not make a result wrong);
* a node whose children are all cut by the node condition gets no record.

Not injected, on purpose: recording the look-ahead bound of a cut candidate
instead of its PEU value. It was tried, also on data where every kind of cut
happens, and nothing failed; the reason is that it is not an observable fault. A descendant worth more than the
look-ahead bound must hold an item outside the look-ahead set; that item
also gives a SIBLING extension under the same parent, which is cut for its
sequence-weighted utility or its co-occurrence value and recorded with a
value at least the descendant's utility; and records keep the largest value
per parent. The PEU value is recorded anyway, because that argument depends
on records being kept per parent and the PEU value does not.

The engine -- landing checks, restoring the sources, the report -- lives in
fault_injection.py.

Usage:
    python3 tools/verify_fastcore_tests_reject_faults.py [--report-dir DIR]

Run it from the repository root (the directory holding pom.xml).
"""

import argparse
import pathlib
import sys

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import fault_injection  # noqa: E402

CORE = "src/main/java/irhuspminer/fastcore/FastTopKMiner.java"
TEST_SELECTOR = None  # the whole suite

INJECTIONS = [
    {
        "name": "cut-when-bound-equals-threshold",
        "file": CORE,
        "find": "            if (bound < theta) {",
        "replace": "            if (bound <= theta) {",
        "expected_matches": 1,
        "what": "cuts a candidate whose bound equals the threshold",
    },
    {
        "name": "swu-cut-not-recorded",
        "file": CORE,
        "find": "                recordCut(node, swu[it]);\n",
        "replace": "",
        "expected_matches": 1,
        "what": "cuts a candidate for its sequence-weighted utility without recording it",
    },
    {
        "name": "accept-without-regularity",
        "file": CORE,
        "find": "        boolean regular = maxPeriod <= maxReg;",
        "replace": "        boolean regular = true;",
        "expected_matches": 1,
        "what": "treats every projected pattern as regular",
    },
    {
        "name": "eucs-stops-one-entry-early",
        "file": CORE,
        "find": "                if (adjUtil[j] < theta) {",
        "replace": "                if (adjUtil[j] < theta || (j + 1 < start[lastItem + 1] && adjUtil[j + 1] < theta)) {",
        "expected_matches": 1,
        "what": "stops the co-occurrence scan at the last entry that still reaches the threshold",
    },
    {
        "name": "node-condition-cut-not-recorded",
        "file": CORE,
        "find": "            recordCut(child, nodeBound); // covers every child of this node\n",
        "replace": "",
        "expected_matches": 1,
        "what": "cuts every child of a tracked node by the node condition without recording it",
    },
]


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--report-dir", default="results-invariant/fastcore-fault-injection",
                        help="directory the report is written under")
    args = parser.parse_args()
    return fault_injection.verify(INJECTIONS, TEST_SELECTOR, args.report_dir, __file__)


if __name__ == "__main__":
    sys.exit(main())

#!/usr/bin/env python3
# SPDX-License-Identifier: MIT
"""Check that the test suite REJECTS wrong implementations of the incremental miner.

Each fault below removes one part of what keeps incremental mining exact when
the top-k threshold falls between two growth rounds, and the whole suite must
fail for each of them:

* the pruning floor goes back to the previous round's threshold, which is what
  the miner did before it knew the threshold can fall;
* the re-expansion step is skipped, so a pattern cut on its bound in an
  earlier round and not touched since is never looked at again;
* a tracked node cut on its bound in this round is not recorded, so the
  record that would let a later round find it again is missing.

A fourth fault is not about correctness but about the work counters: the
visits made by the test whether the update touched a pattern stop being
counted. The counters are checked against hand-worked values, and this shows
that check can fail.

The engine -- landing checks, restoring the sources, the report -- is shared
with the rule tool and lives in fault_injection.py.

Usage:
    python3 tools/verify_miner_tests_reject_faults.py [--report-dir DIR]

Run it from the repository root (the directory holding pom.xml).
"""

import argparse
import pathlib
import sys

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import fault_injection  # noqa: E402

MAIN = "src/main/java/irhuspminer"
TEST_SELECTOR = None  # the whole suite: the rule tests depend on the incremental miner too

INJECTIONS = [
    {
        "name": "floor-back-to-previous-threshold",
        "file": f"{MAIN}/IrhuspMinerIncremental.java",
        "find": "        double tsuFloor = safeFloor(refreshed.values());",
        "replace": "        double tsuFloor = prior.getThetaFinal();",
        "expected_matches": 1,
        "what": "prunes against the previous round's final threshold instead of the safe floor",
    },
    {
        "name": "reexpansion-step-skipped",
        "file": f"{MAIN}/IrhuspMinerIncremental.java",
        "find": "        for (Map.Entry<Pattern, Double> entry : prior.getPrunedMax().entrySet()) {",
        "replace": "        for (Map.Entry<Pattern, Double> entry : Map.<Pattern, Double>of().entrySet()) {",
        "expected_matches": 1,
        "what": "ignores the previous round's pruned-branch records: nothing is re-expanded or carried",
    },
    {
        "name": "tracked-node-cut-not-recorded",
        "file": f"{MAIN}/IrhuspMinerIncremental.java",
        "find": "            IrhuspMinerStatic.recordPrunedBranch(prunedMax, parent, node.getTsuSD());\n",
        "replace": "",
        "expected_matches": 1,
        "what": "cuts a tracked node on its bound without recording that bound under its parent",
    },
    {
        "name": "touched-test-visits-not-counted",
        "file": f"{MAIN}/IrhuspMinerIncremental.java",
        "find": "            counters.countSequenceScan(true);\n",
        "replace": "",
        "expected_matches": 1,
        "what": "the test whether the update touched a pattern stops counting its sequence visits",
    },
]


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--report-dir", default="results-invariant/miner-fault-injection",
                        help="directory the report is written under")
    args = parser.parse_args()
    return fault_injection.verify(INJECTIONS, TEST_SELECTOR, args.report_dir, __file__)


if __name__ == "__main__":
    sys.exit(main())

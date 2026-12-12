#!/usr/bin/env python3
# SPDX-License-Identifier: MIT
"""Check that the rule test suite REJECTS wrong implementations.

A test suite that has never caught anything has not established anything. This
tool injects a known fault into the rule sources one at a time, runs the rule
tests, and requires the suite to fail. An injection that the suite lets pass is
reported as a hole in the suite, and the tool exits non-zero.

The engine -- landing checks, restoring the sources, the report -- is shared
with the miner's tool and lives in fault_injection.py; this file holds only the
faults that belong to the rule part.

Usage:
    python3 tools/verify_rule_tests_reject_faults.py [--report-dir DIR]

Run it from the repository root (the directory holding pom.xml).
"""

import argparse
import pathlib
import sys

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import fault_injection  # noqa: E402

MAIN = "src/main/java/irhusprule"
TEST_SELECTOR = "IrhuspRuleIncrementalDifferentialTest,RuleMeasuresGroundTruthTest,RuleModelInvariantTest,RuleFilterTest"

INJECTIONS = [
    {
        "name": "consequent-double-counting",
        "file": f"{MAIN}/IrhuspRuleIncremental.java",
        "find": """            QSequence previous = oldDb.get(customerId);
            if (previous != null && SequenceUtility.occursIn(consequent, previous)) {
                counters.countLdbSequenceAlreadyContainingConsequent();
                continue;
            }
            newOccurrences++;""",
        "replace": """            QSequence previous = oldDb.get(customerId);
            if (previous != null && SequenceUtility.occursIn(consequent, previous)) {
                counters.countLdbSequenceAlreadyContainingConsequent();
            }
            newOccurrences++;""",
        "expected_matches": 1,
        "what": "counts every extended sequence containing the consequent, so a sequence "
                "that already contained it is counted a second time",
    },
    {
        "name": "consequent-never-updated",
        "file": f"{MAIN}/IrhuspRuleIncremental.java",
        "find": "                    occConsequent = prior.occConsequent() + newOccurrences;",
        "replace": "                    occConsequent = prior.occConsequent();",
        "expected_matches": 1,
        "what": "reuses the previous consequent count without adding the new occurrences",
    },
    {
        "name": "split-point-off-by-one",
        "file": f"{MAIN}/SequentialRule.java",
        "find": "        return subPattern(source, 0, splitPoint);",
        "replace": "        return subPattern(source, 0, Math.max(1, splitPoint - 1));",
        "expected_matches": 1,
        "what": "cuts the antecedent one itemset short",
    },
    {
        "name": "conviction-loses-the-infinite-case",
        "file": f"{MAIN}/SequentialRule.java",
        "find": "            return consequentEverywhere ? Double.NaN : Double.POSITIVE_INFINITY;",
        "replace": "            return consequentEverywhere ? Double.NaN : 0.0;",
        "expected_matches": 1,
        "what": "reports a perfect rule as conviction zero instead of infinity",
    },
    {
        "name": "antecedent-count-read-from-the-source-pattern",
        "file": f"{MAIN}/IrhuspRuleMiner.java",
        "find": "            counters.countAntecedentTreeLookup();\n            return node.getRegularity().occurrences().size();",
        "replace": "            counters.countAntecedentTreeLookup();\n            return node.getRegularity().occurrences().size() + 1;",
        "expected_matches": 1,
        "what": "inflates the antecedent occurrence count by one",
    },
]


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--report-dir", default="results-invariant/rule-fault-injection",
                        help="directory the report is written under")
    args = parser.parse_args()
    return fault_injection.verify(INJECTIONS, TEST_SELECTOR, args.report_dir, __file__)


if __name__ == "__main__":
    sys.exit(main())

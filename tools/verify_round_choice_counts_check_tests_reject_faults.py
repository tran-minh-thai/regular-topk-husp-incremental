#!/usr/bin/env python3
# SPDX-License-Identifier: MIT
"""Check that the tests of tools/round_choice_counts_check.py REJECT wrong implementations.

Each fault below is injected into the tool one at a time; its tests (tools/test_round_choice_counts_check.py) are run, and they
must fail. The engine is shared and lives in fault_injection.py, with the Python tests as runner.

Usage, from the repository root (the directory holding pom.xml):
    python3 tools/verify_round_choice_counts_check_tests_reject_faults.py [--report-dir DIR]
"""

import argparse
import os
import pathlib
import subprocess
import sys

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import fault_injection  # noqa: E402

TOOL = "tools/round_choice_counts_check.py"

INJECTIONS = [
    {
        "name": "mined-rounds-not-checked",
        "file": TOOL,
        "find": "        if a[\"remined\"] != \"no\" and a[\"round\"] != \"0\":",
        "replace": "        if False:",
        "expected_matches": 1,
        "what": "never reports a round the arm mined from scratch",
    },
    {
        "name": "round-count-not-checked",
        "file": TOOL,
        "find": "    if len(arm_rows) != len(t3_rows):",
        "replace": "    if False:",
        "expected_matches": 1,
        "what": "compares only the rounds both files share, so a missing round passes",
    },
    {
        "name": "reads-not-compared",
        "file": TOOL,
        "find": "\"true_drop_t1\", \"sequence_visits\", \"ldb_visits\",",
        "replace": "\"true_drop_t1\", \"ldb_visits\",",
        "expected_matches": 1,
        "what": "leaves the total sequence reads out of the comparison",
    },
]


def run_unit_tests():
    process = subprocess.run([sys.executable, "-m", "unittest", "test_round_choice_counts_check", "-v"],
                             capture_output=True, text=True, cwd="tools",
                             env=dict(os.environ, PYTHONDONTWRITEBYTECODE="1"))
    return process.returncode, process.stdout + process.stderr


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--report-dir", default="results-invariant/round-choice-counts-check-fault-injection",
                        help="directory the report is written under")
    args = parser.parse_args()
    return fault_injection.verify(INJECTIONS, "tools: python3 -m unittest test_round_choice_counts_check",
                                  args.report_dir, __file__, runner=run_unit_tests)


if __name__ == "__main__":
    sys.exit(main())

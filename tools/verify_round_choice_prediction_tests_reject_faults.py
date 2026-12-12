#!/usr/bin/env python3
# SPDX-License-Identifier: MIT
"""Check that the tests of tools/round_choice_prediction.py REJECT wrong implementations.

Each fault below is injected into the tool one at a time; its tests (tools/test_round_choice_prediction.py) are run, and they
must fail. The engine is shared and lives in fault_injection.py, with the Python tests as runner.

Usage, from the repository root (the directory holding pom.xml):
    python3 tools/verify_round_choice_prediction_tests_reject_faults.py [--report-dir DIR]
"""

import argparse
import os
import pathlib
import subprocess
import sys

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import fault_injection  # noqa: E402

TOOL = "tools/round_choice_prediction.py"

INJECTIONS = [
    {
        "name": "unscaled-full-mining",
        "file": TOOL,
        "find": "        dearer = last_update >= 0 and kappa * last_update > last_scratch * sequences[r] / last_n",
        "replace": "        dearer = last_update >= 0 and kappa * last_update > last_scratch",
        "expected_matches": 1,
        "what": "does not scale the last full mining to the grown number of sequences",
    },
    {
        "name": "kappa-ignored",
        "file": TOOL,
        "find": "        dearer = last_update >= 0 and kappa * last_update > last_scratch * sequences[r] / last_n",
        "replace": "        dearer = last_update >= 0 and last_update > last_scratch * sequences[r] / last_n",
        "expected_matches": 1,
        "what": "compares the reads without the cost ratio",
    },
    {
        "name": "scratch-not-refreshed",
        "file": TOOL,
        "find": "            last_scratch, last_n = remine_reads[r], sequences[r]",
        "replace": "            pass",
        "expected_matches": 1,
        "what": "keeps the first mining as the last full mining after mining a round again",
    },
    {
        "name": "first-round-may-mine",
        "file": TOOL,
        "find": "    last_update, last_scratch, last_n = -1, initial_reads, initial_sequences",
        "replace": "    last_update, last_scratch, last_n = initial_reads, initial_reads, initial_sequences",
        "expected_matches": 1,
        "what": "lets the first round after the initial mining mine from scratch",
    },
]


def run_unit_tests():
    process = subprocess.run([sys.executable, "-m", "unittest", "test_round_choice_prediction", "-v"],
                             capture_output=True, text=True, cwd="tools",
                             env=dict(os.environ, PYTHONDONTWRITEBYTECODE="1"))
    return process.returncode, process.stdout + process.stderr


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--report-dir", default="results-invariant/round-choice-prediction-tool-fault-injection",
                        help="directory the report is written under")
    args = parser.parse_args()
    return fault_injection.verify(INJECTIONS, "tools: python3 -m unittest test_round_choice_prediction",
                                  args.report_dir, __file__, runner=run_unit_tests)


if __name__ == "__main__":
    sys.exit(main())

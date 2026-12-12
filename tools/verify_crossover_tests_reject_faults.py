#!/usr/bin/env python3
# SPDX-License-Identifier: MIT
"""Check that the tests of tools/crossover.py REJECT wrong implementations.

Each fault is injected into tools/crossover.py one at a time, tools/test_crossover.py is run, and it must
fail. The engine is shared and lives in fault_injection.py, with the Python tests as runner.

Usage, from the repository root (the directory holding pom.xml):
    python3 tools/verify_crossover_tests_reject_faults.py [--report-dir DIR]
"""

import argparse
import os
import pathlib
import subprocess
import sys

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import fault_injection  # noqa: E402

TOOL = "tools/crossover.py"

INJECTIONS = [
    {
        "name": "ratio-inverted",
        "file": TOOL,
        "find": "        out.append((r, f, t3[r], t1[r], t1[r] / t3[r]))",
        "replace": "        out.append((r, f, t3[r], t1[r], t3[r] / t1[r]))",
        "expected_matches": 1,
        "what": "takes the ratio as T3 over T1, so a faster update reads as a slower one",
    },
    {
        "name": "fraction-over-the-previous-round-sequences",
        "file": TOOL,
        "find": "        sequences = int(rows3[r][\"sequences\"])",
        "replace": "        sequences = int(rows3[r - 1][\"sequences\"])",
        "expected_matches": 1,
        "what": "divides the touched sequences by the number of sequences before the batch",
    },
    {
        "name": "bins-counted-whatever-their-size",
        "file": TOOL,
        "find": "    counted = sorted(i for i, v in groups.items() if len(v) >= MIN_ROUNDS)",
        "replace": "    counted = sorted(groups)",
        "expected_matches": 1,
        "what": "lets a bin of one or two rounds decide the crossover",
    },
    {
        "name": "crossover-without-every-bin-above",
        "file": TOOL,
        "find": "        if all(medians[j] < 1 for j in counted[pos:]):",
        "replace": "        if medians[i] < 1:",
        "expected_matches": 1,
        "what": "takes the first bin where mining is faster even when updating is faster again above it",
    },
]


def run_unit_tests():
    process = subprocess.run([sys.executable, "-m", "unittest", "test_crossover", "-v"], capture_output=True, text=True,
                             cwd="tools", env=dict(os.environ, PYTHONDONTWRITEBYTECODE="1"))
    return process.returncode, process.stdout + process.stderr


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--report-dir", default="results-invariant/crossover-tool-fault-injection",
                        help="directory the report is written under")
    args = parser.parse_args()
    return fault_injection.verify(INJECTIONS, "tools: python3 -m unittest test_crossover", args.report_dir, __file__,
                                  runner=run_unit_tests)


if __name__ == "__main__":
    sys.exit(main())

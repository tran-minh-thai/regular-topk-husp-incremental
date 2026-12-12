#!/usr/bin/env python3
# SPDX-License-Identifier: MIT
"""Check that the tests of tools/read_cost.py REJECT wrong implementations.

Each fault below is injected into the tool one at a time; its tests (tools/test_read_cost.py) are run, and they
must fail. The engine is shared and lives in fault_injection.py, with the Python tests as runner.

Usage, from the repository root (the directory holding pom.xml):
    python3 tools/verify_read_cost_tests_reject_faults.py [--report-dir DIR]
"""

import argparse
import os
import pathlib
import subprocess
import sys

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import fault_injection  # noqa: E402

TOOL = "tools/read_cost.py"

INJECTIONS = [
    {
        "name": "initial-mining-fitted",
        "file": TOOL,
        "find": "        if rnd >= 1 and r[\"status\"] == \"OK\" and rnd in times:",
        "replace": "        if r[\"status\"] == \"OK\" and rnd in times:",
        "expected_matches": 1,
        "what": "fits the initial mining together with the updates",
    },
    {
        "name": "unfinished-round-fitted",
        "file": TOOL,
        "find": "        if rnd >= 1 and r[\"status\"] == \"OK\" and rnd in times:",
        "replace": "        if rnd >= 1 and rnd in times:",
        "expected_matches": 1,
        "what": "fits a round the invariant file marks as not finished",
    },
    {
        "name": "mean-instead-of-median",
        "file": TOOL,
        "find": "            out.append((rnd, int(r[\"sequence_visits\"]), statistics.median(times[rnd]), int(r[\"ldb_visits\"]),",
        "replace": "            out.append((rnd, int(r[\"sequence_visits\"]), statistics.mean(times[rnd]), int(r[\"ldb_visits\"]),",
        "expected_matches": 1,
        "what": "takes the mean of the repetitions as a round's time",
    },
    {
        "name": "line-through-two-points",
        "file": TOOL,
        "find": "    if len(points) < 3:\n        return None",
        "replace": "    if len(points) < 2:\n        return None",
        "expected_matches": 1,
        "what": "fits a line through two rounds",
    },
    {
        "name": "ratios-over-all-rounds",
        "file": TOOL,
        "find": "    common = sorted({p[0] for p in t3_points} & {p[0] for p in remine_points})",
        "replace": "    common = sorted({p[0] for p in t3_points} | {p[0] for p in remine_points})\n"
                   "    common = [c for c in common if c in {p[0] for p in t3_points}]",
        "expected_matches": 1,
        "what": "sums T3's rounds even where remine did not finish, so the sums cover different batches",
    },
    {
        "name": "slope-ratio-inverted",
        "file": TOOL,
        "find": "f\"{t3_line[0] / remine_line[0]:.3f}\"",
        "replace": "f\"{remine_line[0] / t3_line[0]:.3f}\"",
        "expected_matches": 1,
        "what": "writes remine over T3 under the name T3 over remine",
    },
    {
        "name": "kinds-of-reads-swapped",
        "file": TOOL,
        "find": "    xs = [(1.0, p[3] / 1e6, p[4] / 1e6) for p in points]",
        "replace": "    xs = [(1.0, p[4] / 1e6, p[3] / 1e6) for p in points]",
        "expected_matches": 1,
        "what": "fits the unchanged reads under the name of the touched ones",
    },
    {
        "name": "plane-through-three-rounds",
        "file": TOOL,
        "find": "    if len(points) < 4:\n        return None\n    xs",
        "replace": "    if len(points) < 3:\n        return None\n    xs",
        "expected_matches": 1,
        "what": "fits three parameters through three rounds, which any three rounds satisfy exactly",
    },
]


def run_unit_tests():
    process = subprocess.run([sys.executable, "-m", "unittest", "test_read_cost", "-v"],
                             capture_output=True, text=True, cwd="tools",
                             env=dict(os.environ, PYTHONDONTWRITEBYTECODE="1"))
    return process.returncode, process.stdout + process.stderr


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--report-dir", default="results-invariant/read-cost-tool-fault-injection",
                        help="directory the report is written under")
    args = parser.parse_args()
    return fault_injection.verify(INJECTIONS, "tools: python3 -m unittest test_read_cost",
                                  args.report_dir, __file__, runner=run_unit_tests)


if __name__ == "__main__":
    sys.exit(main())

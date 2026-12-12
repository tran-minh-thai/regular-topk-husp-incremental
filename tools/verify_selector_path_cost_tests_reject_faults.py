#!/usr/bin/env python3
# SPDX-License-Identifier: MIT
"""Check that the tests of tools/selector_path_cost.py REJECT wrong implementations.

Each fault below is injected into the tool one at a time; its tests (tools/test_selector_path_cost.py) are run, and they
must fail. The engine is shared and lives in fault_injection.py, with the Python tests as runner.

Usage, from the repository root (the directory holding pom.xml):
    python3 tools/verify_selector_path_cost_tests_reject_faults.py [--report-dir DIR]
"""

import argparse
import os
import pathlib
import subprocess
import sys

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import fault_injection  # noqa: E402

TOOL = "tools/selector_path_cost.py"

INJECTIONS = [
    {
        "name": "touched-reads-left-out",
        "file": TOOL,
        "find": "        reads = sum(int(d[\"path_unchanged_reads\"]) + int(d[\"path_touched_reads\"]) for d in taken)",
        "replace": "        reads = sum(int(d[\"path_unchanged_reads\"]) for d in taken)",
        "expected_matches": 1,
        "what": "divides the time of a path by its unchanged reads only",
    },
    {
        "name": "ratio-inverted",
        "file": TOOL,
        "find": "f\"{float(b) / float(a):.4f}\"",
        "replace": "f\"{float(a) / float(b):.4f}\"",
        "expected_matches": 1,
        "what": "writes re-expansion over per candidate under the name per candidate over re-expansion",
    },
    {
        "name": "paths-swapped",
        "file": TOOL,
        "find": "PATHS = ((\"reexpand\", \"true\"), (\"per_candidate\", \"false\"))",
        "replace": "PATHS = ((\"reexpand\", \"false\"), (\"per_candidate\", \"true\"))",
        "expected_matches": 1,
        "what": "files the decisions under the other path",
    },
    {
        "name": "mean-over-runs",
        "file": TOOL,
        "find": "    out[\"ratio_median\"] = f\"{statistics.median(ratio):.4f}\" if ratio else \"\"",
        "replace": "    out[\"ratio_median\"] = f\"{statistics.mean(ratio):.4f}\" if ratio else \"\"",
        "expected_matches": 1,
        "what": "takes the mean of the runs under the name median",
    },
    {
        "name": "empty-values-read-as-zero",
        "file": TOOL,
        "find": "        return [float(r[key]) for r in rows if r[key] != \"\"]",
        "replace": "        return [float(r[key] or 0) for r in rows]",
        "expected_matches": 1,
        "what": "reads a path no decision took as a time of zero",
    },
    {
        "name": "marginal-from-unchanged-reads-only",
        "file": TOOL,
        "find": "        x = [int(d[\"path_unchanged_reads\"]) + int(d[\"path_touched_reads\"]) for d in taken]",
        "replace": "        x = [int(d[\"path_unchanged_reads\"]) for d in taken]",
        "expected_matches": 1,
        "what": "fits the time of a path on its unchanged reads only",
    },
    {
        "name": "marginal-ratio-inverted",
        "file": TOOL,
        "find": "f\"{float(mb) / float(ma):.4f}\"",
        "replace": "f\"{float(ma) / float(mb):.4f}\"",
        "expected_matches": 1,
        "what": "writes the marginal ratio upside down",
    },
]


def run_unit_tests():
    process = subprocess.run([sys.executable, "-m", "unittest", "test_selector_path_cost", "-v"],
                             capture_output=True, text=True, cwd="tools",
                             env=dict(os.environ, PYTHONDONTWRITEBYTECODE="1"))
    return process.returncode, process.stdout + process.stderr


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--report-dir", default="results-invariant/selector-path-cost-tool-fault-injection",
                        help="directory the report is written under")
    args = parser.parse_args()
    return fault_injection.verify(INJECTIONS, "tools: python3 -m unittest test_selector_path_cost",
                                  args.report_dir, __file__, runner=run_unit_tests)


if __name__ == "__main__":
    sys.exit(main())

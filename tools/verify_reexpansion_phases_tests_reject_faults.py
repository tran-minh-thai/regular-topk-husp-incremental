#!/usr/bin/env python3
# SPDX-License-Identifier: MIT
"""Check that the tests of tools/reexpansion_phases.py REJECT wrong implementations.

Each fault below is injected into the tool one at a time; its tests (tools/test_reexpansion_phases.py) are run, and they
must fail. The engine is shared and lives in fault_injection.py, with the Python tests as runner.

Usage, from the repository root (the directory holding pom.xml):
    python3 tools/verify_reexpansion_phases_tests_reject_faults.py [--report-dir DIR]
"""

import argparse
import os
import pathlib
import subprocess
import sys

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import fault_injection  # noqa: E402

TOOL = "tools/reexpansion_phases.py"

INJECTIONS = [
    {
        "name": "every-decision-counted",
        "file": TOOL,
        "find": "    taken = [d for d in decisions if d[\"reexpand\"] == \"true\" and int(d[\"path_ns\"]) >= 0]",
        "replace": "    taken = [d for d in decisions if int(d[\"path_ns\"]) >= 0]",
        "expected_matches": 1,
        "what": "counts the decisions that read the candidates as re-expansions",
    },
    {
        "name": "outside-share-dropped",
        "file": TOOL,
        "find": "        inside += ns\n",
        "replace": "",
        "expected_matches": 1,
        "what": "reports the whole path as outside the phases",
    },
    {
        "name": "mean-over-runs",
        "file": TOOL,
        "find": "        out[f\"{key}_median\"] = f\"{statistics.median(v):.4f}\" if v else \"\"",
        "replace": "        out[f\"{key}_median\"] = f\"{statistics.mean(v):.4f}\" if v else \"\"",
        "expected_matches": 1,
        "what": "takes the mean of the runs under the name median",
    },
    {
        "name": "created-nodes-summed",
        "file": TOOL,
        "find": "    out[\"nodes_created_max\"] = max(r[\"nodes_created\"] for r in rows)",
        "replace": "    out[\"nodes_created_max\"] = sum(r[\"nodes_created\"] for r in rows)",
        "expected_matches": 1,
        "what": "sums the created nodes of the runs under the name largest",
    },
]


def run_unit_tests():
    process = subprocess.run([sys.executable, "-m", "unittest", "test_reexpansion_phases", "-v"],
                             capture_output=True, text=True, cwd="tools",
                             env=dict(os.environ, PYTHONDONTWRITEBYTECODE="1"))
    return process.returncode, process.stdout + process.stderr


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--report-dir", default="results-invariant/reexpansion-phases-tool-fault-injection",
                        help="directory the report is written under")
    args = parser.parse_args()
    return fault_injection.verify(INJECTIONS, "tools: python3 -m unittest test_reexpansion_phases",
                                  args.report_dir, __file__, runner=run_unit_tests)


if __name__ == "__main__":
    sys.exit(main())

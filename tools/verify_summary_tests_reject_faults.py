#!/usr/bin/env python3
# SPDX-License-Identifier: MIT
"""Check that the tests of tools/summarize_campaign.py REJECT wrong implementations.

Each fault below is injected into the tool one at a time; its tests (tools/test_summarize_campaign.py) are run, and
they must fail. The engine is shared and lives in fault_injection.py, with the Python tests as
runner.

Usage, from the repository root (the directory holding pom.xml):
    python3 tools/verify_summary_tests_reject_faults.py [--report-dir DIR]
"""

import argparse
import os
import pathlib
import subprocess
import sys

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import fault_injection  # noqa: E402

TOOL = "tools/summarize_campaign.py"

INJECTIONS = [
    {
        "name": "unfinished-repetition-summed",
        "file": TOOL,
        "find": "        if {int(r[\"round\"]) for r in rows if r[\"status\"] == \"OK\"} != rounds_needed:\n            continue",
        "replace": "        if False:\n            continue",
        "expected_matches": 1,
        "what": "sums a repetition that did not finish, so an unfinished run reads as a fast one",
    },
    {
        "name": "mean-instead-of-median",
        "file": TOOL,
        "find": "        out[f\"{name}_median\"] = f\"{statistics.median(values):.3f}\" if values else \"\"",
        "replace": "        out[f\"{name}_median\"] = f\"{statistics.mean(values):.3f}\" if values else \"\"",
        "expected_matches": 1,
        "what": "reports the mean of the repetitions under the name median",
    },
    {
        "name": "round-zero-in-update-time",
        "file": TOOL,
        "find": "        updates.append(sum(float(r[\"round_ms\"]) for r in rows if int(r[\"round\"]) >= 1) / 1000.0)",
        "replace": "        updates.append(sum(float(r[\"round_ms\"]) for r in rows) / 1000.0)",
        "expected_matches": 1,
        "what": "counts the initial mining in the time of the updates",
    },
    {
        "name": "unmatched-rounds-counted-as-compared",
        "file": TOOL,
        "find": "    compared = [r for r in invariant_rows if r[\"match_t1\"] in (\"yes\", \"no\")]",
        "replace": "    compared = list(invariant_rows)",
        "expected_matches": 1,
        "what": "counts rounds never compared (the reference itself, unfinished rounds) as compared",
    },
    {
        "name": "unchanged-visits-of-unfinished-rounds",
        "file": TOOL,
        "find": "sum(int(r[\"ndb_visits\"]) for r in finished if int(r[\"round\"]) >= 1)",
        "replace": "sum(int(r[\"ndb_visits\"]) for r in invariant_rows if int(r[\"round\"]) >= 1)",
        "expected_matches": 1,
        "what": "adds the visits of an unfinished round",
    },
    {
        "name": "other-code-read",
        "file": TOOL,
        "find": "            other_code.append(record.name)\n            continue",
        "replace": "            other_code.append(record.name)",
        "expected_matches": 1,
        "what": "reads records made by code other than the campaign's",
    },
]


def run_unit_tests():
    process = subprocess.run([sys.executable, "-m", "unittest", "test_summarize_campaign", "-v"],
                             capture_output=True, text=True, cwd="tools",
                             env=dict(os.environ, PYTHONDONTWRITEBYTECODE="1"))
    return process.returncode, process.stdout + process.stderr


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--report-dir", default="results-invariant/summary-tool-fault-injection",
                        help="directory the report is written under")
    args = parser.parse_args()
    return fault_injection.verify(INJECTIONS, "tools: python3 -m unittest test_summarize_campaign",
                                  args.report_dir, __file__, runner=run_unit_tests)


if __name__ == "__main__":
    sys.exit(main())

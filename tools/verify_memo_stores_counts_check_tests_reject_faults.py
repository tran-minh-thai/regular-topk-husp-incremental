#!/usr/bin/env python3
# SPDX-License-Identifier: MIT
"""Check that the tests of tools/memo_stores_counts_check.py REJECT wrong implementations.

Each fault below is injected into the tool one at a time; its tests (tools/test_memo_stores_counts_check.py) are run, and they
must fail. The engine is shared and lives in fault_injection.py, with the Python tests as runner.

Usage, from the repository root (the directory holding pom.xml):
    python3 tools/verify_memo_stores_counts_check_tests_reject_faults.py [--report-dir DIR]
"""

import argparse
import os
import pathlib
import subprocess
import sys

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import fault_injection  # noqa: E402

TOOL = "tools/memo_stores_counts_check.py"

INJECTIONS = [
    {
        "name": "columns-not-compared",
        "file": TOOL,
        "find": "            if c not in IGNORED and a[c] != b[c]:",
        "replace": "            if False:",
        "expected_matches": 1,
        "what": "compares no column, so any two files of the same length agree",
    },
    {
        "name": "round-count-not-checked",
        "file": TOOL,
        "find": "    if len(a_rows) != len(b_rows):",
        "replace": "    if False:",
        "expected_matches": 1,
        "what": "compares only the rounds both files share, so a missing round passes",
    },
    {
        "name": "gate-counts-round-zero",
        "file": TOOL,
        "find": "        if int(r[\"round\"]) >= 1 and int(r[\"reexpanded_parents\"]) > 0:",
        "replace": "        if int(r[\"reexpanded_parents\"]) > 0:",
        "expected_matches": 1,
        "what": "takes round 0 as the gate round, so the closed rounds go uncompared",
    },
    {
        "name": "gate-round-left-out",
        "file": TOOL,
        "find": "        if upto is not None and int(a[\"round\"]) > upto:",
        "replace": "        if upto is not None and int(a[\"round\"]) >= upto:",
        "expected_matches": 1,
        "what": "leaves the gate round itself out, though the gate opens only after it",
    },
    {
        "name": "top-k-after-the-gate-not-checked",
        "file": TOOL,
        "find": "            if a[\"topk_digest\"] != b[\"topk_digest\"]:",
        "replace": "            if False:",
        "expected_matches": 1,
        "what": "lets the gated arm return another top-k once open",
    },
    {
        "name": "exactness-not-checked",
        "file": TOOL,
        "find": "    return [r[\"round\"] for r in rows if r[\"match_t1\"] not in (\"yes\", \"na\")]",
        "replace": "    return []",
        "expected_matches": 1,
        "what": "never reports a round that differs from mining from scratch",
    },
    {
        "name": "update-reads-include-round-zero",
        "file": TOOL,
        "find": "if int(r[\"round\"]) >= 1)",
        "replace": ")",
        "expected_matches": 1,
        "what": "counts the reads of the initial mining as update reads",
    },
]


def run_unit_tests():
    process = subprocess.run([sys.executable, "-m", "unittest", "test_memo_stores_counts_check", "-v"],
                             capture_output=True, text=True, cwd="tools",
                             env=dict(os.environ, PYTHONDONTWRITEBYTECODE="1"))
    return process.returncode, process.stdout + process.stderr


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--report-dir", default="results-invariant/memo-stores-counts-check-fault-injection",
                        help="directory the report is written under")
    args = parser.parse_args()
    return fault_injection.verify(INJECTIONS, "tools: python3 -m unittest test_memo_stores_counts_check",
                                  args.report_dir, __file__, runner=run_unit_tests)


if __name__ == "__main__":
    sys.exit(main())

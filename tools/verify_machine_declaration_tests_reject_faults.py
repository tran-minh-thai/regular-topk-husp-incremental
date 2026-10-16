#!/usr/bin/env python3
"""Check that the tests of tools/declare_measurement_machine.py REJECT wrong implementations.

Each fault below is injected into the tool one at a time, its tests (tools/test_declare_measurement_machine.py)
are run, and they must fail. The engine is shared and lives in fault_injection.py, with the Python tests as
runner.

Usage, from the repository root (the directory holding pom.xml):
    python3 tools/verify_machine_declaration_tests_reject_faults.py [--report-dir DIR]
"""

import argparse
import os
import pathlib
import subprocess
import sys

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import fault_injection  # noqa: E402

TOOL = "tools/declare_measurement_machine.py"

INJECTIONS = [
    {
        "name": "host-name-instead-of-host-id",
        "file": TOOL,
        "find": "    host = run_and_record.host_id()\n",
        "replace": "    host = platform.node()\n",
        "expected_matches": 1,
        "what": "declares the host name, which the recorder does not match, instead of its hash",
    },
    {
        "name": "another-machine-overwritten",
        "file": TOOL,
        "find": "    return False, (), (f\"{DECLARATION.as_posix()} declares {ids}",
        "replace": "    return True, (), (f\"{DECLARATION.as_posix()} declares {ids}",
        "expected_matches": 1,
        "what": "overwrites the declaration of another measurement machine",
    },
    {
        "name": "replaced-id-kept-as-a-host-id",
        "file": TOOL,
        "find": "        lines += [\"#   \" + line for line in previous_lines]",
        "replace": "        lines += [line for line in previous_lines]",
        "expected_matches": 1,
        "what": "keeps the replaced declaration as live lines, so the old machine stays admitted",
    },
    {
        "name": "linux-cores-counted-as-threads",
        "file": TOOL,
        "find": "    return model, (len(cores) or None), (logical or None)",
        "replace": "    return model, (logical or None), (logical or None)",
        "expected_matches": 1,
        "what": "reports logical processors as physical cores",
    },
    {
        "name": "meminfo-kibibytes-read-as-bytes",
        "file": TOOL,
        "find": "    return int(match.group(1)) * 1024 if match else None",
        "replace": "    return int(match.group(1)) if match else None",
        "expected_matches": 1,
        "what": "reads MemTotal, which is in kibibytes, as bytes",
    },
    {
        "name": "cim-type-line-read-as-the-header",
        "file": TOOL,
        "find": " and not line.startswith(\"#TYPE\")]",
        "replace": "]",
        "expected_matches": 1,
        "what": "takes the #TYPE line of Windows PowerShell 5.1 output as the CSV header",
    },
]


def run_unit_tests():
    process = subprocess.run([sys.executable, "-m", "unittest", "test_declare_measurement_machine", "-v"],
                             capture_output=True, text=True, cwd="tools",
                             env=dict(os.environ, PYTHONDONTWRITEBYTECODE="1"))
    return process.returncode, process.stdout + process.stderr


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--report-dir", default="results-invariant/machine-declaration-fault-injection",
                        help="directory the report is written under")
    args = parser.parse_args()
    return fault_injection.verify(INJECTIONS, "tools: python3 -m unittest test_declare_measurement_machine",
                                  args.report_dir, __file__, runner=run_unit_tests)


if __name__ == "__main__":
    sys.exit(main())

#!/usr/bin/env python3
# SPDX-License-Identifier: MIT
"""Check that the tests of tools/declare_measurement_machine.py REJECT wrong implementations.

Each fault below is injected one at a time, into the tool or into the part of tools/run_and_record.py that reads
its declaration; the tests (tools/test_declare_measurement_machine.py) are run, and they must fail. The engine is shared and lives in fault_injection.py, with the Python tests as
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
RECORDER = "tools/run_and_record.py"

INJECTIONS = [
    {
        "name": "host-name-instead-of-host-id",
        "file": TOOL,
        "find": "    host, detail = run_and_record.host_identity()\n",
        "replace": "    host, detail = platform.node(), \"host name\"\n",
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
    {
        "name": "host-id-from-the-host-name",
        "file": RECORDER,
        "find": "hashlib.sha256(identifier.strip().lower().encode())",
        "replace": "hashlib.sha256(platform.node().encode())",
        "expected_matches": 1,
        "what": "hashes the host name again, which macOS changes with the network",
    },
    {
        "name": "unreadable-identifier-falls-back-to-the-host-name",
        "file": RECORDER,
        "find": "    if source is None:\n        return None, identifier\n",
        "replace": "    if source is None:\n        source, identifier = \"host name\", platform.node()\n",
        "expected_matches": 1,
        "what": "silently uses the host name when the machine identifier cannot be read",
    },
    {
        "name": "old-form-id-admitted",
        "file": RECORDER,
        "find": "    if here not in declaration[\"host_ids\"]:\n",
        "replace": "    if here not in declaration[\"host_ids\"] and not declaration[\"legacy_ids\"]:\n",
        "expected_matches": 1,
        "what": "admits a declaration holding only a host id of the old form",
    },
    {
        "name": "java-vendor-not-locked",
        "file": RECORDER,
        "find": "    if current != locked:\n",
        "replace": "    if current[0] != locked[0]:\n",
        "expected_matches": 1,
        "what": "compares the Java runtime version but not the vendor",
    },
    {
        "name": "java-version-not-locked",
        "file": RECORDER,
        "find": "    if current != locked:\n",
        "replace": "    if current[1] != locked[1]:\n",
        "expected_matches": 1,
        "what": "compares the Java vendor but not the runtime version",
    },
    {
        "name": "unreadable-line-skipped",
        "file": RECORDER,
        "find": "            out[\"unreadable\"].append(f\"line {number}: {line}\")\n",
        "replace": "            pass\n",
        "expected_matches": 1,
        "what": "skips a declaration line it does not understand instead of refusing",
    },
    {
        "name": "second-java-value-overrides-the-first",
        "file": RECORDER,
        "find": "        elif separator and key in JAVA_LOCK_KEYS and value and out[key] is None:\n",
        "replace": "        elif separator and key in JAVA_LOCK_KEYS and value:\n",
        "expected_matches": 1,
        "what": "lets a second java.vendor or java.runtime.version line replace the first",
    },
    {
        "name": "java-lock-not-written",
        "file": TOOL,
        "find": "        f\"java.runtime.version: {value(facts.get('java_runtime_version'))}\",\n",
        "replace": "",
        "expected_matches": 1,
        "what": "writes the declaration without the locked Java runtime version",
    },
    {
        "name": "changed-java-runtime-refreshed",
        "file": TOOL,
        "find": "        if locked == tuple(runtime) or None in locked:\n",
        "replace": "        if True:\n",
        "expected_matches": 1,
        "what": "refreshes the declaration of this machine with another Java runtime, moving the lock",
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

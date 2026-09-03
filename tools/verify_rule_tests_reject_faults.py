#!/usr/bin/env python3
"""Check that the rule test suite REJECTS wrong implementations.

A test suite that has never caught anything has not established anything. This
tool injects a known fault into the rule sources one at a time, runs the rule
tests, and requires the suite to fail. An injection that the suite lets pass is
reported as a hole in the suite, and the tool exits non-zero.

Two failure modes of fault injection itself are guarded against:

* the injection may not land -- the pattern searched for may be absent, or may
  occur more than once so that the wrong occurrence is edited. The tool
  requires an exact expected number of matches before it writes anything, and
  reports the edited snippet.
* the sources may be left mutated if the run is interrupted. Originals are
  restored in a finally block, and their sha256 is compared afterwards.

The report directory has to be named explicitly. Measurement artifacts are
kept OUTSIDE this repository, and where they live is a property of the working
setup, not of the code -- baking a path in here would make the repository
assume a directory layout it cannot see.

Usage:
    python3 tools/verify_rule_tests_reject_faults.py --report-dir DIR

Run it from the repository root (the directory holding pom.xml).
"""

import argparse
import datetime
import hashlib
import json
import os
import pathlib
import platform
import shutil
import subprocess
import sys

MAIN = "src/main/java/irhusprule"
TEST_SELECTOR = "IrhuspRuleIncrementalDifferentialTest,RuleMeasuresGroundTruthTest,RuleModelInvariantTest,RuleFilterTest"

INJECTIONS = [
    {
        "name": "consequent-double-counting",
        "file": f"{MAIN}/IrhuspRuleIncremental.java",
        "find": """            QSequence previous = oldDb.get(customerId);
            if (previous != null && SequenceUtility.occursIn(consequent, previous)) {
                counters.countLdbSequenceAlreadyContainingConsequent();
                continue;
            }
            newOccurrences++;""",
        "replace": """            QSequence previous = oldDb.get(customerId);
            if (previous != null && SequenceUtility.occursIn(consequent, previous)) {
                counters.countLdbSequenceAlreadyContainingConsequent();
            }
            newOccurrences++;""",
        "expected_matches": 1,
        "what": "counts every extended sequence containing the consequent, so a sequence "
                "that already contained it is counted a second time",
    },
    {
        "name": "consequent-never-updated",
        "file": f"{MAIN}/IrhuspRuleIncremental.java",
        "find": "                    occConsequent = prior.occConsequent() + newOccurrences;",
        "replace": "                    occConsequent = prior.occConsequent();",
        "expected_matches": 1,
        "what": "reuses the previous consequent count without adding the new occurrences",
    },
    {
        "name": "split-point-off-by-one",
        "file": f"{MAIN}/SequentialRule.java",
        "find": "        return subPattern(source, 0, splitPoint);",
        "replace": "        return subPattern(source, 0, Math.max(1, splitPoint - 1));",
        "expected_matches": 1,
        "what": "cuts the antecedent one itemset short",
    },
    {
        "name": "conviction-loses-the-infinite-case",
        "file": f"{MAIN}/SequentialRule.java",
        "find": "            return consequentEverywhere ? Double.NaN : Double.POSITIVE_INFINITY;",
        "replace": "            return consequentEverywhere ? Double.NaN : 0.0;",
        "expected_matches": 1,
        "what": "reports a perfect rule as conviction zero instead of infinity",
    },
    {
        "name": "antecedent-count-read-from-the-source-pattern",
        "file": f"{MAIN}/IrhuspRuleMiner.java",
        "find": "            counters.countAntecedentTreeLookup();\n            return node.getRegularity().occurrences().size();",
        "replace": "            counters.countAntecedentTreeLookup();\n            return node.getRegularity().occurrences().size() + 1;",
        "expected_matches": 1,
        "what": "inflates the antecedent occurrence count by one",
    },
]


def sha256(path):
    return hashlib.sha256(pathlib.Path(path).read_bytes()).hexdigest()


def run_tests():
    process = subprocess.run(
        ["mvn", "-o", "-q", "test", "-Dtest=" + TEST_SELECTOR, "-DfailIfNoTests=true"],
        capture_output=True,
        text=True,
    )
    return process.returncode, process.stdout + process.stderr


def command_output(args):
    try:
        return subprocess.run(args, capture_output=True, text=True).stdout.strip().splitlines()[0]
    except Exception:
        return "unavailable"


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--report-dir", required=True,
                        help="directory the report is written under; keep it outside this repository")
    args = parser.parse_args()

    if not pathlib.Path("pom.xml").exists():
        print("run this from the repository root (no pom.xml here)", file=sys.stderr)
        return 2

    baseline_code, baseline_log = run_tests()
    if baseline_code != 0:
        print("the suite already fails before any injection; fix that first", file=sys.stderr)
        print(baseline_log[-4000:], file=sys.stderr)
        return 2

    results = []
    for injection in INJECTIONS:
        path = pathlib.Path(injection["file"])
        original = path.read_text(encoding="utf-8")
        original_digest = hashlib.sha256(original.encode("utf-8")).hexdigest()
        matches = original.count(injection["find"])
        if matches != injection["expected_matches"]:
            results.append({
                "name": injection["name"],
                "status": "INJECTION_DID_NOT_LAND",
                "detail": f"expected {injection['expected_matches']} match(es) of the search "
                          f"text in {injection['file']}, found {matches}",
            })
            continue
        try:
            mutated = original.replace(injection["find"], injection["replace"])
            assert mutated != original, "replacement produced identical text"
            path.write_text(mutated, encoding="utf-8")
            code, log = run_tests()
            caught = code != 0
            results.append({
                "name": injection["name"],
                "file": injection["file"],
                "what": injection["what"],
                "status": "CAUGHT" if caught else "NOT_CAUGHT",
                "maven_exit_code": code,
                "failing_test_lines": [
                    line.strip() for line in log.splitlines()
                    if "Tests run" in line or "FAILURE" in line or "ERROR]" in line
                ][:12],
            })
        finally:
            path.write_text(original, encoding="utf-8")
            restore_failed = sha256(path) != original_digest
        if restore_failed:
            print(f"FATAL: {injection['file']} was not restored byte for byte", file=sys.stderr)
            return 2

    final_code, _ = run_tests()
    holes = [r for r in results if r["status"] != "CAUGHT"]

    stamp = datetime.datetime.now().strftime("%Y%m%dT%H%M%S")
    report_dir = pathlib.Path(args.report_dir) / stamp
    report_dir.mkdir(parents=True, exist_ok=True)
    report = {
        "generated_at": stamp,
        "tool": os.path.relpath(__file__),
        "tool_sha256": sha256(__file__),
        "git_commit": command_output(["git", "rev-parse", "HEAD"]),
        "git_tree_state": "MODIFIED" if command_output(["git", "status", "--porcelain"]) != "" else "clean",
        "platform": platform.platform(),
        "python": platform.python_version(),
        "java": command_output(["java", "-version"]),
        "maven": command_output(["mvn", "-v"]),
        "test_selector": TEST_SELECTOR,
        "injections_attempted": len(INJECTIONS),
        "injections_caught": len(results) - len(holes),
        "suite_green_after_restore": final_code == 0,
        "results": results,
    }
    (report_dir / "report.json").write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")

    print(f"injections attempted: {len(INJECTIONS)}")
    for entry in results:
        print(f"  {entry['status']:24s} {entry['name']}")
    print(f"report: {report_dir / 'report.json'}")

    if holes:
        print("the test suite does not reject every injected fault", file=sys.stderr)
        return 1
    if final_code != 0:
        print("the suite is not green again after restoring the sources", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())

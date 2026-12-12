#!/usr/bin/env python3
# SPDX-License-Identifier: MIT
"""Shared engine for checking that a test suite REJECTS wrong implementations.

A test suite that has never caught anything has not established anything. The
engine injects a known fault into the sources one at a time, runs the tests,
and requires them to fail. An injection the tests let pass is reported as a
hole in the suite, and the caller exits non-zero.

Two failure modes of fault injection itself are guarded against:

* the injection may not land -- the pattern searched for may be absent, or may
  occur more than once so that the wrong occurrence is edited. An exact
  expected number of matches is required before anything is written.
* the sources may be left mutated if the run is interrupted. Originals are
  restored in a finally block, and their sha256 is compared afterwards.

The report names the failing tests of every injection, so a reader can see
that each fault was caught by the tests meant for it and not only by accident.
It carries no timing and no absolute path of the machine it ran on.

This module is imported by the per-suite tools; it is not run on its own.
"""

import datetime
import hashlib
import json
import os
import pathlib
import platform
import re
import subprocess
import tempfile

TIMING_SUFFIX = re.compile(r",?\s*Time elapsed:.*$")
# A duration anywhere in a kept line: "Ran 19 tests in 0.004s", a test message quoting "303.535 ms".
DURATION = re.compile(r"\b\d+(\.\d+)?\s?(ms|s)\b")
FAILING_TEST = re.compile(r"^\[ERROR\]\s+([A-Za-z0-9_$]+)\.([A-Za-z0-9_]+)[:(]")
# Python unittest: "FAIL: test_name (package.module.Class.test_name)".
FAILING_UNITTEST = re.compile(r"^(?:FAIL|ERROR): ([A-Za-z0-9_]+) \(([A-Za-z0-9_.]+?)\.[A-Za-z0-9_]+\)")


def sha256(path):
    return hashlib.sha256(pathlib.Path(path).read_bytes()).hexdigest()


def temporary_directories():
    """The system temporary directory as the platform names it, and its resolved form (longest first)."""
    base = tempfile.gettempdir()
    names = {base, os.path.realpath(base)}
    return sorted((n for n in names if len(n) > 1), key=len, reverse=True)


def redact_line(line):
    """A kept test-output line with absolute paths, then timing, removed.

    Paths go first: a temporary directory can hold a segment such as "8s" that reads as a
    duration, and redacting durations first breaks the path so it is no longer recognised.
    """
    return DURATION.sub("<duration>", TIMING_SUFFIX.sub("", scrub_paths(line.strip())))


def scrub_paths(text):
    """Replace the repository root, the system temporary directory, then the home directory, by placeholders.

    A failing test's message can name a temporary directory a test framework made (JUnit's @TempDir);
    that path names this machine and its user's session, so it is replaced like the others.
    """
    root = str(pathlib.Path.cwd().resolve())
    home = str(pathlib.Path.home())
    text = text.replace(root, "<repository root>")
    for temporary in temporary_directories():
        text = text.replace(temporary, "<temporary directory>")
    return text.replace(home, "<home>")


def run_tests(selector):
    command = ["mvn", "-o", "-q", "test"]
    if selector:
        command += ["-Dtest=" + selector, "-DfailIfNoTests=true"]
    process = subprocess.run(command, capture_output=True, text=True)
    return process.returncode, process.stdout + process.stderr


def failing_tests(log):
    names = set()
    for line in log.splitlines():
        match = FAILING_TEST.match(line.strip())
        if match:
            names.add(f"{match.group(1)}.{match.group(2)}")
        match = FAILING_UNITTEST.match(line.strip())
        if match:
            names.add(f"{match.group(2).rsplit('.', 1)[-1]}.{match.group(1)}")
    return sorted(names)


def command_output(args):
    """The first line a command prints, read from standard error when standard output is empty: `java -version`
    prints there, and reading standard output alone recorded every Java version as unavailable."""
    try:
        result = subprocess.run(args, capture_output=True, text=True)
        text = (result.stdout or result.stderr).strip()
        return text.splitlines()[0] if text else "unavailable"
    except Exception:
        return "unavailable"


def tree_state():
    """The tree state as the run recorder writes it, by the recorder's own function.

    This used to compare command_output() of `git status --porcelain` with the
    empty string. command_output() returns "unavailable" for an empty output,
    so a clean tree was reported as MODIFIED, always. It then counted every
    line of the status, so records of earlier runs not yet committed made a
    clean source tree read MODIFIED, while the recorder calls the same tree
    "clean (N untracked result records)". One function now serves both.
    """
    status = subprocess.run(["git", "status", "--porcelain"], capture_output=True, text=True)
    if status.returncode != 0:
        return "unavailable (git status failed)"
    import run_and_record
    return run_and_record.tree_state(pathlib.Path.cwd())


def verify(injections, selector, report_dir, tool_path, runner=None):
    """Runs every injection; returns the process exit code the caller should use.

    runner, when given, replaces the Maven run: a function of no argument returning
    (exit code, output). The Python dataset tests use it.
    """
    if runner is not None:
        run_tests = lambda _selector: runner()  # noqa: E731
    else:
        run_tests = globals()["run_tests"]
    if not pathlib.Path("pom.xml").exists():
        print("run this from the repository root (no pom.xml here)")
        return 2

    baseline_code, baseline_log = run_tests(selector)
    if baseline_code != 0:
        print("the suite already fails before any injection; fix that first")
        print(scrub_paths(baseline_log[-4000:]))
        return 2

    results = []
    for injection in injections:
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
            code, log = run_tests(selector)
            caught = code != 0
            results.append({
                "name": injection["name"],
                "file": injection["file"],
                "what": injection["what"],
                "status": "CAUGHT" if caught else "NOT_CAUGHT",
                "maven_exit_code": code,
                "failing_tests": failing_tests(log),
                # Timing and absolute paths are stripped: this report lives in the
                # machine-independent tree.
                "failing_test_lines": [
                    redact_line(line) for line in log.splitlines()
                    if "Tests run" in line or "FAILURE" in line or "ERROR]" in line
                    or line.startswith(("FAIL:", "ERROR:", "FAILED", "Ran "))
                ][:12],
            })
        finally:
            path.write_text(original, encoding="utf-8")
            restore_failed = sha256(path) != original_digest
        if restore_failed:
            print(f"FATAL: {injection['file']} was not restored byte for byte")
            return 2

    final_code, _ = run_tests(selector)
    holes = [r for r in results if r["status"] != "CAUGHT"]

    stamp = datetime.datetime.now().strftime("%Y%m%dT%H%M%S")
    target = pathlib.Path(report_dir) / stamp
    suffix = 1
    while target.exists():  # never write into the report of another run started in the same second
        suffix += 1
        target = pathlib.Path(report_dir) / f"{stamp}-{suffix}"
    stamp = target.name
    target.mkdir(parents=True)
    report = {
        "generated_at": stamp,
        "tool": pathlib.Path(os.path.relpath(tool_path)).as_posix(),
        "tool_sha256": sha256(tool_path),
        "engine_sha256": sha256(__file__),
        "git_commit": command_output(["git", "rev-parse", "HEAD"]),
        "git_tree_state": tree_state(),
        "platform": platform.platform(),
        "python": platform.python_version(),
        "java": command_output(["java", "-version"]),
        "maven": command_output(["mvn", "-v"]),
        "test_selector": selector or "(whole suite)",
        "injections_attempted": len(injections),
        "injections_caught": len(results) - len(holes),
        "suite_green_after_restore": final_code == 0,
        "results": results,
    }
    (target / "report.json").write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")

    print(f"injections attempted: {len(injections)}")
    for entry in results:
        print(f"  {entry['status']:24s} {entry['name']}")
        for test in entry.get("failing_tests", []):
            print(f"      failed: {test}")
    print(f"report: {(target / 'report.json').as_posix()}")

    if holes:
        print("the test suite does not reject every injected fault")
        return 1
    if final_code != 0:
        print("the suite is not green again after restoring the sources")
        return 1
    return 0

#!/usr/bin/env python3
"""Run a command and record it, so that a number can be traced back later.

A run whose output was only read on screen is a run that no longer exists: the
number may survive in a document, but what produced it does not. This wrapper
makes recording the default rather than something to remember -- run everything
through it, including the quick check you did not plan to cite, because that is
the run whose number gets quoted later.

What every record carries: the command verbatim, the repository root, the git
commit and whether the working tree was clean at the time, the platform and
language versions, the output, and the exit code.

Two things this tool refuses to do quietly:

* run outside a git repository. It used to record git's own error message in
  the commit field and call the tree "clean", because an empty status listing
  looks like a clean tree. A record that names a commit that never existed is
  worse than no record: it stops people asking. Now it exits non-zero and
  writes nothing.
* keep machine-dependent timing in a machine-independent tree. Output written
  under results-invariant/ or results-probe/ has its timing lines redacted and
  no finish time recorded, so nothing in those trees can be read as a
  performance number. The number of redacted lines is recorded so the
  redaction itself is visible.

Usage:
    python3 tools/run_and_record.py --into results-invariant/some-question -- mvn -o test
"""

import argparse
import datetime
import json
import pathlib
import platform
import re
import subprocess
import sys

MACHINE_INDEPENDENT_TREES = {"results-invariant", "results-probe"}
TIMING_LINE = re.compile(r"Time elapsed|Total time|Finished at|elapsed", re.IGNORECASE)
REDACTED = "[timing redacted: machine-dependent, not kept in this tree]"


def first_line(args, cwd=None):
    try:
        result = subprocess.run(args, capture_output=True, text=True, cwd=cwd)
        text = (result.stdout or result.stderr).strip()
        return text.splitlines()[0] if text else "unavailable"
    except Exception:
        return "unavailable"


def repository_root():
    result = subprocess.run(["git", "rev-parse", "--show-toplevel"], capture_output=True, text=True)
    if result.returncode != 0:
        return None
    return pathlib.Path(result.stdout.strip())


def redact_timing(text):
    kept = []
    redacted = 0
    for line in text.splitlines():
        if TIMING_LINE.search(line):
            kept.append(REDACTED)
            redacted += 1
        else:
            kept.append(line)
    return "\n".join(kept) + ("\n" if text.endswith("\n") else ""), redacted


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--into", required=True, help="directory the run record is written under")
    parser.add_argument("--note", default="", help="what question this run answers")
    parser.add_argument("command", nargs=argparse.REMAINDER)
    args = parser.parse_args()

    command = args.command[1:] if args.command and args.command[0] == "--" else args.command
    if not command:
        print("no command given; put it after --", file=sys.stderr)
        return 2

    root = repository_root()
    if root is None:
        print(f"refusing to record: {pathlib.Path.cwd()} is not inside a git repository, "
              "so no commit could be attached to this run", file=sys.stderr)
        return 2

    target_parent = pathlib.Path(args.into).resolve()
    machine_independent = bool(MACHINE_INDEPENDENT_TREES.intersection(target_parent.parts))

    started = datetime.datetime.now()
    result = subprocess.run(command, capture_output=True, text=True)
    finished = datetime.datetime.now()

    status = subprocess.run(["git", "status", "--porcelain"], capture_output=True, text=True, cwd=root)
    changed_files = len([line for line in status.stdout.splitlines() if line.strip()])
    commit = first_line(["git", "rev-parse", "HEAD"], cwd=root)
    if not re.fullmatch(r"[0-9a-f]{40}", commit):
        print(f"refusing to record: could not read HEAD of {root} ({commit})", file=sys.stderr)
        return 2

    stdout, stderr = result.stdout, result.stderr
    redacted = 0
    if machine_independent:
        stdout, n1 = redact_timing(stdout)
        stderr, n2 = redact_timing(stderr)
        redacted = n1 + n2

    stamp = started.strftime("%Y%m%dT%H%M%S")
    target = target_parent / stamp
    target.mkdir(parents=True, exist_ok=True)
    (target / "stdout.txt").write_text(stdout, encoding="utf-8")
    (target / "stderr.txt").write_text(stderr, encoding="utf-8")

    meta = {
        "run_id": stamp,
        "note": args.note,
        "command": command,
        "repository_root": str(root),
        "working_directory": str(pathlib.Path.cwd()),
        "tree_kind": "machine-independent" if machine_independent else "machine-dependent",
        "timing_lines_redacted": redacted,
        "exit_code": result.returncode,
        "started_at": started.isoformat(timespec="seconds"),
        "git_commit": commit,
        "git_tree": "clean" if changed_files == 0 else f"MODIFIED ({changed_files} files)",
        "platform": platform.platform(),
        "machine": platform.machine(),
        "python": platform.python_version(),
        "java": first_line(["java", "-version"]),
        "maven": first_line(["mvn", "-v"]),
    }
    if not machine_independent:
        meta["finished_at"] = finished.isoformat(timespec="seconds")
    (target / "run_meta.json").write_text(json.dumps(meta, indent=2) + "\n", encoding="utf-8")

    sys.stdout.write(result.stdout)
    sys.stderr.write(result.stderr)
    print(f"\nrecorded: {target}" + (f"  ({redacted} timing lines redacted)" if redacted else ""))
    return result.returncode


if __name__ == "__main__":
    sys.exit(main())

#!/usr/bin/env python3
"""Run a command and record it, so that a number can be traced back later.

A run whose output was only read on screen is a run that no longer exists: the
number may survive in a document, but what produced it does not. This wrapper
makes recording the default rather than something to remember -- run everything
through it, including the quick check you did not plan to cite, because that is
the run whose number gets quoted later.

What every record carries: the command verbatim, the working directory, the
git commit and whether the working tree was clean at the time, the platform and
language versions, the full stdout and stderr, and the exit code. A commit hash
recorded from a dirty tree describes code that was never run, so the tree state
is recorded next to it rather than being quietly assumed clean.

The destination has to be named explicitly, and belongs OUTSIDE this
repository: a run record is a measurement, not source code, and where those
are kept is a property of the working setup rather than of the code.

Usage:
    python3 tools/run_and_record.py --into ../somewhere/some-question -- mvn -o test
"""

import argparse
import datetime
import json
import pathlib
import platform
import subprocess
import sys


def first_line(args):
    try:
        result = subprocess.run(args, capture_output=True, text=True)
        text = (result.stdout or result.stderr).strip()
        return text.splitlines()[0] if text else "unavailable"
    except Exception:
        return "unavailable"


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

    started = datetime.datetime.now()
    result = subprocess.run(command, capture_output=True, text=True)
    finished = datetime.datetime.now()

    dirty = subprocess.run(["git", "status", "--porcelain"], capture_output=True, text=True).stdout
    changed_files = len([line for line in dirty.splitlines() if line.strip()])

    stamp = started.strftime("%Y%m%dT%H%M%S")
    target = pathlib.Path(args.into) / stamp
    target.mkdir(parents=True, exist_ok=True)

    (target / "stdout.txt").write_text(result.stdout, encoding="utf-8")
    (target / "stderr.txt").write_text(result.stderr, encoding="utf-8")
    meta = {
        "run_id": stamp,
        "note": args.note,
        "command": command,
        "working_directory": str(pathlib.Path.cwd()),
        "exit_code": result.returncode,
        "started_at": started.isoformat(timespec="seconds"),
        "finished_at": finished.isoformat(timespec="seconds"),
        "git_commit": first_line(["git", "rev-parse", "HEAD"]),
        "git_tree": "clean" if changed_files == 0 else f"MODIFIED ({changed_files} files)",
        "platform": platform.platform(),
        "machine": platform.machine(),
        "python": platform.python_version(),
        "java": first_line(["java", "-version"]),
        "maven": first_line(["mvn", "-v"]),
    }
    (target / "run_meta.json").write_text(json.dumps(meta, indent=2) + "\n", encoding="utf-8")

    sys.stdout.write(result.stdout)
    sys.stderr.write(result.stderr)
    print(f"\nrecorded: {target}")
    return result.returncode


if __name__ == "__main__":
    sys.exit(main())

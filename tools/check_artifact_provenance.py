#!/usr/bin/env python3
"""Check that every artifact in the result trees can be traced and obeys its tree.

Three things are checked, each of which has actually gone wrong here:

* the recorded commit must be a real hash of a commit that still exists.
  Records have carried git's own error text in that field, and records have
  pointed at commits that a history rewrite removed. Either way a reader who
  trusts the field is sent to something that does not exist;
* the tree state must be recorded, so a hash from a dirty tree is not mistaken
  for the code that ran;
* the machine-independent trees (results-invariant/, results-probe/) must hold
  no timing. A "Total time" line in a tree that claims to be machine-independent
  is a performance number waiting to be quoted from the wrong machine.

Denominators are printed with every count. Exit code is non-zero on any
finding.

Usage:  python3 tools/check_artifact_provenance.py
Run from the repository root.
"""

import json
import pathlib
import re
import subprocess
import sys

TREES = ["results", "results-probe", "results-invariant"]
MACHINE_INDEPENDENT = {"results-probe", "results-invariant"}
PROVENANCE_FILES = ("run_meta.json", "report.json")
HASH = re.compile(r"^[0-9a-f]{40}$")
TIMING = re.compile(r"Time elapsed|Total time|elapsed", re.IGNORECASE)
REDACTION_MARK = "timing redacted"


def commit_exists(commit):
    return subprocess.run(["git", "cat-file", "-e", commit], capture_output=True).returncode == 0


def main():
    if not pathlib.Path("pom.xml").exists():
        print("run from the repository root", file=sys.stderr)
        return 2

    runs = []
    for tree in TREES:
        root = pathlib.Path(tree)
        if not root.exists():
            continue
        for meta_path in sorted(root.rglob("*")):
            if meta_path.name in PROVENANCE_FILES:
                runs.append((tree, meta_path))

    findings = []
    for tree, meta_path in runs:
        run_dir = meta_path.parent
        try:
            meta = json.loads(meta_path.read_text(encoding="utf-8"))
        except Exception as e:
            findings.append((run_dir, f"unreadable provenance file: {e}"))
            continue

        commit = str(meta.get("git_commit", ""))
        if not HASH.match(commit):
            findings.append((run_dir, f"commit field is not a hash: {commit[:60]!r}"))
        elif not commit_exists(commit):
            findings.append((run_dir, f"commit {commit[:12]} no longer exists in this repository"))

        tree_state = meta.get("git_tree", meta.get("git_tree_state"))
        if not tree_state or not str(tree_state).startswith(("clean", "MODIFIED")):
            findings.append((run_dir, f"tree state missing or unrecognised: {tree_state!r}"))

        if tree in MACHINE_INDEPENDENT:
            for out in run_dir.iterdir():
                if out.suffix in (".txt", ".json"):
                    for number, line in enumerate(out.read_text(encoding="utf-8").splitlines(), start=1):
                        if TIMING.search(line) and REDACTION_MARK not in line:
                            findings.append((run_dir, f"{out.name}:{number} carries timing in a "
                                                      f"machine-independent tree: {line.strip()[:70]}"))
                            break

    print(f"artifact runs examined: {len(runs)}")
    print(f"findings: {len(findings)}")
    for run_dir, what in findings:
        print(f"  {run_dir}\n      {what}")
    return 1 if findings else 0


if __name__ == "__main__":
    sys.exit(main())

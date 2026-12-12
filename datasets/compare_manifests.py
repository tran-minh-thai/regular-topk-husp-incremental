#!/usr/bin/env python3
# SPDX-License-Identifier: MIT
"""Compare two sets of split manifests file by file and part by part.

Two builds of the same splits must give the same bytes: every part's sha256
and size, and the full file's, must agree. The tool's own digest is reported
but not compared, since the point is to compare builds made by different
versions of the tool too. Counts are printed with their denominator; the exit
code is non-zero on any difference, on a manifest present on one side only,
or when nothing was compared.

With --rebuilt-only, B is a rebuild of some of A's splits (a measurement machine builds only the splits the
campaign runs, while A keeps the manifests of retired ones too): a manifest in A only is listed as not
rebuilt and is not a difference; a manifest in B only still is.

    python3 datasets/compare_manifests.py [--rebuilt-only] DIR_A DIR_B
"""

import json
import pathlib
import sys

KEYS = ("file", "sha256", "bytes", "rows", "events", "new_sequences", "extended_sequences", "utility")


def load(root):
    return {p.relative_to(root).as_posix(): json.loads(p.read_text(encoding="utf-8"))
            for p in sorted(root.rglob("*.json"))}


def main(argv=None):
    args = list(sys.argv[1:] if argv is None else argv)
    rebuilt_only = "--rebuilt-only" in args
    if rebuilt_only:
        args.remove("--rebuilt-only")
    if len(args) != 2:
        print("usage: compare_manifests.py [--rebuilt-only] DIR_A DIR_B")
        return 2
    a, b = (load(pathlib.Path(x)) for x in args)
    differences = []
    not_rebuilt = sorted(set(a) - set(b)) if rebuilt_only else []
    only = sorted((set(a) ^ set(b)) - set(not_rebuilt))
    for name in only:
        differences.append(f"{name}: present on one side only")
    parts = 0
    tool_changed = 0
    for name in sorted(set(a) & set(b)):
        x, y = a[name], b[name]
        if x["source"]["full"] != y["source"]["full"]:
            differences.append(f"{name}: full file differs")
        if len(x["parts"]) != len(y["parts"]):
            differences.append(f"{name}: {len(x['parts'])} vs {len(y['parts'])} parts")
            continue
        for px, py in zip(x["parts"], y["parts"]):
            parts += 1
            for key in KEYS:
                if px[key] != py[key]:
                    differences.append(f"{name}: part {px['part']} {key} {px[key]} vs {py[key]}")
        tool_changed += x["tool_sha256"] != y["tool_sha256"]
    compared = len(set(a) & set(b))
    print(f"manifests compared: {compared}, parts compared: {parts}, manifests built by another tool "
          f"version: {tool_changed}, differences: {len(differences)}"
          + (f", not rebuilt: {len(not_rebuilt)} ({' '.join(not_rebuilt)})" if rebuilt_only else ""))
    for d in differences[:20]:
        print("  " + d)
    return 0 if compared > 0 and parts > 0 and not differences else 1


if __name__ == "__main__":
    sys.exit(main())

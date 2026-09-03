#!/usr/bin/env python3
"""Keep the published sources English-only and free of manuscript numbering.

Two rules, both cheap to keep and expensive to repair in bulk later:

* source files carry no Vietnamese text -- comments, printed strings, names.
  Vietnamese written without diacritics cannot be detected mechanically, so
  this check catches the diacritic form only and a reviewer still has to read;
  it is a floor, not a ceiling.
* source files carry no manuscript section, definition, theorem or equation
  numbers. Those belong to a numbering space that changes whenever the
  manuscript is reorganised, and a number baked into the code is dead the
  moment that happens. Name the object instead.

Exit code is non-zero when anything is found, so this can gate a commit.

Usage:
    python3 tools/check_source_language.py [--path src] [--quiet]
"""

import argparse
import pathlib
import re
import sys
import unicodedata

VIETNAMESE_MARKS = re.compile(
    "[À-ỹ]"  # Latin letters with diacritics, the range Vietnamese lives in
)

MANUSCRIPT_NUMBERING = re.compile(
    r"(?:\bDinh (?:nghia|ly)\s+\d"
    r"|\bĐịnh (?:nghĩa|lý)\s+\d"
    r"|\bThuat toan\s+\d"
    r"|\bThuật toán\s+\d"
    r"|\bmuc\s+\d+\.\d"
    r"|\bmục\s+\d+\.\d"
    r"|§\s*\d"
    r"|\bDefinition\s+\d"
    r"|\bTheorem\s+\d"
    r"|\bLemma\s+\d"
    r"|\bProposition\s+\d"
    r"|\bAlgorithm\s+\d"
    r"|\bSection\s+\d"
    r"|baibao\.tex"
    r"|\\ref\{|\\eqref\{"
    r"|\beq:[a-z]"
    r"|\b(?:thm|lem|prop|ssec|sec|rem|ex):[a-z])",
    re.IGNORECASE,
)


def is_vietnamese_letter(ch):
    if not VIETNAMESE_MARKS.match(ch):
        return False
    try:
        name = unicodedata.name(ch)
    except ValueError:
        return False
    return name.startswith("LATIN ")


def scan(path):
    findings = []
    for number, line in enumerate(path.read_text(encoding="utf-8").splitlines(), start=1):
        marks = sorted({ch for ch in line if is_vietnamese_letter(ch)})
        if marks:
            findings.append((number, "vietnamese-diacritics", "".join(marks), line.strip()[:120]))
        match = MANUSCRIPT_NUMBERING.search(line)
        if match:
            findings.append((number, "manuscript-numbering", match.group(0), line.strip()[:120]))
    return findings


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--path", default="src")
    parser.add_argument("--quiet", action="store_true")
    args = parser.parse_args()

    root = pathlib.Path(args.path)
    files = sorted(root.rglob("*.java"))
    if not files:
        print(f"no java sources found under {root}", file=sys.stderr)
        return 2

    total = 0
    per_file = {}
    for path in files:
        findings = scan(path)
        if findings:
            per_file[path] = findings
            total += len(findings)

    print(f"files scanned: {len(files)}")
    print(f"files with findings: {len(per_file)}")
    print(f"findings: {total}")
    if not args.quiet:
        for path, findings in per_file.items():
            print(f"\n{path}  ({len(findings)})")
            for number, kind, evidence, line in findings[:6]:
                print(f"  {number:5d}  {kind:22s} {evidence!r}  {line}")
            if len(findings) > 6:
                print(f"  ... and {len(findings) - 6} more in this file")
    return 1 if total else 0


if __name__ == "__main__":
    sys.exit(main())

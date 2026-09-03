#!/usr/bin/env python3
"""Keep the published sources English-only and free of internal cross-references.

Source files and documentation are checked under different rules, because they
serve different readers. Source files must be English; documentation may be
Vietnamese, since it is written for the people working on the project. What
NEITHER may contain is a reference into a document that is not in this
repository -- a manuscript section, a proposal item, an internal handbook
rule. Such a reference is meaningless to anyone reading the repository, and it
dies silently the moment that other document is renumbered.

A file may declare itself a HISTORICAL RECORD, with a marker on its first
lines, and is then skipped. An append-only log quotes the very text that was
removed elsewhere; counting those quotes as live references would push someone
towards editing the log to satisfy the check, which destroys the one thing the
log is for. This is a property the file declares, not a list of file names --
a name list goes stale at exactly the moment a second log is added.

For source files, two rules, both cheap to keep and expensive to repair later:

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

HISTORICAL_RECORD_MARKER = "historical-record"

DOC_CROSS_REFERENCE = re.compile(
    r"(?:\bđề cương\b"
    r"|\bde cuong\b"
    r"|\bcẩm nang\b"
    r"|\bcam nang\b"
    r"|baibao"
    r"|\\ref\{|\\eqref\{"
    r"|\b(?:thm|lem|prop|ssec|sec|rem|eq|ex):[a-z]"
    r"|\bThuật toán\s+\d"
    r"|\bThuat toan\s+\d"
    r"|\bNội dung\s+\d"
    r"|\bMục\s+\d"
    r"|§\s*\d)",
    re.IGNORECASE,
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


def scan_source(path):
    findings = []
    for number, line in enumerate(path.read_text(encoding="utf-8").splitlines(), start=1):
        marks = sorted({ch for ch in line if is_vietnamese_letter(ch)})
        if marks:
            findings.append((number, "vietnamese-diacritics", "".join(marks), line.strip()[:120]))
        match = MANUSCRIPT_NUMBERING.search(line)
        if match:
            findings.append((number, "manuscript-numbering", match.group(0), line.strip()[:120]))
    return findings


def scan_doc(path):
    text = path.read_text(encoding="utf-8")
    if HISTORICAL_RECORD_MARKER in "\n".join(text.splitlines()[:5]):
        return None
    findings = []
    for number, line in enumerate(text.splitlines(), start=1):
        match = DOC_CROSS_REFERENCE.search(line)
        if match:
            findings.append((number, "external-cross-reference", match.group(0), line.strip()[:120]))
    return findings


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--path", default="src")
    parser.add_argument("--quiet", action="store_true")
    args = parser.parse_args()

    root = pathlib.Path(args.path)
    sources = sorted(root.rglob("*.java"))
    docs = sorted(root.rglob("*.md"))
    if not sources and not docs:
        print(f"no java sources and no markdown found under {root}", file=sys.stderr)
        return 2

    total = 0
    skipped = []
    per_file = {}
    for path in sources:
        findings = scan_source(path)
        if findings:
            per_file[path] = findings
            total += len(findings)
    for path in docs:
        findings = scan_doc(path)
        if findings is None:
            skipped.append(path)
            continue
        if findings:
            per_file[path] = findings
            total += len(findings)

    files = sources + docs
    print(f"java sources scanned: {len(sources)}")
    print(f"markdown scanned: {len(docs) - len(skipped)}"
          + (f" ({len(skipped)} skipped as historical records)" if skipped else ""))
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

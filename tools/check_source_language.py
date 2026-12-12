#!/usr/bin/env python3
# SPDX-License-Identifier: MIT
"""Keep everything the repository publishes English-only and free of internal cross-references.

Everything in the repository is published: source files, documentation (README, RUNBOOK, dataset notes), data
files (manifests, the campaign file) and the run records under the result trees. All of it must be English, so
every text file is checked, not only source files; a check limited to a list of file types or to one directory
misses exactly the file nobody thought of (a README, a build file's description, a comment in pom.xml).

Rules, by kind of file:

* every text file: no Vietnamese written with diacritics;
* every text file outside the result trees: no Vietnamese written without diacritics either, caught by a list
  of words that are unmistakably Vietnamese and occur nowhere in English text or in this code. A list is a
  floor, not a ceiling: a reviewer still has to read. Run records under the result trees are exempt from this
  one rule, because they quote commands verbatim, and a command may name a directory outside the repository;
  rewriting a record would falsify it;
* source files: no manuscript section, definition, theorem or equation numbers. Those belong to a numbering
  space that changes whenever the manuscript is reorganised; a number baked into the code is dead the moment
  that happens. Name the object instead;
* documentation: no reference into a document that is not in this repository (a manuscript section, a proposal
  item, an internal handbook rule). Such a reference means nothing to a reader of the repository. A document
  may declare itself a HISTORICAL RECORD with a marker on its first lines; it is then exempt from this rule
  only, since an append-only log quotes the text it records. The language rules still apply to it.

Binary files are skipped and counted. The Vietnamese patterns below are written with escapes and the word list
reversed, so this file holds none of what it looks for.

Exit code is non-zero when anything is found, so this can gate a commit. --self-test builds a small tree holding
one instance of every fault (and clean files) and requires each fault to be found, and nothing else.

Usage:
    python3 tools/check_source_language.py [--root DIR] [--quiet]
    python3 tools/check_source_language.py --self-test
"""

import argparse
import pathlib
import re
import subprocess
import sys
import tempfile
import unicodedata

ROOT = pathlib.Path(__file__).resolve().parent.parent
RESULT_TREES = ("results", "results-invariant", "results-probe")
DOC_SUFFIXES = {".md", ".txt"}
DATA_SUFFIXES = {".json", ".tsv", ".csv"}

# Latin letters with diacritics: the range Vietnamese lives in.
VIETNAMESE_MARKS = re.compile("[\u00c0-\u1ef9]")

# Unaccented Vietnamese words, each written reversed. Measured before adding: none occurs in the repository
# outside the result trees once the two leaks found by this list (pom.xml, PeriodMultiset.java) were translated.
_REVERSED_WORDS = [
    "gnohk", "coud", "gnuhn", "iouhc", "meihgn", "naot tauht", "auq tek", "ueil ud", "iov", "gnougn",
    "caht iahk", "auc", "ceiv", "hci uuh", "nad ued", "irt aig", "yk uhc", "uen", "caoh", "hcit nahp",
    "gnah hcahk", "ueit cum", "yl ux neit", "meihgn cuht", "iat ed",
]
UNACCENTED_WORDS = re.compile(r"\b(?:" + "|".join(w[::-1] for w in _REVERSED_WORDS) + r")\b", re.IGNORECASE)

HISTORICAL_RECORD_MARKER = "historical-record"

DOC_CROSS_REFERENCE = re.compile(
    r"(?:\b\u0111\u1ec1 c\u01b0\u01a1ng\b"           # proposal
    r"|\bde cuong\b"
    r"|\bc\u1ea9m nang\b"                              # handbook
    r"|\bcam nang\b"
    r"|baibao"
    r"|\\ref\{|\\eqref\{"
    r"|\b(?:thm|lem|prop|ssec|sec|rem|eq|ex):[a-z]"
    r"|\bThu\u1eadt to\u00e1n\s+\d"                    # algorithm N
    r"|\bThuat toan\s+\d"
    r"|\bN\u1ed9i dung\s+\d"                           # work package N
    r"|\bM\u1ee5c\s+\d"                                # section N
    r"|\u00a7\s*\d)",
    re.IGNORECASE,
)

MANUSCRIPT_NUMBERING = re.compile(
    r"(?:\bDinh (?:nghia|ly)\s+\d"
    r"|\b\u0110\u1ecbnh (?:ngh\u0129a|l\u00fd)\s+\d"
    r"|\bThuat toan\s+\d"
    r"|\bThu\u1eadt to\u00e1n\s+\d"
    r"|\bmuc\s+\d+\.\d"
    r"|\bm\u1ee5c\s+\d+\.\d"
    r"|\u00a7\s*\d"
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


def kind_of(relative):
    """'record', 'doc', 'data' or 'source', from where the file is and what it is."""
    if relative.parts and relative.parts[0] in RESULT_TREES:
        return "record"
    if relative.suffix.lower() in DOC_SUFFIXES:
        return "doc"
    if relative.suffix.lower() in DATA_SUFFIXES:
        return "data"
    return "source"


def scan_text(text, kind):
    findings = []
    lines = text.splitlines()
    historical = kind == "doc" and HISTORICAL_RECORD_MARKER in "\n".join(lines[:5])
    for number, line in enumerate(lines, start=1):
        marks = sorted({ch for ch in line if is_vietnamese_letter(ch)})
        if marks:
            findings.append((number, "vietnamese-diacritics", "".join(marks), line.strip()[:120]))
        if kind != "record":
            match = UNACCENTED_WORDS.search(line)
            if match:
                findings.append((number, "vietnamese-unaccented", match.group(0), line.strip()[:120]))
        if kind == "source":
            match = MANUSCRIPT_NUMBERING.search(line)
            if match:
                findings.append((number, "manuscript-numbering", match.group(0), line.strip()[:120]))
        if kind == "doc" and not historical:
            match = DOC_CROSS_REFERENCE.search(line)
            if match:
                findings.append((number, "external-cross-reference", match.group(0), line.strip()[:120]))
    return findings


def files_under(root):
    """The files of a git work tree (tracked, and untracked but not ignored); every file of another directory."""
    inside = subprocess.run(["git", "-C", str(root), "rev-parse", "--show-toplevel"], capture_output=True, text=True)
    if inside.returncode == 0 and pathlib.Path(inside.stdout.strip()).resolve() == root.resolve():
        listed = subprocess.run(["git", "-C", str(root), "ls-files", "-z", "--cached", "--others", "--exclude-standard"],
                                capture_output=True, text=True, check=True).stdout
        return sorted({root / name for name in listed.split("\0") if name and (root / name).is_file()})
    return sorted(p for p in root.rglob("*") if p.is_file() and ".git" not in p.relative_to(root).parts)


def scan(root):
    """(findings per file, counts per kind, binary files skipped)."""
    per_file = {}
    counts = {"source": 0, "doc": 0, "data": 0, "record": 0}
    binary = 0
    for path in files_under(root):
        data = path.read_bytes()
        try:
            text = data.decode("utf-8")
        except UnicodeDecodeError:
            binary += 1
            continue
        if "\0" in text:
            binary += 1
            continue
        relative = path.relative_to(root)
        kind = kind_of(relative)
        counts[kind] += 1
        findings = scan_text(text, kind)
        if findings:
            per_file[relative.as_posix()] = findings
    return per_file, counts, binary


def report(per_file, counts, binary, quiet):
    total = sum(len(f) for f in per_file.values())
    print("files scanned: " + ", ".join(f"{k} {v}" for k, v in counts.items())
          + f" (total {sum(counts.values())}); binary files skipped: {binary}")
    print(f"files with findings: {len(per_file)}")
    print(f"findings: {total}")
    if not quiet:
        for name, findings in per_file.items():
            print(f"\n{name}  ({len(findings)})")
            for number, kind, evidence, line in findings[:6]:
                print(f"  {number:5d}  {kind:24s} {evidence!r}  {line}")
            if len(findings) > 6:
                print(f"  ... and {len(findings) - 6} more in this file")
    return total


def self_test():
    """Every fault planted in a scratch tree must be found exactly once, the clean files must pass."""
    viet = "\u0111\u01b0\u1ee3c"  # a Vietnamese word with diacritics
    unaccented = "gnohk"[::-1]  # reversed, so this file does not hold it
    planted = {
        "doc-with-diacritics.md": ("Run this " + viet + ".\n", {"vietnamese-diacritics"}),
        "source-with-diacritics.py": ("x = 1  # " + viet + "\n", {"vietnamese-diacritics"}),
        "data-with-diacritics.json": ('{"note": "' + viet + '"}\n', {"vietnamese-diacritics"}),
        "build.xml": ("<!-- " + unaccented + " co gi -->\n", {"vietnamese-unaccented"}),
        "Source.java": ("/** As in Theo" + "rem 4. */\nclass Source {}\n", {"manuscript-numbering"}),
        "notes.md": ("See \u00a7 4.2 of the plan.\n", {"external-cross-reference"}),
        "log.md": ("<!-- historical-record -->\nQuoted: \u00a7 4.2, " + viet + "\n", {"vietnamese-diacritics"}),
        "results-invariant/r1/stdout.txt": ("ran ../ho_so/luot-chay/" + unaccented + "\n", set()),
        "results/r1/stdout.txt": ("label " + viet + "\n", {"vietnamese-diacritics"}),
        "clean.md": ("Every number is generated, never typed.\n", set()),
        "Clean.java": ("/** The largest inner period. */\nclass Clean {}\n", set()),
        "image.bin": (None, set()),
    }
    with tempfile.TemporaryDirectory() as d:
        root = pathlib.Path(d)
        for name, (text, _) in planted.items():
            path = root / name
            path.parent.mkdir(parents=True, exist_ok=True)
            if text is None:
                path.write_bytes(b"\x89PNG\x00\x01\xff\xfe")
            else:
                path.write_text(text, encoding="utf-8")
        per_file, counts, binary = scan(root)
    failures = []
    for name, (_, expected) in planted.items():
        found = {f[1] for f in per_file.get(name, [])}
        if found != expected:
            failures.append(f"{name}: expected {sorted(expected) or 'nothing'}, found {sorted(found) or 'nothing'}")
    if binary != 1:
        failures.append(f"binary files skipped: {binary}, expected 1")
    expected_faults = sum(1 for _, e in planted.values() if e)
    print(f"self-test: {len(planted)} files planted, {expected_faults} with a fault, "
          f"{len(failures)} not handled as expected")
    for f in failures:
        print("  " + f)
    return 1 if failures else 0


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--root", default=str(ROOT), help="directory to scan; the repository by default")
    parser.add_argument("--quiet", action="store_true")
    parser.add_argument("--self-test", action="store_true")
    args = parser.parse_args()
    if args.self_test:
        return self_test()
    root = pathlib.Path(args.root).resolve()
    if not root.is_dir():
        print(f"{root.as_posix()} is not a directory", file=sys.stderr)
        return 2
    per_file, counts, binary = scan(root)
    if sum(counts.values()) == 0:
        print(f"no text file found under {root.as_posix()}", file=sys.stderr)
        return 2
    return 1 if report(per_file, counts, binary, args.quiet) else 0


if __name__ == "__main__":
    sys.exit(main())

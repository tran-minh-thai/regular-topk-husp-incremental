#!/usr/bin/env python3
# SPDX-License-Identifier: MIT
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

And one thing it no longer writes at all: an absolute path of the machine the
run was made on. Records used to carry the repository root and working
directory as absolute paths, and Maven's own output repeats the repository
root. That path names a user's home directory, means nothing on any other
machine, and is exactly what a published artifact must not carry. Paths are
now recorded relative to the repository root, and every occurrence of the
repository root or the home directory in the captured output is replaced by a
placeholder. The number of replacements is recorded, like the timing
redaction, so the scrubbing is visible rather than silent.

A run that produces both kinds of number writes them into two records with
the same run id: the machine-independent one under --into, and, with
--timing-into, a paired machine-dependent one. The command learns both
directories from the environment (RUN_RECORD_DIR, RUN_TIMING_DIR, RUN_ID),
which exist before it starts. A paired record under results/ is accepted only
on the declared measurement machine and with the Java runtime it locks:
results/MEASUREMENT_MACHINE.txt must hold the host id this tool records (a
short hash of a hardware identifier, so the identifier itself is never
published) and the exact java.runtime.version and java.vendor of the java the
command runs. Every timing of one paper then comes from one machine and one
Java runtime, and a rerun asked for in review can be placed next to them.

Usage:
    python3 tools/run_and_record.py --into results-invariant/some-question -- mvn -o test
    python3 tools/run_and_record.py --into results-invariant/q --timing-into results/q -- java ...
    python3 tools/run_and_record.py --print-host-id
"""

import argparse
import datetime
import hashlib
import json
import os
import pathlib
import platform
import re
import shutil
import subprocess
import tempfile
import sys

MACHINE_INDEPENDENT_TREES = {"results-invariant", "results-probe"}
MEASUREMENT_TREE = "results"
MEASUREMENT_MACHINE_FILE = "MEASUREMENT_MACHINE.txt"
HOST_ID_PREFIX = "hw-"
LEGACY_HOST_ID = re.compile(r"[0-9a-f]{12}")
JAVA_LOCK_KEYS = ("java.runtime.version", "java.vendor")
TIMING_LINE = re.compile(r"Time elapsed|Total time|Finished at|elapsed|^Ran \d+ tests? in ", re.IGNORECASE)
REDACTED = "[timing redacted: machine-dependent, not kept in this tree]"
ROOT_PLACEHOLDER = "<repository root>"
HOME_PLACEHOLDER = "<home>"
TEMP_PLACEHOLDER = "<temporary directory>"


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


RESULT_TREES = ("results", "results-invariant", "results-probe")


def tree_state(root):
    """'clean'; 'clean (N untracked result records)' when the only changes are new files under a result
    tree -- records of earlier runs not yet committed, as in a campaign; or 'MODIFIED (N files)'.

    Only the first two describe the code that ran. Untracked lines are listed one per file so a
    record directory counts by its files.
    """
    status = subprocess.run(["git", "status", "--porcelain", "--untracked-files=all"], capture_output=True,
                            text=True, cwd=root)
    lines = [line for line in status.stdout.splitlines() if line.strip()]
    results = [line for line in lines
               if line.startswith("?? ") and line[3:].strip('"').split("/", 1)[0] in RESULT_TREES]
    others = len(lines) - len(results)
    if others:
        return f"MODIFIED ({others} files)"
    return "clean" if not results else f"clean ({len(results)} untracked result records)"


def scrub_paths(text, root):
    """Replace the repository root, the system temporary directory, then the home directory, by placeholders.

    The root goes first because it lies inside the home directory: the other
    order would leave '<home>/...' fragments that still name the layout of
    this machine. Returns the scrubbed text and the number of replacements.
    """
    home = str(pathlib.Path.home())
    base = tempfile.gettempdir()
    temporary = sorted({base, os.path.realpath(base)} - {"/", ""}, key=len, reverse=True)
    count = 0
    pairs = [(str(root), ROOT_PLACEHOLDER)] + [(t, TEMP_PLACEHOLDER) for t in temporary] + [(home, HOME_PLACEHOLDER)]
    for absolute, placeholder in pairs:
        count += text.count(absolute)
        text = text.replace(absolute, placeholder)
    return text, count


def stale_classes(command, root):
    """The sources newer than their compiled class, when the command runs classes compiled in the tree.

    A run of `java -cp target/classes` executes whatever was compiled last, not the sources at
    the recorded commit. Sources restored after a temporary edit, without compiling again, make a
    run whose record names a clean commit while the code that ran was the edited one. Such a run
    is refused; the caller compiles first.
    """
    if not any("target/classes" in argument for argument in command):
        return []
    stale = []
    sources = root / "src" / "main" / "java"
    classes = root / "target" / "classes"
    for source in sorted(sources.rglob("*.java")):
        compiled = classes / source.relative_to(sources).with_suffix(".class")
        if not compiled.exists() or compiled.stat().st_mtime < source.stat().st_mtime:
            stale.append(source.relative_to(root).as_posix())
    return stale


def classes_digest(root):
    """sha256 over every compiled class, path and bytes, in path order."""
    digest = hashlib.sha256()
    classes = root / "target" / "classes"
    for path in sorted(classes.rglob("*.class")):
        digest.update(path.relative_to(classes).as_posix().encode())
        digest.update(path.read_bytes())
    return digest.hexdigest()


def parse_ioreg_platform_uuid(text):
    """IOPlatformUUID from `ioreg -rd1 -c IOPlatformExpertDevice`, or None."""
    match = re.search(r'"IOPlatformUUID"\s*=\s*"([^"]+)"', text or "")
    return match.group(1) if match else None


def machine_identifier():
    """(source, identifier): an identifier of this machine that does not change with the network, or
    (None, why it could not be read).

    The host name is not one. When no HostName is configured, macOS takes the host name from the network
    (DHCP or reverse DNS), and the measurement machine recorded two host ids fifteen minutes apart. The
    hardware UUID on macOS, MachineGuid on Windows and the machine id on Linux stay the same until the
    hardware or the operating system installation changes. The Windows branch has not been run on Windows.
    """
    system = platform.system()
    if system == "Darwin":
        try:
            output = subprocess.run(["ioreg", "-rd1", "-c", "IOPlatformExpertDevice"], capture_output=True,
                                    text=True, timeout=60).stdout
        except (OSError, subprocess.TimeoutExpired) as error:
            return None, f"ioreg could not run ({error})"
        uuid = parse_ioreg_platform_uuid(output)
        return ("IOPlatformUUID", uuid) if uuid else (None, "ioreg printed no IOPlatformUUID")
    if system == "Windows":
        try:
            import winreg
            with winreg.OpenKey(winreg.HKEY_LOCAL_MACHINE, r"SOFTWARE\Microsoft\Cryptography", 0,
                                winreg.KEY_READ | winreg.KEY_WOW64_64KEY) as key:
                guid = str(winreg.QueryValueEx(key, "MachineGuid")[0])
        except (ImportError, OSError) as error:
            return None, f"the registry value MachineGuid could not be read ({error})"
        return ("MachineGuid", guid) if guid.strip() else (None, "the registry value MachineGuid is empty")
    if system == "Linux":
        for path in ("/etc/machine-id", "/var/lib/dbus/machine-id"):
            try:
                text = pathlib.Path(path).read_text(encoding="utf-8").strip()
            except OSError:
                continue
            if text:
                return "machine-id", text
        return None, "neither /etc/machine-id nor /var/lib/dbus/machine-id holds an identifier"
    return None, f"no machine identifier is read on {system or 'this system'}"


def host_identity():
    """(host id, source of the identifier), or (None, why the identifier could not be read).

    The host id is HOST_ID_PREFIX and a short hash of the identifier: it tells machines apart without
    publishing the identifier. The prefix tells it from the old form, a bare hash of the host name.
    """
    source, identifier = machine_identifier()
    if source is None:
        return None, identifier
    return HOST_ID_PREFIX + hashlib.sha256(identifier.strip().lower().encode()).hexdigest()[:12], source


def host_id():
    return host_identity()[0]


def parse_java_properties(text):
    """java.runtime.version and java.vendor from `java -XshowSettings:properties -version`."""
    out = {}
    for key in JAVA_LOCK_KEYS:
        match = re.search(r"^\s*" + re.escape(key) + r"\s*=\s*(.+?)\s*$", text or "", re.M)
        out[key] = match.group(1) if match else None
    return out


def java_runtime(command=()):
    """java.runtime.version and java.vendor of the java a command runs: its first word when that is java,
    otherwise the java on the PATH. None for a value that cannot be read."""
    first = command[0] if command else ""
    name = re.split(r"[\\/]", first)[-1].lower()
    executable = shutil.which(first if name in ("java", "java.exe") else "java")
    if executable is None:
        return {key: None for key in JAVA_LOCK_KEYS}
    try:
        result = subprocess.run([executable, "-XshowSettings:properties", "-version"], capture_output=True,
                                text=True, timeout=60)
    except (OSError, subprocess.TimeoutExpired):
        return {key: None for key in JAVA_LOCK_KEYS}
    return parse_java_properties((result.stdout or "") + (result.stderr or ""))


def read_declaration(text):
    """What a measurement machine declaration states.

    Lines are 'key: value', for host_id, java.runtime.version and java.vendor; '#' starts a comment. A bare
    line of twelve hexadecimal digits is a host id of the old form (a hash of the host name), kept apart so a
    refusal can say so. Any other line, and a second value of a Java key, is listed as unreadable rather
    than skipped.
    """
    out = {"host_ids": [], "legacy_ids": [], "unreadable": []}
    out.update({key: None for key in JAVA_LOCK_KEYS})
    for number, raw in enumerate(text.splitlines(), 1):
        line = raw.strip()
        if not line or line.startswith("#"):
            continue
        key, separator, value = line.partition(":")
        key, value = key.strip(), value.strip()
        if separator and key == "host_id" and value:
            out["host_ids"].append(value)
        elif separator and key in JAVA_LOCK_KEYS and value and out[key] is None:
            out[key] = value
        elif not separator and LEGACY_HOST_ID.fullmatch(line):
            out["legacy_ids"].append(line)
        else:
            out["unreadable"].append(f"line {number}: {line}")
    return out


def machine_description():
    """CPU model and memory, read from the operating system; 'unavailable' when it cannot be read."""
    system = platform.system()
    if system == "Darwin":
        cpu = first_line(["sysctl", "-n", "machdep.cpu.brand_string"])
        memory = first_line(["sysctl", "-n", "hw.memsize"])
    elif system == "Linux":
        cpu = first_line(["sh", "-c", "grep -m1 'model name' /proc/cpuinfo | cut -d: -f2"])
        memory = first_line(["sh", "-c", "grep -m1 MemTotal /proc/meminfo"])
    elif system == "Windows":
        cpu = platform.processor() or "unavailable"
        memory = "unavailable"
    else:
        cpu, memory = "unavailable", "unavailable"
    return {"cpu": cpu.strip(), "memory": memory.strip(), "logical_cpus": os.cpu_count()}


def measurement_tree_refusal(timing_parent, root, command=()):
    """Why a paired record may not go under results/ on this machine with this command's Java runtime, or
    None when it may."""
    try:
        relative = timing_parent.resolve().relative_to(root.resolve())
    except ValueError:
        return None  # outside the repository: a probe kept elsewhere, not a measurement
    if not relative.parts or relative.parts[0] != MEASUREMENT_TREE:
        return None
    declared = root / MEASUREMENT_TREE / MEASUREMENT_MACHINE_FILE
    name = declared.relative_to(root).as_posix()
    here, detail = host_identity()
    if here is None:
        return f"this machine's identifier could not be read ({detail}), so it cannot be matched with {name}"
    if not declared.is_file():
        return (f"{name} does not exist; declare the measurement machine with "
                f"python3 tools/declare_measurement_machine.py --write (this machine's host id is {here})")
    declaration = read_declaration(declared.read_text(encoding="utf-8"))
    if declaration["unreadable"]:
        return f"{name} has lines that are not understood: {declaration['unreadable']}"
    if not declaration["host_ids"] and not declaration["legacy_ids"]:
        return f"{name} exists but declares no host id (this machine's is {here})"
    if here not in declaration["host_ids"]:
        if declaration["legacy_ids"] and not declaration["host_ids"]:
            return (f"{name} declares {declaration['legacy_ids']}, a host id of the old form: a hash of the host "
                    f"name, which macOS takes from the network, so it changes. This machine's host id is {here}. "
                    f"On the measurement machine run: python3 tools/declare_measurement_machine.py --write --replace")
        return (f"this machine (host id {here}) is not the declared measurement machine; {name} declares "
                f"{declaration['host_ids'] + declaration['legacy_ids']}")
    locked = tuple(declaration[key] for key in JAVA_LOCK_KEYS)
    if None in locked:
        return (f"{name} locks no Java runtime (no java.runtime.version or java.vendor line); declare the machine "
                f"again on it with python3 tools/declare_measurement_machine.py --write")
    runtime = java_runtime(command)
    current = tuple(runtime[key] for key in JAVA_LOCK_KEYS)
    if None in current:
        return (f"the Java runtime of this run could not be read (java -XshowSettings:properties -version), so it "
                f"cannot be matched with the one {name} locks")
    if current != locked:
        return (f"this run's Java runtime is {current[0]} ({current[1]}) and {name} locks {locked[0]} ({locked[1]}): "
                f"every timing of one paper comes from one Java runtime. Put the locked runtime first on the PATH")
    return None


def new_record_dirs(parents, stamp):
    """parent/run_id for every parent, with one run id free under all of them: stamp, or stamp-N.

    Created here and never written into twice. Runs started in the same second (in one checkout or
    in different checkouts sharing a timing directory) race for an id, so the id is taken by creating
    its directories, which fails if one exists already: on a collision the directories this call made
    for that id are removed and the next suffix is tried. Checking first and creating after would let
    two runs pick the same id and the slower one fail.
    """
    suffix = 1
    while True:
        run_id = stamp if suffix == 1 else f"{stamp}-{suffix}"
        created = []
        try:
            for parent in parents:
                parent.mkdir(parents=True, exist_ok=True)
                target = parent / run_id
                target.mkdir()
                created.append(target)
            return created
        except FileExistsError:
            for target in created:
                target.rmdir()
            suffix += 1


def relative_to_root(path, root):
    try:
        return pathlib.Path(path).resolve().relative_to(root.resolve()).as_posix()
    except ValueError:
        return "(outside the repository)"


def main():
    if sys.argv[1:] == ["--print-host-id"]:
        here, detail = host_identity()
        if here is None:
            print(f"unavailable: {detail}", file=sys.stderr)
            return 1
        print(here)
        return 0
    parser = argparse.ArgumentParser()
    parser.add_argument("--into", required=True, help="directory the run record is written under")
    parser.add_argument("--timing-into", default=None,
                        help="directory a paired machine-dependent record is written under (same run id)")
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
    timing_parent = pathlib.Path(args.timing_into).resolve() if args.timing_into else None
    if timing_parent is not None:
        if MACHINE_INDEPENDENT_TREES.intersection(timing_parent.parts):
            print(f"refusing to run: --timing-into {args.timing_into} lies in a machine-independent tree, "
                  f"where no timing may be kept", file=sys.stderr)
            return 2
        refusal = measurement_tree_refusal(timing_parent, root, command)
        if refusal:
            print(f"refusing to run: {refusal}", file=sys.stderr)
            return 2

    # The tree state that describes the code which ran is the state BEFORE the run. A command
    # may legitimately write into the tree (a tool writing its own report), and reading the
    # state afterwards would then call a clean run modified. The state after the run is kept
    # too, when it differs, so a command that altered tracked sources is still visible.
    stale = stale_classes(command, root)
    if stale:
        print(f"refusing to run: {len(stale)} source file(s) are newer than their compiled class, so the "
              f"classes that would run are not the sources at this commit; compile first (mvn -o -q compile). "
              f"First: {stale[:3]}", file=sys.stderr)
        return 2
    compiled_digest = classes_digest(root) if any("target/classes" in a for a in command) else None
    here, host_source = host_identity()
    runtime = java_runtime(command)
    tree_before = tree_state(root)
    commit = first_line(["git", "rev-parse", "HEAD"], cwd=root)
    started = datetime.datetime.now()
    # The record directories exist before the command starts, so it can write its own files into
    # them. Two runs started in the same second used to share one directory, the second overwriting
    # the first without a word; a second run in the same second now gets a suffix.
    parents = [target_parent] + ([timing_parent] if timing_parent is not None else [])
    created = new_record_dirs(parents, started.strftime("%Y%m%dT%H%M%S"))
    target = created[0]
    stamp = target.name
    timing_target = created[1] if timing_parent is not None else None
    child_env = dict(os.environ, RUN_RECORD_DIR=str(target), RUN_ID=stamp)
    if timing_target is not None:
        child_env["RUN_TIMING_DIR"] = str(timing_target)
    result = subprocess.run(command, capture_output=True, text=True, env=child_env)
    finished = datetime.datetime.now()
    tree_after = tree_state(root)
    if not re.fullmatch(r"[0-9a-f]{40}", commit):
        print(f"refusing to record: could not read HEAD of {root} ({commit})", file=sys.stderr)
        return 2

    stdout, stderr = result.stdout, result.stderr
    redacted = 0
    if machine_independent:
        stdout, n1 = redact_timing(stdout)
        stderr, n2 = redact_timing(stderr)
        redacted = n1 + n2
    stdout, p1 = scrub_paths(stdout, root)
    stderr, p2 = scrub_paths(stderr, root)
    recorded_command = []
    p3 = 0
    for argument in command:
        scrubbed, n = scrub_paths(argument, root)
        recorded_command.append(scrubbed)
        p3 += n
    scrubbed_paths = p1 + p2 + p3

    (target / "stdout.txt").write_text(stdout, encoding="utf-8")
    (target / "stderr.txt").write_text(stderr, encoding="utf-8")

    meta = {
        "run_id": stamp,
        "note": args.note,
        "command": recorded_command,
        "repository": root.name,
        "working_directory": relative_to_root(pathlib.Path.cwd(), root),
        "tree_kind": "machine-independent" if machine_independent else "machine-dependent",
        "timing_lines_redacted": redacted,
        "absolute_paths_scrubbed": scrubbed_paths,
        "exit_code": result.returncode,
        "started_at": started.isoformat(timespec="seconds"),
        "git_commit": commit,
        "git_tree": tree_before,
        "compiled_classes_sha256": compiled_digest,
        "host_id": here,
        "host_id_source": host_source,
        "machine_description": machine_description(),
        "platform": platform.platform(),
        "machine": platform.machine(),
        "python": platform.python_version(),
        "java": first_line(["java", "-version"]),
        "java_runtime_version": runtime["java.runtime.version"],
        "java_vendor": runtime["java.vendor"],
        "maven": first_line(["mvn", "-v"]),
    }
    if tree_after != tree_before:
        meta["git_tree_after_run"] = tree_after
    if not machine_independent:
        meta["finished_at"] = finished.isoformat(timespec="seconds")
    (target / "run_meta.json").write_text(json.dumps(meta, indent=2) + "\n", encoding="utf-8")
    if timing_target is not None:
        paired = dict(meta, tree_kind="machine-dependent", timing_lines_redacted=0,
                      finished_at=finished.isoformat(timespec="seconds"),
                      paired_with=relative_to_root(target, root))
        (timing_target / "run_meta.json").write_text(json.dumps(paired, indent=2) + "\n", encoding="utf-8")
        meta_note = relative_to_root(timing_target, root)
        meta["paired_timing_record"] = meta_note if meta_note != "(outside the repository)" else "(outside the repository)"
        (target / "run_meta.json").write_text(json.dumps(meta, indent=2) + "\n", encoding="utf-8")

    sys.stdout.write(result.stdout)
    sys.stderr.write(result.stderr)
    print(f"\nrecorded: {target}" + (f"  ({redacted} timing lines redacted)" if redacted else "")
          + (f"  ({scrubbed_paths} absolute paths scrubbed)" if scrubbed_paths else ""))
    return result.returncode


if __name__ == "__main__":
    sys.exit(main())

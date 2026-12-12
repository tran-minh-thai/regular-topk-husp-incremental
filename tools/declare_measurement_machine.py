#!/usr/bin/env python3
# SPDX-License-Identifier: MIT
"""Declare this machine as the project's measurement machine, and describe it.

Run it once, on the machine chosen to measure: running it there is the choice. It writes
results/MEASUREMENT_MACHINE.txt, which holds

* the host id that tools/run_and_record.py checks before it accepts anything under results/
  (a short hash of the hardware identifier; the identifier itself is written nowhere in this
  repository). It used to be a hash of the host name, which macOS takes from the network: the same
  machine recorded two host ids fifteen minutes apart;
* the Java runtime the recorder locks: the exact java.runtime.version and java.vendor of the java on
  the PATH. A timing under results/ is accepted only from that runtime, so every timing of one paper
  comes from one runtime and a rerun asked for in review sits next to them;
* comment lines describing the machine: CPU model, physical cores and logical processors, memory,
  operating system and version, architecture, GPU, and the Python, Java and Maven versions. They are
  the source of the platform description of every report; nobody types them by hand.

Python standard library only. Each operating system is read with its own tools: sysctl, sw_vers and
system_profiler on macOS; PowerShell (Get-CimInstance, which Windows PowerShell 5.1 has) on Windows;
/proc, /etc/os-release and lspci on Linux. A value that cannot be read is written as "unavailable",
never guessed.

Refusals: a declaration naming another host id, or a host id of the old form, is not overwritten,
because the measurement machine of a project is the one that ran its first measurement; nor is the
declaration of this machine when its Java runtime has changed, because that would move the lock. Nothing
is written when the machine identifier or the Java runtime cannot be read. --replace overrides the first
three, for a change made on purpose; the old declaration is then kept in the new file as comment lines.
After writing, the declaration is read back through the recorder, which must admit this machine.

Usage, from the repository root:
    python3 tools/declare_measurement_machine.py              # print the declaration, write nothing
    python3 tools/declare_measurement_machine.py --write      # write results/MEASUREMENT_MACHINE.txt
"""

import argparse
import csv
import datetime
import io
import os
import pathlib
import platform
import re
import shutil
import subprocess
import sys

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import run_and_record  # noqa: E402

ROOT = pathlib.Path(__file__).resolve().parent.parent
DECLARATION = pathlib.Path("results") / "MEASUREMENT_MACHINE.txt"
UNAVAILABLE = "unavailable"


def run(args):
    """Standard output of a command, or '' when it cannot run."""
    try:
        result = subprocess.run(args, capture_output=True, text=True, timeout=60)
    except (OSError, subprocess.TimeoutExpired):
        return ""
    return result.stdout if result.returncode == 0 else ""


def run_both(args):
    """Standard output and standard error together (java prints its version on standard error)."""
    try:
        result = subprocess.run(args, capture_output=True, text=True, timeout=60)
    except (OSError, subprocess.TimeoutExpired):
        return ""
    return (result.stdout or "") + (result.stderr or "")


# ---------------------------------------------------------------- parsing (pure, tested)

def gib(n_bytes):
    return f"{n_bytes / 1024 ** 3:.1f} GiB ({n_bytes} bytes)"


def parse_int(text):
    text = (text or "").strip()
    return int(text) if text.isdigit() else None


def parse_cim_csv(text):
    """Rows of ConvertTo-Csv -NoTypeInformation output, as dictionaries."""
    lines = [line for line in (text or "").splitlines() if line.strip() and not line.startswith("#TYPE")]
    return list(csv.DictReader(io.StringIO("\n".join(lines))))


def parse_proc_cpuinfo(text):
    """(model name, physical cores, logical processors) from /proc/cpuinfo.

    Physical cores are the distinct (physical id, core id) pairs; a file without those fields (some
    virtual machines) gives None rather than the logical count, which would be a different quantity.
    """
    model, cores, logical = None, set(), 0
    physical = core = None
    for line in (text or "").splitlines() + [""]:
        if not line.strip():
            if physical is not None and core is not None:
                cores.add((physical, core))
            physical = core = None
            continue
        key, _, value = line.partition(":")
        key, value = key.strip(), value.strip()
        if key == "processor":
            logical += 1
        elif key == "model name" and model is None:
            model = value
        elif key == "physical id":
            physical = value
        elif key == "core id":
            core = value
    return model, (len(cores) or None), (logical or None)


def parse_meminfo_bytes(text):
    """MemTotal of /proc/meminfo, which is in kibibytes, as bytes."""
    match = re.search(r"^MemTotal:\s+(\d+)\s*kB", text or "", re.M)
    return int(match.group(1)) * 1024 if match else None


def parse_os_release(text):
    match = re.search(r'^PRETTY_NAME="?([^"\n]*)"?', text or "", re.M)
    return match.group(1) if match else None


def parse_system_profiler_gpus(text):
    return [m.strip() for m in re.findall(r"Chipset Model:\s*(.+)", text or "")]


def parse_lspci_gpus(text):
    return [line.split(":", 2)[-1].strip() for line in (text or "").splitlines()
            if re.search(r"VGA compatible controller|3D controller|Display controller", line)]


def first_nonempty_line(text):
    for line in (text or "").splitlines():
        if line.strip():
            return line.strip()
    return None


# ---------------------------------------------------------------- probes (per operating system)

def describe_darwin():
    cpu = run(["sysctl", "-n", "machdep.cpu.brand_string"]).strip() or None
    memory = parse_int(run(["sysctl", "-n", "hw.memsize"]))
    version = run(["sw_vers", "-productVersion"]).strip()
    build = run(["sw_vers", "-buildVersion"]).strip()
    return {
        "cpu": cpu,
        "physical_cores": parse_int(run(["sysctl", "-n", "hw.physicalcpu"])),
        "logical_processors": parse_int(run(["sysctl", "-n", "hw.logicalcpu"])),
        "memory_bytes": memory,
        "os": f"macOS {version} (build {build})" if version else None,
        "gpus": parse_system_profiler_gpus(run(["system_profiler", "SPDisplaysDataType"])),
    }


def powershell(command):
    exe = shutil.which("powershell") or shutil.which("pwsh")
    return run([exe, "-NoProfile", "-NonInteractive", "-Command", command]) if exe else ""


def describe_windows():
    cpus = parse_cim_csv(powershell(
        "Get-CimInstance Win32_Processor | Select-Object Name,NumberOfCores,NumberOfLogicalProcessors"
        " | ConvertTo-Csv -NoTypeInformation"))
    system = parse_cim_csv(powershell(
        "Get-CimInstance Win32_ComputerSystem | Select-Object TotalPhysicalMemory | ConvertTo-Csv -NoTypeInformation"))
    osinfo = parse_cim_csv(powershell(
        "Get-CimInstance Win32_OperatingSystem | Select-Object Caption,Version,BuildNumber | ConvertTo-Csv -NoTypeInformation"))
    gpus = parse_cim_csv(powershell(
        "Get-CimInstance Win32_VideoController | Select-Object Name | ConvertTo-Csv -NoTypeInformation"))

    def total(field):
        values = [parse_int(row.get(field)) for row in cpus]
        return sum(values) if values and None not in values else None

    os_row = osinfo[0] if osinfo else {}
    return {
        "cpu": cpus[0].get("Name", "").strip() if cpus else None,
        "physical_cores": total("NumberOfCores"),
        "logical_processors": total("NumberOfLogicalProcessors"),
        "memory_bytes": parse_int(system[0].get("TotalPhysicalMemory")) if system else None,
        "os": f"{os_row.get('Caption', '').strip()} {os_row.get('Version', '').strip()} (build {os_row.get('BuildNumber', '').strip()})"
              if os_row else None,
        "gpus": [row.get("Name", "").strip() for row in gpus if row.get("Name", "").strip()],
    }


def describe_linux():
    def read(path):
        try:
            return pathlib.Path(path).read_text(encoding="utf-8", errors="replace")
        except OSError:
            return ""
    model, cores, logical = parse_proc_cpuinfo(read("/proc/cpuinfo"))
    return {
        "cpu": model,
        "physical_cores": cores,
        "logical_processors": logical,
        "memory_bytes": parse_meminfo_bytes(read("/proc/meminfo")),
        "os": parse_os_release(read("/etc/os-release")),
        "gpus": parse_lspci_gpus(run(["lspci"])),
    }


def describe_machine():
    system = platform.system()
    probe = {"Darwin": describe_darwin, "Windows": describe_windows, "Linux": describe_linux}.get(system)
    facts = probe() if probe else {}
    java = shutil.which("java")
    java_props = run_and_record.java_runtime()
    mvn = shutil.which("mvn") or shutil.which("mvn.cmd")
    facts.update({
        "system": system,
        "architecture": platform.machine() or None,
        "python": platform.python_version(),
        "java": first_nonempty_line(run_both([java, "-version"])) if java else None,
        "java_runtime_version": java_props.get("java.runtime.version"),
        "java_vendor": java_props.get("java.vendor"),
        "maven": first_nonempty_line(run_both([mvn, "-v"])) if mvn else None,
    })
    facts.setdefault("logical_processors", None)
    if facts.get("logical_processors") is None:
        facts["logical_processors"] = os.cpu_count()
    return facts


# ---------------------------------------------------------------- the declaration

def value(x):
    if x is None or x == "" or x == []:
        return UNAVAILABLE
    if isinstance(x, list):
        return "; ".join(x)
    return str(x)


def render(host, facts, now, previous_lines=()):
    memory = facts.get("memory_bytes")
    lines = [
        "# Measurement machine of this repository: tools/run_and_record.py admits a record under results/ only",
        "# on this host id and with this Java runtime. Written by tools/declare_measurement_machine.py.",
        f"host_id: {value(host)}",
        f"java.runtime.version: {value(facts.get('java_runtime_version'))}",
        f"java.vendor: {value(facts.get('java_vendor'))}",
        f"# declared {now}",
        f"# cpu: {value(facts.get('cpu'))} | physical cores: {value(facts.get('physical_cores'))}"
        f" | logical processors: {value(facts.get('logical_processors'))}",
        f"# memory: {gib(memory) if memory else UNAVAILABLE}",
        f"# os: {value(facts.get('os'))} | system: {value(facts.get('system'))}"
        f" | architecture: {value(facts.get('architecture'))}",
        f"# gpu: {value(facts.get('gpus'))}",
        f"# python: {value(facts.get('python'))} | maven: {value(facts.get('maven'))}",
        f"# java: {value(facts.get('java'))}",
    ]
    if previous_lines:
        lines.append("# replaced declaration, kept as it was:")
        lines += ["#   " + line for line in previous_lines]
    return "\n".join(lines) + "\n"


def plan_write(existing_text, host, runtime, replace):
    """(may write, previous lines to keep, reason). existing_text is None when there is no declaration yet;
    runtime is (java.runtime.version, java.vendor) of this machine."""
    if existing_text is None:
        return True, (), "no declaration yet"
    declared = run_and_record.read_declaration(existing_text)
    ids = declared["host_ids"] + declared["legacy_ids"]
    locked = tuple(declared[key] for key in run_and_record.JAVA_LOCK_KEYS)
    if not ids and not declared["unreadable"]:
        return True, (), "the declaration names no host id yet"
    if ids == [host] and not declared["legacy_ids"] and not declared["unreadable"]:
        if locked == tuple(runtime) or None in locked:
            return True, (), "same machine and Java runtime: the description is refreshed"
        if not replace:
            return False, (), (f"{DECLARATION.as_posix()} locks the Java runtime {locked[0]} ({locked[1]}) and this "
                               f"machine now runs {runtime[0]} ({runtime[1]}): timings recorded under the locked one "
                               f"would sit next to timings under this one. Put the locked runtime first on the PATH, "
                               f"or pass --replace if no timing was recorded under it")
    if replace:
        return True, tuple(existing_text.splitlines()), f"--replace: the declaration of {ids} is replaced and kept as comments"
    if declared["unreadable"]:
        return False, (), (f"{DECLARATION.as_posix()} has lines that are not understood: {declared['unreadable']}; "
                           f"pass --replace to replace it")
    if declared["legacy_ids"] and not declared["host_ids"]:
        return False, (), (f"{DECLARATION.as_posix()} declares {declared['legacy_ids']}, a host id of the old form: a "
                           f"hash of the host name, which macOS takes from the network, so it changes. This "
                           f"machine's host id is {host}. If this is the declared measurement machine, pass "
                           f"--replace; the old declaration is kept as comments")
    return False, (), (f"{DECLARATION.as_posix()} declares {ids}, and this machine's host id is {host}: the "
                       f"measurement machine is the one that ran the first measurement. Run this on that machine, "
                       f"or pass --replace if the machine was replaced on purpose")


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    parser.add_argument("--write", action="store_true", help=f"write {DECLARATION.as_posix()}")
    parser.add_argument("--replace", action="store_true", help="replace a declaration of another machine")
    parser.add_argument("--root", default=str(ROOT), help=argparse.SUPPRESS)
    args = parser.parse_args(argv)
    root = pathlib.Path(args.root)
    target = root / DECLARATION
    host, detail = run_and_record.host_identity()
    now = datetime.datetime.now().astimezone().isoformat(timespec="seconds")
    facts = describe_machine()
    runtime = (facts.get("java_runtime_version"), facts.get("java_vendor"))
    existing = target.read_text(encoding="utf-8") if target.is_file() else None
    ok, previous, reason = plan_write(existing, host, runtime, args.replace)
    text = render(host, facts, now, previous)
    print(text, end="")
    if not args.write:
        print("(printed only; pass --write to write the declaration)")
        return 0
    if host is None:
        print(f"refusing: this machine's identifier could not be read ({detail})", file=sys.stderr)
        return 1
    if None in runtime:
        print("refusing: the Java runtime could not be read (java -XshowSettings:properties -version); install "
              "the JDK the measurements will use and put it first on the PATH", file=sys.stderr)
        return 1
    if not ok:
        print("refusing: " + reason, file=sys.stderr)
        return 1
    target.parent.mkdir(parents=True, exist_ok=True)
    with open(target, "w", encoding="utf-8", newline="\n") as f:
        f.write(text)
    print(f"written {DECLARATION.as_posix()} ({reason})")
    refusal = run_and_record.measurement_tree_refusal(root / "results" / "check", root, ["java"])
    if refusal:
        print(f"the recorder does NOT admit this machine: {refusal}", file=sys.stderr)
        return 1
    print(f"checked: the recorder admits host id {host} with Java {runtime[0]} ({runtime[1]}) under results/")
    return 0


if __name__ == "__main__":
    sys.exit(main())

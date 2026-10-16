#!/usr/bin/env python3
"""Declare this machine as the project's measurement machine, and describe it.

Run it once, on the machine chosen to measure: running it there is the choice. It writes
results/MEASUREMENT_MACHINE.txt, which holds

* the host id that tools/run_and_record.py checks before it accepts anything under results/
  (a short hash of the host name; the name itself is written nowhere in this repository);
* comment lines describing the machine: CPU model, physical cores and logical processors, memory,
  operating system and version, architecture, GPU, and the Python, Java (exact runtime version and
  vendor) and Maven versions. They are the source of the platform description of every report;
  nobody types them by hand.

Python standard library only. Each operating system is read with its own tools: sysctl, sw_vers and
system_profiler on macOS; PowerShell (Get-CimInstance, which Windows PowerShell 5.1 has) on Windows;
/proc, /etc/os-release and lspci on Linux. A value that cannot be read is written as "unavailable",
never guessed.

Refusal: a declaration naming another host id is not overwritten, because the measurement machine of a
project is the one that ran its first measurement. --replace overrides it, for a machine replaced on
purpose; the old declaration is then kept in the new file as comment lines.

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


def parse_java_properties(text):
    """java.runtime.version and java.vendor from `java -XshowSettings:properties -version`."""
    out = {}
    for key in ("java.runtime.version", "java.vendor"):
        match = re.search(r"^\s*" + re.escape(key) + r"\s*=\s*(.+?)\s*$", text or "", re.M)
        out[key] = match.group(1) if match else None
    return out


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
    java_props = parse_java_properties(run_both([java, "-XshowSettings:properties", "-version"])) if java else {}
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
        host,
        f"# declared {now} by tools/declare_measurement_machine.py",
        f"# cpu: {value(facts.get('cpu'))} | physical cores: {value(facts.get('physical_cores'))}"
        f" | logical processors: {value(facts.get('logical_processors'))}",
        f"# memory: {gib(memory) if memory else UNAVAILABLE}",
        f"# os: {value(facts.get('os'))} | system: {value(facts.get('system'))}"
        f" | architecture: {value(facts.get('architecture'))}",
        f"# gpu: {value(facts.get('gpus'))}",
        f"# python: {value(facts.get('python'))} | maven: {value(facts.get('maven'))}",
        f"# java: {value(facts.get('java'))} | java.runtime.version: {value(facts.get('java_runtime_version'))}"
        f" | java.vendor: {value(facts.get('java_vendor'))}",
    ]
    if previous_lines:
        lines.append("# replaced declaration, kept as it was:")
        lines += ["#   " + line for line in previous_lines]
    return "\n".join(lines) + "\n"


def declared_ids(text):
    """The host ids a declaration names: its non-empty lines that are not comments (as run_and_record reads it)."""
    return [line.strip() for line in text.splitlines() if line.strip() and not line.lstrip().startswith("#")]


def plan_write(existing_text, host, replace):
    """(may write, previous lines to keep, reason). existing_text is None when there is no declaration yet."""
    if existing_text is None:
        return True, (), "no declaration yet"
    ids = declared_ids(existing_text)
    if not ids:
        return True, (), "the declaration names no host id yet"
    if ids == [host]:
        return True, (), "same machine: the description is refreshed"
    if replace:
        return True, tuple(existing_text.splitlines()), f"--replace: the declaration of {ids} is replaced and kept as comments"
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
    host = run_and_record.host_id()
    now = datetime.datetime.now().astimezone().isoformat(timespec="seconds")
    existing = target.read_text(encoding="utf-8") if target.is_file() else None
    ok, previous, reason = plan_write(existing, host, args.replace)
    text = render(host, describe_machine(), now, previous)
    print(text, end="")
    if not args.write:
        print("(printed only; pass --write to write the declaration)")
        return 0
    if not ok:
        print("refusing: " + reason, file=sys.stderr)
        return 1
    target.parent.mkdir(parents=True, exist_ok=True)
    with open(target, "w", encoding="utf-8", newline="\n") as f:
        f.write(text)
    print(f"written {DECLARATION.as_posix()} ({reason})")
    return 0


if __name__ == "__main__":
    sys.exit(main())

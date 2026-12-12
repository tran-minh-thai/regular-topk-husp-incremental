# SPDX-License-Identifier: MIT
"""Tests of tools/declare_measurement_machine.py and of the part of tools/run_and_record.py that reads its
declaration: parsers on fixed system outputs, the host id, the declaration, the refusals, the Java runtime
lock, and the declaration read back by the recorder, which is what it is for."""

import contextlib
import io
import pathlib
import platform
import sys
import tempfile
import unittest
from unittest import mock

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import declare_measurement_machine as dmm  # noqa: E402
import run_and_record  # noqa: E402

CPUINFO_TWO_SOCKETS = "\n\n".join(
    f"processor\t: {i}\nmodel name\t: Example CPU 9000\nphysical id\t: {i // 4}\ncore id\t: {(i // 2) % 2}"
    for i in range(8)) + "\n"
CPUINFO_NO_TOPOLOGY = "processor\t: 0\nmodel name\t: Virtual CPU\n\nprocessor\t: 1\nmodel name\t: Virtual CPU\n"
JAVA_PROPERTIES = """Property settings:
    java.home = /opt/jdk
    java.runtime.version = 25.0.4+7-LTS
    java.vendor = Eclipse Adoptium
    java.version = 25.0.4
openjdk version "25.0.4" 2025-07-15 LTS
"""
CIM_PROCESSOR = ('#TYPE Selected.Microsoft.Management.Infrastructure.CimInstance\n'
                 '"Name","NumberOfCores","NumberOfLogicalProcessors"\n'
                 '"AMD Ryzen 9 9950X 16-Core Processor","16","32"\n')
SYSTEM_PROFILER = "Graphics/Displays:\n\n    Apple M2:\n\n      Chipset Model: Apple M2\n      Type: GPU\n"
IOREG = ('+-o J413AP  <class IOPlatformExpertDevice, id 0x100000213, registered, matched, active, busy 0>\n'
         '    {\n'
         '      "IOPlatformSerialNumber" = "SERIAL0000"\n'
         '      "IOPlatformUUID" = "0A1B2C3D-4E5F-6071-8293-A4B5C6D7E8F9"\n'
         '    }\n')
LSPCI = ("00:02.0 VGA compatible controller: Intel Corporation UHD Graphics 630\n"
         "01:00.0 3D controller: NVIDIA Corporation GA102 [GeForce RTX 3090]\n"
         "00:1f.3 Audio device: Intel Corporation Cannon Lake PCH cAVS\n")


class Parsers(unittest.TestCase):

    def test_proc_cpuinfo_counts_distinct_cores_not_threads(self):
        # 2 sockets x 2 cores x 2 threads: 4 physical cores, 8 logical processors.
        self.assertEqual(("Example CPU 9000", 4, 8), dmm.parse_proc_cpuinfo(CPUINFO_TWO_SOCKETS))

    def test_proc_cpuinfo_without_topology_gives_no_core_count(self):
        self.assertEqual(("Virtual CPU", None, 2), dmm.parse_proc_cpuinfo(CPUINFO_NO_TOPOLOGY))

    def test_meminfo_is_in_kibibytes(self):
        self.assertEqual(16 * 1024 ** 3, dmm.parse_meminfo_bytes("MemTotal:       16777216 kB\nMemFree: 1 kB\n"))
        self.assertIsNone(dmm.parse_meminfo_bytes("MemFree: 1 kB\n"))

    def test_cim_csv_skips_the_type_line(self):
        rows = dmm.parse_cim_csv(CIM_PROCESSOR)
        self.assertEqual([{"Name": "AMD Ryzen 9 9950X 16-Core Processor", "NumberOfCores": "16",
                           "NumberOfLogicalProcessors": "32"}], rows)

    def test_java_runtime_version_and_vendor(self):
        self.assertEqual({"java.runtime.version": "25.0.4+7-LTS", "java.vendor": "Eclipse Adoptium"},
                         run_and_record.parse_java_properties(JAVA_PROPERTIES))
        self.assertEqual({"java.runtime.version": None, "java.vendor": None},
                         run_and_record.parse_java_properties(""))

    def test_ioreg_platform_uuid(self):
        self.assertEqual("0A1B2C3D-4E5F-6071-8293-A4B5C6D7E8F9", run_and_record.parse_ioreg_platform_uuid(IOREG))
        self.assertIsNone(run_and_record.parse_ioreg_platform_uuid('"IOPlatformSerialNumber" = "SERIAL0000"\n'))

    def test_gpus(self):
        self.assertEqual(["Apple M2"], dmm.parse_system_profiler_gpus(SYSTEM_PROFILER))
        self.assertEqual(["Intel Corporation UHD Graphics 630", "NVIDIA Corporation GA102 [GeForce RTX 3090]"],
                         dmm.parse_lspci_gpus(LSPCI))

    def test_os_release(self):
        self.assertEqual("Ubuntu 24.04.1 LTS", dmm.parse_os_release('NAME="Ubuntu"\nPRETTY_NAME="Ubuntu 24.04.1 LTS"\n'))


def identifier(value):
    return mock.patch.object(run_and_record, "machine_identifier", return_value=("IOPlatformUUID", value))


class HostId(unittest.TestCase):

    def test_the_host_id_does_not_follow_the_host_name(self):
        # The failure seen on the measurement machine: one machine, two host names fifteen minutes apart.
        ids = []
        for name in ("measurement-mac.local", "dhcp-10-0-0-17.example.net"):
            with mock.patch("socket.gethostname", return_value=name), mock.patch("platform.node", return_value=name):
                ids.append(run_and_record.host_id())
        self.assertEqual(ids[0], ids[1])

    def test_this_machine_has_an_identifier(self):
        if platform.system() not in ("Darwin", "Windows", "Linux"):
            self.skipTest(f"no identifier is read on {platform.system()}")
        source, value = run_and_record.machine_identifier()
        self.assertIsNotNone(source, value)
        self.assertRegex(run_and_record.host_id(), r"^hw-[0-9a-f]{12}$")

    def test_the_host_id_follows_the_identifier(self):
        with identifier("0A1B2C3D-4E5F-6071-8293-A4B5C6D7E8F9"):
            first = run_and_record.host_identity()
        with identifier(" 0a1b2c3d-4e5f-6071-8293-a4b5c6d7e8f9\n"):
            same = run_and_record.host_identity()
        with identifier("0A1B2C3D-4E5F-6071-8293-A4B5C6D7E8F0"):
            other = run_and_record.host_identity()
        self.assertEqual(first, same)
        self.assertEqual("IOPlatformUUID", first[1])
        self.assertRegex(first[0], r"^hw-[0-9a-f]{12}$")
        self.assertNotEqual(first[0], other[0])
        self.assertNotIn("0A1B2C3D", first[0])

    def test_an_unreadable_identifier_gives_no_host_id(self):
        with mock.patch.object(run_and_record, "machine_identifier", return_value=(None, "ioreg printed nothing")):
            self.assertEqual((None, "ioreg printed nothing"), run_and_record.host_identity())
            self.assertIsNone(run_and_record.host_id())


class ReadDeclaration(unittest.TestCase):

    def test_keys_comments_and_the_old_form(self):
        text = ("# a comment\nhost_id: hw-0123456789ab\njava.runtime.version: 27+35\n"
                "java.vendor: Eclipse Adoptium\n\n  # indented comment\n")
        read = run_and_record.read_declaration(text)
        self.assertEqual(["hw-0123456789ab"], read["host_ids"])
        self.assertEqual([], read["legacy_ids"])
        self.assertEqual("27+35", read["java.runtime.version"])
        self.assertEqual("Eclipse Adoptium", read["java.vendor"])
        self.assertEqual([], read["unreadable"])
        old = run_and_record.read_declaration("ed02f6cf74a5\n# declared by an earlier version\n")
        self.assertEqual((["ed02f6cf74a5"], []), (old["legacy_ids"], old["host_ids"]))

    def test_an_unknown_line_and_a_second_java_value_are_listed(self):
        read = run_and_record.read_declaration("host_id: hw-0123456789ab\nhost name: lab-mac\n"
                                               "java.vendor: A\njava.vendor: B\nnot an id\n")
        self.assertEqual(["line 2: host name: lab-mac", "line 4: java.vendor: B", "line 5: not an id"],
                         read["unreadable"])
        self.assertEqual("A", read["java.vendor"])


class Declaration(unittest.TestCase):

    FACTS = {"cpu": "Apple M2", "physical_cores": 8, "logical_processors": 8, "memory_bytes": 16 * 1024 ** 3,
             "os": "macOS 15.6 (build 24G84)", "system": "Darwin", "architecture": "arm64", "gpus": ["Apple M2"],
             "python": "3.12.4", "maven": "Apache Maven 3.9.11", "java": 'openjdk version "25.0.4" 2025-07-15 LTS',
             "java_runtime_version": "25.0.4+7-LTS", "java_vendor": "Eclipse Adoptium"}

    HOST = "hw-abc123def456"
    RUNTIME = ("25.0.4+7-LTS", "Eclipse Adoptium")

    def declaration(self, host=HOST, runtime=RUNTIME):
        return dmm.render(host, dict(self.FACTS, java_runtime_version=runtime[0], java_vendor=runtime[1]), "now")

    def test_the_host_id_and_the_java_lock_as_keys_every_fact_as_a_comment(self):
        text = dmm.render(self.HOST, self.FACTS, "2026-10-16T10:00:00+07:00")
        read = run_and_record.read_declaration(text)
        self.assertEqual(([self.HOST], [], []), (read["host_ids"], read["legacy_ids"], read["unreadable"]))
        self.assertEqual(self.RUNTIME, (read["java.runtime.version"], read["java.vendor"]))
        comments = "\n".join(line for line in text.splitlines() if line.startswith("#"))
        for expected in ("Apple M2", "physical cores: 8", "logical processors: 8", "16.0 GiB (17179869184 bytes)",
                         "macOS 15.6 (build 24G84)", "arm64", "3.12.4", "Apache Maven 3.9.11", "25.0.4"):
            self.assertIn(expected, comments)

    def test_an_unknown_value_is_written_as_unavailable(self):
        text = dmm.render(self.HOST, {}, "now")
        self.assertIn("# cpu: unavailable | physical cores: unavailable", text)
        self.assertIn("# memory: unavailable", text)
        self.assertEqual([self.HOST], run_and_record.read_declaration(text)["host_ids"])

    def test_write_rules(self):
        host, runtime = self.HOST, self.RUNTIME
        self.assertTrue(dmm.plan_write(None, host, runtime, False)[0])
        self.assertTrue(dmm.plan_write("# a comment only\n", host, runtime, False)[0])
        self.assertTrue(dmm.plan_write(self.declaration(), host, runtime, False)[0])
        other = self.declaration(host="hw-ffffffffffff")
        ok, previous, reason = dmm.plan_write(other, host, runtime, False)
        self.assertFalse(ok)
        self.assertIn("hw-ffffffffffff", reason)
        self.assertIn(host, reason)
        ok, previous, _ = dmm.plan_write(other, host, runtime, True)
        self.assertTrue(ok)
        self.assertEqual(tuple(other.splitlines()), previous)
        replaced = run_and_record.read_declaration(dmm.render(host, {}, "now", previous))
        self.assertEqual([host], replaced["host_ids"], "the replaced id must survive only as a comment")
        self.assertEqual([], replaced["unreadable"])

    def test_the_old_form_is_replaced_only_on_purpose(self):
        old = "ed02f6cf74a5\n# declared 2026-10-16 by tools/declare_measurement_machine.py\n"
        ok, _, reason = dmm.plan_write(old, self.HOST, self.RUNTIME, False)
        self.assertFalse(ok)
        self.assertIn("old form", reason)
        self.assertIn("--replace", reason)
        ok, previous, _ = dmm.plan_write(old, self.HOST, self.RUNTIME, True)
        self.assertTrue(ok)
        read = run_and_record.read_declaration(dmm.render(self.HOST, {}, "now", previous))
        self.assertEqual(([self.HOST], []), (read["host_ids"], read["legacy_ids"]))
        self.assertIn("#   ed02f6cf74a5", dmm.render(self.HOST, {}, "now", previous))

    def test_a_changed_java_runtime_does_not_move_the_lock(self):
        for changed in (("27+35", "Eclipse Adoptium"), ("25.0.4+7-LTS", "Microsoft")):
            ok, _, reason = dmm.plan_write(self.declaration(), self.HOST, changed, False)
            self.assertFalse(ok, changed)
            self.assertIn(changed[0], reason)
            self.assertIn(self.RUNTIME[0], reason)
            self.assertTrue(dmm.plan_write(self.declaration(), self.HOST, changed, True)[0])

    def test_unreadable_lines_are_not_overwritten_quietly(self):
        ok, _, reason = dmm.plan_write("host_id: hw-abc123def456\nsomething else\n", self.HOST, self.RUNTIME, False)
        self.assertFalse(ok)
        self.assertIn("something else", reason)


def runtime(version, vendor):
    return mock.patch.object(run_and_record, "java_runtime",
                             return_value={"java.runtime.version": version, "java.vendor": vendor})


class WithTheRecorder(unittest.TestCase):
    """The declaration written here is accepted by run_and_record on this machine, with this Java runtime, and
    in no other case. The first two tests use the real identifier and the real java on the PATH."""

    UUID = "0A1B2C3D-4E5F-6071-8293-A4B5C6D7E8F9"

    def quiet_main(self, argv):
        with contextlib.redirect_stdout(io.StringIO()), contextlib.redirect_stderr(io.StringIO()):
            return dmm.main(argv)

    def refusal(self, root):
        return run_and_record.measurement_tree_refusal(root / "results" / "x", root, ["java", "-version"])

    def declare(self, root, text):
        (root / "results").mkdir(exist_ok=True)
        (root / "results" / "MEASUREMENT_MACHINE.txt").write_text(text, encoding="utf-8")

    def this_machine(self):
        with identifier(self.UUID):
            return run_and_record.host_id()

    def test_written_declaration_admits_this_machine_under_results(self):
        with tempfile.TemporaryDirectory() as d:
            root = pathlib.Path(d)
            self.assertIn("does not exist", self.refusal(root))
            self.assertEqual(0, self.quiet_main(["--write", "--root", d]))
            self.assertIsNone(self.refusal(root))
            self.assertEqual(0, self.quiet_main(["--write", "--root", d]), "declaring again on this machine")

    def test_a_declaration_of_another_machine_is_not_overwritten(self):
        with tempfile.TemporaryDirectory() as d:
            root = pathlib.Path(d)
            other = "host_id: hw-ffffffffffff\njava.runtime.version: 1\njava.vendor: V\n# another machine\n"
            self.declare(root, other)
            self.assertEqual(1, self.quiet_main(["--write", "--root", d]))
            self.assertEqual(other, (root / "results" / "MEASUREMENT_MACHINE.txt").read_text(encoding="utf-8"))
            self.assertIn("is not the declared measurement machine", self.refusal(root))

    def test_outside_results_nothing_is_checked(self):
        with tempfile.TemporaryDirectory() as d:
            root = pathlib.Path(d)
            for tree in ("results-invariant", "results-probe"):
                self.assertIsNone(run_and_record.measurement_tree_refusal(root / tree / "x", root, ["java"]))

    def test_the_old_form_is_refused_with_its_remedy(self):
        # Even with the Java runtime locked next to it, an id of the old form admits nothing.
        with tempfile.TemporaryDirectory() as d, identifier(self.UUID), runtime("27+35", "Eclipse Adoptium"):
            root = pathlib.Path(d)
            self.declare(root, "ed02f6cf74a5\njava.runtime.version: 27+35\njava.vendor: Eclipse Adoptium\n")
            refusal = self.refusal(root)
            self.assertIsNotNone(refusal)
            self.assertIn("old form", refusal)
            self.assertIn("--write --replace", refusal)

    def test_the_java_runtime_is_locked_exactly(self):
        with tempfile.TemporaryDirectory() as d, identifier(self.UUID):
            root = pathlib.Path(d)
            self.declare(root, f"host_id: {self.this_machine()}\njava.runtime.version: 27+35\n"
                               f"java.vendor: Eclipse Adoptium\n")
            with runtime("27+35", "Eclipse Adoptium"):
                self.assertIsNone(self.refusal(root))
            for version, vendor in (("27.0.1+8", "Eclipse Adoptium"), ("27+35", "Homebrew"), ("27+36", "Oracle")):
                with runtime(version, vendor):
                    refusal = self.refusal(root)
                    self.assertIsNotNone(refusal, (version, vendor))
                    self.assertIn(f"{version} ({vendor})", refusal)
                    self.assertIn("27+35 (Eclipse Adoptium)", refusal)
            with runtime(None, None):
                self.assertIn("could not be read", self.refusal(root))

    def test_a_declaration_without_the_java_lock_admits_nothing(self):
        with tempfile.TemporaryDirectory() as d, identifier(self.UUID), runtime("27+35", "Eclipse Adoptium"):
            root = pathlib.Path(d)
            for text in (f"host_id: {self.this_machine()}\n", f"host_id: {self.this_machine()}\njava.vendor: X\n"):
                self.declare(root, text)
                self.assertIn("locks no Java runtime", self.refusal(root))

    def test_unreadable_lines_and_an_empty_declaration_admit_nothing(self):
        with tempfile.TemporaryDirectory() as d, identifier(self.UUID), runtime("27+35", "Eclipse Adoptium"):
            root = pathlib.Path(d)
            lock = "java.runtime.version: 27+35\njava.vendor: Eclipse Adoptium\n"
            self.declare(root, f"host_id: {self.this_machine()}\n{lock}hostname: lab-mac\n")
            self.assertIn("not understood", self.refusal(root))
            self.declare(root, "# only comments\n" + lock)
            self.assertIn("declares no host id", self.refusal(root))

    def test_an_unreadable_identifier_admits_nothing_and_declares_nothing(self):
        unreadable = mock.patch.object(run_and_record, "machine_identifier",
                                       return_value=(None, "ioreg printed no IOPlatformUUID"))
        with tempfile.TemporaryDirectory() as d, unreadable:
            root = pathlib.Path(d)
            self.assertEqual(1, self.quiet_main(["--write", "--root", d]))
            self.assertFalse((root / "results" / "MEASUREMENT_MACHINE.txt").exists())
            self.declare(root, "host_id: hw-ffffffffffff\njava.runtime.version: 1\njava.vendor: V\n")
            self.assertIn("ioreg printed no IOPlatformUUID", self.refusal(root))

    def test_an_unreadable_java_runtime_declares_nothing(self):
        with tempfile.TemporaryDirectory() as d, runtime(None, None):
            self.assertEqual(1, self.quiet_main(["--write", "--root", d]))
            self.assertFalse((pathlib.Path(d) / "results" / "MEASUREMENT_MACHINE.txt").exists())

    def test_printing_writes_nothing(self):
        with tempfile.TemporaryDirectory() as d:
            self.assertEqual(0, self.quiet_main(["--root", d]))
            self.assertFalse((pathlib.Path(d) / "results" / "MEASUREMENT_MACHINE.txt").exists())


if __name__ == "__main__":
    unittest.main()

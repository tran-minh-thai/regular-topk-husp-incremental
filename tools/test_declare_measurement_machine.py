"""Tests of tools/declare_measurement_machine.py: parsers on fixed system outputs, the declaration, the refusal,
and the declaration read back by tools/run_and_record.py, which is what it is for."""

import contextlib
import io
import pathlib
import sys
import tempfile
import unittest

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
                         dmm.parse_java_properties(JAVA_PROPERTIES))
        self.assertEqual({"java.runtime.version": None, "java.vendor": None}, dmm.parse_java_properties(""))

    def test_gpus(self):
        self.assertEqual(["Apple M2"], dmm.parse_system_profiler_gpus(SYSTEM_PROFILER))
        self.assertEqual(["Intel Corporation UHD Graphics 630", "NVIDIA Corporation GA102 [GeForce RTX 3090]"],
                         dmm.parse_lspci_gpus(LSPCI))

    def test_os_release(self):
        self.assertEqual("Ubuntu 24.04.1 LTS", dmm.parse_os_release('NAME="Ubuntu"\nPRETTY_NAME="Ubuntu 24.04.1 LTS"\n'))


class Declaration(unittest.TestCase):

    FACTS = {"cpu": "Apple M2", "physical_cores": 8, "logical_processors": 8, "memory_bytes": 16 * 1024 ** 3,
             "os": "macOS 15.6 (build 24G84)", "system": "Darwin", "architecture": "arm64", "gpus": ["Apple M2"],
             "python": "3.12.4", "maven": "Apache Maven 3.9.11", "java": 'openjdk version "25.0.4" 2025-07-15 LTS',
             "java_runtime_version": "25.0.4+7-LTS", "java_vendor": "Eclipse Adoptium"}

    def test_one_host_id_and_every_fact_as_a_comment(self):
        text = dmm.render("abc123def456", self.FACTS, "2026-10-16T10:00:00+07:00")
        self.assertEqual(["abc123def456"], dmm.declared_ids(text))
        for expected in ("Apple M2", "physical cores: 8", "logical processors: 8", "16.0 GiB (17179869184 bytes)",
                         "macOS 15.6 (build 24G84)", "arm64", "3.12.4", "Apache Maven 3.9.11", "25.0.4+7-LTS",
                         "Eclipse Adoptium"):
            self.assertIn(expected, text)

    def test_an_unknown_value_is_written_as_unavailable(self):
        text = dmm.render("abc123def456", {}, "now")
        self.assertIn("# cpu: unavailable | physical cores: unavailable", text)
        self.assertIn("# memory: unavailable", text)
        self.assertEqual(["abc123def456"], dmm.declared_ids(text))

    def test_write_rules(self):
        host = "abc123def456"
        self.assertTrue(dmm.plan_write(None, host, False)[0])
        self.assertTrue(dmm.plan_write("# a comment only\n", host, False)[0])
        self.assertTrue(dmm.plan_write(host + "\n# old description\n", host, False)[0])
        ok, previous, reason = dmm.plan_write("ffffffffffff\n# another machine\n", host, False)
        self.assertFalse(ok)
        self.assertIn("ffffffffffff", reason)
        self.assertIn(host, reason)
        ok, previous, _ = dmm.plan_write("ffffffffffff\n# another machine\n", host, True)
        self.assertTrue(ok)
        self.assertEqual(("ffffffffffff", "# another machine"), previous)
        replaced = dmm.render(host, {}, "now", previous)
        self.assertEqual([host], dmm.declared_ids(replaced), "the replaced id must survive only as a comment")


class WithTheRecorder(unittest.TestCase):
    """The declaration written here is accepted by run_and_record on this machine, and only on this machine."""

    def quiet_main(self, argv):
        with contextlib.redirect_stdout(io.StringIO()), contextlib.redirect_stderr(io.StringIO()):
            return dmm.main(argv)

    def test_written_declaration_admits_this_machine_under_results(self):
        with tempfile.TemporaryDirectory() as d:
            root = pathlib.Path(d)
            self.assertIsNotNone(run_and_record.measurement_tree_refusal(root / "results" / "x", root))
            self.assertEqual(0, self.quiet_main(["--write", "--root", d]))
            self.assertIsNone(run_and_record.measurement_tree_refusal(root / "results" / "x", root))

    def test_a_declaration_of_another_machine_is_not_overwritten(self):
        with tempfile.TemporaryDirectory() as d:
            root = pathlib.Path(d)
            (root / "results").mkdir()
            other = "ffffffffffff\n# another machine\n"
            (root / "results" / "MEASUREMENT_MACHINE.txt").write_text(other, encoding="utf-8")
            self.assertEqual(1, self.quiet_main(["--write", "--root", d]))
            self.assertEqual(other, (root / "results" / "MEASUREMENT_MACHINE.txt").read_text(encoding="utf-8"))
            self.assertIsNotNone(run_and_record.measurement_tree_refusal(root / "results" / "x", root))

    def test_printing_writes_nothing(self):
        with tempfile.TemporaryDirectory() as d:
            self.assertEqual(0, self.quiet_main(["--root", d]))
            self.assertFalse((pathlib.Path(d) / "results" / "MEASUREMENT_MACHINE.txt").exists())


if __name__ == "__main__":
    unittest.main()

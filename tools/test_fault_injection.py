# SPDX-License-Identifier: MIT
"""Tests of the redaction of the lines a fault-injection report keeps."""

import pathlib
import sys
import unittest

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import fault_injection  # noqa: E402


class RedactLine(unittest.TestCase):

    def test_a_temporary_directory_with_duration_like_segments_is_removed(self):
        temporary = fault_injection.temporary_directories()[0]
        line = f"[ERROR] T.m:261 reference {temporary}/junit119/inv-x.csv took 12 ms"
        out = fault_injection.redact_line(line)
        self.assertNotIn(temporary, out)
        self.assertIn("<temporary directory>/junit119/inv-x.csv", out)
        self.assertIn("<duration>", out)

    def test_a_path_whose_segment_reads_as_a_duration(self):
        # The case that leaked: the temporary root itself holds a segment that reads as a duration ("8s").
        # Patched, so the test does not depend on the name this machine gives its temporary directory.
        from unittest import mock
        with mock.patch.object(fault_injection, "temporary_directories", return_value=["/scratch/8s/ab_c/T"]):
            out = fault_injection.redact_line("[ERROR] reference /scratch/8s/ab_c/T/junit1/x.csv in 3 ms")
        self.assertEqual("[ERROR] reference <temporary directory>/junit1/x.csv in <duration>", out)

class CommandOutput(unittest.TestCase):

    def test_a_version_printed_on_standard_error_is_read(self):
        out = fault_injection.command_output([sys.executable, "-c", "import sys; sys.stderr.write('version 9\\n')"])
        self.assertEqual("version 9", out)

    def test_standard_output_comes_first(self):
        out = fault_injection.command_output([sys.executable, "-c", "print('out'); import sys; sys.stderr.write('err')"])
        self.assertEqual("out", out)

    def test_a_command_printing_nothing_is_unavailable(self):
        self.assertEqual("unavailable", fault_injection.command_output([sys.executable, "-c", "pass"]))


if __name__ == "__main__":
    unittest.main()

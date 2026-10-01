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

if __name__ == "__main__":
    unittest.main()

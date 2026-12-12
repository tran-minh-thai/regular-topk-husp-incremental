# SPDX-License-Identifier: MIT
"""Tests of the run-id reservation of tools/run_and_record.py."""

import pathlib
import sys
import tempfile
import threading
import unittest

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import run_and_record  # noqa: E402


class RunIds(unittest.TestCase):

    def test_an_id_taken_under_any_parent_is_skipped_and_nothing_is_left_behind(self):
        with tempfile.TemporaryDirectory() as d:
            a, b = pathlib.Path(d) / "a", pathlib.Path(d) / "b"
            (b / "20261001T000000").mkdir(parents=True)
            made = run_and_record.new_record_dirs([a, b], "20261001T000000")
            self.assertEqual([p.name for p in made], ["20261001T000000-2", "20261001T000000-2"])
            self.assertFalse((a / "20261001T000000").exists(), "the id taken under b was created under a")

    def test_runs_started_in_the_same_second_get_distinct_ids(self):
        with tempfile.TemporaryDirectory() as d:
            a, b = pathlib.Path(d) / "a", pathlib.Path(d) / "b"
            ids, errors = [], []
            start = threading.Barrier(12)

            def reserve():
                try:
                    start.wait()
                    made = run_and_record.new_record_dirs([a, b], "20261001T000000")
                    ids.append((made[0].name, made[1].name))
                except Exception as e:  # noqa: BLE001 - every failure is the finding
                    errors.append(repr(e))

            threads = [threading.Thread(target=reserve) for _ in range(12)]
            for t in threads:
                t.start()
            for t in threads:
                t.join()
            self.assertEqual([], errors)
            self.assertEqual(12, len({x for x, _ in ids}), ids)
            self.assertTrue(all(x == y for x, y in ids), "one run got different ids under the two parents")
            self.assertEqual(12, len(list(a.iterdir())))
            self.assertEqual(12, len(list(b.iterdir())))


if __name__ == "__main__":
    unittest.main()

# SPDX-License-Identifier: MIT
"""Tests of datasets/compare_manifests.py on small hand-made manifests."""

import json
import pathlib
import sys
import tempfile
import unittest

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import compare_manifests  # noqa: E402


def manifest(sha="aa", tool="t1"):
    part = {k: 1 for k in compare_manifests.KEYS}
    part.update({"part": 0, "file": "part-000.csv", "sha256": sha})
    return {"source": {"full": {"sha256": "ff"}}, "parts": [part], "tool_sha256": tool}


class CompareManifests(unittest.TestCase):

    def tree(self, files):
        root = pathlib.Path(tempfile.mkdtemp())
        for name, body in files.items():
            (root / name).parent.mkdir(parents=True, exist_ok=True)
            (root / name).write_text(json.dumps(body))
        return str(root)

    def test_equal_builds_pass_and_another_tool_version_is_not_a_difference(self):
        a = self.tree({"S/new-K100.json": manifest()})
        b = self.tree({"S/new-K100.json": manifest(tool="t2")})
        self.assertEqual(0, compare_manifests.main([a, b]))

    def test_a_part_that_differs_fails(self):
        a = self.tree({"S/new-K100.json": manifest()})
        b = self.tree({"S/new-K100.json": manifest(sha="bb")})
        self.assertEqual(1, compare_manifests.main([a, b]))
        self.assertEqual(1, compare_manifests.main(["--rebuilt-only", a, b]))

    def test_a_retired_split_not_rebuilt(self):
        a = self.tree({"S/new-K100.json": manifest(), "S/day-D19.json": manifest()})
        b = self.tree({"S/new-K100.json": manifest()})
        self.assertEqual(1, compare_manifests.main([a, b]))
        self.assertEqual(0, compare_manifests.main(["--rebuilt-only", a, b]))

    def test_a_rebuilt_split_the_repository_does_not_hold_fails(self):
        a = self.tree({"S/new-K100.json": manifest()})
        b = self.tree({"S/new-K100.json": manifest(), "S/new-K7.json": manifest()})
        self.assertEqual(1, compare_manifests.main(["--rebuilt-only", a, b]))

    def test_nothing_compared_fails(self):
        a = self.tree({"S/day-D19.json": manifest()})
        b = self.tree({})
        self.assertEqual(1, compare_manifests.main(["--rebuilt-only", a, b]))


if __name__ == "__main__":
    unittest.main()

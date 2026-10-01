"""Tests of export_numbers.py against values written out by hand.

Run from the datasets/ directory:  python3 -m unittest test_export_numbers -v
"""

import hashlib
import json
import pathlib
import tempfile
import unittest

import export_numbers as ex

HEADER = "customer_id,timestamp,item_id,quantity,unit_profit\n"


def part_record(root, index, rows):
    """Writes one part file and returns its manifest record."""
    rel = f"X/split/part-{index:03d}.csv"
    data = (HEADER + "".join(rows)).encode("utf-8")
    (root / rel).parent.mkdir(parents=True, exist_ok=True)
    (root / rel).write_bytes(data)
    events = len({tuple(r.split(",", 2)[:2]) for r in rows})
    return {"part": index, "file": rel, "bytes": len(data), "sha256": hashlib.sha256(data).hexdigest(),
            "events": events}


class RatioTest(unittest.TestCase):

    def test_extremes_are_compared_exactly(self):
        # 33/100 < 1/3 < 2/5, compared by integer cross-products.
        rs = [ex.ratio(1, 3), ex.ratio(33, 100), ex.ratio(2, 5)]
        self.assertEqual(ex.extreme(rs, lambda a, b: a < b), ex.ratio(33, 100))
        self.assertEqual(ex.extreme(rs, lambda a, b: a > b), ex.ratio(2, 5))


class LineOrderSubsetTest(unittest.TestCase):

    def build(self, root):
        # Five sequences S1..S5; 40% of 5 = 2 lines: S1 and S2.
        # Part 0: S1 one event (two item rows), S3 one event.
        # Part 1: S2 one event only -> wholly inside, share 1/1.
        # Part 2: S1 one event, S4 one event, S5 one event -> share 1/3.
        parts = [
            part_record(root, 0, ["S1,1,7,1,2\n", "S1,1,8,1,2\n", "S3,2,7,1,2\n"]),
            part_record(root, 1, ["S2,3,7,1,2\n"]),
            part_record(root, 2, ["S1,4,7,1,2\n", "S4,5,7,1,2\n", "S5,6,8,2,2\n"]),
        ]
        return {"totals": {"sequences": 5}, "parts": parts}

    def test_shares_are_recomputed_from_the_parts(self):
        with tempfile.TemporaryDirectory() as d:
            root = pathlib.Path(d)
            whole = self.build(root)
            got = ex.line_order_subset(whole, root, 40)
        # Events: 2 + 1 + 3 = 6; of S1, S2: S1 (part 0), S2 (part 1), S1 (part 2) = 3.
        self.assertEqual(got["sequences"], 2)
        self.assertEqual(got["events"], 3)
        self.assertEqual(got["event_share"], ex.ratio(3, 6))
        self.assertEqual(got["increment_share_min"], ex.ratio(1, 3))
        self.assertEqual(got["increment_share_max"], ex.ratio(1, 1))
        self.assertEqual(got["increments_wholly_inside"], 1)

    def test_a_part_that_is_not_the_recorded_file_is_refused(self):
        with tempfile.TemporaryDirectory() as d:
            root = pathlib.Path(d)
            whole = self.build(root)
            path = root / whole["parts"][2]["file"]
            path.write_bytes(path.read_bytes().replace(b"S5,6", b"S2,6"))
            with self.assertRaises(SystemExit):
                ex.line_order_subset(whole, root, 40)


class ProfileTest(unittest.TestCase):

    def test_the_initial_part_k_increments_would_leave(self):
        with tempfile.TemporaryDirectory() as d:
            manifests = pathlib.Path(d)
            (manifests / "D").mkdir()
            profile = {"events": 1000, "by_w0": [
                {"w0": 1, "initial_periods": 1, "increments": 101, "initial_sequences": 5, "initial_events": 7},
                {"w0": 2, "initial_periods": 2, "increments": 100, "initial_sequences": 9, "initial_events": 17}]}
            (manifests / "D" / "profile-week.json").write_text(json.dumps(profile))
            got = ex.with_k_increments(ex.Inputs(manifests), "D", "week", 100)
        self.assertEqual(got, {"increments": 100, "w0": 2, "initial_periods": 2, "initial_sequences": 9,
                               "initial_events": 17, "event_share": ex.ratio(17, 1000)})


class RealDatasetTest(unittest.TestCase):

    def test_the_initial_range_starts_at_the_first_period(self):
        manifest = {"protocol": "week", "increments": 3,
                    "initial": {"weeks": "1..11", "sequences": 4, "events": 9},
                    "totals": {"sequences": 10, "events": 30},
                    "parts": [{"part": 0, "events": 9}, {"part": 1, "events": 5}, {"part": 2, "events": 0},
                              {"part": 3, "events": 16}]}
        with tempfile.TemporaryDirectory() as d:
            manifests = pathlib.Path(d)
            (manifests / "D").mkdir()
            (manifests / "D" / "week-W11.json").write_text(json.dumps(manifest))
            got = ex.real_dataset(ex.Inputs(manifests), "D", "week-W11")
        self.assertEqual(got["initial_periods"], 11)
        self.assertEqual((got["empty_increments"], got["empty_increment_indices"]), (1, [2]))


if __name__ == "__main__":
    unittest.main()

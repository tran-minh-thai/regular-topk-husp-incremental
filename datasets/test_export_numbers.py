# SPDX-License-Identifier: MIT
"""Tests of export_numbers.py against values written out by hand.

Run from the datasets/ directory:  python3 -m unittest test_export_numbers -v
"""

import unittest

import export_numbers as ex


def manifest(parts, drops=None, **extra):
    """A manifest of a split: parts as (new_sequences, extended_sequences, events, rows, utility)."""
    records = [{"part": i, "new_sequences": n, "extended_sequences": x, "events": e, "rows": r, "utility": u}
               for i, (n, x, e, r, u) in enumerate(parts)]
    return dict({"dataset": "X", "source": {"release": "r1"}, "filters_and_drops": drops or {},
                 "increments": len(parts) - 1,
                 "initial": {"sequences": parts[0][0], "events": parts[0][2]},
                 "totals": {"sequences": sum(p[0] for p in parts), "events": sum(p[2] for p in parts),
                            "utility": sum(p[4] for p in parts), "distinct_items": 7},
                 "parts": records}, **extra)


class DatasetTest(unittest.TestCase):

    def test_numbers_of_a_split(self):
        # Initial 4 sequences with 10 events and 25 item occurrences; two increments of 2 and 1 sequences.
        m = manifest([(4, 0, 10, 25, 100), (2, 0, 3, 6, 20), (1, 0, 2, 9, 5)],
                     drops={"repeated item in an event, quantities summed": 3})
        d = ex.dataset(m)
        self.assertEqual((d["sequences"], d["events"], d["item_occurrences"], d["utility"]), (7, 15, 40, 125))
        self.assertEqual(d["events_per_sequence"], {"num": 15, "den": 7})
        self.assertEqual(d["items_per_event"], {"num": 40, "den": 15})
        self.assertEqual(d["initial_share"], {"num": 4, "den": 7})
        self.assertEqual((d["new_sequences_per_increment_min"], d["new_sequences_per_increment_max"]), (1, 2))
        self.assertEqual((d["distinct_items"], d["merged_repeated_items"], d["increments"]), (7, 3, 2))

    def test_a_split_that_extends_a_sequence_is_refused(self):
        m = manifest([(4, 0, 10, 25, 100), (1, 1, 3, 6, 20)])
        with self.assertRaises(SystemExit):
            ex.dataset(m)


if __name__ == "__main__":
    unittest.main()

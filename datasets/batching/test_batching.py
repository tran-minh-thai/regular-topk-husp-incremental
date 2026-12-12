# SPDX-License-Identifier: MIT
"""Tests of the growth protocols and of the retail assembly, against values written out by hand.

Run from the datasets/ directory:  python3 -m unittest batching.test_batching -v
"""

import collections
import unittest

from . import build, protocols, sources
from .sources import Event, Sequence


def db(lengths):
    """Sequence i (1-based) has lengths[i-1] events; event e of sequence i holds item 10*i + e."""
    return [Sequence(f"S{i}", [Event(e, None, ((10 * i + e, 1, 1),)) for e in range(1, n + 1)])
            for i, n in enumerate(lengths, start=1)]


def layout(parts):
    """Each part as a list of 'customer:timestamp' strings."""
    return [[f"{c}:{e.timestamp}" for c, e in part] for part in parts]


class GrowthProtocolsTest(unittest.TestCase):

    def test_new_takes_whole_sequences_in_even_consecutive_blocks(self):
        # 7 sequences, 2 initial, 5 left for K=3: blocks of 2, 2, 1.
        parts = protocols.split(db([1, 1, 2, 1, 1, 1, 1]), "new", 3, 2)
        self.assertEqual(layout(parts), [["S1:1", "S2:1"], ["S3:1", "S3:2", "S4:1"], ["S5:1", "S6:1"], ["S7:1"]])

    def test_ext_keeps_heads_and_spreads_tails(self):
        # Lengths 5 and 1, K=2. Sequence 1: head = ceil(5/2) = 3 events, tail of m=2 events goes to
        # increments floor(0*2/2)+1 = 1 and floor(1*2/2)+1 = 2. Sequence 2: head 1, no tail.
        parts = protocols.split(db([5, 1]), "ext", 2, 0)
        self.assertEqual(layout(parts), [["S1:1", "S1:2", "S1:3", "S2:1"], ["S1:4"], ["S1:5"]])

    def test_ext_with_a_short_tail_leaves_increments_empty(self):
        # Length 4, K=3: head 2, tail of m=2: j=0 -> floor(0)+1 = 1, j=1 -> floor(3/2)+1 = 2; increment 3 empty.
        parts = protocols.split(db([4]), "ext", 3, 0)
        self.assertEqual(layout(parts), [["S1:1", "S1:2"], ["S1:3"], ["S1:4"], []])

    def test_mix_extends_the_initial_sequences_and_adds_new_ones(self):
        # 3 sequences of lengths 4, 2, 1; initial 1; K=2. Part 0: head of S1 (2 events). Increment 1:
        # tail slice 1 of S1 (event 3), then block 1 = S2 whole. Increment 2: event 4 of S1, then S3.
        parts = protocols.split(db([4, 2, 1]), "mix", 2, 1)
        self.assertEqual(layout(parts), [["S1:1", "S1:2"], ["S1:3", "S2:1", "S2:2"], ["S1:4", "S3:1"]])

    def test_every_protocol_reassembles_into_the_whole_database(self):
        database = db([1, 3, 7, 2, 1, 5, 9, 1, 4])
        for protocol in protocols.PROTOCOLS:
            for k in (1, 2, 3, 10, 20):
                parts = protocols.split(database, protocol, k, 4)
                self.assertEqual(len(parts), k + 1)
                self.assertEqual(protocols.reassemble(parts), database, f"{protocol} K={k}")

    def test_the_check_rejects_a_split_that_loses_moves_or_duplicates_an_event(self):
        # S1 has 5 events: head 3, tail events 4 and 5 in increments 1 and 2.
        database = db([5, 2, 4])
        good = protocols.split(database, "mix", 2, 2)
        self.assertEqual(layout(good)[1][0], "S1:4")
        self.assertEqual(layout(good)[2][0], "S1:5")
        self.assertEqual(build.check(database, good, "mix", 2, 2)[0], [])
        lost = [list(p) for p in good]
        lost[1].pop()
        moved = [list(p) for p in good]
        moved[2].append(moved[1].pop(0))  # S1:4 now arrives after S1:5
        # The injection must really reorder S1, otherwise reassembly is right and nothing is to be caught.
        self.assertLess(layout(moved)[2].index("S1:5"), layout(moved)[2].index("S1:4"))
        duplicated = [list(p) for p in good]
        duplicated[2].append(duplicated[1][0])
        for name, parts in (("lost", lost), ("moved", moved), ("duplicated", duplicated)):
            self.assertTrue(build.check(database, parts, "mix", 2, 2)[0], name + " was not caught")

    def test_uneven_new_blocks_are_rejected(self):
        database = db([1] * 8)
        parts = protocols.split(database, "new", 3, 2)  # 6 left: 2, 2, 2
        parts[2].append(parts[1].pop())  # 1, 3, 2
        failures = build.check(database, parts, "new", 3, 2)[0]
        self.assertTrue(any("uneven" in f for f in failures), failures)


class SpmfReaderTest(unittest.TestCase):

    def test_an_empty_sequence_line_is_dropped_and_counted(self):
        import tempfile, os
        with tempfile.TemporaryDirectory() as d:
            seq = os.path.join(d, "x_seq.txt")
            eui = os.path.join(d, "x_eui.txt")
            with open(seq, "w") as f:
                f.write("1[2] 2[1] -1 3[1] -2\n-2\n2[4] -1 -2\n")
            with open(eui, "w") as f:
                f.write("1:5\n2:3\n3:2\n")
            database, drops = sources.read_spmf(seq, eui)
        self.assertEqual(database, [
            Sequence("S1", [Event(1, None, ((1, 2, 5), (2, 1, 3))), Event(2, None, ((3, 1, 2),))]),
            Sequence("S2", [Event(1, None, ((2, 4, 3),))]),
        ])
        self.assertEqual(drops, {"empty sequence line": 1})

    def test_an_item_repeated_in_an_event_has_its_quantities_summed_and_counted(self):
        import tempfile, os
        with tempfile.TemporaryDirectory() as d:
            seq = os.path.join(d, "x_seq.txt")
            eui = os.path.join(d, "x_eui.txt")
            with open(seq, "w") as f:
                f.write("2[1] 1[2] 2[3] 2[1] -1 2[5] -1 -2\n")
            with open(eui, "w") as f:
                f.write("1:5\n2:3\n")
            database, drops = sources.read_spmf(seq, eui)
        # Event 1: item 2 three times, 1 + 3 + 1 = 5; utility 2*5 + 5*3 = 25 as on the lines. Event 2 untouched.
        self.assertEqual(database, [Sequence("S1", [Event(1, None, ((1, 2, 5), (2, 5, 3))),
                                                    Event(2, None, ((2, 5, 3),))])])
        self.assertEqual(drops, {"repeated item in an event, quantities summed": 2})

    def test_a_limit_reads_only_the_first_sequence_lines(self):
        import tempfile, os
        with tempfile.TemporaryDirectory() as d:
            seq = os.path.join(d, "x_seq.txt")
            eui = os.path.join(d, "x_eui.txt")
            with open(seq, "w") as f:
                f.write("# comment\n1[1] -1 -2\n2[1] -1 -2\n3[1] -1 -2\n")
            with open(eui, "w") as f:
                f.write("1:5\n2:3\n3:2\n")
            database, _ = sources.read_spmf(seq, eui, limit=2)
        self.assertEqual([s.customer for s in database], ["S1", "S2"])
        self.assertEqual(database[1].events[0].items, ((2, 1, 3),))


class RealDatabaseTableTest(unittest.TestCase):

    def test_the_real_databases_leave_round_remainders_of_new_sequences(self):
        self.assertEqual(build.SPMF["TAFENG"], (22266, 32266, "tafeng/TAFENG", None))
        self.assertEqual(build.SPMF["ONLINE_RETAIL_II_ALL"], (383, 4383, "ONLINE_RETAIL_II_ALL", None))

    def test_ta_feng_subsets_grow_by_one_hundred_increments_of_p(self):
        # n = floor(32266 * P / 100): 6453, 12906, 19359, 25812; remainder 100 * P.
        self.assertNotIn("TAFENG_C20", build.SPMF, "subsets are chosen by hash, not as first lines")
        for percent, n in ((20, 6453), (40, 12906), (60, 19359), (80, 25812)):
            total, initial = build.subset_shape(percent)
            self.assertEqual(total, n)
            self.assertEqual(total - initial, 100 * percent)
            parts = protocols.split(db([1] * total), "new", 100, initial)
            self.assertEqual({len(p) for p in parts[1:]}, {percent})


class FirstPurchaseDaysTest(unittest.TestCase):

    def test_quartiles_by_nearest_rank(self):
        # N = 8: ranks ceil(2) = 2, ceil(4) = 4, ceil(6) = 6 -> values 2, 4, 6.
        self.assertEqual(build.quartiles([8, 1, 7, 2, 6, 3, 5, 4]), {"customers": 8, "q1": 2, "median": 4, "q3": 6})
        # N = 5: ranks ceil(1.25) = 2, ceil(2.5) = 3, ceil(3.75) = 4.
        self.assertEqual(build.quartiles([50, 10, 40, 20, 30]), {"customers": 5, "q1": 20, "median": 30, "q3": 40})
        self.assertEqual(build.quartiles([7]), {"customers": 1, "q1": 7, "median": 7, "q3": 7})
        self.assertIsNone(build.quartiles([]))

    def test_initial_part_and_increments_read_the_first_day_of_each_customer(self):
        e = lambda t: Event(t, None, ((1, 1, 1),))  # noqa: E731
        parts = [[("A", e(1)), ("A", e(2)), ("B", e(1))], [("C", e(1))], [("D", e(1)), ("D", e(2))]]
        days = {"A": [3, 9], "B": [5], "C": [0, 4], "D": [8, 8]}
        got = build.first_purchase_days(parts, days)
        self.assertEqual(got["initial"], {"customers": 2, "q1": 3, "median": 3, "q3": 5})
        self.assertEqual(got["increments"], {"customers": 2, "q1": 0, "median": 0, "q3": 8})


class WeeklySplitTest(unittest.TestCase):

    def test_weeks_go_to_their_increment_and_empty_weeks_stay(self):
        a = Sequence("a", [Event(1, 0, ((1, 1, 1),)), Event(4, 3, ((2, 1, 1),))])
        b = Sequence("b", [Event(2, 1, ((1, 1, 1),))])
        c = Sequence("c", [Event(3, 1, ((3, 1, 1),))])
        database = [a, b, c]
        parts = protocols.split_by_week(database, 0)  # week 0 initial; weeks 1, 2, 3 increments
        self.assertEqual(layout(parts), [["a:1"], ["b:2", "c:3"], [], ["a:4"]])
        self.assertEqual(build.check(database, parts, "week", 3, None, w0=0)[0], [])
        wrong = [list(p) for p in parts]
        wrong[2].append(wrong[3].pop())  # week 3 delivered as week 2
        self.assertTrue(build.check(database, wrong, "week", 3, None, w0=0)[0])

    def test_weeks_numbered_from_one_start_their_range_at_one(self):
        # As in The Complete Journey, whose WEEK_NO starts at 1: w0 = 2 is two weeks, 1 and 2.
        a = Sequence("a", [Event(1, 1, ((1, 1, 1),)), Event(2, 2, ((2, 1, 1),)), Event(3, 4, ((3, 1, 1),))])
        self.assertEqual(protocols.first_period([a]), 1)
        self.assertEqual(layout(protocols.split_by_week([a], 2)), [["a:1", "a:2"], [], ["a:3"]])
        with self.assertRaises(ValueError):
            protocols.split_by_week([a], 0)  # an empty initial part


class RetailAssemblyTest(unittest.TestCase):

    def test_lines_become_events_with_median_prices_in_cents_and_summed_quantities(self):
        drops = collections.Counter()
        # (customer, event key, sort key, week, item code, quantity)
        lines = [
            ("c2", "inv2", (5,), 0, "B", 1),
            ("c1", "inv1", (3,), 0, "A", 2),
            ("c1", "inv1", (3,), 0, "A", 1),   # same item twice in one invoice: quantities add
            ("c1", "inv1", (3,), 0, "B", 4),
            ("c1", "inv3", (3,), 1, "A", 1),   # same moment as inv1, another invoice: a distinct event
        ]
        prices = {"A": [1.0, 2.0, 2.0], "B": [0.125, 0.135]}  # medians 2.00 and 0.13 -> 200 and 13 cents
        database = sources._assemble(lines, drops, prices)
        self.assertEqual(database, [
            Sequence("c1", [Event(1, 0, ((1, 3, 200), (2, 4, 13))), Event(2, 1, ((1, 1, 200),))]),
            Sequence("c2", [Event(3, 0, ((2, 1, 13),))]),
        ])

    def test_an_item_priced_below_half_a_cent_is_dropped_and_counted(self):
        drops = collections.Counter()
        lines = [("c1", "i", (1,), 0, "A", 1), ("c1", "i", (1,), 0, "Z", 1)]
        database = sources._assemble(lines, drops, {"A": [1], "Z": [0.004]})
        self.assertEqual(database, [Sequence("c1", [Event(1, 0, ((1, 1, 100),))])])
        self.assertEqual(drops["item whose median unit price rounds to 0 money units"], 1)
        self.assertEqual(drops["line of an item whose median unit price rounds to 0 money units"], 1)

    def test_a_smaller_money_unit_keeps_an_item_cents_would_drop(self):
        import decimal
        drops = collections.Counter()
        lines = [("c1", "i", (1,), 0, "A", 1), ("c1", "i", (1,), 0, "Z", 20000)]
        database = sources._assemble(lines, drops, {"A": [1], "Z": [0.00207]}, decimal.Decimal("0.0001"))
        self.assertEqual(database, [Sequence("c1", [Event(1, 0, ((1, 1, 10000), (2, 20000, 21)))])])
        self.assertEqual(sum(drops.values()), 0)

    def test_cents_round_half_up(self):
        self.assertEqual([sources.cents(v) for v in ("0.125", "0.124", "2", "1.005")], [13, 12, 200, 101])


class TafengTest(unittest.TestCase):
    """A six-line log, with the released files and the database written out by hand."""

    LOG = ('\ufeff"TRANSACTION_DT","CUSTOMER_ID","AGE_GROUP","PIN_CODE","PRODUCT_SUBCLASS","PRODUCT_ID","AMOUNT","ASSET","SALES_PRICE"\n'
           '"11/10/2000","B","x","x","x","200","1","0","10"\n'
           '"11/1/2000","B","x","x","x","100","2","0","6"\n'
           '"11/1/2000","B","x","x","x","100","1","0","3"\n'
           '"11/3/2000","A","x","x","x","100","1","0","5"\n'
           '"11/3/2000","A","x","x","x","300","4","0","1"\n'
           '"12/1/2000","A","x","x","x","200","1","0","12"\n'
           '"11/9/2000","B","x","x","x","300","1","0","0"\n')
    # Item ids by product code: 100 -> 1, 200 -> 2, 300 -> 3. Unit prices: 100 [3, 3, 5] median 3;
    # 200 [10, 12] median 11; 300 [0.25, 0] median 0.125, rounds to 0, raised to 1.
    # Lines by customer code: A then B. B's days in date order are 11/1, 11/9, 11/10 -- string
    # order would put 11/10 first.
    SEQ = "1[1] 3[4] -1 2[1] -1 -2\n1[3] -1 3[1] -1 2[1] -1 -2\n"
    EUI = "# itemID:profit, measured unit price (SALES_PRICE / AMOUNT, median per item)\n1:3\n2:11\n3:1\n"

    def files(self, d, seq=None, eui=None):
        import os
        paths = [os.path.join(d, n) for n in ("log.csv", "TAFENG_seq.txt", "TAFENG_eui.txt")]
        for path, text in zip(paths, (self.LOG, seq or self.SEQ, eui or self.EUI)):
            with open(path, "w", encoding="utf-8", newline="") as f:
                f.write(text)
        return paths

    def test_the_release_is_read_with_the_day_of_every_event(self):
        import tempfile
        with tempfile.TemporaryDirectory() as d:
            log, seq, eui = self.files(d)
            database, drops, codes = sources.read_tafeng(seq, eui, log)
        # Days from 11/1: A 2 and 30, B 0, 8, 9. Ranks by (day, line): B0, A2, B8, B9, A30.
        self.assertEqual(database, [
            Sequence("S2", [Event(1, 0, ((1, 3, 3),)), Event(3, 8, ((3, 1, 1),)), Event(4, 9, ((2, 1, 11),))]),
            Sequence("S1", [Event(2, 2, ((1, 1, 3), (3, 4, 1))), Event(5, 30, ((2, 1, 11),))]),
        ])
        self.assertEqual(drops["items whose rounded median unit price is 0, given profit 1 by the release"], 1)
        self.assertEqual(drops["day 0"], "2000-11-01")

    def test_a_release_that_the_log_does_not_rebuild_is_refused(self):
        import tempfile
        string_order = "1[1] 3[4] -1 2[1] -1 -2\n1[3] -1 2[1] -1 3[1] -1 -2\n"
        other_profit = self.EUI.replace("2:11", "2:10")
        for name, seq, eui in (("days in string order", string_order, None), ("another profit", None, other_profit)):
            with tempfile.TemporaryDirectory() as d:
                log, seq_path, eui_path = self.files(d, seq, eui)
                with self.assertRaises(ValueError, msg=name):
                    sources.read_tafeng(seq_path, eui_path, log)

    def test_days_go_to_their_increment(self):
        import tempfile
        with tempfile.TemporaryDirectory() as d:
            log, seq, eui = self.files(d)
            database, _, codes = sources.read_tafeng(seq, eui, log)
        parts = protocols.split_by_week(database, 2)  # days 0..2 initial, days 3..30 increments
        self.assertEqual(len(parts), 29)
        self.assertEqual(layout(parts)[0], ["S2:1", "S1:2"])
        self.assertEqual((layout(parts)[6], layout(parts)[7], layout(parts)[28]), (["S2:3"], ["S2:4"], ["S1:5"]))
        self.assertEqual(build.check(database, parts, "day", 28, None, w0=2)[0], [])
        wrong = [list(p) for p in parts]
        wrong[6].append(wrong[7].pop())  # day 9 delivered as day 8
        self.assertTrue(build.check(database, wrong, "day", 28, None, w0=2)[0])


    def test_the_reader_names_the_customer_code_of_every_line(self):
        import tempfile
        with tempfile.TemporaryDirectory() as d:
            log, seq, eui = self.files(d)
            _, _, codes = sources.read_tafeng(seq, eui, log)
        self.assertEqual(codes, {"S1": "A", "S2": "B"})

    def test_a_subset_follows_the_hash_of_the_customer_code(self):
        # SHA-256 hex digests begin: A 559aead0, B df7e70e5, C 6b23c0d5, D 3f39d5c3, E a9f51566,
        # so the hash order is D, A, C, E, B -- neither the line order nor the database order.
        codes = {"S1": "A", "S2": "B", "S3": "C", "S4": "D", "S5": "E"}
        self.assertEqual(sources.hash_order(codes), ["S4", "S1", "S3", "S5", "S2"])
        database = list(reversed(db([1, 1, 1, 1, 1])))  # database order S5, S4, S3, S2, S1
        self.assertEqual([s.customer for s in sources.first_by_hash(database, 2, codes)], ["S4", "S1"])
        self.assertEqual([s.customer for s in sources.first_by_hash(database, 3, codes)], ["S4", "S3", "S1"])

    def test_a_subset_is_split_up_to_the_last_day_of_the_whole_database(self):
        import tempfile
        with tempfile.TemporaryDirectory() as d:
            log, seq, eui = self.files(d)
            database, _, codes = sources.read_tafeng(seq, eui, log)
        # Hash order A (S1) before B (S2); the database starts with S2 (first purchase on day 0).
        subset = sources.first_by_hash(database, 1, codes)
        self.assertEqual(subset, [database[1]])
        self.assertEqual(sources.first_by_hash(database, 2, codes), database)
        # Days 0..2 initial, last day 30 of the whole database: 28 increments, 27 of them empty.
        parts = protocols.split_by_week(subset, 2, 30)
        self.assertEqual(layout(parts)[0], ["S1:2"])
        self.assertEqual(layout(parts)[28], ["S1:5"])
        self.assertEqual(sum(1 for p in parts[1:] if not p), 27)
        self.assertEqual(build.check(subset, parts, "day", 28, None, w0=2)[0], [])

    def test_a_given_last_period_keeps_the_trailing_empty_increments(self):
        import tempfile
        with tempfile.TemporaryDirectory() as d:
            log, seq, eui = self.files(d)
            database, _, codes = sources.read_tafeng(seq, eui, log)
        only_b = [database[0]]  # days 0, 8, 9
        self.assertEqual(len(protocols.split_by_week(only_b, 2)), 8)  # days 0..2, then 3..9
        parts = protocols.split_by_week(only_b, 2, 30)
        self.assertEqual(len(parts), 29)
        self.assertEqual((layout(parts)[6], layout(parts)[7]), (["S2:3"], ["S2:4"]))
        self.assertEqual(parts[8:], [[] for _ in range(21)])
        with self.assertRaises(ValueError):
            protocols.split_by_week(only_b, 2, 8)  # day 9 lies beyond

if __name__ == "__main__":
    unittest.main()

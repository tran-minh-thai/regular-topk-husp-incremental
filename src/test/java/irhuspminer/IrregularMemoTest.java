// SPDX-License-Identifier: MIT
package irhuspminer;

import irhuspminer.fastcore.FastCoreConfig;
import irhuspminer.fastcore.FastIncrementalMiner;
import irhuspminer.fastcore.FastTopKMiner;
import irhuspminer.fastcore.IncrementalStatistics;
import org.junit.jupiter.api.Test;
import preprocessing.model.SequenceDatabase;

import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The irregularity memo: with appended sequences only, the top-k of every round equals that of mining from scratch
 * and the memo is used (extensions noted and later skipped); once an old sequence is extended, nothing is skipped
 * from that round on and every round stays exact. Rising profits make thresholds move, so bounds and records change
 * round after round.
 */
class IrregularMemoTest {

    /** Where the memo keeps its codes, and whether it waits for a round that re-expands a parent. */
    enum Store { BOXED, UNBOXED, GATED, CLOSING, NONE }

    static FastIncrementalMiner miner(SequenceDatabase db, int k, long rho) {
        return miner(db, k, rho, Store.BOXED);
    }

    static FastIncrementalMiner miner(SequenceDatabase db, int k, long rho, Store store) {
        FastIncrementalMiner m = new FastIncrementalMiner(db, k, rho, k, FastCoreConfig.baseline(),
                FastIncrementalMiner.Options.all(), FastIncrementalMiner.Update.DROP_AWARE, 0L, 0L);
        if (store == Store.BOXED) {
            m.setIrregularMemo(true);
        } else if (store == Store.UNBOXED) {
            m.setIrregularMemoUnboxed(true);
        } else if (store == Store.GATED) {
            m.setIrregularMemoGated(true);
        } else if (store == Store.CLOSING) {
            m.setIrregularMemoGatedClosing(true);
        }
        return m;
    }

    @Test
    void withAppendedSequencesOnlyEveryRoundIsExactAndTheMemoIsUsed() {
        for (Store store : List.of(Store.BOXED, Store.UNBOXED, Store.GATED)) {
            withAppendedSequencesOnlyEveryRoundIsExactAndTheMemoIsUsed(store);
        }
    }

    private void withAppendedSequencesOnlyEveryRoundIsExactAndTheMemoIsUsed(Store store) {
        long noted = 0;
        long skipped = 0;
        int rounds = 0;
        for (int trial = 0; trial < 300; trial++) {
            Random rnd = new Random(1101L + trial);
            int k = 1 + rnd.nextInt(4);
            long rho = 2 + rnd.nextInt(4);
            SequenceDatabase db = GrowthScenarios.randomDatabase(rnd, 6 + rnd.nextInt(6), 6);
            FastIncrementalMiner m = miner(db, k, rho, store);
            for (int r = 1; r <= 10; r++) {
                db = trial % 2 == 0 ? GrowthScenarios.grow(rnd, db, 6, GrowthScenarios.Protocol.NEW_CUSTOMERS_ONLY)
                        : GrowthScenarios.growWithRisingProfits(rnd, db, 6, 2 + r);
                m.update(db);
                rounds++;
                var scratch = new FastTopKMiner(db, k, rho, k, FastCoreConfig.baseline()).mineFull();
                assertEquals(ProjectionCacheTest.ranked(scratch.getTopK()), ProjectionCacheTest.ranked(m.topK()),
                        store + " trial " + trial + " round " + r);
                noted += m.statistics().notedIrregular();
                skipped += m.statistics().skippedKnownIrregular();
            }
        }
        System.out.println("irregularity memo " + store + ": rounds " + rounds + ", extensions noted " + noted
                + ", skipped " + skipped);
        assertTrue(noted > 0 && skipped > 0, store + ": the memo must be written and read");
    }

    /**
     * Heavier chains: k up to 6, twelve rounds, profits rising fast, so candidates cut on their bound in one round
     * reach the top-k later. A memo that notes such a candidate as irregular (it may be regular) loses them; this test
     * found 22 such chains of 1 600 when that fault was injected, and requires none here.
     */
    @Test
    void onChainsWhereCandidatesCutOnTheirBoundLaterReachTheTopKEveryRoundIsExact() {
        for (Store store : List.of(Store.BOXED, Store.UNBOXED, Store.GATED)) {
            onChainsWhereCandidatesCutOnTheirBoundLaterReachTheTopKEveryRoundIsExact(store);
        }
    }

    private void onChainsWhereCandidatesCutOnTheirBoundLaterReachTheTopKEveryRoundIsExact(Store store) {
        long skipped = 0;
        for (int g = 0; g < 4; g++) {
            for (int trial = 0; trial < 400; trial++) {
                Random rnd = new Random(31L * g + 1000003L * trial);
                int k = 1 + rnd.nextInt(6);
                long rho = 2 + rnd.nextInt(5);
                SequenceDatabase db = GrowthScenarios.randomDatabase(rnd, 5 + rnd.nextInt(8), 4 + g);
                FastIncrementalMiner m = miner(db, k, rho, store);
                for (int r = 1; r <= 12; r++) {
                    db = (r + trial) % 3 == 0
                            ? GrowthScenarios.grow(rnd, db, 4 + g, GrowthScenarios.Protocol.NEW_CUSTOMERS_ONLY)
                            : GrowthScenarios.growWithRisingProfits(rnd, db, 4 + g, 2 + 2 * r);
                    m.update(db);
                    var scratch = new FastTopKMiner(db, k, rho, k, FastCoreConfig.baseline()).mineFull();
                    assertEquals(ProjectionCacheTest.ranked(scratch.getTopK()), ProjectionCacheTest.ranked(m.topK()),
                            store + " g " + g + " trial " + trial + " round " + r);
                    skipped += m.statistics().skippedKnownIrregular();
                }
            }
        }
        assertTrue(skipped > 0, store + ": the memo was never read");
    }

    @Test
    void afterAnOldSequenceIsExtendedNothingIsSkippedAndEveryRoundIsExact() {
        for (Store store : List.of(Store.BOXED, Store.UNBOXED, Store.GATED)) {
            afterAnOldSequenceIsExtendedNothingIsSkippedAndEveryRoundIsExact(store);
        }
    }

    private void afterAnOldSequenceIsExtendedNothingIsSkippedAndEveryRoundIsExact(Store store) {
        int roundsAfter = 0;
        for (int trial = 0; trial < 200; trial++) {
            Random rnd = new Random(2202L + trial);
            int k = 1 + rnd.nextInt(3);
            long rho = 3 + rnd.nextInt(3);
            SequenceDatabase db = GrowthScenarios.randomDatabase(rnd, 8, 6);
            FastIncrementalMiner m = miner(db, k, rho, store);
            boolean extended = false;
            for (int r = 1; r <= 8; r++) {
                GrowthScenarios.Protocol protocol = r == 4 ? GrowthScenarios.Protocol.MIXED
                        : GrowthScenarios.Protocol.NEW_CUSTOMERS_ONLY;
                db = GrowthScenarios.grow(rnd, db, 6, protocol);
                extended |= protocol == GrowthScenarios.Protocol.MIXED;
                m.update(db);
                var scratch = new FastTopKMiner(db, k, rho, k, FastCoreConfig.baseline()).mineFull();
                assertEquals(ProjectionCacheTest.ranked(scratch.getTopK()), ProjectionCacheTest.ranked(m.topK()),
                        "trial " + trial + " round " + r);
                if (extended) {
                    roundsAfter++;
                    assertEquals(0, m.statistics().skippedKnownIrregular(), "trial " + trial + " round " + r);
                    assertEquals(0, m.statistics().notedIrregular(), "trial " + trial + " round " + r);
                }
            }
        }
        assertTrue(roundsAfter > 0);
    }

    /** The counters of one round that the memo can change, as one string. */
    static String counters(FastIncrementalMiner m) {
        IncrementalStatistics st = m.statistics();
        return st.notedIrregular() + "/" + st.skippedKnownIrregular() + "/" + st.expandedNodes() + "/"
                + (st.ldbSequenceVisits() + st.ndbSequenceVisits()) + "/" + st.reexpandedParents() + "/" + st.treeSize()
                + "/" + st.records() + "/" + ProjectionCacheTest.ranked(m.topK());
    }

    /** The unboxed memo changes only where the codes are kept: every counter of every round equals the boxed memo's. */
    @Test
    void theUnboxedMemoMakesTheSameDecisionsAsTheBoxedOne() {
        int rounds = 0;
        long noted = 0;
        for (int trial = 0; trial < 300; trial++) {
            Random rnd = new Random(4404L + trial);
            int k = 1 + rnd.nextInt(6);
            long rho = 2 + rnd.nextInt(5);
            SequenceDatabase db = GrowthScenarios.randomDatabase(rnd, 5 + rnd.nextInt(8), 6);
            FastIncrementalMiner boxed = miner(db, k, rho, Store.BOXED);
            FastIncrementalMiner unboxed = miner(db, k, rho, Store.UNBOXED);
            assertEquals(counters(boxed), counters(unboxed), "trial " + trial + " round 0");
            for (int r = 1; r <= 10; r++) {
                db = trial % 3 == 0 ? GrowthScenarios.grow(rnd, db, 6, GrowthScenarios.Protocol.NEW_CUSTOMERS_ONLY)
                        : GrowthScenarios.growWithRisingProfits(rnd, db, 6, 2 + 2 * r);
                boxed.update(db);
                unboxed.update(db);
                assertEquals(counters(boxed), counters(unboxed), "trial " + trial + " round " + r);
                rounds++;
                noted += boxed.statistics().notedIrregular();
            }
        }
        System.out.println("unboxed against boxed memo: rounds " + rounds + ", extensions noted " + noted);
        assertTrue(noted > 0, "no round noted anything: the comparison would be vacuous");
    }

    /**
     * The gated memo is T3 itself, counter for counter, up to and including the first update round that re-expands a
     * parent; from the round after it on, it is the unboxed memo's rule applied to a smaller memo, so it may read.
     */
    @Test
    void theGatedMemoIsT3UntilARoundReexpandsAndIsUsedAfter() {
        int roundsClosed = 0;
        int roundsOpen = 0;
        long skippedOpen = 0;
        int chainsNeverOpened = 0;
        for (int trial = 0; trial < 300; trial++) {
            Random rnd = new Random(5505L + trial);
            int k = 1 + rnd.nextInt(6);
            long rho = 2 + rnd.nextInt(5);
            SequenceDatabase db = GrowthScenarios.randomDatabase(rnd, 5 + rnd.nextInt(8), 6);
            FastIncrementalMiner t3 = miner(db, k, rho, Store.NONE);
            FastIncrementalMiner gated = miner(db, k, rho, Store.GATED);
            assertEquals(counters(t3), counters(gated), "trial " + trial + " round 0");
            boolean open = false;
            for (int r = 1; r <= 10; r++) {
                db = trial % 3 == 0 ? GrowthScenarios.grow(rnd, db, 6, GrowthScenarios.Protocol.NEW_CUSTOMERS_ONLY)
                        : GrowthScenarios.growWithRisingProfits(rnd, db, 6, 2 + 2 * r);
                t3.update(db);
                gated.update(db);
                if (!open) {
                    assertEquals(counters(t3), counters(gated), "trial " + trial + " round " + r);
                    roundsClosed++;
                    open = gated.statistics().reexpandedParents() > 0;
                } else {
                    assertEquals(ProjectionCacheTest.ranked(t3.topK()), ProjectionCacheTest.ranked(gated.topK()),
                            "trial " + trial + " round " + r);
                    roundsOpen++;
                    skippedOpen += gated.statistics().skippedKnownIrregular();
                }
            }
            chainsNeverOpened += open ? 0 : 1;
        }
        System.out.println("gated memo: rounds closed " + roundsClosed + ", open " + roundsOpen + ", skipped while open "
                + skippedOpen + ", chains never opened " + chainsNeverOpened);
        assertTrue(roundsClosed > 0 && roundsOpen > 0 && chainsNeverOpened > 0, "both phases must occur");
        assertTrue(skippedOpen > 0, "the memo was never read once open");
    }

    /**
     * The closing gate: every round's top-k equals T3's; until the gate first opens every counter equals T3's; once
     * closed the memo is never read or written again; and over the trials the memo both closes and stays open.
     */
    @Test
    void closingGateIsExactNeverReopensAndBothOutcomesOccur() {
        int chainsClosed = 0;
        int chainsOpenAtEnd = 0;
        long skippedOpen = 0;
        for (int trial = 0; trial < 300; trial++) {
            Random rnd = new Random(7707L + trial);
            int k = 1 + rnd.nextInt(6);
            long rho = 2 + rnd.nextInt(5);
            SequenceDatabase db = GrowthScenarios.randomDatabase(rnd, 5 + rnd.nextInt(8), 6);
            FastIncrementalMiner t3 = miner(db, k, rho, Store.NONE);
            FastIncrementalMiner closing = miner(db, k, rho, Store.CLOSING);
            assertEquals(counters(t3), counters(closing), "trial " + trial + " round 0");
            boolean everOpen = false;
            boolean closed = false;
            for (int r = 1; r <= 12; r++) {
                db = trial % 3 == 0 ? GrowthScenarios.grow(rnd, db, 6, GrowthScenarios.Protocol.NEW_CUSTOMERS_ONLY)
                        : GrowthScenarios.growWithRisingProfits(rnd, db, 6, 2 + 2 * r);
                t3.update(db);
                closing.update(db);
                assertEquals(ProjectionCacheTest.ranked(t3.topK()), ProjectionCacheTest.ranked(closing.topK()),
                        "trial " + trial + " round " + r);
                String state = closing.statistics().memoState();
                if (!everOpen && state.equals("waiting")) {
                    assertEquals(counters(t3), counters(closing), "trial " + trial + " round " + r);
                }
                if (closed) {
                    assertEquals("closed", state, "trial " + trial + " round " + r);
                    assertEquals(0, closing.statistics().skippedKnownIrregular(), "trial " + trial + " round " + r);
                    assertEquals(0, closing.statistics().notedIrregular(), "trial " + trial + " round " + r);
                }
                if (state.equals("open")) {
                    everOpen = true;
                    skippedOpen += closing.statistics().skippedKnownIrregular();
                }
                closed = closed || state.equals("closed");
            }
            chainsClosed += closed ? 1 : 0;
            chainsOpenAtEnd += everOpen && !closed ? 1 : 0;
        }
        System.out.println("closing gate: chains closed " + chainsClosed + ", open at the end " + chainsOpenAtEnd
                + ", skipped while open " + skippedOpen);
        assertTrue(chainsClosed > 0 && chainsOpenAtEnd > 0, "both outcomes must occur");
        assertTrue(skippedOpen > 0, "the memo was never read once open");
    }
}

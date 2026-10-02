package irhuspminer;

import irhuspminer.fastcore.FastCoreConfig;
import irhuspminer.fastcore.FastIncrementalMiner;
import irhuspminer.fastcore.IncrementalStatistics;
import org.junit.jupiter.api.Test;
import preprocessing.model.SequenceDatabase;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Appending new sequences never shortens a gap between consecutive sequences holding a pattern: the
 * gaps before the old end are unchanged, and the old trailing gap either widens or becomes an interior
 * gap of the same length. So no item turns from irregular to regular, and the guard on capped records
 * (which acts only after such a turn) never withholds a record. Extending an old sequence can make an
 * item regular, which is the control that shows the counters are not blind.
 */
class GrowthModelRegularityTest {

    private static final int ROUNDS = 6;
    private static final int MAX_ITEM = 5;

    private static long[] totals(GrowthScenarios.Protocol protocol, FastCoreConfig config, int trials) {
        Random rnd = new Random(20261001L + protocol.ordinal());
        long turned = 0;
        long withheld = 0;
        long rounds = 0;
        for (int t = 0; t < trials; t++) {
            SequenceDatabase db = GrowthScenarios.randomDatabase(rnd, 3 + rnd.nextInt(6), MAX_ITEM);
            int k = 1 + rnd.nextInt(4);
            long maxReg = 1 + rnd.nextInt(4);
            FastIncrementalMiner miner = new FastIncrementalMiner(db, k, maxReg, config);
            for (int r = 0; r < ROUNDS; r++) {
                db = GrowthScenarios.grow(rnd, db, MAX_ITEM, protocol);
                miner.update(db);
                IncrementalStatistics st = miner.statistics();
                turned += st.itemsTurnedRegular();
                withheld += st.cappedRecordsWithheld();
                rounds++;
            }
        }
        return new long[] {turned, withheld, rounds};
    }

    @Test
    void appendingNewSequencesTurnsNoItemRegularAndWithholdsNoRecord() {
        for (FastCoreConfig config : new FastCoreConfig[] {FastCoreConfig.full(), FastCoreConfig.baseline(),
                new FastCoreConfig(false, FastCoreConfig.Bound.LA_PEU, true)}) {
            long[] t = totals(GrowthScenarios.Protocol.NEW_CUSTOMERS_ONLY, config, 400);
            assertEquals(400L * ROUNDS, t[2], "rounds checked");
            assertEquals(0, t[0], "items turned regular under new-sequence growth, " + config);
            assertEquals(0, t[1], "capped records withheld under new-sequence growth, " + config);
        }
    }

    /**
     * The counter of parents re-expanded without a record is not blind: with a regularity threshold above
     * the number of sequences, a pattern first seen in a new sequence can be regular, its parent may hold
     * no record, and step C then has such a parent re-expanded.
     */
    @Test
    void parentsWithoutARecordAreCountedWhenTheyAreReexpanded() {
        Random rnd = new Random(20261002L);
        long counted = 0;
        long rounds = 0;
        for (int t = 0; t < 400; t++) {
            SequenceDatabase db = GrowthScenarios.randomDatabase(rnd, 2 + rnd.nextInt(3), MAX_ITEM);
            FastIncrementalMiner miner = new FastIncrementalMiner(db, 1 + rnd.nextInt(3), 30, FastCoreConfig.baseline());
            for (int r = 0; r < ROUNDS; r++) {
                db = GrowthScenarios.grow(rnd, db, MAX_ITEM, GrowthScenarios.Protocol.NEW_CUSTOMERS_ONLY);
                miner.update(db);
                IncrementalStatistics st = miner.statistics();
                assertTrue(st.resetParentsWithoutRecord() <= st.resetParents(), "a part larger than the whole");
                counted += st.resetParentsWithoutRecord();
                rounds++;
            }
        }
        assertTrue(counted > 0, "no parent without a record was re-expanded over " + rounds + " rounds");
    }

    /**
     * A parent without a record had no child cut on a bound, so an untracked child either was cut for
     * irregularity (and stays irregular) or occurred in no old sequence; then its first occurrence is past
     * the old last sequence, its first gap exceeds the number of old sequences, and with at least maxReg old
     * sequences it is irregular. So re-expanding such a parent creates nothing. With maxReg above the
     * number of sequences (the control) a pattern first seen in a new sequence can be regular, and it does.
     */
    @Test
    void reexpandingAParentWithoutARecordCreatesNothingOnceTheDatabaseHoldsMaxRegSequences() {
        long[] small = createdWithoutRecord(30, 2, 3);
        assertTrue(small[0] > 0 && small[1] > 0, "control: re-expansions " + small[0] + ", created " + small[1]);
        long[] large = createdWithoutRecord(4, 4, 5);
        System.out.println("re-expansions of parents without a record: control (maxReg 30) " + small[0] + ", created "
                + small[1] + "; maxReg 4 with at least 4 sequences " + large[0] + ", created " + large[1]);
        assertTrue(large[0] > 0, "no parent without a record was re-expanded: the check would be vacuous");
        assertEquals(0, large[1], "nodes created by re-expanding parents without a record, over " + large[0]);
    }

    /** (re-expansions of parents without a record, nodes they created) over random new-sequence chains. */
    private static long[] createdWithoutRecord(long maxReg, int minCustomers, int customerRange) {
        Random rnd = new Random(20261003L + maxReg);
        long reexpanded = 0;
        long created = 0;
        for (int t = 0; t < 600; t++) {
            SequenceDatabase db = GrowthScenarios.randomDatabase(rnd, minCustomers + rnd.nextInt(customerRange),
                    MAX_ITEM);
            FastIncrementalMiner miner = new FastIncrementalMiner(db, 1 + rnd.nextInt(3), maxReg,
                    FastCoreConfig.baseline());
            for (int r = 0; r < ROUNDS; r++) {
                db = GrowthScenarios.grow(rnd, db, MAX_ITEM, GrowthScenarios.Protocol.NEW_CUSTOMERS_ONLY);
                miner.update(db);
                reexpanded += miner.statistics().resetParentsWithoutRecord();
                created += miner.statistics().createdByResetWithoutRecord();
            }
        }
        return new long[] {reexpanded, created};
    }

    @Test
    void extendingOldSequencesDoesTurnItemsRegular() {
        long[] t = totals(GrowthScenarios.Protocol.EXTEND_ONLY, FastCoreConfig.baseline(), 400);
        assertTrue(t[0] > 0, "the counter must see items turn regular when old sequences are extended, got " + t[0]
                + " over " + t[2] + " rounds");
    }
}

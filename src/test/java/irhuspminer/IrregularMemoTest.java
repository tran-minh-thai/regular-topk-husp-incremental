package irhuspminer;

import irhuspminer.fastcore.FastCoreConfig;
import irhuspminer.fastcore.FastIncrementalMiner;
import irhuspminer.fastcore.FastTopKMiner;
import org.junit.jupiter.api.Test;
import preprocessing.model.SequenceDatabase;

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

    static FastIncrementalMiner miner(SequenceDatabase db, int k, long rho) {
        FastIncrementalMiner m = new FastIncrementalMiner(db, k, rho, k, FastCoreConfig.baseline(),
                FastIncrementalMiner.Options.all(), FastIncrementalMiner.Update.DROP_AWARE, 0L, 0L);
        m.setIrregularMemo(true);
        return m;
    }

    @Test
    void withAppendedSequencesOnlyEveryRoundIsExactAndTheMemoIsUsed() {
        long noted = 0;
        long skipped = 0;
        int rounds = 0;
        for (int trial = 0; trial < 300; trial++) {
            Random rnd = new Random(1101L + trial);
            int k = 1 + rnd.nextInt(4);
            long rho = 2 + rnd.nextInt(4);
            SequenceDatabase db = GrowthScenarios.randomDatabase(rnd, 6 + rnd.nextInt(6), 6);
            FastIncrementalMiner m = miner(db, k, rho);
            for (int r = 1; r <= 10; r++) {
                db = trial % 2 == 0 ? GrowthScenarios.grow(rnd, db, 6, GrowthScenarios.Protocol.NEW_CUSTOMERS_ONLY)
                        : GrowthScenarios.growWithRisingProfits(rnd, db, 6, 2 + r);
                m.update(db);
                rounds++;
                var scratch = new FastTopKMiner(db, k, rho, k, FastCoreConfig.baseline()).mineFull();
                assertEquals(ProjectionCacheTest.ranked(scratch.getTopK()), ProjectionCacheTest.ranked(m.topK()),
                        "trial " + trial + " round " + r);
                noted += m.statistics().notedIrregular();
                skipped += m.statistics().skippedKnownIrregular();
            }
        }
        System.out.println("irregularity memo: rounds " + rounds + ", extensions noted " + noted + ", skipped " + skipped);
        assertTrue(noted > 0 && skipped > 0, "the memo must be written and read");
    }

    @Test
    void afterAnOldSequenceIsExtendedNothingIsSkippedAndEveryRoundIsExact() {
        int roundsAfter = 0;
        for (int trial = 0; trial < 200; trial++) {
            Random rnd = new Random(2202L + trial);
            int k = 1 + rnd.nextInt(3);
            long rho = 3 + rnd.nextInt(3);
            SequenceDatabase db = GrowthScenarios.randomDatabase(rnd, 8, 6);
            FastIncrementalMiner m = miner(db, k, rho);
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
}

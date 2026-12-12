// SPDX-License-Identifier: MIT
package irhuspminer;

import irhuspminer.fastcore.FastCoreConfig;
import irhuspminer.fastcore.FastTopKMiner;
import org.junit.jupiter.api.Test;
import preprocessing.model.SequenceDatabase;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Chains of 100 growth rounds, the number of increments used by the closest
 * published incremental high-utility sequential pattern miner, instead of the
 * five rounds of the other chain tests. Over a long chain the pruned-branch
 * records carried from round to round accumulate, and a record that should
 * have been carried or dropped only shows its effect many rounds later.
 *
 * Growth adds new customers whose items drift (GrowthScenarios.growWithDrift),
 * so that patterns really lose regularity and the threshold really falls; the
 * test requires both a true fall and a re-expansion to happen. Each round is
 * compared with the fast core mining the grown database from scratch: the
 * definition-based miner cannot mine a database of a few hundred sequences
 * a hundred times within a test, and the fast core is checked against it
 * elsewhere and shares no code with the incremental miner.
 *
 * The largest number of carried records is printed, to see whether they pile
 * up over the rounds.
 */
class IrhuspMinerLongChainTest {

    private static final int TRIALS = 20;
    private static final int ROUNDS = 100;

    @Test
    void hundredRoundChainsWithDriftMatchMiningFromScratch_fastDrift() {
        assertLongChains(10);
    }

    @Test
    void hundredRoundChainsWithDriftMatchMiningFromScratch_slowDrift() {
        assertLongChains(25);
    }

    private static void assertLongChains(int roundsPerShift) {
        Random rnd = new Random(20260930L + 500 + roundsPerShift);
        int rounds = 0;
        int mismatches = 0;
        int trueDrops = 0;
        long reexpanded = 0;
        int maxRecords = 0;
        String first = null;
        for (int t = 0; t < TRIALS; t++) {
            SequenceDatabase db = GrowthScenarios.randomDatabase(rnd, 5 + rnd.nextInt(6), 5);
            int k = 1 + rnd.nextInt(5);
            long maxReg = 10 + rnd.nextInt(20);
            MiningResult current = new IrhuspMinerStatic(db, k, maxReg).mineFull();
            double previousTheta = current.getThetaFinal();
            for (int round = 0; round < ROUNDS; round++) {
                SequenceDatabase grown = GrowthScenarios.growWithDrift(rnd, db, 5, round / roundsPerShift);
                IrhuspMinerIncremental miner = new IrhuspMinerIncremental(db, grown, k, maxReg);
                MiningResult incremental = miner.mine(current);
                MiningResult fromScratch = new FastTopKMiner(grown, k, maxReg, FastCoreConfig.full()).mineFull();
                rounds++;
                if (fromScratch.getThetaFinal() < previousTheta) {
                    trueDrops++;
                }
                previousTheta = fromScratch.getThetaFinal();
                reexpanded += miner.counters().reexpandedParents();
                maxRecords = Math.max(maxRecords, incremental.getPrunedMax().size());
                if (!FastCoreTestSupport.ranked(incremental).equals(FastCoreTestSupport.ranked(fromScratch))) {
                    mismatches++;
                    if (first == null) {
                        first = "trial " + t + ", round " + round + ", k=" + k + ", maxReg=" + maxReg + ": incremental "
                                + FastCoreTestSupport.ranked(incremental) + " vs " + FastCoreTestSupport.ranked(fromScratch);
                    }
                }
                current = incremental;
                db = grown;
            }
        }
        System.out.printf("long chains roundsPerShift=%d rounds=%d mismatches=%d trueThresholdDrops=%d "
                + "reexpandedParents=%d maxCarriedRecords=%d%n", roundsPerShift, rounds, mismatches, trueDrops,
                reexpanded, maxRecords);
        assertEquals(0, mismatches, mismatches + " of " + rounds + " rounds differ; first: " + first);
        assertTrue(trueDrops > 0, "the threshold never fell, so the drop handling was not exercised");
        assertTrue(reexpanded > 0, "no parent was re-expanded, so that step was not exercised");
    }
}

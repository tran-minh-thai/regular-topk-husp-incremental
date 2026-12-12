// SPDX-License-Identifier: MIT
package irhuspminer;

import irhuspminer.fastcore.FastCoreConfig;
import irhuspminer.fastcore.FastTopKMiner;
import org.junit.jupiter.api.Test;
import preprocessing.model.SequenceDatabase;

import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The fast core against the definition-based miner it replaces, which
 * computes every quantity from its definition and is itself checked against
 * exhaustive search. Top-k lists are compared in order and with utilities,
 * for every one of the 16 switch combinations: the switches may change how
 * much is explored, never what is reported.
 */
class FastCoreDifferentialTest {

    private static final int MAX_ITEM = 5;

    @Test
    void everyConfigurationMatchesTheReferenceOnRandomDatabases() {
        Random rnd = new Random(20260930L + 300);
        int comparisons = 0;
        for (int t = 0; t < 150; t++) {
            SequenceDatabase db = GrowthScenarios.randomDatabase(rnd, 5 + rnd.nextInt(8), MAX_ITEM);
            int k = 1 + rnd.nextInt(8);
            long maxReg = 2 + rnd.nextInt(5);
            int kPrime = rnd.nextBoolean() ? k : 2 * k;
            List<String> reference = FastCoreTestSupport.ranked(new IrhuspMinerStatic(db, k, maxReg).mineFull());
            for (FastCoreConfig config : FastCoreTestSupport.allConfigs()) {
                List<String> fast = FastCoreTestSupport.ranked(new FastTopKMiner(db, k, maxReg, kPrime, config).mineFull());
                assertEquals(reference, fast, "trial " + t + ", k=" + k + ", k'=" + kPrime + ", maxReg=" + maxReg
                        + ", " + config);
                comparisons++;
            }
        }
        System.out.println("fast core random: comparisons=" + comparisons);
    }

    /**
     * Random data rarely puts two patterns with equal utility exactly at the
     * k-th place, which is where a wrong tie rule or a cut made with "&lt;="
     * instead of "&lt;" shows. Here every unit is worth 1, and the test counts
     * the cases in which the k-th and the (k+1)-th regular patterns really
     * tie, requiring that there are some.
     */
    @Test
    void everyConfigurationMatchesTheReferenceWhenUtilitiesTie() {
        Random rnd = new Random(20260930L + 301);
        int comparisons = 0;
        int boundaryTies = 0;
        for (int t = 0; t < 150; t++) {
            SequenceDatabase db = FastCoreTestSupport.tieHeavyDatabase(rnd, 5 + rnd.nextInt(8), MAX_ITEM);
            int k = 1 + rnd.nextInt(8);
            long maxReg = 2 + rnd.nextInt(5);
            MiningResult reference = new IrhuspMinerStatic(db, k, maxReg).mineFull();
            List<CandidateNode> oneMore = new IrhuspMinerStatic(db, k + 1, maxReg).mine();
            if (oneMore.size() == k + 1 && oneMore.get(k).getUSD() == oneMore.get(k - 1).getUSD()) {
                boundaryTies++;
            }
            for (FastCoreConfig config : FastCoreTestSupport.allConfigs()) {
                assertEquals(FastCoreTestSupport.ranked(reference),
                        FastCoreTestSupport.ranked(new FastTopKMiner(db, k, maxReg, config).mineFull()),
                        "trial " + t + ", k=" + k + ", maxReg=" + maxReg + ", " + config);
                comparisons++;
            }
        }
        System.out.println("fast core ties: comparisons=" + comparisons + " databasesWithATieAtTheKthPlace=" + boundaryTies);
        assertTrue(boundaryTies > 0, "no database had a tie at the k-th place, so ties were not tested");
    }

    /**
     * A round mined by the fast core must be a valid starting point for the
     * incremental miner: its tree and pruned-branch records carry different
     * but threshold-free bounds, and the next rounds must still match mining
     * from scratch.
     */
    @Test
    void aFastCoreRoundIsAValidStartForIncrementalMining() {
        int rounds = 0;
        for (GrowthScenarios.Protocol protocol : GrowthScenarios.Protocol.values()) {
            Random rnd = new Random(20260930L + 310 + protocol.ordinal());
            for (int t = 0; t < 100; t++) {
                SequenceDatabase db = GrowthScenarios.randomDatabase(rnd, 5 + rnd.nextInt(6), MAX_ITEM);
                int k = 1 + rnd.nextInt(5);
                long maxReg = 2 + rnd.nextInt(4);
                FastCoreConfig config = rnd.nextBoolean() ? FastCoreConfig.full() : FastCoreConfig.baseline();
                MiningResult current = new FastTopKMiner(db, k, maxReg, config).mineFull();
                for (int round = 0; round < 5; round++) {
                    SequenceDatabase grown = GrowthScenarios.grow(rnd, db, MAX_ITEM, protocol);
                    current = new IrhuspMinerIncremental(db, grown, k, maxReg).mine(current);
                    assertEquals(FastCoreTestSupport.ranked(new IrhuspMinerStatic(grown, k, maxReg).mineFull()),
                            FastCoreTestSupport.ranked(current),
                            protocol + ", trial " + t + ", round " + round + ", k=" + k + ", maxReg=" + maxReg + ", " + config);
                    rounds++;
                    db = grown;
                }
            }
        }
        System.out.println("fast core as first round: incrementalRounds=" + rounds);
    }
}

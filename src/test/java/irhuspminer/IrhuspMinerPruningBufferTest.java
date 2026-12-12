// SPDX-License-Identifier: MIT
package irhuspminer;

import org.junit.jupiter.api.Test;
import preprocessing.model.SequenceDatabase;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The same five-round chains as IrhuspMinerThresholdDropTest -- same
 * generator, same seeds -- run with a pruning buffer k' of k, 1.5k, 2k and 3k
 * (rounded up). Which k patterns are reported must not depend on k', so
 * every round is compared with mining the same database from scratch with
 * k' = k, pattern by pattern and utility by utility, in order.
 *
 * Under the protocols that add customers, each run must also have actually
 * met a round whose floor fell below the previous pruning threshold and a
 * round that re-expanded a parent; a run that met neither would pass without
 * having tested the mechanism at all.
 *
 * Each run prints one line of work counters, so that the counts can be
 * recorded with the test output.
 */
class IrhuspMinerPruningBufferTest {

    private static final int TRIALS = 300;
    private static final int ROUNDS = 5;
    private static final int MAX_ITEM = 5;

    @Test
    void bufferEqualToK() {
        assertAllProtocols(1.0);
    }

    @Test
    void bufferOfOneAndAHalfK() {
        assertAllProtocols(1.5);
    }

    @Test
    void bufferOfTwiceK() {
        assertAllProtocols(2.0);
    }

    @Test
    void bufferOfThreeTimesK() {
        assertAllProtocols(3.0);
    }

    private static void assertAllProtocols(double factor) {
        for (GrowthScenarios.Protocol protocol : GrowthScenarios.Protocol.values()) {
            assertChain(protocol, factor);
        }
    }

    private static void assertChain(GrowthScenarios.Protocol protocol, double factor) {
        // Same seed as IrhuspMinerThresholdDropTest's chains, so k' = k replays them exactly.
        Random rnd = new Random(20260930L + 100 + protocol.ordinal());
        int rounds = 0;
        int mismatches = 0;
        String first = null;
        long tsuEvaluations = 0;
        long nodesExpanded = 0;
        long ldbScans = 0;
        long ndbScans = 0;
        long reexpanded = 0;
        long dropRounds = 0;
        long treeSizes = 0;
        long prunedMaxEntries = 0;
        for (int t = 0; t < TRIALS; t++) {
            SequenceDatabase db = GrowthScenarios.randomDatabase(rnd, 5 + rnd.nextInt(6), MAX_ITEM);
            int k = 1 + rnd.nextInt(5);
            long maxReg = 2 + rnd.nextInt(4);
            int kPrime = (int) Math.ceil(factor * k);
            MiningResult current = new IrhuspMinerStatic(db, k, maxReg, kPrime).mineFull();
            assertEquals(ranked(new IrhuspMinerStatic(db, k, maxReg).mineFull()), ranked(current),
                    protocol + ", trial " + t + ": static mining with k'=" + kPrime + " reports other patterns than with k'=k");
            for (int round = 0; round < ROUNDS; round++) {
                SequenceDatabase grown = GrowthScenarios.grow(rnd, db, MAX_ITEM, protocol);
                IrhuspMinerIncremental miner = new IrhuspMinerIncremental(db, grown, k, maxReg, kPrime);
                MiningResult incremental = miner.mine(current);
                MiningResult fromScratch = new IrhuspMinerStatic(grown, k, maxReg).mineFull();
                rounds++;
                if (!ranked(incremental).equals(ranked(fromScratch))) {
                    mismatches++;
                    if (first == null) {
                        first = "trial " + t + ", round " + round + ", k=" + k + ", k'=" + kPrime
                                + ", maxReg=" + maxReg + ": incremental " + ranked(incremental)
                                + " vs from scratch " + ranked(fromScratch);
                    }
                }
                MinerWorkCounters c = miner.counters();
                tsuEvaluations += c.tsuEvaluations();
                nodesExpanded += c.nodesExpanded();
                ldbScans += c.ldbSequenceScans();
                ndbScans += c.ndbSequenceScans();
                reexpanded += c.reexpandedParents();
                dropRounds += c.thresholdDropRounds();
                treeSizes += c.treeSize();
                prunedMaxEntries += c.prunedMaxEntries();
                current = incremental;
                db = grown;
            }
        }
        System.out.printf("pruning-buffer protocol=%s kPrimeFactor=%.1f rounds=%d mismatches=%d"
                        + " thresholdDropRounds=%d reexpandedParents=%d tsuEvaluations=%d nodesExpanded=%d"
                        + " ldbSequenceScans=%d ndbSequenceScans=%d treeSizeSum=%d prunedMaxEntriesSum=%d%n",
                protocol, factor, rounds, mismatches, dropRounds, reexpanded, tsuEvaluations, nodesExpanded,
                ldbScans, ndbScans, treeSizes, prunedMaxEntries);

        assertEquals(0, mismatches, protocol + ", k' = " + factor + "k: " + mismatches + " of " + rounds
                + " rounds differ from mining from scratch; first: " + first);
        if (protocol != GrowthScenarios.Protocol.EXTEND_ONLY) {
            assertTrue(dropRounds > 0, protocol + ", k' = " + factor + "k: no round had its floor below "
                    + "the previous pruning threshold, so the mechanism was never exercised");
            assertTrue(reexpanded > 0, protocol + ", k' = " + factor + "k: no parent was re-expanded, "
                    + "so the re-expansion step was never exercised");
        }
    }

    /** The reported top-k, in order, with utilities: stricter than comparing sets. */
    private static List<String> ranked(MiningResult r) {
        List<String> out = new ArrayList<>();
        for (CandidateNode c : r.getTopK()) {
            out.add(c.getPattern() + "=" + c.getUSD());
        }
        return out;
    }
}

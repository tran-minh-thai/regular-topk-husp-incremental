package irhuspminer;

import irhuspminer.utility.Pattern;
import org.junit.jupiter.api.Test;
import preprocessing.model.QSequence;
import preprocessing.model.SequenceDatabase;

import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Random;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The top-k threshold is NOT monotone under append-only growth once the
 * regularity constraint is in force. Utilities only grow, but a pattern in
 * the top-k can lose regularity purely because new sequences were appended
 * after its last occurrence. It then leaves the top-k and the k-th utility
 * falls. Any incremental miner that keeps the previous round's threshold as a
 * pruning floor then discards regular patterns whose bound lies between the
 * new and the old threshold.
 *
 * These tests pin that case down. They are expected to FAIL against an
 * incremental miner that assumes a non-decreasing threshold.
 */
class IrhuspMinerThresholdDropTest {

    private static final int A = 1;
    private static final int C = 3;

    @Test
    void topKPatternLosingRegularityMustNotHidePatternsBelowTheOldThreshold() {
        // Round 1 (n = 3): <a> occurs in c1, c2 with utility 20 and periods {1, 1, 2}: regular for maxReg = 2.
        // <c> occurs in c3 only, first gap 3: not regular. Top-1 = <a>, threshold 20.
        Map<String, QSequence> m = new LinkedHashMap<>();
        m.put("c1", new QSequence("c1", Arrays.asList(GrowthScenarios.element(1, A, 1, 10))));
        m.put("c2", new QSequence("c2", Arrays.asList(GrowthScenarios.element(1, A, 1, 10))));
        m.put("c3", new QSequence("c3", Arrays.asList(GrowthScenarios.element(1, C, 1, 15))));
        SequenceDatabase sd = new SequenceDatabase(m);

        // Round 2 (n = 4): c1 is extended with {c}, customer c4 = <{c}> is added.
        // <a> gains nothing, its trailing gap becomes 5 - 2 = 3 > 2: it LOSES regularity.
        // <c> now occurs in c1, c3, c4 with periods {1, 2, 1, 1}: regular, utility 17 < 20.
        Map<String, QSequence> m2 = new LinkedHashMap<>(sd.asMap());
        m2.put("c1", new QSequence("c1", Arrays.asList(
                GrowthScenarios.element(1, A, 1, 10), GrowthScenarios.element(2, C, 1, 1))));
        m2.put("c4", new QSequence("c4", Arrays.asList(GrowthScenarios.element(1, C, 1, 1))));
        SequenceDatabase sdPrime = new SequenceDatabase(m2);

        int k = 1;
        long maxReg = 2;
        MiningResult prior = new IrhuspMinerStatic(sd, k, maxReg).mineFull();
        MiningResult fromScratch = new IrhuspMinerStatic(sdPrime, k, maxReg).mineFull();

        // Preconditions: the scenario really is a threshold drop.
        assertEquals(20.0, prior.getThetaFinal(), 1e-9, "round 1 threshold");
        assertEquals(17.0, fromScratch.getThetaFinal(), 1e-9, "round 2 threshold, from scratch");

        MiningResult incremental = new IrhuspMinerIncremental(sd, sdPrime, k, maxReg).mine(prior);
        assertEquals(topKPatterns(fromScratch), topKPatterns(incremental),
                "the incremental top-k must equal mining from scratch even when the threshold drops");
    }

    @Test
    void growthProtocolsReallyProduceThresholdDrops() {
        // Guards the randomized test below: it only means something if drops actually occur.
        // Also pins the regularity-free baseline: extending existing customers never lowers the threshold.
        int drops = countTrueDrops(GrowthScenarios.Protocol.NEW_CUSTOMERS_ONLY, 200);
        assertTrue(drops > 0, "new-customer growth must produce at least one threshold drop, got " + drops);
        assertEquals(0, countTrueDrops(GrowthScenarios.Protocol.EXTEND_ONLY, 200),
                "extending existing sequences cannot lower the threshold: n does not change");
    }

    @Test
    void chainedRoundsMatchFromScratch_extendOnly() {
        assertChainedRoundsMatch(GrowthScenarios.Protocol.EXTEND_ONLY, 300);
    }

    @Test
    void chainedRoundsMatchFromScratch_newCustomersOnly() {
        assertChainedRoundsMatch(GrowthScenarios.Protocol.NEW_CUSTOMERS_ONLY, 300);
    }

    @Test
    void chainedRoundsMatchFromScratch_mixed() {
        assertChainedRoundsMatch(GrowthScenarios.Protocol.MIXED, 300);
    }

    // ===== helpers =====

    private static final int ROUNDS = 5;
    private static final int MAX_ITEM = 5;

    private static int countTrueDrops(GrowthScenarios.Protocol protocol, int trials) {
        Random rnd = new Random(20260930L + protocol.ordinal());
        int drops = 0;
        for (int t = 0; t < trials; t++) {
            SequenceDatabase db = GrowthScenarios.randomDatabase(rnd, 5 + rnd.nextInt(6), MAX_ITEM);
            int k = 1 + rnd.nextInt(5);
            long maxReg = 2 + rnd.nextInt(4);
            double previous = new IrhuspMinerStatic(db, k, maxReg).mineFull().getThetaFinal();
            for (int round = 0; round < ROUNDS; round++) {
                db = GrowthScenarios.grow(rnd, db, MAX_ITEM, protocol);
                double current = new IrhuspMinerStatic(db, k, maxReg).mineFull().getThetaFinal();
                if (current < previous - 1e-9) {
                    drops++;
                }
                previous = current;
            }
        }
        return drops;
    }

    /**
     * Each incremental round starts from the PREVIOUS INCREMENTAL result, as it would in use,
     * and is compared with mining the same database from scratch. Reports the number of
     * mismatching rounds and the first one, so a failure is reproducible.
     */
    private static void assertChainedRoundsMatch(GrowthScenarios.Protocol protocol, int trials) {
        Random rnd = new Random(20260930L + 100 + protocol.ordinal());
        int rounds = 0;
        int mismatches = 0;
        String first = null;
        for (int t = 0; t < trials; t++) {
            SequenceDatabase db = GrowthScenarios.randomDatabase(rnd, 5 + rnd.nextInt(6), MAX_ITEM);
            int k = 1 + rnd.nextInt(5);
            long maxReg = 2 + rnd.nextInt(4);
            MiningResult current = new IrhuspMinerStatic(db, k, maxReg).mineFull();
            for (int round = 0; round < ROUNDS; round++) {
                SequenceDatabase grown = GrowthScenarios.grow(rnd, db, MAX_ITEM, protocol);
                MiningResult incremental = new IrhuspMinerIncremental(db, grown, k, maxReg).mine(current);
                MiningResult fromScratch = new IrhuspMinerStatic(grown, k, maxReg).mineFull();
                rounds++;
                if (!sameTopK(incremental, fromScratch)) {
                    mismatches++;
                    if (first == null) {
                        first = "trial " + t + ", round " + round + ", k=" + k + ", maxReg=" + maxReg
                                + ": incremental " + topKPatterns(incremental)
                                + " vs from scratch " + topKPatterns(fromScratch);
                    }
                }
                current = incremental;
                db = grown;
            }
        }
        assertEquals(0, mismatches, protocol + ": " + mismatches + " of " + rounds
                + " rounds differ from mining from scratch; first: " + first);
    }

    private static Set<Pattern> topKPatterns(MiningResult r) {
        Set<Pattern> s = new HashSet<>();
        for (CandidateNode c : r.getTopK()) {
            s.add(c.getPattern());
        }
        return s;
    }

    private static boolean sameTopK(MiningResult a, MiningResult b) {
        if (!topKPatterns(a).equals(topKPatterns(b))) {
            return false;
        }
        double aMin = a.getTopK().isEmpty() ? -1 : a.getTopK().get(a.getTopK().size() - 1).getUSD();
        double bMin = b.getTopK().isEmpty() ? -1 : b.getTopK().get(b.getTopK().size() - 1).getUSD();
        return Math.abs(aMin - bMin) < 1e-9;
    }
}

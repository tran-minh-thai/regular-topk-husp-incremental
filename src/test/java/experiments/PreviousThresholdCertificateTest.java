// SPDX-License-Identifier: MIT
package experiments;

import irhuspminer.fastcore.FastCoreConfig;
import irhuspminer.fastcore.FastTopKMiner;
import org.junit.jupiter.api.Test;
import preprocessing.model.SequenceDatabase;

import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The certificate of the miner and the exact method built on it, on random append-only chains, against mining
 * from scratch: no round is certified and wrong, the certified method is exact in every round, the certificate is
 * the comparison it is defined as (largest record below the k-th utility, read off the result), and the chains
 * hold the cases that make these checks bite: rounds where the update keeping the previous threshold is wrong,
 * rounds where the threshold fell and the certificate still holds, and rounds the certified method mines again.
 */
class PreviousThresholdCertificateTest {

    @Test
    void theCertificateIsSoundAndTheCertifiedMethodIsExact() {
        int rounds = 0;
        int fell = 0;
        int t2aWrong = 0;
        int certifiedWhereFell = 0;
        int minedAgain = 0;
        int uncertifiedButRight = 0;
        int repairedRounds = 0;
        int repairedWhereT2aWrong = 0;
        long repairedReads = 0;
        long t3Reads = 0;
        for (long seed : new long[] {20261029L, 20261030L}) {
            Random rnd = new Random(seed);
            for (int trial = 0; trial < 200; trial++) {
                int k = 1 + rnd.nextInt(4);
                long rho = 2 + rnd.nextInt(4);
                List<List<preprocessing.io.TransactionRecord>> parts = ExperimentRunnerTest.randomParts(rnd, 10, 8);
                List<PreviousThresholdCertificate.Row> rows = PreviousThresholdCertificate.rounds(
                        BatchSource.ofParts(parts), "R", k, rho);
                BatchSource replay = BatchSource.ofParts(parts);
                SequenceDatabase db = replay.restart();
                var t2a = ThresholdDropAnatomy.miner(Arm.T2A, db, k, rho);
                for (PreviousThresholdCertificate.Row row : rows) {
                    String where = "seed " + seed + " trial " + trial + " round " + row.round;
                    db = replay.next();
                    t2a.update(db);
                    var scratch = new FastTopKMiner(db, k, rho, k, FastCoreConfig.baseline()).mineFull();
                    List<String> exact = ThresholdDropAnatomy.ranked(scratch);
                    rounds++;
                    assertEquals(exact.equals(ThresholdDropAnatomy.ranked(t2a.result())), row.t2aEqual, where);
                    double largest = t2a.result().getPrunedMax().values().stream().mapToDouble(Double::doubleValue)
                            .max().orElse(0);
                    var top = t2a.result().getTopK();
                    boolean byDefinition = top.size() == k && largest < top.get(k - 1).getUSD();
                    assertEquals(byDefinition, row.t2aCertified, where + ": certificate by its definition");
                    assertEquals((long) largest, row.t2aLargestRecord, where + ": largest record");
                    if (row.t2aCertified) {
                        assertTrue(row.t2aEqual, where + ": certified, yet the top-k is wrong");
                    }
                    assertTrue(row.certifiedArmEqual, where + ": the certified method is not exact");
                    assertTrue(row.repairedEqual, where + ": the repaired method is not exact");
                    assertTrue(row.repairedCertifiedAfter, where + ": the certificate fails after the repair");
                    repairedRounds += row.repairedParents > 0 ? 1 : 0;
                    repairedReads += row.repairedReads;
                    t3Reads += row.t3Reads;
                    fell += row.thresholdFell ? 1 : 0;
                    t2aWrong += row.t2aEqual ? 0 : 1;
                    certifiedWhereFell += row.thresholdFell && row.t2aCertified ? 1 : 0;
                    minedAgain += row.minedAgain ? 1 : 0;
                    uncertifiedButRight += !row.t2aCertified && row.t2aEqual ? 1 : 0;
                }
                // a fresh replay of T2a-repaired alone, so a repair whose effect on later rounds is wrong shows too
                BatchSource again = BatchSource.ofParts(parts);
                SequenceDatabase dbr = again.restart();
                var t2aOnly = ThresholdDropAnatomy.miner(Arm.T2A, dbr, k, rho);
                var repairedOnly = ThresholdDropAnatomy.miner(Arm.T2A_REPAIRED, dbr, k, rho);
                for (int r = 1; r <= again.increments(); r++) {
                    dbr = again.next();
                    t2aOnly.update(dbr);
                    repairedOnly.update(dbr);
                    var scratch = new FastTopKMiner(dbr, k, rho, k, FastCoreConfig.baseline()).mineFull();
                    List<String> exact = ThresholdDropAnatomy.ranked(scratch);
                    assertEquals(exact, ThresholdDropAnatomy.ranked(repairedOnly.result()),
                            "seed " + seed + " trial " + trial + " round " + r + ": repaired replay");
                    if (!exact.equals(ThresholdDropAnatomy.ranked(t2aOnly.result()))
                            && repairedOnly.statistics().repairedParents() > 0) {
                        repairedWhereT2aWrong++;
                    }
                }
            }
        }
        System.out.println("previous threshold certificate: rounds=" + rounds + " thresholdFell=" + fell
                + " t2aWrong=" + t2aWrong + " certifiedWhereThresholdFell=" + certifiedWhereFell
                + " certifiedArmMinedAgain=" + minedAgain + " uncertifiedButRight=" + uncertifiedButRight
                + " repairedRounds=" + repairedRounds + " repairedWhereT2aWrong=" + repairedWhereT2aWrong
                + " repairedReads=" + repairedReads + " t3Reads=" + t3Reads);
        assertTrue(t2aWrong > 0, "T2a was never wrong, so soundness was not tested");
        assertTrue(certifiedWhereFell > 0, "the certificate never held where the threshold fell");
        assertTrue(minedAgain > 0, "the certified method never mined a round again");
        assertTrue(repairedRounds > 0, "no round was repaired");
        assertTrue(repairedWhereT2aWrong > 0, "no repair happened in a round where T2a alone is wrong");
    }

    @Test
    void theCertifiedRuleRefusesTheLookAheadBound() {
        SequenceDatabase db = BatchSource.ofParts(ExperimentRunnerTest.randomParts(new Random(1L), 2, 4)).restart();
        IllegalArgumentException e = org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> ThresholdDropAnatomy.miner(Arm.T2A_CERTIFIED, Arm.T3_LOOKAHEAD.config, db, 2, 3));
        assertTrue(e.getMessage().contains("certificate"));
        var t2aLookahead = ThresholdDropAnatomy.miner(Arm.T2A, Arm.T3_LOOKAHEAD.config, db, 2, 3);
        assertFalse(t2aLookahead.certifiesExactTopK(), "nothing is certified under the look-ahead bound");
    }
}

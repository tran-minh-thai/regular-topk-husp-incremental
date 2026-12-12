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
 * The anatomy probe on random append-only chains, against its own definitions: a row is a pattern of the exact top-k
 * of a round where the k-th utility fell, below the previous pruning threshold of T2a; its pattern, its utility and the
 * new k-th utility are those of mining from scratch, and its node bound bounds its utility. And, the reason the probe
 * exists: a round where T2a is wrong must show at least one such pattern whose bound lies below the previous
 * threshold.
 */
class ThresholdDropAnatomyTest {

    @Test
    void rowsFollowTheirDefinitionsAndEveryWrongRoundOfT2aShowsABoundBelowTheOldThreshold() {
        Random rnd = new Random(20261029L);
        int dropRounds = 0;
        int wrongRounds = 0;
        int rowsChecked = 0;
        int boundBelow = 0;
        int untrackedBefore = 0;
        for (int trial = 0; trial < 300; trial++) {
            int k = 1 + rnd.nextInt(4);
            long rho = 2 + rnd.nextInt(4);
            List<List<preprocessing.io.TransactionRecord>> parts = ExperimentRunnerTest.randomParts(rnd, 8, 6);
            int[] counts = {0, 0};
            List<ThresholdDropAnatomy.Row> rows = ThresholdDropAnatomy.anatomy(BatchSource.ofParts(parts), "R", k, rho,
                    counts);
            dropRounds += counts[0];
            wrongRounds += counts[1];
            BatchSource replay = BatchSource.ofParts(parts);
            SequenceDatabase db = replay.restart();
            var t2a = ThresholdDropAnatomy.miner(Arm.T2A, db, k, rho);
            for (int r = 1; r <= replay.increments(); r++) {
                java.util.Set<irhuspminer.utility.Pattern> before = new java.util.HashSet<>(
                        t2a.result().getSurvivingTree().keySet());
                db = replay.next();
                t2a.update(db);
                for (ThresholdDropAnatomy.Row row : rows) {
                    if (row.round != r) {
                        continue;
                    }
                    rowsChecked++;
                    var scratch = new FastTopKMiner(db, k, rho, k, FastCoreConfig.baseline()).mineFull();
                    assertEquals(scratch.getThetaFinal(), row.thetaNew, 0.0, "trial " + trial + " round " + r);
                    assertTrue(row.utility < row.pruningPrevious, "a row is below the previous threshold");
                    assertTrue(row.thetaNew < row.thetaPrevious, "a row belongs to a round where the k-th utility fell");
                    assertTrue(scratch.getTopK().stream().anyMatch(n -> n.getPattern().toString().equals(row.pattern)
                            && n.getUSD() == row.utility), "the pattern and its utility are those of mining from scratch");
                    assertFalse(Double.isNaN(row.nodeBound), "the exact miner tracks every top-k pattern");
                    assertTrue(row.nodeBound >= row.utility, "the node bound bounds the utility");
                    assertEquals(before.stream().anyMatch(q -> q.toString().equals(row.pattern)), row.trackedByT2aBefore,
                            "tracked by T2a before the round");
                    if (!row.trackedByT2aBefore) {
                        untrackedBefore++;
                    }
                    if (row.boundReaches().equals("no")) {
                        boundBelow++;
                    }
                }
            }
            for (int r = 1; r <= 8; r++) {
                final int round = r;
                boolean wrong = rows.stream().anyMatch(row -> row.round == round && !row.t2aTopKEqual);
                if (wrong) {
                    assertTrue(rows.stream().anyMatch(row -> row.round == round && row.boundReaches().equals("no")),
                            "trial " + trial + " round " + r + ": T2a is wrong, yet every pattern it had to keep "
                                    + "reaches the previous threshold");
                }
            }
        }
        System.out.println("threshold drop anatomy: dropRounds=" + dropRounds + " t2aWrongRounds=" + wrongRounds
                + " rowsChecked=" + rowsChecked + " boundBelowPreviousThreshold=" + boundBelow
                + " notTrackedByT2aBefore=" + untrackedBefore);
        assertTrue(rowsChecked > 0, "no row was produced, so nothing was checked");
        assertTrue(wrongRounds > 0, "T2a was never wrong, so the case the probe explains was not met");
        assertTrue(boundBelow > 0, "no pattern had a bound below the previous threshold");
        assertTrue(untrackedBefore > 0, "every pattern was tracked before its round, so that column was not tested");
    }

    /**
     * Under the look-ahead bound: the exact miner agrees with T3 under PEU in every round, every row follows its
     * definition against mining from scratch, and the column comparing T2a with the exact top-k agrees with a replay
     * of T2a under the same bound.
     */
    @Test
    void underTheLookAheadBoundRowsFollowTheirDefinitionsAndTheComparisonColumnIsThatOfAReplay() {
        // Seed and shape chosen so that some round tells the two bounds apart: on most random chains T2a is right or
        // wrong in the same rounds under both, and a look-ahead mode silently using PEU could not be seen.
        Random rnd = new Random(20261029L);
        int rowsChecked = 0;
        int wrongRounds = 0;
        int roundsCompared = 0;
        int roundsTellingBoundsApart = 0;
        for (int trial = 0; trial < 300; trial++) {
            int k = 1 + rnd.nextInt(4);
            long rho = 2 + rnd.nextInt(4);
            List<List<preprocessing.io.TransactionRecord>> parts = ExperimentRunnerTest.randomParts(rnd, 10, 8);
            int[] counts = {0, 0, 0};
            List<ThresholdDropAnatomy.Row> rows = ThresholdDropAnatomy.anatomy(BatchSource.ofParts(parts), "R", k, rho,
                    true, counts);
            assertEquals(0, counts[2], "trial " + trial + ": T3-lookahead differs from T3 under PEU");
            wrongRounds += counts[1];
            BatchSource replay = BatchSource.ofParts(parts);
            SequenceDatabase db = replay.restart();
            var t2a = ThresholdDropAnatomy.miner(Arm.T2A, Arm.T3_LOOKAHEAD.config, db, k, rho);
            var t2aPeu = ThresholdDropAnatomy.miner(Arm.T2A, db, k, rho);
            int replayWrong = 0;
            for (int r = 1; r <= replay.increments(); r++) {
                db = replay.next();
                t2a.update(db);
                t2aPeu.update(db);
                var scratch = new FastTopKMiner(db, k, rho, k, FastCoreConfig.baseline()).mineFull();
                boolean equal = ThresholdDropAnatomy.ranked(scratch).equals(ThresholdDropAnatomy.ranked(t2a.result()));
                if (equal != ThresholdDropAnatomy.ranked(scratch).equals(ThresholdDropAnatomy.ranked(t2aPeu.result()))) {
                    roundsTellingBoundsApart++;
                }
                roundsCompared++;
                if (!equal) {
                    replayWrong++;
                }
                for (ThresholdDropAnatomy.Row row : rows) {
                    if (row.round != r) {
                        continue;
                    }
                    rowsChecked++;
                    assertEquals("lookahead", row.bound);
                    assertEquals(scratch.getThetaFinal(), row.thetaNew, 0.0, "trial " + trial + " round " + r);
                    assertTrue(row.utility < row.pruningPrevious, "a row is below the previous threshold");
                    assertTrue(row.thetaNew < row.thetaPrevious, "a row belongs to a round where the k-th utility fell");
                    assertTrue(scratch.getTopK().stream().anyMatch(n -> n.getPattern().toString().equals(row.pattern)
                            && n.getUSD() == row.utility), "the pattern and its utility are those of mining from scratch");
                    assertEquals(equal, row.t2aTopKEqual, "trial " + trial + " round " + r + ": comparison column");
                }
            }
            assertEquals(replayWrong, counts[1], "trial " + trial + ": rounds where T2a under the look-ahead bound "
                    + "differs from mining from scratch, over every round");
        }
        System.out.println("threshold drop anatomy, look-ahead bound: roundsCompared=" + roundsCompared
                + " t2aWrongRounds=" + wrongRounds + " rowsChecked=" + rowsChecked
                + " roundsWhereT2aIsRightUnderOneBoundOnly=" + roundsTellingBoundsApart);
        assertTrue(rowsChecked > 0, "no row was produced, so nothing was checked");
        assertTrue(roundsTellingBoundsApart > 0, "T2a is right or wrong in the same rounds under both bounds, so the "
                + "look-ahead mode cannot be told from PEU on these chains");
    }
}

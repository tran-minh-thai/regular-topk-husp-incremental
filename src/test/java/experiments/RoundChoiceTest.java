// SPDX-License-Identifier: MIT
package experiments;

import irhuspminer.CandidateNode;
import irhuspminer.fastcore.FastCoreConfig;
import irhuspminer.fastcore.FastIncrementalMiner;
import irhuspminer.fastcore.FastTopKMiner;
import irhuspminer.fastcore.IncrementalStatistics;
import org.junit.jupiter.api.Test;
import preprocessing.model.SequenceDatabase;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The round-level choice between updating and mining from scratch: every round's choice is the rule recomputed here
 * from the counts the miner reports (kappa times the reads of the last update round against the reads of the last full
 * mining scaled to the current number of sequences), the top-k is exact in every round, and the chains hold both
 * choices, so the check bites.
 */
class RoundChoiceTest {

    static List<String> ranked(List<CandidateNode> top) {
        List<String> out = new ArrayList<>();
        for (CandidateNode c : top) {
            out.add(c.getPattern() + "=" + (long) c.getUSD());
        }
        return out;
    }

    @Test
    void everyChoiceIsTheRuleAndEveryRoundIsExact() {
        int[] seen = {0, 0};
        for (double kappa : new double[] {0.5, 2.0, 8.0}) {
            Random rnd = new Random(20261030L);
            for (int trial = 0; trial < 150; trial++) {
                int k = 1 + rnd.nextInt(4);
                long rho = 2 + rnd.nextInt(4);
                var parts = ExperimentRunnerTest.randomParts(rnd, 10, 8);
                var source = BatchSource.ofParts(parts);
                SequenceDatabase db = source.restart();
                FastIncrementalMiner miner = new FastIncrementalMiner(db, k, rho, k, FastCoreConfig.baseline(),
                        FastIncrementalMiner.Options.all(), FastIncrementalMiner.Update.DROP_AWARE, 0L, 0L);
                miner.setRemineWhenUpdateDearer(kappa);
                IncrementalStatistics st = miner.statistics();
                long lastUpdate = -1;
                long lastScratch = st.ldbSequenceVisits() + st.ndbSequenceVisits();
                long lastScratchN = db.size();
                for (int r = 1; r <= source.increments(); r++) {
                    db = source.next();
                    boolean expected = lastUpdate >= 0 && kappa * lastUpdate > (double) lastScratch * db.size() / lastScratchN;
                    miner.update(db);
                    st = miner.statistics();
                    String where = "kappa " + kappa + " trial " + trial + " round " + r;
                    assertEquals(expected, st.roundChoiceRemined(), where + ": the choice is the rule");
                    long reads = st.ldbSequenceVisits() + st.ndbSequenceVisits();
                    if (expected) {
                        lastScratch = reads;
                        lastScratchN = db.size();
                        seen[1]++;
                    } else {
                        lastUpdate = reads;
                        seen[0]++;
                    }
                    var scratch = new FastTopKMiner(db, k, rho, k, FastCoreConfig.baseline()).mineFull();
                    assertEquals(ranked(scratch.getTopK()), ranked(miner.topK()), where + ": exact");
                }
            }
        }
        System.out.println("round-level choice: rounds updated " + seen[0] + ", rounds mined from scratch " + seen[1]);
        assertTrue(seen[0] > 0 && seen[1] > 0, "both choices must occur");
    }

    @Test
    void theChoiceIsRefusedOutsideTheDropAwareUpdateAndForANonPositiveKappa() {
        SequenceDatabase db = BatchSource.ofParts(ExperimentRunnerTest.randomParts(new Random(1L), 2, 4)).restart();
        var t2a = new FastIncrementalMiner(db, 2, 3, 2, FastCoreConfig.baseline(), FastIncrementalMiner.Options.all(),
                FastIncrementalMiner.Update.PREVIOUS_THRESHOLD, 0L, 0L);
        assertThrows(IllegalArgumentException.class, () -> t2a.setRemineWhenUpdateDearer(2.0));
        var t3 = new FastIncrementalMiner(db, 2, 3, 2, FastCoreConfig.baseline(), FastIncrementalMiner.Options.all(),
                FastIncrementalMiner.Update.DROP_AWARE, 0L, 0L);
        assertThrows(IllegalArgumentException.class, () -> t3.setRemineWhenUpdateDearer(0.0));
    }
}

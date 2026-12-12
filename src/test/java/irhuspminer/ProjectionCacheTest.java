// SPDX-License-Identifier: MIT
package irhuspminer;

import irhuspminer.fastcore.FastCoreConfig;
import irhuspminer.fastcore.FastIncrementalMiner;
import irhuspminer.fastcore.IncrementalStatistics;
import org.junit.jupiter.api.Test;
import preprocessing.model.SequenceDatabase;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The projection cache of the drop-aware update against the same update without it, round by round: the same top-k,
 * tree, records and expansions; the reads of the cached run fewer by exactly the reads it reports as saved; every
 * reused projection equal to one rebuilt in full (check mode); and, under growth that extends an old sequence, no
 * reuse from that round on.
 */
class ProjectionCacheTest {

    static List<String> ranked(List<CandidateNode> top) {
        List<String> out = new ArrayList<>();
        for (CandidateNode c : top) {
            out.add(c.getPattern() + "=" + (long) c.getUSD());
        }
        return out;
    }

    static FastIncrementalMiner miner(SequenceDatabase db, int k, long rho, boolean cache) {
        FastIncrementalMiner m = new FastIncrementalMiner(db, k, rho, k, FastCoreConfig.baseline(),
                FastIncrementalMiner.Options.all(), FastIncrementalMiner.Update.DROP_AWARE, 0L, 0L);
        if (cache) {
            m.setProjectionCache(true);
            m.setProjectionCacheCheck(true);
        }
        return m;
    }

    static long reads(IncrementalStatistics st) {
        return st.ldbSequenceVisits() + st.ndbSequenceVisits();
    }

    @Test
    void withAppendedSequencesOnlyEverythingButTheReadsIsTheSameAndTheReadsDropByTheSavedCount() {
        long saved = 0;
        long checks = 0;
        int rounds = 0;
        for (int trial = 0; trial < 300; trial++) {
            Random rnd = new Random(20261031L + trial);
            int k = 1 + rnd.nextInt(4);
            long rho = 2 + rnd.nextInt(4);
            SequenceDatabase db = GrowthScenarios.randomDatabase(rnd, 6 + rnd.nextInt(6), 6);
            FastIncrementalMiner plain = miner(db, k, rho, false);
            FastIncrementalMiner cached = miner(db, k, rho, true);
            for (int r = 1; r <= 10; r++) {
                db = GrowthScenarios.grow(rnd, db, 6, GrowthScenarios.Protocol.NEW_CUSTOMERS_ONLY);
                plain.update(db);
                cached.update(db);
                rounds++;
                String where = "trial " + trial + " round " + r;
                IncrementalStatistics a = plain.statistics();
                IncrementalStatistics b = cached.statistics();
                assertEquals(ranked(plain.topK()), ranked(cached.topK()), where + ": top-k");
                assertEquals(a.treeSize(), b.treeSize(), where + ": tree");
                assertEquals(a.records(), b.records(), where + ": records");
                assertEquals(a.expandedNodes(), b.expandedNodes(), where + ": expansions");
                assertEquals(a.selectorReexpand(), b.selectorReexpand(), where + ": selector choices");
                assertEquals(reads(a) - reads(b), b.projectionReadsSaved(), where + ": reads saved, exactly");
                saved += b.projectionReadsSaved();
                checks += b.projectionCacheChecks();
            }
        }
        System.out.println("projection cache: rounds " + rounds + ", reads saved " + saved + ", reused projections "
                + "rebuilt and compared " + checks);
        assertTrue(saved > 0, "no read was saved, so the cache was never used");
        assertTrue(checks > 0, "no reused projection was compared with a rebuilt one");
    }

    @Test
    void afterAnOldSequenceIsExtendedNothingIsReused() {
        int roundsAfterExtension = 0;
        for (int trial = 0; trial < 200; trial++) {
            Random rnd = new Random(77L + trial);
            int k = 1 + rnd.nextInt(3);
            long rho = 3 + rnd.nextInt(3);
            SequenceDatabase db = GrowthScenarios.randomDatabase(rnd, 8, 6);
            FastIncrementalMiner plain = miner(db, k, rho, false);
            FastIncrementalMiner cached = miner(db, k, rho, true);
            boolean extended = false;
            for (int r = 1; r <= 8; r++) {
                GrowthScenarios.Protocol protocol = r == 4 ? GrowthScenarios.Protocol.MIXED
                        : GrowthScenarios.Protocol.NEW_CUSTOMERS_ONLY;
                db = GrowthScenarios.grow(rnd, db, 6, protocol);
                extended |= protocol == GrowthScenarios.Protocol.MIXED;
                plain.update(db);
                cached.update(db);
                assertEquals(ranked(plain.topK()), ranked(cached.topK()), "trial " + trial + " round " + r);
                if (extended) {
                    roundsAfterExtension++;
                    assertEquals(0, cached.statistics().projectionRowsReused(), "trial " + trial + " round " + r
                            + ": rows reused after an extension");
                    assertEquals(reads(plain.statistics()), reads(cached.statistics()), "same reads once disabled");
                }
            }
        }
        assertTrue(roundsAfterExtension > 0);
    }
}

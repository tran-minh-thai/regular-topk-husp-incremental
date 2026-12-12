// SPDX-License-Identifier: MIT
package irhuspminer;

import irhuspminer.fastcore.FastCoreConfig;
import irhuspminer.fastcore.FastTopKMiner;
import irhuspminer.regularity.GlobalDatabaseSize;
import irhuspminer.regularity.RegularityTracker;
import irhuspminer.utility.Pattern;
import irhuspminer.utility.SequenceUtility;
import org.junit.jupiter.api.Test;
import preprocessing.model.QSequence;
import preprocessing.model.SequenceDatabase;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The state the fast core hands to a later round, checked against what the
 * incremental miner's argument needs, recomputed by EXHAUSTIVE enumeration
 * rather than through any bound.
 *
 * The fast core records other bounds than the definition-based miner, so
 * the property checked is the one the argument actually uses: a record must
 * be at least the utility of every regular pattern in the subtree it stands
 * for. Concretely, for every tracked node (or the virtual root) and every
 * one-step extension missing from the tree, the extension occurs nowhere, or
 * is not regular, or the record under the node is at least the largest
 * utility of a regular pattern at or below the extension. Every tracked node
 * must carry its exact utility, be regular, and carry a bound at least the
 * largest utility of a regular pattern at or below it.
 *
 * Each kind of cut that writes a record must actually happen in the data,
 * otherwise a missing record of that kind cannot be caught: the test counts
 * the cuts per kind and requires every count to be positive. A database
 * with few items makes every item frequent and its sequence-weighted utility
 * high, so cuts on that utility almost never happen there; a third of the
 * databases therefore draw from many items, which makes items rare.
 */
class FastCorePrunedBranchInvariantTest {

    @Test
    void recordsCoverEveryMissingSubtreeInEveryConfiguration() {
        Random rnd = new Random(20260930L + 320);
        int coveredByRecord = 0;
        int results = 0;
        long[] cuts = new long[4]; // eucs, swu, bound, node condition
        for (int t = 0; t < 60; t++) {
            SequenceDatabase db;
            switch (t % 3) {
                case 0:
                    db = GrowthScenarios.randomDatabase(rnd, 5 + rnd.nextInt(6), 5);
                    break;
                case 1:
                    db = FastCoreTestSupport.tieHeavyDatabase(rnd, 5 + rnd.nextInt(6), 5);
                    break;
                default:
                    db = GrowthScenarios.randomDatabase(rnd, 5 + rnd.nextInt(6), 20);
                    break;
            }
            int k = 1 + rnd.nextInt(5);
            long maxReg = 2 + rnd.nextInt(4);
            Checker checker = new Checker(db, maxReg);
            for (FastCoreConfig config : FastCoreTestSupport.allConfigs()) {
                FastTopKMiner miner = new FastTopKMiner(db, k, maxReg, config);
                MiningResult r = miner.mineFull();
                cuts[0] += miner.statistics().cutByEucs();
                cuts[1] += miner.statistics().cutBySwu();
                cuts[2] += miner.statistics().cutByBound();
                cuts[3] += miner.statistics().cutByNodeCondition();
                coveredByRecord += checker.check(r, "trial " + t + ", k=" + k + ", maxReg=" + maxReg + ", " + config);
                results++;
            }
        }
        System.out.println("fast core invariant: results=" + results + " missingExtensionsCoveredByRecord=" + coveredByRecord
                + " cutsByEucs=" + cuts[0] + " cutsBySwu=" + cuts[1] + " cutsByBound=" + cuts[2]
                + " cutsByNodeCondition=" + cuts[3]);
        assertTrue(coveredByRecord > 0, "no missing extension relied on a record, so records were not tested");
        String[] kinds = {"co-occurrence", "sequence-weighted utility", "bound", "node condition"};
        for (int i = 0; i < cuts.length; i++) {
            assertTrue(cuts[i] > 0, "no cut by " + kinds[i] + " happened, so its record was not tested");
        }
    }

    private static final class Checker {
        final SequenceDatabase db;
        final long maxReg;
        final GlobalDatabaseSize n;
        final List<Integer> items;
        final Map<Pattern, Double> subtreeMax = new HashMap<>();

        Checker(SequenceDatabase db, long maxReg) {
            this.db = db;
            this.maxReg = maxReg;
            this.n = new GlobalDatabaseSize(db.size());
            TreeSet<Integer> all = new TreeSet<>();
            for (QSequence s : db.allSequences()) {
                for (var e : s.getElements()) {
                    for (var it : e.getItems()) {
                        all.add(it.getItemId());
                    }
                }
            }
            this.items = new ArrayList<>(all);
        }

        int check(MiningResult r, String where) {
            Map<Pattern, CandidateNode> tree = r.getSurvivingTree();
            Map<Pattern, Double> records = r.getPrunedMax();
            for (Map.Entry<Pattern, CandidateNode> e : tree.entrySet()) {
                Pattern p = e.getKey();
                if (p.length() > 1) {
                    assertTrue(tree.containsKey(p.parent()), where + ": " + p + " tracked without its parent");
                }
                assertEquals(SequenceUtility.uDatabase(p, db), e.getValue().getUSD(), 0.0, where + ": utility of " + p);
                assertTrue(isRegular(p), where + ": tracked " + p + " is not regular");
                assertTrue(e.getValue().getTsuSD() >= subtreeMax(p), where + ": bound of " + p + " below its subtree");
            }
            for (Pattern key : records.keySet()) {
                assertTrue(key.isEmpty() || tree.containsKey(key), where + ": record under untracked " + key);
            }
            int covered = 0;
            List<Pattern> parents = new ArrayList<>(tree.keySet());
            parents.add(Pattern.empty());
            for (Pattern parent : parents) {
                for (Pattern child : IrhuspMinerStatic.generateExtensions(parent, items)) {
                    if (tree.containsKey(child) || !occurs(child) || !isRegular(child)) {
                        continue;
                    }
                    double needed = subtreeMax(child);
                    Double record = records.get(parent);
                    assertTrue(record != null && record >= needed, where + ": " + child + " is regular and missing, "
                            + "its subtree reaches " + needed + ", the record under " + parent + " is " + record);
                    covered++;
                }
            }
            return covered;
        }

        /** Largest utility of a regular pattern at or below p, by exhaustive enumeration; 0 if none. */
        double subtreeMax(Pattern p) {
            Double cached = subtreeMax.get(p);
            if (cached != null) {
                return cached;
            }
            double best = 0.0;
            if (occurs(p)) {
                if (isRegular(p)) {
                    best = SequenceUtility.uDatabase(p, db);
                }
                for (Pattern child : IrhuspMinerStatic.generateExtensions(p, items)) {
                    best = Math.max(best, subtreeMax(child));
                }
            }
            subtreeMax.put(p, best);
            return best;
        }

        boolean occurs(Pattern p) {
            for (QSequence s : db.allSequences()) {
                if (SequenceUtility.occursIn(p, s)) {
                    return true;
                }
            }
            return false;
        }

        boolean isRegular(Pattern p) {
            RegularityTracker tracker = new RegularityTracker();
            int index = 1;
            for (QSequence s : db.allSequences()) {
                if (SequenceUtility.occursIn(p, s)) {
                    tracker.insertOccurrence(index);
                }
                index++;
            }
            return tracker.hasAnyOccurrence() && tracker.reg(n) <= maxReg;
        }
    }
}

// SPDX-License-Identifier: MIT
package irhuspminer;

import irhuspminer.regularity.GlobalDatabaseSize;
import irhuspminer.regularity.RegularityTracker;
import irhuspminer.utility.Pattern;
import irhuspminer.utility.SequenceUtility;
import org.junit.jupiter.api.Test;
import preprocessing.model.QSequence;
import preprocessing.model.SequenceDatabase;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Checks, BY DEFINITION and after every round, the invariant the
 * incremental miner's correctness argument carries from round to round,
 * instead of only comparing its output with mining from scratch.
 *
 * The comparison with mining from scratch shares the expansion step and the
 * bound computation with the code under test, and it only sees the top-k.
 * This check sees the state handed to the NEXT round, recomputed from the
 * definitions on the current database:
 *
 * <ul>
 *   <li>the surviving tree is closed under taking parents, and every node in
 *       it carries its exact utility and bound and is regular;</li>
 *   <li>every key of the pruned-branch map is a tree node or the virtual
 *       root;</li>
 *   <li>every one-step extension of a tree node (or of the root) that is
 *       missing from the tree occurs nowhere, or is not regular, or has its
 *       bound covered by the pruned-branch record of that parent.</li>
 * </ul>
 *
 * The last point is what makes a missing pattern findable in a later round.
 * The number of missing extensions that rely on the record is reported and
 * required to be positive, so the check cannot pass by never meeting one.
 */
class PrunedBranchInvariantTest {

    private static final int TRIALS = 120;
    private static final int ROUNDS = 5;
    private static final int MAX_ITEM = 5;

    @Test
    void invariantHoldsAfterEveryRound_newCustomersOnly() {
        assertInvariantAlongChains(GrowthScenarios.Protocol.NEW_CUSTOMERS_ONLY, 1.0);
    }

    @Test
    void invariantHoldsAfterEveryRound_mixed() {
        assertInvariantAlongChains(GrowthScenarios.Protocol.MIXED, 1.0);
    }

    @Test
    void invariantHoldsAfterEveryRound_extendOnly() {
        assertInvariantAlongChains(GrowthScenarios.Protocol.EXTEND_ONLY, 1.0);
    }

    @Test
    void invariantHoldsAfterEveryRound_mixedWithBuffer() {
        assertInvariantAlongChains(GrowthScenarios.Protocol.MIXED, 2.0);
    }

    private static void assertInvariantAlongChains(GrowthScenarios.Protocol protocol, double factor) {
        Random rnd = new Random(20260930L + 200 + protocol.ordinal());
        int[] coveredByRecord = {0};
        int results = 0;
        for (int t = 0; t < TRIALS; t++) {
            SequenceDatabase db = GrowthScenarios.randomDatabase(rnd, 5 + rnd.nextInt(6), MAX_ITEM);
            int k = 1 + rnd.nextInt(5);
            long maxReg = 2 + rnd.nextInt(4);
            int kPrime = (int) Math.ceil(factor * k);
            MiningResult current = new IrhuspMinerStatic(db, k, maxReg, kPrime).mineFull();
            assertInvariant(current, db, maxReg, "trial " + t + ", static round", coveredByRecord);
            results++;
            for (int round = 0; round < ROUNDS; round++) {
                SequenceDatabase grown = GrowthScenarios.grow(rnd, db, MAX_ITEM, protocol);
                current = new IrhuspMinerIncremental(db, grown, k, maxReg, kPrime).mine(current);
                assertInvariant(current, grown, maxReg, "trial " + t + ", round " + round, coveredByRecord);
                results++;
                db = grown;
            }
        }
        System.out.printf("pruned-branch invariant protocol=%s kPrimeFactor=%.1f results=%d "
                + "missingExtensionsCoveredByRecord=%d%n", protocol, factor, results, coveredByRecord[0]);
        assertTrue(coveredByRecord[0] > 0, protocol + ": no missing extension relied on a pruned-branch "
                + "record, so the record part of the invariant was never tested");
    }

    private static void assertInvariant(MiningResult r, SequenceDatabase db, long maxReg, String where,
                                        int[] coveredByRecord) {
        Map<Pattern, CandidateNode> tree = r.getSurvivingTree();
        Map<Pattern, Double> prunedMax = r.getPrunedMax();
        GlobalDatabaseSize n = new GlobalDatabaseSize(db.size());

        for (Map.Entry<Pattern, CandidateNode> e : tree.entrySet()) {
            Pattern p = e.getKey();
            CandidateNode node = e.getValue();
            if (p.length() > 1) {
                assertTrue(tree.containsKey(p.parent()), where + ": " + p + " is tracked but its parent is not");
            }
            assertEquals(SequenceUtility.uDatabase(p, db), node.getUSD(), 0.0, where + ": utility of " + p);
            assertEquals(SequenceUtility.tsuDatabase(p, db), node.getTsuSD(), 0.0, where + ": bound of " + p);
            RegularityTracker occ = occurrences(p, db);
            assertTrue(occ.hasAnyOccurrence() && occ.reg(n) <= maxReg, where + ": tracked " + p + " is not regular");
        }
        for (Pattern key : prunedMax.keySet()) {
            assertTrue(key.isEmpty() || tree.containsKey(key),
                    where + ": pruned-branch record under " + key + ", which is not tracked");
        }

        List<Integer> items = itemUniverse(db);
        List<Pattern> parents = new ArrayList<>(tree.keySet());
        parents.add(Pattern.empty());
        for (Pattern parent : parents) {
            for (Pattern child : IrhuspMinerStatic.generateExtensions(parent, items)) {
                if (tree.containsKey(child)) {
                    continue;
                }
                RegularityTracker occ = occurrences(child, db);
                if (!occ.hasAnyOccurrence() || occ.reg(n) > maxReg) {
                    continue;
                }
                double bound = SequenceUtility.tsuDatabase(child, db);
                Double record = prunedMax.get(parent);
                assertTrue(record != null && record >= bound, where + ": " + child + " is regular, missing from "
                        + "the tree, with bound " + bound + ", but the record under " + parent + " is " + record);
                coveredByRecord[0]++;
            }
        }
    }

    private static RegularityTracker occurrences(Pattern p, SequenceDatabase db) {
        RegularityTracker tracker = new RegularityTracker();
        int index = 1;
        for (QSequence s : db.allSequences()) {
            if (SequenceUtility.occursIn(p, s)) {
                tracker.insertOccurrence(index);
            }
            index++;
        }
        return tracker;
    }

    private static List<Integer> itemUniverse(SequenceDatabase db) {
        TreeSet<Integer> items = new TreeSet<>();
        for (QSequence s : db.allSequences()) {
            for (var element : s.getElements()) {
                for (var item : element.getItems()) {
                    items.add(item.getItemId());
                }
            }
        }
        return new ArrayList<>(items);
    }
}

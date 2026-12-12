// SPDX-License-Identifier: MIT
package irhuspminer;

import irhuspminer.regularity.GlobalDatabaseSize;
import irhuspminer.regularity.RegularityTracker;
import irhuspminer.utility.Pattern;
import irhuspminer.utility.SequenceUtility;
import org.junit.jupiter.api.Test;
import preprocessing.model.Element;
import preprocessing.model.ItemUtility;
import preprocessing.model.QSequence;
import preprocessing.model.SequenceDatabase;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Checks pruned static mining against an EXHAUSTIVE miner written
 * independently below: it walks the whole candidate tree using no bound or
 * regularity pruning at all, stopping only when a pattern occurs nowhere --
 * a condition that is safe with certainty rather than by argument, since
 * occurrence is necessary for every extension of a pattern.
 *
 * The risk this addresses is specific. Pruning is the step where a proof
 * turns into code, and the failure mode is silent: a pattern that genuinely
 * belongs in the top-k gets cut, and the output still looks like a perfectly
 * ordinary top-k set. Only comparing against a search that cuts nothing
 * reveals it.
 */
class IrhuspMinerStaticDifferentialTest {

    private static Element el(long ts, int... itemIdQtyProfit) {
        List<ItemUtility> items = new ArrayList<>();
        for (int i = 0; i < itemIdQtyProfit.length; i += 3) {
            items.add(new ItemUtility(itemIdQtyProfit[i], itemIdQtyProfit[i + 1], itemIdQtyProfit[i + 2]));
        }
        return new Element(ts, items);
    }

    private static SequenceDatabase smallSyntheticDatabase() {
        Map<String, QSequence> m = new LinkedHashMap<>();
        m.put("c1", new QSequence("c1", Arrays.asList(el(1, 1, 2, 5), el(2, 2, 3, 3))));
        m.put("c2", new QSequence("c2", Arrays.asList(el(1, 1, 1, 5, 2, 1, 3))));
        m.put("c3", new QSequence("c3", Arrays.asList(el(1, 2, 4, 3))));
        m.put("c4", new QSequence("c4", Arrays.asList(el(1, 1, 3, 5), el(2, 3, 2, 2))));
        m.put("c5", new QSequence("c5", Arrays.asList(el(1, 1, 1, 5, 3, 1, 2), el(2, 2, 2, 3))));
        m.put("c6", new QSequence("c6", Arrays.asList(el(1, 3, 5, 2))));
        return new SequenceDatabase(m);
    }

    @Test
    void prunedMining_matchesFullEnumeration_onSmallSyntheticDatabase() {
        SequenceDatabase db = smallSyntheticDatabase();
        int k = 3;
        long maxReg = 4;

        IrhuspMinerStatic miner = new IrhuspMinerStatic(db, k, maxReg);
        List<CandidateNode> pruned = miner.mine();
        List<CandidateNode> reference = bruteForceMine(db, k, maxReg, miner);

        assertEquals(reference.size(), pruned.size(), "the same number of top-k patterns");

        List<Pattern> prunedPatterns = new ArrayList<>();
        for (CandidateNode c : pruned) prunedPatterns.add(c.getPattern());
        List<Pattern> refPatterns = new ArrayList<>();
        for (CandidateNode c : reference) refPatterns.add(c.getPattern());
        assertEquals(new HashSet<>(refPatterns), new HashSet<>(prunedPatterns),
                "pruning must neither lose nor invent a pattern compared with exhaustive search");

        double prunedMinU = pruned.isEmpty() ? -1 : pruned.get(pruned.size() - 1).getUSD();
        double refMinU = reference.isEmpty() ? -1 : reference.get(reference.size() - 1).getUSD();
        assertEquals(refMinU, prunedMinU, 1e-9, "the lowest utility inside the top-k must match");
    }

    @Test
    void prunedMining_matchesFullEnumeration_withDifferentKAndMaxReg() {
        SequenceDatabase db = smallSyntheticDatabase();
        for (int k = 1; k <= 5; k++) {
            for (long maxReg = 2; maxReg <= 6; maxReg++) {
                IrhuspMinerStatic miner = new IrhuspMinerStatic(db, k, maxReg);
                List<CandidateNode> pruned = miner.mine();
                List<CandidateNode> reference = bruteForceMine(db, k, maxReg, miner);

                List<Pattern> prunedPatterns = new ArrayList<>();
                for (CandidateNode c : pruned) prunedPatterns.add(c.getPattern());
                List<Pattern> refPatterns = new ArrayList<>();
                for (CandidateNode c : reference) refPatterns.add(c.getPattern());

                assertEquals(new HashSet<>(refPatterns), new HashSet<>(prunedPatterns),
                        "k=" + k + " maxReg=" + maxReg + ": pruning changed the top-k set");
            }
        }
    }

    /**
     * The independent exhaustive miner: walks the whole tree, applying no
     * bound or regularity pruning, and stops only where a pattern occurs
     * nowhere. It reuses extension generation, which is checked separately,
     * but nothing of the pruning logic under test.
     */
    private static List<CandidateNode> bruteForceMine(SequenceDatabase db, int k, long maxReg,
                                                        IrhuspMinerStatic miner) {
        List<CandidateNode> all = new ArrayList<>();
        visitAll(Pattern.empty(), db, miner, all, true);

        GlobalDatabaseSize dbSize = new GlobalDatabaseSize(db.size());
        List<CandidateNode> valid = new ArrayList<>();
        for (CandidateNode c : all) {
            if (c.getRegularity().reg(dbSize) <= maxReg) {
                valid.add(c);
            }
        }
        valid.sort(IrhuspMinerStatic.TOPK_ORDER);
        if (valid.size() > k) {
            return new ArrayList<>(valid.subList(0, k));
        }
        return valid;
    }

    private static void visitAll(Pattern t, SequenceDatabase db, IrhuspMinerStatic miner,
                                  List<CandidateNode> collected, boolean isRoot) {
        if (!isRoot) {
            RegularityTracker tracker = buildRegularity(t, db);
            if (!tracker.hasAnyOccurrence()) {
                return;
            }
            double uSD = SequenceUtility.uDatabase(t, db);
            double tsu = SequenceUtility.tsuDatabase(t, db);
            collected.add(new CandidateNode(t, tsu, uSD, tracker));
        }
        for (Pattern child : miner.generateExtensions(t)) {
            visitAll(child, db, miner, collected, false);
        }
    }

    private static RegularityTracker buildRegularity(Pattern t, SequenceDatabase db) {
        RegularityTracker tracker = new RegularityTracker();
        int index = 1;
        for (QSequence s : db.allSequences()) {
            if (SequenceUtility.occursIn(t, s)) {
                tracker.insertOccurrence(index);
            }
            index++;
        }
        return tracker;
    }
}

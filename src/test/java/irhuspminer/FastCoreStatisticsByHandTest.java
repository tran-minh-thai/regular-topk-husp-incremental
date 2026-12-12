// SPDX-License-Identifier: MIT
package irhuspminer;

import irhuspminer.fastcore.FastCoreConfig;
import irhuspminer.fastcore.FastCoreStatistics;
import irhuspminer.fastcore.FastTopKMiner;
import org.junit.jupiter.api.Test;
import preprocessing.model.QSequence;
import preprocessing.model.SequenceDatabase;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The counters of the static fast core, against values derived by hand on
 * three tiny databases. Each derivation follows the search step by step and
 * is written out below, so a reader can redo it on paper; the counters are
 * then fit to be quoted.
 *
 * Items a = 1, b = 2, c = 3; every unit is bought once, so an item's utility
 * is its profit. k = 1, regularity threshold 2.
 */
class FastCoreStatisticsByHandTest {

    private static SequenceDatabase db(QSequence... seqs) {
        Map<String, QSequence> m = new LinkedHashMap<>();
        for (QSequence s : seqs) {
            m.put(s.getCustomerId(), s);
        }
        return new SequenceDatabase(m);
    }

    private static QSequence seq(String id, preprocessing.model.Element... elements) {
        return new QSequence(id, List.of(elements));
    }

    private static preprocessing.model.Element ev(long ts, int... itemProfit) {
        int[] spec = new int[itemProfit.length / 2 * 3];
        for (int i = 0, j = 0; i < itemProfit.length; i += 2, j += 3) {
            spec[j] = itemProfit[i];
            spec[j + 1] = 1;
            spec[j + 2] = itemProfit[i + 1];
        }
        return GrowthScenarios.element(ts, spec);
    }

    private static void assertCounts(FastCoreStatistics st, long projected, long expanded, long candidates, long eucs,
                                     long swu, long bound, long node, long regularity, long visits, long tree, long records) {
        assertEquals(projected, st.projectedNodes(), "projected nodes");
        assertEquals(expanded, st.expandedNodes(), "expanded nodes");
        assertEquals(candidates, st.candidates(), "candidates");
        assertEquals(eucs, st.cutByEucs(), "cuts by co-occurrence");
        assertEquals(swu, st.cutBySwu(), "cuts by sequence-weighted utility");
        assertEquals(bound, st.cutByBound(), "cuts by bound");
        assertEquals(node, st.cutByNodeCondition(), "cuts by node condition");
        assertEquals(regularity, st.cutByRegularity(), "cuts by regularity");
        assertEquals(visits, st.sequenceVisits(), "sequence visits");
        assertEquals(tree, st.treeSize(), "tree size");
        assertEquals(records, st.prunedMaxEntries(), "pruned-branch records");
    }

    /**
     * S1 = (a:2)(b:2), S2 = (b:3)(c:1), S3 = (c:1); PEU bound, no item filter.
     *
     * Root (expanded 1): bounds over S1, S2, S3 (visits 1-3): a 4, b 2+4 = 6, c 1+1 = 2; candidates a, b, c (3).
     * a (projected 1): found in S1 (visit 4), S2 and S3 read (visits 5, 6); last gap 3 + 1 - 1 = 3 > 2: cut by
     *   regularity (1).
     * b (projected 2): S1 (visit 7) u 2, S2 (visit 8) u 3, S3 read (visit 9); regular; u 5, node bound 5 + 1 = 6.
     *   Tracked; the threshold rises to 5. Expanded (2): bounds over S1, S2 (visits 10, 11): c 3 + 1 = 4; candidate
     *   c (4) has bound 4 below 5: cut by bound (1), recorded under b.
     * c (projected 3): S1, S2, S3 read (visits 12-14); u 2, node bound 2 below 5: tracked, cut by node condition
     *   (1), recorded under c.
     * Tree {b, c}; records under b and c.
     */
    @Test
    void peuBoundNoItemFilter() {
        SequenceDatabase d = db(seq("S1", ev(1, 1, 2), ev(2, 2, 2)), seq("S2", ev(1, 2, 3), ev(2, 3, 1)),
                seq("S3", ev(1, 3, 1)));
        FastTopKMiner m = new FastTopKMiner(d, 1, 2, new FastCoreConfig(false, FastCoreConfig.Bound.PEU, true));
        assertEquals("[[2]=5.0]", FastCoreTestSupport.ranked(m.mineFull()).toString());
        assertCounts(m.statistics(), 3, 2, 4, 0, 0, 1, 1, 1, 14, 2, 2);
    }

    /**
     * The same database with co-occurrence on. Item a is irregular on its own (last gap 3) and is dropped without
     * being counted; b and c are allowed. The only later-event pair over allowed items is (b, c), from S2: 4.
     *
     * Root (expanded 1, visits 1-3): no last item, so the candidates are read in order: a dropped, b and c kept
     *   (candidates 3).
     * b (projected 1, visits 4-6): u 5, node bound 6, threshold 5. Expanded (2, visits 7, 8): the same-event
     *   neighbours of b are none; the first later-event neighbour, c, is worth 4 below 5 (candidates 4): one entry
     *   cut by co-occurrence (1), recorded under b.
     * c (projected 2, visits 9-11): u 2, node bound 2: cut by node condition (1), recorded under c.
     */
    @Test
    void coOccurrenceCut() {
        SequenceDatabase d = db(seq("S1", ev(1, 1, 2), ev(2, 2, 2)), seq("S2", ev(1, 2, 3), ev(2, 3, 1)),
                seq("S3", ev(1, 3, 1)));
        FastTopKMiner m = new FastTopKMiner(d, 1, 2, new FastCoreConfig(true, FastCoreConfig.Bound.PEU, true));
        assertEquals("[[2]=5.0]", FastCoreTestSupport.ranked(m.mineFull()).toString());
        assertCounts(m.statistics(), 2, 2, 4, 1, 0, 0, 1, 0, 11, 2, 2);
    }

    /**
     * S1 = (a:2)(b:2), S2 = (b:3)(c:1); the bound counting only items whose sequence-weighted utility reaches the
     * threshold. Sequence-weighted utilities: a 4, b 8, c 4; with two sequences every item is regular.
     *
     * Root (expanded 1, visits 1, 2): candidates a, b, c (3).
     * a (projected 1, visits 3, 4: the root's projection holds both sequences): u 2, node bound 2 + 2 = 4,
     *   threshold 2. Expanded (2, visit 5): candidate b (4), bound 4 reaches 2.
     *   ab (projected 2, visit 6, only S1 holds a): u 4, node bound 4; threshold 4. Expanded (3, visit 7): nothing.
     * b (projected 3, visits 8, 9): u 5, node bound 6; threshold 5. Expanded (4, visits 10, 11): candidate c (5);
     *   its sequence-weighted utility 4 is below 5: cut (1), recorded under b.
     * c (projected 4, visits 12, 13): u 1, node bound 1: cut by node condition (1), recorded under c.
     * Tree {a, ab, b, c}.
     */
    @Test
    void sequenceWeightedUtilityCut() {
        SequenceDatabase d = db(seq("S1", ev(1, 1, 2), ev(2, 2, 2)), seq("S2", ev(1, 2, 3), ev(2, 3, 1)));
        FastTopKMiner m = new FastTopKMiner(d, 1, 2, new FastCoreConfig(false, FastCoreConfig.Bound.TSU, true));
        assertEquals("[[2]=5.0]", FastCoreTestSupport.ranked(m.mineFull()).toString());
        assertCounts(m.statistics(), 4, 4, 5, 0, 1, 0, 1, 0, 13, 4, 2);
    }
}

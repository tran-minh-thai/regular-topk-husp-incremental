// SPDX-License-Identifier: MIT
package irhuspminer;

import irhuspminer.fastcore.FastCoreConfig;
import irhuspminer.fastcore.FastIncrementalMiner;
import irhuspminer.fastcore.IncrementalStatistics;
import irhuspminer.utility.Pattern;
import org.junit.jupiter.api.Test;
import preprocessing.model.Element;
import preprocessing.model.ItemUtility;
import preprocessing.model.QSequence;
import preprocessing.model.SequenceDatabase;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The worked example of the manuscript, as the fast incremental miner runs it under the T3 configuration (PEU bound,
 * default options). Items: 1 = a, 2 = b. k = 1, maxReg = 2. Initial database c1 = ({a:10, b:1}), c2 = ({a:10}),
 * c3 = ({b:1}); the round appends c4 = ({b:1}).
 *
 * <p>Static mining. The root's bounds are taken once, before any child is projected, while the threshold is 0:
 * PEU(root, a) = 21 and PEU(root, b) = 2 both reach it, so both are projected. a: u 20, occurrences {1, 2}, regular,
 * tracked and admitted, threshold 20; its only extension {a, b} occurs in c1 alone, its pair is not regular (last gap
 * 3 + 1 - 1 = 3 > 2), and it is cut by the pair filter with nothing recorded. b: u 2, occurrences {1, 3}, regular, so
 * it is tracked and offered to the queue (2 < 20, not admitted); its node bound 2 is below the cut 20, so it is not
 * expanded and the bound is recorded under b itself, covering its children. Tree {a, b}, records {b: 2}.
 *
 * <p>The round adding c4. Step A: n = 4; a is not touched and keeps u 20, but its trailing gap is 5 - 2 = 3 > 2; b is
 * touched: u 3, bound 3, occurrences {1, 3, 4}, regular. There is no floor: the keep-or-cut step starts with the
 * threshold 0, cuts a for regularity (nothing recorded) and keeps b, admitted, threshold 3. Step C finds nothing new
 * (b is tracked; c4 holds nothing after b), so no unchanged sequence is read. Step D carries the record of b
 * (2 &lt; 3). Answer b, u 3, as mining from scratch. The variant with a floor takes the floor 3 (the largest utility
 * of a tracked node regular on the grown database) and gives the same answer with the same counts.
 *
 * <p>With both regularity filters off, {a, b} is cut by its candidate bound PEU(a, b) = 11 &lt; 20 instead, and 11 is
 * recorded under a. The update keeping the previous threshold 20 as its floor cuts b in step B (3 &lt; 20) and returns
 * nothing.
 */
class ManuscriptWorkedExampleTest {

    private static Element ev(int... itemProfit) {
        List<ItemUtility> items = new ArrayList<>();
        for (int i = 0; i < itemProfit.length; i += 2) {
            items.add(new ItemUtility(itemProfit[i], 1, itemProfit[i + 1]));
        }
        return new Element(1, items);
    }

    private static SequenceDatabase db(QSequence... seqs) {
        Map<String, QSequence> m = new LinkedHashMap<>();
        for (QSequence s : seqs) {
            m.put(s.getCustomerId(), s);
        }
        return new SequenceDatabase(m);
    }

    private static final QSequence C1 = new QSequence("c1", List.of(ev(1, 10, 2, 1)));
    private static final QSequence C2 = new QSequence("c2", List.of(ev(1, 10)));
    private static final QSequence C3 = new QSequence("c3", List.of(ev(2, 1)));
    private static final QSequence C4 = new QSequence("c4", List.of(ev(2, 1)));

    private static String tree(FastIncrementalMiner m) {
        Map<String, Double> out = new TreeMap<>();
        for (Map.Entry<Pattern, CandidateNode> e : m.result().getSurvivingTree().entrySet()) {
            out.put(e.getKey().toString(), e.getValue().getUSD());
        }
        return out.toString();
    }

    /** Every tracked node as utility / node bound / occurrences. */
    private static String nodes(FastIncrementalMiner m) {
        Map<String, String> out = new TreeMap<>();
        for (Map.Entry<Pattern, CandidateNode> e : m.result().getSurvivingTree().entrySet()) {
            CandidateNode n = e.getValue();
            out.put(e.getKey().toString(), n.getUSD() + "/" + n.getTsuSD() + "/" + n.getRegularity().occurrences());
        }
        return out.toString();
    }

    private static String records(FastIncrementalMiner m) {
        Map<String, Double> out = new TreeMap<>();
        for (Map.Entry<Pattern, Double> e : m.result().getPrunedMax().entrySet()) {
            out.put(e.getKey().isEmpty() ? "root" : e.getKey().toString(), e.getValue());
        }
        return out.toString();
    }

    private static long floor(FastIncrementalMiner m) throws Exception {
        Field f = FastIncrementalMiner.class.getDeclaredField("floor");
        f.setAccessible(true);
        return f.getLong(m);
    }

    @Test
    void theT3ConfigurationTracksBAndRecordsUnderItInTheStaticRound() throws Exception {
        FastIncrementalMiner m = new FastIncrementalMiner(db(C1, C2, C3), 1, 2, 1, FastCoreConfig.baseline(),
                FastIncrementalMiner.Options.all());
        assertEquals("[[1]=20.0]", FastCoreTestSupport.ranked(m.result()).toString());
        assertEquals("{[1]=20.0, [2]=2.0}", tree(m), "static round: both a and b tracked");
        assertEquals("{[1]=20.0/21.0/[1, 2], [2]=2.0/2.0/[1, 3]}", nodes(m),
                "static round: u / node bound / occurrences; the node bounds equal PEU(root, a) = 21 and PEU(root, b) = 2");
        assertEquals("{[2]=2.0}", records(m), "static round: the node bound of b recorded under b, none under the root");
        IncrementalStatistics st = m.statistics();
        assertEquals(1, st.cutByPairRegularity(), "{a, b} cut by the pair filter");
        assertEquals(0, st.cutByBound(), "no candidate cut on its bound: the root's bounds were taken at threshold 0");
        assertEquals(1, st.cutByNodeCondition(), "b cut on its node bound after its projection");

        m.update(db(C1, C2, C3, C4));
        assertEquals(0, floor(m), "no floor: the keep-or-cut step starts with the threshold 0");
        assertEquals("[[2]=3.0]", FastCoreTestSupport.ranked(m.result()).toString());
        assertEquals(3, m.result().getThetaFinal(), 0.0, "b admitted, threshold 3");
        assertEquals("{[2]=3.0}", tree(m));
        assertEquals("{[2]=3.0/3.0/[1, 3, 4]}", nodes(m), "b after step A: u 3, occurrences {1, 3, 4}");
        assertEquals("{[2]=2.0}", records(m), "the record of b carried");
        st = m.statistics();
        assertEquals(1, st.stepBCutByRegularity(), "a cut in step B for regularity");
        assertEquals(0, st.stepBCutByBound());
        assertEquals(0, st.discoveredInStepC());
        assertEquals(0, st.ndbSequenceVisits(), "no unchanged sequence read");
        assertEquals(0, st.reexpandedParents());
        assertEquals(1, st.recordsCarried());
    }

    @Test
    void theVariantWithAFloorTakesTheFloorThreeAndGivesTheSameRound() throws Exception {
        FastIncrementalMiner m = new FastIncrementalMiner(db(C1, C2, C3), 1, 2, 1, FastCoreConfig.baseline(),
                FastIncrementalMiner.Options.all(), FastIncrementalMiner.Update.DROP_AWARE_WITH_FLOOR, 0L, 0L);
        m.update(db(C1, C2, C3, C4));
        assertEquals(3, floor(m), "the floor: b, tracked and regular on the grown database, u 3");
        assertEquals("[[2]=3.0]", FastCoreTestSupport.ranked(m.result()).toString());
        assertEquals("{[2]=2.0}", records(m));
        IncrementalStatistics st = m.statistics();
        assertEquals(1, st.stepBCutByRegularity());
        assertEquals(0, st.stepBCutByBound());
        assertEquals(0, st.ndbSequenceVisits());
    }

    @Test
    void withoutTheRegularityFiltersTheCandidateBoundOfABIsRecordedUnderA() {
        FastIncrementalMiner.Options noFilters = new FastIncrementalMiner.Options(true, false, false, true, true, true,
                true);
        FastIncrementalMiner m = new FastIncrementalMiner(db(C1, C2, C3), 1, 2, 1, FastCoreConfig.baseline(), noFilters);
        assertEquals("{[1]=11.0, [2]=2.0}", records(m), "PEU(a, b) = 10 + 1 under a; b's node bound under b");
        assertEquals(1, m.statistics().cutByBound());
        assertEquals(1, m.statistics().cutByNodeCondition());
    }

    @Test
    void keepingThePreviousThresholdAsTheFloorReturnsNothing() {
        FastIncrementalMiner m = new FastIncrementalMiner(db(C1, C2, C3), 1, 2, 1, FastCoreConfig.baseline(),
                FastIncrementalMiner.Options.all(), FastIncrementalMiner.Update.PREVIOUS_THRESHOLD, 0L, 0L);
        m.update(db(C1, C2, C3, C4));
        assertEquals("[]", FastCoreTestSupport.ranked(m.result()).toString());
        assertEquals(1, m.statistics().stepBCutByBound(), "b cut in step B: 3 < 20");
    }
}

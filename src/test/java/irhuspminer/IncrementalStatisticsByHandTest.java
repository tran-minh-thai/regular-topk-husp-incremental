// SPDX-License-Identifier: MIT
package irhuspminer;

import irhuspminer.fastcore.FastCoreConfig;
import irhuspminer.fastcore.FastIncrementalMiner;
import irhuspminer.fastcore.IncrementalStatistics;
import org.junit.jupiter.api.Test;
import preprocessing.model.Element;
import preprocessing.model.QSequence;
import preprocessing.model.SequenceDatabase;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The counters of the fast incremental miner, against values derived by hand
 * round by round on tiny databases. The derivations are written out so a
 * reader can redo them; a counter is fit to be quoted once it has one.
 *
 * Items a = 1, b = 2, c = 3; each unit bought once, so a utility is the
 * profit. Regularity threshold 2; PEU bound without the item filter, unless
 * said otherwise. "Visit n" numbers the sequence visits of the round. A trace
 * that states a floor runs the variant with a floor (withFloor).
 */
class IncrementalStatisticsByHandTest {

    private static final FastCoreConfig PEU = new FastCoreConfig(false, FastCoreConfig.Bound.PEU, true);

    /**
     * The miner under the variant with a floor (the k'-th utility among the tracked nodes regular after step A),
     * which the traces that state a floor were derived for. The method itself has no floor; the differential
     * tests run both rules on the same chains.
     */
    private static FastIncrementalMiner withFloor(SequenceDatabase d, int k, long maxReg, int kPrime,
                                                  FastIncrementalMiner.Options options) {
        return new FastIncrementalMiner(d, k, maxReg, kPrime, PEU, options,
                FastIncrementalMiner.Update.DROP_AWARE_WITH_FLOOR, 0L, 0L);
    }

    private static Element ev(long ts, int... itemProfit) {
        int[] spec = new int[itemProfit.length / 2 * 3];
        for (int i = 0, j = 0; i < itemProfit.length; i += 2, j += 3) {
            spec[j] = itemProfit[i];
            spec[j + 1] = 1;
            spec[j + 2] = itemProfit[i + 1];
        }
        return GrowthScenarios.element(ts, spec);
    }

    private static QSequence seq(String id, Element... elements) {
        return new QSequence(id, List.of(elements));
    }

    private static SequenceDatabase db(QSequence... seqs) {
        Map<String, QSequence> m = new LinkedHashMap<>();
        for (QSequence s : seqs) {
            m.put(s.getCustomerId(), s);
        }
        return new SequenceDatabase(m);
    }

    /** Asserts every counter; arguments in the order of IncrementalStatistics. */
    private static void assertRound(IncrementalStatistics st, String round,
                                    long ldb, long ndb, long touched, long untouched,
                                    long ldbVisits, long ndbVisits, long stepAVisits, long projected,
                                    long swu, long eucs, long pair, long parent, long bound, long unread,
                                    long regularity, long node, long stepBBound, long stepBRegularity,
                                    long discovered, long reexpanded, long createdD, long carried,
                                    boolean drop, long tree, long records) {
        assertEquals(ldb, st.ldbSequences(), round + ": touched sequences");
        assertEquals(ndb, st.ndbSequences(), round + ": unchanged sequences");
        assertEquals(touched, st.refreshedTouched(), round + ": touched nodes refreshed");
        assertEquals(untouched, st.refreshedUntouched(), round + ": untouched nodes kept");
        assertEquals(ldbVisits, st.ldbSequenceVisits(), round + ": touched-sequence visits");
        assertEquals(ndbVisits, st.ndbSequenceVisits(), round + ": unchanged-sequence visits");
        assertEquals(stepAVisits, st.stepAVisits(), round + ": step A visits");
        assertEquals(projected, st.projectedNodes(), round + ": projected nodes");
        assertEquals(swu, st.cutBySwu(), round + ": cuts by sequence-weighted utility");
        assertEquals(eucs, st.cutByEucs(), round + ": cuts by co-occurrence");
        assertEquals(pair, st.cutByPairRegularity(), round + ": cuts by pair regularity");
        assertEquals(parent, st.cutByParentOccurrence(), round + ": cuts by parent occurrences");
        assertEquals(bound, st.cutByBound(), round + ": cuts by bound");
        assertEquals(unread, st.cutByUnreadBound(), round + ": cuts by the bound over unread sequences");
        assertEquals(regularity, st.cutByRegularity(), round + ": cuts by regularity");
        assertEquals(node, st.cutByNodeCondition(), round + ": cuts by node condition");
        assertEquals(stepBBound, st.stepBCutByBound(), round + ": step B cuts by bound");
        assertEquals(stepBRegularity, st.stepBCutByRegularity(), round + ": step B cuts by regularity");
        assertEquals(discovered, st.discoveredInStepC(), round + ": discovered in step C");
        assertEquals(reexpanded, st.reexpandedParents(), round + ": parents re-expanded in step D");
        assertEquals(createdD, st.createdInStepD(), round + ": nodes created in step D");
        assertEquals(carried, st.recordsCarried(), round + ": records carried");
        assertEquals(drop, st.thresholdDrop(), round + ": floor below the previous pruning threshold");
        assertEquals(tree, st.treeSize(), round + ": tree size");
        assertEquals(records, st.records(), round + ": records");
    }

    private static String top(FastIncrementalMiner m) {
        return FastCoreTestSupport.ranked(m.result()).toString();
    }

    /**
     * S1 = (a:1)(b:1), S2 = (a:1), S3 = (b:1); k = 5, one static round. Items a {1,2} and b {1,3} are regular,
     * but the only sequence holding both is S1, whose last gap is 3 + 1 - 1 = 3: the pair and the parent's
     * occurrences shared with b are irregular.
     *
     * Without filters: root bounds (visits 1-3); a projected (1, visits 4-6), u 2; its bounds (visits 7, 8);
     *   ab projected (2, visits 9, 10), occurs only in S1: cut by regularity (1); b projected (3, visits 11-13),
     *   u 2; its bounds (visits 14, 15). 15 visits.
     * Pair filter: ab is cut before its projection (pair 1): 2 projected, 13 visits.
     * Parent-occurrence filter: ab is cut before its projection (parent 1): 2 projected, 13 visits.
     */
    @Test
    void regularityFiltersBeforeProjection() {
        SequenceDatabase d = db(seq("S1", ev(1, 1, 1), ev(2, 2, 1)), seq("S2", ev(1, 1, 1)), seq("S3", ev(1, 2, 1)));
        FastIncrementalMiner none = new FastIncrementalMiner(d, 5, 2, 5, PEU, FastIncrementalMiner.Options.none());
        assertEquals("[[1]=2.0, [2]=2.0]", top(none));
        assertEquals(3, none.statistics().expandedNodes(), "expanded: the root, a, b");
        assertRound(none.statistics(), "no filter", 3, 0, 0, 0, 15, 0, 0, 3, 0, 0, 0, 0, 0, 0, 1, 0, 0, 0, 0, 0, 0, 0,
                false, 2, 0);
        FastIncrementalMiner pair = new FastIncrementalMiner(d, 5, 2, 5, PEU,
                new FastIncrementalMiner.Options(true, true, false));
        assertEquals("[[1]=2.0, [2]=2.0]", top(pair));
        assertEquals(3, pair.statistics().expandedNodes(), "expanded: the root, a, b");
        assertRound(pair.statistics(), "pair filter", 3, 0, 0, 0, 13, 0, 0, 2, 0, 0, 1, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
                false, 2, 0);
        FastIncrementalMiner parent = new FastIncrementalMiner(d, 5, 2, 5, PEU,
                new FastIncrementalMiner.Options(true, false, true));
        assertEquals("[[1]=2.0, [2]=2.0]", top(parent));
        assertEquals(3, parent.statistics().expandedNodes(), "expanded: the root, a, b");
        assertRound(parent.statistics(), "parent filter", 3, 0, 0, 0, 13, 0, 0, 2, 0, 0, 0, 1, 0, 0, 0, 0, 0, 0, 0, 0, 0,
                0, false, 2, 0);
    }

    /**
     * k = 1, all options.
     *
     * Round 0: S1 = (a:2)(b:2), S2 = (b:3)(c:1); both sequences are new, so every visit is to a touched sequence.
     *   Root bounds (1, 2): a 4, b 6, c 1. a (projected 1, visits 3, 4): u 2, node bound 4, threshold 2; its bounds
     *   (5): b 4; ab (projected 2, visit 6): u 4, bound 4, threshold 4; its bounds (7). b (projected 3, visits 8, 9):
     *   u 5, bound 6, threshold 5; its bounds (10, 11): c 4 below 5, cut by bound, recorded under b. c (projected 4,
     *   visits 12, 13): u 1, bound 1: node condition, recorded under c. Tree {a, ab, b, c}, records {b, c}.
     *
     * Round 1: S3 = (c:1) is added; n = 3. Step A: root bounds over S3 (visit 1, step A): c only, so of the root's
     *   tracked children only c is touched: projected over S3 (visit 2, step A), u 2, bound 2, occurrences {2, 3}.
     *   Touched 1, untouched 3. Floor: regular on n = 3 are b (u 5) and c (u 2); floor 5, not below the previous 5.
     *   Step B: a (bound 4) cut, b kept, c (bound 2) cut; both recorded under the root (4). Step C: root bounds over
     *   S3 (visit 3): only c, already tracked. Step D: the record under b (4) is below 5, carried; c left the tree.
     *   Tree {b}, records {root, b}.
     *
     * Round 2: S4 = (a:1) is added; n = 4. Step A: root bounds over S4 (visit 1): a only; no tracked child touched.
     *   Floor: b's last gap is now 4 + 1 - 2 = 3, nothing regular, floor 0 below 5: a drop. Step B: b cut on
     *   regularity. Step C: root bounds over S4 (visit 2); a is irregular on its own ({1, 4}): cut (1). Step D: the
     *   root's record 4 reaches 0: re-expanded over the whole database: bounds over S1, S2, S3 (unchanged visits 1-3)
     *   and S4 (visit 3); a and b irregular (cuts 2, 3); c projected (1; unchanged 4-6, touched 4), u 2,
     *   occurrences {2, 3}, regular: created in step D; its bounds (unchanged 7, 8). Tree {c}, no record.
     */
    @Test
    void touchedNodesCutsDropAndReexpansion() {
        QSequence s1 = seq("S1", ev(1, 1, 2), ev(2, 2, 2));
        QSequence s2 = seq("S2", ev(1, 2, 3), ev(2, 3, 1));
        QSequence s3 = seq("S3", ev(1, 3, 1));
        QSequence s4 = seq("S4", ev(1, 1, 1));
        FastIncrementalMiner m = withFloor(db(s1, s2), 1, 2, 1, FastIncrementalMiner.Options.all());
        assertEquals("[[2]=5.0]", top(m));
        assertRound(m.statistics(), "round 0", 2, 0, 0, 0, 13, 0, 0, 4, 0, 0, 0, 0, 1, 0, 0, 1, 0, 0, 0, 0, 0, 0, false,
                4, 2);
        assertEquals(4, m.statistics().expandedNodes(), "round 0 expanded: the root, a, ab, b");
        m.update(db(s1, s2, s3));
        assertEquals("[[2]=5.0]", top(m));
        assertRound(m.statistics(), "round 1", 1, 2, 1, 3, 3, 0, 2, 0, 0, 0, 0, 0, 0, 0, 0, 0, 2, 0, 0, 0, 0, 1, false,
                1, 2);
        assertEquals(0, m.statistics().expandedNodes(), "round 1 expands nothing");
        m.update(db(s1, s2, s3, s4));
        assertEquals("[[3]=2.0]", top(m));
        assertRound(m.statistics(), "round 2", 1, 3, 0, 1, 4, 8, 1, 1, 0, 0, 0, 0, 0, 0, 3, 0, 0, 1, 0, 1, 1, 0, true,
                1, 0);
        assertEquals(2, m.statistics().expandedNodes(), "round 2 expanded: the root (step D), c");
    }

    /**
     * k = 1, all options. Round 0: S1 = (a:5)(b:1), S2 = (a:1)(c:1). Root bounds (1, 2); a (projected 1, visits 3, 4):
     *   u 6, bound 8, threshold 6; its bounds (5, 6): b 6, c 2 below 6 (cut by bound, recorded under a); ab
     *   (projected 2, visits 7, 8): u 6, bound 6; its bounds (9). b (projected 3, visits 10, 11) and c (projected 4,
     *   visits 12, 13): u 1, node condition, recorded. Tree {a, ab, b, c}, records {a, b, c}.
     *
     * Round 1, S3 = (a:1)(c:5): step A touches a and c (visits 1-4: root bounds, a projected, a's bounds, c
     *   projected); a: u 7, bound 14, occurrences {1,2,3}; c: u 6, bound 6. Floor: a 7 and c 6 regular, floor 7.
     *   Step B keeps a (frontier) and cuts ab (6, recorded under a), b and c (recorded under the root). Step C: root
     *   bounds over S3 (visit 5), a and c tracked before; a's bounds over S3 (visit 6): c, 6. The unchanged
     *   sequences holding a and c: S2. ac projected over S3 (visit 7): S3 is added, no extended sequence gained;
     *   bound without reading S2: 6 + min(utility of S2 = 2, a's record = 2) = 8, not below 7. S2 matched
     *   (unchanged visit 1): ac u 8, regular {2, 3}: discovered, threshold 8; its bounds
     *   (unchanged 2, touched 8). Step D: a's record 2 below 8, carried. Tree {a, ac}, records {a, root}.
     */
    @Test
    void discoveryReadsAnUnchangedSequence() {
        QSequence s1 = seq("S1", ev(1, 1, 5), ev(2, 2, 1));
        QSequence s2 = seq("S2", ev(1, 1, 1), ev(2, 3, 1));
        FastIncrementalMiner m = withFloor(db(s1, s2), 1, 2, 1, FastIncrementalMiner.Options.all());
        assertEquals("[[1]=6.0]", top(m));
        assertRound(m.statistics(), "round 0", 2, 0, 0, 0, 13, 0, 0, 4, 0, 0, 0, 0, 1, 0, 0, 2, 0, 0, 0, 0, 0, 0, false,
                4, 3);
        assertEquals(3, m.statistics().expandedNodes(), "round 0 expanded: the root, a, ab");
        m.update(db(s1, s2, seq("S3", ev(1, 1, 1), ev(2, 3, 5))));
        assertEquals("[[1][3]=8.0]", top(m));
        assertRound(m.statistics(), "round 1", 1, 2, 2, 2, 8, 2, 4, 1, 0, 0, 0, 0, 0, 0, 0, 0, 3, 0, 1, 0, 0, 1, false,
                2, 2);
        assertEquals(1, m.statistics().expandedNodes(), "round 1 expanded: ac");
    }

    /** Every option except the cost selector: a parent whose record no longer cuts is always re-expanded. */
    private static final FastIncrementalMiner.Options ALWAYS_REEXPAND =
            new FastIncrementalMiner.Options(true, true, true, true, true, true, false);

    /**
     * The record of a parent no longer cuts a candidate: the parent is re-expanded in step D instead of the
     * candidate being read. k = 1, regularity threshold 2, PEU bound without co-occurrence, every option but
     * the cost selector (see the next test for the selector on the same data).
     *
     * Round 0: S1 = (a:5)(b:1), S2 = (a:1)(c:1), S3 = (e:20)(a:1)(c:1). b {1} and e {3} are irregular (last or
     *   first gap 3). Root bounds (visits 1-3); b and e cut on regularity (2). a projected (1, visits 4-6): u 7,
     *   bound 10, threshold 7; its bounds (visits 7-9): c 4 below 7, cut by bound and recorded under a (4); b cut on
     *   regularity (3). c projected (2, visits 10-12): u 2, bound 2: node condition, recorded under c.
     *   Expanded: the root, a. Tree {a, c}, records {a: 4, c: 2}.
     *
     * Round 1: S4 = (a:1)(c:5) is added. Step A: root bounds over S4 (visit 1); a and c touched and projected
     *   (visits 2, 3): a u 8, bound 16; c u 7, bound 7. Floor 8. Step B keeps a and cuts c (7 below 8, recorded
     *   under the root). Step C: root bounds (visit 4); a's bounds over S4 (visit 5): c, 6. ac is projected over S4
     *   (visit 6); S4 is added, so a's record can be used: the unchanged S2 and S3 hold a and c, worth 24, the record
     *   is 4, bound 6 + 4 = 10, not below 8. The record (4) is below what it replaced (24) and still does not cut:
     *   a is marked, the candidate skipped. Step D: a is re-expanded (reset 1): its projection by matching over
     *   S1, S2, S3 (unchanged 1-3) and S4 (visit 7); its bounds (unchanged 4-6, visit 8); b irregular; c projected
     *   (1; unchanged 7-9, visit 9): u 10, regular: created, threshold 10; its bounds (unchanged 10, 11, visit 10).
     *   Expanded: a, ac. Tree {a, ac}, records {root}.
     */
    @Test
    void aParentWhoseRecordNoLongerCutsIsReexpanded() {
        QSequence s1 = seq("S1", ev(1, 1, 5), ev(2, 2, 1));
        QSequence s2 = seq("S2", ev(1, 1, 1), ev(2, 3, 1));
        QSequence s3 = seq("S3", ev(1, 5, 20), ev(2, 1, 1), ev(3, 3, 1));
        FastIncrementalMiner m = withFloor(db(s1, s2, s3), 1, 2, 1, ALWAYS_REEXPAND);
        assertEquals("[[1]=7.0]", top(m));
        assertRound(m.statistics(), "round 0", 3, 0, 0, 0, 12, 0, 0, 2, 0, 0, 0, 0, 1, 0, 3, 1, 0, 0, 0, 0, 0, 0, false,
                2, 2);
        assertEquals(2, m.statistics().expandedNodes(), "round 0 expanded: the root, a");
        m.update(db(s1, s2, s3, seq("S4", ev(1, 1, 1), ev(2, 3, 5))));
        assertEquals("[[1][3]=10.0]", top(m));
        assertRound(m.statistics(), "round 1", 1, 3, 2, 0, 10, 11, 3, 1, 0, 0, 0, 0, 0, 0, 1, 0, 1, 0, 0, 1, 1, 0, false,
                2, 1);
        assertEquals(1, m.statistics().resetParents(), "round 1: a re-expanded because its record no longer cut");
        assertEquals(2, m.statistics().expandedNodes(), "round 1 expanded: a, ac");
        assertEquals(0, m.statistics().selectorReexpand() + m.statistics().selectorPerCandidate(), "no selector");
    }

    /**
     * The same data with the cost selector. In round 1 the record of a (4) no longer cuts ac, as above. Re-expanding
     * a would read the unchanged sequences of its projection: S1, S2, S3, so a = 3. Reading the candidate reads the
     * unchanged sequences holding a and c: S2, S3, so b = 2. As 3 > 2 the candidate is read: ac is projected over
     * S4 again (visit 7), S2 and S3 are matched (unchanged 1, 2): u 2 + 2 + 6 = 10, positions {2, 3, 4}, regular:
     * discovered, threshold 10; its bounds over S2, S3 (unchanged 3, 4) and S4 (visit 8) find nothing after c.
     * Step D: a is not re-expanded and its record 4, below 10, is carried. Expanded: ac. Tree {a, ac}, records
     * {root (c, cut in step B), a}.
     */
    @Test
    void theCostSelectorReadsTheCandidateWhenThatReadsFewerUnchangedSequences() {
        QSequence s1 = seq("S1", ev(1, 1, 5), ev(2, 2, 1));
        QSequence s2 = seq("S2", ev(1, 1, 1), ev(2, 3, 1));
        QSequence s3 = seq("S3", ev(1, 5, 20), ev(2, 1, 1), ev(3, 3, 1));
        FastIncrementalMiner m = withFloor(db(s1, s2, s3), 1, 2, 1, FastIncrementalMiner.Options.all());
        List<FastIncrementalMiner.SelectorDecision> log = new ArrayList<>();
        m.setSelectorLog(log);
        m.update(db(s1, s2, s3, seq("S4", ev(1, 1, 1), ev(2, 3, 5))));
        assertEquals("[[1][3]=10.0]", top(m));
        assertRound(m.statistics(), "round 1", 1, 3, 2, 0, 8, 4, 3, 1, 0, 0, 0, 0, 0, 0, 0, 0, 1, 0, 1, 0, 0, 1, false,
                2, 2);
        assertEquals(1, log.size(), "one decision");
        assertEquals(3, log.get(0).a, "a: S1, S2, S3");
        assertEquals(2, log.get(0).b, "b: S2, S3");
        assertEquals(false, log.get(0).reexpand);
        assertEquals(1, m.statistics().selectorPerCandidate());
        assertEquals(0, m.statistics().selectorReexpand());
        assertEquals(3, m.statistics().selectorA());
        assertEquals(2, m.statistics().selectorB());
        assertEquals(1, m.statistics().expandedNodes(), "round 1 expanded: ac");
    }

    /**
     * As above, but S3 = (a:1)(c:1). Step A as before (visits 1-4); a: u 7, bound 10; c: u 2, bound 2. Floor 7.
     * Step B as before. Step C: root bounds (visit 5); a's bounds over S3 (visit 6): c, 2. ac is projected over
     * the touched S3 (visit 7) to see whether it gained an occurrence in an extended sequence: S3 is added, so
     * no. Its part in S2, unread, is then at most min(utility of S2 = 2, a's record of round 0 = 2) = 2; bound
     * 2 + 2 = 4, below 7: cut (1), recorded under a, and S2 is never read. Step D: a's record carried.
     * Tree {a}, records {a, root}.
     */
    @Test
    void anUnchangedSequenceIsNotReadWhenItsUtilityCannotLiftTheCandidate() {
        QSequence s1 = seq("S1", ev(1, 1, 5), ev(2, 2, 1));
        QSequence s2 = seq("S2", ev(1, 1, 1), ev(2, 3, 1));
        FastIncrementalMiner m = withFloor(db(s1, s2), 1, 2, 1, FastIncrementalMiner.Options.all());
        m.update(db(s1, s2, seq("S3", ev(1, 1, 1), ev(2, 3, 1))));
        assertEquals("[[1]=7.0]", top(m));
        assertRound(m.statistics(), "round 1", 1, 2, 2, 2, 7, 0, 4, 0, 0, 0, 0, 0, 0, 1, 0, 0, 3, 0, 0, 0, 0, 1, false,
                1, 2);
        assertEquals(0, m.statistics().expandedNodes(), "round 1 expands nothing");
    }

    /**
     * A candidate of step C that occurs in touched sequences only is bounded by its PEU like a candidate of a
     * node being expanded. Regularity threshold 3, k = 1, a = 1, b = 2.
     * <pre>
     *   round 0: s1 (a 10); s2 (a 10)            top &lt;a&gt; = 20
     *   round 1: s3 (a 10) (b 1) added            &lt;a&gt; = 30, the cut
     * </pre>
     * b occurs in s3 only (gap 3, trailing 1: regular). From the root, &lt;b&gt; has PEU 0 + 1 = 1; from &lt;a&gt;,
     * &lt;a b&gt; has PEU 10 + 1 = 11. Neither occurs in an unchanged sequence, both are below 30: two cuts by the
     * bound, no projection, nothing discovered, records 1 under the root and 11 under &lt;a&gt;.
     */
    @Test
    void aStepCCandidateOnlyInTouchedSequencesIsCutByItsPeu() {
        QSequence s1 = seq("s1", ev(1, 1, 10));
        QSequence s2 = seq("s2", ev(1, 1, 10));
        FastIncrementalMiner m = new FastIncrementalMiner(db(s1, s2), 1, 3, 1, PEU, FastIncrementalMiner.Options.all());
        m.update(db(s1, s2, seq("s3", ev(1, 1, 10), ev(2, 2, 1))));
        assertEquals(List.of("[1]=30.0"), FastCoreTestSupport.ranked(m.result()), "round 1: top-k");
        IncrementalStatistics st = m.statistics();
        assertEquals(2, st.cutByBound(), "round 1: cuts by the bound");
        assertEquals(0, st.projectedNodes(), "round 1: projections");
        assertEquals(0, st.discoveredInStepC(), "round 1: discovered");
        assertEquals(1.0, m.result().getPrunedMax().get(irhuspminer.utility.Pattern.empty()), 0.0, "record under the root");
        assertEquals(11.0, m.result().getPrunedMax().get(new irhuspminer.utility.Pattern(List.of(List.of(1)))), 0.0,
                "record under <a>");
    }

    /**
     * The adaptive miner decides on the touched fraction of the GROWN database. Three sequences, then one more
     * added: one touched sequence of four is 0.25, of the previous three would be 0.33. With 0.3 the round is
     * updated; with 0.2 it is mined from scratch. Regularity threshold 3, k = 1, a = 1.
     */
    @Test
    void theAdaptiveMinerComparesTheTouchedFractionOfTheGrownDatabase() {
        QSequence s1 = seq("s1", ev(1, 1, 10));
        QSequence s2 = seq("s2", ev(1, 1, 10));
        QSequence s3 = seq("s3", ev(1, 1, 10));
        SequenceDatabase grown = db(s1, s2, s3, seq("s4", ev(1, 1, 10)));
        FastIncrementalMiner updates = new FastIncrementalMiner(db(s1, s2, s3), 1, 3, 1, PEU, FastIncrementalMiner.Options.all());
        updates.setRemineAboveTouchedFraction(0.3);
        updates.update(grown);
        assertEquals(false, updates.statistics().remined(), "0.25 is not above 0.3: updated");
        FastIncrementalMiner remines = new FastIncrementalMiner(db(s1, s2, s3), 1, 3, 1, PEU, FastIncrementalMiner.Options.all());
        remines.setRemineAboveTouchedFraction(0.2);
        remines.update(grown);
        assertEquals(true, remines.statistics().remined(), "0.25 is above 0.2: mined from scratch");
        assertEquals(List.of("[1]=40.0"), FastCoreTestSupport.ranked(remines.result()), "top-k after mining from scratch");
        assertEquals(List.of("[1]=40.0"), FastCoreTestSupport.ranked(updates.result()), "top-k after the update");
    }
}

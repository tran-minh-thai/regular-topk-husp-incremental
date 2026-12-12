// SPDX-License-Identifier: MIT
package irhuspminer;

import irhuspminer.fastcore.FastCoreConfig;
import irhuspminer.fastcore.FastIncrementalMiner;
import irhuspminer.fastcore.FastTopKMiner;
import irhuspminer.utility.Pattern;
import org.junit.jupiter.api.Test;
import preprocessing.model.Element;
import preprocessing.model.QSequence;
import preprocessing.model.SequenceDatabase;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * What the fast incremental miner records for a candidate cut by the
 * look-ahead bound, derived by hand on tiny databases.
 *
 * <p>The look-ahead bound at cut c counts only promising items: regular ones
 * whose sequence-weighted utility reaches c. Every extension whose items are
 * all promising has utility at most the bound, below c; so the value recorded
 * is min(PEU, c), which does not depend on the threshold of a later round.
 * It covers only extensions whose items were REGULAR at the cut, which is why
 * step C must not bound the unchanged sequences by it once an item has turned
 * regular since: the second test is a database where doing so loses the
 * top pattern.
 *
 * <p>Each unit is bought once, so a utility is the profit. Look-ahead bound,
 * no co-occurrence values, every option on.
 */
class LookAheadRecordTest {

    private static final FastCoreConfig LOOK_AHEAD = new FastCoreConfig(false, FastCoreConfig.Bound.LA_PEU, true);

    private static Element ev(long ts, int item, int profit) {
        return GrowthScenarios.element(ts, item, 1, profit);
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

    private static Pattern single(int item) {
        return new Pattern(List.of(List.of(item)));
    }

    /**
     * Items p = 1, a = 2, x = 3, z = 4; regularity threshold 1, so a regular
     * pattern occurs in both sequences; k = 1.
     * <pre>
     *   s1: (p 30) (a 1) (z 100) (x 1)
     *   s2: (p 30) (a 1) (x 1)
     * </pre>
     * The root's children are taken in item order. Below p the best regular
     * pattern is &lt;p a x&gt; = 32 + 32 = 64, so the cut is 64 when &lt;a&gt; is
     * expanded (&lt;a&gt; is: its node bound is (1 + 101) + (1 + 1) = 104).
     * Below &lt;a&gt;, z occurs in s1 only and is cut as irregular, recording
     * nothing; &lt;a x&gt; has PEU (1 + 1) + (1 + 1) = 4 below 64, so it is cut
     * by the bound and 4 is recorded -- not the cut.
     */
    @Test
    void aCandidateBelowTheCutOnPeuIsRecordedWithItsPeu() {
        SequenceDatabase d = db(
                seq("s1", ev(1, 1, 30), ev(2, 2, 1), ev(3, 4, 100), ev(4, 3, 1)),
                seq("s2", ev(1, 1, 30), ev(2, 2, 1), ev(3, 3, 1)));
        FastIncrementalMiner miner = new FastIncrementalMiner(d, 1, 1, 1, LOOK_AHEAD, FastIncrementalMiner.Options.all());
        assertEquals(List.of("[1][2][3]=64.0"), FastCoreTestSupport.ranked(miner.result()));
        assertEquals(4.0, miner.result().getPrunedMax().get(single(2)), 0.0, "record under <a>");
    }

    /**
     * Items b = 1, a = 2, x = 3, y = 4; regularity threshold 2; k = 1.
     * <pre>
     *   round 0 (4 sequences)            round 1
     *   s1: (b 5) (a 1) (x 1) (y 100)    unchanged
     *   s2: (a 1) (x 1)                  extended by (y 1)
     *   s3: (b 5)                        unchanged
     *   s4: (a 1) (x 1) (y 100)          unchanged
     *                                    s5: (b 50), added
     * </pre>
     * Round 0. y occurs in s1, s4: gap 3, not regular. &lt;b&gt; occurs in s1, s3
     * (gaps 1, 2, trailing 2) and is the top pattern, 10; it is taken first,
     * so the cut is 10 when &lt;a&gt; (s1, s2, s4) is expanded. Below &lt;a&gt;, y is
     * cut as irregular; &lt;a x&gt; has look-ahead bound 2 + 2 + 2 = 6 (y does
     * not count, being irregular) below 10, and PEU 102 + 2 + 102 = 206, so
     * min(206, 10) = 10 is recorded under &lt;a&gt;. &lt;a x y&gt;, worth 204, is not
     * covered by it, which is allowed: it is not regular.
     *
     * <p>Round 1. y now occurs in s1, s2, s4 with five sequences (gaps 1, 1, 2,
     * trailing 2): regular, and so is &lt;a x y&gt;, worth 102 + 3 + 102 = 207,
     * the top pattern. In step C, &lt;y&gt; (201) is found from the root, so the
     * cut is 201 when &lt;a x&gt; is evaluated under &lt;a&gt;. &lt;a x&gt; occurs in the
     * old part of s2, so without the guard the record would bound its part in
     * the unchanged sequences s1, s4: 3 (its PEU over s2) + 10 = 13 below 201,
     * and the top pattern would be lost. With the guard the record is
     * withheld once (an item, y, turned regular since the cap), the unchanged
     * sequences are read, and &lt;a x y&gt; is found.
     */
    @Test
    void aCappedRecordIsNotUsedInStepCOnceAnItemTurnedRegular() {
        SequenceDatabase round0 = db(
                seq("s1", ev(1, 1, 5), ev(2, 2, 1), ev(3, 3, 1), ev(4, 4, 100)),
                seq("s2", ev(1, 2, 1), ev(2, 3, 1)),
                seq("s3", ev(1, 1, 5)),
                seq("s4", ev(1, 2, 1), ev(2, 3, 1), ev(3, 4, 100)));
        FastIncrementalMiner miner = new FastIncrementalMiner(round0, 1, 2, 1, LOOK_AHEAD,
                FastIncrementalMiner.Options.all());
        assertEquals(List.of("[1]=10.0"), FastCoreTestSupport.ranked(miner.result()));
        assertEquals(10.0, miner.result().getPrunedMax().get(single(2)), 0.0, "record under <a>: min(PEU, c)");

        SequenceDatabase round1 = db(
                seq("s1", ev(1, 1, 5), ev(2, 2, 1), ev(3, 3, 1), ev(4, 4, 100)),
                seq("s2", ev(1, 2, 1), ev(2, 3, 1), ev(3, 4, 1)),
                seq("s3", ev(1, 1, 5)),
                seq("s4", ev(1, 2, 1), ev(2, 3, 1), ev(3, 4, 100)),
                seq("s5", ev(1, 1, 50)));
        miner.update(round1);
        assertEquals(List.of("[2][3][4]=207.0"),
                FastCoreTestSupport.ranked(new FastTopKMiner(round1, 1, 2, FastCoreConfig.baseline()).mineFull()),
                "mining from scratch");
        assertEquals(List.of("[2][3][4]=207.0"), FastCoreTestSupport.ranked(miner.result()), "incremental");
        assertEquals(1, miner.statistics().cappedRecordsWithheld(), "records withheld in step C");
    }

    /**
     * The database of the previous test with one round in between: s3 is
     * extended by (b 6), which touches only &lt;b&gt; (now 5 + 6 = 11, the cut).
     * The record 10 under &lt;a&gt; is below 11 and is carried to the next round,
     * and it must keep the round of its cap: the round after is the previous
     * test's round 1 (s2 extended by (y 1), s5 = (b 50) added; &lt;b&gt; = 61),
     * where the record has to be withheld again for &lt;a x y&gt; = 207 to be found.
     */
    @Test
    void aCappedRecordCarriedThroughARoundKeepsTheRoundOfItsCap() {
        SequenceDatabase round0 = db(
                seq("s1", ev(1, 1, 5), ev(2, 2, 1), ev(3, 3, 1), ev(4, 4, 100)),
                seq("s2", ev(1, 2, 1), ev(2, 3, 1)),
                seq("s3", ev(1, 1, 5)),
                seq("s4", ev(1, 2, 1), ev(2, 3, 1), ev(3, 4, 100)));
        FastIncrementalMiner miner = new FastIncrementalMiner(round0, 1, 2, 1, LOOK_AHEAD,
                FastIncrementalMiner.Options.all());

        SequenceDatabase round1 = db(
                seq("s1", ev(1, 1, 5), ev(2, 2, 1), ev(3, 3, 1), ev(4, 4, 100)),
                seq("s2", ev(1, 2, 1), ev(2, 3, 1)),
                seq("s3", ev(1, 1, 5), ev(2, 1, 6)),
                seq("s4", ev(1, 2, 1), ev(2, 3, 1), ev(3, 4, 100)));
        miner.update(round1);
        assertEquals(List.of("[1]=11.0"), FastCoreTestSupport.ranked(miner.result()), "round 1");
        assertEquals(1, miner.statistics().recordsCarried(), "round 1: the record under <a> is carried");
        assertEquals(10.0, miner.result().getPrunedMax().get(single(2)), 0.0, "round 1: record under <a>");

        SequenceDatabase round2 = db(
                seq("s1", ev(1, 1, 5), ev(2, 2, 1), ev(3, 3, 1), ev(4, 4, 100)),
                seq("s2", ev(1, 2, 1), ev(2, 3, 1), ev(3, 4, 1)),
                seq("s3", ev(1, 1, 5), ev(2, 1, 6)),
                seq("s4", ev(1, 2, 1), ev(2, 3, 1), ev(3, 4, 100)),
                seq("s5", ev(1, 1, 50)));
        miner.update(round2);
        assertEquals(List.of("[2][3][4]=207.0"),
                FastCoreTestSupport.ranked(new FastTopKMiner(round2, 1, 2, FastCoreConfig.baseline()).mineFull()),
                "round 2, mining from scratch");
        assertEquals(List.of("[2][3][4]=207.0"), FastCoreTestSupport.ranked(miner.result()), "round 2, incremental");
        assertEquals(1, miner.statistics().cappedRecordsWithheld(), "round 2: records withheld in step C");
    }
}

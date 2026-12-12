// SPDX-License-Identifier: MIT
package irhusprule;

import irhuspminer.utility.Pattern;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Covers the display side: which rules a threshold set admits, in what order
 * they are listed, and how the one measure that is not always a finite number
 * is rendered.
 */
class RuleFilterTest {

    private static Pattern pattern(int[]... itemsets) {
        List<List<Integer>> converted = new ArrayList<>();
        for (int[] itemset : itemsets) {
            List<Integer> items = new ArrayList<>();
            for (int item : itemset) {
                items.add(item);
            }
            converted.add(items);
        }
        return new Pattern(converted);
    }

    private static SequentialRule rule(Pattern source, int occSource, int occAntecedent,
                                       int occConsequent, double utility, int databaseSize) {
        return new SequentialRule(source, 1, occSource, occAntecedent, occConsequent,
                utility, databaseSize, 2L);
    }

    private static RuleSet ruleSet(List<SequentialRule> rules, int databaseSize) {
        Map<RuleId, SequentialRule> map = new LinkedHashMap<>();
        for (SequentialRule r : rules) {
            map.put(new RuleId(r.source(), r.splitPoint()), r);
        }
        return new RuleSet(map, databaseSize);
    }

    @Test
    void aPerfectRuleHasInfiniteConvictionAndTheDoublyDegenerateCaseIsUndefined() {
        // |Occ(t)| = |Occ(X)| gives confidence 1; the consequent is not everywhere.
        SequentialRule perfect = rule(pattern(new int[]{1}, new int[]{2}), 3, 3, 4, 100.0, 5);
        assertEquals(1.0, perfect.confidence(), 1e-12);
        assertTrue(Double.isInfinite(perfect.conviction()) && perfect.conviction() > 0);
        assertEquals("infinity", RuleReport.formatConviction(perfect.conviction()));

        // confidence 1 AND the consequent present in every sequence: 0/0.
        SequentialRule degenerate = rule(pattern(new int[]{1}, new int[]{2}), 3, 3, 5, 100.0, 5);
        assertTrue(Double.isNaN(degenerate.conviction()),
                "confidence 1 together with a consequent present everywhere is undefined, got "
                        + degenerate.conviction());
        assertEquals("undefined", RuleReport.formatConviction(degenerate.conviction()));

        // An ordinary rule keeps an ordinary number.
        SequentialRule ordinary = rule(pattern(new int[]{1}, new int[]{2}), 2, 4, 4, 100.0, 5);
        assertEquals(0.5, ordinary.confidence(), 1e-12);
        assertEquals((1.0 - 0.8) / (1.0 - 0.5), ordinary.conviction(), 1e-12);
        assertEquals("0.400000", RuleReport.formatConviction(ordinary.conviction()));
    }

    @Test
    void thresholdsRejectRulesBelowAnySingleBound() {
        SequentialRule candidate = rule(pattern(new int[]{1}, new int[]{2}), 2, 4, 4, 100.0, 5);
        assertEquals(0.4, candidate.support(), 1e-12);
        assertEquals(0.5, candidate.confidence(), 1e-12);

        assertTrue(new RuleThresholds().admits(candidate), "default thresholds admit everything");
        assertFalse(new RuleThresholds().minSupport(0.5).admits(candidate), "support bound");
        assertFalse(new RuleThresholds().minConfidence(0.6).admits(candidate), "confidence bound");
        assertFalse(new RuleThresholds().minUtility(200.0).admits(candidate), "utility bound");
        assertFalse(new RuleThresholds().minLift(1.0).admits(candidate), "lift bound");
        assertFalse(new RuleThresholds().minAllConfidence(0.6).admits(candidate), "all-confidence bound");
        assertFalse(new RuleThresholds().minKulczynski(0.6).admits(candidate), "Kulczynski bound");
        assertTrue(new RuleThresholds().minSupport(0.4).minConfidence(0.5).admits(candidate),
                "a bound met exactly still admits the rule");
    }

    @Test
    void displayOrderIsUtilityThenKulczynskiThenAFixedPatternOrder() {
        SequentialRule low = rule(pattern(new int[]{1}, new int[]{2}), 2, 4, 4, 10.0, 5);
        SequentialRule highUtility = rule(pattern(new int[]{1}, new int[]{3}), 2, 4, 4, 90.0, 5);
        // Same utility as highUtility, but a weaker Kulczynski value.
        SequentialRule sameUtilityWeaker = rule(pattern(new int[]{1}, new int[]{4}), 1, 4, 4, 90.0, 5);
        // Same utility and the same Kulczynski as highUtility: only the pattern order separates them.
        SequentialRule sameUtilitySameKulczynski =
                rule(pattern(new int[]{1}, new int[]{5}), 2, 4, 4, 90.0, 5);

        RuleSet set = ruleSet(Arrays.asList(low, sameUtilitySameKulczynski, sameUtilityWeaker, highUtility), 5);
        List<SequentialRule> ordered = RuleFilter.select(set, new RuleThresholds());

        assertEquals(4, ordered.size());
        assertEquals(highUtility.source(), ordered.get(0).source(), "highest utility first");
        assertEquals(sameUtilitySameKulczynski.source(), ordered.get(1).source(),
                "same utility and same Kulczynski, so the fixed pattern order decides");
        assertEquals(sameUtilityWeaker.source(), ordered.get(2).source(),
                "same utility but weaker Kulczynski comes after");
        assertEquals(low.source(), ordered.get(3).source(), "lowest utility last");
    }

    @Test
    void reportCarriesTheSourcePatternItsRegularityAndAllSevenMeasures() {
        SequentialRule candidate = rule(pattern(new int[]{1}, new int[]{2}), 2, 4, 4, 100.0, 5);
        List<String> lines = RuleReport.lines(Arrays.asList(candidate));

        assertEquals(2, lines.size(), "a header plus one rule line");
        String[] header = lines.get(0).split("\t");
        String[] row = lines.get(1).split("\t");
        assertEquals(header.length, row.length,
                "the row must have exactly as many fields as the header names");
        assertEquals(12, header.length, "antecedent, consequent, source, split, regularity and seven measures");
        assertEquals("split", header[3]);
        assertEquals("regularity", header[4]);
        assertEquals("1", row[3], "split point, the value the rule was built with");
        assertEquals("2", row[4], "regularity of the source pattern");
    }
}

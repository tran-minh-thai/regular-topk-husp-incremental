// SPDX-License-Identifier: MIT
package irhusprule;

import irhuspminer.IrhuspMinerStatic;
import irhuspminer.MiningResult;
import irhuspminer.utility.Pattern;
import org.junit.jupiter.api.Test;
import preprocessing.model.Element;
import preprocessing.model.ItemUtility;
import preprocessing.model.QSequence;
import preprocessing.model.SequenceDatabase;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Checks the rule measures against an independently worked out retail example
 * instead of against the implementation's own output.
 *
 * The database below is BUILT so that the mined quantities come out at the
 * intended values -- it is not a set of numbers asserted into place. Five
 * customers, four products: milk (20 per unit, id 1), bread (15, id 2),
 * coffee (50, id 3), tea (30, id 4). The pattern
 * &lt;{milk, bread}, {coffee}&gt; is expected to occur in customers 1, 2 and 4
 * contributing 105, 150 and 85, so its database utility is 340; its
 * antecedent {milk, bread} occurs in exactly the same three customers, while
 * its consequent {coffee} occurs in four (customer 3 buys coffee without
 * having bought milk and bread together first). Every measure is then pinned
 * to the value that follows from those counts, computed by hand:
 *
 * <pre>
 *   support     = 3/5 = 0.6          confidence  = 3/3 = 1.0
 *   utility     = 340               lift        = 1.0 / 0.8 = 1.25
 *   conviction  = 0.2 / 0 = infinity
 *   all-conf    = min(1.0, 0.75) = 0.75       Kulczynski = (1.0+0.75)/2 = 0.875
 * </pre>
 *
 * All-confidence is additionally checked through its reduced form
 * |Occ(t)| / max(|Occ(X)|, |Occ(Y)|), which must agree with the minimum form.
 */
class RuleMeasuresGroundTruthTest {

    private static final int MILK = 1;
    private static final int BREAD = 2;
    private static final int COFFEE = 3;
    private static final int TEA = 4;

    private static Element element(long timestamp, ItemUtility... items) {
        return new Element(timestamp, Arrays.asList(items));
    }

    private static ItemUtility milk(int quantity) {
        return new ItemUtility(MILK, quantity, 20);
    }

    private static ItemUtility bread(int quantity) {
        return new ItemUtility(BREAD, quantity, 15);
    }

    private static ItemUtility coffee(int quantity) {
        return new ItemUtility(COFFEE, quantity, 50);
    }

    private static ItemUtility tea(int quantity) {
        return new ItemUtility(TEA, quantity, 30);
    }

    private static SequenceDatabase retailExample() {
        Map<String, QSequence> customers = new LinkedHashMap<>();
        // 2*20 + 1*15 = 55, then 1*50 = 50  ->  105
        customers.put("s1", new QSequence("s1", Arrays.asList(
                element(1, milk(2), bread(1)), element(2, coffee(1)))));
        // 1*20 + 2*15 = 50, then 2*50 = 100 ->  150
        customers.put("s2", new QSequence("s2", Arrays.asList(
                element(1, milk(1), bread(2)), element(2, coffee(2)))));
        // coffee without a preceding milk+bread basket: in Occ(Y), not in Occ(X)
        customers.put("s3", new QSequence("s3", Arrays.asList(
                element(1, coffee(1)))));
        // 1*20 + 1*15 = 35, then 1*50 = 50  ->   85
        customers.put("s4", new QSequence("s4", Arrays.asList(
                element(1, milk(1), bread(1)), element(2, coffee(1)))));
        // neither antecedent nor consequent
        customers.put("s5", new QSequence("s5", Arrays.asList(
                element(1, tea(2)))));
        return new SequenceDatabase(customers);
    }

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

    @Test
    void ruleMeasuresMatchTheHandComputedRetailExample() {
        SequenceDatabase db = retailExample();
        assertEquals(5, db.size(), "the example is stated for five customers");

        MiningResult mining = new IrhuspMinerStatic(db, 3, 5).mineFull();
        Pattern source = pattern(new int[]{MILK, BREAD}, new int[]{COFFEE});

        assertEquals(source, mining.getTopK().get(0).getPattern(),
                "the milk+bread then coffee pattern is expected to rank first");
        assertEquals(340.0, mining.getTopK().get(0).getUSD(), 1e-9,
                "database utility of the source pattern");

        RuleSet rules = new IrhuspRuleMiner(db).generate(mining);
        SequentialRule rule = rules.get(new RuleId(source, 1));
        assertNotNull(rule, "splitting the two-itemset source pattern must yield a rule");

        assertEquals(pattern(new int[]{MILK, BREAD}), rule.antecedent());
        assertEquals(pattern(new int[]{COFFEE}), rule.consequent());

        assertEquals(3, rule.occSource(), "|Occ(t)| = customers 1, 2, 4");
        assertEquals(3, rule.occAntecedent(), "|Occ(X)| = the same three customers");
        assertEquals(4, rule.occConsequent(), "|Occ(Y)| = those three plus customer 3");

        assertEquals(0.6, rule.support(), 1e-9);
        assertEquals(1.0, rule.confidence(), 1e-9);
        assertEquals(340.0, rule.utility(), 1e-9);
        assertEquals(0.8, rule.supportConsequent(), 1e-9);
        assertEquals(0.75, rule.reverseConfidence(), 1e-9);

        assertEquals(1.25, rule.lift(), 1e-9);
        assertTrue(Double.isInfinite(rule.conviction()) && rule.conviction() > 0,
                "a rule with confidence exactly 1 and a consequent that is not everywhere "
                        + "has infinite conviction, got " + rule.conviction());
        assertEquals(0.75, rule.allConfidence(), 1e-9);
        assertEquals(0.875, rule.kulczynski(), 1e-9);

        // The reduced form of all-confidence must agree with the minimum form.
        double reduced = (double) rule.occSource() / Math.max(rule.occAntecedent(), rule.occConsequent());
        assertEquals(reduced, rule.allConfidence(), 1e-12,
                "both ways of writing all-confidence must agree");
    }

    @Test
    void singleItemsetPatternsYieldNoRule() {
        SequenceDatabase db = retailExample();
        MiningResult mining = new IrhuspMinerStatic(db, 20, 5).mineFull();
        RuleSet rules = new IrhuspRuleMiner(db).generate(mining);

        int singleItemsetPatterns = 0;
        for (var node : mining.getTopK()) {
            if (node.getPattern().itemsetCount() == 1) {
                singleItemsetPatterns++;
                for (SequentialRule rule : rules.rules()) {
                    assertTrue(!rule.source().equals(node.getPattern()),
                            "a pattern with a single itemset has no split point, so no rule");
                }
            }
        }
        assertTrue(singleItemsetPatterns > 0,
                "the check is only meaningful if single-itemset patterns were actually mined; found "
                        + singleItemsetPatterns);
    }

    @Test
    void ruleCountEqualsSplitPointsOfEveryTopKPattern() {
        SequenceDatabase db = retailExample();
        MiningResult mining = new IrhuspMinerStatic(db, 20, 5).mineFull();
        RuleSet rules = new IrhuspRuleMiner(db).generate(mining);

        int expected = 0;
        for (var node : mining.getTopK()) {
            expected += Math.max(0, node.getPattern().itemsetCount() - 1);
        }
        assertTrue(expected > 0, "the mined top-k must contain multi-itemset patterns to test this");
        assertEquals(expected, rules.size(),
                "one rule per split point of every top-k pattern with at least two itemsets");
    }
}

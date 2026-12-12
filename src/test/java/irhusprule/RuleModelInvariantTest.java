// SPDX-License-Identifier: MIT
package irhusprule;

import irhuspminer.CandidateNode;
import irhuspminer.IrhuspMinerStatic;
import irhuspminer.MiningResult;
import irhuspminer.utility.Pattern;
import irhuspminer.utility.SequenceUtility;
import org.junit.jupiter.api.Test;
import preprocessing.model.Element;
import preprocessing.model.ItemUtility;
import preprocessing.model.QSequence;
import preprocessing.model.SequenceDatabase;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Checks the properties the measure set is built on, by recomputing them from
 * the definitions on random databases rather than by restating them.
 *
 * Every check reports how many rules it could actually test; a check that ran
 * over nothing is not a passed check, so the tests fail if the generated data
 * produced too few rules to be worth anything.
 */
class RuleModelInvariantTest {

    private static Element el(long timestamp, int... itemQuantityProfit) {
        List<ItemUtility> items = new ArrayList<>();
        for (int i = 0; i < itemQuantityProfit.length; i += 3) {
            items.add(new ItemUtility(itemQuantityProfit[i], itemQuantityProfit[i + 1],
                    itemQuantityProfit[i + 2]));
        }
        return new Element(timestamp, items);
    }

    private static SequenceDatabase randomDb(Random random, int customers, int maxItem) {
        Map<String, QSequence> m = new LinkedHashMap<>();
        for (int c = 1; c <= customers; c++) {
            int elementCount = 1 + random.nextInt(4);
            List<Element> elements = new ArrayList<>();
            for (int e = 0; e < elementCount; e++) {
                int itemCount = 1 + random.nextInt(2);
                Set<Integer> used = new HashSet<>();
                List<Integer> spec = new ArrayList<>();
                for (int i = 0; i < itemCount; i++) {
                    int item;
                    do {
                        item = 1 + random.nextInt(maxItem);
                    } while (!used.add(item));
                    spec.add(item);
                    spec.add(1 + random.nextInt(3));
                    spec.add(1 + random.nextInt(5));
                }
                int[] arr = new int[spec.size()];
                for (int i = 0; i < arr.length; i++) {
                    arr[i] = spec.get(i);
                }
                elements.add(el(e + 1, arr));
            }
            m.put("c" + c, new QSequence("c" + c, elements));
        }
        return new SequenceDatabase(m);
    }

    /**
     * The containment that makes confidence a ratio in [0,1]: every sequence
     * in which the source pattern occurs also contains its prefix and its
     * suffix. Checked by recounting occurrences from the occurrence test
     * itself, not by reading back the numbers the rule was built with.
     */
    @Test
    void sourceOccurrencesAreContainedInBothSides() {
        Random random = new Random(20260902);
        int rulesChecked = 0;
        for (int trial = 0; trial < 30; trial++) {
            SequenceDatabase db = randomDb(random, 6, 4);
            MiningResult mining = new IrhuspMinerStatic(db, 8, 6).mineFull();
            RuleSet rules = new IrhuspRuleMiner(db).generate(mining);
            for (SequentialRule rule : rules.rules()) {
                int recountedSource = IrhuspRuleMiner.countOccurrences(rule.source(), db);
                int recountedAntecedent = IrhuspRuleMiner.countOccurrences(rule.antecedent(), db);
                int recountedConsequent = IrhuspRuleMiner.countOccurrences(rule.consequent(), db);

                assertEquals(recountedSource, rule.occSource(), "|Occ(t)| recomputed from occurrences");
                assertEquals(recountedAntecedent, rule.occAntecedent(), "|Occ(X)| recomputed");
                assertEquals(recountedConsequent, rule.occConsequent(), "|Occ(Y)| recomputed");

                for (QSequence s : db.allSequences()) {
                    if (SequenceUtility.occursIn(rule.source(), s)) {
                        assertTrue(SequenceUtility.occursIn(rule.antecedent(), s),
                                "the prefix must occur wherever the source pattern does: " + rule);
                        assertTrue(SequenceUtility.occursIn(rule.consequent(), s),
                                "the suffix must occur wherever the source pattern does: " + rule);
                    }
                }
                assertTrue(rule.confidence() >= 0.0 && rule.confidence() <= 1.0,
                        "confidence out of [0,1]: " + rule.confidence());
                assertTrue(rule.reverseConfidence() >= 0.0 && rule.reverseConfidence() <= 1.0,
                        "reverse confidence out of [0,1]: " + rule.reverseConfidence());
                rulesChecked++;
            }
        }
        assertTrue(rulesChecked >= 50,
                "only " + rulesChecked + " rules were available to check, too few to conclude anything");
    }

    /** All-confidence written as a minimum and as a single ratio must agree. */
    @Test
    void allConfidenceAgreesWithItsReducedForm() {
        Random random = new Random(4242);
        int rulesChecked = 0;
        int rulesWhereTheTwoSidesDiffer = 0;
        for (int trial = 0; trial < 20; trial++) {
            SequenceDatabase db = randomDb(random, 6, 4);
            MiningResult mining = new IrhuspMinerStatic(db, 8, 6).mineFull();
            for (SequentialRule rule : new IrhuspRuleMiner(db).generate(mining).rules()) {
                double reduced = (double) rule.occSource()
                        / Math.max(rule.occAntecedent(), rule.occConsequent());
                assertEquals(reduced, rule.allConfidence(), 1e-12, "for " + rule);
                if (rule.occAntecedent() != rule.occConsequent()) {
                    rulesWhereTheTwoSidesDiffer++;
                }
                rulesChecked++;
            }
        }
        assertTrue(rulesChecked >= 50, "only " + rulesChecked + " rules checked");
        assertTrue(rulesWhereTheTwoSidesDiffer > 0,
                "every rule had |Occ(X)| = |Occ(Y)|, so the minimum was never actually a choice");
    }

    /**
     * The split itself must reconstruct the source pattern: the antecedent has
     * to be the first p itemsets, the consequent the remaining ones, and
     * putting them back together has to give the source pattern again.
     *
     * This check exists because comparing incremental maintenance against
     * regeneration from scratch CANNOT catch a fault in the splitting: both
     * sides call the same splitter, so a wrong split is wrong identically on
     * both sides and the comparison still passes. Anything on that shared path
     * needs a check against the definition, not a check against another run.
     * A fault injected into the splitter was in fact missed by every other
     * test in this package until this one was added.
     */
    @Test
    void everyRuleSplitsItsSourcePatternExactlyAtTheSplitPoint() {
        Random random = new Random(31337);
        int rulesChecked = 0;
        int rulesWithAnInnerSplit = 0;
        for (int trial = 0; trial < 30; trial++) {
            SequenceDatabase db = randomDb(random, 6, 4);
            MiningResult mining = new IrhuspMinerStatic(db, 8, 6).mineFull();
            for (SequentialRule rule : new IrhuspRuleMiner(db).generate(mining).rules()) {
                int p = rule.splitPoint();
                List<List<Integer>> source = rule.source().itemsets();

                assertEquals(p, rule.antecedent().itemsetCount(),
                        "the antecedent must hold exactly the first p itemsets of " + rule.source());
                assertEquals(source.size() - p, rule.consequent().itemsetCount(),
                        "the consequent must hold exactly the remaining itemsets of " + rule.source());

                List<List<Integer>> rejoined = new ArrayList<>(rule.antecedent().itemsets());
                rejoined.addAll(rule.consequent().itemsets());
                assertEquals(source, rejoined,
                        "antecedent followed by consequent must rebuild the source pattern");

                if (p >= 2) {
                    rulesWithAnInnerSplit++;
                }
                rulesChecked++;
            }
        }
        assertTrue(rulesChecked >= 50, "only " + rulesChecked + " rules checked");
        assertTrue(rulesWithAnInnerSplit > 0,
                "no rule split a pattern anywhere other than after its first itemset, so an "
                        + "error in the split position could not have shown up at all");
    }

    /**
     * The antecedent count is normally read off the candidate tree, because
     * the prefix is an ancestor of the source pattern there. The full scan is
     * a fallback for the case where it is not, and this test drives that
     * fallback deliberately -- by handing the generator a mining result whose
     * tree has been stripped down to the top-k nodes -- so that the branch is
     * exercised and shown to produce the same numbers.
     */
    @Test
    void antecedentFullScanFallbackAgreesWithTheTreeLookup() {
        Random random = new Random(99);
        SequenceDatabase db = randomDb(random, 7, 4);
        MiningResult full = new IrhuspMinerStatic(db, 10, 6).mineFull();

        IrhuspRuleMiner viaTree = new IrhuspRuleMiner(db);
        RuleSet fromTree = viaTree.generate(full);
        assertTrue(fromTree.size() > 0, "the database must produce rules for this test to mean anything");
        assertEquals(0, viaTree.counters().antecedentFullScans(),
                "with the whole tree available every antecedent should be found in it");

        Map<Pattern, CandidateNode> stripped = new LinkedHashMap<>();
        for (CandidateNode node : full.getTopK()) {
            stripped.put(node.getPattern(), node);
        }
        MiningResult withoutAncestors = new MiningResult(full.getTopK(), full.getThetaFinal(),
                full.getPruningThreshold(), full.getMaxReg(), stripped, full.getPrunedMax());

        IrhuspRuleMiner viaScan = new IrhuspRuleMiner(db);
        RuleSet fromScan = viaScan.generate(withoutAncestors);
        assertTrue(viaScan.counters().antecedentFullScans() > 0,
                "stripping the tree must actually force at least one full scan, otherwise the "
                        + "fallback branch was never reached");

        assertEquals(new ArrayList<>(fromTree.asMap().keySet()), new ArrayList<>(fromScan.asMap().keySet()));
        for (Map.Entry<RuleId, SequentialRule> entry : fromTree.asMap().entrySet()) {
            assertEquals(entry.getValue().occAntecedent(), fromScan.get(entry.getKey()).occAntecedent(),
                    "the fallback scan must give the same antecedent count as the tree lookup");
        }
    }
}

// SPDX-License-Identifier: MIT
package irhusprule;

import irhuspminer.IrhuspMinerIncremental;
import irhuspminer.IrhuspMinerStatic;
import irhuspminer.LdbPartition;
import irhuspminer.MiningResult;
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
import java.util.Random;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Checks incremental rule maintenance against the criterion that defines it:
 * updating the rule set after the database grows must produce exactly what
 * regenerating it from scratch on the grown database produces -- the same
 * rules, the same occurrence counts, the same seven measures, bit for bit.
 *
 * The scenarios are chosen to reach each branch of the update:
 * <ul>
 *   <li>appending to existing customers only;</li>
 *   <li>adding a customer that did not exist before, so a consequent gains an
 *       occurrence in a sequence that has no previous version at all;</li>
 *   <li>an item appearing for the first time through the update, so rules are
 *       created rather than updated;</li>
 *   <li>several growth rounds in a row, each fed by the PREVIOUS incremental
 *       result rather than by a fresh one, which is where reused state can
 *       drift;</li>
 *   <li>a sequence that is BOTH extended by the update AND already contained
 *       the consequent, the case that separates counting the genuinely new
 *       occurrences from counting every extended sequence containing it;</li>
 *   <li>a randomised sweep over mixed growth shapes.</li>
 * </ul>
 */
class IrhuspRuleIncrementalDifferentialTest {

    private static Element el(long timestamp, int... itemQuantityProfit) {
        List<ItemUtility> items = new ArrayList<>();
        for (int i = 0; i < itemQuantityProfit.length; i += 3) {
            items.add(new ItemUtility(itemQuantityProfit[i], itemQuantityProfit[i + 1],
                    itemQuantityProfit[i + 2]));
        }
        return new Element(timestamp, items);
    }

    private static SequenceDatabase baseDb() {
        Map<String, QSequence> m = new LinkedHashMap<>();
        m.put("c1", new QSequence("c1", Arrays.asList(el(1, 1, 2, 5), el(2, 2, 3, 3))));
        m.put("c2", new QSequence("c2", Arrays.asList(el(1, 1, 1, 5, 2, 1, 3))));
        m.put("c3", new QSequence("c3", Arrays.asList(el(1, 2, 4, 3))));
        m.put("c4", new QSequence("c4", Arrays.asList(el(1, 1, 3, 5), el(2, 3, 2, 2))));
        m.put("c5", new QSequence("c5", Arrays.asList(el(1, 1, 1, 5, 3, 1, 2), el(2, 2, 2, 3))));
        m.put("c6", new QSequence("c6", Arrays.asList(el(1, 3, 5, 2))));
        return new SequenceDatabase(m);
    }

    private static SequenceDatabase append(SequenceDatabase db, String customerId, Element newElement) {
        Map<String, QSequence> m = new LinkedHashMap<>(db.asMap());
        QSequence old = m.get(customerId);
        List<Element> merged = new ArrayList<>(old.getElements());
        merged.add(newElement);
        m.put(customerId, new QSequence(customerId, merged));
        return new SequenceDatabase(m);
    }

    private static SequenceDatabase addCustomer(SequenceDatabase db, String customerId,
                                                List<Element> elements) {
        Map<String, QSequence> m = new LinkedHashMap<>(db.asMap());
        m.put(customerId, new QSequence(customerId, elements));
        return new SequenceDatabase(m);
    }

    @Test
    void incrementalMatchesFromScratch_basicGrowth() {
        SequenceDatabase sd = baseDb();
        SequenceDatabase grown = append(sd, "c1", el(3, 3, 2, 4));
        grown = append(grown, "c3", el(2, 1, 3, 2, 2, 1, 5));
        grown = append(grown, "c5", el(3, 2, 1, 6));

        int compared = 0;
        for (int k = 1; k <= 5; k++) {
            for (long maxReg = 2; maxReg <= 6; maxReg++) {
                compared += assertIncrementalMatchesFromScratch(sd, grown, k, maxReg);
            }
        }
        assertTrue(compared > 0, "no rule was actually compared, the scenario proves nothing");
    }

    @Test
    void incrementalMatchesFromScratch_newCustomer() {
        SequenceDatabase sd = baseDb();
        SequenceDatabase grown = addCustomer(sd, "c7",
                Arrays.asList(el(1, 1, 4, 5, 2, 2, 3), el(2, 3, 3, 4)));
        grown = append(grown, "c2", el(2, 2, 5, 2));

        int compared = 0;
        for (int k = 1; k <= 4; k++) {
            for (long maxReg = 2; maxReg <= 5; maxReg++) {
                compared += assertIncrementalMatchesFromScratch(sd, grown, k, maxReg);
            }
        }
        assertTrue(compared > 0, "no rule was actually compared, the scenario proves nothing");
    }

    @Test
    void incrementalMatchesFromScratch_itemSeenForTheFirstTime() {
        SequenceDatabase sd = baseDb();
        // Item 9 does not occur anywhere before the update.
        SequenceDatabase grown = append(sd, "c2", el(2, 9, 2, 7));
        grown = append(grown, "c4", el(3, 9, 1, 6, 1, 1, 2));
        grown = addCustomer(grown, "c8", Arrays.asList(el(1, 9, 2, 5), el(2, 1, 3, 4)));

        int compared = 0;
        for (int k = 1; k <= 4; k++) {
            for (long maxReg = 2; maxReg <= 6; maxReg++) {
                compared += assertIncrementalMatchesFromScratch(sd, grown, k, maxReg);
            }
        }
        assertTrue(compared > 0, "no rule was actually compared, the scenario proves nothing");
    }

    @Test
    void incrementalMatchesFromScratch_chainedRounds() {
        Random random = new Random(777);
        SequenceDatabase sd0 = randomDb(random, 5, 4);
        SequenceDatabase sd1 = randomGrow(random, sd0, 4);
        SequenceDatabase sd2 = randomGrow(random, sd1, 4);
        SequenceDatabase sd3 = randomGrow(random, sd2, 4);

        int compared = 0;
        for (int k = 1; k <= 3; k++) {
            for (long maxReg = 2; maxReg <= 5; maxReg++) {
                MiningResult m0 = new IrhuspMinerStatic(sd0, k, maxReg).mineFull();
                RuleSet rules0 = new IrhuspRuleMiner(sd0).generate(m0);

                MiningResult m1 = new IrhuspMinerIncremental(sd0, sd1, k, maxReg).mine(m0);
                RuleSet rules1 = new IrhuspRuleIncremental(sd0, sd1).update(rules0, m1);

                MiningResult m2 = new IrhuspMinerIncremental(sd1, sd2, k, maxReg).mine(m1);
                RuleSet rules2 = new IrhuspRuleIncremental(sd1, sd2).update(rules1, m2);

                MiningResult m3 = new IrhuspMinerIncremental(sd2, sd3, k, maxReg).mine(m2);
                RuleSet rules3 = new IrhuspRuleIncremental(sd2, sd3).update(rules2, m3);

                compared += assertSameRuleSet(fromScratch(sd1, k, maxReg), rules1, "round 1");
                compared += assertSameRuleSet(fromScratch(sd2, k, maxReg), rules2, "round 2");
                compared += assertSameRuleSet(fromScratch(sd3, k, maxReg), rules3, "round 3");
            }
        }
        assertTrue(compared > 0, "no rule was actually compared, the scenario proves nothing");
    }

    @Test
    void incrementalMatchesFromScratch_randomizedSweep() {
        Random random = new Random(1234);
        int compared = 0;
        for (int trial = 0; trial < 25; trial++) {
            SequenceDatabase sd = randomDb(random, 6, 4);
            SequenceDatabase grown = randomGrow(random, sd, 4);
            int k = 1 + random.nextInt(4);
            long maxReg = 2 + random.nextInt(5);
            compared += assertIncrementalMatchesFromScratch(sd, grown, k, maxReg);
        }
        assertTrue(compared > 0, "no rule was actually compared, the sweep proves nothing");
    }

    // ===== The case that separates the two consequent-counting formulas =====

    /**
     * Customer c1 already contains item 2 before the update and is extended by
     * the update; customer c6 is brand new and brings a genuinely new
     * occurrence of the same consequent. Counting every extended sequence that
     * contains the consequent would count c1 a second time, since c1 is
     * already inside the previous |Occ(Y)|.
     *
     * The test asserts three separate things, and the first two are what stop
     * it from passing vacuously: that the situation actually arose, that the
     * two formulas actually disagree here, and that the implemented one is the
     * one matching regeneration from scratch.
     */
    @Test
    void extendedSequenceThatAlreadyContainedTheConsequentIsNotCountedTwice() {
        Map<String, QSequence> base = new LinkedHashMap<>();
        base.put("c1", new QSequence("c1", Arrays.asList(el(1, 1, 2, 5), el(2, 2, 2, 5))));
        base.put("c2", new QSequence("c2", Arrays.asList(el(1, 1, 3, 5), el(2, 2, 3, 5))));
        base.put("c3", new QSequence("c3", Arrays.asList(el(1, 1, 1, 5), el(2, 2, 1, 5))));
        base.put("c4", new QSequence("c4", Arrays.asList(el(1, 2, 5, 5))));
        base.put("c5", new QSequence("c5", Arrays.asList(el(1, 3, 2, 4))));
        SequenceDatabase sd = new SequenceDatabase(base);

        // c1 is extended although it already contained item 2; c6 is new.
        SequenceDatabase grown = append(sd, "c1", el(3, 2, 4, 5));
        grown = addCustomer(grown, "c6", Arrays.asList(el(1, 1, 2, 5), el(2, 2, 2, 5)));

        int k = 3;
        long maxReg = 6;
        MiningResult prior = new IrhuspMinerStatic(sd, k, maxReg).mineFull();
        RuleSet priorRules = new IrhuspRuleMiner(sd).generate(prior);

        MiningResult updated = new IrhuspMinerIncremental(sd, grown, k, maxReg).mine(prior);
        IrhuspRuleIncremental incremental = new IrhuspRuleIncremental(sd, grown);
        RuleSet updatedRules = incremental.update(priorRules, updated);

        assertTrue(incremental.counters().ldbSequencesAlreadyContainingConsequent() > 0,
                "the scenario must actually contain an extended sequence that already had the "
                        + "consequent, otherwise the two formulas cannot be told apart; counters were "
                        + incremental.counters());

        // Independently recompute what the naive formula would have produced, and require
        // that it differs somewhere -- otherwise this scenario would not discriminate.
        LdbPartition partition = LdbPartition.compute(sd, grown);
        int disagreements = 0;
        for (Map.Entry<RuleId, SequentialRule> entry : updatedRules.asMap().entrySet()) {
            SequentialRule previous = priorRules.get(entry.getKey());
            if (previous == null) {
                continue;
            }
            Pattern consequent = entry.getValue().consequent();
            int naiveAddition = 0;
            for (String customerId : partition.ldbCustomers()) {
                if (SequenceUtility.occursIn(consequent, grown.get(customerId))) {
                    naiveAddition++;
                }
            }
            int naiveTotal = previous.occConsequent() + naiveAddition;
            if (naiveTotal != entry.getValue().occConsequent()) {
                disagreements++;
            }
        }
        assertTrue(disagreements > 0,
                "the naive and the implemented consequent counts must differ on this scenario, "
                        + "otherwise the scenario does not test the difference");

        assertSameRuleSet(fromScratch(grown, k, maxReg), updatedRules, "double counting scenario");
    }

    // ===== Random data =====

    private static SequenceDatabase randomDb(Random random, int customers, int maxItem) {
        Map<String, QSequence> m = new LinkedHashMap<>();
        for (int c = 1; c <= customers; c++) {
            int elementCount = 1 + random.nextInt(3);
            List<Element> elements = new ArrayList<>();
            for (int e = 0; e < elementCount; e++) {
                elements.add(randomElement(random, e + 1, maxItem));
            }
            m.put("c" + c, new QSequence("c" + c, elements));
        }
        return new SequenceDatabase(m);
    }

    private static SequenceDatabase randomGrow(Random random, SequenceDatabase db, int maxItem) {
        Map<String, QSequence> m = new LinkedHashMap<>(db.asMap());
        List<String> customerIds = new ArrayList<>(m.keySet());
        int toGrow = 1 + random.nextInt(customerIds.size());
        for (int i = 0; i < toGrow; i++) {
            String customerId = customerIds.get(random.nextInt(customerIds.size()));
            QSequence old = m.get(customerId);
            long nextTimestamp = old.lastTimestamp() + 1;
            List<Element> merged = new ArrayList<>(old.getElements());
            // maxItem + 2 lets an item appear for the very first time through growth.
            merged.add(randomElement(random, nextTimestamp, maxItem + 2));
            m.put(customerId, new QSequence(customerId, merged));
        }
        if (random.nextBoolean()) {
            int newId = customerIds.size() + 1;
            int elementCount = 1 + random.nextInt(2);
            List<Element> elements = new ArrayList<>();
            for (int e = 0; e < elementCount; e++) {
                elements.add(randomElement(random, e + 1, maxItem + 2));
            }
            m.put("c" + newId, new QSequence("c" + newId, elements));
        }
        return new SequenceDatabase(m);
    }

    private static Element randomElement(Random random, long timestamp, int maxItem) {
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
        return el(timestamp, arr);
    }

    // ===== Comparison =====

    private static RuleSet fromScratch(SequenceDatabase db, int k, long maxReg) {
        MiningResult mining = new IrhuspMinerStatic(db, k, maxReg).mineFull();
        return new IrhuspRuleMiner(db).generate(mining);
    }

    /** Returns how many rules were compared, so a caller can refuse an empty comparison. */
    private static int assertIncrementalMatchesFromScratch(SequenceDatabase sd,
                                                           SequenceDatabase grown,
                                                           int k, long maxReg) {
        MiningResult prior = new IrhuspMinerStatic(sd, k, maxReg).mineFull();
        RuleSet priorRules = new IrhuspRuleMiner(sd).generate(prior);
        MiningResult updated = new IrhuspMinerIncremental(sd, grown, k, maxReg).mine(prior);
        RuleSet updatedRules = new IrhuspRuleIncremental(sd, grown).update(priorRules, updated);
        return assertSameRuleSet(fromScratch(grown, k, maxReg), updatedRules,
                "k=" + k + ", maxReg=" + maxReg);
    }

    private static int assertSameRuleSet(RuleSet expected, RuleSet actual, String context) {
        assertEquals(expected.databaseSize(), actual.databaseSize(), context + ": database size");
        assertEquals(new ArrayList<>(expected.asMap().keySet()), new ArrayList<>(actual.asMap().keySet()),
                context + ": the same rules in the same order");
        for (Map.Entry<RuleId, SequentialRule> entry : expected.asMap().entrySet()) {
            SequentialRule want = entry.getValue();
            SequentialRule got = actual.get(entry.getKey());
            String where = context + ", rule " + entry.getKey();
            assertEquals(want.occSource(), got.occSource(), where + ": |Occ(t)|");
            assertEquals(want.occAntecedent(), got.occAntecedent(), where + ": |Occ(X)|");
            assertEquals(want.occConsequent(), got.occConsequent(), where + ": |Occ(Y)|");
            assertEquals(want.sourceRegularity(), got.sourceRegularity(), where + ": regularity");
            assertExactly(want.utility(), got.utility(), where + ": utility");
            assertExactly(want.support(), got.support(), where + ": support");
            assertExactly(want.confidence(), got.confidence(), where + ": confidence");
            assertExactly(want.lift(), got.lift(), where + ": lift");
            assertExactly(want.conviction(), got.conviction(), where + ": conviction");
            assertExactly(want.allConfidence(), got.allConfidence(), where + ": all-confidence");
            assertExactly(want.kulczynski(), got.kulczynski(), where + ": Kulczynski");
        }
        return expected.size();
    }

    /**
     * Exact comparison, no tolerance: the two sides run the same formulas over
     * the same integers, so any difference at all means a count diverged.
     * Double.compare also makes undefined equal to undefined and infinity
     * equal to infinity, both of which occur among these measures.
     */
    private static void assertExactly(double expected, double actual, String message) {
        assertEquals(0, Double.compare(expected, actual),
                message + ": expected " + expected + " but was " + actual);
    }
}

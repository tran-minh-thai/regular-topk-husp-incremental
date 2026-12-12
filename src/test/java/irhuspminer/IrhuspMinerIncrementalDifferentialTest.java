// SPDX-License-Identifier: MIT
package irhuspminer;

import irhuspminer.utility.Pattern;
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

/**
 * Checks incremental mining against the criterion that defines it: updating
 * from one database version to the grown one must produce EXACTLY the top-k
 * set that mining the grown database from scratch produces.
 *
 * Each scenario reaches a different part of the argument the incremental
 * algorithm rests on:
 *
 * <ul>
 *   <li>extending existing customer sequences only;</li>
 *   <li>adding a customer that did not exist before;</li>
 *   <li>an item appearing for the very first time through the update, which
 *       exercises discovering new candidates at the root;</li>
 *   <li>SEVERAL growth rounds in a row, each starting from the PREVIOUS
 *       incremental result rather than from a fresh clean one. This is the
 *       scenario that found a real bug during development: the admission
 *       threshold of the current round and the pruning floor known in advance
 *       were treated as one quantity, and a legitimate pattern was dropped
 *       from the top-k merely because its utility fell below the PREVIOUS
 *       round's threshold. A single round would not have shown it;</li>
 *   <li>a randomised sweep over mixed growth shapes.</li>
 * </ul>
 */
class IrhuspMinerIncrementalDifferentialTest {

    private static Element el(long ts, int... itemIdQtyProfit) {
        List<ItemUtility> items = new ArrayList<>();
        for (int i = 0; i < itemIdQtyProfit.length; i += 3) {
            items.add(new ItemUtility(itemIdQtyProfit[i], itemIdQtyProfit[i + 1], itemIdQtyProfit[i + 2]));
        }
        return new Element(ts, items);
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

    private static SequenceDatabase addCustomer(SequenceDatabase db, String customerId, List<Element> elements) {
        Map<String, QSequence> m = new LinkedHashMap<>(db.asMap());
        m.put(customerId, new QSequence(customerId, elements));
        return new SequenceDatabase(m);
    }

    @Test
    void incrementalMatchesFromScratch_basicGrowth() {
        SequenceDatabase sd = baseDb();
        SequenceDatabase sdPrime = sd;
        sdPrime = append(sdPrime, "c1", el(3, 3, 2, 4));
        sdPrime = append(sdPrime, "c3", el(2, 1, 3, 2, 2, 1, 5));
        sdPrime = append(sdPrime, "c5", el(3, 2, 1, 6));

        for (int k = 1; k <= 5; k++) {
            for (long maxReg = 2; maxReg <= 6; maxReg++) {
                assertIncrementalMatchesFromScratch(sd, sdPrime, k, maxReg);
            }
        }
    }

    @Test
    void incrementalMatchesFromScratch_newCustomer() {
        SequenceDatabase sd = baseDb();
        SequenceDatabase sdPrime = addCustomer(sd, "c7",
                Arrays.asList(el(1, 1, 4, 5, 2, 2, 3), el(2, 3, 3, 4)));
        sdPrime = append(sdPrime, "c2", el(2, 2, 5, 2));

        for (int k = 1; k <= 4; k++) {
            for (long maxReg = 2; maxReg <= 5; maxReg++) {
                assertIncrementalMatchesFromScratch(sd, sdPrime, k, maxReg);
            }
        }
    }

    @Test
    void incrementalMatchesFromScratch_newItem() {
        SequenceDatabase sd = baseDb();
        // Item 9 occurs nowhere in the starting database; the update introduces it.
        SequenceDatabase sdPrime = append(sd, "c2", el(2, 9, 2, 7));
        sdPrime = append(sdPrime, "c4", el(3, 9, 1, 6, 1, 1, 2));
        sdPrime = addCustomer(sdPrime, "c8", Arrays.asList(el(1, 9, 2, 5), el(2, 1, 3, 4)));

        for (int k = 1; k <= 4; k++) {
            for (long maxReg = 2; maxReg <= 6; maxReg++) {
                assertIncrementalMatchesFromScratch(sd, sdPrime, k, maxReg);
            }
        }
    }

    @Test
    void incrementalMatchesFromScratch_chainedRounds() {
        Random rnd = new Random(777);
        SequenceDatabase sd0 = randomDb(rnd, 5, 4);
        SequenceDatabase sd1 = randomGrow(rnd, sd0, 4);
        SequenceDatabase sd2 = randomGrow(rnd, sd1, 4);
        SequenceDatabase sd3 = randomGrow(rnd, sd2, 4);

        for (int k = 1; k <= 3; k++) {
            for (long maxReg = 2; maxReg <= 5; maxReg++) {
                MiningResult r0 = new IrhuspMinerStatic(sd0, k, maxReg).mineFull();
                MiningResult r1 = new IrhuspMinerIncremental(sd0, sd1, k, maxReg).mine(r0);
                MiningResult r2 = new IrhuspMinerIncremental(sd1, sd2, k, maxReg).mine(r1);
                MiningResult r3 = new IrhuspMinerIncremental(sd2, sd3, k, maxReg).mine(r2);

                assertSameTopK(r1, new IrhuspMinerStatic(sd1, k, maxReg).mineFull());
                assertSameTopK(r2, new IrhuspMinerStatic(sd2, k, maxReg).mineFull());
                assertSameTopK(r3, new IrhuspMinerStatic(sd3, k, maxReg).mineFull());
            }
        }
    }

    @Test
    void incrementalMatchesFromScratch_randomizedSweep() {
        Random rnd = new Random(1234);
        for (int trial = 0; trial < 25; trial++) {
            SequenceDatabase sd = randomDb(rnd, 6, 4);
            SequenceDatabase sdPrime = randomGrow(rnd, sd, 4);
            int k = 1 + rnd.nextInt(4);
            long maxReg = 2 + rnd.nextInt(5);
            assertIncrementalMatchesFromScratch(sd, sdPrime, k, maxReg);
        }
    }

    // ===== Random data =====

    private static SequenceDatabase randomDb(Random rnd, int customers, int maxItem) {
        Map<String, QSequence> m = new LinkedHashMap<>();
        for (int c = 1; c <= customers; c++) {
            int numElements = 1 + rnd.nextInt(3);
            List<Element> elements = new ArrayList<>();
            for (int e = 0; e < numElements; e++) {
                elements.add(randomElement(rnd, e + 1, maxItem));
            }
            m.put("c" + c, new QSequence("c" + c, elements));
        }
        return new SequenceDatabase(m);
    }

    private static SequenceDatabase randomGrow(Random rnd, SequenceDatabase db, int maxItem) {
        Map<String, QSequence> m = new LinkedHashMap<>(db.asMap());
        List<String> customerIds = new ArrayList<>(m.keySet());
        int numToGrow = 1 + rnd.nextInt(customerIds.size());
        for (int i = 0; i < numToGrow; i++) {
            String cid = customerIds.get(rnd.nextInt(customerIds.size()));
            QSequence old = m.get(cid);
            long nextTs = old.lastTimestamp() + 1;
            List<Element> merged = new ArrayList<>(old.getElements());
            // maxItem + 2 lets an item appear for the very first time through growth.
            merged.add(randomElement(rnd, nextTs, maxItem + 2));
            m.put(cid, new QSequence(cid, merged));
        }
        if (rnd.nextBoolean()) {
            int newId = customerIds.size() + 1;
            int numElements = 1 + rnd.nextInt(2);
            List<Element> elements = new ArrayList<>();
            for (int e = 0; e < numElements; e++) {
                elements.add(randomElement(rnd, e + 1, maxItem + 2));
            }
            m.put("c" + newId, new QSequence("c" + newId, elements));
        }
        return new SequenceDatabase(m);
    }

    private static Element randomElement(Random rnd, long ts, int maxItem) {
        int numItems = 1 + rnd.nextInt(2);
        Set<Integer> used = new HashSet<>();
        List<Integer> spec = new ArrayList<>();
        for (int i = 0; i < numItems; i++) {
            int item;
            do {
                item = 1 + rnd.nextInt(maxItem);
            } while (!used.add(item));
            spec.add(item);
            spec.add(1 + rnd.nextInt(3));
            spec.add(1 + rnd.nextInt(5));
        }
        int[] arr = new int[spec.size()];
        for (int i = 0; i < arr.length; i++) arr[i] = spec.get(i);
        return el(ts, arr);
    }

    // ===== The comparison itself =====

    private static void assertIncrementalMatchesFromScratch(SequenceDatabase sd, SequenceDatabase sdPrime,
                                                              int k, long maxReg) {
        MiningResult prior = new IrhuspMinerStatic(sd, k, maxReg).mineFull();
        MiningResult incremental = new IrhuspMinerIncremental(sd, sdPrime, k, maxReg).mine(prior);
        MiningResult fromScratch = new IrhuspMinerStatic(sdPrime, k, maxReg).mineFull();
        assertSameTopK(incremental, fromScratch);
    }

    private static void assertSameTopK(MiningResult a, MiningResult b) {
        Set<Pattern> pa = new HashSet<>();
        for (CandidateNode c : a.getTopK()) pa.add(c.getPattern());
        Set<Pattern> pb = new HashSet<>();
        for (CandidateNode c : b.getTopK()) pb.add(c.getPattern());
        assertEquals(pb, pa, "the incremental top-k must match mining from scratch exactly");

        double aMinU = a.getTopK().isEmpty() ? -1 : a.getTopK().get(a.getTopK().size() - 1).getUSD();
        double bMinU = b.getTopK().isEmpty() ? -1 : b.getTopK().get(b.getTopK().size() - 1).getUSD();
        assertEquals(bMinU, aMinU, 1e-9, "the lowest utility inside the top-k must match");
    }
}

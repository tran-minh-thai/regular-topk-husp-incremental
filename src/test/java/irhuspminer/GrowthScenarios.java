// SPDX-License-Identifier: MIT
package irhuspminer;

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

/**
 * Random databases and random append-only growth, under three growth
 * protocols. The protocol matters for regularity, not for utility:
 *
 * <ul>
 *   <li>EXTEND_ONLY appends events to existing customers. The number of
 *       sequences n does not change, so no trailing gap widens and the top-k
 *       threshold cannot drop.</li>
 *   <li>NEW_CUSTOMERS_ONLY appends whole new sequences. n grows while an old
 *       pattern may gain nothing, so its trailing gap widens and it can lose
 *       regularity: this is the protocol under which the top-k threshold can
 *       fall between two rounds.</li>
 *   <li>MIXED does both in the same round.</li>
 * </ul>
 */
final class GrowthScenarios {

    enum Protocol { EXTEND_ONLY, NEW_CUSTOMERS_ONLY, MIXED }

    private GrowthScenarios() {
    }

    static Element element(long ts, int... itemIdQtyProfit) {
        List<ItemUtility> items = new ArrayList<>();
        for (int i = 0; i < itemIdQtyProfit.length; i += 3) {
            items.add(new ItemUtility(itemIdQtyProfit[i], itemIdQtyProfit[i + 1], itemIdQtyProfit[i + 2]));
        }
        return new Element(ts, items);
    }

    static Element randomElement(Random rnd, long ts, int maxItem) {
        int numItems = 1 + rnd.nextInt(2);
        Set<Integer> used = new HashSet<>();
        int[] spec = new int[numItems * 3];
        for (int i = 0; i < numItems; i++) {
            int item;
            do {
                item = 1 + rnd.nextInt(maxItem);
            } while (!used.add(item));
            spec[3 * i] = item;
            spec[3 * i + 1] = 1 + rnd.nextInt(3);
            spec[3 * i + 2] = 1 + rnd.nextInt(5);
        }
        return element(ts, spec);
    }

    static SequenceDatabase randomDatabase(Random rnd, int customers, int maxItem) {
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

    /** One growth round. Item ids up to maxItem + 1, so an item can appear for the first time. */
    static SequenceDatabase grow(Random rnd, SequenceDatabase db, int maxItem, Protocol protocol) {
        Map<String, QSequence> m = new LinkedHashMap<>(db.asMap());
        List<String> ids = new ArrayList<>(m.keySet());
        if (protocol != Protocol.NEW_CUSTOMERS_ONLY) {
            int extended = 1 + rnd.nextInt(Math.max(1, ids.size() / 2));
            for (int i = 0; i < extended; i++) {
                String cid = ids.get(rnd.nextInt(ids.size()));
                QSequence old = m.get(cid);
                List<Element> merged = new ArrayList<>(old.getElements());
                merged.add(randomElement(rnd, old.lastTimestamp() + 1, maxItem + 1));
                m.put(cid, new QSequence(cid, merged));
            }
        }
        if (protocol != Protocol.EXTEND_ONLY) {
            int added = 1 + rnd.nextInt(3);
            for (int a = 0; a < added; a++) {
                String cid = "c" + (m.size() + 1);
                int numElements = 1 + rnd.nextInt(2);
                List<Element> elements = new ArrayList<>();
                for (int e = 0; e < numElements; e++) {
                    elements.add(randomElement(rnd, e + 1, maxItem + 1));
                }
                m.put(cid, new QSequence(cid, elements));
            }
        }
        return new SequenceDatabase(m);
    }

    /**
     * One round of one to four new customers whose unit profits are drawn from 1 .. maxProfit; a chain raises
     * maxProfit round after round, so a pattern first seen in a batch can outrank the patterns already held and
     * the threshold rises while step C reads candidates. That is what makes the per-candidate path of the cost
     * selector cut a candidate it first left for reading; the stationary generator above, with profits up to 5,
     * met it in none of 32 000 rounds.
     */
    static SequenceDatabase growWithRisingProfits(Random rnd, SequenceDatabase db, int maxItem, int maxProfit) {
        Map<String, QSequence> m = new LinkedHashMap<>(db.asMap());
        int added = 1 + rnd.nextInt(4);
        for (int a = 0; a < added; a++) {
            String cid = "c" + (m.size() + 1);
            int numElements = 1 + rnd.nextInt(3);
            List<Element> elements = new ArrayList<>();
            for (int e = 0; e < numElements; e++) {
                int n = 1 + rnd.nextInt(3);
                int[] spec = new int[3 * n];
                Set<Integer> used = new HashSet<>();
                for (int i = 0; i < n; i++) {
                    int item;
                    do {
                        item = 1 + rnd.nextInt(maxItem);
                    } while (!used.add(item));
                    spec[3 * i] = item;
                    spec[3 * i + 1] = 1;
                    spec[3 * i + 2] = 1 + rnd.nextInt(maxProfit);
                }
                elements.add(element(e + 1, spec));
            }
            m.put(cid, new QSequence(cid, elements));
        }
        return new SequenceDatabase(m);
    }

    /**
     * One round of new customers whose items DRIFT: this round's items are
     * drawn from ids 1 + shift .. maxItem + shift. Items bought early stop
     * appearing, so patterns built from them gain nothing while sequences keep
     * being appended, and eventually lose regularity. A stationary generator
     * never produces that, and the top-k threshold then almost never falls:
     * measured over 2 000 rounds of 100-round chains with regularity
     * thresholds of 20 to 59, it never did.
     */
    static SequenceDatabase growWithDrift(Random rnd, SequenceDatabase db, int maxItem, int shift) {
        Map<String, QSequence> m = new LinkedHashMap<>(db.asMap());
        int added = 1 + rnd.nextInt(3);
        for (int a = 0; a < added; a++) {
            String cid = "c" + (m.size() + 1);
            int numElements = 1 + rnd.nextInt(2);
            List<Element> elements = new ArrayList<>();
            for (int e = 0; e < numElements; e++) {
                List<ItemUtility> items = new ArrayList<>();
                for (ItemUtility it : randomElement(rnd, e + 1, maxItem).getItems()) {
                    items.add(new ItemUtility(it.getItemId() + shift, it.getQuantity(), it.getUnitProfit()));
                }
                elements.add(new Element(e + 1, items));
            }
            m.put(cid, new QSequence(cid, elements));
        }
        return new SequenceDatabase(m);
    }
}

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
}

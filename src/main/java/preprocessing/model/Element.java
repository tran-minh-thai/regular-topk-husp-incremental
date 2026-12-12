// SPDX-License-Identifier: MIT
package preprocessing.model;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * One element of a q-sequence: the items one customer bought at one point in
 * time, that is, an itemset carrying a timestamp. Elements ordered by time
 * are what make up a customer's sequence.
 *
 * Several raw transaction lines for the same customer at the same timestamp
 * are MERGED into a single element; two elements never share a timestamp.
 * That is not a cosmetic choice: occurrences are counted per element, so
 * leaving duplicates would inflate occurrence counts and corrupt regularity,
 * which is defined on the gaps between occurrences.
 */
public final class Element implements Comparable<Element> {

    private final long timestamp;
    private final List<ItemUtility> items;

    public Element(long timestamp, List<ItemUtility> items) {
        if (items == null || items.isEmpty()) {
            throw new IllegalArgumentException("an element must not be empty, timestamp=" + timestamp);
        }
        this.timestamp = timestamp;
        this.items = Collections.unmodifiableList(new ArrayList<>(items));
    }

    public long getTimestamp() {
        return timestamp;
    }

    public List<ItemUtility> getItems() {
        return items;
    }

    /** Utility of the element: the sum over the items it contains. */
    public double getUtility() {
        double sum = 0.0;
        for (ItemUtility it : items) {
            sum += it.getUtility();
        }
        return sum;
    }

    public boolean containsItem(int itemId) {
        for (ItemUtility it : items) {
            if (it.getItemId() == itemId) return true;
        }
        return false;
    }

    @Override
    public int compareTo(Element o) {
        return Long.compare(this.timestamp, o.timestamp);
    }

    @Override
    public String toString() {
        return "t=" + timestamp + items;
    }
}

// SPDX-License-Identifier: MIT
package irhuspminer.regularity;

import java.util.TreeMap;

/**
 * The multiset of INTERIOR periods of one pattern: the gaps between two
 * consecutive occurrences of it, excluding the two boundary gaps. Backed by a
 * TreeMap counting how many times each gap value occurs, so inserting,
 * removing and reading the maximum all cost O(log m).
 *
 * The two boundary gaps are deliberately NOT kept here. The right boundary
 * depends on the CURRENT total number of sequences, a quantity that changes
 * for every pattern at once whenever the database grows; storing it per
 * pattern would mean touching every pattern on every growth round. It is
 * therefore computed on demand by the regularity tracker instead.
 */
public final class PeriodMultiset {

    private final TreeMap<Long, Integer> counts = new TreeMap<>();

    public void add(long period) {
        counts.merge(period, 1, Integer::sum);
    }

    public void remove(long period) {
        Integer c = counts.get(period);
        if (c == null || c <= 0) {
            throw new IllegalStateException("period " + period + " is not in the multiset");
        }
        if (c == 1) {
            counts.remove(period);
        } else {
            counts.put(period, c - 1);
        }
    }

    /** The largest inner period, or 0 when the multiset is empty (no inner period at all). */
    public long max() {
        return counts.isEmpty() ? 0L : counts.lastKey();
    }

    public boolean isEmpty() {
        return counts.isEmpty();
    }

    @Override
    public String toString() {
        return counts.toString();
    }
}

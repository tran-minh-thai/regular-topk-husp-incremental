// SPDX-License-Identifier: MIT
package irhuspminer.regularity;

import java.util.TreeSet;

/**
 * The occurrence set of one pattern: the 1-based positions, in database
 * insertion order, of the sequences the pattern has been confirmed to occur
 * in. Backed by a balanced search tree, so inserting and finding the
 * neighbours of a position both cost O(log m) in the number of occurrences.
 *
 * It deliberately does NOT compute regularity. Regularity also needs the
 * current database size, which is global and not stored here; keeping the two
 * apart is what lets this structure stay untouched while the database grows.
 * See {@link RegularityTracker}.
 */
public final class OccurrenceIndex {

    private final TreeSet<Integer> indices = new TreeSet<>();

    public boolean isEmpty() {
        return indices.isEmpty();
    }

    public int size() {
        return indices.size();
    }

    public boolean contains(int index) {
        return indices.contains(index);
    }

    public int first() {
        if (indices.isEmpty()) {
            throw new IllegalStateException("the occurrence set is empty, there is no first position");
        }
        return indices.first();
    }

    public int last() {
        if (indices.isEmpty()) {
            throw new IllegalStateException("the occurrence set is empty, there is no last position");
        }
        return indices.last();
    }

    /** The greatest stored position strictly below index, or null if there is none. */
    public Integer lower(int index) {
        return indices.lower(index);
    }

    /** The smallest stored position strictly above index, or null if there is none. */
    public Integer higher(int index) {
        return indices.higher(index);
    }

    /**
     * Adds a position. The position must not already be present: inserting a
     * duplicate would mean the same sequence was scanned twice, which would
     * corrupt the gap bookkeeping silently, so it is rejected rather than
     * absorbed.
     */
    void add(int index) {
        if (!indices.add(index)) {
            throw new IllegalStateException("position " + index + " is already in the occurrence set");
        }
    }

    @Override
    public String toString() {
        return indices.toString();
    }
}

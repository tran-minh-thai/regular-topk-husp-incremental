// SPDX-License-Identifier: MIT
package irhuspminer.regularity;

/**
 * Holds the occurrence set of ONE pattern together with the three summaries
 * regularity is read from -- its first occurrence, its last occurrence, and
 * the largest interior gap -- and computes regularity on demand:
 *
 * <pre>
 *   regularity = max( largest interior gap,
 *                     first occurrence,
 *                     current database size + 1 - last occurrence )
 * </pre>
 *
 * The value is NEVER cached in a field. It has to be recomputed on every read
 * because its third term depends on the current database size: a pattern can
 * become less regular purely because the database grew past it, without
 * gaining or losing a single occurrence. A frozen value would keep reporting
 * the regularity the pattern had when it was last touched, which is precisely
 * the case a growth round does not visit.
 */
public final class RegularityTracker {

    private final OccurrenceIndex occ = new OccurrenceIndex();
    private final PeriodMultiset interiorPeriods = new PeriodMultiset();
    private Integer first;
    private Integer last;

    public OccurrenceIndex occurrences() {
        return occ;
    }

    public boolean hasAnyOccurrence() {
        return !occ.isEmpty();
    }

    /**
     * Records that the pattern occurs in the sequence at the given 1-based
     * position, in database insertion order, maintaining the first, last and
     * interior-gap summaries in O(log m). The position must be new: calling
     * twice with the same one means a sequence was scanned twice, which is a
     * caller bug, not something to absorb.
     */
    public void insertOccurrence(int index) {
        if (occ.contains(index)) {
            throw new IllegalStateException("an occurrence at position " + index + " was already recorded");
        }
        if (occ.isEmpty()) {
            first = index;
            last = index;
        } else if (index > last) {
            interiorPeriods.add((long) index - last);
            last = index;
        } else if (index < first) {
            interiorPeriods.add((long) first - index);
            first = index;
        } else {
            // Inserting between two existing occurrences: both neighbours exist.
            Integer lower = occ.lower(index);
            Integer higher = occ.higher(index);
            if (lower == null || higher == null) {
                // Unreachable while first <= index <= last and index is new, but kept so
                // that a broken caller fails here instead of corrupting the gap counts.
                throw new IllegalStateException(
                        "no valid neighbours found for position " + index);
            }
            interiorPeriods.remove((long) higher - lower);
            interiorPeriods.add((long) index - lower);
            interiorPeriods.add((long) higher - index);
        }
        occ.add(index);
    }

    /**
     * Regularity, recomputed at the moment of the call against the CURRENT
     * database size, not against the size at the time of the last occurrence.
     * Undefined, and rejected, for a pattern with no occurrence at all.
     */
    public long reg(GlobalDatabaseSize dbSize) {
        if (occ.isEmpty()) {
            throw new IllegalStateException("regularity is undefined for a pattern with no occurrence");
        }
        long n = dbSize.get();
        long leftBoundary = first; // the gap from the start of the database
        long rightBoundary = (n + 1) - last;
        long interiorMax = interiorPeriods.max();
        return Math.max(interiorMax, Math.max(leftBoundary, rightBoundary));
    }

    @Override
    public String toString() {
        return "RegularityTracker{Occ=" + occ + ", first=" + first + ", last=" + last
                + ", IntMax=" + interiorPeriods + "}";
    }
}

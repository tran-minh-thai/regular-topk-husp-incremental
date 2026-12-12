// SPDX-License-Identifier: MIT
package irhuspminer.fastcore;

import java.util.Arrays;

/**
 * The 1-based positions, in database order, of the sequences a pattern (or an
 * item) occurs in, kept sorted in a primitive array, together with the
 * summaries its regularity is read from:
 *
 * <pre>
 *   regularity = max( largest interior gap, first position, n + 1 - last position )
 * </pre>
 *
 * which is the largest gap between consecutive points of {0} u positions u
 * {n + 1}. The value depends on the current number of sequences n, so it is
 * computed on every read and never stored.
 *
 * Positions can be inserted anywhere, not only at the end: an extended
 * sequence in the middle of the database can start to hold the pattern. The
 * largest interior gap is kept with the number of gaps equal to it; inserting
 * between two neighbours removes their gap, and only when the last gap equal
 * to the maximum is removed is the maximum recomputed by a scan.
 */
final class OccurrenceList {

    private int[] positions = new int[4];
    private int size;
    private long maxInterior;
    private int countOfMax;

    int size() {
        return size;
    }

    boolean isEmpty() {
        return size == 0;
    }

    int get(int i) {
        return positions[i];
    }

    int first() {
        return positions[0];
    }

    int last() {
        return positions[size - 1];
    }

    boolean contains(int position) {
        return Arrays.binarySearch(positions, 0, size, position) >= 0;
    }

    /** Inserts a new position; inserting one already present is a caller bug and is refused. */
    void insert(int position) {
        if (position <= 0) {
            throw new IllegalArgumentException("positions are 1-based, got " + position);
        }
        int at = Arrays.binarySearch(positions, 0, size, position);
        if (at >= 0) {
            throw new IllegalStateException("position " + position + " is already recorded");
        }
        at = -at - 1;
        if (size == positions.length) {
            positions = Arrays.copyOf(positions, size * 2);
        }
        boolean rescan = false;
        if (size > 0) {
            if (at == size) {
                addGap((long) position - positions[size - 1]);
            } else if (at == 0) {
                addGap((long) positions[0] - position);
            } else {
                rescan = removeGap((long) positions[at] - positions[at - 1]);
                addGap((long) position - positions[at - 1]);
                addGap((long) positions[at] - position);
            }
        }
        System.arraycopy(positions, at, positions, at + 1, size - at);
        positions[at] = position;
        size++;
        if (rescan) {
            recomputeMax();
        }
    }

    /** Appends a position larger than every one held; cheaper than insert when the order is known. */
    void append(int position) {
        if (size > 0 && position <= positions[size - 1]) {
            throw new IllegalArgumentException("append needs a position after " + positions[size - 1] + ", got " + position);
        }
        if (size == positions.length) {
            positions = Arrays.copyOf(positions, size * 2);
        }
        if (size > 0) {
            addGap((long) position - positions[size - 1]);
        }
        positions[size++] = position;
    }

    private void addGap(long gap) {
        if (gap > maxInterior) {
            maxInterior = gap;
            countOfMax = 1;
        } else if (gap == maxInterior) {
            countOfMax++;
        }
    }

    /** Returns true when the maximum must be recomputed. */
    private boolean removeGap(long gap) {
        if (gap == maxInterior) {
            countOfMax--;
            return countOfMax == 0;
        }
        return false;
    }

    private void recomputeMax() {
        maxInterior = 0;
        countOfMax = 0;
        for (int i = 1; i < size; i++) {
            addGap((long) positions[i] - positions[i - 1]);
        }
    }

    long maxInterior() {
        return maxInterior;
    }

    /** Regularity against n sequences; undefined, and refused, when there is no position. */
    long reg(int n) {
        if (size == 0) {
            throw new IllegalStateException("regularity is undefined without an occurrence");
        }
        return Math.max(maxInterior, Math.max(positions[0], (long) n + 1 - positions[size - 1]));
    }

    int[] toArray() {
        return Arrays.copyOf(positions, size);
    }

    @Override
    public String toString() {
        return Arrays.toString(toArray());
    }
}

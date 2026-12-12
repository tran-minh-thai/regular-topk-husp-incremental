// SPDX-License-Identifier: MIT
package irhuspminer.fastcore;

import java.util.Arrays;

/**
 * A set of non-negative ints in one primitive array: open addressing with
 * linear probing, -1 marking an empty slot, the table doubled when half full.
 * No value is ever boxed, so a lookup allocates nothing. Only add and
 * contains are needed (the irregularity memo never forgets an entry).
 */
final class IntHashSet {

    private static final int EMPTY = -1;

    private int[] slots = new int[8];
    private int size;

    IntHashSet() {
        Arrays.fill(slots, EMPTY);
    }

    private static int slot(int value, int mask) {
        int h = value * 0x9E3779B9;
        return (h ^ (h >>> 16)) & mask;
    }

    boolean contains(int value) {
        if (value < 0) {
            return false; // never added, and -1 is the empty marker
        }
        int mask = slots.length - 1;
        for (int i = slot(value, mask); ; i = (i + 1) & mask) {
            int s = slots[i];
            if (s == value) {
                return true;
            }
            if (s == EMPTY) {
                return false;
            }
        }
    }

    /** Adds a value (non-negative); returns whether it was absent. */
    boolean add(int value) {
        if (value < 0) {
            throw new IllegalArgumentException("negative value " + value);
        }
        if (2 * (size + 1) > slots.length) {
            grow();
        }
        int mask = slots.length - 1;
        for (int i = slot(value, mask); ; i = (i + 1) & mask) {
            int s = slots[i];
            if (s == value) {
                return false;
            }
            if (s == EMPTY) {
                slots[i] = value;
                size++;
                return true;
            }
        }
    }

    int size() {
        return size;
    }

    private void grow() {
        int[] old = slots;
        slots = new int[old.length * 2];
        Arrays.fill(slots, EMPTY);
        int mask = slots.length - 1;
        for (int v : old) {
            if (v != EMPTY) {
                int i = slot(v, mask);
                while (slots[i] != EMPTY) {
                    i = (i + 1) & mask;
                }
                slots[i] = v;
            }
        }
    }
}

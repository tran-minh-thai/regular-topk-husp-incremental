// SPDX-License-Identifier: MIT
package irhuspminer.fastcore;

import java.util.Arrays;

/** Open-addressing map from a non-negative long key to a long value; absent keys read as zero. */
final class LongLongMap {

    private static final long EMPTY = -1L;

    private long[] keys;
    private long[] values;
    private int size;

    LongLongMap(int capacity) {
        int c = Integer.highestOneBit(Math.max(capacity, 16) * 2 - 1);
        keys = new long[c];
        Arrays.fill(keys, EMPTY);
        values = new long[c];
    }

    int size() {
        return size;
    }

    int capacity() {
        return keys.length;
    }

    private static int hash(long key) {
        long h = key * 0x9E3779B97F4A7C15L;
        return (int) (h ^ (h >>> 32));
    }

    long get(long key) {
        int mask = keys.length - 1;
        int i = hash(key) & mask;
        while (true) {
            long k = keys[i];
            if (k == key) {
                return values[i];
            }
            if (k == EMPTY) {
                return 0L;
            }
            i = (i + 1) & mask;
        }
    }

    void add(long key, long delta) {
        if (key < 0) {
            throw new IllegalArgumentException("keys must not be negative: " + key);
        }
        int mask = keys.length - 1;
        int i = hash(key) & mask;
        while (true) {
            long k = keys[i];
            if (k == key) {
                values[i] += delta;
                return;
            }
            if (k == EMPTY) {
                keys[i] = key;
                values[i] = delta;
                size++;
                if (size * 5L > keys.length * 3L) {
                    grow();
                }
                return;
            }
            i = (i + 1) & mask;
        }
    }

    private void grow() {
        long[] oldKeys = keys;
        long[] oldValues = values;
        keys = new long[oldKeys.length << 1];
        Arrays.fill(keys, EMPTY);
        values = new long[oldKeys.length << 1];
        int mask = keys.length - 1;
        for (int j = 0; j < oldKeys.length; j++) {
            if (oldKeys[j] == EMPTY) {
                continue;
            }
            int i = hash(oldKeys[j]) & mask;
            while (keys[i] != EMPTY) {
                i = (i + 1) & mask;
            }
            keys[i] = oldKeys[j];
            values[i] = oldValues[j];
        }
    }

    static long pack(int a, int b) {
        return ((long) a << 32) | (b & 0xFFFFFFFFL);
    }
}

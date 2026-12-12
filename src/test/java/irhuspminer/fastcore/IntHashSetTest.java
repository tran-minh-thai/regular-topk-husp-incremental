// SPDX-License-Identifier: MIT
package irhuspminer.fastcore;

import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Random;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The primitive set against java.util.HashSet, on the cases where an open-addressing table goes wrong. */
class IntHashSetTest {

    @Test
    void emptySetHoldsNothingIncludingZero() {
        IntHashSet s = new IntHashSet();
        assertFalse(s.contains(0));
        assertFalse(s.contains(7));
        assertEquals(0, s.size());
    }

    @Test
    void zeroAndDuplicatesAndNegatives() {
        IntHashSet s = new IntHashSet();
        assertTrue(s.add(0));
        assertFalse(s.add(0));
        assertTrue(s.contains(0));
        assertEquals(1, s.size());
        assertThrows(IllegalArgumentException.class, () -> s.add(-1));
        assertFalse(s.contains(-1));
    }

    /** Values that collide in a small table, across several doublings, and lookups of absent neighbours. */
    @Test
    void agreesWithHashSetOnRandomAndCollidingValues() {
        long compared = 0;
        for (int trial = 0; trial < 200; trial++) {
            Random rnd = new Random(77L + trial);
            IntHashSet s = new IntHashSet();
            Set<Integer> ref = new HashSet<>();
            int range = trial % 2 == 0 ? 64 : 1_000_000;
            int stride = trial % 3 == 0 ? 8 : 1; // multiples of the table size probe the same slot
            for (int i = 0; i < 500; i++) {
                int v = rnd.nextInt(range) * stride;
                assertEquals(ref.add(v), s.add(v), "trial " + trial + " add " + v);
                int q = rnd.nextInt(range) * stride + rnd.nextInt(2);
                assertEquals(ref.contains(q), s.contains(q), "trial " + trial + " contains " + q);
                compared += 2;
            }
            assertEquals(ref.size(), s.size(), "trial " + trial);
            for (int v : ref) {
                assertTrue(s.contains(v), "trial " + trial + " lost " + v);
            }
        }
        assertTrue(compared > 0);
    }
}

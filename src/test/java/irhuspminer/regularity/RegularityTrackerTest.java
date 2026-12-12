// SPDX-License-Identifier: MIT
package irhuspminer.regularity;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Checks incremental regularity maintenance against recomputation from the
 * definition, including the case that motivates computing it on demand: a
 * pattern can become less regular purely because the database grew past it,
 * without gaining or losing an occurrence. A cached value would keep
 * reporting the old regularity there, and this test would catch it.
 */
class RegularityTrackerTest {

    /** Regularity recomputed from scratch out of the sorted occurrences and the size, per the definition. */
    private static long bruteForceReg(int[] sortedOcc, int n) {
        long max = sortedOcc[0]; // the gap from the start of the database
        max = Math.max(max, (long) (n + 1) - sortedOcc[sortedOcc.length - 1]); // and to its end
        for (int j = 0; j + 1 < sortedOcc.length; j++) {
            max = Math.max(max, sortedOcc[j + 1] - sortedOcc[j]);
        }
        return max;
    }

    @Test
    void example39_patternP_matchesFullRecomputeBeforeAndAfterMerge() {
        // A pattern occurring in sequences 1 and 3 of a four-sequence database.
        GlobalDatabaseSize dbSize = new GlobalDatabaseSize(4);
        RegularityTracker p = new RegularityTracker();
        p.insertOccurrence(1);
        p.insertOccurrence(3);
        assertEquals(2L, p.reg(dbSize), "the largest gap is 2");

        // A new customer arrives as sequence 5, and the pattern occurs there too.
        dbSize.incrementBy(1);
        p.insertOccurrence(5);
        assertEquals(2L, p.reg(dbSize), "still 2 after the growth round");
        assertEquals(bruteForceReg(new int[]{1, 3, 5}, 5), p.reg(dbSize),
                "the incrementally maintained value must equal recomputation from scratch");
    }

    @Test
    void example39_patternQ_boundaryDriftWithoutNewOccurrence() {
        // A pattern occurring only in sequence 1 of four: its regularity is 4, exactly at a limit of 4.
        GlobalDatabaseSize dbSize = new GlobalDatabaseSize(4);
        RegularityTracker q = new RegularityTracker();
        q.insertOccurrence(1);
        assertEquals(4L, q.reg(dbSize), "the gap to the end of the database is 4");

        // One more customer arrives, NOT containing the pattern: its occurrences are unchanged.
        dbSize.incrementBy(1);

        // This is the whole point of recomputing on demand. A value frozen at 4 would still say 4
        // and the pattern would wrongly survive a limit of 4; read against the current size it is 5.
        assertEquals(5L, q.reg(dbSize),
                "regularity worsens to 5, past a limit of 4, even though the pattern gained no "
                        + "occurrence -- the gap to the end of the database grew with the database");
        assertEquals(bruteForceReg(new int[]{1}, 5), q.reg(dbSize),
                "and it still equals recomputation from scratch");
    }

    @Test
    void insertOccurrence_atFront_middle_andEnd_matchBruteForce() {
        RegularityTracker r = new RegularityTracker();
        GlobalDatabaseSize dbSize = new GlobalDatabaseSize(10);

        r.insertOccurrence(5);
        assertEquals(bruteForceReg(new int[]{5}, 10), r.reg(dbSize), "the very first occurrence");

        r.insertOccurrence(8); // appended after the last
        assertEquals(bruteForceReg(new int[]{5, 8}, 10), r.reg(dbSize), "inserted at the end");

        r.insertOccurrence(2); // before the first
        assertEquals(bruteForceReg(new int[]{2, 5, 8}, 10), r.reg(dbSize), "inserted at the front");

        r.insertOccurrence(6); // splits the gap between 5 and 8
        assertEquals(bruteForceReg(new int[]{2, 5, 6, 8}, 10), r.reg(dbSize), "inserted in the middle");

        r.insertOccurrence(4); // splits the gap between 2 and 5
        assertEquals(bruteForceReg(new int[]{2, 4, 5, 6, 8}, 10), r.reg(dbSize), "inserted in the middle again");
    }

    @Test
    void insertOccurrence_rejectsDuplicateIndex() {
        RegularityTracker r = new RegularityTracker();
        r.insertOccurrence(3);
        assertThrows(IllegalStateException.class, () -> r.insertOccurrence(3),
                "recording the same position twice means a sequence was scanned twice, and must fail");
    }

    @Test
    void reg_throwsWhenNeverOccurred() {
        RegularityTracker r = new RegularityTracker();
        assertThrows(IllegalStateException.class, () -> r.reg(new GlobalDatabaseSize(10)),
                "regularity is undefined for a pattern that occurs nowhere");
    }

    @Test
    void randomizedInsertionOrders_alwaysMatchBruteForceRecompute() {
        // Randomise the INSERTION ORDER, not just the occurrence set: real incremental updates
        // confirm positions one at a time and not in increasing order, and the front, middle and
        // end insertion paths maintain the gap bookkeeping differently.
        Random rnd = new Random(42);
        for (int trial = 0; trial < 100; trial++) {
            int totalN = 5 + rnd.nextInt(60);
            int occCount = 1 + rnd.nextInt(Math.min(totalN, 15));
            TreeSet<Integer> occSet = new TreeSet<>();
            while (occSet.size() < occCount) {
                occSet.add(1 + rnd.nextInt(totalN));
            }
            List<Integer> insertOrder = new ArrayList<>(occSet);
            Collections.shuffle(insertOrder, rnd);

            RegularityTracker tracker = new RegularityTracker();
            GlobalDatabaseSize dbSize = new GlobalDatabaseSize(totalN);
            for (int idx : insertOrder) {
                tracker.insertOccurrence(idx);
            }

            int[] occArray = new int[occSet.size()];
            int i = 0;
            for (int v : occSet) occArray[i++] = v;

            assertEquals(bruteForceReg(occArray, totalN), tracker.reg(dbSize),
                    "trial " + trial + ": Occ=" + occSet + " n=" + totalN);
        }
    }
}

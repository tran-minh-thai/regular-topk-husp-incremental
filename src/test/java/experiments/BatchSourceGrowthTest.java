// SPDX-License-Identifier: MIT
package experiments;

import org.junit.jupiter.api.Test;
import preprocessing.io.TransactionRecord;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The database grows only by appending new sequences; a split that extends an earlier one is refused. */
class BatchSourceGrowthTest {

    private static TransactionRecord row(String customer, long time, int item) {
        return new TransactionRecord(customer, time, item, 1, 1);
    }

    @Test
    void newSequencesOnlyAreAccepted() {
        BatchSource s = BatchSource.ofParts(List.of(
                List.of(row("a", 1, 1), row("a", 2, 2), row("b", 1, 1)),
                List.of(row("c", 1, 2)),
                List.of(row("d", 1, 1), row("e", 1, 3))));
        assertEquals(2, s.increments());
        assertEquals(2, s.batchCustomers(0));
        assertEquals(1, s.batchCustomers(1));
        assertEquals(2, s.batchCustomers(2));
        assertEquals(5, countSequences(s));
    }

    @Test
    void anIncrementExtendingTheInitialPartIsRefused() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> BatchSource.ofParts(List.of(
                List.of(row("a", 1, 1)),
                List.of(row("b", 1, 1), row("a", 2, 2)))));
        assertTrue(e.getMessage().contains("part 1") && e.getMessage().contains("customer a"), e.getMessage());
    }

    @Test
    void anIncrementExtendingAnEarlierIncrementIsRefused() {
        // Customer c is new in part 1 and extended in part 3: the check must cover every earlier part,
        // not only the initial one or the one just before.
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> BatchSource.ofParts(List.of(
                List.of(row("a", 1, 1)),
                List.of(row("c", 1, 1)),
                List.of(row("d", 1, 1)),
                List.of(row("c", 2, 2)))));
        assertTrue(e.getMessage().contains("part 3") && e.getMessage().contains("customer c"), e.getMessage());
    }

    @Test
    void severalEventsOfOneNewCustomerInOneIncrementAreOneNewSequence() {
        BatchSource s = BatchSource.ofParts(List.of(
                List.of(row("a", 1, 1)),
                List.of(row("b", 1, 1), row("b", 2, 2), row("b", 3, 1))));
        assertEquals(1, s.batchCustomers(1));
        assertEquals(2, countSequences(s));
    }

    private static int countSequences(BatchSource s) {
        s.restart();
        int n = 0;
        for (int r = 1; r <= s.increments(); r++) {
            n = s.next().size();
        }
        return n;
    }
}

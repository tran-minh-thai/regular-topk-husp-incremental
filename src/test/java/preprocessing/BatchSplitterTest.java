// SPDX-License-Identifier: MIT
package preprocessing;

import org.junit.jupiter.api.Test;
import preprocessing.io.TransactionRecord;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class BatchSplitterTest {

    private static List<TransactionRecord> makeRecords(int n) {
        List<TransactionRecord> records = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            records.add(new TransactionRecord("c" + i, i, 1, 1, 1.0));
        }
        return records;
    }

    @Test
    void splitByPercentagesCoversAllRecordsExactlyOnce() {
        List<TransactionRecord> records = makeRecords(100);
        List<List<TransactionRecord>> batches = BatchSplitter.splitByPercentages(
                records, 0.2, 0.2, 0.2, 0.2, 0.2);

        assertEquals(5, batches.size());
        int total = 0;
        for (List<TransactionRecord> b : batches) {
            total += b.size();
            assertEquals(20, b.size());
        }
        assertEquals(100, total);
    }

    @Test
    void splitByPercentagesPreservesChronologicalOrderAcrossBatches() {
        List<TransactionRecord> records = makeRecords(10);
        List<List<TransactionRecord>> batches = BatchSplitter.splitByPercentages(records, 0.5, 0.5);

        assertEquals(5, batches.get(0).size());
        assertEquals(5, batches.get(1).size());
        assertEquals(0L, batches.get(0).get(0).getTimestamp());
        assertEquals(4L, batches.get(0).get(4).getTimestamp());
        assertEquals(5L, batches.get(1).get(0).getTimestamp());
        assertEquals(9L, batches.get(1).get(4).getTimestamp());
    }

    @Test
    void splitByPercentagesRejectsSumNotEqualOne() {
        List<TransactionRecord> records = makeRecords(10);
        assertThrows(IllegalArgumentException.class,
                () -> BatchSplitter.splitByPercentages(records, 0.5, 0.4));
    }

    @Test
    void splitByBoundariesCutsAtGivenTimestamps() {
        List<TransactionRecord> records = makeRecords(10); // timestamps 0..9
        List<List<TransactionRecord>> batches = BatchSplitter.splitByBoundaries(records, 3L, 7L);

        assertEquals(3, batches.size());
        assertEquals(3, batches.get(0).size());  // timestamps 0,1,2
        assertEquals(4, batches.get(1).size());  // timestamps 3,4,5,6
        assertEquals(3, batches.get(2).size());  // timestamps 7,8,9
    }

    @Test
    void splitByBoundariesRejectsNonIncreasing() {
        List<TransactionRecord> records = makeRecords(10);
        assertThrows(IllegalArgumentException.class,
                () -> BatchSplitter.splitByBoundaries(records, 5L, 5L));
    }
}

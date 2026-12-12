// SPDX-License-Identifier: MIT
package preprocessing;

import org.junit.jupiter.api.Test;
import preprocessing.io.TransactionRecord;
import preprocessing.model.QSequence;
import preprocessing.model.SequenceDatabase;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class SequenceBuilderTest {

    private static TransactionRecord tr(String cust, long ts, int item, int qty, double up) {
        return new TransactionRecord(cust, ts, item, qty, up);
    }

    @Test
    void buildGroupsElementsByCustomerAndTimestamp() {
        List<TransactionRecord> records = List.of(
                tr("c1", 1, 10, 2, 3.0),   // u = 6
                tr("c1", 1, 11, 1, 5.0),   // u = 5  (same timestamp, so merged into one element)
                tr("c1", 2, 10, 1, 3.0),   // u = 3
                tr("c2", 1, 20, 4, 2.5)    // u = 10
        );

        SequenceDatabase db = SequenceBuilder.build(records);

        assertEquals(2, db.size());
        QSequence c1 = db.get("c1");
        assertEquals(2, c1.length(),
                "c1 has two elements: the two items at timestamp 1 merge, timestamp 2 stays apart");
        assertEquals(2, c1.getElements().get(0).getItems().size(),
                "the first element of c1 merges the two items sharing its timestamp");
        assertEquals(14.0, c1.getUtility(), 1e-9, "utility of c1 is 6+5+3");

        QSequence c2 = db.get("c2");
        assertEquals(1, c2.length());
        assertEquals(10.0, c2.getUtility(), 1e-9);
    }

    @Test
    void duplicateItemSameCustomerSameTimestampThrows() {
        List<TransactionRecord> records = List.of(
                tr("c1", 1, 10, 2, 3.0),
                tr("c1", 1, 10, 1, 1.0) // item 10 repeated at the same timestamp
        );
        assertThrows(IllegalStateException.class, () -> SequenceBuilder.build(records));
    }

    @Test
    void mergeSequentialBatchesEqualsBuildFromScratch() {
        List<TransactionRecord> batch0 = List.of(
                tr("c1", 1, 10, 2, 3.0),
                tr("c2", 1, 20, 1, 4.0)
        );
        List<TransactionRecord> batch1 = List.of(
                tr("c1", 2, 11, 1, 2.0),   // existing customer, one more element
                tr("c3", 2, 30, 5, 1.0)    // a customer appearing for the first time
        );

        SequenceDatabase viaMerge = SequenceBuilder.merge(SequenceBuilder.build(batch0), batch1);

        List<TransactionRecord> all = new ArrayList<>(batch0);
        all.addAll(batch1);
        SequenceDatabase viaScratch = SequenceBuilder.build(all);

        assertEquals(viaScratch.size(), viaMerge.size());
        for (String customerId : viaScratch.asMap().keySet()) {
            QSequence a = viaScratch.get(customerId);
            QSequence b = viaMerge.get(customerId);
            assertNotNull(b, "customer " + customerId + " must be present in the merged database");
            assertEquals(a.length(), b.length(), "element count must match for " + customerId);
            assertEquals(a.getUtility(), b.getUtility(), 1e-9, "utility must match for " + customerId);
        }
    }

    @Test
    void mergeRejectsTimestampCollisionWithExistingElement() {
        List<TransactionRecord> batch0 = List.of(tr("c1", 1, 10, 2, 3.0));
        List<TransactionRecord> batch1 = List.of(tr("c1", 1, 99, 1, 1.0)); // collides with existing timestamp 1

        SequenceDatabase db0 = SequenceBuilder.build(batch0);
        assertThrows(IllegalStateException.class, () -> SequenceBuilder.merge(db0, batch1));
    }
}

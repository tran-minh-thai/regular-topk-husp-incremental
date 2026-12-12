// SPDX-License-Identifier: MIT
package preprocessing;

import org.junit.jupiter.api.Test;
import preprocessing.io.TransactionReader;
import preprocessing.model.SequenceDatabase;

import java.io.IOException;
import java.io.StringReader;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The comparison SplitCheck relies on: a split replayed as a growing database
 * is accepted when it gives back the whole database, and each way of getting
 * it wrong -- a lost item, a changed quantity, two customers in the other
 * order, a timestamp shifted -- is reported.
 */
class SplitCheckTest {

    private static SequenceDatabase build(String csv) throws IOException {
        return SequenceBuilder.build(TransactionReader.read(new StringReader(csv)));
    }

    private static SequenceDatabase grow(String part0, String... increments) throws IOException {
        SequenceDatabase db = build(part0);
        for (String inc : increments) {
            db = SequenceBuilder.merge(db, TransactionReader.read(new StringReader(inc)));
        }
        return db;
    }

    private static final String WHOLE = "customer_id,timestamp,item_id,quantity,unit_profit\n"
            + "S1,1,10,1,5\nS1,1,11,2,3\nS1,2,12,1,4\nS2,1,20,3,2\nS1,3,13,1,1\n";

    @Test
    void aCorrectSplitIsIdentical() throws IOException {
        assertNull(SplitCheck.firstDifference(build(WHOLE),
                grow("S1,1,10,1,5\nS1,1,11,2,3\n", "S1,2,12,1,4\nS2,1,20,3,2\n", "S1,3,13,1,1\n")));
    }

    @Test
    void eachKindOfMistakeIsReported() throws IOException {
        SequenceDatabase whole = build(WHOLE);
        String lostItem = SplitCheck.firstDifference(whole,
                grow("S1,1,10,1,5\n", "S1,2,12,1,4\nS2,1,20,3,2\n", "S1,3,13,1,1\n"));
        String quantity = SplitCheck.firstDifference(whole,
                grow("S1,1,10,1,5\nS1,1,11,9,3\n", "S1,2,12,1,4\nS2,1,20,3,2\n", "S1,3,13,1,1\n"));
        String order = SplitCheck.firstDifference(whole,
                grow("S2,1,20,3,2\n", "S1,1,10,1,5\nS1,1,11,2,3\nS1,2,12,1,4\n", "S1,3,13,1,1\n"));
        String timestamp = SplitCheck.firstDifference(whole,
                grow("S1,1,10,1,5\nS1,1,11,2,3\n", "S1,2,12,1,4\nS2,1,20,3,2\n", "S1,4,13,1,1\n"));
        assertNotNull(lostItem);
        assertTrue(quantity.contains("items"), quantity);
        assertTrue(order.contains("sequence 1"), order);
        assertTrue(timestamp.contains("timestamp"), timestamp);
        assertEquals(4, java.util.stream.Stream.of(lostItem, quantity, order, timestamp).distinct().count());
    }
}

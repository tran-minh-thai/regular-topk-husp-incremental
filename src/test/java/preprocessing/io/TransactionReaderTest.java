// SPDX-License-Identifier: MIT
package preprocessing.io;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.StringReader;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class TransactionReaderTest {

    @Test
    void readsRecordsWithHeader() throws IOException {
        String csv = "customer_id,timestamp,item_id,quantity,unit_profit\n"
                + "c1,1,10,2,3.5\n"
                + "c2,2,20,1,4.0\n";
        List<TransactionRecord> records = TransactionReader.read(new StringReader(csv));

        assertEquals(2, records.size());
        assertEquals("c1", records.get(0).getCustomerId());
        assertEquals(1L, records.get(0).getTimestamp());
        assertEquals(10, records.get(0).getItemId());
        assertEquals(2, records.get(0).getQuantity());
        assertEquals(3.5, records.get(0).getUnitProfit(), 1e-9);
    }

    @Test
    void readsRecordsWithoutHeader() throws IOException {
        String csv = "c1,1,10,2,3.5\nc2,2,20,1,4.0\n";
        List<TransactionRecord> records = TransactionReader.read(new StringReader(csv));
        assertEquals(2, records.size());
    }

    @Test
    void skipsBlankLines() throws IOException {
        String csv = "c1,1,10,2,3.5\n\nc2,2,20,1,4.0\n";
        List<TransactionRecord> records = TransactionReader.read(new StringReader(csv));
        assertEquals(2, records.size());
    }

    @Test
    void malformedRowThrowsWithLineNumber() {
        String csv = "c1,1,10,2,3.5\nc2,notanumber,20,1,4.0\n";
        IOException ex = assertThrows(IOException.class,
                () -> TransactionReader.read(new StringReader(csv)));
        assertTrue(ex.getMessage().contains("line 2"),
                "the error must name the offending line: " + ex.getMessage());
    }

    @Test
    void wrongColumnCountThrows() {
        String csv = "c1,1,10,2\n"; // one column short
        assertThrows(IOException.class, () -> TransactionReader.read(new StringReader(csv)));
    }
}

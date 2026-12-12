// SPDX-License-Identifier: MIT
package preprocessing.io;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Reads the standard CSV format (see {@link TransactionRecord}):
 *   customer_id,timestamp,item_id,quantity,unit_profit
 *
 * The first line is treated as a header and skipped only when its quantity
 * column does not parse as an integer, i.e. when it really is a column name
 * rather than data. No other format is guessed at: a dataset in a different
 * shape gets its own conversion script emitting this format (see
 * datasets/README.md), because guessing is how a column silently ends up
 * read as the wrong field.
 */
public final class TransactionReader {

    private TransactionReader() {
    }

    public static List<TransactionRecord> read(Path csvPath) throws IOException {
        try (BufferedReader br = Files.newBufferedReader(csvPath, StandardCharsets.UTF_8)) {
            return read(br);
        }
    }

    public static List<TransactionRecord> read(Reader reader) throws IOException {
        BufferedReader br = (reader instanceof BufferedReader)
                ? (BufferedReader) reader : new BufferedReader(reader);
        List<TransactionRecord> records = new ArrayList<>();
        String line;
        int lineNo = 0;
        boolean first = true;
        while ((line = br.readLine()) != null) {
            lineNo++;
            if (line.isBlank()) {
                continue;
            }
            String[] cols = line.split(",", -1);
            if (cols.length != 5) {
                throw new IOException("line " + lineNo + ": expected exactly 5 columns "
                        + "(customer_id,timestamp,item_id,quantity,unit_profit), "
                        + "found " + cols.length + ": " + line);
            }
            if (first) {
                first = false;
                if (!isInteger(cols[3].trim())) {
                    // a header line, skip it
                    continue;
                }
            }
            try {
                String customerId = cols[0].trim();
                long timestamp = Long.parseLong(cols[1].trim());
                int itemId = Integer.parseInt(cols[2].trim());
                int quantity = Integer.parseInt(cols[3].trim());
                double unitProfit = Double.parseDouble(cols[4].trim());
                records.add(new TransactionRecord(customerId, timestamp, itemId, quantity, unitProfit));
            } catch (NumberFormatException e) {
                throw new IOException("line " + lineNo + ": malformed number - " + line, e);
            }
        }
        return records;
    }

    private static boolean isInteger(String s) {
        if (s.isEmpty()) return false;
        try {
            Integer.parseInt(s);
            return true;
        } catch (NumberFormatException e) {
            return false;
        }
    }
}

// SPDX-License-Identifier: MIT
package preprocessing.io;

/**
 * One RAW transaction line, before lines are grouped into q-sequences. This
 * is the one intermediate format every dataset converter has to emit before
 * anything reaches {@link preprocessing.SequenceBuilder}; the per-source
 * conversion scripts under datasets/ are what turn an original format into
 * this one, so nothing downstream has to know about original formats.
 *
 * CSV columns: customer_id,timestamp,item_id,quantity,unit_profit
 */
public final class TransactionRecord {

    private final String customerId;
    private final long timestamp;
    private final int itemId;
    private final int quantity;
    private final double unitProfit;

    public TransactionRecord(String customerId, long timestamp, int itemId,
                              int quantity, double unitProfit) {
        this.customerId = customerId;
        this.timestamp = timestamp;
        this.itemId = itemId;
        this.quantity = quantity;
        this.unitProfit = unitProfit;
    }

    public String getCustomerId() {
        return customerId;
    }

    public long getTimestamp() {
        return timestamp;
    }

    public int getItemId() {
        return itemId;
    }

    public int getQuantity() {
        return quantity;
    }

    public double getUnitProfit() {
        return unitProfit;
    }

    @Override
    public String toString() {
        return customerId + "@" + timestamp + ":item" + itemId
                + "(qty=" + quantity + ",up=" + unitProfit + ")";
    }
}

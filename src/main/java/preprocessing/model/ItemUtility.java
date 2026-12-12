// SPDX-License-Identifier: MIT
package preprocessing.model;

import java.util.Objects;

/**
 * One item occurring in one transaction, with its quantity and its per-unit
 * profit. The utility of that item in that transaction is quantity times
 * per-unit profit, the standard definition in high-utility itemset and
 * sequence mining.
 */
public final class ItemUtility {

    private final int itemId;
    private final int quantity;
    private final double unitProfit;

    public ItemUtility(int itemId, int quantity, double unitProfit) {
        if (quantity <= 0) {
            throw new IllegalArgumentException(
                    "quantity must be positive, item=" + itemId + " quantity=" + quantity);
        }
        this.itemId = itemId;
        this.quantity = quantity;
        this.unitProfit = unitProfit;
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

    /** Utility of this item in this transaction: quantity times per-unit profit. */
    public double getUtility() {
        return quantity * unitProfit;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof ItemUtility)) return false;
        ItemUtility that = (ItemUtility) o;
        return itemId == that.itemId
                && quantity == that.quantity
                && Double.compare(that.unitProfit, unitProfit) == 0;
    }

    @Override
    public int hashCode() {
        return Objects.hash(itemId, quantity, unitProfit);
    }

    @Override
    public String toString() {
        return "(" + itemId + ", qty=" + quantity + ", up=" + unitProfit + ")";
    }
}

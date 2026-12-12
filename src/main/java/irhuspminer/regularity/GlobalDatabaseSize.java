// SPDX-License-Identifier: MIT
package irhuspminer.regularity;

/**
 * The current number of sequences in the database, held as ONE variable
 * shared by the whole candidate tree. It is bumped once per growth round, by
 * the number of new customers, before any node is processed.
 *
 * Sharing it is what makes regularity correct for nodes the growth round
 * never touches. A pattern's regularity depends on the gap between its last
 * occurrence and the END of the database, so it can worsen purely because the
 * database got longer, with no new occurrence of that pattern anywhere. Since
 * the value is read on demand from this single variable rather than frozen
 * into each node, every untouched node reports the right regularity without
 * being visited at all.
 */
public final class GlobalDatabaseSize {

    private int n;

    public GlobalDatabaseSize(int initialN) {
        if (initialN < 0) {
            throw new IllegalArgumentException("the database size must not be negative");
        }
        this.n = initialN;
    }

    public int get() {
        return n;
    }

    /** Add q new customers, once per growth round, in constant time. */
    public void incrementBy(int q) {
        if (q < 0) {
            throw new IllegalArgumentException("the number of new customers must not be negative, found " + q);
        }
        n += q;
    }
}

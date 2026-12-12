// SPDX-License-Identifier: MIT
package irhuspminer;

import preprocessing.model.QSequence;
import preprocessing.model.SequenceDatabase;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/**
 * Splits the grown database into the sequences the update TOUCHED and the
 * ones it did not: a sequence is touched when it belongs to a customer that
 * is new, or when an existing customer's sequence was extended. Everything
 * else is untouched and identical to its previous version, element for
 * element.
 *
 * This rests on the append-only assumption used throughout: an update only
 * adds transactions, never edits or removes existing ones. That is why
 * comparing the number of elements is enough to decide whether a sequence
 * changed -- and why a sequence that got SHORTER is rejected rather than
 * treated as unchanged, since it would mean the assumption no longer holds
 * and every incremental shortcut resting on it would be invalid.
 */
public final class LdbPartition {

    private final Set<String> ldbCustomers;
    private final Map<String, Integer> indexInNewDb;

    private LdbPartition(Set<String> ldbCustomers, Map<String, Integer> indexInNewDb) {
        this.ldbCustomers = ldbCustomers;
        this.indexInNewDb = indexInNewDb;
    }

    public static LdbPartition compute(SequenceDatabase oldDb, SequenceDatabase newDb) {
        Set<String> ldb = new LinkedHashSet<>();
        for (Map.Entry<String, QSequence> entry : newDb.asMap().entrySet()) {
            String customerId = entry.getKey();
            QSequence newSeq = entry.getValue();
            QSequence oldSeq = oldDb.get(customerId);
            if (oldSeq == null) {
                ldb.add(customerId); // a customer that did not exist before
            } else if (newSeq.length() > oldSeq.length()) {
                ldb.add(customerId); // an existing sequence that was extended
            } else if (newSeq.length() < oldSeq.length()) {
                throw new IllegalStateException(
                        "the sequence of customer " + customerId + " got SHORTER, which breaks the "
                                + "append-only assumption every incremental shortcut rests on");
            }
            // equal length means unchanged, under the append-only assumption
        }

        Map<String, Integer> index = new LinkedHashMap<>();
        int i = 1;
        for (String customerId : newDb.asMap().keySet()) {
            index.put(customerId, i);
            i++;
        }

        return new LdbPartition(ldb, index);
    }

    public boolean isLdb(String customerId) {
        return ldbCustomers.contains(customerId);
    }

    public Set<String> ldbCustomers() {
        return ldbCustomers;
    }

    /** The customer's 1-based position in the grown database, in the same order occurrences are indexed by. */
    public int indexOf(String customerId) {
        Integer idx = indexInNewDb.get(customerId);
        if (idx == null) {
            throw new IllegalArgumentException("no such customer in the grown database: " + customerId);
        }
        return idx;
    }
}

// SPDX-License-Identifier: MIT
package preprocessing.model;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The sequence database: every customer's sequence, as of ONE particular
 * growth round.
 *
 * Backed by a LinkedHashMap so that customer order is stable. That matters
 * beyond tidiness: occurrences are indexed by a sequence's position in this
 * order, and regularity is computed from gaps between those positions, so a
 * reshuffle would silently change the regularity of every pattern and break
 * the comparison against a re-run.
 */
public final class SequenceDatabase {

    private final Map<String, QSequence> sequencesByCustomer;

    public SequenceDatabase(Map<String, QSequence> sequencesByCustomer) {
        this.sequencesByCustomer = new LinkedHashMap<>(sequencesByCustomer);
    }

    public QSequence get(String customerId) {
        return sequencesByCustomer.get(customerId);
    }

    public boolean containsCustomer(String customerId) {
        return sequencesByCustomer.containsKey(customerId);
    }

    public Collection<QSequence> allSequences() {
        return sequencesByCustomer.values();
    }

    public Map<String, QSequence> asMap() {
        return sequencesByCustomer;
    }

    /** Number of customers, i.e. the number of sequences. */
    public int size() {
        return sequencesByCustomer.size();
    }

    /** Total element count across the database, for dataset statistics. */
    public long totalElements() {
        long n = 0;
        for (QSequence s : sequencesByCustomer.values()) {
            n += s.length();
        }
        return n;
    }

    @Override
    public String toString() {
        return "SequenceDatabase{|D|=" + size() + ", elements=" + totalElements() + "}";
    }
}

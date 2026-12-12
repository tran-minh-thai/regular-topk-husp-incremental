// SPDX-License-Identifier: MIT
package preprocessing.model;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * The transaction sequence of ONE customer: elements in increasing time
 * order. One customer is one sequence of the database, and the sequence is
 * the unit everything else is counted over.
 *
 * A sequence is IMMUTABLE. Growing the database produces NEW sequences
 * through {@link preprocessing.SequenceBuilder#merge} rather than mutating
 * existing ones, so that a mining round holding a reference to the previous
 * version keeps seeing the previous version. Incremental maintenance compares
 * a sequence against its own earlier version; in-place mutation would destroy
 * exactly the thing being compared against.
 */
public final class QSequence {

    private final String customerId;
    private final List<Element> elements;

    public QSequence(String customerId, List<Element> elements) {
        this.customerId = customerId;
        List<Element> sorted = new ArrayList<>(elements);
        Collections.sort(sorted);
        this.elements = Collections.unmodifiableList(sorted);
    }

    public String getCustomerId() {
        return customerId;
    }

    public List<Element> getElements() {
        return elements;
    }

    public int length() {
        return elements.size();
    }

    /** Utility of the whole sequence: the sum over its elements. */
    public double getUtility() {
        double sum = 0.0;
        for (Element e : elements) {
            sum += e.getUtility();
        }
        return sum;
    }

    public long firstTimestamp() {
        return elements.isEmpty() ? Long.MIN_VALUE : elements.get(0).getTimestamp();
    }

    public long lastTimestamp() {
        return elements.isEmpty() ? Long.MIN_VALUE : elements.get(elements.size() - 1).getTimestamp();
    }

    @Override
    public String toString() {
        return "QSequence{" + customerId + ", n=" + elements.size() + ", u=" + getUtility() + "}";
    }
}

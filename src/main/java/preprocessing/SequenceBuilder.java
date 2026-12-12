// SPDX-License-Identifier: MIT
package preprocessing;

import preprocessing.io.TransactionRecord;
import preprocessing.model.Element;
import preprocessing.model.ItemUtility;
import preprocessing.model.QSequence;
import preprocessing.model.SequenceDatabase;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Turns raw transaction lines into one q-sequence per customer. Two
 * operations:
 *
 *  - build(records): build the database from scratch out of a list of
 *    transactions.
 *  - merge(db, newBatch): extend an existing database with a new batch,
 *    without revisiting the transactions already consumed. This is the
 *    foundation everything incremental rests on.
 *
 * The invariant that matters: building from the whole list at once, and
 * merging the same transactions batch by batch, must produce the same
 * sequences. If it did not, incremental mining could not be compared against
 * mining from scratch at all, because the two would not even be looking at
 * the same database. The test suite checks this directly.
 */
public final class SequenceBuilder {

    private SequenceBuilder() {
    }

    public static SequenceDatabase build(List<TransactionRecord> records) {
        Map<String, List<TransactionRecord>> byCustomer = groupByCustomerPreservingOrder(records);
        Map<String, QSequence> sequences = new LinkedHashMap<>();
        for (Map.Entry<String, List<TransactionRecord>> e : byCustomer.entrySet()) {
            sequences.put(e.getKey(), buildSequence(e.getKey(), e.getValue()));
        }
        return new SequenceDatabase(sequences);
    }

    public static SequenceDatabase merge(SequenceDatabase existing, List<TransactionRecord> newBatch) {
        Map<String, QSequence> merged = new LinkedHashMap<>(existing.asMap());
        Map<String, List<TransactionRecord>> byCustomer = groupByCustomerPreservingOrder(newBatch);

        for (Map.Entry<String, List<TransactionRecord>> e : byCustomer.entrySet()) {
            String customerId = e.getKey();
            QSequence newElementsSeq = buildSequence(customerId, e.getValue());

            QSequence prior = merged.get(customerId);
            if (prior == null) {
                merged.put(customerId, newElementsSeq);
                continue;
            }

            // A new batch must not carry a timestamp the same customer already has.
            // That is a data error -- the same instant recorded twice -- and merging
            // the two silently would change an existing element, which the whole
            // append-only assumption forbids. Fail loudly instead.
            for (Element ne : newElementsSeq.getElements()) {
                for (Element old : prior.getElements()) {
                    if (old.getTimestamp() == ne.getTimestamp()) {
                        throw new IllegalStateException("customer " + customerId
                                + ": the new batch carries timestamp=" + ne.getTimestamp()
                                + ", which the existing database already has -- "
                                + "check the input data and the batch boundaries.");
                    }
                }
            }

            List<Element> combined = new ArrayList<>(prior.getElements());
            combined.addAll(newElementsSeq.getElements());
            merged.put(customerId, new QSequence(customerId, combined));
        }

        return new SequenceDatabase(merged);
    }

    private static QSequence buildSequence(String customerId, List<TransactionRecord> records) {
        // A TreeMap groups by timestamp and hands the groups back in time order.
        Map<Long, List<ItemUtility>> byTimestamp = new TreeMap<>();
        for (TransactionRecord r : records) {
            List<ItemUtility> items = byTimestamp.computeIfAbsent(r.getTimestamp(), k -> new ArrayList<>());
            for (ItemUtility existing : items) {
                if (existing.getItemId() == r.getItemId()) {
                    throw new IllegalStateException("customer " + customerId
                            + ", timestamp=" + r.getTimestamp() + ": item " + r.getItemId()
                            + " appears twice -- merge or deduplicate it in the dataset "
                            + "conversion step, before it reaches SequenceBuilder.");
                }
            }
            items.add(new ItemUtility(r.getItemId(), r.getQuantity(), r.getUnitProfit()));
        }

        List<Element> elements = new ArrayList<>();
        for (Map.Entry<Long, List<ItemUtility>> e : byTimestamp.entrySet()) {
            elements.add(new Element(e.getKey(), e.getValue()));
        }
        return new QSequence(customerId, elements);
    }

    private static Map<String, List<TransactionRecord>> groupByCustomerPreservingOrder(
            List<TransactionRecord> records) {
        Map<String, List<TransactionRecord>> byCustomer = new LinkedHashMap<>();
        for (TransactionRecord r : records) {
            byCustomer.computeIfAbsent(r.getCustomerId(), k -> new ArrayList<>()).add(r);
        }
        return byCustomer;
    }
}

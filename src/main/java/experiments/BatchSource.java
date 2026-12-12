// SPDX-License-Identifier: MIT
package experiments;

import preprocessing.SequenceBuilder;
import preprocessing.io.TransactionReader;
import preprocessing.io.TransactionRecord;
import preprocessing.model.SequenceDatabase;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * The versions of a growing database, one per round: round 0 is the initial
 * part, round r merges parts 1..r in order. A source is replayed from round 0
 * as many times as the experiment needs; producing a version is the arrival of
 * the data, which no arm is timed for.
 */
public interface BatchSource {

    /** Number of increments after the initial part. */
    int increments();

    /** Starts again from round 0 and returns the initial database. */
    SequenceDatabase restart();

    /** The database after the next increment. */
    SequenceDatabase next();

    /** Customers holding a transaction in the part of this round (all of them for round 0). */
    int batchCustomers(int round);

    /**
     * A split written by the batch builder: part-000.csv .. part-NNN.csv, all
     * read into memory when the source is made, so no round waits on a file.
     */
    static BatchSource preload(Path splitDirectory) throws IOException {
        List<Path> files;
        try (Stream<Path> listing = Files.list(splitDirectory)) {
            files = listing.filter(p -> p.getFileName().toString().matches("part-\\d{3}\\.csv"))
                    .sorted().collect(Collectors.toList());
        }
        if (files.isEmpty()) {
            throw new IllegalArgumentException("no part-NNN.csv files in " + splitDirectory);
        }
        for (int i = 0; i < files.size(); i++) {
            String expected = String.format("part-%03d.csv", i);
            if (!files.get(i).getFileName().toString().equals(expected)) {
                throw new IllegalArgumentException("parts are not numbered 000.." + (files.size() - 1)
                        + ": missing " + expected + " in " + splitDirectory);
            }
        }
        List<List<TransactionRecord>> parts = new ArrayList<>();
        for (Path f : files) {
            parts.add(TransactionReader.read(f));
        }
        return ofParts(parts);
    }

    /**
     * A source over parts already in memory.
     *
     * The database grows only by appending new sequences: a customer of increment t must not hold a
     * transaction in any earlier part. A split that extends an earlier sequence is refused, naming the
     * first such customer, because regularity is measured between sequences and an extended sequence
     * is outside the model every arm is built for.
     */
    static BatchSource ofParts(List<List<TransactionRecord>> parts) {
        int[] customers = new int[parts.size()];
        Set<String> earlier = new HashSet<>();
        for (int i = 0; i < parts.size(); i++) {
            Set<String> ids = new HashSet<>();
            for (TransactionRecord r : parts.get(i)) {
                ids.add(r.getCustomerId());
            }
            if (i > 0) {
                for (TransactionRecord r : parts.get(i)) {
                    if (earlier.contains(r.getCustomerId())) {
                        throw new IllegalArgumentException("part " + i + " extends the sequence of customer "
                                + r.getCustomerId() + ", which an earlier part already holds; an increment"
                                + " may only append new sequences");
                    }
                }
            }
            earlier.addAll(ids);
            customers[i] = ids.size();
        }
        return new BatchSource() {
            private SequenceDatabase current;
            private int next;

            @Override
            public int increments() {
                return parts.size() - 1;
            }

            @Override
            public SequenceDatabase restart() {
                current = SequenceBuilder.build(parts.get(0));
                next = 1;
                return current;
            }

            @Override
            public SequenceDatabase next() {
                if (next >= parts.size()) {
                    throw new IllegalStateException("no increment left after round " + (next - 1));
                }
                current = SequenceBuilder.merge(current, parts.get(next));
                next++;
                return current;
            }

            @Override
            public int batchCustomers(int round) {
                return customers[round];
            }
        };
    }
}

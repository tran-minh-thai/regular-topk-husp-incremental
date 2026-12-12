// SPDX-License-Identifier: MIT
package checks;

import preprocessing.SequenceBuilder;
import preprocessing.io.TransactionReader;
import preprocessing.model.SequenceDatabase;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Replays a split written by datasets/build_batches.py: part 0 is the initial
 * database, every later part is merged in order, exactly as the split check
 * (preprocessing.SplitCheck) replays it.
 */
public final class SplitReplay {

    private final List<Path> parts;
    private SequenceDatabase current;
    private int next;

    public SplitReplay(Path splitDirectory) throws IOException {
        try (Stream<Path> listing = Files.list(splitDirectory)) {
            parts = listing.filter(p -> p.getFileName().toString().matches("part-\\d{3}\\.csv"))
                    .sorted().collect(Collectors.toList());
        }
        if (parts.isEmpty()) {
            throw new IllegalArgumentException("no part-NNN.csv files in " + splitDirectory);
        }
        for (int i = 0; i < parts.size(); i++) {
            String expected = String.format("part-%03d.csv", i);
            if (!parts.get(i).getFileName().toString().equals(expected)) {
                throw new IllegalArgumentException("parts are not numbered 000.." + (parts.size() - 1)
                        + ": missing " + expected + " in " + splitDirectory);
            }
        }
        current = SequenceBuilder.build(TransactionReader.read(parts.get(0)));
        next = 1;
    }

    /** Number of increments after the initial part. */
    public int increments() {
        return parts.size() - 1;
    }

    /** The database as of the parts read so far. */
    public SequenceDatabase current() {
        return current;
    }

    public boolean hasNext() {
        return next < parts.size();
    }

    /** Merges the next increment and returns the grown database. */
    public SequenceDatabase advance() {
        try {
            current = SequenceBuilder.merge(current, TransactionReader.read(parts.get(next)));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        next++;
        return current;
    }
}

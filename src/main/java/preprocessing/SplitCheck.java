// SPDX-License-Identifier: MIT
package preprocessing;

import preprocessing.io.TransactionReader;
import preprocessing.model.Element;
import preprocessing.model.ItemUtility;
import preprocessing.model.QSequence;
import preprocessing.model.SequenceDatabase;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Checks a split on the path the experiments will take: the whole database
 * is built from its file with {@link SequenceBuilder#build}, the split is
 * replayed as a growing database -- part 0 built, then every increment
 * merged in order with {@link SequenceBuilder#merge} -- and the two are
 * compared field by field: the order of the sequences, and in each sequence
 * every element's timestamp and every item's id, quantity and unit profit.
 *
 * The splitter checks its own output before writing it; this repeats the
 * check in the language and with the code that reads the files, so a
 * difference between what was written and what will be read cannot pass.
 *
 * Usage: SplitCheck FULL_CSV SPLIT_DIRECTORY   (exit code 1 on any difference)
 */
public final class SplitCheck {

    private SplitCheck() {
    }

    public static void main(String[] args) throws IOException {
        if (args.length != 2) {
            System.err.println("usage: SplitCheck FULL_CSV SPLIT_DIRECTORY");
            System.exit(2);
        }
        Path full = Paths.get(args[0]);
        Path dir = Paths.get(args[1]);
        List<Path> parts;
        try (Stream<Path> listing = Files.list(dir)) {
            parts = listing.filter(p -> p.getFileName().toString().matches("part-\\d{3}\\.csv"))
                    .sorted().collect(Collectors.toList());
        }
        if (parts.isEmpty()) {
            System.err.println("no part-NNN.csv files in " + dir);
            System.exit(2);
        }
        for (int i = 0; i < parts.size(); i++) {
            String expected = String.format("part-%03d.csv", i);
            if (!parts.get(i).getFileName().toString().equals(expected)) {
                System.err.println("parts are not numbered 000.." + (parts.size() - 1) + ": missing " + expected);
                System.exit(1);
            }
        }

        SequenceDatabase whole = SequenceBuilder.build(TransactionReader.read(full));
        SequenceDatabase grown = SequenceBuilder.build(TransactionReader.read(parts.get(0)));
        for (int i = 1; i < parts.size(); i++) {
            grown = SequenceBuilder.merge(grown, TransactionReader.read(parts.get(i)));
        }
        String difference = firstDifference(whole, grown);
        long elements = 0;
        long items = 0;
        for (QSequence s : whole.allSequences()) {
            elements += s.getElements().size();
            for (Element e : s.getElements()) {
                items += e.getItems().size();
            }
        }
        System.out.printf("split %s: parts=%d sequences=%d elements=%d items=%d -> %s%n",
                dir.getFileName(), parts.size(), whole.size(), elements, items,
                difference == null ? "identical" : "DIFFERENT: " + difference);
        if (difference != null) {
            System.exit(1);
        }
    }

    /** The first difference between two databases, or null when they are identical. */
    public static String firstDifference(SequenceDatabase expected, SequenceDatabase actual) {
        if (expected.size() != actual.size()) {
            return "sequence count " + expected.size() + " vs " + actual.size();
        }
        Iterator<Map.Entry<String, QSequence>> a = expected.asMap().entrySet().iterator();
        Iterator<Map.Entry<String, QSequence>> b = actual.asMap().entrySet().iterator();
        int position = 0;
        while (a.hasNext()) {
            position++;
            Map.Entry<String, QSequence> x = a.next();
            Map.Entry<String, QSequence> y = b.next();
            if (!x.getKey().equals(y.getKey())) {
                return "sequence " + position + " is " + x.getKey() + " vs " + y.getKey();
            }
            List<Element> ex = x.getValue().getElements();
            List<Element> ey = y.getValue().getElements();
            if (ex.size() != ey.size()) {
                return x.getKey() + ": " + ex.size() + " vs " + ey.size() + " elements";
            }
            for (int i = 0; i < ex.size(); i++) {
                if (ex.get(i).getTimestamp() != ey.get(i).getTimestamp()) {
                    return x.getKey() + ", element " + (i + 1) + ": timestamp " + ex.get(i).getTimestamp()
                            + " vs " + ey.get(i).getTimestamp();
                }
                List<ItemUtility> ix = new ArrayList<>(ex.get(i).getItems());
                List<ItemUtility> iy = new ArrayList<>(ey.get(i).getItems());
                if (!ix.equals(iy)) {
                    return x.getKey() + ", element " + (i + 1) + ": items " + ix + " vs " + iy;
                }
            }
        }
        return null;
    }
}

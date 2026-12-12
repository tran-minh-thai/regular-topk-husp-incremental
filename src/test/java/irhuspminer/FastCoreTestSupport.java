// SPDX-License-Identifier: MIT
package irhuspminer;

import irhuspminer.fastcore.FastCoreConfig;
import irhuspminer.utility.Pattern;
import preprocessing.model.Element;
import preprocessing.model.ItemUtility;
import preprocessing.model.QSequence;
import preprocessing.model.SequenceDatabase;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

/** Shared helpers for the tests of the fast core. */
final class FastCoreTestSupport {

    private FastCoreTestSupport() {
    }

    /** Every combination of the three switches: 2 x 4 x 2 = 16 configurations. */
    static List<FastCoreConfig> allConfigs() {
        List<FastCoreConfig> configs = new ArrayList<>();
        for (boolean eucs : new boolean[]{false, true}) {
            for (FastCoreConfig.Bound bound : FastCoreConfig.Bound.values()) {
                for (boolean reg : new boolean[]{false, true}) {
                    configs.add(new FastCoreConfig(eucs, bound, reg));
                }
            }
        }
        return configs;
    }

    /** The reported top-k, in order, with utilities. */
    static List<String> ranked(MiningResult r) {
        List<String> out = new ArrayList<>();
        for (CandidateNode c : r.getTopK()) {
            out.add(c.getPattern() + "=" + c.getUSD());
        }
        return out;
    }

    static String resource(String name) {
        try (InputStream in = FastCoreTestSupport.class.getResourceAsStream("/rhuspm-paper-sample/" + name)) {
            if (in == null) {
                throw new IllegalStateException("missing test resource " + name);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Reads the quantitative sequence format of the fixed-threshold engine:
     * one sequence per line, item[quantity] tokens, -1 ending an event, -2
     * ending the sequence, with unit profits in a separate item:profit table.
     * Sequences are named S1, S2, ... in file order; an event's timestamp is
     * its position in the sequence.
     */
    static SequenceDatabase readQuantitative(String sequences, String profits) {
        Map<Integer, Integer> profit = new HashMap<>();
        for (String line : profits.split("\n")) {
            line = line.trim();
            if (line.isEmpty() || line.startsWith("#")) {
                continue;
            }
            String[] parts = line.split(":");
            profit.put(Integer.parseInt(parts[0].trim()), Integer.parseInt(parts[1].trim()));
        }
        Map<String, QSequence> db = new LinkedHashMap<>();
        for (String line : sequences.split("\n")) {
            line = line.trim();
            if (line.isEmpty() || line.startsWith("#")) {
                continue;
            }
            List<Element> elements = new ArrayList<>();
            for (String event : line.split("-1")) {
                event = event.replace("-2", "").trim();
                if (event.isEmpty()) {
                    continue;
                }
                List<ItemUtility> items = new ArrayList<>();
                for (String token : event.split("\\s+")) {
                    int open = token.indexOf('[');
                    int close = token.indexOf(']');
                    int item = Integer.parseInt(token.substring(0, open));
                    int quantity = Integer.parseInt(token.substring(open + 1, close));
                    Integer p = profit.get(item);
                    if (p == null) {
                        throw new IllegalArgumentException("no profit for item " + item);
                    }
                    items.add(new ItemUtility(item, quantity, p));
                }
                elements.add(new Element(elements.size() + 1, items));
            }
            String id = "S" + (db.size() + 1);
            db.put(id, new QSequence(id, elements));
        }
        return new SequenceDatabase(db);
    }

    /** Parses the pattern notation of the fixed-threshold engine, e.g. &lt;(1 2 6)(1 4)(5)&gt;. */
    static Pattern parsePattern(String text) {
        String body = text.trim();
        if (!body.startsWith("<(") || !body.endsWith(")>")) {
            throw new IllegalArgumentException("not a pattern: " + text);
        }
        body = body.substring(2, body.length() - 2);
        List<List<Integer>> itemsets = new ArrayList<>();
        for (String itemset : body.split("\\)\\(")) {
            List<Integer> ids = new ArrayList<>();
            for (String id : itemset.trim().split("\\s+")) {
                ids.add(Integer.parseInt(id));
            }
            itemsets.add(ids);
        }
        return new Pattern(itemsets);
    }

    /**
     * A random database in which every item is worth exactly 1 per unit and
     * bought once, so that many patterns tie on utility and the tie-breaking
     * rule decides which of them are reported.
     */
    static SequenceDatabase tieHeavyDatabase(Random rnd, int customers, int maxItem) {
        Map<String, QSequence> m = new LinkedHashMap<>();
        for (int c = 1; c <= customers; c++) {
            int numElements = 1 + rnd.nextInt(3);
            List<Element> elements = new ArrayList<>();
            for (int e = 0; e < numElements; e++) {
                int numItems = 1 + rnd.nextInt(2);
                List<Integer> chosen = new ArrayList<>();
                while (chosen.size() < numItems) {
                    int item = 1 + rnd.nextInt(maxItem);
                    if (!chosen.contains(item)) {
                        chosen.add(item);
                    }
                }
                List<ItemUtility> items = new ArrayList<>();
                for (int item : chosen) {
                    items.add(new ItemUtility(item, 1, 1));
                }
                elements.add(new Element(e + 1, items));
            }
            m.put("c" + c, new QSequence("c" + c, elements));
        }
        return new SequenceDatabase(m);
    }
}

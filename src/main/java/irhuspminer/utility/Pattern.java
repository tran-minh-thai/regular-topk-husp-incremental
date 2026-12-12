// SPDX-License-Identifier: MIT
package irhuspminer.utility;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * A sequential pattern: an ordered list of itemsets, each itemset a set of
 * item ids kept in increasing order so that the lexicographic conventions the
 * search and the tie-breaking rely on hold without further sorting.
 */
public final class Pattern implements Comparable<Pattern> {

    private final List<List<Integer>> itemsets;

    public Pattern(List<List<Integer>> itemsets) {
        if (itemsets == null) {
            throw new IllegalArgumentException("itemsets must not be null");
        }
        List<List<Integer>> copy = new ArrayList<>();
        for (List<Integer> itemset : itemsets) {
            if (itemset == null || itemset.isEmpty()) {
                throw new IllegalArgumentException("a pattern must not contain an empty itemset");
            }
            List<Integer> sorted = new ArrayList<>(itemset);
            Collections.sort(sorted);
            copy.add(Collections.unmodifiableList(sorted));
        }
        this.itemsets = Collections.unmodifiableList(copy);
    }

    /** The empty pattern, used internally as the virtual root of the search. */
    public static Pattern empty() {
        return new Pattern(Collections.emptyList());
    }

    public List<List<Integer>> itemsets() {
        return itemsets;
    }

    public int itemsetCount() {
        return itemsets.size();
    }

    public boolean isEmpty() {
        return itemsets.isEmpty();
    }

    /** Length: the total number of items across all itemsets. */
    public int length() {
        int total = 0;
        for (List<Integer> itemset : itemsets) {
            total += itemset.size();
        }
        return total;
    }

    /** The extension item: the last item of the last itemset. */
    public int extensionItem() {
        if (itemsets.isEmpty()) {
            throw new IllegalStateException("the empty pattern has no extension item");
        }
        List<Integer> lastItemset = itemsets.get(itemsets.size() - 1);
        return lastItemset.get(lastItemset.size() - 1);
    }

    /**
     * The parent pattern: this pattern with its extension item removed, one
     * item shorter. When the last itemset held a single item, that itemset
     * disappears; otherwise only its largest item does.
     *
     * This is the edge of the search tree, and it is also why the prefix of a
     * pattern is reachable from it by repeated parent steps -- the property
     * rule extraction relies on to find an antecedent already in the tree.
     */
    public Pattern parent() {
        if (itemsets.isEmpty()) {
            throw new IllegalStateException("the empty pattern has no parent");
        }
        List<Integer> lastItemset = itemsets.get(itemsets.size() - 1);
        List<List<Integer>> result = new ArrayList<>(itemsets.subList(0, itemsets.size() - 1));
        if (lastItemset.size() > 1) {
            result.add(lastItemset.subList(0, lastItemset.size() - 1));
        }
        return new Pattern(result);
    }

    /**
     * A fixed lexicographic order over patterns, used as the TIE-BREAKING rule
     * when two patterns have equal utility and only some of them fit in the
     * top-k set. Itemsets are compared position by position, items by id, and
     * a shorter pattern precedes a longer one sharing its prefix.
     *
     * Every implementation that produces a top-k set -- the miner, the
     * incremental miner, and any independent checker compared against them --
     * must use THIS order. Otherwise two correct implementations disagree on
     * which of several equally good patterns to keep, and a comparison between
     * them reports a difference that is not one.
     */
    @Override
    public int compareTo(Pattern other) {
        int n = Math.min(this.itemsets.size(), other.itemsets.size());
        for (int i = 0; i < n; i++) {
            List<Integer> a = this.itemsets.get(i);
            List<Integer> b = other.itemsets.get(i);
            int m = Math.min(a.size(), b.size());
            for (int j = 0; j < m; j++) {
                int c = Integer.compare(a.get(j), b.get(j));
                if (c != 0) {
                    return c;
                }
            }
            int cSize = Integer.compare(a.size(), b.size());
            if (cSize != 0) {
                return cSize;
            }
        }
        return Integer.compare(this.itemsets.size(), other.itemsets.size());
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof Pattern)) return false;
        return itemsets.equals(((Pattern) o).itemsets);
    }

    @Override
    public int hashCode() {
        return Objects.hash(itemsets);
    }

    @Override
    public String toString() {
        StringBuilder sb = new StringBuilder();
        for (List<Integer> itemset : itemsets) {
            sb.append(itemset);
        }
        return sb.toString();
    }
}

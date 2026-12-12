// SPDX-License-Identifier: MIT
package irhuspminer.utility;

import preprocessing.model.Element;
import preprocessing.model.ItemUtility;
import preprocessing.model.QSequence;
import preprocessing.model.SequenceDatabase;

import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;

/**
 * The utility quantities a pattern is scored and pruned by, implemented
 * straight from their definitions: the utility of a pattern in a sequence and
 * over the database, the extension positions, the remaining utility, the
 * prefix extension utility, and the tightened sequence utility that bounds
 * every descendant of a pattern.
 *
 * These definitions are taken from the published incremental high-utility
 * sequential pattern miner this work builds on, and each method here is
 * checked independently against the worked numbers published with it, rather
 * than against this implementation's own output.
 *
 * PERFORMANCE NOTE: occurrences are found by full BACKTRACKING enumeration of
 * every embedding of a pattern in a sequence. That follows the definition
 * literally and is therefore easy to check, but it is not the optimised form,
 * which carries extension positions forward through each expansion step
 * instead of re-enumerating. Correctness first, on data small enough for the
 * difference not to matter; the optimised form is the next step and belongs
 * with the performance work, not with the correctness work.
 */
public final class SequenceUtility {

    private SequenceUtility() {
    }

    // ===== Utility of ONE item at one element position =====

    /** Utility of the item at the given 0-based element position; zero when absent. */
    public static double itemUtilityAt(int itemId, int elementIndex, QSequence s) {
        Element e = s.getElements().get(elementIndex);
        for (ItemUtility it : e.getItems()) {
            if (it.getItemId() == itemId) {
                return it.getUtility();
            }
        }
        return 0.0;
    }

    private static boolean elementContainsItemset(Element e, List<Integer> itemsetIds) {
        for (int id : itemsetIds) {
            if (!e.containsItem(id)) {
                return false;
            }
        }
        return true;
    }

    // ===== Embedding enumeration, the basis of everything below =====

    /**
     * Every valid embedding of the pattern in the sequence: each result is an
     * array of strictly increasing 0-based element positions such that the
     * i-th itemset of the pattern is contained in the element at position i.
     */
    public static List<int[]> instances(Pattern t, QSequence s) {
        List<int[]> results = new ArrayList<>();
        if (t.isEmpty()) {
            return results; // the empty pattern is the virtual root, never enumerated
        }
        int[] current = new int[t.itemsetCount()];
        backtrack(t.itemsets(), 0, s.getElements(), 0, current, results);
        return results;
    }

    private static void backtrack(List<List<Integer>> itemsets, int ti, List<Element> elements,
                                   int startPos, int[] current, List<int[]> results) {
        if (ti == itemsets.size()) {
            results.add(current.clone());
            return;
        }
        for (int pos = startPos; pos < elements.size(); pos++) {
            if (elementContainsItemset(elements.get(pos), itemsets.get(ti))) {
                current[ti] = pos;
                backtrack(itemsets, ti + 1, elements, pos + 1, current, results);
            }
        }
    }

    // ===== Utility of ONE particular embedding =====

    /** Total utility of the pattern's items at exactly the given positions. */
    public static double instanceUtility(Pattern t, int[] positions, QSequence s) {
        double sum = 0.0;
        List<List<Integer>> itemsets = t.itemsets();
        for (int i = 0; i < itemsets.size(); i++) {
            for (int itemId : itemsets.get(i)) {
                sum += itemUtilityAt(itemId, positions[i], s);
            }
        }
        return sum;
    }

    // ===== Utility of a pattern in a sequence: the best embedding =====

    /** Maximum utility over the pattern's embeddings in the sequence; zero if it does not occur. */
    public static double u(Pattern t, QSequence s) {
        double max = 0.0;
        boolean any = false;
        for (int[] positions : instances(t, s)) {
            double val = instanceUtility(t, positions, s);
            if (!any || val > max) {
                max = val;
                any = true;
            }
        }
        return any ? max : 0.0;
    }

    public static boolean occursIn(Pattern t, QSequence s) {
        return !instances(t, s).isEmpty();
    }

    // ===== Utility of a pattern over the whole database =====

    /** Sum of the pattern's utility over the sequences it occurs in. */
    public static double uDatabase(Pattern t, SequenceDatabase db) {
        double sum = 0.0;
        for (QSequence s : db.allSequences()) {
            if (occursIn(t, s)) {
                sum += u(t, s);
            }
        }
        return sum;
    }

    // ===== Extension positions =====

    /** The distinct last positions, ascending, over all embeddings of the pattern. */
    public static int[] extensionPositions(Pattern t, QSequence s) {
        TreeSet<Integer> positions = new TreeSet<>();
        for (int[] instance : instances(t, s)) {
            positions.add(instance[instance.length - 1]);
        }
        int[] result = new int[positions.size()];
        int idx = 0;
        for (int p : positions) {
            result[idx++] = p;
        }
        return result;
    }

    // ===== Utility restricted to one extension position =====

    /** Maximum utility over the embeddings whose last position is exactly p; zero if there are none. */
    public static double uAtPosition(Pattern t, int p, QSequence s) {
        double max = 0.0;
        boolean any = false;
        for (int[] positions : instances(t, s)) {
            if (positions[positions.length - 1] == p) {
                double val = instanceUtility(t, positions, s);
                if (!any || val > max) {
                    max = val;
                    any = true;
                }
            }
        }
        return any ? max : 0.0;
    }

    // ===== Remaining utility =====

    /**
     * Everything still reachable after an item at a given element position:
     * the utility of the items ordered after it WITHIN that element, plus the
     * utility of every item in every later element. This is the headroom any
     * extension of the pattern could still pick up.
     */
    public static double remainingUtility(int itemId, int jk, QSequence s) {
        double sum = 0.0;
        Element atJk = s.getElements().get(jk);
        for (ItemUtility it : atJk.getItems()) {
            if (it.getItemId() > itemId) {
                sum += it.getUtility();
            }
        }
        List<Element> elements = s.getElements();
        for (int pos = jk + 1; pos < elements.size(); pos++) {
            sum += elements.get(pos).getUtility();
        }
        return sum;
    }

    // ===== Prefix extension utility =====

    /** At one extension position: utility there plus remaining utility, or zero when nothing remains. */
    public static double peu(Pattern t, int p, QSequence s) {
        double ru = remainingUtility(t.extensionItem(), p, s);
        if (ru <= 0) {
            return 0.0;
        }
        return uAtPosition(t, p, s) + ru;
    }

    /** Over a sequence: the maximum over the pattern's extension positions; zero if it does not occur. */
    public static double peu(Pattern t, QSequence s) {
        double max = 0.0;
        boolean any = false;
        for (int p : extensionPositions(t, s)) {
            double val = peu(t, p, s);
            if (!any || val > max) {
                max = val;
                any = true;
            }
        }
        return any ? max : 0.0;
    }

    /** Over the database: the sum over the sequences the pattern occurs in. */
    public static double peuDatabase(Pattern t, SequenceDatabase db) {
        double sum = 0.0;
        for (QSequence s : db.allSequences()) {
            if (occursIn(t, s)) {
                sum += peu(t, s);
            }
        }
        return sum;
    }

    // ===== Tightened sequence utility =====

    /**
     * The tightened upper bound on what any descendant of this pattern can
     * reach within one sequence. Single-item patterns and longer ones take
     * different branches, following the published definition. A sequence the
     * pattern does not occur in contributes zero, matching how database-wide
     * utility is accumulated.
     */
    public static double tsu(Pattern t, QSequence s) {
        int[] extPositions = extensionPositions(t, s);
        if (extPositions.length == 0) {
            return 0.0;
        }
        int p1 = extPositions[0];
        int i = t.extensionItem();

        if (t.length() == 1) {
            // Single item: what it is worth here plus everything still reachable after it.
            return itemUtilityAt(i, p1, s) + remainingUtility(i, p1, s);
        }

        // Length two or more: which branch applies depends on whether the parent's best
        // embedding is the one ending at its earliest extension position.
        Pattern alpha = t.parent();
        int[] alphaExtPositions = extensionPositions(alpha, s);
        if (alphaExtPositions.length == 0) {
            // Unreachable: the parent is contained in the pattern, so it must occur wherever
            // the pattern does. Kept so a broken containment fails here rather than silently.
            throw new IllegalStateException("the parent pattern does not occur in a sequence where the pattern itself does: " + t);
        }
        int ap1 = alphaExtPositions[0];
        double uAlphaFull = u(alpha, s);
        double uAlphaAtAp1 = uAtPosition(alpha, ap1, s);
        if (uAlphaFull == uAlphaAtAp1) {
            return uAtPosition(alpha, ap1, s) + itemUtilityAt(i, p1, s) + remainingUtility(i, p1, s);
        } else {
            return peu(alpha, s);
        }
    }

    /**
     * The database-wide tightened bound: the sum over every sequence, with the
     * sequences the pattern does not occur in contributing zero. This is the
     * quantity the search prunes on, because no descendant of the pattern can
     * exceed it anywhere in the database.
     */
    public static double tsuDatabase(Pattern t, SequenceDatabase db) {
        double sum = 0.0;
        for (QSequence s : db.allSequences()) {
            sum += tsu(t, s);
        }
        return sum;
    }
}

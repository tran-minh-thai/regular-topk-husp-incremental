package irhuspminer;

import irhuspminer.regularity.GlobalDatabaseSize;
import irhuspminer.regularity.RegularityTracker;
import irhuspminer.utility.Pattern;
import irhuspminer.utility.SequenceUtility;
import preprocessing.model.QSequence;
import preprocessing.model.SequenceDatabase;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.TreeSet;

/**
 * Static mining: the top-k regular high-utility sequential patterns of one
 * fixed database, found by depth-first expansion with combined utility and
 * regularity pruning.
 *
 * The expansion step is package-private on purpose. Incremental mining reuses
 * it UNCHANGED for the parts of the tree it discovers as new: once a node has
 * never been seen before, everything below it is unexplored territory that
 * has to be traversed in full, which is precisely what this class does.
 *
 * Every node is built by scanning the whole database afresh. That follows the
 * definitions and is therefore checkable, but it is not the optimised form,
 * which carries projected data forward through each expansion step to avoid
 * rescanning. Optimising is the next step, after correctness has been
 * established against an independent exhaustive miner.
 */
public final class IrhuspMinerStatic {

    private final SequenceDatabase db;
    private final int k;
    private final long maxReg;
    private final List<Integer> itemUniverse;
    private final GlobalDatabaseSize dbSize;

    public IrhuspMinerStatic(SequenceDatabase db, int k, long maxReg) {
        if (k <= 0) {
            throw new IllegalArgumentException("k must be positive");
        }
        this.db = db;
        this.k = k;
        this.maxReg = maxReg;
        this.itemUniverse = collectItemUniverse(db);
        this.dbSize = new GlobalDatabaseSize(db.size());
    }

    private static List<Integer> collectItemUniverse(SequenceDatabase db) {
        TreeSet<Integer> items = new TreeSet<>();
        for (QSequence s : db.allSequences()) {
            for (var element : s.getElements()) {
                for (var item : element.getItems()) {
                    items.add(item.getItemId());
                }
            }
        }
        return new ArrayList<>(items);
    }

    /**
     * Utility descending, ties broken by the fixed pattern order. Any
     * implementation compared against this one -- the incremental miner, an
     * exhaustive checker -- must order ties the same way, or the two disagree
     * about which of several equally good patterns to keep and the comparison
     * reports a difference that is not one.
     */
    static final Comparator<CandidateNode> TOPK_ORDER =
            Comparator.comparingDouble(CandidateNode::getUSD).reversed()
                    .thenComparing(CandidateNode::getPattern);

    List<Integer> getItemUniverse() {
        return itemUniverse;
    }

    /** The top-k patterns of this database, in display order. */
    public List<CandidateNode> mine() {
        return mineFull().getTopK();
    }

    /**
     * As {@link #mine()}, but also returns the surviving tree and the final
     * threshold, which the next growth round needs (see MiningResult).
     */
    public MiningResult mineFull() {
        PriorityQueue<CandidateNode> heap = new PriorityQueue<>(TOPK_ORDER.reversed());
        Map<Pattern, CandidateNode> allSurviving = new LinkedHashMap<>();
        double[] theta = {0.0}; // one-element array so the recursion can raise it

        for (int j : itemUniverse) {
            Pattern t = sExtend(Pattern.empty(), j);
            expand(t, allSurviving, heap, theta, 0.0);
        }

        List<CandidateNode> result = new ArrayList<>(heap);
        result.sort(TOPK_ORDER);
        return new MiningResult(result, theta[0], allSurviving);
    }

    /**
     * The core depth-first step: prune on the tightened bound, prune patterns
     * that occur nowhere, prune on regularity, then record the survivor,
     * consider it for the top-k heap, and recurse over extensions by ANY item
     * of the database.
     *
     * IMPORTANT: {@code theta} and {@code tsuFloor} are TWO DIFFERENT
     * quantities and must not be conflated. Merging them is a real bug that
     * was found by comparing several growth rounds in a row.
     *
     * <ul>
     *   <li>{@code theta[0]} is the current top-k admission threshold OF THIS
     *       ROUND. It must start at zero and rise only once the heap holds k
     *       patterns. It gates entry into the heap.</li>
     *   <li>{@code tsuFloor} is an ADDITIONAL pruning floor, known before the
     *       round starts and safe exactly rather than approximately -- in
     *       incremental mining it is the previous round's final threshold,
     *       which cannot be an overestimate because utilities only grow. It
     *       is used ONLY to prune earlier, never to gate entry into the heap:
     *       a legitimate pattern whose utility is below the previous round's
     *       threshold can still belong in this round's top-k, and gating on
     *       it would throw that pattern away.</li>
     * </ul>
     *
     * Bound pruning uses the larger of the two; heap admission uses theta
     * alone.
     *
     * Package-private so that incremental mining can reuse it unchanged for
     * newly discovered subtrees, where the search must no longer be
     * restricted to the items involved in the update.
     */
    void expand(Pattern t, Map<Pattern, CandidateNode> allSurviving,
                PriorityQueue<CandidateNode> heap, double[] theta, double tsuFloor) {
        double tsu = SequenceUtility.tsuDatabase(t, db);
        if (tsu < Math.max(tsuFloor, theta[0])) {
            return; // no descendant can reach the effective threshold
        }

        RegularityTracker tracker = buildRegularity(t);
        if (!tracker.hasAnyOccurrence()) {
            // The pattern occurs nowhere, and every descendant contains it, so no
            // descendant can occur anywhere either. Safe to stop here.
            return;
        }

        long regValue = tracker.reg(dbSize);
        if (regValue > maxReg) {
            return; // regularity cannot improve for a descendant, so prune the subtree
        }

        double uSD = SequenceUtility.uDatabase(t, db);
        CandidateNode candidate = new CandidateNode(t, tsu, uSD, tracker);
        allSurviving.put(t, candidate);

        if (uSD >= theta[0]) {
            heap.add(candidate);
            while (heap.size() > k) {
                heap.poll();
            }
            if (heap.size() == k) {
                theta[0] = heap.peek().getUSD();
            }
        }

        for (Pattern child : generateExtensions(t)) {
            expand(child, allSurviving, heap, theta, tsuFloor);
        }
    }

    /** Package-private: incremental mining reuses this to rescan a touched pattern on the grown database. */
    RegularityTracker buildRegularity(Pattern t) {
        RegularityTracker tracker = new RegularityTracker();
        int index = 1; // 1-based position in database insertion order
        for (QSequence s : db.allSequences()) {
            if (SequenceUtility.occursIn(t, s)) {
                tracker.insertOccurrence(index);
            }
            index++;
        }
        return tracker;
    }

    /** All one-step extensions of the pattern, over every item of this database. */
    List<Pattern> generateExtensions(Pattern t) {
        return generateExtensions(t, itemUniverse);
    }

    /**
     * One-step extensions restricted to a given item set: either a new
     * itemset holding one of those items, or one of those items added to the
     * last itemset, which is only legal for an item ordered after everything
     * already there.
     *
     * Incremental mining uses the restricted form to look for NEW candidates
     * only among the items the update actually brought in: an item that
     * appears in no touched sequence cannot create an occurrence that did not
     * exist last round, so extensions by it were already decided then.
     */
    static List<Pattern> generateExtensions(Pattern t, List<Integer> items) {
        List<Pattern> result = new ArrayList<>();
        for (int j : items) {
            result.add(sExtend(t, j));
        }
        if (!t.isEmpty()) {
            int lastItem = t.extensionItem();
            for (int j : items) {
                if (j > lastItem) {
                    result.add(iExtend(t, j));
                }
            }
        }
        return result;
    }

    static Pattern sExtend(Pattern t, int item) {
        List<List<Integer>> itemsets = new ArrayList<>(t.itemsets());
        List<Integer> newItemset = new ArrayList<>();
        newItemset.add(item);
        itemsets.add(newItemset);
        return new Pattern(itemsets);
    }

    static Pattern iExtend(Pattern t, int item) {
        List<List<Integer>> itemsets = new ArrayList<>(t.itemsets());
        List<Integer> lastItemset = new ArrayList<>(itemsets.get(itemsets.size() - 1));
        lastItemset.add(item);
        itemsets.set(itemsets.size() - 1, lastItemset);
        return new Pattern(itemsets);
    }
}

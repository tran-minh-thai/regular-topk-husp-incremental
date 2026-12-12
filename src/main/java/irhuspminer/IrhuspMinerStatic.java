// SPDX-License-Identifier: MIT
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
import java.util.Set;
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
 *
 * Two quantities are kept for the next growth round besides the top-k set:
 * the surviving tree, and for each parent the largest bound among its
 * children cut on the bound (see MiningResult). The pruning heap may hold
 * k' &gt;= k patterns: pruning then uses the k'-th utility, while the result
 * still reports the first k patterns in TOPK_ORDER. With k' = k this is
 * exactly plain top-k mining; a larger k' only prunes less, it cannot change
 * which k patterns are reported.
 */
public final class IrhuspMinerStatic {

    private final SequenceDatabase db;
    private final int k;
    private final int kPrime;
    private final long maxReg;
    private final List<Integer> itemUniverse;
    private final GlobalDatabaseSize dbSize;
    private final Set<String> ldbCustomers;
    private final MinerWorkCounters counters;

    public IrhuspMinerStatic(SequenceDatabase db, int k, long maxReg) {
        this(db, k, maxReg, k);
    }

    /** As the three-argument form, with a pruning heap of k' &gt;= k patterns. */
    public IrhuspMinerStatic(SequenceDatabase db, int k, long maxReg, int kPrime) {
        this(db, k, maxReg, kPrime, Set.of(), new MinerWorkCounters());
    }

    /**
     * Package-private: the incremental miner shares its counters with the
     * static miner it delegates newly discovered subtrees to, and tells it
     * which customers the update touched so that sequence visits are counted
     * on the right side.
     */
    IrhuspMinerStatic(SequenceDatabase db, int k, long maxReg, int kPrime,
                      Set<String> ldbCustomers, MinerWorkCounters counters) {
        if (k <= 0) {
            throw new IllegalArgumentException("k must be positive");
        }
        if (kPrime < k) {
            throw new IllegalArgumentException("k' must be at least k, got k=" + k + " k'=" + kPrime);
        }
        this.db = db;
        this.k = k;
        this.kPrime = kPrime;
        this.maxReg = maxReg;
        this.itemUniverse = collectItemUniverse(db);
        this.dbSize = new GlobalDatabaseSize(db.size());
        this.ldbCustomers = ldbCustomers;
        this.counters = counters;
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

    /** Counters describing the work this instance performed so far. */
    public MinerWorkCounters counters() {
        return counters;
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
        Map<Pattern, Double> prunedMax = new LinkedHashMap<>();
        double[] theta = {0.0}; // one-element array so the recursion can raise it

        counters.countNodeExpanded(); // the virtual root
        for (Pattern t : generateExtensions(Pattern.empty())) {
            expand(t, Pattern.empty(), allSurviving, prunedMax, heap, theta, 0.0);
        }
        return finish(heap, theta, allSurviving, prunedMax);
    }

    /**
     * Turns the pruning heap into a result: the first k patterns in
     * TOPK_ORDER are reported, the threshold of the reported set is the
     * utility of the k-th of them, and the pruning threshold is the heap's
     * own, i.e. that of the k'-th pattern.
     */
    MiningResult finish(PriorityQueue<CandidateNode> heap, double[] theta,
                        Map<Pattern, CandidateNode> tree, Map<Pattern, Double> prunedMax) {
        List<CandidateNode> held = new ArrayList<>(heap);
        held.sort(TOPK_ORDER);
        List<CandidateNode> topK = new ArrayList<>(held.subList(0, Math.min(k, held.size())));
        double thetaFinal = topK.size() == k ? topK.get(k - 1).getUSD() : 0.0;
        MiningResult result = new MiningResult(topK, thetaFinal, theta[0], maxReg, tree, prunedMax);
        counters.recordResult(result);
        return result;
    }

    /**
     * Offers a surviving node to the pruning heap, which keeps the k' best
     * nodes seen so far in TOPK_ORDER, and raises the admission threshold to
     * the utility of the worst of them once the heap is full.
     */
    void admit(CandidateNode candidate, PriorityQueue<CandidateNode> heap, double[] theta) {
        if (candidate.getUSD() >= theta[0]) {
            heap.add(candidate);
            while (heap.size() > kPrime) {
                heap.poll();
            }
            if (heap.size() == kPrime) {
                theta[0] = heap.peek().getUSD();
            }
        }
    }

    /**
     * Records a child cut on its tightened bound under its parent, keeping
     * the largest such bound. A zero bound is not recorded: with positive
     * item utilities it means the child occurs nowhere, and a child that
     * starts to occur is touched by the update that makes it occur, so the
     * discovery step reaches it without this record.
     */
    static void recordPrunedBranch(Map<Pattern, Double> prunedMax, Pattern parent, double tsu) {
        if (tsu > 0) {
            prunedMax.merge(parent, tsu, Math::max);
        }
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
     *       round starts and never above this round's k'-th utility -- in
     *       incremental mining it is the k'-th utility among the tracked
     *       patterns that are regular on the grown database. It is used ONLY
     *       to prune earlier, never to gate entry into the heap.</li>
     * </ul>
     *
     * Bound pruning uses the larger of the two; heap admission uses theta
     * alone. A child cut on the bound is recorded under {@code parent} in
     * {@code prunedMax}, so a later round whose threshold has fallen can
     * find it again.
     *
     * Package-private so that incremental mining can reuse it unchanged for
     * newly discovered subtrees, where the search must no longer be
     * restricted to the items involved in the update.
     */
    void expand(Pattern t, Pattern parent, Map<Pattern, CandidateNode> allSurviving,
                Map<Pattern, Double> prunedMax, PriorityQueue<CandidateNode> heap,
                double[] theta, double tsuFloor) {
        double tsu = tsuOnDatabase(t);
        if (tsu < Math.max(tsuFloor, theta[0])) {
            recordPrunedBranch(prunedMax, parent, tsu);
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

        double uSD = uOnDatabase(t);
        CandidateNode candidate = new CandidateNode(t, tsu, uSD, tracker);
        allSurviving.put(t, candidate);
        admit(candidate, heap, theta);

        counters.countNodeExpanded();
        for (Pattern child : generateExtensions(t)) {
            expand(child, t, allSurviving, prunedMax, heap, theta, tsuFloor);
        }
    }

    /**
     * The database-wide tightened bound, summed over the sequences in
     * database order exactly as SequenceUtility.tsuDatabase does, but visiting
     * them here so that every visit is counted. Package-private: incremental
     * mining reuses this to rescan a touched pattern on the grown database.
     */
    double tsuOnDatabase(Pattern t) {
        counters.countTsuEvaluation();
        double sum = 0.0;
        for (QSequence s : db.allSequences()) {
            counters.countSequenceScan(ldbCustomers.contains(s.getCustomerId()));
            sum += SequenceUtility.tsu(t, s);
        }
        return sum;
    }

    /** As SequenceUtility.uDatabase, with every sequence visit counted. */
    double uOnDatabase(Pattern t) {
        double sum = 0.0;
        for (QSequence s : db.allSequences()) {
            counters.countSequenceScan(ldbCustomers.contains(s.getCustomerId()));
            if (SequenceUtility.occursIn(t, s)) {
                sum += SequenceUtility.u(t, s);
            }
        }
        return sum;
    }

    /** Package-private: incremental mining reuses this to rescan a touched pattern on the grown database. */
    RegularityTracker buildRegularity(Pattern t) {
        RegularityTracker tracker = new RegularityTracker();
        int index = 1; // 1-based position in database insertion order
        for (QSequence s : db.allSequences()) {
            counters.countSequenceScan(ldbCustomers.contains(s.getCustomerId()));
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

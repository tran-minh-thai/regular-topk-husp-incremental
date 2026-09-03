package irhuspminer;

import irhuspminer.regularity.GlobalDatabaseSize;
import irhuspminer.regularity.RegularityTracker;
import irhuspminer.utility.Pattern;
import irhuspminer.utility.SequenceUtility;
import preprocessing.model.QSequence;
import preprocessing.model.SequenceDatabase;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.TreeSet;

/**
 * Incremental mining: carry the top-k set from one database version to the
 * grown one, starting from the previous round's result instead of mining the
 * whole grown database again.
 *
 * SCOPE (a deliberate limit; see README.md): the auxiliary per-sequence
 * bounds the published algorithm keeps in order to avoid rescanning the
 * unchanged part of the database when a NEW node is discovered are not
 * implemented. Here, whenever a new node is found, the whole subtree below it
 * is scanned in full against the grown database. The result is exact -- it is
 * checked against mining from scratch -- but for that branch it does more
 * work than the published algorithm would.
 *
 * The design rests on the following, each of which is what makes some piece
 * of reuse safe rather than merely plausible.
 *
 * <p>(a) A pattern is UNTOUCHED by the update exactly when it does not occur
 * in the new version of any extended or newly added sequence. Checking the
 * new version alone suffices: containment is monotone under append-only
 * growth, so anything that occurred in the old version still occurs in the
 * new one.
 *
 * <p>(b) For an untouched pattern, its database utility and its tightened
 * bound are unchanged EXACTLY, not approximately. A sequence the pattern does
 * not occur in contributes zero to both; untouched means it occurs in no
 * touched sequence at all, so only unchanged sequences contribute, and those
 * are identical to what they were.
 *
 * <p>(c) If a pattern is untouched then so is every descendant of it: a
 * descendant occurring in a sequence forces the pattern itself to occur
 * there, so a pattern absent from every touched sequence has no descendant in
 * one either. That is what makes it safe to stop at an untouched node.
 *
 * <p>(d) Regularity of an untouched node CAN still worsen, purely because the
 * database got longer while the pattern gained nothing. That is handled by
 * re-reading it from the existing tracker against the new database size --
 * correct and cheap, no rescan.
 *
 * <p>(e) The final threshold never decreases across rounds, because utilities
 * only grow under append-only growth. Using the previous round's threshold as
 * a pruning floor from the outset is therefore exact, not a heuristic.
 *
 * <p>(f) An item occurring in no touched sequence cannot create any new
 * occurrence, so the search for NEW candidates only has to consider
 * extensions by items the update brought in -- at every depth.
 *
 * <p>(g) Once a NEW node is found that way, the subtree below it is territory
 * never traversed, so it must be traversed IN FULL, no longer restricted to
 * the update's items. Every touched pattern is reachable: if a pattern is
 * touched then so are all of its ancestors, by the same containment argument
 * as (c); the virtual root is always tried against every item of the update,
 * independently of what was tracked before; and once a node is entered, the
 * whole subtree below it is traversed without restriction.
 */
public final class IrhuspMinerIncremental {

    private final SequenceDatabase newDb;
    private final int k;
    private final long maxReg;
    private final LdbPartition ldb;
    private final List<Integer> ldbItems;
    private final GlobalDatabaseSize newDbSize;
    private final IrhuspMinerStatic freshMinerOnNewDb;

    public IrhuspMinerIncremental(SequenceDatabase oldDb, SequenceDatabase newDb, int k, long maxReg) {
        if (k <= 0) {
            throw new IllegalArgumentException("k must be positive");
        }
        this.newDb = newDb;
        this.k = k;
        this.maxReg = maxReg;
        this.ldb = LdbPartition.compute(oldDb, newDb);
        this.ldbItems = collectLdbItems(newDb, ldb);
        this.newDbSize = new GlobalDatabaseSize(newDb.size());
        this.freshMinerOnNewDb = new IrhuspMinerStatic(newDb, k, maxReg);
    }

    private static List<Integer> collectLdbItems(SequenceDatabase newDb, LdbPartition ldb) {
        TreeSet<Integer> items = new TreeSet<>();
        for (String customerId : ldb.ldbCustomers()) {
            QSequence s = newDb.get(customerId);
            for (var element : s.getElements()) {
                for (var item : element.getItems()) {
                    items.add(item.getItemId());
                }
            }
        }
        return new ArrayList<>(items);
    }

    /**
     * Updates the top-k set from the previous round's result to the grown
     * database.
     *
     * IMPORTANT, and a bug that actually occurred and was found by chaining
     * several growth rounds: the top-k admission threshold OF THIS ROUND and
     * the pruning floor known in advance are two different quantities. The
     * admission threshold must start at zero, exactly as in static mining,
     * because a pattern whose utility is below the PREVIOUS round's final
     * threshold can still belong in THIS round's top-k -- it only takes the
     * patterns that outranked it last round to no longer do so. Starting the
     * admission threshold at the previous final threshold throws those
     * patterns away. The pruning floor, by contrast, is safe to set from the
     * outset, and is used only to prune earlier, never to admit or reject.
     */
    public MiningResult mine(MiningResult prior) {
        Map<Pattern, CandidateNode> tree = new LinkedHashMap<>();
        PriorityQueue<CandidateNode> heap = new PriorityQueue<>(IrhuspMinerStatic.TOPK_ORDER.reversed());
        double[] theta = {0.0}; // admission threshold OF THIS ROUND, starts at zero
        double tsuFloor = prior.getThetaFinal(); // pruning floor known in advance, exact by (e)

        // --- Step 1: update the already tracked nodes, parents before children ---
        Map<Pattern, List<Pattern>> children = new LinkedHashMap<>();
        List<Pattern> roots = new ArrayList<>();
        for (Pattern p : prior.getSurvivingTree().keySet()) {
            if (p.length() == 1) {
                roots.add(p);
            } else {
                children.computeIfAbsent(p.parent(), x -> new ArrayList<>()).add(p);
            }
        }
        roots.sort(Pattern::compareTo);
        for (List<Pattern> list : children.values()) {
            list.sort(Pattern::compareTo);
        }

        List<Pattern> touchedFrontier = new ArrayList<>();
        for (Pattern root : roots) {
            updateExisting(root, prior, children, tree, heap, theta, tsuFloor, touchedFrontier);
        }

        // --- Step 2: look for NEW candidates, from the virtual root and from the touched nodes ---
        discoverNew(Pattern.empty(), tree, heap, theta, tsuFloor);
        for (Pattern frontier : touchedFrontier) {
            discoverNew(frontier, tree, heap, theta, tsuFloor);
        }

        List<CandidateNode> result = new ArrayList<>(heap);
        result.sort(IrhuspMinerStatic.TOPK_ORDER);
        return new MiningResult(result, theta[0], tree);
    }

    private void updateExisting(Pattern t, MiningResult prior, Map<Pattern, List<Pattern>> children,
                                 Map<Pattern, CandidateNode> tree, PriorityQueue<CandidateNode> heap,
                                 double[] theta, double tsuFloor, List<Pattern> touchedFrontier) {
        CandidateNode priorNode = prior.getSurvivingTree().get(t);
        boolean touched = isTouched(t);

        double tsu;
        double uSD;
        RegularityTracker tracker;

        if (!touched) {
            // By (b) the utility and the bound are unchanged exactly, so nothing is rescanned;
            // the occurrence set is unchanged too, since an untouched pattern gained none.
            tsu = priorNode.getTsuSD();
            uSD = priorNode.getUSD();
            tracker = priorNode.getRegularity();
        } else {
            // Rescan the whole grown database for this pattern: safe, not yet optimised.
            tsu = SequenceUtility.tsuDatabase(t, newDb);
            tracker = freshMinerOnNewDb.buildRegularity(t);
            uSD = SequenceUtility.uDatabase(t, newDb);
        }

        if (tsu < Math.max(tsuFloor, theta[0])) {
            return; // prunes the whole subtree: the bound cannot rise below this node
        }
        if (!tracker.hasAnyOccurrence()) {
            // Unreachable for a tracked node -- occurrences never disappear under append-only
            // growth -- but kept so a violation of that assumption surfaces here.
            return;
        }
        long regValue = tracker.reg(newDbSize);
        if (regValue > maxReg) {
            return; // prunes the whole subtree: regularity cannot improve below this node
        }

        CandidateNode candidate = new CandidateNode(t, tsu, uSD, tracker);
        tree.put(t, candidate);
        if (uSD >= theta[0]) {
            heap.add(candidate);
            while (heap.size() > k) {
                heap.poll();
            }
            if (heap.size() == k) {
                theta[0] = heap.peek().getUSD();
            }
        }

        if (touched) {
            touchedFrontier.add(t);
        }

        for (Pattern child : children.getOrDefault(t, List.of())) {
            updateExisting(child, prior, children, tree, heap, theta, tsuFloor, touchedFrontier);
        }
    }

    /** By (a): does the pattern occur in the new version of any touched sequence? */
    private boolean isTouched(Pattern t) {
        for (String customerId : ldb.ldbCustomers()) {
            QSequence s = newDb.get(customerId);
            if (SequenceUtility.occursIn(t, s)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Step 2 for ONE frontier node -- a tracked node that the update touched,
     * or the virtual root. Try one-step extensions by the update's items only,
     * per (f); for any candidate not already tracked, traverse the subtree
     * below it IN FULL and without item restriction, per (g).
     */
    private void discoverNew(Pattern frontier, Map<Pattern, CandidateNode> tree,
                              PriorityQueue<CandidateNode> heap, double[] theta, double tsuFloor) {
        List<Pattern> candidates = IrhuspMinerStatic.generateExtensions(frontier, ldbItems);
        for (Pattern candidate : candidates) {
            if (tree.containsKey(candidate)) {
                continue; // already handled by step 1, i.e. tracked since the previous round
            }
            freshMinerOnNewDb.expand(candidate, tree, heap, theta, tsuFloor);
        }
    }
}

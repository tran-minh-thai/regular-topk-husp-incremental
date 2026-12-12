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
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;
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
 * <p>The regularity threshold is a fixed number of sequences, the same in every
 * round; {@link #mine} refuses a previous result mined with another one. Every
 * argument below about regularity relies on that.
 *
 * <p>(d) Regularity of an untouched node CAN still worsen, purely because the
 * database got longer while the pattern gained nothing. That is handled by
 * re-reading it from the existing tracker against the new database size --
 * correct and cheap, no rescan. The same fact means an untouched pattern that
 * was not regular stays not regular, and so does every descendant of it,
 * since a descendant occurs in a subset of the sequences its ancestor occurs
 * in and its largest gap can only be larger.
 *
 * <p>(e) The top-k threshold CAN FALL from one round to the next. Utilities
 * only grow under append-only growth, but a top-k pattern that gains no
 * occurrence while new sequences are appended after its last one sees its
 * trailing gap widen, may stop being regular, and then leaves the top-k: the
 * k-th utility falls. The previous round's threshold is therefore NOT a safe
 * pruning floor. The floor used instead is the k'-th largest utility among
 * the tracked patterns that are regular on the grown database, zero if fewer
 * than k' are. It is safe because those patterns are some of the regular
 * patterns of the grown database, with their exact utilities by (b) or by
 * rescanning, so their k'-th utility cannot exceed the k'-th utility over all
 * regular patterns, which in turn cannot exceed the k-th. When the threshold
 * does not fall the floor loses nothing: every previous top-k pattern is then
 * still tracked and regular, with a utility at least its old one.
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
 *
 * <p>(h) What (f) and (g) cannot reach is an UNTOUCHED pattern that was cut
 * on its bound while the threshold was higher. Its bound is unchanged by (b),
 * and the largest bound among the cut children of each parent was recorded
 * when they were cut (MiningResult#getPrunedMax). When that recorded value
 * reaches the current floor, every untracked child of the parent is expanded
 * again over all items; otherwise the record is carried to the next round.
 *
 * Together these keep one invariant from round to round: every pattern
 * missing from the surviving tree has a topmost missing ancestor-or-self
 * whose parent is tracked (or is the virtual root), and that ancestor is not
 * regular, occurs nowhere, or has its bound covered by the pruned-branch
 * record of its parent. A pattern of the new top-k missed by the round would
 * need such an ancestor that is regular, occurs, and has a bound at least the
 * new threshold; if it is touched the discovery step reaches it, if it is
 * untouched its record reaches the floor and the re-expansion step reaches
 * it.
 */
public final class IrhuspMinerIncremental {

    private final SequenceDatabase newDb;
    private final int kPrime;
    private final long maxReg;
    private final LdbPartition ldb;
    private final List<Integer> ldbItems;
    private final GlobalDatabaseSize newDbSize;
    private final MinerWorkCounters counters = new MinerWorkCounters();
    private final IrhuspMinerStatic freshMinerOnNewDb;

    public IrhuspMinerIncremental(SequenceDatabase oldDb, SequenceDatabase newDb, int k, long maxReg) {
        this(oldDb, newDb, k, maxReg, k);
    }

    /**
     * As the four-argument form, with a pruning heap of k' &gt;= k patterns: the
     * floor and the heap use the k'-th utility, the result still reports the
     * first k patterns. Which patterns are reported does not depend on k';
     * only how much is pruned, and so how much is tracked and re-expanded,
     * does.
     */
    public IrhuspMinerIncremental(SequenceDatabase oldDb, SequenceDatabase newDb, int k, long maxReg, int kPrime) {
        if (k <= 0) {
            throw new IllegalArgumentException("k must be positive");
        }
        this.newDb = newDb;
        this.kPrime = kPrime;
        this.maxReg = maxReg;
        this.ldb = LdbPartition.compute(oldDb, newDb);
        this.ldbItems = collectLdbItems(newDb, ldb);
        this.newDbSize = new GlobalDatabaseSize(newDb.size());
        this.freshMinerOnNewDb = new IrhuspMinerStatic(newDb, k, maxReg, kPrime, ldb.ldbCustomers(), counters);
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

    /** Counters describing the work this instance performed so far. */
    public MinerWorkCounters counters() {
        return counters;
    }

    /**
     * Updates the top-k set from the previous round's result to the grown
     * database, in four steps:
     *
     * <ol>
     *   <li>A: refresh every tracked node on the grown database -- untouched
     *       nodes keep their values, touched ones are rescanned -- and take
     *       the safe floor from them, per (e);</li>
     *   <li>B: walk the tracked nodes parents before children, cutting on the
     *       bound against max(floor, admission threshold) and recording what
     *       is cut, and cutting on regularity;</li>
     *   <li>C: discover new candidates from the virtual root and from the
     *       touched tracked nodes, per (f) and (g);</li>
     *   <li>D: re-expand the parents whose recorded pruned bound reaches
     *       max(floor, admission threshold), per (h), and carry the other
     *       records forward.</li>
     * </ol>
     *
     * IMPORTANT, and a bug that actually occurred and was found by chaining
     * several growth rounds: the top-k admission threshold OF THIS ROUND and
     * the pruning floor known in advance are two different quantities. The
     * admission threshold must start at zero, exactly as in static mining,
     * because a pattern whose utility is below the PREVIOUS round's final
     * threshold can still belong in THIS round's top-k -- it only takes the
     * patterns that outranked it last round to no longer do so. Starting the
     * admission threshold at the previous final threshold throws those
     * patterns away. The pruning floor is used only to prune earlier, never
     * to admit or reject.
     */
    public MiningResult mine(MiningResult prior) {
        if (prior.getMaxReg() != maxReg) {
            throw new IllegalArgumentException("the previous round was mined with regularity threshold "
                    + prior.getMaxReg() + " and this round asks for " + maxReg + ": the threshold is a fixed "
                    + "number of sequences, the same in every round; children cut as irregular under one "
                    + "threshold were not recorded and may be regular under another");
        }
        Map<Pattern, CandidateNode> tree = new LinkedHashMap<>();
        Map<Pattern, Double> prunedMax = new LinkedHashMap<>();
        PriorityQueue<CandidateNode> heap = new PriorityQueue<>(IrhuspMinerStatic.TOPK_ORDER.reversed());
        double[] theta = {0.0}; // admission threshold OF THIS ROUND, starts at zero

        // --- Step A: refresh every tracked node on the grown database, and take the safe floor ---
        Map<Pattern, CandidateNode> refreshed = new LinkedHashMap<>();
        Set<Pattern> touched = new HashSet<>();
        for (CandidateNode priorNode : prior.getSurvivingTree().values()) {
            Pattern t = priorNode.getPattern();
            if (isTouched(t)) {
                touched.add(t);
                refreshed.put(t, rescan(t));
            } else {
                // By (b) the utility and the bound are unchanged exactly, so nothing is rescanned;
                // the occurrence set is unchanged too, since an untouched pattern gained none.
                refreshed.put(t, priorNode);
            }
        }
        double tsuFloor = safeFloor(refreshed.values());
        if (tsuFloor < prior.getPruningThreshold()) {
            counters.countThresholdDropRound();
        }

        // --- Step B: update the tracked nodes, parents before children ---
        Map<Pattern, List<Pattern>> children = new LinkedHashMap<>();
        List<Pattern> roots = new ArrayList<>();
        for (Pattern p : refreshed.keySet()) {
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
            updateExisting(root, Pattern.empty(), refreshed, touched, children,
                    tree, prunedMax, heap, theta, tsuFloor, touchedFrontier);
        }

        // --- Step C: look for NEW candidates, from the virtual root and from the touched nodes ---
        discoverNew(Pattern.empty(), tree, prunedMax, heap, theta, tsuFloor);
        for (Pattern frontier : touchedFrontier) {
            discoverNew(frontier, tree, prunedMax, heap, theta, tsuFloor);
        }

        // --- Step D: re-expand where a bound cut in an earlier round now reaches the floor ---
        for (Map.Entry<Pattern, Double> entry : prior.getPrunedMax().entrySet()) {
            Pattern parent = entry.getKey();
            double bound = entry.getValue();
            if (!parent.isEmpty() && !tree.containsKey(parent)) {
                // The parent itself was cut this round. On its bound: it is recorded under its own
                // parent, and its bound covers every descendant. On regularity: by (d) its whole
                // subtree is not regular now, and if an update later touches it, discovery reaches it.
                continue;
            }
            if (bound >= Math.max(tsuFloor, theta[0])) {
                counters.countReexpandedParent();
                counters.countNodeExpanded();
                for (Pattern child : freshMinerOnNewDb.generateExtensions(parent)) {
                    if (!tree.containsKey(child)) {
                        freshMinerOnNewDb.expand(child, parent, tree, prunedMax, heap, theta, tsuFloor);
                    }
                }
            } else {
                prunedMax.merge(parent, bound, Math::max); // still below the floor: carry it forward
            }
        }

        return freshMinerOnNewDb.finish(heap, theta, tree, prunedMax);
    }

    private CandidateNode rescan(Pattern t) {
        // Rescan the whole grown database for this pattern: safe, not yet optimised.
        double tsu = freshMinerOnNewDb.tsuOnDatabase(t);
        RegularityTracker tracker = freshMinerOnNewDb.buildRegularity(t);
        double uSD = freshMinerOnNewDb.uOnDatabase(t);
        return new CandidateNode(t, tsu, uSD, tracker);
    }

    /** The k'-th largest utility among the refreshed nodes that are regular on the grown database, or zero. */
    private double safeFloor(Iterable<CandidateNode> nodes) {
        List<Double> regularUtilities = new ArrayList<>();
        for (CandidateNode node : nodes) {
            RegularityTracker tracker = node.getRegularity();
            if (tracker.hasAnyOccurrence() && tracker.reg(newDbSize) <= maxReg) {
                regularUtilities.add(node.getUSD());
            }
        }
        if (regularUtilities.size() < kPrime) {
            return 0.0;
        }
        regularUtilities.sort(Comparator.reverseOrder());
        return regularUtilities.get(kPrime - 1);
    }

    private void updateExisting(Pattern t, Pattern parent, Map<Pattern, CandidateNode> refreshed,
                                Set<Pattern> touched, Map<Pattern, List<Pattern>> children,
                                Map<Pattern, CandidateNode> tree, Map<Pattern, Double> prunedMax,
                                PriorityQueue<CandidateNode> heap, double[] theta, double tsuFloor,
                                List<Pattern> touchedFrontier) {
        CandidateNode node = refreshed.get(t);

        if (node.getTsuSD() < Math.max(tsuFloor, theta[0])) {
            IrhuspMinerStatic.recordPrunedBranch(prunedMax, parent, node.getTsuSD());
            return; // prunes the whole subtree: the bound cannot rise below this node
        }
        if (!node.getRegularity().hasAnyOccurrence()) {
            // Unreachable for a tracked node -- occurrences never disappear under append-only
            // growth -- but kept so a violation of that assumption surfaces here.
            return;
        }
        if (node.getRegularity().reg(newDbSize) > maxReg) {
            return; // prunes the whole subtree: regularity cannot improve below this node
        }

        tree.put(t, node);
        freshMinerOnNewDb.admit(node, heap, theta);

        if (touched.contains(t)) {
            touchedFrontier.add(t);
        }

        for (Pattern child : children.getOrDefault(t, List.of())) {
            updateExisting(child, t, refreshed, touched, children, tree, prunedMax,
                    heap, theta, tsuFloor, touchedFrontier);
        }
    }

    /** By (a): does the pattern occur in the new version of any touched sequence? */
    private boolean isTouched(Pattern t) {
        for (String customerId : ldb.ldbCustomers()) {
            QSequence s = newDb.get(customerId);
            counters.countSequenceScan(true);
            if (SequenceUtility.occursIn(t, s)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Step C for ONE frontier node -- a tracked node that the update touched,
     * or the virtual root. Try one-step extensions by the update's items only,
     * per (f); for any candidate not already tracked, traverse the subtree
     * below it IN FULL and without item restriction, per (g).
     */
    private void discoverNew(Pattern frontier, Map<Pattern, CandidateNode> tree, Map<Pattern, Double> prunedMax,
                             PriorityQueue<CandidateNode> heap, double[] theta, double tsuFloor) {
        counters.countNodeExpanded();
        List<Pattern> candidates = IrhuspMinerStatic.generateExtensions(frontier, ldbItems);
        for (Pattern candidate : candidates) {
            if (tree.containsKey(candidate)) {
                continue; // already handled by step B, i.e. tracked since the previous round
            }
            freshMinerOnNewDb.expand(candidate, frontier, tree, prunedMax, heap, theta, tsuFloor);
        }
    }
}

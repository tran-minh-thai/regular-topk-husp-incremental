// SPDX-License-Identifier: MIT
package irhuspminer.fastcore;

import irhuspminer.CandidateNode;
import irhuspminer.MiningResult;
import irhuspminer.regularity.RegularityTracker;
import irhuspminer.utility.Pattern;
import preprocessing.model.SequenceDatabase;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;

/**
 * Incremental top-k mining of regular high-utility sequential patterns on the
 * data layout of the fast core: the drop-aware update of the definition-based
 * incremental miner (irhuspminer.IrhuspMinerIncremental), whose four steps
 * and correctness argument it keeps, with every step reading as few
 * sequences as that argument allows.
 *
 * <p>The miner holds its state from round to round: the database
 * ({@link GrowingDatabase}), the tracked tree with each node's utility, bound
 * and occurrence list, and the pruned-branch records. The first round mines
 * the initial database statically with the same search; every later round
 * takes the grown database and updates.
 *
 * <p>What makes each step read only what it must:
 * <ul>
 *   <li>Step A (refresh). The tree is walked from the root carrying the
 *       projection over the TOUCHED sequences only. A tracked node whose
 *       projection over them is empty is untouched, and so is its whole
 *       subtree; nothing below it is read. A touched node's utility and
 *       bound are updated by what changed: the old version of an extended
 *       sequence is a prefix of the new one, so its contribution is read off
 *       the same projection rows cut at the old end, and is replaced by the
 *       new one. Its new occurrences are inserted into its occurrence list.
 *       An untouched node keeps everything; only the trailing gap of its
 *       regularity changes, and that is read against the new number of
 *       sequences.</li>
 *   <li>Step C (discovery). A new child of a touched node is touched, so its
 *       item follows the node in a touched sequence and is found from the
 *       node's touched projection. Its occurrences in the unchanged
 *       sequences lie among the sequences holding both the node and the
 *       item, read off the occurrence list and the inverted index without
 *       reading any sequence. When there is none, the touched sequences say
 *       everything. Otherwise the child is first bounded without reading
 *       them, by its bound over the touched sequences plus the utility of
 *       those unchanged sequences, and only read when that bound is not
 *       enough to cut it.</li>
 *   <li>Before any projection is built, a candidate is cut for irregularity
 *       when the sequences that could hold it are already irregular: those
 *       holding two of its items (pair regularity), or those holding its
 *       parent and its new item (parent-occurrence regularity). Both rest on
 *       one fact: regularity is the largest gap between consecutive points
 *       of {0} u positions u {n + 1}, and removing points cannot shrink a
 *       gap, so a pattern occurring in a subset of a set of sequences is at
 *       least as irregular as that set.</li>
 * </ul>
 *
 * <p>What the correctness argument needs and this class keeps:
 * <ul>
 *   <li>pruned-branch records hold bounds that do not depend on the
 *       threshold (never the look-ahead bound), so an untouched child cut
 *       under a higher threshold is still covered when the threshold
 *       falls. A candidate cut by the look-ahead bound at cut c is recorded
 *       with min(PEU, c): every extension whose items are all promising at c
 *       is covered by the look-ahead bound, which is below c, so such an
 *       extension has utility below c, now and later (an untouched pattern
 *       keeps its utility). When the look-ahead counts only REGULAR items,
 *       c covers only extensions whose items were regular at the cut; an
 *       untouched extension that is regular later was regular then (its
 *       occurrences did not change and the number of sequences only grew,
 *       and an item occurs wherever a pattern holding it occurs), so step D
 *       may rely on c. Step C bounds a touched candidate's part in the
 *       unchanged sequences by the record, and an extension can gain
 *       regularity there by an item that became regular since; such a
 *       capped record is therefore not used in step C once an item that
 *       existed at the cut has turned from irregular to regular;</li>
 *   <li>cutting and admission use the admission threshold of THIS round,
 *       which starts at zero (the variant with a floor cuts with
 *       max(floor, admission threshold));</li>
 *   <li>nothing is recorded for a cut on regularity or for an extension that
 *       occurs nowhere;</li>
 *   <li>the regularity threshold is fixed for the life of the miner.</li>
 * </ul>
 * Regularity pruning is therefore always on: the update rests on it.
 */
public final class FastIncrementalMiner {

    /**
     * Switches for the parts whose effect is measured; none of them changes the reported top-k.
     * <ul>
     *   <li>unchangedSequenceStrategies: bound a discovered candidate's part in the unchanged sequences
     *       without reading them, and find the sequences to read through the inverted index;</li>
     *   <li>pairRegularityFilter, parentOccurrenceFilter: the two regularity filters before a projection;</li>
     *   <li>resetRecords: when a parent's record no longer cuts a candidate in step C, re-expand the parent
     *       once in step D instead of reading the unchanged sequences for the candidate (needs the
     *       strategies to have any effect);</li>
     *   <li>selectiveReexpansion: in step D, re-expand only the parents whose record reaches the cut;
     *       without it, every parent holding a record is re-expanded in a round whose floor fell.</li>
     *   <li>strategy2: a node that holds no record has its new children looked for in the touched
     *       sequences only (strategy 2 of IncUSP-Miner+); acts only with the strategies, and only while
     *       the database has grown by new sequences alone from at least maxReg sequences (see
     *       {@link #strategy2Active()});</li>
     *   <li>costSelector: when a parent's record no longer cuts some candidates, re-expand the parent
     *       or read the unchanged sequences of those candidates, whichever reads fewer unchanged
     *       sequences (see discover); without it the parent is always re-expanded.</li>
     * </ul>
     */
    public static final class Options {
        public final boolean unchangedSequenceStrategies;
        public final boolean pairRegularityFilter;
        public final boolean parentOccurrenceFilter;
        public final boolean resetRecords;
        public final boolean selectiveReexpansion;
        public final boolean strategy2;
        public final boolean costSelector;
        public final SelectorRule selectorRule;

        public Options(boolean unchangedSequenceStrategies, boolean pairRegularityFilter, boolean parentOccurrenceFilter) {
            this(unchangedSequenceStrategies, pairRegularityFilter, parentOccurrenceFilter, true, true);
        }

        public Options(boolean unchangedSequenceStrategies, boolean pairRegularityFilter, boolean parentOccurrenceFilter,
                       boolean resetRecords, boolean selectiveReexpansion) {
            this(unchangedSequenceStrategies, pairRegularityFilter, parentOccurrenceFilter, resetRecords,
                    selectiveReexpansion, true, true);
        }

        public Options(boolean unchangedSequenceStrategies, boolean pairRegularityFilter, boolean parentOccurrenceFilter,
                       boolean resetRecords, boolean selectiveReexpansion, boolean strategy2, boolean costSelector) {
            this(unchangedSequenceStrategies, pairRegularityFilter, parentOccurrenceFilter, resetRecords,
                    selectiveReexpansion, strategy2, costSelector, SelectorRule.REGISTERED);
        }

        public Options(boolean unchangedSequenceStrategies, boolean pairRegularityFilter, boolean parentOccurrenceFilter,
                       boolean resetRecords, boolean selectiveReexpansion, boolean strategy2, boolean costSelector,
                       SelectorRule selectorRule) {
            this.selectorRule = selectorRule;
            this.unchangedSequenceStrategies = unchangedSequenceStrategies;
            this.pairRegularityFilter = pairRegularityFilter;
            this.parentOccurrenceFilter = parentOccurrenceFilter;
            this.resetRecords = resetRecords;
            this.selectiveReexpansion = selectiveReexpansion;
            this.strategy2 = strategy2;
            this.costSelector = costSelector;
        }

        public static Options all() {
            return new Options(true, true, true, true, true, true, true);
        }

        /** No strategies and no filters; record reset and selective re-expansion stay as they are by default. */
        public static Options none() {
            return new Options(false, false, false, true, true, true, true);
        }

        @Override
        public String toString() {
            return "unchangedSequenceStrategies=" + unchangedSequenceStrategies + " pairRegularity=" + pairRegularityFilter
                    + " parentOccurrence=" + parentOccurrenceFilter + " resetRecords=" + resetRecords
                    + " selectiveReexpansion=" + selectiveReexpansion + " strategy2=" + strategy2
                    + " costSelector=" + costSelector + " selectorRule=" + selectorRule.label;
        }
    }

    /**
     * The comparison the cost selector makes, between the unchanged sequences re-expanding the parent reads and those
     * reading the candidates reads (b, exact at the decision). Re-expanding reads the parent's projection: a unchanged
     * sequences to build it (none for the root, whose projection is every sequence and is not matched), a again to
     * bound its candidates, and then, for each candidate whose bound reaches the cut, the projection again up to the
     * point where a gap exceeds maxReg. Only the first two terms are known when the choice is made.
     * <ul>
     *   <li>A_LE_B: re-expand when a &lt;= b;</li>
     *   <li>TWO_A_LE_B: re-expand when 2a &lt;= b;</li>
     *   <li>FIXED_PART_LE_B: re-expand when the part of re-expanding known at the decision, a for the root and 2a
     *       otherwise, is &lt;= b.</li>
     * </ul>
     * REGISTERED is the rule fixed before the measurement on the held-out data, and is the rule named under
     * "selector_rule" in experiments/campaign.json (a test holds the two equal). It was chosen on the development data
     * only (SIGN, the 20% subset of Ta-Feng, random chains) and is not changed after that measurement.
     */
    public enum SelectorRule {
        A_LE_B("a<=b"), TWO_A_LE_B("2a<=b"), FIXED_PART_LE_B("fixed<=b");

        public static final SelectorRule REGISTERED = TWO_A_LE_B;

        public final String label;

        SelectorRule(String label) {
            this.label = label;
        }

        /** Whether to re-expand the parent, under this rule. */
        public boolean reexpand(long a, long b, boolean root) {
            switch (this) {
                case A_LE_B:
                    return a <= b;
                case TWO_A_LE_B:
                    return 2 * a <= b;
                default:
                    return (root ? a : 2 * a) <= b;
            }
        }

        /** The rule with this label; an unknown label is refused. */
        public static SelectorRule byLabel(String label) {
            for (SelectorRule r : values()) {
                if (r.label.equals(label)) {
                    return r;
                }
            }
            throw new IllegalArgumentException("unknown selector rule '" + label + "'");
        }
    }

    /**
     * How a round's cut is taken. DROP_AWARE is the method; the others are the comparison methods and
     * ablations of the experiments and differ from it in exactly the places named. Every rule but
     * PREVIOUS_THRESHOLD is exact in every round (PREVIOUS_THRESHOLD_CERTIFIED by its certificate).
     * <ul>
     *   <li>DROP_AWARE: no floor. Steps B to D cut against the admission threshold of the round, which
     *       starts at zero and rises as the queue fills; it never exceeds the final threshold, so the
     *       round is exact. Step D re-expands the parents whose record reaches the cut. The floor-drop
     *       counter of such a round reads yes whenever the previous pruning threshold is positive, by its
     *       definition (floor below the previous pruning threshold).</li>
     *   <li>DROP_AWARE_WITH_FLOOR: as DROP_AWARE, cutting against max(floor, admission threshold), the
     *       floor being the k'-th utility among the tracked nodes regular on the grown database (the floor
     *       of T-HUDS). An evaluated variant: the floor lets the cut start high.</li>
     *   <li>PREVIOUS_THRESHOLD: the floor is the previous round's pruning threshold, and step D re-expands
     *       no parent for its record (parents marked for a record reset still are). Exact while the
     *       threshold does not fall; when it falls, patterns between the new and the old threshold can be
     *       lost.</li>
     *   <li>PREVIOUS_THRESHOLD_OR_REMINE: as PREVIOUS_THRESHOLD, but when a pattern of the previous top-k
     *       is no longer regular after step A, the round is abandoned and the grown database is mined
     *       from scratch with the same search as the first round. Utilities never fall under append-only
     *       growth, so the threshold can fall only when a previous top-k pattern stops being regular:
     *       this variant is exact.</li>
     *   <li>REMINE_EVERY_ROUND: every round after the first drops the tree and the records and mines the
     *       grown database from scratch with the search of the first round, on the same database
     *       representation and with the same bounds and filters. The tree and the records it builds are
     *       never used by the next round.</li>
     *   <li>REMINE_EVERY_ROUND_STATELESS: as REMINE_EVERY_ROUND, keeping no tree and no records in any
     *       round, the first included: the search is the same, only the bookkeeping that no later round
     *       reads is not done.</li>
     *   <li>PREVIOUS_THRESHOLD_CERTIFIED: as PREVIOUS_THRESHOLD, then the round is checked with
     *       {@link #certifiesExactTopK()}; a round the check does not certify is mined again from scratch
     *       with the search of the first round, its counts added to those of the update. Exact by the
     *       certificate; only configurations without the look-ahead bound and without co-occurrence values
     *       are accepted, the ones the certificate is stated for.</li>
     *   <li>PREVIOUS_THRESHOLD_REPAIRED: as PREVIOUS_THRESHOLD; a round the certificate does not certify is
     *       repaired instead of mined again: every tracked parent whose record reaches the k-th utility u_k
     *       has its record dropped and is re-expanded over its full projection, cutting against u_k. One pass
     *       suffices (see {@link #repairUncertified()}). A round whose top-k holds fewer than k patterns has no
     *       u_k and is mined again from scratch. Same configurations as PREVIOUS_THRESHOLD_CERTIFIED, and
     *       k' = k.</li>
     * </ul>
     */
    public enum Update { DROP_AWARE, DROP_AWARE_WITH_FLOOR, PREVIOUS_THRESHOLD, PREVIOUS_THRESHOLD_OR_REMINE,
        REMINE_EVERY_ROUND, REMINE_EVERY_ROUND_STATELESS, PREVIOUS_THRESHOLD_CERTIFIED, PREVIOUS_THRESHOLD_REPAIRED }

    /** A tracked node, or the virtual root (empty pattern, no occurrence list). */
    static final class Node {
        final Pattern pattern;
        final int[][] itemsets; // dense ids
        final int item;         // dense id of the last item, -1 at the root
        final boolean iExt;
        long u;
        long bound;
        final OccurrenceList occ;
        Map<Integer, Node> kids = new HashMap<>();
        Map<Integer, Node> priorKids = new HashMap<>();
        /** Round of the node's last expansion (its creation counts), for the record diagnostics. */
        int lastExpanded = -1;
        /** Under the irregularity memo: codes of the extensions known to be irregular, which stay irregular. */
        Set<Integer> irregular;
        /** The same codes under the unboxed memo (setIrregularMemoUnboxed, setIrregularMemoGated). */
        IntHashSet irregularCodes;

        Node(Pattern pattern, int[][] itemsets, int item, boolean iExt, long u, long bound, OccurrenceList occ) {
            this.pattern = pattern;
            this.itemsets = itemsets;
            this.item = item;
            this.iExt = iExt;
            this.u = u;
            this.bound = bound;
            this.occ = occ;
        }

        boolean isRoot() {
            return item < 0;
        }
    }

    private static int code(int item, boolean iExt) {
        return item * 2 + (iExt ? 1 : 0);
    }

    private static final Comparator<Node> RANKING =
            Comparator.comparingLong((Node n) -> n.u).reversed().thenComparing(n -> n.pattern);

    private final int k;
    private final int kPrime;
    private final long maxReg;
    private final FastCoreConfig config;
    private final Options options;
    private final Update updateRule;
    private double remineAboveTouchedFraction = Double.POSITIVE_INFINITY;
    /** Round-level choice (see setRemineWhenUpdateDearer); NaN when off. */
    private double roundChoiceKappa = Double.NaN;
    /** Sequence reads of the last round that updated, -1 before any. */
    private long lastUpdateReads = -1;
    /** Sequence reads of the last round mined in full (the first round or a remine), and its number of sequences. */
    private long lastScratchReads = -1;
    private long lastScratchSequences = -1;
    private final long deadlineNanos;
    private final long maxExpansions;
    private int deadlineCountdown;
    private final GrowingDatabase db;
    /** Sequences of the initial database, n0. */
    private final int initialSequences;
    /** Whether some batch so far extended an old sequence. */
    private boolean extensionSeen;
    private List<SelectorDecision> selectorLog;
    /** Two-path measurement: count, at every selector decision, the unchanged-sequence reads of both paths. */
    private boolean twoPathMeasurement;
    /** Recursion depth of expand: 0 outside it (steps A to D), 1 inside the expansion of a node, and so on. */
    private int expandDepth;
    /** While counting a path without taking it: reads go to dryReads, nothing else changes. */
    private boolean dryRun;
    private long dryReads;
    /** While measuring a path taken: unchanged-sequence reads made at depth measureMaxDepth or less. */
    private boolean measuring;
    private int measureMaxDepth;
    private long measuredReads;
    /** Decisions to re-expand whose re-expansion in step D is still to be measured. */
    private final Map<Node, SelectorDecision> pendingReexpansions = new HashMap<>();

    private final Node root = new Node(Pattern.empty(), new int[0][], -1, false, 0, 0, null);
    private Map<Pattern, Node> tree = new LinkedHashMap<>();
    private Map<Node, Long> records = new LinkedHashMap<>();
    /** Records holding a look-ahead cap that covers regular items only: the earliest round such a cap was taken. */
    private Map<Node, Integer> cappedSince = new HashMap<>();
    /** Per item, whether it was regular after the previous round; read only with the look-ahead bound. */
    private boolean[] itemRegularBefore = new boolean[0];
    private long roundItemsTurnedRegular;
    /** The last round in which an item that existed before turned from irregular to regular; -1 if none. */
    private int lastRegularityGain = -1;
    private static final int NOT_CAPPED = Integer.MAX_VALUE;
    private long pruningThreshold;
    private List<Node> topK = new ArrayList<>();
    private IncrementalStatistics stats = new IncrementalStatistics();

    // ----- state of the round in progress -----
    private PriorityQueue<Node> heap;
    private long theta;
    private long floor;
    /** False when no round keeps a tree or records (REMINE_EVERY_ROUND_STATELESS). */
    private final boolean keepsState;

    // ----- buffers reused across recursion levels, sized by the number of items -----
    private int bufferItems;
    private long[] seqPeuI;
    private long[] seqPeuS;
    private long[] seqLaI;
    private long[] seqLaS;
    private int[] seqVisitI;
    private int[] seqVisitS;
    private int[] seqActI;
    private int[] seqActS;
    private int seqNumI;
    private int seqNumS;
    private long[] gPeuI;
    private long[] gPeuS;
    private long[] gLaI;
    private long[] gLaS;
    private int[] gMarkI;
    private int[] gMarkS;
    private int[] gActI;
    private int[] gActS;
    private int gNumI;
    private int gNumS;
    private long[] evtMaxUtil = new long[16];
    private int[] evtMaxPos = new int[16];
    private int laMode;
    private long laThreshold;
    private int laLastItem;
    private static final int LA_SWU = 1;
    private static final int LA_ALLOWED_SWU = 2;
    private static final int LA_NEIGHBOURS = 3;

    public FastIncrementalMiner(SequenceDatabase initial, int k, long maxReg, FastCoreConfig config) {
        this(initial, k, maxReg, k, config, Options.all());
    }

    public FastIncrementalMiner(SequenceDatabase initial, int k, long maxReg, int kPrime, FastCoreConfig config,
                                Options options) {
        this(initial, k, maxReg, kPrime, config, options, 0L);
    }

    /** Thrown when a round passes the time or work limit given to the miner; the statistics so far stay readable. */
    public static final class TimeLimitExceeded extends RuntimeException {
        private final transient IncrementalStatistics statistics;

        TimeLimitExceeded(IncrementalStatistics statistics) {
            super("the time limit was reached");
            this.statistics = statistics;
        }

        /** The counts of the round that was stopped, up to the moment it stopped. */
        public IncrementalStatistics statistics() {
            return statistics;
        }
    }

    /**
     * As the six-argument form, with a time limit for measuring tools: a
     * round still running at System.nanoTime() == deadlineNanos stops with
     * {@link TimeLimitExceeded}; zero means no limit. The miner is unusable
     * after that.
     */
    public FastIncrementalMiner(SequenceDatabase initial, int k, long maxReg, int kPrime, FastCoreConfig config,
                                Options options, long deadlineNanos) {
        this(initial, k, maxReg, kPrime, config, options, deadlineNanos, 0L);
    }

    /**
     * As the seven-argument form, with a work limit as well: a round stops
     * with {@link TimeLimitExceeded} once it has expanded maxExpansions nodes;
     * zero means no limit. Unlike a time limit, this stops every run at the
     * same point of a deterministic search, so counts of runs that differ
     * only in what they cut before a projection can be compared.
     */
    public FastIncrementalMiner(SequenceDatabase initial, int k, long maxReg, int kPrime, FastCoreConfig config,
                                Options options, long deadlineNanos, long maxExpansions) {
        this(initial, k, maxReg, kPrime, config, options, Update.DROP_AWARE, deadlineNanos, maxExpansions);
    }

    /** As the eight-argument form, with the update rule of a comparison method instead of the drop-aware one. */
    public FastIncrementalMiner(SequenceDatabase initial, int k, long maxReg, int kPrime, FastCoreConfig config,
                                Options options, Update updateRule, long deadlineNanos, long maxExpansions) {
        if (k <= 0) {
            throw new IllegalArgumentException("k must be positive");
        }
        if (kPrime < k) {
            throw new IllegalArgumentException("k' must be at least k, got k=" + k + " k'=" + kPrime);
        }
        if (!config.useRegularityPruning) {
            throw new IllegalArgumentException("the incremental update rests on regularity pruning; "
                    + "it cannot be switched off here");
        }
        if ((updateRule == Update.PREVIOUS_THRESHOLD_CERTIFIED || updateRule == Update.PREVIOUS_THRESHOLD_REPAIRED)
                && !certificateStated(config)) {
            throw new IllegalArgumentException("the certificate is stated for the PEU bound without co-occurrence "
                    + "values; got " + config);
        }
        if (updateRule == Update.PREVIOUS_THRESHOLD_REPAIRED && kPrime != k) {
            throw new IllegalArgumentException("the repair is stated for k' = k; got k=" + k + " k'=" + kPrime);
        }
        this.k = k;
        this.kPrime = kPrime;
        this.maxReg = maxReg;
        this.config = config;
        this.options = options;
        this.updateRule = updateRule;
        this.keepsState = updateRule != Update.REMINE_EVERY_ROUND_STATELESS;
        this.deadlineNanos = deadlineNanos;
        this.maxExpansions = maxExpansions;
        this.db = new GrowingDatabase(initial, config.useEucs);
        this.initialSequences = initial.size();
        firstRound();
    }

    /**
     * Makes the miner adaptive: a round whose batch touches more than the given fraction of the grown
     * database's sequences (|touched| / n, n counted after the batch) is not updated but mined from scratch
     * with the search of the first round, which also rebuilds the tree and the records for the rounds after.
     * Both ways are exact, so the top-k does not depend on the fraction; it only decides which way a round
     * takes. The default, positive infinity, never mines from scratch.
     */
    public void setRemineAboveTouchedFraction(double fraction) {
        if (Double.isNaN(fraction) || fraction < 0) {
            throw new IllegalArgumentException("the fraction must be a number at least 0, got " + fraction);
        }
        this.remineAboveTouchedFraction = fraction;
    }

    /** Counts of the last round. */
    public IncrementalStatistics statistics() {
        return stats;
    }

    /** The top-k of the last round, in ranking order. */
    public List<CandidateNode> topK() {
        List<CandidateNode> out = new ArrayList<>();
        for (Node n : topK) {
            out.add(new CandidateNode(n.pattern, n.bound, n.u, tracker(n.occ)));
        }
        return out;
    }

    /**
     * The full state after the last round, in the form the other miners
     * hand over: the top-k, the thresholds, the tracked tree and the
     * pruned-branch records. Built on demand; the miner keeps its own copy.
     */
    public MiningResult result() {
        List<CandidateNode> top = topK();
        double thetaFinal = top.size() == k ? top.get(k - 1).getUSD() : 0.0;
        Map<Pattern, CandidateNode> treeOut = new LinkedHashMap<>();
        for (Node n : tree.values()) {
            treeOut.put(n.pattern, new CandidateNode(n.pattern, n.bound, n.u, tracker(n.occ)));
        }
        Map<Pattern, Double> recordsOut = new LinkedHashMap<>();
        for (Map.Entry<Node, Long> e : records.entrySet()) {
            recordsOut.put(e.getKey().pattern, (double) e.getValue());
        }
        return new MiningResult(top, thetaFinal, pruningThreshold, maxReg, treeOut, recordsOut);
    }

    /**
     * What the miner holds, counted in entries rather than bytes, so the
     * memory its structures need can be estimated on any machine: the row
     * positions allocated and in use (24 bytes each: item, utility, remaining
     * utility, event), the entries of the inverted index and of the tracked
     * nodes' occurrence lists (4 bytes each), the slots of the two
     * co-occurrence maps (16 bytes each), the pair regularity cache, the tree
     * and the records.
     */
    public Map<String, Long> footprint() {
        Map<String, Long> out = new LinkedHashMap<>();
        out.put("sequences", (long) db.numSeq);
        out.put("items", (long) db.numItems);
        out.put("rowPositionsAllocated", (long) db.items.length);
        out.put("rowPositionsUsed", (long) db.posUsed);
        long inverted = 0;
        for (int x = 0; x < db.numItems; x++) {
            inverted += db.itemOcc[x].size();
        }
        out.put("invertedIndexEntries", inverted);
        out.put("pairSlots", db.maintainPairs ? (long) db.pairSameEvent.capacity() + db.pairLaterEvent.capacity() : 0L);
        out.put("pairEntries", db.maintainPairs ? (long) db.pairSameEvent.size() + db.pairLaterEvent.size() : 0L);
        out.put("pairRegularityCacheEntries", (long) db.pairRegularityCacheSize());
        long occurrences = 0;
        for (Node n : tree.values()) {
            occurrences += n.occ.size();
        }
        out.put("treeNodes", (long) tree.size());
        out.put("treeOccurrenceEntries", occurrences);
        out.put("records", (long) records.size());
        return out;
    }

    private static RegularityTracker tracker(OccurrenceList occ) {
        RegularityTracker t = new RegularityTracker();
        for (int i = 0; i < occ.size(); i++) {
            t.insertOccurrence(occ.get(i));
        }
        return t;
    }

    // ============================ ROUNDS ============================

    private void beginRound() {
        stats = new IncrementalStatistics();
        stats.memoState = !memoGated ? "off" : memoClosed ? "closed" : memoOpen ? "open" : "waiting";
        pendingReexpansions.clear();
        stats.itemsTurnedRegular = roundItemsTurnedRegular;
        stats.strategy2Active = strategy2Active();
        stats.ldbSequences = db.ldbCount();
        stats.ndbSequences = db.numSeq - db.ldbCount();
        heap = new PriorityQueue<>(RANKING.reversed());
        theta = 0;
        ensureBuffers();
    }

    private void endRound(Map<Pattern, Node> newTree, Map<Node, Long> newRecords) {
        if (projectionCacheOn) {
            projectionCache.keySet().removeIf(n -> newTree.get(n.pattern) != n); // a node out of the tree is never re-expanded
        }
        cappedSince = roundCappedSince;
        List<Node> held = new ArrayList<>(heap);
        held.sort(RANKING);
        topK = new ArrayList<>(held.subList(0, Math.min(k, held.size())));
        pruningThreshold = heap.size() == kPrime ? theta : 0;
        tree = newTree;
        records = newRecords;
        stats.treeSize = tree.size();
        stats.records = records.size();
        if (memoOpen) {
            memoRoundsOpen++;
            memoEntries += stats.notedIrregular;
            memoHits += stats.skippedKnownIrregular;
            if (memoClosing && memoRoundsOpen >= 2 && memoHits < memoEntries) {
                closeMemo(); // it has held more extensions than it has saved looks: back to T3 for good
            }
        }
        if (memoGated && !memoClosed && stats.reexpandedParents > 0) {
            memoOpen = true; // read and written from the next round on
        }
    }

    private Map<Pattern, Node> roundTree;
    private Map<Node, Long> roundRecords;
    private Map<Node, Integer> roundCappedSince;
    private Set<Node> resetParents = new LinkedHashSet<>();

    private void firstRound() {
        beginRound();
        roundTree = new LinkedHashMap<>();
        roundRecords = new LinkedHashMap<>();
        roundCappedSince = new HashMap<>();
        noteRegularityGains();
        floor = 0;
        expand(root, rootProjection(), false);
        endRound(roundTree, roundRecords);
        noteScratchReads();
    }

    /**
     * One growth round: the database becomes the grown version (customers
     * keep their order, new ones come at the end, every old sequence is a
     * prefix of its new version), and the top-k, tree and records are
     * updated to it.
     */
    public void update(SequenceDatabase grown) {
        db.applyRound(grown);
        if (db.extendedSequences > 0) {
            extensionSeen = true;
        }
        noteRegularityGains();
        boolean dearer = updateLooksDearer();
        if (updateRule == Update.REMINE_EVERY_ROUND || updateRule == Update.REMINE_EVERY_ROUND_STATELESS
                || (db.numSeq > 0 && (double) db.ldbCount() / db.numSeq > remineAboveTouchedFraction) || dearer) {
            beginRound();
            stats.roundChoiceRemined = dearer;
            remineFromScratch();
            noteScratchReads();
            return;
        }
        beginRound();
        Map<Node, Long> priorRecords = records;
        Map<Node, Integer> priorCapped = cappedSince;
        Map<Pattern, Node> priorTree = tree;
        for (Node n : priorTree.values()) {
            n.priorKids = n.kids;
            n.kids = new HashMap<>();
        }
        root.priorKids = root.kids;
        root.kids = new HashMap<>();
        roundTree = new LinkedHashMap<>();
        roundRecords = new LinkedHashMap<>();
        roundCappedSince = new HashMap<>();
        resetParents = new LinkedHashSet<>();

        // --- Step A: refresh the touched nodes from the touched sequences, take the floor ---
        Map<Node, InstanceList> touched = new LinkedHashMap<>();
        InstanceList rootLdb = new InstanceList(db.ldbCount());
        for (int i = 0; i < db.ldbCount(); i++) {
            rootLdb.add(db.ldbAt(i), -1, 0L);
        }
        refreshBelow(root, rootLdb, touched);
        stats.refreshedTouched = touched.size();
        stats.refreshedUntouched = priorTree.size() - touched.size();
        if (updateRule == Update.DROP_AWARE_WITH_FLOOR) {
            floor = safeFloor(priorTree.values());
        } else if (updateRule == Update.DROP_AWARE) {
            floor = 0;
        } else {
            floor = pruningThreshold;
        }
        stats.floor = floor;
        stats.thresholdDrop = floor < pruningThreshold;
        if (updateRule == Update.PREVIOUS_THRESHOLD_OR_REMINE && previousTopKLostRegularity()) {
            remineFromScratch();
            return;
        }

        // --- Step B: keep, cut and record the tracked nodes, parents before children ---
        List<Node> frontier = new ArrayList<>();
        for (Node child : sortedKids(root.priorKids)) {
            keepOrCut(child, root, touched, frontier);
        }

        // --- Step C: discover new candidates from the root and from the touched nodes kept ---
        discover(root, rootLdb, priorRecords, priorCapped);
        for (Node t : frontier) {
            discover(t, touched.get(t), priorRecords, priorCapped);
        }

        // --- Step D: re-expand the parents whose record reaches the cut, or whose record step C found
        // too loose (see evaluateNew); carry the others ---
        for (Map.Entry<Node, Long> entry : priorRecords.entrySet()) {
            Node parent = entry.getKey();
            if (!parent.isRoot() && roundTree.get(parent.pattern) != parent) {
                continue; // the parent left the tree: its own cut covers its subtree (see the definition-based miner)
            }
            boolean reset = resetParents.contains(parent);
            if (reset || reexpandsForRecord(entry.getValue())) {
                if (reset) {
                    stats.resetParents++;
                }
                stats.reexpandedParents++;
                long before = roundTree.size();
                reexpandMeasured(parent);
                stats.createdInStepD += roundTree.size() - before;
            } else {
                stats.recordsCarried++;
                record(parent, entry.getValue(), priorCapped.getOrDefault(parent, NOT_CAPPED));
            }
        }
        // A parent marked in step C but holding no record from the previous round is re-expanded too:
        // its candidate was skipped in step C and is found only here.
        for (Node parent : resetParents) {
            if (!priorRecords.containsKey(parent)) {
                stats.resetParents++;
                stats.resetParentsWithoutRecord++;
                stats.reexpandedParents++;
                long before = roundTree.size();
                reexpandMeasured(parent);
                stats.createdInStepD += roundTree.size() - before;
                stats.createdByResetWithoutRecord += roundTree.size() - before;
            }
        }
        endRound(roundTree, roundRecords);
        if (updateRule == Update.PREVIOUS_THRESHOLD_CERTIFIED && !certifiesExactTopK()) {
            stats.certificateFailed = true;
            heap = new PriorityQueue<>(RANKING.reversed());
            theta = 0;
            remineFromScratch();
        }
        lastUpdateReads = stats.ldbSequenceVisits + stats.ndbSequenceVisits;
        if (updateRule == Update.PREVIOUS_THRESHOLD_REPAIRED && !certifiesExactTopK()) {
            if (topK.size() < k) {
                stats.certificateFailed = true;
                heap = new PriorityQueue<>(RANKING.reversed());
                theta = 0;
                remineFromScratch();
            } else {
                repairUncertified();
            }
        }
    }

    /**
     * Repairs a round the certificate does not certify, the top-k holding k patterns with k-th utility u_k.
     *
     * <p>Every tracked node whose record reaches u_k (the root included) has its record dropped and is re-expanded
     * over its full projection, its tracked children skipped, with the cut max(u_k, admission threshold). The
     * re-expansion re-evaluates every untracked extension of the node exactly, so the dropped record is rebuilt
     * from the cuts it makes; their subtrees are covered as in any expansion.
     *
     * <p>One pass suffices. With k' = k the queue is full and its threshold is u_k when the repair starts, and it
     * only rises, to u'_k at the end. Every record made during the repair is a cut below the cut at that moment,
     * which is at most u'_k; every record not dropped is below u_k <= u'_k. So after the pass every record is below
     * u'_k, the certificate holds, and the top-k is exact. Cutting against u_k loses nothing of the exact top-k:
     * u_k is the utility of k regular patterns, so the exact k-th utility is at least u_k, and the cut is strict.
     * {@code stats.certifiedAfterRepair} holds the certificate read after the pass, which the theorem says is
     * always true; the tests check it.
     */
    private void repairUncertified() {
        long uk = topK.get(k - 1).u;
        List<Node> parents = new ArrayList<>();
        for (Map.Entry<Node, Long> e : records.entrySet()) {
            if (e.getValue() >= uk) {
                parents.add(e.getKey());
            }
        }
        parents.sort(Comparator.comparing((Node n) -> n.isRoot() ? 0 : 1).thenComparing(n -> n.pattern));
        floor = uk;
        roundTree = tree;
        roundRecords = records;
        for (Node parent : parents) {
            if (!parent.isRoot() && roundTree.get(parent.pattern) != parent) {
                continue;
            }
            roundRecords.remove(parent);
            stats.repairedParents++;
            expand(parent, fullProjection(parent), true);
        }
        List<Node> held = new ArrayList<>(heap);
        held.sort(RANKING);
        topK = new ArrayList<>(held.subList(0, Math.min(k, held.size())));
        pruningThreshold = heap.size() == kPrime ? theta : 0;
        stats.treeSize = tree.size();
        stats.records = records.size();
        stats.certifiedAfterRepair = certifiesExactTopK();
    }

    /**
     * Makes the drop-aware update choose, before each round, between updating and mining from scratch: the round
     * is mined from scratch when kappa times the sequence reads of the last round that updated exceeds the reads of
     * the last full mining scaled to the current number of sequences. Every quantity is a count, so the choice is
     * the same on every machine; kappa is the cost of one read of the update relative to one read of a full mining,
     * a constant fixed before the measurement. Before any round has updated, the round updates. Exact either way:
     * both paths are exact.
     */
    public void setRemineWhenUpdateDearer(double kappa) {
        if (updateRule != Update.DROP_AWARE) {
            throw new IllegalArgumentException("the round-level choice is stated for the drop-aware update");
        }
        if (!(kappa > 0)) {
            throw new IllegalArgumentException("kappa must be positive, got " + kappa);
        }
        roundChoiceKappa = kappa;
    }

    /** The round-level choice: see {@link #setRemineWhenUpdateDearer}. */
    private boolean updateLooksDearer() {
        if (Double.isNaN(roundChoiceKappa) || lastUpdateReads < 0 || lastScratchReads < 0) {
            return false;
        }
        double scratch = (double) lastScratchReads * db.numSeq / lastScratchSequences;
        return roundChoiceKappa * lastUpdateReads > scratch;
    }

    private void noteScratchReads() {
        lastScratchReads = stats.ldbSequenceVisits + stats.ndbSequenceVisits;
        lastScratchSequences = db.numSeq;
    }

    /**
     * Diagnostics of the pruned-branch records held after the last round, for measuring how loose they are: one per
     * record, with the node's pattern, the patterns of its tracked children, the record value, its exact cover and the
     * rounds since the node's last expansion (-1 when never expanded, a node kept on its node condition).
     *
     * <p>The exact cover of the record of t is the largest PEU, on the database now, over the extensions of t that are
     * not tracked and are regular: each regular untracked extension heads a subtree the record must bound, and its PEU
     * bounds that subtree; an irregular one heads an irregular subtree, which needs no bound. Computed by a dry run:
     * nothing is counted, recorded, created or changed. PEU configurations without co-occurrence values only; for
     * others the method refuses.
     */
    public List<RecordDiagnostic> recordDiagnostics() {
        if (!certificateStated(config)) {
            throw new IllegalStateException("record diagnostics are stated for the PEU bound without co-occurrence values");
        }
        List<RecordDiagnostic> out = new ArrayList<>();
        boolean wasDry = dryRun;
        dryRun = true;
        try {
            for (Map.Entry<Node, Long> e : records.entrySet()) {
                Node t = e.getKey();
                Set<Pattern> kids = new java.util.HashSet<>();
                for (Node c : t.kids.values()) {
                    kids.add(c.pattern);
                }
                out.add(new RecordDiagnostic(t.pattern, kids, e.getValue(), exactCover(t),
                        t.lastExpanded < 0 ? -1 : db.round - t.lastExpanded));
            }
        } finally {
            dryRun = wasDry;
        }
        return out;
    }

    /** One record, see {@link #recordDiagnostics()}. */
    public static final class RecordDiagnostic {
        public final Pattern parent;
        public final Set<Pattern> trackedChildren;
        public final long value;
        public final long exactCover;
        public final int roundsSinceExpanded;

        RecordDiagnostic(Pattern parent, Set<Pattern> trackedChildren, long value, long exactCover,
                         int roundsSinceExpanded) {
            this.parent = parent;
            this.trackedChildren = trackedChildren;
            this.value = value;
            this.exactCover = exactCover;
            this.roundsSinceExpanded = roundsSinceExpanded;
        }
    }

    /** See {@link #recordDiagnostics()}; called with dryRun set. */
    private long exactCover(Node t) {
        InstanceList projected;
        if (t.isRoot()) {
            projected = rootProjection();
        } else {
            projected = new InstanceList(t.occ.size());
            for (int i = 0; i < t.occ.size(); i++) {
                matchInto(t.itemsets, t.occ.get(i) - 1, projected);
            }
        }
        if (projected.size == 0) {
            return 0;
        }
        computeBoundsPeu(projected, false);
        int[][] items = {sortedActive(gActI, gNumI), sortedActive(gActS, gNumS)};
        long[][] peu = new long[2][];
        for (int pass = 0; pass < 2; pass++) {
            long[] src = pass == 0 ? gPeuI : gPeuS;
            peu[pass] = new long[items[pass].length];
            for (int j = 0; j < items[pass].length; j++) {
                peu[pass][j] = src[items[pass][j]];
            }
        }
        resetGlobalAccumulators();
        long cover = 0;
        for (int pass = 0; pass < 2; pass++) {
            boolean iExt = pass == 0;
            for (int j = 0; j < items[pass].length; j++) {
                int it = items[pass][j];
                if (peu[pass][j] <= cover || t.kids.containsKey(code(it, iExt)) || !db.itemRegular(it, maxReg)) {
                    continue;
                }
                if (regularExtension(projected, it, iExt)) {
                    cover = peu[pass][j];
                }
            }
        }
        return cover;
    }

    /** Whether the extension of the projected pattern by the item is regular on the database now; reads nothing counted. */
    private boolean regularExtension(InstanceList parent, int candidate, boolean isIExt) {
        InstanceList next = new InstanceList(64);
        int last = -1;
        int i = 0;
        while (i < parent.size) {
            int s = parent.sid[i];
            int start = i;
            while (i < parent.size && parent.sid[i] == s) {
                i++;
            }
            int before = next.size;
            projectSequence(parent, start, i, s, candidate, isIExt, next);
            if (next.size > before) {
                if ((last < 0 ? s + 1 : s - last) > maxReg) {
                    return false;
                }
                last = s;
            }
        }
        return last >= 0 && db.numSeq - last <= maxReg;
    }

    /** Whether {@link #certifiesExactTopK()} is stated for this configuration. */
    static boolean certificateStated(FastCoreConfig config) {
        return config.bound == FastCoreConfig.Bound.PEU && !config.useEucs;
    }

    /**
     * The largest value among the pruned-branch records held after the last round, 0 when there is none.
     */
    public long largestRecord() {
        long largest = 0;
        for (long v : records.values()) {
            largest = Math.max(largest, v);
        }
        return largest;
    }

    /**
     * A sufficient condition, checked after any round, for the reported top-k to be the exact top-k of the
     * grown database: the top-k holds k patterns and every pruned-branch record is below the k-th utility.
     *
     * <p>Why it suffices. Every pattern the miner does not track after the round is regular-cut (its subtree
     * is irregular, regularity being anti-monotone under the gap definition) or lies below a cut whose value
     * is held, as the largest such value, in the record of a tracked node (the invariant the exactness of
     * DROP_AWARE rests on; recording does not depend on the update rule, and records carried from an earlier
     * round stay covers because untouched patterns keep their utility and touched ones are found in step C).
     * The record values are bounds that do not depend on the threshold, so every untracked regular pattern has
     * a utility at most the largest record R. Let u_k be the k-th utility reported. The reported patterns are
     * regular with exact utilities, so the exact k-th utility is at least u_k. A pattern of the exact top-k
     * has utility at least u_k > R, so it is tracked; a tracked node of utility at least u_k reaches the heap
     * (admission compares with a threshold that never exceeds u_k), so the reported top-k is the exact one,
     * ties included, both being ordered by the same ranking. With R >= u_k nothing is claimed.
     *
     * <p>Stated for the PEU bound without co-occurrence values (see {@link #certificateStated}): under the
     * look-ahead bound a record holds min(PEU, c), which covers only part of the cut subtree; for other
     * configurations the method returns false.
     */
    public boolean certifiesExactTopK() {
        if (!certificateStated(config) || topK.size() < k) {
            return false;
        }
        return largestRecord() < topK.get(k - 1).u;
    }

    /** Re-expands a parent in step D; under two-path measurement, a re-expansion the selector chose is also measured. */
    private void reexpandMeasured(Node parent) {
        SelectorDecision decision = twoPathMeasurement ? pendingReexpansions.remove(parent) : null;
        if (decision == null) {
            expand(parent, fullProjection(parent), true);
            return;
        }
        decision.reexpandReadsCountedBeforeTaken = dryReexpansionReads(parent)[0];
        long unchanged0 = stats.ndbSequenceVisits;
        long touched0 = stats.ldbSequenceVisits;
        long tree0 = roundTree.size();
        phaseNs = new long[PHASES];
        phaseCandidates = 0;
        long start = System.nanoTime();
        startMeasuring(1);
        try {
            InstanceList projection = fullProjection(parent);
            phaseNs[PHASE_PROJECTION] = System.nanoTime() - start;
            phaseDepth = expandDepth + 1;
            expand(parent, projection, true);
        } finally {
            phaseDepth = -1;
            decision.readsTaken = stopMeasuring();
            decision.pathNs = System.nanoTime() - start;
            decision.pathUnchangedReads = stats.ndbSequenceVisits - unchanged0;
            decision.pathTouchedReads = stats.ldbSequenceVisits - touched0;
            decision.phaseNs = phaseNs;
            decision.candidatesCollected = phaseCandidates;
            decision.nodesCreated = roundTree.size() - tree0;
        }
    }

    /**
     * Phases of one re-expansion taken under two-path measurement, at the parent's own level: building the parent's
     * full projection, the bound pass over it, collecting the candidates, projecting the candidates (their own
     * acceptance included), and expanding the subtrees of the children kept.
     */
    static final int PHASE_PROJECTION = 0, PHASE_BOUNDS = 1, PHASE_COLLECT = 2, PHASE_CANDIDATES = 3, PHASE_SUBTREES = 4,
            PHASES = 5;
    /** Depth of the parent whose re-expansion is being timed, -1 when none. */
    private int phaseDepth = -1;
    private long[] phaseNs;
    private long phaseCandidates;

    /**
     * Notes whether an item that existed after the previous round has turned
     * from irregular to regular, and counts such items. Only an occurrence
     * gained in an extended sequence can do that: appending new sequences
     * never shortens a gap. An item's regularity also changes without a gain
     * (its trailing gap widens), so every item is read: one look-up each. The
     * round of the last gain is needed only when the look-ahead bound counts
     * regular items alone; the count is kept under every configuration, as
     * the check that growth appended new sequences only.
     */
    private void noteRegularityGains() {
        boolean[] now = new boolean[db.numItems];
        long gained = 0;
        for (int x = 0; x < now.length; x++) {
            now[x] = db.itemRegular(x, maxReg);
            if (now[x] && x < itemRegularBefore.length && !itemRegularBefore[x]) {
                gained++;
                lastRegularityGain = db.round;
            }
        }
        itemRegularBefore = now;
        roundItemsTurnedRegular = gained;
    }

    /** Whether step D re-expands a parent for its record, under the update rule and the options. */
    private boolean reexpandsForRecord(long recordValue) {
        if (updateRule != Update.DROP_AWARE_WITH_FLOOR && updateRule != Update.DROP_AWARE) {
            return false;
        }
        if (recordValue >= cut()) {
            return true;
        }
        return !options.selectiveReexpansion && stats.thresholdDrop;
    }

    /** Whether a pattern of the previous top-k is not regular on the grown database (read after step A). */
    private boolean previousTopKLostRegularity() {
        for (Node n : topK) {
            if (n.occ.reg(db.numSeq) > maxReg) {
                return true;
            }
        }
        return false;
    }

    /** Drops the tree and the records and mines the grown database as the first round does. */
    private void remineFromScratch() {
        stats.remined = true;
        root.priorKids = new HashMap<>();
        root.kids = new HashMap<>();
        roundTree = new LinkedHashMap<>();
        roundRecords = new LinkedHashMap<>();
        roundCappedSince = new HashMap<>();
        resetParents = new LinkedHashSet<>();
        floor = 0;
        expand(root, rootProjection(), false);
        endRound(roundTree, roundRecords);
    }

    private void checkDeadline() {
        if (deadlineNanos != 0 && --deadlineCountdown <= 0) {
            deadlineCountdown = 256;
            if (System.nanoTime() - deadlineNanos >= 0) {
                throw new TimeLimitExceeded(stats);
            }
        }
    }

    private long cut() {
        return Math.max(floor, theta);
    }

    private static List<Node> sortedKids(Map<Integer, Node> kids) {
        List<Node> list = new ArrayList<>(kids.values());
        list.sort(Comparator.comparing(n -> n.pattern));
        return list;
    }

    /** The k'-th largest utility among the tracked nodes regular on the grown database, or zero. */
    private long safeFloor(Iterable<Node> nodes) {
        List<Long> regular = new ArrayList<>();
        for (Node n : nodes) {
            if (n.occ.reg(db.numSeq) <= maxReg) {
                regular.add(n.u);
            }
        }
        if (regular.size() < kPrime) {
            return 0;
        }
        regular.sort(Comparator.reverseOrder());
        return regular.get(kPrime - 1);
    }

    // ============================ STEP A ============================

    /**
     * Walks the tracked children of a node that the batch touched (or of the
     * root), carrying the projection over the touched sequences. Only the
     * children whose item follows the node in a touched sequence can be
     * touched; the others are not even projected.
     */
    private void refreshBelow(Node t, InstanceList ldbProjection, Map<Node, InstanceList> touched) {
        if (t.priorKids.isEmpty()) {
            return;
        }
        computeBoundsPeu(ldbProjection, true);
        List<Node> touchedKids = new ArrayList<>();
        for (Node child : sortedKids(t.priorKids)) {
            boolean present = child.iExt ? gMarkI[child.item] != -1 : gMarkS[child.item] != -1;
            if (present) {
                touchedKids.add(child); // the others are untouched, and so are their whole subtrees
            }
        }
        resetGlobalAccumulators();
        for (Node child : touchedKids) {
            InstanceList projection = project(ldbProjection, child.item, child.iExt, true);
            if (projection.size == 0) {
                continue;
            }
            refreshNode(child, projection);
            touched.put(child, projection);
            refreshBelow(child, projection, touched);
        }
    }

    /**
     * Replaces, in a touched node, the contribution of every touched
     * sequence: an added sequence contributes for the first time; an extended
     * one loses what its old version contributed and gains what its new one
     * does. The old version's contribution is read off the same rows cut at
     * the old end: the best prefix utility of an instance ending in the old
     * part depends only on earlier events, and the utility remaining after a
     * position of the old part is the new one minus what was appended.
     */
    private void refreshNode(Node node, InstanceList projection) {
        int i = 0;
        while (i < projection.size) {
            int s = projection.sid[i];
            int start = i;
            long newMax = 0;
            long oldMax = -1;
            int oldEnd = db.isNew(s) ? -1 : db.oldPosEnd(s);
            while (i < projection.size && projection.sid[i] == s) {
                newMax = Math.max(newMax, projection.pref[i]);
                if (projection.pos[i] < oldEnd) {
                    oldMax = Math.max(oldMax, projection.pref[i]);
                }
                i++;
            }
            int firstPos = projection.pos[start];
            long ruNew = db.remUtils[firstPos];
            node.u += newMax;
            node.bound += newMax + ruNew;
            if (oldMax >= 0) {
                long ruOld = db.remUtils[firstPos] - db.appendedUtility(s);
                node.u -= oldMax;
                node.bound -= oldMax + ruOld;
            } else if (node.occ.isEmpty() || node.occ.last() < s + 1) {
                node.occ.append(s + 1);
            } else {
                node.occ.insert(s + 1);
            }
        }
    }

    // ============================ STEP B ============================

    private void keepOrCut(Node node, Node parent, Map<Node, InstanceList> touched, List<Node> frontier) {
        if (memoActive() && node.occ.reg(db.numSeq) > maxReg) {
            stats.stepBCutByRegularity++;
            noteIrregular(parent, node.item, node.iExt);
            return; // irregular now, and so forever and below: neither a record nor a later look is needed
        }
        if (regularRecordsOnly && node.bound < cut() && node.occ.reg(db.numSeq) > maxReg) {
            stats.stepBCutByRegularity++;
            stats.recordsSkippedAsIrregular++;
            return; // irregular, and so is its subtree: nothing for a record to bound
        }
        if (node.bound < cut()) {
            stats.stepBCutByBound++;
            record(parent, node.bound);
            return;
        }
        if (node.occ.reg(db.numSeq) > maxReg) {
            stats.stepBCutByRegularity++;
            return;
        }
        attach(node, parent);
        admit(node);
        if (touched.containsKey(node)) {
            frontier.add(node);
        }
        for (Node child : sortedKids(node.priorKids)) {
            keepOrCut(child, node, touched, frontier);
        }
    }

    private void attach(Node node, Node parent) {
        if (!keepsState) {
            return;
        }
        roundTree.put(node.pattern, node);
        parent.kids.put(code(node.item, node.iExt), node);
    }

    // ============================ STEP C ============================

    /**
     * New candidates below a touched node kept in the tree, or below the
     * root: one-step extensions by an item that follows the node in a touched
     * sequence, not tracked before. Each is evaluated exactly on the grown
     * database, reading the unchanged sequences only when needed; one that
     * survives is tracked and its subtree traversed in full.
     */
    private void discover(Node t, InstanceList ldbProjection, Map<Node, Long> priorRecords,
                          Map<Node, Integer> priorCapped) {
        if (ldbProjection == null || ldbProjection.size == 0) {
            return;
        }
        computeBoundsPeu(ldbProjection, false);
        int[] itemsI = sortedActive(gActI, gNumI);
        int[] itemsS = sortedActive(gActS, gNumS);
        long[] ldbPeuI = new long[itemsI.length];
        long[] ldbPeuS = new long[itemsS.length];
        for (int j = 0; j < itemsI.length; j++) {
            ldbPeuI[j] = gPeuI[itemsI[j]];
        }
        for (int j = 0; j < itemsS.length; j++) {
            ldbPeuS[j] = gPeuS[itemsS[j]];
        }
        resetGlobalAccumulators();
        boolean hasRecord = priorRecords.containsKey(t);
        long priorRecord = priorRecords.getOrDefault(t, 0L);
        int priorCappedRound = priorCapped.getOrDefault(t, NOT_CAPPED);
        // Candidates whose record no longer cuts them, with the unchanged sequences each would read.
        List<long[]> loose = new ArrayList<>();
        long b = 0;
        for (int pass = 0; pass < 2; pass++) {
            boolean iExt = pass == 0;
            int[] its = iExt ? itemsI : itemsS;
            long[] ldbPeu = iExt ? ldbPeuI : ldbPeuS;
            for (int j = 0; j < its.length; j++) {
                int x = its[j];
                int c = code(x, iExt);
                if (t.priorKids.containsKey(c) || t.kids.containsKey(c)) {
                    continue; // tracked before: handled in step B
                }
                long before = roundTree.size();
                long unread = evaluateNew(t, x, iExt, ldbProjection, ldbPeu[j], priorRecord, priorCappedRound,
                        hasRecord, false);
                stats.discoveredInStepC += roundTree.size() - before;
                if (unread >= 0) {
                    loose.add(new long[] {x, iExt ? 1 : 0, ldbPeu[j], unread});
                    b += unread;
                }
            }
        }
        if (loose.isEmpty()) {
            return;
        }
        // The record of t no longer cuts these candidates. Re-expanding t once in step D reads the unchanged
        // sequences of its projection (a); reading them per candidate reads, for each, the unchanged
        // sequences holding t and its item (b). The cheaper path is taken; a tie re-expands t, which also
        // rebuilds its record from exact values. Both counts are exact at this point; no constant is tuned.
        long a = unchangedInProjection(t);
        boolean reexpand = options.selectorRule.reexpand(a, b, t.isRoot());
        stats.selectorA += a;
        stats.selectorB += b;
        SelectorDecision decision = null;
        if (selectorLog != null || twoPathMeasurement) {
            int[] items = new int[loose.size()];
            for (int i = 0; i < items.length; i++) {
                items[i] = db.orig((int) loose.get(i)[0]);
            }
            decision = new SelectorDecision(db.round, t.pattern, items, a, b, reexpand);
            decision.root = t.isRoot();
            if (twoPathMeasurement) {
                long[] dry = dryReexpansionReads(t);
                decision.reexpandReadsCounted = dry[0];
                decision.reexpandProjectedChildren = dry[1];
                decision.readCandidatesCounted = b;
            }
            if (selectorLog != null) {
                selectorLog.add(decision);
            }
        }
        if (reexpand) {
            stats.selectorReexpand++;
            resetParents.add(t);
            if (twoPathMeasurement) {
                pendingReexpansions.put(t, decision);
            }
            return;
        }
        stats.selectorPerCandidate++;
        long unchanged0 = stats.ndbSequenceVisits;
        long touched0 = stats.ldbSequenceVisits;
        long start = System.nanoTime();
        startMeasuring(0);
        for (long[] l : loose) {
            long before = roundTree.size();
            evaluateNew(t, (int) l[0], l[1] == 1, ldbProjection, l[2], priorRecord, priorCappedRound, hasRecord, true);
            stats.discoveredInStepC += roundTree.size() - before;
        }
        if (decision != null && twoPathMeasurement) {
            decision.readsTaken = stopMeasuring();
            decision.pathNs = System.nanoTime() - start;
            decision.pathUnchangedReads = stats.ndbSequenceVisits - unchanged0;
            decision.pathTouchedReads = stats.ldbSequenceVisits - touched0;
        }
    }

    private void startMeasuring(int maxDepth) {
        if (twoPathMeasurement) {
            measuring = true;
            measureMaxDepth = maxDepth;
            measuredReads = 0;
        }
    }

    private long stopMeasuring() {
        measuring = false;
        return measuredReads;
    }

    /**
     * The unchanged-sequence reads a re-expansion of t would make at its own level, counted without changing anything:
     * the matching of its projection (not for the root), the bound pass over it, and the projection of every candidate
     * that passes the checks and the bound, stopped where the expansion stops it (a gap above maxReg). Returns
     * {reads, candidates projected}. Mirrors expand and processExtension; the two-path tests compare it with the reads
     * of the re-expansion itself.
     */
    private long[] dryReexpansionReads(Node t) {
        long savedThreshold = laThreshold;
        int savedLastItem = laLastItem;
        int savedMode = laMode;
        dryRun = true;
        dryReads = 0;
        long projectedChildren = 0;
        try {
            InstanceList projected;
            if (t.isRoot()) {
                projected = rootProjection();
            } else {
                projected = new InstanceList(t.occ.size());
                for (int i = 0; i < t.occ.size(); i++) {
                    int s = t.occ.get(i) - 1;
                    countVisit(s);
                    matchInto(t.itemsets, s, projected);
                }
            }
            if (projected.size == 0) {
                return new long[] {dryReads, 0};
            }
            boolean lookAhead = config.bound == FastCoreConfig.Bound.LA_PEU || config.bound == FastCoreConfig.Bound.TSU;
            if (lookAhead) {
                laThreshold = cut();
                laLastItem = t.item;
                if (config.bound == FastCoreConfig.Bound.TSU) {
                    laMode = LA_SWU;
                } else if (config.useEucs && t.item >= 0) {
                    laMode = LA_NEIGHBOURS;
                } else {
                    laMode = LA_ALLOWED_SWU;
                }
                computeBoundsLookAhead(projected);
            } else {
                computeBoundsPeu(projected, false);
            }
            for (int pass = 0; pass < 2; pass++) {
                boolean iExt = pass == 0;
                long[] peu = iExt ? gPeuI : gPeuS;
                long[] la = iExt ? gLaI : gLaS;
                int[] sorted = iExt ? sortedActive(gActI, gNumI) : sortedActive(gActS, gNumS);
                for (int it : sorted) {
                    if (t.kids.containsKey(code(it, iExt)) || !wouldPassChecks(t, it, iExt, lookAhead ? la[it] : peu[it])) {
                        continue;
                    }
                    projectedChildren++;
                    int lastSid = -1;
                    InstanceList scratch = new InstanceList(64);
                    int i = 0;
                    while (i < projected.size) {
                        int s = projected.sid[i];
                        int start = i;
                        while (i < projected.size && projected.sid[i] == s) {
                            i++;
                        }
                        int gap = (lastSid == -1) ? (s + 1) : (s - lastSid);
                        if (gap > maxReg) {
                            break;
                        }
                        countVisit(s);
                        int before = scratch.size;
                        projectSequence(projected, start, i, s, it, iExt, scratch);
                        if (scratch.size > before) {
                            lastSid = s;
                        }
                    }
                }
            }
            return new long[] {dryReads, projectedChildren};
        } finally {
            dryRun = false;
            resetGlobalAccumulators();
            laThreshold = savedThreshold;
            laLastItem = savedLastItem;
            laMode = savedMode;
        }
    }

    /** The checks collectCandidates and processExtension make before projecting a candidate, without their side effects. */
    private boolean wouldPassChecks(Node node, int it, boolean iExt, long bound) {
        if (!db.itemRegular(it, maxReg)) {
            return false;
        }
        if (options.pairRegularityFilter) {
            for (int[] itemset : node.itemsets) {
                for (int y : itemset) {
                    if (db.pairReg(y, it) > maxReg) {
                        return false;
                    }
                }
            }
        }
        if (config.usesItemFilter() && db.swu[it] < cut()) {
            return false;
        }
        if (config.useEucs && node.item >= 0) {
            long value = iExt ? db.pairSame(node.item, it) : db.pairLater(node.item, it);
            if (value < cut()) {
                return false;
            }
        }
        if (config.bound != FastCoreConfig.Bound.NONE && bound < cut()) {
            return false;
        }
        return !options.parentOccurrenceFilter || node.isRoot()
                || intersectionRegularity(node.occ, db.itemOcc[it], db.numSeq, maxReg) <= maxReg;
    }

    /** Unchanged sequences in the projection of the node: those that hold it, the batch not touching them. */
    private long unchangedInProjection(Node t) {
        if (t.isRoot()) {
            return db.numSeq - db.ldbCount();
        }
        long n = 0;
        for (int i = 0; i < t.occ.size(); i++) {
            if (!db.isLdb(t.occ.get(i) - 1)) {
                n++;
            }
        }
        return n;
    }

    /**
     * Whether strategy 2 acts this round: the strategies are on, the option is on, the database has grown by
     * new sequences only, and it held at least maxReg sequences from the start. Then a node without a record
     * had no child cut on a bound, so an untracked child was cut as irregular (and stays irregular: no gap
     * shrinks when sequences are appended) or occurred in no old sequence (its first occurrence lies past
     * the n >= maxReg old sequences, so its first gap exceeds maxReg). Either way it is irregular, and the
     * touched sequences are all that need reading. Otherwise the strategy is off for the whole run.
     */
    boolean strategy2Active() {
        return options.unchangedSequenceStrategies && options.strategy2 && !extensionSeen
                && initialSequences >= maxReg;
    }

    /**
     * Two-path measurement, off by default: at every decision of the cost selector, the unchanged-sequence reads of
     * re-expanding are counted without changing anything, b is the reads of reading the candidates, and the reads of the
     * path taken are measured at the parent's level (the expansion of children it admits is common to both and left
     * out). Results, tree and records are the same with it on or off.
     */
    public void setTwoPathMeasurement(boolean on) {
        this.twoPathMeasurement = on;
    }

    /** Collects every decision of the cost selector, for tests that check it against the definitions. */
    public void setSelectorLog(List<SelectorDecision> sink) {
        this.selectorLog = sink;
    }

    /** One decision of the cost selector: the parent, the items of the candidates its record no longer cut. */
    public static final class SelectorDecision {
        public final int round;
        public final Pattern parent;
        public final int[] items;
        public final long a;
        public final long b;
        public final boolean reexpand;
        /** Whether the parent is the root, whose projection is not matched. */
        public boolean root;
        /** Under two-path measurement: the unchanged-sequence reads of re-expanding, counted at the decision. */
        public long reexpandReadsCounted = -1;
        /** Under two-path measurement: candidates the re-expansion would project, counted at the decision. */
        public long reexpandProjectedChildren = -1;
        /** Under two-path measurement: the reads of reading the candidates, b. */
        public long readCandidatesCounted = -1;
        /** Under two-path measurement: the unchanged-sequence reads of the path taken, at the parent's level. */
        public long readsTaken = -1;
        /** Under two-path measurement, a re-expansion taken: the dry count made right before it, in the same state. */
        public long reexpandReadsCountedBeforeTaken = -1;
        /** Under two-path measurement: wall time of the path taken, the subtrees it built included, in nanoseconds. */
        public long pathNs = -1;
        /** Under two-path measurement: every read of an unchanged / touched sequence the path taken made, at every depth. */
        public long pathUnchangedReads = -1;
        public long pathTouchedReads = -1;
        /** Under two-path measurement, a re-expansion taken: the time of each phase (see PHASE_*), the candidates it
         *  collected at the parent's level, and the nodes it created in all. */
        public long[] phaseNs;
        public long candidatesCollected = -1;
        public long nodesCreated = -1;

        SelectorDecision(int round, Pattern parent, int[] items, long a, long b, boolean reexpand) {
            this.round = round;
            this.parent = parent;
            this.items = items;
            this.a = a;
            this.b = b;
            this.reexpand = reexpand;
        }
    }

    /**
     * Evaluates a candidate child of a node tracked since the previous round
     * (or of the root) that the batch touched. With the strategies, its part in
     * the unchanged sequences is first bounded without reading them, by the
     * smaller of two values:
     *
     * <ul>
     *   <li>the utility of the unchanged sequences holding both the node and
     *       the item;</li>
     *   <li>the node's record from the previous round, when the child gained no
     *       occurrence in an EXTENDED sequence. The child was not tracked, so in
     *       the previous round it was cut on a bound (the record covers its
     *       subtree there, and the unchanged sequences are a part of that
     *       database), or occurred nowhere (nothing in the unchanged sequences),
     *       or was not regular. In the last case it stays not regular: its
     *       sequences of the previous round keep their gaps, and occurrences
     *       only in sequences ADDED after all of them cannot shorten any gap --
     *       the first of them is after the previous last sequence, so the gap
     *       from the last old occurrence to it is at least the old trailing gap.
     *       Only an occurrence gained inside the database, in an extended
     *       sequence, can fill a gap, which is why the record is not used
     *       then.</li>
     * </ul>
     *
     * The bound adds the candidate's bound over the touched sequences; below
     * the cut, the candidate is cut and the bound recorded (it does not depend
     * on the threshold) without reading any unchanged sequence.
     *
     * <p>A record capped by a look-ahead cut covers only extensions whose items
     * were regular at the cut (see the class comment); once an item that
     * existed then has become regular, it is not used here.
     *
     * <p>Returns -1 when the candidate is settled here. When the record no
     * longer cuts it and record reset is on, the cost selector leaves it for the
     * parent's decision and the number of unchanged sequences it would read is
     * returned (see discover); without the selector the parent is marked for
     * re-expansion and -1 is returned. With readUnchanged, the decision having
     * been to read, the unchanged sequences are read in any case.
     */
    private long evaluateNew(Node t, int x, boolean iExt, InstanceList ldbProjection, long ldbBound, long priorRecord,
                             int priorCappedRound, boolean hasRecord, boolean readUnchanged) {
        if (resetParents.contains(t)) {
            return -1; // every untracked child of t is evaluated when t is re-expanded in step D
        }
        if (knownIrregular(t, x, iExt)) {
            stats.skippedKnownIrregular++;
            return -1;
        }
        if (!passesItemAndPairFilters(t, x, iExt)) {
            return -1;
        }
        if (!hasRecord && strategy2Active()) {
            // Strategy 2 of IncUSP-Miner+: t holds no record, so the child is looked for in the touched
            // sequences only (see strategy2Active for why that suffices).
            stats.strategy2Candidates++;
            stats.projectedNodes++;
            long unchangedBefore = stats.ndbSequenceVisits;
            acceptProjected(project(ldbProjection, x, iExt, false), x, iExt, t);
            stats.strategy2UnchangedVisits += stats.ndbSequenceVisits - unchangedBefore;
            return -1;
        }
        // The unchanged sequences that can hold the child: they hold the node and the item.
        int[] unchanged = unchangedCandidates(t, x);
        if (unchanged.length == 0 && config.bound != FastCoreConfig.Bound.NONE && ldbBound < cut()) {
            // The child occurs in touched sequences only, so its bound over them is its PEU over the whole
            // database: below the cut, it is cut and recorded exactly as a candidate of a node being expanded,
            // without building its projection.
            stats.cutByBound++;
            recordIfRegular(t, x, ldbBound, NOT_CAPPED);
            return -1;
        }
        InstanceList touchedPart = null;
        boolean recordTooLoose = false;
        if (options.unchangedSequenceStrategies && unchanged.length > 0) {
            long unchangedUtility = 0;
            for (int s : unchanged) {
                unchangedUtility += db.seqUtility[s];
            }
            touchedPart = project(ldbProjection, x, iExt, false);
            boolean recordUsable = !gainedInAnExtendedSequence(touchedPart);
            if (recordUsable && priorCappedRound != NOT_CAPPED && priorCappedRound < lastRegularityGain) {
                stats.cappedRecordsWithheld++;
                recordUsable = false;
            }
            boolean recordBinds = recordUsable && priorRecord < unchangedUtility;
            long unchangedBound = recordBinds ? priorRecord : unchangedUtility;
            long unread = ldbBound + unchangedBound;
            if (unread < cut()) {
                // Also on the per-candidate path (readUnchanged): the cut may have risen while the parent's
                // earlier candidates were read, so the same bound is compared again before reading, and a
                // candidate cut here is recorded like any other, or its subtree would be missing from the tree
                // with no record covering it.
                stats.cutByUnreadBound++;
                if (readUnchanged) {
                    stats.perCandidateCutByBound++;
                }
                recordIfRegular(t, x, unread, recordBinds ? priorCappedRound : NOT_CAPPED);
                return -1;
            }
            recordTooLoose = recordBinds;
        }
        if (!passesParentOccurrenceFilter(t, x)) {
            return -1;
        }
        if (recordTooLoose && options.resetRecords && !readUnchanged) {
            // The record of t, built up round after round from bounds over the touched sequences,
            // no longer cuts. Instead of reading the unchanged sequences for this candidate now and
            // for others in later rounds, t may be re-expanded once in step D: every untracked child is
            // evaluated exactly and the record of t is rebuilt from exact values (strategy 6 of
            // IncUSP-Miner+). Correctness is that of any re-expansion in step D. With the cost selector the
            // choice is made once per parent, after all its candidates are seen.
            if (options.costSelector) {
                return unchanged.length;
            }
            resetParents.add(t);
            return -1;
        }
        if (touchedPart == null) {
            touchedPart = project(ldbProjection, x, iExt, false);
        }
        InstanceList full;
        if (unchanged.length == 0) {
            full = touchedPart;
        } else {
            int[][] childItemsets = extendItemsets(t.itemsets, x, iExt);
            InstanceList unchangedPart = new InstanceList(unchanged.length);
            for (int s : unchanged) {
                countVisit(s);
                matchInto(childItemsets, s, unchangedPart);
            }
            full = merge(touchedPart, unchangedPart);
        }
        stats.projectedNodes++;
        acceptProjected(full, x, iExt, t);
        return -1;
    }

    /** Whether the projection holds an extended sequence whose old version it does not occur in. */
    private boolean gainedInAnExtendedSequence(InstanceList projection) {
        int i = 0;
        while (i < projection.size) {
            int s = projection.sid[i];
            boolean inOldPart = false;
            int oldEnd = db.isNew(s) ? -1 : db.oldPosEnd(s);
            while (i < projection.size && projection.sid[i] == s) {
                inOldPart |= projection.pos[i] < oldEnd;
                i++;
            }
            if (!db.isNew(s) && !inOldPart) {
                return true;
            }
        }
        return false;
    }

    /**
     * The unchanged sequences holding both the node and the item. Without
     * the strategies, every unchanged sequence holding the node is read, as
     * the definition-based miner reads the whole projection of the node.
     */
    private int[] unchangedCandidates(Node t, int x) {
        OccurrenceList itemList = db.itemOcc[x];
        int[] out = new int[16];
        int n = 0;
        if (t.isRoot()) {
            OccurrenceList from = options.unchangedSequenceStrategies ? itemList : null;
            int count = from == null ? db.numSeq : from.size();
            for (int i = 0; i < count; i++) {
                int s = from == null ? i : from.get(i) - 1;
                if (!db.isLdb(s)) {
                    if (n == out.length) {
                        out = Arrays.copyOf(out, n * 2);
                    }
                    out[n++] = s;
                }
            }
            return Arrays.copyOf(out, n);
        }
        OccurrenceList nodeList = t.occ;
        int i = 0;
        int j = 0;
        while (i < nodeList.size()) {
            int a = nodeList.get(i);
            boolean keep;
            if (options.unchangedSequenceStrategies) {
                while (j < itemList.size() && itemList.get(j) < a) {
                    j++;
                }
                keep = j < itemList.size() && itemList.get(j) == a;
            } else {
                keep = true;
            }
            if (keep && !db.isLdb(a - 1)) {
                if (n == out.length) {
                    out = Arrays.copyOf(out, n * 2);
                }
                out[n++] = a - 1;
            }
            i++;
        }
        return Arrays.copyOf(out, n);
    }

    /** The two projections hold different sequences; the result follows sequence order. */
    private static InstanceList merge(InstanceList a, InstanceList b) {
        InstanceList out = new InstanceList(a.size + b.size);
        int i = 0;
        int j = 0;
        while (i < a.size || j < b.size) {
            boolean takeA = j >= b.size || (i < a.size && a.sid[i] < b.sid[j]);
            if (takeA) {
                out.add(a.sid[i], a.pos[i], a.pref[i]);
                i++;
            } else {
                out.add(b.sid[j], b.pos[j], b.pref[j]);
                j++;
            }
        }
        return out;
    }

    // ============================ STEP D ============================

    /** The projection of a tracked node (or the root) over the grown database, found by matching. */
    private InstanceList fullProjection(Node node) {
        if (node.isRoot()) {
            return rootProjection();
        }
        CachedProjection cached = projectionCacheOn ? projectionCache.get(node) : null;
        if (cached != null && (cached.compactions != db.compactions || extensionSeen)) {
            cached = null; // positions of old sequences may have moved: never reused
        }
        InstanceList out;
        int from = 0;
        if (cached != null) {
            // Rows of the sequences the cache covers are those of a projection rebuilt now (see setProjectionCache);
            // only the sequences appended since are matched.
            out = new InstanceList(cached.rows.size + 16);
            System.arraycopy(cached.rows.sid, 0, out.sid, 0, cached.rows.size);
            System.arraycopy(cached.rows.pos, 0, out.pos, 0, cached.rows.size);
            System.arraycopy(cached.rows.pref, 0, out.pref, 0, cached.rows.size);
            out.size = cached.rows.size;
            stats.projectionRowsReused += cached.rows.size;
            while (from < node.occ.size() && node.occ.get(from) - 1 < cached.sequences) {
                from++;
                stats.projectionReadsSaved++;
            }
        } else {
            out = new InstanceList(node.occ.size());
        }
        for (int i = from; i < node.occ.size(); i++) {
            int s = node.occ.get(i) - 1;
            countVisit(s);
            matchInto(node.itemsets, s, out);
        }
        if (cached != null && projectionCacheCheck) {
            InstanceList fresh = new InstanceList(node.occ.size());
            for (int i = 0; i < node.occ.size(); i++) {
                matchInto(node.itemsets, node.occ.get(i) - 1, fresh);
            }
            if (fresh.size != out.size
                    || !Arrays.equals(Arrays.copyOf(fresh.sid, fresh.size), Arrays.copyOf(out.sid, out.size))
                    || !Arrays.equals(Arrays.copyOf(fresh.pos, fresh.size), Arrays.copyOf(out.pos, out.size))
                    || !Arrays.equals(Arrays.copyOf(fresh.pref, fresh.size), Arrays.copyOf(out.pref, out.size))) {
                throw new IllegalStateException("cached projection of " + node.pattern + " differs from a rebuilt one");
            }
            stats.projectionCacheChecks++;
        }
        if (projectionCacheOn && !extensionSeen) {
            projectionCache.put(node, new CachedProjection(out, db.numSeq, db.compactions));
        }
        return out;
    }

    private boolean projectionCacheCheck;

    /** For tests: every projection built from cached rows is also rebuilt in full, uncounted, and must be equal. */
    public void setProjectionCacheCheck(boolean on) {
        projectionCacheCheck = on;
    }

    /** A node's full projection as built at some round: its rows, the sequences then, the database's compactions then. */
    private static final class CachedProjection {
        final InstanceList rows;
        final int sequences;
        final int compactions;

        CachedProjection(InstanceList rows, int sequences, int compactions) {
            this.rows = rows;
            this.sequences = sequences;
            this.compactions = compactions;
        }
    }

    private boolean projectionCacheOn;
    private final Map<Node, CachedProjection> projectionCache = new HashMap<>();

    /**
     * Keeps the full projection of every node re-expanded, and reuses its rows for the sequences it covered at the
     * node's next re-expansion; only the sequences appended since are matched.
     *
     * <p>Why the reused rows are the rows a projection rebuilt now would hold. A row of the projection of P in sequence
     * s is fixed by s's events, utilities and remaining utilities, and by P: matchInto reads nothing else. Under growth
     * that appends new sequences only, no sequence the cache covers changes, and the database keeps every row of an
     * unchanged sequence at its position unless it is compacted. So the rows are reused only while no sequence has been
     * extended (extensionSeen) and the database has not been compacted since they were built (its compaction count);
     * otherwise the projection is rebuilt in full. Sequences P occurs in among those covered are the same as when the
     * rows were built (an unchanged sequence keeps its occurrences), and they come first in the occurrence list, which
     * is sorted, so the rows for the new sequences are appended in order.
     *
     * <p>The tree, the records, the top-k and every choice of the cost selector are those without the cache (its counts
     * a and b count sequences, not reads made); only the reads of the projections change. The tests check both.
     */
    public void setProjectionCache(boolean on) {
        projectionCacheOn = on;
        if (!on) {
            projectionCache.clear();
        }
    }

    private InstanceList rootProjection() {
        InstanceList out = new InstanceList(db.numSeq);
        for (int s = 0; s < db.numSeq; s++) {
            out.add(s, -1, 0L);
        }
        return out;
    }

    /**
     * All instances of a pattern in sequence s, one per end event with the
     * best prefix utility among the instances ending there, by dynamic
     * programming over the events -- the rows a projection built step by step
     * from the root would hold.
     */
    private void matchInto(int[][] itemsets, int s, InstanceList out) {
        int evBase = db.seqEvtStart[s];
        int nEvents = db.seqEvtCount[s];
        long[] best = new long[nEvents];
        long[] next = new long[nEvents];
        Arrays.fill(best, -1L);
        for (int i = 0; i < itemsets.length; i++) {
            long running = -1L; // best value of the previous itemset over the events before e
            for (int e = 0; e < nEvents; e++) {
                long here = itemsetUtility(itemsets[i], evBase + e);
                long prefix = i == 0 ? 0L : running;
                next[e] = (here >= 0 && prefix >= 0) ? prefix + here : -1L;
                if (i > 0 && best[e] > running) {
                    running = best[e];
                }
            }
            long[] tmp = best;
            best = next;
            next = tmp;
        }
        int[] last = itemsets[itemsets.length - 1];
        int lastItem = last[last.length - 1];
        for (int e = 0; e < nEvents; e++) {
            if (best[e] >= 0) {
                int from = db.evtPosStart[evBase + e];
                int to = db.evtPosStart[evBase + e + 1];
                for (int q = from; q < to; q++) {
                    if (db.items[q] == lastItem) {
                        out.add(s, q, best[e]);
                        break;
                    }
                }
            }
        }
    }

    /** Utility of the itemset in one event, or -1 when the event does not hold all of it. */
    private long itemsetUtility(int[] itemset, int event) {
        int from = db.evtPosStart[event];
        int to = db.evtPosStart[event + 1];
        long sum = 0;
        for (int x : itemset) {
            boolean found = false;
            for (int q = from; q < to; q++) {
                if (db.items[q] == x) {
                    sum += db.utils[q];
                    found = true;
                    break;
                }
            }
            if (!found) {
                return -1L;
            }
        }
        return sum;
    }

    private static int[][] extendItemsets(int[][] itemsets, int x, boolean iExt) {
        if (iExt) {
            int[][] out = Arrays.copyOf(itemsets, itemsets.length);
            int[] last = itemsets[itemsets.length - 1];
            int[] grown = Arrays.copyOf(last, last.length + 1);
            grown[last.length] = x;
            out[itemsets.length - 1] = grown;
            return out;
        }
        int[][] out = Arrays.copyOf(itemsets, itemsets.length + 1);
        out[itemsets.length] = new int[]{x};
        return out;
    }

    // ============================ SEARCH ============================

    private void admit(Node node) {
        if (node.u >= theta) {
            heap.add(node);
            while (heap.size() > kPrime) {
                heap.poll();
            }
            if (heap.size() == kPrime) {
                theta = heap.peek().u;
            }
        }
    }

    /**
     * Records a cut under a node with a bound that does not depend on the
     * threshold. Nothing is recorded under a node that is not tracked, and a
     * zero bound is not recorded: with positive utilities it means the
     * extension occurs nowhere.
     */
    private void record(Node parent, long bound) {
        record(parent, bound, NOT_CAPPED);
    }

    /** Records the cut of the extension of t by item x, unless regularRecordsOnly finds the extension irregular. */
    private void recordIfRegular(Node t, int x, long bound, int cappedRound) {
        if (regularRecordsOnly && !passesParentOccurrenceFilter(t, x)) {
            stats.recordsSkippedAsIrregular++;
            return;
        }
        record(t, bound, cappedRound);
    }

    private boolean regularRecordsOnly;
    private boolean irregularMemo;
    private boolean memoUnboxed;
    private boolean memoGated;
    private boolean memoOpen;
    private boolean memoClosing;
    private boolean memoClosed;
    /** Under the closing gate: update rounds the memo has been open, extensions it has noted and looks it has saved. */
    private int memoRoundsOpen;
    private long memoEntries;
    private long memoHits;

    /**
     * Remembers, per tracked node, the extensions found irregular, and never looks at them again: they are neither
     * bounded, nor recorded, nor evaluated in step C.
     *
     * <p>Why it is exact. An extension is noted only on proof of irregularity on the database of that round: its
     * projection over every sequence holding the parent has a gap above maxReg; or the sequences holding both the parent
     * and the item already have one (the parent-occurrence test); or it is a tracked node found irregular in step B.
     * Under growth that appends new sequences only, a pattern that is irregular stays irregular in every later round
     * (no gap ever shortens: the leading and interior gaps keep their length and the trailing one only widens), and
     * every pattern below it occurs in a subset of its sequences, so it is irregular too. Nothing regular is ever
     * skipped. Once an old sequence is extended a gap can shorten, so from that round on the memo is neither read nor
     * written. Results are those without the memo; the work and the records shrink.
     */
    public void setIrregularMemo(boolean on) {
        irregularMemo = on;
    }

    /**
     * The same memo, its codes held in a primitive set (IntHashSet) instead of boxed Integers, so a lookup allocates
     * nothing. Same results and same counters as setIrregularMemo; only the cost of the bookkeeping changes.
     */
    public void setIrregularMemoUnboxed(boolean on) {
        irregularMemo = on;
        memoUnboxed = on;
    }

    /**
     * The unboxed memo, neither read nor written until the end of the first update round that re-expanded a parent;
     * from the next round on it works as setIrregularMemoUnboxed. The decision reads one counter of rounds already
     * finished. Where no parent is ever re-expanded the memo has nothing to save, and its bookkeeping is skipped.
     *
     * <p>Why it is exact. The gated memo only ever holds extensions the ungated memo would note, at rounds the ungated
     * memo would note them, so it is a subset of a sound memo: every entry is proven irregular. A memo that is off
     * leaves the miner as T3. Results are those of T3.
     */
    public void setIrregularMemoGated(boolean on) {
        setIrregularMemoUnboxed(on);
        memoGated = on;
        memoOpen = false;
    }

    /**
     * The gated memo that also closes for good: at the end of an open round, once the memo has been open for at least
     * two rounds, it is closed when the looks it has saved so far (candidates skipped as known irregular) are fewer than
     * the extensions it has noted so far. Both are counters of rounds already finished. An entry costs an insertion and
     * its memory, and repays only when it is looked up; fewer hits than entries means the memo has cost more lookups
     * than it has saved. The first open round cannot have hits on entries of earlier rounds, which is why two rounds
     * are needed before the test. On closing, every code is dropped and the memo is never read or written again.
     *
     * <p>Why it is exact. While open the memo is the gated memo (sound). Closing only stops reading it: every candidate
     * it would have skipped is evaluated again, as under T3. Records made while it was open omit only extensions proven
     * irregular, which stay irregular with every pattern below them (setRegularRecordsOnly), so every record still bounds
     * every regular pattern below its cut. From the closing round on the miner records and evaluates as T3.
     */
    public void setIrregularMemoGatedClosing(boolean on) {
        setIrregularMemoGated(on);
        memoClosing = on;
        memoClosed = false;
        memoRoundsOpen = 0;
        memoEntries = 0;
        memoHits = 0;
    }

    private void closeMemo() {
        memoOpen = false;
        memoClosed = true;
        for (Node n : tree.values()) {
            n.irregularCodes = null;
            n.irregular = null;
        }
    }

    private boolean memoActive() {
        return irregularMemo && (!memoGated || memoOpen);
    }

    private void noteIrregular(Node parent, int item, boolean iExt) {
        if (!memoActive() || extensionSeen || dryRun || !keepsState) {
            return;
        }
        if (memoUnboxed) {
            if (parent.irregularCodes == null) {
                parent.irregularCodes = new IntHashSet();
            }
            if (parent.irregularCodes.add(code(item, iExt))) {
                stats.notedIrregular++;
            }
            return;
        }
        if (parent.irregular == null) {
            parent.irregular = new java.util.HashSet<>();
        }
        if (parent.irregular.add(code(item, iExt))) {
            stats.notedIrregular++;
        }
    }

    private boolean knownIrregular(Node node, int item, boolean iExt) {
        if (!memoActive() || extensionSeen) {
            return false;
        }
        if (memoUnboxed) {
            return node.irregularCodes != null && node.irregularCodes.contains(code(item, iExt));
        }
        return node.irregular != null && node.irregular.contains(code(item, iExt));
    }

    /**
     * Records the bound of a cut only for an extension that is not already known to be irregular: a tracked node cut
     * in step B is checked against its own regularity, a candidate against the parent-occurrence test (the
     * regularity of the sequences holding both the node and the item), before its bound enters a record.
     *
     * <p>Why it is exact. A record must bound every regular pattern below the cut (the invariant the update rests on).
     * An extension that fails either test is irregular, and every pattern below it occurs in a subset of its
     * sequences, so it is irregular too: removing points never shortens a gap. Nothing regular is left uncovered.
     * The records only get smaller, so fewer parents look loose to step C and the cost selector.
     */
    public void setRegularRecordsOnly(boolean on) {
        regularRecordsOnly = on;
    }

    /** As above; cappedRound is the round of a look-ahead cap the value rests on, or NOT_CAPPED. */
    private void record(Node parent, long bound, int cappedRound) {
        if (keepsState && bound > 0 && (parent.isRoot() || roundTree.get(parent.pattern) == parent)) {
            roundRecords.merge(parent, bound, Math::max);
            if (cappedRound != NOT_CAPPED) {
                roundCappedSince.merge(parent, cappedRound, Math::min);
            }
        }
    }

    private void countVisit(int s) {
        if (dryRun) {
            if (!db.isLdb(s)) {
                dryReads++;
            }
            return;
        }
        if (measuring && expandDepth <= measureMaxDepth && !db.isLdb(s)) {
            measuredReads++;
        }
        if (db.isLdb(s)) {
            stats.ldbSequenceVisits++;
        } else {
            stats.ndbSequenceVisits++;
        }
    }

    /**
     * Bounds every candidate extension of the node over its projection, cuts
     * what cannot reach the cut, and builds and accepts the rest. With
     * skipTracked, extensions already tracked this round are left alone
     * (re-expansion of a node whose record reached the cut).
     */
    private void expand(Node node, InstanceList projected, boolean skipTracked) {
        if (projected.size == 0) {
            return;
        }
        expandDepth++;
        try {
            expandAtDepth(node, projected, skipTracked);
        } finally {
            expandDepth--;
        }
    }

    private void expandAtDepth(Node node, InstanceList projected, boolean skipTracked) {
        checkDeadline();
        if (maxExpansions != 0 && stats.expandedNodes >= maxExpansions) {
            throw new TimeLimitExceeded(stats);
        }
        stats.expandedNodes++;
        node.lastExpanded = db.round;
        boolean lookAhead = config.bound == FastCoreConfig.Bound.LA_PEU || config.bound == FastCoreConfig.Bound.TSU;
        if (lookAhead) {
            laThreshold = cut();
            laLastItem = node.item;
            if (config.bound == FastCoreConfig.Bound.TSU) {
                laMode = LA_SWU;
            } else if (config.useEucs && node.item >= 0) {
                laMode = LA_NEIGHBOURS;
            } else {
                laMode = LA_ALLOWED_SWU;
            }
            computeBoundsLookAhead(projected);
        } else {
            long t0 = timedHere() ? System.nanoTime() : 0;
            computeBoundsPeu(projected, false);
            if (timedHere()) {
                phaseNs[PHASE_BOUNDS] += System.nanoTime() - t0;
            }
        }
        long t1 = timedHere() ? System.nanoTime() : 0;
        int[] candidatesI = collectCandidates(node, true, skipTracked);
        int[] candidatesS = collectCandidates(node, false, skipTracked);
        resetGlobalAccumulators();
        if (timedHere()) {
            phaseNs[PHASE_COLLECT] += System.nanoTime() - t1;
            phaseCandidates += candidatesI.length + candidatesS.length;
        }
        long t2 = timedHere() ? System.nanoTime() : 0;
        long subtrees0 = timedHere() ? phaseNs[PHASE_SUBTREES] : 0;
        for (int it : candidatesI) {
            processExtension(projected, it, true, node);
        }
        for (int it : candidatesS) {
            processExtension(projected, it, false, node);
        }
        if (timedHere()) {
            phaseNs[PHASE_CANDIDATES] += System.nanoTime() - t2 - (phaseNs[PHASE_SUBTREES] - subtrees0);
        }
    }

    /** Whether the expansion running now is the timed re-expansion of a parent, at the parent's own level. */
    private boolean timedHere() {
        return phaseDepth >= 0 && expandDepth == phaseDepth;
    }

    private boolean inLookAhead(int it) {
        switch (laMode) {
            case LA_SWU:
                return db.swu[it] >= laThreshold;
            case LA_ALLOWED_SWU:
                return db.itemRegular(it, maxReg) && db.swu[it] >= laThreshold;
            case LA_NEIGHBOURS:
                return db.itemRegular(it, maxReg)
                        && Math.max(db.pairSame(laLastItem, it), db.pairLater(laLastItem, it)) >= laThreshold;
            default:
                throw new IllegalStateException("no look-ahead mode set");
        }
    }

    private void computeBoundsPeu(InstanceList plist, boolean stepA) {
        int i = 0;
        while (i < plist.size) {
            int s = plist.sid[i];
            int start = i;
            long maxPref = plist.pref[i];
            while (i < plist.size && plist.sid[i] == s) {
                maxPref = Math.max(maxPref, plist.pref[i]);
                i++;
            }
            countVisit(s);
            if (stepA) {
                stats.stepAVisits++;
            }
            int evBase = db.seqEvtStart[s];
            for (int j = start; j < i; j++) {
                int p = plist.pos[j];
                if (p < 0) {
                    continue;
                }
                int evEnd = db.evtPosStart[evBase + db.posEvent[p] + 1];
                for (int q = p + 1; q < evEnd; q++) {
                    touchI(s, db.items[q], maxPref + db.utils[q] + db.remUtils[q], 0);
                }
            }
            int pMin = plist.pos[start];
            int from = (pMin < 0) ? db.seqPosStart[s] : db.evtPosStart[evBase + db.posEvent[pMin] + 1];
            for (int q = from; q < db.seqPosEnd[s]; q++) {
                touchS(s, db.items[q], maxPref + db.utils[q] + db.remUtils[q], 0);
            }
            flushSequence();
        }
    }

    private void computeBoundsLookAhead(InstanceList plist) {
        int i = 0;
        while (i < plist.size) {
            int s = plist.sid[i];
            int start = i;
            while (i < plist.size && plist.sid[i] == s) {
                i++;
            }
            countVisit(s);
            int evBase = db.seqEvtStart[s];
            int seqEnd = db.seqPosEnd[s];
            for (int j = start; j < i; j++) {
                int p = plist.pos[j];
                long pref = plist.pref[j];
                long lar = 0;
                int sFrom = (p < 0) ? db.seqPosStart[s] : db.evtPosStart[evBase + db.posEvent[p] + 1];
                for (int q = seqEnd - 1; q >= sFrom; q--) {
                    int it = db.items[q];
                    touchS(s, it, pref + db.utils[q] + db.remUtils[q], pref + db.utils[q] + lar);
                    if (inLookAhead(it)) {
                        lar += db.utils[q];
                    }
                }
                if (p >= 0) {
                    for (int q = sFrom - 1; q > p; q--) {
                        int it = db.items[q];
                        touchI(s, it, pref + db.utils[q] + db.remUtils[q], pref + db.utils[q] + lar);
                        if (inLookAhead(it)) {
                            lar += db.utils[q];
                        }
                    }
                }
            }
            flushSequence();
        }
    }

    private void touchI(int s, int it, long peu, long la) {
        if (seqVisitI[it] != s) {
            seqVisitI[it] = s;
            seqActI[seqNumI++] = it;
            seqPeuI[it] = peu;
            seqLaI[it] = la;
        } else {
            seqPeuI[it] = Math.max(seqPeuI[it], peu);
            seqLaI[it] = Math.max(seqLaI[it], la);
        }
    }

    private void touchS(int s, int it, long peu, long la) {
        if (seqVisitS[it] != s) {
            seqVisitS[it] = s;
            seqActS[seqNumS++] = it;
            seqPeuS[it] = peu;
            seqLaS[it] = la;
        } else {
            seqPeuS[it] = Math.max(seqPeuS[it], peu);
            seqLaS[it] = Math.max(seqLaS[it], la);
        }
    }

    private void flushSequence() {
        for (int j = 0; j < seqNumI; j++) {
            int it = seqActI[j];
            if (gMarkI[it] == -1) {
                gMarkI[it] = 1;
                gActI[gNumI++] = it;
            }
            gPeuI[it] += seqPeuI[it];
            gLaI[it] += seqLaI[it];
            seqVisitI[it] = -1;
        }
        seqNumI = 0;
        for (int j = 0; j < seqNumS; j++) {
            int it = seqActS[j];
            if (gMarkS[it] == -1) {
                gMarkS[it] = 1;
                gActS[gNumS++] = it;
            }
            gPeuS[it] += seqPeuS[it];
            gLaS[it] += seqLaS[it];
            seqVisitS[it] = -1;
        }
        seqNumS = 0;
    }

    private void resetGlobalAccumulators() {
        for (int j = 0; j < gNumI; j++) {
            int it = gActI[j];
            gPeuI[it] = 0;
            gLaI[it] = 0;
            gMarkI[it] = -1;
        }
        gNumI = 0;
        for (int j = 0; j < gNumS; j++) {
            int it = gActS[j];
            gPeuS[it] = 0;
            gLaS[it] = 0;
            gMarkS[it] = -1;
        }
        gNumS = 0;
    }

    /** Active candidate items in increasing original id, so runs are reproducible. */
    private int[] sortedActive(int[] act, int count) {
        long[] keys = new long[count];
        for (int j = 0; j < count; j++) {
            keys[j] = ((long) db.orig(act[j]) << 32) | act[j];
        }
        Arrays.sort(keys);
        int[] out = new int[count];
        for (int j = 0; j < count; j++) {
            out[j] = (int) keys[j];
        }
        return out;
    }

    /**
     * The candidates surviving the item filters, the co-occurrence values
     * and the bound against the cut now. Every cut on utility is recorded
     * under the node with a bound that does not depend on the threshold: PEU,
     * or, for a cut by the look-ahead bound, min(PEU, c) with c the cut the
     * look-ahead was taken at (see the class comment).
     */
    private int[] collectCandidates(Node node, boolean iExt, boolean skipTracked) {
        long[] peu = iExt ? gPeuI : gPeuS;
        long[] la = iExt ? gLaI : gLaS;
        int[] sorted = iExt ? sortedActive(gActI, gNumI) : sortedActive(gActS, gNumS);
        List<Integer> out = new ArrayList<>();
        for (int it : sorted) {
            if (skipTracked && node.kids.containsKey(code(it, iExt))) {
                continue;
            }
            if (knownIrregular(node, it, iExt)) {
                stats.skippedKnownIrregular++;
                continue;
            }
            if (!passesItemAndPairFilters(node, it, iExt)) {
                continue;
            }
            if (config.bound != FastCoreConfig.Bound.NONE) {
                boolean lookAhead = config.bound == FastCoreConfig.Bound.LA_PEU || config.bound == FastCoreConfig.Bound.TSU;
                long bound = lookAhead ? la[it] : peu[it];
                if (bound < cut()) {
                    stats.cutByBound++;
                    if (regularRecordsOnly && !passesParentOccurrenceFilter(node, it)) {
                        stats.recordsSkippedAsIrregular++;
                        continue; // irregular, and so is its subtree
                    }
                    if (lookAhead && laThreshold < peu[it]) {
                        record(node, laThreshold, laMode == LA_SWU ? NOT_CAPPED : db.round);
                    } else {
                        record(node, peu[it]);
                    }
                    continue;
                }
            }
            out.add(it);
        }
        int[] result = new int[out.size()];
        for (int j = 0; j < result.length; j++) {
            result[j] = out.get(j);
        }
        return result;
    }

    /**
     * The checks made on a candidate before anything is read: the item is
     * regular on its own; the pairs it forms with the node's items are
     * regular; its sequence-weighted utility and its co-occurrence value with
     * the node's last item reach the cut. Cuts on utility are recorded with
     * those values, which do not depend on the threshold.
     */
    private boolean passesItemAndPairFilters(Node node, int it, boolean iExt) {
        if (!db.itemRegular(it, maxReg)) {
            stats.cutByRegularity++;
            return false;
        }
        if (options.pairRegularityFilter) {
            for (int[] itemset : node.itemsets) {
                for (int y : itemset) {
                    if (db.pairReg(y, it) > maxReg) {
                        stats.cutByPairRegularity++;
                        return false;
                    }
                }
            }
        }
        if (config.usesItemFilter() && db.swu[it] < cut()) {
            stats.cutBySwu++;
            record(node, db.swu[it]);
            return false;
        }
        if (config.useEucs && node.item >= 0) {
            long value = iExt ? db.pairSame(node.item, it) : db.pairLater(node.item, it);
            if (value < cut()) {
                stats.cutByEucs++;
                record(node, value);
                return false;
            }
        }
        return true;
    }

    /**
     * The sequences that can hold the node extended by the item are those
     * holding the node and holding the item; when they are already irregular,
     * so is the extension.
     */
    private boolean passesParentOccurrenceFilter(Node node, int it) {
        if (!options.parentOccurrenceFilter || node.isRoot()) {
            return true;
        }
        if (intersectionRegularity(node.occ, db.itemOcc[it], db.numSeq, maxReg) > maxReg) {
            stats.cutByParentOccurrence++;
            return false;
        }
        return true;
    }

    /**
     * Regularity of the set of positions held by both lists, against n
     * sequences; Long.MAX_VALUE when the lists share no position. The walk
     * stops as soon as a gap exceeds stopAbove, returning that gap: the value
     * is then only known to exceed stopAbove, which is all a filter needs.
     */
    static long intersectionRegularity(OccurrenceList a, OccurrenceList b, int n, long stopAbove) {
        int i = 0;
        int j = 0;
        long previous = 0; // the virtual point 0
        long worst = 0;
        boolean any = false;
        while (i < a.size() && j < b.size()) {
            int x = a.get(i);
            int y = b.get(j);
            if (x < y) {
                i++;
            } else if (y < x) {
                j++;
            } else {
                worst = Math.max(worst, x - previous);
                if (worst > stopAbove) {
                    return worst;
                }
                previous = x;
                any = true;
                i++;
                j++;
            }
        }
        if (!any) {
            return Long.MAX_VALUE;
        }
        return Math.max(worst, (long) n + 1 - previous);
    }

    /** Projected database: three parallel primitive arrays that double when full. */
    static final class InstanceList {
        int[] sid;
        int[] pos;
        long[] pref;
        int size;

        InstanceList(int cap) {
            cap = Math.max(cap, 16);
            sid = new int[cap];
            pos = new int[cap];
            pref = new long[cap];
        }

        void add(int s, int p, long u) {
            if (size == sid.length) {
                int n = size << 1;
                sid = Arrays.copyOf(sid, n);
                pos = Arrays.copyOf(pos, n);
                pref = Arrays.copyOf(pref, n);
            }
            sid[size] = s;
            pos[size] = p;
            pref[size] = u;
            size++;
        }
    }

    /**
     * The projection of the node extended by one item, one instance per end
     * event with the largest prefix utility, stopping early once a gap
     * already exceeds the regularity threshold (only when the projection
     * covers the whole database).
     */
    private InstanceList project(InstanceList parent, int candidate, boolean isIExt, boolean stepA) {
        InstanceList next = new InstanceList(64);
        int i = 0;
        while (i < parent.size) {
            int s = parent.sid[i];
            int start = i;
            while (i < parent.size && parent.sid[i] == s) {
                i++;
            }
            int end = i;
            countVisit(s);
            if (stepA) {
                stats.stepAVisits++;
            }
            projectSequence(parent, start, end, s, candidate, isIExt, next);
        }
        return next;
    }

    private void projectSequence(InstanceList parent, int start, int end, int s, int candidate, boolean isIExt,
                                 InstanceList next) {
        int evBase = db.seqEvtStart[s];
        int nEvents = db.seqEvtCount[s];
        if (nEvents > evtMaxUtil.length) {
            evtMaxUtil = new long[nEvents * 2];
            evtMaxPos = new int[nEvents * 2];
        }
        for (int e = 0; e < nEvents; e++) {
            evtMaxUtil[e] = -1L;
        }
        for (int j = start; j < end; j++) {
            int p = parent.pos[j];
            long pref = parent.pref[j];
            int from;
            int to;
            if (isIExt) {
                if (p < 0) {
                    continue;
                }
                from = p + 1;
                to = db.evtPosStart[evBase + db.posEvent[p] + 1];
            } else {
                from = (p < 0) ? db.seqPosStart[s] : db.evtPosStart[evBase + db.posEvent[p] + 1];
                to = db.seqPosEnd[s];
            }
            for (int q = from; q < to; q++) {
                if (db.items[q] == candidate) {
                    long nu = pref + db.utils[q];
                    int e = db.posEvent[q];
                    if (nu > evtMaxUtil[e]) {
                        evtMaxUtil[e] = nu;
                        evtMaxPos[e] = q;
                    }
                    if (isIExt) {
                        break;
                    }
                    q = db.evtPosStart[evBase + e + 1] - 1; // one match per event
                }
            }
        }
        for (int e = 0; e < nEvents; e++) {
            if (evtMaxUtil[e] >= 0) {
                next.add(s, evtMaxPos[e], evtMaxUtil[e]);
            }
        }
    }

    /** Builds the projection of the node extended by one candidate over the whole database, then accepts it. */
    private void processExtension(InstanceList parent, int candidate, boolean isIExt, Node parentNode) {
        checkDeadline();
        if (!passesParentOccurrenceFilter(parentNode, candidate)) {
            noteIrregular(parentNode, candidate, isIExt);
            return;
        }
        stats.projectedNodes++;
        InstanceList next = new InstanceList(64);
        int lastSid = -1;
        int i = 0;
        while (i < parent.size) {
            int s = parent.sid[i];
            int start = i;
            while (i < parent.size && parent.sid[i] == s) {
                i++;
            }
            // The candidate's next occurrence, if any, is in s or later.
            int gap = (lastSid == -1) ? (s + 1) : (s - lastSid);
            if (gap > maxReg) {
                stats.cutByRegularity++;
                noteIrregular(parentNode, candidate, isIExt); // the projection covers every sequence holding the parent
                return;
            }
            countVisit(s);
            int before = next.size;
            projectSequence(parent, start, i, s, candidate, isIExt, next);
            if (next.size > before) {
                lastSid = s;
            }
        }
        acceptingFullProjection = true;
        try {
            acceptProjected(next, candidate, isIExt, parentNode);
        } finally {
            acceptingFullProjection = false;
        }
    }

    /** Whether acceptProjected is reading a projection over every sequence holding the parent. */
    private boolean acceptingFullProjection;

    /**
     * Turns a full projection into a decision: occurs nowhere (nothing), not
     * regular (nothing recorded), below the cut on its node condition
     * (tracked, its children covered by a record under it), or tracked and
     * expanded.
     */
    private void acceptProjected(InstanceList next, int candidate, boolean isIExt, Node parentNode) {
        if (next.size == 0) {
            return;
        }
        long totalUtil = 0;
        long totalRu = 0;
        OccurrenceList occ = new OccurrenceList();
        int i = 0;
        while (i < next.size) {
            int s = next.sid[i];
            int firstPos = next.pos[i];
            long maxUtil = 0;
            while (i < next.size && next.sid[i] == s) {
                maxUtil = Math.max(maxUtil, next.pref[i]);
                i++;
            }
            totalUtil += maxUtil;
            totalRu += db.remUtils[firstPos];
            occ.append(s + 1);
        }
        if (occ.reg(db.numSeq) > maxReg) {
            stats.cutByRegularity++;
            if (acceptingFullProjection) {
                noteIrregular(parentNode, candidate, isIExt);
            }
            return;
        }
        int orig = db.orig(candidate);
        Pattern childPattern = extendPattern(parentNode.pattern, orig, isIExt);
        int[][] childItemsets = extendItemsets(parentNode.itemsets, candidate, isIExt);
        long nodeBound = totalUtil + totalRu;
        Node child = new Node(childPattern, childItemsets, candidate, isIExt, totalUtil, nodeBound, occ);
        attach(child, parentNode);
        admit(child);
        if (nodeBound < cut()) {
            stats.cutByNodeCondition++;
            record(child, nodeBound); // covers every child of this node
            return;
        }
        if (timedHere()) {
            long t0 = System.nanoTime();
            expand(child, next, false);
            phaseNs[PHASE_SUBTREES] += System.nanoTime() - t0;
            return;
        }
        expand(child, next, false);
    }

    private static Pattern extendPattern(Pattern parent, int item, boolean iExt) {
        List<List<Integer>> itemsets = new ArrayList<>(parent.itemsets());
        if (iExt) {
            List<Integer> last = new ArrayList<>(itemsets.get(itemsets.size() - 1));
            last.add(item);
            itemsets.set(itemsets.size() - 1, last);
        } else {
            List<Integer> single = new ArrayList<>();
            single.add(item);
            itemsets.add(single);
        }
        return new Pattern(itemsets);
    }

    private void ensureBuffers() {
        int n = db.numItems;
        if (n <= bufferItems) {
            return;
        }
        int c = Math.max(n, bufferItems * 2);
        seqPeuI = new long[c];
        seqPeuS = new long[c];
        seqLaI = new long[c];
        seqLaS = new long[c];
        seqVisitI = new int[c];
        Arrays.fill(seqVisitI, -1);
        seqVisitS = new int[c];
        Arrays.fill(seqVisitS, -1);
        seqActI = new int[c];
        seqActS = new int[c];
        gPeuI = new long[c];
        gPeuS = new long[c];
        gLaI = new long[c];
        gLaS = new long[c];
        gMarkI = new int[c];
        Arrays.fill(gMarkI, -1);
        gMarkS = new int[c];
        Arrays.fill(gMarkS, -1);
        gActI = new int[c];
        gActS = new int[c];
        bufferItems = c;
    }
}

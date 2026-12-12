// SPDX-License-Identifier: MIT
package irhuspminer.fastcore;

import irhuspminer.CandidateNode;
import irhuspminer.MiningResult;
import irhuspminer.regularity.RegularityTracker;
import irhuspminer.utility.Pattern;
import preprocessing.model.Element;
import preprocessing.model.ItemUtility;
import preprocessing.model.QSequence;
import preprocessing.model.SequenceDatabase;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;

/**
 * Static top-k mining of regular high-utility sequential patterns over a
 * compact data layout, ported from the fixed-threshold engine of
 * github.com/tran-minh-thai/rhuspm-miner (commit db69a0f,
 * src/algorithms/AlgoRHUSPMiner.java) and changed from a fixed utility
 * threshold to a top-k threshold that rises during the search.
 *
 * It returns the same top-k as the definition-based miner
 * (irhuspminer.IrhuspMinerStatic), which is kept as the reference it is
 * checked against, and it hands the next growth round the same kind of
 * state: the surviving tree and, per parent, the largest bound among the
 * children it cut.
 *
 * Data layout, unchanged from the ported engine:
 * <ul>
 *   <li>the database in compressed sparse row form: item, utility, utility
 *       remaining after the position, and event index per position, with
 *       offset arrays for sequence and event boundaries;</li>
 *   <li>a projected database as three parallel primitive arrays holding, per
 *       instance, the sequence, the end position, and the best prefix
 *       utility among the matchings ending in that event;</li>
 *   <li>the co-occurrence structure (EUCS) built from an open-addressing map
 *       keyed on an item pair and stored as adjacency lists sorted by
 *       decreasing value, so a scan stops at the first entry below the
 *       threshold.</li>
 * </ul>
 *
 * What changed, and why:
 * <ul>
 *   <li>Every comparison with the threshold uses the threshold current at
 *       that moment. Nothing is filtered once at the start by a threshold, so
 *       the rising top-k threshold needs no refiltering, and using a lower
 *       threshold than the current one only loosens a bound.</li>
 *   <li>Items are no longer dropped globally for a low sequence-weighted
 *       utility. That test is made per candidate, like every other cut, so
 *       that the cut can be recorded under the parent. A global drop would
 *       remove the item under every node at once without any record, and a
 *       later round whose threshold has fallen could not find those patterns
 *       again. The global drop of IRREGULAR items stays: it does not depend
 *       on the threshold, and a pattern holding an irregular item is itself
 *       irregular.</li>
 *   <li>Every cut made on utility is recorded under the parent with a bound
 *       that does NOT depend on the threshold: the pair value for an EUCS
 *       cut, the sequence-weighted utility for that cut, the PEU value for a
 *       bound cut even when the look-ahead bound made it, and utility plus
 *       remaining utility for the node condition. The look-ahead bounds
 *       count only items that can still reach the threshold; once the
 *       threshold falls, a value recorded from them could be below the true
 *       bound.</li>
 *   <li>Utilities are long. The database is required to hold strictly
 *       positive whole-number utilities: the bounds count remaining utility
 *       of zero as "nothing left to extend", which is false once an item is
 *       worth zero, and whole numbers keep every comparison exact.</li>
 * </ul>
 *
 * The heap, the ranking and the pattern extension are written here again
 * rather than shared with the definition-based miner on purpose: the two
 * are compared with each other, and code they shared would be wrong in the
 * same way on both sides without the comparison noticing.
 */
public final class FastTopKMiner {

    /** Utility descending, ties broken by the fixed pattern order, as the reference miner ranks. */
    private static final Comparator<CandidateNode> RANKING =
            Comparator.comparingDouble(CandidateNode::getUSD).reversed()
                    .thenComparing(CandidateNode::getPattern);

    /** Largest whole number a double holds exactly; the reference miner keeps utilities as double. */
    private static final double EXACT_LIMIT = 9_007_199_254_740_992.0;

    private final int k;
    private final int kPrime;
    private final long maxReg;
    private final FastCoreConfig config;
    private final FastCoreStatistics stats = new FastCoreStatistics();

    // ----- Database in compressed sparse row form -----
    private final int numSeq;
    private final int[] seqPosStart;
    private final int[] items;
    private final long[] utils;
    private final long[] remUtils;
    private final int[] posEvent;
    private final int[] seqEvtStart;
    private final int[] evtPosStart;
    private final long[] seqUtility;
    private final int maxItemId;
    private final int maxEventsPerSeq;

    // ----- Per-item filter and co-occurrence structure -----
    private long[] swu;               // sequence-weighted utility; null when the item filter is off
    private boolean[] itemAllowed;    // false for an item that is irregular on its own
    private int[] adjIStart;
    private int[] adjSStart;
    private int[] adjIItem;
    private int[] adjSItem;
    private long[] adjIUtil;
    private long[] adjSUtil;

    // ----- Buffers reused across recursion levels -----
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
    private long[] evtMaxUtil;
    private int[] evtMaxPos;
    private int[] laStampArr;
    private int laStampCounter;

    // ----- Look-ahead membership for the node being bounded -----
    private static final int LA_SWU = 1;          // items whose SWU reaches the threshold
    private static final int LA_ALLOWED_SWU = 2;  // allowed items whose SWU reaches the threshold
    private static final int LA_NEIGHBOURS = 3;   // stamped co-occurrence neighbours
    private int laMode;
    private long laThreshold;
    private int laStamp;

    // ----- State of one run -----
    private PriorityQueue<CandidateNode> heap;
    private long theta;
    private Map<Pattern, CandidateNode> tree;
    private Map<Pattern, Double> prunedMax;

    public FastTopKMiner(SequenceDatabase db, int k, long maxReg, FastCoreConfig config) {
        this(db, k, maxReg, k, config);
    }

    /** As the four-argument form, with a pruning heap of k' &gt;= k patterns. */
    public FastTopKMiner(SequenceDatabase db, int k, long maxReg, int kPrime, FastCoreConfig config) {
        if (k <= 0) {
            throw new IllegalArgumentException("k must be positive");
        }
        if (kPrime < k) {
            throw new IllegalArgumentException("k' must be at least k, got k=" + k + " k'=" + kPrime);
        }
        this.k = k;
        this.kPrime = kPrime;
        this.maxReg = maxReg;
        this.config = config;

        // Flatten into compressed sparse row form, items of an event in increasing id order.
        List<QSequence> sequences = new ArrayList<>(db.allSequences());
        this.numSeq = sequences.size();
        int totalPos = 0;
        int totalEvt = 0;
        int maxEvents = 0;
        int maxItem = 0;
        for (QSequence s : sequences) {
            totalEvt += s.getElements().size();
            maxEvents = Math.max(maxEvents, s.getElements().size());
            for (Element e : s.getElements()) {
                totalPos += e.getItems().size();
                for (ItemUtility it : e.getItems()) {
                    if (it.getItemId() < 0) {
                        throw new IllegalArgumentException("item ids must not be negative: " + it.getItemId());
                    }
                    maxItem = Math.max(maxItem, it.getItemId());
                }
            }
        }
        this.maxItemId = maxItem;
        this.maxEventsPerSeq = maxEvents;
        this.seqPosStart = new int[numSeq + 1];
        this.seqEvtStart = new int[numSeq + 1];
        this.evtPosStart = new int[totalEvt + 1];
        this.items = new int[totalPos];
        this.utils = new long[totalPos];
        this.remUtils = new long[totalPos];
        this.posEvent = new int[totalPos];
        this.seqUtility = new long[numSeq];

        int pCur = 0;
        int eCur = 0;
        for (int s = 0; s < numSeq; s++) {
            QSequence seq = sequences.get(s);
            seqPosStart[s] = pCur;
            seqEvtStart[s] = eCur;
            int localEvent = 0;
            for (Element e : seq.getElements()) {
                evtPosStart[eCur++] = pCur;
                List<ItemUtility> sorted = new ArrayList<>(e.getItems());
                sorted.sort(Comparator.comparingInt(ItemUtility::getItemId));
                for (int j = 0; j < sorted.size(); j++) {
                    ItemUtility it = sorted.get(j);
                    if (j > 0 && sorted.get(j - 1).getItemId() == it.getItemId()) {
                        throw new IllegalArgumentException("item " + it.getItemId() + " appears twice in one event of "
                                + seq.getCustomerId());
                    }
                    items[pCur] = it.getItemId();
                    utils[pCur] = wholePositiveUtility(it, seq.getCustomerId());
                    posEvent[pCur] = localEvent;
                    pCur++;
                }
                localEvent++;
            }
            long acc = 0;
            for (int p = pCur - 1; p >= seqPosStart[s]; p--) {
                remUtils[p] = acc;
                acc += utils[p];
            }
            seqUtility[s] = acc;
        }
        seqPosStart[numSeq] = pCur;
        seqEvtStart[numSeq] = eCur;
        evtPosStart[totalEvt] = pCur;

        if (config.usesItemFilter()) {
            buildItemFilter();
            if (config.useEucs) {
                buildEucs();
            }
        }
        allocateBuffers();
    }

    private static long wholePositiveUtility(ItemUtility it, String customerId) {
        double u = it.getUtility();
        if (!(u > 0) || u != Math.rint(u) || u > EXACT_LIMIT) {
            throw new IllegalArgumentException("utility must be a positive whole number, got " + u + " for item "
                    + it.getItemId() + " of " + customerId + " (convert prices to a smaller unit first)");
        }
        return (long) u;
    }

    /** Counts describing the exploration this instance performed so far. */
    public FastCoreStatistics statistics() {
        return stats;
    }

    // ============================ ITEM FILTER ============================

    /**
     * One pass computing, per item, its sequence-weighted utility and its
     * largest gap between the sequences holding it. The utility part is only
     * stored, and compared with the current threshold per candidate. The
     * regularity part drops the item globally when regularity pruning is on:
     * a pattern holding the item occurs in a subset of the item's sequences,
     * so its largest gap is at least the item's.
     */
    private void buildItemFilter() {
        swu = new long[maxItemId + 1];
        int[] lastSid = new int[maxItemId + 1];
        Arrays.fill(lastSid, -1);
        int[] maxPer = new int[maxItemId + 1];
        int[] seen = new int[maxItemId + 1];
        Arrays.fill(seen, -1);
        for (int s = 0; s < numSeq; s++) {
            for (int p = seqPosStart[s]; p < seqPosStart[s + 1]; p++) {
                int it = items[p];
                if (seen[it] != s) {
                    seen[it] = s;
                    swu[it] += seqUtility[s];
                    int per = (lastSid[it] == -1) ? (s + 1) : (s - lastSid[it]);
                    if (per > maxPer[it]) {
                        maxPer[it] = per;
                    }
                    lastSid[it] = s;
                }
            }
        }
        itemAllowed = new boolean[maxItemId + 1];
        for (int it = 0; it <= maxItemId; it++) {
            if (lastSid[it] == -1) {
                continue;
            }
            int per = Math.max(maxPer[it], numSeq - lastSid[it]);
            itemAllowed[it] = !config.useRegularityPruning || per <= maxReg;
        }
    }

    // ============================ EUCS ============================

    /** Open-addressing map from an item pair to the utility of the sequences holding it, each counted once. */
    private static final class PairAccMap {
        long[] keys;
        long[] acc;
        int[] last;
        int size;

        PairAccMap(int cap) {
            int c = Integer.highestOneBit(Math.max(cap, 16) * 2 - 1);
            keys = new long[c];
            Arrays.fill(keys, -1L);
            acc = new long[c];
            last = new int[c];
        }

        void add(long key, int sid, long su) {
            int mask = keys.length - 1;
            int i = hash(key) & mask;
            while (true) {
                long kk = keys[i];
                if (kk == key) {
                    if (last[i] != sid) {
                        last[i] = sid;
                        acc[i] += su;
                    }
                    return;
                }
                if (kk == -1L) {
                    keys[i] = key;
                    last[i] = sid;
                    acc[i] = su;
                    size++;
                    if (size * 5L > keys.length * 3L) {
                        grow();
                    }
                    return;
                }
                i = (i + 1) & mask;
            }
        }

        private static int hash(long key) {
            long h = key * 0x9E3779B97F4A7C15L;
            return (int) (h ^ (h >>> 32));
        }

        private void grow() {
            long[] ok = keys;
            long[] oa = acc;
            int[] ol = last;
            int c = keys.length << 1;
            int mask = c - 1;
            keys = new long[c];
            Arrays.fill(keys, -1L);
            acc = new long[c];
            last = new int[c];
            for (int j = 0; j < ok.length; j++) {
                if (ok[j] == -1L) {
                    continue;
                }
                int i = hash(ok[j]) & mask;
                while (keys[i] != -1L) {
                    i = (i + 1) & mask;
                }
                keys[i] = ok[j];
                acc[i] = oa[j];
                last[i] = ol[j];
            }
        }
    }

    private static long pack(int a, int b) {
        return ((long) a << 32) | (b & 0xFFFFFFFFL);
    }

    /**
     * Pair values over the allowed items: for the same-event relation an
     * unordered pair, for the later-event relation an ordered one (earlier
     * item first). A pattern whose last item is a and which is extended by b
     * under a relation occurs only in sequences holding the pair under that
     * relation, so the pair value bounds the utility of every such pattern.
     */
    private void buildEucs() {
        PairAccMap mapI = new PairAccMap(1 << 10);
        PairAccMap mapS = new PairAccMap(1 << 10);
        int[] seenBefore = new int[maxItemId + 1];
        int[] seenStamp = new int[maxItemId + 1];
        Arrays.fill(seenStamp, -1);
        int[] evtBuf = new int[maxItemId + 1];
        for (int s = 0; s < numSeq; s++) {
            long su = seqUtility[s];
            int nb = 0;
            for (int e = seqEvtStart[s]; e < seqEvtStart[s + 1]; e++) {
                int m = 0;
                for (int p = evtPosStart[e]; p < evtPosStart[e + 1]; p++) {
                    if (itemAllowed[items[p]]) {
                        evtBuf[m++] = items[p];
                    }
                }
                for (int x = 0; x < m; x++) {
                    for (int y = x + 1; y < m; y++) {
                        int a = evtBuf[x];
                        int b = evtBuf[y];
                        mapI.add(a < b ? pack(a, b) : pack(b, a), s, su);
                    }
                }
                for (int y = 0; y < m; y++) {
                    for (int j = 0; j < nb; j++) {
                        mapS.add(pack(seenBefore[j], evtBuf[y]), s, su);
                    }
                }
                for (int y = 0; y < m; y++) {
                    int v = evtBuf[y];
                    if (seenStamp[v] != s) {
                        seenStamp[v] = s;
                        seenBefore[nb++] = v;
                    }
                }
            }
        }
        int n = maxItemId + 1;
        int[] cntI = new int[n + 1];
        int[] cntS = new int[n + 1];
        for (long key : mapI.keys) {
            if (key != -1L) {
                cntI[(int) (key >>> 32)]++;
                cntI[(int) key]++;
            }
        }
        for (long key : mapS.keys) {
            if (key != -1L) {
                cntS[(int) (key >>> 32)]++;
            }
        }
        adjIStart = prefixSum(cntI);
        adjSStart = prefixSum(cntS);
        adjIItem = new int[adjIStart[n]];
        adjIUtil = new long[adjIStart[n]];
        adjSItem = new int[adjSStart[n]];
        adjSUtil = new long[adjSStart[n]];
        int[] curI = Arrays.copyOf(adjIStart, n);
        int[] curS = Arrays.copyOf(adjSStart, n);
        for (int j = 0; j < mapI.keys.length; j++) {
            if (mapI.keys[j] == -1L) {
                continue;
            }
            int a = (int) (mapI.keys[j] >>> 32);
            int b = (int) mapI.keys[j];
            adjIItem[curI[a]] = b;
            adjIUtil[curI[a]++] = mapI.acc[j];
            adjIItem[curI[b]] = a;
            adjIUtil[curI[b]++] = mapI.acc[j];
        }
        for (int j = 0; j < mapS.keys.length; j++) {
            if (mapS.keys[j] == -1L) {
                continue;
            }
            int a = (int) (mapS.keys[j] >>> 32);
            adjSItem[curS[a]] = (int) mapS.keys[j];
            adjSUtil[curS[a]++] = mapS.acc[j];
        }
        for (int d = 0; d < n; d++) {
            sortByValueThenItem(adjIItem, adjIUtil, adjIStart[d], adjIStart[d + 1]);
            sortByValueThenItem(adjSItem, adjSUtil, adjSStart[d], adjSStart[d + 1]);
        }
    }

    private static int[] prefixSum(int[] cnt) {
        int[] out = new int[cnt.length];
        int acc = 0;
        for (int i = 0; i < cnt.length; i++) {
            out[i] = acc;
            acc += cnt[i];
        }
        return out;
    }

    /**
     * Sorts a slice by decreasing value, ties by increasing item, so the
     * exploration order does not depend on the hash map's layout.
     */
    private static void sortByValueThenItem(int[] item, long[] value, int from, int to) {
        int len = to - from;
        if (len < 2) {
            return;
        }
        long[][] pairs = new long[len][];
        for (int i = 0; i < len; i++) {
            pairs[i] = new long[]{value[from + i], item[from + i]};
        }
        Arrays.sort(pairs, (x, y) -> x[0] != y[0] ? Long.compare(y[0], x[0]) : Long.compare(x[1], y[1]));
        for (int i = 0; i < len; i++) {
            value[from + i] = pairs[i][0];
            item[from + i] = (int) pairs[i][1];
        }
    }

    private void allocateBuffers() {
        int n = maxItemId + 1;
        seqPeuI = new long[n];
        seqPeuS = new long[n];
        seqLaI = new long[n];
        seqLaS = new long[n];
        seqVisitI = new int[n];
        Arrays.fill(seqVisitI, -1);
        seqVisitS = new int[n];
        Arrays.fill(seqVisitS, -1);
        seqActI = new int[n];
        seqActS = new int[n];
        gPeuI = new long[n];
        gPeuS = new long[n];
        gLaI = new long[n];
        gLaS = new long[n];
        gMarkI = new int[n];
        Arrays.fill(gMarkI, -1);
        gMarkS = new int[n];
        Arrays.fill(gMarkS, -1);
        gActI = new int[n];
        gActS = new int[n];
        laStampArr = new int[n];
        evtMaxUtil = new long[Math.max(maxEventsPerSeq, 1)];
        evtMaxPos = new int[Math.max(maxEventsPerSeq, 1)];
    }

    // ============================ SEARCH ============================

    /** The top-k patterns, in ranking order. */
    public List<CandidateNode> mine() {
        return mineFull().getTopK();
    }

    /** Thrown when mining passes the time limit given to {@link #mineFull(long)}. */
    public static final class TimeLimitExceeded extends RuntimeException {
        TimeLimitExceeded() {
            super("the time limit was reached");
        }
    }

    private long deadlineNanos;
    private int deadlineCountdown;

    /** As {@link #mine()}, with the surviving tree and the pruned-branch records. */
    public MiningResult mineFull() {
        return mineFull(0L);
    }

    /**
     * As {@link #mineFull()}, stopping with {@link TimeLimitExceeded} once
     * System.nanoTime() reaches deadlineNanos; zero means no limit. The limit
     * is only read, never acted on otherwise, so a run that finishes returns
     * exactly what {@link #mineFull()} returns.
     */
    public MiningResult mineFull(long deadlineNanos) {
        this.deadlineNanos = deadlineNanos;
        this.deadlineCountdown = 0;
        heap = new PriorityQueue<>(RANKING.reversed());
        theta = 0;
        tree = new LinkedHashMap<>();
        prunedMax = new LinkedHashMap<>();

        InstanceList root = new InstanceList(numSeq);
        for (int s = 0; s < numSeq; s++) {
            root.add(s, -1, 0L);
        }
        expand(root, -1, Pattern.empty());

        List<CandidateNode> held = new ArrayList<>(heap);
        held.sort(RANKING);
        List<CandidateNode> topK = new ArrayList<>(held.subList(0, Math.min(k, held.size())));
        double thetaFinal = topK.size() == k ? topK.get(k - 1).getUSD() : 0.0;
        MiningResult result = new MiningResult(topK, thetaFinal, theta, maxReg, tree, prunedMax);
        stats.treeSize = tree.size();
        stats.prunedMaxEntries = prunedMax.size();
        return result;
    }

    private void admit(CandidateNode node) {
        if (node.getUSD() >= theta) {
            heap.add(node);
            while (heap.size() > kPrime) {
                heap.poll();
            }
            if (heap.size() == kPrime) {
                theta = (long) heap.peek().getUSD();
            }
        }
    }

    /**
     * Records a cut under the parent; the value must not depend on the
     * threshold. Nothing is recorded under a node that is not tracked: that
     * only happens below an irregular node, explored when regularity pruning
     * is off, and every pattern there is irregular, so no record is needed
     * and one would name a parent the next round cannot find in the tree.
     */
    private void recordCut(Pattern parent, long bound) {
        if (bound > 0 && (parent.isEmpty() || tree.containsKey(parent))) {
            prunedMax.merge(parent, (double) bound, Math::max);
        }
    }

    /** Projected database: three parallel primitive arrays that double when full. */
    private static final class InstanceList {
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
     * Bounds every candidate extension of the node, cuts what cannot reach
     * the current threshold (recording each cut under the node), and recurses
     * on the rest. lastItem is -1 at the virtual root.
     */
    private void expand(InstanceList projected, int lastItem, Pattern node) {
        if (projected.size == 0) {
            return;
        }
        if (deadlineNanos != 0 && --deadlineCountdown <= 0) {
            deadlineCountdown = 256;
            if (System.nanoTime() - deadlineNanos >= 0) {
                throw new TimeLimitExceeded();
            }
        }
        stats.expandedNodes++;

        boolean lookAhead = config.bound == FastCoreConfig.Bound.LA_PEU || config.bound == FastCoreConfig.Bound.TSU;
        if (lookAhead) {
            laThreshold = theta;
            if (config.bound == FastCoreConfig.Bound.TSU) {
                laMode = LA_SWU;
            } else if (config.useEucs && lastItem >= 0) {
                laMode = LA_NEIGHBOURS;
                laStamp = ++laStampCounter;
                for (int j = adjIStart[lastItem]; j < adjIStart[lastItem + 1] && adjIUtil[j] >= laThreshold; j++) {
                    laStampArr[adjIItem[j]] = laStamp;
                }
                for (int j = adjSStart[lastItem]; j < adjSStart[lastItem + 1] && adjSUtil[j] >= laThreshold; j++) {
                    laStampArr[adjSItem[j]] = laStamp;
                }
            } else {
                laMode = LA_ALLOWED_SWU;
            }
            computeBoundsLookAhead(projected);
        } else {
            computeBoundsPeu(projected);
        }

        int[] candidatesI = collectCandidates(lastItem, node, true);
        int[] candidatesS = collectCandidates(lastItem, node, false);
        resetGlobalAccumulators();

        for (int it : candidatesI) {
            processExtension(projected, it, true, node);
        }
        for (int it : candidatesS) {
            processExtension(projected, it, false, node);
        }
    }

    private boolean inLookAhead(int it) {
        switch (laMode) {
            case LA_SWU:
                return swu[it] >= laThreshold;
            case LA_ALLOWED_SWU:
                return itemAllowed[it] && swu[it] >= laThreshold;
            case LA_NEIGHBOURS:
                return laStampArr[it] == laStamp;
            default:
                throw new IllegalStateException("no look-ahead mode set");
        }
    }

    /**
     * PEU per candidate: in each sequence the largest prefix utility plus the
     * item plus everything after it, maximised over positions, summed over
     * sequences. The sequence-extension region is scanned once from the event
     * after the earliest instance, which reaches every later position.
     */
    private void computeBoundsPeu(InstanceList plist) {
        int i = 0;
        while (i < plist.size) {
            int s = plist.sid[i];
            int start = i;
            long maxPref = plist.pref[i];
            while (i < plist.size && plist.sid[i] == s) {
                maxPref = Math.max(maxPref, plist.pref[i]);
                i++;
            }
            stats.sequenceVisits++;
            int evBase = seqEvtStart[s];
            for (int j = start; j < i; j++) {
                int p = plist.pos[j];
                if (p < 0) {
                    continue;
                }
                int evEnd = evtPosStart[evBase + posEvent[p] + 1];
                for (int q = p + 1; q < evEnd; q++) {
                    touchI(s, items[q], maxPref + utils[q] + remUtils[q], 0);
                }
            }
            int pMin = plist.pos[start];
            int from = (pMin < 0) ? seqPosStart[s] : evtPosStart[evBase + posEvent[pMin] + 1];
            for (int q = from; q < seqPosStart[s + 1]; q++) {
                touchS(s, items[q], maxPref + utils[q] + remUtils[q], 0);
            }
            flushSequence();
        }
    }

    /**
     * Look-ahead bound, per instance: its prefix utility, plus the item, plus
     * the utility of the look-ahead items after it, found by scanning back
     * from the end of the sequence. The PEU value of the same instance and
     * position is kept alongside, because a cut made with the look-ahead bound
     * is recorded with PEU, which does not depend on the threshold.
     */
    private void computeBoundsLookAhead(InstanceList plist) {
        int i = 0;
        while (i < plist.size) {
            int s = plist.sid[i];
            int start = i;
            while (i < plist.size && plist.sid[i] == s) {
                i++;
            }
            stats.sequenceVisits++;
            int evBase = seqEvtStart[s];
            int seqEnd = seqPosStart[s + 1];
            for (int j = start; j < i; j++) {
                int p = plist.pos[j];
                long pref = plist.pref[j];
                long lar = 0;
                int sFrom = (p < 0) ? seqPosStart[s] : evtPosStart[evBase + posEvent[p] + 1];
                for (int q = seqEnd - 1; q >= sFrom; q--) {
                    int it = items[q];
                    touchS(s, it, pref + utils[q] + remUtils[q], pref + utils[q] + lar);
                    if (inLookAhead(it)) {
                        lar += utils[q];
                    }
                }
                if (p >= 0) {
                    for (int q = sFrom - 1; q > p; q--) {
                        int it = items[q];
                        touchI(s, it, pref + utils[q] + remUtils[q], pref + utils[q] + lar);
                        if (inLookAhead(it)) {
                            lar += utils[q];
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

    /**
     * The candidates surviving the item filter, EUCS and the bound, against
     * the threshold current now. Every cut on utility is recorded under the
     * node with a threshold-free bound; cuts for irregularity and extensions
     * that occur nowhere need no record.
     */
    private int[] collectCandidates(int lastItem, Pattern node, boolean iExt) {
        long[] peu = iExt ? gPeuI : gPeuS;
        long[] la = iExt ? gLaI : gLaS;
        int[] mark = iExt ? gMarkI : gMarkS;
        List<Integer> out = new ArrayList<>();

        if (config.useEucs && lastItem >= 0) {
            int[] start = iExt ? adjIStart : adjSStart;
            int[] adjItem = iExt ? adjIItem : adjSItem;
            long[] adjUtil = iExt ? adjIUtil : adjSUtil;
            for (int j = start[lastItem]; j < start[lastItem + 1]; j++) {
                stats.candidates++;
                if (adjUtil[j] < theta) {
                    // Sorted by decreasing value: this entry and every later one are below the
                    // threshold, and this entry's value bounds all of them.
                    stats.cutByEucs += start[lastItem + 1] - j;
                    stats.candidates += start[lastItem + 1] - j - 1;
                    recordCut(node, adjUtil[j]);
                    break;
                }
                int it = adjItem[j];
                if (mark[it] == -1) {
                    continue; // never follows the prefix: the extension occurs nowhere
                }
                considerCandidate(it, node, peu, la, out);
            }
        } else {
            int[] act = iExt ? gActI : gActS;
            int cnt = iExt ? gNumI : gNumS;
            int[] sorted = Arrays.copyOf(act, cnt);
            Arrays.sort(sorted); // a fixed exploration order, so runs are reproducible
            for (int it : sorted) {
                stats.candidates++;
                considerCandidate(it, node, peu, la, out);
            }
        }
        int[] result = new int[out.size()];
        for (int j = 0; j < result.length; j++) {
            result[j] = out.get(j);
        }
        return result;
    }

    private void considerCandidate(int it, Pattern node, long[] peu, long[] la, List<Integer> out) {
        if (config.usesItemFilter()) {
            if (!itemAllowed[it]) {
                return; // irregular on its own, so is every pattern holding it
            }
            if (swu[it] < theta) {
                stats.cutBySwu++;
                recordCut(node, swu[it]);
                return;
            }
        }
        if (config.bound != FastCoreConfig.Bound.NONE) {
            boolean lookAhead = config.bound == FastCoreConfig.Bound.LA_PEU || config.bound == FastCoreConfig.Bound.TSU;
            long bound = lookAhead ? la[it] : peu[it];
            if (bound < theta) {
                stats.cutByBound++;
                recordCut(node, peu[it]);
                return;
            }
        }
        out.add(it);
    }

    /**
     * Builds the projection of the node extended by one candidate, keeping one
     * instance per end event with the largest prefix utility, then accepts,
     * cuts or recurses.
     */
    private void processExtension(InstanceList parent, int candidate, boolean isIExt, Pattern parentPattern) {
        stats.projectedNodes++;
        InstanceList next = new InstanceList(64);
        long totalUtil = 0;
        long totalRu = 0;
        int lastSid = -1;
        int maxPeriod = 0;
        List<Integer> occurrences = new ArrayList<>();

        int i = 0;
        while (i < parent.size) {
            int s = parent.sid[i];
            if (config.useRegularityPruning) {
                // The candidate's next occurrence, if any, is in s or later.
                int gap = (lastSid == -1) ? (s + 1) : (s - lastSid);
                if (gap > maxReg) {
                    stats.cutByRegularity++;
                    return;
                }
            }
            int start = i;
            while (i < parent.size && parent.sid[i] == s) {
                i++;
            }
            int end = i;
            stats.sequenceVisits++;

            int evBase = seqEvtStart[s];
            int nEvents = seqEvtStart[s + 1] - evBase;
            for (int e = 0; e < nEvents; e++) {
                evtMaxUtil[e] = -1L;
            }
            boolean found = false;
            long maxUtilSeq = 0;
            long ruFirst = 0;
            boolean first = true;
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
                    to = evtPosStart[evBase + posEvent[p] + 1];
                } else {
                    from = (p < 0) ? seqPosStart[s] : evtPosStart[evBase + posEvent[p] + 1];
                    to = seqPosStart[s + 1];
                }
                for (int q = from; q < to; q++) {
                    if (items[q] == candidate) {
                        long nu = pref + utils[q];
                        int e = posEvent[q];
                        if (nu > evtMaxUtil[e]) {
                            evtMaxUtil[e] = nu;
                            evtMaxPos[e] = q;
                            found = true;
                            maxUtilSeq = Math.max(maxUtilSeq, nu);
                            if (first) {
                                // Instances come in increasing position, so the first match is the
                                // earliest one and has the largest remaining utility.
                                ruFirst = remUtils[q];
                                first = false;
                            }
                        }
                        if (isIExt) {
                            break;
                        }
                        q = evtPosStart[evBase + e + 1] - 1; // one match per event
                    }
                }
            }
            if (found) {
                for (int e = 0; e < nEvents; e++) {
                    if (evtMaxUtil[e] >= 0) {
                        next.add(s, evtMaxPos[e], evtMaxUtil[e]);
                    }
                }
                totalUtil += maxUtilSeq;
                totalRu += ruFirst;
                int per = (lastSid == -1) ? (s + 1) : (s - lastSid);
                maxPeriod = Math.max(maxPeriod, per);
                lastSid = s;
                occurrences.add(s);
            }
        }

        if (lastSid == -1) {
            return; // occurs nowhere
        }
        int finalPer = numSeq - lastSid;
        if (config.useRegularityPruning && finalPer > maxReg) {
            stats.cutByRegularity++;
            return;
        }
        maxPeriod = Math.max(maxPeriod, finalPer);
        boolean regular = maxPeriod <= maxReg;
        Pattern child = extend(parentPattern, candidate, isIExt);
        long nodeBound = totalUtil + totalRu; // bounds the utility of every descendant, whatever the threshold

        if (!regular) {
            // Not tracked: every descendant is irregular too, so nothing below needs a record.
            if (config.useRegularityPruning) {
                stats.cutByRegularity++;
                return;
            }
            if (nodeBound < theta) {
                stats.cutByNodeCondition++;
                return;
            }
            expand(next, candidate, child);
            return;
        }

        RegularityTracker tracker = new RegularityTracker();
        for (int s : occurrences) {
            tracker.insertOccurrence(s + 1);
        }
        CandidateNode tracked = new CandidateNode(child, nodeBound, totalUtil, tracker);
        tree.put(child, tracked);
        admit(tracked);
        if (nodeBound < theta) {
            stats.cutByNodeCondition++;
            recordCut(child, nodeBound); // covers every child of this node
            return;
        }
        expand(next, candidate, child);
    }

    private static Pattern extend(Pattern parent, int item, boolean iExt) {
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
}

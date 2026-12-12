// SPDX-License-Identifier: MIT
package irhuspminer.fastcore;

import preprocessing.model.Element;
import preprocessing.model.ItemUtility;
import preprocessing.model.QSequence;
import preprocessing.model.SequenceDatabase;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * A sequence database that grows by append-only batches, in the compact
 * layout of the fast core, together with the per-item structures the
 * incremental search reads, all maintained per batch.
 *
 * <p>Rows. Every sequence is a contiguous run of positions (item, utility,
 * utility remaining after the position, event index) and of event starts.
 * When a batch extends a sequence or adds one, its new version is written at
 * the end of the arrays and the sequence is pointed at it; the unchanged
 * sequences are not touched. The old version of an extended sequence is
 * required to be a prefix of the new one, event for event, which is checked
 * on the rows, so the old version is read off the new rows by cutting them at
 * the old number of events: a prefix utility depends only on earlier events,
 * and the utility remaining after a position of the old part is the new one
 * minus what the batch appended. Abandoned rows are reclaimed once they
 * outnumber the live ones.
 *
 * <p>Items are renumbered densely in the order they first appear, so arrays
 * indexed by item have the size of the number of distinct items and not of
 * the largest id. Within an event, items are ordered by their ORIGINAL id,
 * the order patterns are written in, so the positional rules of the search
 * (an item later in the same event extends the itemset) are unchanged.
 *
 * <p>Per item, maintained per batch from the touched sequences only:
 * <ul>
 *   <li>the sorted 1-based positions of the sequences holding it (an
 *       inverted index), with the summaries its regularity is read from;</li>
 *   <li>its sequence-weighted utility: for a touched sequence, the old
 *       version's utility is taken off every item the old version held and
 *       the new version's utility is added to every item the new one
 *       holds;</li>
 *   <li>the co-occurrence values: per unordered pair in a common event, and
 *       per ordered pair in an earlier and a later event, the utility of the
 *       sequences holding the pair, each sequence counted once, maintained
 *       the same way.</li>
 * </ul>
 *
 * <p>The regularity of a pair, over the sequences holding both items
 * anywhere, is computed when first asked for, by merging the two inverted
 * lists, and kept until a batch changes the list of one of the two items.
 */
final class GrowingDatabase {

    private static final double EXACT_LIMIT = 9_007_199_254_740_992.0;

    // ----- item dictionary -----
    private final Map<Integer, Integer> denseOf = new HashMap<>();
    private int[] origOf = new int[64];
    int numItems;

    // ----- sequences -----
    int numSeq;
    private String[] customerIds = new String[64];
    int[] seqPosStart = new int[64];
    int[] seqPosEnd = new int[64];
    int[] seqEvtStart = new int[64];
    int[] seqEvtCount = new int[64];
    long[] seqUtility = new long[64];

    // ----- rows -----
    int[] items = new int[1024];
    long[] utils = new long[1024];
    long[] remUtils = new long[1024];
    int[] posEvent = new int[1024];
    int posUsed;
    int[] evtPosStart = new int[256];
    int evtUsed;
    private long livePositions;
    private long liveEvents;

    // ----- the current batch -----
    int round = -1;
    int oldNumSeq;
    /** Old sequences the current batch extended; 0 when the batch only appends new sequences. */
    int extendedSequences;
    private int[] ldb = new int[16];
    private int ldbCount;
    private boolean[] ldbMark = new boolean[64];
    private int[] oldPosCount = new int[64];
    private int[] oldEvtCount = new int[64];
    private long[] appended = new long[64];

    // ----- per item -----
    long[] swu = new long[64];
    OccurrenceList[] itemOcc = new OccurrenceList[64];
    private int[] itemVersion = new int[64];
    final LongLongMap pairSameEvent = new LongLongMap(1 << 12);
    final LongLongMap pairLaterEvent = new LongLongMap(1 << 12);
    private final Map<Long, long[]> pairRegularity = new HashMap<>();

    // ----- scratch -----
    private int[] itemStamp = new int[64];
    private int stamp;
    private long[] pairBuffer = new long[256];

    // ----- counters of the maintenance work, per batch -----
    long batchSequences;
    long batchPositions;
    /** Number of times the abandoned rows were reclaimed, over the life of the database. */
    int compactions;

    /** Whether the co-occurrence values are maintained; they grow with the square of the items per sequence. */
    final boolean maintainPairs;

    GrowingDatabase(SequenceDatabase initial) {
        this(initial, true);
    }

    GrowingDatabase(SequenceDatabase initial, boolean maintainPairs) {
        this.maintainPairs = maintainPairs;
        applyRound(initial);
    }

    // ============================ READS ============================

    int pairRegularityCacheSize() {
        return pairRegularity.size();
    }

    int orig(int dense) {
        return origOf[dense];
    }

    /** The dense id of an original item id, or -1 when the item has not appeared. */
    int dense(int orig) {
        Integer d = denseOf.get(orig);
        return d == null ? -1 : d;
    }

    String customerId(int s) {
        return customerIds[s];
    }

    /** The sequences the current batch touched (extended or added), in increasing index. */
    int[] ldb() {
        return Arrays.copyOf(ldb, ldbCount);
    }

    int ldbCount() {
        return ldbCount;
    }

    int ldbAt(int i) {
        return ldb[i];
    }

    boolean isLdb(int s) {
        return ldbMark[s];
    }

    boolean isNew(int s) {
        return s >= oldNumSeq;
    }

    /** End of the part of the rows that was already there before this batch; the start for a new sequence. */
    int oldPosEnd(int s) {
        return seqPosStart[s] + oldPosCount[s];
    }

    int oldEvtCount(int s) {
        return oldEvtCount[s];
    }

    /** Utility the batch appended to the sequence: all of it for a new sequence. */
    long appendedUtility(int s) {
        return appended[s];
    }

    boolean itemRegular(int x, long maxReg) {
        OccurrenceList occ = itemOcc[x];
        return !occ.isEmpty() && occ.reg(numSeq) <= maxReg;
    }

    long pairSame(int a, int b) {
        requirePairs();
        return pairSameEvent.get(a < b ? LongLongMap.pack(a, b) : LongLongMap.pack(b, a));
    }

    long pairLater(int earlier, int later) {
        requirePairs();
        return pairLaterEvent.get(LongLongMap.pack(earlier, later));
    }

    private void requirePairs() {
        if (!maintainPairs) {
            throw new IllegalStateException("co-occurrence values are not maintained by this database");
        }
    }

    /**
     * Regularity of the set of sequences holding both items, against the
     * current number of sequences; Long.MAX_VALUE when no sequence holds both.
     */
    long pairReg(int a, int b) {
        if (a == b) {
            return itemOcc[a].isEmpty() ? Long.MAX_VALUE : itemOcc[a].reg(numSeq);
        }
        int lo = Math.min(a, b);
        int hi = Math.max(a, b);
        long key = LongLongMap.pack(lo, hi);
        long[] summary = pairRegularity.get(key);
        if (summary == null || summary[0] != itemVersion[lo] || summary[1] != itemVersion[hi]) {
            summary = intersect(itemOcc[lo], itemOcc[hi]);
            summary[0] = itemVersion[lo];
            summary[1] = itemVersion[hi];
            pairRegularity.put(key, summary);
        }
        if (summary[2] == 0) {
            return Long.MAX_VALUE;
        }
        return Math.max(summary[4], Math.max(summary[2], (long) numSeq + 1 - summary[3]));
    }

    /** {version a, version b, first, last, largest interior gap} of the intersection; first = 0 when empty. */
    private static long[] intersect(OccurrenceList x, OccurrenceList y) {
        long[] out = new long[5];
        int i = 0;
        int j = 0;
        long previous = -1;
        while (i < x.size() && j < y.size()) {
            int a = x.get(i);
            int b = y.get(j);
            if (a < b) {
                i++;
            } else if (b < a) {
                j++;
            } else {
                if (previous < 0) {
                    out[2] = a;
                } else {
                    out[4] = Math.max(out[4], a - previous);
                }
                previous = a;
                out[3] = a;
                i++;
                j++;
            }
        }
        return out;
    }

    // ============================ BATCHES ============================

    /**
     * Brings the database to the given version, which must keep every
     * customer of the current one, in the same order, with its events as a
     * prefix of the new ones, and may add customers at the end.
     */
    void applyRound(SequenceDatabase grown) {
        round++;
        for (int i = 0; i < ldbCount; i++) {
            ldbMark[ldb[i]] = false;
        }
        ldbCount = 0;
        extendedSequences = 0;
        oldNumSeq = numSeq;
        batchSequences = 0;
        batchPositions = 0;
        if (grown.size() < numSeq) {
            throw new IllegalArgumentException("the grown database holds " + grown.size() + " sequences, fewer than the "
                    + numSeq + " already there: growth is append-only");
        }
        int s = 0;
        for (Map.Entry<String, QSequence> entry : grown.asMap().entrySet()) {
            QSequence q = entry.getValue();
            if (s < oldNumSeq) {
                if (!entry.getKey().equals(customerIds[s])) {
                    throw new IllegalArgumentException("sequence " + (s + 1) + " is customer " + entry.getKey()
                            + " in the grown database and " + customerIds[s] + " before: customers must keep their "
                            + "order, and new ones come at the end");
                }
                int oldEvents = seqEvtCount[s];
                if (q.length() < oldEvents) {
                    throw new IllegalArgumentException("customer " + entry.getKey() + " has fewer events than before: "
                            + "growth is append-only");
                }
                if (q.length() > oldEvents) {
                    checkPrefix(s, q);
                    extendedSequences++;
                    long oldUtility = seqUtility[s];
                    int oldPositions = seqPosEnd[s] - seqPosStart[s];
                    livePositions -= oldPositions;
                    liveEvents -= oldEvents + 1;
                    writeRows(s, q);
                    markLdb(s, oldPositions, oldEvents, seqUtility[s] - oldUtility);
                    updateItemStructures(s, oldEvents, oldUtility);
                }
            } else {
                ensureSequenceCapacity(s + 1);
                customerIds[s] = entry.getKey();
                numSeq = s + 1;
                writeRows(s, q);
                markLdb(s, 0, 0, seqUtility[s]);
                updateItemStructures(s, 0, 0);
            }
            s++;
        }
        if (posUsed > 2 * livePositions + 4096) {
            compact();
        }
    }

    private void markLdb(int s, int oldPositions, int oldEvents, long appendedUtility) {
        if (ldbCount == ldb.length) {
            ldb = Arrays.copyOf(ldb, ldbCount * 2);
        }
        ldb[ldbCount++] = s;
        ldbMark[s] = true;
        oldPosCount[s] = oldPositions;
        oldEvtCount[s] = oldEvents;
        appended[s] = appendedUtility;
        batchSequences++;
        batchPositions += seqPosEnd[s] - seqPosStart[s];
    }

    private static List<ItemUtility> sortedItems(Element e) {
        List<ItemUtility> sorted = new ArrayList<>(e.getItems());
        sorted.sort(Comparator.comparingInt(ItemUtility::getItemId));
        return sorted;
    }

    /** The stored events of sequence s must equal the first events of its new version. */
    private void checkPrefix(int s, QSequence q) {
        List<Element> elements = q.getElements();
        for (int e = 0; e < seqEvtCount[s]; e++) {
            int from = evtPosStart[seqEvtStart[s] + e];
            int to = evtPosStart[seqEvtStart[s] + e + 1];
            List<ItemUtility> sorted = sortedItems(elements.get(e));
            boolean same = sorted.size() == to - from;
            for (int j = 0; same && j < sorted.size(); j++) {
                ItemUtility it = sorted.get(j);
                same = origOf[items[from + j]] == it.getItemId() && utils[from + j] == wholePositive(it, customerIds[s]);
            }
            if (!same) {
                throw new IllegalArgumentException("event " + (e + 1) + " of customer " + customerIds[s]
                        + " changed: growth must only append events after the existing ones");
            }
        }
    }

    private static long wholePositive(ItemUtility it, String customerId) {
        double u = it.getUtility();
        if (!(u > 0) || u != Math.rint(u) || u > EXACT_LIMIT) {
            throw new IllegalArgumentException("utility must be a positive whole number, got " + u + " for item "
                    + it.getItemId() + " of " + customerId + " (convert prices to a smaller unit first)");
        }
        return (long) u;
    }

    private int denseId(int orig) {
        Integer d = denseOf.get(orig);
        if (d != null) {
            return d;
        }
        if (orig < 0) {
            throw new IllegalArgumentException("item ids must not be negative: " + orig);
        }
        int id = numItems++;
        if (id == origOf.length) {
            int n = id * 2;
            origOf = Arrays.copyOf(origOf, n);
            swu = Arrays.copyOf(swu, n);
            itemOcc = Arrays.copyOf(itemOcc, n);
            itemVersion = Arrays.copyOf(itemVersion, n);
            itemStamp = Arrays.copyOf(itemStamp, n);
        }
        origOf[id] = orig;
        itemOcc[id] = new OccurrenceList();
        itemVersion[id] = round;
        denseOf.put(orig, id);
        return id;
    }

    /** Writes the full new version of a sequence at the end of the rows and points the sequence at it. */
    private void writeRows(int s, QSequence q) {
        List<Element> elements = q.getElements();
        int positions = 0;
        for (Element e : elements) {
            positions += e.getItems().size();
        }
        ensureRowCapacity(posUsed + positions, evtUsed + elements.size() + 1);
        int start = posUsed;
        int evtStart = evtUsed;
        int local = 0;
        for (Element e : elements) {
            evtPosStart[evtUsed++] = posUsed;
            List<ItemUtility> sorted = sortedItems(e);
            for (int j = 0; j < sorted.size(); j++) {
                ItemUtility it = sorted.get(j);
                if (j > 0 && sorted.get(j - 1).getItemId() == it.getItemId()) {
                    throw new IllegalArgumentException("item " + it.getItemId() + " appears twice in one event of "
                            + customerIds[s]);
                }
                items[posUsed] = denseId(it.getItemId());
                utils[posUsed] = wholePositive(it, customerIds[s]);
                posEvent[posUsed] = local;
                posUsed++;
            }
            local++;
        }
        evtPosStart[evtUsed++] = posUsed;
        long acc = 0;
        for (int p = posUsed - 1; p >= start; p--) {
            remUtils[p] = acc;
            acc += utils[p];
        }
        seqPosStart[s] = start;
        seqPosEnd[s] = posUsed;
        seqEvtStart[s] = evtStart;
        seqEvtCount[s] = elements.size();
        seqUtility[s] = acc;
        livePositions += positions;
        liveEvents += elements.size() + 1;
    }

    /**
     * Takes the old version of sequence s (its first oldEvents events) off the
     * per-item structures and puts the new version on.
     */
    private void updateItemStructures(int s, int oldEvents, long oldUtility) {
        int oldEnd = evtPosStart[seqEvtStart[s] + oldEvents];
        // Items of the old version, stamped, and their weighted utility taken off.
        int oldStamp = ++stamp;
        for (int p = seqPosStart[s]; p < oldEnd; p++) {
            int x = items[p];
            if (itemStamp[x] != oldStamp) {
                itemStamp[x] = oldStamp;
                swu[x] -= oldUtility;
            }
        }
        int newStamp = ++stamp;
        for (int p = seqPosStart[s]; p < seqPosEnd[s]; p++) {
            int x = items[p];
            if (itemStamp[x] == newStamp) {
                continue;
            }
            boolean wasThere = itemStamp[x] == oldStamp;
            itemStamp[x] = newStamp;
            swu[x] += seqUtility[s];
            if (!wasThere) {
                OccurrenceList occ = itemOcc[x];
                if (occ.isEmpty() || occ.last() < s + 1) {
                    occ.append(s + 1);
                } else {
                    occ.insert(s + 1);
                }
                itemVersion[x] = round;
            }
        }
        if (!maintainPairs) {
            return;
        }
        if (oldEvents > 0) {
            applyPairs(s, oldEvents, -oldUtility);
        }
        applyPairs(s, seqEvtCount[s], seqUtility[s]);
    }

    /** Adds delta to every co-occurrence value the first `events` events of s hold, each pair once. */
    private void applyPairs(int s, int events, long delta) {
        int n = 0;
        int base = seqEvtStart[s];
        int seenStamp = ++stamp;
        int[] seen = new int[16];
        int seenCount = 0;
        for (int e = 0; e < events; e++) {
            int from = evtPosStart[base + e];
            int to = evtPosStart[base + e + 1];
            for (int x = from; x < to; x++) {
                for (int y = x + 1; y < to; y++) {
                    int a = items[x];
                    int b = items[y];
                    n = push(n, (a < b ? LongLongMap.pack(a, b) : LongLongMap.pack(b, a)) << 1);
                }
                for (int j = 0; j < seenCount; j++) {
                    n = push(n, (LongLongMap.pack(seen[j], items[x]) << 1) | 1L);
                }
            }
            for (int x = from; x < to; x++) {
                int v = items[x];
                if (itemStamp[v] != seenStamp) {
                    itemStamp[v] = seenStamp;
                    if (seenCount == seen.length) {
                        seen = Arrays.copyOf(seen, seenCount * 2);
                    }
                    seen[seenCount++] = v;
                }
            }
        }
        Arrays.sort(pairBuffer, 0, n);
        for (int i = 0; i < n; i++) {
            if (i > 0 && pairBuffer[i] == pairBuffer[i - 1]) {
                continue;
            }
            long key = pairBuffer[i] >>> 1;
            if ((pairBuffer[i] & 1L) == 0) {
                pairSameEvent.add(key, delta);
            } else {
                pairLaterEvent.add(key, delta);
            }
        }
    }

    private int push(int n, long value) {
        if (n == pairBuffer.length) {
            pairBuffer = Arrays.copyOf(pairBuffer, n * 2);
        }
        pairBuffer[n] = value;
        return n + 1;
    }

    private void ensureSequenceCapacity(int n) {
        if (n <= customerIds.length) {
            return;
        }
        int c = Math.max(n, customerIds.length * 2);
        customerIds = Arrays.copyOf(customerIds, c);
        seqPosStart = Arrays.copyOf(seqPosStart, c);
        seqPosEnd = Arrays.copyOf(seqPosEnd, c);
        seqEvtStart = Arrays.copyOf(seqEvtStart, c);
        seqEvtCount = Arrays.copyOf(seqEvtCount, c);
        seqUtility = Arrays.copyOf(seqUtility, c);
        ldbMark = Arrays.copyOf(ldbMark, c);
        oldPosCount = Arrays.copyOf(oldPosCount, c);
        oldEvtCount = Arrays.copyOf(oldEvtCount, c);
        appended = Arrays.copyOf(appended, c);
    }

    private void ensureRowCapacity(int positions, int events) {
        if (positions > items.length) {
            int c = Math.max(positions, items.length * 2);
            items = Arrays.copyOf(items, c);
            utils = Arrays.copyOf(utils, c);
            remUtils = Arrays.copyOf(remUtils, c);
            posEvent = Arrays.copyOf(posEvent, c);
        }
        if (events > evtPosStart.length) {
            evtPosStart = Arrays.copyOf(evtPosStart, Math.max(events, evtPosStart.length * 2));
        }
    }

    /** Copies the live rows to fresh arrays, in sequence order, dropping the abandoned ones. */
    private void compact() {
        compactions++;
        int[] nItems = new int[(int) Math.max(livePositions * 2, 1024)];
        long[] nUtils = new long[nItems.length];
        long[] nRem = new long[nItems.length];
        int[] nPosEvent = new int[nItems.length];
        int[] nEvt = new int[(int) Math.max(liveEvents * 2, 256)];
        int p = 0;
        int ev = 0;
        for (int s = 0; s < numSeq; s++) {
            int from = seqPosStart[s];
            int len = seqPosEnd[s] - from;
            System.arraycopy(items, from, nItems, p, len);
            System.arraycopy(utils, from, nUtils, p, len);
            System.arraycopy(remUtils, from, nRem, p, len);
            System.arraycopy(posEvent, from, nPosEvent, p, len);
            int evFrom = seqEvtStart[s];
            for (int e = 0; e <= seqEvtCount[s]; e++) {
                nEvt[ev + e] = evtPosStart[evFrom + e] - from + p;
            }
            seqPosStart[s] = p;
            seqPosEnd[s] = p + len;
            seqEvtStart[s] = ev;
            p += len;
            ev += seqEvtCount[s] + 1;
        }
        items = nItems;
        utils = nUtils;
        remUtils = nRem;
        posEvent = nPosEvent;
        evtPosStart = nEvt;
        posUsed = p;
        evtUsed = ev;
    }
}

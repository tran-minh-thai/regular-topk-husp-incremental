// SPDX-License-Identifier: MIT
package irhuspminer.fastcore;

import irhuspminer.regularity.GlobalDatabaseSize;
import irhuspminer.regularity.RegularityTracker;
import irhuspminer.utility.Pattern;
import irhuspminer.utility.SequenceUtility;
import org.junit.jupiter.api.Test;
import preprocessing.model.Element;
import preprocessing.model.ItemUtility;
import preprocessing.model.QSequence;
import preprocessing.model.SequenceDatabase;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What the growing database maintains per batch, recomputed after every
 * batch from the definitions on the current version of the database, by code
 * that shares nothing with the maintenance:
 *
 * <ul>
 *   <li>the rows of every sequence (items in original id order, utilities,
 *       utility remaining after each position);</li>
 *   <li>which sequences the batch touched, their old number of events and the
 *       utility appended;</li>
 *   <li>per item, the sequences holding it, its regularity and its
 *       sequence-weighted utility;</li>
 *   <li>per pair, the co-occurrence values in one event and in a later event,
 *       and the regularity of the sequences holding both items.</li>
 * </ul>
 *
 * A value maintained too HIGH only loosens a bound, so comparing mining
 * results cannot see it: this test is the one that can.
 *
 * It also checks the two regularity filters by exhaustive enumeration: no
 * regular pattern has a pair of items, or a parent and an extension item,
 * whose shared sequences the filters would call irregular.
 */
class GrowingDatabaseTest {

    static Element randomElement(Random rnd, long ts, int maxItem) {
        int numItems = 1 + rnd.nextInt(3);
        Set<Integer> used = new HashSet<>();
        List<ItemUtility> items = new ArrayList<>();
        while (items.size() < numItems) {
            int item = 1 + rnd.nextInt(maxItem);
            if (used.add(item)) {
                items.add(new ItemUtility(item, 1 + rnd.nextInt(3), 1 + rnd.nextInt(5)));
            }
        }
        return new Element(ts, items);
    }

    static SequenceDatabase randomDatabase(Random rnd, int customers, int maxItem) {
        Map<String, QSequence> m = new LinkedHashMap<>();
        for (int c = 1; c <= customers; c++) {
            List<Element> elements = new ArrayList<>();
            int n = 1 + rnd.nextInt(4);
            for (int e = 0; e < n; e++) {
                elements.add(randomElement(rnd, e + 1, maxItem));
            }
            m.put("c" + c, new QSequence("c" + c, elements));
        }
        return new SequenceDatabase(m);
    }

    /** Extends some customers and adds some, with item ids up to maxItem + grow so new items appear. */
    static SequenceDatabase grow(Random rnd, SequenceDatabase db, int maxItem, int extended, int added) {
        Map<String, QSequence> m = new LinkedHashMap<>(db.asMap());
        List<String> ids = new ArrayList<>(m.keySet());
        for (int i = 0; i < extended; i++) {
            String cid = ids.get(rnd.nextInt(ids.size()));
            QSequence old = m.get(cid);
            List<Element> merged = new ArrayList<>(old.getElements());
            int n = 1 + rnd.nextInt(2);
            for (int e = 0; e < n; e++) {
                merged.add(randomElement(rnd, old.lastTimestamp() + 1 + e, maxItem));
            }
            m.put(cid, new QSequence(cid, merged));
        }
        for (int a = 0; a < added; a++) {
            String cid = "c" + (m.size() + 1);
            List<Element> elements = new ArrayList<>();
            int n = 1 + rnd.nextInt(3);
            for (int e = 0; e < n; e++) {
                elements.add(randomElement(rnd, e + 1, maxItem));
            }
            m.put(cid, new QSequence(cid, elements));
        }
        return new SequenceDatabase(m);
    }

    // ----- definitions -----

    static long seqUtility(QSequence s) {
        return Math.round(s.getUtility());
    }

    static boolean holds(QSequence s, int item) {
        for (Element e : s.getElements()) {
            if (e.containsItem(item)) {
                return true;
            }
        }
        return false;
    }

    static boolean holdsSameEvent(QSequence s, int a, int b) {
        for (Element e : s.getElements()) {
            if (e.containsItem(a) && e.containsItem(b)) {
                return true;
            }
        }
        return false;
    }

    static boolean holdsLater(QSequence s, int earlier, int later) {
        List<Element> es = s.getElements();
        for (int i = 0; i < es.size(); i++) {
            for (int j = i + 1; j < es.size(); j++) {
                if (es.get(i).containsItem(earlier) && es.get(j).containsItem(later)) {
                    return true;
                }
            }
        }
        return false;
    }

    /** Largest gap between consecutive points of {0} u positions u {n + 1}; MAX when there is no position. */
    static long regOf(List<Integer> positions, int n) {
        if (positions.isEmpty()) {
            return Long.MAX_VALUE;
        }
        long worst = 0;
        int previous = 0;
        for (int p : positions) {
            worst = Math.max(worst, p - previous);
            previous = p;
        }
        return Math.max(worst, n + 1 - previous);
    }

    static TreeSet<Integer> itemsOf(SequenceDatabase db) {
        TreeSet<Integer> all = new TreeSet<>();
        for (QSequence s : db.allSequences()) {
            for (Element e : s.getElements()) {
                for (ItemUtility it : e.getItems()) {
                    all.add(it.getItemId());
                }
            }
        }
        return all;
    }

    /** Compares every maintained structure with its definition; returns the number of pair checks made. */
    static long checkAgainstDefinitions(GrowingDatabase g, SequenceDatabase db, SequenceDatabase before, String where) {
        List<QSequence> seqs = new ArrayList<>(db.allSequences());
        int n = seqs.size();
        assertEquals(n, g.numSeq, where + ": number of sequences");
        // rows and batch information
        for (int s = 0; s < n; s++) {
            QSequence q = seqs.get(s);
            assertEquals(q.getCustomerId(), g.customerId(s), where);
            int p = g.seqPosStart[s];
            for (int e = 0; e < q.length(); e++) {
                List<ItemUtility> sorted = new ArrayList<>(q.getElements().get(e).getItems());
                sorted.sort((x, y) -> Integer.compare(x.getItemId(), y.getItemId()));
                for (ItemUtility it : sorted) {
                    assertEquals(it.getItemId(), g.orig(g.items[p]), where + ": item at " + s + "/" + e);
                    assertEquals(Math.round(it.getUtility()), g.utils[p], where + ": utility at " + s + "/" + e);
                    double rem = SequenceUtility.remainingUtility(it.getItemId(), e, q);
                    assertEquals(Math.round(rem), g.remUtils[p], where + ": remaining utility at " + s + "/" + e);
                    assertEquals(e, g.posEvent[p], where);
                    p++;
                }
            }
            assertEquals(p, g.seqPosEnd[s], where + ": end of the rows of " + s);
            QSequence old = before == null ? null : before.get(q.getCustomerId());
            boolean changed = old == null || old.length() != q.length();
            assertEquals(changed, g.isLdb(s), where + ": touched mark of " + s);
            if (changed) {
                int oldEvents = old == null ? 0 : old.length();
                long oldUtility = old == null ? 0 : seqUtility(old);
                assertEquals(oldEvents, g.oldEvtCount(s), where + ": old event count of " + s);
                assertEquals(seqUtility(q) - oldUtility, g.appendedUtility(s), where + ": appended utility of " + s);
                int oldPositions = 0;
                for (int e = 0; e < oldEvents; e++) {
                    oldPositions += q.getElements().get(e).getItems().size();
                }
                assertEquals(g.seqPosStart[s] + oldPositions, g.oldPosEnd(s), where + ": old end of " + s);
            }
        }
        // per item
        List<Integer> items = new ArrayList<>(itemsOf(db));
        for (int x : items) {
            int d = g.dense(x);
            assertTrue(d >= 0, where + ": item " + x + " has no dense id");
            List<Integer> positions = new ArrayList<>();
            long swu = 0;
            for (int s = 0; s < n; s++) {
                if (holds(seqs.get(s), x)) {
                    positions.add(s + 1);
                    swu += seqUtility(seqs.get(s));
                }
            }
            assertEquals(positions.toString(), g.itemOcc[d].toString(), where + ": sequences holding " + x);
            assertEquals(regOf(positions, n), g.itemOcc[d].reg(n), where + ": regularity of " + x);
            assertEquals(swu, g.swu[d], where + ": sequence-weighted utility of " + x);
        }
        // per pair
        long checks = 0;
        for (int a : items) {
            for (int b : items) {
                long same = 0;
                long later = 0;
                List<Integer> both = new ArrayList<>();
                for (int s = 0; s < n; s++) {
                    QSequence q = seqs.get(s);
                    if (a != b && holdsSameEvent(q, a, b)) {
                        same += seqUtility(q);
                    }
                    if (holdsLater(q, a, b)) {
                        later += seqUtility(q);
                    }
                    if (holds(q, a) && holds(q, b)) {
                        both.add(s + 1);
                    }
                }
                int da = g.dense(a);
                int db2 = g.dense(b);
                if (a != b) {
                    assertEquals(same, g.pairSame(da, db2), where + ": same-event value of " + a + "," + b);
                }
                assertEquals(later, g.pairLater(da, db2), where + ": later-event value of " + a + "," + b);
                assertEquals(regOf(both, n), g.pairReg(da, db2), where + ": pair regularity of " + a + "," + b);
                checks++;
            }
        }
        return checks;
    }

    @Test
    void maintainedStructuresMatchTheirDefinitionsAfterEveryBatch() {
        Random rnd = new Random(20261001L + 600);
        long checks = 0;
        int batches = 0;
        for (int t = 0; t < 40; t++) {
            int maxItem = 3 + rnd.nextInt(6);
            SequenceDatabase db = randomDatabase(rnd, 3 + rnd.nextInt(8), maxItem);
            GrowingDatabase g = new GrowingDatabase(db);
            checks += checkAgainstDefinitions(g, db, null, "trial " + t + ", initial");
            for (int round = 1; round <= 12; round++) {
                SequenceDatabase grown = grow(rnd, db, maxItem + round / 4, rnd.nextInt(4), rnd.nextInt(3));
                g.applyRound(grown);
                // Ask for pair regularity BEFORE the next batch, so a cached value must be dropped when stale.
                checks += checkAgainstDefinitions(g, grown, db, "trial " + t + ", round " + round);
                batches++;
                db = grown;
            }
        }
        System.out.println("growing database: batches=" + batches + " pairChecks=" + checks);
        assertTrue(batches > 0 && checks > 0);
    }

    @Test
    void reclaimingAbandonedRowsKeepsEverything() {
        Random rnd = new Random(20261001L + 601);
        SequenceDatabase db = randomDatabase(rnd, 150, 8);
        GrowingDatabase g = new GrowingDatabase(db);
        for (int round = 1; round <= 60; round++) {
            SequenceDatabase grown = grow(rnd, db, 8, 60, 2);
            g.applyRound(grown);
            if (round % 10 == 0) {
                checkAgainstDefinitions(g, grown, db, "round " + round);
            }
            db = grown;
        }
        System.out.println("growing database: compactions=" + g.compactions);
        assertTrue(g.compactions > 0, "the rows were never reclaimed, so reclaiming was not tested");
    }

    @Test
    void aChangedOrReorderedPastIsRefused() {
        Random rnd = new Random(20261001L + 602);
        SequenceDatabase db = randomDatabase(rnd, 4, 4);
        GrowingDatabase g = new GrowingDatabase(db);
        List<String> ids = new ArrayList<>(db.asMap().keySet());
        // an earlier event changed while the sequence grows
        Map<String, QSequence> changed = new LinkedHashMap<>(db.asMap());
        QSequence first = db.get(ids.get(0));
        List<Element> elements = new ArrayList<>();
        elements.add(new Element(first.firstTimestamp(), List.of(new ItemUtility(99, 1, 1))));
        elements.addAll(first.getElements().subList(1, first.length()));
        elements.add(randomElement(rnd, first.lastTimestamp() + 1, 4));
        changed.put(ids.get(0), new QSequence(ids.get(0), elements));
        assertThrows(IllegalArgumentException.class, () -> g.applyRound(new SequenceDatabase(changed)));
        // customers reordered
        Map<String, QSequence> reordered = new LinkedHashMap<>();
        reordered.put(ids.get(1), db.get(ids.get(1)));
        reordered.put(ids.get(0), db.get(ids.get(0)));
        for (int i = 2; i < ids.size(); i++) {
            reordered.put(ids.get(i), db.get(ids.get(i)));
        }
        GrowingDatabase g2 = new GrowingDatabase(db);
        assertThrows(IllegalArgumentException.class, () -> g2.applyRound(new SequenceDatabase(reordered)));
        // a customer lost an event
        Map<String, QSequence> shorter = new LinkedHashMap<>(db.asMap());
        QSequence longest = null;
        for (QSequence q : db.allSequences()) {
            if (longest == null || q.length() > longest.length()) {
                longest = q;
            }
        }
        assertTrue(longest.length() > 1, "the generator made no sequence long enough to shorten");
        shorter.put(longest.getCustomerId(), new QSequence(longest.getCustomerId(),
                longest.getElements().subList(0, longest.length() - 1)));
        GrowingDatabase g3 = new GrowingDatabase(db);
        assertThrows(IllegalArgumentException.class, () -> g3.applyRound(new SequenceDatabase(shorter)));
    }

    @Test
    void intersectionRegularityMatchesItsDefinition() {
        Random rnd = new Random(20261001L + 603);
        int checks = 0;
        for (int t = 0; t < 3000; t++) {
            int n = 1 + rnd.nextInt(30);
            OccurrenceList a = new OccurrenceList();
            OccurrenceList b = new OccurrenceList();
            List<Integer> both = new ArrayList<>();
            for (int s = 1; s <= n; s++) {
                boolean inA = rnd.nextInt(3) > 0;
                boolean inB = rnd.nextInt(3) > 0;
                if (inA) {
                    a.append(s);
                }
                if (inB) {
                    b.append(s);
                }
                if (inA && inB) {
                    both.add(s);
                }
            }
            long expected = regOf(both, n);
            assertEquals(expected, FastIncrementalMiner.intersectionRegularity(a, b, n, Long.MAX_VALUE), "trial " + t);
            long stop = 1 + rnd.nextInt(n + 1);
            long early = FastIncrementalMiner.intersectionRegularity(a, b, n, stop);
            assertEquals(expected > stop, early > stop, "trial " + t + ": stopping above " + stop);
            checks++;
        }
        assertTrue(checks > 0);
    }

    /** One-step extensions of a pattern over the given items, as patterns are written: items ascending in an itemset. */
    static List<Pattern> extensions(Pattern p, List<Integer> items) {
        List<Pattern> out = new ArrayList<>();
        for (int x : items) {
            List<List<Integer>> sets = new ArrayList<>(p.itemsets());
            sets.add(List.of(x));
            out.add(new Pattern(sets));
        }
        if (!p.isEmpty()) {
            int last = p.extensionItem();
            for (int x : items) {
                if (x > last) {
                    List<List<Integer>> sets = new ArrayList<>(p.itemsets());
                    List<Integer> lastSet = new ArrayList<>(sets.get(sets.size() - 1));
                    lastSet.add(x);
                    sets.set(sets.size() - 1, lastSet);
                    out.add(new Pattern(sets));
                }
            }
        }
        return out;
    }

    static List<Integer> occurrences(Pattern p, List<QSequence> seqs) {
        List<Integer> out = new ArrayList<>();
        for (int s = 0; s < seqs.size(); s++) {
            if (SequenceUtility.occursIn(p, seqs.get(s))) {
                out.add(s + 1);
            }
        }
        return out;
    }

    /**
     * Every regular pattern, enumerated exhaustively, must pass both filters:
     * each pair of its items has regular shared sequences, and its parent's
     * occurrences shared with its last item are regular. Checked after every
     * batch, so stale pair values would show.
     */
    @Test
    void noRegularPatternIsCutByTheRegularityFilters() {
        Random rnd = new Random(20261001L + 604);
        long pairChecks = 0;
        long parentChecks = 0;
        long regularPatterns = 0;
        for (int t = 0; t < 25; t++) {
            int maxItem = 3 + rnd.nextInt(3);
            SequenceDatabase db = randomDatabase(rnd, 4 + rnd.nextInt(6), maxItem);
            GrowingDatabase g = new GrowingDatabase(db);
            for (int round = 0; round <= 6; round++) {
                if (round > 0) {
                    db = grow(rnd, db, maxItem, rnd.nextInt(3), rnd.nextInt(3));
                    g.applyRound(db);
                }
                List<QSequence> seqs = new ArrayList<>(db.allSequences());
                int n = seqs.size();
                long maxReg = 1 + rnd.nextInt(Math.max(1, n));
                List<Integer> items = new ArrayList<>(itemsOf(db));
                List<Pattern> frontier = new ArrayList<>(List.of(Pattern.empty()));
                for (int depth = 0; depth < 4 && !frontier.isEmpty(); depth++) {
                    List<Pattern> next = new ArrayList<>();
                    for (Pattern parent : frontier) {
                        for (Pattern p : extensions(parent, items)) {
                            List<Integer> occ = occurrences(p, seqs);
                            if (occ.isEmpty()) {
                                continue; // every descendant occurs nowhere too
                            }
                            next.add(p);
                            if (regOf(occ, n) > maxReg) {
                                continue;
                            }
                            regularPatterns++;
                            List<Integer> its = new ArrayList<>();
                            p.itemsets().forEach(its::addAll);
                            for (int a : its) {
                                for (int b : its) {
                                    assertFalse(g.pairReg(g.dense(a), g.dense(b)) > maxReg, "trial " + t + ", round "
                                            + round + ": regular " + p + " cut by the pair " + a + "," + b);
                                    pairChecks++;
                                }
                            }
                            if (!parent.isEmpty()) {
                                OccurrenceList parentOcc = new OccurrenceList();
                                for (int s : occurrences(parent, seqs)) {
                                    parentOcc.append(s);
                                }
                                long r = FastIncrementalMiner.intersectionRegularity(parentOcc,
                                        g.itemOcc[g.dense(p.extensionItem())], n, maxReg);
                                assertFalse(r > maxReg, "trial " + t + ", round " + round + ": regular " + p
                                        + " cut by its parent's occurrences");
                                parentChecks++;
                            }
                        }
                    }
                    frontier = next;
                }
            }
        }
        System.out.println("regularity filters: regularPatterns=" + regularPatterns + " pairChecks=" + pairChecks
                + " parentChecks=" + parentChecks);
        assertTrue(pairChecks > 0 && parentChecks > 0, "no regular pattern was met, so the filters were not checked");
    }

    /** The definitions this test relies on agree with the project's regularity tracker. */
    @Test
    void regularityDefinitionAgreesWithTheTracker() {
        Random rnd = new Random(20261001L + 605);
        for (int t = 0; t < 500; t++) {
            int n = 1 + rnd.nextInt(20);
            List<Integer> positions = new ArrayList<>();
            RegularityTracker tracker = new RegularityTracker();
            for (int s = 1; s <= n; s++) {
                if (rnd.nextBoolean()) {
                    positions.add(s);
                    tracker.insertOccurrence(s);
                }
            }
            if (!positions.isEmpty()) {
                assertEquals(tracker.reg(new GlobalDatabaseSize(n)), regOf(positions, n), "trial " + t);
            }
        }
    }
}

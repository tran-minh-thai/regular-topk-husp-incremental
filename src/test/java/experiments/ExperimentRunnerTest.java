// SPDX-License-Identifier: MIT
package experiments;

import irhuspminer.fastcore.FastCoreConfig;
import irhuspminer.fastcore.FastIncrementalMiner;
import irhuspminer.fastcore.FastTopKMiner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import preprocessing.SequenceBuilder;
import preprocessing.io.TransactionRecord;
import preprocessing.model.SequenceDatabase;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The experiment runner, checked against what each arm is defined to run --
 * the engine and settings are written out here, not read from the runner's
 * own table -- and against the four ways its output could mislead: a row
 * labelled with one arm but produced by another, a top-k compared as a set,
 * a missing round 0, and the loading of a batch counted in a round's time.
 */
class ExperimentRunnerTest {

    @TempDir
    Path tmp;

    /** The fraction used for arm T3-hybrid here: batches of these chains touch from about 5% to 30%. */
    static final double HYBRID_THRESHOLD = 0.15;

    /** Random customers and append-only batches: every increment appends one to three new sequences. */
    static List<List<TransactionRecord>> randomParts(Random rnd, int increments, int maxItem) {
        List<List<TransactionRecord>> parts = new ArrayList<>();
        Map<String, Long> lastTime = new LinkedHashMap<>();
        int nextCustomer = 1;
        List<TransactionRecord> initial = new ArrayList<>();
        int initialCustomers = 5 + rnd.nextInt(4);
        for (int c = 0; c < initialCustomers; c++) {
            String id = "c" + nextCustomer++;
            addEvents(rnd, initial, id, lastTime, 1 + rnd.nextInt(3), maxItem);
        }
        parts.add(initial);
        for (int r = 1; r <= increments; r++) {
            List<TransactionRecord> part = new ArrayList<>();
            int added = 1 + rnd.nextInt(3);
            for (int a = 0; a < added; a++) {
                String id = "c" + nextCustomer++;
                addEvents(rnd, part, id, lastTime, 1 + rnd.nextInt(3), maxItem);
            }
            parts.add(part);
        }
        return parts;
    }

    private static void addEvents(Random rnd, List<TransactionRecord> out, String id, Map<String, Long> lastTime,
                                  int events, int maxItem) {
        long t = lastTime.getOrDefault(id, 0L);
        for (int e = 0; e < events; e++) {
            t++;
            int items = 1 + rnd.nextInt(2);
            List<Integer> used = new ArrayList<>();
            for (int i = 0; i < items; i++) {
                int item;
                do {
                    item = 1 + rnd.nextInt(maxItem);
                } while (used.contains(item));
                used.add(item);
                out.add(new TransactionRecord(id, t, item, 1 + rnd.nextInt(3), 1 + rnd.nextInt(5)));
            }
        }
        lastTime.put(id, t);
    }

    private ExperimentRunner.Settings settings(String split, int k, long rho, Arm arm, Path reference, String tag) {
        ExperimentRunner.Settings s = new ExperimentRunner.Settings();
        s.split = tmp.resolve(split);
        s.dataset = "RANDOM";
        s.k = k;
        s.rho = rho;
        s.arm = arm;
        s.reference = reference;
        s.hybridThreshold = arm == Arm.T3_HYBRID ? HYBRID_THRESHOLD : Double.NaN;
        s.reps = 2;
        s.invariantOut = tmp.resolve("inv-" + tag);
        s.timingOut = tmp.resolve("tim-" + tag);
        return s;
    }

    private static List<Map<String, String>> rows(Path file) throws IOException {
        List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
        String[] header = lines.get(0).split(",", -1);
        List<Map<String, String>> out = new ArrayList<>();
        for (String line : lines.subList(1, lines.size())) {
            String[] f = line.split(",", -1);
            assertEquals(header.length, f.length, "fields in a row of " + file.getFileName());
            Map<String, String> m = new HashMap<>();
            for (int i = 0; i < header.length; i++) {
                m.put(header[i], f[i]);
            }
            out.add(m);
        }
        return out;
    }

    /** Per round, the counters an arm must produce, recomputed by running its engine directly. */
    private static List<String> expectedCounters(Arm arm, List<List<TransactionRecord>> parts, int k, long rho) {
        BatchSource source = BatchSource.ofParts(parts);
        List<String> out = new ArrayList<>();
        FastIncrementalMiner inc = null;
        for (int r = 0; r <= source.increments(); r++) {
            SequenceDatabase db = r == 0 ? source.restart() : source.next();
            switch (arm) {
                case T1: {
                    FastTopKMiner m = new FastTopKMiner(db, k, rho, k, new FastCoreConfig(false, FastCoreConfig.Bound.PEU, true));
                    m.mineFull();
                    out.add(m.statistics().expandedNodes() + "/" + m.statistics().sequenceVisits());
                    break;
                }
                case T1_EUCS: {
                    FastTopKMiner m = new FastTopKMiner(db, k, rho, k, new FastCoreConfig(true, FastCoreConfig.Bound.LA_PEU, true));
                    m.mineFull();
                    out.add(m.statistics().expandedNodes() + "/" + m.statistics().sequenceVisits());
                    break;
                }
                default: {
                    FastCoreConfig config = arm == Arm.T3_LOOKAHEAD
                            ? new FastCoreConfig(false, FastCoreConfig.Bound.LA_PEU, true)
                            : new FastCoreConfig(false, FastCoreConfig.Bound.PEU, true);
                    boolean[] o = {true, true, true, true, true, true, true};
                    FastIncrementalMiner.Update update = FastIncrementalMiner.Update.DROP_AWARE;
                    int kPrime = k;
                    switch (arm) {
                        case T2A: update = FastIncrementalMiner.Update.PREVIOUS_THRESHOLD; break;
                        case T2B: update = FastIncrementalMiner.Update.PREVIOUS_THRESHOLD_OR_REMINE; break;
                        case T2A_CERTIFIED: update = FastIncrementalMiner.Update.PREVIOUS_THRESHOLD_CERTIFIED; break;
                        case T2A_REPAIRED: update = FastIncrementalMiner.Update.PREVIOUS_THRESHOLD_REPAIRED; break;
                        case REMINE: update = FastIncrementalMiner.Update.REMINE_EVERY_ROUND_STATELESS; break;
                        case T3_FLOOR: update = FastIncrementalMiner.Update.DROP_AWARE_WITH_FLOOR; break;
                        case T3_NO_LDB_NDB: case MEMO_GATED_NO_LDB_NDB: o[0] = false; break;
                        case T3_NO_PAIR_FILTER: case MEMO_GATED_NO_PAIR_FILTER: o[1] = false; break;
                        case T3_NO_PARENT_FILTER: case MEMO_GATED_NO_PARENT_FILTER: o[2] = false; break;
                        case T3_NO_RESET: case MEMO_GATED_NO_RESET: o[3] = false; break;
                        case T3_FULL_REEXPANSION: case MEMO_GATED_FULL_REEXPANSION: o[4] = false; break;
                        case T3_NO_STRATEGY_2: case MEMO_GATED_NO_STRATEGY_2: o[5] = false; break;
                        case T3_ALWAYS_REEXPAND: case MEMO_GATED_ALWAYS_REEXPAND: o[6] = false; break;
                        case T3_KPRIME_1_5K: kPrime = (int) Math.ceil(1.5 * k); break;
                        case T3_KPRIME_2K: kPrime = 2 * k; break;
                        default: break;
                    }
                    if (r == 0) {
                        inc = new FastIncrementalMiner(db, k, rho, kPrime, config,
                                new FastIncrementalMiner.Options(o[0], o[1], o[2], o[3], o[4], o[5], o[6]), update, 0L, 0L);
                        if (arm == Arm.T3_HYBRID) {
                            inc.setRemineAboveTouchedFraction(HYBRID_THRESHOLD);
                        }
                        if (arm == Arm.T3_ROUND_CHOICE) {
                            inc.setRemineWhenUpdateDearer(Arm.ROUND_CHOICE_KAPPA);
                        }
                        if (arm == Arm.T3_PROJECTION_CACHE || arm == Arm.T3_ROUND_CHOICE_CACHE) {
                            inc.setProjectionCache(true);
                        }
                        if (arm == Arm.T3_ROUND_CHOICE_CACHE) {
                            inc.setRemineWhenUpdateDearer(Arm.ROUND_CHOICE_KAPPA);
                        }
                        if (arm == Arm.T3_REGULAR_RECORDS) {
                            inc.setRegularRecordsOnly(true);
                        }
                        if (arm == Arm.T3_IRREGULAR_MEMO) {
                            inc.setIrregularMemo(true);
                        }
                        if (arm == Arm.T3_IRREGULAR_MEMO_UNBOXED) {
                            inc.setIrregularMemoUnboxed(true);
                        }
                        if (arm.label.startsWith("T3-irregular-memo-gated") && arm != Arm.T3_IRREGULAR_MEMO_GATED_CLOSING) {
                            inc.setIrregularMemoGated(true); // by label, not by the arm's own flag: the flag is under test
                        }
                        if (arm == Arm.T3_IRREGULAR_MEMO_GATED_CLOSING) {
                            inc.setIrregularMemoGatedClosing(true);
                        }
                    } else {
                        inc.update(db);
                    }
                    // The tree and the records too: the stateless re-mining arm runs the same search as the one
                    // keeping state, and differs from it only there.
                    out.add(inc.statistics().expandedNodes() + "/"
                            + (inc.statistics().ldbSequenceVisits() + inc.statistics().ndbSequenceVisits()) + "/"
                            + inc.statistics().treeSize() + "/" + inc.statistics().records());
                }
            }
        }
        return out;
    }

    /**
     * Every arm on random chains: one row per round from 0 to the last, the
     * arm's label on every row, the counters its own engine produces, and
     * agreement with mining from scratch in every round for the exact arms.
     * The arm that keeps the previous threshold must be wrong somewhere, and
     * only from a round where the threshold truly fell.
     */
    @Test
    void everyArmWritesEveryRoundUnderItsOwnLabelWithItsOwnEngine() throws IOException {
        int t2aWrong = 0;
        int drops = 0;
        for (int trial = 0; trial < 80; trial++) {
            Random rnd = new Random(20261003L + trial);
            int increments = 8;
            List<List<TransactionRecord>> parts = randomParts(rnd, increments, 6);
            int k = 1 + rnd.nextInt(4);
            long rho = 2 + rnd.nextInt(3);
            String split = "new-K" + increments + "-t" + trial;
            ExperimentRunner.Settings t1 = settings(split, k, rho, Arm.T1, null, "t" + trial);
            assertEquals(0, ExperimentRunner.run(t1, BatchSource.ofParts(parts)), "T1 run");
            Path reference = t1.invariantOut.resolve(new ExperimentRunner.Cell("RANDOM", split, k, rho, Arm.T1).fileName());
            for (Arm arm : Arm.values()) {
                ExperimentRunner.Settings s = arm == Arm.T1 ? t1 : settings(split, k, rho, arm, reference, "t" + trial);
                if (arm != Arm.T1) {
                    int code = ExperimentRunner.run(s, BatchSource.ofParts(parts));
                    assertEquals(0, code, "trial " + trial + ", arm " + arm.label);
                }
                Path file = s.invariantOut.resolve(new ExperimentRunner.Cell("RANDOM", split, k, rho, arm).fileName());
                List<Map<String, String>> rows = rows(file);
                List<String> expected = expectedCounters(arm, parts, k, rho);
                assertEquals(increments + 1, rows.size(), arm.label + ": rows");
                boolean wrongYet = false;
                for (int r = 0; r <= increments; r++) {
                    Map<String, String> row = rows.get(r);
                    String where = "trial " + trial + ", arm " + arm.label + ", round " + r;
                    assertEquals(Integer.toString(r), row.get("round"), where + ": round number");
                    assertEquals(arm.label, row.get("arm"), where + ": arm label");
                    String counted = row.get("expanded_nodes") + "/" + row.get("sequence_visits")
                            + (arm.kind == Arm.Kind.INCREMENTAL ? "/" + row.get("tree_size") + "/" + row.get("records") : "");
                    assertEquals(expected.get(r), counted, where + ": counters of the arm's engine");
                    String m = row.get("match_t1");
                    if (arm == Arm.T1) {
                        assertEquals("reference", m, where);
                        drops += row.get("true_drop_t1").equals("yes") ? 1 : 0;
                    } else if (arm == Arm.T2A) {
                        if (m.equals("no")) {
                            t2aWrong++;
                            if (!wrongYet) {
                                assertEquals("yes", row.get("true_drop_t1"), where + ": first wrong round without a drop");
                                wrongYet = true;
                            }
                        }
                    } else {
                        assertEquals("yes", m, where + ": agreement with mining from scratch");
                    }
                }
                List<Map<String, String>> timing = rows(s.timingOut.resolve(
                        new ExperimentRunner.Cell("RANDOM", split, k, rho, arm).fileName()));
                assertEquals(2 * (increments + 1), timing.size(), arm.label + ": timing rows, two repetitions");
            }
        }
        System.out.println("experiment runner: trueDrops=" + drops + " roundsWhereKeepingThePreviousThresholdWasWrong=" + t2aWrong);
        assertTrue(drops > 0, "the threshold never fell, so the drop-aware part was not exercised");
        assertTrue(t2aWrong > 0, "keeping the previous threshold was never wrong, so measuring it says nothing");
    }

    /** The comparison is over the ranked list: the same patterns in another order do not match. */
    @Test
    void theTopKIsComparedInRankingOrder() {
        List<String> ranked = List.of("[1]=9", "[2]=7", "[3]=7");
        assertEquals(ExperimentRunner.digest(ranked), ExperimentRunner.digest(List.of("[1]=9", "[2]=7", "[3]=7")));
        assertNotEquals(ExperimentRunner.digest(ranked), ExperimentRunner.digest(List.of("[1]=9", "[3]=7", "[2]=7")));
        assertNotEquals(ExperimentRunner.digest(ranked), ExperimentRunner.digest(List.of("[1]=9", "[2]=7", "[3]=6")));
    }

    /**
     * A round in which an item turns from irregular to regular makes an incremental arm exit 5. Only an
     * extended sequence can do that, which the batch source refuses, so this source skips that refusal on
     * purpose: c2 and c3 gain item 1, whose positions go from {1} (gaps 1, 3) to {1, 2, 3} (every gap 1).
     */
    @Test
    void aRoundInWhichAnItemTurnsRegularStopsTheRun() throws IOException {
        List<List<TransactionRecord>> parts = List.of(
                List.of(new TransactionRecord("c1", 1, 1, 1, 5), new TransactionRecord("c2", 1, 2, 1, 1),
                        new TransactionRecord("c3", 1, 2, 1, 1)),
                List.of(new TransactionRecord("c2", 2, 1, 1, 5), new TransactionRecord("c3", 2, 1, 1, 5)));
        BatchSource extending = new BatchSource() {
            private SequenceDatabase current;

            @Override
            public int increments() {
                return 1;
            }

            @Override
            public SequenceDatabase restart() {
                current = SequenceBuilder.build(parts.get(0));
                return current;
            }

            @Override
            public SequenceDatabase next() {
                current = SequenceBuilder.merge(current, parts.get(1));
                return current;
            }

            @Override
            public int batchCustomers(int round) {
                return round == 0 ? 3 : 2;
            }
        };
        ExperimentRunner.Settings t1 = settings("ext-K1", 1, 1, Arm.T1, null, "regain-ref");
        assertEquals(0, ExperimentRunner.run(t1, extending), "mining from scratch keeps no bookkeeping to check");
        Path reference = t1.invariantOut.resolve(new ExperimentRunner.Cell("RANDOM", "ext-K1", 1, 1, Arm.T1).fileName());
        ExperimentRunner.Settings s = settings("ext-K1", 1, 1, Arm.T3, reference, "regain");
        assertEquals(5, ExperimentRunner.run(s, extending));
        List<Map<String, String>> rows = rows(s.invariantOut.resolve(
                new ExperimentRunner.Cell("RANDOM", "ext-K1", 1, 1, Arm.T3).fileName()));
        assertEquals("0", rows.get(0).get("items_turned_regular"));
        assertEquals("1", rows.get(1).get("items_turned_regular"));
        assertEquals("yes", rows.get(1).get("match_t1"), "the arm is still exact; the stop is about the growth model");
    }

    /** A reference whose round 3 differs makes an exact arm exit 1 and mark that round. */
    @Test
    void anExactArmThatDiffersFromMiningFromScratchFailsTheRun() throws IOException {
        Random rnd = new Random(7);
        List<List<TransactionRecord>> parts = randomParts(rnd, 6, 5);
        ExperimentRunner.Settings t1 = settings("new-K6", 2, 3, Arm.T1, null, "ref");
        assertEquals(0, ExperimentRunner.run(t1, BatchSource.ofParts(parts)));
        Path reference = t1.invariantOut.resolve(new ExperimentRunner.Cell("RANDOM", "new-K6", 2, 3, Arm.T1).fileName());
        List<String> lines = new ArrayList<>(Files.readAllLines(reference, StandardCharsets.UTF_8));
        int digestColumn = List.of(lines.get(0).split(",")).indexOf("topk_digest");
        String[] f = lines.get(4).split(",", -1);
        f[digestColumn] = "0000000000000000";
        lines.set(4, String.join(",", f));
        Path altered = tmp.resolve("altered.csv");
        Files.write(altered, lines, StandardCharsets.UTF_8);
        ExperimentRunner.Settings s = settings("new-K6", 2, 3, Arm.T3, altered, "alt");
        assertEquals(1, ExperimentRunner.run(s, BatchSource.ofParts(parts)));
        List<Map<String, String>> rows = rows(s.invariantOut.resolve(
                new ExperimentRunner.Cell("RANDOM", "new-K6", 2, 3, Arm.T3).fileName()));
        assertEquals("no", rows.get(3).get("match_t1"));
        assertEquals("yes", rows.get(2).get("match_t1"));
    }

    /** Loading a batch takes 300 ms here; no round of a tiny chain may be timed that long. */
    @Test
    void loadingABatchIsNotTimed() throws IOException {
        Random rnd = new Random(11);
        List<List<TransactionRecord>> parts = randomParts(rnd, 4, 5);
        BatchSource fast = BatchSource.ofParts(parts);
        BatchSource slow = new BatchSource() {
            @Override
            public int increments() {
                return fast.increments();
            }

            @Override
            public SequenceDatabase restart() {
                pause();
                return fast.restart();
            }

            @Override
            public SequenceDatabase next() {
                pause();
                return fast.next();
            }

            @Override
            public int batchCustomers(int round) {
                return fast.batchCustomers(round);
            }

            private void pause() {
                try {
                    Thread.sleep(300);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        };
        for (Arm arm : List.of(Arm.T1, Arm.T3)) {
            ExperimentRunner.Settings s = settings("new-K4", 2, 3, arm, null, "slow-" + arm.label);
            s.reps = 1;
            if (arm != Arm.T1) {
                s.reference = tmp.resolve("inv-slow-T1").resolve(
                        new ExperimentRunner.Cell("RANDOM", "new-K4", 2, 3, Arm.T1).fileName());
            }
            assertEquals(0, ExperimentRunner.run(s, slow));
            for (Map<String, String> row : rows(s.timingOut.resolve(
                    new ExperimentRunner.Cell("RANDOM", "new-K4", 2, 3, arm).fileName()))) {
                double ms = Double.parseDouble(row.get("round_ms"));
                assertTrue(ms < 150, arm.label + ", round " + row.get("round") + ": " + ms + " ms includes loading");
            }
        }
    }

    /** A deadline already passed ends the chain in round 0 with a row saying so. */
    @Test
    void aRunOverTheTimeLimitEndsWithARowSayingSo() {
        Random rnd = new Random(5);
        List<List<TransactionRecord>> parts = randomParts(rnd, 3, 5);
        for (Arm arm : List.of(Arm.T1, Arm.T3)) {
            try (HeapSampler sampler = new HeapSampler()) {
                List<ExperimentRunner.RoundOutcome> out = ExperimentRunner.runChain(arm, BatchSource.ofParts(parts), 2, 3,
                        System.nanoTime() - 1, 3, sampler);
                assertEquals(1, out.size(), arm.label);
                assertEquals(ExperimentRunner.DNF_TIME, out.get(0).status, arm.label);
            }
        }
    }

    /** The heap read after full collections follows what is reachable: it grows with a held array and falls back. */
    @Test
    void theRetainedHeapFollowsWhatIsReachable() {
        long before = HeapSampler.usedAfterFullCollection();
        long[] held = new long[4 * 1024 * 1024];
        held[held.length - 1] = 1;
        long holding = HeapSampler.usedAfterFullCollection();
        java.lang.ref.Reference.reachabilityFence(held);
        held = null;
        long after = HeapSampler.usedAfterFullCollection();
        long size = 32L * 1024 * 1024;
        // A large array takes whole heap regions under G1, so the reading may exceed the array by a region or two.
        assertTrue(holding - before > size * 9 / 10 && holding - before < size * 13 / 10,
                "32 MB held, the reading grew by " + (holding - before));
        assertTrue(holding - after > size * 9 / 10, "32 MB released, the reading fell by " + (holding - after));
    }

    /** With the retained heap asked for, every finished round carries it and its row carries no time; without, none. */
    @Test
    void aRetainedHeapRunCarriesMemoryAndNoTime() {
        Random rnd = new Random(11);
        List<List<TransactionRecord>> parts = randomParts(rnd, 4, 6);
        for (Arm arm : List.of(Arm.T1, Arm.T3, Arm.T3_IRREGULAR_MEMO_GATED)) {
            try (HeapSampler sampler = new HeapSampler()) {
                List<ExperimentRunner.RoundOutcome> plain = ExperimentRunner.runChain(arm, BatchSource.ofParts(parts), 2,
                        3, 0L, 3, sampler, Double.NaN, false);
                List<ExperimentRunner.RoundOutcome> kept = ExperimentRunner.runChain(arm, BatchSource.ofParts(parts), 2,
                        3, 0L, 3, sampler, Double.NaN, true);
                assertEquals(4, kept.size(), arm.label);
                ExperimentRunner.Cell cell = new ExperimentRunner.Cell("RANDOM", "new-K4", 2, 3, arm);
                int time = ExperimentRunner.TIMING_HEADER.indexOf("round_ms");
                int peak = ExperimentRunner.TIMING_HEADER.indexOf("peak_heap_mb");
                int retained = ExperimentRunner.TIMING_HEADER.indexOf("retained_heap_mb");
                for (int r = 0; r < 4; r++) {
                    assertEquals(-1, plain.get(r).retainedBytes, arm.label);
                    assertTrue(kept.get(r).retainedBytes > 0, arm.label);
                    assertEquals(plain.get(r).ranked, kept.get(r).ranked, arm.label);
                    assertEquals(plain.get(r).counters, kept.get(r).counters, arm.label);
                    String[] with = ExperimentRunner.timingRow(cell, 1, kept.get(r), 0, true).split(",", -1);
                    String[] without = ExperimentRunner.timingRow(cell, 1, plain.get(r), 0).split(",", -1);
                    assertEquals(ExperimentRunner.TIMING_HEADER.size(), with.length);
                    assertEquals(ExperimentRunner.TIMING_HEADER.size(), without.length);
                    assertEquals(ExperimentRunner.NA, with[time]);
                    assertEquals(ExperimentRunner.NA, with[peak]);
                    assertTrue(Double.parseDouble(with[retained]) > 0);
                    assertEquals(ExperimentRunner.NA, without[retained]);
                    assertTrue(Double.parseDouble(without[time]) >= 0);
                }
            }
        }
    }

    /** The run book's repetitions, at each boundary: under 1 s 15, under 10 s 10, up to 120 s 5, longer 3. */
    @Test
    void repetitionsFollowTheRunBook() {
        long s = 1_000_000_000L;
        assertEquals(15, ExperimentRunner.repetitionsFor(s - 1));
        assertEquals(10, ExperimentRunner.repetitionsFor(s));
        assertEquals(10, ExperimentRunner.repetitionsFor(10 * s - 1));
        assertEquals(5, ExperimentRunner.repetitionsFor(10 * s));
        assertEquals(5, ExperimentRunner.repetitionsFor(120 * s));
        assertEquals(3, ExperimentRunner.repetitionsFor(120 * s + 1));
    }
}

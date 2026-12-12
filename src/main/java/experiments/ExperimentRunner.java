// SPDX-License-Identifier: MIT
package experiments;

import irhuspminer.CandidateNode;
import irhuspminer.MiningResult;
import irhuspminer.fastcore.FastCoreStatistics;
import irhuspminer.fastcore.FastIncrementalMiner;
import irhuspminer.fastcore.FastTopKMiner;
import irhuspminer.fastcore.IncrementalStatistics;
import preprocessing.model.SequenceDatabase;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Runs one arm on one chain of batches and writes one row per round, in two
 * files that never mix: the machine-independent row (top-k, its digest,
 * agreement with mining from scratch, the counters) and the machine-dependent
 * row (time of the round, sampled peak heap), one per repetition.
 *
 * <p>What is timed is the arm's own work on the round: for mining from
 * scratch, building its structures from the accumulated database and mining
 * it; for an incremental arm, the update (or, in round 0, mining the initial
 * database). Producing the database of the round -- reading and merging the
 * batch -- is the arrival of the data and is not timed; every part is read
 * into memory before the first round. Reading the result and the counters
 * after the round is not timed either.
 *
 * <p>Agreement is read against the file mining from scratch (arm T1) wrote for
 * the same cell, which must exist for every other arm: the top-k is compared
 * in ranking order, pattern and utility, through a digest of the ranked list.
 * An exact arm that differs in a round makes the run exit 1; the comparison
 * arm that keeps the previous threshold is expected to differ when the
 * threshold falls, and its wrong rounds are only counted.
 *
 * <p>Repetitions after the first must reproduce the first one's invariant
 * rows; the counters do not depend on the machine or the run, so a
 * difference means the search is not deterministic, and the run exits 4.
 * A round that passes the time limit of the run, or runs out of memory, ends
 * the chain with a row whose status says so (DNF_TIME, DNF_MEMORY); the run
 * exits 3. Usage errors and refusals exit 2. A round of an incremental arm in
 * which an item turned from irregular to regular makes the run exit 5: the
 * database grows by new sequences only, under which no gap can shrink, so
 * such a round means the growth model or the regularity bookkeeping is wrong.
 *
 * <pre>
 * <p>With --reps auto, the number of repetitions follows the time of the
 * first one, by the rule of the run book: under 1 s, 15; under 10 s, 10;
 * up to 120 s, 5; longer, 3.
 *
 * ExperimentRunner --split DIR --dataset NAME --k K --rho R --arm LABEL
 *     [--reference T1_FILE] [--reps N|auto] [--warmup-rounds N] [--timeout-seconds S]
 *     [--hybrid-threshold FRACTION]   (arm T3-hybrid only, and required for it)
 *     [--invariant-out DIR] [--timing-out DIR | --no-timing]
 *     [--retained-heap]
 * </pre>
 * With --retained-heap the run measures memory instead of time: after every finished round, outside the clock,
 * the heap is collected in full and the heap still in use is written to column retained_heap_mb, with the miner's
 * state between rounds (an incremental arm) or nothing but the database (an arm that mines from scratch) reachable.
 * Such a run makes one repetition without warm-up, and its file carries no round time and no sampled peak, so it
 * cannot be read as a timing.
 * The output directories default to RUN_RECORD_DIR and RUN_TIMING_DIR, set by
 * tools/run_and_record.py.
 */
public final class ExperimentRunner {

    private ExperimentRunner() {
    }

    static final String OK = "OK";
    static final String DNF_TIME = "DNF_TIME";
    static final String DNF_MEMORY = "DNF_MEMORY";
    static final String NA = "na";

    /** The counters written for every arm, in column order; an arm without one writes "na". */
    static final List<String> COUNTERS = List.of(
            "events", "touched_nodes", "sequence_visits", "ldb_visits", "ndb_visits", "step_a_visits", "projected_nodes",
            "expanded_nodes",
            "cut_by_bound", "cut_by_regularity", "cut_by_unread_bound", "capped_records_withheld", "items_turned_regular", "strategy_2", "strategy_2_candidates",
            "selector_reexpand", "selector_per_candidate", "selector_a", "selector_b",
            "cut_by_pair_regularity", "cut_by_parent_occurrence", "discovered_in_step_c", "reexpanded_parents",
            "reset_parents", "reset_parents_without_record", "created_by_reset_without_record", "created_in_step_d", "records_carried", "floor_drop", "remined", "tree_size", "records",
            "noted_irregular", "skipped_known_irregular", "memo_state");

    static final List<String> INVARIANT_HEADER;
    static final List<String> TIMING_HEADER = List.of(
            "dataset", "split", "k", "k_prime", "rho", "arm", "rep", "round", "status", "round_ms", "peak_heap_mb",
            "baseline_heap_mb", "retained_heap_mb");

    static {
        List<String> h = new ArrayList<>(List.of(
                "dataset", "split", "protocol", "increments", "k", "k_prime", "rho", "arm", "bound", "eucs", "hybrid_threshold",
                "round", "status", "sequences", "batch_customers", "topk_size", "topk_full", "theta_k", "topk_digest",
                "match_t1", "true_drop_t1"));
        h.addAll(COUNTERS);
        INVARIANT_HEADER = List.copyOf(h);
    }

    /** The cell a run belongs to; every row carries it. */
    static final class Cell {
        final String dataset;
        final String split;
        final int k;
        final long rho;
        final Arm arm;
        final double hybridThreshold;

        Cell(String dataset, String split, int k, long rho, Arm arm) {
            this(dataset, split, k, rho, arm, Double.NaN);
        }

        Cell(String dataset, String split, int k, long rho, Arm arm, double hybridThreshold) {
            this.dataset = dataset;
            this.split = split;
            this.k = k;
            this.rho = rho;
            this.arm = arm;
            this.hybridThreshold = hybridThreshold;
        }

        String protocol() {
            int dash = split.indexOf('-');
            return dash < 0 ? split : split.substring(0, dash);
        }

        String fileName() {
            return dataset + "__" + split + "__k" + k + "__rho" + rho + "__" + arm.label + ".csv";
        }
    }

    /** What one round of one repetition produced. */
    static final class RoundOutcome {
        final int round;
        final int sequences;
        final int batchCustomers;
        String status;
        long nanos;
        long peakBytes;
        long retainedBytes = -1;
        List<String> ranked = List.of();
        Map<String, String> counters = new LinkedHashMap<>();

        RoundOutcome(int round, int sequences, int batchCustomers) {
            this.round = round;
            this.sequences = sequences;
            this.batchCustomers = batchCustomers;
        }

        double theta(int k) {
            if (ranked.size() < k) {
                return 0.0;
            }
            String last = ranked.get(k - 1);
            return Double.parseDouble(last.substring(last.lastIndexOf('=') + 1));
        }
    }

    /** The ranked top-k as "pattern=utility" strings, in ranking order. */
    static List<String> ranked(List<CandidateNode> topK) {
        List<String> out = new ArrayList<>();
        for (CandidateNode c : topK) {
            out.add(c.getPattern() + "=" + (long) c.getUSD());
        }
        return out;
    }

    /** sha-256 of the ranked list in its order: two lists have one digest only if they agree entry by entry. */
    static String digest(List<String> ranked) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            for (String s : ranked) {
                md.update(s.getBytes(StandardCharsets.UTF_8));
                md.update((byte) '\n');
            }
            StringBuilder hex = new StringBuilder();
            for (byte b : md.digest()) {
                hex.append(String.format("%02x", b));
            }
            return hex.substring(0, 16);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    static Map<String, String> staticCounters(FastCoreStatistics st) {
        Map<String, String> c = blankCounters();
        c.put("sequence_visits", Long.toString(st.sequenceVisits()));
        c.put("projected_nodes", Long.toString(st.projectedNodes()));
        c.put("expanded_nodes", Long.toString(st.expandedNodes()));
        c.put("cut_by_bound", Long.toString(st.cutByBound()));
        c.put("cut_by_regularity", Long.toString(st.cutByRegularity()));
        c.put("tree_size", Long.toString(st.treeSize()));
        c.put("records", Long.toString(st.prunedMaxEntries()));
        return c;
    }

    static Map<String, String> incrementalCounters(IncrementalStatistics st) {
        Map<String, String> c = blankCounters();
        c.put("touched_nodes", Long.toString(st.refreshedTouched()));
        c.put("sequence_visits", Long.toString(st.ldbSequenceVisits() + st.ndbSequenceVisits()));
        c.put("ldb_visits", Long.toString(st.ldbSequenceVisits()));
        c.put("ndb_visits", Long.toString(st.ndbSequenceVisits()));
        c.put("step_a_visits", Long.toString(st.stepAVisits()));
        c.put("projected_nodes", Long.toString(st.projectedNodes()));
        c.put("expanded_nodes", Long.toString(st.expandedNodes()));
        c.put("cut_by_bound", Long.toString(st.cutByBound()));
        c.put("cut_by_regularity", Long.toString(st.cutByRegularity()));
        c.put("cut_by_unread_bound", Long.toString(st.cutByUnreadBound()));
        c.put("capped_records_withheld", Long.toString(st.cappedRecordsWithheld()));
        c.put("items_turned_regular", Long.toString(st.itemsTurnedRegular()));
        c.put("strategy_2", st.strategy2Active() ? "on" : "off");
        c.put("strategy_2_candidates", Long.toString(st.strategy2Candidates()));
        c.put("selector_reexpand", Long.toString(st.selectorReexpand()));
        c.put("selector_per_candidate", Long.toString(st.selectorPerCandidate()));
        c.put("selector_a", Long.toString(st.selectorA()));
        c.put("selector_b", Long.toString(st.selectorB()));
        c.put("cut_by_pair_regularity", Long.toString(st.cutByPairRegularity()));
        c.put("cut_by_parent_occurrence", Long.toString(st.cutByParentOccurrence()));
        c.put("discovered_in_step_c", Long.toString(st.discoveredInStepC()));
        c.put("reexpanded_parents", Long.toString(st.reexpandedParents()));
        c.put("reset_parents", Long.toString(st.resetParents()));
        c.put("reset_parents_without_record", Long.toString(st.resetParentsWithoutRecord()));
        c.put("created_by_reset_without_record", Long.toString(st.createdByResetWithoutRecord()));
        c.put("created_in_step_d", Long.toString(st.createdInStepD()));
        c.put("records_carried", Long.toString(st.recordsCarried()));
        c.put("floor_drop", st.thresholdDrop() ? "yes" : "no");
        c.put("remined", st.remined() ? "yes" : "no");
        c.put("tree_size", Long.toString(st.treeSize()));
        c.put("records", Long.toString(st.records()));
        c.put("noted_irregular", Long.toString(st.notedIrregular()));
        c.put("skipped_known_irregular", Long.toString(st.skippedKnownIrregular()));
        c.put("memo_state", st.memoState());
        return c;
    }

    private static Map<String, String> blankCounters() {
        Map<String, String> c = new LinkedHashMap<>();
        for (String name : COUNTERS) {
            c.put(name, NA);
        }
        return c;
    }

    /**
     * Runs the arm over rounds 0..lastRound of the source. Only the arm's work
     * on a round is between the two clock readings. A round over the deadline
     * or out of memory ends the chain with its status.
     */
    static List<RoundOutcome> runChain(Arm arm, BatchSource source, int k, long rho, long deadlineNanos,
                                       int lastRound, HeapSampler sampler) {
        return runChain(arm, source, k, rho, deadlineNanos, lastRound, sampler, Double.NaN);
    }

    /** As above; hybridThreshold is the touched fraction above which arm T3-hybrid mines a round from scratch. */
    static List<RoundOutcome> runChain(Arm arm, BatchSource source, int k, long rho, long deadlineNanos,
                                       int lastRound, HeapSampler sampler, double hybridThreshold) {
        return runChain(arm, source, k, rho, deadlineNanos, lastRound, sampler, hybridThreshold, false);
    }

    /**
     * As above; with retainedHeap, after every finished round and outside the clock, the heap is collected in full
     * and the heap still in use is kept in the outcome. What is reachable then is the source, the database, the
     * outcomes so far and, for an incremental arm, the miner with everything it keeps for the next round.
     */
    static List<RoundOutcome> runChain(Arm arm, BatchSource source, int k, long rho, long deadlineNanos,
                                       int lastRound, HeapSampler sampler, double hybridThreshold,
                                       boolean retainedHeap) {
        List<RoundOutcome> out = new ArrayList<>();
        int kPrime = arm.kPrime(k);
        FastIncrementalMiner incremental = null;
        for (int r = 0; r <= lastRound; r++) {
            SequenceDatabase db = r == 0 ? source.restart() : source.next();
            RoundOutcome o = new RoundOutcome(r, db.size(), source.batchCustomers(r));
            out.add(o);
            sampler.reset();
            long start = System.nanoTime();
            try {
                if (arm.kind == Arm.Kind.STATIC) {
                    mineFromScratch(arm, db, k, rho, kPrime, deadlineNanos, start, sampler, o);
                } else {
                    if (r == 0) {
                        incremental = new FastIncrementalMiner(db, k, rho, kPrime, arm.config, arm.options, arm.update,
                                deadlineNanos, 0L);
                        if (arm == Arm.T3_HYBRID) {
                            incremental.setRemineAboveTouchedFraction(hybridThreshold);
                        }
                        if (arm == Arm.T3_ROUND_CHOICE) {
                            incremental.setRemineWhenUpdateDearer(Arm.ROUND_CHOICE_KAPPA);
                        }
                        if (arm == Arm.T3_PROJECTION_CACHE || arm == Arm.T3_ROUND_CHOICE_CACHE) {
                            incremental.setProjectionCache(true);
                        }
                        if (arm == Arm.T3_ROUND_CHOICE_CACHE) {
                            incremental.setRemineWhenUpdateDearer(Arm.ROUND_CHOICE_KAPPA);
                        }
                        if (arm == Arm.T3_REGULAR_RECORDS) {
                            incremental.setRegularRecordsOnly(true);
                        }
                        if (arm == Arm.T3_IRREGULAR_MEMO) {
                            incremental.setIrregularMemo(true);
                        }
                        if (arm == Arm.T3_IRREGULAR_MEMO_UNBOXED) {
                            incremental.setIrregularMemoUnboxed(true);
                        }
                        if (arm.gatedMemo) {
                            incremental.setIrregularMemoGated(true);
                        }
                        if (arm == Arm.T3_IRREGULAR_MEMO_GATED_CLOSING) {
                            incremental.setIrregularMemoGatedClosing(true);
                        }
                    } else {
                        incremental.update(db);
                    }
                    o.nanos = System.nanoTime() - start;
                    o.peakBytes = sampler.peakBytes();
                    o.ranked = ranked(incremental.topK());
                    o.counters = incrementalCounters(incremental.statistics());
                }
                o.counters.put("events", Long.toString(db.totalElements()));
                o.status = OK;
                if (retainedHeap) {
                    o.retainedBytes = HeapSampler.usedAfterFullCollection();
                    java.lang.ref.Reference.reachabilityFence(incremental);
                    java.lang.ref.Reference.reachabilityFence(db);
                }
            } catch (FastTopKMiner.TimeLimitExceeded | FastIncrementalMiner.TimeLimitExceeded e) {
                o.nanos = System.nanoTime() - start;
                o.peakBytes = sampler.peakBytes();
                o.status = DNF_TIME;
                return out;
            } catch (OutOfMemoryError e) {
                incremental = null;
                o.nanos = System.nanoTime() - start;
                o.status = DNF_MEMORY;
                return out;
            }
        }
        return out;
    }

    /** One round of the reference file: status, digest and k-th utility. */
    static final class ReferenceRound {
        final String status;
        final String digest;
        final double theta;

        ReferenceRound(String status, String digest, double theta) {
            this.status = status;
            this.digest = digest;
            this.theta = theta;
        }
    }

    /** Reads the rows mining from scratch wrote for the same cell; refuses a file of another cell or arm. */
    static Map<Integer, ReferenceRound> readReference(Path file, Cell cell) throws IOException {
        List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
        if (lines.isEmpty()) {
            throw new IllegalArgumentException("reference " + file + " is empty");
        }
        Map<String, Integer> col = index(lines.get(0));
        Map<Integer, ReferenceRound> out = new HashMap<>();
        for (String line : lines.subList(1, lines.size())) {
            String[] f = line.split(",", -1);
            String[][] identity = {
                    {"dataset", cell.dataset}, {"split", cell.split}, {"k", Integer.toString(cell.k)},
                    {"rho", Long.toString(cell.rho)}, {"arm", Arm.T1.label}};
            for (String[] pair : identity) {
                String seen = f[col.get(pair[0])];
                if (!seen.equals(pair[1])) {
                    throw new IllegalArgumentException("reference " + file + " is not mining from scratch for this cell: "
                            + pair[0] + " is '" + seen + "', expected '" + pair[1] + "'");
                }
            }
            String status = f[col.get("status")];
            double theta = status.equals(OK) ? Double.parseDouble(f[col.get("theta_k")]) : Double.NaN;
            out.put(Integer.parseInt(f[col.get("round")]), new ReferenceRound(status, f[col.get("topk_digest")], theta));
        }
        return out;
    }

    private static Map<String, Integer> index(String header) {
        Map<String, Integer> col = new HashMap<>();
        String[] names = header.split(",", -1);
        for (int i = 0; i < names.length; i++) {
            col.put(names[i], i);
        }
        for (String needed : List.of("dataset", "split", "k", "rho", "arm", "round", "status", "theta_k", "topk_digest")) {
            if (!col.containsKey(needed)) {
                throw new IllegalArgumentException("reference header has no column '" + needed + "': " + header);
            }
        }
        return col;
    }

    static String trueDrop(int round, Map<Integer, ReferenceRound> ref) {
        ReferenceRound now = ref.get(round);
        ReferenceRound before = ref.get(round - 1);
        if (round == 0 || now == null || before == null || !now.status.equals(OK) || !before.status.equals(OK)) {
            return NA;
        }
        return now.theta < before.theta ? "yes" : "no";
    }

    static String match(RoundOutcome o, Map<Integer, ReferenceRound> ref, Arm arm) {
        if (!o.status.equals(OK)) {
            return NA;
        }
        if (arm == Arm.T1) {
            return "reference";
        }
        ReferenceRound r = ref.get(o.round);
        if (r == null || !r.status.equals(OK)) {
            return "no-reference";
        }
        return r.digest.equals(digest(o.ranked)) ? "yes" : "no";
    }

    static String invariantRow(Cell cell, int increments, RoundOutcome o, Map<Integer, ReferenceRound> ref) {
        List<String> f = new ArrayList<>();
        f.add(cell.dataset);
        f.add(cell.split);
        f.add(cell.protocol());
        f.add(Integer.toString(increments));
        f.add(Integer.toString(cell.k));
        f.add(Integer.toString(cell.arm.kPrime(cell.k)));
        f.add(Long.toString(cell.rho));
        f.add(cell.arm.label);
        f.add(cell.arm.config.bound.name());
        f.add(cell.arm.config.useEucs ? "yes" : "no");
        f.add(Double.isNaN(cell.hybridThreshold) ? NA : Double.toString(cell.hybridThreshold));
        f.add(Integer.toString(o.round));
        f.add(o.status);
        f.add(Integer.toString(o.sequences));
        f.add(Integer.toString(o.batchCustomers));
        boolean ok = o.status.equals(OK);
        f.add(ok ? Integer.toString(o.ranked.size()) : NA);
        f.add(ok ? (o.ranked.size() == cell.k ? "yes" : "not-full") : NA);
        f.add(ok ? Long.toString((long) o.theta(cell.k)) : NA);
        f.add(ok ? digest(o.ranked) : NA);
        f.add(match(o, ref, cell.arm));
        f.add(trueDrop(o.round, ref));
        for (String name : COUNTERS) {
            f.add(ok ? o.counters.get(name) : NA);
        }
        return String.join(",", f);
    }

    /**
     * One round of mining from scratch. In a method of its own so that the miner and its result are unreachable
     * once it returns: a frame of the caller could otherwise keep them alive while the retained heap is read.
     */
    private static void mineFromScratch(Arm arm, SequenceDatabase db, int k, long rho, int kPrime, long deadlineNanos,
                                        long start, HeapSampler sampler, RoundOutcome o) {
        FastTopKMiner miner = new FastTopKMiner(db, k, rho, kPrime, arm.config);
        MiningResult result = miner.mineFull(deadlineNanos);
        o.nanos = System.nanoTime() - start;
        o.peakBytes = sampler.peakBytes();
        o.ranked = ranked(result.getTopK());
        o.counters = staticCounters(miner.statistics());
    }

    static String timingRow(Cell cell, int rep, RoundOutcome o, long baselineBytes) {
        return timingRow(cell, rep, o, baselineBytes, false);
    }

    /** With retainedHeap the row carries the retained heap and neither the round time nor the sampled peak. */
    static String timingRow(Cell cell, int rep, RoundOutcome o, long baselineBytes, boolean retainedHeap) {
        return String.join(",", cell.dataset, cell.split, Integer.toString(cell.k),
                Integer.toString(cell.arm.kPrime(cell.k)), Long.toString(cell.rho), cell.arm.label,
                Integer.toString(rep), Integer.toString(o.round), o.status,
                retainedHeap ? NA : String.format(Locale.ROOT, "%.3f", o.nanos / 1e6),
                retainedHeap ? NA : String.format(Locale.ROOT, "%.1f", o.peakBytes / 1048576.0),
                String.format(Locale.ROOT, "%.1f", baselineBytes / 1048576.0),
                o.retainedBytes < 0 ? NA : String.format(Locale.ROOT, "%.3f", o.retainedBytes / 1048576.0));
    }

    /** The parts of a round's invariant row that must repeat across repetitions. */
    private static String signature(RoundOutcome o) {
        return o.round + "|" + o.status + "|" + o.ranked + "|" + o.counters;
    }

    /** Settings of one run, from the command line. */
    static final class Settings {
        Path split;
        String dataset;
        int k;
        long rho;
        Arm arm;
        Path reference;
        int reps = 1;
        boolean autoReps;
        int warmupRounds = 0;
        long timeoutSeconds = 0;
        double hybridThreshold = Double.NaN;
        Path invariantOut;
        Path timingOut;
        boolean noTiming;
        boolean retainedHeap;
    }

    static Settings parse(String[] args) {
        Settings s = new Settings();
        Map<String, String> v = new HashMap<>();
        for (int i = 0; i < args.length; i++) {
            String a = args[i];
            if (a.equals("--no-timing")) {
                s.noTiming = true;
                continue;
            }
            if (a.equals("--retained-heap")) {
                s.retainedHeap = true;
                continue;
            }
            if (!a.startsWith("--") || i + 1 >= args.length) {
                throw new IllegalArgumentException("expected --name value, got '" + a + "'");
            }
            v.put(a.substring(2), args[++i]);
        }
        for (String required : List.of("split", "dataset", "k", "rho", "arm")) {
            if (!v.containsKey(required)) {
                throw new IllegalArgumentException("missing --" + required);
            }
        }
        s.split = Paths.get(v.remove("split"));
        s.dataset = v.remove("dataset");
        s.k = Integer.parseInt(v.remove("k"));
        s.rho = Long.parseLong(v.remove("rho"));
        s.arm = Arm.byLabel(v.remove("arm"));
        if (v.containsKey("reference")) {
            s.reference = Paths.get(v.remove("reference"));
        }
        if (v.containsKey("reps")) {
            String reps = v.remove("reps");
            if (reps.equals("auto")) {
                s.autoReps = true;
            } else {
                s.reps = Integer.parseInt(reps);
            }
        }
        if (v.containsKey("warmup-rounds")) {
            s.warmupRounds = Integer.parseInt(v.remove("warmup-rounds"));
        }
        if (v.containsKey("timeout-seconds")) {
            s.timeoutSeconds = Long.parseLong(v.remove("timeout-seconds"));
        }
        if (v.containsKey("hybrid-threshold")) {
            s.hybridThreshold = Double.parseDouble(v.remove("hybrid-threshold"));
        }
        if (s.retainedHeap && (s.reps != 1 || s.autoReps || s.warmupRounds != 0 || s.noTiming)) {
            throw new IllegalArgumentException("--retained-heap makes one repetition without warm-up and writes the "
                    + "paired file: it takes neither --reps other than 1, nor --warmup-rounds, nor --no-timing");
        }
        String inv = v.containsKey("invariant-out") ? v.remove("invariant-out") : System.getenv("RUN_RECORD_DIR");
        String tim = v.containsKey("timing-out") ? v.remove("timing-out") : System.getenv("RUN_TIMING_DIR");
        if (!v.isEmpty()) {
            throw new IllegalArgumentException("unknown options " + v.keySet());
        }
        if (inv == null) {
            throw new IllegalArgumentException("no --invariant-out and no RUN_RECORD_DIR: run through tools/run_and_record.py");
        }
        s.invariantOut = Paths.get(inv);
        if (!s.noTiming) {
            if (tim == null) {
                throw new IllegalArgumentException("no --timing-out and no RUN_TIMING_DIR (give --timing-into to the "
                        + "recording wrapper, or --no-timing for a run that keeps counters only)");
            }
            s.timingOut = Paths.get(tim);
        }
        if (s.arm != Arm.T1 && s.reference == null) {
            throw new IllegalArgumentException("arm " + s.arm.label + " needs --reference, the file mining from scratch "
                    + "(arm T1) wrote for the same cell");
        }
        if (s.arm == Arm.T3_HYBRID && !(s.hybridThreshold >= 0)) {
            throw new IllegalArgumentException("arm " + s.arm.label + " needs --hybrid-threshold, a fraction at least 0");
        }
        if (s.arm != Arm.T3_HYBRID && !Double.isNaN(s.hybridThreshold)) {
            throw new IllegalArgumentException("--hybrid-threshold applies to arm " + Arm.T3_HYBRID.label + " only");
        }
        if (s.reps < 1 || s.k < 1 || s.rho < 1) {
            throw new IllegalArgumentException("reps, k and rho must be positive");
        }
        return s;
    }

    /** Repetitions for a chain whose first repetition took the given time, by the run book's rule. */
    static int repetitionsFor(long chainNanos) {
        double seconds = chainNanos / 1e9;
        if (seconds < 1) {
            return 15;
        }
        if (seconds < 10) {
            return 10;
        }
        if (seconds <= 120) {
            return 5;
        }
        return 3;
    }

    /** Runs the settings on the source; returns the exit code. */
    static int run(Settings s, BatchSource source) throws IOException {
        Cell cell = new Cell(s.dataset, s.split.getFileName().toString(), s.k, s.rho, s.arm, s.hybridThreshold);
        int increments = source.increments();
        Map<Integer, ReferenceRound> reference = s.arm == Arm.T1 ? new HashMap<>() : readReference(s.reference, cell);
        Files.createDirectories(s.invariantOut);
        Path invariantFile = s.invariantOut.resolve(cell.fileName());
        Path timingFile = s.timingOut == null ? null : s.timingOut.resolve(cell.fileName());
        if (Files.exists(invariantFile) || (timingFile != null && Files.exists(timingFile))) {
            System.err.println("refusing: " + invariantFile + " or its timing file exists already");
            return 2;
        }
        StringBuilder invariant = new StringBuilder(String.join(",", INVARIANT_HEADER)).append('\n');
        StringBuilder timing = new StringBuilder(String.join(",", TIMING_HEADER)).append('\n');
        List<String> firstSignatures = null;
        List<RoundOutcome> first = null;
        boolean dnf = false;
        boolean nondeterministic = false;
        try (HeapSampler sampler = new HeapSampler()) {
            if (s.warmupRounds > 0) {
                long deadline = s.timeoutSeconds > 0 ? System.nanoTime() + s.timeoutSeconds * 1_000_000_000L : 0L;
                runChain(s.arm, source, s.k, s.rho, deadline, Math.min(s.warmupRounds, increments), sampler,
                        s.hybridThreshold);
            }
            int reps = s.reps;
            for (int rep = 1; rep <= reps; rep++) {
                System.gc();
                long baseline = sampler.usedBytes();
                long deadline = s.timeoutSeconds > 0 ? System.nanoTime() + s.timeoutSeconds * 1_000_000_000L : 0L;
                List<RoundOutcome> outcomes = runChain(s.arm, source, s.k, s.rho, deadline, increments, sampler,
                        s.hybridThreshold, s.retainedHeap);
                for (RoundOutcome o : outcomes) {
                    timing.append(timingRow(cell, rep, o, baseline, s.retainedHeap)).append('\n');
                }
                List<String> signatures = new ArrayList<>();
                for (RoundOutcome o : outcomes) {
                    signatures.add(signature(o));
                }
                if (rep == 1) {
                    first = outcomes;
                    firstSignatures = signatures;
                    if (s.autoReps) {
                        long chain = 0;
                        for (RoundOutcome o : outcomes) {
                            chain += o.nanos;
                        }
                        reps = repetitionsFor(chain);
                        s.reps = reps;
                    }
                } else {
                    int common = Math.min(signatures.size(), firstSignatures.size());
                    for (int i = 0; i < common; i++) {
                        boolean bothOk = outcomes.get(i).status.equals(OK) && first.get(i).status.equals(OK);
                        if (bothOk && !signatures.get(i).equals(firstSignatures.get(i))) {
                            System.out.println("NONDETERMINISTIC: repetition " + rep + " differs from the first in round " + i);
                            nondeterministic = true;
                            break;
                        }
                    }
                }
                RoundOutcome last = outcomes.get(outcomes.size() - 1);
                if (!last.status.equals(OK)) {
                    dnf = true;
                    System.out.println(last.status + " in repetition " + rep + " at round " + last.round);
                    break;
                }
            }
        }
        if (s.arm == Arm.T1) {
            for (RoundOutcome o : first) {
                if (o.status.equals(OK)) {
                    reference.put(o.round, new ReferenceRound(OK, digest(o.ranked), o.theta(s.k)));
                }
            }
        }
        int mismatches = 0;
        int firstMismatch = -1;
        int compared = 0;
        int drops = 0;
        int firstRegularityGain = -1;
        for (RoundOutcome o : first) {
            String gained = o.counters.getOrDefault("items_turned_regular", NA);
            if (firstRegularityGain < 0 && !gained.equals(NA) && Long.parseLong(gained) > 0) {
                firstRegularityGain = o.round;
            }
            invariant.append(invariantRow(cell, increments, o, reference)).append('\n');
            String m = match(o, reference, s.arm);
            compared += m.equals("yes") || m.equals("no") ? 1 : 0;
            if (m.equals("no")) {
                mismatches++;
                firstMismatch = firstMismatch < 0 ? o.round : firstMismatch;
            }
            drops += trueDrop(o.round, reference).equals("yes") ? 1 : 0;
        }
        Files.writeString(invariantFile, invariant.toString(), StandardCharsets.UTF_8);
        if (timingFile != null) {
            Files.createDirectories(s.timingOut);
            Files.writeString(timingFile, timing.toString(), StandardCharsets.UTF_8);
        }
        System.out.println("cell: " + cell.fileName() + " increments=" + increments + " roundsRun=" + first.size()
                + " roundsComparedWithT1=" + compared + " differing=" + mismatches + " trueDropsInT1=" + drops
                + " repetitions=" + s.reps + " warmupRounds=" + s.warmupRounds);
        if (mismatches > 0 && s.arm.exact) {
            System.out.println("MISMATCH: arm " + s.arm.label + " differs from mining from scratch, first in round "
                    + firstMismatch + "; reproduce with the same split, k and rho");
            return 1;
        }
        if (firstRegularityGain >= 0) {
            System.out.println("GROWTH MODEL VIOLATED: an item turned from irregular to regular in round "
                    + firstRegularityGain + "; appending new sequences cannot do that");
            return 5;
        }
        if (nondeterministic) {
            return 4;
        }
        return dnf ? 3 : 0;
    }

    public static void main(String[] args) throws Exception {
        Settings s;
        try {
            s = parse(args);
        } catch (IllegalArgumentException e) {
            System.err.println("usage error: " + e.getMessage());
            System.exit(2);
            return;
        }
        System.out.println("settings: " + Arrays.asList(args));
        System.exit(run(s, BatchSource.preload(s.split)));
    }
}

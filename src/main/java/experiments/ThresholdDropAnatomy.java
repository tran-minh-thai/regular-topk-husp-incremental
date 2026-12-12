// SPDX-License-Identifier: MIT
package experiments;

import irhuspminer.CandidateNode;
import irhuspminer.MiningResult;
import irhuspminer.fastcore.FastCoreConfig;
import irhuspminer.fastcore.FastIncrementalMiner;
import irhuspminer.utility.Pattern;
import preprocessing.model.SequenceDatabase;

import java.io.IOException;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * What a round in which the k-th utility truly falls asks of an update that keeps the previous threshold.
 *
 * <p>The update keeping the previous round's pruning threshold as its floor (arm T2a) cuts in step B every tracked
 * node whose bound is below that threshold. When the k-th utility falls, a pattern of the new top-k whose utility is
 * below the previous threshold is reported by T2a only if T2a still tracks it after step B or finds it in the batch;
 * for a pattern tracked before the round, that needs its bound on the grown database to reach the previous threshold.
 *
 * <p>The probe runs the drop-aware update (arm T3, exact in every round of the campaign) and T2a side by side over one
 * chain. In every round where T3's k-th utility is below the previous round's, it writes one row per pattern of T3's
 * top-k whose utility is below the previous pruning threshold: its utility and its node bound on the grown database
 * (T3 tracks every top-k pattern, so both are exact), the previous threshold, whether T2a tracked the pattern before
 * the round, and whether T2a's top-k equals T3's in that round. Counts only, so the file does not depend on the
 * machine.
 *
 * <p>With BOUND = lookahead both miners use the look-ahead bound instead of PEU (the configuration of arm
 * T3-lookahead): the exact miner is T3-lookahead and T2a keeps its update rule under that bound. The look-ahead
 * bound counts only items reaching the current cut, and the cut of T2a holds the previous threshold, so the bound
 * T2a computes is tighter than PEU exactly where a fall needs it loose. The node bound written is the one the tree
 * records, min(PEU, c) for a candidate the look-ahead cut at c. In that mode the probe also runs T3 with PEU and
 * counts the rounds where T3-lookahead's top-k differs from it, which must be none.
 *
 * <p>Usage: ThresholdDropAnatomy SPLIT_DIR DATASET K RHO CSV_NAME [BOUND] (written into RUN_RECORD_DIR); BOUND is
 * peu (default) or lookahead.
 */
public final class ThresholdDropAnatomy {

    static final String HEADER = "dataset,k,rho,round,theta_previous,pruning_previous,theta_new,pattern,utility,"
            + "node_bound,bound_reaches_previous_threshold,tracked_by_t2a_before,t2a_topk_equal,bound";

    private ThresholdDropAnatomy() {
    }

    static FastIncrementalMiner miner(Arm arm, SequenceDatabase db, int k, long rho) {
        return miner(arm, arm.config, db, k, rho);
    }

    /** The arm's options and update rule under another pruning configuration. */
    static FastIncrementalMiner miner(Arm arm, FastCoreConfig config, SequenceDatabase db, int k, long rho) {
        return new FastIncrementalMiner(db, k, rho, arm.kPrime(k), config, arm.options, arm.update, 0L, 0L);
    }

    /** Patterns of the top-k, in ranking order, with their utilities. */
    static List<String> ranked(MiningResult r) {
        List<String> out = new ArrayList<>();
        for (CandidateNode n : r.getTopK()) {
            out.add(n.getPattern() + "=" + n.getUSD());
        }
        return out;
    }

    /** One pattern of the new top-k below the previous threshold, in one round where the k-th utility fell. */
    static final class Row {
        String dataset;
        int k;
        long rho;
        int round;
        double thetaPrevious;
        double pruningPrevious;
        double thetaNew;
        String pattern;
        double utility;
        double nodeBound;
        boolean trackedByT2aBefore;
        boolean t2aTopKEqual;
        String bound;

        /** "yes", "no", or "unknown" when the exact miner did not track the pattern (never expected). */
        String boundReaches() {
            return Double.isNaN(nodeBound) ? "unknown" : (nodeBound >= pruningPrevious ? "yes" : "no");
        }

        String csv() {
            return String.join(",", dataset, Integer.toString(k), Long.toString(rho), Integer.toString(round),
                    fmt(thetaPrevious), fmt(pruningPrevious), fmt(thetaNew), "\"" + pattern + "\"", fmt(utility),
                    fmt(nodeBound), boundReaches(), trackedByT2aBefore ? "yes" : "no", t2aTopKEqual ? "yes" : "no",
                    bound);
        }
    }

    /** The rows of one chain under PEU; see the other overload. */
    static List<Row> anatomy(BatchSource source, String dataset, int k, long rho, int[] dropRounds) {
        return anatomy(source, dataset, k, rho, false, dropRounds);
    }

    /** The rows of one chain; dropRounds[0] receives the rounds in which the k-th utility fell, dropRounds[1] those
     *  in which T2a's top-k differs from the exact one, and, under the look-ahead bound, dropRounds[2] those in
     *  which T3-lookahead's top-k differs from T3's with PEU. */
    static List<Row> anatomy(BatchSource source, String dataset, int k, long rho, boolean lookAhead,
                             int[] dropRounds) {
        List<Row> rows = new ArrayList<>();
        SequenceDatabase db = source.restart();
        Arm exactArm = lookAhead ? Arm.T3_LOOKAHEAD : Arm.T3;
        FastIncrementalMiner exact = miner(exactArm, db, k, rho);
        FastIncrementalMiner previous = miner(Arm.T2A, exactArm.config, db, k, rho);
        FastIncrementalMiner peu = lookAhead ? miner(Arm.T3, db, k, rho) : null;
        for (int r = 1; r <= source.increments(); r++) {
            MiningResult before = exact.result();
            double thetaPrevious = before.getThetaFinal();
            double pruningPrevious = previous.result().getPruningThreshold();
            Set<Pattern> trackedBefore = new HashSet<>(previous.result().getSurvivingTree().keySet());
            db = source.next();
            exact.update(db);
            previous.update(db);
            MiningResult now = exact.result();
            if (peu != null) {
                peu.update(db);
                if (!ranked(now).equals(ranked(peu.result()))) {
                    dropRounds[2]++;
                }
            }
            boolean equal = ranked(now).equals(ranked(previous.result()));
            if (!equal) {
                dropRounds[1]++;
            }
            if (!(now.getTopK().size() == k && before.getTopK().size() == k && now.getThetaFinal() < thetaPrevious)) {
                continue;
            }
            dropRounds[0]++;
            Map<Pattern, CandidateNode> tree = now.getSurvivingTree();
            for (CandidateNode n : now.getTopK()) {
                if (n.getUSD() >= pruningPrevious) {
                    continue; // at or above the previous threshold: the floor of T2a cannot lose it
                }
                CandidateNode tracked = tree.get(n.getPattern());
                Row row = new Row();
                row.dataset = dataset;
                row.k = k;
                row.rho = rho;
                row.round = r;
                row.thetaPrevious = thetaPrevious;
                row.pruningPrevious = pruningPrevious;
                row.thetaNew = now.getThetaFinal();
                row.pattern = n.getPattern().toString();
                row.utility = n.getUSD();
                row.nodeBound = tracked != null ? tracked.getTsuSD() : Double.NaN;
                row.trackedByT2aBefore = trackedBefore.contains(n.getPattern());
                row.t2aTopKEqual = equal;
                row.bound = lookAhead ? "lookahead" : "peu";
                rows.add(row);
            }
        }
        return rows;
    }

    static String fmt(double v) {
        return Double.isNaN(v) ? "" : (v == Math.rint(v) ? Long.toString((long) v) : Double.toString(v));
    }

    public static void main(String[] args) throws IOException {
        if (args.length != 5 && args.length != 6) {
            System.err.println("usage: ThresholdDropAnatomy SPLIT_DIR DATASET K RHO CSV_NAME [peu|lookahead]");
            System.exit(2);
        }
        String boundName = args.length == 6 ? args[5] : "peu";
        if (!boundName.equals("peu") && !boundName.equals("lookahead")) {
            System.err.println("unknown bound '" + boundName + "'; known: peu, lookahead");
            System.exit(2);
        }
        String dir = System.getenv("RUN_RECORD_DIR");
        if (dir == null || dir.isEmpty()) {
            System.err.println("RUN_RECORD_DIR is not set; run through tools/run_and_record.py");
            System.exit(2);
        }
        int k = Integer.parseInt(args[2]);
        long rho = Long.parseLong(args[3]);
        int[] counts = {0, 0, 0};
        boolean lookAhead = boundName.equals("lookahead");
        List<Row> rows = anatomy(BatchSource.preload(Paths.get(args[0])), args[1], k, rho, lookAhead, counts);
        Path out = Paths.get(dir).resolve(args[4]);
        try (PrintWriter w = new PrintWriter(Files.newBufferedWriter(out, StandardCharsets.UTF_8))) {
            w.println(HEADER);
            rows.forEach(row -> w.println(row.csv()));
        }
        long boundBelow = rows.stream().filter(row -> row.boundReaches().equals("no")).count();
        long untracked = rows.stream().filter(row -> !row.trackedByT2aBefore).count();
        System.out.printf("dataset=%s k=%d rho=%d bound=%s dropRounds=%d roundsWhereT2aDiffers=%d "
                        + "patternsBelowPreviousThreshold=%d ofWhichBoundBelowPreviousThreshold=%d "
                        + "ofWhichNotTrackedByT2aBefore=%d%s%n",
                args[1], k, rho, boundName, counts[0], counts[1], rows.size(), boundBelow, untracked,
                lookAhead ? " roundsWhereLookaheadDiffersFromPeu=" + counts[2] : "");
        if (lookAhead && counts[2] != 0) {
            System.err.println("T3-lookahead differs from T3 with PEU in " + counts[2] + " round(s): not exact");
            System.exit(1);
        }
    }
}

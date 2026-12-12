// SPDX-License-Identifier: MIT
package checks;

import experiments.BatchSource;
import irhuspminer.CandidateNode;
import irhuspminer.fastcore.FastCoreConfig;
import irhuspminer.fastcore.FastIncrementalMiner;
import irhuspminer.fastcore.FastTopKMiner;
import irhuspminer.fastcore.IncrementalStatistics;
import preprocessing.model.SequenceDatabase;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Reads, for each candidate regularity threshold of one chain, what choosing
 * it would mean:
 *
 * <ul>
 *   <li>whether the top-k is full in every round, read off the drop-aware
 *       update over the whole chain (exact in every round, and the cheapest
 *       exact method), with the rounds where it is not and the rounds where
 *       the k-th utility falls;</li>
 *   <li>whether the constraint already acts on the initial part: the items
 *       that are not regular there (counted from the definition, the largest
 *       gap between consecutive sequences holding the item, the virtual
 *       sequences 0 and n + 1 included), and the candidates the update cut as
 *       irregular in round 0;</li>
 *   <li>what mining from scratch costs: it is run on the databases of five
 *       rounds (0, K/4, K/2, 3K/4, K), each with its own time limit.</li>
 * </ul>
 *
 * The first two are counts and go to the run record (RUN_RECORD_DIR,
 * calibration.csv). Times go only to the paired timing record
 * (RUN_TIMING_DIR, calibration-timing.csv); without one, nothing is timed
 * and the samples of mining from scratch only say whether they finished.
 *
 * Thresholds are taken in increasing order. Mining costs more as the
 * threshold grows (fewer candidates are cut), so once a threshold runs past
 * both limits -- the chain and the last sample, in time or in memory -- the
 * larger ones are not run, and the output says which were skipped. Both files
 * are rewritten after every threshold, so a process that dies keeps what it
 * had measured.
 *
 * Usage: RegularityCalibration SPLIT_DIRECTORY DATASET k CHAIN_LIMIT_SECONDS SAMPLE_LIMIT_SECONDS rho [rho ...]
 */
public final class RegularityCalibration {

    private RegularityCalibration() {
    }

    public static void main(String[] args) throws Exception {
        if (args.length < 6) {
            System.err.println("usage: RegularityCalibration SPLIT_DIRECTORY DATASET k CHAIN_LIMIT_SECONDS "
                    + "SAMPLE_LIMIT_SECONDS rho [rho ...]");
            System.exit(2);
        }
        Path split = Paths.get(args[0]);
        String dataset = args[1];
        int k = Integer.parseInt(args[2]);
        long chainLimit = Long.parseLong(args[3]);
        long sampleLimit = Long.parseLong(args[4]);
        List<Long> rhos = new ArrayList<>();
        for (int i = 5; i < args.length; i++) {
            rhos.add(Long.parseLong(args[i]));
        }
        String recordDir = System.getenv("RUN_RECORD_DIR");
        String timingDir = System.getenv("RUN_TIMING_DIR");
        if (recordDir == null) {
            System.err.println("no RUN_RECORD_DIR: run through tools/run_and_record.py");
            System.exit(2);
        }
        BatchSource source = BatchSource.preload(split);
        int increments = source.increments();
        int[] samples = {0, increments / 4, increments / 2, 3 * increments / 4, increments};
        String splitName = split.getFileName().toString();

        StringBuilder counts = new StringBuilder("dataset,split,increments,k,rho,chain_status,rounds_run,"
                + "rounds_not_full,first_round_not_full,smallest_topk,k_th_utility_falls,round0_regularity_cuts,"
                + "round0_irregular_items,round0_items,scratch_samples_finished,scratch_samples\n");
        rhos.sort(null);
        SequenceDatabase initial = source.restart();
        List<long[]> itemGaps = itemGaps(initial);
        StringBuilder times = new StringBuilder("dataset,split,k,rho,what,round,status,ms\n");
        boolean stop = false;
        for (long rho : rhos) {
            if (stop) {
                System.out.println("rho=" + rho + " SKIPPED: a smaller threshold already ran past both limits");
                counts.append(String.join(",", dataset, splitName, Integer.toString(increments), Integer.toString(k),
                        Long.toString(rho), "SKIPPED", "", "", "", "", "", "", "", "", "", "")).append('\n');
                continue;
            }
            int irregularItems = 0;
            for (long[] g : itemGaps) {
                irregularItems += g[1] > rho ? 1 : 0;
            }
            // --- the drop-aware update over the whole chain ---
            long deadline = System.nanoTime() + chainLimit * 1_000_000_000L;
            String chainStatus = "OK";
            int roundsRun = 0;
            int notFull = 0;
            int firstNotFull = -1;
            int smallest = Integer.MAX_VALUE;
            int falls = 0;
            long round0Cuts = -1;
            double previous = Double.NaN;
            FastIncrementalMiner miner = null;
            long chainStart = System.nanoTime();
            try {
                for (int r = 0; r <= increments; r++) {
                    SequenceDatabase db = r == 0 ? source.restart() : source.next();
                    if (r == 0) {
                        miner = new FastIncrementalMiner(db, k, rho, k, FastCoreConfig.baseline(),
                                FastIncrementalMiner.Options.all(), FastIncrementalMiner.Update.DROP_AWARE_WITH_FLOOR, deadline, 0L);
                        IncrementalStatistics st = miner.statistics();
                        round0Cuts = st.cutByRegularity() + st.cutByPairRegularity() + st.cutByParentOccurrence();
                    } else {
                        miner.update(db);
                    }
                    List<CandidateNode> top = miner.topK();
                    roundsRun++;
                    smallest = Math.min(smallest, top.size());
                    if (top.size() < k) {
                        notFull++;
                        firstNotFull = firstNotFull < 0 ? r : firstNotFull;
                    }
                    double theta = top.size() == k ? top.get(k - 1).getUSD() : 0.0;
                    falls += (!Double.isNaN(previous) && theta < previous) ? 1 : 0;
                    previous = theta;
                }
            } catch (FastIncrementalMiner.TimeLimitExceeded e) {
                chainStatus = "DNF_TIME";
            } catch (OutOfMemoryError e) {
                miner = null;
                chainStatus = "DNF_MEMORY";
            }
            long chainNanos = System.nanoTime() - chainStart;
            miner = null;
            times.append(String.join(",", dataset, splitName, Integer.toString(k), Long.toString(rho), "drop_aware_chain",
                    "all", chainStatus, ms(chainNanos))).append('\n');

            // --- mining from scratch on five rounds ---
            int finished = 0;
            boolean lastSampleTimedOut = false;
            int round = 0;
            SequenceDatabase db = source.restart();
            for (int sample : samples) {
                try {
                    while (round < sample) {
                        db = source.next();
                        round++;
                    }
                } catch (OutOfMemoryError e) {
                    // Building the database of the sampled round ran out of memory: neither it nor any later
                    // round can be sampled, and the row says so.
                    db = null;
                    times.append(String.join(",", dataset, splitName, Integer.toString(k), Long.toString(rho),
                            "scratch_round", Integer.toString(sample), "DNF_MEMORY", "0.0")).append('\n');
                    lastSampleTimedOut = true;
                    break;
                }
                String status = "OK";
                long start = System.nanoTime();
                lastSampleTimedOut = false;
                try {
                    new FastTopKMiner(db, k, rho, k, FastCoreConfig.baseline())
                            .mineFull(System.nanoTime() + sampleLimit * 1_000_000_000L);
                    finished++;
                } catch (FastTopKMiner.TimeLimitExceeded e) {
                    status = "DNF_TIME";
                    lastSampleTimedOut = true;
                } catch (OutOfMemoryError e) {
                    status = "DNF_MEMORY";
                    lastSampleTimedOut = true;
                }
                times.append(String.join(",", dataset, splitName, Integer.toString(k), Long.toString(rho),
                        "scratch_round", Integer.toString(sample), status, ms(System.nanoTime() - start))).append('\n');
            }
            counts.append(String.join(",", dataset, splitName, Integer.toString(increments), Integer.toString(k),
                    Long.toString(rho), chainStatus, Integer.toString(roundsRun), Integer.toString(notFull),
                    Integer.toString(firstNotFull), Integer.toString(smallest == Integer.MAX_VALUE ? 0 : smallest),
                    Integer.toString(falls), Long.toString(round0Cuts), Integer.toString(irregularItems),
                    Integer.toString(itemGaps.size()), Integer.toString(finished),
                    Integer.toString(samples.length))).append('\n');
            stop = !chainStatus.equals("OK") && lastSampleTimedOut;
            // Written after every threshold, so a process that dies later keeps what it measured.
            write(recordDir, timingDir, counts, times);
            System.out.println("rho=" + rho + " chain=" + chainStatus + " roundsRun=" + roundsRun + " roundsNotFull="
                    + notFull + " round0RegularityCuts=" + round0Cuts + " round0IrregularItems=" + irregularItems + "/"
                    + itemGaps.size() + " scratchSamplesFinished=" + finished + "/" + samples.length);
        }
        write(recordDir, timingDir, counts, times);
    }

    private static void write(String recordDir, String timingDir, StringBuilder counts, StringBuilder times)
            throws java.io.IOException {
        Files.writeString(Paths.get(recordDir).resolve("calibration.csv"), counts.toString(), StandardCharsets.UTF_8);
        if (timingDir != null) {
            Files.writeString(Paths.get(timingDir).resolve("calibration-timing.csv"), times.toString(),
                    StandardCharsets.UTF_8);
        }
    }

    /** Per item of the database: {item id, largest gap between consecutive sequences holding it, 0 and n + 1 included}. */
    static List<long[]> itemGaps(SequenceDatabase db) {
        java.util.Map<Integer, long[]> state = new java.util.TreeMap<>(); // item -> {last position, largest gap}
        int position = 0;
        for (preprocessing.model.QSequence s : db.allSequences()) {
            position++;
            java.util.Set<Integer> seen = new java.util.HashSet<>();
            for (preprocessing.model.Element e : s.getElements()) {
                for (preprocessing.model.ItemUtility it : e.getItems()) {
                    if (seen.add(it.getItemId())) {
                        long[] st = state.computeIfAbsent(it.getItemId(), x -> new long[]{0, 0});
                        st[1] = Math.max(st[1], position - st[0]);
                        st[0] = position;
                    }
                }
            }
        }
        List<long[]> out = new ArrayList<>();
        for (java.util.Map.Entry<Integer, long[]> e : state.entrySet()) {
            long gap = Math.max(e.getValue()[1], position + 1 - e.getValue()[0]);
            out.add(new long[]{e.getKey(), gap});
        }
        return out;
    }

    private static String ms(long nanos) {
        return String.format(Locale.ROOT, "%.1f", nanos / 1e6);
    }
}

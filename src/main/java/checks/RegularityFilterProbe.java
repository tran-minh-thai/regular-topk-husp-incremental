// SPDX-License-Identifier: MIT
package checks;

import irhuspminer.fastcore.FastCoreConfig;
import irhuspminer.fastcore.FastIncrementalMiner;
import irhuspminer.fastcore.IncrementalStatistics;
import preprocessing.SequenceBuilder;
import preprocessing.io.TransactionReader;
import preprocessing.model.SequenceDatabase;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;

/**
 * Mines one whole database statically (the first round of the fast
 * incremental miner) four times: with neither regularity filter applied
 * before the projection, with the pair filter, with the parent-occurrence
 * filter, and with both. For each it prints how many projections were built
 * and how many candidates each mechanism cut, under a time limit; a run
 * stopped by the limit reports its counts so far, which are then lower
 * bounds. Every completed run must report the same top-k.
 *
 * With a fifth argument, every run also stops after that many node
 * expansions. The filters only cut, before the projection, candidates the
 * projection would cut for irregularity anyway, so the nodes expanded and the
 * order they are expanded in are the same in all four runs; stopped at the
 * same number of expansions, the runs are at the same point of the search,
 * and the difference in projections built is the projections the filters
 * saved. The expansions reached are compared, so this is checked, not
 * assumed. Counts of a run that completed or stopped at the work limit do not
 * depend on the machine; counts of a run stopped by the time limit do.
 *
 * Options, before the arguments:
 *   --config baseline|full  the pruning configuration (default full: co-occurrence values and the look-ahead
 *                           bound; baseline is PEU without co-occurrence values);
 *   --dataset NAME          the dataset name written in the CSV (default: the file name);
 *   --csv NAME              also write one row per run to NAME in the record directory RUN_RECORD_DIR.
 *
 * Exit status: 0; 1 when completed runs report different top-k; 3 when a run stopped at the time limit, so its
 * counts depend on the machine; 6 when the runs stopped at different numbers of expansions, so they are not
 * at the same point of the search.
 *
 * Usage: RegularityFilterProbe [--config C] [--dataset NAME] [--csv NAME] FULL_CSV k maxReg secondsLimit [maxExpansions]
 */
public final class RegularityFilterProbe {

    static final String[] VARIANTS = {"no filter", "pair regularity", "parent occurrences", "both"};
    static final String CSV_HEADER = "dataset,k,max_reg,config,max_expansions,variant,status,expanded,projected,"
            + "cut_pair_regularity,cut_parent_occurrence,cut_regularity,cut_bound,tree,top_k_agrees";
    static final int DISAGREEMENT = 1;
    static final int TIME_LIMIT = 3;
    static final int NOT_AT_THE_SAME_POINT = 6;

    private RegularityFilterProbe() {
    }

    public static void main(String[] args) throws Exception {
        List<String> rest = new ArrayList<>();
        String configName = "full";
        String dataset = null;
        String csvName = null;
        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--config": configName = value(args, ++i); break;
                case "--dataset": dataset = value(args, ++i); break;
                case "--csv": csvName = value(args, ++i); break;
                default: rest.add(args[i]);
            }
        }
        if (rest.size() != 4 && rest.size() != 5) {
            usage("expected FULL_CSV k maxReg secondsLimit [maxExpansions]");
        }
        FastCoreConfig config;
        if (configName.equals("full")) {
            config = FastCoreConfig.full();
        } else if (configName.equals("baseline")) {
            config = FastCoreConfig.baseline();
        } else {
            usage("unknown configuration '" + configName + "'; known: baseline, full");
            return;
        }
        Path csv = null;
        if (csvName != null) {
            String dir = System.getenv("RUN_RECORD_DIR");
            if (dir == null || dir.isEmpty()) {
                usage("--csv writes into the record directory, and RUN_RECORD_DIR is not set; run through tools/run_and_record.py");
            }
            if (Paths.get(csvName).getNameCount() != 1 || Paths.get(csvName).isAbsolute()) {
                usage("--csv takes a file name, not a path: " + csvName);
            }
            csv = Paths.get(dir).resolve(csvName);
        }
        Path input = Paths.get(rest.get(0));
        if (dataset == null) {
            dataset = input.getFileName().toString();
        }
        int k = Integer.parseInt(rest.get(1));
        long maxReg = Long.parseLong(rest.get(2));
        long seconds = Long.parseLong(rest.get(3));
        long maxExpansions = rest.size() == 5 ? Long.parseLong(rest.get(4)) : 0L;
        SequenceDatabase db = SequenceBuilder.build(TransactionReader.read(input));
        System.out.printf("database=%s sequences=%d k=%d maxReg=%d limitSeconds=%d maxExpansions=%d config=%s [%s]%n",
                dataset, db.size(), k, maxReg, seconds, maxExpansions, configName, config);
        List<String> first = null;
        boolean disagree = false;
        boolean timeLimited = false;
        long[] expanded = new long[VARIANTS.length];
        long[] projected = new long[VARIANTS.length];
        List<String> rows = new ArrayList<>();
        String[] agreement = new String[VARIANTS.length];
        String[] lines = new String[VARIANTS.length];
        for (int variant = 0; variant < VARIANTS.length; variant++) {
            FastIncrementalMiner.Options options = new FastIncrementalMiner.Options(true, (variant & 1) != 0, (variant & 2) != 0);
            long deadline = System.nanoTime() + seconds * 1_000_000_000L;
            IncrementalStatistics st;
            String status;
            List<String> top = null;
            try {
                FastIncrementalMiner miner = new FastIncrementalMiner(db, k, maxReg, k, config, options,
                        deadline, maxExpansions);
                st = miner.statistics();
                status = "done";
                top = IncrementalAgainstScratch.ranked(miner.topK());
            } catch (FastIncrementalMiner.TimeLimitExceeded e) {
                st = e.statistics();
                if (maxExpansions != 0 && st.expandedNodes() >= maxExpansions) {
                    status = "work_limit";
                } else {
                    status = "time_limit";
                    timeLimited = true;
                }
            }
            expanded[variant] = st.expandedNodes();
            projected[variant] = st.projectedNodes();
            System.out.printf("%s: status=%s expanded=%d projected=%d cutPairRegularity=%d cutParentOccurrence=%d cutRegularity=%d "
                            + "cutBound=%d cutEucs=%d cutSwu=%d cutNode=%d tree=%d%n",
                    VARIANTS[variant], status, st.expandedNodes(), st.projectedNodes(), st.cutByPairRegularity(),
                    st.cutByParentOccurrence(), st.cutByRegularity(), st.cutByBound(), st.cutByEucs(), st.cutBySwu(),
                    st.cutByNodeCondition(), st.treeSize());
            if (top != null) {
                System.out.println("  top-k: " + top);
                if (first == null) {
                    first = top;
                    agreement[variant] = "first";
                } else {
                    agreement[variant] = first.equals(top) ? "yes" : "no";
                    disagree |= !first.equals(top);
                }
            } else {
                agreement[variant] = "n/a";
            }
            lines[variant] = String.join(",", dataset, Integer.toString(k), Long.toString(maxReg), configName,
                    Long.toString(maxExpansions), VARIANTS[variant].replace(' ', '_'), status,
                    Long.toString(st.expandedNodes()), Long.toString(st.projectedNodes()),
                    Long.toString(st.cutByPairRegularity()), Long.toString(st.cutByParentOccurrence()),
                    Long.toString(st.cutByRegularity()), Long.toString(st.cutByBound()), Long.toString(st.treeSize()));
        }
        for (int variant = 0; variant < VARIANTS.length; variant++) {
            rows.add(lines[variant] + "," + agreement[variant]);
        }
        boolean samePoint = true;
        for (long e : expanded) {
            samePoint &= e == expanded[0];
        }
        if (projected[0] > 0) {
            System.out.printf("projections saved against no filter: pair %d (%.4f), parent occurrences %d (%.4f), both %d (%.4f)%n",
                    projected[0] - projected[1], (projected[0] - projected[1]) / (double) projected[0],
                    projected[0] - projected[2], (projected[0] - projected[2]) / (double) projected[0],
                    projected[0] - projected[3], (projected[0] - projected[3]) / (double) projected[0]);
        }
        if (csv != null) {
            write(csv, rows);
            System.out.println("wrote " + csv.getFileName() + " (" + rows.size() + " rows)");
        }
        if (disagree) {
            System.out.println("DISAGREEMENT: completed runs reported different top-k");
            System.exit(DISAGREEMENT);
        }
        if (!samePoint) {
            System.out.println("NOT AT THE SAME POINT: the runs stopped at different numbers of expansions");
            System.exit(NOT_AT_THE_SAME_POINT);
        }
        if (timeLimited) {
            System.out.println("TIME LIMIT: a run stopped at the time limit, so its counts depend on the machine");
            System.exit(TIME_LIMIT);
        }
    }

    private static void write(Path csv, List<String> rows) throws IOException {
        StringBuilder sb = new StringBuilder(CSV_HEADER).append('\n');
        for (String r : rows) {
            sb.append(r).append('\n');
        }
        Files.write(csv, sb.toString().getBytes(StandardCharsets.UTF_8));
    }

    private static String value(String[] args, int i) {
        if (i >= args.length) {
            usage("option " + args[i - 1] + " needs a value");
        }
        return args[i];
    }

    private static void usage(String why) {
        System.err.println(why);
        System.err.println("usage: RegularityFilterProbe [--config baseline|full] [--dataset NAME] [--csv NAME] "
                + "FULL_CSV k maxReg secondsLimit [maxExpansions]");
        System.exit(2);
    }
}

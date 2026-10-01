package checks;

import irhuspminer.CandidateNode;
import irhuspminer.fastcore.FastCoreConfig;
import irhuspminer.fastcore.FastIncrementalMiner;
import irhuspminer.fastcore.IncrementalStatistics;
import preprocessing.SequenceBuilder;
import preprocessing.io.TransactionReader;
import preprocessing.model.SequenceDatabase;

import java.nio.file.Paths;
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
 * A probe, not an experiment: the limit makes what is counted depend on the
 * machine.
 *
 * With a fifth argument, every run also stops after that many node
 * expansions. The filters only cut, before the projection, candidates the
 * projection would cut for irregularity anyway, so the nodes expanded and the
 * order they are expanded in are the same in all four runs; stopped at the
 * same number of expansions, the runs are at the same point of the search,
 * and the difference in projections built is the projections the filters
 * saved. The expansions reached are printed, so this is checked, not
 * assumed. Counts of a run stopped by the work limit do not depend on the
 * machine; counts of a run stopped by the time limit do.
 *
 * Usage: RegularityFilterProbe FULL_CSV k maxReg secondsLimit [maxExpansions]
 */
public final class RegularityFilterProbe {

    private RegularityFilterProbe() {
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 4 && args.length != 5) {
            System.err.println("usage: RegularityFilterProbe FULL_CSV k maxReg secondsLimit [maxExpansions]");
            System.exit(2);
        }
        SequenceDatabase db = SequenceBuilder.build(TransactionReader.read(Paths.get(args[0])));
        int k = Integer.parseInt(args[1]);
        long maxReg = Long.parseLong(args[2]);
        long seconds = Long.parseLong(args[3]);
        long maxExpansions = args.length == 5 ? Long.parseLong(args[4]) : 0L;
        System.out.printf("database=%s sequences=%d k=%d maxReg=%d limitSeconds=%d maxExpansions=%d config=[%s]%n",
                Paths.get(args[0]).getFileName(), db.size(), k, maxReg, seconds, maxExpansions, FastCoreConfig.full());
        List<String> first = null;
        boolean disagree = false;
        String[] names = {"no filter", "pair regularity", "parent occurrences", "both"};
        for (int variant = 0; variant < 4; variant++) {
            FastIncrementalMiner.Options options = new FastIncrementalMiner.Options(true, (variant & 1) != 0, (variant & 2) != 0);
            long deadline = System.nanoTime() + seconds * 1_000_000_000L;
            IncrementalStatistics st;
            String status;
            List<String> top = null;
            try {
                FastIncrementalMiner miner = new FastIncrementalMiner(db, k, maxReg, k, FastCoreConfig.full(), options,
                        deadline, maxExpansions);
                st = miner.statistics();
                status = "done";
                top = IncrementalAgainstScratch.ranked(miner.topK());
            } catch (FastIncrementalMiner.TimeLimitExceeded e) {
                st = e.statistics();
                status = maxExpansions != 0 && st.expandedNodes() >= maxExpansions
                        ? "STOPPED at the work limit"
                        : "STOPPED at the time limit (counts are lower bounds)";
            }
            System.out.printf("%s: status=%s expanded=%d projected=%d cutPairRegularity=%d cutParentOccurrence=%d cutRegularity=%d "
                            + "cutBound=%d cutEucs=%d cutSwu=%d cutNode=%d tree=%d%n",
                    names[variant], status, st.expandedNodes(), st.projectedNodes(), st.cutByPairRegularity(), st.cutByParentOccurrence(),
                    st.cutByRegularity(), st.cutByBound(), st.cutByEucs(), st.cutBySwu(), st.cutByNodeCondition(),
                    st.treeSize());
            if (top != null) {
                System.out.println("  top-k: " + top);
                if (first == null) {
                    first = top;
                } else if (!first.equals(top)) {
                    disagree = true;
                }
            }
        }
        if (disagree) {
            System.out.println("DISAGREEMENT: completed runs reported different top-k");
            System.exit(1);
        }
    }
}

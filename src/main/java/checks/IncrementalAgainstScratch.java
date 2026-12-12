// SPDX-License-Identifier: MIT
package checks;

import irhuspminer.CandidateNode;
import irhuspminer.MiningResult;
import irhuspminer.fastcore.FastCoreConfig;
import irhuspminer.fastcore.FastIncrementalMiner;
import irhuspminer.fastcore.FastTopKMiner;
import irhuspminer.fastcore.IncrementalStatistics;
import preprocessing.model.SequenceDatabase;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;

/**
 * Replays a split through the fast incremental miner and compares EVERY round
 * with the fast core mining the grown database from scratch: the top-k in
 * order with utilities, and the k-th utility. Prints one line per round with
 * the counts that say what the round exercised, and a summary with the
 * denominators.
 *
 * Exit codes: 0 every round matched and the run had a round in which the
 * threshold truly fell and a round with a re-expansion; 1 a round differed
 * (the run stops there and prints what is needed to reproduce it); 3 every
 * round matched but the drop-aware part was not exercised, so the run does
 * not count as evidence for it.
 *
 * Usage: IncrementalAgainstScratch SPLIT_DIRECTORY k maxReg [k' [optionMask [full|baseline|lookahead [RULE [measure]]]]]
 * RULE: the selector rule, a<=b, 2a<=b or fixed<=b (default: the registered one). With measure, the two-path
 * measurement is on and every selector decision is written to selector-decisions.csv in RUN_RECORD_DIR.
 * full: look-ahead bound with co-occurrence values; baseline: PEU, no co-occurrence values;
 * lookahead: look-ahead bound, no co-occurrence values.
 * optionMask bit 1: unchanged-sequence strategies, 2: pair regularity, 4: parent occurrences, 8: strategy 2,
 * 16: the cost selector, 32: NO record reset, so a candidate the record no longer cuts is always read (default 31;
 * 7 is the code before strategy 2 and the selector, which re-expands every parent whose record no longer cuts).
 */
public final class IncrementalAgainstScratch {

    private IncrementalAgainstScratch() {
    }

    static List<String> ranked(List<CandidateNode> topK) {
        List<String> out = new ArrayList<>();
        for (CandidateNode c : topK) {
            out.add(c.getPattern() + "=" + (long) c.getUSD());
        }
        return out;
    }

    /** The named configuration; an unknown name is refused rather than read as the default. */
    static FastCoreConfig configNamed(String name) {
        switch (name) {
            case "full":
                return FastCoreConfig.full();
            case "baseline":
                return FastCoreConfig.baseline();
            case "lookahead":
                return new FastCoreConfig(false, FastCoreConfig.Bound.LA_PEU, true);
            default:
                throw new IllegalArgumentException("unknown configuration '" + name + "'; expected full, baseline or lookahead");
        }
    }

    public static void main(String[] args) throws Exception {
        if (args.length < 3) {
            System.err.println("usage: IncrementalAgainstScratch SPLIT_DIRECTORY k maxReg [k' [optionMask "
                    + "[full|baseline|lookahead [RULE [measure]]]]]");
            System.exit(2);
        }
        Path dir = Paths.get(args[0]);
        int k = Integer.parseInt(args[1]);
        long maxReg = Long.parseLong(args[2]);
        int kPrime = args.length > 3 ? Integer.parseInt(args[3]) : k;
        int mask = args.length > 4 ? Integer.parseInt(args[4]) : 31;
        FastCoreConfig config = configNamed(args.length > 5 ? args[5] : "full");
        FastIncrementalMiner.SelectorRule rule = args.length > 6 ? FastIncrementalMiner.SelectorRule.byLabel(args[6])
                : FastIncrementalMiner.SelectorRule.REGISTERED;
        boolean measure = args.length > 7 && args[7].equals("measure");
        if (args.length > 7 && !measure) {
            throw new IllegalArgumentException("unknown eighth argument '" + args[7] + "'; expected measure");
        }
        FastIncrementalMiner.Options options = new FastIncrementalMiner.Options((mask & 1) != 0, (mask & 2) != 0,
                (mask & 4) != 0, (mask & 32) == 0, true, (mask & 8) != 0, (mask & 16) != 0, rule);
        java.util.List<FastIncrementalMiner.SelectorDecision> decisions = new java.util.ArrayList<>();
        StringBuilder decisionRows = new StringBuilder("round,parent_length,root,a,b,candidates,reexpand,"
                + "reexpand_reads_counted,reexpand_projected_children,read_candidates_counted,reads_taken,"
                + "reexpand_reads_counted_before_taken,path_ns,path_unchanged_reads,path_touched_reads,phase_projection_ns,"
                + "phase_bounds_ns,phase_collect_ns,phase_candidates_ns,phase_subtrees_ns,candidates_collected,nodes_created\n");

        SplitReplay replay = new SplitReplay(dir);
        SequenceDatabase db = replay.current();
        System.out.printf("split=%s increments=%d k=%d k'=%d maxReg=%d config=[%s] options=[%s]%n",
                dir.getFileName(), replay.increments(), k, kPrime, maxReg, config, options);
        FastIncrementalMiner miner = new FastIncrementalMiner(db, k, maxReg, kPrime, config, options);
        if (measure) {
            miner.setTwoPathMeasurement(true);
            miner.setSelectorLog(decisions);
        }
        int rounds = 0;
        int trueDrops = 0;
        long reexpanded = 0;
        long discovered = 0;
        double previous = Double.NEGATIVE_INFINITY;
        for (int round = 0; ; round++) {
            if (round > 0) {
                db = replay.advance();
                miner.update(db);
            }
            MiningResult scratch = new FastTopKMiner(db, k, maxReg, FastCoreConfig.baseline()).mineFull();
            List<String> expected = ranked(scratch.getTopK());
            List<String> actual = ranked(miner.topK());
            IncrementalStatistics st = miner.statistics();
            boolean drop = scratch.getThetaFinal() < previous;
            System.out.printf("round=%d sequences=%d theta=%d match=%s trueDrop=%s floorBelowPrevious=%s reexpanded=%d "
                            + "resetWithoutRecord=%d discovered=%d touched=%d untouched=%d ldbVisits=%d ndbVisits=%d stepAVisits=%d tree=%d "
                            + "records=%d strategy2=%s strategy2Candidates=%d selectorReexpand=%d selectorPerCandidate=%d "
                            + "selectorA=%d selectorB=%d%n",
                    round, db.size(), (long) scratch.getThetaFinal(), expected.equals(actual), drop, st.thresholdDrop(),
                    st.reexpandedParents(), st.resetParentsWithoutRecord(), st.discoveredInStepC(), st.refreshedTouched(), st.refreshedUntouched(),
                    st.ldbSequenceVisits(), st.ndbSequenceVisits(), st.stepAVisits(), st.treeSize(), st.records(), st.strategy2Active() ? "on" : "off",
                    st.strategy2Candidates(), st.selectorReexpand(), st.selectorPerCandidate(), st.selectorA(), st.selectorB());
            for (FastIncrementalMiner.SelectorDecision d : decisions) {
                decisionRows.append(d.round).append(',').append(d.parent.length()).append(',').append(d.root).append(',')
                        .append(d.a).append(',').append(d.b).append(',').append(d.items.length).append(',')
                        .append(d.reexpand).append(',').append(d.reexpandReadsCounted).append(',')
                        .append(d.reexpandProjectedChildren).append(',').append(d.readCandidatesCounted).append(',')
                        .append(d.readsTaken).append(',').append(d.reexpandReadsCountedBeforeTaken).append(',')
                        .append(d.pathNs).append(',').append(d.pathUnchangedReads).append(',').append(d.pathTouchedReads);
                for (int ph = 0; ph < 5; ph++) {
                    decisionRows.append(',').append(d.phaseNs == null ? -1 : d.phaseNs[ph]);
                }
                decisionRows.append(',').append(d.candidatesCollected).append(',').append(d.nodesCreated).append('\n');
            }
            decisions.clear();
            if (!expected.equals(actual)) {
                System.out.println("MISMATCH at round " + round + " of " + dir + " with k=" + k + " k'=" + kPrime
                        + " maxReg=" + maxReg + " optionMask=" + mask + " config=" + config);
                System.out.println("  from scratch: " + expected);
                System.out.println("  incremental:  " + actual);
                System.exit(1);
            }
            rounds++;
            if (round > 0) {
                trueDrops += drop ? 1 : 0;
                reexpanded += st.reexpandedParents();
                discovered += st.discoveredInStepC();
            }
            previous = scratch.getThetaFinal();
            if (!replay.hasNext()) {
                break;
            }
        }
        System.out.printf("summary: roundsCompared=%d mismatches=0 roundsWithTrueDrop=%d reexpandedParents=%d discoveredInStepC=%d%n",
                rounds, trueDrops, reexpanded, discovered);
        if (measure) {
            String into = System.getenv("RUN_RECORD_DIR");
            if (into == null) {
                throw new IllegalStateException("measure needs RUN_RECORD_DIR: run through tools/run_and_record.py");
            }
            java.nio.file.Files.writeString(Paths.get(into, "selector-decisions.csv"), decisionRows.toString());
            System.out.println("selector decisions written: " + (decisionRows.toString().split("\n").length - 1));
        }
        if (trueDrops == 0 || reexpanded == 0) {
            System.out.println("NOT EXERCISED: no true threshold drop or no re-expansion in this run");
            System.exit(3);
        }
    }
}

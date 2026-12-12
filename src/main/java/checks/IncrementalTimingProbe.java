// SPDX-License-Identifier: MIT
package checks;

import irhuspminer.fastcore.FastCoreConfig;
import irhuspminer.fastcore.FastIncrementalMiner;
import irhuspminer.fastcore.FastTopKMiner;
import irhuspminer.fastcore.IncrementalStatistics;
import preprocessing.model.SequenceDatabase;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;

/**
 * A PROBE, not an experiment: on whatever machine it runs, replays a split
 * and times, round by round and in the same process, the incremental update
 * and the fast core mining the grown database from scratch, and checks the
 * two report the same top-k. Its numbers only say the order of magnitude;
 * they are not to be quoted as performance results, which come from the
 * measurement machine with the experiment runner.
 *
 * Usage: IncrementalTimingProbe SPLIT_DIRECTORY k maxReg [full|peu|baseline]
 * full: co-occurrence, look-ahead bound, regularity pruning (default); peu: the same with the PEU bound;
 * baseline: the PEU bound without co-occurrence values, which the update then does not maintain.
 */
public final class IncrementalTimingProbe {

    private IncrementalTimingProbe() {
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 3 && args.length != 4) {
            System.err.println("usage: IncrementalTimingProbe SPLIT_DIRECTORY k maxReg [full|peu|baseline]");
            System.exit(2);
        }
        Path dir = Paths.get(args[0]);
        int k = Integer.parseInt(args[1]);
        long maxReg = Long.parseLong(args[2]);
        String name = args.length == 4 ? args[3] : "full";
        FastCoreConfig config = name.equals("peu") ? new FastCoreConfig(true, FastCoreConfig.Bound.PEU, true)
                : name.equals("baseline") ? FastCoreConfig.baseline() : FastCoreConfig.full();
        SplitReplay replay = new SplitReplay(dir);
        SequenceDatabase db = replay.current();
        System.out.printf("PROBE split=%s increments=%d k=%d maxReg=%d config=[%s] java=%s%n", dir.getFileName(),
                replay.increments(), k, maxReg, config, System.getProperty("java.version"));
        long t0 = System.nanoTime();
        FastIncrementalMiner miner = new FastIncrementalMiner(db, k, maxReg, k, config, FastIncrementalMiner.Options.all());
        long first = System.nanoTime() - t0;
        System.out.printf("round=0 sequences=%d firstRoundMs=%.1f%n", db.size(), first / 1e6);
        double totalUpdate = 0;
        double totalScratch = 0;
        int mismatches = 0;
        int round = 0;
        while (replay.hasNext()) {
            round++;
            db = replay.advance();
            long a = System.nanoTime();
            miner.update(db);
            long b = System.nanoTime();
            List<String> scratch = IncrementalAgainstScratch.ranked(new FastTopKMiner(db, k, maxReg, config).mine());
            long c = System.nanoTime();
            boolean match = scratch.equals(IncrementalAgainstScratch.ranked(miner.topK()));
            mismatches += match ? 0 : 1;
            IncrementalStatistics st = miner.statistics();
            totalUpdate += (b - a) / 1e6;
            totalScratch += (c - b) / 1e6;
            System.out.printf("round=%d sequences=%d touched=%d updateMs=%.1f scratchMs=%.1f match=%s ldbVisits=%d ndbVisits=%d%n",
                    round, db.size(), st.ldbSequences(), (b - a) / 1e6, (c - b) / 1e6, match, st.ldbSequenceVisits(),
                    st.ndbSequenceVisits());
        }
        System.out.printf("PROBE summary: rounds=%d mismatches=%d updateMsTotal=%.1f scratchMsTotal=%.1f%n", round,
                mismatches, totalUpdate, totalScratch);
        System.out.println("footprint after the last round: " + miner.footprint());
        Runtime rt = Runtime.getRuntime();
        System.gc();
        System.out.printf("PROBE heap in use after a collection: %.1f MB of %.1f MB maximum%n",
                (rt.totalMemory() - rt.freeMemory()) / 1e6, rt.maxMemory() / 1e6);
        if (mismatches > 0) {
            System.exit(1);
        }
    }
}

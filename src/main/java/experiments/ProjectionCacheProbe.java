// SPDX-License-Identifier: MIT
package experiments;

import irhuspminer.fastcore.FastIncrementalMiner;
import irhuspminer.fastcore.IncrementalStatistics;
import preprocessing.model.SequenceDatabase;

import java.io.IOException;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;

/**
 * The projection cache on a real chain, by counters: the drop-aware update with and without it, side by side, with
 * every reused projection rebuilt in full and compared (check mode). Per round: the top-k, tree size, records,
 * expansions and selector choices must be equal; the reads of the cached run must be those of the plain run less
 * exactly the reads it reports as saved. One row per round with the reads of both, the reads saved, the rows reused
 * and the projections compared. Exits 1 at the first violation.
 *
 * <p>Usage: ProjectionCacheProbe SPLIT_DIR DATASET K RHO CSV_NAME (written into RUN_RECORD_DIR).
 */
public final class ProjectionCacheProbe {

    private ProjectionCacheProbe() {
    }

    static long reads(IncrementalStatistics st) {
        return st.ldbSequenceVisits() + st.ndbSequenceVisits();
    }

    public static void main(String[] args) throws IOException {
        if (args.length != 5) {
            System.err.println("usage: ProjectionCacheProbe SPLIT_DIR DATASET K RHO CSV_NAME");
            System.exit(2);
        }
        String dir = System.getenv("RUN_RECORD_DIR");
        if (dir == null || dir.isEmpty()) {
            System.err.println("RUN_RECORD_DIR is not set; run through tools/run_and_record.py");
            System.exit(2);
        }
        int k = Integer.parseInt(args[2]);
        long rho = Long.parseLong(args[3]);
        BatchSource source = BatchSource.preload(Paths.get(args[0]));
        SequenceDatabase db = source.restart();
        FastIncrementalMiner plain = ThresholdDropAnatomy.miner(Arm.T3, db, k, rho);
        FastIncrementalMiner cached = ThresholdDropAnatomy.miner(Arm.T3, db, k, rho);
        cached.setProjectionCache(true);
        cached.setProjectionCacheCheck(true);
        long readsPlain = 0, readsCached = 0, saved = 0, checks = 0;
        try (PrintWriter w = new PrintWriter(Files.newBufferedWriter(Paths.get(dir).resolve(args[4]), StandardCharsets.UTF_8))) {
            w.println("dataset,k,rho,round,reads_plain,reads_cached,reads_saved,rows_reused,projections_compared,"
                    + "reexpanded_parents");
            for (int r = 1; r <= source.increments(); r++) {
                db = source.next();
                plain.update(db);
                cached.update(db);
                IncrementalStatistics a = plain.statistics();
                IncrementalStatistics b = cached.statistics();
                String where = args[1] + " round " + r;
                check(ThresholdDropAnatomy.ranked(plain.result()).equals(ThresholdDropAnatomy.ranked(cached.result())),
                        where + ": top-k");
                check(a.treeSize() == b.treeSize() && a.records() == b.records(), where + ": tree or records");
                check(a.expandedNodes() == b.expandedNodes() && a.selectorReexpand() == b.selectorReexpand(),
                        where + ": expansions or selector choices");
                check(reads(a) - reads(b) == b.projectionReadsSaved(), where + ": reads saved");
                readsPlain += reads(a);
                readsCached += reads(b);
                saved += b.projectionReadsSaved();
                checks += b.projectionCacheChecks();
                w.println(String.join(",", args[1], Integer.toString(k), Long.toString(rho), Integer.toString(r),
                        Long.toString(reads(a)), Long.toString(reads(b)), Long.toString(b.projectionReadsSaved()),
                        Long.toString(b.projectionRowsReused()), Long.toString(b.projectionCacheChecks()),
                        Long.toString(b.reexpandedParents())));
            }
        }
        System.out.printf("dataset=%s k=%d rho=%d rounds=%d readsPlain=%d readsCached=%d readsSaved=%d "
                + "projectionsComparedWithARebuild=%d%n", args[1], k, rho, source.increments(), readsPlain, readsCached,
                saved, checks);
    }

    private static void check(boolean ok, String what) {
        if (!ok) {
            System.err.println("VIOLATION: " + what);
            System.exit(1);
        }
    }
}

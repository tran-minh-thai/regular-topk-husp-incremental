// SPDX-License-Identifier: MIT
package experiments;

import irhuspminer.fastcore.FastIncrementalMiner;
import preprocessing.model.SequenceDatabase;

import java.io.IOException;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;

/**
 * How loose the pruned-branch records are, round by round, on a real chain: one row per record after each round, with
 * its value, its exact cover (FastIncrementalMiner.recordDiagnostics), the round's pruning threshold, the rounds since
 * the node's last expansion, and whether the round was mined from scratch. Counts only, so the file does not depend
 * on the machine. LAST_ROUND bounds the rounds diagnosed, the dry computation of every cover being costly.
 *
 * <p>Usage: RecordLoosenessProbe SPLIT_DIR DATASET K RHO ARM LAST_ROUND CSV_NAME (written into RUN_RECORD_DIR); ARM is
 * T3, T3-round-choice, T3-regular-records or T3-irregular-memo.
 */
public final class RecordLoosenessProbe {

    private RecordLoosenessProbe() {
    }

    public static void main(String[] args) throws IOException {
        if (args.length != 7) {
            System.err.println("usage: RecordLoosenessProbe SPLIT_DIR DATASET K RHO ARM LAST_ROUND CSV_NAME");
            System.exit(2);
        }
        String dir = System.getenv("RUN_RECORD_DIR");
        if (dir == null || dir.isEmpty()) {
            System.err.println("RUN_RECORD_DIR is not set; run through tools/run_and_record.py");
            System.exit(2);
        }
        int k = Integer.parseInt(args[2]);
        long rho = Long.parseLong(args[3]);
        Arm arm = Arm.byLabel(args[4]);
        if (arm != Arm.T3 && arm != Arm.T3_ROUND_CHOICE && arm != Arm.T3_REGULAR_RECORDS && arm != Arm.T3_IRREGULAR_MEMO) {
            System.err.println("arm must be T3, T3-round-choice, T3-regular-records or T3-irregular-memo");
            System.exit(2);
        }
        int lastRound = Integer.parseInt(args[5]);
        BatchSource source = BatchSource.preload(Paths.get(args[0]));
        SequenceDatabase db = source.restart();
        FastIncrementalMiner miner = ThresholdDropAnatomy.miner(arm, db, k, rho);
        if (arm == Arm.T3_ROUND_CHOICE) {
            miner.setRemineWhenUpdateDearer(Arm.ROUND_CHOICE_KAPPA);
        }
        if (arm == Arm.T3_REGULAR_RECORDS) {
            miner.setRegularRecordsOnly(true);
        }
        if (arm == Arm.T3_IRREGULAR_MEMO) {
            miner.setIrregularMemo(true);
        }
        long rows = 0;
        try (PrintWriter w = new PrintWriter(Files.newBufferedWriter(Paths.get(dir).resolve(args[6]), StandardCharsets.UTF_8))) {
            w.println("dataset,k,rho,arm,round,mined_from_scratch,reexpanded_parents,pruning_threshold,parent_length,"
                    + "value,exact_cover,rounds_since_expanded");
            for (int r = 1; r <= Math.min(lastRound, source.increments()); r++) {
                db = source.next();
                miner.update(db);
                double theta = miner.result().getPruningThreshold();
                String head = String.join(",", args[1], Integer.toString(k), Long.toString(rho), arm.label, Integer.toString(r),
                        miner.statistics().remined() ? "yes" : "no", Long.toString(miner.statistics().reexpandedParents()),
                        ThresholdDropAnatomy.fmt(theta));
                for (FastIncrementalMiner.RecordDiagnostic d : miner.recordDiagnostics()) {
                    w.println(head + "," + d.parent.length() + "," + d.value + "," + d.exactCover + "," + d.roundsSinceExpanded);
                    rows++;
                }
            }
        }
        System.out.printf("dataset=%s k=%d rho=%d arm=%s rounds=%d rows=%d%n", args[1], k, rho, arm.label,
                Math.min(lastRound, source.increments()), rows);
    }
}

// SPDX-License-Identifier: MIT
package experiments;

import irhuspminer.fastcore.FastIncrementalMiner;
import irhuspminer.fastcore.IncrementalStatistics;
import preprocessing.model.SequenceDatabase;

import java.io.IOException;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;

/**
 * How often the certificate of the miner ({@link FastIncrementalMiner#certifiesExactTopK()}) holds for the update
 * keeping the previous threshold, and what the exact method built on it costs.
 *
 * <p>Over one chain the probe runs side by side: the drop-aware update (arm T3, the reference: exact), the update
 * keeping the previous threshold (arm T2a), and that update checked by the certificate and mined again from scratch
 * where the certificate fails (arm T2a-certified). One row per round r >= 1: the exact k-th utility and whether it
 * fell; for T2a, whether its top-k equals the exact one, whether the certificate holds, its largest record and its
 * k-th utility; for T2a-certified, whether it mined the round again, whether its top-k equals the exact one, and its
 * sequence reads next to those of T3. Counts only, so the file does not depend on the machine.
 *
 * <p>A fourth miner runs the repair of uncertified rounds (arm T2a-repaired): per round, the parents it re-expanded,
 * whether the certificate holds after the repair (the theorem says always), whether it had to mine again (top-k
 * short of k patterns), whether its top-k is exact, and its reads.
 *
 * <p>The probe exits with status 1 if a round is certified and wrong, if T2a-certified or T2a-repaired is wrong,
 * or if a repair leaves the certificate failing.
 *
 * <p>Usage: PreviousThresholdCertificate SPLIT_DIR DATASET K RHO CSV_NAME (written into RUN_RECORD_DIR).
 */
public final class PreviousThresholdCertificate {

    static final String HEADER = "dataset,k,rho,round,theta_exact,threshold_fell,t2a_topk_equal,t2a_certified,"
            + "t2a_largest_record,t2a_kth_utility,certified_arm_mined_again,certified_arm_topk_equal,"
            + "certified_arm_reads,t3_reads,repaired_arm_parents,repaired_arm_certified_after,repaired_arm_mined_again,"
            + "repaired_arm_topk_equal,repaired_arm_reads";

    private PreviousThresholdCertificate() {
    }

    /** One round of one chain. */
    static final class Row {
        String dataset;
        int k;
        long rho;
        int round;
        double thetaExact;
        boolean thresholdFell;
        boolean t2aEqual;
        boolean t2aCertified;
        long t2aLargestRecord;
        double t2aKth;
        boolean minedAgain;
        boolean certifiedArmEqual;
        long certifiedArmReads;
        long t3Reads;
        long repairedParents;
        boolean repairedCertifiedAfter;
        boolean repairedMinedAgain;
        boolean repairedEqual;
        long repairedReads;

        String csv() {
            return String.join(",", dataset, Integer.toString(k), Long.toString(rho), Integer.toString(round),
                    ThresholdDropAnatomy.fmt(thetaExact), yes(thresholdFell), yes(t2aEqual), yes(t2aCertified),
                    Long.toString(t2aLargestRecord), ThresholdDropAnatomy.fmt(t2aKth), yes(minedAgain),
                    yes(certifiedArmEqual), Long.toString(certifiedArmReads), Long.toString(t3Reads),
                    Long.toString(repairedParents), yes(repairedCertifiedAfter), yes(repairedMinedAgain),
                    yes(repairedEqual), Long.toString(repairedReads));
        }
    }

    static String yes(boolean b) {
        return b ? "yes" : "no";
    }

    static long reads(IncrementalStatistics st) {
        return st.ldbSequenceVisits() + st.ndbSequenceVisits();
    }

    static List<Row> rounds(BatchSource source, String dataset, int k, long rho) {
        List<Row> rows = new ArrayList<>();
        SequenceDatabase db = source.restart();
        FastIncrementalMiner exact = ThresholdDropAnatomy.miner(Arm.T3, db, k, rho);
        FastIncrementalMiner t2a = ThresholdDropAnatomy.miner(Arm.T2A, db, k, rho);
        FastIncrementalMiner certified = ThresholdDropAnatomy.miner(Arm.T2A_CERTIFIED, db, k, rho);
        FastIncrementalMiner repaired = ThresholdDropAnatomy.miner(Arm.T2A_REPAIRED, db, k, rho);
        for (int r = 1; r <= source.increments(); r++) {
            double thetaBefore = exact.result().getThetaFinal();
            int sizeBefore = exact.result().getTopK().size();
            db = source.next();
            exact.update(db);
            t2a.update(db);
            certified.update(db);
            repaired.update(db);
            List<String> reference = ThresholdDropAnatomy.ranked(exact.result());
            Row row = new Row();
            row.dataset = dataset;
            row.k = k;
            row.rho = rho;
            row.round = r;
            row.thetaExact = exact.result().getThetaFinal();
            row.thresholdFell = sizeBefore == k && exact.result().getTopK().size() == k && row.thetaExact < thetaBefore;
            row.t2aEqual = reference.equals(ThresholdDropAnatomy.ranked(t2a.result()));
            row.t2aCertified = t2a.certifiesExactTopK();
            row.t2aLargestRecord = t2a.largestRecord();
            var top = t2a.result().getTopK();
            row.t2aKth = top.size() == k ? top.get(k - 1).getUSD() : Double.NaN;
            row.minedAgain = certified.statistics().certificateFailed();
            row.certifiedArmEqual = reference.equals(ThresholdDropAnatomy.ranked(certified.result()));
            row.certifiedArmReads = reads(certified.statistics());
            row.t3Reads = reads(exact.statistics());
            IncrementalStatistics rs = repaired.statistics();
            row.repairedParents = rs.repairedParents();
            row.repairedCertifiedAfter = rs.repairedParents() == 0 || rs.certifiedAfterRepair();
            row.repairedMinedAgain = rs.certificateFailed();
            row.repairedEqual = reference.equals(ThresholdDropAnatomy.ranked(repaired.result()));
            row.repairedReads = reads(rs);
            rows.add(row);
        }
        return rows;
    }

    public static void main(String[] args) throws IOException {
        if (args.length != 5) {
            System.err.println("usage: PreviousThresholdCertificate SPLIT_DIR DATASET K RHO CSV_NAME");
            System.exit(2);
        }
        String dir = System.getenv("RUN_RECORD_DIR");
        if (dir == null || dir.isEmpty()) {
            System.err.println("RUN_RECORD_DIR is not set; run through tools/run_and_record.py");
            System.exit(2);
        }
        int k = Integer.parseInt(args[2]);
        long rho = Long.parseLong(args[3]);
        List<Row> rows = rounds(BatchSource.preload(Paths.get(args[0])), args[1], k, rho);
        Path out = Paths.get(dir).resolve(args[4]);
        try (PrintWriter w = new PrintWriter(Files.newBufferedWriter(out, StandardCharsets.UTF_8))) {
            w.println(HEADER);
            rows.forEach(row -> w.println(row.csv()));
        }
        long fell = rows.stream().filter(x -> x.thresholdFell).count();
        long certified = rows.stream().filter(x -> x.t2aCertified).count();
        long certifiedFell = rows.stream().filter(x -> x.t2aCertified && x.thresholdFell).count();
        long t2aWrong = rows.stream().filter(x -> !x.t2aEqual).count();
        long certifiedWrong = rows.stream().filter(x -> x.t2aCertified && !x.t2aEqual).count();
        long minedAgain = rows.stream().filter(x -> x.minedAgain).count();
        long armWrong = rows.stream().filter(x -> !x.certifiedArmEqual).count();
        long armReads = rows.stream().mapToLong(x -> x.certifiedArmReads).sum();
        long t3Reads = rows.stream().mapToLong(x -> x.t3Reads).sum();
        long repairedRounds = rows.stream().filter(x -> x.repairedParents > 0).count();
        long repairedParents = rows.stream().mapToLong(x -> x.repairedParents).sum();
        long repairedNotCertified = rows.stream().filter(x -> !x.repairedCertifiedAfter).count();
        long repairedMinedAgain = rows.stream().filter(x -> x.repairedMinedAgain).count();
        long repairedWrong = rows.stream().filter(x -> !x.repairedEqual).count();
        long repairedReads = rows.stream().mapToLong(x -> x.repairedReads).sum();
        System.out.printf("dataset=%s k=%d rho=%d rounds=%d thresholdFell=%d t2aWrong=%d t2aCertified=%d "
                        + "t2aCertifiedWhereThresholdFell=%d t2aCertifiedAndWrong=%d certifiedArmMinedAgain=%d "
                        + "certifiedArmWrong=%d certifiedArmReads=%d t3Reads=%d repairedRounds=%d repairedParents=%d "
                        + "repairedNotCertifiedAfter=%d repairedMinedAgain=%d repairedWrong=%d repairedReads=%d%n",
                args[1], k, rho, rows.size(), fell, t2aWrong, certified, certifiedFell, certifiedWrong, minedAgain,
                armWrong, armReads, t3Reads, repairedRounds, repairedParents, repairedNotCertified, repairedMinedAgain,
                repairedWrong, repairedReads);
        if (certifiedWrong != 0 || armWrong != 0 || repairedWrong != 0 || repairedNotCertified != 0) {
            System.err.println("the certificate held in a round where the top-k was wrong");
            System.exit(1);
        }
    }
}

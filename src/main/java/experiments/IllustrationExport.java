// SPDX-License-Identifier: MIT
package experiments;

import irhuspminer.CandidateNode;
import irhuspminer.MiningResult;
import irhuspminer.fastcore.FastCoreConfig;
import irhuspminer.fastcore.FastIncrementalMiner;
import irhuspminer.fastcore.FastTopKMiner;
import irhuspminer.regularity.OccurrenceIndex;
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
 * The top-k patterns of the final method over one chain, written for illustration: every round's top-k, the rounds
 * where the k-th utility falls, and a static top-k with the regularity constraint switched off on the last database.
 *
 * <p>The method is the arm of the final campaign (T3-irregular-memo-gated). In every round its ranked top-k is
 * compared with a static miner run from scratch on the same database (arm T1), and the run exits 1 on the first
 * round where they differ. The ranked lists use the campaign's "pattern=utility" form and digest, so a round can
 * also be compared with the campaign's own record of the same cell.
 *
 * <p>Occurrence lists are written only where they are used: in the last round, and in both rounds around every fall
 * of the k-th utility. The static run without the constraint uses maxReg = n + 1, which every pattern occurring in
 * the database satisfies; when it exceeds the time limit or the heap, it is run again with FALLBACK_RHO and the file
 * says so.
 *
 * <p>Usage: IllustrationExport SPLIT_DIR DATASET K RHO FALLBACK_RHO LIMIT_SECONDS JSON_NAME (written into
 * RUN_RECORD_DIR). Counts and patterns only, so the file does not depend on the machine.
 */
public final class IllustrationExport {

    private IllustrationExport() {
    }

    /** One pattern of a ranked top-k. */
    static final class Entry {
        final String pattern;
        final long utility;
        final int[] occ;
        final String json;

        Entry(CandidateNode n) {
            pattern = n.getPattern().toString();
            utility = (long) n.getUSD();
            occ = positions(n.getRegularity().occurrences());
            json = itemsetsJson(n);
        }
    }

    static int[] positions(OccurrenceIndex index) {
        int[] out = new int[index.size()];
        if (out.length == 0) {
            return out;
        }
        int i = 0;
        Integer p = index.first();
        while (p != null) {
            out[i++] = p;
            p = index.higher(p);
        }
        return out;
    }

    static String itemsetsJson(CandidateNode n) {
        StringBuilder sb = new StringBuilder("[");
        List<List<Integer>> sets = n.getPattern().itemsets();
        for (int i = 0; i < sets.size(); i++) {
            sb.append(i == 0 ? "" : ",").append('[');
            List<Integer> s = sets.get(i);
            for (int j = 0; j < s.size(); j++) {
                sb.append(j == 0 ? "" : ",").append(s.get(j));
            }
            sb.append(']');
        }
        return sb.append(']').toString();
    }

    static List<Entry> entries(List<CandidateNode> topK) {
        List<Entry> out = new ArrayList<>();
        for (CandidateNode n : topK) {
            out.add(new Entry(n));
        }
        return out;
    }

    static List<String> ranked(List<Entry> es) {
        List<String> out = new ArrayList<>();
        for (Entry e : es) {
            out.add(e.pattern + "=" + e.utility);
        }
        return out;
    }

    static long theta(List<Entry> es, int k) {
        return es.size() == k ? es.get(k - 1).utility : 0L;
    }

    static String topKJson(List<Entry> es, boolean withOcc) {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < es.size(); i++) {
            Entry e = es.get(i);
            sb.append(i == 0 ? "" : ",").append("{\"rank\":").append(i + 1).append(",\"pattern\":").append(e.json)
                    .append(",\"utility\":").append(e.utility).append(",\"sequences\":").append(e.occ.length);
            if (e.occ.length > 0) {
                sb.append(",\"first\":").append(e.occ[0]).append(",\"last\":").append(e.occ[e.occ.length - 1]);
            }
            if (withOcc) {
                sb.append(",\"occ\":[");
                for (int j = 0; j < e.occ.length; j++) {
                    sb.append(j == 0 ? "" : ",").append(e.occ[j]);
                }
                sb.append(']');
            }
            sb.append('}');
        }
        return sb.append(']').toString();
    }

    /** One finished round, kept until the next round decides whether its occurrence lists are written. */
    static final class Round {
        int round;
        int sequences;
        int batchFirst;
        int batchLast;
        List<Entry> topK;
        String digest;
        String referenceDigest;
        boolean withOcc;

        String json(int k) {
            return "{\"round\":" + round + ",\"n\":" + sequences + ",\"batch_first\":" + batchFirst
                    + ",\"batch_last\":" + batchLast + ",\"theta_k\":" + theta(topK, k) + ",\"topk_digest\":\""
                    + digest + "\",\"reference_digest\":\"" + referenceDigest + "\",\"topk\":"
                    + topKJson(topK, withOcc) + "}";
        }
    }

    public static void main(String[] args) throws IOException {
        if (args.length != 7) {
            System.err.println("usage: IllustrationExport SPLIT_DIR DATASET K RHO FALLBACK_RHO LIMIT_SECONDS JSON_NAME");
            System.exit(2);
        }
        String dir = System.getenv("RUN_RECORD_DIR");
        if (dir == null || dir.isEmpty()) {
            System.err.println("RUN_RECORD_DIR is not set; run through tools/run_and_record.py");
            System.exit(2);
        }
        String dataset = args[1];
        int k = Integer.parseInt(args[2]);
        long rho = Long.parseLong(args[3]);
        long fallbackRho = Long.parseLong(args[4]);
        long limitSeconds = Long.parseLong(args[5]);
        Arm method = Arm.T3_IRREGULAR_MEMO_GATED;
        BatchSource source = BatchSource.preload(Paths.get(args[0]));

        List<Round> rounds = new ArrayList<>();
        FastIncrementalMiner miner = null;
        SequenceDatabase db = null;
        int drops = 0;
        for (int r = 0; r <= source.increments(); r++) {
            int before = db == null ? 0 : db.size();
            db = r == 0 ? source.restart() : source.next();
            if (r == 0) {
                miner = new FastIncrementalMiner(db, k, rho, method.kPrime(k), method.config, method.options,
                        method.update, 0L, 0L);
                miner.setIrregularMemoGated(method.gatedMemo);
            } else {
                miner.update(db);
            }
            Round now = new Round();
            now.round = r;
            now.sequences = db.size();
            now.batchFirst = before + 1;
            now.batchLast = db.size();
            now.topK = entries(miner.topK());
            now.digest = ExperimentRunner.digest(ranked(now.topK));
            MiningResult reference = new FastTopKMiner(db, k, rho, Arm.T1.kPrime(k), Arm.T1.config).mineFull();
            List<Entry> ref = entries(reference.getTopK());
            now.referenceDigest = ExperimentRunner.digest(ranked(ref));
            if (!ranked(now.topK).equals(ranked(ref))) {
                System.err.println("MISMATCH: round " + r + " of " + dataset + " differs from the static miner");
                System.exit(1);
            }
            if (r > 0) {
                Round previous = rounds.get(r - 1);
                if (theta(now.topK, k) < theta(previous.topK, k)) {
                    drops++;
                    previous.withOcc = true;
                    now.withOcc = true;
                }
            }
            rounds.add(now);
        }
        rounds.get(rounds.size() - 1).withOcc = true;

        int n = db.size();
        String status = "OK";
        long rhoUsed = n + 1L;
        List<Entry> free;
        try {
            free = entries(new FastTopKMiner(db, k, rhoUsed, Arm.T1.kPrime(k), Arm.T1.config)
                    .mineFull(System.nanoTime() + limitSeconds * 1_000_000_000L).getTopK());
        } catch (FastTopKMiner.TimeLimitExceeded | OutOfMemoryError e) {
            status = e instanceof OutOfMemoryError ? "OOM_AT_N_PLUS_1" : "TIME_LIMIT_AT_N_PLUS_1";
            rhoUsed = fallbackRho;
            free = entries(new FastTopKMiner(db, k, rhoUsed, Arm.T1.kPrime(k), Arm.T1.config).mineFull()
                    .getTopK());
        }

        Path out = Paths.get(dir).resolve(args[6]);
        try (PrintWriter w = new PrintWriter(Files.newBufferedWriter(out, StandardCharsets.UTF_8))) {
            w.print("{\"dataset\":\"" + dataset + "\",\"arm\":\"" + method.label + "\",\"k\":" + k + ",\"rho\":" + rho
                    + ",\"increments\":" + source.increments() + ",\"rounds_compared\":" + rounds.size()
                    + ",\"rounds_differing\":0,\"rounds\":[");
            for (int i = 0; i < rounds.size(); i++) {
                w.print((i == 0 ? "" : ",") + rounds.get(i).json(k));
            }
            w.print("],\"without_regularity\":{\"status\":\"" + status + "\",\"rho_used\":" + rhoUsed + ",\"n\":" + n
                    + ",\"limit_seconds\":" + limitSeconds + ",\"topk\":" + topKJson(free, true) + "}}");
            w.println();
        }
        System.out.printf("dataset=%s k=%d rho=%d rounds=%d differing=0 thresholdFalls=%d withoutRegularity=%s "
                + "rhoUsed=%d%n", dataset, k, rho, rounds.size(), drops, status, rhoUsed);
    }
}

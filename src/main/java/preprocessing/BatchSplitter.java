// SPDX-License-Identifier: MIT
package preprocessing;

import preprocessing.io.TransactionRecord;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Splits a time-ordered transaction list into an initial batch plus growth
 * batches, so that a growing database can be simulated from a static dataset.
 *
 * Two ways to split:
 *  - splitByPercentages: by SHARE OF TRANSACTIONS, for example five equal
 *    batches, or uneven shares when the question is how batch size affects
 *    the result.
 *  - splitByBoundaries: by EXPLICIT TIME BOUNDARIES, for example an initial
 *    period followed by one batch per month. The boundaries themselves are
 *    computed by the per-dataset conversion script and passed in here.
 *
 * Neither reorders transactions that share a timestamp: the sort is stable,
 * so the same input yields the same batches on every run.
 */
public final class BatchSplitter {

    private BatchSplitter() {
    }

    public static List<List<TransactionRecord>> splitByPercentages(
            List<TransactionRecord> records, double... percentages) {
        if (percentages.length == 0) {
            throw new IllegalArgumentException("at least one share is required");
        }
        double total = 0.0;
        for (double p : percentages) {
            if (p <= 0.0 || p > 1.0) {
                throw new IllegalArgumentException("a share must lie in (0,1], found " + p);
            }
            total += p;
        }
        if (Math.abs(total - 1.0) > 1e-6) {
            throw new IllegalArgumentException("the shares must sum to 1.0, found " + total);
        }

        List<TransactionRecord> sorted = sortedByTimestampStable(records);
        int n = sorted.size();

        List<List<TransactionRecord>> batches = new ArrayList<>();
        int start = 0;
        double cumulative = 0.0;
        for (int i = 0; i < percentages.length; i++) {
            cumulative += percentages[i];
            int end = (i == percentages.length - 1) ? n : (int) Math.round(cumulative * n);
            end = Math.max(start, Math.min(end, n));
            batches.add(new ArrayList<>(sorted.subList(start, end)));
            start = end;
        }
        return batches;
    }

    /**
     * boundaries[i] is the exclusive upper time bound closing batch i; the
     * last batch takes everything remaining and needs no bound of its own.
     * The boundaries must be strictly increasing.
     */
    public static List<List<TransactionRecord>> splitByBoundaries(
            List<TransactionRecord> records, long... boundaries) {
        for (int i = 1; i < boundaries.length; i++) {
            if (boundaries[i] <= boundaries[i - 1]) {
                throw new IllegalArgumentException("boundaries must be strictly increasing: "
                        + boundaries[i - 1] + " >= " + boundaries[i]);
            }
        }

        List<TransactionRecord> sorted = sortedByTimestampStable(records);
        List<List<TransactionRecord>> batches = new ArrayList<>();
        for (int i = 0; i <= boundaries.length; i++) {
            batches.add(new ArrayList<>());
        }
        for (TransactionRecord r : sorted) {
            int batchIdx = boundaries.length;
            for (int i = 0; i < boundaries.length; i++) {
                if (r.getTimestamp() < boundaries[i]) {
                    batchIdx = i;
                    break;
                }
            }
            batches.get(batchIdx).add(r);
        }
        return batches;
    }

    private static List<TransactionRecord> sortedByTimestampStable(List<TransactionRecord> records) {
        List<TransactionRecord> copy = new ArrayList<>(records);
        copy.sort(Comparator.comparingLong(TransactionRecord::getTimestamp));
        return copy;
    }
}

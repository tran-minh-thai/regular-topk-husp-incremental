// SPDX-License-Identifier: MIT
package irhuspminer.fastcore;

/**
 * Machine-independent counts describing how a {@link FastTopKMiner} run
 * explored the search space. They are counts, not timings.
 *
 * <ul>
 *   <li>{@link #projectedNodes()}: candidates whose projected database was
 *       built;</li>
 *   <li>{@link #expandedNodes()}: nodes, the virtual root included, whose
 *       candidate extensions were generated and bounded;</li>
 *   <li>{@link #candidates()}: candidate extensions considered, before any
 *       cut;</li>
 *   <li>the cut counts, one per mechanism: {@link #cutByEucs()} (pair value
 *       below the threshold, counting every entry skipped at once),
 *       {@link #cutBySwu()}, {@link #cutByBound()}, {@link #cutByNodeCondition()}
 *       (utility plus remaining utility below the threshold, after the
 *       projection), {@link #cutByRegularity()} (during or after the
 *       projection);</li>
 *   <li>{@link #sequenceVisits()}: sequences visited while bounding the
 *       candidates of a node or building a projection;</li>
 *   <li>{@link #treeSize()}, {@link #prunedMaxEntries()}: sizes in the last
 *       result.</li>
 * </ul>
 *
 * These are not the counters of the definition-based miners
 * (irhuspminer.MinerWorkCounters): this core computes no database-wide bound
 * per pattern and scans only the sequences its projection holds, so those
 * counters have no counterpart here.
 */
public final class FastCoreStatistics {

    long projectedNodes;
    long expandedNodes;
    long candidates;
    long cutByEucs;
    long cutBySwu;
    long cutByBound;
    long cutByNodeCondition;
    long cutByRegularity;
    long sequenceVisits;
    long treeSize;
    long prunedMaxEntries;

    public long projectedNodes() {
        return projectedNodes;
    }

    public long expandedNodes() {
        return expandedNodes;
    }

    public long candidates() {
        return candidates;
    }

    public long cutByEucs() {
        return cutByEucs;
    }

    public long cutBySwu() {
        return cutBySwu;
    }

    public long cutByBound() {
        return cutByBound;
    }

    public long cutByNodeCondition() {
        return cutByNodeCondition;
    }

    public long cutByRegularity() {
        return cutByRegularity;
    }

    public long sequenceVisits() {
        return sequenceVisits;
    }

    public long treeSize() {
        return treeSize;
    }

    public long prunedMaxEntries() {
        return prunedMaxEntries;
    }

    @Override
    public String toString() {
        return "projectedNodes=" + projectedNodes + " expandedNodes=" + expandedNodes
                + " candidates=" + candidates + " cutByEucs=" + cutByEucs + " cutBySwu=" + cutBySwu
                + " cutByBound=" + cutByBound + " cutByNodeCondition=" + cutByNodeCondition
                + " cutByRegularity=" + cutByRegularity + " sequenceVisits=" + sequenceVisits
                + " treeSize=" + treeSize + " prunedMaxEntries=" + prunedMaxEntries;
    }
}

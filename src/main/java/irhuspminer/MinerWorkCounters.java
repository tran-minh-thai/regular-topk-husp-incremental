// SPDX-License-Identifier: MIT
package irhuspminer;

/**
 * Machine-independent counters describing HOW a mining round was carried
 * out, for the static and the incremental miner alike. They are counts, not
 * timings, so they are reproducible on any machine and belong with the
 * invariant results rather than with timing results.
 *
 * Definitions, each checked against a hand-worked example:
 *
 * <ul>
 *   <li>{@link #tsuEvaluations()}: database-wide tightened-bound computations,
 *       one per pattern whose bound is computed over the whole database.</li>
 *   <li>{@link #nodesExpanded()}: nodes whose one-step extensions were
 *       generated and tried, the virtual root included. A node carried over
 *       from the previous round is not counted merely for being carried over;
 *       it is counted when its extensions are generated -- as a frontier of
 *       the discovery step, or as a re-expanded parent.</li>
 *   <li>{@link #ldbSequenceScans()} and {@link #ndbSequenceScans()}: visits
 *       of one pattern to one sequence by a database-wide pass (the bound,
 *       the utility, the occurrence set) or by the test whether the update
 *       touched the pattern. A visit is counted as LDB when the sequence
 *       belongs to a customer the update extended or added, and as NDB
 *       otherwise. Static mining knows no update, so all of its visits are
 *       NDB unless it is told which customers form the update.</li>
 *   <li>{@link #reexpandedParents()}: pruned-branch entries of the previous
 *       round whose bound reached the pruning floor, so that the untracked
 *       children of their parent were generated again.</li>
 *   <li>{@link #thresholdDropRounds()}: incremental rounds whose safe floor
 *       came out below the previous round's pruning threshold.</li>
 *   <li>{@link #treeSize()} and {@link #prunedMaxEntries()}: the size of the
 *       surviving tree and of the pruned-branch map in the last result this
 *       miner produced.</li>
 * </ul>
 */
public final class MinerWorkCounters {

    private long tsuEvaluations;
    private long nodesExpanded;
    private long ldbSequenceScans;
    private long ndbSequenceScans;
    private long reexpandedParents;
    private long thresholdDropRounds;
    private long treeSize;
    private long prunedMaxEntries;

    public long tsuEvaluations() {
        return tsuEvaluations;
    }

    public long nodesExpanded() {
        return nodesExpanded;
    }

    public long ldbSequenceScans() {
        return ldbSequenceScans;
    }

    public long ndbSequenceScans() {
        return ndbSequenceScans;
    }

    public long reexpandedParents() {
        return reexpandedParents;
    }

    public long thresholdDropRounds() {
        return thresholdDropRounds;
    }

    public long treeSize() {
        return treeSize;
    }

    public long prunedMaxEntries() {
        return prunedMaxEntries;
    }

    void countTsuEvaluation() {
        tsuEvaluations++;
    }

    void countNodeExpanded() {
        nodesExpanded++;
    }

    void countSequenceScan(boolean ldb) {
        if (ldb) {
            ldbSequenceScans++;
        } else {
            ndbSequenceScans++;
        }
    }

    void countReexpandedParent() {
        reexpandedParents++;
    }

    void countThresholdDropRound() {
        thresholdDropRounds++;
    }

    void recordResult(MiningResult result) {
        treeSize = result.getSurvivingTree().size();
        prunedMaxEntries = result.getPrunedMax().size();
    }

    @Override
    public String toString() {
        return "tsuEvaluations=" + tsuEvaluations
                + " nodesExpanded=" + nodesExpanded
                + " ldbSequenceScans=" + ldbSequenceScans
                + " ndbSequenceScans=" + ndbSequenceScans
                + " reexpandedParents=" + reexpandedParents
                + " thresholdDropRounds=" + thresholdDropRounds
                + " treeSize=" + treeSize
                + " prunedMaxEntries=" + prunedMaxEntries;
    }
}

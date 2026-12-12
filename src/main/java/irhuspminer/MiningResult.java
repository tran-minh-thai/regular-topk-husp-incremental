// SPDX-License-Identifier: MIT
package irhuspminer;

import irhuspminer.utility.Pattern;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The FULL result of one mining round, static or incremental: not only the
 * top-k set, but also what the NEXT growth round needs to continue from it.
 *
 * <ul>
 *   <li>The surviving tree: every pattern that got past pruning this round,
 *       whether or not it made the top-k. It says which patterns are already
 *       being tracked, so the next round can update them instead of
 *       rebuilding them, and can skip rescanning the ones the update did not
 *       touch at all.</li>
 *   <li>The pruned-branch map: for a tracked node, or for the empty pattern
 *       standing for the virtual root, the largest tightened bound among its
 *       children that were cut on that bound. It is what lets the next round
 *       find again what was cut when the threshold falls (see below).</li>
 *   <li>The pruning threshold: the utility of the last pattern the pruning
 *       heap held, i.e. of the k'-th pattern when the miner keeps a buffer of
 *       k' &gt;= k patterns. Equal to {@link #getThetaFinal()} when k' = k.</li>
 * </ul>
 *
 * The final threshold is NOT a safe pruning floor for the next round. Under
 * append-only growth utilities only grow, but regularity does not: a top-k
 * pattern that gains no occurrence while sequences are appended after its
 * last one sees its trailing gap widen, can stop being regular, and then
 * leaves the top-k. The k-th utility falls, and patterns whose bound lies
 * between the new and the old threshold must be found again. They are
 * absent from the surviving tree, which is why the pruned-branch map exists.
 */
public final class MiningResult {

    private final List<CandidateNode> topK;
    private final double thetaFinal;
    private final double pruningThreshold;
    private final long maxReg;
    private final Map<Pattern, CandidateNode> survivingTree;
    private final Map<Pattern, Double> prunedMax;

    public MiningResult(List<CandidateNode> topK, double thetaFinal, double pruningThreshold, long maxReg,
                        Map<Pattern, CandidateNode> survivingTree, Map<Pattern, Double> prunedMax) {
        this.topK = Collections.unmodifiableList(topK);
        this.thetaFinal = thetaFinal;
        this.pruningThreshold = pruningThreshold;
        this.maxReg = maxReg;
        this.survivingTree = Collections.unmodifiableMap(survivingTree);
        this.prunedMax = Collections.unmodifiableMap(new LinkedHashMap<>(prunedMax));
    }

    public List<CandidateNode> getTopK() {
        return topK;
    }

    /** Utility of the k-th reported pattern, or zero when fewer than k patterns qualify. */
    public double getThetaFinal() {
        return thetaFinal;
    }

    /** Utility of the k'-th pattern held for pruning, or zero when fewer than k' qualify. */
    public double getPruningThreshold() {
        return pruningThreshold;
    }

    /**
     * The regularity threshold this round was mined with: a fixed number of
     * sequences, the same in every round. A later round can continue from
     * this result only with the same threshold, because children cut for
     * being irregular were not recorded; under a larger threshold some of
     * them would be regular and nothing would lead back to them.
     */
    public long getMaxReg() {
        return maxReg;
    }

    /** Every pattern that survived pruning this round, not only the top-k ones. */
    public Map<Pattern, CandidateNode> getSurvivingTree() {
        return survivingTree;
    }

    /**
     * Parent (the empty pattern for the virtual root) to the largest
     * tightened bound among its children cut on that bound. Children cut
     * because they are not regular or occur nowhere are not recorded: while
     * such a child is untouched by later updates it stays cut, and once an
     * update touches it the discovery step reaches it anyway.
     */
    public Map<Pattern, Double> getPrunedMax() {
        return prunedMax;
    }
}

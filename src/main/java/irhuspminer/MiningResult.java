package irhuspminer;

import irhuspminer.utility.Pattern;

import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * The FULL result of one mining round, static or incremental: not only the
 * top-k set, but also the surviving tree -- every pattern that got past
 * pruning this round, whether or not it made the top-k -- and the final
 * threshold reached.
 *
 * The last two are what the NEXT growth round needs:
 *
 * - the surviving tree says which patterns are already being tracked, so the
 *   next round can update them instead of rebuilding them, and can skip
 *   rescanning the ones the update did not touch at all;
 * - the final threshold is a safe starting floor for pruning in the next
 *   round, exactly rather than approximately: utilities only grow under
 *   append-only growth, so a threshold reached once cannot later drop.
 */
public final class MiningResult {

    private final List<CandidateNode> topK;
    private final double thetaFinal;
    private final Map<Pattern, CandidateNode> survivingTree;

    public MiningResult(List<CandidateNode> topK, double thetaFinal,
                         Map<Pattern, CandidateNode> survivingTree) {
        this.topK = Collections.unmodifiableList(topK);
        this.thetaFinal = thetaFinal;
        this.survivingTree = Collections.unmodifiableMap(survivingTree);
    }

    public List<CandidateNode> getTopK() {
        return topK;
    }

    public double getThetaFinal() {
        return thetaFinal;
    }

    /** Every pattern that survived pruning this round, not only the top-k ones. */
    public Map<Pattern, CandidateNode> getSurvivingTree() {
        return survivingTree;
    }
}

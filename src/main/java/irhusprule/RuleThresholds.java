// SPDX-License-Identifier: MIT
package irhusprule;

/**
 * User-configured lower bounds for displaying a rule. A threshold left at its
 * default admits everything, so a caller only has to name the bounds it cares
 * about.
 *
 * Conviction is deliberately absent: it is unbounded above and undefined in
 * one degenerate case, so it is reported but not used as an admission
 * criterion.
 */
public final class RuleThresholds {

    private double minSupport = 0.0;
    private double minConfidence = 0.0;
    private double minUtility = Double.NEGATIVE_INFINITY;
    private double minLift = Double.NEGATIVE_INFINITY;
    private double minAllConfidence = 0.0;
    private double minKulczynski = 0.0;

    public RuleThresholds minSupport(double value) {
        this.minSupport = value;
        return this;
    }

    public RuleThresholds minConfidence(double value) {
        this.minConfidence = value;
        return this;
    }

    public RuleThresholds minUtility(double value) {
        this.minUtility = value;
        return this;
    }

    public RuleThresholds minLift(double value) {
        this.minLift = value;
        return this;
    }

    public RuleThresholds minAllConfidence(double value) {
        this.minAllConfidence = value;
        return this;
    }

    public RuleThresholds minKulczynski(double value) {
        this.minKulczynski = value;
        return this;
    }

    public boolean admits(SequentialRule rule) {
        return rule.support() >= minSupport
                && rule.confidence() >= minConfidence
                && rule.utility() >= minUtility
                && rule.lift() >= minLift
                && rule.allConfidence() >= minAllConfidence
                && rule.kulczynski() >= minKulczynski;
    }

    @Override
    public String toString() {
        return "RuleThresholds{support>=" + minSupport + ", confidence>=" + minConfidence
                + ", utility>=" + minUtility + ", lift>=" + minLift
                + ", allConfidence>=" + minAllConfidence + ", kulczynski>=" + minKulczynski + "}";
    }
}

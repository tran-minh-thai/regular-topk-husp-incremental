// SPDX-License-Identifier: MIT
package irhusprule;

import irhuspminer.utility.Pattern;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * A utility-bearing sequential rule r: X =&gt; Y extracted from ONE mined
 * pattern t = &lt;X1, X2, ..., Xm&gt; (m &gt;= 2 itemsets) at a split point p,
 * 1 &lt;= p &lt; m:
 *
 * <pre>
 *   X = &lt;X1, ..., Xp&gt;        (antecedent, kept as a sub-pattern)
 *   Y = &lt;Xp+1, ..., Xm&gt;      (consequent, kept as a sub-pattern)
 * </pre>
 *
 * X and Y stay sub-patterns (an ordered list of itemsets), they are NOT
 * flattened into a single itemset. That is what lets occurrence of X and Y be
 * decided by the very same {@code SequenceUtility.occursIn} used for t, with
 * no new occurrence machinery, and it is what makes the containment
 * Occ(t) subset-of Occ(X) and Occ(t) subset-of Occ(Y) hold -- hence
 * confidence in [0,1].
 *
 * SCOPE (deliberate narrowing): a rule is deemed to occur in a sequence only
 * when X and Y occur following the itemset structure of the source pattern t,
 * i.e. the rule inherits the occurrences of t. This is narrower than the
 * "scattered occurrence" definition used by rule miners that search the rule
 * space directly; here rules are always derived from an already mined
 * top-k pattern, so support measured this way is a safe (lower) estimate.
 *
 * This object is a VALUE: it stores the four counting quantities the measures
 * are functions of -- |Occ(t)|, |Occ(X)|, |Occ(Y)|, u(t) over the database --
 * plus the database size n and the regularity of the source pattern. Every
 * measure below is then an O(1) formula over those numbers, which is exactly
 * what makes incremental maintenance cheap: maintain the counts, recompute
 * the measures for free.
 */
public final class SequentialRule {

    private final Pattern source;
    private final int splitPoint;
    private final Pattern antecedent;
    private final Pattern consequent;
    private final int occSource;
    private final int occAntecedent;
    private final int occConsequent;
    private final double utility;
    private final int databaseSize;
    private final long sourceRegularity;

    SequentialRule(Pattern source, int splitPoint, int occSource, int occAntecedent,
                   int occConsequent, double utility, int databaseSize, long sourceRegularity) {
        if (splitPoint < 1 || splitPoint >= source.itemsetCount()) {
            throw new IllegalArgumentException(
                    "split point " + splitPoint + " out of range for a pattern with "
                            + source.itemsetCount() + " itemsets");
        }
        if (occSource <= 0 || occAntecedent <= 0 || occConsequent <= 0) {
            throw new IllegalArgumentException(
                    "occurrence counts must be positive (source=" + occSource
                            + ", antecedent=" + occAntecedent + ", consequent=" + occConsequent + ")");
        }
        if (occSource > occAntecedent || occSource > occConsequent) {
            // Guards the containment property the whole measure set relies on; a violation
            // means an occurrence count was computed against the wrong database version.
            throw new IllegalStateException(
                    "containment violated: |Occ(t)|=" + occSource + " must not exceed |Occ(X)|="
                            + occAntecedent + " nor |Occ(Y)|=" + occConsequent + " for " + source);
        }
        if (databaseSize <= 0) {
            throw new IllegalArgumentException("database size must be positive");
        }
        this.source = source;
        this.splitPoint = splitPoint;
        this.antecedent = antecedentOf(source, splitPoint);
        this.consequent = consequentOf(source, splitPoint);
        this.occSource = occSource;
        this.occAntecedent = occAntecedent;
        this.occConsequent = occConsequent;
        this.utility = utility;
        this.databaseSize = databaseSize;
        this.sourceRegularity = sourceRegularity;
    }

    /** X = &lt;X1, ..., Xp&gt;, the prefix sub-pattern of t. */
    public static Pattern antecedentOf(Pattern source, int splitPoint) {
        return subPattern(source, 0, splitPoint);
    }

    /** Y = &lt;Xp+1, ..., Xm&gt;, the suffix sub-pattern of t. */
    public static Pattern consequentOf(Pattern source, int splitPoint) {
        return subPattern(source, splitPoint, source.itemsetCount());
    }

    private static Pattern subPattern(Pattern source, int fromInclusive, int toExclusive) {
        List<List<Integer>> itemsets = new ArrayList<>(
                source.itemsets().subList(fromInclusive, toExclusive));
        return new Pattern(itemsets);
    }

    public Pattern source() {
        return source;
    }

    public int splitPoint() {
        return splitPoint;
    }

    public Pattern antecedent() {
        return antecedent;
    }

    public Pattern consequent() {
        return consequent;
    }

    /** |Occ(t)| -- number of sequences the source pattern occurs in. */
    public int occSource() {
        return occSource;
    }

    /** |Occ(X)|. */
    public int occAntecedent() {
        return occAntecedent;
    }

    /** |Occ(Y)|. */
    public int occConsequent() {
        return occConsequent;
    }

    /** n = number of sequences (customers) in the database this rule was measured on. */
    public int databaseSize() {
        return databaseSize;
    }

    /** Regularity of the source pattern, carried for the explanation report. */
    public long sourceRegularity() {
        return sourceRegularity;
    }

    // ===== The three basic measures =====

    /** support(r) = |Occ(t)| / n. */
    public double support() {
        return (double) occSource / databaseSize;
    }

    /** support(X) = |Occ(X)| / n. */
    public double supportAntecedent() {
        return (double) occAntecedent / databaseSize;
    }

    /** support(Y) = |Occ(Y)| / n. */
    public double supportConsequent() {
        return (double) occConsequent / databaseSize;
    }

    /** confidence(r) = support(r) / support(X) = |Occ(t)| / |Occ(X)|, always in [0,1]. */
    public double confidence() {
        return (double) occSource / occAntecedent;
    }

    /**
     * confidence(Y =&gt; X) = |Occ(t)| / |Occ(Y)|. This is the reverse direction
     * used by all-confidence and Kulczynski only; it is not a rule of its own.
     */
    public double reverseConfidence() {
        return (double) occSource / occConsequent;
    }

    /** utility(r) = u(t) accumulated over the database. */
    public double utility() {
        return utility;
    }

    // ===== The four interestingness measures =====

    public double lift() {
        return confidence() / supportConsequent();
    }

    /**
     * conviction(r) = (1 - support(Y)) / (1 - confidence(r)).
     *
     * <p>Convention: a perfect rule (confidence exactly 1, i.e. |Occ(t)| =
     * |Occ(X)|) has a zero denominator and a positive numerator, so conviction
     * is +infinity. The doubly degenerate case -- confidence 1 AND support(Y)
     * 1 at the same time, i.e. 0/0 -- is UNDEFINED and reported as NaN rather
     * than being rounded to some convenient finite value. Both branches are
     * decided on the integer counts, not on floating point equality.
     */
    public double conviction() {
        boolean perfectConfidence = (occSource == occAntecedent);
        if (perfectConfidence) {
            boolean consequentEverywhere = (occConsequent == databaseSize);
            return consequentEverywhere ? Double.NaN : Double.POSITIVE_INFINITY;
        }
        return (1.0 - supportConsequent()) / (1.0 - confidence());
    }

    /** all-confidence = min(confidence(r), confidence(Y =&gt; X)). */
    public double allConfidence() {
        return Math.min(confidence(), reverseConfidence());
    }

    /** Kulczynski = (confidence(r) + confidence(Y =&gt; X)) / 2. */
    public double kulczynski() {
        return 0.5 * (confidence() + reverseConfidence());
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof SequentialRule)) return false;
        SequentialRule other = (SequentialRule) o;
        return splitPoint == other.splitPoint
                && occSource == other.occSource
                && occAntecedent == other.occAntecedent
                && occConsequent == other.occConsequent
                && databaseSize == other.databaseSize
                && sourceRegularity == other.sourceRegularity
                && Double.compare(utility, other.utility) == 0
                && source.equals(other.source);
    }

    @Override
    public int hashCode() {
        return Objects.hash(source, splitPoint, occSource, occAntecedent, occConsequent,
                utility, databaseSize, sourceRegularity);
    }

    @Override
    public String toString() {
        return antecedent + " => " + consequent
                + " {|Occ(t)|=" + occSource + ", |Occ(X)|=" + occAntecedent
                + ", |Occ(Y)|=" + occConsequent + ", u=" + utility + ", n=" + databaseSize + "}";
    }
}

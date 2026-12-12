// SPDX-License-Identifier: MIT
package irhuspminer;

import irhuspminer.regularity.RegularityTracker;
import irhuspminer.utility.Pattern;

/**
 * One node of the candidate tree: a pattern together with its tightened
 * bound, its database utility, and the tracker holding its occurrences and
 * regularity.
 *
 * The auxiliary per-sequence fields that the published incremental algorithm
 * uses to avoid rescanning unchanged sequences when a NEW node is discovered
 * are deliberately not carried here; see the scope note in README.md.
 */
public final class CandidateNode {

    private final Pattern pattern;
    private final double tsuSD;
    private final double uSD;
    private final RegularityTracker regularity;

    public CandidateNode(Pattern pattern, double tsuSD, double uSD, RegularityTracker regularity) {
        this.pattern = pattern;
        this.tsuSD = tsuSD;
        this.uSD = uSD;
        this.regularity = regularity;
    }

    public Pattern getPattern() {
        return pattern;
    }

    public double getTsuSD() {
        return tsuSD;
    }

    public double getUSD() {
        return uSD;
    }

    public RegularityTracker getRegularity() {
        return regularity;
    }

    @Override
    public String toString() {
        return pattern + " (u_SD=" + uSD + ", TSU_SD=" + tsuSD + ")";
    }
}

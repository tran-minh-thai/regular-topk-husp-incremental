// SPDX-License-Identifier: MIT
package irhusprule;

import irhuspminer.utility.Pattern;

import java.util.Objects;

/**
 * Identity of a rule inside a rule set: the source pattern plus the split
 * point. Two rules extracted from the same pattern at different split points
 * are different rules; the same (pattern, split point) measured on two
 * database versions is the SAME rule with updated counts, which is what makes
 * incremental maintenance addressable.
 */
public final class RuleId implements Comparable<RuleId> {

    private final Pattern source;
    private final int splitPoint;

    public RuleId(Pattern source, int splitPoint) {
        this.source = source;
        this.splitPoint = splitPoint;
    }

    public Pattern source() {
        return source;
    }

    public int splitPoint() {
        return splitPoint;
    }

    @Override
    public int compareTo(RuleId other) {
        int c = source.compareTo(other.source);
        return c != 0 ? c : Integer.compare(splitPoint, other.splitPoint);
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof RuleId)) return false;
        RuleId other = (RuleId) o;
        return splitPoint == other.splitPoint && source.equals(other.source);
    }

    @Override
    public int hashCode() {
        return Objects.hash(source, splitPoint);
    }

    @Override
    public String toString() {
        return source + "@p=" + splitPoint;
    }
}

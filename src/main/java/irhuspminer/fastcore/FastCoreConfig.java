// SPDX-License-Identifier: MIT
package irhuspminer.fastcore;

/**
 * The pruning configuration of {@link FastTopKMiner}: three independent
 * switches, as in the fixed-threshold engine this core is ported from.
 *
 * <ul>
 *   <li>{@link #useEucs}: drop an extension whose item never co-occurs with
 *       the prefix's last item under the relevant relation (same event, or a
 *       later event) in sequences worth at least the current threshold;</li>
 *   <li>{@link #bound}: the upper bound used to discard a candidate before
 *       its projection is built;</li>
 *   <li>{@link #useRegularityPruning}: drop items and cut subtrees by the
 *       anti-monotonicity of regularity.</li>
 * </ul>
 *
 * Every combination returns the same top-k set; the switches only change how
 * much is explored. That property is tested, not assumed.
 */
public final class FastCoreConfig {

    /**
     * The candidate bound. Each step restricts the look-ahead accumulation by
     * one more mechanism:
     * <ul>
     *   <li>NONE: no bound; candidates are cut only by the node condition;</li>
     *   <li>PEU: prefix utility plus the item plus everything after it;</li>
     *   <li>TSU: as PEU, but the look-ahead counts only items whose
     *       sequence-weighted utility reaches the threshold;</li>
     *   <li>LA_PEU: the look-ahead counts only promising items -- regular
     *       ones reaching the threshold, or, with EUCS, the co-occurrence
     *       neighbours of the prefix's last item.</li>
     * </ul>
     * TSU and LA_PEU depend on the threshold, so neither is ever recorded for
     * a later round: the static miner records PEU, and the incremental miner
     * records min(PEU, c) for a candidate the look-ahead cut at cut c (see
     * FastIncrementalMiner for when that value may be relied on).
     */
    public enum Bound { NONE, PEU, TSU, LA_PEU }

    public final boolean useEucs;
    public final Bound bound;
    public final boolean useRegularityPruning;

    public FastCoreConfig(boolean useEucs, Bound bound, boolean useRegularityPruning) {
        this.useEucs = useEucs;
        this.bound = bound;
        this.useRegularityPruning = useRegularityPruning;
    }

    /** The fastest configuration: EUCS, the look-ahead bound, regularity pruning. */
    public static FastCoreConfig full() {
        return new FastCoreConfig(true, Bound.LA_PEU, true);
    }

    /** The baseline of the fixed-threshold engine: PEU with regularity pruning, no EUCS. */
    public static FastCoreConfig baseline() {
        return new FastCoreConfig(false, Bound.PEU, true);
    }

    /** Whether per-item sequence-weighted utility, and the regularity item filter, are used. */
    boolean usesItemFilter() {
        return useEucs || bound == Bound.LA_PEU || bound == Bound.TSU;
    }

    @Override
    public String toString() {
        return "EUCS=" + useEucs + " bound=" + bound + " regularityPruning=" + useRegularityPruning;
    }
}

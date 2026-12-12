// SPDX-License-Identifier: MIT
package experiments;

import irhuspminer.fastcore.FastCoreConfig;
import irhuspminer.fastcore.FastIncrementalMiner;

/**
 * The methods an experiment can run on a chain of batches. Each is one fixed
 * combination of an engine, a pruning configuration, options and an update
 * rule; the incremental ones share one implementation and differ only in the
 * fields given here.
 */
public enum Arm {
    /** The drop-aware update of IRHUSP-Miner: no floor, PEU, no co-occurrence values, every option. */
    T3("T3", Kind.INCREMENTAL, FastCoreConfig.baseline(), FastIncrementalMiner.Options.all(),
            FastIncrementalMiner.Update.DROP_AWARE, 1.0, true),
    /** Mining the accumulated database from scratch after every batch, same pruning configuration as T3. */
    T1("T1", Kind.STATIC, FastCoreConfig.baseline(), null, null, 1.0, true),
    /** As T1 with the look-ahead bound and co-occurrence values. */
    T1_EUCS("T1-EUCS", Kind.STATIC, FastCoreConfig.full(), null, null, 1.0, true),
    /**
     * Mining the accumulated database from scratch after every batch on the incremental miner itself: the
     * search of its first round, same database representation, bounds and filters as T3, so a time gap to
     * T3 comes from the update alone. It keeps no tree and no records, which no later round would read, so
     * it does not pay for bookkeeping it does not use.
     */
    REMINE("remine", Kind.INCREMENTAL, FastCoreConfig.baseline(), FastIncrementalMiner.Options.all(),
            FastIncrementalMiner.Update.REMINE_EVERY_ROUND_STATELESS, 1.0, true),
    /** Incremental, keeping the previous round's threshold as the floor; not exact when the threshold falls. */
    T2A("T2a", Kind.INCREMENTAL, FastCoreConfig.baseline(), FastIncrementalMiner.Options.all(),
            FastIncrementalMiner.Update.PREVIOUS_THRESHOLD, 1.0, false),
    /**
     * As T2a, then the round is checked by the certificate of the miner (every pruned-branch record below the
     * k-th utility); a round it does not certify is mined again from scratch. Exact.
     */
    T2A_CERTIFIED("T2a-certified", Kind.INCREMENTAL, FastCoreConfig.baseline(), FastIncrementalMiner.Options.all(),
            FastIncrementalMiner.Update.PREVIOUS_THRESHOLD_CERTIFIED, 1.0, true),
    /**
     * As T2a; a round the certificate does not certify is repaired by re-expanding only the parents whose record
     * reaches the k-th utility, in one pass. Exact.
     */
    T2A_REPAIRED("T2a-repaired", Kind.INCREMENTAL, FastCoreConfig.baseline(), FastIncrementalMiner.Options.all(),
            FastIncrementalMiner.Update.PREVIOUS_THRESHOLD_REPAIRED, 1.0, true),
    /** As T2a, mining from scratch in a round where a previous top-k pattern lost regularity. */
    T2B("T2b", Kind.INCREMENTAL, FastCoreConfig.baseline(), FastIncrementalMiner.Options.all(),
            FastIncrementalMiner.Update.PREVIOUS_THRESHOLD_OR_REMINE, 1.0, true),
    T3_FULL_REEXPANSION("T3-full-reexpansion", Kind.INCREMENTAL, FastCoreConfig.baseline(),
            new FastIncrementalMiner.Options(true, true, true, true, false), FastIncrementalMiner.Update.DROP_AWARE, 1.0, true),
    T3_NO_LDB_NDB("T3-no-ldb-ndb", Kind.INCREMENTAL, FastCoreConfig.baseline(),
            new FastIncrementalMiner.Options(false, true, true, true, true), FastIncrementalMiner.Update.DROP_AWARE, 1.0, true),
    T3_NO_RESET("T3-no-reset", Kind.INCREMENTAL, FastCoreConfig.baseline(),
            new FastIncrementalMiner.Options(true, true, true, false, true), FastIncrementalMiner.Update.DROP_AWARE, 1.0, true),
    T3_NO_PAIR_FILTER("T3-no-pair-filter", Kind.INCREMENTAL, FastCoreConfig.baseline(),
            new FastIncrementalMiner.Options(true, false, true, true, true), FastIncrementalMiner.Update.DROP_AWARE, 1.0, true),
    T3_NO_PARENT_FILTER("T3-no-parent-filter", Kind.INCREMENTAL, FastCoreConfig.baseline(),
            new FastIncrementalMiner.Options(true, true, false, true, true), FastIncrementalMiner.Update.DROP_AWARE, 1.0, true),
    /** T3 without the cost selector: a parent whose record no longer cuts is always re-expanded. */
    T3_ALWAYS_REEXPAND("T3-always-reexpand", Kind.INCREMENTAL, FastCoreConfig.baseline(),
            new FastIncrementalMiner.Options(true, true, true, true, true, true, false), FastIncrementalMiner.Update.DROP_AWARE,
            1.0, true),
    /** T3 without strategy 2: a node without a record has its new children bounded on the unchanged sequences. */
    T3_NO_STRATEGY_2("T3-no-strategy-2", Kind.INCREMENTAL, FastCoreConfig.baseline(),
            new FastIncrementalMiner.Options(true, true, true, true, true, false, true), FastIncrementalMiner.Update.DROP_AWARE,
            1.0, true),
    /** The look-ahead bound without co-occurrence values; cuts recorded as min(PEU, c). */
    T3_LOOKAHEAD("T3-lookahead", Kind.INCREMENTAL, new FastCoreConfig(false, FastCoreConfig.Bound.LA_PEU, true),
            FastIncrementalMiner.Options.all(), FastIncrementalMiner.Update.DROP_AWARE, 1.0, true),
    /**
     * T3 that chooses, before each round, between updating and mining from scratch by counts only: it mines from
     * scratch when ROUND_CHOICE_KAPPA times the reads of the last update round exceeds the reads of the last full
     * mining scaled to the current number of sequences (FastIncrementalMiner.setRemineWhenUpdateDearer).
     */
    T3_ROUND_CHOICE("T3-round-choice", Kind.INCREMENTAL, FastCoreConfig.baseline(), FastIncrementalMiner.Options.all(),
            FastIncrementalMiner.Update.DROP_AWARE, 1.0, true),
    /** T3 recording the bound of a cut only for an extension not already known to be irregular. Same results. */
    T3_REGULAR_RECORDS("T3-regular-records", Kind.INCREMENTAL, FastCoreConfig.baseline(),
            FastIncrementalMiner.Options.all(), FastIncrementalMiner.Update.DROP_AWARE, 1.0, true),
    /** T3 remembering the extensions found irregular and never looking at them again. Same results. */
    T3_IRREGULAR_MEMO("T3-irregular-memo", Kind.INCREMENTAL, FastCoreConfig.baseline(),
            FastIncrementalMiner.Options.all(), FastIncrementalMiner.Update.DROP_AWARE, 1.0, true),
    /** The irregularity memo held in a primitive set: same results and counters as T3-irregular-memo. */
    T3_IRREGULAR_MEMO_UNBOXED("T3-irregular-memo-unboxed", Kind.INCREMENTAL, FastCoreConfig.baseline(),
            FastIncrementalMiner.Options.all(), FastIncrementalMiner.Update.DROP_AWARE, 1.0, true),
    /** The unboxed memo, switched on after the first update round that re-expanded a parent. Same results. */
    T3_IRREGULAR_MEMO_GATED("T3-irregular-memo-gated", Kind.INCREMENTAL, FastCoreConfig.baseline(),
            FastIncrementalMiner.Options.all(), FastIncrementalMiner.Update.DROP_AWARE, 1.0, true, true),
    // The gated memo with exactly one other component switched off: the option changed is the one of the T3 arm
    // of the same suffix. Same results.
    MEMO_GATED_FULL_REEXPANSION("T3-irregular-memo-gated-full-reexpansion", Kind.INCREMENTAL, FastCoreConfig.baseline(),
            new FastIncrementalMiner.Options(true, true, true, true, false), FastIncrementalMiner.Update.DROP_AWARE, 1.0,
            true, true),
    MEMO_GATED_NO_LDB_NDB("T3-irregular-memo-gated-no-ldb-ndb", Kind.INCREMENTAL, FastCoreConfig.baseline(),
            new FastIncrementalMiner.Options(false, true, true, true, true), FastIncrementalMiner.Update.DROP_AWARE, 1.0,
            true, true),
    MEMO_GATED_NO_RESET("T3-irregular-memo-gated-no-reset", Kind.INCREMENTAL, FastCoreConfig.baseline(),
            new FastIncrementalMiner.Options(true, true, true, false, true), FastIncrementalMiner.Update.DROP_AWARE, 1.0,
            true, true),
    MEMO_GATED_NO_PAIR_FILTER("T3-irregular-memo-gated-no-pair-filter", Kind.INCREMENTAL, FastCoreConfig.baseline(),
            new FastIncrementalMiner.Options(true, false, true, true, true), FastIncrementalMiner.Update.DROP_AWARE, 1.0,
            true, true),
    MEMO_GATED_NO_PARENT_FILTER("T3-irregular-memo-gated-no-parent-filter", Kind.INCREMENTAL, FastCoreConfig.baseline(),
            new FastIncrementalMiner.Options(true, true, false, true, true), FastIncrementalMiner.Update.DROP_AWARE, 1.0,
            true, true),
    MEMO_GATED_ALWAYS_REEXPAND("T3-irregular-memo-gated-always-reexpand", Kind.INCREMENTAL, FastCoreConfig.baseline(),
            new FastIncrementalMiner.Options(true, true, true, true, true, true, false),
            FastIncrementalMiner.Update.DROP_AWARE, 1.0, true, true),
    MEMO_GATED_NO_STRATEGY_2("T3-irregular-memo-gated-no-strategy-2", Kind.INCREMENTAL, FastCoreConfig.baseline(),
            new FastIncrementalMiner.Options(true, true, true, true, true, false, true),
            FastIncrementalMiner.Update.DROP_AWARE, 1.0, true, true),
    /** The gated memo, closed for good once it has noted more extensions than it has saved looks. Same results. */
    T3_IRREGULAR_MEMO_GATED_CLOSING("T3-irregular-memo-gated-closing", Kind.INCREMENTAL, FastCoreConfig.baseline(),
            FastIncrementalMiner.Options.all(), FastIncrementalMiner.Update.DROP_AWARE, 1.0, true),
    /** T3 with both the round-level choice (same kappa) and the projection cache. */
    T3_ROUND_CHOICE_CACHE("T3-round-choice-cache", Kind.INCREMENTAL, FastCoreConfig.baseline(),
            FastIncrementalMiner.Options.all(), FastIncrementalMiner.Update.DROP_AWARE, 1.0, true),
    /** T3 keeping each re-expanded node's projection and reusing its rows for unchanged sequences. Same results. */
    T3_PROJECTION_CACHE("T3-projection-cache", Kind.INCREMENTAL, FastCoreConfig.baseline(),
            FastIncrementalMiner.Options.all(), FastIncrementalMiner.Update.DROP_AWARE, 1.0, true),
    /** T3 that mines from scratch any round whose batch touches more than a set fraction of the sequences. */
    T3_HYBRID("T3-hybrid", Kind.INCREMENTAL, FastCoreConfig.baseline(), FastIncrementalMiner.Options.all(),
            FastIncrementalMiner.Update.DROP_AWARE, 1.0, true),
    T3_KPRIME_1_5K("T3-kprime-1.5k", Kind.INCREMENTAL, FastCoreConfig.baseline(), FastIncrementalMiner.Options.all(),
            FastIncrementalMiner.Update.DROP_AWARE, 1.5, true),
    T3_KPRIME_2K("T3-kprime-2k", Kind.INCREMENTAL, FastCoreConfig.baseline(), FastIncrementalMiner.Options.all(),
            FastIncrementalMiner.Update.DROP_AWARE, 2.0, true),
    /**
     * T3 with the floor of T-HUDS: steps B to D cut against max(floor, admission threshold), the floor being
     * the k'-th utility among the tracked nodes regular on the grown database. An evaluated variant, not
     * part of the method: on the counters of every real dataset it never reduced the work.
     */
    T3_FLOOR("T3-floor", Kind.INCREMENTAL, FastCoreConfig.baseline(), FastIncrementalMiner.Options.all(),
            FastIncrementalMiner.Update.DROP_AWARE_WITH_FLOOR, 1.0, true);

    public enum Kind { STATIC, INCREMENTAL }

    /**
     * Cost of one read of the update relative to one read of a full mining, for arm T3-round-choice. Fixed before
     * the arm was measured, from the per-run fit of round time on reads over the campaign: on the four FIFA cells,
     * where both arms' round times are linear in reads (Pearson r 0.988 to 0.999), the ratio is 2.17 to 2.61; 2 is
     * the round value below that range. Not tuned on the arm's own runs.
     */
    public static final double ROUND_CHOICE_KAPPA = 2.0;

    public final String label;
    public final Kind kind;
    public final FastCoreConfig config;
    public final FastIncrementalMiner.Options options;
    public final FastIncrementalMiner.Update update;
    private final double kPrimeFactor;
    /** Whether the arm must match mining from scratch in every round; a round that does not is an error. */
    public final boolean exact;
    /** Whether the miner runs with the gated irregularity memo (FastIncrementalMiner.setIrregularMemoGated). */
    public final boolean gatedMemo;

    Arm(String label, Kind kind, FastCoreConfig config, FastIncrementalMiner.Options options,
        FastIncrementalMiner.Update update, double kPrimeFactor, boolean exact) {
        this(label, kind, config, options, update, kPrimeFactor, exact, false);
    }

    Arm(String label, Kind kind, FastCoreConfig config, FastIncrementalMiner.Options options,
        FastIncrementalMiner.Update update, double kPrimeFactor, boolean exact, boolean gatedMemo) {
        this.gatedMemo = gatedMemo;
        this.label = label;
        this.kind = kind;
        this.config = config;
        this.options = options;
        this.update = update;
        this.kPrimeFactor = kPrimeFactor;
        this.exact = exact;
    }

    /** The size of the pruning heap: k, or the factor times k rounded up. */
    public int kPrime(int k) {
        return (int) Math.ceil(k * kPrimeFactor);
    }

    /** The arm with this label; an unknown label is refused, never read as a default. */
    public static Arm byLabel(String label) {
        for (Arm a : values()) {
            if (a.label.equals(label)) {
                return a;
            }
        }
        StringBuilder known = new StringBuilder();
        for (Arm a : values()) {
            known.append(known.length() == 0 ? "" : ", ").append(a.label);
        }
        throw new IllegalArgumentException("unknown arm '" + label + "'; known: " + known);
    }
}

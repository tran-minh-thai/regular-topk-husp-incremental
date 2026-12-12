// SPDX-License-Identifier: MIT
package irhuspminer;

import irhuspminer.fastcore.FastCoreConfig;
import irhuspminer.fastcore.FastIncrementalMiner;
import irhuspminer.fastcore.FastTopKMiner;
import irhuspminer.fastcore.IncrementalStatistics;
import irhuspminer.utility.Pattern;
import irhuspminer.utility.SequenceUtility;
import org.junit.jupiter.api.Test;
import preprocessing.model.Element;
import preprocessing.model.ItemUtility;
import preprocessing.model.QSequence;
import preprocessing.model.SequenceDatabase;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Strategy 2 and the cost selector, on databases that grow by new sequences only.
 *
 * <p>Three modes are compared with mining from scratch in every round: the default (strategy 2 and the
 * selector), always re-expanding a parent whose record no longer cuts (strategy 2 and the selector off, the
 * code before both), and the unchanged-sequence strategies off. Regularity thresholds run above the initial
 * number of sequences as well, where strategy 2 must stay off: a pattern first seen in a new sequence can then
 * be regular.
 *
 * <p>Every decision of the selector is checked against the definitions: a is the number of old sequences
 * holding the parent, b the sum over the candidates of the old sequences holding the parent and the item, and
 * the parent is re-expanded exactly when a &lt;= b.
 */
class StrategyTwoAndSelectorTest {

    private static final int MAX_ITEM = 5;
    private static final int ROUNDS = 8;

    static final FastIncrementalMiner.Options DEFAULT = FastIncrementalMiner.Options.all();
    static final FastIncrementalMiner.Options ALWAYS_REEXPAND =
            new FastIncrementalMiner.Options(true, true, true, true, true, false, false);
    static final FastIncrementalMiner.Options STRATEGIES_OFF =
            new FastIncrementalMiner.Options(false, true, true, true, true, false, false);

    private static final class Tally {
        long rounds;
        long strategy2Rounds;
        long strategy2Candidates;
        long strategy2UnchangedVisits;
        long reexpand;
        long perCandidate;
        long trialsWithStrategy2Off;
    }

    private static Tally run(FastIncrementalMiner.Options options, long seed, int trials, int minCustomers,
                             int customerRange, int maxRegLow, int maxRegRange) {
        Random rnd = new Random(seed);
        Tally tally = new Tally();
        for (int t = 0; t < trials; t++) {
            SequenceDatabase db = GrowthScenarios.randomDatabase(rnd, minCustomers + rnd.nextInt(customerRange),
                    MAX_ITEM);
            int k = 1 + rnd.nextInt(4);
            long maxReg = maxRegLow + rnd.nextInt(maxRegRange);
            FastCoreConfig config = rnd.nextBoolean() ? FastCoreConfig.baseline() : FastCoreConfig.full();
            FastIncrementalMiner miner = new FastIncrementalMiner(db, k, maxReg, k, config, options);
            if (db.size() < maxReg) {
                tally.trialsWithStrategy2Off++;
            }
            for (int r = 1; r <= ROUNDS; r++) {
                db = GrowthScenarios.grow(rnd, db, MAX_ITEM, GrowthScenarios.Protocol.NEW_CUSTOMERS_ONLY);
                miner.update(db);
                MiningResult scratch = new FastTopKMiner(db, k, maxReg, FastCoreConfig.baseline()).mineFull();
                String where = "trial " + t + " round " + r + " k=" + k + " maxReg=" + maxReg + " n0 vs maxReg "
                        + config + " " + options;
                assertEquals(FastCoreTestSupport.ranked(scratch), FastCoreTestSupport.ranked(miner.result()), where);
                IncrementalStatistics st = miner.statistics();
                tally.rounds++;
                tally.strategy2Rounds += st.strategy2Active() ? 1 : 0;
                tally.strategy2Candidates += st.strategy2Candidates();
                tally.strategy2UnchangedVisits += st.strategy2UnchangedVisits();
                tally.reexpand += st.selectorReexpand();
                tally.perCandidate += st.selectorPerCandidate();
            }
        }
        return tally;
    }

    @Test
    void everyModeMatchesMiningFromScratch() {
        Tally d = run(DEFAULT, 20261002L, 300, 4, 6, 2, 6);
        System.out.println("default: rounds=" + d.rounds + " strategy2Rounds=" + d.strategy2Rounds + " strategy2Candidates="
                + d.strategy2Candidates + " selectorReexpand=" + d.reexpand + " selectorPerCandidate=" + d.perCandidate
                + " trialsWithStrategy2Off=" + d.trialsWithStrategy2Off);
        assertTrue(d.strategy2Candidates > 0, "strategy 2 never acted: the check would be vacuous");
        assertEquals(0, d.strategy2UnchangedVisits, "strategy 2 read unchanged sequences");
        assertTrue(d.reexpand > 0 && d.perCandidate > 0, "the selector did not take both paths");
        assertTrue(d.trialsWithStrategy2Off > 0, "no trial with fewer initial sequences than maxReg");
        Tally a = run(ALWAYS_REEXPAND, 20261002L, 300, 4, 6, 2, 6);
        assertEquals(0, a.strategy2Candidates + a.reexpand + a.perCandidate, "always re-expanding: no strategy 2, no selector");
        Tally o = run(STRATEGIES_OFF, 20261002L, 300, 4, 6, 2, 6);
        assertEquals(0, o.strategy2Candidates + o.reexpand + o.perCandidate, "strategies off");
        assertEquals(d.rounds, a.rounds);
        assertEquals(d.rounds, o.rounds);
    }

    /**
     * Thresholds well above the number of sequences, where a pattern first seen in a new sequence can be regular
     * and reach the top-k: strategy 2 must not act, and if it did, the pattern would be missed.
     */
    @Test
    void strategy2StaysOffWhenTheDatabaseStartsWithFewerSequencesThanMaxReg() {
        Tally d = run(DEFAULT, 20261004L, 400, 2, 3, 20, 20);
        System.out.println("maxReg above n0: rounds=" + d.rounds + " strategy2Rounds=" + d.strategy2Rounds
                + " trialsWithStrategy2Off=" + d.trialsWithStrategy2Off);
        assertEquals(0, d.strategy2Rounds, "strategy 2 acted although the database started with fewer than maxReg");
        assertEquals(400, d.trialsWithStrategy2Off);
    }

    @Test
    void everySelectorDecisionFollowsTheDefinitions() {
        Random rnd = new Random(20261005L);
        long decisions = 0;
        long reexpand = 0;
        for (int t = 0; t < 300; t++) {
            SequenceDatabase db = GrowthScenarios.randomDatabase(rnd, 4 + rnd.nextInt(6), MAX_ITEM);
            int k = 1 + rnd.nextInt(4);
            long maxReg = 2 + rnd.nextInt(6);
            FastIncrementalMiner miner = new FastIncrementalMiner(db, k, maxReg, k, FastCoreConfig.baseline(), DEFAULT);
            List<FastIncrementalMiner.SelectorDecision> log = new ArrayList<>();
            miner.setSelectorLog(log);
            for (int r = 1; r <= ROUNDS; r++) {
                SequenceDatabase old = db;
                db = GrowthScenarios.grow(rnd, db, MAX_ITEM, GrowthScenarios.Protocol.NEW_CUSTOMERS_ONLY);
                log.clear();
                miner.update(db);
                for (FastIncrementalMiner.SelectorDecision d : log) {
                    long a = 0;
                    long b = 0;
                    for (QSequence s : old.allSequences()) {
                        boolean holdsParent = d.parent.isEmpty() || SequenceUtility.occursIn(d.parent, s);
                        if (!holdsParent) {
                            continue;
                        }
                        a++;
                        for (int item : d.items) {
                            if (holdsItem(s, item)) {
                                b++;
                            }
                        }
                    }
                    String where = "trial " + t + " round " + r + " parent " + d.parent;
                    assertEquals(a, d.a, where + ": a");
                    assertEquals(b, d.b, where + ": b");
                    assertEquals(2 * a <= b, d.reexpand, where + ": decision under the registered rule 2a <= b");
                    decisions++;
                    reexpand += d.reexpand ? 1 : 0;
                }
            }
        }
        System.out.println("selector decisions checked: " + decisions + ", re-expand " + reexpand);
        assertTrue(reexpand > 0 && reexpand < decisions, "both paths must be checked, got " + reexpand + " of "
                + decisions);
    }

    private static boolean holdsItem(QSequence s, int item) {
        for (Element e : s.getElements()) {
            for (ItemUtility iu : e.getItems()) {
                if (iu.getItemId() == item) {
                    return true;
                }
            }
        }
        return false;
    }
}

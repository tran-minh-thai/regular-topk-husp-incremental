// SPDX-License-Identifier: MIT
package irhuspminer;

import irhuspminer.fastcore.FastCoreConfig;
import irhuspminer.fastcore.FastIncrementalMiner;
import irhuspminer.fastcore.FastTopKMiner;
import irhuspminer.fastcore.IncrementalStatistics;
import org.junit.jupiter.api.Test;
import preprocessing.model.Element;
import preprocessing.model.ItemUtility;
import preprocessing.model.QSequence;
import preprocessing.model.SequenceDatabase;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The fast incremental miner against the fast core mining the grown database
 * from scratch, after EVERY round: the top-k in order with utilities, and the
 * k-th utility. Each chain must contain a round in which the threshold truly
 * falls and a round with a re-expansion, counted and required to be
 * positive, or the drop-aware part was not exercised.
 *
 * Every switch of the fast core that the update allows (regularity pruning is
 * always on) and every option of the update is used: none of them may change
 * what is reported.
 */
class FastIncrementalDifferentialTest {

    private static final int MAX_ITEM = 5;

    static List<FastCoreConfig> configs() {
        List<FastCoreConfig> out = new ArrayList<>();
        for (FastCoreConfig c : FastCoreTestSupport.allConfigs()) {
            if (c.useRegularityPruning) {
                out.add(c);
            }
        }
        return out;
    }

    static List<FastIncrementalMiner.Options> options() {
        List<FastIncrementalMiner.Options> out = new ArrayList<>();
        for (int mask = 0; mask < 128; mask++) {
            out.add(new FastIncrementalMiner.Options((mask & 1) != 0, (mask & 2) != 0, (mask & 4) != 0,
                    (mask & 8) != 0, (mask & 16) != 0, (mask & 32) != 0, (mask & 64) != 0));
        }
        return out;
    }

    /** Totals over a set of chains, with the counts the test requires to be positive. */
    static final class Tally {
        int rounds;
        int trueDrops;
        long reexpansions;
        long discoveries;

        void require(String what) {
            System.out.println(what + ": rounds=" + rounds + " trueDrops=" + trueDrops + " reexpandedParents="
                    + reexpansions + " discoveredInStepC=" + discoveries);
            assertTrue(rounds > 0, what + ": no round compared");
            assertTrue(trueDrops > 0, what + ": the threshold never fell, so the drop-aware part was not tested");
            assertTrue(reexpansions > 0, what + ": no parent was re-expanded, so step D was not tested");
            assertTrue(discoveries > 0, what + ": nothing was discovered in step C, so step C was not tested");
        }
    }

    /** previousTheta is the k-th utility of the round before; negative infinity for the first round. */
    static void compareRound(FastIncrementalMiner miner, SequenceDatabase db, int k, long maxReg, double previousTheta,
                             Tally tally, String where) {
        MiningResult fromScratch = new FastTopKMiner(db, k, maxReg, FastCoreConfig.baseline()).mineFull();
        MiningResult incremental = miner.result();
        assertEquals(FastCoreTestSupport.ranked(fromScratch), FastCoreTestSupport.ranked(incremental), where);
        assertEquals(fromScratch.getThetaFinal(), incremental.getThetaFinal(), 0.0, where + ": k-th utility");
        tally.rounds++;
        if (fromScratch.getThetaFinal() < previousTheta) {
            tally.trueDrops++;
        }
        IncrementalStatistics st = miner.statistics();
        tally.reexpansions += st.reexpandedParents();
        tally.discoveries += st.discoveredInStepC();
    }

    /** The drop-aware update and the same update without a floor, run on the same chains by the main tests. */
    static final FastIncrementalMiner.Update[] DROP_AWARE_RULES = {
            FastIncrementalMiner.Update.DROP_AWARE_WITH_FLOOR, FastIncrementalMiner.Update.DROP_AWARE};

    @Test
    void everyRoundMatchesMiningFromScratch_threeProtocols() {
        for (FastIncrementalMiner.Update rule : DROP_AWARE_RULES)
        for (GrowthScenarios.Protocol protocol : GrowthScenarios.Protocol.values()) {
            Random rnd = new Random(20261001L + 400 + protocol.ordinal());
            Tally tally = new Tally();
            for (int t = 0; t < 120; t++) {
                SequenceDatabase db = GrowthScenarios.randomDatabase(rnd, 5 + rnd.nextInt(6), MAX_ITEM);
                int k = 1 + rnd.nextInt(5);
                long maxReg = 2 + rnd.nextInt(4);
                int kPrime = rnd.nextBoolean() ? k : 2 * k;
                List<FastCoreConfig> configs = configs();
                FastCoreConfig config = configs.get(rnd.nextInt(configs.size()));
                FastIncrementalMiner.Options opts = options().get(rnd.nextInt(options().size()));
                FastIncrementalMiner miner = new FastIncrementalMiner(db, k, maxReg, kPrime, config, opts, rule, 0L, 0L);
                String setup = rule + ", " + protocol + ", trial " + t + ", k=" + k + ", k'=" + kPrime + ", maxReg=" + maxReg
                        + ", " + config + ", " + opts;
                compareRound(miner, db, k, maxReg, Double.NEGATIVE_INFINITY, tally, setup + ", round 0");
                for (int round = 1; round <= 8; round++) {
                    double previous = miner.result().getThetaFinal();
                    SequenceDatabase grown = GrowthScenarios.grow(rnd, db, MAX_ITEM, protocol);
                    miner.update(grown);
                    compareRound(miner, grown, k, maxReg, previous, tally, setup + ", round " + round);
                    db = grown;
                }
            }
            if (protocol == GrowthScenarios.Protocol.EXTEND_ONLY) {
                // The number of sequences never changes, so no trailing gap widens and the threshold cannot
                // fall; a fall counted here would mean the count itself is wrong.
                System.out.println("fast incremental " + rule + " " + protocol + ": rounds=" + tally.rounds + " trueDrops="
                        + tally.trueDrops + " reexpandedParents=" + tally.reexpansions);
                assertTrue(tally.rounds > 0);
                assertEquals(0, tally.trueDrops, "the threshold fell under extension only");
            } else {
                tally.require("fast incremental " + rule + " " + protocol);
            }
        }
    }

    /**
     * Unit utilities everywhere, so many patterns tie and the tie rule decides
     * which are reported; a cut or a re-expansion test written with the wrong
     * strictness only shows on such data. Counts the rounds in which the k-th
     * and (k+1)-th regular patterns of the grown database really tie, and
     * requires some.
     */
    @Test
    void everyRoundMatchesMiningFromScratchWhenUtilitiesTie() {
        Random rnd = new Random(20261001L + 405);
        Tally tally = new Tally();
        int tiedRounds = 0;
        for (int t = 0; t < 150; t++) {
            SequenceDatabase db = FastCoreTestSupport.tieHeavyDatabase(rnd, 5 + rnd.nextInt(6), MAX_ITEM);
            int k = 1 + rnd.nextInt(5);
            long maxReg = 2 + rnd.nextInt(4);
            int kPrime = rnd.nextBoolean() ? k : 2 * k;
            FastCoreConfig config = configs().get(rnd.nextInt(configs().size()));
            FastIncrementalMiner.Options opts = options().get(rnd.nextInt(options().size()));
            FastIncrementalMiner miner = new FastIncrementalMiner(db, k, maxReg, kPrime, config, opts);
            String setup = "ties, trial " + t + ", k=" + k + ", k'=" + kPrime + ", maxReg=" + maxReg + ", " + config + ", "
                    + opts;
            compareRound(miner, db, k, maxReg, Double.NEGATIVE_INFINITY, tally, setup + ", round 0");
            for (int round = 1; round <= 8; round++) {
                double previous = miner.result().getThetaFinal();
                SequenceDatabase grown = growWithUnitUtilities(rnd, db, MAX_ITEM);
                miner.update(grown);
                compareRound(miner, grown, k, maxReg, previous, tally, setup + ", round " + round);
                List<CandidateNode> oneMore = new FastTopKMiner(grown, k + 1, maxReg, FastCoreConfig.baseline()).mine();
                if (oneMore.size() == k + 1 && oneMore.get(k).getUSD() == oneMore.get(k - 1).getUSD()) {
                    tiedRounds++;
                }
                db = grown;
            }
        }
        System.out.println("fast incremental ties: roundsWithATieAtTheKthPlace=" + tiedRounds);
        assertTrue(tiedRounds > 0, "no round had a tie at the k-th place, so ties were not tested");
        tally.require("fast incremental ties");
    }

    /**
     * A chain in which a pruned-branch record equals the cut exactly, and the
     * subtree it covers holds a pattern whose utility equals it and which
     * ranks before the k-th pattern held: the re-expansion must happen on
     * equality. Found by searching tie-heavy chains with the re-expansion
     * test made strict (seed 2120 of that search, its round 2: the pattern
     * [1][5] worth 4 ranks before [2] worth 4); random chains rarely meet
     * this, so it is kept as a fixed case.
     */
    @Test
    void aRecordEqualToTheCutIsReexpanded() {
        Random rnd = new Random(2120);
        int maxItem = 2 + rnd.nextInt(4);
        SequenceDatabase db = FastCoreTestSupport.tieHeavyDatabase(rnd, 3 + rnd.nextInt(5), maxItem);
        int k = 1 + rnd.nextInt(3);
        long maxReg = 2 + rnd.nextInt(4);
        FastCoreConfig config = configs().get(rnd.nextInt(configs().size()));
        // The options the case was found with: five switches drawn from 32, before strategy 2 and the cost
        // selector existed (both off). Drawn the same way so the chain below is the same.
        int mask = rnd.nextInt(32);
        List<SequenceDatabase> chain = new ArrayList<>(List.of(db));
        for (int round = 1; round <= 2; round++) {
            chain.add(growWithUnitUtilities(rnd, chain.get(round - 1), maxItem));
        }
        for (boolean newer : new boolean[] {false, true}) {
            FastIncrementalMiner.Options opts = new FastIncrementalMiner.Options((mask & 1) != 0, (mask & 2) != 0,
                    (mask & 4) != 0, (mask & 8) != 0, (mask & 16) != 0, newer, newer);
            FastIncrementalMiner miner = new FastIncrementalMiner(chain.get(0), k, maxReg, k, config, opts);
            long reexpanded = 0;
            for (int round = 1; round <= 2; round++) {
                miner.update(chain.get(round));
                reexpanded += miner.statistics().reexpandedParents();
                assertEquals(FastCoreTestSupport.ranked(new FastTopKMiner(chain.get(round), k, maxReg,
                        FastCoreConfig.baseline()).mineFull()), FastCoreTestSupport.ranked(miner.result()),
                        "round " + round + ", " + opts);
            }
            assertEquals("[[5]=5.0, [1][5]=4.0]", FastCoreTestSupport.ranked(miner.result()).toString(),
                    "the case this test was built for is no longer the one generated");
            if (!newer) {
                assertTrue(reexpanded > 0, "no re-expansion happened, so the case does not test it");
            }
        }
    }

    /** One growth round of extensions and new customers in which every unit is worth 1. */
    static SequenceDatabase growWithUnitUtilities(Random rnd, SequenceDatabase db, int maxItem) {
        Map<String, QSequence> m = new LinkedHashMap<>(db.asMap());
        List<String> ids = new ArrayList<>(m.keySet());
        int extended = rnd.nextInt(3);
        for (int i = 0; i < extended; i++) {
            String cid = ids.get(rnd.nextInt(ids.size()));
            QSequence old = m.get(cid);
            List<Element> merged = new ArrayList<>(old.getElements());
            merged.add(unitElement(rnd, old.lastTimestamp() + 1, maxItem));
            m.put(cid, new QSequence(cid, merged));
        }
        int added = 1 + rnd.nextInt(3);
        for (int a = 0; a < added; a++) {
            String cid = "c" + (m.size() + 1);
            List<Element> elements = new ArrayList<>();
            int n = 1 + rnd.nextInt(3);
            for (int e = 0; e < n; e++) {
                elements.add(unitElement(rnd, e + 1, maxItem));
            }
            m.put(cid, new QSequence(cid, elements));
        }
        return new SequenceDatabase(m);
    }

    static Element unitElement(Random rnd, long ts, int maxItem) {
        int numItems = 1 + rnd.nextInt(2);
        List<ItemUtility> items = new ArrayList<>();
        Set<Integer> used = new HashSet<>();
        while (items.size() < numItems) {
            int item = 1 + rnd.nextInt(maxItem);
            if (used.add(item)) {
                items.add(new ItemUtility(item, 1, 1));
            }
        }
        return new Element(ts, items);
    }

    @Test
    void hundredRoundChainsWithDriftMatchMiningFromScratch() {
        for (FastIncrementalMiner.Update rule : DROP_AWARE_RULES) {
            driftChains(rule);
        }
    }

    private static void driftChains(FastIncrementalMiner.Update rule) {
        Random rnd = new Random(20261001L + 410);
        Tally tally = new Tally();
        for (int t = 0; t < 12; t++) {
            SequenceDatabase db = GrowthScenarios.randomDatabase(rnd, 5 + rnd.nextInt(6), 5);
            int k = 1 + rnd.nextInt(5);
            long maxReg = 10 + rnd.nextInt(20);
            int kPrime = rnd.nextBoolean() ? k : 2 * k;
            FastCoreConfig config = configs().get(rnd.nextInt(configs().size()));
            FastIncrementalMiner.Options opts = options().get(rnd.nextInt(options().size()));
            FastIncrementalMiner miner = new FastIncrementalMiner(db, k, maxReg, kPrime, config, opts, rule, 0L, 0L);
            String setup = rule + ", drift trial " + t + ", k=" + k + ", k'=" + kPrime + ", maxReg=" + maxReg + ", " + config
                    + ", " + opts;
            compareRound(miner, db, k, maxReg, Double.NEGATIVE_INFINITY, tally, setup + ", round 0");
            for (int round = 1; round <= 100; round++) {
                double previous = miner.result().getThetaFinal();
                SequenceDatabase grown = GrowthScenarios.growWithDrift(rnd, db, 5, round / 10);
                miner.update(grown);
                compareRound(miner, grown, k, maxReg, previous, tally, setup + ", round " + round);
                db = grown;
            }
        }
        tally.require("fast incremental " + rule + " drift, 100-round chains");
    }

    /**
     * The two comparison methods, which differ from the drop-aware update only
     * in the floor and in step D. Re-mining when a previous top-k pattern loses
     * regularity must match mining from scratch in every round, and must have
     * re-mined. Keeping the previous threshold must match in every round while
     * the threshold cannot fall (extension only); under the other protocols its
     * first wrong round in a chain must be a round where the threshold truly
     * fell, and it must be wrong somewhere, or measuring it says nothing.
     */
    @Test
    void comparisonUpdateRulesBehaveAsDescribed() {
        int remined = 0;
        int previousThresholdWrong = 0;
        int rounds = 0;
        for (GrowthScenarios.Protocol protocol : GrowthScenarios.Protocol.values()) {
            Random rnd = new Random(20261002L + protocol.ordinal());
            for (int t = 0; t < 120; t++) {
                SequenceDatabase db = GrowthScenarios.randomDatabase(rnd, 5 + rnd.nextInt(6), MAX_ITEM);
                int k = 1 + rnd.nextInt(5);
                long maxReg = 2 + rnd.nextInt(4);
                FastCoreConfig config = configs().get(rnd.nextInt(configs().size()));
                FastIncrementalMiner.Options opts = options().get(rnd.nextInt(options().size()));
                FastIncrementalMiner remine = new FastIncrementalMiner(db, k, maxReg, k, config, opts,
                        FastIncrementalMiner.Update.PREVIOUS_THRESHOLD_OR_REMINE, 0L, 0L);
                FastIncrementalMiner previous = new FastIncrementalMiner(db, k, maxReg, k, config, opts,
                        FastIncrementalMiner.Update.PREVIOUS_THRESHOLD, 0L, 0L);
                String setup = protocol + ", trial " + t + ", k=" + k + ", maxReg=" + maxReg + ", " + config + ", " + opts;
                double before = new FastTopKMiner(db, k, maxReg, FastCoreConfig.baseline()).mineFull().getThetaFinal();
                boolean wrongYet = false;
                for (int round = 1; round <= 8; round++) {
                    SequenceDatabase grown = GrowthScenarios.grow(rnd, db, MAX_ITEM, protocol);
                    MiningResult scratch = new FastTopKMiner(grown, k, maxReg, FastCoreConfig.baseline()).mineFull();
                    boolean trueDrop = scratch.getThetaFinal() < before;
                    remine.update(grown);
                    previous.update(grown);
                    rounds++;
                    String where = setup + ", round " + round;
                    assertEquals(FastCoreTestSupport.ranked(scratch), FastCoreTestSupport.ranked(remine.result()),
                            where + ": re-mining on loss of regularity");
                    remined += remine.statistics().remined() ? 1 : 0;
                    boolean wrong = !FastCoreTestSupport.ranked(scratch).equals(FastCoreTestSupport.ranked(previous.result()));
                    if (protocol == GrowthScenarios.Protocol.EXTEND_ONLY) {
                        assertTrue(!wrong, where + ": keeping the previous threshold under extension only");
                    }
                    if (wrong && !wrongYet) {
                        assertTrue(trueDrop, where + ": keeping the previous threshold went wrong in a round without a drop");
                        wrongYet = true;
                    }
                    previousThresholdWrong += wrong ? 1 : 0;
                    before = scratch.getThetaFinal();
                    db = grown;
                }
            }
        }
        System.out.println("comparison update rules: rounds=" + rounds + " remined=" + remined
                + " previousThresholdWrongRounds=" + previousThresholdWrong);
        assertTrue(remined > 0, "re-mining never happened, so it was not tested");
        assertTrue(previousThresholdWrong > 0, "keeping the previous threshold was never wrong, so measuring it says nothing");
    }

    /**
     * The adaptive miner: a round whose batch touches more than a fraction of the sequences is mined from
     * scratch, the others updated. Every round must match mining from scratch, and both ways must be taken.
     */
    @Test
    void theAdaptiveMinerMatchesMiningFromScratchOnBothWays() {
        int remined = 0;
        int updated = 0;
        for (GrowthScenarios.Protocol protocol : GrowthScenarios.Protocol.values()) {
            Random rnd = new Random(20261007L + protocol.ordinal());
            for (int t = 0; t < 120; t++) {
                SequenceDatabase db = GrowthScenarios.randomDatabase(rnd, 5 + rnd.nextInt(6), MAX_ITEM);
                int k = 1 + rnd.nextInt(5);
                long maxReg = 2 + rnd.nextInt(4);
                FastCoreConfig config = configs().get(rnd.nextInt(configs().size()));
                FastIncrementalMiner.Options opts = options().get(rnd.nextInt(options().size()));
                FastIncrementalMiner miner = new FastIncrementalMiner(db, k, maxReg, k, config, opts);
                double fraction = 0.1 + 0.4 * rnd.nextDouble();
                miner.setRemineAboveTouchedFraction(fraction);
                String setup = protocol + ", trial " + t + ", k=" + k + ", maxReg=" + maxReg + ", fraction=" + fraction
                        + ", " + config + ", " + opts;
                for (int round = 1; round <= 8; round++) {
                    SequenceDatabase grown = GrowthScenarios.grow(rnd, db, MAX_ITEM, protocol);
                    miner.update(grown);
                    assertEquals(FastCoreTestSupport.ranked(new FastTopKMiner(grown, k, maxReg, FastCoreConfig.baseline()).mineFull()),
                            FastCoreTestSupport.ranked(miner.result()), setup + ", round " + round);
                    if (miner.statistics().remined()) {
                        remined++;
                    } else {
                        updated++;
                    }
                    db = grown;
                }
            }
        }
        System.out.println("adaptive miner: roundsMinedFromScratch=" + remined + " roundsUpdated=" + updated);
        assertTrue(remined > 0, "no round was mined from scratch");
        assertTrue(updated > 0, "no round was updated");
    }

    /**
     * Re-mining every round on the incremental miner itself: every round after the first must be mined from
     * scratch, match the fast core mining the grown database, and do exactly the work of a new incremental
     * miner's first round on that database (expansions, sequence visits, tree, records). The last part is what
     * makes it the first-round search of the same implementation, and not a search that keeps something from
     * the rounds before. Rounds with a non-empty top-k are counted and required, or nothing was compared.
     */
    /**
     * Both forms of re-mining every round run the search of the first round on the grown database: the same top-k as
     * the fast core, the same expansions and sequence visits as a miner built on the grown database. The form that
     * keeps state also builds that miner's tree and records; the stateless form, the campaign's arm, keeps neither in
     * any round, its first included, so it does not pay for bookkeeping no later round reads.
     */
    @Test
    void remineEveryRoundIsTheFirstRoundSearchOnTheGrownDatabase() {
        for (FastIncrementalMiner.Update rule : new FastIncrementalMiner.Update[] {
                FastIncrementalMiner.Update.REMINE_EVERY_ROUND, FastIncrementalMiner.Update.REMINE_EVERY_ROUND_STATELESS}) {
            remineEveryRound(rule);
        }
    }

    private static void remineEveryRound(FastIncrementalMiner.Update rule) {
        boolean stateless = rule == FastIncrementalMiner.Update.REMINE_EVERY_ROUND_STATELESS;
        int rounds = 0;
        int nonEmpty = 0;
        int withTree = 0;
        for (GrowthScenarios.Protocol protocol : GrowthScenarios.Protocol.values()) {
            Random rnd = new Random(20261008L + protocol.ordinal());
            for (int t = 0; t < 120; t++) {
                SequenceDatabase db = GrowthScenarios.randomDatabase(rnd, 5 + rnd.nextInt(6), MAX_ITEM);
                int k = 1 + rnd.nextInt(5);
                long maxReg = 2 + rnd.nextInt(4);
                int kPrime = rnd.nextBoolean() ? k : 2 * k;
                FastCoreConfig config = configs().get(rnd.nextInt(configs().size()));
                FastIncrementalMiner.Options opts = options().get(rnd.nextInt(options().size()));
                FastIncrementalMiner miner = new FastIncrementalMiner(db, k, maxReg, kPrime, config, opts, rule, 0L, 0L);
                String setup = rule + ", " + protocol + ", trial " + t + ", k=" + k + ", k'=" + kPrime + ", maxReg="
                        + maxReg + ", " + config + ", " + opts;
                if (stateless) {
                    assertEquals(0, miner.statistics().treeSize() + miner.statistics().records(),
                            setup + ", round 0: the stateless form kept a tree or records");
                }
                for (int round = 1; round <= 8; round++) {
                    SequenceDatabase grown = GrowthScenarios.grow(rnd, db, MAX_ITEM, protocol);
                    miner.update(grown);
                    String where = setup + ", round " + round;
                    MiningResult scratch = new FastTopKMiner(grown, k, maxReg, FastCoreConfig.baseline()).mineFull();
                    assertEquals(FastCoreTestSupport.ranked(scratch), FastCoreTestSupport.ranked(miner.result()), where);
                    IncrementalStatistics st = miner.statistics();
                    assertTrue(st.remined(), where + ": the round was not mined from scratch");
                    IncrementalStatistics first = new FastIncrementalMiner(grown, k, maxReg, kPrime, config, opts,
                            FastIncrementalMiner.Update.DROP_AWARE, 0L, 0L).statistics();
                    assertEquals(first.expandedNodes(), st.expandedNodes(), where + ": expansions");
                    assertEquals(first.ldbSequenceVisits() + first.ndbSequenceVisits(),
                            st.ldbSequenceVisits() + st.ndbSequenceVisits(), where + ": sequence visits");
                    assertEquals(stateless ? 0 : first.treeSize(), st.treeSize(), where + ": tree");
                    assertEquals(stateless ? 0 : first.records(), st.records(), where + ": records");
                    withTree += first.treeSize() > 0 ? 1 : 0;
                    assertEquals(0, st.reexpandedParents() + st.discoveredInStepC() + st.recordsCarried(),
                            where + ": a step of the update ran");
                    rounds++;
                    nonEmpty += scratch.getTopK().isEmpty() ? 0 : 1;
                    db = grown;
                }
            }
        }
        System.out.println("re-mining every round, " + rule + ": rounds=" + rounds + " roundsWithPatterns=" + nonEmpty
                + " roundsWhoseSearchBuildsATree=" + withTree);
        assertTrue(nonEmpty > 0, "no round had a pattern, so nothing was compared");
        assertTrue(withTree > 0, "no search built a tree, so keeping none was not tested");
    }

    /**
     * The update with the floor set to zero against the fast core after every round, beside the drop-aware
     * update on the same chain. The floor must read zero in every update round; the chains must contain true
     * threshold falls, re-expansions and step C discoveries (except under extension only, where the threshold
     * cannot fall); and the floor must matter: some round where the drop-aware floor is positive and the two
     * updates do different work, or the ablation measures nothing.
     */
    @Test
    void noFloorMatchesMiningFromScratchAndTheFloorChangesTheWork() {
        int floorPositive = 0;
        int workDiffers = 0;
        for (GrowthScenarios.Protocol protocol : GrowthScenarios.Protocol.values()) {
            Random rnd = new Random(20261009L + protocol.ordinal());
            Tally tally = new Tally();
            for (int t = 0; t < 120; t++) {
                SequenceDatabase db = GrowthScenarios.randomDatabase(rnd, 5 + rnd.nextInt(6), MAX_ITEM);
                int k = 1 + rnd.nextInt(5);
                long maxReg = 2 + rnd.nextInt(4);
                int kPrime = rnd.nextBoolean() ? k : 2 * k;
                FastCoreConfig config = configs().get(rnd.nextInt(configs().size()));
                FastIncrementalMiner.Options opts = options().get(rnd.nextInt(options().size()));
                FastIncrementalMiner noFloor = new FastIncrementalMiner(db, k, maxReg, kPrime, config, opts,
                        FastIncrementalMiner.Update.DROP_AWARE, 0L, 0L);
                FastIncrementalMiner withFloor = new FastIncrementalMiner(db, k, maxReg, kPrime, config, opts,
                        FastIncrementalMiner.Update.DROP_AWARE_WITH_FLOOR, 0L, 0L);
                String setup = protocol + ", trial " + t + ", k=" + k + ", k'=" + kPrime + ", maxReg=" + maxReg + ", "
                        + config + ", " + opts;
                for (int round = 1; round <= 8; round++) {
                    double previous = noFloor.result().getThetaFinal();
                    SequenceDatabase grown = GrowthScenarios.grow(rnd, db, MAX_ITEM, protocol);
                    noFloor.update(grown);
                    withFloor.update(grown);
                    String where = setup + ", round " + round;
                    compareRound(noFloor, grown, k, maxReg, previous, tally, where);
                    IncrementalStatistics a = noFloor.statistics();
                    IncrementalStatistics b = withFloor.statistics();
                    assertEquals(0, a.floor(), where + ": the floor is not zero");
                    if (b.floor() > 0) {
                        floorPositive++;
                        if (a.expandedNodes() != b.expandedNodes()
                                || a.ldbSequenceVisits() + a.ndbSequenceVisits() != b.ldbSequenceVisits() + b.ndbSequenceVisits()) {
                            workDiffers++;
                        }
                    }
                    db = grown;
                }
            }
            if (protocol == GrowthScenarios.Protocol.EXTEND_ONLY) {
                assertTrue(tally.rounds > 0);
                assertEquals(0, tally.trueDrops, "the threshold fell under extension only");
            } else {
                tally.require("no floor " + protocol);
            }
        }
        System.out.println("no floor: roundsWithAPositiveFloor=" + floorPositive + " ofWhichTheWorkDiffers=" + workDiffers);
        assertTrue(workDiffers > 0, "the floor never changed the work, so the ablation measures nothing");
    }

    /**
     * The parent test cuts every candidate the pair test cuts: for every item y of a node t, Occ(t) is a subset
     * of Occ(y), so the occurrences t shares with a candidate item x are a subset of those y shares with x, and
     * by the monotone lemma their regularity is at least as large. With the parent test on, adding the pair test
     * must therefore leave the projections built by a static mining unchanged (and the nodes expanded and the
     * top-k), while it still cuts candidates earlier. Counted and required: mines where the pair test cut
     * something with the parent test on, and mines where the pair test alone saved a projection, or the
     * statement was tested only where the pair test does nothing.
     */
    @Test
    void thePairTestSavesNoProjectionThatTheParentTestDoesNotSave() {
        Random rnd = new Random(20261010L);
        int pairCutWithParent = 0;
        int pairAloneSaved = 0;
        int mines = 0;
        for (int t = 0; t < 600; t++) {
            SequenceDatabase db = GrowthScenarios.randomDatabase(rnd, 5 + rnd.nextInt(12), MAX_ITEM);
            int k = 1 + rnd.nextInt(5);
            long maxReg = 1 + rnd.nextInt(5);
            FastCoreConfig config = configs().get(rnd.nextInt(configs().size()));
            int mask = rnd.nextInt(128);
            IncrementalStatistics both = mine(db, k, maxReg, config, mask | 2 | 4);
            IncrementalStatistics parentOnly = mine(db, k, maxReg, config, (mask | 4) & ~2);
            IncrementalStatistics pairOnly = mine(db, k, maxReg, config, (mask | 2) & ~4);
            IncrementalStatistics neither = mine(db, k, maxReg, config, mask & ~2 & ~4);
            String where = "trial " + t + ", k=" + k + ", maxReg=" + maxReg + ", " + config + ", options mask " + mask;
            assertEquals(parentOnly.projectedNodes(), both.projectedNodes(), where + ": projections");
            assertEquals(parentOnly.expandedNodes(), both.expandedNodes(), where + ": expansions");
            assertEquals(neither.expandedNodes(), both.expandedNodes(), where + ": expansions without the tests");
            mines++;
            pairCutWithParent += both.cutByPairRegularity() > 0 ? 1 : 0;
            pairAloneSaved += pairOnly.projectedNodes() < neither.projectedNodes() ? 1 : 0;
        }
        System.out.println("pair test against parent test: mines=" + mines + " pairTestCutWithTheParentTestOn="
                + pairCutWithParent + " pairTestAloneSavedAProjection=" + pairAloneSaved);
        assertTrue(pairCutWithParent > 0, "the pair test never cut a candidate with the parent test on");
        assertTrue(pairAloneSaved > 0, "the pair test alone never saved a projection");
    }

    private static IncrementalStatistics mine(SequenceDatabase db, int k, long maxReg, FastCoreConfig config, int mask) {
        FastIncrementalMiner.Options opts = new FastIncrementalMiner.Options((mask & 1) != 0, (mask & 2) != 0,
                (mask & 4) != 0, (mask & 8) != 0, (mask & 16) != 0, (mask & 32) != 0, (mask & 64) != 0);
        return new FastIncrementalMiner(db, k, maxReg, k, config, opts).statistics();
    }
}

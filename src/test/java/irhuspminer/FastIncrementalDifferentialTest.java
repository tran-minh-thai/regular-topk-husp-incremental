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
        for (int mask = 0; mask < 8; mask++) {
            out.add(new FastIncrementalMiner.Options((mask & 1) != 0, (mask & 2) != 0, (mask & 4) != 0));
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

    @Test
    void everyRoundMatchesMiningFromScratch_threeProtocols() {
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
                FastIncrementalMiner.Options opts = options().get(rnd.nextInt(8));
                FastIncrementalMiner miner = new FastIncrementalMiner(db, k, maxReg, kPrime, config, opts);
                String setup = protocol + ", trial " + t + ", k=" + k + ", k'=" + kPrime + ", maxReg=" + maxReg + ", "
                        + config + ", " + opts;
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
                System.out.println("fast incremental " + protocol + ": rounds=" + tally.rounds + " trueDrops="
                        + tally.trueDrops + " reexpandedParents=" + tally.reexpansions);
                assertTrue(tally.rounds > 0);
                assertEquals(0, tally.trueDrops, "the threshold fell under extension only");
            } else {
                tally.require("fast incremental " + protocol);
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
            FastIncrementalMiner.Options opts = options().get(rnd.nextInt(8));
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
        FastIncrementalMiner.Options opts = options().get(rnd.nextInt(8));
        FastIncrementalMiner miner = new FastIncrementalMiner(db, k, maxReg, k, config, opts);
        long reexpanded = 0;
        for (int round = 1; round <= 2; round++) {
            SequenceDatabase grown = growWithUnitUtilities(rnd, db, maxItem);
            miner.update(grown);
            reexpanded += miner.statistics().reexpandedParents();
            assertEquals(FastCoreTestSupport.ranked(new FastTopKMiner(grown, k, maxReg, FastCoreConfig.baseline()).mineFull()),
                    FastCoreTestSupport.ranked(miner.result()), "round " + round);
            db = grown;
        }
        assertEquals("[[5]=5.0, [1][5]=4.0]", FastCoreTestSupport.ranked(miner.result()).toString(),
                "the case this test was built for is no longer the one generated");
        assertTrue(reexpanded > 0, "no re-expansion happened, so the case does not test it");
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
        Random rnd = new Random(20261001L + 410);
        Tally tally = new Tally();
        for (int t = 0; t < 12; t++) {
            SequenceDatabase db = GrowthScenarios.randomDatabase(rnd, 5 + rnd.nextInt(6), 5);
            int k = 1 + rnd.nextInt(5);
            long maxReg = 10 + rnd.nextInt(20);
            int kPrime = rnd.nextBoolean() ? k : 2 * k;
            FastCoreConfig config = configs().get(rnd.nextInt(configs().size()));
            FastIncrementalMiner.Options opts = options().get(rnd.nextInt(8));
            FastIncrementalMiner miner = new FastIncrementalMiner(db, k, maxReg, kPrime, config, opts);
            String setup = "drift trial " + t + ", k=" + k + ", k'=" + kPrime + ", maxReg=" + maxReg + ", " + config + ", "
                    + opts;
            compareRound(miner, db, k, maxReg, Double.NEGATIVE_INFINITY, tally, setup + ", round 0");
            for (int round = 1; round <= 100; round++) {
                double previous = miner.result().getThetaFinal();
                SequenceDatabase grown = GrowthScenarios.growWithDrift(rnd, db, 5, round / 10);
                miner.update(grown);
                compareRound(miner, grown, k, maxReg, previous, tally, setup + ", round " + round);
                db = grown;
            }
        }
        tally.require("fast incremental drift, 100-round chains");
    }
}

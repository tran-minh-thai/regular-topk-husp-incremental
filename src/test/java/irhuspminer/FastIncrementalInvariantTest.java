package irhuspminer;

import irhuspminer.fastcore.FastCoreConfig;
import irhuspminer.fastcore.FastIncrementalMiner;
import irhuspminer.regularity.GlobalDatabaseSize;
import irhuspminer.regularity.RegularityTracker;
import irhuspminer.utility.Pattern;
import irhuspminer.utility.SequenceUtility;
import org.junit.jupiter.api.Test;
import preprocessing.model.QSequence;
import preprocessing.model.SequenceDatabase;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The state the fast incremental miner carries from round to round, checked
 * after EVERY round against quantities recomputed from their definitions and
 * by exhaustive enumeration, not through any bound the miner computes:
 *
 * <ul>
 *   <li>the tree is closed under taking parents; every tracked node is
 *       regular, carries its exact utility, and its exact node bound -- the
 *       sum over the sequences holding it of its utility there plus the
 *       utility remaining after its earliest end -- which is what a touched
 *       node's update by differences must reproduce;</li>
 *   <li>every record is under a tracked node or the root;</li>
 *   <li>every one-step extension of a tracked node (or of the root) missing
 *       from the tree occurs nowhere, or is not regular, or the record under
 *       the node is at least the largest utility of a regular pattern at or
 *       below the extension.</li>
 * </ul>
 *
 * The same chains are also compared, round by round, with the
 * definition-based incremental miner, which shares no code with this one.
 * The number of missing extensions relying on a record is required to be
 * positive, so the record part cannot pass by never being met, and so is
 * the number among chains under the look-ahead bound, whose records may be
 * capped at the cut.
 */
class FastIncrementalInvariantTest {

    @Test
    void invariantHoldsAndTheReferenceIsMatchedAfterEveryRound() {
        int covered = 0;
        int coveredUnderLookAhead = 0;
        int adaptiveRoundsMinedFromScratch = 0;
        int rounds = 0;
        int referenceComparisons = 0;
        for (GrowthScenarios.Protocol protocol : GrowthScenarios.Protocol.values()) {
            Random rnd = new Random(20261001L + 420 + protocol.ordinal());
            for (int t = 0; t < 40; t++) {
                SequenceDatabase db = (t % 3 == 2)
                        ? GrowthScenarios.randomDatabase(rnd, 5 + rnd.nextInt(6), 12)
                        : GrowthScenarios.randomDatabase(rnd, 5 + rnd.nextInt(6), 5);
                int maxItem = (t % 3 == 2) ? 12 : 5;
                int k = 1 + rnd.nextInt(5);
                long maxReg = 2 + rnd.nextInt(4);
                int kPrime = rnd.nextBoolean() ? k : 2 * k;
                List<FastCoreConfig> configs = FastIncrementalDifferentialTest.configs();
                FastCoreConfig config = configs.get(rnd.nextInt(configs.size()));
                FastIncrementalMiner.Options opts = FastIncrementalDifferentialTest.options().get(rnd.nextInt(8));
                FastIncrementalMiner miner = new FastIncrementalMiner(db, k, maxReg, kPrime, config, opts);
                if (t % 4 == 3) {
                    // Every fourth chain is adaptive: rounds mined from scratch must leave records that cover
                    // what they cut, as updated rounds do.
                    miner.setRemineAboveTouchedFraction(0.2);
                }
                MiningResult reference = new IrhuspMinerStatic(db, k, maxReg, kPrime).mineFull();
                String setup = protocol + ", trial " + t + ", k=" + k + ", k'=" + kPrime + ", maxReg=" + maxReg + ", "
                        + config + ", " + opts;
                boolean lookAhead = config.bound == FastCoreConfig.Bound.LA_PEU;
                int c0 = new Checker(db, maxReg).check(miner.result(), setup + ", round 0");
                covered += c0;
                coveredUnderLookAhead += lookAhead ? c0 : 0;
                assertEquals(FastCoreTestSupport.ranked(reference), FastCoreTestSupport.ranked(miner.result()), setup);
                rounds++;
                referenceComparisons++;
                for (int round = 1; round <= 5; round++) {
                    SequenceDatabase grown = GrowthScenarios.grow(rnd, db, maxItem, protocol);
                    miner.update(grown);
                    adaptiveRoundsMinedFromScratch += miner.statistics().remined() ? 1 : 0;
                    reference = new IrhuspMinerIncremental(db, grown, k, maxReg, kPrime).mine(reference);
                    String where = setup + ", round " + round;
                    int c = new Checker(grown, maxReg).check(miner.result(), where);
                    covered += c;
                    coveredUnderLookAhead += lookAhead ? c : 0;
                    assertEquals(FastCoreTestSupport.ranked(reference), FastCoreTestSupport.ranked(miner.result()),
                            where + ": against the definition-based incremental miner");
                    rounds++;
                    referenceComparisons++;
                    db = grown;
                }
            }
        }
        System.out.println("fast incremental invariant: results=" + rounds + " referenceComparisons="
                + referenceComparisons + " missingExtensionsCoveredByRecord=" + covered
                + " ofWhichUnderTheLookAheadBound=" + coveredUnderLookAhead
                + " adaptiveRoundsMinedFromScratch=" + adaptiveRoundsMinedFromScratch);
        assertTrue(adaptiveRoundsMinedFromScratch > 0, "no adaptive round was mined from scratch, so its records were not checked");
        assertTrue(covered > 0, "no missing extension relied on a record, so records were not tested");
        // Under the look-ahead bound a record may be capped at the cut; such records must be met too.
        assertTrue(coveredUnderLookAhead > 0, "no missing extension relied on a record under the look-ahead bound");
    }

    /** Recomputes everything from the definitions, by enumeration over the given database. */
    static final class Checker {
        final SequenceDatabase db;
        final long maxReg;
        final GlobalDatabaseSize n;
        final List<Integer> items;
        final Map<Pattern, Double> subtreeMax = new HashMap<>();

        Checker(SequenceDatabase db, long maxReg) {
            this.db = db;
            this.maxReg = maxReg;
            this.n = new GlobalDatabaseSize(db.size());
            TreeSet<Integer> all = new TreeSet<>();
            for (QSequence s : db.allSequences()) {
                for (var e : s.getElements()) {
                    for (var it : e.getItems()) {
                        all.add(it.getItemId());
                    }
                }
            }
            this.items = new ArrayList<>(all);
        }

        int check(MiningResult r, String where) {
            Map<Pattern, CandidateNode> tree = r.getSurvivingTree();
            Map<Pattern, Double> records = r.getPrunedMax();
            for (Map.Entry<Pattern, CandidateNode> e : tree.entrySet()) {
                Pattern p = e.getKey();
                if (p.length() > 1) {
                    assertTrue(tree.containsKey(p.parent()), where + ": " + p + " tracked without its parent");
                }
                assertEquals(SequenceUtility.uDatabase(p, db), e.getValue().getUSD(), 0.0, where + ": utility of " + p);
                assertEquals(nodeBound(p), e.getValue().getTsuSD(), 0.0, where + ": node bound of " + p);
                assertTrue(isRegular(p), where + ": tracked " + p + " is not regular");
            }
            for (Pattern key : records.keySet()) {
                assertTrue(key.isEmpty() || tree.containsKey(key), where + ": record under untracked " + key);
            }
            int covered = 0;
            List<Pattern> parents = new ArrayList<>(tree.keySet());
            parents.add(Pattern.empty());
            for (Pattern parent : parents) {
                for (Pattern child : IrhuspMinerStatic.generateExtensions(parent, items)) {
                    if (tree.containsKey(child) || !occurs(child) || !isRegular(child)) {
                        continue;
                    }
                    double needed = subtreeMax(child);
                    Double record = records.get(parent);
                    assertTrue(record != null && record >= needed, where + ": " + child + " is regular and missing, "
                            + "its subtree reaches " + needed + ", the record under " + parent + " is " + record);
                    covered++;
                }
            }
            return covered;
        }

        /** Over the sequences holding p: its utility there plus everything after its earliest end. */
        double nodeBound(Pattern p) {
            double sum = 0;
            for (QSequence s : db.allSequences()) {
                int[] ends = SequenceUtility.extensionPositions(p, s);
                if (ends.length == 0) {
                    continue;
                }
                sum += SequenceUtility.u(p, s) + SequenceUtility.remainingUtility(p.extensionItem(), ends[0], s);
            }
            return sum;
        }

        double subtreeMax(Pattern p) {
            Double cached = subtreeMax.get(p);
            if (cached != null) {
                return cached;
            }
            double best = 0.0;
            if (occurs(p)) {
                if (isRegular(p)) {
                    best = SequenceUtility.uDatabase(p, db);
                }
                for (Pattern child : IrhuspMinerStatic.generateExtensions(p, items)) {
                    best = Math.max(best, subtreeMax(child));
                }
            }
            subtreeMax.put(p, best);
            return best;
        }

        boolean occurs(Pattern p) {
            for (QSequence s : db.allSequences()) {
                if (SequenceUtility.occursIn(p, s)) {
                    return true;
                }
            }
            return false;
        }

        boolean isRegular(Pattern p) {
            RegularityTracker tracker = new RegularityTracker();
            int index = 1;
            for (QSequence s : db.allSequences()) {
                if (SequenceUtility.occursIn(p, s)) {
                    tracker.insertOccurrence(index);
                }
                index++;
            }
            return tracker.hasAnyOccurrence() && tracker.reg(n) <= maxReg;
        }
    }
}

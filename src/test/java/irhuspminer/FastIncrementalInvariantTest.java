// SPDX-License-Identifier: MIT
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

    /**
     * The record part of the invariant the correctness argument carries between rounds, in the form the look-ahead
     * record needs, under the default options (record reset, selective re-expansion, strategy 2, the registered cost
     * selector), which the test above never draws: after every round of chains that grow by new sequences only, for
     * every tracked node B (or the root) and every one-step extension A of B missing from the tree, A occurs nowhere,
     * or A is not regular, or every regular pattern at or below A has utility at most the record under B.
     *
     * <p>Each chain runs under the PEU bound, the look-ahead bound, and the look-ahead bound with co-occurrence values.
     * The stronger form, record at least the node bound of A, is counted and not required, because the code does not
     * keep it: the candidate bound PEU(B, i) recorded for a cut before projecting does not dominate the node bound of
     * A = B + i, which may take a later, larger occurrence of i into the utility of A and count it again in the utility
     * remaining after the earliest end; and a look-ahead record min(PEU, c) can lie below both. That count must be
     * positive under every configuration, so the cases the weaker form exists for are met, and so must the number of
     * missing extensions covered by a record at all. The number of candidates the per-candidate path cut is printed;
     * these chains do not meet that case, which the next test is built for.
     */
    @Test
    void everyRegularPatternBelowACutBranchIsBoundedByTheRecord_defaultOptionsNewSequencesOnly() {
        List<FastCoreConfig> configs = List.of(FastCoreConfig.baseline(),
                new FastCoreConfig(false, FastCoreConfig.Bound.LA_PEU, true), FastCoreConfig.full());
        int[] rounds = new int[configs.size()];
        int[] covered = new int[configs.size()];
        int[] coveredOnlyByTheWeakerForm = new int[configs.size()];
        long[] perCandidateCuts = new long[configs.size()];
        Random rnd = new Random(20261005L);
        for (int t = 0; t < 300; t++) {
            int maxItem = (t % 3 == 2) ? 12 : 5;
            SequenceDatabase initial = GrowthScenarios.randomDatabase(rnd, 5 + rnd.nextInt(6), maxItem);
            int k = 1 + rnd.nextInt(5);
            long maxReg = 2 + rnd.nextInt(4);
            List<SequenceDatabase> chain = new ArrayList<>();
            chain.add(initial);
            for (int round = 1; round <= 6; round++) {
                chain.add(GrowthScenarios.grow(rnd, chain.get(round - 1), maxItem,
                        GrowthScenarios.Protocol.NEW_CUSTOMERS_ONLY));
            }
            for (int c = 0; c < configs.size(); c++) {
                FastCoreConfig config = configs.get(c);
                FastIncrementalMiner miner = new FastIncrementalMiner(initial, k, maxReg, k, config,
                        FastIncrementalMiner.Options.all());
                String setup = "trial " + t + ", k=" + k + ", maxReg=" + maxReg + ", " + config;
                for (int round = 0; round < chain.size(); round++) {
                    if (round > 0) {
                        miner.update(chain.get(round));
                        perCandidateCuts[c] += miner.statistics().perCandidateCutByBound();
                    }
                    Checker checker = new Checker(chain.get(round), maxReg);
                    covered[c] += checker.check(miner.result(), setup + ", round " + round);
                    coveredOnlyByTheWeakerForm[c] += checker.coveredOnlyByTheWeakerForm;
                    rounds[c]++;
                }
            }
        }
        for (int c = 0; c < configs.size(); c++) {
            System.out.println("record bounds every regular pattern below a cut branch, default options, new "
                    + "sequences only, " + configs.get(c) + ": rounds=" + rounds[c] + " missingExtensionsCoveredByRecord="
                    + covered[c] + " ofWhichTheRecordIsBelowTheExtensionsNodeBound=" + coveredOnlyByTheWeakerForm[c]
                    + " perCandidateCutsRecorded=" + perCandidateCuts[c]);
            assertTrue(covered[c] > 0, configs.get(c) + ": no missing extension relied on a record");
        }

        for (int c = 0; c < configs.size(); c++) {
            assertTrue(coveredOnlyByTheWeakerForm[c] > 0, configs.get(c) + ": no record lay below the node bound of "
                    + "the extension it covers, so the case the weaker form exists for was never met");
        }
    }

    /**
     * The per-candidate path of the cost selector (the update's step C, after the selector chose to read a parent's
     * loose candidates one by one): a candidate is evaluated once, left for reading because its bound over the unread
     * sequences reaches the cut, and evaluated again when its turn comes. Reading the parent's earlier candidates can
     * raise the threshold in between, and the same bound may then lie below the cut; the candidate is cut, and the
     * bound must be recorded under the parent, or the candidate's subtree is missing from the tree with no record
     * covering it. Chains of new sequences whose profits rise round after round meet the case; after every round the
     * invariant is checked from the definitions and the top-k compared with mining from scratch, and the case must be
     * met, or the record written there was never checked.
     */
    @Test
    void aCandidateCutOnThePerCandidatePathIsRecordedUnderItsParent() {
        long rounds = 0;
        long perCandidatePaths = 0;
        long perCandidateCuts = 0;
        long roundsWithACut = 0;
        long covered = 0;
        for (long seed = 0; seed < 1500; seed++) {
            Random rnd = new Random(20261017L + seed);
            int maxItem = 3 + rnd.nextInt(8);
            SequenceDatabase db = GrowthScenarios.randomDatabase(rnd, 6 + rnd.nextInt(20), maxItem);
            int k = 1 + rnd.nextInt(6);
            long maxReg = 3 + rnd.nextInt(10);
            FastIncrementalMiner miner = new FastIncrementalMiner(db, k, maxReg, k, FastCoreConfig.baseline(),
                    FastIncrementalMiner.Options.all());
            String setup = "seed " + seed + ", k=" + k + ", maxReg=" + maxReg;
            for (int round = 1; round <= 10; round++) {
                SequenceDatabase grown = GrowthScenarios.growWithRisingProfits(rnd, db, maxItem, 5 + 10 * round);
                miner.update(grown);
                String where = setup + ", round " + round;
                covered += new Checker(grown, maxReg).check(miner.result(), where);
                assertEquals(FastCoreTestSupport.ranked(
                                new irhuspminer.fastcore.FastTopKMiner(grown, k, maxReg, FastCoreConfig.baseline()).mineFull()),
                        FastCoreTestSupport.ranked(miner.result()), where + ": against mining from scratch");
                long cuts = miner.statistics().perCandidateCutByBound();
                perCandidateCuts += cuts;
                roundsWithACut += cuts > 0 ? 1 : 0;
                perCandidatePaths += miner.statistics().selectorPerCandidate();
                rounds++;
                db = grown;
            }
        }
        System.out.println("per-candidate path: rounds=" + rounds + " perCandidatePaths=" + perCandidatePaths
                + " candidatesCutThere=" + perCandidateCuts + " roundsWithSuchACut=" + roundsWithACut
                + " missingExtensionsCoveredByRecord=" + covered);
        assertTrue(perCandidateCuts > 0, "the per-candidate path never cut a candidate, so its record was not checked");
    }

    /** Recomputes everything from the definitions, by enumeration over the given database. */
    static final class Checker {
        final SequenceDatabase db;
        final long maxReg;
        final GlobalDatabaseSize n;
        final List<Integer> items;
        final Map<Pattern, Double> subtreeMax = new HashMap<>();
        /** Missing extensions of the last check whose record lies below their node bound (the stronger form fails). */
        int coveredOnlyByTheWeakerForm;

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
            coveredOnlyByTheWeakerForm = 0;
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
                    if (record < nodeBound(child)) {
                        coveredOnlyByTheWeakerForm++;
                    }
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

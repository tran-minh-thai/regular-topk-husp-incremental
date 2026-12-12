// SPDX-License-Identifier: MIT
package irhuspminer;

import irhuspminer.fastcore.FastCoreConfig;
import irhuspminer.fastcore.FastIncrementalMiner;
import irhuspminer.fastcore.FastIncrementalMiner.SelectorDecision;
import irhuspminer.fastcore.FastIncrementalMiner.SelectorRule;
import irhuspminer.fastcore.FastTopKMiner;
import org.junit.jupiter.api.Test;
import preprocessing.model.SequenceDatabase;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The selector's rules and the two-path measurement, on databases that grow by new sequences only.
 *
 * <ul>
 *   <li>Every rule gives the top-k of mining from scratch in every round, and decides by its definition.</li>
 *   <li>The measurement changes nothing: with it on and off, the top-k, the statistics (every counter, the reads
 *       included) and the tree and record sizes are the same in every round.</li>
 *   <li>Its count of a re-expansion is exact: counted right before a re-expansion the selector chose, it equals the
 *       reads that re-expansion makes at the parent's level. Reading the candidates reads at most b.</li>
 *   <li>The registered rule is the one experiments/campaign.json names, and is 2a &lt;= b.</li>
 * </ul>
 */
class SelectorTwoPathTest {

    /**
     * The rule was registered as 2a <= b (decision of 2026-10-04, before any run on the held-out data); the code and
     * the campaign file must both say so, so a run of the campaign cannot use another rule without failing here.
     */
    @Test
    void theRegisteredRuleIsTheOneTheCampaignNames() throws Exception {
        String campaign = new String(Files.readAllBytes(Paths.get("experiments", "campaign.json")),
                StandardCharsets.UTF_8);
        Matcher m = Pattern.compile("\"selector_rule\"\\s*:\\s*\"([^\"]*)\"").matcher(campaign);
        assertTrue(m.find(), "experiments/campaign.json has no selector_rule");
        String named = m.group(1);
        assertTrue(!m.find(), "experiments/campaign.json names selector_rule more than once");
        assertEquals("2a<=b", named, "experiments/campaign.json selector_rule");
        assertEquals(named, SelectorRule.REGISTERED.label, "SelectorRule.REGISTERED against experiments/campaign.json");
        assertEquals(SelectorRule.REGISTERED, FastIncrementalMiner.Options.all().selectorRule,
                "the default options use the registered rule");
        assertTrue(SelectorRule.REGISTERED.reexpand(2, 4, false) && !SelectorRule.REGISTERED.reexpand(2, 3, false)
                && SelectorRule.REGISTERED.reexpand(2, 4, true) && !SelectorRule.REGISTERED.reexpand(2, 3, true),
                "2a <= b at the root and elsewhere, with its boundary");
    }

    private static final int MAX_ITEM = 5;
    private static final int ROUNDS = 8;

    private static FastIncrementalMiner.Options withRule(SelectorRule rule) {
        return new FastIncrementalMiner.Options(true, true, true, true, true, true, true, rule);
    }

    private interface Chain {
        void round(int trial, int round, SequenceDatabase db, int k, long maxReg);
    }

    private static void chains(long seed, int trials, Chain chain) {
        Random rnd = new Random(seed);
        for (int t = 0; t < trials; t++) {
            SequenceDatabase db = GrowthScenarios.randomDatabase(rnd, 4 + rnd.nextInt(6), MAX_ITEM);
            int k = 1 + rnd.nextInt(4);
            long maxReg = 2 + rnd.nextInt(6);
            chain.round(t, 0, db, k, maxReg);
            for (int r = 1; r <= ROUNDS; r++) {
                db = GrowthScenarios.grow(rnd, db, MAX_ITEM, GrowthScenarios.Protocol.NEW_CUSTOMERS_ONLY);
                chain.round(t, r, db, k, maxReg);
            }
        }
    }

    @Test
    void everyRuleMatchesMiningFromScratchAndDecidesByItsDefinition() {
        for (SelectorRule rule : SelectorRule.values()) {
            for (FastCoreConfig config : new FastCoreConfig[] {FastCoreConfig.baseline(), FastCoreConfig.full()}) {
                List<SelectorDecision> log = new ArrayList<>();
                FastIncrementalMiner[] miner = new FastIncrementalMiner[1];
                long[] tally = new long[3];
                chains(20261004L + rule.ordinal(), 200, (t, r, db, k, maxReg) -> {
                    if (r == 0) {
                        miner[0] = new FastIncrementalMiner(db, k, maxReg, k, config, withRule(rule));
                        miner[0].setSelectorLog(log);
                        return;
                    }
                    log.clear();
                    miner[0].update(db);
                    MiningResult scratch = new FastTopKMiner(db, k, maxReg, FastCoreConfig.baseline()).mineFull();
                    assertEquals(FastCoreTestSupport.ranked(scratch), FastCoreTestSupport.ranked(miner[0].result()),
                            rule.label + " trial " + t + " round " + r);
                    for (SelectorDecision d : log) {
                        assertEquals(rule.reexpand(d.a, d.b, d.root), d.reexpand, rule.label + ": decision");
                        long fixed = d.root ? d.a : 2 * d.a;
                        boolean expected = rule == SelectorRule.A_LE_B ? d.a <= d.b
                                : rule == SelectorRule.TWO_A_LE_B ? 2 * d.a <= d.b : fixed <= d.b;
                        assertEquals(expected, d.reexpand, rule.label + ": decision by the definition");
                        tally[d.reexpand ? 0 : 1]++;
                    }
                    tally[2]++;
                });
                System.out.println("rule " + rule.label + " " + config + ": rounds " + tally[2] + ", re-expand " + tally[0]
                        + ", read " + tally[1]);
                assertTrue(tally[0] > 0 && tally[1] > 0, rule.label + ": both paths must be taken");
            }
        }
    }

    /**
     * Development data, random part: the unchanged-sequence reads over the same chains under every rule and the two
     * pure paths (always re-expand: selector off; always read: record reset off). Printed for the rule evaluation; the
     * only requirement is that every variant ran the same rounds.
     */
    @Test
    void unchangedReadsOfEveryRuleOnRandomChains() {
        java.util.Map<String, FastIncrementalMiner.Options> variants = new java.util.LinkedHashMap<>();
        for (SelectorRule rule : SelectorRule.values()) {
            variants.put("rule " + rule.label, withRule(rule));
        }
        variants.put("always re-expand", new FastIncrementalMiner.Options(true, true, true, true, true, true, false));
        variants.put("always read", new FastIncrementalMiner.Options(true, true, true, false, true, true, true));
        StringBuilder line = new StringBuilder("random chains, unchanged-sequence reads:");
        long rounds = -1;
        for (java.util.Map.Entry<String, FastIncrementalMiner.Options> v : variants.entrySet()) {
            FastIncrementalMiner[] miner = new FastIncrementalMiner[1];
            long[] tally = new long[5];
            List<SelectorDecision> log = new ArrayList<>();
            chains(20261007L, 300, (t, r, db, k, maxReg) -> {
                if (r == 0) {
                    miner[0] = new FastIncrementalMiner(db, k, maxReg, k, FastCoreConfig.full(), v.getValue());
                    miner[0].setSelectorLog(log);
                    return;
                }
                log.clear();
                miner[0].update(db);
                tally[0] += miner[0].statistics().ndbSequenceVisits();
                tally[1]++;
                for (SelectorDecision d : log) {
                    tally[2]++;
                    tally[3] += d.root ? 1 : 0;
                    tally[4] += d.root && d.a <= d.b && d.b < 2 * d.a ? 1 : 0;
                }
            });
            line.append(" [").append(v.getKey()).append(": decisions ").append(tally[2]).append(", at the root ")
                    .append(tally[3]).append(", of which a <= b < 2a ").append(tally[4]).append(']');
            if (rounds >= 0) {
                assertEquals(rounds, tally[1], v.getKey() + ": rounds");
            }
            rounds = tally[1];
            line.append(' ').append(v.getKey()).append('=').append(tally[0]);
        }
        System.out.println(line + " over " + rounds + " rounds");
        assertTrue(rounds > 0);
    }

    @Test
    void theMeasurementChangesNothing() {
        for (FastCoreConfig config : new FastCoreConfig[] {FastCoreConfig.baseline(), FastCoreConfig.full(),
                new FastCoreConfig(false, FastCoreConfig.Bound.LA_PEU, true)}) {
            FastIncrementalMiner[] pair = new FastIncrementalMiner[2];
            long[] rounds = {0};
            chains(20261005L, 200, (t, r, db, k, maxReg) -> {
                if (r == 0) {
                    pair[0] = new FastIncrementalMiner(db, k, maxReg, k, config, FastIncrementalMiner.Options.all());
                    pair[1] = new FastIncrementalMiner(db, k, maxReg, k, config, FastIncrementalMiner.Options.all());
                    pair[1].setTwoPathMeasurement(true);
                    return;
                }
                pair[0].update(db);
                pair[1].update(db);
                String where = config + " trial " + t + " round " + r;
                assertEquals(FastCoreTestSupport.ranked(pair[0].result()), FastCoreTestSupport.ranked(pair[1].result()), where);
                assertEquals(pair[0].statistics().toString(), pair[1].statistics().toString(), where + ": statistics");
                rounds[0]++;
            });
            assertTrue(rounds[0] > 0);
        }
    }

    @Test
    void theCountOfAReexpansionIsExactAndReadingReadsAtMostB() {
        List<SelectorDecision> log = new ArrayList<>();
        FastIncrementalMiner[] miner = new FastIncrementalMiner[1];
        long[] tally = new long[5];
        long[] phaseChecked = new long[2];
        for (FastCoreConfig config : new FastCoreConfig[] {FastCoreConfig.baseline(), FastCoreConfig.full()}) {
            chains(20261006L, 300, (t, r, db, k, maxReg) -> {
                if (r == 0) {
                    miner[0] = new FastIncrementalMiner(db, k, maxReg, k, config, FastIncrementalMiner.Options.all());
                    miner[0].setTwoPathMeasurement(true);
                    miner[0].setSelectorLog(log);
                    return;
                }
                log.clear();
                miner[0].update(db);
                long pathReads = 0;
                for (SelectorDecision d : log) {
                    if (d.readsTaken >= 0) {
                        assertTrue(d.pathNs >= 0, "time of the path taken");
                        assertTrue(d.pathUnchangedReads >= d.readsTaken, "every depth holds at least the parent's level");
                        assertTrue(d.pathTouchedReads >= 0, "touched reads of the path taken");
                        pathReads += d.pathUnchangedReads + d.pathTouchedReads;
                        if (d.reexpand) {
                            long phases = 0;
                            for (long ph : d.phaseNs) {
                                assertTrue(ph >= 0, "a phase of a re-expansion is never negative");
                                phases += ph;
                            }
                            assertTrue(phases <= d.pathNs, "the phases fit in the path: " + phases + " > " + d.pathNs);
                            assertTrue(d.candidatesCollected >= 0 && d.nodesCreated >= 0, "phase counts");
                            phaseChecked[0]++;
                            phaseChecked[1] += d.phaseNs[4] > 0 ? 1 : 0;
                        } else {
                            assertEquals(null, d.phaseNs, "reading the candidates has no re-expansion phases");
                        }
                    } else {
                        assertEquals(-1, d.pathNs, "a path never taken has no time");
                    }
                }
                var st = miner[0].statistics();
                assertTrue(pathReads <= st.ldbSequenceVisits() + st.ndbSequenceVisits(),
                        "the paths read no more than the round");
                for (SelectorDecision d : log) {
                    String where = config + " trial " + t + " round " + r + " parent " + d.parent;
                    assertEquals(d.b, d.readCandidatesCounted, where + ": reading the candidates is counted as b");
                    assertTrue(d.reexpandReadsCounted >= (d.root ? d.a : 2 * d.a),
                            where + ": a re-expansion reads at least its fixed part");
                    if (d.reexpand) {
                        if (d.readsTaken < 0) {
                            tally[4]++; // the parent left the tree before step D
                            continue;
                        }
                        assertEquals(d.reexpandReadsCountedBeforeTaken, d.readsTaken, where + ": counted against read");
                        tally[0]++;
                        tally[2] += d.reexpandReadsCountedBeforeTaken == d.reexpandReadsCounted ? 1 : 0;
                    } else {
                        assertTrue(d.readsTaken >= 0 && d.readsTaken <= d.b, where + ": reads " + d.readsTaken + ", b " + d.b);
                        tally[1]++;
                        tally[3] += d.readsTaken == d.b ? 1 : 0;
                    }
                }
            });
        }
        System.out.println("phases checked on " + phaseChecked[0] + " re-expansions, " + phaseChecked[1]
                + " with a subtree expanded");
        assertTrue(phaseChecked[0] > 0, "no re-expansion phase was checked");
        System.out.println("two-path measurement: re-expansions checked " + tally[0] + " (count at the decision equal to "
                + "the count before taking it: " + tally[2] + "), candidate reads checked " + tally[1] + " (equal to b: "
                + tally[3] + "), re-expansions never taken " + tally[4]);
        assertTrue(tally[0] > 0 && tally[1] > 0, "both paths must be checked");
    }
}

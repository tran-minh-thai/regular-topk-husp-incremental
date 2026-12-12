// SPDX-License-Identifier: MIT
package irhuspminer;

import irhuspminer.utility.Pattern;
import org.junit.jupiter.api.Test;
import preprocessing.model.QSequence;
import preprocessing.model.SequenceDatabase;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Every counter checked against a value worked out BY HAND from its
 * definition (see MinerWorkCounters), on two databases small enough to
 * follow every step. The arithmetic is written next to each expected value,
 * so a disagreement can be traced to either the code or the hand count.
 *
 * Utilities are quantity 1 times the unit profit. The tightened bound of a
 * single item in a sequence is its utility plus everything after it; a
 * pattern that cannot be embedded in a sequence contributes zero there.
 */
class MinerWorkCountersTest {

    private static final int A = 1;
    private static final int B = 2;
    private static final int C = 3;
    private static final int D = 4;

    /**
     * Round 1: c1 = &lt;{a:10}&gt;, c2 = &lt;{a:10}&gt;, c3 = &lt;{c:15}&gt;.
     * Round 2: c1 gets {c:1} appended, c4 = &lt;{c:1}&gt; is added. k = 1, maxReg = 2.
     * The threshold drops (20 to 17) and discovery alone finds the new top-1.
     */
    @Test
    void countersOfTheThresholdDropCounterexample() {
        Map<String, QSequence> m = new LinkedHashMap<>();
        m.put("c1", new QSequence("c1", Arrays.asList(GrowthScenarios.element(1, A, 1, 10))));
        m.put("c2", new QSequence("c2", Arrays.asList(GrowthScenarios.element(1, A, 1, 10))));
        m.put("c3", new QSequence("c3", Arrays.asList(GrowthScenarios.element(1, C, 1, 15))));
        SequenceDatabase sd = new SequenceDatabase(m);
        Map<String, QSequence> m2 = new LinkedHashMap<>(m);
        m2.put("c1", new QSequence("c1", Arrays.asList(
                GrowthScenarios.element(1, A, 1, 10), GrowthScenarios.element(2, C, 1, 1))));
        m2.put("c4", new QSequence("c4", Arrays.asList(GrowthScenarios.element(1, C, 1, 1))));
        SequenceDatabase sdPrime = new SequenceDatabase(m2);

        // --- Static round on 3 sequences, no update, so every visit is NDB. ---
        // root expanded; <a>: bound 10+10 = 20, regular (gaps 1,1,2), u = 20, admitted, theta = 20;
        // its children <a><a>, <a><c>, <a,c> all have bound 0, cut and NOT recorded (zero bound);
        // <c>: bound 15 < 20, cut and recorded under the root.
        IrhuspMinerStatic staticMiner = new IrhuspMinerStatic(sd, 1, 2);
        MiningResult prior = staticMiner.mineFull();
        MinerWorkCounters s = staticMiner.counters();
        assertEquals(5, s.tsuEvaluations(), "bounds of <a>, <a><a>, <a><c>, <a,c>, <c>");
        assertEquals(2, s.nodesExpanded(), "the root and <a>");
        assertEquals(0, s.ldbSequenceScans(), "static mining without an update has no LDB side");
        assertEquals(5 * 3 + 3 + 3, s.ndbSequenceScans(), "5 bounds, plus occurrences and utility of <a>, over 3 sequences");
        assertEquals(0, s.reexpandedParents());
        assertEquals(0, s.thresholdDropRounds());
        assertEquals(1, s.treeSize(), "only <a> survives");
        assertEquals(1, s.prunedMaxEntries(), "the root, holding the bound 15 of <c>");
        assertEquals(15.0, prior.getPrunedMax().get(Pattern.empty()), 0.0);

        // --- Incremental round on 4 sequences; LDB = {c1, c4}, NDB = {c2, c3}. ---
        // A: <a> is touched (found in c1, the first LDB sequence: 1 LDB visit), rescanned:
        //    bound 11+10 = 21, occurrences {1,2}, reg = 5-2 = 3 > 2, u = 20; 3 passes x (2 LDB + 2 NDB).
        //    No tracked node is regular, so the floor is 0 < 20: a threshold-drop round.
        // B: <a> is cut on regularity, not recorded.
        // C: root expanded over the update's items {a, c}:
        //    <a>: bound 21, then occurrences, not regular: 2 passes;
        //    <c>: bound 1+15+1 = 17, occurrences {1,3,4} reg 2, u 17: 3 passes, admitted, theta = 17;
        //         <c> expanded: <c><a>, <c><c> have bound 0, cut and not recorded: 2 passes.
        // D: the root's record 15 < max(0, 17): carried forward, no re-expansion.
        IrhuspMinerIncremental incremental = new IrhuspMinerIncremental(sd, sdPrime, 1, 2);
        MiningResult updated = incremental.mine(prior);
        MinerWorkCounters c = incremental.counters();
        assertEquals(1 + 1 + 1 + 2, c.tsuEvaluations(), "rescan of <a>; <a> and <c> in discovery; two children of <c>");
        assertEquals(2, c.nodesExpanded(), "the root as a discovery frontier, and <c>");
        assertEquals(1 + 3 * 2 + 2 * 2 + 3 * 2 + 2 * 2, c.ldbSequenceScans(),
                "touched test 1; rescan 3 passes; discovered <a> 2 passes, <c> 3 passes, its children 2 passes; 2 LDB sequences each");
        assertEquals(3 * 2 + 2 * 2 + 3 * 2 + 2 * 2, c.ndbSequenceScans(), "the same passes over the 2 NDB sequences");
        assertEquals(0, c.reexpandedParents());
        assertEquals(1, c.thresholdDropRounds());
        assertEquals(1, c.treeSize(), "only <c> survives");
        assertEquals(1, c.prunedMaxEntries(), "the root's record, carried forward");
        assertEquals(List.of(pattern(C)), patterns(updated));
    }

    /**
     * Round 1: c1 = &lt;{a:10}&gt;, c2 = &lt;{a:10, b:5}&gt;, c3 = &lt;{b:10}&gt;.
     * Round 2: c4 = &lt;{d:1}&gt; is added. k = 1, maxReg = 2.
     * &lt;b&gt; is regular in both rounds but was cut on its bound in round 1. The
     * update does not touch it, so discovery cannot find it; only the record
     * under the root can. This is the case that exercises re-expansion.
     */
    @Test
    void countersOfARoundThatNeedsReexpansion() {
        Map<String, QSequence> m = new LinkedHashMap<>();
        m.put("c1", new QSequence("c1", Arrays.asList(GrowthScenarios.element(1, A, 1, 10))));
        m.put("c2", new QSequence("c2", Arrays.asList(GrowthScenarios.element(1, A, 1, 10, B, 1, 5))));
        m.put("c3", new QSequence("c3", Arrays.asList(GrowthScenarios.element(1, B, 1, 10))));
        SequenceDatabase sd = new SequenceDatabase(m);
        Map<String, QSequence> m2 = new LinkedHashMap<>(m);
        m2.put("c4", new QSequence("c4", Arrays.asList(GrowthScenarios.element(1, D, 1, 1))));
        SequenceDatabase sdPrime = new SequenceDatabase(m2);

        // --- Static round on 3 sequences. ---
        // <a>: bound 10 + (10+5) = 25, occurrences {1,2} reg 2, u 20, theta = 20; expanded:
        //   <a><a>, <a><b>: bound 0, not recorded; <a,b>: bound 10+5 = 15 < 20, recorded under <a>.
        // <b>: bound 5+10 = 15 < 20, recorded under the root.
        IrhuspMinerStatic staticMiner = new IrhuspMinerStatic(sd, 1, 2);
        MiningResult prior = staticMiner.mineFull();
        MinerWorkCounters s = staticMiner.counters();
        assertEquals(5, s.tsuEvaluations(), "<a>, <a><a>, <a><b>, <a,b>, <b>");
        assertEquals(2, s.nodesExpanded(), "the root and <a>");
        assertEquals(0, s.ldbSequenceScans());
        assertEquals(5 * 3 + 3 + 3, s.ndbSequenceScans());
        assertEquals(1, s.treeSize());
        assertEquals(2, s.prunedMaxEntries(), "<a> holding 15 for <a,b>, the root holding 15 for <b>");
        assertEquals(15.0, prior.getPrunedMax().get(pattern(A)), 0.0);
        assertEquals(15.0, prior.getPrunedMax().get(Pattern.empty()), 0.0);

        // --- Incremental round on 4 sequences; LDB = {c4}, NDB = {c1, c2, c3}. ---
        // A: <a> untouched (1 LDB visit, no rescan); reg = 5-2 = 3 > 2. Floor 0 < 20: a drop round.
        // B: <a> cut on regularity.
        // C: root expanded over the update's items {d}: <d> bound 1, occurrences {4}, reg 4: 2 passes.
        // D: the record under <a> is dropped (<a> is not in the tree and not regular);
        //    the root's record 15 >= max(0, 0): the root is re-expanded over {a, b, d}:
        //      <a>: bound 25, not regular: 2 passes;
        //      <b>: bound 15, occurrences {2,3} reg 2, u 15: 3 passes, admitted, theta = 15; expanded:
        //           <b><a>, <b><b>, <b><d>, <b,d> have bound 0: 4 passes, not recorded;
        //      <d>: bound 1 < 15: 1 pass, recorded under the root.
        IrhuspMinerIncremental incremental = new IrhuspMinerIncremental(sd, sdPrime, 1, 2);
        MiningResult updated = incremental.mine(prior);
        MinerWorkCounters c = incremental.counters();
        assertEquals(1 + 1 + 1 + 4 + 1, c.tsuEvaluations(), "<d> in discovery; <a>, <b>, four children of <b>, <d> in re-expansion");
        assertEquals(3, c.nodesExpanded(), "the root in discovery, the root re-expanded, and <b>");
        assertEquals(1 + 2 + 2 + 3 + 4 + 1, c.ldbSequenceScans(), "touched test 1, then 12 passes over the one LDB sequence");
        assertEquals(3 * (2 + 2 + 3 + 4 + 1), c.ndbSequenceScans(), "the same 12 passes over the 3 NDB sequences");
        assertEquals(1, c.reexpandedParents(), "the root");
        assertEquals(1, c.thresholdDropRounds());
        assertEquals(1, c.treeSize(), "only <b> survives");
        assertEquals(1, c.prunedMaxEntries(), "the root, now holding the bound 1 of <d>");
        assertEquals(1.0, updated.getPrunedMax().get(Pattern.empty()), 0.0);
        assertEquals(List.of(pattern(B)), patterns(updated));
    }

    private static Pattern pattern(int item) {
        return new Pattern(List.of(List.of(item)));
    }

    private static List<Pattern> patterns(MiningResult r) {
        return r.getTopK().stream().map(CandidateNode::getPattern).collect(java.util.stream.Collectors.toList());
    }
}

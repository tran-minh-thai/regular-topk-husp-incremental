#!/usr/bin/env python3
# SPDX-License-Identifier: MIT
"""Check that the tests of the experiment runner REJECT wrong implementations.

Each fault below is injected into the runner one at a time, the runner's
tests are run, and they must fail. The first two are the refusal of a split
that extends an earlier sequence; the next four are the faults the work
order names (a row written under the wrong arm, the top-k compared as a set,
round 0 left out, the loading of a batch timed); the others are other ways an
arm's rows could come from something other than the arm.

The engine -- landing checks, restoring the sources, the report -- is shared
and lives in fault_injection.py.

Usage, from the repository root (the directory holding pom.xml):
    python3 tools/verify_runner_tests_reject_faults.py [--report-dir DIR]
"""

import argparse
import pathlib
import sys

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import fault_injection  # noqa: E402

RUNNER = "src/main/java/experiments/ExperimentRunner.java"
ARMS = "src/main/java/experiments/Arm.java"
SOURCE = "src/main/java/experiments/BatchSource.java"
ANATOMY = "src/main/java/experiments/ThresholdDropAnatomy.java"
MINER = "src/main/java/irhuspminer/fastcore/FastIncrementalMiner.java"
INTSET = "src/main/java/irhuspminer/fastcore/IntHashSet.java"
TEST_SELECTOR = "ExperimentRunnerTest,BatchSourceGrowthTest,ThresholdDropAnatomyTest,PreviousThresholdCertificateTest,RoundChoiceTest,ProjectionCacheTest,IrregularMemoTest,RecordDiagnosticsTest,IntHashSetTest"

INJECTIONS = [
    {
        "name": "regularity-gain-does-not-stop-the-run",
        "file": RUNNER,
        "find": "        if (firstRegularityGain >= 0) {",
        "replace": "        if (false) {",
        "expected_matches": 1,
        "what": "lets a round in which an item turned regular pass, so a broken growth model goes unreported",
    },
    {
        "name": "increment-extending-a-sequence-accepted",
        "file": SOURCE,
        "find": "                    if (earlier.contains(r.getCustomerId())) {",
        "replace": "                    if (false) {",
        "expected_matches": 1,
        "what": "accepts a split whose increment extends a sequence of an earlier part",
    },
    {
        "name": "only-the-initial-part-counts-as-earlier",
        "file": SOURCE,
        "find": "            earlier.addAll(ids);",
        "replace": "            if (i == 0) earlier.addAll(ids);",
        "expected_matches": 1,
        "what": "refuses extensions of the initial part only, not of a sequence an earlier increment added",
    },
    {
        "name": "row-written-under-another-arm",
        "file": RUNNER,
        "find": "        f.add(cell.arm.label);\n        f.add(cell.arm.config.bound.name());",
        "replace": "        f.add(Arm.T3.label);\n        f.add(cell.arm.config.bound.name());",
        "expected_matches": 1,
        "what": "writes every invariant row under the label T3, whatever arm produced it",
    },
    {
        "name": "static-arm-run-with-another-configuration",
        "file": RUNNER,
        "find": "FastTopKMiner miner = new FastTopKMiner(db, k, rho, kPrime, arm.config);",
        "replace": "FastTopKMiner miner = new FastTopKMiner(db, k, rho, kPrime, irhuspminer.fastcore.FastCoreConfig.baseline());",
        "expected_matches": 1,
        "what": "runs every mining-from-scratch arm with the configuration of T1, so T1-EUCS rows come from T1",
    },
    {
        "name": "arm-defined-with-the-wrong-options",
        "file": ARMS,
        "find": "            new FastIncrementalMiner.Options(true, true, true, false, true), FastIncrementalMiner.Update.DROP_AWARE, 1.0, true),",
        "replace": "            FastIncrementalMiner.Options.all(), FastIncrementalMiner.Update.DROP_AWARE, 1.0, true),",
        "expected_matches": 1,
        "what": "defines the arm without record reset with every option on, so its rows are those of T3",
    },
    {
        "name": "top-k-compared-as-a-set",
        "file": RUNNER,
        "find": "            for (String s : ranked) {\n                md.update(s.getBytes(StandardCharsets.UTF_8));",
        "replace": "            List<String> sorted = new ArrayList<>(ranked);\n            java.util.Collections.sort(sorted);\n"
                   "            for (String s : sorted) {\n                md.update(s.getBytes(StandardCharsets.UTF_8));",
        "expected_matches": 1,
        "what": "digests the top-k after sorting it, so two rankings of the same patterns compare equal",
    },
    {
        "name": "round-zero-left-out",
        "file": RUNNER,
        "find": "        for (RoundOutcome o : first) {\n            String gained",
        "replace": "        for (RoundOutcome o : first.subList(1, first.size())) {\n            String gained",
        "expected_matches": 1,
        "what": "writes no invariant row for round 0, the mining of the initial database",
    },
    {
        "name": "loading-timed-with-the-round",
        "file": RUNNER,
        "find": "            SequenceDatabase db = r == 0 ? source.restart() : source.next();\n"
                "            RoundOutcome o = new RoundOutcome(r, db.size(), source.batchCustomers(r));\n"
                "            out.add(o);\n"
                "            sampler.reset();\n"
                "            long start = System.nanoTime();",
        "replace": "            long start = System.nanoTime();\n"
                   "            SequenceDatabase db = r == 0 ? source.restart() : source.next();\n"
                   "            RoundOutcome o = new RoundOutcome(r, db.size(), source.batchCustomers(r));\n"
                   "            out.add(o);\n"
                   "            sampler.reset();",
        "expected_matches": 1,
        "what": "starts the clock before the batch is read and merged, so a round's time includes loading it",
    },
    {
        "name": "mismatch-of-an-exact-arm-not-failing-the-run",
        "file": RUNNER,
        "find": "        if (mismatches > 0 && s.arm.exact) {",
        "replace": "        if (mismatches > 0 && !s.arm.exact) {",
        "expected_matches": 1,
        "what": "lets an exact arm that differs from mining from scratch finish with exit code 0",
    },
    {
        "name": "remine-arm-runs-the-drop-aware-update",
        "file": ARMS,
        "find": "            FastIncrementalMiner.Update.REMINE_EVERY_ROUND_STATELESS, 1.0, true),",
        "replace": "            FastIncrementalMiner.Update.DROP_AWARE, 1.0, true),",
        "expected_matches": 1,
        "what": "the arm written as re-mining every round runs the drop-aware update",
    },
    {
        "name": "remine-arm-keeps-state",
        "file": ARMS,
        "find": "            FastIncrementalMiner.Update.REMINE_EVERY_ROUND_STATELESS, 1.0, true),",
        "replace": "            FastIncrementalMiner.Update.REMINE_EVERY_ROUND, 1.0, true),",
        "expected_matches": 1,
        "what": "the re-mining arm keeps the tree and the records, paying for bookkeeping no later round reads",
    },
    {
        "name": "t3-arm-takes-the-floor",
        "file": ARMS,
        "find": "    T3(\"T3\", Kind.INCREMENTAL, FastCoreConfig.baseline(), FastIncrementalMiner.Options.all(),\n"
                "            FastIncrementalMiner.Update.DROP_AWARE, 1.0, true),",
        "replace": "    T3(\"T3\", Kind.INCREMENTAL, FastCoreConfig.baseline(), FastIncrementalMiner.Options.all(),\n"
                   "            FastIncrementalMiner.Update.DROP_AWARE_WITH_FLOOR, 1.0, true),",
        "expected_matches": 1,
        "what": "the main arm runs the variant with a floor instead of the method",
    },
    {
        "name": "floor-arm-runs-the-method",
        "file": ARMS,
        "find": "            FastIncrementalMiner.Update.DROP_AWARE_WITH_FLOOR, 1.0, true);",
        "replace": "            FastIncrementalMiner.Update.DROP_AWARE, 1.0, true);",
        "expected_matches": 1,
        "what": "the arm written as the variant with a floor runs the method without one",
    },
    # ----- the threshold-drop anatomy probe -----
    {
        "name": "anatomy-bound-against-the-new-threshold",
        "file": ANATOMY,
        "find": "(nodeBound >= pruningPrevious ? \"yes\" : \"no\")",
        "replace": "(nodeBound >= thetaNew ? \"yes\" : \"no\")",
        "expected_matches": 1,
        "what": "compares the bound with the new threshold, which every top-k pattern reaches",
    },
    {
        "name": "anatomy-rows-above-the-old-threshold",
        "file": ANATOMY,
        "find": "                if (n.getUSD() >= pruningPrevious) {",
        "replace": "                if (n.getUSD() < pruningPrevious) {",
        "expected_matches": 1,
        "what": "writes the patterns the floor cannot lose instead of those it can",
    },
    {
        "name": "anatomy-threshold-of-the-wrong-round",
        "file": ANATOMY,
        "find": "                row.thetaNew = now.getThetaFinal();",
        "replace": "                row.thetaNew = thetaPrevious;",
        "expected_matches": 1,
        "what": "reports the previous k-th utility as the new one",
    },
    {
        "name": "anatomy-t2a-tree-read-after-the-round",
        "file": ANATOMY,
        "find": "                row.trackedByT2aBefore = trackedBefore.contains(n.getPattern());",
        "replace": "                row.trackedByT2aBefore = previous.result().getSurvivingTree().containsKey(n.getPattern());",
        "expected_matches": 1,
        "what": "reads the tree of T2a after the round, so a pattern found in the round counts as tracked before it",
    },
    {
        "name": "anatomy-lookahead-t2a-under-peu",
        "file": ANATOMY,
        "find": "        FastIncrementalMiner previous = miner(Arm.T2A, exactArm.config, db, k, rho);",
        "replace": "        FastIncrementalMiner previous = miner(Arm.T2A, db, k, rho);",
        "expected_matches": 1,
        "what": "keeps T2a under PEU in the look-ahead mode, so the mode measures nothing new about T2a",
    },
    {
        "name": "anatomy-lookahead-exact-check-inverted",
        "file": ANATOMY,
        "find": "                if (!ranked(now).equals(ranked(peu.result()))) {",
        "replace": "                if (ranked(now).equals(ranked(peu.result()))) {",
        "expected_matches": 1,
        "what": "counts the rounds where T3-lookahead agrees with T3 under PEU as rounds where it differs",
    },
    {
        "name": "certificate-ties-accepted",
        "file": MINER,
        "find": "        return largestRecord() < topK.get(k - 1).u;",
        "replace": "        return largestRecord() <= topK.get(k - 1).u;",
        "expected_matches": 1,
        "what": "certifies a round whose largest record equals the k-th utility, where a tied pattern can be missing",
    },
    {
        "name": "certificate-without-full-top-k",
        "file": MINER,
        "find": "        if (!certificateStated(config) || topK.size() < k) {",
        "replace": "        if (!certificateStated(config) || topK.isEmpty()) {",
        "expected_matches": 1,
        "what": "certifies a top-k holding fewer than k patterns",
    },
    {
        "name": "certificate-ignores-records",
        "file": MINER,
        "find": "            largest = Math.max(largest, v);",
        "replace": "            largest = Math.min(largest, v);",
        "expected_matches": 1,
        "what": "reads the largest record as zero, so every full round is certified",
    },
    {
        "name": "certified-rule-never-mines-again",
        "file": MINER,
        "find": "        if (updateRule == Update.PREVIOUS_THRESHOLD_CERTIFIED && !certifiesExactTopK()) {",
        "replace": "        if (updateRule == Update.PREVIOUS_THRESHOLD_CERTIFIED && !certifiesExactTopK() && false) {",
        "expected_matches": 1,
        "what": "reports an uncertified round as it is, so the certified method is T2a",
    },
    {
        "name": "certified-rule-keeps-the-old-queue",
        "file": MINER,
        "find": "            heap = new PriorityQueue<>(RANKING.reversed());\n            theta = 0;\n            remineFromScratch();",
        "replace": "            remineFromScratch();",
        "expected_matches": 1,
        "what": "mines again into the queue of the update, starting from its threshold",
    },
    {
        "name": "repair-keeps-the-stale-record",
        "file": MINER,
        "find": "            roundRecords.remove(parent);\n            stats.repairedParents++;",
        "replace": "            stats.repairedParents++;",
        "expected_matches": 1,
        "what": "re-expands a parent without dropping its record, so the stale value outlives the repair",
    },
    {
        "name": "repair-cuts-against-the-old-threshold",
        "file": MINER,
        "find": "        floor = uk;\n        roundTree = tree;",
        "replace": "        roundTree = tree;",
        "expected_matches": 1,
        "what": "re-expands against the previous threshold, which cuts again what the repair is for",
    },
    {
        "name": "repair-skipped",
        "file": MINER,
        "find": "            } else {\n                repairUncertified();\n            }",
        "replace": "            }",
        "expected_matches": 1,
        "what": "reports an uncertified round unrepaired",
    },
    {
        "name": "round-choice-ignores-kappa",
        "file": MINER,
        "find": "        return roundChoiceKappa * lastUpdateReads > scratch;",
        "replace": "        return lastUpdateReads > scratch;",
        "expected_matches": 1,
        "what": "compares the reads without the cost ratio",
    },
    {
        "name": "round-choice-unscaled",
        "file": MINER,
        "find": "        double scratch = (double) lastScratchReads * db.numSeq / lastScratchSequences;",
        "replace": "        double scratch = (double) lastScratchReads;",
        "expected_matches": 1,
        "what": "does not scale the last full mining to the grown number of sequences",
    },
    {
        "name": "round-choice-stale-update-reads",
        "file": MINER,
        "find": "        lastUpdateReads = stats.ldbSequenceVisits + stats.ndbSequenceVisits;\n",
        "replace": "        lastUpdateReads = Math.max(lastUpdateReads, 0);\n",
        "expected_matches": 1,
        "what": "never notes the reads of an update round",
    },
    {
        "name": "round-choice-stale-scratch-reads",
        "file": MINER,
        "find": "            remineFromScratch();\n            noteScratchReads();\n            return;",
        "replace": "            remineFromScratch();\n            return;",
        "expected_matches": 1,
        "what": "keeps the reads of the first mining after mining a round again",
    },
    {
        "name": "projection-cache-reused-after-an-extension",
        "file": MINER,
        "find": "        if (cached != null && (cached.compactions != db.compactions || extensionSeen)) {",
        "replace": "        if (cached != null && cached.compactions != db.compactions) {",
        "expected_matches": 1,
        "what": "reuses cached rows after an old sequence was extended, whose rows may have moved",
    },
    {
        "name": "projection-cache-new-sequences-not-matched",
        "file": MINER,
        "find": "        for (int i = from; i < node.occ.size(); i++) {\n            int s = node.occ.get(i) - 1;\n            countVisit(s);\n            matchInto(node.itemsets, s, out);",
        "replace": "        for (int i = cached != null ? node.occ.size() : from; i < node.occ.size(); i++) {\n            int s = node.occ.get(i) - 1;\n            countVisit(s);\n            matchInto(node.itemsets, s, out);",
        "expected_matches": 1,
        "what": "reuses the cached rows without matching the sequences appended since",
    },
    {
        "name": "projection-cache-saved-reads-miscounted",
        "file": MINER,
        "find": "                from++;\n                stats.projectionReadsSaved++;",
        "replace": "                from++;",
        "expected_matches": 1,
        "what": "does not count the reads the cache saves, so the reported saving is not the reads not made",
    },
    {
        "name": "memo-notes-a-bound-cut",
        "file": MINER,
        "find": "                if (bound < cut()) {\n                    stats.cutByBound++;\n",
        "replace": "                if (bound < cut()) {\n                    stats.cutByBound++;\n                    noteIrregular(node, it, iExt);\n",
        "expected_matches": 1,
        "what": "notes a candidate cut on its bound as irregular, though it may be regular and needed later",
    },
    {
        "name": "memo-read-after-an-extension",
        "file": MINER,
        "find": "        if (!memoActive() || extensionSeen) {\n            return false;\n        }",
        "replace": "        if (!memoActive()) {\n            return false;\n        }",
        "expected_matches": 1,
        "what": "keeps reading the memo after an old sequence was extended, when a gap can shorten",
    },
    {
        "name": "unboxed-memo-never-finds-a-code",
        "file": MINER,
        "find": "            return node.irregularCodes != null && node.irregularCodes.contains(code(item, iExt));",
        "replace": "            return false;",
        "expected_matches": 1,
        "what": "the unboxed memo writes but never reads, so it does less than the boxed memo it claims to equal",
    },
    {
        "name": "unboxed-memo-not-counted",
        "file": MINER,
        "find": "            if (parent.irregularCodes.add(code(item, iExt))) {\n                stats.notedIrregular++;\n            }",
        "replace": "            parent.irregularCodes.add(code(item, iExt));",
        "expected_matches": 1,
        "what": "the unboxed memo does not count what it notes, so its counters differ from the boxed memo's",
    },
    {
        "name": "gate-open-from-the-start",
        "file": MINER,
        "find": "        memoGated = on;\n        memoOpen = false;",
        "replace": "        memoGated = on;\n        memoOpen = true;",
        "expected_matches": 1,
        "what": "the gated memo works from round 0, so it is not T3 before a re-expansion",
    },
    {
        "name": "gate-never-opens",
        "file": MINER,
        "find": "            memoOpen = true; // read and written from the next round on",
        "replace": "            memoOpen = false;",
        "expected_matches": 1,
        "what": "the gated memo stays off for ever, so it is T3 under another name",
    },
    {
        "name": "gate-opens-without-a-reexpansion",
        "file": MINER,
        "find": "        if (memoGated && stats.reexpandedParents > 0) {",
        "replace": "        if (memoGated && stats.reexpandedParents >= 0) {",
        "expected_matches": 1,
        "what": "the gate opens after round 0 whatever happened, so it decides nothing",
    },
    {
        "name": "step-b-cut-ignores-the-gate",
        "file": MINER,
        "find": "        if (memoActive() && node.occ.reg(db.numSeq) > maxReg) {",
        "replace": "        if (irregularMemo && node.occ.reg(db.numSeq) > maxReg) {",
        "expected_matches": 1,
        "what": "step B cuts tracked nodes by the memo's rule while the gate is closed, so the closed gate is not T3",
    },
    {
        "name": "int-set-add-ignores-duplicates",
        "file": INTSET,
        "find": "            if (s == value) {\n                return false;\n            }\n            if (s == EMPTY) {\n                slots[i] = value;",
        "replace": "            if (s == EMPTY) {\n                slots[i] = value;",
        "expected_matches": 1,
        "what": "adds a value already present again, so add reports it new and the size grows",
    },
    {
        "name": "int-set-grow-drops-values",
        "file": INTSET,
        "find": "                slots[i] = v;\n            }\n        }\n    }",
        "replace": "            }\n        }\n    }",
        "expected_matches": 1,
        "what": "doubling the table forgets the values held, so earlier codes are lost",
    },
    {
        "name": "int-set-looks-at-the-home-slot-only",
        "file": INTSET,
        "find": "            if (s == value) {\n                return true;\n            }\n            if (s == EMPTY) {\n                return false;\n            }",
        "replace": "            return s == value;",
        "expected_matches": 1,
        "what": "a lookup stops at the first slot, so a value moved on by a collision is missed",
    },
    # Not listed: noting irregularity in acceptProjected whatever projection it reads. Measured (run 20261101T083844):
    # not caught, and not caught by a search over 1 600 heavier chains either. The mutation is equivalent: the two other
    # callers of acceptProjected pass a complete occurrence set (step C merges the touched part with the unchanged
    # sequences holding the node and the item), or, under strategy 2, a child that is irregular by the strategy's own
    # argument. The guard stays, the sound reason for it being narrower than that argument.
    {
        "name": "exact-cover-counts-tracked-children",
        "file": MINER,
        "find": "if (peu[pass][j] <= cover || t.kids.containsKey(code(it, iExt)) || !db.itemRegular(it, maxReg)) {",
        "replace": "if (peu[pass][j] <= cover || !db.itemRegular(it, maxReg)) {",
        "expected_matches": 1,
        "what": "lets tracked children into the exact cover of a record",
    },
    {
        "name": "exact-cover-ignores-regularity",
        "file": MINER,
        "find": "                if (regularExtension(projected, it, iExt)) {\n                    cover = peu[pass][j];",
        "replace": "                if (true) {\n                    cover = peu[pass][j];",
        "expected_matches": 1,
        "what": "counts irregular extensions in the exact cover of a record",
    },
]


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--report-dir", default="results-invariant/runner-fault-injection",
                        help="directory the report is written under")
    args = parser.parse_args()
    return fault_injection.verify(INJECTIONS, TEST_SELECTOR, args.report_dir, __file__)


if __name__ == "__main__":
    sys.exit(main())

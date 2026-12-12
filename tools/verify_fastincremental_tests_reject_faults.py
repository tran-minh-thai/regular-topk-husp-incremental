#!/usr/bin/env python3
# SPDX-License-Identifier: MIT
"""Check that the tests of the fast incremental miner REJECT wrong implementations.

Each fault below is injected into the sources one at a time, the tests of the
fast incremental miner and of the counters are run, and they must fail. The
first six are the faults the work order names; the others guard the parts the
order does not name but the argument rests on (the bound of a touched node,
reading the unchanged sequences, the regularity filters, the floor) and the
counters, which are quoted only once their tests have caught a wrong count.

The engine -- landing checks, restoring the sources, the report -- is shared
and lives in fault_injection.py.

Usage, from the repository root (the directory holding pom.xml):
    python3 tools/verify_fastincremental_tests_reject_faults.py [--report-dir DIR]
"""

import argparse
import pathlib
import sys

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import fault_injection  # noqa: E402

FC = "src/main/java/irhuspminer/fastcore"
MINER = f"{FC}/FastIncrementalMiner.java"
GDB = f"{FC}/GrowingDatabase.java"
STATIC = f"{FC}/FastTopKMiner.java"
TEST_SELECTOR = ("FastIncrementalDifferentialTest,FastIncrementalInvariantTest,GrowingDatabaseTest,"
                 "IncrementalStatisticsByHandTest,FastCoreStatisticsByHandTest,LookAheadRecordTest,GrowthModelRegularityTest,"
                 "StrategyTwoAndSelectorTest,SelectorTwoPathTest,ManuscriptWorkedExampleTest")

INJECTIONS = [
    # ----- the selector rules and the two-path measurement (work order M11) -----
    {
        "name": "selector-comparison-reversed",
        "file": MINER,
        "find": "                case A_LE_B:\n                    return a <= b;",
        "replace": "                case A_LE_B:\n                    return a > b;",
        "expected_matches": 1,
        "what": "re-expands the parent when that reads more unchanged sequences than reading the candidates",
    },
    {
        "name": "registered-rule-comparison-reversed",
        "file": MINER,
        "find": "                case TWO_A_LE_B:\n                    return 2 * a <= b;",
        "replace": "                case TWO_A_LE_B:\n                    return 2 * a > b;",
        "expected_matches": 1,
        "what": "the registered rule re-expands the parent when twice its projection exceeds the candidates' reads",
    },
    {
        "name": "registered-rule-not-the-campaign-rule",
        "file": MINER,
        "find": "        public static final SelectorRule REGISTERED = TWO_A_LE_B;",
        "replace": "        public static final SelectorRule REGISTERED = A_LE_B;",
        "expected_matches": 1,
        "what": "the code runs another rule than the one experiments/campaign.json registers",
    },
    {
        "name": "selector-a-of-another-node",
        "file": MINER,
        "find": "        long a = unchangedInProjection(t);",
        "replace": "        long a = unchangedInProjection(root);",
        "expected_matches": 1,
        "what": "takes a from another node (the root) instead of the parent being decided",
    },
    {
        "name": "measurement-records-the-path-not-taken",
        "file": MINER,
        "find": "        if (config.bound != FastCoreConfig.Bound.NONE && bound < cut()) {\n            return false;\n        }\n"
                "        return !options.parentOccurrenceFilter",
        "replace": "        if (config.bound != FastCoreConfig.Bound.NONE && bound < cut()) {\n            record(node, bound);\n"
                   "            return false;\n        }\n        return !options.parentOccurrenceFilter",
        "expected_matches": 1,
        "what": "the count of the re-expansion not taken writes the bounds it finds into the parent's record",
    },
    # ----- strategy 2 and the cost selector (work order M10) -----
    {
        "name": "strategy-2-on-with-fewer-initial-sequences-than-maxreg",
        "file": MINER,
        "find": "        return options.unchangedSequenceStrategies && options.strategy2 && !extensionSeen\n"
                "                && initialSequences >= maxReg;",
        "replace": "        return options.unchangedSequenceStrategies && options.strategy2 && !extensionSeen;",
        "expected_matches": 1,
        "what": "lets strategy 2 act although the database started with fewer sequences than maxReg",
    },
    {
        "name": "selector-b-over-every-sequence",
        "file": MINER,
        "find": "            if (options.costSelector) {\n                return unchanged.length;",
        "replace": "            if (options.costSelector) {\n                int every = unchanged.length;\n"
                   "                for (int q = 0; q < touchedPart.size; q++) {\n"
                   "                    if (q == 0 || touchedPart.sid[q] != touchedPart.sid[q - 1]) {\n"
                   "                        every++;\n                    }\n                }\n"
                   "                return every;",
        "expected_matches": 1,
        "what": "counts in b the touched sequences holding the parent and the item as well, not only unchanged ones",
    },
    {
        "name": "strategy-2-reads-unchanged-sequences",
        "file": MINER,
        "find": "            acceptProjected(project(ldbProjection, x, iExt, false), x, iExt, t);\n"
                "            stats.strategy2UnchangedVisits",
        "replace": "            int[] unchangedToo = unchangedCandidates(t, x);\n"
                   "            InstanceList unchangedPart = new InstanceList(unchangedToo.length);\n"
                   "            int[][] childItemsets = extendItemsets(t.itemsets, x, iExt);\n"
                   "            for (int s : unchangedToo) {\n                countVisit(s);\n"
                   "                matchInto(childItemsets, s, unchangedPart);\n            }\n"
                   "            acceptProjected(merge(project(ldbProjection, x, iExt, false), unchangedPart), x, iExt, t);\n"
                   "            stats.strategy2UnchangedVisits",
        "expected_matches": 1,
        "what": "evaluates a strategy-2 candidate on the unchanged sequences too: the result is the same (the child is "
                "irregular either way), only the unchanged-sequence visits show it",
    },
    {
        "name": "created-by-reset-without-record-not-counted",
        "file": MINER,
        "find": "                stats.createdByResetWithoutRecord += roundTree.size() - before;\n",
        "replace": "",
        "expected_matches": 1,
        "what": "re-expands a parent without a record but never counts the nodes it creates",
    },
    {
        "name": "reset-without-record-not-counted",
        "file": MINER,
        "find": "                stats.resetParentsWithoutRecord++;\n",
        "replace": "",
        "expected_matches": 1,
        "what": "re-expands a parent that held no record without counting it apart",
    },
    # ----- the count of items turning regular, which new-sequence growth must keep at 0 -----
    {
        "name": "item-new-in-the-round-counted-as-turned-regular",
        "file": MINER,
        "find": "            if (now[x] && x < itemRegularBefore.length && !itemRegularBefore[x]) {",
        "replace": "            if (now[x] && (x >= itemRegularBefore.length || !itemRegularBefore[x])) {",
        "expected_matches": 1,
        "what": "counts an item first seen in the round as one that turned regular",
    },
    {
        "name": "turned-regular-not-counted",
        "file": MINER,
        "find": "                gained++;\n",
        "replace": "",
        "expected_matches": 1,
        "what": "notes the round of a regularity gain but never counts the item",
    },
    {
        "name": "count-not-handed-to-the-round-statistics",
        "file": MINER,
        "find": "        stats.itemsTurnedRegular = roundItemsTurnedRegular;\n",
        "replace": "",
        "expected_matches": 1,
        "what": "computes the count but leaves the round's statistics at 0",
    },
    # ----- the six faults of the work order -----
    {
        "name": "untouched-trailing-gap-not-updated",
        "file": MINER,
        "find": "        if (node.occ.reg(db.numSeq) > maxReg) {\n            stats.stepBCutByRegularity++;",
        "replace": "        if (node.occ.reg(db.oldNumSeq) > maxReg) {\n            stats.stepBCutByRegularity++;",
        "expected_matches": 1,
        "what": "reads the regularity of tracked nodes against the previous number of sequences, so the "
                "trailing gap of an untouched node does not widen",
    },
    {
        "name": "touched-node-refreshed-on-new-sequences-only",
        "file": MINER,
        "find": "            int firstPos = projection.pos[start];\n            long ruNew = db.remUtils[firstPos];",
        "replace": "            if (!db.isNew(s)) {\n                continue;\n            }\n"
                   "            int firstPos = projection.pos[start];\n            long ruNew = db.remUtils[firstPos];",
        "expected_matches": 1,
        "what": "refreshes a touched node from the added sequences only, ignoring the extended ones",
    },
    {
        "name": "swu-old-contribution-not-subtracted",
        "file": GDB,
        "find": "                swu[x] -= oldUtility;",
        "replace": "                // old contribution not subtracted",
        "expected_matches": 1,
        "what": "adds the new version's utility to the sequence-weighted utility without taking the old off",
    },
    {
        "name": "eucs-old-contribution-not-subtracted",
        "file": GDB,
        "find": "        if (oldEvents > 0) {\n            applyPairs(s, oldEvents, -oldUtility);\n        }",
        "replace": "        // old pair contributions not subtracted",
        "expected_matches": 1,
        "what": "adds the new version's co-occurrences without taking the old ones off",
    },
    {
        "name": "inverted-index-ignores-appended-events",
        "file": GDB,
        "find": "            if (!wasThere) {\n                OccurrenceList occ = itemOcc[x];",
        "replace": "            if (!wasThere && oldEvents == 0) {\n                OccurrenceList occ = itemOcc[x];",
        "expected_matches": 1,
        "what": "updates the inverted index for added sequences only, not for items an extension brings in",
    },
    {
        "name": "pair-regularity-from-the-previous-round",
        "file": GDB,
        "find": "        if (summary == null || summary[0] != itemVersion[lo] || summary[1] != itemVersion[hi]) {",
        "replace": "        if (summary == null) {",
        "expected_matches": 1,
        "what": "keeps a pair's shared sequences as computed in an earlier round after a batch changed them",
    },
    {
        "name": "look-ahead-bound-recorded",
        "file": MINER,
        "find": "                    } else {\n                        record(node, peu[it]);",
        "replace": "                    } else {\n                        record(node, bound);",
        "expected_matches": 1,
        "what": "records the threshold-dependent look-ahead bound instead of PEU for a candidate whose PEU is "
                "already below the cut",
    },
    # ----- parts the argument rests on -----
    {
        "name": "old-remaining-utility-not-reduced",
        "file": MINER,
        "find": "                long ruOld = db.remUtils[firstPos] - db.appendedUtility(s);",
        "replace": "                long ruOld = db.remUtils[firstPos];",
        "expected_matches": 1,
        "what": "takes off the old version's contribution with the new version's remaining utility",
    },
    {
        "name": "unchanged-sequences-never-read",
        "file": MINER,
        "find": "        if (unchanged.length == 0) {\n            full = touchedPart;",
        "replace": "        if (true) {\n            full = touchedPart;",
        "expected_matches": 1,
        "what": "evaluates a discovered candidate on the touched sequences only",
    },
    {
        "name": "unread-bound-without-unchanged-utility",
        "file": MINER,
        "find": "                unchangedUtility += db.seqUtility[s];",
        "replace": "                unchangedUtility += 0;",
        "expected_matches": 1,
        "what": "bounds a candidate over the unread sequences without counting their utility",
    },
    {
        "name": "record-bound-without-the-extension-check",
        "file": MINER,
        "find": "            boolean recordUsable = !gainedInAnExtendedSequence(touchedPart);",
        "replace": "            boolean recordUsable = true;",
        "expected_matches": 1,
        "what": "bounds the unread sequences by the previous record even when the candidate gained an occurrence "
                "in an extended sequence, where a candidate irregular before can have become regular",
    },
    {
        "name": "parent-occurrence-trailing-gap-one-too-long",
        "file": MINER,
        "find": "        return Math.max(worst, (long) n + 1 - previous);",
        "replace": "        return Math.max(worst, (long) n + 2 - previous);",
        "expected_matches": 1,
        "what": "measures the trailing gap of the shared sequences one too long, cutting regular patterns",
    },
    {
        "name": "floor-from-the-best-instead-of-the-k-prime-th",
        "file": MINER,
        "find": "        return regular.get(kPrime - 1);",
        "replace": "        return regular.get(0);",
        "expected_matches": 1,
        "what": "takes the floor from the best tracked regular utility, above the k'-th",
    },
    {
        "name": "reexpansion-needs-strictly-more",
        "file": MINER,
        "find": "        if (recordValue >= cut()) {",
        "replace": "        if (recordValue > cut()) {",
        "expected_matches": 1,
        "what": "re-expands a parent only when its record is strictly above the cut, losing exact ties",
    },
    {
        "name": "reset-parent-without-record-not-reexpanded",
        "file": MINER,
        "find": "            if (!priorRecords.containsKey(parent)) {\n                stats.resetParents++;",
        "replace": "            if (false) {\n                stats.resetParents++;",
        "expected_matches": 1,
        "what": "skips a candidate for a parent marked in step C but never re-expands the parent when it held no "
                "record from the previous round",
    },
    {
        "name": "candidate-skipped-without-marking-its-parent",
        "file": MINER,
        "find": "            resetParents.add(t);\n            return -1;",
        "replace": "            return -1;",
        "expected_matches": 1,
        "what": "without the cost selector, skips a candidate whose parent's record no longer cuts, without "
                "re-expanding the parent",
    },
    {
        "name": "selector-reexpand-without-marking-the-parent",
        "file": MINER,
        "find": "            stats.selectorReexpand++;\n            resetParents.add(t);\n",
        "replace": "            stats.selectorReexpand++;\n",
        "expected_matches": 1,
        "what": "the selector decides to re-expand the parent but never marks it, so its loose candidates are lost",
    },
    {
        "name": "step-c-candidate-only-in-touched-sequences-not-bounded",
        "file": MINER,
        "find": "        if (unchanged.length == 0 && config.bound != FastCoreConfig.Bound.NONE && ldbBound < cut()) {",
        "replace": "        if (false) {",
        "expected_matches": 1,
        "what": "builds the projection of every step C candidate occurring only in touched sequences, however low its PEU",
    },
    # ----- every record must bound the utility of every regular pattern below the branch it covers (work order
    # M12). Each value below is one less than, or below, the value the code records; the record is the only cover of
    # the branch, so a regular pattern below it with utility equal to the true value breaks the invariant. A look-ahead
    # cap one below the cut is not among them: no regular pattern below such a cut reaches the cut, so with integer
    # utilities c - 1 still bounds them, and only the value tests (look-ahead-record-one-below-the-cut) see it. -----
    {
        "name": "look-ahead-record-half-the-cut",
        "file": MINER,
        "find": "                        record(node, laThreshold, laMode == LA_SWU ? NOT_CAPPED : db.round);",
        "replace": "                        record(node, laThreshold / 2, laMode == LA_SWU ? NOT_CAPPED : db.round);",
        "expected_matches": 1,
        "what": "records half the cut for a candidate the look-ahead bound cut at cut c",
    },
    {
        "name": "look-ahead-cut-not-recorded",
        "file": MINER,
        "find": "                        record(node, laThreshold, laMode == LA_SWU ? NOT_CAPPED : db.round);",
        "replace": "                        stats.cutByBound += 0;",
        "expected_matches": 1,
        "what": "records nothing for a candidate the look-ahead bound cut",
    },
    {
        "name": "candidate-bound-recorded-one-below",
        "file": MINER,
        "find": "                    } else {\n                        record(node, peu[it]);",
        "replace": "                    } else {\n                        record(node, peu[it] - 1);",
        "expected_matches": 1,
        "what": "records PEU(t, i) - 1 for a candidate cut on its bound before projection",
    },
    {
        "name": "node-condition-record-one-below",
        "file": MINER,
        "find": "            record(child, nodeBound); // covers every child of this node",
        "replace": "            record(child, nodeBound - 1); // covers every child of this node",
        "expected_matches": 1,
        "what": "records the node bound - 1 under a node kept in the tree but cut on its node bound",
    },
    {
        "name": "step-b-record-one-below",
        "file": MINER,
        "find": "            stats.stepBCutByBound++;\n            record(parent, node.bound);",
        "replace": "            stats.stepBCutByBound++;\n            record(parent, node.bound - 1);",
        "expected_matches": 1,
        "what": "records the node bound - 1 under the parent of a tracked node step B cuts on its bound",
    },
    {
        "name": "unread-bound-record-one-below",
        "file": MINER,
        "find": "                record(t, unread, recordBinds ? priorCappedRound : NOT_CAPPED);",
        "replace": "                record(t, unread - 1, recordBinds ? priorCappedRound : NOT_CAPPED);",
        "expected_matches": 1,
        "what": "records the bound over the unread unchanged sequences - 1 for a candidate step C cuts on it",
    },
    # ----- the look-ahead record (min(PEU, c)) and its guard in step C -----
    {
        "name": "look-ahead-record-one-below-the-cut",
        "file": MINER,
        "find": "                        record(node, laThreshold, laMode == LA_SWU ? NOT_CAPPED : db.round);",
        "replace": "                        record(node, laThreshold - 1, laMode == LA_SWU ? NOT_CAPPED : db.round);",
        "expected_matches": 1,
        "what": "records c - 1 instead of min(PEU, c) for a candidate the look-ahead bound cut at cut c",
    },
    {
        "name": "look-ahead-record-is-the-cut-for-a-peu-cut",
        "file": MINER,
        "find": "                    if (lookAhead && laThreshold < peu[it]) {",
        "replace": "                    if (lookAhead) {",
        "expected_matches": 1,
        "what": "records the cut c also for a candidate whose PEU is already below c",
    },
    {
        "name": "look-ahead-bound-recorded-as-the-cap",
        "file": MINER,
        "find": "                        record(node, laThreshold, laMode == LA_SWU ? NOT_CAPPED : db.round);",
        "replace": "                        record(node, bound, laMode == LA_SWU ? NOT_CAPPED : db.round);",
        "expected_matches": 1,
        "what": "records the look-ahead bound itself, which depends on the threshold, instead of min(PEU, c)",
    },
    {
        "name": "capped-record-used-after-an-item-turned-regular",
        "file": MINER,
        "find": "priorCappedRound != NOT_CAPPED && priorCappedRound < lastRegularityGain) {",
        "replace": "priorCappedRound != NOT_CAPPED && false) {",
        "expected_matches": 1,
        "what": "bounds the unchanged sequences in step C by a record capped at the cut after an item turned regular",
    },
    {
        "name": "capped-round-lost-when-a-record-is-carried",
        "file": MINER,
        "find": "                record(parent, entry.getValue(), priorCapped.getOrDefault(parent, NOT_CAPPED));",
        "replace": "                record(parent, entry.getValue(), NOT_CAPPED);",
        "expected_matches": 1,
        "what": "carries a record to the next round without the round of the look-ahead cap it rests on",
    },
    # ----- the adaptive miner (T3-hybrid) -----
    {
        "name": "adaptive-threshold-ignored",
        "file": MINER,
        "find": "                || (db.numSeq > 0 && (double) db.ldbCount() / db.numSeq > remineAboveTouchedFraction)) {",
        "replace": "                || false) {",
        "expected_matches": 1,
        "what": "never mines a round from scratch, whatever fraction of the sequences the batch touches",
    },
    {
        "name": "adaptive-fraction-against-the-previous-number-of-sequences",
        "file": MINER,
        "find": "(double) db.ldbCount() / db.numSeq > remineAboveTouchedFraction",
        "replace": "(double) db.ldbCount() / db.oldNumSeq > remineAboveTouchedFraction",
        "expected_matches": 1,
        "what": "divides the touched sequences by the number of sequences before the batch",
    },
    {
        "name": "mining-from-scratch-without-rebuilding-records",
        "file": MINER,
        "find": "        expand(root, rootProjection(), false);\n        endRound(roundTree, roundRecords);\n    }\n\n"
                "    private void checkDeadline() {",
        "replace": "        expand(root, rootProjection(), false);\n        endRound(roundTree, new LinkedHashMap<>());\n    }\n\n"
                   "    private void checkDeadline() {",
        "expected_matches": 1,
        "what": "mines a round from scratch but keeps no record of what it cut, for the rounds after",
    },
    # ----- counters -----
    {
        "name": "counter-reset-not-counted",
        "file": MINER,
        "find": "                if (reset) {\n                    stats.resetParents++;\n                }",
        "replace": "",
        "expected_matches": 1,
        "what": "does not count the parents re-expanded because their record no longer cut",
    },
    {
        "name": "counter-unchanged-visits-counted-as-touched",
        "file": MINER,
        "find": "        if (db.isLdb(s)) {\n            stats.ldbSequenceVisits++;",
        "replace": "        if (true) {\n            stats.ldbSequenceVisits++;",
        "expected_matches": 1,
        "what": "counts every sequence visit as a visit to a touched sequence",
    },
    {
        "name": "counter-step-a-projection-not-counted",
        "file": MINER,
        "find": "            countVisit(s);\n            if (stepA) {\n                stats.stepAVisits++;\n            }\n"
                "            projectSequence(",
        "replace": "            countVisit(s);\n            projectSequence(",
        "expected_matches": 1,
        "what": "does not count the visits step A makes while projecting touched nodes",
    },
    {
        "name": "counter-discovery-not-counted",
        "file": MINER,
        "find": "                stats.discoveredInStepC += roundTree.size() - before;",
        "replace": "                stats.discoveredInStepC += 0;",
        "expected_matches": 1,
        "what": "does not count the nodes discovered in step C",
    },
    {
        "name": "static-counter-bound-visits-not-counted",
        "file": STATIC,
        "find": "            stats.sequenceVisits++;\n            int evBase = seqEvtStart[s];\n"
                "            for (int j = start; j < i; j++) {\n                int p = plist.pos[j];\n"
                "                if (p < 0) {",
        "replace": "            int evBase = seqEvtStart[s];\n"
                   "            for (int j = start; j < i; j++) {\n                int p = plist.pos[j];\n"
                   "                if (p < 0) {",
        "expected_matches": 1,
        "what": "the static core does not count the visits made while bounding with PEU",
    },
    # ----- re-mining every round, the method without a floor, the variant with one (work orders M16, M17) -----
    {
        "name": "remine-every-round-updates-instead",
        "file": MINER,
        "find": "        if (updateRule == Update.REMINE_EVERY_ROUND || updateRule == Update.REMINE_EVERY_ROUND_STATELESS\n"
                "                || (db.numSeq",
        "replace": "        if (false\n                || (db.numSeq",
        "expected_matches": 1,
        "what": "both arms that re-mine every round run the drop-aware update instead",
    },
    {
        "name": "stateless-remine-keeps-the-tree",
        "file": MINER,
        "find": "        if (!keepsState) {\n            return;\n        }\n        roundTree.put(node.pattern, node);",
        "replace": "        roundTree.put(node.pattern, node);",
        "expected_matches": 1,
        "what": "the stateless re-mining arm still builds the tree no later round reads",
    },
    # Not listed: dropping the keepsState test from record(). Measured (run 20261017T200313): not caught. record()
    # writes only under a node of the round's tree or under the root, the stateless arm keeps no tree, and no record
    # under the root arose in the 2 880 rounds of the re-mining test over every configuration it draws; the test
    # requires 0 records and held. The keepsState test stays as a guard for a configuration that would record
    # under the root; on the configurations tested the injection is equivalent.
    {
        "name": "the-method-takes-the-floor-of-t-huds",
        "file": MINER,
        "find": "        } else if (updateRule == Update.DROP_AWARE) {\n            floor = 0;",
        "replace": "        } else if (updateRule == Update.DROP_AWARE) {\n            floor = safeFloor(priorTree.values());",
        "expected_matches": 1,
        "what": "the method, which has no floor, takes the k'-th utility of the tracked regular nodes as its floor",
    },
    {
        "name": "the-method-takes-the-previous-threshold",
        "file": MINER,
        "find": "        } else if (updateRule == Update.DROP_AWARE) {\n            floor = 0;",
        "replace": "        } else if (updateRule == Update.DROP_AWARE) {\n            floor = pruningThreshold;",
        "expected_matches": 1,
        "what": "the method takes the previous round's pruning threshold as its floor",
    },
    {
        "name": "the-method-skips-the-record-reexpansion",
        "file": MINER,
        "find": "        if (updateRule != Update.DROP_AWARE_WITH_FLOOR && updateRule != Update.DROP_AWARE) {",
        "replace": "        if (updateRule != Update.DROP_AWARE_WITH_FLOOR) {",
        "expected_matches": 1,
        "what": "the method never re-expands a parent whose record reaches the cut",
    },
    {
        "name": "the-floor-variant-takes-no-floor",
        "file": MINER,
        "find": "        if (updateRule == Update.DROP_AWARE_WITH_FLOOR) {\n            floor = safeFloor(priorTree.values());",
        "replace": "        if (updateRule == Update.DROP_AWARE_WITH_FLOOR) {\n            floor = 0;",
        "expected_matches": 1,
        "what": "the ablation with a floor takes none, so it measures nothing",
    },
    {
        "name": "per-candidate-cut-not-recorded",
        "file": MINER,
        "find": "                if (readUnchanged) {\n                    stats.perCandidateCutByBound++;\n                }\n",
        "replace": "                if (readUnchanged) {\n                    stats.perCandidateCutByBound++;\n                    return -1;\n                }\n",
        "expected_matches": 1,
        "what": "a candidate the per-candidate path cuts, the threshold having risen, is not recorded under its parent",
    },
    {
        "name": "parent-test-off-when-the-pair-test-is-on",
        "file": MINER,
        "find": "        if (!options.parentOccurrenceFilter || node.isRoot()) {",
        "replace": "        if (!options.parentOccurrenceFilter || node.isRoot() || options.pairRegularityFilter) {",
        "expected_matches": 1,
        "what": "with both regularity tests on, only the pair test acts, so it no longer saves what the parent test saves",
    },
]


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--report-dir", default="results-invariant/fastincremental-fault-injection",
                        help="directory the report is written under")
    args = parser.parse_args()
    return fault_injection.verify(INJECTIONS, TEST_SELECTOR, args.report_dir, __file__)


if __name__ == "__main__":
    sys.exit(main())

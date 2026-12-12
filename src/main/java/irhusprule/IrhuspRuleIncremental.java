// SPDX-License-Identifier: MIT
package irhusprule;

import irhuspminer.CandidateNode;
import irhuspminer.LdbPartition;
import irhuspminer.MiningResult;
import irhuspminer.regularity.GlobalDatabaseSize;
import irhuspminer.utility.Pattern;
import irhuspminer.utility.SequenceUtility;
import preprocessing.model.QSequence;
import preprocessing.model.SequenceDatabase;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * Maintains the rule set when the database grows from SD to SD' = SD + delta,
 * without regenerating it from scratch, and without loosening exactness: every
 * count and every measure must end up equal to what regeneration would give.
 *
 * Where each quantity comes from after a growth round:
 *
 * <ul>
 *   <li>|Occ(t)| and u(t) -- already maintained by the incremental pattern
 *       miner for the node t of the candidate tree, whether the node was
 *       touched by the update or not; read off the updated tree.</li>
 *   <li>|Occ(X)| -- same, because the antecedent is an ancestor of t in that
 *       tree (full scan kept only as a fallback).</li>
 *   <li>|Occ(Y)| -- the one quantity nothing else maintains, because the
 *       consequent is generally not a node of the tree. It is updated by
 *       scanning ONLY the extended sequences.</li>
 * </ul>
 *
 * The consequent update is the place where a plausible formula is wrong. It
 * is NOT
 *
 * <pre>  |Occ(Y)| + |{s extended by the update : Y occurs in s}|  </pre>
 *
 * because a sequence can be extended by this round AND have contained Y
 * already before that extension; such a sequence is counted once in the old
 * |Occ(Y)| and would be counted a second time. The correct increment counts
 * only the genuinely new occurrences
 *
 * <pre>  {s extended : Y occurs in the new s AND Y did not occur in the old s}  </pre>
 *
 * (a customer that did not exist before trivially satisfies the second
 * condition). Those two sets are disjoint from the old occurrence set by
 * construction, so the counts simply add. Unchanged sequences cannot gain an
 * occurrence, so nothing outside the extended set has to be looked at.
 *
 * Correctness rests on containment being monotone under append-only growth:
 * a pattern that occurs in a sequence still occurs in any extension of it, so
 * occurrence sets only ever grow and never have to be recomputed downwards.
 */
public final class IrhuspRuleIncremental {

    private final SequenceDatabase oldDb;
    private final SequenceDatabase newDb;
    private final LdbPartition partition;
    private final GlobalDatabaseSize newDbSize;
    private final RuleWorkCounters counters = new RuleWorkCounters();

    public IrhuspRuleIncremental(SequenceDatabase oldDb, SequenceDatabase newDb) {
        this.oldDb = oldDb;
        this.newDb = newDb;
        this.partition = LdbPartition.compute(oldDb, newDb);
        this.newDbSize = new GlobalDatabaseSize(newDb.size());
    }

    /** Counters describing the work this instance performed so far. */
    public RuleWorkCounters counters() {
        return counters;
    }

    /**
     * Updates {@code priorRules}, measured on the previous database version,
     * to the grown database, given the already updated mining result.
     *
     * Rules whose source pattern left the top-k set are dropped; rules whose
     * source pattern stayed keep their consequent count and extend it by the
     * genuinely new occurrences; source patterns that entered the top-k set
     * this round get fresh rules, measured by a full scan since there is no
     * previous count to extend.
     */
    public RuleSet update(RuleSet priorRules, MiningResult updatedMining) {
        Map<RuleId, SequentialRule> updated = new LinkedHashMap<>();
        Set<Pattern> stillTopK = new HashSet<>();
        for (CandidateNode node : updatedMining.getTopK()) {
            stillTopK.add(node.getPattern());
        }
        for (Map.Entry<RuleId, SequentialRule> entry : priorRules.asMap().entrySet()) {
            if (!stillTopK.contains(entry.getKey().source())) {
                counters.countRuleDropped();
            }
        }

        for (CandidateNode node : updatedMining.getTopK()) {
            Pattern t = node.getPattern();
            int itemsetCount = t.itemsetCount();
            if (itemsetCount < 2) {
                continue;
            }
            int occSource = node.getRegularity().occurrences().size();
            double utility = node.getUSD();
            long regularity = node.getRegularity().reg(newDbSize);
            for (int p = 1; p < itemsetCount; p++) {
                RuleId id = new RuleId(t, p);
                Pattern antecedent = SequentialRule.antecedentOf(t, p);
                Pattern consequent = SequentialRule.consequentOf(t, p);
                int occAntecedent = antecedentOccurrences(antecedent, updatedMining);

                SequentialRule prior = priorRules.get(id);
                int occConsequent;
                if (prior == null) {
                    counters.countConsequentFullScan();
                    occConsequent = IrhuspRuleMiner.countOccurrences(consequent, newDb);
                    counters.countRuleCreated();
                } else {
                    counters.countConsequentDeltaScan();
                    int newOccurrences = countNewConsequentOccurrences(consequent);
                    counters.addNewConsequentOccurrences(newOccurrences);
                    occConsequent = prior.occConsequent() + newOccurrences;
                    counters.countRuleUpdated();
                }

                updated.put(id, new SequentialRule(t, p, occSource, occAntecedent, occConsequent,
                        utility, newDb.size(), regularity));
            }
        }
        return new RuleSet(updated, newDb.size());
    }

    /**
     * Number of extended sequences in which the consequent occurs NOW but did
     * not occur in the previous version of that same sequence. A customer that
     * did not exist in the previous version counts as not having contained it.
     *
     * The sequences that occur in both versions are counted separately; they
     * are exactly the ones a naive "count every extended sequence containing
     * Y" formula would double count.
     */
    int countNewConsequentOccurrences(Pattern consequent) {
        int newOccurrences = 0;
        for (String customerId : partition.ldbCustomers()) {
            counters.countLdbSequenceScanned();
            QSequence current = newDb.get(customerId);
            if (!SequenceUtility.occursIn(consequent, current)) {
                continue;
            }
            QSequence previous = oldDb.get(customerId);
            if (previous != null && SequenceUtility.occursIn(consequent, previous)) {
                counters.countLdbSequenceAlreadyContainingConsequent();
                continue;
            }
            newOccurrences++;
        }
        return newOccurrences;
    }

    private int antecedentOccurrences(Pattern antecedent, MiningResult mining) {
        CandidateNode node = mining.getSurvivingTree().get(antecedent);
        if (node != null) {
            counters.countAntecedentTreeLookup();
            return node.getRegularity().occurrences().size();
        }
        counters.countAntecedentFullScan();
        return IrhuspRuleMiner.countOccurrences(antecedent, newDb);
    }
}

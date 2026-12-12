// SPDX-License-Identifier: MIT
package irhusprule;

import irhuspminer.CandidateNode;
import irhuspminer.MiningResult;
import irhuspminer.regularity.GlobalDatabaseSize;
import irhuspminer.utility.Pattern;
import irhuspminer.utility.SequenceUtility;
import preprocessing.model.QSequence;
import preprocessing.model.SequenceDatabase;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Generates the whole rule set from scratch: for every top-k pattern with at
 * least two itemsets, one rule per split point.
 *
 * The three counting quantities a rule needs are obtained as follows.
 * |Occ(t)| and u(t) come from the mined node itself, at no extra cost.
 * |Occ(X)| is looked up in the candidate tree: because a pattern's parent is
 * built by dropping the last item of the last itemset, the prefix
 * &lt;X1,...,Xp&gt; is reached from t by repeated parent steps, so it is an
 * ancestor of t in the tree; and because a node is recorded before its
 * children are expanded, every ancestor of a recorded node is itself
 * recorded. A full scan is therefore only a fallback -- the counters report
 * how often it was actually needed instead of leaving that to belief.
 * |Occ(Y)| is the genuinely new quantity: the suffix &lt;Xp+1,...,Xm&gt; is in
 * general NOT a node of the tree, so it needs its own scan. That scan is
 * cheap in aggregate because it runs only over the top-k patterns, not over
 * the candidate space.
 *
 * This class is also the reference the incremental maintenance is checked
 * against: regenerating from scratch on the grown database must reproduce
 * every count and every measure exactly.
 */
public final class IrhuspRuleMiner {

    private final SequenceDatabase db;
    private final GlobalDatabaseSize dbSize;
    private final RuleWorkCounters counters = new RuleWorkCounters();

    public IrhuspRuleMiner(SequenceDatabase db) {
        this.db = db;
        this.dbSize = new GlobalDatabaseSize(db.size());
    }

    /** Counters describing the work this instance performed so far. */
    public RuleWorkCounters counters() {
        return counters;
    }

    /**
     * Builds every rule derivable from the top-k patterns of {@code mining}.
     * Patterns made of a single itemset yield no rule: a split point p with
     * 1 &lt;= p &lt; m does not exist when m = 1.
     */
    public RuleSet generate(MiningResult mining) {
        Map<RuleId, SequentialRule> rules = new LinkedHashMap<>();
        for (CandidateNode node : mining.getTopK()) {
            Pattern t = node.getPattern();
            int itemsetCount = t.itemsetCount();
            if (itemsetCount < 2) {
                continue;
            }
            int occSource = node.getRegularity().occurrences().size();
            double utility = node.getUSD();
            long regularity = node.getRegularity().reg(dbSize);
            for (int p = 1; p < itemsetCount; p++) {
                Pattern antecedent = SequentialRule.antecedentOf(t, p);
                Pattern consequent = SequentialRule.consequentOf(t, p);
                int occAntecedent = antecedentOccurrences(antecedent, mining);
                counters.countConsequentFullScan();
                int occConsequent = countOccurrences(consequent, db);
                rules.put(new RuleId(t, p), new SequentialRule(
                        t, p, occSource, occAntecedent, occConsequent, utility, db.size(), regularity));
                counters.countRuleCreated();
            }
        }
        return new RuleSet(rules, db.size());
    }

    /**
     * |Occ(X)| for an antecedent, reusing the candidate tree when the node is
     * there and falling back to a full scan otherwise. Both branches compute
     * the same quantity; the counters say which one was taken.
     */
    int antecedentOccurrences(Pattern antecedent, MiningResult mining) {
        CandidateNode node = mining.getSurvivingTree().get(antecedent);
        if (node != null) {
            counters.countAntecedentTreeLookup();
            return node.getRegularity().occurrences().size();
        }
        counters.countAntecedentFullScan();
        return countOccurrences(antecedent, db);
    }

    /** Number of sequences of {@code database} the pattern occurs in. */
    static int countOccurrences(Pattern pattern, SequenceDatabase database) {
        int count = 0;
        for (QSequence s : database.allSequences()) {
            if (SequenceUtility.occursIn(pattern, s)) {
                count++;
            }
        }
        return count;
    }
}

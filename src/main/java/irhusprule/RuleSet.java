// SPDX-License-Identifier: MIT
package irhusprule;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The rule set R maintained across database growth rounds: every rule kept
 * together with the counting quantities it was measured from, and the size n
 * of the database version it was measured on.
 *
 * Iteration order is the insertion order used by the generator, which is
 * deterministic (patterns in top-k order, split points ascending), so two runs
 * on the same input produce byte-identical listings.
 */
public final class RuleSet {

    private final Map<RuleId, SequentialRule> rules;
    private final int databaseSize;

    RuleSet(Map<RuleId, SequentialRule> rules, int databaseSize) {
        this.rules = Collections.unmodifiableMap(new LinkedHashMap<>(rules));
        this.databaseSize = databaseSize;
    }

    public Map<RuleId, SequentialRule> asMap() {
        return rules;
    }

    public List<SequentialRule> rules() {
        return new ArrayList<>(rules.values());
    }

    public SequentialRule get(RuleId id) {
        return rules.get(id);
    }

    public int size() {
        return rules.size();
    }

    /** n = number of sequences in the database version these rules describe. */
    public int databaseSize() {
        return databaseSize;
    }

    @Override
    public String toString() {
        return "RuleSet{rules=" + rules.size() + ", n=" + databaseSize + "}";
    }
}

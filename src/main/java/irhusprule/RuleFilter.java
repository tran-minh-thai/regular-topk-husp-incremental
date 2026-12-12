// SPDX-License-Identifier: MIT
package irhusprule;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Selects and ranks the rules to display.
 *
 * Ranking is by utility descending, which keeps the rule ordering consistent
 * with the criterion that selected the source patterns in the first place;
 * ties go to the higher Kulczynski value, the most balanced of the
 * interestingness measures in that it favours neither the antecedent's nor the
 * consequent's own frequency. Remaining ties are broken by a fixed pattern
 * order so that the displayed list is reproducible run to run rather than
 * dependent on iteration accidents.
 */
public final class RuleFilter {

    /** Utility descending, then Kulczynski descending, then a fixed rule order. */
    public static final Comparator<SequentialRule> DISPLAY_ORDER =
            Comparator.comparingDouble(SequentialRule::utility).reversed()
                    .thenComparing(Comparator.comparingDouble(SequentialRule::kulczynski).reversed())
                    .thenComparing(rule -> new RuleId(rule.source(), rule.splitPoint()));

    private RuleFilter() {
    }

    /** Rules admitted by the thresholds, in display order. */
    public static List<SequentialRule> select(RuleSet ruleSet, RuleThresholds thresholds) {
        List<SequentialRule> selected = new ArrayList<>();
        for (SequentialRule rule : ruleSet.rules()) {
            if (thresholds.admits(rule)) {
                selected.add(rule);
            }
        }
        selected.sort(DISPLAY_ORDER);
        return selected;
    }
}

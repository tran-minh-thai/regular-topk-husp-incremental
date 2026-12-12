// SPDX-License-Identifier: MIT
package irhusprule;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Renders the explanation report: one line per rule carrying the source
 * pattern and its regularity (how evenly spread the pattern the rule came
 * from is), the split point, and all seven measures. No natural language
 * generation and no summarisation -- the report is a table meant to be read
 * next to the rule, and to be diffed between runs.
 */
public final class RuleReport {

    public static final String HEADER =
            "antecedent\tconsequent\tsource\tsplit\tregularity\tsupport\tconfidence\tutility"
                    + "\tlift\tconviction\tall_confidence\tkulczynski";

    private RuleReport() {
    }

    public static String line(SequentialRule rule) {
        return String.format(Locale.ROOT,
                "%s\t%s\t%s\t%d\t%d\t%.6f\t%.6f\t%.6f\t%.6f\t%s\t%.6f\t%.6f",
                rule.antecedent(), rule.consequent(), rule.source(), rule.splitPoint(),
                rule.sourceRegularity(), rule.support(), rule.confidence(), rule.utility(),
                rule.lift(), formatConviction(rule.conviction()),
                rule.allConfidence(), rule.kulczynski());
    }

    /**
     * Conviction is the one measure that is not always a finite number: a rule
     * with confidence exactly 1 has conviction infinity, and the doubly
     * degenerate case is undefined. Both are printed as such instead of being
     * rendered as a misleading number.
     */
    public static String formatConviction(double conviction) {
        if (Double.isNaN(conviction)) {
            return "undefined";
        }
        if (Double.isInfinite(conviction)) {
            return "infinity";
        }
        return String.format(Locale.ROOT, "%.6f", conviction);
    }

    public static List<String> lines(List<SequentialRule> rules) {
        List<String> out = new ArrayList<>();
        out.add(HEADER);
        for (SequentialRule rule : rules) {
            out.add(line(rule));
        }
        return out;
    }
}

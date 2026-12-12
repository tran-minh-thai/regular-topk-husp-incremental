// SPDX-License-Identifier: MIT
package irhusprule;

/**
 * Machine-independent counters describing HOW a rule set was produced: how
 * many occurrence scans were needed, of what kind, and over how many
 * sequences. They are counts, not timings, so they are reproducible on any
 * machine and belong with the invariant results rather than with timing
 * results.
 *
 * Two of them exist specifically to make a test non-vacuous rather than to
 * report performance:
 * {@link #ldbSequencesAlreadyContainingConsequent} counts the sequences that
 * are BOTH extended by the update AND already contained the consequent before
 * that extension -- exactly the situation in which adding
 * |{s in LDB : Y occurs in s}| instead of the genuinely-new occurrences would
 * double count. A test that never reaches a positive value here has not
 * tested the difference at all.
 */
public final class RuleWorkCounters {

    private int antecedentTreeLookups;
    private int antecedentFullScans;
    private int consequentFullScans;
    private int consequentDeltaScans;
    private int ldbSequencesScannedForConsequent;
    private int ldbSequencesAlreadyContainingConsequent;
    private int newConsequentOccurrences;
    private int rulesCreated;
    private int rulesUpdated;
    private int rulesDropped;

    /** Antecedent occurrence count taken from a node already present in the candidate tree. */
    public int antecedentTreeLookups() {
        return antecedentTreeLookups;
    }

    /** Antecedent occurrence count that required a full scan (node absent from the tree). */
    public int antecedentFullScans() {
        return antecedentFullScans;
    }

    /** Consequent occurrence count obtained by scanning the whole database. */
    public int consequentFullScans() {
        return consequentFullScans;
    }

    /** Consequent occurrence count obtained by scanning only the extended sequences. */
    public int consequentDeltaScans() {
        return consequentDeltaScans;
    }

    public int ldbSequencesScannedForConsequent() {
        return ldbSequencesScannedForConsequent;
    }

    /** Extended sequences in which the consequent was ALREADY present before the extension. */
    public int ldbSequencesAlreadyContainingConsequent() {
        return ldbSequencesAlreadyContainingConsequent;
    }

    /** Total genuinely new consequent occurrences added across all updated rules. */
    public int newConsequentOccurrences() {
        return newConsequentOccurrences;
    }

    public int rulesCreated() {
        return rulesCreated;
    }

    public int rulesUpdated() {
        return rulesUpdated;
    }

    public int rulesDropped() {
        return rulesDropped;
    }

    void countAntecedentTreeLookup() {
        antecedentTreeLookups++;
    }

    void countAntecedentFullScan() {
        antecedentFullScans++;
    }

    void countConsequentFullScan() {
        consequentFullScans++;
    }

    void countConsequentDeltaScan() {
        consequentDeltaScans++;
    }

    void countLdbSequenceScanned() {
        ldbSequencesScannedForConsequent++;
    }

    void countLdbSequenceAlreadyContainingConsequent() {
        ldbSequencesAlreadyContainingConsequent++;
    }

    void addNewConsequentOccurrences(int delta) {
        newConsequentOccurrences += delta;
    }

    void countRuleCreated() {
        rulesCreated++;
    }

    void countRuleUpdated() {
        rulesUpdated++;
    }

    void countRuleDropped() {
        rulesDropped++;
    }

    @Override
    public String toString() {
        return "RuleWorkCounters{created=" + rulesCreated + ", updated=" + rulesUpdated
                + ", dropped=" + rulesDropped
                + ", antecedentTreeLookups=" + antecedentTreeLookups
                + ", antecedentFullScans=" + antecedentFullScans
                + ", consequentFullScans=" + consequentFullScans
                + ", consequentDeltaScans=" + consequentDeltaScans
                + ", ldbScanned=" + ldbSequencesScannedForConsequent
                + ", ldbAlreadyHadConsequent=" + ldbSequencesAlreadyContainingConsequent
                + ", newConsequentOccurrences=" + newConsequentOccurrences + "}";
    }
}

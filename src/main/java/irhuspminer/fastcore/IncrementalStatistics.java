// SPDX-License-Identifier: MIT
package irhuspminer.fastcore;

/**
 * Machine-independent counts of ONE round of {@link FastIncrementalMiner}
 * (the first round is the static mining of the initial database). Counts,
 * never timings.
 *
 * <ul>
 *   <li>Batch: {@link #ldbSequences()} sequences the batch touched (extended
 *       or added), {@link #ndbSequences()} sequences it left unchanged.</li>
 *   <li>Step A: {@link #refreshedTouched()} tracked nodes the batch touched,
 *       refreshed from the touched sequences only;
 *       {@link #refreshedUntouched()} tracked nodes it did not touch, kept
 *       as they were (their regularity is read against the new number of
 *       sequences).</li>
 *   <li>Sequence visits, split by side: {@link #ldbSequenceVisits()} and
 *       {@link #ndbSequenceVisits()}; one visit is one sequence read while
 *       bounding the candidates of a node, building a projection, or
 *       matching a pattern. {@link #stepAVisits()} is the part of the
 *       touched-sequence visits made in step A.</li>
 *   <li>{@link #projectedNodes()}: candidates whose projection was built;
 *       {@link #expandedNodes()}: nodes (the root included) whose candidate
 *       extensions were bounded.</li>
 *   <li>Cuts, one count per mechanism: sequence-weighted utility,
 *       co-occurrence (EUCS), pair regularity, parent-occurrence regularity
 *       (both before the projection), the candidate bound, the bound that
 *       counts the unchanged sequences without reading them (step C),
 *       regularity during or after the projection, and the node condition.
 *       Cuts of tracked nodes in step B are counted apart:
 *       {@link #stepBCutByBound()} and {@link #stepBCutByRegularity()}.
 *       {@link #cappedRecordsWithheld()}: candidates in step C whose node's
 *       record, capped by a look-ahead cut, was not used to bound the
 *       unchanged sequences because an item has turned regular since.
 *       {@link #itemsTurnedRegular()}: items that held an occurrence before
 *       the round and turned from irregular to regular in it. When the
 *       database grows only by new sequences no pattern's largest gap can
 *       shrink, so this is always 0 there and the guard above never acts.
 *       {@link #strategy2Active()}: whether strategy 2 acted this round;
 *       {@link #strategy2Candidates()}: candidates it looked for in the
 *       touched sequences only; {@link #strategy2UnchangedVisits()}: the
 *       unchanged-sequence visits made while doing so, 0 by design.
 *       {@link #selectorReexpand()} and {@link #selectorPerCandidate()}: the
 *       parents for which the cost selector chose each path, with
 *       {@link #selectorA()} and {@link #selectorB()} the unchanged sequences
 *       the two paths would read, summed over those decisions;
 *       {@link #perCandidateCutByBound()}: candidates the per-candidate path
 *       cut on their bound over unread sequences after all, the cut having
 *       risen since the candidate was first evaluated (the bound is the same
 *       both times), each recorded under its parent.</li>
 *   <li>{@link #discoveredInStepC()}: nodes that entered the tree during
 *       step C; {@link #reexpandedParents()} parents re-expanded in step D,
 *       of which {@link #resetParents()} because step C found their record
 *       too loose to cut a candidate ({@link #resetParentsWithoutRecord()}
 *       of them held no record from the previous round, creating
 *       {@link #createdByResetWithoutRecord()} nodes)
 *       and {@link #createdInStepD()} nodes that entered the tree then;
 *       {@link #recordsCarried()} pruned-branch records carried to the next
 *       round without re-expansion.</li>
 *   <li>{@link #floor()}: the floor taken in step A, 0 in a round mined from
 *       scratch. {@link #thresholdDrop()}: that floor is below the
 *       previous round's pruning threshold. {@link #remined()}: the round was
 *       mined from scratch instead of updated (only under the update rules
 *       and the setting that do so).</li>
 *   <li>{@link #treeSize()} and {@link #records()}: sizes after the
 *       round.</li>
 * </ul>
 */
public final class IncrementalStatistics {

    long ldbSequences;
    long ndbSequences;
    long refreshedTouched;
    long refreshedUntouched;
    long ldbSequenceVisits;
    long ndbSequenceVisits;
    long stepAVisits;
    long projectedNodes;
    long expandedNodes;
    long cutBySwu;
    long cutByEucs;
    long cutByPairRegularity;
    long cutByParentOccurrence;
    long cutByBound;
    long cutByUnreadBound;
    long perCandidateCutByBound;
    long cappedRecordsWithheld;
    long itemsTurnedRegular;
    boolean strategy2Active;
    long strategy2Candidates;
    long strategy2UnchangedVisits;
    long selectorReexpand;
    long selectorPerCandidate;
    long selectorA;
    long selectorB;
    long cutByRegularity;
    long cutByNodeCondition;
    long stepBCutByBound;
    long stepBCutByRegularity;
    long discoveredInStepC;
    long reexpandedParents;
    long resetParents;
    long resetParentsWithoutRecord;
    long createdByResetWithoutRecord;
    long createdInStepD;
    long recordsCarried;
    long floor;
    boolean thresholdDrop;
    boolean remined;
    /** Under PREVIOUS_THRESHOLD_CERTIFIED: the update was not certified exact and the round was mined again. */
    boolean certificateFailed;
    /** Under PREVIOUS_THRESHOLD_REPAIRED: the parents re-expanded by the repair, and the certificate after it. */
    long repairedParents;
    /** The round was mined from scratch by the round-level choice. */
    boolean roundChoiceRemined;
    /** Projection cache: rows reused, and reads of covered sequences not made, in the round. */
    long projectionRowsReused;
    long projectionReadsSaved;
    long projectionCacheChecks;
    /** Under regular records only: cuts whose bound was not recorded because the extension is irregular. */
    long recordsSkippedAsIrregular;
    /** Under the irregularity memo: extensions noted irregular, and candidates skipped as known irregular. */
    long notedIrregular;
    long skippedKnownIrregular;
    /** Under the gated memo: state of the memo during the round (off, open, or closed for good). */
    String memoState = "off";
    boolean certifiedAfterRepair;
    long treeSize;
    long records;

    public long ldbSequences() { return ldbSequences; }
    public long ndbSequences() { return ndbSequences; }
    public long refreshedTouched() { return refreshedTouched; }
    public long refreshedUntouched() { return refreshedUntouched; }
    public long ldbSequenceVisits() { return ldbSequenceVisits; }
    public long ndbSequenceVisits() { return ndbSequenceVisits; }
    public long stepAVisits() { return stepAVisits; }
    public long projectedNodes() { return projectedNodes; }
    public long expandedNodes() { return expandedNodes; }
    public long cutBySwu() { return cutBySwu; }
    public long cutByEucs() { return cutByEucs; }
    public long cutByPairRegularity() { return cutByPairRegularity; }
    public long cutByParentOccurrence() { return cutByParentOccurrence; }
    public long cutByBound() { return cutByBound; }
    public long cutByUnreadBound() { return cutByUnreadBound; }
    public long perCandidateCutByBound() { return perCandidateCutByBound; }
    public long cappedRecordsWithheld() { return cappedRecordsWithheld; }
    public long itemsTurnedRegular() { return itemsTurnedRegular; }
    public boolean strategy2Active() { return strategy2Active; }
    public long strategy2Candidates() { return strategy2Candidates; }
    public long strategy2UnchangedVisits() { return strategy2UnchangedVisits; }
    public long selectorReexpand() { return selectorReexpand; }
    public long selectorPerCandidate() { return selectorPerCandidate; }
    public long selectorA() { return selectorA; }
    public long selectorB() { return selectorB; }
    public long cutByRegularity() { return cutByRegularity; }
    public long cutByNodeCondition() { return cutByNodeCondition; }
    public long stepBCutByBound() { return stepBCutByBound; }
    public long stepBCutByRegularity() { return stepBCutByRegularity; }
    public long discoveredInStepC() { return discoveredInStepC; }
    public long reexpandedParents() { return reexpandedParents; }
    public long resetParents() { return resetParents; }
    public long resetParentsWithoutRecord() { return resetParentsWithoutRecord; }
    public long createdByResetWithoutRecord() { return createdByResetWithoutRecord; }
    public long createdInStepD() { return createdInStepD; }
    public long recordsCarried() { return recordsCarried; }
    public long floor() { return floor; }
    public boolean thresholdDrop() { return thresholdDrop; }
    public boolean remined() { return remined; }
    public boolean certificateFailed() { return certificateFailed; }
    public long repairedParents() { return repairedParents; }
    public boolean roundChoiceRemined() { return roundChoiceRemined; }
    public long projectionRowsReused() { return projectionRowsReused; }
    public long projectionReadsSaved() { return projectionReadsSaved; }
    public long projectionCacheChecks() { return projectionCacheChecks; }
    public long recordsSkippedAsIrregular() { return recordsSkippedAsIrregular; }
    public long notedIrregular() { return notedIrregular; }
    public long skippedKnownIrregular() { return skippedKnownIrregular; }
    public String memoState() { return memoState; }
    public boolean certifiedAfterRepair() { return certifiedAfterRepair; }
    public long treeSize() { return treeSize; }
    public long records() { return records; }

    @Override
    public String toString() {
        return "ldb=" + ldbSequences + " ndb=" + ndbSequences + " touched=" + refreshedTouched
                + " untouched=" + refreshedUntouched + " ldbVisits=" + ldbSequenceVisits + " ndbVisits=" + ndbSequenceVisits
                + " stepAVisits=" + stepAVisits + " projected=" + projectedNodes + " expanded=" + expandedNodes
                + " cutSwu=" + cutBySwu
                + " cutEucs=" + cutByEucs + " cutPairReg=" + cutByPairRegularity + " cutParentOcc=" + cutByParentOccurrence
                + " cutBound=" + cutByBound + " cutUnreadBound=" + cutByUnreadBound + " cappedWithheld=" + cappedRecordsWithheld + " turnedRegular=" + itemsTurnedRegular + " strategy2=" + strategy2Active + " strategy2Candidates=" + strategy2Candidates
                + " selectorReexpand=" + selectorReexpand + " selectorPerCandidate=" + selectorPerCandidate + " selectorA=" + selectorA + " selectorB=" + selectorB + " cutReg=" + cutByRegularity
                + " cutNode=" + cutByNodeCondition + " bCutBound=" + stepBCutByBound + " bCutReg=" + stepBCutByRegularity
                + " discoveredC=" + discoveredInStepC + " reexpandedD=" + reexpandedParents + " resetD=" + resetParents + " resetNoRecordD=" + resetParentsWithoutRecord + " createdNoRecordD=" + createdByResetWithoutRecord + " createdD=" + createdInStepD
                + " carried=" + recordsCarried + " drop=" + thresholdDrop + " remined=" + remined + " tree=" + treeSize + " records=" + records;
    }
}

// SPDX-License-Identifier: MIT
package irhuspminer.utility;

import org.junit.jupiter.api.Test;
import preprocessing.model.Element;
import preprocessing.model.ItemUtility;
import preprocessing.model.QSequence;
import preprocessing.model.SequenceDatabase;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Checks the utility layer against the numbers PUBLISHED with the prior work
 * these definitions come from, not against this implementation's own output.
 * The example database is the original one from that paper, and each expected
 * value below is a figure printed there.
 *
 * That is what makes this evidence rather than self-agreement: the utility,
 * remaining-utility, prefix-extension and tightened-bound definitions are
 * intricate enough that an implementation can be self-consistently wrong, and
 * only an external set of numbers can say so.
 *
 * The method names carry the definition numbers OF THE CITED PAPER, which are
 * fixed and citable. Numbering from the manuscript being written here is
 * deliberately kept out of the code: it changes whenever that manuscript is
 * reorganised, and a reference to it would then be silently wrong.
 */
class SequenceUtilityGroundTruthTest {

    private static final int A = 1, B = 2, C = 3, D = 4, E = 5, F = 6;

    private static double profitOf(int itemId) {
        switch (itemId) {
            case A: return 3;
            case B: return 4;
            case C: return 1;
            case D: return 2;
            case E: return 1;
            case F: return 2;
            default: throw new IllegalArgumentException("no profit defined for item id " + itemId);
        }
    }

    private static Element el(long ts, int... itemIdQty) {
        List<ItemUtility> items = new ArrayList<>();
        for (int i = 0; i < itemIdQty.length; i += 2) {
            int id = itemIdQty[i];
            int qty = itemIdQty[i + 1];
            items.add(new ItemUtility(id, qty, profitOf(id)));
        }
        return new Element(ts, items);
    }

    private static Pattern itemsetPattern(int... itemIds) {
        List<List<Integer>> itemsets = new ArrayList<>();
        List<Integer> one = new ArrayList<>();
        for (int id : itemIds) one.add(id);
        itemsets.add(one);
        return new Pattern(itemsets);
    }

    private static Pattern sequencePattern(int... oneItemPerEvent) {
        List<List<Integer>> itemsets = new ArrayList<>();
        for (int id : oneItemPerEvent) {
            itemsets.add(Arrays.asList(id));
        }
        return new Pattern(itemsets);
    }

    /** The example database published with the prior work, before its growth batch. */
    private static SequenceDatabase table1aOriginal() {
        QSequence s1 = new QSequence("s1", Arrays.asList(
                el(1, A, 5, B, 3), el(2, D, 1), el(3, B, 6)));
        QSequence s2 = new QSequence("s2", Arrays.asList(
                el(1, A, 1, C, 1), el(2, A, 4, C, 6), el(3, C, 2), el(4, E, 1), el(5, D, 2)));
        QSequence s3 = new QSequence("s3", Arrays.asList(
                el(1, C, 2), el(2, B, 5), el(3, D, 4), el(4, A, 2)));
        QSequence s4 = new QSequence("s4", Arrays.asList(el(1, E, 5), el(2, C, 2)));
        QSequence s5 = new QSequence("s5", Arrays.asList(
                el(1, A, 1, C, 1), el(2, A, 5, C, 1, E, 1)));

        Map<String, QSequence> m = new LinkedHashMap<>();
        m.put("s1", s1);
        m.put("s2", s2);
        m.put("s3", s3);
        m.put("s4", s4);
        m.put("s5", s5);
        return new SequenceDatabase(m);
    }

    @Test
    void definition1_itemUtility_uA2s2_equals12() {
        SequenceDatabase db = table1aOriginal();
        assertEquals(12.0, SequenceUtility.itemUtilityAt(A, 1, db.get("s2")), 1e-9);
    }

    @Test
    void definition3_uAC_2s5_equals16() {
        SequenceDatabase db = table1aOriginal();
        assertEquals(16.0, SequenceUtility.u(itemsetPattern(A, C), db.get("s5")), 1e-9);
    }

    @Test
    void definition2_instanceUtility_uAC12s2_equals9() {
        SequenceDatabase db = table1aOriginal();
        assertEquals(9.0,
                SequenceUtility.instanceUtility(sequencePattern(A, C), new int[]{0, 1}, db.get("s2")), 1e-9);
    }

    @Test
    void definition3_uSequenceAC_s2_equalsMaxOfThreeInstances() {
        SequenceDatabase db = table1aOriginal();
        assertEquals(14.0, SequenceUtility.u(sequencePattern(A, C), db.get("s2")), 1e-9,
                "max{9,5,14} = 14");
    }

    @Test
    void definition4_uDatabase_AC_equals18() {
        SequenceDatabase db = table1aOriginal();
        assertEquals(18.0, SequenceUtility.uDatabase(sequencePattern(A, C), db), 1e-9,
                "the pattern occurs in two sequences, contributing 14 and 4");
    }

    @Test
    void definition13_remainingUtility_matchesPublishedExamples() {
        SequenceDatabase db = table1aOriginal();
        assertEquals(7.0, SequenceUtility.remainingUtility(C, 1, db.get("s2")), 1e-9, "ru(c,2,s2)");
        assertEquals(5.0, SequenceUtility.remainingUtility(C, 2, db.get("s2")), 1e-9, "ru(c,3,s2)");
        assertEquals(25.0, SequenceUtility.remainingUtility(C, 0, db.get("s2")), 1e-9, "ru(c,1,s2)");
        assertEquals(24.0, SequenceUtility.remainingUtility(D, 1, db.get("s1")), 1e-9, "ru(d,2,s1)");
    }

    @Test
    void definition15_tsu1Sequence_c_s2_equals26() {
        SequenceDatabase db = table1aOriginal();
        assertEquals(26.0, SequenceUtility.tsu(sequencePattern(C), db.get("s2")), 1e-9);
    }

    @Test
    void definition16_tsuLSequence_equalBranch_ad_s1_equals41() {
        SequenceDatabase db = table1aOriginal();
        assertEquals(41.0, SequenceUtility.tsu(sequencePattern(A, D), db.get("s1")), 1e-9,
                "the branch where the parent's best embedding ends at its earliest extension position");
    }

    @Test
    void definition14_peu_matchesPublishedExamples() {
        SequenceDatabase db = table1aOriginal();
        assertEquals(25.0, SequenceUtility.peu(sequencePattern(A), 1, db.get("s2")), 1e-9, "PEU(a,2,s2)");
        assertEquals(0.0, SequenceUtility.peu(sequencePattern(A), 3, db.get("s3")), 1e-9, "PEU(a,4,s3)");
        assertEquals(19.0, SequenceUtility.peu(sequencePattern(A, C), db.get("s2")), 1e-9, "PEU(<a><c>,s2)");
        assertEquals(24.0, SequenceUtility.peuDatabase(sequencePattern(A, C), db), 1e-9, "PEU_D(<a><c>)");
    }

    @Test
    void definition16_tsuLSequence_unequalBranch_acThenC_s2_equals29() {
        SequenceDatabase db = table1aOriginal();
        List<List<Integer>> acThenC = new ArrayList<>();
        acThenC.add(Arrays.asList(A, C));
        acThenC.add(Arrays.asList(C));
        Pattern acc = new Pattern(acThenC);
        assertEquals(29.0, SequenceUtility.tsu(acc, db.get("s2")), 1e-9,
                "the other branch, where it does not, and the bound falls back to the parent's "
                        + "prefix extension utility");
    }
}

// SPDX-License-Identifier: MIT
package irhuspminer;

import irhuspminer.fastcore.FastCoreConfig;
import irhuspminer.fastcore.FastTopKMiner;
import org.junit.jupiter.api.Test;
import preprocessing.model.Element;
import preprocessing.model.ItemUtility;
import preprocessing.model.QSequence;
import preprocessing.model.SequenceDatabase;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The fast core accepts only strictly positive whole-number utilities. With
 * an item worth zero the bounds are no longer upper bounds (remaining
 * utility of zero is read as "nothing left to extend"), and with fractions
 * the comparisons would no longer be exact. Such input is refused with a
 * message naming the item, rather than mined into a silently wrong result.
 */
class FastCoreInputTest {

    private static SequenceDatabase single(double unitProfit) {
        Element e = new Element(1, List.of(new ItemUtility(1, 2, 5), new ItemUtility(2, 1, unitProfit)));
        return new SequenceDatabase(Map.of("c1", new QSequence("c1", List.of(e))));
    }

    @Test
    void zeroUtilityIsRefused() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> new FastTopKMiner(single(0.0), 1, 1, FastCoreConfig.full()));
        assertTrue(e.getMessage().contains("item 2"), e.getMessage());
    }

    @Test
    void negativeUtilityIsRefused() {
        assertThrows(IllegalArgumentException.class, () -> new FastTopKMiner(single(-3.0), 1, 1, FastCoreConfig.full()));
    }

    @Test
    void fractionalUtilityIsRefused() {
        assertThrows(IllegalArgumentException.class, () -> new FastTopKMiner(single(2.5), 1, 1, FastCoreConfig.full()));
    }

    @Test
    void wholePositiveUtilityIsAccepted() {
        assertEquals(1, new FastTopKMiner(single(3.0), 1, 1, FastCoreConfig.full()).mine().size());
    }

    @Test
    void bufferSmallerThanKIsRefused() {
        assertThrows(IllegalArgumentException.class,
                () -> new FastTopKMiner(single(3.0), 3, 1, 2, FastCoreConfig.full()));
    }
}

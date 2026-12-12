// SPDX-License-Identifier: MIT
package irhuspminer;

import irhuspminer.fastcore.FastCoreConfig;
import irhuspminer.fastcore.FastTopKMiner;
import org.junit.jupiter.api.Test;
import preprocessing.model.SequenceDatabase;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The regularity threshold is a fixed number of sequences, the same in every
 * round. A previous round mined with another threshold is refused, with a
 * message naming both values, instead of being continued into a silently
 * wrong result: children cut as irregular were not recorded, and under a
 * larger threshold some of them would be regular.
 */
class RegularityThresholdIsFixedTest {

    @Test
    void aPreviousRoundWithAnotherThresholdIsRefused() {
        Random rnd = new Random(20261001L);
        SequenceDatabase db = GrowthScenarios.randomDatabase(rnd, 8, 5);
        SequenceDatabase grown = GrowthScenarios.grow(rnd, db, 5, GrowthScenarios.Protocol.NEW_CUSTOMERS_ONLY);

        MiningResult fromDefinitionMiner = new IrhuspMinerStatic(db, 3, 4).mineFull();
        MiningResult fromFastCore = new FastTopKMiner(db, 3, 4, FastCoreConfig.full()).mineFull();
        assertEquals(4, fromDefinitionMiner.getMaxReg());
        assertEquals(4, fromFastCore.getMaxReg());

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> new IrhuspMinerIncremental(db, grown, 3, 5).mine(fromDefinitionMiner));
        assertTrue(e.getMessage().contains("4") && e.getMessage().contains("5"), e.getMessage());
        assertThrows(IllegalArgumentException.class,
                () -> new IrhuspMinerIncremental(db, grown, 3, 3).mine(fromFastCore));

        // The same threshold is accepted, and the round carries it on.
        MiningResult next = new IrhuspMinerIncremental(db, grown, 3, 4).mine(fromFastCore);
        assertEquals(4, next.getMaxReg());
    }
}

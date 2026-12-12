// SPDX-License-Identifier: MIT
package irhuspminer;

import irhuspminer.fastcore.FastCoreConfig;
import irhuspminer.fastcore.FastTopKMiner;
import irhuspminer.utility.Pattern;
import org.junit.jupiter.api.Test;
import preprocessing.model.SequenceDatabase;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Both miners against an INDEPENDENT implementation: the fixed-threshold
 * engine the fast core is ported from, run with every pruning switch off on
 * its own sample database, returned every occurring pattern with its utility
 * and regularity (resource rhuspm-paper-sample/rhuspm_all_patterns.tsv, see
 * RunPaper.java.txt beside it for how it was produced).
 *
 * From that list the top-k for ANY k and ANY regularity threshold follows by
 * filtering and sorting, so the check covers the whole parameter range of
 * this database rather than the one threshold pair the engine published.
 */
class FastCorePaperSampleTest {

    private static final class Expected {
        final Pattern pattern;
        final long utility;
        final int regularity;

        Expected(Pattern pattern, long utility, int regularity) {
            this.pattern = pattern;
            this.utility = utility;
            this.regularity = regularity;
        }
    }

    private static SequenceDatabase database() {
        return FastCoreTestSupport.readQuantitative(
                FastCoreTestSupport.resource("paper_seq.txt"), FastCoreTestSupport.resource("paper_eui.txt"));
    }

    private static List<Expected> allPatterns() {
        List<Expected> out = new ArrayList<>();
        for (String line : FastCoreTestSupport.resource("rhuspm_all_patterns.tsv").split("\n")) {
            if (line.isBlank() || line.startsWith("#")) {
                continue;
            }
            String[] f = line.split("\t");
            out.add(new Expected(FastCoreTestSupport.parsePattern(f[0]), Long.parseLong(f[1]), Integer.parseInt(f[2])));
        }
        return out;
    }

    private static List<String> expectedTopK(List<Expected> all, int k, long maxReg) {
        List<Expected> regular = new ArrayList<>();
        for (Expected e : all) {
            if (e.regularity <= maxReg) {
                regular.add(e);
            }
        }
        regular.sort(Comparator.comparingLong((Expected e) -> e.utility).reversed()
                .thenComparing(e -> e.pattern));
        List<String> out = new ArrayList<>();
        for (int i = 0; i < Math.min(k, regular.size()); i++) {
            out.add(regular.get(i).pattern + "=" + (double) regular.get(i).utility);
        }
        return out;
    }

    @Test
    void fixtureMatchesWhatTheEnginePublishedForItsSample() {
        // The engine's own check states 7 patterns at utility ratio 0.2 and regularity ratio 0.5.
        // Its thresholds: ceil(0.2 * total utility) and floor(0.5 * number of sequences).
        List<Expected> all = allPatterns();
        assertEquals(189, all.size(), "rows in the fixture");
        long totalUtility = 0;
        for (var s : database().allSequences()) {
            totalUtility += (long) s.getUtility();
        }
        assertEquals(148, totalUtility, "total utility of the sample, as the engine reported it");
        long minUtil = (long) Math.ceil(totalUtility * 0.2);
        int maxReg = (int) (6 * 0.5);
        long count = all.stream().filter(e -> e.utility >= minUtil && e.regularity <= maxReg).count();
        assertEquals(7, count, "patterns at the thresholds the engine published");
    }

    @Test
    void bothMinersReproduceTheIndependentResultForEveryKAndRegularityThreshold() {
        SequenceDatabase db = database();
        List<Expected> all = allPatterns();
        int comparisons = 0;
        for (long maxReg = 1; maxReg <= 6; maxReg++) {
            for (int k = 1; k <= 40; k++) {
                List<String> expected = expectedTopK(all, k, maxReg);
                assertEquals(expected, FastCoreTestSupport.ranked(new IrhuspMinerStatic(db, k, maxReg).mineFull()),
                        "definition-based miner, k=" + k + " maxReg=" + maxReg);
                comparisons++;
                for (FastCoreConfig config : FastCoreTestSupport.allConfigs()) {
                    assertEquals(expected,
                            FastCoreTestSupport.ranked(new FastTopKMiner(db, k, maxReg, config).mineFull()),
                            "fast core " + config + ", k=" + k + " maxReg=" + maxReg);
                    comparisons++;
                }
            }
        }
        System.out.println("paper sample: comparisons=" + comparisons);
    }
}

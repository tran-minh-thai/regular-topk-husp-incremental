// SPDX-License-Identifier: MIT
package irhuspminer;

import irhuspminer.fastcore.FastCoreConfig;
import irhuspminer.fastcore.FastIncrementalMiner;
import irhuspminer.utility.Pattern;
import irhuspminer.utility.SequenceUtility;
import org.junit.jupiter.api.Test;
import preprocessing.model.Element;
import preprocessing.model.QSequence;
import preprocessing.model.SequenceDatabase;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The exact cover of a record against the definition core: for every record after every round, the cover is at least
 * the definition's PEU of every regular untracked one-item extension of the node, and it is zero exactly when the node
 * has no regular untracked extension. Regularity and PEU are computed here from the database and the definition, not
 * from the fast core.
 */
class RecordDiagnosticsTest {

    static boolean regular(Pattern p, SequenceDatabase db, long maxReg) {
        List<QSequence> seqs = new ArrayList<>(db.asMap().values());
        int last = 0;
        boolean any = false;
        for (int s = 1; s <= seqs.size(); s++) {
            if (SequenceUtility.occursIn(p, seqs.get(s - 1))) {
                if (s - last > maxReg) {
                    return false;
                }
                last = s;
                any = true;
            }
        }
        return any && seqs.size() + 1 - last <= maxReg;
    }

    static List<Pattern> extensions(Pattern parent, TreeSet<Integer> items) {
        List<Pattern> out = new ArrayList<>();
        for (int x : items) {
            List<List<Integer>> s = new ArrayList<>(parent.itemsets());
            s.add(List.of(x));
            out.add(new Pattern(s));
            if (!parent.isEmpty()) {
                List<Integer> lastSet = parent.itemsets().get(parent.itemsets().size() - 1);
                if (x > lastSet.get(lastSet.size() - 1)) {
                    List<List<Integer>> i = new ArrayList<>(parent.itemsets());
                    List<Integer> grown = new ArrayList<>(lastSet);
                    grown.add(x);
                    i.set(i.size() - 1, grown);
                    out.add(new Pattern(i));
                }
            }
        }
        return out;
    }

    @Test
    void theExactCoverIsAtLeastTheDefinitionsPeuOfEveryRegularUntrackedExtensionAndZeroWhenThereIsNone() {
        int records = 0;
        int zero = 0;
        int belowCover = 0;
        for (int trial = 0; trial < 150; trial++) {
            Random rnd = new Random(1031L + trial);
            int k = 1 + rnd.nextInt(3);
            long rho = 2 + rnd.nextInt(4);
            SequenceDatabase db = GrowthScenarios.randomDatabase(rnd, 6 + rnd.nextInt(5), 5);
            FastIncrementalMiner miner = new FastIncrementalMiner(db, k, rho, k, FastCoreConfig.baseline(),
                    FastIncrementalMiner.Options.all(), FastIncrementalMiner.Update.DROP_AWARE, 0L, 0L);
            for (int r = 1; r <= 6; r++) {
                db = GrowthScenarios.grow(rnd, db, 5, GrowthScenarios.Protocol.NEW_CUSTOMERS_ONLY);
                miner.update(db);
                TreeSet<Integer> items = new TreeSet<>();
                for (QSequence q : db.asMap().values()) {
                    for (Element e : q.getElements()) {
                        e.getItems().forEach(iu -> items.add(iu.getItemId()));
                    }
                }
                for (FastIncrementalMiner.RecordDiagnostic d : miner.recordDiagnostics()) {
                    records++;
                    double best = 0;
                    boolean anyRegular = false;
                    for (Pattern c : extensions(d.parent, items)) {
                        if (d.trackedChildren.contains(c) || !regular(c, db, rho)) {
                            continue;
                        }
                        anyRegular = true;
                        best = Math.max(best, SequenceUtility.peuDatabase(c, db));
                    }
                    String where = "trial " + trial + " round " + r + " record of " + d.parent;
                    assertTrue(d.exactCover >= best, where + ": cover " + d.exactCover + " below a regular child's PEU "
                            + best);
                    assertEquals(anyRegular, d.exactCover > 0, where + ": zero cover exactly when nothing regular");
                    zero += d.exactCover == 0 ? 1 : 0;
                    belowCover += d.value < d.exactCover ? 1 : 0;
                }
            }
        }
        System.out.println("record diagnostics: records checked " + records + ", with zero cover " + zero
                + ", with a value below the cover " + belowCover);
        assertTrue(records > 0 && zero > 0 && zero < records, "both kinds of record must occur");
    }
}

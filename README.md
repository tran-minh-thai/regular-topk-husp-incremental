# IRHUSP-Miner & IRHUSP-Rule

Mining the **Top-k REGULAR high-utility sequential patterns** and the **sequential rules** generated from
them, with **incremental updates** as the database grows.

This repository holds the **source code**, the **dataset build**, the **measurement artifacts** and the
**setup instructions**: enough for someone else to run everything again and check every number. The
working notes and the manuscript are kept outside the repository.

## The problem

The database is a set of **transaction sequences, one per customer**: each element of a sequence is the
set of items bought at **one point in time**, with their quantities and unit prices.

A sequential pattern is scored on two criteria at once:

- **utility**: the total value it brings over the whole database;
- **regularity**: it occurs **spread evenly** along the database rather than in a cluster. Precisely: the
  largest gap between two consecutive occurrences, counting the gap from the start of the database to the
  first occurrence and from the last occurrence to the end of the database.

The database is **append-only**: an update batch extends existing sequences or adds new customers, and
never changes or deletes an old transaction. The whole incremental part rests on this assumption. The
experiments use the narrower model in which a batch only adds new sequences at the end (see
`datasets/README.md`).

## Two algorithms

### IRHUSP-Miner — `src/main/java/irhuspminer/`

Finds the Top-k patterns by depth-first search over the candidate tree, pruning with both a **utility upper
bound** and **regularity**. The incremental version updates the result of the previous round:

- a pattern **not touched** by the batch keeps its utility and its upper bound **exactly**, without a
  rescan; only its regularity is asked again against the new database size;
- a pattern that **is touched** is rescanned on the grown database;
- **new** candidates are searched only among the items the batch brings in, but once a new node is found,
  **its whole subtree** is searched in full;
- the Top-k threshold **can fall** between two rounds: a Top-k pattern that does not occur again has its
  trailing gap widen as sequences are added, can lose regularity and leave the Top-k. The pruning floor is
  therefore **not** the previous round's threshold but the k'-th largest utility (k' = k by default) among
  the tracked nodes still regular on the new database, which never exceeds the true threshold;
- every node (and the root) records **the largest bound among its children cut by the utility bound**.
  When the cut falls to that value, the untracked children of the node are expanded again over the whole
  item set; until then the value is carried to the next round.

**The regularity threshold is a fixed number of sequences**, the same in every round (not a fraction of the
number of sequences). Every incremental argument about regularity relies on this, so the incremental version
**refuses** a previous result mined under another threshold.

Regularity is computed **lazily**, at the time it is asked rather than frozen, because a pattern can get
worse only because the database got longer, without occurring again.

**Two static cores.** `IrhuspMinerStatic` computes every quantity straight from the definitions
(enumerating every embedding), so it can be checked but is slow; it is the **reference**.
`fastcore/FastTopKMiner` ports the fixed-threshold core of
[rhuspm-miner](https://github.com/tran-minh-thai/rhuspm-miner) (CSR layout, a projected database in three
arrays, EUCS, the PEU/TSU/LA-PEU bounds) to Top-k with a rising threshold: every comparison uses the current
threshold, nothing is filtered globally by a threshold, and every cut records under its parent a bound that
**does not depend on the threshold**, for the next incremental round to use. All sixteen combinations of
switches must return the same Top-k as the reference.

**The fast incremental version.** `fastcore/FastIncrementalMiner` runs the four steps of the definition-based
incremental version on the layout of the fast core, and keeps its state across rounds: a growing database
(`GrowingDatabase`: sequence rows written by appending, dense item ids, an inverted index, SWU and
co-occurrence values maintained per batch), the tracked tree with the utility, bound and occurrence list of
every node, and the records of the cut branches. Each step reads only what its argument needs:

- step A walks down the tree carrying the projection **on the touched sequences**; a node whose projection
  is empty has an untouched subtree and nothing is read; a touched node is updated by a difference (remove
  the old version's contribution, add the new one's; the old version is a prefix of the new one, so both are
  read from the same rows);
- step C reads unchanged sequences only when the inverted index shows a sequence holding both the parent
  pattern and the new item, and the bound computed without reading them is not enough to cut;
- before any projection, a candidate is cut if the set of sequences that could hold it is already not
  regular: the sequences holding two of its items, or holding the parent node and the new item.

No choice in `FastIncrementalMiner.Options` changes the Top-k; this is checked after every round.

Under the look-ahead bound, a branch cut at the cut value c is recorded as min(PEU, c): the look-ahead bound
counts only regular items with SWU >= c, so c bounds every descendant all of whose items were regular at the
cut. Step D can rely on that value; step C uses it as the bound of the unchanged sequences only while no item
has turned from irregular to regular since the cut (counterexample without that condition:
`LookAheadRecordTest`).

`FastIncrementalMiner.Update` chooses the update rule: drop-aware (the default, exact in every round); keep
the previous threshold (the naive comparison method, wrong when the threshold falls); keep the previous
threshold but mine from scratch when a pattern of the previous Top-k loses regularity (exact); mine from
scratch every round with the search of the first round, on the same implementation (exact; the re-mining
baseline of the time comparison); drop-aware with the floor set to zero (exact; the floor ablation). The rules
share one code and differ only in the floor, in step D, and in whether a round is mined from scratch.
`setRemineAboveTouchedFraction(τ)` makes the miner adaptive (arm T3-hybrid): a round whose share of sequences
touched by the batch, over the sequences after the batch, exceeds τ is mined from scratch with the search of
round 0 (rebuilding the tree and the records), and the other rounds are updated; both ways are exact.

**The experiment runner.** `experiments/ExperimentRunner` runs one arm (`Arm`) on one chain of batches and
writes two files: one row of counters per round (the Top-k, a hash of the Top-k in ranking order, whether it
matches mining from scratch) into a record under `results-invariant/`, and one row of time and memory per
round and repetition into the paired record. Only the arm's own work is timed; reading and merging the
batches is not. The list of runs is generated from `experiments/campaign.json` by `tools/campaign.py`; the
commands for the measurement machine are in `RUNBOOK.md`.

### IRHUSP-Rule — `src/main/java/irhusprule/`

From every Top-k pattern with two or more itemsets, splits at every **split point** to generate rules
`X ⇒ Y`, keeping `X` and `Y` as **sub-patterns** (not flattened).

Every rule keeps four **counts** (the sequences holding the source pattern, holding `X`, holding `Y`, and the
utility of the source pattern) and **seven measures, each an O(1) formula** over those four numbers: support,
confidence, utility, lift, conviction, all-confidence, Kulczynski. Incremental maintenance therefore reduces
to maintaining the counts.

As the database grows, the utility and the number of sequences holding the source pattern and `X` are read
straight from the updated tree; only the number of sequences holding `Y` is maintained on its own, by scanning
**only the extended sequences** and adding **truly new occurrences**: a sequence that was extended and already
held `Y` is not counted twice.

## Building and running the tests

Needs JDK 11 or later and Maven.

```bash
mvn test
```

The tests are four kinds of evidence, deliberately different in what they compare against:

| kind | compared against |
|---|---|
| published numbers | the values printed in the work being built on |
| hand-worked examples | databases built so that the result is an example worked out by hand |
| differential | the pruned version against exhaustive search; the incremental version against mining from scratch, **compared exactly, no tolerance** |
| by definition | the object recomputed from its definition, which catches faults on a **shared path** that a differential comparison cannot |

## Layout

```
.
├── pom.xml                       Maven, Java 11, JUnit 5
├── src/main/java/
│   ├── preprocessing/            reading transactions, building per-customer sequences, splitting into batches
│   │   ├── io/                   TransactionRecord, TransactionReader
│   │   ├── model/                ItemUtility, Element, QSequence, SequenceDatabase
│   │   ├── SequenceBuilder       build() from scratch and incremental merge()
│   │   └── BatchSplitter         batches by share or by point in time
│   ├── irhuspminer/
│   │   ├── regularity/           Occ(P) and lazily computed regularity
│   │   ├── utility/              Pattern, SequenceUtility (utility, upper bounds, PEU)
│   │   ├── IrhuspMinerStatic     static mining + Expand
│   │   ├── IrhuspMinerIncremental  incremental update
│   │   ├── MiningResult          Top-k + final threshold + surviving tree + bounds of cut branches
│   │   ├── MinerWorkCounters     work counters, machine-independent
│   │   ├── fastcore/             the fast Top-k core: static (FastTopKMiner) and incremental (FastIncrementalMiner,
│   │   │                         GrowingDatabase, IncrementalStatistics)
│   │   ├── CandidateNode, LdbPartition
│   ├── checks/                   tools that read split data: round-by-round comparison with mining from scratch,
│   │                             the regularity filter probe, regularity threshold calibration (RegularityCalibration)
│   ├── experiments/              the experiment runner: one arm on one chain of batches, two result files
│   └── irhusprule/
│       ├── SequentialRule        a rule + four counts + seven measures
│       ├── IrhuspRuleMiner       generating the whole rule set from scratch
│       ├── IrhuspRuleIncremental maintenance as the database grows
│       ├── RuleId, RuleSet, RuleWorkCounters
│       └── RuleThresholds, RuleFilter, RuleReport
├── src/test/java/                JUnit 5, mirroring the layout above
├── datasets/                     dataset build scripts + checksum manifests
├── experiments/campaign.json     datasets, calibrated ρ levels, scenarios KB1–KB7
├── tools/                        checking tools and the run recorder
├── RUNBOOK.md                    commands for the measurement machine, delivered by git
├── results/                      TIME measurements, written only on the declared measurement machine
├── results-probe/                probes on the development machine
└── results-invariant/            COUNTER quantities, valid from any machine
```

### Three result trees, separated by DIRECTORY

Separated by directory rather than by an `is_probe` column: a column can be filtered, and a filter can be
forgotten.

| tree | runs where | has time columns |
|---|---|---|
| `results-probe/` | any machine | **no**: without the column nobody can quote it by mistake |
| `results/` | **only the measurement machine declared in RUNBOOK.md** | yes |
| `results-invariant/` | any machine | no: counters do not depend on the machine |

Every run writes a `run_meta.json`: the command verbatim, the commit, **the state of the working tree**, the
environment. A commit hash recorded from a tree with uncommitted edits describes code that **never ran**, so
that state is recorded rather than assumed clean.

## Input data format

Every conversion script must write a CSV with exactly these columns before the data goes to
`SequenceBuilder` (the first line is a header, recognised and skipped):

```
customer_id,timestamp,item_id,quantity,unit_profit
```

`unit_profit` must be **positive**. The utility upper bound used for pruning (TSU) reads a remaining utility
of 0 as "nothing left to extend"; with an item of unit price 0 that bound can fall below the utility of the
pattern itself, and pruning, static and incremental alike, is no longer exact.

## `tools/`

| tool | does |
|---|---|
| `check_source_language.py` | every published file must be English; no file may refer into a document outside the repository; source files carry no manuscript numbering. Exits non-zero on a violation |
| `verify_rule_tests_reject_faults.py`, `verify_miner_tests_reject_faults.py`, `verify_fastcore_tests_reject_faults.py`, `verify_fastincremental_tests_reject_faults.py`, `verify_dataset_tests_reject_faults.py` | inject faults into the production code itself (the rule part, the pattern miner) and require the tests to fail in every case; report which tests failed. The shared part is `fault_injection.py` |
| `run_and_record.py` | runs a command and records the command, the commit, the tree state, the environment (with a hash of the hardware identifier, the CPU, the RAM, the exact Java runtime version and vendor) and the output. With `--timing-into`, also writes a paired timing record under the same run id; the `results/` tree accepts it only on the measurement machine declared in `results/MEASUREMENT_MACHINE.txt` and only from the Java runtime that file locks. **Refuses to run** outside a git repository; **redacts timing numbers** when writing into a machine-independent tree; **records no absolute path** of the machine (replaced by placeholders, counted) |
| `summarize_incremental_counters.py` | summarises the per-round counters of recorded `IncrementalAgainstScratch` runs: rounds that differ from mining from scratch, the reads of step A against the size of the touched part (the LDB size from the manifest), the unchanged-sequence reads with the LDB/NDB strategies on and off. **Refuses** records from several builds or from a modified tree. Exits non-zero when a round differs or a bound is exceeded |
| `campaign.py` | chooses three ρ levels per dataset from the calibration records by the rule written in the code, prints and runs the runs of a scenario (mining from scratch first in every cell; skips a run already recorded by the same code; stops when an exact arm differs from mining from scratch, when a result does not repeat, or when the code changes during the run), and estimates the cost. Tested by `test_campaign.py`, fault-injected by `verify_campaign_tests_reject_faults.py` |
| `verify_runner_tests_reject_faults.py` | injects faults into the experiment runner: the wrong arm written, the Top-k compared as a set only, round 0 dropped, loading time counted, and others |
| `declare_measurement_machine.py` | run once on the measurement machine: writes `results/MEASUREMENT_MACHINE.txt`, the host id and the Java runtime (exact version and vendor) the recorder checks and, as comments, the CPU, cores, memory, operating system, GPU and the Python, Java and Maven versions; standard library only, macOS, Windows and Linux. Refuses to overwrite another machine's declaration, a host id of the old form (a hash of the host name, which macOS changes with the network) or a changed Java runtime unless `--replace` is given, and reads the written file back through the recorder. Tested by `test_declare_measurement_machine.py`, fault-injected by `verify_machine_declaration_tests_reject_faults.py` |
| `check_artifact_provenance.py` | every artifact must point to a commit that **exists**, declare its tree state, and a machine-independent tree must **hold no time numbers**. Exits non-zero on a violation |

```bash
python3 tools/check_source_language.py
python3 tools/check_artifact_provenance.py
python3 tools/verify_rule_tests_reject_faults.py
python3 tools/run_and_record.py --into results-invariant/test-suite -- mvn -o test
```

Run everything through `run_and_record.py`, **including a quick trial run**: that is the run whose number
gets quoted later. After any rewrite of the git history, run `check_artifact_provenance.py`: a commit hash
recorded in an artifact **does not update itself**, and an artifact pointing to a commit that no longer exists
cannot be traced back.

`.gitattributes` turns off line-ending normalisation for all three result trees, so the bytes of an artifact
stay the same through a checkout on any operating system.

## Deliberate scope

Both algorithms put **verifiable correctness** first and optimisation second:

- the utility quantities enumerate **every embedding** of a pattern in a sequence, as the definition says,
  without yet carrying the extension positions forward step by step;
- when a new node is found, its whole subtree is rescanned in full, instead of using extra fields to avoid
  scanning the unchanged part.

The result is **correct** in both cases, and checked; the optimisation is the next step.

## License

The code is released under the MIT License (see `LICENSE`); every source file carries the tag
`SPDX-License-Identifier: MIT`. A comparison of every source file with the SPMF library
(`results-invariant/license-provenance-2026-12-12/`) finds no file derived from it.

The datasets keep the terms of their sources: the SPMF benchmarks and Online Retail II are taken from
release `v1.2.1-measured-quantity` of <https://github.com/tran-minh-thai/huspm-datasets>, and the Ta-Feng
transactions are not redistributed here; `datasets/` rebuilds them from the public file and checks the
result against the manifests.

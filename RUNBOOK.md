# RUNBOOK — commands for the measurement machine

This file lists EXACTLY the commands to run on the measurement machine to reproduce every number in
`results/`. It reaches the measurement machine **by git**, not by copying by hand: a hand copy leaves no
trace of which version of the commands a run used, so the numbers it produces could not be traced back to the
run that was reported.

Every run is **generated** from `experiments/campaign.json` by `tools/campaign.py`; the list of runs is never
written by hand. To change a dataset, a ρ level or a scenario, edit that file (and commit), not the commands.

## Declared measurement machine

**Planned (declared by the principal investigator, 2026-10-01): Apple M2, 16 GB RAM.** The machine that runs
the first experimental run is the project's measurement machine, and every later run uses that same machine.

Declare it once, on the measurement machine itself, then commit and push the file it writes:

```bash
python3 tools/declare_measurement_machine.py --write
git add results/MEASUREMENT_MACHINE.txt && git commit -m "Declare the measurement machine" && git push
```

`results/MEASUREMENT_MACHINE.txt` then holds three `key: value` lines and, as comment lines, the machine's CPU,
physical cores and logical processors, memory, operating system, architecture, GPU, and the Python, Java and Maven
versions:

- `host_id`: `hw-` and a hash of the hardware identifier (IOPlatformUUID on macOS, MachineGuid on Windows, the
  machine id on Linux). It is not the host name: macOS takes the host name from the network, and the measurement
  machine recorded two host ids fifteen minutes apart when the id was a hash of it.
- `java.runtime.version` and `java.vendor`: the Java runtime the measurements use, **locked**. A timing record
  under `results/` is accepted only from that exact runtime, so every timing of the paper comes from one runtime,
  and a rerun asked for in review can be placed next to them. Install the JDK before declaring.

The recorder **refuses** to write anything into `results/` on another machine or with another Java runtime, and
says which case it is: no file, an unreadable line, no host id, a host id of the old form (a bare hash of the host
name; redeclare with `--write --replace`), another machine, no Java lock, or another Java runtime. The tool refuses
to overwrite a declaration of another machine, one of the old form, or this machine's declaration when its Java
runtime has changed, unless `--replace` is given; the replaced declaration is kept as comments. After writing, it
reads the file back through the recorder and exits non-zero if the recorder would not admit the machine. The
identifier is written nowhere, only its hash. The recorder writes the CPU model, the RAM, the operating system, the
host id and its source, and the exact Java runtime version and vendor into the `run_meta.json` of every run.

Time and memory numbers DEPEND ON THE MACHINE; COUNTER quantities (top-k, nodes, sequence visits, matching
rounds) do not. Every run writes TWO records under the same run id: the counters into `results-invariant/`,
the time and memory into `results/`.

## Preparation (every time before running)

```bash
git pull
mvn -o -q compile
```

The data are built as in `datasets/README.md` (section "Running") into
`~/data-local/regular-topk-husp-incremental/splits`; the rebuilt manifests are compared part by part with the
manifests in the repository, and every split is checked on the Java path the experiments take:

```bash
python3 datasets/check_splits.py --out ~/data-local/regular-topk-husp-incremental/splits
```

While measuring: **run nothing else in parallel** (one `campaign.py run` at a time), keep the machine plugged
in, and run under `caffeinate -dims` so it does not sleep. Do not commit or `git pull` in the middle of a
scenario: the driver stops if the code changes during a run, because the runs of one campaign must share one
version of the code. Committing records **between two scenarios** is fine: two commits that differ only under
`results/`, `results-invariant/` and `results-probe/` count as the same code, so recorded runs are still skipped
and still serve as references for the next scenario.

## Warm-up

In every process (one arm on one cell), before the first repetition, the runner runs **that same arm on rounds
0..5 of that same chain**, discards the result, calls `System.gc()`, and only then measures. The number of
warm-up rounds is `warmup_rounds` in `experiments/campaign.json`, and it is written into the summary line of
every run (`warmupRounds=`). Before every repetition the runner calls `System.gc()` and records the heap in use
(`baseline_heap_mb`).

The time of a round covers only the arm's own work: for mining from scratch, building the structures from the
accumulated database and mining; for an incremental arm, the update step. Reading and merging a batch is the
data arriving and is not timed; every part is read into memory before round 0. Memory is the peak heap in use,
sampled every 20 ms.

## Minimum number of repetitions

Chosen automatically from the time of the first repetition (the whole chain), `--reps auto`:

| Time of one run | Repetitions |
|---|---|
| < 1 second | 15 |
| 1–10 seconds | 10 |
| 10–120 seconds | 5 |
| > 120 seconds | 3 (the reason must be stated where the number is reported) |

Later repetitions must give **exactly** the counters of the first in every round; otherwise the run exits with
code 4 and the campaign stops.

## Time and memory limits

- Limit per repetition (the whole chain of 100 batches): `timeout_seconds` in `campaign.json`. Past the limit the
  current round is written as `DNF_TIME`, the chain stops there, the run exits with code 3 and the campaign
  **goes on** with the next cell. A DNF cell is not dropped from the tables.
- Java heap: `heap` in `campaign.json` (12 GB for a 16 GB machine). Running out of memory writes that round as
  `DNF_MEMORY`.

## Commands

One command per scenario, with one pair of result trees. A run already recorded by the same code is skipped,
so running a command again after an interruption is safe.

**The numbers for the paper come from the campaign's arms** (`campaign.py run`, configuration T3: the PEU bound,
no EUCS), **not** from the differential tool `checks.IncrementalAgainstScratch` in its default configuration
(`full`: EUCS and the look-ahead bound). That tool checks correctness and counts; one of its counts is used
only when the run states the `baseline` configuration on its command line.

```bash
python3 tools/campaign.py plan KB1
caffeinate -dims python3 tools/campaign.py run KB1 --invariant-into results-invariant/m05-campaign --timing-into results/m05-campaign
```

| scenario | answers | becomes |
|---|---|---|
| KB1 | does the Top-k threshold really fall on real data (the group's Online Retail II, Ta-Feng), in how many rounds T2a is wrong, and the time of T3 against T2b and re-mining | a table of rounds where the threshold falls, wrong rounds and times, by dataset and ρ |
| KB2 | the cost against the number of batches K, with the initial part and the total growth fixed | a figure of time against K, one panel per dataset |
| KB3 | the effect of k and ρ | a figure of time against k, one line per ρ |
| KB4 | the cost batch by batch over 100 batches | figures of time, memory, tree size and records per batch |
| KB5 | how much each part of the mechanism contributes | the ablation table |
| KB6 | scalability with the data size | a figure of time against the share of Ta-Feng customers |
| KB7 | how many projections the two regularity tests save before projecting, at configuration T3 | a table of projections per dataset: no test, each test, both |

Replace `KB1` by `KB2` … `KB7`. KB7 counts only (counters do not depend on the machine, there is no timing
file) and runs in minutes; its command still takes `--timing-into` like the others.

**The main time comparison is `remine` against `T3`**: `remine` mines from scratch after every batch on the
implementation of IRHUSP-Miner itself (the same data structures, the same PEU bound), so the gap comes from the
update algorithm alone; it keeps no tree and no records in any round, so it does not pay for bookkeeping that no
later round reads. `T3` is IRHUSP-Miner: no floor, every round cuts against the threshold of its own Top-k queue,
which starts at 0. `T1` (the static core `FastTopKMiner`) still runs in every cell as the **correctness
reference** for every other arm; its times do not go into the main time table. `T3-floor` (KB5) is the floor
ablation: it cuts against max(θ_lb, threshold), θ_lb being the k'-th utility among the tracked nodes regular on the
grown database, an evaluated variant that is not part of the method. Every scenario uses only the splits that add
new sequences
(`new-K…`); the runner refuses a batch that extends an existing sequence.

Arm T3-hybrid is **not** part of this campaign: its registered cost model did not match. Its code and tests are
kept; to run it, call the runner by hand with `--arm T3-hybrid --hybrid-threshold τ`. The Complete Journey is
excluded; the reason is recorded in `campaign.json` and `datasets/README.md`.

### Cost crossover (after KB2 and KB4)

From the records of arms T1 and T3, the tool writes, round by round, the share of sequences touched by the
batch |LDB|/n with the times of both arms, and the crossover by the rule written at the top of
`tools/crossover.py` (written before the campaign). The result holds times of the measurement machine, so it
goes under `results/`:

```bash
python3 tools/run_and_record.py --into results/m05-crossover --note "crossover, measurement campaign" -- python3 tools/crossover.py results-invariant/m05-campaign results/m05-campaign
```

Table and figure numbers in the paper are set by the manuscript; this file names them by their content.

A run of an exact arm (every arm but T2a) that differs from mining from scratch in any round exits with code 1
and **the campaign stops**: report it at once, with the record of that run (it holds the first wrong round).

A run of an incremental arm with a round in which an item turns from irregular to regular (column
`items_turned_regular` non-zero) exits with code 5 and **the campaign stops**: when only new sequences are
appended at the end no gap gets shorter, so such a round means the growth model or the regularity computation
is wrong somewhere. Report it at once.

## Cost gate

Before every scenario, look at the estimate:

```bash
python3 tools/campaign.py estimate results-invariant/m05-rho-calibration CALIBRATION_TIMING_RECORDS --trial-timing TRIAL_TIMING_RECORDS
```

The estimate is built from times **measured on the development machine** during the ρ calibration and the
trials, by the model written in the `estimate` function of `tools/campaign.py`; it is not converted to the
measurement machine. The gate in use: a scenario runs only once the principal investigator has approved its
estimate. After the first real run on the measurement machine, compare its measured time with the estimate of
the same cell to get the machine factor, then estimate the remaining scenarios again.

Current estimate (development machine, 2026-10-17, at commit `fd2fc28`; the timing records it reads are kept with the
project's working records, not in this repository, because times of a machine other than the measurement machine
never go under `results/`):

| scenario | runs | predicted DNF | hours |
|---|---|---|---|
| KB1 | 30 | 0 | 8.32 |
| KB2 | 84 | 0 | 10.04 |
| KB3 | 240 | 5 | 76.73 |
| KB4 | 0 (every run shared with KB2 or KB3) | 0 | 0.00 |
| KB5 | 41 | 0 | 1.71 |
| KB6 | 10 | 0 | 0.58 |
| KB7 | 9 | 0 | 0.01 |
| total | 414 | 5 | 97.39 |

No run is uncosted. The trial timings were measured before the floor left the method: the trial `T3` then ran with the
floor, so it costs both the new `T3` and `T3-floor`, and the trial timings labelled `T3-no-floor` are not read
(`--ignore-trial-arm T3-no-floor`). On those trials the arm without the floor took at most x1.00 of the arm with it,
so this reading does not make the estimate smaller. The trial `remine` kept a tree and records; the campaign's
`remine` keeps none. Arm factors used: remine x0.76 of T1; T3-floor, T3-always-reexpand and T3-no-strategy-2 have no
trial timing of their own and are costed as T3. KB3 (k up to 1000 at all three ρ levels) is three quarters of the
total: run it last.

The cost of every run is written by `--write-runs` to `experiments/run_estimates.json`, which the batches read.

## Batches of about five hours

The campaign is run in batches, one command each time, the same command every time:

```bash
cd ~/work/regular-topk-husp-incremental && python3 tools/campaign.py batch --hours 5
```

A batch pulls (fast-forward only), refuses a working tree with changes other than new result records, refuses on a
machine other than the declared one or with another Java runtime, compiles, keeps a Mac awake while it runs, and
runs the next runs of the campaign in the order of `batch_order` in `campaign.json` (KB7, KB6, KB5, KB1, KB2, KB4,
KB3), skipping every run already recorded. A run starts only while the time elapsed plus its predicted time stays
within the budget; the first run of a batch always starts. The predicted time is the run's estimate
(`experiments/run_estimates.json`) times the factor of this machine, measured over the runs already recorded on it
and printed at the start. At the end the batch commits the complete records of `results-invariant/m05-campaign` and
`results/m05-campaign` and pushes them, and prints how many runs and hours are left.

The first batch writes the commit it runs into `results-invariant/m05-campaign/CAMPAIGN_CODE.txt`; every later batch
refuses code that differs from it outside the result trees. A run that must stop the campaign ends the batch, and
what was recorded is still pushed: report it. `--dry-run` prints the runs a batch would start and runs nothing.

## After running

Check the coverage before committing: every run the scenario generates must be recorded, every file must hold
rounds 0..K and every column, and the paired timing file every repetition. The command exits non-zero when
something is missing.

```bash
python3 tools/campaign.py status KB1 --invariant-into results-invariant/m05-campaign --timing-into results/m05-campaign
```

```bash
git add results results-invariant
git commit -m "Record: <scenario>"
git push
```

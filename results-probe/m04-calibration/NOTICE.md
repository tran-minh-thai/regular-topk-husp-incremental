# These calibration runs did not run the code of the commit they name

Every run in this directory (20261001T100913 and the eight runs of the k/maxReg scan,
20261001T1010* to 20261001T1016*) executed `java -cp target/classes` while
`target/classes` still held a build compiled from a temporary edit of
`FastIncrementalMiner.java`: the pruned-branch record took the look-ahead bound instead
of PEU (the edit was a search for a counterexample to that fault). The source had been
restored and its hash checked before these runs, but it was not compiled again, so each
record names a clean commit whose code is not the code that ran.

What still holds: every round of these runs matched mining from scratch, so they add
8 x 101 + 101 rounds, on SIGN, in which recording the look-ahead bound changed no
result. What does not: their counts of re-expansions and discoveries describe the
edited build. They were used only to choose the configurations of the acceptance runs
in results-invariant/m04-real-data-differential, which ran on a fresh build.

Since commit after fbb56b7, tools/run_and_record.py refuses a command that runs
target/classes when a source is newer than its compiled class, and records a digest
of the compiled classes.

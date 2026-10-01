# Calibration runs that died

The three runs ran out of memory with a 6 GB heap (`java.lang.OutOfMemoryError: Java heap space` in stderr.txt):

| record | dataset | died at |
|---|---|---|
| 20261001T150118 | BMS1 new-K100 | the largest threshold, 10000 |
| 20261001T150600 | KOSARAK10K new-K100 | threshold 500, in the drop-aware chain |
| 20261001T150116 | FIFA new-K100 | the first threshold, 200 |

The calibration tool of that commit wrote its file only at the end, so the thresholds these runs had finished
(printed in stdout.txt) have no calibration.csv and are not used. The tool now writes after every threshold and
records running out of memory as DNF_MEMORY; the three datasets were calibrated again with a 12 GB heap, in
`../m05-rho-calibration/`.

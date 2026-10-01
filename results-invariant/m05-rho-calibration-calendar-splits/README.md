# Calibrations on calendar splits (retired)

Regularity threshold calibrations of ONLINE_RETAIL_II (week-W5), COMPLETE_JOURNEY (week-W11) and
TAFENG (day-D19). Those splits give each increment every event of one week or day, so an increment
extends the sequences of customers already in the database. The experiments grow a database only by
appending new sequences, so these records no longer choose any threshold. They are kept unchanged,
moved out of `m05-rho-calibration/` so that `tools/campaign.py select-rho` never reads them together
with the calibrations of the new splits (it refuses one dataset calibrated on several splits).

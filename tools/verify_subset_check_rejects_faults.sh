#!/bin/sh
# Three tampered copies of the Ta-Feng subsets; datasets/check_subsets.py must fail on each:
# a row of a smaller subset changed in a larger one, a sequence outside S1..Sn, and a part of the
# 100% subset whose hash no longer matches the whole split. Run from the repository root, after
# the subsets were built under ~/data-local/regular-topk-husp-incremental/splits.
set -u
S="$HOME/data-local/regular-topk-husp-incremental/splits/TAFENG"
T="$HOME/data-local/regular-topk-husp-incremental/subset-faults"
caught=0
for fault in row-changed outside-line part-hash; do
  rm -rf "$T"; mkdir -p "$T/out/TAFENG" "$T/manifests/TAFENG"
  for p in 20 40 60 80 100; do cp "$S/full-c$p.csv" "$T/out/TAFENG/"; cp datasets/manifests/TAFENG/day-D19-c$p.json "$T/manifests/TAFENG/"; done
  cp datasets/manifests/TAFENG/day-D19.json "$T/manifests/TAFENG/"
  case $fault in
    row-changed)  awk -F, 'BEGIN{OFS=","} $1=="S1" && !d {$4=$4+1; d=1} {print}' "$S/full-c40.csv" > "$T/out/TAFENG/full-c40.csv" ;;
    outside-line) sed 's/^S1,/S99999,/' "$S/full-c20.csv" > "$T/out/TAFENG/full-c20.csv" ;;
    part-hash)    python3 -c "import json,sys;p=sys.argv[1];m=json.load(open(p));m['parts'][50]['sha256']='0'*64;json.dump(m,open(p,'w'))" "$T/manifests/TAFENG/day-D19-c100.json" ;;
  esac
  changed=$(for p in 20 40 60 80 100; do cmp -s "$S/full-c$p.csv" "$T/out/TAFENG/full-c$p.csv" || echo x; done | wc -l | tr -d ' ')
  echo "== $fault (full files changed: $changed)"
  # The exit code is the checker's own: a pipe into tail would report tail's.
  python3 datasets/check_subsets.py --out "$T/out" --manifest-dir "$T/manifests" > "$T/report.txt"
  code=$?
  tail -2 "$T/report.txt"
  if [ "$code" -eq 0 ]; then echo "NOT CAUGHT"; else echo "caught (exit $code)"; caught=$((caught+1)); fi
done
rm -rf "$T"
echo "faults caught: $caught of 3"
[ "$caught" -eq 3 ]

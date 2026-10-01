#!/bin/sh
# Four tampered copies of the Ta-Feng subsets; datasets/check_subsets.py must fail on each:
# a row of a smaller subset changed in a larger one, a sequence outside the first n of the
# customer order, a part of the 100% subset whose hash no longer matches the whole split, and two
# rows of the customer order swapped with the manifests re-recording the swapped file. Run from the repository root, after
# the subsets were built under ~/data-local/regular-topk-husp-incremental/splits.
set -u
S="$HOME/data-local/regular-topk-husp-incremental/splits/TAFENG"
T="$HOME/data-local/regular-topk-husp-incremental/subset-faults"
caught=0
for fault in row-changed outside-order part-hash order-swapped; do
  rm -rf "$T"; mkdir -p "$T/out/TAFENG" "$T/manifests/TAFENG"
  for p in 20 40 60 80 100; do cp "$S/full-c$p.csv" "$T/out/TAFENG/"; cp datasets/manifests/TAFENG/day-D19-c$p.json "$T/manifests/TAFENG/"; done
  cp datasets/manifests/TAFENG/day-D19.json "$T/manifests/TAFENG/"
  cp "$S/customer-order.csv" "$T/out/TAFENG/"
  case $fault in
    row-changed)
      first=$(sed -n 2p "$S/full-c20.csv" | cut -d, -f1)
      awk -F, -v c="$first" 'BEGIN{OFS=","} $1==c && !d {$4=$4+1; d=1} {print}' "$S/full-c40.csv" > "$T/out/TAFENG/full-c40.csv" ;;
    outside-order)
      first=$(sed -n 2p "$S/full-c20.csv" | cut -d, -f1)
      sed "s/^$first,/S99999,/" "$S/full-c20.csv" > "$T/out/TAFENG/full-c20.csv" ;;
    order-swapped)
      python3 - "$T" <<'PY'
import hashlib, json, pathlib, sys
t = pathlib.Path(sys.argv[1])
order = t / "out/TAFENG/customer-order.csv"
lines = order.read_bytes().decode("utf-8").splitlines(keepends=True)
a, b = lines[1].split(",", 1), lines[2].split(",", 1)
lines[1], lines[2] = a[0] + "," + b[1], b[0] + "," + a[1]
data = "".join(lines).encode("utf-8")
order.write_bytes(data)
for m in (t / "manifests/TAFENG").glob("day-D19-c*.json"):
    j = json.loads(m.read_text())
    j["subset"]["order_file"].update(bytes=len(data), sha256=hashlib.sha256(data).hexdigest())
    m.write_text(json.dumps(j))
PY
      ;;
    part-hash)    python3 -c "import json,sys;p=sys.argv[1];m=json.load(open(p));m['parts'][50]['sha256']='0'*64;json.dump(m,open(p,'w'))" "$T/manifests/TAFENG/day-D19-c100.json" ;;
  esac
  changed=$(for f in full-c20.csv full-c40.csv full-c60.csv full-c80.csv full-c100.csv customer-order.csv; do cmp -s "$S/$f" "$T/out/TAFENG/$f" || echo x; done | wc -l | tr -d ' ')
  echo "== $fault (data files changed: $changed)"
  # The exit code is the checker's own: a pipe into tail would report tail's.
  python3 datasets/check_subsets.py --out "$T/out" --manifest-dir "$T/manifests" > "$T/report.txt"
  code=$?
  tail -2 "$T/report.txt"
  if [ "$code" -eq 0 ]; then echo "NOT CAUGHT"; else echo "caught (exit $code)"; caught=$((caught+1)); fi
done
rm -rf "$T"
echo "faults caught: $caught of 4"
[ "$caught" -eq 4 ]

#!/usr/bin/env python3
# SPDX-License-Identifier: MIT
"""Illustrative patterns on the two retail datasets, as JSON for the project report.

Reads the record written by experiments.IllustrationExport for each dataset (every round's top-k of the final
method, checked against the static miner in the same run) and writes one JSON file with, per dataset:

  * the top-k of the last round, each pattern with its utility, regularity, number of sequences, first and last
    occurrence, recomputed here from the definitions on the split files;
  * every round where the k-th utility falls, and for the first such round (and the round with the largest fall,
    when different) the patterns that leave the top-k with their occurrence lists, and the patterns that enter;
  * the static top-k with the regularity constraint switched off on the last database, each pattern with its
    regularity under the configured maxReg;
  * the mapping of every item in these patterns to the fields of the source file, and the distribution of the
    customers holding each last-round pattern over one customer field.

Nothing is taken on trust from the record. Utility, occurrence list and regularity are recomputed from the
definitions (utility of a pattern in a sequence: the largest sum of item utilities over its occurrences; Occ: the
1-based positions of the sequences containing it; reg: the largest gap, counting from position 0 to the first
occurrence and from the last occurrence to n + 1) and compared with the record; every round digest is compared
with the campaign's record of the same cell. Any difference makes the tool exit 1 without writing.

Item mapping, measured rather than assumed:

  * TAFENG: item i is the i-th PRODUCT_ID in sorted order (rule of the release build). The tool checks the rule
    against every item of the split: its unit profit must equal max(1, round(median(SALES_PRICE / AMOUNT))) of the
    product the rule assigns. PRODUCT_SUBCLASS is the most frequent value of the product's lines.
  * ONLINE_RETAIL_II_ALL: the release took its item ids from an external SPMF file whose encoding is not documented.
    The tool aligns release line i with the i-th Customer ID (numeric order) of the sheet "Year 2009-2010", and an
    event with the customer's invoices in file order, for the customers whose numbers of events and invoices agree.
    An item is then mapped to a (column, value) of the workbook when the set of aligned events holding the item is
    exactly the set of aligned invoices holding that value; otherwise the best match by Jaccard index is reported
    and marked as not exact. No mapping is guessed. Each item also carries the share of its aligned events that
    are cancellation invoices (Invoice starting with "C"), since some items occur almost only there.

Usage:
    python3 tools/export_illustration.py --out FILE --tafeng-record DIR --orii-record DIR
        --tafeng-raw ta_feng_all_months_merged.csv --orii-xlsx online_retail_II.xlsx
        --orii-release ONLINE_RETAIL_II_ALL_seq.txt [--split-root DIR] [--campaign-tree DIR]
"""

import argparse
import collections
import datetime
import hashlib
import json
import pathlib
import statistics
import subprocess
import sys

ROOT = pathlib.Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / "datasets"))

CONFIG = {
    "TAFENG": {"K": 100, "k": 10, "maxReg": 1000, "split": "TAFENG/new-K100", "fallback": 10000},
    "ONLINE_RETAIL_II_ALL": {"K": 100, "k": 10, "maxReg": 80, "split": "ONLINE_RETAIL_II_ALL/new-K100",
                             "fallback": 120},
}
ARM = "T3-irregular-memo-gated"


def sha256(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for block in iter(lambda: f.read(1 << 20), b""):
            h.update(block)
    return h.hexdigest()


# ---------------------------------------------------------------- database and definitions

def read_split(split_dir):
    """Sequences in database order (as experiments.BatchSource builds them) and the size after each part.

    A sequence is (customer id, [event]) and an event is {item: utility}, events in timestamp order."""
    parts = sorted(pathlib.Path(split_dir).glob("part-[0-9][0-9][0-9].csv"))
    if not parts:
        raise SystemExit(f"no part files in {split_dir}")
    order, events, profit = [], {}, {}
    sizes = []
    for p in parts:
        with open(p, encoding="utf-8") as f:
            header = f.readline().strip()
            if header != "customer_id,timestamp,item_id,quantity,unit_profit":
                raise SystemExit(f"{p}: unexpected header {header!r}")
            for line in f:
                c, t, i, q, u = line.rstrip("\n").split(",")
                if c not in events:
                    order.append(c)
                    events[c] = collections.defaultdict(dict)
                item = int(i)
                if item in events[c][int(t)]:
                    raise SystemExit(f"{p}: item {item} twice in an event of {c}")
                events[c][int(t)][item] = int(q) * int(u)
                if profit.setdefault(item, int(u)) != int(u):
                    raise SystemExit(f"{p}: item {item} has two unit profits")
        sizes.append(len(order))
    db = [(c, [events[c][t] for t in sorted(events[c])]) for c in order]
    return db, sizes, profit, [str(p) for p in parts]


def utility_in_sequence(pattern, seq):
    """The largest utility of pattern over its occurrences in seq, or None when seq does not contain it."""
    neg = None
    best = [neg] * (len(pattern) + 1)
    best[0] = 0
    for event in seq:
        for i in range(len(pattern), 0, -1):  # backwards: each event matches at most one itemset of an occurrence
            if best[i - 1] is neg:
                continue
            itemset = pattern[i - 1]
            if all(x in event for x in itemset):
                v = best[i - 1] + sum(event[x] for x in itemset)
                if best[i] is neg or v > best[i]:
                    best[i] = v
    return best[len(pattern)]


def measure(pattern, db, n):
    """Utility, Occ and reg of pattern on the first n sequences of db, from the definitions."""
    total, occ = 0, []
    for pos in range(1, n + 1):
        u = utility_in_sequence(pattern, db[pos - 1][1])
        if u is not None:
            total += u
            occ.append(pos)
    return total, occ, regularity(occ, n)


def regularity(occ, n):
    if not occ:
        return None
    gaps = [occ[0], n + 1 - occ[-1]] + [b - a for a, b in zip(occ, occ[1:])]
    return max(gaps)


# ---------------------------------------------------------------- checks against the record and the campaign

def check_round_entries(rnd, db, problems, counts):
    n = rnd["n"]
    for e in rnd["topk"]:
        u, occ, reg = measure(e["pattern"], db, n)
        counts["patterns_recomputed"] += 1
        if u != e["utility"]:
            problems.append(f"round {rnd['round']}: utility of {e['pattern']} is {u} by definition, {e['utility']} in the record")
        if len(occ) != e["sequences"] or (occ and (occ[0] != e["first"] or occ[-1] != e["last"])):
            problems.append(f"round {rnd['round']}: occurrences of {e['pattern']} differ from the record")
        if "occ" in e:
            counts["occurrence_lists_compared"] += 1
            if occ != e["occ"]:
                problems.append(f"round {rnd['round']}: occurrence list of {e['pattern']} differs from the record")
        e["_reg"] = reg


def campaign_digests(tree, dataset, k, rho):
    name = f"{dataset}__new-K100__k{k}__rho{rho}__{ARM}.csv"
    files = sorted(pathlib.Path(tree).glob(f"*/{name}"))
    if len(files) != 1:
        raise SystemExit(f"expected one campaign record {name} under {tree}, found {len(files)}")
    import csv
    with open(files[0], encoding="utf-8") as f:
        rows = list(csv.DictReader(f))
    return {int(r["round"]): (r["topk_digest"], r["match_t1"]) for r in rows}, files[0]


# ---------------------------------------------------------------- item mappings

def tafeng_mapping(raw_csv, split_profit):
    """Item id -> PRODUCT_ID, PRODUCT_SUBCLASS; customer code -> AGE_GROUP; checked against the split's profits."""
    prices, subclass, age = collections.defaultdict(list), collections.defaultdict(collections.Counter), \
        collections.defaultdict(collections.Counter)
    import csv
    with open(raw_csv, encoding="utf-8-sig", newline="") as f:
        for row in csv.DictReader(f):
            product = row["PRODUCT_ID"].strip()
            amount = int(float(row["AMOUNT"]))
            prices[product].append(float(row["SALES_PRICE"]) / amount)
            subclass[product][row["PRODUCT_SUBCLASS"].strip()] += 1
            age[row["CUSTOMER_ID"].strip()][row["AGE_GROUP"].strip()] += 1
    codes = sorted(prices)
    item_to_code = {i: c for i, c in enumerate(codes, start=1)}
    checked = mismatched = 0
    for item, unit in split_profit.items():
        rule = max(1, int(round(statistics.median(prices[item_to_code[item]]))))
        checked += 1
        mismatched += rule != unit
    mapping = {}
    for i, c in item_to_code.items():
        values = subclass[c]
        mapping[i] = {"PRODUCT_ID": c, "PRODUCT_SUBCLASS": values.most_common(1)[0][0],
                      "PRODUCT_SUBCLASS_values": len(values)}
    customers = sorted(age)  # release line i is the i-th customer code (rule of the release build)
    cust_age = {}
    multi = 0
    for i, c in enumerate(customers, start=1):
        cust_age[f"S{i}"] = age[c].most_common(1)[0][0]
        multi += len(age[c]) > 1
    check = {"items_checked": checked, "unit_profit_mismatches": mismatched}
    return mapping, cust_age, check, {"customers": len(customers), "customers_with_several_age_groups": multi}


def read_release_events(path):
    seqs = []
    with open(path, encoding="utf-8") as f:
        for line in f:
            line = line.split("-2")[0].strip()
            if not line:
                continue
            seqs.append([[int(t.split("[")[0]) for t in e.split()] for e in line.split(" -1") if e.strip()])
    return seqs


def orii_mapping(xlsx, release_seq, wanted):
    """Item id -> exact (column, value) matches, or the best Jaccard match; release line -> Country."""
    from batching.xlsx import read_rows
    header, rows = None, []
    for sheet, number, values in read_rows(xlsx):
        if sheet != "Year 2009-2010":
            continue
        if number == 1:
            header = values
            continue
        rows.append(values)
    ci = {c: header.index(c) for c in header}
    cust = ci["Customer ID"]
    invoices = collections.OrderedDict()
    for v in rows:
        if len(v) > cust and v[cust]:
            invoices.setdefault(v[cust], collections.OrderedDict()).setdefault(v[ci["Invoice"]], []).append(v)
    customers = sorted(invoices, key=float)
    seqs = read_release_events(release_seq)
    if len(seqs) != len(customers):
        raise SystemExit(f"{len(seqs)} release sequences, {len(customers)} customers in the sheet")
    item_events = collections.defaultdict(set)
    value_events = collections.defaultdict(set)
    aligned, aligned_events, country = 0, 0, {}
    cancellation_events = set()
    for i, c in enumerate(customers):
        lines = list(invoices[c].values())
        cs = collections.Counter(v[ci["Country"]] for inv in lines for v in inv)
        if len(seqs[i]) != len(lines):
            continue
        aligned += 1
        country[f"S{i + 1}"] = cs.most_common(1)[0][0]
        for j, (event, inv) in enumerate(zip(seqs[i], lines)):
            aligned_events += 1
            if str(inv[0][ci["Invoice"]]).startswith("C"):
                cancellation_events.add((i, j))
            for item in event:
                item_events[item].add((i, j))
            for v in inv:
                for col, k in ci.items():
                    value_events[(col, v[k] if k < len(v) else None)].add((i, j))
    by_set = collections.defaultdict(list)
    for key, s in value_events.items():
        by_set[frozenset(s)].append(key)
    out = {}
    for item in sorted(wanted):
        s = item_events.get(item, set())
        entry = {"aligned_events_holding_item": len(s),
                 "share_in_cancellation_invoices": round(len(s & cancellation_events) / len(s), 4) if s else None}
        exact = by_set.get(frozenset(s)) if s else None
        if exact:
            entry["exact"] = True
            entry["matches"] = [{"column": col, "value": val} for col, val in sorted(exact, key=str)]
        else:
            best = None
            for key, t in value_events.items():
                inter = len(s & t)
                if inter:
                    j = inter / len(s | t)
                    if best is None or j > best[0]:
                        best = (j, key, len(t))
            entry["exact"] = False
            if best:
                entry["best_match"] = {"column": best[1][0], "value": best[1][1], "jaccard": round(best[0], 4),
                                       "events_holding_value": best[2]}
        if exact or (not exact and entry.get("best_match")):
            col = (entry["matches"][0] if exact else entry["best_match"])
            if col["column"] in ("StockCode", "Description"):
                code = col["value"] if col["column"] == "StockCode" else None
                entry["descriptions"] = descriptions_of(rows, ci, entry, code)
        out[item] = entry
    stats = {"release_sequences": len(seqs), "sheet_customers": len(customers), "aligned_customers": aligned,
             "aligned_events": aligned_events, "release_events": sum(len(s) for s in seqs),
             "aligned_cancellation_invoices": len(cancellation_events),
             "release_item_ids": len({x for s in seqs for e in s for x in e}),
             "sheet_stock_codes": len({v[ci["StockCode"]] for v in rows if len(v) > cust and v[cust]}),
             "release_positions": sum(len(e) for s in seqs for e in s),
             "sheet_lines_with_customer": sum(1 for v in rows if len(v) > cust and v[cust])}
    return out, country, stats


def descriptions_of(rows, ci, entry, code):
    """The most frequent Description of the stock code matched (or of the codes sharing the matched description)."""
    matches = entry.get("matches") or [entry["best_match"]]
    codes = {m["value"] for m in matches if m["column"] == "StockCode"}
    if not codes:
        descs = {m["value"] for m in matches if m["column"] == "Description"}
        codes = {v[ci["StockCode"]] for v in rows if len(v) > ci["Description"] and v[ci["Description"]] in descs}
    result = {}
    for c in sorted(codes, key=str):
        cnt = collections.Counter(v[ci["Description"]] for v in rows if v[ci["StockCode"]] == c and
                                  len(v) > ci["Description"] and v[ci["Description"]])
        if cnt:
            result[str(c)] = {"most_frequent": cnt.most_common(1)[0][0], "distinct_descriptions": len(cnt)}
    return result


# ---------------------------------------------------------------- one dataset

def pattern_key(p):
    return json.dumps(p)


def build_dataset(name, record_dir, split_root, campaign_tree, raw, problems, checks):
    cfg = CONFIG[name]
    rec_path = pathlib.Path(record_dir) / "illustration.json"
    rec = json.loads(rec_path.read_text(encoding="utf-8"))
    meta = json.loads((pathlib.Path(record_dir) / "run_meta.json").read_text(encoding="utf-8"))
    if (rec["dataset"], rec["k"], rec["rho"], rec["arm"]) != (name, cfg["k"], cfg["maxReg"], ARM):
        raise SystemExit(f"{rec_path} is not the run of {name} k={cfg['k']} maxReg={cfg['maxReg']} {ARM}")
    db, sizes, profit, parts = read_split(pathlib.Path(split_root) / cfg["split"])
    rounds = rec["rounds"]
    if len(rounds) != cfg["K"] + 1 or len(sizes) != cfg["K"] + 1:
        raise SystemExit(f"{name}: {len(rounds)} rounds in the record, {len(sizes)} parts")
    digests, campaign_file = campaign_digests(campaign_tree, name, cfg["k"], cfg["maxReg"])
    c = collections.Counter()
    for r in rounds:
        if r["n"] != sizes[r["round"]]:
            problems.append(f"{name} round {r['round']}: n={r['n']} in the record, {sizes[r['round']]} by the split")
        if r["topk_digest"] != r["reference_digest"]:
            problems.append(f"{name} round {r['round']}: method and static miner digests differ")
        d = digests.get(r["round"])
        c["rounds_compared_with_campaign"] += d is not None
        if d is None or d[0] != r["topk_digest"] or d[1] != "yes":
            problems.append(f"{name} round {r['round']}: digest differs from the campaign record or no match there")
        if r["round"] == len(rounds) - 1 or any("occ" in e for e in r["topk"]):
            check_round_entries(r, db, problems, c)
    k, rho = cfg["k"], cfg["maxReg"]
    last = rounds[-1]
    n_last = last["n"]

    def entry(e, n, extra=None):
        out = {"rank": e["rank"], "pattern": e["pattern"], "utility": e["utility"], "reg": e["_reg"], "sequences": e["sequences"],
               "first": e.get("first"), "last": e.get("last")}
        out.update(extra or {})
        return out

    top_last = [entry(e, n_last) for e in last["topk"]]

    falls = [{"round": r["round"], "theta_before": rounds[r["round"] - 1]["theta_k"], "theta_after": r["theta_k"]}
             for r in rounds[1:] if r["theta_k"] < rounds[r["round"] - 1]["theta_k"]]
    events = []
    if falls:
        chosen = [falls[0]["round"]]
        largest = max(falls, key=lambda f: (f["theta_before"] - f["theta_after"], -f["round"]))["round"]
        if largest != chosen[0]:
            chosen.append(largest)
        for r in chosen:
            before, after = rounds[r - 1], rounds[r]
            keys_after = {pattern_key(e["pattern"]) for e in after["topk"]}
            keys_before = {pattern_key(e["pattern"]) for e in before["topk"]}
            leaving = []
            for e in before["topk"]:
                if pattern_key(e["pattern"]) in keys_after:
                    continue
                u, occ, reg_after = measure(e["pattern"], db, after["n"])
                c["leaving_patterns_recomputed"] += 1
                leaving.append({"pattern": e["pattern"], "utility": u, "utility_before": e["utility"], "reg_before": e["_reg"],
                                "reg_after": reg_after, "last": occ[-1] if occ else None, "sequences": len(occ),
                                "still_regular": reg_after is not None and reg_after <= rho, "occ": occ})
            entering = [{"pattern": e["pattern"], "utility": e["utility"], "reg": e["_reg"], "rank": e["rank"],
                         "sequences": e["sequences"], "first": e.get("first"), "last": e.get("last"),
                         "occ": e.get("occ")}
                        for e in after["topk"] if pattern_key(e["pattern"]) not in keys_before]
            events.append({"role": "first" if r == falls[0]["round"] else "largest",
                           "config": {"K": cfg["K"], "k": k, "maxReg": rho}, "round": r,
                           "theta_before": before["theta_k"], "theta_after": after["theta_k"],
                           "n_before": before["n"], "n_after": after["n"], "batch": [after["batch_first"], after["batch_last"]],
                           "leaving": leaving, "entering": entering})
    free = rec["without_regularity"]
    keys_last = {pattern_key(e["pattern"]) for e in last["topk"]}
    free_out = []
    for e in free["topk"]:
        u, occ, reg = measure(e["pattern"], db, free["n"])
        c["unconstrained_patterns_recomputed"] += 1
        if u != e["utility"] or occ != e["occ"]:
            problems.append(f"{name}: pattern {e['pattern']} without the constraint differs from its definition")
        free_out.append({"rank": e["rank"], "pattern": e["pattern"], "utility": u, "reg": reg, "sequences": len(occ),
                         "first": occ[0], "last": occ[-1], "regular_under_configured_maxReg": reg <= rho,
                         "in_regular_topk": pattern_key(e["pattern"]) in keys_last})
    status = free["status"]
    max_reg_used = "n+1" if status == "OK" else free["rho_used"]
    items = {x for e in last["topk"] for s in e["pattern"] for x in s}
    for ev in events:
        for group in ("leaving", "entering"):
            items |= {x for e in ev[group] for s in e["pattern"] for x in s}
    items |= {x for e in free["topk"] for s in e["pattern"] for x in s}

    if name == "TAFENG":
        mapping, groups_of, map_check, cust_stats = tafeng_mapping(raw["tafeng_raw"], profit)
        if map_check["unit_profit_mismatches"]:
            problems.append(f"TAFENG: the product-code rule disagrees with {map_check['unit_profit_mismatches']} unit profits")
        item_map_out = {str(i): mapping[i] for i in sorted(items)}
        coding = ("Each item is one PRODUCT_ID of the source file; item i is the i-th PRODUCT_ID in sorted order "
                  "(rule of the release hausp-ub-v2-tafeng); an itemset is one customer on one day.")
        group_name = "AGE_GROUP"
        sources = {"source_file": {"file": pathlib.Path(raw["tafeng_raw"]).name, "sha256": sha256(raw["tafeng_raw"])}}
        mapping_check = dict(map_check, **cust_stats)
    else:
        orii, groups_of, stats = orii_mapping(raw["orii_xlsx"], raw["orii_release"], items)
        item_map_out = {str(i): orii[i] for i in sorted(items)}
        coding = ("The item ids come from the SPMF file OnlineRetail_II_all of the DSI-Lab1/HUNUS repository, which "
                  "does not document its encoding. Matched against the source workbook, an item is not always a stock "
                  "code: besides items matching a StockCode or Description, some items match a value of the columns "
                  "Country, Invoice, InvoiceDate, Customer ID, Price or Quantity. The map below is the result of that "
                  "matching of event sets, not a rule.")
        group_name = "Country"
        sources = {"source_file": {"file": pathlib.Path(raw["orii_xlsx"]).name, "sha256": sha256(raw["orii_xlsx"])},
                   "release_file": {"file": pathlib.Path(raw["orii_release"]).name,
                                     "sha256": sha256(raw["orii_release"])}}
        mapping_check = stats

    total = collections.Counter(groups_of.get(cid, "unknown") for cid, _ in db[:n_last])
    by_pattern = {}
    for e in last["topk"]:
        by_pattern[str(e["rank"])] = dict(collections.Counter(groups_of.get(db[p - 1][0], "unknown")
                                                              for p in e["occ"]).most_common())
    checks[name] = dict(c, problems=len(problems), campaign_record=str(campaign_file.relative_to(ROOT)),
                        run_record=str(pathlib.Path(record_dir).resolve().relative_to(ROOT)),
                        run_commit=meta.get("git_commit"), run_tree=meta.get("tree"))
    return {
        "source": dict(sources, split=cfg["split"], parts=len(parts),
                       split_sha256=hashlib.sha256("".join(sha256(p) for p in parts).encode()).hexdigest()),
        "config": {"K": cfg["K"], "k": k, "kPrime": k, "maxReg": rho, "arm": ARM},
        "item_coding": coding,
        "mapping_check": mapping_check,
        "item_map": item_map_out,
        "n_last_round": n_last,
        "topk_last_round": top_last,
        "threshold_falls": falls,
        "threshold_fall_events": events,
        "without_regularity": {"maxReg_used": max_reg_used, "status_at_n_plus_1": status,
                               "limit_seconds": free["limit_seconds"], "n": free["n"], "topk": free_out},
        "customer_distribution": {"group": group_name, "all": dict(total.most_common()), "by_pattern": by_pattern},
    }


def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    ap.add_argument("--out", required=True)
    ap.add_argument("--tafeng-record", required=True)
    ap.add_argument("--orii-record", required=True)
    ap.add_argument("--tafeng-raw", required=True)
    ap.add_argument("--orii-xlsx", required=True)
    ap.add_argument("--orii-release", required=True)
    ap.add_argument("--split-root", default=str(pathlib.Path.home() / "data-local/regular-topk-husp-incremental/splits"))
    ap.add_argument("--campaign-tree", default=str(ROOT / "results-invariant/m26-final-campaign"))
    a = ap.parse_args(argv)
    raw = {"tafeng_raw": a.tafeng_raw, "orii_xlsx": a.orii_xlsx, "orii_release": a.orii_release}
    problems, checks = [], {}
    out = {"commit": subprocess.run(["git", "-C", str(ROOT), "rev-parse", "HEAD"], capture_output=True,
                                    text=True).stdout.strip(),
           "created_at": datetime.datetime.now().astimezone().isoformat(timespec="seconds"),
           "tool": "tools/export_illustration.py",
           "tool_sha256": sha256(__file__),
           "datasets": {}}
    for name, rec in (("TAFENG", a.tafeng_record), ("ONLINE_RETAIL_II_ALL", a.orii_record)):
        out["datasets"][name] = build_dataset(name, rec, a.split_root, a.campaign_tree, raw, problems, checks)
    out["checks"] = {"matches_static_miner": not problems,
                     "rounds_compared": sum(v["rounds_compared_with_campaign"] for v in checks.values()),
                     "details": checks}
    if problems:
        for p in problems[:30]:
            print("problem:", p)
        print(f"refusing to write: {len(problems)} problem(s)")
        return 1
    pathlib.Path(a.out).parent.mkdir(parents=True, exist_ok=True)
    pathlib.Path(a.out).write_text(json.dumps(out, ensure_ascii=False, indent=1) + "\n", encoding="utf-8")
    for name, v in checks.items():
        print(name, json.dumps(v))
    print("wrote", a.out)
    return 0


if __name__ == "__main__":
    sys.exit(main())

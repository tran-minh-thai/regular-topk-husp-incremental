# SPDX-License-Identifier: MIT
"""Build the initial part and the increments of one dataset, write them, check them, record them.

    python3 datasets/build_batches.py spmf --dataset SIGN --source-dir DIR --release-manifest FILE \\
        --release v1.2.1-measured-quantity --out ROOT [--protocols new ext mix] [--k 10 20 50 100]
    python3 datasets/build_batches.py retail --dataset ONLINE_RETAIL_II --source FILE --out ROOT \\
        [--w0 N | --profile]
    python3 datasets/build_batches.py tafeng --release-dir DIR --release-manifest FILE \\
        --release hausp-ub-v2-tafeng --source ta_feng_all_months_merged.csv --out ROOT [--w0 N | --profile]

Data goes under ROOT (outside the repository: it is large); manifests go to datasets/manifests/ in
the repository, and name every file relative to ROOT. Nothing is written for a split whose
reassembly check fails.
"""

import argparse
import collections
import datetime
import hashlib
import json
import pathlib
import sys

from . import protocols, sources

HERE = pathlib.Path(__file__).resolve().parent
MANIFEST_ROOT = HERE.parent / "manifests"

# Initial size and total in sequences, the release file read, and how many of its sequence lines
# are read (None: all). Five initial sizes are OD.Num of Table 16 of Pre-HUSPM (Yan et al.,
# J. Supercomputing 81:81, 2025). KOSARAK10K is the first 10000 sequence lines of the release's
# KOSARAK, the size of Pre-HUSPM's Kosarak10k (10000 sequences, OD.Num 1000). C8T1S5I8N5K follows
# the group's earlier study on the same release.
SPMF = {
    "SIGN": (230, 730, "SIGN", None),
    "LEVIATHAN": (2834, 5834, "LEVIATHAN", None),
    "FIFA": (10450, 20450, "FIFA", None),
    "BIBLE": (21369, 36369, "BIBLE", None),
    "BMS1": (39601, 59601, "BMS1", None),
    "KOSARAK10K": (1000, 10000, "KOSARAK", 10000),
    # 47132: the file's last line is a lone "-2", a sequence without items (decision 2026-10-01).
    "C8T1S5I8N5K": (27133, 47132, "C8T1S5I8N5K", None),
    # The real databases, used as the group released them, one sequence per customer and one itemset
    # per invoice or shopping day, in file order. The initial part leaves a round remainder of new
    # sequences: 4000 for ONLINE_RETAIL_II_ALL (release v1.2.1-measured-quantity), 10000 for TAFENG
    # (release hausp-ub-v2-tafeng) (decision 2026-10-01).
    "ONLINE_RETAIL_II_ALL": (383, 4383, "ONLINE_RETAIL_II_ALL", None),
    "TAFENG": (22266, 32266, "tafeng/TAFENG", None),
}
# Ta-Feng by size (command tafeng-subsets): the first n = floor(32266 * P / 100) customers in the
# order of the SHA-256 of their customer code, kept in the line order of the release, with a
# remainder of 100 * P new sequences, so that every subset grows by 100 increments of P sequences.
TAFENG_SUBSETS = (20, 40, 60, 80)
TAFENG_SEQUENCES = 32266


def subset_shape(percent, total=TAFENG_SEQUENCES):
    """(sequences, initial part) of the P% subset."""
    n = total * percent // 100
    return n, n - 100 * percent
RETAIL = {
    "ONLINE_RETAIL_II": (sources.read_online_retail, f"{sources.ONLINE_RETAIL_UNIT} GBP"),
    "COMPLETE_JOURNEY": (sources.read_complete_journey, f"{sources.COMPLETE_JOURNEY_UNIT} USD"),
}
HEADER = "customer_id,timestamp,item_id,quantity,unit_profit\n"


def tool_digest():
    h = hashlib.sha256()
    for path in sorted(HERE.glob("*.py")):
        h.update(path.name.encode())
        h.update(path.read_bytes())
    return h.hexdigest()


def resolve_release_file(source_dir, release_manifest, name):
    """The file of the release named `name`, found by its checksum among the files in source_dir."""
    want = {}
    for line in pathlib.Path(release_manifest).read_text(encoding="utf-8").splitlines():
        if line.strip():
            digest, file_name = line.split(None, 1)
            want[file_name.strip()] = digest
    if name not in want:
        raise SystemExit(f"{name} is not listed in {release_manifest}")
    stem, ext = name.rsplit(".", 1)
    candidates = sorted(pathlib.Path(source_dir).glob(f"{stem}*.{ext}"))
    for candidate in candidates:
        if sources.sha256(candidate) == want[name]:
            return candidate, want[name]
    raise SystemExit(f"no file in {source_dir} matches the release checksum of {name} "
                     f"({len(candidates)} candidate(s) checked)")


def write_part(path, rows):
    """Writes one part with LF line ends and returns (bytes, sha256)."""
    path.parent.mkdir(parents=True, exist_ok=True)
    h = hashlib.sha256()
    size = 0
    with open(path, "wb") as f:
        def emit(text):
            nonlocal size
            data = text.encode("utf-8")
            h.update(data)
            f.write(data)
            size += len(data)
        emit(HEADER)
        buffer = []
        for customer, event in rows:
            for item, quantity, profit in event.items:
                buffer.append(f"{customer},{event.timestamp},{item},{quantity},{profit}\n")
            if len(buffer) > 50000:
                emit("".join(buffer))
                buffer = []
        emit("".join(buffer))
    return size, h.hexdigest()


def describe(parts):
    seen = set()
    described = []
    for index, rows in enumerate(parts):
        new = extended = 0
        customers = set()
        utility = 0
        items = 0
        for customer, event in rows:
            customers.add(customer)
            utility += sum(q * p for _, q, p in event.items)
            items += len(event.items)
        for customer in customers:
            if customer in seen:
                extended += 1
            else:
                new += 1
        seen |= customers
        described.append({"part": index, "new_sequences": new, "extended_sequences": extended,
                          "events": len(rows), "rows": items, "utility": utility})
    return described


def check(database, parts, protocol, k, initial, w0=None):
    """The reassembly check and the shape checks of the ticket; returns a list of failures."""
    failures = []
    if protocols.reassemble(parts) != database:
        failures.append("appending the parts in order does not give back the whole database")
    sizes = describe(parts)
    if protocol in ("new", "mix") and sizes[0]["new_sequences"] != initial:
        failures.append(f"part 0 holds {sizes[0]['new_sequences']} sequences, not {initial}")
    if protocol == "new":
        block = [s["new_sequences"] for s in sizes[1:]]
        if max(block) - min(block) > 1 or any(s["extended_sequences"] for s in sizes[1:]):
            failures.append(f"G-new blocks are uneven or extend sequences: {min(block)}..{max(block)}")
    if protocol == "ext" and any(s["new_sequences"] for s in sizes[1:]):
        failures.append("a G-ext increment adds a sequence")
    if protocol in protocols.PERIODS:
        for t, rows in enumerate(parts):
            bad = [e.week for _, e in rows if (e.week > w0 if t == 0 else e.week != w0 + t)]
            if bad:
                failures.append(f"part {t} holds events of {protocol}s {sorted(set(bad))[:5]}")
    for rows in parts:
        if any(q <= 0 or p <= 0 for _, e in rows for _, q, p in e.items):
            failures.append("a utility is not positive")
            break
    return failures, sizes


def emit_split(name, database, parts, protocol, k, initial, out_root, source, drops, w0=None,
               manifest_root=MANIFEST_ROOT, suffix="", extra=None):
    failures, sizes = check(database, parts, protocol, k, initial, w0)
    if failures:
        for f in failures:
            print(f"FAILED {name} {protocol} K={k}: {f}")
        return False
    label = f"{protocol}-{protocols.PERIODS[protocol]}{w0}" if protocol in protocols.PERIODS else f"{protocol}-K{k}"
    label += suffix
    files = []
    for size in sizes:
        rel = pathlib.PurePosixPath(name, label, f"part-{size['part']:03d}.csv")
        size["file"] = rel.as_posix()
        size["bytes"], size["sha256"] = write_part(out_root / rel, parts[size["part"]])
        files.append(rel)
    manifest = {
        "dataset": name,
        "source": source,
        "filters_and_drops": drops,
        "protocol": protocol,
        "increments": len(parts) - 1,
        "initial": ({f"{protocol}s": f"{protocols.first_period(database)}..{w0}", "sequences": sizes[0]["new_sequences"], "events": sizes[0]["events"]}
                    if protocol in protocols.PERIODS else {"sequences": sizes[0]["new_sequences"], "events": sizes[0]["events"]}),
        "totals": {"sequences": len(database), "events": sum(len(s.events) for s in database),
                   "utility": sum(s_["utility"] for s_ in sizes),
                   "distinct_items": len({i for s in database for e in s.events for i, _, _ in e.items})},
        **(extra or {}),
        "parts": sizes,
        "tool_sha256": tool_digest(),
        "row_format": HEADER.strip(),
    }
    target = manifest_root / name / f"{label}.json"
    target.parent.mkdir(parents=True, exist_ok=True)
    with open(target, "w", encoding="utf-8", newline="\n") as f:
        json.dump(manifest, f, indent=1)
        f.write("\n")
    print(f"ok {name} {label}: {len(parts) - 1} increments, part 0 = {sizes[0]['new_sequences']} sequences, "
          f"{sizes[0]['events']} events -> {name}/{label}.json")
    return True


def write_customer_order(name, codes, out_root):
    """Writes the hash order of the customers, one row per customer, and returns its file record."""
    rel = pathlib.PurePosixPath(name, "customer-order.csv")
    path = out_root / rel
    path.parent.mkdir(parents=True, exist_ok=True)
    text = "rank,customer_id,customer_code,code_sha256\n" + "".join(
        f"{rank},{s},{codes[s]},{sources.code_digest(codes[s])}\n"
        for rank, s in enumerate(sources.hash_order(codes), start=1))
    data = text.encode("utf-8")
    path.write_bytes(data)
    return {"file": rel.as_posix(), "bytes": len(data), "sha256": hashlib.sha256(data).hexdigest()}


def write_full(name, database, out_root, file_name="full.csv"):
    rel = pathlib.PurePosixPath(name, file_name)
    size, digest = write_part(out_root / rel, [(s.customer, e) for s in database for e in s.events])
    return {"file": rel.as_posix(), "bytes": size, "sha256": digest}


def day_range(rows, days):
    """(first, last) day number over the events of the customers in rows, or None for no rows."""
    customers = {c for c, _ in rows}
    held = [d for c in customers for d in days[c]]
    return [min(held), max(held)] if held else None


QUARTILE_RULE = ("nearest rank: of the N sorted first-purchase days, the one at rank ceil(p * N) for p = 1/4, 1/2, "
                 "3/4; a customer's first-purchase day is the day of the first event of its sequence; day 0 is "
                 "the first date of the log")


def quartiles(values):
    """Q1, median and Q3 of the values by the nearest-rank rule, with their count."""
    v = sorted(values)
    if not v:
        return None
    n = len(v)
    pick = lambda num, den: v[max(0, -(-num * n // den) - 1)]  # noqa: E731  rank ceil(num/den * n)
    return {"customers": n, "q1": pick(1, 4), "median": pick(1, 2), "q3": pick(3, 4)}


def first_purchase_days(parts, days):
    """Quartiles of the first-purchase day of the customers of the initial part and of all increments."""
    first = lambda rows: {c for c, _ in rows}  # noqa: E731
    increments = set().union(*(first(p) for p in parts[1:]))
    return {"initial": quartiles(days[c][0] for c in first(parts[0])),
            "increments": quartiles(days[c][0] for c in increments)}


def build_tafeng_subsets(a, out_root):
    """The Ta-Feng subsets: sequences as in the release (and as in TAFENG/new-K100), customers chosen
    by the hash order of their code, kept in release line order, split by new sequences."""
    seq, seq_digest = resolve_release_file(a.release_dir, a.release_manifest, "tafeng/TAFENG_seq.txt")
    eui, eui_digest = resolve_release_file(a.release_dir, a.release_manifest, "tafeng/TAFENG_eui.txt")
    database, drops = sources.read_spmf(seq, eui)
    if len(database) != TAFENG_SEQUENCES:
        print(f"STOP TAFENG: {len(database)} sequences, expected {TAFENG_SEQUENCES}")
        return 2
    # The log gives the customer code of every release line, trusted only after the release's rules
    # applied to it rebuild both released files byte for byte (read_tafeng refuses otherwise).
    dated, dated_drops, codes = sources.read_tafeng(seq, eui, a.source)
    days = {s.customer: [e.week for e in s.events] for s in dated}
    for s in database:
        if len(days[s.customer]) != len(s.events):
            raise SystemExit(f"{s.customer}: {len(s.events)} events in the release, {len(days[s.customer])} days")
    order_file = write_customer_order("TAFENG", codes, out_root)
    source = {"release": a.release,
              "files": [{"name": "tafeng/TAFENG_seq.txt", "sha256": seq_digest},
                        {"name": "tafeng/TAFENG_eui.txt", "sha256": eui_digest}],
              "codes_and_days_from": {"name": pathlib.Path(a.source).name, "sha256": sources.sha256(a.source),
                                      "provenance": a.provenance},
              "byte_identity": "the release's rules applied to the log give back both released files"}
    whole_parts = protocols.split(database, "new", 100, SPMF["TAFENG"][0])
    print(f"TAFENG new-K100 days: initial {day_range(whole_parts[0], days)}, "
          f"last increment {day_range(whole_parts[-1], days)}")
    ok = True
    for percent in a.percent:
        if percent not in TAFENG_SUBSETS:
            raise SystemExit(f"--percent takes {TAFENG_SUBSETS}, got {percent}")
        n, initial = subset_shape(percent)
        subset = sources.first_by_hash(database, n, codes)
        name = f"TAFENG_C{percent}"
        parts = protocols.split(subset, "new", 100, initial)
        # The rule not taken, for comparison: the first n release lines, which follow the customer codes.
        by_lines = protocols.split(database[:n], "new", 100, initial)
        ranges = {"initial": day_range(parts[0], days), "last_increment": day_range(parts[-1], days),
                  "first_lines_initial": day_range(by_lines[0], days),
                  "first_lines_last_increment": day_range(by_lines[-1], days),
                  "whole_initial": day_range(whole_parts[0], days),
                  "whole_last_increment": day_range(whole_parts[-1], days),
                  "day_0": dated_drops["day 0"]}
        first_days = {"rule": QUARTILE_RULE, "day_0": dated_drops["day 0"],
                      "hash": first_purchase_days(parts, days), "first_lines": first_purchase_days(by_lines, days),
                      "whole": first_purchase_days(whole_parts, days)}
        extra = {"subset": {"percent": percent, "sequences": n, "of": len(database),
                            "rule": f"the first {n} customers ordered by the SHA-256 hex digest of their customer "
                                    "code, kept in the line order of the release; sequences as in TAFENG",
                            "order_file": order_file},
                 "days": ranges, "first_purchase_days": first_days}
        ok &= emit_split(name, subset, parts, "new", 100, initial, out_root,
                         dict(source, full=write_full(name, subset, out_root)), drops,
                         manifest_root=pathlib.Path(a.manifest_dir), extra=extra)
        print(f"  {name} days: initial {ranges['initial']}, last increment {ranges['last_increment']}; first purchase "
              f"of the increments, median: hash {first_days['hash']['increments']['median']}, first lines "
              f"{first_days['first_lines']['increments']['median']}, whole {first_days['whole']['increments']['median']}")
    return 0 if ok else 1


def main(argv=None):
    parser = argparse.ArgumentParser(prog="build_batches.py")
    sub = parser.add_subparsers(dest="kind", required=True)
    p = sub.add_parser("spmf")
    p.add_argument("--dataset", required=True, choices=sorted(SPMF))
    p.add_argument("--source-dir", required=True)
    p.add_argument("--release-manifest", required=True)
    p.add_argument("--release", required=True)
    p.add_argument("--out", required=True)
    # Only protocol new keeps the growth model (new sequences appended); ext and mix extend sequences and
    # are kept for the record of earlier builds only. The experiment runner refuses their splits.
    p.add_argument("--protocols", nargs="+", default=["new"], choices=protocols.PROTOCOLS)
    p.add_argument("--k", nargs="+", type=int, default=[100])
    p.add_argument("--manifest-dir", default=str(MANIFEST_ROOT),
                   help="where manifests go; the repository's datasets/manifests unless re-building to compare")
    r = sub.add_parser("retail")
    r.add_argument("--dataset", required=True, choices=sorted(RETAIL))
    r.add_argument("--source", required=True)
    r.add_argument("--provenance", default="", help="where the source file was obtained, recorded verbatim")
    r.add_argument("--out", required=True)
    r.add_argument("--manifest-dir", default=str(MANIFEST_ROOT),
                   help="where manifests go; the repository's datasets/manifests unless re-building to compare")
    g = r.add_mutually_exclusive_group(required=True)
    g.add_argument("--w0", type=int)
    g.add_argument("--profile", action="store_true")
    t = sub.add_parser("tafeng", help="Ta-Feng from the group's release, split by day")
    t.add_argument("--release-dir", required=True, help="directory holding tafeng/TAFENG_seq.txt and _eui.txt")
    t.add_argument("--release-manifest", required=True)
    t.add_argument("--release", required=True)
    t.add_argument("--source", required=True, help="ta_feng_all_months_merged.csv, for the dates only")
    t.add_argument("--provenance", default="", help="where the log was obtained, recorded verbatim")
    t.add_argument("--out", required=True)
    t.add_argument("--manifest-dir", default=str(MANIFEST_ROOT),
                   help="where manifests go; the repository's datasets/manifests unless re-building to compare")
    h = t.add_mutually_exclusive_group(required=True)
    h.add_argument("--w0", type=int, help="the last day of the initial part")
    t.add_argument("--percent", nargs="+", type=int,
                   help="build subsets instead: for each P, the first P%% of the customers (rounded down) in the "
                        "order of the SHA-256 of their code, split like the whole database")
    h.add_argument("--profile", action="store_true")
    u = sub.add_parser("tafeng-subsets", help="Ta-Feng subsets by the hash of the customer code, split by new sequences")
    u.add_argument("--release-dir", required=True, help="directory holding tafeng/TAFENG_seq.txt and _eui.txt")
    u.add_argument("--release-manifest", required=True)
    u.add_argument("--release", required=True)
    u.add_argument("--source", required=True, help="ta_feng_all_months_merged.csv, for the customer codes and days")
    u.add_argument("--provenance", default="", help="where the log was obtained, recorded verbatim")
    u.add_argument("--out", required=True)
    u.add_argument("--percent", nargs="+", type=int, default=list(TAFENG_SUBSETS))
    u.add_argument("--manifest-dir", default=str(MANIFEST_ROOT),
                   help="where manifests go; the repository's datasets/manifests unless re-building to compare")
    a = parser.parse_args(argv)
    out_root = pathlib.Path(a.out).expanduser().resolve()

    if a.kind == "tafeng-subsets":
        return build_tafeng_subsets(a, out_root)

    if a.kind == "spmf":
        initial, total, stem, limit = SPMF[a.dataset]
        seq, seq_digest = resolve_release_file(a.source_dir, a.release_manifest, f"{stem}_seq.txt")
        eui, eui_digest = resolve_release_file(a.source_dir, a.release_manifest, f"{stem}_eui.txt")
        database, drops = sources.read_spmf(seq, eui, limit)
        if len(database) != total:
            print(f"STOP {a.dataset}: {len(database)} sequences, the ticket's table says {total} "
                  f"(dropped while reading: {drops})")
            return 2
        source = {"release": a.release,
                  "files": [{"name": f"{stem}_seq.txt", "sha256": seq_digest},
                            {"name": f"{stem}_eui.txt", "sha256": eui_digest}],
                  "sequence_lines_read": "all" if limit is None else f"the first {limit}",
                  "full": write_full(a.dataset, database, out_root)}
        ok = True
        for protocol in a.protocols:
            for k in a.k:
                parts = protocols.split(database, protocol, k, initial)
                ok &= emit_split(a.dataset, database, parts, protocol, k, initial, out_root, source, drops,
                                 manifest_root=pathlib.Path(a.manifest_dir))
        return 0 if ok else 1

    if a.kind == "tafeng":
        name, period = "TAFENG", "day"
        seq, seq_digest = resolve_release_file(a.release_dir, a.release_manifest, "tafeng/TAFENG_seq.txt")
        eui, eui_digest = resolve_release_file(a.release_dir, a.release_manifest, "tafeng/TAFENG_eui.txt")
        database, drops, codes = sources.read_tafeng(seq, eui, a.source)
        source_files = {"release": a.release,
                        "files": [{"name": "tafeng/TAFENG_seq.txt", "sha256": seq_digest},
                                  {"name": "tafeng/TAFENG_eui.txt", "sha256": eui_digest}],
                        "dates_from": {"name": pathlib.Path(a.source).name, "sha256": sources.sha256(a.source),
                                       "provenance": a.provenance},
                        "byte_identity": "the release's rules applied to the log give back both released files",
                        "unit_profit_unit": sources.TAFENG_UNIT}
    else:
        name, period = a.dataset, "week"
        reader, money_unit = RETAIL[a.dataset]
        database, drops = reader(a.source)
        source_files = {"files": [{"name": pathlib.Path(a.source).name, "sha256": sources.sha256(a.source)}],
                        "provenance": a.provenance, "unit_profit_unit": money_unit}
    periods = protocols.weeks_with_events(database)
    last = periods[-1]
    if a.profile:
        lengths = sorted(len(s.events) for s in database)
        events = sum(lengths)
        print(f"{name}: sequences={len(database)} events={events} rows={sum(len(e.items) for s in database for e in s.events)} "
              f"items={len({i for s in database for e in s.events for i, _, _ in e.items})} "
              f"events/sequence mean={events / len(database):.2f} median={lengths[len(lengths) // 2]} max={lengths[-1]}")
        print(f"{period}s {periods[0]}..{last}: {len(periods)} with events, "
              f"{last - periods[0] + 1 - len(periods)} without")
        print("drops: " + json.dumps(drops))
        first = collections.Counter(s.events[0].week for s in database)
        events_by_period = collections.Counter(e.week for s in database for e in s.events)
        rows = []
        for w0 in range(periods[0], last):
            rows.append({"w0": w0, "initial_periods": w0 - periods[0] + 1, "increments": last - w0,
                         "initial_sequences": sum(v for w, v in first.items() if w <= w0),
                         "initial_events": sum(v for w, v in events_by_period.items() if w <= w0)})
        print("w0  increments  initial_sequences  initial_events")
        for row in rows[:25 if period == "day" else 12]:
            print(f"{row['w0']:3d}  {row['increments']:10d}  {row['initial_sequences']:17d}  {row['initial_events']:14d}")
        # Every initial size the calendar allows, for the numbers a paper quotes about splits that were not
        # built (such as the initial part 100 increments would leave).
        profile = {"dataset": name, "period": period, "source": source_files,
                   "first_period": periods[0], "last_period": last,
                   "sequences": len(database), "events": events, "by_w0": rows, "tool_sha256": tool_digest()}
        target = pathlib.Path(a.manifest_dir) / name / f"profile-{period}.json"
        target.parent.mkdir(parents=True, exist_ok=True)
        with open(target, "w", encoding="utf-8", newline="\n") as f:
            json.dump(profile, f, indent=1)
            f.write("\n")
        print(f"profile -> {name}/{target.name}")
        return 0
    if a.kind == "tafeng" and a.percent:
        order_file = write_customer_order(name, codes, out_root)
        ok = True
        for percent in a.percent:
            if not 1 <= percent <= 100:
                raise SystemExit(f"--percent takes 1..100, got {percent}")
            n = len(database) * percent // 100
            subset = sources.first_by_hash(database, n, codes)
            source = dict(source_files, full=write_full(name, subset, out_root, f"full-c{percent}.csv"))
            parts = protocols.split_by_week(subset, a.w0, last)
            extra = {"subset": {"percent": percent, "sequences": n, "of": len(database),
                                "rule": f"the first {n} customers ordered by the SHA-256 hex digest of their "
                                        "customer code; timestamps are ranks over the whole database",
                                "order_file": order_file},
                     "empty_increments": sum(1 for p in parts[1:] if not p)}
            ok &= emit_split(name, subset, parts, period, len(parts) - 1, None, out_root, source, drops,
                             w0=a.w0, manifest_root=pathlib.Path(a.manifest_dir), suffix=f"-c{percent}",
                             extra=extra)
        return 0 if ok else 1
    source = dict(source_files, full=write_full(name, database, out_root))
    parts = protocols.split_by_week(database, a.w0)
    ok = emit_split(name, database, parts, period, len(parts) - 1, None, out_root, source, drops, w0=a.w0,
                    manifest_root=pathlib.Path(a.manifest_dir))
    return 0 if ok else 1


if __name__ == "__main__":
    sys.exit(main())

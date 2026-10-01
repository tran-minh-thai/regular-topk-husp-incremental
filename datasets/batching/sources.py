"""Read the source datasets into one in-memory model.

The model is what every growth protocol splits:

    Database = list of Sequence, in sequence order
    Sequence = (customer id, list of Event, in time order)
    Event    = (timestamp, week or None, tuple of (item, quantity, unit profit))

with the items of an event sorted by id and never repeated, quantities and
unit profits strictly positive whole numbers. The miners refuse anything
else, so it is refused here, where the reason is still visible.

Sequence order is what regularity is measured on. For the quantitative SPMF
files it is the order of the file. For the retail data it is the order in
which customers first buy, which is also the order in which a growing
database would receive them.
"""

import collections
import csv
import decimal
import hashlib
import pathlib
import re
import statistics

from . import xlsx

Event = collections.namedtuple("Event", "timestamp week items")
Sequence = collections.namedtuple("Sequence", "customer events")


def sha256(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for block in iter(lambda: f.read(1 << 20), b""):
            h.update(block)
    return h.hexdigest()


def _check_event(customer, items):
    ids = [i for i, _, _ in items]
    if len(ids) != len(set(ids)):
        raise ValueError(f"{customer}: an event repeats an item: {ids}")
    for item, quantity, profit in items:
        if quantity <= 0 or profit <= 0:
            raise ValueError(f"{customer}: item {item} has quantity {quantity} and unit profit {profit}; "
                             "both must be positive")


# ----------------------------------------------------------------------------------------------
# Quantitative SPMF files: item[quantity] tokens, -1 ending an event, -2 ending a sequence, and a
# separate item:profit table.
# ----------------------------------------------------------------------------------------------

def read_spmf(seq_path, eui_path, limit=None):
    """Reads the file, or only its first `limit` sequence lines when a limit is given."""
    drops = collections.Counter()
    lines_read = 0
    profit = {}
    for line in pathlib.Path(eui_path).read_text(encoding="utf-8").splitlines():
        line = line.strip()
        if not line or line.startswith("#"):
            continue
        item, value = line.split(":")
        profit[int(item)] = int(value)
    database = []
    with open(seq_path, encoding="utf-8") as f:
        for line in f:
            line = line.strip()
            if not line or line.startswith("#"):
                continue
            if limit is not None and lines_read == limit:
                break
            lines_read += 1
            customer = f"S{len(database) + 1}"
            events = []
            if "[" not in line:
                # A sequence without a single item, such as a lone "-2". It cannot be written as rows
                # and the fixed-threshold engine skips it on reading, so it is dropped and counted.
                drops["empty sequence line"] += 1
                continue
            for chunk in line.split("-1"):
                chunk = chunk.replace("-2", "").strip()
                if not chunk:
                    continue
                items = []
                for token in chunk.split():
                    open_at = token.index("[")
                    item = int(token[:open_at])
                    quantity = int(token[open_at + 1:token.index("]")])
                    if item not in profit:
                        raise ValueError(f"{customer}: item {item} has no unit profit in {eui_path}")
                    items.append((item, quantity, profit[item]))
                items.sort()
                _check_event(customer, items)
                events.append(Event(len(events) + 1, None, tuple(items)))
            database.append(Sequence(customer, events))
    return database, dict(drops)


# ----------------------------------------------------------------------------------------------
# Retail data: one event per invoice or basket, a customer's whole history as one sequence.
# ----------------------------------------------------------------------------------------------

CENT = decimal.Decimal("0.01")


def to_units(value, unit):
    """A money amount as a whole number of `unit`s, rounding halves up."""
    return int((decimal.Decimal(str(value)) / unit).quantize(decimal.Decimal(1), rounding=decimal.ROUND_HALF_UP))


def cents(value):
    """A money amount in whole cents, rounding halves up."""
    return to_units(value, CENT)


def _assemble(lines, drops, unit_prices, unit=CENT):
    """Turns kept lines into the model.

    lines: list of (customer, event key, sort key, week, item code, quantity)
    unit_prices: item code -> list of unit prices of the kept lines

    Items get ids 1.. in the order of their codes, so a rebuild gives the same ids. The unit
    profit of an item is its median unit price in whole `unit`s, the quantity of an item in an event is
    the sum over its lines. Events are ordered in time by their sort key; the sort key's rank
    becomes the timestamp, which keeps two events of one customer at the same minute distinct.
    """
    profit_cents = {}
    for code, prices in unit_prices.items():
        value = to_units(statistics.median(decimal.Decimal(str(v)) for v in prices), unit)
        if value <= 0:
            drops["item whose median unit price rounds to 0 money units"] += 1
            continue
        profit_cents[code] = value
    item_id = {code: i + 1 for i, code in enumerate(sorted(profit_cents))}

    events = {}
    for customer, event_key, sort_key, week, code, quantity in lines:
        if code not in item_id:
            drops["line of an item whose median unit price rounds to 0 money units"] += 1
            continue
        key = (customer, event_key)
        if key not in events:
            events[key] = [sort_key, week, collections.Counter()]
        elif events[key][1] != week:
            raise ValueError(f"event {key} spans two weeks")
        events[key][2][item_id[code]] += quantity

    profit_by_id = {item_id[code]: value for code, value in profit_cents.items()}
    ordered = sorted(events.items(), key=lambda kv: (kv[1][0], kv[0][1]))
    by_customer = {}
    for rank, ((customer, _), (_, week, counter)) in enumerate(ordered, start=1):
        items = tuple(sorted((item, q, profit_by_id[item]) for item, q in counter.items()))
        _check_event(customer, items)
        by_customer.setdefault(customer, []).append(Event(rank, week, items))
    return [Sequence(c, evs) for c, evs in by_customer.items()]


# Codes that are not products in Online Retail, removed exactly as the group's earlier build did.
NON_PRODUCT = re.compile(
    r"^(POST|DOT|D|C2|M|S|B|CRUK|PADS|AMAZONFEE|BANK\s*CHARGES|TEST\d*|GIFT[_ ]?\d*)$",
    re.IGNORECASE)


def _number_text(value):
    """'85048' and '85048.0' name the same code; any other text stays as it is."""
    text = str(value).strip()
    if re.fullmatch(r"\d+\.0+", text):
        return text.split(".")[0]
    return text


def read_online_retail(xlsx_path):
    """Online Retail II (UCI). One event per invoice; weeks start on the Monday of the first day."""
    drops = collections.Counter()
    header = None
    lines = []
    unit_prices = collections.defaultdict(list)
    invoice_sheet = {}
    lines_by_sheet = collections.defaultdict(collections.Counter)  # (sheet, invoice) -> line multiset
    first_day = None
    raw = []
    for sheet, row_number, values in xlsx.read_rows(xlsx_path):
        if row_number == 1:
            names = [str(v).strip().lower() if v is not None else "" for v in values]
            current = {name: names.index(name) for name in
                       ("invoice", "stockcode", "quantity", "invoicedate", "price", "customer id")}
            if header is not None and header != current:
                raise ValueError(f"sheet {sheet} has other columns than the first sheet")
            header = current
            continue
        drops["rows read"] += 1
        cell = lambda name: values[header[name]] if header[name] < len(values) else None
        invoice = cell("invoice")
        if invoice is None:
            drops["no invoice"] += 1
            continue
        invoice = _number_text(invoice)
        # The two sheets may overlap at the turn of the year. An invoice is a sale made once, so it is
        # taken from the first sheet that holds it; identical lines WITHIN one invoice are kept, since
        # they are separate lines of one sale and their quantities add up.
        line = tuple(cell(n) for n in ("stockcode", "quantity", "invoicedate", "price", "customer id"))
        lines_by_sheet[(sheet, invoice)][line] += 1
        if invoice_sheet.setdefault(invoice, sheet) != sheet:
            drops["line of an invoice already read from the other sheet"] += 1
            continue
        if invoice.upper().startswith("C"):
            drops["cancelled invoice"] += 1
            continue
        code = cell("stockcode")
        if code is None:
            drops["no stock code"] += 1
            continue
        code = _number_text(code).upper()
        if NON_PRODUCT.match(code):
            drops["code that is not a product"] += 1
            continue
        customer = cell("customer id")
        if customer is None or str(customer).strip() == "":
            drops["no customer id"] += 1
            continue
        customer = _number_text(customer)
        try:
            quantity = int(float(cell("quantity")))
        except (TypeError, ValueError):
            drops["quantity not a number"] += 1
            continue
        if quantity <= 0:
            drops["quantity <= 0"] += 1
            continue
        try:
            price = decimal.Decimal(str(cell("price")))
        except (TypeError, ValueError, decimal.InvalidOperation):
            drops["price not a number"] += 1
            continue
        if price <= 0:
            drops["price <= 0"] += 1
            continue
        if cell("invoicedate") is None:
            drops["no date"] += 1
            continue
        moment = xlsx.excel_serial_to_minute(cell("invoicedate"))
        day = moment.date()
        first_day = day if first_day is None or day < first_day else first_day
        raw.append((customer, invoice, moment, code, quantity))
        unit_prices[code].append(price)
    overlapping = {inv for (sh, inv) in lines_by_sheet if invoice_sheet[inv] != sh}
    drops["invoices present in both sheets"] = len(overlapping)
    versions = collections.defaultdict(set)
    for (sh, inv), counter in lines_by_sheet.items():
        if inv in overlapping:
            versions[inv].add(frozenset(counter.items()))
    drops["of which with different lines in the two sheets"] = sum(1 for v in versions.values() if len(v) > 1)
    monday = first_day.toordinal() - first_day.weekday()
    for customer, invoice, moment, code, quantity in raw:
        week = (moment.date().toordinal() - monday) // 7
        lines.append((customer, invoice, (moment, invoice), week, code, quantity))
    drops["rows kept"] = len(lines)
    return _assemble(lines, drops, unit_prices, ONLINE_RETAIL_UNIT), dict(drops)


# Money units of the unit profits. Cents for Online Retail II. For The Complete Journey a hundredth
# of a cent: some products are sold by quantities in the tens of thousands at a fraction of a cent
# per unit (median unit price down to about 0.0021), and in cents 27 products round to zero and
# would be dropped, about 7.5% of the sales value.
ONLINE_RETAIL_UNIT = CENT
COMPLETE_JOURNEY_UNIT = decimal.Decimal("0.0001")


def read_complete_journey(csv_path):
    """dunnhumby The Complete Journey, transaction_data.csv. One event per basket, WEEK_NO as week."""
    drops = collections.Counter()
    lines = []
    unit_prices = collections.defaultdict(list)
    with open(csv_path, newline="", encoding="utf-8") as f:
        reader = csv.DictReader(f)
        needed = ("household_key", "BASKET_ID", "DAY", "PRODUCT_ID", "QUANTITY", "SALES_VALUE",
                  "TRANS_TIME", "WEEK_NO")
        missing = [c for c in needed if c not in reader.fieldnames]
        if missing:
            raise ValueError(f"{csv_path}: missing columns {missing}; found {reader.fieldnames}")
        for row in reader:
            drops["rows read"] += 1
            quantity = int(row["QUANTITY"])
            if quantity <= 0:
                drops["quantity <= 0"] += 1
                continue
            sales = decimal.Decimal(row["SALES_VALUE"])
            if sales <= 0:
                drops["sales value <= 0"] += 1
                continue
            basket = row["BASKET_ID"]
            sort_key = (int(row["DAY"]), int(row["TRANS_TIME"]), int(basket))
            week = int(row["WEEK_NO"])
            code = row["PRODUCT_ID"]
            lines.append((row["household_key"], basket, sort_key, week, code, quantity))
            unit_prices[code].append(sales / quantity)
    drops["rows kept"] = len(lines)
    return _assemble(lines, drops, unit_prices, COMPLETE_JOURNEY_UNIT), dict(drops)

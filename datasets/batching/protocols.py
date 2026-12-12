# SPDX-License-Identifier: MIT
"""Growth protocols: how a database is cut into an initial part and K increments.

Every protocol returns K + 1 parts. Part 0 is the initial database, part t
(1 <= t <= K) is the t-th increment. A part is a list of (customer, Event),
in the order the rows are to be written. Appending the parts in order, each
row to its customer's sequence and a customer seen for the first time to
the end, must give back the whole database exactly -- the same sequences in
the same order, the same events in the same order. reassemble() does that
and is what the build checks every split against.

  new  (G-new) part 0 holds the first `initial` sequences whole; the others
               are cut into K consecutive blocks whose sizes differ by at
               most one.
  ext  (G-ext) every sequence is present from part 0 with its head; its
               tail is spread over the K increments.
  mix  (G-mix) part 0 holds the heads of the first `initial` sequences;
               increment t holds slice t of their tails and block t of the
               new sequences, whole.
  week         the retail data: part 0 holds every event of weeks
               0..w0, increment t every event of week w0 + t. A week
               without events is an empty increment, never merged away.
  day          the same with days (Ta-Feng, whose event field `week`
               holds the day number).

Head and tail of a sequence of L events: the head is its first
max(1, ceil(L/2)) events; tail event j (counting from 0) of a tail of m
events goes to increment floor(j*K/m) + 1, so the tail keeps its order and
is spread as evenly as K allows.
"""

from .sources import Sequence

PROTOCOLS = ("new", "ext", "mix")
# Calendar protocols and the letter of their label: week-W5 is weeks 0..5 initial, day-D19 days 0..19.
PERIODS = {"week": "W", "day": "D"}


def _head_length(n_events):
    return max(1, (n_events + 1) // 2)


def _tail_slices(events, k):
    """The tail of a sequence, cut into increments 1..k: a list of k lists of events."""
    tail = events[_head_length(len(events)):]
    slices = [[] for _ in range(k)]
    m = len(tail)
    for j, event in enumerate(tail):
        slices[(j * k) // m].append(event)
    return slices


def _blocks(sequences, k):
    """Consecutive blocks of sizes differing by at most one, larger blocks first."""
    base, extra = divmod(len(sequences), k)
    blocks = []
    start = 0
    for t in range(k):
        size = base + (1 if t < extra else 0)
        blocks.append(sequences[start:start + size])
        start += size
    return blocks


def _rows(sequence, events):
    return [(sequence.customer, e) for e in events]


def split(database, protocol, k, initial):
    if k < 1:
        raise ValueError("K must be at least 1")
    if protocol in ("new", "mix") and not 1 <= initial <= len(database):
        raise ValueError(f"the initial part must hold 1..{len(database)} sequences, got {initial}")
    parts = [[] for _ in range(k + 1)]
    if protocol == "new":
        for s in database[:initial]:
            parts[0].extend(_rows(s, s.events))
        for t, block in enumerate(_blocks(database[initial:], k), start=1):
            for s in block:
                parts[t].extend(_rows(s, s.events))
    elif protocol == "ext":
        _heads_and_tails(database, k, parts)
    elif protocol == "mix":
        _heads_and_tails(database[:initial], k, parts)
        for t, block in enumerate(_blocks(database[initial:], k), start=1):
            for s in block:
                parts[t].extend(_rows(s, s.events))
    else:
        raise ValueError(f"unknown protocol {protocol!r}; known: {PROTOCOLS}")
    return parts


def _heads_and_tails(sequences, k, parts):
    for s in sequences:
        parts[0].extend(_rows(s, s.events[:_head_length(len(s.events))]))
    for s in sequences:
        for t, events in enumerate(_tail_slices(s.events, k), start=1):
            parts[t].extend(_rows(s, events))


def split_by_week(database, w0, last=None):
    """Part 0 holds periods 0..w0, increment t holds period w0 + t, up to period `last`.

    The period is the event field `week`: a week for the retail data, a day for Ta-Feng. `last`
    defaults to the last period with events; a subset of a database passes the last period of the
    whole database, so that it gets the same increments, empty ones included.
    """
    if last is None:
        last = max(e.week for s in database for e in s.events)
    beyond = [e.week for s in database for e in s.events if e.week > last]
    if beyond:
        raise ValueError(f"events of period {max(beyond)} lie beyond the last period {last}")
    first = first_period(database)
    if not first <= w0 < last:
        # Below the first period the initial part would be empty: the data does not start at 0
        # everywhere (The Complete Journey numbers its weeks from 1).
        raise ValueError(f"w0 must lie in {first}..{last - 1}, got {w0}")
    parts = [[] for _ in range(last - w0 + 1)]
    for s in database:
        for e in s.events:
            parts[max(0, e.week - w0)].append((s.customer, e))
    # Rows of one part follow the time order of their events, so that customers who are new in an
    # increment arrive in the order of their first purchase.
    for part in parts:
        part.sort(key=lambda row: row[1].timestamp)
    return parts


def first_period(database):
    """The first period that holds an event; ranges of periods start here, not at 0."""
    return min(e.week for s in database for e in s.events)


def weeks_with_events(database):
    return sorted({e.week for s in database for e in s.events})


def reassemble(parts):
    """Appends the parts in order, as a growing database receives them."""
    by_customer = {}
    for part in parts:
        for customer, event in part:
            by_customer.setdefault(customer, []).append(event)
    return [Sequence(c, evs) for c, evs in by_customer.items()]

"""A task and room scheduler: one scenario file in, one report out.

usage: python3 scheduler.py SCENARIO

Scenario lines (blank lines and lines starting with '#' are ignored):
  task ID HOURS NAME        a task; ids are 1..n in order
  dep A B                   task A must finish before task B starts
  workers W                 how many crew members work on the tasks
  room ID SEATS             a room; ids are 1..r in order
  workshop ID TUTOR SIZE START END
                            a workshop held on day 1 or day 2, from minute START to END ([START, END)); ids 1..w
  notboth A DA B DB         workshop A on day DA and workshop B on day DB must not both happen
  pin A D                   workshop A must be on day D
  crews K                   crews available per day for paid gigs
  gig ID DEADLINE PAY       a one-day gig, done on a day 1..DEADLINE; ids 1..g
  book S E | cancel J | free T L | blocks
                            main-hall calendar lines, answered in order (J = the J-th book line)

Every section of the report is printed by the same rules in the C++ and Java versions.
"""
import bisect
import heapq
import sys
from collections import deque


def read(path):
    sc = {"tasks": [], "deps": [], "workers": 1, "rooms": [], "workshops": [], "notboth": [], "pins": [],
          "crews": 1, "gigs": [], "calendar": []}
    with open(path) as f:
        for line in f:
            t = line.split()
            if not t or t[0].startswith("#"):
                continue
            k, a = t[0], t[1:]
            if k == "task":
                sc["tasks"].append((int(a[1]), a[2]))
            elif k == "dep":
                sc["deps"].append((int(a[0]), int(a[1])))
            elif k == "workers":
                sc["workers"] = int(a[0])
            elif k == "room":
                sc["rooms"].append(int(a[1]))
            elif k == "workshop":
                sc["workshops"].append(tuple(int(v) for v in a[1:]))
            elif k == "notboth":
                sc["notboth"].append(tuple(int(v) for v in a))
            elif k == "pin":
                sc["pins"].append((int(a[0]), int(a[1])))
            elif k == "crews":
                sc["crews"] = int(a[0])
            elif k == "gig":
                sc["gigs"].append((int(a[1]), int(a[2])))
            elif k in ("book", "cancel", "free", "blocks"):
                sc["calendar"].append((k, [int(v) for v in a]))
            else:
                raise SystemExit("unknown line: " + line)
    return sc


# ---------------------------------------------------------------- tasks: order, cycles, critical path

def topo_order(n, succ, pred):
    """Kahn's peeling, smallest ready task first. Returns the order (shorter than n on a cycle)."""
    indeg = [len(pred[v]) for v in range(n + 1)]
    ready = [v for v in range(1, n + 1) if indeg[v] == 0]
    heapq.heapify(ready)
    order = []
    while ready:
        u = heapq.heappop(ready)
        order.append(u)
        for v in succ[u]:
            indeg[v] -= 1
            if indeg[v] == 0:
                heapq.heappush(ready, v)
    return order


def find_cycle(n, pred, peeled):
    """Every task left after peeling has a predecessor that is also left. Walk backwards from the
    smallest one, always to the smallest such predecessor, until a task repeats."""
    left = [False] + [not peeled[v] for v in range(1, n + 1)]
    v = min(u for u in range(1, n + 1) if left[u])
    seen, walk = {}, []
    while v not in seen:
        seen[v] = len(walk)
        walk.append(v)
        v = min(p for p in pred[v] if left[p])
    cycle = walk[seen[v]:]
    cycle.reverse()                                  # we walked against the arrows
    k = cycle.index(min(cycle))                      # start the report at the smallest task
    cycle = cycle[k:] + cycle[:k]
    return cycle


def critical_path(n, dur, succ, pred, order):
    es = [0] * (n + 1)
    for u in order:                                  # earliest starts, forward in topological order
        for v in succ[u]:
            es[v] = max(es[v], es[u] + dur[u])
    length = max((es[v] + dur[v] for v in range(1, n + 1)), default=0)
    lf = [length] * (n + 1)
    for u in reversed(order):                        # latest finishes, backward
        for v in succ[u]:
            lf[u] = min(lf[u], lf[v] - dur[v])
    end = min(v for v in range(1, n + 1) if es[v] + dur[v] == length)
    chain = [end]
    while es[chain[-1]] > 0:                         # a predecessor that finishes exactly when this starts
        chain.append(min(p for p in pred[chain[-1]] if es[p] + dur[p] == es[chain[-1]]))
    chain.reverse()
    return es, lf, length, chain


def remaining_path(n, dur, succ, order):
    rem = [0] * (n + 1)
    for u in reversed(order):
        rem[u] = dur[u] + max((rem[v] for v in succ[u]), default=0)
    return rem


def run_workers(n, dur, succ, pred, rem, w):
    """A free worker (lowest number first) takes the ready task with the longest remaining path,
    lowest task number on ties. Tasks that finish at time t release their successors before
    anyone picks new work at t."""
    indeg = [len(pred[v]) for v in range(n + 1)]
    ready = [(-rem[v], v) for v in range(1, n + 1) if indeg[v] == 0]
    heapq.heapify(ready)
    free = list(range(1, w + 1))
    running = []                                     # (finish, worker, task)
    log = [[] for _ in range(w + 1)]
    t = done = 0
    while done < n:
        while free and ready:
            _, v = heapq.heappop(ready)
            k = heapq.heappop(free)
            log[k].append((v, t, t + dur[v]))
            heapq.heappush(running, (t + dur[v], k, v))
        t = running[0][0]
        while running and running[0][0] == t:
            _, k, v = heapq.heappop(running)
            done += 1
            heapq.heappush(free, k)
            for x in succ[v]:
                indeg[x] -= 1
                if indeg[x] == 0:
                    heapq.heappush(ready, (-rem[x], x))
    return t, log


def section_tasks(sc, out):
    n, w = len(sc["tasks"]), sc["workers"]
    dur = [0] + [d for d, _ in sc["tasks"]]
    name = [""] + [s for _, s in sc["tasks"]]
    succ = [[] for _ in range(n + 1)]
    pred = [[] for _ in range(n + 1)]
    for a, b in sc["deps"]:
        succ[a].append(b)
        pred[b].append(a)
    out.append(f"== tasks: {n} tasks, {len(sc['deps'])} rules")
    order = topo_order(n, succ, pred)
    if len(order) < n:
        peeled = [False] * (n + 1)
        for v in order:
            peeled[v] = True
        cycle = find_cycle(n, pred, peeled)
        out.append("cycle: " + " -> ".join(map(str, cycle + cycle[:1])))
        out.append(f"stuck: {n - len(order)} tasks can never start")
        return
    out.append("order: " + " ".join(map(str, order)))
    es, lf, length, chain = critical_path(n, dur, succ, pred, order)
    out.append(f"critical path: {length} h: " + " ".join(name[v] for v in chain))
    out.append("task          start  finish  latest  slack")
    for v in range(1, n + 1):
        ls = lf[v] - dur[v]
        out.append(f"{v:>2} {name[v]:<10} {es[v]:>5} {es[v] + dur[v]:>7} {ls:>7} {ls - es[v]:>6}")
    rem = remaining_path(n, dur, succ, order)
    finish, log = run_workers(n, dur, succ, pred, rem, w)
    out.append(f"{w} workers, longest remaining path first: finish at {finish} h")
    for k in range(1, w + 1):
        out.append(f"  worker {k}:" + "".join(f" {v}[{s}-{e}]" for v, s, e in log[k]))


# ---------------------------------------------------------------- workshops: 2-SAT day choice

def section_workshops(sc, out):
    ws = sc["workshops"]
    n = len(ws)
    out.append(f"== workshops: {n} workshops, 2 days")
    if n == 0:
        return [], []
    # literal 2*i + d - 1 means "workshop i on day d" (i from 0); its negation is the other day
    imp = [[] for _ in range(2 * n)]

    def lit(i, d):
        return 2 * i + d - 1

    def not_both(p, q):                              # not (p and q): p -> not q, q -> not p
        imp[p].append(q ^ 1)
        imp[q].append(p ^ 1)

    clashes = 0
    for i in range(n):
        for j in range(i + 1, n):
            ti, _, si, ei = ws[i]
            tj, _, sj, ej = ws[j]
            if ti == tj and si < ej and sj < ei:     # one tutor, overlapping times: different days
                clashes += 1
                not_both(lit(i, 1), lit(j, 1))
                not_both(lit(i, 2), lit(j, 2))
    for a, da, b, db in sc["notboth"]:
        not_both(lit(a - 1, da), lit(b - 1, db))
    for a, d in sc["pins"]:
        imp[lit(a - 1, d) ^ 1].append(lit(a - 1, d))
    out.append(f"rules: {clashes} tutor clashes, {len(sc['notboth'])} not-both rules, {len(sc['pins'])} pins")

    comp = scc(2 * n, imp)
    if any(comp[2 * i] == comp[2 * i + 1] for i in range(n)):
        bad = min(i for i in range(n) if comp[2 * i] == comp[2 * i + 1])
        out.append(f"no plan: workshop {bad + 1} on day 1 forces day 2 and day 2 forces day 1")
        return None, None

    def propagate(start, val):
        """Set literal 'start' and everything it implies. Returns the newly set literals, or None
        on a conflict (then nothing is kept)."""
        if val[start ^ 1]:
            return None
        newly, q = [], deque([start])
        if not val[start]:
            val[start] = True
            newly.append(start)
        while q:
            u = q.popleft()
            for v in imp[u]:
                if val[v ^ 1]:
                    for x in newly:
                        val[x] = False
                    return None
                if not val[v]:
                    val[v] = True
                    newly.append(v)
                    q.append(v)
        return newly

    val = [False] * (2 * n)                          # the plan: day 1 whenever it still works
    for i in range(n):
        if not val[2 * i] and not val[2 * i + 1]:
            if propagate(lit(i, 1), val) is None:
                propagate(lit(i, 2), val)
    day = [1 if val[2 * i] else 2 for i in range(n)]
    forced = []
    for i in range(n):                               # day d is forced when the other day contradicts itself
        f = 0
        for d in (1, 2):
            probe = [False] * (2 * n)
            if propagate(lit(i, 3 - d), probe) is None:
                f = d
        forced.append(f)
    out.append("plan:   " + " ".join(f"{i + 1}:{day[i]}" for i in range(n)))
    out.append("forced: " + " ".join(f"{i + 1}:{forced[i] if forced[i] else '-'}" for i in range(n)))
    return day, forced


def scc(m, adj):
    """Tarjan's algorithm without recursion. Returns a component id per node."""
    index, low, comp = [-1] * m, [0] * m, [-1] * m
    stack, on, counter, c = [], [False] * m, 0, 0
    for s in range(m):
        if index[s] != -1:
            continue
        work = [(s, 0)]
        index[s] = low[s] = counter
        counter += 1
        stack.append(s)
        on[s] = True
        while work:
            u, i = work[-1]
            if i < len(adj[u]):
                work[-1] = (u, i + 1)
                v = adj[u][i]
                if index[v] == -1:
                    index[v] = low[v] = counter
                    counter += 1
                    stack.append(v)
                    on[v] = True
                    work.append((v, 0))
                elif on[v]:
                    low[u] = min(low[u], index[v])
            else:
                work.pop()
                if work:
                    low[work[-1][0]] = min(low[work[-1][0]], low[u])
                if low[u] == index[u]:
                    while True:
                        v = stack.pop()
                        on[v] = False
                        comp[v] = c
                        if v == u:
                            break
                    c += 1
    return comp


# ---------------------------------------------------------------- rooms: best fit with a heap and an ordered set

def section_rooms(sc, day, out):
    seats = sc["rooms"]
    ws = sc["workshops"]
    for d in (1, 2):
        todo = sorted((ws[i][2], i) for i in range(len(ws)) if day[i] == d)
        free = sorted((seats[r], r + 1) for r in range(len(seats)))   # ordered set of (seats, room)
        busy = []                                                      # heap of (end, room)
        placed, away = [], []
        for s, i in todo:
            size, e = ws[i][1], ws[i][3]
            while busy and busy[0][0] <= s:
                _, r = heapq.heappop(busy)
                bisect.insort(free, (seats[r - 1], r))
            k = bisect.bisect_left(free, (size, 0))                    # ceiling: fewest seats that fit
            if k == len(free):
                away.append(i + 1)
                continue
            _, r = free.pop(k)
            heapq.heappush(busy, (e, r))
            placed.append(f"{i + 1}->{r}")
        events = sorted([(ws[i][2], 1) for _, i in todo] + [(ws[i][3], -1) for _, i in todo])
        peak = cur = 0
        for _, delta in events:                                        # ends sort before starts at a tie
            cur += delta
            peak = max(peak, cur)
        out.append(f"== rooms, day {d}: {len(todo)} workshops, at most {peak} at once")
        out.append("placed: " + (" ".join(placed) if placed else "none"))
        out.append("turned away: " + (" ".join(map(str, sorted(away))) if away else "none"))


# ---------------------------------------------------------------- gigs: deadlines and pay with union-find

def section_gigs(sc, out):
    gigs, k = sc["gigs"], sc["crews"]
    g = len(gigs)
    out.append(f"== gigs: {g} one-day gigs, {k} crews per day")
    if g == 0:
        return
    top = min(max(d for d, _ in gigs), g)            # no plan needs more than g days
    parent = list(range(top + 1))                    # find(d) = latest day <= d with a free crew; 0 = none
    used = [0] * (top + 1)

    def find(x):
        while parent[x] != x:
            parent[x] = parent[parent[x]]
            x = parent[x]
        return x

    when, total = {}, 0
    for i in sorted(range(g), key=lambda i: (-gigs[i][1], i)):
        dl, pay = gigs[i]
        dday = find(min(dl, top))
        if dday == 0:
            continue
        when[i + 1] = dday
        total += pay
        used[dday] += 1
        if used[dday] == k:                          # the day is full: skip it from now on
            parent[dday] = dday - 1
    out.append(f"pay {total} from {len(when)} gigs")
    out.append("days: " + " ".join(f"{i}@{when[i]}" for i in sorted(when)))


# ---------------------------------------------------------------- main hall calendar: an ordered map

def section_calendar(sc, out):
    lines = sc["calendar"]
    out.append(f"== main hall calendar: {len(lines)} lines")
    starts, at = [], {}                              # sorted starts; start -> (end, booking number)
    span = {}                                        # booking number -> (start, end) while active
    count = touching = 0
    for kind, a in lines:
        if kind == "book":
            count += 1
            s, e = a
            k = bisect.bisect_left(starts, e) - 1    # the last booking that starts before e
            if k >= 0 and at[starts[k]][0] > s:
                out.append(f"book {s} {e}: refused, clashes with #{at[starts[k]][1]}")
                continue
            touching += (k >= 0 and at[starts[k]][0] == s) + (k + 1 < len(starts) and starts[k + 1] == e)
            starts.insert(k + 1, s)
            at[s] = (e, count)
            span[count] = (s, e)
            out.append(f"book {s} {e}: booking #{count}")
        elif kind == "cancel":
            j = a[0]
            if j not in span:
                out.append(f"cancel #{j}: not active")
                continue
            s, e = span.pop(j)
            k = bisect.bisect_left(starts, s)
            touching -= (k > 0 and at[starts[k - 1]][0] == s) + (k + 1 < len(starts) and starts[k + 1] == e)
            starts.pop(k)
            del at[s]
            out.append(f"cancel #{j}: freed {s} {e}")
        elif kind == "free":
            t, length = a
            u = t
            k = bisect.bisect_right(starts, u) - 1   # a booking that starts at or before u may cover u
            if k >= 0 and at[starts[k]][0] > u:
                u = at[starts[k]][0]
            k += 1
            while k < len(starts) and starts[k] < u + length:
                u = max(u, at[starts[k]][0])         # the gap before this booking is too short
                k += 1
            out.append(f"free {t} {length}: from {u}")
        else:
            out.append(f"blocks: {len(starts) - touching} from {len(starts)} bookings")


def main():
    sc = read(sys.argv[1])
    out = []
    if sc["tasks"]:
        section_tasks(sc, out)
    if sc["workshops"]:
        day, _ = section_workshops(sc, out)
        if day and sc["rooms"]:
            section_rooms(sc, day, out)
    if sc["gigs"]:
        section_gigs(sc, out)
    if sc["calendar"]:
        section_calendar(sc, out)
    sys.stdout.write("\n".join(out) + "\n")


main()

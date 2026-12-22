"""Seeded stress test: random small scenarios, three languages, every answer checked by brute force.

usage: python3 tests/stress.py CASES SEED
For each scenario the C++, Java and Python schedulers must print identical reports, and every
section is checked against a slow, obviously correct method:
  tasks      cycle existence by reachability; the printed cycle uses real rules; stuck = tasks reachable
             from a cycle; order = repeatedly the smallest task whose rules are met; times by n rounds
             of relaxation; the critical chain is a chain of tight rules; workers by an hour-by-hour simulation
  workshops  every one of the 2^n day choices: no plan, the smallest plan (day 1 first) and forced days
  rooms      a scan over every room for every workshop; the peak by counting at every start
  gigs       every subset of gigs: the best pay; the printed days are valid and add up to it
  calendar   a plain list of bookings; free slots by trying every candidate start
"""
import itertools
import os
import random
import subprocess
import sys
import tempfile

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
CMDS = {"cpp": [os.path.join(ROOT, "cpp/scheduler")],
        "java": ["java", "-cp", os.path.join(ROOT, "java/out"), "Scheduler"],
        "python": [sys.executable, os.path.join(ROOT, "python/scheduler.py")]}


def gen(rnd):
    sc = {}
    n = rnd.randint(1, 8)
    order = list(range(1, n + 1))
    rnd.shuffle(order)
    deps = set()
    for _ in range(rnd.randint(0, 2 * n)):
        a, b = rnd.sample(range(n), 2) if n > 1 else (0, 0)
        if a == b:
            continue
        if a > b:
            a, b = b, a
        deps.add((order[a], order[b]))               # respects a hidden order: no cycle yet
    if n > 1 and rnd.random() < 0.3:                 # close a loop
        a, b = rnd.sample(range(n), 2)
        if a > b:
            a, b = b, a
        deps.add((order[b], order[a]))
    deps.discard(next(((x, y) for x, y in deps if (y, x) in deps), None))   # no two-way pair of rules
    sc["workers"] = rnd.randint(1, 3)
    sc["tasks"] = [rnd.randint(1, 5) for _ in range(n)]
    sc["deps"] = sorted(deps, key=lambda _: rnd.random())
    sc["rooms"] = [rnd.randint(5, 40) for _ in range(rnd.randint(1, 4))]
    w = rnd.randint(1, 8)
    sc["workshops"] = []
    for _ in range(w):
        s = rnd.randint(0, 12) * 30
        sc["workshops"].append((rnd.randint(1, 3), rnd.randint(3, 45), s, s + rnd.randint(1, 6) * 30))
    sc["notboth"] = [(rnd.randint(1, w), rnd.randint(1, 2), rnd.randint(1, w), rnd.randint(1, 2))
                     for _ in range(rnd.randint(0, 3))]
    sc["pins"] = [(rnd.randint(1, w), rnd.randint(1, 2)) for _ in range(rnd.randint(0, 2))]
    sc["crews"] = rnd.randint(1, 3)
    sc["gigs"] = [(rnd.randint(1, 5), rnd.choice([10, 20, 30, 40, 50, 60, 70])) for _ in range(rnd.randint(1, 9))]
    cal, books = [], 0
    for _ in range(rnd.randint(1, 14)):
        r = rnd.random()
        if r < 0.45 or books == 0:
            s = rnd.randint(0, 20) * 10
            cal.append(("book", [s, s + rnd.randint(1, 6) * 10]))
            books += 1
        elif r < 0.65:
            cal.append(("cancel", [rnd.randint(1, books + 1)]))
        elif r < 0.85:
            cal.append(("free", [rnd.randint(0, 25) * 10, rnd.randint(1, 8) * 10]))
        else:
            cal.append(("blocks", []))
    sc["calendar"] = cal
    return sc


def write(sc, path):
    lines = [f"workers {sc['workers']}"]
    lines += [f"task {i + 1} {d} t{i + 1}" for i, d in enumerate(sc["tasks"])]
    lines += [f"dep {a} {b}" for a, b in sc["deps"]]
    lines += [f"room {i + 1} {s}" for i, s in enumerate(sc["rooms"])]
    lines += [f"workshop {i + 1} {t} {z} {s} {e}" for i, (t, z, s, e) in enumerate(sc["workshops"])]
    lines += ["notboth " + " ".join(map(str, r)) for r in sc["notboth"]]
    lines += [f"pin {a} {d}" for a, d in sc["pins"]]
    lines += [f"crews {sc['crews']}"]
    lines += [f"gig {i + 1} {d} {p}" for i, (d, p) in enumerate(sc["gigs"])]
    lines += [" ".join([k] + [str(v) for v in a]) for k, a in sc["calendar"]]
    with open(path, "w") as f:
        f.write("\n".join(lines) + "\n")


def sections(report):
    cur, out = None, {}
    for line in report.splitlines():
        if line.startswith("== "):
            cur = line[3:].split(":")[0]
            out[cur] = [line]
        else:
            out[cur].append(line)
    return out


def fail(msg, path):
    print("STRESS FAILED:", msg)
    print(open(path).read())
    sys.exit(1)


# ---------------------------------------------------------------- brute force, section by section

def check_tasks(sc, lines, path):
    n, dur = len(sc["tasks"]), [0] + sc["tasks"]
    edges = set(sc["deps"])
    reach = [[False] * (n + 1) for _ in range(n + 1)]
    for a, b in edges:
        reach[a][b] = True
    for k in range(1, n + 1):
        for i in range(1, n + 1):
            for j in range(1, n + 1):
                reach[i][j] = reach[i][j] or (reach[i][k] and reach[k][j])
    on_cycle = [v for v in range(1, n + 1) if reach[v][v]]
    if on_cycle:
        if not lines[1].startswith("cycle: "):
            fail("a cycle exists but was not reported", path)
        cyc = [int(x) for x in lines[1][7:].split(" -> ")]
        if cyc[0] != cyc[-1] or len(set(cyc[:-1])) != len(cyc) - 1 or any((a, b) not in edges for a, b in zip(cyc, cyc[1:])):
            fail("the reported cycle is not a cycle: " + lines[1], path)
        stuck = sum(1 for v in range(1, n + 1) if any(c == v or reach[c][v] for c in on_cycle))
        if lines[2] != f"stuck: {stuck} tasks can never start":
            fail(f"stuck count {lines[2]} != {stuck}", path)
        return
    done, order = set(), []
    while len(order) < n:                            # the smallest task whose rules are all met
        v = min(u for u in range(1, n + 1) if u not in done and all(a in done for a, b in edges if b == u))
        done.add(v)
        order.append(v)
    if lines[1] != "order: " + " ".join(map(str, order)):
        fail("order " + lines[1], path)
    es = [0] * (n + 1)
    for _ in range(n):
        for a, b in edges:
            es[b] = max(es[b], es[a] + dur[a])
    length = max(es[v] + dur[v] for v in range(1, n + 1))
    lf = [length] * (n + 1)
    for _ in range(n):
        for a, b in edges:
            lf[a] = min(lf[a], lf[b] - dur[b])
    head = lines[2].split(": ")
    if head[1] != f"{length} h":
        fail("critical length " + lines[2], path)
    chain = [int(x[1:]) for x in head[2].split()]
    if es[chain[0]] != 0 or es[chain[-1]] + dur[chain[-1]] != length or any(
            (a, b) not in edges or es[a] + dur[a] != es[b] for a, b in zip(chain, chain[1:])):
        fail("critical chain " + lines[2], path)
    for v in range(1, n + 1):
        f = lines[3 + v].split()
        want = [es[v], es[v] + dur[v], lf[v] - dur[v], lf[v] - dur[v] - es[v]]
        if [int(x) for x in f[2:]] != want:
            fail(f"times of task {v}: {lines[3 + v]} != {want}", path)
    memo = {}

    def rem(v):
        if v not in memo:
            memo[v] = dur[v] + max((rem(b) for a, b in edges if a == v), default=0)
        return memo[v]
    w = sc["workers"]
    busy_until, busy_task = [0] * (w + 1), [0] * (w + 1)
    started, finished, log, t = set(), set(), [[] for _ in range(w + 1)], 0
    while len(finished) < n:                         # hour by hour
        for k in range(1, w + 1):
            if busy_task[k] and busy_until[k] == t:
                finished.add(busy_task[k])
                busy_task[k] = 0
        for k in range(1, w + 1):
            if busy_task[k]:
                continue
            ready = [v for v in range(1, n + 1) if v not in started and all(a in finished for a, b in edges if b == v)]
            if not ready:
                break
            v = min(ready, key=lambda u: (-rem(u), u))
            started.add(v)
            busy_task[k], busy_until[k] = v, t + dur[v]
            log[k].append(f"{v}[{t}-{t + dur[v]}]")
        if len(finished) < n:
            t += 1
    if lines[4 + n] != f"{w} workers, longest remaining path first: finish at {t} h":
        fail(f"workers finish {lines[4 + n]} != {t}", path)
    for k in range(1, w + 1):
        if lines[4 + n + k] != f"  worker {k}:" + "".join(" " + x for x in log[k]):
            fail(f"worker {k} log: {lines[4 + n + k]}", path)


def solutions(sc):
    ws = sc["workshops"]
    n = len(ws)
    sols = []
    for days in itertools.product((1, 2), repeat=n):
        ok = all(not (ws[i][0] == ws[j][0] and ws[i][2] < ws[j][3] and ws[j][2] < ws[i][3] and days[i] == days[j])
                 for i in range(n) for j in range(i + 1, n))
        ok = ok and all(not (days[a - 1] == da and days[b - 1] == db) for a, da, b, db in sc["notboth"])
        ok = ok and all(days[a - 1] == d for a, d in sc["pins"])
        if ok:
            sols.append(days)
    return sols


def check_workshops(sc, lines, path):
    sols = solutions(sc)
    n = len(sc["workshops"])
    if not sols:
        if not lines[2].startswith("no plan: "):
            fail("no plan exists but one was printed", path)
        return None
    best = min(sols)
    if lines[2] != "plan:   " + " ".join(f"{i + 1}:{best[i]}" for i in range(n)):
        fail("plan " + lines[2], path)
    forced = []
    for i in range(n):
        seen = {s[i] for s in sols}
        forced.append(str(seen.pop()) if len(seen) == 1 else "-")
    if lines[3] != "forced: " + " ".join(f"{i + 1}:{forced[i]}" for i in range(n)):
        fail("forced " + lines[3], path)
    return best


def check_rooms(sc, day, rep, path):
    ws, seats = sc["workshops"], sc["rooms"]
    for d in (1, 2):
        lines = rep[f"rooms, day {d}"]
        todo = sorted((ws[i][2], i) for i in range(len(ws)) if day[i] == d)
        end = [-1] * len(seats)
        placed, away = [], []
        for s, i in todo:
            ok = [r for r in range(len(seats)) if end[r] <= s and seats[r] >= ws[i][1]]
            if not ok:
                away.append(i + 1)
                continue
            r = min(ok, key=lambda r: (seats[r], r))
            end[r] = ws[i][3]
            placed.append(f"{i + 1}->{r + 1}")
        peak = max((sum(1 for _, j in todo if ws[j][2] <= s < ws[j][3]) for s, _ in todo), default=0)
        want = [f"== rooms, day {d}: {len(todo)} workshops, at most {peak} at once",
                "placed: " + (" ".join(placed) if placed else "none"),
                "turned away: " + (" ".join(map(str, sorted(away))) if away else "none")]
        if lines != want:
            fail(f"rooms day {d}: {lines} != {want}", path)


def check_gigs(sc, lines, path):
    gigs, k = sc["gigs"], sc["crews"]
    best = 0
    for mask in range(1 << len(gigs)):
        ds = sorted(gigs[i][0] for i in range(len(gigs)) if mask >> i & 1)
        if all(j // k + 1 <= d for j, d in enumerate(ds)):
            best = max(best, sum(gigs[i][1] for i in range(len(gigs)) if mask >> i & 1))
    pay = int(lines[1].split()[1])
    days = [tuple(map(int, x.split("@"))) for x in lines[2].split()[1:]]
    per_day = {}
    for i, d in days:
        per_day[d] = per_day.get(d, 0) + 1
    if pay != best or sum(gigs[i - 1][1] for i, _ in days) != pay or any(
            not 1 <= d <= gigs[i - 1][0] for i, d in days) or any(c > k for c in per_day.values()) \
            or lines[1] != f"pay {pay} from {len(days)} gigs":
        fail(f"gigs: {lines[1:]} (best pay {best})", path)


def check_calendar(sc, lines, path):
    active, count, want = {}, 0, []                  # booking number -> (s, e)
    for kind, a in sc["calendar"]:
        if kind == "book":
            count += 1
            s, e = a
            hit = sorted((x, j) for j, (x, y) in active.items() if x < e and s < y)   # report the latest start
            if hit:
                want.append(f"book {s} {e}: refused, clashes with #{hit[-1][1]}")
            else:
                active[count] = (s, e)
                want.append(f"book {s} {e}: booking #{count}")
        elif kind == "cancel":
            j = a[0]
            if j in active:
                s, e = active.pop(j)
                want.append(f"cancel #{j}: freed {s} {e}")
            else:
                want.append(f"cancel #{j}: not active")
        elif kind == "free":
            t, length = a
            cands = sorted({t} | {y for x, y in active.values() if y > t})
            u = next(c for c in cands if all(not (x < c + length and c < y) for x, y in active.values()))
            want.append(f"free {t} {length}: from {u}")
        else:
            iv = sorted(active.values())
            blocks = sum(1 for i in range(len(iv)) if i == 0 or iv[i - 1][1] != iv[i][0])
            want.append(f"blocks: {blocks} from {len(iv)} bookings")
    if lines[1:] != want:
        fail(f"calendar: {lines[1:]} != {want}", path)


def main():
    cases, seed = int(sys.argv[1]), int(sys.argv[2])
    rnd = random.Random(seed)
    tmp = tempfile.mkdtemp()
    path = os.path.join(tmp, "scenario.txt")
    for c in range(cases):
        sc = gen(rnd)
        write(sc, path)
        outs = {lang: subprocess.run(cmd + [path], capture_output=True, text=True, check=True).stdout
                for lang, cmd in CMDS.items()}
        if len(set(outs.values())) != 1:
            fail("the three languages differ:\n" + "\n".join(f"--- {k}\n{v}" for k, v in outs.items()), path)
        rep = sections(outs["cpp"])
        check_tasks(sc, rep["tasks"], path)
        day = check_workshops(sc, rep["workshops"], path)
        if day:
            check_rooms(sc, day, rep, path)
        check_gigs(sc, rep["gigs"], path)
        check_calendar(sc, rep["main hall calendar"], path)
    print(f"stress: {cases} random scenarios (seed {seed}): three languages identical, every section matches brute force")


main()

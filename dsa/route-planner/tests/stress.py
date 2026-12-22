"""Seeded differential and brute-force test of the three planners.

usage: python3 tests/stress.py [CASES] [SEED]

Each case is a random small map with random commands. The test checks that
  1. the C++, Java and Python planners print exactly the same lines, and
  2. every answer agrees with a slow, obviously correct method:
     Floyd-Warshall for route times, closures and truck routes, a max-min Floyd
     for the tallest load, reachability for components, and Prim in O(n^2) for the cable plan.
"""
import random
import subprocess
import sys
import tempfile
import os

PLANNERS = [["cpp/planner"], ["java", "-cp", "java/out", "Planner"], ["python3", "python/planner.py"]]
INF = float("inf")
SPEEDS = [20, 30, 40, 50, 60, 80, 90, 100, 120]     # every one divides 3600


def ceil_dist(ax, ay, bx, by):
    d = (ax - bx) ** 2 + (ay - by) ** 2
    r = int(d ** 0.5)
    while r * r > d:
        r -= 1
    while r * r < d:
        r += 1
    return r


def random_map(rnd):
    n = rnd.randint(1, 12)
    pts = [(rnd.randint(-500, 500), rnd.randint(-500, 500)) for _ in range(n)]
    pairs = [(a, b) for a in range(1, n + 1) for b in range(a + 1, n + 1)]
    rnd.shuffle(pairs)
    roads = []
    for a, b in pairs[:rnd.randint(0, len(pairs))]:
        if rnd.random() < 0.5:
            a, b = b, a
        base = ceil_dist(*pts[a - 1], *pts[b - 1])
        roads.append((a, b, max(1, base + rnd.choice([0, 0, rnd.randint(0, 300)])),
                      rnd.choice(SPEEDS), rnd.choice([350, 380, 400, 420, 450])))
    return n, pts, roads


def floyd(n, roads, keep):
    d = [[INF] * (n + 1) for _ in range(n + 1)]
    for v in range(n + 1):
        d[v][v] = 0
    for i, (a, b, length, speed, clear) in enumerate(roads):
        if keep(i, clear):
            t = length * 3600 // speed
            d[a][b] = min(d[a][b], t)
            d[b][a] = min(d[b][a], t)
    for k in range(1, n + 1):
        for i in range(1, n + 1):
            for j in range(1, n + 1):
                if d[i][k] + d[k][j] < d[i][j]:
                    d[i][j] = d[i][k] + d[k][j]
    return d


def brute(n, roads, cmd):
    w = cmd.split()
    a = [int(t) for t in w[1:]]
    if w[0] == "components":
        d = floyd(n, roads, lambda i, c: True)
        seen, sizes = set(), []
        for v in range(1, n + 1):
            if v not in seen:
                group = [u for u in range(1, n + 1) if d[v][u] < INF]
                seen.update(group)
                sizes.append(len(group))
        sizes.sort(reverse=True)
        return [f"components {len(sizes)}: " + " ".join(map(str, sizes))]
    if w[0] == "route":
        s, t = a
        d = floyd(n, roads, lambda i, c: True)[s][t]
        return None if d == INF else d                  # the time only; checked separately
    if w[0] == "avoid":
        s, t, x, y = a
        idx = [i for i, r in enumerate(roads) if {r[0], r[1]} == {x, y}]
        if not idx:
            return "no such road"
        d = floyd(n, roads, lambda i, c: i != idx[0])[s][t]
        return None if d == INF else d
    if w[0] == "truck":
        s, t, h = a
        d = floyd(n, roads, lambda i, c: c >= h)[s][t]
        return None if d == INF else d
    if w[0] == "tallest":
        s, t = a
        if s == t:
            return "unlimited"
        b = [[-1] * (n + 1) for _ in range(n + 1)]
        for x, y, _, _, c in roads:
            b[x][y] = b[y][x] = max(b[x][y], c)
        for k in range(1, n + 1):
            for i in range(1, n + 1):
                for j in range(1, n + 1):
                    b[i][j] = max(b[i][j], min(b[i][k], b[k][j]))
        return "no route" if b[s][t] < 0 else f"{b[s][t]} cm"
    if w[0] == "cable":
        best = [[INF] * (n + 1) for _ in range(n + 1)]
        for x, y, length, _, _ in roads:
            best[x][y] = best[y][x] = min(best[x][y], length)
        done, used, total = [False] * (n + 1), 0, 0
        for s in range(1, n + 1):                       # Prim, once per component
            if done[s]:
                continue
            key = [INF] * (n + 1)
            key[s] = 0
            while True:
                u = min((v for v in range(1, n + 1) if not done[v] and key[v] < INF), key=lambda v: key[v],
                        default=None)
                if u is None:
                    break
                done[u] = True
                if u != s:
                    used += 1
                    total += key[u]
                for v in range(1, n + 1):
                    if not done[v] and best[u][v] < key[v]:
                        key[v] = best[u][v]
        return [f"cable: {used} roads, {total} m"]
    return None


def check_path(roads, line, s, t, time_ms, keep=lambda i, c: True):
    nodes = [int(v) for v in line.split("path ")[1].split()]
    assert nodes[0] == s and nodes[-1] == t, line
    total = 0
    for a, b in zip(nodes, nodes[1:]):
        options = [r[2] * 3600 // r[3] for i, r in enumerate(roads) if {r[0], r[1]} == {a, b} and keep(i, r[4])]
        assert options, f"no road {a}-{b} in {line}"
        total += min(options)
    assert total == time_ms, f"path time {total} != {time_ms}"


def main():
    cases = int(sys.argv[1]) if len(sys.argv) > 1 else 60
    rnd = random.Random(int(sys.argv[2]) if len(sys.argv) > 2 else 2026)
    tmp = tempfile.mkdtemp()
    checks = 0
    for case in range(cases):
        n, pts, roads = random_map(rnd)
        cmds = ["components", "cable"]
        for _ in range(6):
            s, t = rnd.randint(1, n), rnd.randint(1, n)
            kind = rnd.choice(["route", "avoid", "tallest", "truck"])
            if kind == "avoid" and roads:
                r = rnd.choice(roads)
                cmds.append(f"avoid {s} {t} {r[0]} {r[1]}")
            elif kind == "truck":
                cmds.append(f"truck {s} {t} {rnd.choice([340, 380, 400, 430, 460])}")
            elif kind == "tallest":
                cmds.append(f"tallest {s} {t}")
            else:
                cmds.append(f"route {s} {t}")
        map_file, cmd_file = os.path.join(tmp, "m.map"), os.path.join(tmp, "c.cmd")
        with open(map_file, "w") as f:
            f.write(f"{n} {len(roads)}\n" + "".join(f"{x} {y}\n" for x, y in pts)
                    + "".join(" ".join(map(str, r)) + "\n" for r in roads))
        with open(cmd_file, "w") as f:
            f.write("\n".join(cmds) + "\n")
        outs = [subprocess.run(p + [map_file, cmd_file], capture_output=True, text=True, check=True).stdout
                for p in PLANNERS]
        assert outs[0] == outs[1] == outs[2], f"case {case}: languages differ\n" + "\n----\n".join(outs)
        lines = outs[0].splitlines()[1:]
        pos = 0
        for cmd in cmds:
            w = cmd.split()
            expect = brute(n, roads, cmd)
            line = lines[pos]
            pos += 1
            if w[0] in ("components", "cable"):
                assert [line] == expect, f"case {case}: {cmd}: {line} != {expect}"
            elif w[0] == "tallest":
                assert line.endswith(": " + expect), f"case {case}: {cmd}: {line} != {expect}"
            elif w[0] == "route":
                s, t = int(w[1]), int(w[2])
                if expect is None:
                    assert "unreachable" in line, f"case {case}: {cmd}: {line}"
                else:
                    assert f"time {expect} ms (dijkstra {expect} ms)" in line, f"case {case}: {cmd}: {line}"
                    pos += 1                                   # the expansion line
                    check_path(roads, lines[pos], s, t, expect)
                    pos += 1
            elif w[0] == "avoid":
                if expect == "no such road":
                    assert line.endswith("no such road"), line
                elif expect is None:
                    assert "unreachable" in line, f"case {case}: {cmd}: {line}"
                else:
                    assert f" time {expect} ms " in line, f"case {case}: {cmd}: {line}"
            elif w[0] == "truck":
                s, t, h = int(w[1]), int(w[2]), int(w[3])
                if expect is None:
                    assert line.endswith("no route"), f"case {case}: {cmd}: {line}"
                else:
                    assert f"time {expect} ms" in line, f"case {case}: {cmd}: {line}"
                    check_path(roads, line, s, t, expect, keep=lambda i, c: c >= h)
            checks += 1
    print(f"stress: {cases} random maps, {checks} answers checked against brute force, "
          f"C++ = Java = Python on every line")


if __name__ == "__main__":
    main()

"""Route planner: one map, many questions, one tool each.

usage: python3 planner.py MAP_FILE COMMAND_FILE

Commands (one per line):
    components          connected components and their sizes
    route s t           fastest route: Dijkstra and A*, with expansion counts and the path
    avoid s t a b       fastest route from s to t with the road a-b closed (A*)
    tallest s t         the tallest load that can travel from s to t (bottleneck route)
    truck s t h         fastest route for a load h centimetres tall
    cable               cable plan: minimum spanning forest by road length
    memory              bytes held by the flat adjacency arrays
    bench q seed        q random queries with both searches; the 'time:' line varies
"""
import heapq
import math
import sys
import time

INF = float("inf")


class Lcg:
    def __init__(self, seed):
        self.s = seed & ((1 << 64) - 1)

    def next(self, k):
        self.s = (self.s * 6364136223846793005 + 1442695040888963407) & ((1 << 64) - 1)
        return (self.s >> 33) % k


class RoadMap:
    def __init__(self, text):
        data = text.split()
        n, m = int(data[0]), int(data[1])
        self.n, self.m = n, m
        self.x = [0] * (n + 1)
        self.y = [0] * (n + 1)
        p = 2
        for v in range(1, n + 1):
            self.x[v], self.y[v] = int(data[p]), int(data[p + 1])
            p += 2
        self.roads = []                               # (u, v, length, speed, clearance)
        for _ in range(m):
            self.roads.append(tuple(int(t) for t in data[p:p + 5]))
            p += 5
        self.top_speed = max((r[3] for r in self.roads), default=1)
        # flat adjacency (CSR): the roads of town v are slots start[v] .. start[v+1]-1
        deg = [0] * (n + 2)
        for u, v, *_ in self.roads:
            deg[u] += 1
            deg[v] += 1
        self.start = [0] * (n + 2)
        for v in range(1, n + 1):
            self.start[v + 1] = self.start[v] + deg[v]
        fill = self.start[:]
        self.to = [0] * (2 * m)
        self.ms = [0] * (2 * m)                       # driving time in milliseconds
        self.rid = [0] * (2 * m)                      # road index, for closures and filters
        for i, (u, v, length, speed, _) in enumerate(self.roads):
            t = length * (3600 // speed)
            for a, b in ((u, v), (v, u)):
                self.to[fill[a]], self.ms[fill[a]], self.rid[fill[a]] = b, t, i
                fill[a] += 1

    # ---- components -------------------------------------------------------------
    def components(self):
        comp = [0] * (self.n + 1)
        sizes = []
        for s in range(1, self.n + 1):
            if comp[s]:
                continue
            comp[s] = len(sizes) + 1
            stack, size = [s], 0
            while stack:
                u = stack.pop()
                size += 1
                for k in range(self.start[u], self.start[u + 1]):
                    v = self.to[k]
                    if not comp[v]:
                        comp[v] = comp[s]
                        stack.append(v)
            sizes.append(size)
        return comp, sizes

    # ---- Dijkstra and A* ---------------------------------------------------------
    def heuristic(self, t):
        """h(v) = floor(straight-line metres * 3600 / top speed): never above the true time."""
        k = 3600 // self.top_speed
        tx, ty = self.x[t], self.y[t]

        def h(v):
            return math.isqrt(((self.x[v] - tx) ** 2 + (self.y[v] - ty) ** 2) * k * k)
        return h

    def search(self, s, t, use_h, closed=-1, min_clear=0):
        """Returns (time or -1, expanded, parent). Key: Dijkstra (g, town); A* (g + h, h, town)."""
        h = self.heuristic(t) if use_h else (lambda v: 0)
        g = [INF] * (self.n + 1)
        parent = [0] * (self.n + 1)
        done = [False] * (self.n + 1)
        g[s] = 0
        hs = h(s)
        heap = [(hs, hs, s)]
        expanded = 0
        roads = self.roads
        while heap:
            _, _, u = heapq.heappop(heap)
            if done[u]:
                continue                              # stale entry
            done[u] = True
            expanded += 1
            if u == t:
                return g[t], expanded, parent
            gu = g[u]
            for k in range(self.start[u], self.start[u + 1]):
                r = self.rid[k]
                if r == closed or roads[r][4] < min_clear:
                    continue
                v = self.to[k]
                nd = gu + self.ms[k]
                if nd < g[v]:
                    g[v] = nd
                    parent[v] = u
                    hv = h(v)
                    heapq.heappush(heap, (nd + hv, hv, v))
        return -1, expanded, parent

    @staticmethod
    def path(parent, s, t):
        out = [t]
        while out[-1] != s:
            out.append(parent[out[-1]])
        return out[::-1]

    def road_index(self, a, b):
        for k in range(self.start[a], self.start[a + 1]):
            if self.to[k] == b:
                return self.rid[k]
        return -1

    # ---- bottleneck and cable plan (both by Kruskal) -------------------------------
    def kruskal(self, order):
        parent = list(range(self.n + 1))

        def find(v):
            while parent[v] != v:
                parent[v] = parent[parent[v]]         # path halving
                v = parent[v]
            return v
        for i in order:
            a, b = find(self.roads[i][0]), find(self.roads[i][1])
            if a != b:
                parent[a] = b
                yield i, find

    def tallest(self, s, t):
        """Add roads from the highest clearance down; the road that joins s and t is the bottleneck."""
        if s == t:
            return "unlimited"
        order = sorted(range(self.m), key=lambda i: -self.roads[i][4])
        for i, find in self.kruskal(order):
            if find(s) == find(t):
                return f"{self.roads[i][4]} cm"
        return "no route"

    def cable(self):
        order = sorted(range(self.m), key=lambda i: (self.roads[i][2], i))
        used = total = 0
        for i, _ in self.kruskal(order):
            used += 1
            total += self.roads[i][2]
        return used, total


def run(road_map, commands, out):
    for line in commands:
        w = line.split()
        if not w:
            continue
        cmd, a = w[0], [int(t) for t in w[1:]]
        if cmd == "components":
            _, sizes = road_map.components()
            sizes.sort(reverse=True)
            out.append(f"components {len(sizes)}: " + " ".join(map(str, sizes)))
        elif cmd == "route":
            s, t = a
            dt, de, _ = road_map.search(s, t, False)
            at, ae, parent = road_map.search(s, t, True)
            if at < 0:
                out.append(f"route {s} -> {t}: unreachable (dijkstra expanded {de}, a-star expanded {ae})")
                continue
            out.append(f"route {s} -> {t}: time {at} ms (dijkstra {dt} ms)")
            out.append(f"  expanded: dijkstra {de}, a-star {ae}")
            out.append("  path " + " ".join(map(str, RoadMap.path(parent, s, t))))
        elif cmd == "avoid":
            s, t, x, y = a
            r = road_map.road_index(x, y)
            base = road_map.search(s, t, True)[0]
            at, ae, _ = road_map.search(s, t, True, closed=r)
            if r < 0:
                out.append(f"avoid {x}-{y}: no such road")
            elif at < 0:
                out.append(f"avoid {x}-{y}: {s} -> {t} unreachable (a-star expanded {ae})")
            else:
                out.append(f"avoid {x}-{y}: {s} -> {t} time {at} ms (+{at - base}), a-star expanded {ae}")
        elif cmd == "tallest":
            s, t = a
            out.append(f"tallest load {s} -> {t}: {road_map.tallest(s, t)}")
        elif cmd == "truck":
            s, t, h = a
            at, ae, parent = road_map.search(s, t, True, min_clear=h)
            if at < 0:
                out.append(f"truck {h} cm {s} -> {t}: no route")
            else:
                out.append(f"truck {h} cm {s} -> {t}: time {at} ms, path " +
                           " ".join(map(str, RoadMap.path(parent, s, t))))
        elif cmd == "cable":
            used, total = road_map.cable()
            out.append(f"cable: {used} roads, {total} m")
        elif cmd == "memory":
            n, m = road_map.n, road_map.m
            out.append(f"memory: start {4 * (n + 2)} B, to+ms+rid {16 * 2 * m} B, "
                       f"coordinates {2 * 8 * (n + 1)} B")
        elif cmd == "bench":
            q, seed = a
            rnd = Lcg(seed)
            pairs = [(1 + rnd.next(road_map.n), 1 + rnd.next(road_map.n)) for _ in range(q)]
            totals = []
            for use_h in (False, True):
                t0 = time.perf_counter()
                exp = 0
                times = []
                for s, t in pairs:
                    tm, e, _ = road_map.search(s, t, use_h)
                    exp += e
                    times.append(tm)
                totals.append((exp, times, time.perf_counter() - t0))
            same = "yes" if totals[0][1] == totals[1][1] else "NO"
            out.append(f"bench {q} queries: expanded dijkstra {totals[0][0]}, a-star {totals[1][0]}, same times {same}")
            out.append(f"time: dijkstra {totals[0][2] * 1000:.0f} ms, a-star {totals[1][2] * 1000:.0f} ms")
        else:
            out.append(f"unknown command {cmd}")


def main():
    with open(sys.argv[1]) as f:
        road_map = RoadMap(f.read())
    with open(sys.argv[2]) as f:
        commands = f.read().splitlines()
    out = [f"map: {road_map.n} towns, {road_map.m} roads, top speed {road_map.top_speed} km/h"]
    run(road_map, commands, out)
    sys.stdout.write("\n".join(out) + "\n")


if __name__ == "__main__":
    main()

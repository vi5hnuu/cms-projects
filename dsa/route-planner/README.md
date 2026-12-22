# route-planner: one map, many questions

A small route planner written three times, in C++, Java and Python, with the same behaviour in every language. It loads a generated town map with road lengths, speed limits and bridge clearances, and answers the questions a delivery company would ask: is everything connected, what is the fastest route, what if a road closes, how tall can a truck be, and how much cable links every junction. It belongs to the DSA course's second capstone.

What it demonstrates:

- **A seeded map generator** (`data/gen_map.py`): a grid-like town with jittered junctions, missing streets, 30 and 50 km/h streets, a highway row and column at 100 km/h, and an island village that is not linked yet. The generator is a 64-bit linear congruential generator, so the course article's programs rebuild exactly the same map in all three languages.
- **Exact integer units**: a road of `L` metres at `v` km/h takes `L * 3600 / v` milliseconds, and every speed divides 3600, so every time and every sum is an exact integer.
- **One flat adjacency for every tool** (CSR: `start`, `to`, `ms`, `rid`): the road index on each entry lets a search skip a closed road or a road that is too low, without building another graph.
- **Components** with an iterative search.
- **Dijkstra and A\*** with expansion counts under one fixed key order, `(g + h, h, town)`, so all three languages expand the same towns. The heuristic is the straight-line distance divided by the map's top speed, rounded down, computed with an exact integer square root.
- **Closures and truck limits** by filtering entries during the search.
- **The tallest load** between two junctions (a bottleneck route) and **the cable plan** (a minimum spanning forest by length), both with Kruskal and union-find.
- **A benchmark** that answers the same random queries with both searches and reports expansions (exact) and wall time (varies).

## Course articles

- [Capstone 2: A Route Planner on a Real-Style Map](/dsa/dsa-capstone-route-planner): the walkthrough of this project.

Each part has its own lesson:

| Part | Code | Article |
|---|---|---|
| Map format, flat adjacency arrays | `RoadMap` constructor | [Storing graphs](/dsa/dsa-graph-representations) |
| Components | `components` | [Connected components](/dsa/dsa-connected-components) |
| Dijkstra, parent pointers | `search(use_h = false)`, `path` | [Dijkstra](/dsa/dsa-dijkstra) |
| A\*, admissible and consistent guesses | `search(use_h = true)`, `heuristic` | [A\* search](/dsa/dsa-a-star-search) |
| Straight-line distance with integers | `heuristic`, `isqrt` | [Vectors and distances](/dsa/dsa-vectors-and-cross-product) |
| Closed roads, truck filters | `search(closed, min_clear)` | [Dijkstra on modified graphs](/dsa/dsa-dijkstra-variants) |
| Tallest load (bottleneck route) | `tallest` | [MST variants](/dsa/dsa-mst-variants) |
| Cable plan (minimum spanning forest) | `cable`, `kruskal` | [Kruskal](/dsa/dsa-kruskal) |
| Memory and timing | `memory`, `bench` | [Performance engineering](/dsa/dsa-performance-engineering) |

## Layout

```
cpp/planner.cpp         the planner in C++20
java/Planner.java       the planner in Java 21
python/planner.py       the planner in Python 3 (its docstring lists the commands)
data/gen_map.py         the seeded map generator
data/town.map           6 x 8 town, seed 2026 (50 junctions, 71 roads)    data/town.cmd  its questions
data/city.map           200 x 200 city, seed 7 (40,002 junctions, 70,201 roads)   data/city.cmd
tests/expected/*.out    the expected answers (every line except 'time:' lines)
tests/stress.py         random small maps: the three languages must agree, and every answer is checked by brute force
tests/run_all.sh        runs everything
Dockerfile              one image with g++, a JDK 21 and Python 3
```

## Run it

Requires only Docker.

```bash
cd dsa/route-planner
docker build -t route-planner .
docker run --rm route-planner                              # golden files in 3 languages + 60 stress maps
docker run --rm -e STRESS_CASES=300 route-planner           # more stress maps (STRESS_SEED changes the seed)
```

`tests/run_all.sh` compares each language's output with `tests/expected/` (ignoring the `time:` lines), then runs the stress test. The stress test generates random maps of up to 12 junctions, runs the three planners, requires identical output, and checks every answer against a slow method: Floyd-Warshall for route times, closures and truck routes (and that each printed path really has that time), a max-min Floyd for the tallest load, reachability for components, and Prim in O(n^2) per component for the cable plan.

The run ends with `ALL CHECKS PASSED` only when every golden file matches in every language and the stress test passes; otherwise it ends with `SOME CHECKS FAILED` and a non-zero exit code. A passing run ends like this (the `time:` figures vary):

```text
golden city: python OK  time: dijkstra 1118 ms, a-star 1038 ms
stress: 60 random maps, 480 answers checked against brute force, C++ = Java = Python on every line
ALL CHECKS PASSED
```

To run one language by hand inside the image:

```bash
docker run --rm -it route-planner sh
cpp/planner data/town.map data/town.cmd
java -cp java/out Planner data/town.map data/town.cmd
python3 python/planner.py data/town.map data/town.cmd
python3 data/gen_map.py 30 30 1 > /tmp/my.map             # a map of your own
```

### Commands

| Command | Answer |
|---|---|
| `components` | number of components and their sizes |
| `route s t` | fastest time, expansions of Dijkstra and A\*, the route |
| `avoid s t a b` | fastest time from `s` to `t` with road `a-b` closed, and A\*'s expansions |
| `tallest s t` | the tallest load that can travel from `s` to `t` |
| `truck s t h` | fastest route for a load `h` centimetres tall |
| `cable` | roads and metres of the minimum spanning forest by length |
| `memory` | bytes of the flat arrays (C++ layout) |
| `bench q seed` | `q` random queries with both searches; expansions and wall time |

## What to look for

The town (`data/town.cmd`), identical in all three languages:

```text
map: 50 towns, 71 roads, top speed 100 km/h
components 3: 47 2 1
route 17 -> 24: time 164412 ms (dijkstra 164412 ms)
  expanded: dijkstra 38, a-star 16
  path 17 25 26 27 28 29 30 31 32 24
route 1 -> 48: time 319416 ms (dijkstra 319416 ms)
  expanded: dijkstra 44, a-star 36
  path 1 2 3 11 19 27 28 29 30 31 32 40 48
route 1 -> 49: unreachable (dijkstra expanded 47, a-star expanded 47)
avoid 28-29: 17 -> 24 time 217296 ms (+52884), a-star expanded 33
tallest load 17 -> 24: 370 cm
truck 370 cm 17 -> 24: time 179964 ms, path 17 25 26 27 28 29 30 31 23 24
truck 380 cm 17 -> 24: no route
cable: 47 roads, 18439 m
memory: start 208 B, to+ms+rid 2272 B, coordinates 816 B
```

- **Components**: junction 4 lost all four streets to the generator's one-in-eight rule, and the island village (49, 50) has no bridge. A query into another component is answered only after the search has expanded the whole start component (47 towns), so a real planner checks the labels first.
- **A\* against Dijkstra**: 16 against 38 expansions for the same time. The guess divides by 100 km/h, the highway speed, because no route may beat it; on 50 and 30 km/h streets that makes it weak, so the gain is smaller on the `1 -> 48` query (36 against 44).
- **Closures and trucks** reuse the same search with a filter. The truck answer agrees with the bottleneck: 370 cm fits, 380 cm does not.
- **Cable**: 47 roads = 50 junctions minus 3 components.

The city (`data/city.cmd`) adds a benchmark of 40 random queries:

```text
bench 40 queries: expanded dijkstra 737623, a-star 407501, same times yes
```

A\* expands about 55% of what Dijkstra expands. Wall times vary; in one run (busy machine), C++ took about 70 ms against 40 ms, Java about 110 against 60, and Python about 710 against 650. In Python every guess is an interpreted integer square root, so saving 45% of the expansions saved only about 9% of the time. An earlier C++ version started its integer square root from `sqrtl`; on arm64, where `long double` is a 128-bit type without hardware support, that made A\* slower than Dijkstra (about 240 ms against 70). Starting from the `double` square root and correcting it gives the same exact result.

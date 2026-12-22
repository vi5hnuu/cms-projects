# container-library: five containers built from scratch

A small container library written three times, in C++, Java and Python, with the same behaviour in every language. Every container is checked against the language's own library by a seeded differential test. It belongs to the DSA course's first capstone.

What it demonstrates:

- **A dynamic array** that doubles when full and halves when a quarter full, and counts every element it copies to a new block.
- **A hash map** with separate chaining, a power-of-two number of buckets and doubling past load factor 3/4. Hash codes are mixed first (murmur3's finalizer), so keys that differ only in their high bits don't all land in one bucket.
- **A binary heap** under any comparator, stored in the library's own dynamic array.
- **An ordered map built on a treap**: a search tree on keys and a heap on random priorities, with subtree sizes, so it answers `floor`, `ceiling` and k-th key in expected O(log n).
- **Union-find** with union by size, path halving and a running count of groups.
- **Differential testing**: one seeded generator (splitmix64, written out in all three languages) drives the same random operations into your container and into the built-in one, and every answer is compared. Since the generator is the same everywhere, all three languages print exactly the same report, the treap's height included.

## Course articles

- [Capstone 1: Build Your Own Container Library](/dsa/dsa-capstone-container-library): the walkthrough of this project.

Each container has its own lesson:

| Container | Code | Article |
|---|---|---|
| Dynamic array, doubling and quarter-full shrinking | `DynArray` | [Dynamic arrays](/dsa/dsa-dynamic-arrays), [Amortized analysis](/dsa/dsa-amortized-analysis) |
| Hash map, chaining, resizing, mixing | `HashMap` | [Hash tables with chaining](/dsa/dsa-hash-tables-chaining), [Hash functions](/dsa/dsa-hash-functions), [Implementing a hash table](/dsa/dsa-implementing-a-hash-table) |
| Binary heap with a comparator | `BinaryHeap` | [Binary heaps](/dsa/dsa-binary-heaps), [Heap operations](/dsa/dsa-heap-operations), [Priority queues](/dsa/dsa-priority-queues) |
| Treap ordered map, floor, ceiling, k-th | `TreapMap` | [Treaps](/dsa/dsa-treaps), [Ordered maps in practice](/dsa/dsa-ordered-maps-in-practice) |
| Union-find | `UnionFind` | [Union-find basics](/dsa/dsa-union-find-basics), [Union-find optimized](/dsa/dsa-union-find-optimized) |
| Combining containers | demo, tests | [Design-a-structure questions](/dsa/dsa-design-a-structure-problems) |

## Layout

```
cpp/containers.hpp      the library (templates)          cpp/demo.cpp, cpp/difftest.cpp
java/lib/*.java         the library (generics, package lib)   java/Demo.java, java/DiffTest.java
python/containers.py    the library                      python/demo.py, python/difftest.py
data/commands.txt       a command script that uses every container
run-all.sh              builds everything, runs demo and tests in all three languages, compares outputs
Dockerfile              one image with g++ (C++20), a JDK and Python 3.12
```

## Run it

Requires only Docker.

```bash
cd dsa/container-library
docker build -t container-library .
docker run --rm container-library                      # demo + tests for seeds 2026, 1, 777 + planted-bug check
docker run --rm container-library sh run-all.sh 42 5   # other seeds
```

`run-all.sh` stops with an error if any container disagrees with its built-in, if the three languages print different output, or if the planted bug goes unnoticed. It ends with `ALL CHECKS PASSED`.

To run one language by hand inside the image:

```bash
docker run --rm -it container-library sh
g++ -std=c++20 -O2 -o /tmp/difftest cpp/difftest.cpp && /tmp/difftest 2026
javac -d /tmp/classes java/lib/*.java java/*.java && java -cp /tmp/classes DiffTest 2026
python3 python/difftest.py 2026
python3 python/demo.py < data/commands.txt
```

## What to look for

The differential test, seed 2026 (identical in all three languages):

```text
seed 2026
DynArray   ops 200000  checks 289478  mismatches 0  size 216  capacity 512  copies 49106
HashMap    ops 200000  checks 319918  mismatches 0  size 5256  buckets 8192  resizes 10
BinaryHeap ops 200000  checks 300137  mismatches 0  pops 60228  size 39631
TreapMap   ops  50000  checks  87526  mismatches 0  size 2873  height 31
UnionFind  ops  60000  checks  60000  mismatches 0  groups 5803
all 5 containers agree with the built-ins
```

- **DynArray**: the test alternates growing and shrinking phases of 25,000 operations, so both resizing rules run. 49,106 copies over 200,000 operations is well under one copy per operation, as the amortized argument predicts.
- **HashMap**: one key in four is a multiple of 2^20. Without the mixing step, those keys would all fall into bucket 0 of any table with at most 2^20 buckets. 5,256 keys in 8,192 buckets is a load factor of about 0.64, under the 3/4 limit.
- **TreapMap**: 2,873 keys in a tree of height 31. A perfectly balanced tree would need 12 levels; a random treap's expected depth is about 2 ln n, roughly 16 for this n, and the tallest path is longer than the average one.
- **The oracles**: C++ `std::map` and Java `TreeMap` have no k-th key operation, so the test walks an iterator i steps. Python has no ordered map at all, so its oracle is a sorted list kept with `bisect` plus a dict. No standard library has union-find, so its oracle is the slow, obviously correct one: a label per element, relabelling the smaller group on every union.

**A planted bug.** `--break-heap` makes the heap's sift-down look only at the left child, a classic slip. The test catches it at operation 17:

```text
BinaryHeap ops 200000  checks 300137  mismatches 70762  pops 60228  size 39631
  first mismatch at op 17
```

## Complexity, compared with the built-ins

| Container | Operation | This library | C++ | Java | Python |
|---|---|---|---|---|---|
| DynArray | push / pop at the end | O(1) amortized | `vector` O(1) amortized | `ArrayList` O(1) amortized | `list` O(1) amortized |
| DynArray | get / set by index | O(1) | O(1) | O(1) | O(1) |
| HashMap | put / get / remove | O(1) expected, O(n) worst | `unordered_map` same | `HashMap` same (a long bucket can become a tree) | `dict` same |
| BinaryHeap | push / pop | O(log n) | `priority_queue` O(log n) | `PriorityQueue` O(log n) | `heapq` O(log n) |
| BinaryHeap | peek | O(1) | O(1) | O(1) | O(1) |
| TreapMap | put / get / remove / floor / ceiling | O(log n) expected | `map` O(log n) worst (red-black tree) | `TreeMap` O(log n) worst (red-black tree) | none in the standard library |
| TreapMap | k-th key | O(log n) expected | none (O(k) iterator walk) | none (O(k) iterator walk) | none |
| UnionFind | union / find | nearly O(1) amortized | none | none | none |

The built-ins differ in growth details: libstdc++'s `vector` doubles, OpenJDK's `ArrayList` grows by half, CPython's `list` by about one eighth. `unordered_map` starts with a maximum load factor of 1.0, Java's `HashMap` with 0.75. C++'s `priority_queue` puts the **largest** element on top, while Java's `PriorityQueue` and Python's `heapq` put the smallest there.

## Generics or fixed types

- **C++** uses templates: `HashMap<K, V, Hash>` compiles separately for every key type, with no boxing and no runtime cost. The treap and the heap need only `<` (or a comparator type).
- **Java** uses generics. Elements must be objects, so `DynArray<Long>` stores references to boxed `Long`s, and Java cannot create an array of a generic type (`new Node<K, V>[m]` doesn't compile; the code creates a raw array and casts, under `@SuppressWarnings`). `UnionFind` stores plain `int[]` instead: its elements are always small integers, and avoiding boxing keeps it fast.
- **Python** is dynamically typed: any hashable key works in `HashMap`, any comparable key in `TreapMap`. Types are checked only when an operation runs.

## Simplified compared with production

- **No iterators and no copy support.** The C++ classes forbid copying instead of implementing deep copies.
- **No allocator or exception-safety guarantees.** `DynArray` in C++ needs a default-constructible `T` and moves elements one by one; `std::vector` constructs elements in raw memory and offers strong exception guarantees.
- **No protection against crafted keys.** The mix function is fixed, so someone who knows it can still build colliding keys. Production tables use a random seed (Python salts string hashes) or turn long buckets into trees (Java).
- **Recursion in the treap.** `split`, `merge` and `remove` recurse to the depth of the tree, which is fine for random priorities (expected O(log n)) but would not be with priorities an attacker chooses.

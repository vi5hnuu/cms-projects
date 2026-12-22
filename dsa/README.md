# DSA Course: Projects

Complete, working projects from the capstone part of the DSA course. Each one combines many lessons into one program, written in C++, Java and Python with the same behaviour and the same sample data. Each project folder has:

- `README.md`: what the project demonstrates, which course articles it belongs to, how to run it and what to look for.
- `cpp/`, `java/`, `python/`: one implementation per language, standard library only.
- `data/`: sample input shared by the three languages.
- A `Dockerfile` and a seeded test suite: everything builds and runs in Docker, and the three languages must print identical results. The default run (`docker run --rm <project>`) ends with `ALL CHECKS PASSED` when every check passes.

## Projects

- [`container-library/`](container-library/): a dynamic array, a hash map, a binary heap, a treap-based ordered map and union-find, each checked against the language's built-in containers by a randomized differential test.
- [`route-planner/`](route-planner/): a seeded town map with lengths, speeds and clearances; components, Dijkstra and A* with expansion counts, closed roads, truck routes, a bottleneck query and a cable plan, checked against brute force on random maps.
- [`text-search/`](text-search/): thirty original documents and an inverted index with positions; AND/OR and phrase queries by merging posting lists, trie autocomplete, BM25 top-k with a heap, "did you mean" by edit distance on the trie, near-duplicate groups from rolling-hash shingles, and appends, checked against a brute-force scan on random corpora.
- [`scheduler/`](scheduler/): a festival scenario: task order with cycle reports, the critical path, workers by longest remaining path, workshop days by 2-SAT, rooms by best fit, paid gigs by deadline with union-find, and a booking calendar on an ordered map, checked against brute force on random scenarios.

## Requirements

- Docker (Docker Desktop or Docker Engine).

## Running a project

```bash
cd dsa/<project>
docker build -t <project> .
docker run --rm <project>
```

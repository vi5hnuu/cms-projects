# text-search: a small text search engine

A search engine for a few dozen short documents, written three times (C++, Java, Python) with the same behaviour and byte-identical output. It puts several course techniques to work on one shared index:

- **Tokenising**: lower-case runs of ASCII letters and digits; everything else separates words.
- **An inverted index**: a hash map from each word to its posting list, one entry per document holding the word's positions, sorted by document number.
- **AND and OR queries** by merging sorted posting lists with two pointers (AND starts from the shortest list).
- **Phrase queries** by intersecting posting lists and then checking that positions follow each other.
- **Prefix autocomplete** with a trie over the vocabulary and a size-k heap for the most frequent words.
- **Ranking** with BM25 (k1 = 1.2, b = 0.75) and a size-k heap for the top documents.
- **Fuzzy lookup** ("did you mean"): edit distance computed row by row while walking the trie, so words that share a prefix share the work, and branches that can no longer win are cut off.
- **Near-duplicate detection**: k-word shingles hashed with a rolling hash over word ids, an inverted index from shingle to documents, exact Jaccard similarity per pair, and union-find to form groups.
- **Updates**: `add` appends a document; because it gets the largest number, every posting list stays sorted with a plain append.

Standard library only, in all three languages.

## Course articles

- [Capstone 3: A Small Text Search Engine](/dsa/dsa-capstone-text-search): the walkthrough of this project.

Each mechanism has its own lesson:

| Mechanism | Code (`cpp/search.cpp`; the Java and Python files use the same names) | Article |
|---|---|---|
| Word → posting list map | `Engine::add`, `Engine::postings` | [Hash maps](/dsa/dsa-hash-tables-chaining), [index maps](/dsa/dsa-hash-index-maps) |
| AND / OR merges | `intersect`, `unite`, `andQuery`, `orQuery` | [Parallel pointers](/dsa/dsa-two-pointers-parallel) |
| Phrase positions | `Engine::phrase` | [Parallel pointers](/dsa/dsa-two-pointers-parallel) |
| Autocomplete | `Trie`, `Engine::prefix` | [Tries](/dsa/dsa-tries), [top-k with heaps](/dsa/dsa-top-k-with-heaps) |
| BM25 top-k | `Engine::top` | [Top-k with heaps](/dsa/dsa-top-k-with-heaps) |
| Fuzzy lookup | `Engine::fuzzyWalk` | [Edit distance](/dsa/dsa-lcs-and-edit-distance), [tries](/dsa/dsa-tries) |
| Shingles, rolling hash | `Engine::dupes` | [Rabin-Karp](/dsa/dsa-rabin-karp), [MinHash and friends](/dsa/dsa-probabilistic-structures) |
| Groups | `Engine::dupes` (union-find) | [Union-find](/dsa/dsa-union-find-applications) |

## Layout

```
data/docs.txt        30 original documents, one per line (document numbers start at 1)
data/queries.txt     a sample command script
data/expected.txt    the output every engine must print for it
cpp/search.cpp       C++20
java/Search.java     Java 21
python/search.py     Python 3.12
tests/brute.py       the obvious, slow engine: scans every document for every command
tests/stress.py      seeded differential test: random corpora and scripts, all four engines must agree
tests/run_tests.sh   build, sample check, stress test
run.sh               build or run one engine
```

## Run it

Requires only Docker.

```bash
cd dsa/text-search
docker build -t dsa-text-search .
docker run --rm dsa-text-search                       # build all three, check the sample, stress test
docker run --rm -i dsa-text-search sh run.sh python data/docs.txt < data/queries.txt
docker run --rm -i dsa-text-search sh run.sh cpp data/docs.txt < data/queries.txt
docker run --rm -i dsa-text-search sh run.sh java data/docs.txt < data/queries.txt
```

To search your own documents, mount a folder: `docker run --rm -i -v "$PWD/mydata":/data dsa-text-search sh run.sh cpp /data/docs.txt < commands.txt`.

### Commands

One command per line (lines starting with `#` are skipped). Each output block starts with `> ` and the command.

| Command | Prints |
|---|---|
| `and w1 w2 ...` | the documents holding every word, or `(none)` |
| `or w1 w2 ...` | the documents holding at least one word |
| `phrase w1 w2 ...` | `doc@start,start` for every document holding the words consecutively (positions count words from 0) |
| `prefix p k` | up to `k` vocabulary words starting with `p`, as `word(count)`, most frequent first, then alphabetical |
| `top k w1 w2 ...` | the `k` best documents by BM25 as `doc:score` (3 decimals), ties by smaller document number |
| `fuzzy w` | the vocabulary word with the smallest edit distance to `w` (ties: more frequent, then alphabetical) |
| `dupes k p/q` | one line per group of documents linked by k-word shingle sets with Jaccard similarity at least `p/q` |
| `add text...` | appends a document and prints its number |
| `stats` | documents, distinct words, postings, positions and trie nodes |

## What to look for

Output below is from `data/queries.txt` (see `data/expected.txt` for all of it).

**1. AND merges, shortest list first.**

```
> and bread oven
1 4 6 11 12 20
> and tomato bread
(none)
```

`bread` and `oven` each appear in 8 documents; the merge walks both lists once.

**2. Positions turn a word query into a phrase query.**

```
> phrase the bread
6@6 7@1 12@1 20@0
> phrase side shoots of the tomato
17@3 25@3
```

`the` is the most common word (44 occurrences), but the phrase only keeps starts `s` where `bread` sits at `s + 1`.

**3. Autocomplete and fuzzy lookup share the trie.**

```
> prefix t 4
the(44) tomato(4) two(3) than(2)
> fuzzy tomatos
tomato (distance 1)
```

Both `tomato` and `tomatoes` are one edit from `tomatos`; `tomato` wins the tie because it occurs more often.

**4. Ranking.** BM25 rewards rare words and short documents:

```
> top 3 warm water
8:5.171 2:4.218 5:2.353
```

Document 8 holds `water` twice and `warm` once.

**5. Duplicates.** Documents 17 and 25 are identical; 1 and 11 differ by one inserted word.

```
> dupes 3 1/2
1 11
17 25
> dupes 3 9/10
17 25
```

With 3-word shingles, 1 and 11 share 6 of their 11 distinct shingles (Jaccard 6/11, about 0.55).

**6. Updates and memory.**

```
> stats
docs 30, words 190, postings 339, positions 365, trie nodes 614
> add Fresh rye bread and warm soup are served in the kitchen after the harvest.
added doc 31
> stats
docs 31, words 193, postings 352, positions 379, trie nodes 625
```

The index stores every token once as a position (365 for 365 words of text), plus one posting per distinct word per document. Adding a document only appends.

## Tests

```bash
docker run --rm dsa-text-search                      # same as: sh tests/run_tests.sh
docker run --rm -e STRESS_SEEDS=500 dsa-text-search   # a longer stress run
```

| Check | What it proves |
|---|---|
| sample (`data/expected.txt`) | the three engines print identical output on the walkthrough script |
| brute-force scan on the sample | the expected output is right, not just consistent: `tests/brute.py` answers every command by scanning the raw token lists (no index, no trie, no heap, no rolling hash, exact fractions for Jaccard) |
| `tests/stress.py` (150 seeds by default, about 4,000 commands) | on random corpora with near-copies, empty documents, mixed case and punctuation, and `add` in the middle of a script, C++, Java, Python and the brute force agree on every command |

The stress test is sensitive: changing the fuzzy cut-off from `>` to `>=`, or the Jaccard test from `>=` to `>`, in one engine makes it fail within the first few seeds.

`tests/run_tests.sh` stops at the first failing check with a non-zero exit code. When everything passes, the run ends like this:

```text
sample: brute-force scan agrees with data/expected.txt
stress: 150 seeds, 4109 commands: cpp, java, python and brute agree
ALL CHECKS PASSED
```

## Same output in three languages

- BM25 scores are doubles. C++ is compiled with `-ffp-contract=off` so that no multiply-add is fused (GCC may fuse them by default on some processors), and every language evaluates the formula in the same order.
- Java's `String.format("%.3f")` rounds the shortest decimal string half up, while C's `printf` and Python round the exact binary value; Java therefore prints through `BigDecimal(x).setScale(3, HALF_EVEN)`.
- Ties are broken explicitly everywhere (smaller document number, larger count, alphabetical word), so hash map iteration order never shows in the output.

## Simplified compared with production

- **Everything in memory, rebuilt at start.** Real engines write immutable index segments to disk and merge them in the background.
- **Append-only updates.** There is no delete; a real engine marks deleted documents in a bitmap and drops them when segments merge.
- **Uncompressed postings.** Real posting lists store gaps between document numbers with variable-length codes.
- **ASCII tokeniser, no stemming and no stop words.** `tomato` and `tomatoes` are different words here.
- **Exact Jaccard for every pair that shares a shingle.** At web scale one keeps MinHash signatures and compares only candidate pairs.

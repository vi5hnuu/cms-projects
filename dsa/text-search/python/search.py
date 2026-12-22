"""A small text search engine: inverted index with positions, AND/OR and phrase queries,
trie autocomplete, BM25 top-k with a heap, fuzzy lookup by edit distance on the trie,
and near-duplicate groups from rolling-hash shingles. Standard library only.

    python3 search.py ../data/docs.txt < ../data/queries.txt
"""
import heapq
import math
import sys


# ------------------------------------------------------------------ tokens
def tokenize(text):
    """lower-case runs of ASCII letters and digits"""
    words, cur = [], []
    for ch in text + " ":
        c = ch.lower() if "A" <= ch <= "Z" else ch
        if "a" <= c <= "z" or "0" <= c <= "9":
            cur.append(c)
        elif cur:
            words.append("".join(cur))
            cur = []
    return words


# ------------------------------------------------------------------ trie of the vocabulary
ALPHABET = "0123456789abcdefghijklmnopqrstuvwxyz"


class Trie:
    def __init__(self):
        self.next = [{}]          # children: letter -> node
        self.count = [0]          # occurrences of the word ending at this node

    def add(self, w):
        u = 0
        for c in w:
            v = self.next[u].get(c)
            if v is None:
                v = len(self.next)
                self.next.append({})
                self.count.append(0)
                self.next[u][c] = v
            u = v
        self.count[u] += 1

    def find(self, p):
        u = 0
        for c in p:
            u = self.next[u].get(c)
            if u is None:
                return -1
        return u


class Worst:
    """heap key that puts the WORST (lowest count, then alphabetically last) word on top of a min-heap"""
    __slots__ = ("count", "word")

    def __init__(self, count, word):
        self.count, self.word = count, word

    def __lt__(self, other):
        if self.count != other.count:
            return self.count < other.count
        return self.word > other.word


# ------------------------------------------------------------------ the engine
class Engine:
    def __init__(self):
        self.index = {}           # word -> postings [(doc, [positions])] sorted by doc
        self.docs = []            # docs[d - 1] = tokens of document d
        self.total_tokens = 0
        self.trie = Trie()

    def add(self, text):
        words = tokenize(text)
        self.docs.append(words)
        d = len(self.docs)
        for p, w in enumerate(words):
            postings = self.index.setdefault(w, [])
            if not postings or postings[-1][0] != d:
                postings.append((d, []))
            postings[-1][1].append(p)      # new docs get the largest id: an append keeps order
            self.trie.add(w)
        self.total_tokens += len(words)

    def postings(self, w):
        return self.index.get(w, [])

    def docs_of(self, w):
        return [d for d, _ in self.postings(w)]

    @staticmethod
    def intersect(a, b):
        out, i, j = [], 0, 0
        while i < len(a) and j < len(b):
            if a[i] == b[j]:
                out.append(a[i])
                i += 1
                j += 1
            elif a[i] < b[j]:
                i += 1
            else:
                j += 1
        return out

    @staticmethod
    def unite(a, b):
        out, i, j = [], 0, 0
        while i < len(a) or j < len(b):
            if j == len(b) or (i < len(a) and a[i] < b[j]):
                out.append(a[i])
                i += 1
            elif i == len(a) or b[j] < a[i]:
                out.append(b[j])
                j += 1
            else:
                out.append(a[i])
                i += 1
                j += 1
        return out

    def and_query(self, words):
        lists = sorted((self.docs_of(w) for w in words), key=len)   # sorted() is stable
        r = lists[0]
        for other in lists[1:]:
            if not r:
                break
            r = self.intersect(r, other)
        return r

    def or_query(self, words):
        r = []
        for w in words:
            r = self.unite(r, self.docs_of(w))
        return r

    def phrase(self, words):
        """(doc, start positions) where the whole phrase occurs"""
        cand = list(self.postings(words[0]))
        for k in range(1, len(words)):
            if not cand:
                break
            nxt, kept, i, j = self.postings(words[k]), [], 0, 0
            while i < len(cand) and j < len(nxt):
                if cand[i][0] < nxt[j][0]:
                    i += 1
                elif cand[i][0] > nxt[j][0]:
                    j += 1
                else:
                    a, b, starts, x, y = cand[i][1], nxt[j][1], [], 0, 0
                    while x < len(a) and y < len(b):
                        if a[x] + k == b[y]:
                            starts.append(a[x])
                            x += 1
                            y += 1
                        elif a[x] + k < b[y]:
                            x += 1
                        else:
                            y += 1
                    if starts:
                        kept.append((cand[i][0], starts))
                    i += 1
                    j += 1
            cand = kept
        return cand

    def prefix(self, p, k):
        """up to k words starting with p: most frequent first, then alphabetical"""
        heap = []                 # min-heap of Worst: heap[0] is the worst kept word
        start = self.trie.find(p)
        if start >= 0 and k > 0:
            stack = [(start, p)]
            while stack:
                u, w = stack.pop()
                c = self.trie.count[u]
                if c > 0:
                    heapq.heappush(heap, Worst(c, w))
                    if len(heap) > k:
                        heapq.heappop(heap)
                for ch in sorted(self.trie.next[u], reverse=True):
                    stack.append((self.trie.next[u][ch], w + ch))
        out = []
        while heap:
            e = heapq.heappop(heap)
            out.append((e.word, e.count))
        out.reverse()
        return out

    def top(self, words, k):
        """BM25 with k1 = 1.2, b = 0.75; each distinct query word counted once"""
        K1, B = 1.2, 0.75
        n = len(self.docs)
        avgdl = self.total_tokens / n if n else 0.0
        acc, seen = {}, []
        for w in words:
            if w in seen:
                continue
            seen.append(w)
            pl = self.postings(w)
            if not pl:
                continue
            df = float(len(pl))
            idf = math.log(1.0 + (n - df + 0.5) / (df + 0.5))
            for d, pos in pl:
                tf, dl = float(len(pos)), float(len(self.docs[d - 1]))
                acc[d] = acc.get(d, 0.0) + idf * (tf * (K1 + 1)) / (tf + K1 * (1 - B + B * dl / avgdl))
        heap = []                 # min-heap of (score, -doc): heap[0] is the worst kept document
        for d, s in acc.items():
            heapq.heappush(heap, (s, -d))
            if len(heap) > k:
                heapq.heappop(heap)
        out = []
        while heap:
            s, nd = heapq.heappop(heap)
            out.append((-nd, s))
        out.reverse()
        return out

    def fuzzy(self, q):
        """the vocabulary word nearest to q by edit distance (then most frequent, then alphabetical)"""
        best = [1 << 30, 0, ""]   # distance, count, word
        trie = self.trie

        def walk(u, w, row):
            c = trie.count[u]
            if c > 0:
                d = row[-1]
                if d < best[0] or (d == best[0] and (c > best[1] or (c == best[1] and w < best[2]))):
                    best[:] = [d, c, w]
            if min(row) > best[0]:            # every longer word is worse
                return
            for ch in sorted(trie.next[u]):
                nr = [row[0] + 1]
                for j in range(1, len(row)):
                    nr.append(min(row[j] + 1, nr[j - 1] + 1, row[j - 1] + (q[j - 1] != ch)))
                walk(trie.next[u][ch], w + ch, nr)

        walk(0, "", list(range(len(q) + 1)))
        return best

    def dupes(self, k, num, den):
        """groups of documents whose k-word shingle sets have Jaccard similarity >= num/den"""
        MOD, BASE = (1 << 61) - 1, 1000003
        word_id = {}              # ids by first appearance
        for doc in self.docs:
            for w in doc:
                if w not in word_id:
                    word_id[w] = len(word_id) + 1
        top = pow(BASE, k - 1, MOD)
        n = len(self.docs)
        size = [0] * (n + 1)
        by_shingle = {}           # shingle -> docs holding it
        for d in range(1, n + 1):
            doc = self.docs[d - 1]
            if len(doc) < k:
                continue
            mine, h = set(), 0
            for i, w in enumerate(doc):
                if i >= k:
                    h = (h - word_id[doc[i - k]] * top) % MOD      # drop the oldest word
                h = (h * BASE + word_id[w]) % MOD                   # take the next word
                if i >= k - 1 and h not in mine:
                    mine.add(h)
                    by_shingle.setdefault(h, []).append(d)
            size[d] = len(mine)
        shared = {}               # (a, b) -> shingles in common
        for docs in by_shingle.values():
            for i in range(len(docs)):
                for j in range(i + 1, len(docs)):
                    key = (docs[i], docs[j])
                    shared[key] = shared.get(key, 0) + 1
        parent = list(range(n + 1))

        def root(x):
            while parent[x] != x:
                parent[x] = parent[parent[x]]
                x = parent[x]
            return x

        for (a, b), c in shared.items():
            if c * den >= num * (size[a] + size[b] - c):
                ra, rb = root(a), root(b)
                if ra != rb:
                    parent[max(ra, rb)] = min(ra, rb)
        groups = {}
        for d in range(1, n + 1):
            groups.setdefault(root(d), []).append(d)
        return [groups[r] for r in sorted(groups) if len(groups[r]) > 1]

    def stats(self):
        post = sum(len(v) for v in self.index.values())
        pos = sum(len(p) for v in self.index.values() for _, p in v)
        return (f"docs {len(self.docs)}, words {len(self.index)}, postings {post}, positions {pos}, "
                f"trie nodes {len(self.trie.next)}")


def join_docs(v):
    return " ".join(map(str, v)) if v else "(none)"


def main():
    if len(sys.argv) < 2:
        sys.exit("usage: search.py DOCS < COMMANDS")
    sys.setrecursionlimit(10000)
    e = Engine()
    with open(sys.argv[1], encoding="utf-8") as f:
        for line in f.read().split("\n"):
            if line and line[0] != "#":
                e.add(line)
    out = []
    for line in sys.stdin.read().split("\n"):
        if not line or line[0] == "#":
            continue
        parts = line.split()
        op = parts[0]
        rest = line[len(op):]
        out.append("> " + line)
        if op in ("and", "or"):
            w = tokenize(rest)
            out.append(join_docs(e.and_query(w) if op == "and" else e.or_query(w)) if w else "(none)")
        elif op == "phrase":
            w = tokenize(rest)
            r = e.phrase(w) if w else []
            out.append(" ".join(f"{d}@" + ",".join(map(str, s)) for d, s in r) if r else "(none)")
        elif op == "prefix":
            p = tokenize(parts[1])
            r = e.prefix(p[0] if p else "", int(parts[2]))
            out.append(" ".join(f"{w}({c})" for w, c in r) if r else "(none)")
        elif op == "top":
            k = int(parts[1])
            tail = rest[rest.index(parts[1]) + len(parts[1]):]
            r = e.top(tokenize(tail), k)
            out.append(" ".join(f"{d}:{s:.3f}" for d, s in r) if r else "(none)")
        elif op == "fuzzy":
            w = tokenize(rest)
            if not w or not e.index:
                out.append("(none)")
                continue
            d, _, word = e.fuzzy(w[0])
            out.append(f"{word} (distance {d})")
        elif op == "dupes":
            num, den = map(int, parts[2].split("/"))
            g = e.dupes(int(parts[1]), num, den)
            out.extend(join_docs(grp) for grp in g) if g else out.append("(none)")
        elif op == "add":
            e.add(rest)
            out.append(f"added doc {len(e.docs)}")
        elif op == "stats":
            out.append(e.stats())
        else:
            out.append("unknown command")
    sys.stdout.write("\n".join(out) + ("\n" if out else ""))


main()

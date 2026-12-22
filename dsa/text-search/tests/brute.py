"""The obvious, slow engine: no index, no trie, no heap, no hashing tricks.

Every command is answered by scanning the documents' token lists directly, so it
shares no code (and no clever idea) with the three real engines. tests/stress.py
compares all four outputs.

    python3 brute.py DOCS < COMMANDS
"""
import math
import sys
from fractions import Fraction


def tokenize(text):
    words, cur = [], ""
    for ch in text:
        c = chr(ord(ch) + 32) if "A" <= ch <= "Z" else ch
        if c.isascii() and c.isalnum():
            cur += c
        else:
            if cur:
                words.append(cur)
            cur = ""
    if cur:
        words.append(cur)
    return words


def edit_distance(a, b):
    dp = [[0] * (len(b) + 1) for _ in range(len(a) + 1)]
    for i in range(len(a) + 1):
        for j in range(len(b) + 1):
            if i == 0 or j == 0:
                dp[i][j] = i + j
            else:
                dp[i][j] = min(dp[i - 1][j] + 1, dp[i][j - 1] + 1, dp[i - 1][j - 1] + (a[i - 1] != b[j - 1]))
    return dp[len(a)][len(b)]


def main():
    docs = []
    with open(sys.argv[1], encoding="utf-8") as f:
        for line in f.read().split("\n"):
            if line and not line.startswith("#"):
                docs.append(tokenize(line))
    out = []
    for line in sys.stdin.read().split("\n"):
        if not line or line.startswith("#"):
            continue
        parts = line.split()
        op, rest = parts[0], line[len(parts[0]):]
        out.append("> " + line)
        ids = range(1, len(docs) + 1)
        if op in ("and", "or"):
            w = tokenize(rest)
            test = all if op == "and" else any
            r = [d for d in ids if w and test(x in docs[d - 1] for x in w)]
            out.append(" ".join(map(str, r)) or "(none)")
        elif op == "phrase":
            w = tokenize(rest)
            hits = []
            for d in ids:
                t = docs[d - 1]
                starts = [s for s in range(len(t) - len(w) + 1) if w and t[s:s + len(w)] == w]
                if starts:
                    hits.append(f"{d}@" + ",".join(map(str, starts)))
            out.append(" ".join(hits) or "(none)")
        elif op == "prefix":
            p = tokenize(parts[1])
            p = p[0] if p else ""
            counts = {}
            for t in docs:
                for x in t:
                    counts[x] = counts.get(x, 0) + 1
            words = sorted((w for w in counts if w.startswith(p)), key=lambda w: (-counts[w], w))
            r = words[:int(parts[2])]
            out.append(" ".join(f"{w}({counts[w]})" for w in r) or "(none)")
        elif op == "top":
            k = int(parts[1])
            query = tokenize(rest[rest.index(parts[1]) + len(parts[1]):])
            n = len(docs)
            avgdl = sum(map(len, docs)) / n if n else 0.0
            score = {}
            seen = []
            for w in query:
                if w in seen:
                    continue
                seen.append(w)
                holders = [d for d in ids if w in docs[d - 1]]
                if not holders:
                    continue
                df = float(len(holders))
                idf = math.log(1.0 + (n - df + 0.5) / (df + 0.5))
                for d in holders:
                    tf, dl = float(docs[d - 1].count(w)), float(len(docs[d - 1]))
                    score[d] = score.get(d, 0.0) + idf * (tf * (1.2 + 1)) / (tf + 1.2 * (1 - 0.75 + 0.75 * dl / avgdl))
            best = sorted(score, key=lambda d: (-score[d], d))[:k]
            out.append(" ".join(f"{d}:{score[d]:.3f}" for d in best) or "(none)")
        elif op == "fuzzy":
            w = tokenize(rest)
            counts = {}
            for t in docs:
                for x in t:
                    counts[x] = counts.get(x, 0) + 1
            if not w or not counts:
                out.append("(none)")
                continue
            dist = {x: edit_distance(w[0], x) for x in counts}
            best = min(counts, key=lambda x: (dist[x], -counts[x], x))
            out.append(f"{best} (distance {dist[best]})")
        elif op == "dupes":
            k = int(parts[1])
            num, den = map(int, parts[2].split("/"))
            limit = Fraction(num, den)
            sh = [{tuple(t[i:i + k]) for i in range(len(t) - k + 1)} for t in docs]
            n = len(docs)
            adj = {d: [] for d in range(n)}
            for a in range(n):
                for b in range(a + 1, n):
                    if sh[a] and sh[b] and Fraction(len(sh[a] & sh[b]), len(sh[a] | sh[b])) >= limit:
                        adj[a].append(b)
                        adj[b].append(a)
            seen, groups = set(), []
            for s in range(n):
                if s in seen:
                    continue
                comp, todo = [], [s]
                seen.add(s)
                while todo:
                    x = todo.pop()
                    comp.append(x + 1)
                    for y in adj[x]:
                        if y not in seen:
                            seen.add(y)
                            todo.append(y)
                if len(comp) > 1:
                    groups.append(sorted(comp))
            if groups:
                out.extend(" ".join(map(str, g)) for g in groups)
            else:
                out.append("(none)")
        elif op == "add":
            docs.append(tokenize(rest))
            out.append(f"added doc {len(docs)}")
        elif op == "stats":
            vocab = {x for t in docs for x in t}
            postings = sum(len(set(t)) for t in docs)
            positions = sum(map(len, docs))
            prefixes = {w[:i] for w in vocab for i in range(1, len(w) + 1)}
            out.append(f"docs {len(docs)}, words {len(vocab)}, postings {postings}, positions {positions}, "
                       f"trie nodes {1 + len(prefixes)}")
        else:
            out.append("unknown command")
    sys.stdout.write("\n".join(out) + ("\n" if out else ""))


main()

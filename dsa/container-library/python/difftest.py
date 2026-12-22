"""Randomized differential test: every container runs the same seeded operations
as the standard library's container, and every answer is compared.
Usage: python3 difftest.py [seed] [--break-heap]"""
import bisect
import heapq
import sys

from containers import BinaryHeap, DynArray, HashMap, Rng, TreapMap, UnionFind


class Report:
    def __init__(self, name):
        self.name, self.ops, self.checks, self.mismatches, self.first_bad = name, 0, 0, 0, -1
        self.extra = ""

    def check(self, ok, step):
        self.checks += 1
        if not ok:
            if self.mismatches == 0:
                self.first_bad = step
            self.mismatches += 1


def test_array(seed):
    rep, rng, mine, ref = Report("DynArray"), Rng(seed), DynArray(), []
    N = 200000
    for step in range(N):
        r = rng.below(10)
        push_cut = 5 if (step // 25000) % 2 == 0 else 2   # growing and shrinking phases
        if r < push_cut:
            x = rng.below(1000000000)
            mine.push(x)
            ref.append(x)
        elif r < 7:
            if ref:
                rep.check(mine.pop() == ref.pop(), step)
        elif r < 8:
            if ref:
                i = rng.below(len(ref))
                rep.check(mine[i] == ref[i], step)
        elif ref:
            i = rng.below(len(ref))
            x = rng.below(1000000000)
            mine[i] = x
            ref[i] = x
        rep.check(len(mine) == len(ref), step)
    rep.ops = N
    rep.extra = f"size {len(mine)}  capacity {mine.capacity}  copies {mine.copies}"
    return rep


def test_map(seed):
    rep, rng, mine, ref = Report("HashMap"), Rng(seed), HashMap(), {}
    N = 200000
    for step in range(N):
        r = rng.below(10)
        # one key in four differs only in its high bits: bad for an unmixed hash
        k = rng.below(4096) << 20 if rng.below(4) == 0 else rng.below(5000)
        if r < 4:
            v = rng.below(1000000000)
            mine.put(k, v)
            ref[k] = v
        elif r < 7:
            rep.check(mine.get(k) == ref.get(k), step)
        else:
            rep.check(mine.remove(k) == (ref.pop(k, None) is not None), step)
        rep.check(len(mine) == len(ref), step)
    rep.ops = N
    rep.extra = f"size {len(mine)}  buckets {mine.buckets}  resizes {mine.resizes}"
    return rep


def before(a, b):
    """Jobs are (value, id): larger value first; on a tie, the older job (smaller id)."""
    return a[0] > b[0] or (a[0] == b[0] and a[1] < b[1])


def test_heap(seed):
    rep, rng, mine = Report("BinaryHeap"), Rng(seed), BinaryHeap(before)
    ref = []                     # heapq is a min-heap of tuples, so it stores (-value, id)
    N, pops = 200000, 0
    for step in range(N):
        r = rng.below(10)
        if r < 5:
            v = rng.below(1000)
            mine.push((v, step))
            heapq.heappush(ref, (-v, step))
        elif r < 8:
            if ref:
                nv, i = heapq.heappop(ref)
                rep.check(mine.pop() == (-nv, i), step)
                pops += 1
        elif ref:
            rep.check(mine.peek() == (-ref[0][0], ref[0][1]), step)
        rep.check(len(mine) == len(ref), step)
    rep.ops = N
    rep.extra = f"pops {pops}  size {len(mine)}"
    return rep


def test_tree(seed):
    # Python has no ordered map: the oracle is a sorted key list plus a dict.
    rep, rng, mine = Report("TreapMap"), Rng(seed), TreapMap()
    keys, vals = [], {}
    N = 50000
    for step in range(N):
        r = rng.below(12)
        if r < 3:
            k, v = rng.below(5000), rng.below(1000000000)
            mine.put(k, v)
            if k not in vals:
                bisect.insort(keys, k)
            vals[k] = v
        elif r < 5:
            k = rng.below(5000)
            rep.check(mine.get(k) == vals.get(k), step)
        elif r < 7:
            k = rng.below(5000)
            had = k in vals
            if had:
                del vals[k]
                keys.pop(bisect.bisect_left(keys, k))
            rep.check(mine.remove(k) == had, step)
        elif r < 9:
            k = rng.below(5200)
            j = bisect.bisect_right(keys, k)
            rep.check(mine.floor(k) == (keys[j - 1] if j else None), step)
        elif r < 11:
            k = rng.below(5200)
            j = bisect.bisect_left(keys, k)
            rep.check(mine.ceiling(k) == (keys[j] if j < len(keys) else None), step)
        elif keys:
            i = rng.below(len(keys))
            rep.check(mine.kth(i) == keys[i], step)
        rep.check(len(mine) == len(keys), step)
    rep.ops = N
    rep.extra = f"size {len(mine)}  height {mine.height()}"
    return rep


def test_union_find(seed):
    # No union-find in the library, so the oracle is the obvious one:
    # a group label per element, relabelling the smaller group on a union.
    rep, rng, n = Report("UnionFind"), Rng(seed), 20000
    mine = UnionFind(n)
    label = list(range(n))
    members = [[i] for i in range(n)]
    groups = n
    N = 60000
    for step in range(N):
        r = rng.below(4)
        if r == 3:
            rep.check(mine.groups == groups, step)
            continue
        a = rng.below(n)
        if r == 2:
            rep.check(mine.size(a) == len(members[label[a]]), step)
            continue
        b = rng.below(n)
        if r == 0:
            la, lb = label[a], label[b]
            joined = la != lb
            if joined:
                if len(members[la]) < len(members[lb]):
                    la, lb = lb, la
                for x in members[lb]:
                    label[x] = la
                members[la].extend(members[lb])
                members[lb] = []
                groups -= 1
            rep.check(mine.union(a, b) == joined, step)
        else:
            rep.check(mine.same(a, b) == (label[a] == label[b]), step)
    rep.ops = N
    rep.extra = f"groups {mine.groups}"
    return rep


def main():
    seed = 2026
    for a in sys.argv[1:]:
        if a == "--break-heap":
            BinaryHeap.broken = True
        else:
            seed = int(a)
    print(f"seed {seed}")
    reps = [test_array(seed * 10 + 1), test_map(seed * 10 + 2), test_heap(seed * 10 + 3),
            test_tree(seed * 10 + 4), test_union_find(seed * 10 + 5)]
    bad = 0
    for r in reps:
        print(f"{r.name:<10} ops {r.ops:6d}  checks {r.checks:6d}  mismatches {r.mismatches}  {r.extra}")
        if r.mismatches:
            bad += 1
            print(f"  first mismatch at op {r.first_bad}")
    print("all 5 containers agree with the built-ins" if bad == 0
          else f"{bad} container(s) disagree with the built-ins")
    sys.exit(0 if bad == 0 else 1)


if __name__ == "__main__":
    main()

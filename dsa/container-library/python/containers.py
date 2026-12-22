"""A small container library: dynamic array, hash map, binary heap,
treap-based ordered map and union-find. Standard library only."""

MASK = (1 << 64) - 1


class Rng:
    """splitmix64: the same generator in all three languages, so a seed gives the same run everywhere."""

    def __init__(self, seed):
        self.s = seed & MASK

    def next(self):
        self.s = (self.s + 0x9E3779B97F4A7C15) & MASK
        z = self.s
        z = ((z ^ (z >> 30)) * 0xBF58476D1CE4E5B9) & MASK
        z = ((z ^ (z >> 27)) * 0x94D049BB133111EB) & MASK
        return z ^ (z >> 31)

    def below(self, n):
        return self.next() % n


class DynArray:
    """Doubles when full, halves when a quarter full; copies counts elements moved to a new block."""

    def __init__(self):
        self._data = []          # used only as a fixed block: its length is the capacity
        self._size = 0
        self.copies = 0

    def _move_to(self, cap):
        fresh = [None] * cap
        for i in range(self._size):
            fresh[i] = self._data[i]
        self.copies += self._size
        self._data = fresh

    def push(self, x):
        if self._size == len(self._data):
            self._move_to(max(1, 2 * len(self._data)))
        self._data[self._size] = x
        self._size += 1

    def pop(self):               # the array must not be empty
        self._size -= 1
        x = self._data[self._size]
        self._data[self._size] = None
        if len(self._data) > 1 and 4 * self._size <= len(self._data):
            self._move_to(len(self._data) // 2)
        return x

    def __getitem__(self, i):
        return self._data[i]

    def __setitem__(self, i, x):
        self._data[i] = x

    def __len__(self):
        return self._size

    @property
    def capacity(self):
        return len(self._data)


def _mix64(x):
    """murmur3's 64-bit finalizer: keys that differ only in high bits no longer share a bucket."""
    x &= MASK
    x ^= x >> 33
    x = (x * 0xFF51AFD7ED558CCD) & MASK
    x ^= x >> 33
    x = (x * 0xC4CEB9FE1A85EC53) & MASK
    return x ^ (x >> 33)


class HashMap:
    """Separate chaining, power-of-two buckets, doubling past load factor 3/4."""

    def __init__(self):
        self._table = [[] for _ in range(8)]   # each bucket: a list of [key, value] pairs
        self._size = 0
        self.resizes = 0

    def _chain(self, k):
        return self._table[_mix64(hash(k)) & (len(self._table) - 1)]

    def _grow(self):
        old = self._table
        self._table = [[] for _ in range(2 * len(old))]
        for chain in old:
            for pair in chain:
                self._chain(pair[0]).append(pair)
        self.resizes += 1

    def get(self, k, default=None):
        for pair in self._chain(k):
            if pair[0] == k:
                return pair[1]
        return default

    def put(self, k, v):
        chain = self._chain(k)
        for pair in chain:
            if pair[0] == k:
                pair[1] = v
                return
        chain.append([k, v])
        self._size += 1
        if 4 * self._size > 3 * len(self._table):
            self._grow()

    def remove(self, k):
        chain = self._chain(k)
        for i, pair in enumerate(chain):
            if pair[0] == k:
                chain[i] = chain[-1]     # order inside a chain does not matter
                chain.pop()
                self._size -= 1
                return True
        return False

    def __len__(self):
        return self._size

    @property
    def buckets(self):
        return len(self._table)


class BinaryHeap:
    """A min-heap under any 'less' function, stored in a DynArray."""

    broken = False   # test switch: sift down looks at the left child only

    def __init__(self, less=lambda a, b: a < b):
        self._a = DynArray()
        self._less = less

    def _sift_up(self, i):
        a, less = self._a, self._less
        while i > 0:
            p = (i - 1) // 2
            if not less(a[i], a[p]):
                break
            a[i], a[p] = a[p], a[i]
            i = p

    def _sift_down(self, i):
        a, less, n = self._a, self._less, len(self._a)
        while 2 * i + 1 < n:
            c = 2 * i + 1
            if not BinaryHeap.broken and c + 1 < n and less(a[c + 1], a[c]):
                c += 1
            if not less(a[c], a[i]):
                break
            a[c], a[i] = a[i], a[c]
            i = c

    def push(self, x):
        self._a.push(x)
        self._sift_up(len(self._a) - 1)

    def peek(self):              # the heap must not be empty
        return self._a[0]

    def pop(self):
        best = self._a[0]
        last = self._a.pop()
        if len(self._a):
            self._a[0] = last
            self._sift_down(0)
        return best

    def __len__(self):
        return len(self._a)


class _Node:
    __slots__ = ("key", "val", "prio", "size", "l", "r")

    def __init__(self, key, val, prio):
        self.key, self.val, self.prio = key, val, prio
        self.size, self.l, self.r = 1, None, None


def _sz(t):
    return t.size if t else 0


def _pull(t):
    t.size = 1 + _sz(t.l) + _sz(t.r)


def _split(t, k):
    """Split t into (keys < k, keys >= k)."""
    if t is None:
        return None, None
    if t.key < k:
        t.r, hi = _split(t.r, k)
        _pull(t)
        return t, hi
    lo, t.l = _split(t.l, k)
    _pull(t)
    return lo, t


def _merge(a, b):
    """Every key of a is smaller than every key of b."""
    if a is None or b is None:
        return a if a is not None else b
    if a.prio > b.prio:
        a.r = _merge(a.r, b)
        _pull(a)
        return a
    b.l = _merge(a, b.l)
    _pull(b)
    return b


class TreapMap:
    """An ordered map: a search tree on keys, a heap on random priorities, subtree sizes for k-th key."""

    def __init__(self):
        self._root = None
        self._rng = Rng(20261222)

    def _find(self, k):
        t = self._root
        while t is not None and t.key != k:
            t = t.l if k < t.key else t.r
        return t

    def get(self, k, default=None):
        t = self._find(k)
        return default if t is None else t.val

    def put(self, k, v):
        t = self._find(k)
        if t is not None:
            t.val = v
            return
        lo, hi = _split(self._root, k)
        self._root = _merge(_merge(lo, _Node(k, v, self._rng.next())), hi)

    def remove(self, k):
        removed = False

        def erase(t):
            nonlocal removed
            if t is None:
                return None
            if k < t.key:
                t.l = erase(t.l)
            elif t.key < k:
                t.r = erase(t.r)
            else:
                removed = True
                return _merge(t.l, t.r)
            _pull(t)
            return t

        self._root = erase(self._root)
        return removed

    def floor(self, k):
        """The largest key <= k, or None."""
        best, t = None, self._root
        while t is not None:
            if k < t.key:
                t = t.l
            else:
                best, t = t.key, t.r
        return best

    def ceiling(self, k):
        """The smallest key >= k, or None."""
        best, t = None, self._root
        while t is not None:
            if t.key < k:
                t = t.r
            else:
                best, t = t.key, t.l
        return best

    def kth(self, i):
        """The i-th smallest key, 0-based; needs 0 <= i < len(self)."""
        t = self._root
        while True:
            left = _sz(t.l)
            if i < left:
                t = t.l
            elif i == left:
                return t.key
            else:
                i -= left + 1
                t = t.r

    def __len__(self):
        return _sz(self._root)

    def height(self):
        def h(t):
            return 0 if t is None else 1 + max(h(t.l), h(t.r))
        return h(self._root)


class UnionFind:
    """Union by size, path halving, a running count of groups."""

    def __init__(self, n):
        self._parent = list(range(n))
        self._size = [1] * n
        self.groups = n

    def find(self, x):
        parent = self._parent
        while parent[x] != x:
            parent[x] = parent[parent[x]]
            x = parent[x]
        return x

    def union(self, a, b):
        a, b = self.find(a), self.find(b)
        if a == b:
            return False
        if self._size[a] < self._size[b]:
            a, b = b, a
        self._parent[b] = a
        self._size[a] += self._size[b]
        self.groups -= 1
        return True

    def same(self, a, b):
        return self.find(a) == self.find(b)

    def size(self, x):
        return self._size[self.find(x)]

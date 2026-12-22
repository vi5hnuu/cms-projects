package lib;

/** An ordered map: a search tree on keys, a heap on random priorities, subtree sizes for k-th key. */
public final class TreapMap<K extends Comparable<? super K>, V> {
    private static final class Node<K, V> {
        final K key;
        V val;
        final long prio;
        int size = 1;
        Node<K, V> l, r;
        Node(K key, V val, long prio) { this.key = key; this.val = val; this.prio = prio; }
    }

    private Node<K, V> root;
    private final Rng rng = new Rng(20261222L);

    private static int sz(Node<?, ?> t) { return t == null ? 0 : t.size; }
    private static void pull(Node<?, ?> t) { t.size = 1 + sz(t.l) + sz(t.r); }

    /** Splits t into keys < k (result[0]) and keys >= k (result[1]). */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private Node<K, V>[] split(Node<K, V> t, K k) {
        if (t == null) return (Node<K, V>[]) new Node[2];
        Node<K, V>[] parts;
        if (t.key.compareTo(k) < 0) { parts = split(t.r, k); t.r = parts[0]; parts[0] = t; }
        else { parts = split(t.l, k); t.l = parts[1]; parts[1] = t; }
        pull(t);
        return parts;
    }

    // Priorities compare as unsigned 64-bit numbers, as in the C++ and Python versions.
    private Node<K, V> merge(Node<K, V> a, Node<K, V> b) {
        if (a == null || b == null) return a != null ? a : b;
        if (Long.compareUnsigned(a.prio, b.prio) > 0) { a.r = merge(a.r, b); pull(a); return a; }
        b.l = merge(a, b.l); pull(b); return b;
    }

    private boolean removed;

    private Node<K, V> erase(Node<K, V> t, K k) {
        if (t == null) return null;
        int c = k.compareTo(t.key);
        if (c < 0) t.l = erase(t.l, k);
        else if (c > 0) t.r = erase(t.r, k);
        else { removed = true; return merge(t.l, t.r); }
        pull(t);
        return t;
    }

    private Node<K, V> find(K k) {
        Node<K, V> t = root;
        while (t != null) {
            int c = k.compareTo(t.key);
            if (c == 0) return t;
            t = c < 0 ? t.l : t.r;
        }
        return null;
    }

    public V get(K k) {
        Node<K, V> t = find(k);
        return t == null ? null : t.val;
    }

    public void put(K k, V v) {
        Node<K, V> t = find(k);
        if (t != null) { t.val = v; return; }
        Node<K, V>[] parts = split(root, k);
        root = merge(merge(parts[0], new Node<>(k, v, rng.next())), parts[1]);
    }

    public boolean remove(K k) { removed = false; root = erase(root, k); return removed; }

    /** The largest key <= k, or null. */
    public K floor(K k) {
        K best = null;
        for (Node<K, V> t = root; t != null; )
            if (k.compareTo(t.key) < 0) t = t.l; else { best = t.key; t = t.r; }
        return best;
    }

    /** The smallest key >= k, or null. */
    public K ceiling(K k) {
        K best = null;
        for (Node<K, V> t = root; t != null; )
            if (t.key.compareTo(k) < 0) t = t.r; else { best = t.key; t = t.l; }
        return best;
    }

    /** The i-th smallest key, 0-based; needs 0 <= i < size(). */
    public K kth(int i) {
        Node<K, V> t = root;
        while (true) {
            int left = sz(t.l);
            if (i < left) t = t.l;
            else if (i == left) return t.key;
            else { i -= left + 1; t = t.r; }
        }
    }

    public int size() { return sz(root); }

    private static int height(Node<?, ?> t) { return t == null ? 0 : 1 + Math.max(height(t.l), height(t.r)); }
    public int height() { return height(root); }
}

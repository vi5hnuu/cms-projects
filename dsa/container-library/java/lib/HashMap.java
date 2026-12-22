package lib;

/** Separate chaining, power-of-two buckets, doubling past load factor 3/4, mixed hash codes. */
public final class HashMap<K, V> {
    private static final class Node<K, V> {
        final K key;
        V val;
        Node<K, V> next;
        Node(K key, V val, Node<K, V> next) { this.key = key; this.val = val; this.next = next; }
    }

    private Node<K, V>[] table = newTable(8);
    private int size = 0, resizes = 0;

    @SuppressWarnings({"unchecked", "rawtypes"})  // Java cannot create an array of a generic type
    private static <K, V> Node<K, V>[] newTable(int m) { return (Node<K, V>[]) new Node[m]; }

    /** murmur3's 32-bit finalizer: keys that differ only in high bits no longer share a bucket. */
    private static int mix(int h) {
        h ^= h >>> 16; h *= 0x85ebca6b;
        h ^= h >>> 13; h *= 0xc2b2ae35;
        return h ^ (h >>> 16);
    }

    private static int index(Object k, int m) { return mix(k.hashCode()) & (m - 1); }

    private void grow() {
        Node<K, V>[] t = newTable(2 * table.length);
        for (Node<K, V> head : table)
            for (Node<K, V> n = head; n != null; ) {
                Node<K, V> after = n.next;
                int i = index(n.key, t.length);
                n.next = t[i];
                t[i] = n;
                n = after;
            }
        table = t;
        resizes++;
    }

    private Node<K, V> find(K k) {
        for (Node<K, V> n = table[index(k, table.length)]; n != null; n = n.next)
            if (n.key.equals(k)) return n;
        return null;
    }

    /** The value of k, or null. */
    public V get(K k) {
        Node<K, V> n = find(k);
        return n == null ? null : n.val;
    }

    public void put(K k, V v) {
        Node<K, V> n = find(k);
        if (n != null) { n.val = v; return; }
        int i = index(k, table.length);
        table[i] = new Node<>(k, v, table[i]);
        if (4 * ++size > 3 * table.length) grow();
    }

    public boolean remove(K k) {
        int i = index(k, table.length);
        for (Node<K, V> prev = null, n = table[i]; n != null; prev = n, n = n.next)
            if (n.key.equals(k)) {
                if (prev == null) table[i] = n.next; else prev.next = n.next;
                size--;
                return true;
            }
        return false;
    }

    public int size() { return size; }
    public int buckets() { return table.length; }
    public int resizes() { return resizes; }
}

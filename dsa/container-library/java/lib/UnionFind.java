package lib;

/** Union by size, path halving, a running count of groups. Plain int arrays: no boxing. */
public final class UnionFind {
    private final int[] parent, size;
    private int groups;

    public UnionFind(int n) {
        parent = new int[n];
        size = new int[n];
        for (int i = 0; i < n; i++) { parent[i] = i; size[i] = 1; }
        groups = n;
    }

    public int find(int x) {
        while (parent[x] != x) {
            parent[x] = parent[parent[x]];
            x = parent[x];
        }
        return x;
    }

    public boolean union(int a, int b) {
        a = find(a); b = find(b);
        if (a == b) return false;
        if (size[a] < size[b]) { int t = a; a = b; b = t; }
        parent[b] = a;
        size[a] += size[b];
        groups--;
        return true;
    }

    public boolean same(int a, int b) { return find(a) == find(b); }
    public int size(int x) { return size[find(x)]; }
    public int groups() { return groups; }
}

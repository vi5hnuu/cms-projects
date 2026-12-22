// Route planner: one map, many questions, one tool each.
// usage: java Planner MAP_FILE COMMAND_FILE   (commands: see python/planner.py or README.md)
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.function.IntUnaryOperator;

public class Planner {
    static final long INF = Long.MAX_VALUE / 4;

    static final class Lcg {
        long s;
        Lcg(long seed) { s = seed; }
        long next(long k) {
            s = s * 6364136223846793005L + 1442695040888963407L;   // wraps modulo 2^64
            return Long.remainderUnsigned(s >>> 33, k);
        }
    }

    static long isqrt(long x) {                     // exact floor of the square root
        long r = (long) Math.sqrt((double) x);
        while (r * r > x) r--;
        while ((r + 1) * (r + 1) <= x) r++;
        return r;
    }

    int n, m, topSpeed = 1;
    long[] x, y;
    int[] ru, rv, speed, clearance;
    long[] length;
    int[] start, to, rid;                           // flat adjacency (CSR)
    long[] ms;                                      // driving time in milliseconds

    Planner(String text) {
        StringTokenizer st = new StringTokenizer(text);
        n = Integer.parseInt(st.nextToken());
        m = Integer.parseInt(st.nextToken());
        x = new long[n + 1];
        y = new long[n + 1];
        for (int v = 1; v <= n; v++) {
            x[v] = Long.parseLong(st.nextToken());
            y[v] = Long.parseLong(st.nextToken());
        }
        ru = new int[m]; rv = new int[m]; speed = new int[m]; clearance = new int[m]; length = new long[m];
        int[] deg = new int[n + 2];
        for (int i = 0; i < m; i++) {
            ru[i] = Integer.parseInt(st.nextToken());
            rv[i] = Integer.parseInt(st.nextToken());
            length[i] = Long.parseLong(st.nextToken());
            speed[i] = Integer.parseInt(st.nextToken());
            clearance[i] = Integer.parseInt(st.nextToken());
            topSpeed = Math.max(topSpeed, speed[i]);
            deg[ru[i]]++;
            deg[rv[i]]++;
        }
        start = new int[n + 2];
        for (int v = 1; v <= n; v++) start[v + 1] = start[v] + deg[v];
        int[] fill = start.clone();
        to = new int[2 * m]; ms = new long[2 * m]; rid = new int[2 * m];
        for (int i = 0; i < m; i++) {
            long t = length[i] * (3600 / speed[i]);
            int k = fill[ru[i]]++;
            to[k] = rv[i]; ms[k] = t; rid[k] = i;
            k = fill[rv[i]]++;
            to[k] = ru[i]; ms[k] = t; rid[k] = i;
        }
    }

    List<Integer> componentSizes() {
        int[] comp = new int[n + 1];
        int[] stack = new int[n];
        List<Integer> sizes = new ArrayList<>();
        for (int s = 1; s <= n; s++) {
            if (comp[s] != 0) continue;
            int id = sizes.size() + 1, size = 0, top = 0;
            comp[s] = id;
            stack[top++] = s;
            while (top > 0) {
                int u = stack[--top];
                size++;
                for (int k = start[u]; k < start[u + 1]; k++)
                    if (comp[to[k]] == 0) { comp[to[k]] = id; stack[top++] = to[k]; }
            }
            sizes.add(size);
        }
        return sizes;
    }

    int[] parent;

    // Returns {time or -1, expanded}; fills parent. Key: Dijkstra (g, town); A* (g + h, h, town).
    long[] search(int s, int t, boolean useH, int closed, int minClear) {
        long k = 3600 / topSpeed;
        long[] g = new long[n + 1];
        Arrays.fill(g, INF);
        boolean[] done = new boolean[n + 1];
        parent = new int[n + 1];
        PriorityQueue<long[]> heap = new PriorityQueue<>((a, b) ->
            a[0] != b[0] ? Long.compare(a[0], b[0]) : a[1] != b[1] ? Long.compare(a[1], b[1]) : Long.compare(a[2], b[2]));
        g[s] = 0;
        long hs = useH ? h(s, t, k) : 0;
        heap.add(new long[]{hs, hs, s});
        long expanded = 0;
        while (!heap.isEmpty()) {
            int u = (int) heap.poll()[2];
            if (done[u]) continue;                  // stale entry
            done[u] = true;
            expanded++;
            if (u == t) return new long[]{g[t], expanded};
            for (int e = start[u]; e < start[u + 1]; e++) {
                int r = rid[e];
                if (r == closed || clearance[r] < minClear) continue;
                int v = to[e];
                long nd = g[u] + ms[e];
                if (nd < g[v]) {
                    g[v] = nd;
                    parent[v] = u;
                    long hv = useH ? h(v, t, k) : 0;
                    heap.add(new long[]{nd + hv, hv, v});
                }
            }
        }
        return new long[]{-1, expanded};
    }

    long h(int v, int t, long k) {
        long dx = x[v] - x[t], dy = y[v] - y[t];
        return isqrt((dx * dx + dy * dy) * k * k);
    }

    String path(int s, int t) {
        ArrayDeque<Integer> p = new ArrayDeque<>();
        p.push(t);
        while (p.peek() != s) p.push(parent[p.peek()]);
        StringJoiner j = new StringJoiner(" ");
        for (int v : p) j.add(Integer.toString(v));
        return j.toString();
    }

    int roadIndex(int a, int b) {
        for (int k = start[a]; k < start[a + 1]; k++) if (to[k] == b) return rid[k];
        return -1;
    }

    interface Join { boolean on(int road, IntUnaryOperator find); }

    // Kruskal over the roads in the given order; calls join for every road that joins two trees.
    void kruskal(Integer[] order, Join join) {
        int[] par = new int[n + 1];
        for (int v = 0; v <= n; v++) par[v] = v;
        IntUnaryOperator find = v -> {
            while (par[v] != v) { par[v] = par[par[v]]; v = par[v]; }   // path halving
            return v;
        };
        for (int i : order) {
            int a = find.applyAsInt(ru[i]), b = find.applyAsInt(rv[i]);
            if (a != b) {
                par[a] = b;
                if (join.on(i, find)) return;
            }
        }
    }

    Integer[] roadOrder(Comparator<Integer> cmp) {
        Integer[] order = new Integer[m];
        for (int i = 0; i < m; i++) order[i] = i;
        Arrays.sort(order, cmp);                    // stable for objects
        return order;
    }

    String tallest(int s, int t) {
        if (s == t) return "unlimited";
        String[] ans = {"no route"};
        kruskal(roadOrder((a, b) -> Integer.compare(clearance[b], clearance[a])), (i, find) -> {
            if (find.applyAsInt(s) == find.applyAsInt(t)) { ans[0] = clearance[i] + " cm"; return true; }
            return false;
        });
        return ans[0];
    }

    long[] cable() {
        long[] res = {0, 0};
        kruskal(roadOrder((a, b) -> Long.compare(length[a], length[b])), (i, find) -> {
            res[0]++;
            res[1] += length[i];
            return false;
        });
        return res;
    }

    public static void main(String[] args) throws IOException {
        Planner rm = new Planner(new String(Files.readAllBytes(Paths.get(args[0]))));
        List<String> commands = Files.readAllLines(Paths.get(args[1]));
        StringBuilder out = new StringBuilder();
        out.append("map: ").append(rm.n).append(" towns, ").append(rm.m).append(" roads, top speed ")
           .append(rm.topSpeed).append(" km/h\n");
        for (String line : commands) {
            String[] w = line.trim().split("\\s+");
            if (w[0].isEmpty()) continue;
            String cmd = w[0];
            long[] a = new long[w.length - 1];
            for (int i = 1; i < w.length; i++) a[i - 1] = Long.parseLong(w[i]);
            switch (cmd) {
                case "components" -> {
                    List<Integer> sizes = rm.componentSizes();
                    sizes.sort(Collections.reverseOrder());
                    out.append("components ").append(sizes.size()).append(":");
                    for (int z : sizes) out.append(" ").append(z);
                    out.append("\n");
                }
                case "route" -> {
                    int s = (int) a[0], t = (int) a[1];
                    long[] d = rm.search(s, t, false, -1, 0);
                    long[] r = rm.search(s, t, true, -1, 0);
                    if (r[0] < 0) {
                        out.append("route ").append(s).append(" -> ").append(t).append(": unreachable (dijkstra expanded ")
                           .append(d[1]).append(", a-star expanded ").append(r[1]).append(")\n");
                        continue;
                    }
                    out.append("route ").append(s).append(" -> ").append(t).append(": time ").append(r[0])
                       .append(" ms (dijkstra ").append(d[0]).append(" ms)\n");
                    out.append("  expanded: dijkstra ").append(d[1]).append(", a-star ").append(r[1]).append("\n");
                    out.append("  path ").append(rm.path(s, t)).append("\n");
                }
                case "avoid" -> {
                    int s = (int) a[0], t = (int) a[1], x = (int) a[2], y = (int) a[3];
                    int road = rm.roadIndex(x, y);
                    long base = rm.search(s, t, true, -1, 0)[0];
                    long[] r = rm.search(s, t, true, road, 0);
                    String head = "avoid " + x + "-" + y + ": ";
                    if (road < 0) out.append(head).append("no such road\n");
                    else if (r[0] < 0)
                        out.append(head).append(s).append(" -> ").append(t).append(" unreachable (a-star expanded ")
                           .append(r[1]).append(")\n");
                    else
                        out.append(head).append(s).append(" -> ").append(t).append(" time ").append(r[0]).append(" ms (+")
                           .append(r[0] - base).append("), a-star expanded ").append(r[1]).append("\n");
                }
                case "tallest" -> out.append("tallest load ").append(a[0]).append(" -> ").append(a[1]).append(": ")
                                     .append(rm.tallest((int) a[0], (int) a[1])).append("\n");
                case "truck" -> {
                    int s = (int) a[0], t = (int) a[1], h = (int) a[2];
                    long[] r = rm.search(s, t, true, -1, h);
                    out.append("truck ").append(h).append(" cm ").append(s).append(" -> ").append(t);
                    if (r[0] < 0) out.append(": no route\n");
                    else out.append(": time ").append(r[0]).append(" ms, path ").append(rm.path(s, t)).append("\n");
                }
                case "cable" -> {
                    long[] c = rm.cable();
                    out.append("cable: ").append(c[0]).append(" roads, ").append(c[1]).append(" m\n");
                }
                case "memory" -> out.append("memory: start ").append(4L * (rm.n + 2)).append(" B, to+ms+rid ")
                                    .append(16L * 2 * rm.m).append(" B, coordinates ").append(2L * 8 * (rm.n + 1))
                                    .append(" B\n");
                case "bench" -> {
                    int q = (int) a[0];
                    Lcg rnd = new Lcg(a[1]);
                    int[][] pairs = new int[q][2];
                    for (int i = 0; i < q; i++) {
                        pairs[i][0] = 1 + (int) rnd.next(rm.n);
                        pairs[i][1] = 1 + (int) rnd.next(rm.n);
                    }
                    long[] exp = new long[2];
                    double[] sec = new double[2];
                    long[][] times = new long[2][q];
                    for (int k = 0; k < 2; k++) {
                        long t0 = System.nanoTime();
                        for (int i = 0; i < q; i++) {
                            long[] r = rm.search(pairs[i][0], pairs[i][1], k == 1, -1, 0);
                            exp[k] += r[1];
                            times[k][i] = r[0];
                        }
                        sec[k] = (System.nanoTime() - t0) / 1e9;
                    }
                    out.append("bench ").append(q).append(" queries: expanded dijkstra ").append(exp[0])
                       .append(", a-star ").append(exp[1]).append(", same times ")
                       .append(Arrays.equals(times[0], times[1]) ? "yes" : "NO").append("\n");
                    out.append(String.format("time: dijkstra %.0f ms, a-star %.0f ms%n", sec[0] * 1000, sec[1] * 1000));
                }
                default -> out.append("unknown command ").append(cmd).append("\n");
            }
        }
        System.out.print(out);
    }
}

// A task and room scheduler: one scenario file in, one report out.
// usage: java Scheduler SCENARIO      (the format is described in python/scheduler.py)
import java.io.*;
import java.util.*;

public class Scheduler {
    static List<long[]> tasks = new ArrayList<>();          // {hours}
    static List<String> names = new ArrayList<>();
    static List<int[]> deps = new ArrayList<>(), notboth = new ArrayList<>(), pins = new ArrayList<>();
    static int workers = 1, crews = 1;
    static List<Long> rooms = new ArrayList<>();
    static List<long[]> workshops = new ArrayList<>();      // {tutor, size, start, end}
    static List<long[]> gigs = new ArrayList<>();           // {deadline, pay}
    static List<String> calKind = new ArrayList<>();
    static List<long[]> calArgs = new ArrayList<>();
    static List<String> out = new ArrayList<>();

    static void read(String path) throws IOException {
        try (BufferedReader br = new BufferedReader(new FileReader(path))) {
            String line;
            while ((line = br.readLine()) != null) {
                String[] t = line.trim().split("\\s+");
                if (t[0].isEmpty() || t[0].startsWith("#")) continue;
                switch (t[0]) {
                    case "task" -> { tasks.add(new long[]{Long.parseLong(t[2])}); names.add(t[3]); }
                    case "dep" -> deps.add(new int[]{Integer.parseInt(t[1]), Integer.parseInt(t[2])});
                    case "workers" -> workers = Integer.parseInt(t[1]);
                    case "room" -> rooms.add(Long.parseLong(t[2]));
                    case "workshop" -> workshops.add(new long[]{Long.parseLong(t[2]), Long.parseLong(t[3]),
                            Long.parseLong(t[4]), Long.parseLong(t[5])});
                    case "notboth" -> notboth.add(new int[]{Integer.parseInt(t[1]), Integer.parseInt(t[2]),
                            Integer.parseInt(t[3]), Integer.parseInt(t[4])});
                    case "pin" -> pins.add(new int[]{Integer.parseInt(t[1]), Integer.parseInt(t[2])});
                    case "crews" -> crews = Integer.parseInt(t[1]);
                    case "gig" -> gigs.add(new long[]{Long.parseLong(t[2]), Long.parseLong(t[3])});
                    case "book", "cancel", "free", "blocks" -> {
                        long[] a = new long[t.length - 1];
                        for (int i = 1; i < t.length; i++) a[i - 1] = Long.parseLong(t[i]);
                        calKind.add(t[0]);
                        calArgs.add(a);
                    }
                    default -> throw new IllegalArgumentException("unknown line: " + line);
                }
            }
        }
    }

    static String join(List<Integer> v, String sep) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < v.size(); i++) sb.append(i > 0 ? sep : "").append(v.get(i));
        return sb.toString();
    }

    // ---------------------------------------------------------------- tasks: order, cycles, critical path

    static void sectionTasks() {
        int n = tasks.size(), w = workers;
        long[] dur = new long[n + 1];
        for (int v = 1; v <= n; v++) dur[v] = tasks.get(v - 1)[0];
        List<List<Integer>> succ = new ArrayList<>(), pred = new ArrayList<>();
        for (int v = 0; v <= n; v++) { succ.add(new ArrayList<>()); pred.add(new ArrayList<>()); }
        for (int[] d : deps) { succ.get(d[0]).add(d[1]); pred.get(d[1]).add(d[0]); }
        out.add(String.format("== tasks: %d tasks, %d rules", n, deps.size()));

        int[] indeg = new int[n + 1];                // Kahn's peeling, smallest ready task first
        PriorityQueue<Integer> ready = new PriorityQueue<>();
        for (int v = 1; v <= n; v++) if ((indeg[v] = pred.get(v).size()) == 0) ready.add(v);
        List<Integer> order = new ArrayList<>();
        while (!ready.isEmpty()) {
            int u = ready.poll();
            order.add(u);
            for (int v : succ.get(u)) if (--indeg[v] == 0) ready.add(v);
        }
        if (order.size() < n) {                      // walk backwards through tasks left after peeling
            boolean[] left = new boolean[n + 1];
            Arrays.fill(left, true);
            for (int v : order) left[v] = false;
            int v = 1;
            while (!left[v]) v++;
            int[] pos = new int[n + 1];
            Arrays.fill(pos, -1);
            List<Integer> walk = new ArrayList<>();
            while (pos[v] == -1) {
                pos[v] = walk.size();
                walk.add(v);
                int best = n + 1;
                for (int p : pred.get(v)) if (left[p]) best = Math.min(best, p);
                v = best;
            }
            List<Integer> cycle = new ArrayList<>(walk.subList(pos[v], walk.size()));
            Collections.reverse(cycle);
            Collections.rotate(cycle, -cycle.indexOf(Collections.min(cycle)));   // start at the smallest task
            cycle.add(cycle.get(0));
            out.add("cycle: " + join(cycle, " -> "));
            out.add(String.format("stuck: %d tasks can never start", n - order.size()));
            return;
        }
        out.add("order: " + join(order, " "));

        long[] es = new long[n + 1];
        for (int u : order) for (int v : succ.get(u)) es[v] = Math.max(es[v], es[u] + dur[u]);
        long length = 0;
        for (int v = 1; v <= n; v++) length = Math.max(length, es[v] + dur[v]);
        long[] lf = new long[n + 1];
        Arrays.fill(lf, length);
        for (int i = n - 1; i >= 0; i--) {
            int u = order.get(i);
            for (int v : succ.get(u)) lf[u] = Math.min(lf[u], lf[v] - dur[v]);
        }
        int end = 1;
        while (es[end] + dur[end] != length) end++;
        List<Integer> chain = new ArrayList<>(List.of(end));
        while (es[chain.get(chain.size() - 1)] > 0) {
            int c = chain.get(chain.size() - 1), best = n + 1;
            for (int p : pred.get(c)) if (es[p] + dur[p] == es[c]) best = Math.min(best, p);
            chain.add(best);
        }
        Collections.reverse(chain);
        StringBuilder chainNames = new StringBuilder();
        for (int v : chain) chainNames.append(' ').append(names.get(v - 1));
        out.add(String.format("critical path: %d h:", length) + chainNames);
        out.add("task          start  finish  latest  slack");
        for (int v = 1; v <= n; v++) {
            long ls = lf[v] - dur[v];
            out.add(String.format("%2d %-10s %5d %7d %7d %6d", v, names.get(v - 1), es[v], es[v] + dur[v], ls, ls - es[v]));
        }

        long[] rem = new long[n + 1];                // longest remaining path, backwards
        for (int i = n - 1; i >= 0; i--) {
            int u = order.get(i);
            long best = 0;
            for (int v : succ.get(u)) best = Math.max(best, rem[v]);
            rem[u] = dur[u] + best;
        }
        for (int v = 1; v <= n; v++) indeg[v] = pred.get(v).size();
        PriorityQueue<long[]> rq = new PriorityQueue<>((a, b) -> a[0] != b[0] ? Long.compare(b[0], a[0]) : Long.compare(a[1], b[1]));
        for (int v = 1; v <= n; v++) if (indeg[v] == 0) rq.add(new long[]{rem[v], v});
        PriorityQueue<Integer> freeW = new PriorityQueue<>();
        for (int k = 1; k <= w; k++) freeW.add(k);
        PriorityQueue<long[]> running = new PriorityQueue<>((a, b) -> a[0] != b[0] ? Long.compare(a[0], b[0])
                : a[1] != b[1] ? Long.compare(a[1], b[1]) : Long.compare(a[2], b[2]));   // (finish, worker, task)
        List<List<String>> log = new ArrayList<>();
        for (int k = 0; k <= w; k++) log.add(new ArrayList<>());
        long t = 0;
        int done = 0;
        while (done < n) {
            while (!freeW.isEmpty() && !rq.isEmpty()) {
                int v = (int) rq.poll()[1];
                int k = freeW.poll();
                log.get(k).add(v + "[" + t + "-" + (t + dur[v]) + "]");
                running.add(new long[]{t + dur[v], k, v});
            }
            t = running.peek()[0];
            while (!running.isEmpty() && running.peek()[0] == t) {
                long[] r = running.poll();
                done++;
                freeW.add((int) r[1]);
                for (int x : succ.get((int) r[2])) if (--indeg[x] == 0) rq.add(new long[]{rem[x], x});
            }
        }
        out.add(String.format("%d workers, longest remaining path first: finish at %d h", w, t));
        for (int k = 1; k <= w; k++) out.add("  worker " + k + ":" + (log.get(k).isEmpty() ? "" : " " + String.join(" ", log.get(k))));
    }

    // ---------------------------------------------------------------- workshops: 2-SAT day choice

    static List<List<Integer>> imp;

    static int[] scc(int m) {                        // Tarjan's algorithm without recursion
        int[] index = new int[m], low = new int[m], comp = new int[m];
        Arrays.fill(index, -1);
        boolean[] on = new boolean[m];
        ArrayDeque<Integer> stack = new ArrayDeque<>();
        int counter = 0, c = 0;
        for (int s = 0; s < m; s++) {
            if (index[s] != -1) continue;
            ArrayDeque<int[]> work = new ArrayDeque<>();
            work.push(new int[]{s, 0});
            index[s] = low[s] = counter++;
            stack.push(s);
            on[s] = true;
            while (!work.isEmpty()) {
                int[] top = work.peek();
                int u = top[0];
                if (top[1] < imp.get(u).size()) {
                    int v = imp.get(u).get(top[1]++);
                    if (index[v] == -1) {
                        index[v] = low[v] = counter++;
                        stack.push(v);
                        on[v] = true;
                        work.push(new int[]{v, 0});
                    } else if (on[v]) low[u] = Math.min(low[u], index[v]);
                } else {
                    work.pop();
                    if (!work.isEmpty()) low[work.peek()[0]] = Math.min(low[work.peek()[0]], low[u]);
                    if (low[u] == index[u]) {
                        while (true) {
                            int v = stack.pop();
                            on[v] = false;
                            comp[v] = c;
                            if (v == u) break;
                        }
                        c++;
                    }
                }
            }
        }
        return comp;
    }

    // Set literal 'start' and everything it implies; on a conflict undo and return false.
    static boolean propagate(int start, boolean[] val) {
        if (val[start ^ 1]) return false;
        List<Integer> newly = new ArrayList<>();
        ArrayDeque<Integer> q = new ArrayDeque<>(List.of(start));
        if (!val[start]) { val[start] = true; newly.add(start); }
        while (!q.isEmpty()) {
            int u = q.poll();
            for (int v : imp.get(u)) {
                if (val[v ^ 1]) {
                    for (int x : newly) val[x] = false;
                    return false;
                }
                if (!val[v]) { val[v] = true; newly.add(v); q.add(v); }
            }
        }
        return true;
    }

    static int lit(int i, int d) { return 2 * i + d - 1; }

    static void notBoth(int p, int q) { imp.get(p).add(q ^ 1); imp.get(q).add(p ^ 1); }

    static int[] sectionWorkshops() {
        int n = workshops.size();
        out.add(String.format("== workshops: %d workshops, 2 days", n));
        imp = new ArrayList<>();
        for (int i = 0; i < 2 * n; i++) imp.add(new ArrayList<>());
        int clashes = 0;
        for (int i = 0; i < n; i++)
            for (int j = i + 1; j < n; j++) {
                long[] a = workshops.get(i), b = workshops.get(j);
                if (a[0] == b[0] && a[2] < b[3] && b[2] < a[3]) {
                    clashes++;
                    notBoth(lit(i, 1), lit(j, 1));
                    notBoth(lit(i, 2), lit(j, 2));
                }
            }
        for (int[] r : notboth) notBoth(lit(r[0] - 1, r[1]), lit(r[2] - 1, r[3]));
        for (int[] p : pins) imp.get(lit(p[0] - 1, p[1]) ^ 1).add(lit(p[0] - 1, p[1]));
        out.add(String.format("rules: %d tutor clashes, %d not-both rules, %d pins", clashes, notboth.size(), pins.size()));
        int[] comp = scc(2 * n);
        for (int i = 0; i < n; i++)
            if (comp[2 * i] == comp[2 * i + 1]) {
                out.add(String.format("no plan: workshop %d on day 1 forces day 2 and day 2 forces day 1", i + 1));
                return null;
            }
        boolean[] val = new boolean[2 * n];          // the plan: day 1 whenever it still works
        for (int i = 0; i < n; i++)
            if (!val[2 * i] && !val[2 * i + 1] && !propagate(lit(i, 1), val)) propagate(lit(i, 2), val);
        int[] day = new int[n];
        StringBuilder plan = new StringBuilder("plan:  "), forced = new StringBuilder("forced:");
        for (int i = 0; i < n; i++) {
            day[i] = val[2 * i] ? 1 : 2;
            int f = 0;
            for (int d = 1; d <= 2; d++) if (!propagate(lit(i, 3 - d), new boolean[2 * n])) f = d;
            plan.append(' ').append(i + 1).append(':').append(day[i]);
            forced.append(' ').append(i + 1).append(':').append(f == 0 ? "-" : String.valueOf(f));
        }
        out.add(plan.toString());
        out.add(forced.toString());
        return day;
    }

    // ---------------------------------------------------------------- rooms: best fit with a heap and an ordered set

    static void sectionRooms(int[] day) {
        for (int d = 1; d <= 2; d++) {
            List<Integer> todo = new ArrayList<>();
            for (int i = 0; i < workshops.size(); i++) if (day[i] == d) todo.add(i);
            todo.sort((a, b) -> workshops.get(a)[2] != workshops.get(b)[2]
                    ? Long.compare(workshops.get(a)[2], workshops.get(b)[2]) : Integer.compare(a, b));
            TreeSet<long[]> free = new TreeSet<>((a, b) -> a[0] != b[0] ? Long.compare(a[0], b[0]) : Long.compare(a[1], b[1]));
            for (int r = 0; r < rooms.size(); r++) free.add(new long[]{rooms.get(r), r + 1});   // (seats, room)
            PriorityQueue<long[]> busy = new PriorityQueue<>((a, b) -> a[0] != b[0] ? Long.compare(a[0], b[0]) : Long.compare(a[1], b[1]));
            List<String> placed = new ArrayList<>();
            List<Integer> away = new ArrayList<>();
            for (int i : todo) {
                long[] w = workshops.get(i);
                while (!busy.isEmpty() && busy.peek()[0] <= w[2]) {
                    int r = (int) busy.poll()[1];
                    free.add(new long[]{rooms.get(r - 1), r});
                }
                long[] fit = free.ceiling(new long[]{w[1], 0});   // fewest seats that fit
                if (fit == null) { away.add(i + 1); continue; }
                free.remove(fit);
                busy.add(new long[]{w[3], fit[1]});
                placed.add((i + 1) + "->" + fit[1]);
            }
            List<long[]> events = new ArrayList<>();
            for (int i : todo) { events.add(new long[]{workshops.get(i)[2], 1}); events.add(new long[]{workshops.get(i)[3], -1}); }
            events.sort((a, b) -> a[0] != b[0] ? Long.compare(a[0], b[0]) : Long.compare(a[1], b[1]));   // ends first at a tie
            int peak = 0, cur = 0;
            for (long[] e : events) peak = Math.max(peak, cur += (int) e[1]);
            Collections.sort(away);
            out.add(String.format("== rooms, day %d: %d workshops, at most %d at once", d, todo.size(), peak));
            out.add("placed: " + (placed.isEmpty() ? "none" : String.join(" ", placed)));
            out.add("turned away: " + (away.isEmpty() ? "none" : join(away, " ")));
        }
    }

    // ---------------------------------------------------------------- gigs: deadlines and pay with union-find

    static int[] parent;

    static int find(int x) {
        while (parent[x] != x) x = parent[x] = parent[parent[x]];
        return x;
    }

    static void sectionGigs() {
        int g = gigs.size(), k = crews;
        out.add(String.format("== gigs: %d one-day gigs, %d crews per day", g, k));
        long maxD = 0;
        for (long[] x : gigs) maxD = Math.max(maxD, x[0]);
        int top = (int) Math.min(maxD, g);           // no plan needs more than g days
        parent = new int[top + 1];
        int[] used = new int[top + 1];
        for (int i = 0; i <= top; i++) parent[i] = i;
        Integer[] idx = new Integer[g];
        for (int i = 0; i < g; i++) idx[i] = i;
        Arrays.sort(idx, (a, b) -> gigs.get(a)[1] != gigs.get(b)[1] ? Long.compare(gigs.get(b)[1], gigs.get(a)[1]) : Integer.compare(a, b));
        TreeMap<Integer, Integer> when = new TreeMap<>();
        long total = 0;
        for (int i : idx) {
            int d = find((int) Math.min(gigs.get(i)[0], top));
            if (d == 0) continue;
            when.put(i + 1, d);
            total += gigs.get(i)[1];
            if (++used[d] == k) parent[d] = d - 1;   // the day is full: skip it from now on
        }
        out.add(String.format("pay %d from %d gigs", total, when.size()));
        StringBuilder sb = new StringBuilder("days:");
        for (var e : when.entrySet()) sb.append(' ').append(e.getKey()).append('@').append(e.getValue());
        out.add(sb.toString());
    }

    // ---------------------------------------------------------------- main hall calendar: an ordered map

    static void sectionCalendar() {
        out.add(String.format("== main hall calendar: %d lines", calKind.size()));
        TreeMap<Long, long[]> at = new TreeMap<>();  // start -> {end, booking number}
        HashMap<Integer, long[]> span = new HashMap<>();   // booking number -> {start, end} while active
        int count = 0, touching = 0;
        for (int li = 0; li < calKind.size(); li++) {
            String kind = calKind.get(li);
            long[] a = calArgs.get(li);
            if (kind.equals("book")) {
                count++;
                long s = a[0], e = a[1];
                var before = at.lowerEntry(e);       // the last booking that starts before e
                if (before != null && before.getValue()[0] > s) {
                    out.add(String.format("book %d %d: refused, clashes with #%d", s, e, before.getValue()[1]));
                    continue;
                }
                if (before != null && before.getValue()[0] == s) touching++;
                if (at.containsKey(e)) touching++;
                at.put(s, new long[]{e, count});
                span.put(count, new long[]{s, e});
                out.add(String.format("book %d %d: booking #%d", s, e, count));
            } else if (kind.equals("cancel")) {
                int j = (int) a[0];
                long[] se = span.remove(j);
                if (se == null) { out.add(String.format("cancel #%d: not active", j)); continue; }
                var before = at.lowerEntry(se[0]);
                if (before != null && before.getValue()[0] == se[0]) touching--;
                if (at.containsKey(se[1])) touching--;
                at.remove(se[0]);
                out.add(String.format("cancel #%d: freed %d %d", j, se[0], se[1]));
            } else if (kind.equals("free")) {
                long t = a[0], length = a[1], u = t;
                var cover = at.floorEntry(u);        // a booking that starts at or before u may cover u
                if (cover != null && cover.getValue()[0] > u) u = cover.getValue()[0];
                var it = at.higherEntry(t);
                while (it != null && it.getKey() < u + length) {
                    u = Math.max(u, it.getValue()[0]);   // the gap before this booking is too short
                    it = at.higherEntry(it.getKey());
                }
                out.add(String.format("free %d %d: from %d", t, length, u));
            } else {
                out.add(String.format("blocks: %d from %d bookings", at.size() - touching, at.size()));
            }
        }
    }

    public static void main(String[] args) throws IOException {
        read(args[0]);
        if (!tasks.isEmpty()) sectionTasks();
        if (!workshops.isEmpty()) {
            int[] day = sectionWorkshops();
            if (day != null && !rooms.isEmpty()) sectionRooms(day);
        }
        if (!gigs.isEmpty()) sectionGigs();
        if (!calKind.isEmpty()) sectionCalendar();
        StringBuilder sb = new StringBuilder();
        for (String l : out) sb.append(l).append('\n');
        System.out.print(sb);
    }
}

// Randomized differential test: every container runs the same seeded operations
// as the standard library's container, and every answer is compared.
// Usage: java DiffTest [seed] [--break-heap]
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Map;
import java.util.Objects;
import java.util.PriorityQueue;
import java.util.TreeMap;
import lib.BinaryHeap;
import lib.DynArray;
import lib.Rng;
import lib.TreapMap;
import lib.UnionFind;

public class DiffTest {
    static final class Report {
        final String name;
        long ops, checks, mismatches, firstBad = -1;
        String extra = "";
        Report(String name) { this.name = name; }
        void check(boolean ok, long step) {
            checks++;
            if (!ok && mismatches++ == 0) firstBad = step;
        }
    }

    static Report testArray(long seed) {
        Report rep = new Report("DynArray");
        Rng rng = new Rng(seed);
        DynArray<Long> mine = new DynArray<>();
        ArrayList<Long> ref = new ArrayList<>();
        final int N = 200000;
        for (int step = 0; step < N; step++) {
            long r = rng.below(10);
            long pushCut = (step / 25000) % 2 == 0 ? 5 : 2;  // growing and shrinking phases
            if (r < pushCut) {
                long x = rng.below(1000000000);
                mine.push(x); ref.add(x);
            } else if (r < 7) {
                if (!ref.isEmpty()) rep.check(mine.pop().equals(ref.remove(ref.size() - 1)), step);
            } else if (r < 8) {
                if (!ref.isEmpty()) { int i = (int) rng.below(ref.size()); rep.check(mine.get(i).equals(ref.get(i)), step); }
            } else if (!ref.isEmpty()) {
                int i = (int) rng.below(ref.size());
                long x = rng.below(1000000000);
                mine.set(i, x); ref.set(i, x);
            }
            rep.check(mine.size() == ref.size(), step);
        }
        rep.ops = N;
        rep.extra = "size " + mine.size() + "  capacity " + mine.capacity() + "  copies " + mine.copies();
        return rep;
    }

    static Report testMap(long seed) {
        Report rep = new Report("HashMap");
        Rng rng = new Rng(seed);
        lib.HashMap<Long, Long> mine = new lib.HashMap<>();
        java.util.HashMap<Long, Long> ref = new java.util.HashMap<>();
        final int N = 200000;
        for (int step = 0; step < N; step++) {
            long r = rng.below(10);
            // one key in four differs only in its high bits: bad for an unmixed hash
            long k = rng.below(4) == 0 ? rng.below(4096) << 20 : rng.below(5000);
            if (r < 4) {
                long v = rng.below(1000000000);
                mine.put(k, v); ref.put(k, v);
            } else if (r < 7) {
                rep.check(Objects.equals(mine.get(k), ref.get(k)), step);
            } else {
                rep.check(mine.remove(k) == (ref.remove(k) != null), step);
            }
            rep.check(mine.size() == ref.size(), step);
        }
        rep.ops = N;
        rep.extra = "size " + mine.size() + "  buckets " + mine.buckets() + "  resizes " + mine.resizes();
        return rep;
    }

    record Job(long value, long id) {}

    // larger value first; on a tie, the older job (smaller id)
    static final Comparator<Job> BEFORE =
        Comparator.comparingLong(Job::value).reversed().thenComparingLong(Job::id);

    static Report testHeap(long seed) {
        Report rep = new Report("BinaryHeap");
        Rng rng = new Rng(seed);
        BinaryHeap<Job> mine = new BinaryHeap<>(BEFORE);
        PriorityQueue<Job> ref = new PriorityQueue<>(BEFORE);  // a min-heap under the comparator
        final int N = 200000;
        long pops = 0;
        for (int step = 0; step < N; step++) {
            long r = rng.below(10);
            if (r < 5) {
                Job j = new Job(rng.below(1000), step);
                mine.push(j); ref.add(j);
            } else if (r < 8) {
                if (!ref.isEmpty()) { rep.check(mine.pop().equals(ref.poll()), step); pops++; }
            } else if (!ref.isEmpty()) {
                rep.check(mine.peek().equals(ref.peek()), step);
            }
            rep.check(mine.size() == ref.size(), step);
        }
        rep.ops = N;
        rep.extra = "pops " + pops + "  size " + mine.size();
        return rep;
    }

    static Report testTree(long seed) {
        Report rep = new Report("TreapMap");
        Rng rng = new Rng(seed);
        TreapMap<Long, Long> mine = new TreapMap<>();
        TreeMap<Long, Long> ref = new TreeMap<>();
        final int N = 50000;
        for (int step = 0; step < N; step++) {
            long r = rng.below(12);
            if (r < 3) {
                long k = rng.below(5000), v = rng.below(1000000000);
                mine.put(k, v); ref.put(k, v);
            } else if (r < 5) {
                long k = rng.below(5000);
                rep.check(Objects.equals(mine.get(k), ref.get(k)), step);
            } else if (r < 7) {
                long k = rng.below(5000);
                rep.check(mine.remove(k) == (ref.remove(k) != null), step);
            } else if (r < 9) {
                long k = rng.below(5200);
                rep.check(Objects.equals(mine.floor(k), ref.floorKey(k)), step);
            } else if (r < 11) {
                long k = rng.below(5200);
                rep.check(Objects.equals(mine.ceiling(k), ref.ceilingKey(k)), step);
            } else if (!ref.isEmpty()) {
                int i = (int) rng.below(ref.size());
                Long want = null;
                int seen = 0;
                for (Map.Entry<Long, Long> e : ref.entrySet())  // TreeMap has no k-th: walk
                    if (seen++ == i) { want = e.getKey(); break; }
                rep.check(mine.kth(i).equals(want), step);
            }
            rep.check(mine.size() == ref.size(), step);
        }
        rep.ops = N;
        rep.extra = "size " + mine.size() + "  height " + mine.height();
        return rep;
    }

    // The library has no union-find, so the oracle is the obvious one:
    // a group label per element, relabelling the smaller group on a union.
    static final class QuickFind {
        final int[] label;
        final ArrayList<ArrayList<Integer>> members = new ArrayList<>();
        int groups;
        QuickFind(int n) {
            label = new int[n];
            for (int i = 0; i < n; i++) {
                label[i] = i;
                ArrayList<Integer> one = new ArrayList<>();
                one.add(i);
                members.add(one);
            }
            groups = n;
        }
        boolean union(int a, int b) {
            int la = label[a], lb = label[b];
            if (la == lb) return false;
            if (members.get(la).size() < members.get(lb).size()) { int t = la; la = lb; lb = t; }
            for (int x : members.get(lb)) { label[x] = la; members.get(la).add(x); }
            members.get(lb).clear();
            groups--;
            return true;
        }
    }

    static Report testUnionFind(long seed) {
        Report rep = new Report("UnionFind");
        Rng rng = new Rng(seed);
        final int n = 20000;
        UnionFind mine = new UnionFind(n);
        QuickFind ref = new QuickFind(n);
        final int N = 60000;
        for (int step = 0; step < N; step++) {
            long r = rng.below(4);
            if (r == 3) { rep.check(mine.groups() == ref.groups, step); continue; }
            int a = (int) rng.below(n);
            if (r == 2) { rep.check(mine.size(a) == ref.members.get(ref.label[a]).size(), step); continue; }
            int b = (int) rng.below(n);
            if (r == 0) rep.check(mine.union(a, b) == ref.union(a, b), step);
            else rep.check(mine.same(a, b) == (ref.label[a] == ref.label[b]), step);
        }
        rep.ops = N;
        rep.extra = "groups " + mine.groups();
        return rep;
    }

    public static void main(String[] args) {
        long seed = 2026;
        for (String a : args) {
            if (a.equals("--break-heap")) BinaryHeap.breakHeap = true;
            else seed = Long.parseUnsignedLong(a);
        }
        System.out.println("seed " + Long.toUnsignedString(seed));
        Report[] reps = {testArray(seed * 10 + 1), testMap(seed * 10 + 2), testHeap(seed * 10 + 3),
                         testTree(seed * 10 + 4), testUnionFind(seed * 10 + 5)};
        int bad = 0;
        StringBuilder out = new StringBuilder();
        for (Report r : reps) {
            out.append(String.format("%-10s ops %6d  checks %6d  mismatches %d  %s%n",
                                     r.name, r.ops, r.checks, r.mismatches, r.extra));
            if (r.mismatches > 0) { bad++; out.append("  first mismatch at op " + r.firstBad + "\n"); }
        }
        out.append(bad == 0 ? "all 5 containers agree with the built-ins\n"
                            : bad + " container(s) disagree with the built-ins\n");
        System.out.print(out);
        System.exit(bad == 0 ? 0 : 1);
    }
}

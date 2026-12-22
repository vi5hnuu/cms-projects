// Runs the command script in data/commands.txt through the library.
// Usage: java Demo < ../data/commands.txt
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.util.Comparator;
import lib.BinaryHeap;
import lib.DynArray;
import lib.HashMap;
import lib.TreapMap;
import lib.UnionFind;

public class Demo {
    static String opt(Long x) { return x == null ? "none" : x.toString(); }

    public static void main(String[] args) throws IOException {
        DynArray<Long> arr = new DynArray<>();
        HashMap<Long, Long> map = new HashMap<>();
        BinaryHeap<Long> heap = new BinaryHeap<>(Comparator.naturalOrder());  // smallest on top
        TreapMap<Long, Long> tree = new TreapMap<>();
        UnionFind uf = null;
        BufferedReader in = new BufferedReader(new InputStreamReader(System.in));
        StringBuilder out = new StringBuilder();
        for (String line; (line = in.readLine()) != null; ) {
            if (line.isEmpty() || line.startsWith("#")) continue;
            String[] w = line.trim().split("\\s+");
            String box = w[0], op = w[1], res = null;
            long a = w.length > 2 ? Long.parseLong(w[2]) : 0, b = w.length > 3 ? Long.parseLong(w[3]) : 0;
            switch (box) {
                case "array" -> {
                    switch (op) {
                        case "push" -> arr.push(a);
                        case "set" -> arr.set((int) a, b);
                        case "get" -> res = arr.get((int) a).toString();
                        case "pop" -> res = arr.isEmpty() ? "none" : arr.pop().toString();
                        case "size" -> res = "" + arr.size();
                        case "capacity" -> res = "" + arr.capacity();
                        case "copies" -> res = "" + arr.copies();
                    }
                }
                case "map" -> {
                    switch (op) {
                        case "put" -> map.put(a, b);
                        case "get" -> res = opt(map.get(a));
                        case "remove" -> res = "" + map.remove(a);
                        case "size" -> res = "" + map.size();
                    }
                }
                case "heap" -> {
                    switch (op) {
                        case "push" -> heap.push(a);
                        case "peek" -> res = heap.isEmpty() ? "none" : heap.peek().toString();
                        case "pop" -> res = heap.isEmpty() ? "none" : heap.pop().toString();
                        case "size" -> res = "" + heap.size();
                    }
                }
                case "tree" -> {
                    switch (op) {
                        case "put" -> tree.put(a, b);
                        case "get" -> res = opt(tree.get(a));
                        case "remove" -> res = "" + tree.remove(a);
                        case "floor" -> res = opt(tree.floor(a));
                        case "ceiling" -> res = opt(tree.ceiling(a));
                        case "kth" -> res = a < tree.size() ? tree.kth((int) a).toString() : "none";
                        case "size" -> res = "" + tree.size();
                    }
                }
                case "uf" -> {
                    switch (op) {
                        case "init" -> uf = new UnionFind((int) a);
                        case "union" -> res = "" + uf.union((int) a, (int) b);
                        case "same" -> res = "" + uf.same((int) a, (int) b);
                        case "size" -> res = "" + uf.size((int) a);
                        case "groups" -> res = "" + uf.groups();
                    }
                }
            }
            if (res != null) out.append(line).append(" -> ").append(res).append('\n');
        }
        System.out.print(out);
    }
}

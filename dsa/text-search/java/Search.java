// A small text search engine: inverted index with positions, AND/OR and phrase queries,
// trie autocomplete, BM25 top-k with a heap, fuzzy lookup by edit distance on the trie,
// and near-duplicate groups from rolling-hash shingles. Standard library only.
//
//   javac -d out Search.java
//   java -cp out Search ../data/docs.txt < ../data/queries.txt
import java.io.*;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

public class Search {
    // ------------------------------------------------------------ tokens
    static List<String> tokenize(String text) {        // lower-case runs of ASCII letters and digits
        List<String> words = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        for (char ch : (text + " ").toCharArray()) {
            char c = (ch >= 'A' && ch <= 'Z') ? (char) (ch - 'A' + 'a') : ch;
            if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')) cur.append(c);
            else if (cur.length() > 0) { words.add(cur.toString()); cur.setLength(0); }
        }
        return words;
    }

    // ------------------------------------------------------------ trie of the vocabulary
    static class Trie {
        List<int[]> next = new ArrayList<>();          // children: '0'..'9' then 'a'..'z'
        List<Long> count = new ArrayList<>();          // occurrences of the word ending at this node
        Trie() { newNode(); }
        int newNode() {
            int[] a = new int[36];
            Arrays.fill(a, -1);
            next.add(a);
            count.add(0L);
            return next.size() - 1;
        }
        static int slot(char c) { return c <= '9' ? c - '0' : c - 'a' + 10; }
        static char letter(int s) { return s < 10 ? (char) ('0' + s) : (char) ('a' + s - 10); }
        void add(String w) {
            int u = 0;
            for (char c : w.toCharArray()) {
                int s = slot(c);
                if (next.get(u)[s] < 0) { int v = newNode(); next.get(u)[s] = v; }
                u = next.get(u)[s];
            }
            count.set(u, count.get(u) + 1);
        }
        int find(String p) {
            int u = 0;
            for (char c : p.toCharArray()) {
                if (!((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9'))) return -1;
                u = next.get(u)[slot(c)];
                if (u < 0) return -1;
            }
            return u;
        }
    }

    // ------------------------------------------------------------ the engine
    record Posting(int doc, List<Integer> pos) {}
    record DocPositions(int doc, List<Integer> starts) {}
    record WordCount(String word, long count) {}
    record DocScore(int doc, double score) {}

    Map<String, List<Posting>> index = new HashMap<>();   // word -> postings sorted by doc
    List<List<String>> docs = new ArrayList<>();          // docs.get(d - 1) = tokens of document d
    long totalTokens = 0;
    Trie trie = new Trie();

    void add(String text) {
        List<String> words = tokenize(text);
        docs.add(words);
        int d = docs.size();
        for (int p = 0; p < words.size(); p++) {
            List<Posting> list = index.computeIfAbsent(words.get(p), k -> new ArrayList<>());
            if (list.isEmpty() || list.get(list.size() - 1).doc() != d) list.add(new Posting(d, new ArrayList<>()));
            list.get(list.size() - 1).pos().add(p);      // new docs get the largest id: an append keeps order
            trie.add(words.get(p));
        }
        totalTokens += words.size();
    }

    List<Posting> postings(String w) { return index.getOrDefault(w, List.of()); }

    List<Integer> docsOf(String w) {
        List<Integer> out = new ArrayList<>();
        for (Posting p : postings(w)) out.add(p.doc());
        return out;
    }

    static List<Integer> intersect(List<Integer> a, List<Integer> b) {
        List<Integer> out = new ArrayList<>();
        int i = 0, j = 0;
        while (i < a.size() && j < b.size()) {
            int x = a.get(i), y = b.get(j);
            if (x == y) { out.add(x); i++; j++; }
            else if (x < y) i++;
            else j++;
        }
        return out;
    }

    static List<Integer> unite(List<Integer> a, List<Integer> b) {
        List<Integer> out = new ArrayList<>();
        int i = 0, j = 0;
        while (i < a.size() || j < b.size()) {
            if (j == b.size() || (i < a.size() && a.get(i) < b.get(j))) out.add(a.get(i++));
            else if (i == a.size() || b.get(j) < a.get(i)) out.add(b.get(j++));
            else { out.add(a.get(i)); i++; j++; }
        }
        return out;
    }

    List<Integer> andQuery(List<String> words) {
        List<List<Integer>> lists = new ArrayList<>();
        for (String w : words) lists.add(docsOf(w));
        lists.sort(Comparator.comparingInt(List::size));  // List.sort is stable
        List<Integer> r = lists.get(0);
        for (int k = 1; k < lists.size() && !r.isEmpty(); k++) r = intersect(r, lists.get(k));
        return r;
    }

    List<Integer> orQuery(List<String> words) {
        List<Integer> r = new ArrayList<>();
        for (String w : words) r = unite(r, docsOf(w));
        return r;
    }

    List<DocPositions> phrase(List<String> words) {
        List<DocPositions> cand = new ArrayList<>();
        for (Posting p : postings(words.get(0))) cand.add(new DocPositions(p.doc(), p.pos()));
        for (int k = 1; k < words.size() && !cand.isEmpty(); k++) {
            List<Posting> nxt = postings(words.get(k));
            List<DocPositions> kept = new ArrayList<>();
            int i = 0, j = 0;
            while (i < cand.size() && j < nxt.size()) {
                int da = cand.get(i).doc(), db = nxt.get(j).doc();
                if (da < db) i++;
                else if (da > db) j++;
                else {
                    List<Integer> a = cand.get(i).starts(), b = nxt.get(j).pos(), starts = new ArrayList<>();
                    int x = 0, y = 0;
                    while (x < a.size() && y < b.size()) {
                        int s = a.get(x) + k, t = b.get(y);
                        if (s == t) { starts.add(a.get(x)); x++; y++; }
                        else if (s < t) x++;
                        else y++;
                    }
                    if (!starts.isEmpty()) kept.add(new DocPositions(da, starts));
                    i++; j++;
                }
            }
            cand = kept;
        }
        return cand;
    }

    // up to k words starting with p: most frequent first, then alphabetical
    List<WordCount> prefix(String p, int k) {
        Comparator<WordCount> better = (a, b) -> a.count() != b.count() ? Long.compare(b.count(), a.count()) : a.word().compareTo(b.word());
        PriorityQueue<WordCount> heap = new PriorityQueue<>(better.reversed());   // head = worst kept word
        int start = trie.find(p);
        if (start >= 0 && k > 0) {
            Deque<Object[]> stack = new ArrayDeque<>();
            stack.push(new Object[]{start, p});
            while (!stack.isEmpty()) {
                Object[] top = stack.pop();
                int u = (Integer) top[0];
                String w = (String) top[1];
                long c = trie.count.get(u);
                if (c > 0) {
                    heap.add(new WordCount(w, c));
                    if (heap.size() > k) heap.poll();
                }
                int[] ch = trie.next.get(u);
                for (int s = 35; s >= 0; s--) if (ch[s] >= 0) stack.push(new Object[]{ch[s], w + Trie.letter(s)});
            }
        }
        List<WordCount> out = new ArrayList<>();
        while (!heap.isEmpty()) out.add(heap.poll());
        Collections.reverse(out);
        return out;
    }

    // BM25 with k1 = 1.2, b = 0.75; each distinct query word counted once
    List<DocScore> top(List<String> words, int k) {
        final double K1 = 1.2, B = 0.75;
        int n = docs.size();
        double avgdl = n == 0 ? 0.0 : (double) totalTokens / n;
        double[] acc = new double[n + 1];
        List<Integer> touched = new ArrayList<>();
        List<String> seen = new ArrayList<>();
        for (String w : words) {
            if (seen.contains(w)) continue;
            seen.add(w);
            List<Posting> pl = postings(w);
            if (pl.isEmpty()) continue;
            double df = pl.size();
            double idf = Math.log(1.0 + (n - df + 0.5) / (df + 0.5));
            for (Posting p : pl) {
                double tf = p.pos().size(), dl = docs.get(p.doc() - 1).size();
                if (acc[p.doc()] == 0.0) touched.add(p.doc());
                acc[p.doc()] += idf * (tf * (K1 + 1)) / (tf + K1 * (1 - B + B * dl / avgdl));
            }
        }
        Comparator<DocScore> better = (a, b) -> a.score() != b.score() ? Double.compare(b.score(), a.score()) : Integer.compare(a.doc(), b.doc());
        PriorityQueue<DocScore> heap = new PriorityQueue<>(better.reversed());
        for (int d : touched) {
            heap.add(new DocScore(d, acc[d]));
            if (heap.size() > k) heap.poll();
        }
        List<DocScore> out = new ArrayList<>();
        while (!heap.isEmpty()) out.add(heap.poll());
        Collections.reverse(out);
        return out;
    }

    // the vocabulary word nearest to q by edit distance (then most frequent, then alphabetical)
    int bestDist;
    long bestCount;
    String bestWord;

    void fuzzyWalk(int u, StringBuilder w, int[] row, String q) {
        long c = trie.count.get(u);
        if (c > 0) {
            int d = row[row.length - 1];
            String word = w.toString();
            if (d < bestDist || (d == bestDist && (c > bestCount || (c == bestCount && word.compareTo(bestWord) < 0)))) {
                bestDist = d;
                bestCount = c;
                bestWord = word;
            }
        }
        int min = Integer.MAX_VALUE;
        for (int v : row) min = Math.min(min, v);
        if (min > bestDist) return;                        // every longer word is worse
        int[] ch = trie.next.get(u);
        for (int s = 0; s < 36; s++) {
            if (ch[s] < 0) continue;
            char letter = Trie.letter(s);
            int[] nr = new int[row.length];
            nr[0] = row[0] + 1;
            for (int j = 1; j < row.length; j++)
                nr[j] = Math.min(Math.min(row[j] + 1, nr[j - 1] + 1), row[j - 1] + (q.charAt(j - 1) == letter ? 0 : 1));
            w.append(letter);
            fuzzyWalk(ch[s], w, nr, q);
            w.setLength(w.length() - 1);
        }
    }

    void fuzzy(String q) {
        bestDist = 1 << 30;
        bestCount = 0;
        bestWord = "";
        int[] row = new int[q.length() + 1];
        for (int j = 0; j <= q.length(); j++) row[j] = j;
        fuzzyWalk(0, new StringBuilder(), row, q);
    }

    // groups of documents whose k-word shingle sets have Jaccard similarity >= num/den
    static final long MOD = (1L << 61) - 1, BASE = 1000003;

    static long mulmod(long a, long b) {                   // a, b < 2^61, so the product fits in 122 bits
        long hi = Math.multiplyHigh(a, b), lo = a * b;
        long r = ((hi << 3) | (lo >>> 61)) + (lo & MOD);
        return r >= MOD ? r - MOD : r;
    }

    List<List<Integer>> dupes(int k, long num, long den) {
        Map<String, Long> wordId = new HashMap<>();           // ids by first appearance
        for (List<String> doc : docs) for (String w : doc) wordId.putIfAbsent(w, (long) wordId.size() + 1);
        long top = 1;                                         // BASE^(k-1)
        for (int i = 1; i < k; i++) top = mulmod(top, BASE);
        int n = docs.size();
        long[] size = new long[n + 1];
        Map<Long, List<Integer>> byShingle = new HashMap<>();  // shingle -> docs holding it
        for (int d = 1; d <= n; d++) {
            List<String> doc = docs.get(d - 1);
            if (doc.size() < k) continue;
            Set<Long> mine = new HashSet<>();
            long h = 0;
            for (int i = 0; i < doc.size(); i++) {
                if (i >= k) h = (h + MOD - mulmod(wordId.get(doc.get(i - k)), top)) % MOD;   // drop the oldest word
                h = (mulmod(h, BASE) + wordId.get(doc.get(i))) % MOD;                         // take the next word
                if (i >= k - 1 && mine.add(h)) byShingle.computeIfAbsent(h, x -> new ArrayList<>()).add(d);
            }
            size[d] = mine.size();
        }
        Map<Long, Long> shared = new HashMap<>();              // a * (n + 1) + b -> shingles in common
        for (List<Integer> list : byShingle.values())
            for (int i = 0; i < list.size(); i++)
                for (int j = i + 1; j < list.size(); j++) shared.merge((long) list.get(i) * (n + 1) + list.get(j), 1L, Long::sum);
        int[] parent = new int[n + 1];
        for (int d = 0; d <= n; d++) parent[d] = d;
        for (Map.Entry<Long, Long> e : shared.entrySet()) {
            int a = (int) (e.getKey() / (n + 1)), b = (int) (e.getKey() % (n + 1));
            long c = e.getValue(), uni = size[a] + size[b] - c;
            if (c * den >= num * uni) {
                int ra = root(parent, a), rb = root(parent, b);
                if (ra != rb) parent[Math.max(ra, rb)] = Math.min(ra, rb);
            }
        }
        TreeMap<Integer, List<Integer>> groups = new TreeMap<>();
        for (int d = 1; d <= n; d++) groups.computeIfAbsent(root(parent, d), x -> new ArrayList<>()).add(d);
        List<List<Integer>> out = new ArrayList<>();
        for (List<Integer> g : groups.values()) if (g.size() > 1) out.add(g);
        return out;
    }

    static int root(int[] parent, int x) {
        while (parent[x] != x) x = parent[x] = parent[parent[x]];
        return x;
    }

    String stats() {
        long post = 0, pos = 0;
        for (List<Posting> list : index.values()) {
            post += list.size();
            for (Posting p : list) pos += p.pos().size();
        }
        return "docs " + docs.size() + ", words " + index.size() + ", postings " + post + ", positions " + pos
                + ", trie nodes " + trie.next.size();
    }

    static String joinDocs(List<Integer> v) {
        if (v.isEmpty()) return "(none)";
        StringBuilder s = new StringBuilder();
        for (int i = 0; i < v.size(); i++) s.append(i > 0 ? " " : "").append(v.get(i));
        return s.toString();
    }

    static String fixed3(double x) {                          // like C's %.3f: exact value, ties to even
        return new BigDecimal(x).setScale(3, RoundingMode.HALF_EVEN).toPlainString();
    }

    public static void main(String[] args) throws IOException {
        if (args.length < 1) { System.err.println("usage: Search DOCS < COMMANDS"); System.exit(2); }
        Search e = new Search();
        for (String line : Files.readAllLines(Path.of(args[0]), StandardCharsets.UTF_8))
            if (!line.isEmpty() && line.charAt(0) != '#') e.add(line);
        BufferedReader in = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
        StringBuilder out = new StringBuilder();
        String line;
        while ((line = in.readLine()) != null) {
            if (line.isEmpty() || line.charAt(0) == '#') continue;
            StringTokenizer tk = new StringTokenizer(line);
            String op = tk.nextToken();
            String rest = line.substring(line.indexOf(op) + op.length());
            out.append("> ").append(line).append("\n");
            switch (op) {
                case "and", "or" -> {
                    List<String> w = tokenize(rest);
                    out.append(w.isEmpty() ? "(none)" : joinDocs(op.equals("and") ? e.andQuery(w) : e.orQuery(w))).append("\n");
                }
                case "phrase" -> {
                    List<String> w = tokenize(rest);
                    List<DocPositions> r = w.isEmpty() ? List.of() : e.phrase(w);
                    if (r.isEmpty()) out.append("(none)");
                    for (int i = 0; i < r.size(); i++) {
                        out.append(i > 0 ? " " : "").append(r.get(i).doc()).append("@");
                        List<Integer> st = r.get(i).starts();
                        for (int j = 0; j < st.size(); j++) out.append(j > 0 ? "," : "").append(st.get(j));
                    }
                    out.append("\n");
                }
                case "prefix" -> {
                    List<String> p = tokenize(tk.nextToken());
                    int k = Integer.parseInt(tk.nextToken());
                    List<WordCount> r = e.prefix(p.isEmpty() ? "" : p.get(0), k);
                    if (r.isEmpty()) out.append("(none)");
                    for (int i = 0; i < r.size(); i++)
                        out.append(i > 0 ? " " : "").append(r.get(i).word()).append("(").append(r.get(i).count()).append(")");
                    out.append("\n");
                }
                case "top" -> {
                    String ks = tk.nextToken();
                    int k = Integer.parseInt(ks);
                    String tail = rest.substring(rest.indexOf(ks) + ks.length());
                    List<DocScore> r = e.top(tokenize(tail), k);
                    if (r.isEmpty()) out.append("(none)");
                    for (int i = 0; i < r.size(); i++)
                        out.append(i > 0 ? " " : "").append(r.get(i).doc()).append(":").append(fixed3(r.get(i).score()));
                    out.append("\n");
                }
                case "fuzzy" -> {
                    List<String> w = tokenize(rest);
                    if (w.isEmpty() || e.index.isEmpty()) { out.append("(none)\n"); break; }
                    e.fuzzy(w.get(0));
                    out.append(e.bestWord).append(" (distance ").append(e.bestDist).append(")\n");
                }
                case "dupes" -> {
                    int k = Integer.parseInt(tk.nextToken());
                    String frac = tk.nextToken();
                    long num = Long.parseLong(frac.substring(0, frac.indexOf('/')));
                    long den = Long.parseLong(frac.substring(frac.indexOf('/') + 1));
                    List<List<Integer>> g = e.dupes(k, num, den);
                    if (g.isEmpty()) out.append("(none)\n");
                    for (List<Integer> grp : g) out.append(joinDocs(grp)).append("\n");
                }
                case "add" -> {
                    e.add(rest);
                    out.append("added doc ").append(e.docs.size()).append("\n");
                }
                case "stats" -> out.append(e.stats()).append("\n");
                default -> out.append("unknown command\n");
            }
        }
        System.out.print(out);
    }
}

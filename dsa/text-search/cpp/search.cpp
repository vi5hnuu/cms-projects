// A small text search engine: inverted index with positions, AND/OR and phrase queries,
// trie autocomplete, BM25 top-k with a heap, fuzzy lookup by edit distance on the trie,
// and near-duplicate groups from rolling-hash shingles. Standard library only.
//
//   g++ -std=c++20 -O2 -ffp-contract=off -o search search.cpp
//   ./search ../data/docs.txt < ../data/queries.txt
#include <algorithm>
#include <array>
#include <cmath>
#include <cstdio>
#include <fstream>
#include <iostream>
#include <map>
#include <queue>
#include <sstream>
#include <string>
#include <unordered_map>
#include <unordered_set>
#include <vector>
using namespace std;

// ---------------------------------------------------------------- tokens
vector<string> tokenize(const string& text) {        // lower-case runs of ASCII letters and digits
    vector<string> words;
    string cur;
    for (char ch : text + " ") {
        char c = (ch >= 'A' && ch <= 'Z') ? char(ch - 'A' + 'a') : ch;
        if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')) cur += c;
        else if (!cur.empty()) { words.push_back(cur); cur.clear(); }
    }
    return words;
}

// ---------------------------------------------------------------- trie of the vocabulary
struct Trie {
    vector<array<int, 36>> next;                     // children: '0'..'9' then 'a'..'z'
    vector<long long> count;                         // occurrences of the word ending at this node
    Trie() { newNode(); }
    int newNode() {
        array<int, 36> a;
        a.fill(-1);
        next.push_back(a);
        count.push_back(0);
        return (int)next.size() - 1;
    }
    static int slot(char c) { return c <= '9' ? c - '0' : c - 'a' + 10; }
    static char letter(int s) { return s < 10 ? char('0' + s) : char('a' + s - 10); }
    void add(const string& w) {
        int u = 0;
        for (char c : w) {
            int s = slot(c);
            if (next[u][s] < 0) { int v = newNode(); next[u][s] = v; }
            u = next[u][s];
        }
        count[u]++;
    }
    int find(const string& p) const {
        int u = 0;
        for (char c : p) {
            if (!((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9'))) return -1;
            u = next[u][slot(c)];
            if (u < 0) return -1;
        }
        return u;
    }
};

// ---------------------------------------------------------------- the engine
struct Posting { int doc; vector<int> pos; };

struct Engine {
    unordered_map<string, vector<Posting>> index;    // word -> postings sorted by doc
    vector<vector<string>> docs;                     // docs[d - 1] = tokens of document d
    long long totalTokens = 0;
    Trie trie;

    void add(const string& text) {
        docs.push_back(tokenize(text));
        int d = (int)docs.size();
        const vector<string>& words = docs.back();
        for (int p = 0; p < (int)words.size(); p++) {
            vector<Posting>& list = index[words[p]];
            if (list.empty() || list.back().doc != d) list.push_back({d, {}});
            list.back().pos.push_back(p);            // new docs get the largest id: an append keeps order
            trie.add(words[p]);
        }
        totalTokens += (long long)words.size();
    }

    const vector<Posting>& postings(const string& w) const {
        static const vector<Posting> none;
        auto it = index.find(w);
        return it == index.end() ? none : it->second;
    }

    vector<int> docsOf(const string& w) const {
        vector<int> out;
        for (const Posting& p : postings(w)) out.push_back(p.doc);
        return out;
    }

    static vector<int> intersect(const vector<int>& a, const vector<int>& b) {
        vector<int> out;
        size_t i = 0, j = 0;
        while (i < a.size() && j < b.size()) {
            if (a[i] == b[j]) { out.push_back(a[i]); i++; j++; }
            else if (a[i] < b[j]) i++;
            else j++;
        }
        return out;
    }

    static vector<int> unite(const vector<int>& a, const vector<int>& b) {
        vector<int> out;
        size_t i = 0, j = 0;
        while (i < a.size() || j < b.size()) {
            if (j == b.size() || (i < a.size() && a[i] < b[j])) out.push_back(a[i++]);
            else if (i == a.size() || b[j] < a[i]) out.push_back(b[j++]);
            else { out.push_back(a[i]); i++; j++; }
        }
        return out;
    }

    vector<int> andQuery(const vector<string>& words) const {
        vector<vector<int>> lists;
        for (const string& w : words) lists.push_back(docsOf(w));
        stable_sort(lists.begin(), lists.end(), [](const vector<int>& a, const vector<int>& b) { return a.size() < b.size(); });
        vector<int> r = lists[0];
        for (size_t k = 1; k < lists.size() && !r.empty(); k++) r = intersect(r, lists[k]);
        return r;
    }

    vector<int> orQuery(const vector<string>& words) const {
        vector<int> r;
        for (const string& w : words) r = unite(r, docsOf(w));
        return r;
    }

    // (doc, start positions) where the whole phrase occurs
    vector<pair<int, vector<int>>> phrase(const vector<string>& words) const {
        vector<pair<int, vector<int>>> cand;
        for (const Posting& p : postings(words[0])) cand.push_back({p.doc, p.pos});
        for (int k = 1; k < (int)words.size() && !cand.empty(); k++) {
            const vector<Posting>& nxt = postings(words[k]);
            vector<pair<int, vector<int>>> kept;
            size_t i = 0, j = 0;
            while (i < cand.size() && j < nxt.size()) {
                if (cand[i].first < nxt[j].doc) i++;
                else if (cand[i].first > nxt[j].doc) j++;
                else {
                    const vector<int>& a = cand[i].second;
                    const vector<int>& b = nxt[j].pos;
                    vector<int> starts;
                    size_t x = 0, y = 0;
                    while (x < a.size() && y < b.size()) {
                        if (a[x] + k == b[y]) { starts.push_back(a[x]); x++; y++; }
                        else if (a[x] + k < b[y]) x++;
                        else y++;
                    }
                    if (!starts.empty()) kept.push_back({cand[i].first, starts});
                    i++; j++;
                }
            }
            cand = kept;
        }
        return cand;
    }

    // up to k words starting with p: most frequent first, then alphabetical
    vector<pair<long long, string>> prefix(const string& p, int k) const {
        auto better = [](const pair<long long, string>& a, const pair<long long, string>& b) {
            return a.first != b.first ? a.first > b.first : a.second < b.second;
        };
        priority_queue<pair<long long, string>, vector<pair<long long, string>>, decltype(better)> heap(better);
        int start = trie.find(p);
        if (start >= 0 && k > 0) {
            vector<pair<int, string>> stack = {{start, p}};      // iterative DFS over the subtree
            while (!stack.empty()) {
                auto [u, w] = stack.back();
                stack.pop_back();
                if (trie.count[u] > 0) {
                    heap.push({trie.count[u], w});               // the heap's top is the worst kept word
                    if ((int)heap.size() > k) heap.pop();
                }
                for (int s = 35; s >= 0; s--)
                    if (trie.next[u][s] >= 0) stack.push_back({trie.next[u][s], w + Trie::letter(s)});
            }
        }
        vector<pair<long long, string>> out;
        while (!heap.empty()) { out.push_back(heap.top()); heap.pop(); }
        reverse(out.begin(), out.end());
        return out;
    }

    // BM25 with k1 = 1.2, b = 0.75; each distinct query word counted once
    vector<pair<int, double>> top(const vector<string>& words, int k) const {
        const double K1 = 1.2, B = 0.75;
        int n = (int)docs.size();
        double avgdl = n == 0 ? 0.0 : (double)totalTokens / n;
        vector<double> acc(n + 1, 0.0);
        vector<int> touched;
        vector<string> seen;
        for (const string& w : words) {
            if (find(seen.begin(), seen.end(), w) != seen.end()) continue;
            seen.push_back(w);
            const vector<Posting>& pl = postings(w);
            if (pl.empty()) continue;
            double df = (double)pl.size();
            double idf = log(1.0 + (n - df + 0.5) / (df + 0.5));
            for (const Posting& p : pl) {
                double tf = (double)p.pos.size(), dl = (double)docs[p.doc - 1].size();
                if (acc[p.doc] == 0.0) touched.push_back(p.doc);
                acc[p.doc] += idf * (tf * (K1 + 1)) / (tf + K1 * (1 - B + B * dl / avgdl));
            }
        }
        auto better = [](const pair<double, int>& a, const pair<double, int>& b) {
            return a.first != b.first ? a.first > b.first : a.second < b.second;
        };
        priority_queue<pair<double, int>, vector<pair<double, int>>, decltype(better)> heap(better);
        for (int d : touched) {
            heap.push({acc[d], d});
            if ((int)heap.size() > k) heap.pop();
        }
        vector<pair<int, double>> out;
        while (!heap.empty()) { out.push_back({heap.top().second, heap.top().first}); heap.pop(); }
        reverse(out.begin(), out.end());
        return out;
    }

    // the vocabulary word nearest to q by edit distance (then most frequent, then alphabetical)
    struct Best { int dist = 1 << 30; long long count = 0; string word; };

    void fuzzyWalk(int u, string& w, const vector<int>& row, const string& q, Best& best) const {
        if (trie.count[u] > 0) {
            int d = row.back();
            long long c = trie.count[u];
            if (d < best.dist || (d == best.dist && (c > best.count || (c == best.count && w < best.word))))
                best = {d, c, w};
        }
        if (*min_element(row.begin(), row.end()) > best.dist) return;   // every longer word is worse
        for (int s = 0; s < 36; s++) {
            int v = trie.next[u][s];
            if (v < 0) continue;
            char ch = Trie::letter(s);
            vector<int> nr(row.size());
            nr[0] = row[0] + 1;
            for (size_t j = 1; j < row.size(); j++)
                nr[j] = min({row[j] + 1, nr[j - 1] + 1, row[j - 1] + (q[j - 1] == ch ? 0 : 1)});
            w.push_back(ch);
            fuzzyWalk(v, w, nr, q, best);
            w.pop_back();
        }
    }

    Best fuzzy(const string& q) const {
        Best best;
        vector<int> row(q.size() + 1);
        for (size_t j = 0; j <= q.size(); j++) row[j] = (int)j;
        string w;
        fuzzyWalk(0, w, row, q, best);
        return best;
    }

    // groups of documents whose k-word shingle sets have Jaccard similarity >= num/den
    vector<vector<int>> dupes(int k, long long num, long long den) const {
        const unsigned long long MOD = (1ULL << 61) - 1, BASE = 1000003;
        auto mulmod = [&](unsigned long long a, unsigned long long b) {
            unsigned __int128 p = (unsigned __int128)a * b;
            unsigned long long r = (unsigned long long)(p >> 61) + (unsigned long long)(p & MOD);
            return r >= MOD ? r - MOD : r;
        };
        unordered_map<string, unsigned long long> wordId;            // ids by first appearance
        for (const auto& doc : docs)
            for (const string& w : doc) wordId.emplace(w, wordId.size() + 1);
        unsigned long long top = 1;                                   // BASE^(k-1)
        for (int i = 1; i < k; i++) top = mulmod(top, BASE);
        int n = (int)docs.size();
        vector<long long> size(n + 1, 0);
        unordered_map<unsigned long long, vector<int>> byShingle;      // shingle -> docs holding it
        for (int d = 1; d <= n; d++) {
            const vector<string>& doc = docs[d - 1];
            if ((int)doc.size() < k) continue;
            unordered_set<unsigned long long> mine;
            unsigned long long h = 0;
            for (int i = 0; i < (int)doc.size(); i++) {
                if (i >= k) h = (h + MOD - mulmod(wordId[doc[i - k]], top)) % MOD;   // drop the oldest word
                h = (mulmod(h, BASE) + wordId[doc[i]]) % MOD;                         // take the next word
                if (i >= k - 1 && mine.insert(h).second) byShingle[h].push_back(d);
            }
            size[d] = (long long)mine.size();
        }
        map<pair<int, int>, long long> shared;                        // (a, b) -> shingles in common
        for (auto& [h, list] : byShingle)
            for (size_t i = 0; i < list.size(); i++)
                for (size_t j = i + 1; j < list.size(); j++) shared[{list[i], list[j]}]++;
        vector<int> parent(n + 1);
        for (int d = 0; d <= n; d++) parent[d] = d;
        auto root = [&](int x) {
            while (parent[x] != x) x = parent[x] = parent[parent[x]];
            return x;
        };
        for (auto& [ab, c] : shared) {
            long long uni = size[ab.first] + size[ab.second] - c;
            if (c * den >= num * uni) {
                int ra = root(ab.first), rb = root(ab.second);
                if (ra != rb) parent[max(ra, rb)] = min(ra, rb);
            }
        }
        map<int, vector<int>> groups;
        for (int d = 1; d <= n; d++) groups[root(d)].push_back(d);
        vector<vector<int>> out;
        for (auto& [r, g] : groups)
            if (g.size() > 1) out.push_back(g);
        return out;
    }

    string stats() const {
        long long post = 0, pos = 0;
        for (auto& [w, list] : index) {
            post += (long long)list.size();
            for (const Posting& p : list) pos += (long long)p.pos.size();
        }
        ostringstream o;
        o << "docs " << docs.size() << ", words " << index.size() << ", postings " << post << ", positions " << pos
          << ", trie nodes " << trie.next.size();
        return o.str();
    }
};

string joinDocs(const vector<int>& v) {
    if (v.empty()) return "(none)";
    string s;
    for (size_t i = 0; i < v.size(); i++) s += (i ? " " : "") + to_string(v[i]);
    return s;
}

int main(int argc, char** argv) {
    ios::sync_with_stdio(false);
    if (argc < 2) { cerr << "usage: search DOCS < COMMANDS\n"; return 2; }
    Engine e;
    ifstream f(argv[1]);
    string line;
    while (getline(f, line))
        if (!line.empty() && line[0] != '#') e.add(line);
    while (getline(cin, line)) {
        if (line.empty() || line[0] == '#') continue;
        istringstream in(line);
        string op;
        in >> op;
        string rest = line.substr(op.size());
        cout << "> " << line << "\n";
        if (op == "and" || op == "or") {
            vector<string> w = tokenize(rest);
            cout << (w.empty() ? "(none)" : joinDocs(op == "and" ? e.andQuery(w) : e.orQuery(w))) << "\n";
        } else if (op == "phrase") {
            vector<string> w = tokenize(rest);
            auto r = w.empty() ? vector<pair<int, vector<int>>>{} : e.phrase(w);
            if (r.empty()) cout << "(none)";
            for (size_t i = 0; i < r.size(); i++) {
                cout << (i ? " " : "") << r[i].first << "@";
                for (size_t j = 0; j < r[i].second.size(); j++) cout << (j ? "," : "") << r[i].second[j];
            }
            cout << "\n";
        } else if (op == "prefix") {
            string p;
            int k;
            in >> p >> k;
            auto r = e.prefix(tokenize(p).empty() ? string("") : tokenize(p)[0], k);
            if (r.empty()) cout << "(none)";
            for (size_t i = 0; i < r.size(); i++) cout << (i ? " " : "") << r[i].second << "(" << r[i].first << ")";
            cout << "\n";
        } else if (op == "top") {
            int k;
            in >> k;
            string tail;
            getline(in, tail);
            auto r = e.top(tokenize(tail), k);
            if (r.empty()) cout << "(none)";
            for (size_t i = 0; i < r.size(); i++) {
                char buf[64];
                snprintf(buf, sizeof buf, "%d:%.3f", r[i].first, r[i].second);
                cout << (i ? " " : "") << buf;
            }
            cout << "\n";
        } else if (op == "fuzzy") {
            vector<string> w = tokenize(rest);
            if (w.empty() || e.docs.empty() || e.index.empty()) { cout << "(none)\n"; continue; }
            Engine::Best b = e.fuzzy(w[0]);
            cout << b.word << " (distance " << b.dist << ")\n";
        } else if (op == "dupes") {
            int k;
            string frac;
            in >> k >> frac;
            long long num = stoll(frac.substr(0, frac.find('/'))), den = stoll(frac.substr(frac.find('/') + 1));
            auto g = e.dupes(k, num, den);
            if (g.empty()) cout << "(none)\n";
            for (auto& grp : g) cout << joinDocs(grp) << "\n";
        } else if (op == "add") {
            e.add(rest);
            cout << "added doc " << e.docs.size() << "\n";
        } else if (op == "stats") {
            cout << e.stats() << "\n";
        } else {
            cout << "unknown command\n";
        }
    }
}

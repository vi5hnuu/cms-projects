// Randomized differential test: every container runs the same seeded
// operations as the standard library's container, and every answer is
// compared. Usage: difftest [seed] [--break-heap]
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <iterator>
#include <map>
#include <queue>
#include <string>
#include <unordered_map>
#include <vector>
#include "containers.hpp"
using namespace std;
using ll = long long;

struct Report {
    const char* name;
    ll ops = 0, checks = 0, mismatches = 0, first_bad = -1;
    string extra;
    explicit Report(const char* n) : name(n) {}
    void check(bool ok, ll step) {
        checks++;
        if (!ok && mismatches++ == 0) first_bad = step;
    }
};

Report test_array(uint64_t seed) {
    Report rep{"DynArray"};
    lib::Rng rng(seed);
    lib::DynArray<ll> mine;
    vector<ll> ref;
    const ll N = 200000;
    for (ll step = 0; step < N; step++) {
        uint64_t r = rng.below(10);
        uint64_t push_cut = (step / 25000) % 2 == 0 ? 5 : 2;  // growing and shrinking phases
        if (r < push_cut) {
            ll x = (ll)rng.below(1000000000);
            mine.push(x); ref.push_back(x);
        } else if (r < 7) {
            if (!ref.empty()) { rep.check(mine.pop() == ref.back(), step); ref.pop_back(); }
        } else if (r < 8) {
            if (!ref.empty()) { size_t i = rng.below(ref.size()); rep.check(mine[i] == ref[i], step); }
        } else if (!ref.empty()) {
            size_t i = rng.below(ref.size());
            ll x = (ll)rng.below(1000000000);
            mine[i] = x; ref[i] = x;
        }
        rep.check(mine.size() == ref.size(), step);
    }
    rep.ops = N;
    rep.extra = "size " + to_string(mine.size()) + "  capacity " + to_string(mine.capacity()) +
                "  copies " + to_string(mine.copies());
    return rep;
}

Report test_map(uint64_t seed) {
    Report rep{"HashMap"};
    lib::Rng rng(seed);
    lib::HashMap<ll, ll> mine;
    unordered_map<ll, ll> ref;
    const ll N = 200000;
    for (ll step = 0; step < N; step++) {
        uint64_t r = rng.below(10);
        // one key in four differs only in its high bits: bad for an unmixed hash
        ll k = rng.below(4) == 0 ? (ll)(rng.below(4096) << 20) : (ll)rng.below(5000);
        if (r < 4) {
            ll v = (ll)rng.below(1000000000);
            mine.put(k, v); ref[k] = v;
        } else if (r < 7) {
            ll* got = mine.get(k);
            auto it = ref.find(k);
            rep.check(it == ref.end() ? got == nullptr : got != nullptr && *got == it->second, step);
        } else {
            rep.check(mine.remove(k) == (ref.erase(k) == 1), step);
        }
        rep.check(mine.size() == ref.size(), step);
    }
    rep.ops = N;
    rep.extra = "size " + to_string(mine.size()) + "  buckets " + to_string(mine.buckets()) +
                "  resizes " + to_string(mine.resizes());
    return rep;
}

struct Job { ll value, id; };
struct Before {  // larger value first; on a tie, the older job (smaller id)
    bool operator()(const Job& a, const Job& b) const {
        return a.value != b.value ? a.value > b.value : a.id < b.id;
    }
};
struct After {   // priority_queue puts the LARGEST element on top, so it gets the reverse
    bool operator()(const Job& a, const Job& b) const { return Before()(b, a); }
};

Report test_heap(uint64_t seed) {
    Report rep{"BinaryHeap"};
    lib::Rng rng(seed);
    lib::BinaryHeap<Job, Before> mine;
    priority_queue<Job, vector<Job>, After> ref;
    const ll N = 200000;
    ll pops = 0;
    auto same = [](const Job& a, const Job& b) { return a.value == b.value && a.id == b.id; };
    for (ll step = 0; step < N; step++) {
        uint64_t r = rng.below(10);
        if (r < 5) {
            Job j{(ll)rng.below(1000), step};
            mine.push(j); ref.push(j);
        } else if (r < 8) {
            if (!ref.empty()) { rep.check(same(mine.pop(), ref.top()), step); ref.pop(); pops++; }
        } else if (!ref.empty()) {
            rep.check(same(mine.top(), ref.top()), step);
        }
        rep.check(mine.size() == ref.size(), step);
    }
    rep.ops = N;
    rep.extra = "pops " + to_string(pops) + "  size " + to_string(mine.size());
    return rep;
}

Report test_tree(uint64_t seed) {
    Report rep{"TreapMap"};
    lib::Rng rng(seed);
    lib::TreapMap<ll, ll> mine;
    map<ll, ll> ref;
    const ll N = 50000;
    auto key_or = [](const ll* p) { return p ? *p : -1; };
    for (ll step = 0; step < N; step++) {
        uint64_t r = rng.below(12);
        if (r < 3) {
            ll k = (ll)rng.below(5000), v = (ll)rng.below(1000000000);
            mine.put(k, v); ref[k] = v;
        } else if (r < 5) {
            ll k = (ll)rng.below(5000);
            ll* got = mine.get(k);
            auto it = ref.find(k);
            rep.check(it == ref.end() ? got == nullptr : got != nullptr && *got == it->second, step);
        } else if (r < 7) {
            ll k = (ll)rng.below(5000);
            rep.check(mine.remove(k) == (ref.erase(k) == 1), step);
        } else if (r < 9) {
            ll k = (ll)rng.below(5200);
            auto it = ref.upper_bound(k);
            ll want = it == ref.begin() ? -1 : prev(it)->first;
            rep.check(key_or(mine.floor(k)) == want, step);
        } else if (r < 11) {
            ll k = (ll)rng.below(5200);
            auto it = ref.lower_bound(k);
            rep.check(key_or(mine.ceiling(k)) == (it == ref.end() ? -1 : it->first), step);
        } else if (!ref.empty()) {
            int i = (int)rng.below(ref.size());
            rep.check(mine.kth(i) == next(ref.begin(), i)->first, step);  // map has no k-th: walk
        }
        rep.check(mine.size() == (int)ref.size(), step);
    }
    rep.ops = N;
    rep.extra = "size " + to_string(mine.size()) + "  height " + to_string(mine.height());
    return rep;
}

// The library has no union-find, so the oracle is the obvious one:
// a group label per element, relabelling the smaller group on a union.
struct QuickFind {
    vector<int> label;
    vector<vector<int>> members;
    int groups;
    explicit QuickFind(int n) : label(n), members(n), groups(n) {
        for (int i = 0; i < n; i++) { label[i] = i; members[i] = {i}; }
    }
    bool unite(int a, int b) {
        int la = label[a], lb = label[b];
        if (la == lb) return false;
        if (members[la].size() < members[lb].size()) swap(la, lb);
        for (int x : members[lb]) { label[x] = la; members[la].push_back(x); }
        members[lb].clear();
        groups--;
        return true;
    }
};

Report test_union_find(uint64_t seed) {
    Report rep{"UnionFind"};
    lib::Rng rng(seed);
    const int n = 20000;
    lib::UnionFind mine(n);
    QuickFind ref(n);
    const ll N = 60000;
    for (ll step = 0; step < N; step++) {
        uint64_t r = rng.below(4);
        if (r == 3) { rep.check(mine.groups() == ref.groups, step); continue; }
        int a = (int)rng.below(n);
        if (r == 2) { rep.check(mine.size(a) == (int)ref.members[ref.label[a]].size(), step); continue; }
        int b = (int)rng.below(n);
        if (r == 0) rep.check(mine.unite(a, b) == ref.unite(a, b), step);
        else rep.check(mine.same(a, b) == (ref.label[a] == ref.label[b]), step);
    }
    rep.ops = N;
    rep.extra = "groups " + to_string(mine.groups());
    return rep;
}

int main(int argc, char** argv) {
    uint64_t seed = 2026;
    for (int i = 1; i < argc; i++) {
        if (strcmp(argv[i], "--break-heap") == 0) lib::g_break_heap = true;
        else seed = strtoull(argv[i], nullptr, 10);
    }
    printf("seed %llu\n", (unsigned long long)seed);
    Report reps[] = {test_array(seed * 10 + 1), test_map(seed * 10 + 2), test_heap(seed * 10 + 3),
                     test_tree(seed * 10 + 4), test_union_find(seed * 10 + 5)};
    int bad = 0;
    for (const Report& r : reps) {
        printf("%-10s ops %6lld  checks %6lld  mismatches %lld  %s\n", r.name, r.ops, r.checks,
               r.mismatches, r.extra.c_str());
        if (r.mismatches > 0) { bad++; printf("  first mismatch at op %lld\n", r.first_bad); }
    }
    if (bad == 0) printf("all 5 containers agree with the built-ins\n");
    else printf("%d container(s) disagree with the built-ins\n", bad);
    return bad == 0 ? 0 : 1;
}

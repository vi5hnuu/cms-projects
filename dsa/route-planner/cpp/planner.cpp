// Route planner: one map, many questions, one tool each.
// usage: planner MAP_FILE COMMAND_FILE   (commands: see python/planner.py or README.md)
#include <algorithm>
#include <chrono>
#include <climits>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <fstream>
#include <functional>
#include <iostream>
#include <numeric>
#include <queue>
#include <sstream>
#include <string>
#include <tuple>
#include <vector>
using namespace std;
typedef long long ll;
const ll INF = LLONG_MAX / 4;

struct Lcg {
    uint64_t s;
    explicit Lcg(uint64_t seed) : s(seed) {}
    ll next(ll k) {
        s = s * 6364136223846793005ULL + 1442695040888963407ULL;
        return (ll)((s >> 33) % (uint64_t)k);
    }
};

ll isqrt(ll x) {                                   // exact floor of the square root
    ll r = (ll)sqrt((double)x);           // double is close; the loops make it exact
    while (r * r > x) r--;
    while ((r + 1) * (r + 1) <= x) r++;
    return r;
}

struct Road { int u, v; ll length; int speed, clearance; };

struct RoadMap {
    int n = 0, m = 0, topSpeed = 1;
    vector<ll> x, y;
    vector<Road> roads;
    vector<int> start, to, rid;                    // flat adjacency (CSR)
    vector<ll> ms;                                 // driving time in milliseconds

    explicit RoadMap(istream& in) {
        in >> n >> m;
        x.assign(n + 1, 0);
        y.assign(n + 1, 0);
        for (int v = 1; v <= n; v++) in >> x[v] >> y[v];
        roads.resize(m);
        for (auto& r : roads) {
            in >> r.u >> r.v >> r.length >> r.speed >> r.clearance;
            topSpeed = max(topSpeed, r.speed);
        }
        vector<int> deg(n + 2, 0);
        for (auto& r : roads) { deg[r.u]++; deg[r.v]++; }
        start.assign(n + 2, 0);
        for (int v = 1; v <= n; v++) start[v + 1] = start[v] + deg[v];
        vector<int> fill(start);
        to.resize(2 * m); ms.resize(2 * m); rid.resize(2 * m);
        for (int i = 0; i < m; i++) {
            ll t = roads[i].length * (3600 / roads[i].speed);
            int ends[2][2] = {{roads[i].u, roads[i].v}, {roads[i].v, roads[i].u}};
            for (auto& e : ends) {
                int k = fill[e[0]]++;
                to[k] = e[1]; ms[k] = t; rid[k] = i;
            }
        }
    }

    vector<int> componentSizes() {
        vector<int> comp(n + 1, 0), sizes, stack;
        for (int s = 1; s <= n; s++) {
            if (comp[s]) continue;
            int id = (int)sizes.size() + 1, size = 0;
            comp[s] = id;
            stack.push_back(s);
            while (!stack.empty()) {
                int u = stack.back(); stack.pop_back();
                size++;
                for (int k = start[u]; k < start[u + 1]; k++)
                    if (!comp[to[k]]) { comp[to[k]] = id; stack.push_back(to[k]); }
            }
            sizes.push_back(size);
        }
        return sizes;
    }

    // Returns {time or -1, expanded}; fills parent. Key: Dijkstra (g, town); A* (g + h, h, town).
    pair<ll, ll> search(int s, int t, bool useH, vector<int>& parent, int closed = -1, int minClear = 0) {
        ll k = 3600 / topSpeed;
        auto h = [&](int v) -> ll {
            if (!useH) return 0;
            ll dx = x[v] - x[t], dy = y[v] - y[t];
            return isqrt((dx * dx + dy * dy) * k * k);
        };
        vector<ll> g(n + 1, INF);
        vector<char> done(n + 1, 0);
        parent.assign(n + 1, 0);
        priority_queue<tuple<ll, ll, int>, vector<tuple<ll, ll, int>>, greater<>> heap;
        g[s] = 0;
        heap.push({h(s), h(s), s});
        ll expanded = 0;
        while (!heap.empty()) {
            int u = get<2>(heap.top());
            heap.pop();
            if (done[u]) continue;                 // stale entry
            done[u] = 1;
            expanded++;
            if (u == t) return {g[t], expanded};
            for (int e = start[u]; e < start[u + 1]; e++) {
                const Road& r = roads[rid[e]];
                if (rid[e] == closed || r.clearance < minClear) continue;
                int v = to[e];
                ll nd = g[u] + ms[e];
                if (nd < g[v]) {
                    g[v] = nd;
                    parent[v] = u;
                    ll hv = h(v);
                    heap.push({nd + hv, hv, v});
                }
            }
        }
        return {-1, expanded};
    }

    static string path(const vector<int>& parent, int s, int t) {
        vector<int> p{t};
        while (p.back() != s) p.push_back(parent[p.back()]);
        string out;
        for (int i = (int)p.size() - 1; i >= 0; i--) out += (out.empty() ? "" : " ") + to_string(p[i]);
        return out;
    }

    int roadIndex(int a, int b) {
        for (int k = start[a]; k < start[a + 1]; k++) if (to[k] == b) return rid[k];
        return -1;
    }

    // Kruskal over the roads in the given order; calls onJoin(road, find) for every road that joins two trees.
    void kruskal(const vector<int>& order, const function<bool(int, const function<int(int)>&)>& onJoin) {
        vector<int> par(n + 1);
        iota(par.begin(), par.end(), 0);
        function<int(int)> find = [&](int v) {
            while (par[v] != v) { par[v] = par[par[v]]; v = par[v]; }   // path halving
            return v;
        };
        for (int i : order) {
            int a = find(roads[i].u), b = find(roads[i].v);
            if (a != b) {
                par[a] = b;
                if (onJoin(i, find)) return;
            }
        }
    }

    string tallest(int s, int t) {
        if (s == t) return "unlimited";
        vector<int> order(m);
        iota(order.begin(), order.end(), 0);
        stable_sort(order.begin(), order.end(), [&](int a, int b) { return roads[a].clearance > roads[b].clearance; });
        string ans = "no route";
        kruskal(order, [&](int i, const function<int(int)>& find) {
            if (find(s) == find(t)) { ans = to_string(roads[i].clearance) + " cm"; return true; }
            return false;
        });
        return ans;
    }

    pair<ll, ll> cable() {
        vector<int> order(m);
        iota(order.begin(), order.end(), 0);
        stable_sort(order.begin(), order.end(), [&](int a, int b) { return roads[a].length < roads[b].length; });
        ll used = 0, total = 0;
        kruskal(order, [&](int i, const function<int(int)>&) { used++; total += roads[i].length; return false; });
        return {used, total};
    }
};

int main(int argc, char** argv) {
    ifstream mapFile(argv[1]), cmdFile(argv[2]);
    RoadMap rm(mapFile);
    ostringstream out;
    out << "map: " << rm.n << " towns, " << rm.m << " roads, top speed " << rm.topSpeed << " km/h\n";
    string line;
    vector<int> parent;
    while (getline(cmdFile, line)) {
        istringstream ws(line);
        string cmd;
        if (!(ws >> cmd)) continue;
        vector<ll> a;
        ll v;
        while (ws >> v) a.push_back(v);
        if (cmd == "components") {
            auto sizes = rm.componentSizes();
            sort(sizes.rbegin(), sizes.rend());
            out << "components " << sizes.size() << ":";
            for (int z : sizes) out << " " << z;
            out << "\n";
        } else if (cmd == "route") {
            int s = (int)a[0], t = (int)a[1];
            auto [dt, de] = rm.search(s, t, false, parent);
            auto [at, ae] = rm.search(s, t, true, parent);
            if (at < 0) {
                out << "route " << s << " -> " << t << ": unreachable (dijkstra expanded " << de
                    << ", a-star expanded " << ae << ")\n";
                continue;
            }
            out << "route " << s << " -> " << t << ": time " << at << " ms (dijkstra " << dt << " ms)\n";
            out << "  expanded: dijkstra " << de << ", a-star " << ae << "\n";
            out << "  path " << RoadMap::path(parent, s, t) << "\n";
        } else if (cmd == "avoid") {
            int s = (int)a[0], t = (int)a[1], x = (int)a[2], y = (int)a[3];
            int r = rm.roadIndex(x, y);
            ll base = rm.search(s, t, true, parent).first;
            auto [at, ae] = rm.search(s, t, true, parent, r);
            if (r < 0) out << "avoid " << x << "-" << y << ": no such road\n";
            else if (at < 0)
                out << "avoid " << x << "-" << y << ": " << s << " -> " << t << " unreachable (a-star expanded " << ae << ")\n";
            else
                out << "avoid " << x << "-" << y << ": " << s << " -> " << t << " time " << at << " ms (+" << at - base
                    << "), a-star expanded " << ae << "\n";
        } else if (cmd == "tallest") {
            out << "tallest load " << a[0] << " -> " << a[1] << ": " << rm.tallest((int)a[0], (int)a[1]) << "\n";
        } else if (cmd == "truck") {
            int s = (int)a[0], t = (int)a[1], h = (int)a[2];
            auto [at, ae] = rm.search(s, t, true, parent, -1, h);
            if (at < 0) out << "truck " << h << " cm " << s << " -> " << t << ": no route\n";
            else out << "truck " << h << " cm " << s << " -> " << t << ": time " << at << " ms, path "
                     << RoadMap::path(parent, s, t) << "\n";
        } else if (cmd == "cable") {
            auto [used, total] = rm.cable();
            out << "cable: " << used << " roads, " << total << " m\n";
        } else if (cmd == "memory") {
            out << "memory: start " << 4LL * (rm.n + 2) << " B, to+ms+rid " << 16LL * 2 * rm.m
                << " B, coordinates " << 2LL * 8 * (rm.n + 1) << " B\n";
        } else if (cmd == "bench") {
            int q = (int)a[0];
            Lcg rnd((uint64_t)a[1]);
            vector<pair<int, int>> pairs;
            for (int i = 0; i < q; i++) {
                int s = 1 + (int)rnd.next(rm.n);
                int t = 1 + (int)rnd.next(rm.n);
                pairs.push_back({s, t});
            }
            ll exp[2] = {0, 0};
            double sec[2];
            vector<ll> times[2];
            for (int k = 0; k < 2; k++) {
                auto t0 = chrono::steady_clock::now();
                for (auto [s, t] : pairs) {
                    auto [tm, e] = rm.search(s, t, k == 1, parent);
                    exp[k] += e;
                    times[k].push_back(tm);
                }
                sec[k] = chrono::duration<double>(chrono::steady_clock::now() - t0).count();
            }
            out << "bench " << q << " queries: expanded dijkstra " << exp[0] << ", a-star " << exp[1]
                << ", same times " << (times[0] == times[1] ? "yes" : "NO") << "\n";
            char buf[100];
            snprintf(buf, sizeof buf, "time: dijkstra %.0f ms, a-star %.0f ms\n", sec[0] * 1000, sec[1] * 1000);
            out << buf;
        } else {
            out << "unknown command " << cmd << "\n";
        }
    }
    cout << out.str();
}

// A task and room scheduler: one scenario file in, one report out.
// usage: scheduler SCENARIO      (the format is described in python/scheduler.py)
#include <algorithm>
#include <array>
#include <cstdio>
#include <deque>
#include <fstream>
#include <functional>
#include <iostream>
#include <map>
#include <queue>
#include <set>
#include <sstream>
#include <string>
#include <tuple>
#include <vector>
using namespace std;
typedef long long ll;

struct Workshop { ll tutor, size, start, end; };
struct Scenario {
    vector<pair<ll, string>> tasks;
    vector<pair<int, int>> deps;
    int workers = 1, crews = 1;
    vector<ll> rooms;
    vector<Workshop> workshops;
    vector<array<int, 4>> notboth;
    vector<pair<int, int>> pins;
    vector<pair<ll, ll>> gigs;
    vector<pair<string, vector<ll>>> calendar;
};

vector<string> out;
template <class... A> string fmt(const char* f, A... a) {
    char buf[512];
    snprintf(buf, sizeof buf, f, a...);
    return buf;
}
string joinInts(const vector<int>& v, const string& sep) {
    string s;
    for (size_t i = 0; i < v.size(); i++) s += (i ? sep : "") + to_string(v[i]);
    return s;
}

Scenario readScenario(const char* path) {
    Scenario sc;
    ifstream f(path);
    string line;
    while (getline(f, line)) {
        istringstream in(line);
        string k;
        if (!(in >> k) || k[0] == '#') continue;
        if (k == "task") { ll id, d; string name; in >> id >> d >> name; sc.tasks.push_back({d, name}); }
        else if (k == "dep") { int a, b; in >> a >> b; sc.deps.push_back({a, b}); }
        else if (k == "workers") in >> sc.workers;
        else if (k == "room") { ll id, s; in >> id >> s; sc.rooms.push_back(s); }
        else if (k == "workshop") { ll id; Workshop w; in >> id >> w.tutor >> w.size >> w.start >> w.end; sc.workshops.push_back(w); }
        else if (k == "notboth") { array<int, 4> r; in >> r[0] >> r[1] >> r[2] >> r[3]; sc.notboth.push_back(r); }
        else if (k == "pin") { int a, d; in >> a >> d; sc.pins.push_back({a, d}); }
        else if (k == "crews") in >> sc.crews;
        else if (k == "gig") { ll id, d, p; in >> id >> d >> p; sc.gigs.push_back({d, p}); }
        else if (k == "book" || k == "cancel" || k == "free" || k == "blocks") {
            vector<ll> a;
            ll v;
            while (in >> v) a.push_back(v);
            sc.calendar.push_back({k, a});
        } else { fprintf(stderr, "unknown line: %s\n", line.c_str()); exit(1); }
    }
    return sc;
}

// ---------------------------------------------------------------- tasks: order, cycles, critical path

void sectionTasks(const Scenario& sc) {
    int n = sc.tasks.size(), w = sc.workers;
    vector<ll> dur(n + 1, 0);
    vector<string> name(n + 1);
    for (int v = 1; v <= n; v++) dur[v] = sc.tasks[v - 1].first, name[v] = sc.tasks[v - 1].second;
    vector<vector<int>> succ(n + 1), pred(n + 1);
    for (auto [a, b] : sc.deps) succ[a].push_back(b), pred[b].push_back(a);
    out.push_back(fmt("== tasks: %d tasks, %d rules", n, (int)sc.deps.size()));

    vector<int> indeg(n + 1), order;                 // Kahn's peeling, smallest ready task first
    priority_queue<int, vector<int>, greater<int>> ready;
    for (int v = 1; v <= n; v++) if ((indeg[v] = pred[v].size()) == 0) ready.push(v);
    while (!ready.empty()) {
        int u = ready.top(); ready.pop();
        order.push_back(u);
        for (int v : succ[u]) if (--indeg[v] == 0) ready.push(v);
    }
    if ((int)order.size() < n) {                     // walk backwards through tasks left after peeling
        vector<bool> left(n + 1, true);
        for (int v : order) left[v] = false;
        int v = 1;
        while (!left[v]) v++;
        vector<int> pos(n + 1, -1), walk;
        while (pos[v] == -1) {
            pos[v] = walk.size();
            walk.push_back(v);
            int best = n + 1;
            for (int p : pred[v]) if (left[p]) best = min(best, p);
            v = best;
        }
        vector<int> cycle(walk.begin() + pos[v], walk.end());
        reverse(cycle.begin(), cycle.end());
        rotate(cycle.begin(), min_element(cycle.begin(), cycle.end()), cycle.end());   // start at the smallest task
        cycle.push_back(cycle[0]);
        out.push_back("cycle: " + joinInts(cycle, " -> "));
        out.push_back(fmt("stuck: %d tasks can never start", n - (int)order.size()));
        return;
    }
    out.push_back("order: " + joinInts(order, " "));

    vector<ll> es(n + 1, 0);
    for (int u : order) for (int v : succ[u]) es[v] = max(es[v], es[u] + dur[u]);
    ll length = 0;
    for (int v = 1; v <= n; v++) length = max(length, es[v] + dur[v]);
    vector<ll> lf(n + 1, length);
    for (int i = n - 1; i >= 0; i--) {
        int u = order[i];
        for (int v : succ[u]) lf[u] = min(lf[u], lf[v] - dur[v]);
    }
    int end = 1;
    while (es[end] + dur[end] != length) end++;
    vector<int> chain{end};
    while (es[chain.back()] > 0) {
        int c = chain.back(), best = n + 1;
        for (int p : pred[c]) if (es[p] + dur[p] == es[c]) best = min(best, p);
        chain.push_back(best);
    }
    reverse(chain.begin(), chain.end());
    string names;
    for (int v : chain) names += " " + name[v];
    out.push_back(fmt("critical path: %lld h:", length) + names);
    out.push_back("task          start  finish  latest  slack");
    for (int v = 1; v <= n; v++) {
        ll ls = lf[v] - dur[v];
        out.push_back(fmt("%2d %-10s %5lld %7lld %7lld %6lld", v, name[v].c_str(), es[v], es[v] + dur[v], ls, ls - es[v]));
    }

    vector<ll> rem(n + 1, 0);                        // longest remaining path, backwards
    for (int i = n - 1; i >= 0; i--) {
        int u = order[i];
        ll best = 0;
        for (int v : succ[u]) best = max(best, rem[v]);
        rem[u] = dur[u] + best;
    }
    for (int v = 1; v <= n; v++) indeg[v] = pred[v].size();
    priority_queue<pair<ll, int>, vector<pair<ll, int>>, greater<>> rq;   // (-remaining, task)
    for (int v = 1; v <= n; v++) if (indeg[v] == 0) rq.push({-rem[v], v});
    priority_queue<int, vector<int>, greater<int>> freeW;
    for (int k = 1; k <= w; k++) freeW.push(k);
    priority_queue<tuple<ll, int, int>, vector<tuple<ll, int, int>>, greater<>> running;
    vector<vector<string>> log(w + 1);
    ll t = 0;
    int done = 0;
    while (done < n) {
        while (!freeW.empty() && !rq.empty()) {
            int v = rq.top().second; rq.pop();
            int k = freeW.top(); freeW.pop();
            log[k].push_back(fmt("%d[%lld-%lld]", v, t, t + dur[v]));
            running.push({t + dur[v], k, v});
        }
        t = get<0>(running.top());
        while (!running.empty() && get<0>(running.top()) == t) {
            auto [f, k, v] = running.top(); running.pop();
            done++;
            freeW.push(k);
            for (int x : succ[v]) if (--indeg[x] == 0) rq.push({-rem[x], x});
        }
    }
    out.push_back(fmt("%d workers, longest remaining path first: finish at %lld h", w, t));
    for (int k = 1; k <= w; k++) {
        string s = fmt("  worker %d:", k);
        for (auto& x : log[k]) s += " " + x;
        out.push_back(s);
    }
}

// ---------------------------------------------------------------- workshops: 2-SAT day choice

vector<int> sccOf(int m, const vector<vector<int>>& adj) {      // Tarjan's algorithm without recursion
    vector<int> index(m, -1), low(m, 0), comp(m, -1), stack;
    vector<bool> on(m, false);
    int counter = 0, c = 0;
    for (int s = 0; s < m; s++) {
        if (index[s] != -1) continue;
        vector<pair<int, int>> work{{s, 0}};
        index[s] = low[s] = counter++;
        stack.push_back(s);
        on[s] = true;
        while (!work.empty()) {
            auto [u, i] = work.back();
            if (i < (int)adj[u].size()) {
                work.back().second++;
                int v = adj[u][i];
                if (index[v] == -1) {
                    index[v] = low[v] = counter++;
                    stack.push_back(v);
                    on[v] = true;
                    work.push_back({v, 0});
                } else if (on[v]) low[u] = min(low[u], index[v]);
            } else {
                work.pop_back();
                if (!work.empty()) low[work.back().first] = min(low[work.back().first], low[u]);
                if (low[u] == index[u]) {
                    while (true) {
                        int v = stack.back(); stack.pop_back();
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

vector<vector<int>> imp;
// Set literal 'start' and everything it implies; on a conflict undo and return false.
bool propagate(int start, vector<bool>& val) {
    if (val[start ^ 1]) return false;
    vector<int> newly;
    deque<int> q{start};
    if (!val[start]) val[start] = true, newly.push_back(start);
    while (!q.empty()) {
        int u = q.front(); q.pop_front();
        for (int v : imp[u]) {
            if (val[v ^ 1]) {
                for (int x : newly) val[x] = false;
                return false;
            }
            if (!val[v]) val[v] = true, newly.push_back(v), q.push_back(v);
        }
    }
    return true;
}

bool sectionWorkshops(const Scenario& sc, vector<int>& day) {
    auto& ws = sc.workshops;
    int n = ws.size();
    out.push_back(fmt("== workshops: %d workshops, 2 days", n));
    imp.assign(2 * n, {});
    auto lit = [](int i, int d) { return 2 * i + d - 1; };
    auto notBoth = [](int p, int q) { imp[p].push_back(q ^ 1); imp[q].push_back(p ^ 1); };
    int clashes = 0;
    for (int i = 0; i < n; i++)
        for (int j = i + 1; j < n; j++)
            if (ws[i].tutor == ws[j].tutor && ws[i].start < ws[j].end && ws[j].start < ws[i].end) {
                clashes++;
                notBoth(lit(i, 1), lit(j, 1));
                notBoth(lit(i, 2), lit(j, 2));
            }
    for (auto& r : sc.notboth) notBoth(lit(r[0] - 1, r[1]), lit(r[2] - 1, r[3]));
    for (auto [a, d] : sc.pins) imp[lit(a - 1, d) ^ 1].push_back(lit(a - 1, d));
    out.push_back(fmt("rules: %d tutor clashes, %d not-both rules, %d pins", clashes, (int)sc.notboth.size(), (int)sc.pins.size()));
    vector<int> comp = sccOf(2 * n, imp);
    for (int i = 0; i < n; i++)
        if (comp[2 * i] == comp[2 * i + 1]) {
            out.push_back(fmt("no plan: workshop %d on day 1 forces day 2 and day 2 forces day 1", i + 1));
            return false;
        }
    vector<bool> val(2 * n, false);                  // the plan: day 1 whenever it still works
    for (int i = 0; i < n; i++)
        if (!val[2 * i] && !val[2 * i + 1] && !propagate(lit(i, 1), val)) propagate(lit(i, 2), val);
    day.assign(n, 0);
    string plan = "plan:  ", forced = "forced:";
    for (int i = 0; i < n; i++) {
        day[i] = val[2 * i] ? 1 : 2;
        int f = 0;
        for (int d = 1; d <= 2; d++) {
            vector<bool> probe(2 * n, false);
            if (!propagate(lit(i, 3 - d), probe)) f = d;
        }
        plan += fmt(" %d:%d", i + 1, day[i]);
        forced += f ? fmt(" %d:%d", i + 1, f) : fmt(" %d:-", i + 1);
    }
    out.push_back(plan);
    out.push_back(forced);
    return true;
}

// ---------------------------------------------------------------- rooms: best fit with a heap and an ordered set

void sectionRooms(const Scenario& sc, const vector<int>& day) {
    auto& ws = sc.workshops;
    auto& seats = sc.rooms;
    for (int d = 1; d <= 2; d++) {
        vector<pair<ll, int>> todo;
        for (int i = 0; i < (int)ws.size(); i++) if (day[i] == d) todo.push_back({ws[i].start, i});
        sort(todo.begin(), todo.end());
        set<pair<ll, int>> freeRooms;                // (seats, room)
        for (int r = 0; r < (int)seats.size(); r++) freeRooms.insert({seats[r], r + 1});
        priority_queue<pair<ll, int>, vector<pair<ll, int>>, greater<>> busy;   // (end, room)
        vector<string> placed;
        vector<int> away;
        for (auto [s, i] : todo) {
            while (!busy.empty() && busy.top().first <= s) {
                int r = busy.top().second; busy.pop();
                freeRooms.insert({seats[r - 1], r});
            }
            auto it = freeRooms.lower_bound({ws[i].size, 0});   // fewest seats that fit
            if (it == freeRooms.end()) { away.push_back(i + 1); continue; }
            int r = it->second;
            freeRooms.erase(it);
            busy.push({ws[i].end, r});
            placed.push_back(fmt("%d->%d", i + 1, r));
        }
        vector<pair<ll, int>> events;
        for (auto [s, i] : todo) events.push_back({ws[i].start, 1}), events.push_back({ws[i].end, -1});
        sort(events.begin(), events.end());          // ends sort before starts at a tie
        int peak = 0, cur = 0;
        for (auto [x, delta] : events) peak = max(peak, cur += delta);
        sort(away.begin(), away.end());
        out.push_back(fmt("== rooms, day %d: %d workshops, at most %d at once", d, (int)todo.size(), peak));
        string p = "placed:";
        for (auto& x : placed) p += " " + x;
        out.push_back(placed.empty() ? "placed: none" : p);
        out.push_back(away.empty() ? "turned away: none" : "turned away: " + joinInts(away, " "));
    }
}

// ---------------------------------------------------------------- gigs: deadlines and pay with union-find

void sectionGigs(const Scenario& sc) {
    auto& gigs = sc.gigs;
    int g = gigs.size(), k = sc.crews;
    out.push_back(fmt("== gigs: %d one-day gigs, %d crews per day", g, k));
    ll top = 0;
    for (auto [d, p] : gigs) top = max(top, d);
    top = min(top, (ll)g);                           // no plan needs more than g days
    vector<int> parent(top + 1), used(top + 1, 0);
    for (int i = 0; i <= top; i++) parent[i] = i;
    function<int(int)> find = [&](int x) {
        while (parent[x] != x) x = parent[x] = parent[parent[x]];
        return x;
    };
    vector<int> idx(g);
    for (int i = 0; i < g; i++) idx[i] = i;
    sort(idx.begin(), idx.end(), [&](int a, int b) { return gigs[a].second != gigs[b].second ? gigs[a].second > gigs[b].second : a < b; });
    map<int, int> when;
    ll total = 0;
    for (int i : idx) {
        int d = find((int)min(gigs[i].first, top));
        if (d == 0) continue;
        when[i + 1] = d;
        total += gigs[i].second;
        if (++used[d] == k) parent[d] = d - 1;       // the day is full: skip it from now on
    }
    out.push_back(fmt("pay %lld from %d gigs", total, (int)when.size()));
    string s = "days:";
    for (auto [i, d] : when) s += fmt(" %d@%d", i, d);
    out.push_back(s);
}

// ---------------------------------------------------------------- main hall calendar: an ordered map

void sectionCalendar(const Scenario& sc) {
    out.push_back(fmt("== main hall calendar: %d lines", (int)sc.calendar.size()));
    map<ll, pair<ll, int>> at;                       // start -> (end, booking number)
    map<int, pair<ll, ll>> span;                     // booking number -> (start, end) while active
    int count = 0, touching = 0;
    for (auto& [kind, a] : sc.calendar) {
        if (kind == "book") {
            count++;
            ll s = a[0], e = a[1];
            auto nxt = at.lower_bound(e);            // first booking starting at or after e
            if (nxt != at.begin() && prev(nxt)->second.first > s) {
                out.push_back(fmt("book %lld %lld: refused, clashes with #%d", s, e, prev(nxt)->second.second));
                continue;
            }
            if (nxt != at.begin() && prev(nxt)->second.first == s) touching++;
            if (nxt != at.end() && nxt->first == e) touching++;
            at[s] = {e, count};
            span[count] = {s, e};
            out.push_back(fmt("book %lld %lld: booking #%d", s, e, count));
        } else if (kind == "cancel") {
            int j = a[0];
            if (!span.count(j)) { out.push_back(fmt("cancel #%d: not active", j)); continue; }
            auto [s, e] = span[j];
            span.erase(j);
            auto it = at.find(s);
            if (it != at.begin() && prev(it)->second.first == s) touching--;
            if (next(it) != at.end() && next(it)->first == e) touching--;
            at.erase(it);
            out.push_back(fmt("cancel #%d: freed %lld %lld", j, s, e));
        } else if (kind == "free") {
            ll t = a[0], length = a[1], u = t;
            auto it = at.upper_bound(u);             // a booking that starts at or before u may cover u
            if (it != at.begin() && prev(it)->second.first > u) u = prev(it)->second.first;
            while (it != at.end() && it->first < u + length) {
                u = max(u, it->second.first);        // the gap before this booking is too short
                ++it;
            }
            out.push_back(fmt("free %lld %lld: from %lld", t, length, u));
        } else {
            out.push_back(fmt("blocks: %d from %d bookings", (int)at.size() - touching, (int)at.size()));
        }
    }
}

int main(int argc, char** argv) {
    if (argc < 2) { fprintf(stderr, "usage: scheduler SCENARIO\n"); return 1; }
    Scenario sc = readScenario(argv[1]);
    if (!sc.tasks.empty()) sectionTasks(sc);
    if (!sc.workshops.empty()) {
        vector<int> day;
        if (sectionWorkshops(sc, day) && !sc.rooms.empty()) sectionRooms(sc, day);
    }
    if (!sc.gigs.empty()) sectionGigs(sc);
    if (!sc.calendar.empty()) sectionCalendar(sc);
    string all;
    for (auto& l : out) all += l + "\n";
    fwrite(all.data(), 1, all.size(), stdout);
}

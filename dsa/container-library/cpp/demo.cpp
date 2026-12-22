// Runs the command script in data/commands.txt through the library.
// Usage: demo < ../data/commands.txt
#include <iostream>
#include <memory>
#include <sstream>
#include <string>
#include "containers.hpp"
using namespace std;
using ll = long long;

int main() {
    lib::DynArray<ll> arr;
    lib::HashMap<ll, ll> map;
    lib::BinaryHeap<ll> heap;  // std::less: the smallest number on top
    lib::TreapMap<ll, ll> tree;
    unique_ptr<lib::UnionFind> uf;
    auto opt = [](const ll* p) { return p ? to_string(*p) : string("none"); };
    auto yes = [](bool b) { return string(b ? "true" : "false"); };

    string line;
    while (getline(cin, line)) {
        if (line.empty() || line[0] == '#') continue;
        istringstream in(line);
        string box, op, out;
        ll a = 0, b = 0;
        in >> box >> op >> a >> b;
        if (box == "array") {
            if (op == "push") arr.push(a);
            else if (op == "set") arr[a] = b;
            else if (op == "get") out = to_string(arr[a]);
            else if (op == "pop") out = arr.empty() ? "none" : to_string(arr.pop());
            else if (op == "size") out = to_string(arr.size());
            else if (op == "capacity") out = to_string(arr.capacity());
            else if (op == "copies") out = to_string(arr.copies());
        } else if (box == "map") {
            if (op == "put") map.put(a, b);
            else if (op == "get") out = opt(map.get(a));
            else if (op == "remove") out = yes(map.remove(a));
            else if (op == "size") out = to_string(map.size());
        } else if (box == "heap") {
            if (op == "push") heap.push(a);
            else if (op == "peek") out = heap.empty() ? "none" : to_string(heap.top());
            else if (op == "pop") out = heap.empty() ? "none" : to_string(heap.pop());
            else if (op == "size") out = to_string(heap.size());
        } else if (box == "tree") {
            if (op == "put") tree.put(a, b);
            else if (op == "get") out = opt(tree.get(a));
            else if (op == "remove") out = yes(tree.remove(a));
            else if (op == "floor") out = opt(tree.floor(a));
            else if (op == "ceiling") out = opt(tree.ceiling(a));
            else if (op == "kth") out = a < tree.size() ? to_string(tree.kth((int)a)) : "none";
            else if (op == "size") out = to_string(tree.size());
        } else if (box == "uf") {
            if (op == "init") uf = make_unique<lib::UnionFind>((int)a);
            else if (op == "union") out = yes(uf->unite((int)a, (int)b));
            else if (op == "same") out = yes(uf->same((int)a, (int)b));
            else if (op == "size") out = to_string(uf->size((int)a));
            else if (op == "groups") out = to_string(uf->groups());
        }
        if (!out.empty()) cout << line << " -> " << out << "\n";
    }
}

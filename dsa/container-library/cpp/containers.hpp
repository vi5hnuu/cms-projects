// A small container library: dynamic array, hash map, binary heap,
// treap-based ordered map and union-find. Standard library only for
// std::less, std::swap and std::move; every structure is built here.
#pragma once
#include <algorithm>
#include <cstddef>
#include <cstdint>
#include <functional>
#include <utility>

namespace lib {

// splitmix64: the same generator in all three languages, so a seed
// gives the same numbers (and the same test run) everywhere.
struct Rng {
    uint64_t s;
    explicit Rng(uint64_t seed) : s(seed) {}
    uint64_t next() {
        uint64_t z = (s += 0x9e3779b97f4a7c15ULL);
        z = (z ^ (z >> 30)) * 0xbf58476d1ce4e5b9ULL;
        z = (z ^ (z >> 27)) * 0x94d049bb133111ebULL;
        return z ^ (z >> 31);
    }
    uint64_t below(uint64_t n) { return next() % n; }
};

// ---------------------------------------------------------------- DynArray
// Doubles when full, halves when a quarter full. copies() counts every
// element moved to a new block, the cost the amortized argument bounds.
template <class T>
class DynArray {
    T* data_ = nullptr;
    size_t size_ = 0, cap_ = 0;
    long long copies_ = 0;

    void move_to(size_t cap) {
        T* fresh = new T[cap];
        for (size_t i = 0; i < size_; i++) fresh[i] = std::move(data_[i]);
        copies_ += (long long)size_;
        delete[] data_;
        data_ = fresh;
        cap_ = cap;
    }

public:
    DynArray() = default;
    DynArray(const DynArray&) = delete;
    DynArray& operator=(const DynArray&) = delete;
    ~DynArray() { delete[] data_; }

    void push(const T& x) {
        if (size_ == cap_) move_to(cap_ == 0 ? 1 : 2 * cap_);
        data_[size_++] = x;
    }
    T pop() {  // the array must not be empty
        T x = std::move(data_[--size_]);
        if (cap_ > 1 && 4 * size_ <= cap_) move_to(cap_ / 2);
        return x;
    }
    T& operator[](size_t i) { return data_[i]; }
    const T& operator[](size_t i) const { return data_[i]; }
    T& back() { return data_[size_ - 1]; }
    size_t size() const { return size_; }
    bool empty() const { return size_ == 0; }
    size_t capacity() const { return cap_; }
    long long copies() const { return copies_; }
};

// ---------------------------------------------------------------- HashMap
// Separate chaining, a power-of-two number of buckets, doubling when the
// load factor passes 3/4. The hash is mixed first: without the mix, keys
// that differ only in their high bits would all share bucket 0.
struct Mix64 {
    size_t operator()(uint64_t x) const {
        x ^= x >> 33; x *= 0xff51afd7ed558ccdULL;
        x ^= x >> 33; x *= 0xc4ceb9fe1a85ec53ULL;
        return (size_t)(x ^ (x >> 33));
    }
};

template <class K, class V, class Hash = Mix64>
class HashMap {
    struct Node { K key; V val; Node* next; };
    Node** table_;
    size_t buckets_ = 8, size_ = 0;
    int resizes_ = 0;
    Hash hash_;

    size_t index(const K& k, size_t m) const { return hash_(k) & (m - 1); }

    void grow() {
        size_t m = 2 * buckets_;
        Node** t = new Node*[m]();
        for (size_t b = 0; b < buckets_; b++)
            for (Node* n = table_[b]; n != nullptr;) {
                Node* after = n->next;
                size_t i = index(n->key, m);
                n->next = t[i];
                t[i] = n;
                n = after;
            }
        delete[] table_;
        table_ = t;
        buckets_ = m;
        resizes_++;
    }

public:
    HashMap() : table_(new Node*[8]()) {}
    HashMap(const HashMap&) = delete;
    HashMap& operator=(const HashMap&) = delete;
    ~HashMap() {
        for (size_t b = 0; b < buckets_; b++)
            for (Node* n = table_[b]; n != nullptr;) { Node* after = n->next; delete n; n = after; }
        delete[] table_;
    }

    V* get(const K& k) {
        for (Node* n = table_[index(k, buckets_)]; n != nullptr; n = n->next)
            if (n->key == k) return &n->val;
        return nullptr;
    }
    void put(const K& k, const V& v) {
        if (V* p = get(k)) { *p = v; return; }
        size_t i = index(k, buckets_);
        table_[i] = new Node{k, v, table_[i]};
        if (4 * ++size_ > 3 * buckets_) grow();
    }
    bool remove(const K& k) {
        for (Node** link = &table_[index(k, buckets_)]; *link != nullptr; link = &(*link)->next)
            if ((*link)->key == k) {
                Node* dead = *link;
                *link = dead->next;
                delete dead;
                size_--;
                return true;
            }
        return false;
    }
    size_t size() const { return size_; }
    size_t buckets() const { return buckets_; }
    int resizes() const { return resizes_; }
};

// ---------------------------------------------------------------- BinaryHeap
// A min-heap under any comparator, stored in a DynArray.
inline bool g_break_heap = false;  // test switch: sift down looks at the left child only

template <class T, class Less = std::less<T>>
class BinaryHeap {
    DynArray<T> a_;
    Less less_;

    void sift_up(size_t i) {
        while (i > 0) {
            size_t p = (i - 1) / 2;
            if (!less_(a_[i], a_[p])) break;
            std::swap(a_[i], a_[p]);
            i = p;
        }
    }
    void sift_down(size_t i) {
        size_t n = a_.size();
        while (2 * i + 1 < n) {
            size_t c = 2 * i + 1;
            if (!g_break_heap && c + 1 < n && less_(a_[c + 1], a_[c])) c++;
            if (!less_(a_[c], a_[i])) break;
            std::swap(a_[c], a_[i]);
            i = c;
        }
    }

public:
    explicit BinaryHeap(Less less = Less()) : less_(less) {}
    void push(const T& x) { a_.push(x); sift_up(a_.size() - 1); }
    const T& top() const { return a_[0]; }  // the heap must not be empty
    T pop() {
        T best = a_[0];
        T last = a_.pop();
        if (!a_.empty()) { a_[0] = last; sift_down(0); }
        return best;
    }
    size_t size() const { return a_.size(); }
    bool empty() const { return a_.empty(); }
};

// ---------------------------------------------------------------- TreapMap
// An ordered map: a binary search tree on keys, a heap on random
// priorities, and subtree sizes for k-th key queries.
template <class K, class V>
class TreapMap {
    struct Node {
        K key; V val; uint64_t prio;
        int size = 1;
        Node* l = nullptr;
        Node* r = nullptr;
    };
    Node* root_ = nullptr;
    Rng rng_{20261222};

    static int sz(const Node* t) { return t ? t->size : 0; }
    static void pull(Node* t) { t->size = 1 + sz(t->l) + sz(t->r); }

    static void split(Node* t, const K& k, Node*& lo, Node*& hi) {  // lo: keys < k
        if (!t) { lo = hi = nullptr; return; }
        if (t->key < k) { split(t->r, k, t->r, hi); lo = t; }
        else { split(t->l, k, lo, t->l); hi = t; }
        pull(t);
    }
    static Node* merge(Node* a, Node* b) {  // every key of a < every key of b
        if (!a || !b) return a ? a : b;
        if (a->prio > b->prio) { a->r = merge(a->r, b); pull(a); return a; }
        b->l = merge(a, b->l); pull(b); return b;
    }
    static Node* erase(Node* t, const K& k, bool& done) {
        if (!t) return nullptr;
        if (k < t->key) t->l = erase(t->l, k, done);
        else if (t->key < k) t->r = erase(t->r, k, done);
        else { Node* rest = merge(t->l, t->r); delete t; done = true; return rest; }
        pull(t);
        return t;
    }
    static int height(const Node* t) { return t ? 1 + std::max(height(t->l), height(t->r)) : 0; }
    static void destroy(Node* t) { if (t) { destroy(t->l); destroy(t->r); delete t; } }

public:
    TreapMap() = default;
    TreapMap(const TreapMap&) = delete;
    TreapMap& operator=(const TreapMap&) = delete;
    ~TreapMap() { destroy(root_); }

    V* get(const K& k) {
        for (Node* t = root_; t;) {
            if (k < t->key) t = t->l;
            else if (t->key < k) t = t->r;
            else return &t->val;
        }
        return nullptr;
    }
    void put(const K& k, const V& v) {
        if (V* p = get(k)) { *p = v; return; }
        Node *lo, *hi;
        split(root_, k, lo, hi);
        root_ = merge(merge(lo, new Node{k, v, rng_.next()}), hi);
    }
    bool remove(const K& k) { bool done = false; root_ = erase(root_, k, done); return done; }
    const K* floor(const K& k) const {  // largest key <= k, or nullptr
        const K* best = nullptr;
        for (Node* t = root_; t;)
            if (k < t->key) t = t->l; else { best = &t->key; t = t->r; }
        return best;
    }
    const K* ceiling(const K& k) const {  // smallest key >= k, or nullptr
        const K* best = nullptr;
        for (Node* t = root_; t;)
            if (t->key < k) t = t->r; else { best = &t->key; t = t->l; }
        return best;
    }
    const K& kth(int i) const {  // 0-based; needs 0 <= i < size()
        Node* t = root_;
        for (;;) {
            int left = sz(t->l);
            if (i < left) t = t->l;
            else if (i == left) return t->key;
            else { i -= left + 1; t = t->r; }
        }
    }
    int size() const { return sz(root_); }
    int height() const { return height(root_); }
};

// ---------------------------------------------------------------- UnionFind
// Union by size, path halving, a running count of groups.
class UnionFind {
    DynArray<int> parent_, size_;
    int groups_;

public:
    explicit UnionFind(int n) : groups_(n) {
        for (int i = 0; i < n; i++) { parent_.push(i); size_.push(1); }
    }
    int find(int x) {
        while (parent_[x] != x) {
            parent_[x] = parent_[parent_[x]];
            x = parent_[x];
        }
        return x;
    }
    bool unite(int a, int b) {
        a = find(a); b = find(b);
        if (a == b) return false;
        if (size_[a] < size_[b]) std::swap(a, b);
        parent_[b] = a;
        size_[a] += size_[b];
        groups_--;
        return true;
    }
    bool same(int a, int b) { return find(a) == find(b); }
    int size(int x) { return size_[find(x)]; }
    int groups() const { return groups_; }
};

}  // namespace lib

"""Runs the command script in data/commands.txt through the library.
Usage: python3 demo.py < ../data/commands.txt"""
import sys

from containers import BinaryHeap, DynArray, HashMap, TreapMap, UnionFind


def opt(x):
    return "none" if x is None else str(x)


def yes(b):
    return "true" if b else "false"


def main():
    arr, mp, heap, tree, uf = DynArray(), HashMap(), BinaryHeap(), TreapMap(), None
    out = []
    for line in sys.stdin.read().splitlines():
        if not line or line.startswith("#"):
            continue
        w = line.split()
        box, op = w[0], w[1]
        a = int(w[2]) if len(w) > 2 else 0
        b = int(w[3]) if len(w) > 3 else 0
        res = None
        if box == "array":
            if op == "push": arr.push(a)
            elif op == "set": arr[a] = b
            elif op == "get": res = str(arr[a])
            elif op == "pop": res = str(arr.pop()) if len(arr) else "none"
            elif op == "size": res = str(len(arr))
            elif op == "capacity": res = str(arr.capacity)
            elif op == "copies": res = str(arr.copies)
        elif box == "map":
            if op == "put": mp.put(a, b)
            elif op == "get": res = opt(mp.get(a))
            elif op == "remove": res = yes(mp.remove(a))
            elif op == "size": res = str(len(mp))
        elif box == "heap":
            if op == "push": heap.push(a)
            elif op == "peek": res = str(heap.peek()) if len(heap) else "none"
            elif op == "pop": res = str(heap.pop()) if len(heap) else "none"
            elif op == "size": res = str(len(heap))
        elif box == "tree":
            if op == "put": tree.put(a, b)
            elif op == "get": res = opt(tree.get(a))
            elif op == "remove": res = yes(tree.remove(a))
            elif op == "floor": res = opt(tree.floor(a))
            elif op == "ceiling": res = opt(tree.ceiling(a))
            elif op == "kth": res = str(tree.kth(a)) if a < len(tree) else "none"
            elif op == "size": res = str(len(tree))
        elif box == "uf":
            if op == "init": uf = UnionFind(a)
            elif op == "union": res = yes(uf.union(a, b))
            elif op == "same": res = yes(uf.same(a, b))
            elif op == "size": res = str(uf.size(a))
            elif op == "groups": res = str(uf.groups)
        if res is not None:
            out.append(f"{line} -> {res}")
    print("\n".join(out))


if __name__ == "__main__":
    main()

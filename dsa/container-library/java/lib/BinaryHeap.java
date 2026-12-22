package lib;

import java.util.Comparator;

/** A min-heap under any comparator, stored in a DynArray. */
public final class BinaryHeap<T> {
    /** Test switch: sift down looks at the left child only. */
    public static boolean breakHeap = false;

    private final DynArray<T> a = new DynArray<>();
    private final Comparator<? super T> cmp;

    public BinaryHeap(Comparator<? super T> cmp) { this.cmp = cmp; }

    private boolean less(int i, int j) { return cmp.compare(a.get(i), a.get(j)) < 0; }

    private void swap(int i, int j) { T t = a.get(i); a.set(i, a.get(j)); a.set(j, t); }

    private void siftUp(int i) {
        while (i > 0) {
            int p = (i - 1) / 2;
            if (!less(i, p)) break;
            swap(i, p);
            i = p;
        }
    }

    private void siftDown(int i) {
        int n = a.size();
        while (2 * i + 1 < n) {
            int c = 2 * i + 1;
            if (!breakHeap && c + 1 < n && less(c + 1, c)) c++;
            if (!less(c, i)) break;
            swap(c, i);
            i = c;
        }
    }

    public void push(T x) { a.push(x); siftUp(a.size() - 1); }

    public T peek() { return a.get(0); }  // the heap must not be empty

    public T pop() {
        T best = a.get(0);
        T last = a.pop();
        if (!a.isEmpty()) { a.set(0, last); siftDown(0); }
        return best;
    }

    public int size() { return a.size(); }
    public boolean isEmpty() { return a.isEmpty(); }
}

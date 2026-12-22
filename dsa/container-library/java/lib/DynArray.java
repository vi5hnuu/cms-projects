package lib;

/** Doubles when full, halves when a quarter full; copies() counts elements moved to a new block. */
public final class DynArray<T> {
    private Object[] data = new Object[0];
    private int size = 0;
    private long copies = 0;

    private void moveTo(int cap) {
        Object[] fresh = new Object[cap];
        for (int i = 0; i < size; i++) fresh[i] = data[i];
        copies += size;
        data = fresh;
    }

    public void push(T x) {
        if (size == data.length) moveTo(data.length == 0 ? 1 : 2 * data.length);
        data[size++] = x;
    }

    @SuppressWarnings("unchecked")
    public T pop() {  // the array must not be empty
        T x = (T) data[--size];
        data[size] = null;  // let the garbage collector have it
        if (data.length > 1 && 4 * size <= data.length) moveTo(data.length / 2);
        return x;
    }

    @SuppressWarnings("unchecked")
    public T get(int i) { return (T) data[i]; }

    public void set(int i, T x) { data[i] = x; }
    public int size() { return size; }
    public boolean isEmpty() { return size == 0; }
    public int capacity() { return data.length; }
    public long copies() { return copies; }
}

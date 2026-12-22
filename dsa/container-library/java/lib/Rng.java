package lib;

/** splitmix64: the same generator in all three languages, so a seed gives the same run everywhere. */
public final class Rng {
    private long s;

    public Rng(long seed) { s = seed; }

    public long next() {
        long z = (s += 0x9e3779b97f4a7c15L);
        z = (z ^ (z >>> 30)) * 0xbf58476d1ce4e5b9L;
        z = (z ^ (z >>> 27)) * 0x94d049bb133111ebL;
        return z ^ (z >>> 31);
    }

    /** A number in [0, n), taking the 64 bits as unsigned. */
    public long below(long n) { return Long.remainderUnsigned(next(), n); }
}

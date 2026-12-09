package com.example.objectstore;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Systematic Reed-Solomon over GF(256), the same construction as article 339's program: the generator matrix is
 * an identity block (data chunks stored unchanged) on top of a Cauchy block (parity), so any k of the k + m rows
 * form an invertible matrix and any k chunks rebuild the data.
 */
public final class ReedSolomon {
    private static final int[] EXP = new int[512];
    private static final int[] LOG = new int[256];
    private static final byte[][] MUL = new byte[256][256];   // MUL[a][b] = a * b in GF(256)

    static {
        int x = 1;
        for (int i = 0; i < 255; i++) {
            EXP[i] = x;
            LOG[x] = i;
            x <<= 1;
            if ((x & 0x100) != 0) x ^= 0x11D;   // reduce by the field polynomial
        }
        for (int i = 255; i < 512; i++) EXP[i] = EXP[i - 255];
        for (int a = 1; a < 256; a++) {
            for (int b = 1; b < 256; b++) MUL[a][b] = (byte) EXP[LOG[a] + LOG[b]];
        }
    }

    private final int k;
    private final int m;
    private final int[][] generator;

    public ReedSolomon(int k, int m) {
        this.k = k;
        this.m = m;
        generator = new int[k + m][k];
        for (int i = 0; i < k; i++) generator[i][i] = 1;
        for (int i = 0; i < m; i++) {
            for (int j = 0; j < k; j++) generator[k + i][j] = inv((k + i) ^ j);
        }
    }

    public int k() {
        return k;
    }

    public int m() {
        return m;
    }

    public int chunkLength(int segmentLength) {
        return (segmentLength + k - 1) / k;
    }

    /** Returns k + m chunks of equal length: the segment cut into k pieces (last one zero-padded), then m parity. */
    public byte[][] encode(byte[] segment) {
        int len = chunkLength(segment.length);
        byte[][] chunks = new byte[k + m][];
        for (int i = 0; i < k; i++) {
            chunks[i] = Arrays.copyOfRange(segment, Math.min(i * len, segment.length), Math.min(i * len, segment.length) + len);
        }
        byte[][] data = Arrays.copyOf(chunks, k);
        for (int i = 0; i < m; i++) chunks[k + i] = combine(generator[k + i], data);
        return chunks;
    }

    /**
     * Rebuilds the k data chunks from any k surviving ones. {@code chunks[i]} is null for a lost or corrupt chunk.
     * When all data chunks survive nothing is decoded: that is what "systematic" buys on the read path.
     */
    public byte[][] decodeData(byte[][] chunks) {
        List<Integer> alive = new ArrayList<>();
        for (int i = 0; i < k + m && alive.size() < k; i++) {
            if (chunks[i] != null) alive.add(i);
        }
        if (alive.size() < k) {
            throw new IllegalArgumentException("only " + alive.size() + " chunks survive, need " + k);
        }
        if (alive.get(k - 1) == k - 1) return Arrays.copyOf(chunks, k);   // the first k alive are d1..dk
        int[][] rows = new int[k][];
        byte[][] inputs = new byte[k][];
        for (int r = 0; r < k; r++) {
            rows[r] = generator[alive.get(r)];
            inputs[r] = chunks[alive.get(r)];
        }
        int[][] inverse = invert(rows);   // solve: surviving chunks = rows x data
        byte[][] data = new byte[k][];
        for (int i = 0; i < k; i++) data[i] = combine(inverse[i], inputs);
        return data;
    }

    /** One output chunk = XOR-sum of (coefficient x input chunk), byte by byte. */
    private static byte[] combine(int[] row, byte[][] inputs) {
        byte[] out = new byte[inputs[0].length];
        for (int j = 0; j < row.length; j++) {
            if (row[j] == 0) continue;
            byte[] table = MUL[row[j]];
            byte[] in = inputs[j];
            for (int t = 0; t < out.length; t++) out[t] ^= table[in[t] & 0xFF];
        }
        return out;
    }

    /** Gauss-Jordan elimination in GF(256); addition and subtraction are both XOR. */
    private static int[][] invert(int[][] matrix) {
        int n = matrix.length;
        int[][] a = new int[n][2 * n];
        for (int i = 0; i < n; i++) {
            System.arraycopy(matrix[i], 0, a[i], 0, n);
            a[i][n + i] = 1;
        }
        for (int col = 0; col < n; col++) {
            int pivot = col;
            while (a[pivot][col] == 0) pivot++;
            int[] swap = a[col];
            a[col] = a[pivot];
            a[pivot] = swap;
            int f = inv(a[col][col]);
            for (int j = 0; j < 2 * n; j++) a[col][j] = mul(f, a[col][j]);
            for (int r = 0; r < n; r++) {
                int g = a[r][col];
                if (r == col || g == 0) continue;
                for (int j = 0; j < 2 * n; j++) a[r][j] ^= mul(g, a[col][j]);
            }
        }
        int[][] inverse = new int[n][];
        for (int i = 0; i < n; i++) inverse[i] = Arrays.copyOfRange(a[i], n, 2 * n);
        return inverse;
    }

    private static int mul(int a, int b) {
        return MUL[a][b] & 0xFF;
    }

    private static int inv(int a) {
        return EXP[255 - LOG[a]];
    }
}

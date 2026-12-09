package com.example.objectstore;

import java.io.InputStream;
import java.util.concurrent.CountDownLatch;

/**
 * A request body that runs an action once, when the upload reaches a given byte: wait on a latch (a PUT paused
 * in the middle) or move the clock (a very slow client).
 */
final class StagedBody extends InputStream {
    private final byte[] data;
    private final int at;
    private final Runnable action;
    private int pos;
    private boolean fired;

    StagedBody(byte[] data, int at, Runnable action) {
        this.data = data;
        this.at = at;
        this.action = action;
    }

    static StagedBody pausedAt(byte[] data, int at, CountDownLatch resume) {
        return new StagedBody(data, at, () -> {
            try {
                resume.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
    }

    @Override
    public int read() {
        byte[] one = new byte[1];
        return read(one, 0, 1) < 0 ? -1 : one[0] & 0xFF;
    }

    @Override
    public int read(byte[] b, int off, int len) {
        if (pos == at && !fired) {
            fired = true;
            action.run();
        }
        if (pos >= data.length) return -1;
        int limit = pos < at ? at : data.length;
        int n = Math.min(len, limit - pos);
        System.arraycopy(data, pos, b, off, n);
        pos += n;
        return n;
    }
}

package com.example.wallet;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.zip.CRC32;

/**
 * A partition's append-only event log: one line per event, {@code <crc32> <json>}. Position n is
 * the n-th event (1-based). On open, a torn or corrupt tail (a crash in the middle of a write) is
 * cut off at the first line whose checksum doesn't match.
 */
public class EventLog implements AutoCloseable {
    private final Path path;
    private final FileChannel channel;
    private final List<Event> recovered;
    private long position;                 // events written
    private long size;                     // bytes written
    private volatile long syncedSize;      // bytes known to be on disk

    public EventLog(Path path) {
        this.path = path;
        try {
            Read read = read(path, Long.MAX_VALUE);
            channel = FileChannel.open(path, StandardOpenOption.CREATE, StandardOpenOption.READ,
                    StandardOpenOption.WRITE);
            channel.truncate(read.validBytes);   // drop a torn tail before appending after it
            channel.position(read.validBytes);
            channel.force(true);
            recovered = read.events;
            position = read.events.size();
            size = syncedSize = read.validBytes;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** The events found on open, for rebuilding the state. */
    public List<Event> recovered() {
        return recovered;
    }

    /** Appends the events in one write and returns the position of the last one. Not durable yet. */
    public long append(List<Event> events) {
        if (events.isEmpty()) {
            return position;
        }
        StringBuilder lines = new StringBuilder();
        for (Event event : events) {
            lines.append(encode(event));
        }
        ByteBuffer buffer = ByteBuffer.wrap(lines.toString().getBytes(StandardCharsets.UTF_8));
        try {
            while (buffer.hasRemaining()) {
                size += channel.write(buffer);
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        position += events.size();
        return position;
    }

    /** Waits until everything appended is on disk (fdatasync). One call covers a whole batch. */
    public void sync() {
        if (size == syncedSize) {
            return;
        }
        try {
            channel.force(false);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        syncedSize = size;
    }

    public long position() {
        return position;
    }

    /** The durable events, read back from the file: what an auditor's replay works from. */
    public List<Event> readDurable() {
        try {
            return read(path, syncedSize).events;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Simulates losing the machine: bytes written but not yet synced vanish with the page cache. */
    void loseUnsynced() {
        try (FileChannel c = FileChannel.open(path, StandardOpenOption.WRITE)) {
            c.truncate(syncedSize);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void close() {
        try {
            channel.close();
        } catch (IOException ignored) {
            // closing after a crash: nothing left to save
        }
    }

    static String encode(Event event) {
        String json = Json.MAPPER.writeValueAsString(event);
        return HexFormat.of().toHexDigits((int) crc(json.getBytes(StandardCharsets.UTF_8))) + " " + json + "\n";
    }

    private record Read(List<Event> events, long validBytes) {}

    private static Read read(Path path, long limit) throws IOException {
        List<Event> events = new ArrayList<>();
        if (!Files.exists(path)) {
            return new Read(events, 0);
        }
        byte[] bytes = Files.readAllBytes(path);
        int end = (int) Math.min(bytes.length, limit);
        int start = 0;
        while (start < end) {
            int newline = indexOf(bytes, (byte) '\n', start, end);
            if (newline < 0 || newline - start < 10 || bytes[start + 8] != ' ') {
                break;                                     // incomplete or malformed: a torn tail
            }
            byte[] json = java.util.Arrays.copyOfRange(bytes, start + 9, newline);
            long expected = Long.parseLong(new String(bytes, start, 8, StandardCharsets.US_ASCII), 16);
            if (crc(json) != expected) {
                break;
            }
            events.add(Json.MAPPER.readValue(json, Event.class));
            start = newline + 1;
        }
        return new Read(events, start);
    }

    private static int indexOf(byte[] bytes, byte b, int from, int to) {
        for (int i = from; i < to; i++) {
            if (bytes[i] == b) {
                return i;
            }
        }
        return -1;
    }

    private static long crc(byte[] data) {
        CRC32 crc = new CRC32();
        crc.update(data);
        return crc.getValue();
    }
}

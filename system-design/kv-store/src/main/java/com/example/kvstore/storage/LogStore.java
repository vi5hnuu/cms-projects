package com.example.kvstore.storage;

import com.example.kvstore.model.StoredRecord;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.BiFunction;
import java.util.zip.CRC32C;

/**
 * A log-structured store: every put appends an entry to one file, and an in-memory index maps each key to the
 * offset of its latest entry. Old entries become garbage that compaction removes by copying only the live
 * entries into a new file. On start the index is rebuilt by scanning the log; a torn last entry (a crash in
 * the middle of an append) fails its checksum and is cut off.
 *
 * <p>Entry layout: [int length][int crc32c of payload][payload = JSON {key, record}], record null = removed.
 */
public final class LogStore implements AutoCloseable {

    record Entry(String key, StoredRecord record) {
    }

    public record CompactionResult(long bytesBefore, long bytesAfter, int keysBefore, int keysAfter) {
    }

    private static final int HEADER = 8;
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final Path file;
    private final boolean syncEveryWrite;
    private final Map<String, Long> index = new HashMap<>();
    private FileChannel channel;
    private long size;
    private long truncatedBytes;

    /**
     * @param syncEveryWrite true: fsync before a put returns ("batch" mode); false: the caller syncs
     *                       periodically ("periodic" mode, a crash of the machine can lose the last interval)
     */
    public LogStore(Path file, boolean syncEveryWrite) {
        this.file = file;
        this.syncEveryWrite = syncEveryWrite;
        try {
            Files.createDirectories(file.toAbsolutePath().getParent());
            channel = open(file);
            recover();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public synchronized StoredRecord get(String key) {
        Long offset = index.get(key);
        return offset == null ? null : readAt(offset).record();
    }

    public synchronized void put(String key, StoredRecord record) {
        long offset = append(new Entry(key, record));
        index.put(key, offset);
    }

    public synchronized void remove(String key) {
        if (index.remove(key) != null) {
            append(new Entry(key, null));
        }
    }

    public synchronized Set<String> keys() {
        return new TreeSet<>(index.keySet());
    }

    public synchronized int keyCount() {
        return index.size();
    }

    public synchronized long fileSize() {
        return size;
    }

    /** Bytes cut off a torn tail when the log was opened. */
    public synchronized long truncatedBytes() {
        return truncatedBytes;
    }

    public synchronized void sync() {
        try {
            channel.force(false);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * Rewrites the log with only the latest entry of each key, after passing it through {@code keep}
     * (return null to drop the key, e.g. a purgeable tombstone). The new file replaces the old one atomically.
     */
    public synchronized CompactionResult compact(BiFunction<String, StoredRecord, StoredRecord> keep) {
        long before = size;
        int keysBefore = index.size();
        Path tmp = file.resolveSibling(file.getFileName() + ".compact");
        try (FileChannel out = FileChannel.open(tmp, StandardOpenOption.CREATE, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING)) {
            Map<String, Long> newIndex = new HashMap<>();
            long pos = 0;
            for (String key : new TreeSet<>(index.keySet())) {
                StoredRecord kept = keep.apply(key, readAt(index.get(key)).record());
                if (kept != null) {
                    ByteBuffer buf = encode(new Entry(key, kept));
                    newIndex.put(key, pos);
                    pos += buf.remaining();
                    while (buf.hasRemaining()) {
                        out.write(buf);
                    }
                }
            }
            out.force(true);
            channel.close();
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            channel = open(file);
            index.clear();
            index.putAll(newIndex);
            size = pos;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return new CompactionResult(before, size, keysBefore, index.size());
    }

    @Override
    public synchronized void close() {
        try {
            channel.force(false);
            channel.close();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static FileChannel open(Path file) throws IOException {
        return FileChannel.open(file, StandardOpenOption.CREATE, StandardOpenOption.READ, StandardOpenOption.WRITE);
    }

    private void recover() throws IOException {
        long fileLength = channel.size();
        long pos = 0;
        ByteBuffer header = ByteBuffer.allocate(HEADER);
        while (pos + HEADER <= fileLength) {
            header.clear();
            channel.read(header, pos);
            header.flip();
            int length = header.getInt();
            int crc = header.getInt();
            if (length <= 0 || pos + HEADER + length > fileLength) {
                break;
            }
            ByteBuffer payload = ByteBuffer.allocate(length);
            channel.read(payload, pos + HEADER);
            if (crc32c(payload.array()) != crc) {
                break;
            }
            Entry entry = JSON.readValue(payload.array(), Entry.class);
            if (entry.record() == null) {
                index.remove(entry.key());
            } else {
                index.put(entry.key(), pos);
            }
            pos += HEADER + length;
        }
        truncatedBytes = fileLength - pos;
        if (truncatedBytes > 0) {
            channel.truncate(pos);
        }
        size = pos;
    }

    private long append(Entry entry) {
        ByteBuffer buf = encode(entry);
        long offset = size;
        try {
            while (buf.hasRemaining()) {
                size += channel.write(buf, size);
            }
            if (syncEveryWrite) {
                channel.force(false);
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return offset;
    }

    private Entry readAt(long offset) {
        try {
            ByteBuffer header = ByteBuffer.allocate(HEADER);
            channel.read(header, offset);
            header.flip();
            ByteBuffer payload = ByteBuffer.allocate(header.getInt());
            channel.read(payload, offset + HEADER);
            return JSON.readValue(payload.array(), Entry.class);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static ByteBuffer encode(Entry entry) {
        byte[] payload = JSON.writeValueAsBytes(entry);
        ByteBuffer buf = ByteBuffer.allocate(HEADER + payload.length);
        buf.putInt(payload.length).putInt(crc32c(payload)).put(payload).flip();
        return buf;
    }

    private static int crc32c(byte[] bytes) {
        CRC32C crc = new CRC32C();
        crc.update(bytes);
        return (int) crc.getValue();
    }
}

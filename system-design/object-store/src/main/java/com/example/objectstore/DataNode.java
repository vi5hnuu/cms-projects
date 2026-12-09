package com.example.objectstore;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.TreeSet;
import java.util.concurrent.Executors;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.CRC32C;

/**
 * A data node: stores chunks by name as files, each written with its CRC32C and flushed to disk before the node
 * answers, and checks that CRC on every read. It knows nothing about keys, buckets or metadata.
 *
 * <pre>
 * PUT    /chunks/{objectId}.{segment}.{index}   201 once the chunk is on disk
 * GET    /chunks/{objectId}.{segment}.{index}   200, 404 missing, 500 checksum mismatch (corrupt)
 * GET    /objects?bornBefore={epochMillis}      object IDs with chunks here, born before that time
 * DELETE /objects/{objectId}                    delete every chunk of that object ID
 * </pre>
 */
public final class DataNode {
    private static final Pattern CHUNK = Pattern.compile("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\\.\\d+\\.\\d+");

    private final Path dir;
    private final HttpServer server;

    private DataNode(int port, Path dir) throws IOException {
        this.dir = Files.createDirectories(dir);
        server = HttpServer.create(new InetSocketAddress(port), 128);
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/", this::handle);
        server.start();
    }

    public static DataNode start(int port, Path dir) throws IOException {
        return new DataNode(port, dir);
    }

    public int port() {
        return server.getAddress().getPort();
    }

    public void stop() {
        server.stop(0);
    }

    private void handle(HttpExchange ex) throws IOException {
        try {
            String path = ex.getRequestURI().getPath();
            String method = ex.getRequestMethod();
            if (path.equals("/health")) {
                reply(ex, 200, "UP".getBytes(StandardCharsets.UTF_8));
            } else if (path.startsWith("/chunks/") && CHUNK.matcher(path.substring(8)).matches()) {
                Path file = dir.resolve(path.substring(8));
                if (method.equals("PUT")) {
                    write(file, ex.getRequestBody().readAllBytes());
                    reply(ex, 201, new byte[0]);
                } else if (method.equals("GET")) {
                    read(ex, file);
                } else {
                    reply(ex, 405, new byte[0]);
                }
            } else if (path.equals("/objects") && method.equals("GET")) {
                long bornBefore = Long.parseLong(ex.getRequestURI().getQuery().replace("bornBefore=", ""));
                reply(ex, 200, String.join("\n", objectIdsBornBefore(Instant.ofEpochMilli(bornBefore))).getBytes(StandardCharsets.UTF_8));
            } else if (path.startsWith("/objects/") && method.equals("DELETE")) {
                delete(ObjectId.parse(path.substring(9)));
                reply(ex, 204, new byte[0]);
            } else {
                reply(ex, 404, new byte[0]);
            }
        } catch (RuntimeException e) {
            reply(ex, 400, String.valueOf(e.getMessage()).getBytes(StandardCharsets.UTF_8));
        } finally {
            ex.close();
        }
    }

    /** File = 4-byte CRC32C + bytes. Written to a temp file, flushed, then renamed, so a reader never sees half. */
    private void write(Path file, byte[] data) throws IOException {
        CRC32C crc = new CRC32C();
        crc.update(data);
        Path tmp = Files.createTempFile(dir, file.getFileName().toString(), ".tmp");
        try (FileChannel ch = FileChannel.open(tmp, StandardOpenOption.WRITE)) {
            ByteBuffer buf = ByteBuffer.allocate(4 + data.length).putInt((int) crc.getValue()).put(data).flip();
            while (buf.hasRemaining()) ch.write(buf);
            ch.force(true);                                        // on disk before we acknowledge
        }
        Files.move(tmp, file, StandardCopyOption.ATOMIC_MOVE);
        try (FileChannel d = FileChannel.open(dir, StandardOpenOption.READ)) {
            d.force(true);                                         // and the rename too
        }
    }

    private void read(HttpExchange ex, Path file) throws IOException {
        if (!Files.exists(file)) {
            reply(ex, 404, new byte[0]);
            return;
        }
        ByteBuffer buf = ByteBuffer.wrap(Files.readAllBytes(file));
        int stored = buf.getInt();
        byte[] data = new byte[buf.remaining()];
        buf.get(data);
        CRC32C crc = new CRC32C();
        crc.update(data);
        if ((int) crc.getValue() != stored) {
            reply(ex, 500, "checksum mismatch".getBytes(StandardCharsets.UTF_8));   // treated like a lost chunk
            return;
        }
        reply(ex, 200, data);
    }

    private TreeSet<String> objectIdsBornBefore(Instant cutoff) throws IOException {
        try (Stream<Path> files = Files.list(dir)) {
            TreeSet<String> ids = new TreeSet<>();
            files.map(p -> p.getFileName().toString())
                    .filter(name -> CHUNK.matcher(name).matches())
                    .map(name -> name.substring(0, 36))
                    .filter(id -> ObjectId.parse(id).bornAt().isBefore(cutoff))
                    .forEach(ids::add);
            return ids;
        }
    }

    private void delete(ObjectId id) throws IOException {
        try (Stream<Path> files = Files.list(dir)) {
            files.filter(p -> p.getFileName().toString().startsWith(id + "."))
                    .forEach(p -> {
                        try {
                            Files.deleteIfExists(p);
                        } catch (IOException e) {
                            throw new UncheckedIOException(e);
                        }
                    });
        }
    }

    private static void reply(HttpExchange ex, int status, byte[] body) throws IOException {
        ex.sendResponseHeaders(status, body.length == 0 ? -1 : body.length);
        if (body.length > 0) ex.getResponseBody().write(body);
    }
}

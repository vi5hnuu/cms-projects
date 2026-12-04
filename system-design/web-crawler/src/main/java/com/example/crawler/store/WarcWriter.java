package com.example.crawler.store;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.HexFormat;
import java.util.UUID;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * Page storage in WARC files (ISO 28500, the format of web archives and Common Crawl). Each record is gzipped
 * on its own and appended, so one page can be read back from (file, offset, length) without touching the rest:
 * the pointer that a pages.fetched event carries. A duplicate gets a short "revisit" record pointing at the copy
 * stored first, instead of the full page again.
 */
public class WarcWriter {
    public record WarcRef(String file, long offset, long length) {}

    private static final long MAX_FILE_BYTES = 100L * 1024 * 1024;   // production uses ~1 GB files in object storage
    private static final String REVISIT_PROFILE = "http://netpreserve.org/warc/1.1/revisit/identical-payload-digest";

    private final Path dir;
    private int fileNo;

    public WarcWriter(Path dir) {
        this.dir = dir;
        try {
            Files.createDirectories(dir);
            try (var files = Files.list(dir)) {
                fileNo = (int) files.filter(p -> p.getFileName().toString().endsWith(".warc.gz")).count();
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** A full response record: our request target, the status line, the headers we kept, the body. */
    public WarcRef response(String uri, Instant date, int status, String contentType, byte[] body, byte[] sha256) {
        String http = "HTTP/1.1 " + status + "\r\nContent-Type: " + contentType + "\r\nContent-Length: " + body.length + "\r\n\r\n";
        byte[] block = concat(http.getBytes(StandardCharsets.ISO_8859_1), body);
        return append("response", uri, date, sha256, block, "");
    }

    /** "Same payload as that earlier record": a few hundred bytes instead of the page. */
    public WarcRef revisit(String uri, Instant date, int status, byte[] sha256, String refersTo) {
        byte[] block = ("HTTP/1.1 " + status + "\r\n\r\n").getBytes(StandardCharsets.ISO_8859_1);
        return append("revisit", uri, date, sha256, block,
            "WARC-Profile: " + REVISIT_PROFILE + "\r\nWARC-Refers-To-Target-URI: " + refersTo + "\r\n");
    }

    private synchronized WarcRef append(String type, String uri, Instant date, byte[] sha256, byte[] block, String extra) {
        String header = "WARC/1.1\r\n"
            + "WARC-Type: " + type + "\r\n"
            + "WARC-Record-ID: <urn:uuid:" + UUID.randomUUID() + ">\r\n"
            + "WARC-Date: " + date + "\r\n"
            + "WARC-Target-URI: " + uri + "\r\n"
            + "WARC-Payload-Digest: sha256:" + HexFormat.of().formatHex(sha256) + "\r\n"
            + extra
            + "Content-Type: application/http;msgtype=response\r\n"
            + "Content-Length: " + block.length + "\r\n\r\n";
        ByteArrayOutputStream gz = new ByteArrayOutputStream();
        try (GZIPOutputStream out = new GZIPOutputStream(gz)) {           // one gzip member per record
            out.write(header.getBytes(StandardCharsets.UTF_8));
            out.write(block);
            out.write("\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        try {
            Path file = dir.resolve(String.format("crawl-%05d.warc.gz", fileNo));
            if (Files.exists(file) && Files.size(file) + gz.size() > MAX_FILE_BYTES) {
                fileNo++;
                file = dir.resolve(String.format("crawl-%05d.warc.gz", fileNo));
            }
            try (FileChannel ch = FileChannel.open(file, StandardOpenOption.CREATE, StandardOpenOption.WRITE, StandardOpenOption.APPEND)) {
                long offset = ch.size();
                ch.write(java.nio.ByteBuffer.wrap(gz.toByteArray()));
                ch.force(false);
                return new WarcRef(file.getFileName().toString(), offset, gz.size());
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Reads one record back by its pointer, uncompressed. */
    public String read(WarcRef ref) {
        try (FileChannel ch = FileChannel.open(dir.resolve(ref.file()), StandardOpenOption.READ)) {
            java.nio.ByteBuffer buf = java.nio.ByteBuffer.allocate((int) ref.length());
            while (buf.hasRemaining() && ch.read(buf, ref.offset() + buf.position()) > 0) { }
            try (InputStream in = new GZIPInputStream(new java.io.ByteArrayInputStream(buf.array()))) {
                return new String(in.readAllBytes(), StandardCharsets.UTF_8);
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static byte[] concat(byte[] a, byte[] b) {
        byte[] out = new byte[a.length + b.length];
        System.arraycopy(a, 0, out, 0, a.length);
        System.arraycopy(b, 0, out, a.length, b.length);
        return out;
    }
}

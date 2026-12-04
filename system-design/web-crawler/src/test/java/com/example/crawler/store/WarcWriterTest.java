package com.example.crawler.store;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.crawler.url.Fingerprint;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.zip.GZIPInputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Per-record gzip: one page is read back by (file, offset, length); the whole file is still one valid gzip stream. */
class WarcWriterTest {
    @TempDir Path dir;

    @Test
    void oneRecordIsReadBackByItsPointer() throws IOException {
        WarcWriter warc = new WarcWriter(dir);
        Instant t = Instant.parse("2026-11-27T12:00:02Z");
        byte[] a = "<html>first</html>".getBytes(StandardCharsets.UTF_8);
        byte[] b = "<html>second page</html>".getBytes(StandardCharsets.UTF_8);
        WarcWriter.WarcRef r1 = warc.response("http://a.example/1", t, 200, "text/html", a, Fingerprint.sha256(a));
        WarcWriter.WarcRef r2 = warc.response("http://a.example/2", t, 200, "text/html", b, Fingerprint.sha256(b));
        WarcWriter.WarcRef r3 = warc.revisit("http://mirror.example/2", t, 200, Fingerprint.sha256(b), "http://a.example/2");

        assertThat(r2.offset()).isEqualTo(r1.offset() + r1.length());
        String second = warc.read(r2);
        assertThat(second).startsWith("WARC/1.1\r\nWARC-Type: response\r\n").contains("WARC-Target-URI: http://a.example/2")
            .contains("HTTP/1.1 200").endsWith("<html>second page</html>\r\n\r\n");
        assertThat(warc.read(r3)).contains("WARC-Type: revisit", "WARC-Refers-To-Target-URI: http://a.example/2")
            .doesNotContain("second page");
        assertThat(r3.length()).isLessThan(r2.length() + 200);

        try (InputStream in = new GZIPInputStream(Files.newInputStream(dir.resolve(r1.file())))) {
            String all = new String(in.readAllBytes(), StandardCharsets.UTF_8);    // concatenated members = one stream
            assertThat(all).contains("first", "second page", "revisit");
        }
    }
}

package com.example.video;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.TimeUnit;

/** Runs ffmpeg or ffprobe and returns what it printed; a non-zero exit is a (retryable) task failure. */
final class Ffmpeg {
    record Run(int exitCode, String output) {}

    static Run run(List<String> cmd) throws IOException, InterruptedException {
        Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
        byte[] out = p.getInputStream().readAllBytes();          // drain first, or a chatty process blocks
        if (!p.waitFor(10, TimeUnit.MINUTES)) {
            p.destroyForcibly();
            throw new IOException(cmd.getFirst() + " timed out");
        }
        return new Run(p.exitValue(), new String(out, StandardCharsets.UTF_8));
    }

    static String check(List<String> cmd) throws IOException, InterruptedException {
        Run r = run(cmd);
        if (r.exitCode() != 0)
            throw new IOException(cmd.getFirst() + " exited " + r.exitCode() + ": " + firstLine(r.output()));
        return r.output();
    }

    static String firstLine(String s) {
        String t = s.strip();
        int nl = t.indexOf('\n');
        return nl < 0 ? t : t.substring(0, nl);
    }

    private Ffmpeg() {}
}

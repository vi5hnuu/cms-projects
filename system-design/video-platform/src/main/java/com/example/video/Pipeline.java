package com.example.video;

import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;

/**
 * The processing graph for one upload (article 306, deep dive 4), defined in code once the probe knows
 * the video's length and height:
 *
 * <pre>
 * probe ─► encode/{rung}/{chunk} ─► package/{rung} ─► publish/1 (240p, 360p) ─► publish/2 (+720p)
 * </pre>
 *
 * The article's ladder has five rungs and 20-second chunks; the project keeps three rungs and 8-second
 * chunks so a 20-second test clip still has several chunks per rung.
 */
public final class Pipeline {
    public static final int SEGMENT_SECONDS = 4;
    public static final int CHUNK_SECONDS = 8;          // a whole number of segments
    public static final List<Rung> LADDER = List.of(
            new Rung("h264_240", 240, 300, 1),
            new Rung("h264_360", 360, 600, 1),
            new Rung("h264_720", 720, 2200, 2));

    /** A task to enqueue: its unique name, its priority (the media version it serves) and what it waits for. */
    public record Step(String name, int priority, List<String> dependsOn) {}

    public static List<Step> plan(double durationSeconds, int sourceHeight) {
        List<Rung> rungs = rungsFor(sourceHeight);
        List<Chunk> chunks = chunks(durationSeconds);
        List<Step> steps = new ArrayList<>();
        for (Rung rung : rungs) {
            List<String> encodes = new ArrayList<>();
            for (Chunk c : chunks) {
                String name = "encode/" + rung.name() + "/" + c.index();
                steps.add(new Step(name, rung.version(), List.of()));
                encodes.add(name);
            }
            steps.add(new Step("package/" + rung.name(), rung.version(), encodes));
        }
        TreeSet<Integer> versions = new TreeSet<>(rungs.stream().map(Rung::version).toList());
        for (int v : versions) {
            List<String> deps = new ArrayList<>(rungs.stream().filter(r -> r.version() == v)
                    .map(r -> "package/" + r.name()).toList());
            Integer previous = versions.lower(v);
            if (previous != null) deps.add("publish/" + previous);   // never publish 2 before 1
            steps.add(new Step("publish/" + v, v, deps));
        }
        return steps;
    }

    /** No upscaling: rungs taller than the original are skipped (the lowest rung is always kept). */
    static List<Rung> rungsFor(int sourceHeight) {
        List<Rung> rungs = LADDER.stream().filter(r -> r.height() <= sourceHeight).toList();
        return rungs.isEmpty() ? List.of(LADDER.getFirst()) : rungs;
    }

    static List<Chunk> chunks(double durationSeconds) {
        List<Chunk> chunks = new ArrayList<>();
        for (int i = 0; i * CHUNK_SECONDS < durationSeconds; i++) {
            double start = i * CHUNK_SECONDS;
            chunks.add(new Chunk(i, start, Math.min(CHUNK_SECONDS, durationSeconds - start)));
        }
        return chunks;
    }

    static Rung rung(String name) {
        return LADDER.stream().filter(r -> r.name().equals(name)).findFirst().orElseThrow();
    }

    private Pipeline() {}
}

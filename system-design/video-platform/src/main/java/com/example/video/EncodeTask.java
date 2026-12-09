package com.example.video;

import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** encode/{rung}/{chunk}: one chunk of one rung. Many of these run in parallel on different workers. */
@Component
class EncodeTask implements Task {
    private final Storage storage;
    private final JdbcClient db;

    EncodeTask(Storage storage, JdbcClient db) {
        this.storage = storage;
        this.db = db;
    }

    @Override
    public boolean handles(String jobName) {
        return jobName.startsWith("encode/");
    }

    @Override
    public Result run(Job job, Path workDir) throws Exception {
        String[] parts = job.name().split("/");               // encode, h264_240, 2
        Rung rung = Pipeline.rung(parts[1]);
        double duration = db.sql("SELECT duration_s FROM videos WHERE id = ?").param(job.videoId())
                .query(Double.class).single();
        Chunk chunk = Pipeline.chunks(duration).get(Integer.parseInt(parts[2]));
        String originalUrl = storage.readUrl(Storage.ORIGINALS, job.videoId());
        Path out = workDir.resolve("chunk.mp4");

        // EncodeTask: one chunk of one rung, with keyframes exactly on the 4-second segment grid.
        List<String> cmd = List.of("ffmpeg", "-y", "-loglevel", "error",
                "-ss", seconds(chunk.start()), "-t", seconds(chunk.length()),
                "-i", originalUrl,                                    // pre-signed GET of originals/{video_id}
                "-vf", "scale=-2:" + rung.height(),
                "-c:v", "libx264", "-preset", "medium",
                "-crf", "23", "-maxrate", rung.kbit() + "k", "-bufsize", 2 * rung.kbit() + "k",  // capped constant quality
                "-force_key_frames", "expr:gte(t,n_forced*4)", "-sc_threshold", "0",            // a keyframe every 4 s, no others
                "-an", out.toString());
        Ffmpeg.check(cmd);                                            // a non-zero exit fails this attempt; it is retried

        // Same job, same key: a retried or duplicated run overwrites the chunk with the same encode.
        String key = chunkKey(job.videoId(), rung, chunk.index());
        storage.put(Storage.WORK, key, out, "video/mp4", "no-store");
        return new Result(key, List.of());
    }

    static String chunkKey(String videoId, Rung rung, int index) {
        return "%s/%s/chunk_%03d.mp4".formatted(videoId, rung.name(), index);
    }

    static String seconds(double s) {
        return String.format(Locale.ROOT, "%.3f", s);
    }
}

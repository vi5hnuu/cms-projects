package com.example.video;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/**
 * publish/{version}: writes the version's master playlist, then flips the database in one transaction
 * (renditions + media version, and status ready for version 1). Files first, pointer last: playback URLs
 * never name a version whose files aren't all there.
 */
@Component
class PublishTask implements Task {
    private final Storage storage;
    private final JobQueue jobs;
    private final JdbcClient db;
    private final TransactionTemplate tx;
    private final JsonMapper json;

    PublishTask(Storage storage, JobQueue jobs, JdbcClient db, TransactionTemplate tx, JsonMapper json) {
        this.storage = storage;
        this.jobs = jobs;
        this.db = db;
        this.tx = tx;
        this.json = json;
    }

    @Override
    public boolean handles(String jobName) {
        return jobName.startsWith("publish/");
    }

    @Override
    public Result run(Job job, Path workDir) throws Exception {
        int version = Integer.parseInt(job.name().substring("publish/".length()));
        List<Rendition> renditions = jobs.outputs(job.videoId(), "package/").values().stream()
                .map(o -> json.readValue(o, Rendition.class))
                .filter(r -> r.version() <= version).toList();

        Path master = Files.writeString(workDir.resolve("master.m3u8"), MasterPlaylist.build(version, renditions));
        String key = job.videoId() + "/" + version + "/master.m3u8";
        storage.put(Storage.MEDIA, key, master, "application/vnd.apple.mpegurl", Storage.IMMUTABLE);

        tx.executeWithoutResult(s -> {
            for (Rendition r : renditions)
                db.sql("""
                        INSERT INTO renditions (video_id, codec, height, width, kbit, bandwidth, media_version)
                        VALUES (?, 'h264', ?, ?, ?, ?, ?) ON CONFLICT DO NOTHING""")
                        .params(job.videoId(), r.height(), r.width(), r.kbit(), r.bandwidth(), r.version()).update();
            // Only ever forward: a late or repeated publish of an older version changes nothing.
            db.sql("""
                    UPDATE videos SET media_version = ?, status = CASE WHEN status = 'processing' THEN 'ready' ELSE status END
                    WHERE id = ? AND media_version < ? AND status IN ('processing', 'ready')""")
                    .params(version, job.videoId(), version).update();
        });
        return new Result(key, List.of());
    }
}

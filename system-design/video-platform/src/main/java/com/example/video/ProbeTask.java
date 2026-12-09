package com.example.video;

import java.nio.file.Path;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The first, quick check: is the original a video, how long and how tall is it? A file that isn't a video
 * fails the workflow at once with a reason, instead of occupying encoders. Then it plans the rest.
 */
@Component
class ProbeTask implements Task {
    private final Storage storage;
    private final JdbcClient db;
    private final JsonMapper json;

    ProbeTask(Storage storage, JdbcClient db, JsonMapper json) {
        this.storage = storage;
        this.db = db;
        this.json = json;
    }

    @Override
    public boolean handles(String jobName) {
        return jobName.equals("probe");
    }

    @Override
    public Result run(Job job, Path workDir) throws Exception {
        String originalUrl = storage.readUrl(Storage.ORIGINALS, job.videoId());
        Ffmpeg.Run probe = Ffmpeg.run(List.of("ffprobe", "-v", "error", "-select_streams", "v:0",
                "-show_entries", "stream=width,height:format=duration", "-of", "json", originalUrl));
        if (probe.exitCode() != 0)                            // keep the signed URL out of the reason users see
            throw new PermanentFailure("not a video file (" + Ffmpeg.firstLine(probe.output()).replace(originalUrl + ": ", "") + ")");
        JsonNode info = json.readTree(probe.output());
        JsonNode stream = info.path("streams").path(0);
        double duration = info.path("format").path("duration").asDouble(0);
        if (stream.isMissingNode() || duration <= 0) throw new PermanentFailure("no video stream");
        int width = stream.path("width").asInt(), height = stream.path("height").asInt();

        db.sql("UPDATE videos SET duration_s = ? WHERE id = ?").params(duration, job.videoId()).update();
        return new Result(json.writeValueAsString(new Probe(duration, width, height)), Pipeline.plan(duration, height));
    }

    record Probe(double duration, int width, int height) {}
}

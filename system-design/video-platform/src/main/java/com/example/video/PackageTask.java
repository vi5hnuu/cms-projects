package com.example.video;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * package/{rung}: joins the rung's chunks without re-encoding and cuts them into 4-second CMAF segments
 * (fragmented MP4) with an HLS media playlist, written under media/{video_id}/{version}/{rung}/.
 */
@Component
class PackageTask implements Task {
    private final Storage storage;
    private final JdbcClient db;
    private final JsonMapper json;

    PackageTask(Storage storage, JdbcClient db, JsonMapper json) {
        this.storage = storage;
        this.db = db;
        this.json = json;
    }

    @Override
    public boolean handles(String jobName) {
        return jobName.startsWith("package/");
    }

    @Override
    public Result run(Job job, Path workDir) throws Exception {
        Rung rung = Pipeline.rung(job.name().substring("package/".length()));
        double duration = db.sql("SELECT duration_s FROM videos WHERE id = ?").param(job.videoId())
                .query(Double.class).single();

        StringBuilder list = new StringBuilder();
        for (Chunk c : Pipeline.chunks(duration)) {
            Path local = workDir.resolve("chunk_%03d.mp4".formatted(c.index()));
            storage.download(Storage.WORK, EncodeTask.chunkKey(job.videoId(), rung, c.index()), local);
            list.append("file '").append(local.getFileName()).append("'\n");
        }
        Files.writeString(workDir.resolve("chunks.txt"), list);

        Path out = Files.createDirectories(workDir.resolve(rung.name()));
        Ffmpeg.check(List.of("ffmpeg", "-y", "-loglevel", "error",
                "-f", "concat", "-safe", "0", "-i", workDir.resolve("chunks.txt").toString(),
                "-c", "copy",                                          // chunks already share the keyframe grid
                "-f", "hls", "-hls_time", String.valueOf(Pipeline.SEGMENT_SECONDS), "-hls_playlist_type", "vod",
                "-hls_segment_type", "fmp4", "-hls_fmp4_init_filename", "init.mp4",
                "-hls_segment_filename", out.resolve("seg_%05d.m4s").toString(), "-start_number", "1",
                out.resolve("index.m3u8").toString()));

        JsonNode stream = json.readTree(Ffmpeg.check(List.of("ffprobe", "-v", "error", "-select_streams", "v:0",
                "-show_entries", "stream=width,height,profile,level", "-of", "json",
                out.resolve("index.m3u8").toString()))).path("streams").path(0);

        String prefix = job.videoId() + "/" + rung.version() + "/" + rung.name() + "/";
        List<Path> files;
        try (Stream<Path> s = Files.list(out)) {
            files = new ArrayList<>(s.sorted().toList());
        }
        for (Path f : files) {
            String name = f.getFileName().toString();
            storage.put(Storage.MEDIA, prefix + name, f, contentType(name), Storage.IMMUTABLE);
        }

        Rendition r = new Rendition(rung.name(), stream.path("width").asInt(), stream.path("height").asInt(),
                rung.kbit(), peakBandwidth(out), codecs(stream), rung.version());
        return new Result(json.writeValueAsString(r), List.of());
    }

    /** HLS BANDWIDTH is the peak segment bit rate: the largest segment's bits over its duration. */
    static int peakBandwidth(Path dir) throws Exception {
        List<String> lines = Files.readAllLines(dir.resolve("index.m3u8"));
        double peak = 0;
        for (int i = 0; i < lines.size() - 1; i++) {
            if (!lines.get(i).startsWith("#EXTINF:")) continue;
            double seconds = Double.parseDouble(lines.get(i).substring(8, lines.get(i).indexOf(',')));
            long bytes = Files.size(dir.resolve(lines.get(i + 1).strip()));
            peak = Math.max(peak, bytes * 8 / seconds);
        }
        return (int) Math.ceil(peak);
    }

    /** RFC 6381 codec string, e.g. avc1.64001e for H.264 High profile, level 3.0. */
    static String codecs(JsonNode stream) {
        int profileIdc = switch (stream.path("profile").asString("")) {
            case "High" -> 0x64;
            case "Main" -> 0x4D;
            default -> 0x42;                                   // Baseline family
        };
        return "avc1.%02x00%02x".formatted(profileIdc, stream.path("level").asInt());
    }

    private static String contentType(String file) {
        if (file.endsWith(".m3u8")) return "application/vnd.apple.mpegurl";
        if (file.endsWith(".m4s")) return "video/iso.segment";
        return "video/mp4";
    }
}

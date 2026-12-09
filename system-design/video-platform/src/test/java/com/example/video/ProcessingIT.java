package com.example.video;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpResponse;
import java.util.List;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * Article 306, deep dive 4, end to end with real ffmpeg: a generated clip goes through probe, chunked
 * encodes, packaging and two publishes, and plays from immutable, versioned URLs.
 */
class ProcessingIT extends IntegrationTest {

    @Test
    void anUploadBecomesWatchableInVersion1ThenGetsItsTopRungInVersion2() throws Exception {
        String videoId = uploadAndComplete("wheel-truing.mp4", clip(20, 1280, 720));   // ~12.5 MB, 3 parts

        // Run jobs until version 1 is out. Low rungs go first, so no 720p work has started yet.
        while (!video(videoId).get("status").asString().equals("ready")) assertThat(worker.runOnce()).isTrue();
        JsonNode v1 = video(videoId);
        assertThat(v1.get("media_version").asInt()).isEqualTo(1);
        assertThat(v1.get("duration_s").asDouble()).isEqualTo(20.0);
        assertThat(heights(v1)).containsExactly(240, 360);
        assertThat(jobs(videoId, "encode/%")).isEqualTo(9);                       // 3 rungs x 3 chunks (8 + 8 + 4 s)
        assertThat(db.sql("SELECT count(*) FROM jobs WHERE video_id = ? AND priority = 2 AND attempts > 0")
                .param(videoId).query(Integer.class).single()).isZero();

        String v1MasterUrl = v1.get("playback").get("hls").asString();
        assertThat(v1MasterUrl).endsWith("/media/" + videoId + "/1/master.m3u8");
        HttpResponse<String> master1 = fetch(v1MasterUrl);
        assertThat(master1.statusCode()).isEqualTo(200);
        assertThat(master1.headers().firstValue("Cache-Control")).hasValue(Storage.IMMUTABLE);
        assertThat(master1.body()).contains("RESOLUTION=426x240,CODECS=\"avc1.64", "h264_240/index.m3u8", "h264_360/index.m3u8")
                .doesNotContain("720");

        runUntilIdle();
        JsonNode v2 = video(videoId);
        assertThat(v2.get("media_version").asInt()).isEqualTo(2);
        assertThat(heights(v2)).containsExactly(240, 360, 720);
        String master2 = fetch(v2.get("playback").get("hls").asString()).body();
        // Version 2 points at version 1's files in place; nothing was copied or re-encoded.
        assertThat(master2.lines().filter(l -> !l.startsWith("#")).toList())
                .containsExactly("../1/h264_240/index.m3u8", "../1/h264_360/index.m3u8", "h264_720/index.m3u8");
        assertThat(fetch(v1MasterUrl).body()).isEqualTo(master1.body());     // players still on version 1 are undisturbed

        // Every rung is cut at the same instants (0, 4, 8, 12, 16 s): a player can switch at any boundary.
        String media = v1MasterUrl.substring(0, v1MasterUrl.lastIndexOf("/1/"));
        List<String> durations240 = segmentDurations(media + "/1/h264_240/index.m3u8");
        assertThat(durations240).containsExactly("4.000000", "4.000000", "4.000000", "4.000000", "4.000000");
        assertThat(segmentDurations(media + "/1/h264_360/index.m3u8")).isEqualTo(durations240);
        assertThat(segmentDurations(media + "/2/h264_720/index.m3u8")).isEqualTo(durations240);

        HttpResponse<String> segment = fetch(media + "/2/h264_720/seg_00003.m4s");
        assertThat(segment.statusCode()).isEqualTo(200);
        assertThat(segment.headers().firstValue("Cache-Control")).hasValue(Storage.IMMUTABLE);
        assertThat(fetch(media.replace("/media/", "/originals/")).statusCode()).isEqualTo(403);  // originals stay private
    }

    @Test
    void aWorkerThatDiesMidJobOnlyCostsThatJob() throws Exception {
        String videoId = uploadAndComplete("short.mp4", clip(6, 640, 360));    // 240p + 360p, one chunk each
        assertThat(worker.runOnce()).isTrue();                                  // probe
        Job abandoned = queue.claim().orElseThrow();                            // claimed, then the worker is killed
        assertThat(abandoned.name()).isEqualTo("encode/h264_240/0");

        runUntilIdle();                                                         // everything else that can run
        assertThat(video(videoId).get("status").asString()).isEqualTo("processing");

        clock.advance(JobQueue.LEASE.plusSeconds(1));                           // the lease runs out
        runUntilIdle();
        JsonNode v = video(videoId);
        assertThat(v.get("status").asString()).isEqualTo("ready");
        assertThat(heights(v)).containsExactly(240, 360);
        assertThat(jobs(videoId, "encode/%")).isEqualTo(2);
        assertThat(jobs(videoId, "publish/2")).isZero();                        // no rung above 360p: no version 2
        assertThat(db.sql("SELECT attempts FROM jobs WHERE id = ?").param(abandoned.id()).query(Integer.class).single())
                .isEqualTo(2);
        assertThat(queue.complete(abandoned, "late", List.of())).isFalse();     // the dead worker's attempt is fenced off
    }

    @Test
    void aFileThatIsNotAVideoFailsFastWithAReason() throws Exception {
        String videoId = uploadAndComplete("holiday.mp4", randomBytes(100_000, 7));
        assertThat(runUntilIdle()).isEqualTo(1);                                // only the probe ran
        JsonNode v = video(videoId);
        assertThat(v.get("status").asString()).isEqualTo("failed");
        assertThat(v.get("failure_reason").asString())
                .isEqualTo("probe: not a video file (Invalid data found when processing input)");
        assertThat(v.has("playback")).isFalse();
        assertThat(jobs(videoId, "encode/%")).isZero();
    }

    static List<Integer> heights(JsonNode video) {
        return video.get("renditions").valueStream().map(r -> r.get("height").asInt()).toList();
    }

    static List<String> segmentDurations(String playlistUrl) throws Exception {
        return fetch(playlistUrl).body().lines().filter(l -> l.startsWith("#EXTINF:"))
                .map(l -> l.substring(8, l.indexOf(','))).toList();
    }
}

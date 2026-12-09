package com.example.video;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/** The graph the probe plans, and the master playlists the publishes write. No containers needed. */
class PipelineTest {

    static Map<String, Pipeline.Step> byName(List<Pipeline.Step> steps) {
        return steps.stream().collect(Collectors.toMap(Pipeline.Step::name, Function.identity()));
    }

    @Test
    void a20SecondHdVideoGetsThreeChunksPerRungAndTwoVersions() {
        Map<String, Pipeline.Step> g = byName(Pipeline.plan(20.0, 720));
        assertThat(g.keySet().stream().filter(n -> n.startsWith("encode/"))).hasSize(9);
        assertThat(g.get("package/h264_720").dependsOn())
                .containsExactly("encode/h264_720/0", "encode/h264_720/1", "encode/h264_720/2");
        assertThat(g.get("publish/1").dependsOn()).containsExactly("package/h264_240", "package/h264_360");
        assertThat(g.get("publish/2").dependsOn()).containsExactly("package/h264_720", "publish/1");
        assertThat(g.get("encode/h264_240/0").priority()).isEqualTo(1);
        assertThat(g.get("encode/h264_720/0").priority()).isEqualTo(2);
    }

    @Test
    void chunksStartOnTheSegmentGrid() {
        assertThat(Pipeline.chunks(20.0)).containsExactly(
                new Chunk(0, 0, 8), new Chunk(1, 8, 8), new Chunk(2, 16, 4));
        assertThat(Pipeline.chunks(3.5)).containsExactly(new Chunk(0, 0, 3.5));
        assertThat(Pipeline.chunks(20.0)).allSatisfy(c -> assertThat(c.start() % Pipeline.SEGMENT_SECONDS).isZero());
    }

    @Test
    void noUpscalingSoASmallVideoHasNoVersion2() {
        Map<String, Pipeline.Step> g = byName(Pipeline.plan(6.0, 360));
        assertThat(g).containsKeys("package/h264_240", "package/h264_360", "publish/1")
                .doesNotContainKeys("package/h264_720", "publish/2");
        assertThat(byName(Pipeline.plan(6.0, 144))).containsKey("package/h264_240");   // lowest rung always kept
    }

    @Test
    void version2MasterReferencesVersion1RungsInPlace() {
        List<Rendition> r = List.of(
                new Rendition("h264_720", 1280, 720, 2200, 2_400_000, "avc1.64001f", 2),
                new Rendition("h264_240", 426, 240, 300, 330_000, "avc1.640015", 1));
        assertThat(MasterPlaylist.build(2, r)).isEqualTo("""
                #EXTM3U
                #EXT-X-VERSION:7
                #EXT-X-INDEPENDENT-SEGMENTS
                #EXT-X-STREAM-INF:BANDWIDTH=330000,RESOLUTION=426x240,CODECS="avc1.640015"
                ../1/h264_240/index.m3u8
                #EXT-X-STREAM-INF:BANDWIDTH=2400000,RESOLUTION=1280x720,CODECS="avc1.64001f"
                h264_720/index.m3u8
                """);
    }
}

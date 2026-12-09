# Video platform

The upload and processing core of the video platform design: resumable uploads that go straight to object storage, a processing graph that is safe to retry, and HLS output under versioned, immutable URLs. One Spring Boot app (API + workers calling ffmpeg), PostgreSQL, and SeaweedFS as the S3-compatible store. It's small on purpose: every class serves one of the concepts below, and the tests prove them.

Articles:

- 305: [Design a Video Platform, Part 2: Upload and Streaming Flows](/system-design/sd-video-platform-design) (deep dive 1, the upload; deep dive 2, versioned immutable URLs)
- 306: [Design a Video Platform, Part 3: Transcoding Pipelines, Adaptive Streaming, Cost and Errors](/system-design/sd-video-platform-deep-dive) (deep dive 4, the processing graph)

## The concepts and where they live

```text
client ── POST /v1/uploads ──────────────► UploadService.create     videos row 'uploading' + CreateMultipartUpload
       ── GET  /v1/uploads/{id}/parts ───► UploadService.partUrls   pre-signed PUT per part, signed locally
       ── PUT part n ───────────────────────────────────────────────► object store (originals bucket), not the API
       ── GET  /v1/uploads/{id} ─────────► receivedParts            ListParts: which parts arrived (resume)
       ── POST /v1/uploads/{id}:complete ► UploadService.complete   ListParts check → CompleteMultipartUpload →
                                                                     one transaction: 'processing' + probe job
Worker (2 loops) ── JobQueue.claim ── SKIP LOCKED, deps done, lease 60 s
   probe ─► encode/{rung}/{chunk} ─► package/{rung} ─► publish/1 (240p, 360p) ─► publish/2 (+720p)
player ── GET media/{video_id}/{version}/master.m3u8, .../h264_720/seg_00003.m4s ──► object store (media bucket)
```

| Concept (article) | Code | Proved by |
|---|---|---|
| Bytes bypass the API: pre-signed part URLs, each valid for one part of one upload (305) | `UploadService.partUrls`, `Storage` | `UploadIT.aPartUrlOpensExactlyOnePart`: part 1's URL edited to part 2 gets 403 |
| Resume: the client asks storage which parts arrived and resends only the rest (305) | `UploadService.receivedParts` | `UploadIT.aDroppedPart...`: received `[1,3]`, completion refused with `missing: [2]`, then accepted |
| Completion is safe to repeat, also after a crash between storage and the database (305) | `UploadService.complete` | `UploadIT`: retries and 8 concurrent completions give one probe job; `CompleteMultipartUpload` done by "the crashed call" still completes; a size mismatch is 409 |
| Processing as a DAG of jobs, defined per upload once the probe knows length and height (306) | `Pipeline.plan`, `ProbeTask` | `PipelineTest`: 3 chunks × 3 rungs, package after its chunks, publish 2 after publish 1, no upscaling |
| Safe to retry: SKIP LOCKED claims, leases, attempt number as fencing token, backoff, then fail (306) | `JobQueue` | `JobQueueIT`: no job claimed twice by 20 workers, expired lease taken over and the old worker's result refused, 5 s / 10 s backoff then the video fails |
| Lowest rungs first: version 1 is watchable before any 720p work starts (305, 306) | `priority` column, `ORDER BY j.priority` | `ProcessingIT`: status `ready` at version 1 while every priority-2 job is untouched |
| Chunks encoded apart still share one keyframe grid (306) | `EncodeTask` (`-force_key_frames`, `-sc_threshold 0`), `PackageTask` (`-c copy`) | `ProcessingIT`: all three rungs cut at 4.0 s × 5; removing `-force_key_frames` fails it |
| Immutable files under versioned paths; a new version references old files, copies nothing (305) | `PackageTask`, `MasterPlaylist`, `PublishTask` | `ProcessingIT`: `Cache-Control: public, max-age=31536000, immutable`, version 2 lists `../1/h264_240/index.m3u8`, version 1's master unchanged |
| Bad input fails fast with a reason (305) | `ProbeTask` | `ProcessingIT`: random bytes → `failed`, "not a video file", no encode job |
| A dead worker costs only its job (306) | `Worker`, lease in `JobQueue.claim` | `ProcessingIT.aWorkerThatDiesMidJob...`: abandoned job re-run as attempt 2 after the lease |

## Run it

```bash
docker compose up --build -d --wait      # API on :8080, object store on :8333, PostgreSQL 18.7
```

**1. Make a test clip and start an upload.** The app image has ffmpeg; this writes a 20-second 720p clip (about 12.5 MB, so three 5 MiB parts) into the current folder:

```bash
docker compose run --rm --no-deps --user "$(id -u)" -v "$PWD":/out --entrypoint ffmpeg app -loglevel error \
  -f lavfi -i testsrc2=size=1280x720:rate=24 -t 20 -c:v libx264 -preset ultrafast -pix_fmt yuv420p \
  -b:v 5M -minrate 5M -maxrate 5M -bufsize 1M -x264-params nal-hrd=cbr -movflags +faststart /out/clip.mp4
split -b 5242880 clip.mp4 part_                     # part_aa part_ab part_ac

R=$(curl -s -X POST localhost:8080/v1/uploads -H 'Content-Type: application/json' \
  -d "{\"filename\":\"wheel-truing.mp4\",\"size_bytes\":$(wc -c < clip.mp4 | tr -d ' ')}")
echo $R
UP=$(echo $R | grep -o '"upload_id":"[^"]*"' | cut -d'"' -f4); VID=$(echo $R | grep -o '"video_id":"[^"]*"' | cut -d'"' -f4)
curl -s "localhost:8080/v1/uploads/$UP/parts" | grep -o '"url":"[^"]*"' | cut -d'"' -f4 > urls
```

Expected: `{"upload_id":"up_…","video_id":"…","part_size":5242880,"parts":3,"part_urls":"/v1/uploads/up_…/parts?from=1&count=20"}`. Each line of `urls` is a signed `PUT` on `localhost:8333/originals/{video_id}?partNumber=n&uploadId=…`.

**2. Lose a part, resume, complete.** Send parts 1 and 3 straight to the store, ask what arrived, and try to complete:

```bash
curl -s -o /dev/null -w '%{http_code}\n' -T part_aa "$(sed -n 1p urls)"
curl -s -o /dev/null -w '%{http_code}\n' -T part_ac "$(sed -n 3p urls)"
curl -s localhost:8080/v1/uploads/$UP
curl -s -X POST "localhost:8080/v1/uploads/${UP}:complete"
```

Expected: `200`, `200`, `{…"status":"open","parts":3,"received":[1,3]}`, then `409` with `"missing":[2]`. Send part 2 and complete twice:

```bash
curl -s -o /dev/null -w '%{http_code}\n' -T part_ab "$(sed -n 2p urls)"
curl -s -X POST "localhost:8080/v1/uploads/${UP}:complete"; echo
curl -s -X POST "localhost:8080/v1/uploads/${UP}:complete"; echo
```

Expected: `{"video_id":"…","status":"processing"}` both times (`202`), and one workflow.

**3. Watch it become playable, in two versions.**

```bash
curl -s localhost:8080/v1/videos/$VID      # repeat until ready
```

Within half a minute or so (it depends on your CPU): `"status":"ready","media_version":1`, renditions 240 and 360, `"playback":{"hls":"http://localhost:8333/media/{video_id}/1/master.m3u8"}`. Soon after, `media_version` is 2 with 720p added. Then:

```bash
curl -s localhost:8333/media/$VID/2/master.m3u8
curl -sI localhost:8333/media/$VID/2/h264_720/seg_00001.m4s | grep -i cache-control
curl -s localhost:8333/media/$VID/1/h264_240/index.m3u8 | grep EXTINF
docker compose exec postgres psql -U video -d video -c \
  "SELECT name, priority, state, attempts FROM jobs WHERE video_id = '$VID' ORDER BY id"
```

Expected: version 2's master lists `../1/h264_240/index.m3u8`, `../1/h264_360/index.m3u8` and `h264_720/index.m3u8`; `Cache-Control: public, max-age=31536000, immutable`; five `#EXTINF:4.000000,`; 15 jobs, all `done`: probe, 9 encodes, 3 packages, 2 publishes. Any player that speaks HLS (Safari, or hls.js in a page) plays the master URL. `curl -s -o /dev/null -w '%{http_code}\n' localhost:8333/originals/$VID` gives `403`: only the media bucket is public.

**4. Kill the worker mid-job.** Upload the clip again (step 1's `curl` lines with a new filename, all three parts, then `:complete`), and while version 2 is still being encoded (about 2 seconds after `:complete`) run `docker compose kill app && docker compose start app`. The jobs it held stay `running` with `attempts` 1 until their 60-second lease runs out; then they run again as attempt 2 and version 2 is published. Nothing else is redone.

**5. Not a video.** `head -c 100000 /dev/urandom > junk.mp4` and upload it the same way: the video becomes `failed` with `"failure_reason":"probe: not a video file (Invalid data found when processing input)"`, and no encode job is created.

Clean up: `docker compose down -v && docker rmi video-platform-app`.

## Tests

The tests call ffmpeg, so they run in the `test` stage of the Dockerfile (JDK + ffmpeg); Testcontainers starts PostgreSQL 18.7 and SeaweedFS 4.57:

```bash
docker build --target test -t video-platform-test .
docker run --rm -v "$PWD":/w -w /w -v /var/run/docker.sock:/var/run/docker.sock \
  -e TESTCONTAINERS_HOST_OVERRIDE=host.docker.internal -v sd-m2:/root/.m2 video-platform-test ./mvnw -B verify
```

18 tests: 4 unit (`PipelineTest`) and 14 integration (`UploadIT`, `JobQueueIT`, `ProcessingIT`), about a minute. Jobs run one at a time through `Worker.runOnce`, against a clock the tests move, so leases and backoffs expire without sleeping.

## What production adds

- **A workflow engine instead of the jobs table** (306): durable timers, heartbeats for hour-long encodes, visibility into each run. The table shows the same properties in a few dozen lines.
- **The full ladder and real chunk sizes:** five rungs (1080p too), 20-second chunks, an AV1 version 3 for popular videos, audio (the project's clips have none), thumbnails, captions and safety checks in the graph (306).
- **DASH and DRM:** the same CMAF segments with a `manifest.mpd`, and Common Encryption if licensed content arrives (306). Here: HLS only.
- **CDNs and an origin shield** in front of the media bucket, path tokens for private videos, purge by prefix on takedown (305). Here players read the bucket directly; the immutable `Cache-Control` is what a CDN would honour.
- **16 MiB parts, quotas, auth, upload expiry** (a lifecycle rule aborting incomplete uploads after 7 days), checksums per part, likes and view counting (304, 305).

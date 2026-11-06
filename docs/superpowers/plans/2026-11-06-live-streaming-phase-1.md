# Live Streaming Phase 1 Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Build a Rust API, a Docker media pipeline and two Kotlin Android apps so that one phone can stream live to about 100 viewers on other phones, tested locally first and then deployed by the owner to a shared VPS.

**Architecture:** The streamer phone sends RTMP to MediaMTX. When a stream comes online, a hook starts FFmpeg, which passes 720p through, creates 480p and 360p, and writes HLS files that Caddy serves to viewers. The Rust API never touches video: it tracks streams in memory, approves publishing, and counts viewers from heartbeats.

**Tech Stack:** Rust 1.99, Axum 0.8, Tokio; MediaMTX 1.21.3 (`bluenviron/mediamtx:1.21.3-ffmpeg`), Caddy 2, Docker Compose; Kotlin 2.4.21, Jetpack Compose (BOM 2026.09.00), AGP 9.5.1, RootEncoder 2.8.1, Media3 1.11.1, OkHttp, kotlinx.serialization.

**Spec:** `docs/superpowers/specs/2026-11-06-live-streaming-design.md`

## Global Constraints

- Delay target: 5–10 seconds. HLS segments are 2 seconds, and the player sits about 3 segments behind live.
- Viewers can pick Auto, 720p, 480p or 360p. Qualities and bitrates are configuration, on phone and server, so 1080p can be added later without a redesign.
- Starting bitrates: 720p 2.5 Mbps (from the phone), 480p 1.2 Mbps, 360p 0.7 Mbps. H.264 video, AAC audio.
- No login, access code or enforced stream limit anywhere in phase 1.
- Grace period after connection loss: 60 seconds. Never-started streams are removed after about 60 seconds. A viewer counts for 30 seconds after a heartbeat, with heartbeats every 10–15 seconds. Apps poll every 5 seconds.
- Orientation is set at Go Live and locked until the stream ends. Viewers always see the whole video.
- No database. All API state is in memory.
- The VPS is shared: never stop, change or reuse anything outside this Compose project. `HTTP_PORT` defaults to 8080. `.env` is never committed. Rust builds use at most 2 parallel jobs in Docker.
- Only RTMP and one HTTP port are public. `/internal/*`, the API container port and MediaMTX's control API (9997) must not be reachable from outside.
- Everything must pass on the dev machine before anything goes to the VPS. Claude has no VPS access and no phones unless the owner connects them.
- Android: minSdk 26, compileSdk and targetSdk 37. `JAVA_HOME=/snap/android-studio/current/jbr`, and `sdk.dir` is `~/Android/Sdk`.
- Packages: `com.ctpl.livestreamer` and `com.ctpl.liveviewer`.
- Every commit message ends with `Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>`. Work on branch `phase-1`. Nothing is pushed: the owner uploads to GitHub.

## Review Focus

- **The phone can't send 720p.** A source below 720p gets no upscaling, and only qualities at or below the source are offered. Pinned in Task 1.
- **Names that look valid but aren't.** Whitespace-only names are rejected, emoji count as one character, and over-long values get a clear error. Pinned in Task 2.
- **API restarts during a live stream.** Video keeps flowing, and the stream reappears in the list with placeholder name and title. Pinned in Tasks 4 and 5.
- **Server unreachable when the viewer opens the app.** The viewer sees "Can't reach the server" and it keeps retrying. It must not claim that nobody is live. Pinned in Task 10.
- **Double tap on Go Live.** Only one stream gets created. Pinned in Task 7.

---

## File Map

```
.gitignore                   .superpowers/, build outputs, .env, local.properties
api/                         Rust API
  Cargo.toml, Dockerfile
  src/main.rs                startup, sweeper loop, rebuild call
  src/lib.rs                 AppState, build_router
  src/config.rs              Config::from_env
  src/registry.rs            stream state machine; no I/O; time passed in
  src/routes.rs              public /v1 endpoints and /health
  src/media_hooks.rs         /internal/media/* and parse_media_path
  src/sweeper.rs             applies registry.sweep, deletes HLS directories
  src/rebuild.rs             parses MediaMTX path list after a restart
deploy/
  docker-compose.yml, .env.example, Caddyfile, check.sh, README.md
  media/Dockerfile, media/mediamtx.yml, media/on-online.sh, media/on-offline.sh
  test/video-chain.sh, test/e2e.sh
  loadtest/hls_viewers.py, loadtest/fake_stream.sh, loadtest/record_cpu.sh
streamer-app/                Android Studio project
viewer-app/                  Android Studio project
docs/test-scripts/           phone-tests.md, vps-tests.md
```

---

## Part 1: Server

### Task 1: Prove the video chain

This is the riskiest assumption in the spec, so it comes first. If alignment, master playlist or reconnect behaviour can't be made to work, stop and report before building on it.

**Files:**
- Create: `.gitignore`, `deploy/docker-compose.yml`, `deploy/.env.example`, `deploy/Caddyfile`, `deploy/media/Dockerfile`, `deploy/media/mediamtx.yml`, `deploy/media/on-online.sh`, `deploy/media/on-offline.sh`
- Test: `deploy/test/video-chain.sh`

**Interfaces:**
- Produces: RTMP path `live/<id>_<token>`, where `<id>` has no underscore. HLS at `/hls/<id>/master.m3u8` and `/hls/<id>/<label>/index.m3u8`, where `<label>` is the short side, such as `720p`.
- Produces hook calls, all POST with JSON body `{"path":"live/<id>_<token>"}`, and all failure-tolerant so an API outage never stops video: `/internal/media/online`, `/internal/media/hls-ready`, `/internal/media/offline`.
- Produces: Compose services `media` and `web`, project name `live-streaming`, shared volume `hls`, and env vars `HTTP_PORT`, `RTMP_PORT`, `LADDER`, `PASSTHROUGH_KBPS`, `API_INTERNAL_URL`.

- [ ] **Step 1: Set up the repository**

```bash
git init -b main && git switch -c phase-1
```
Write `.gitignore` covering `.superpowers/`, `target/`, `build/`, `.gradle/`, `.idea/`, `local.properties`, `deploy/.env`, `*.apk`.

- [ ] **Step 2: Write `deploy/test/video-chain.sh`, the failing test**

It starts Compose, publishes FFmpeg test sources, checks results over HTTP via `web`, and exits non-zero on any failure. Cases:

| Case | Source | Assertions |
|---|---|---|
| landscape | `testsrc2` 1280x720, 30 fps, keyframe every 2 s, H.264 + AAC | `master.m3u8` lists 3 variants with `RESOLUTION` 1280x720, 854x480, 640x360; `ffprobe` on each variant shows that height |
| portrait | 720x1280, same settings | Short sides are 720, 480, 360: widths 720, 480, 360 |
| below 720p | 640x360 | Exactly one variant, 640x360, with no upscaled rungs |
| alignment | landscape | Across variants, `EXT-X-MEDIA-SEQUENCE` is equal and each `EXTINF` differs by under 0.1 s |
| reconnect | Kill the publisher, wait 5 s, republish the same path | Media sequence is higher than before the kill, and `EXT-X-DISCONTINUITY` is present in the playlist |
| cache header | any | `Cache-Control: no-store` on `.m3u8` responses |

- [ ] **Step 3: Run it to verify it fails**

Run: `bash deploy/test/video-chain.sh`
Expected: FAIL because the Compose file doesn't exist.

- [ ] **Step 4: Write `deploy/media/mediamtx.yml`**

For Task 1 keep the shipped internal auth. Set `rtmp: true`, and `rtsp`, `hls`, `webrtc`, `srt` to `false`. Under `paths`, use `~^live/.+$` with `runOnOnline: /scripts/on-online.sh`, `runOnOnlineRestart: false`, `runOnOffline: /scripts/on-offline.sh`. These hook names are correct for 1.21.3; older docs say `runOnReady`, which no longer exists.

- [ ] **Step 5: Write `deploy/media/on-online.sh` (POSIX `sh`, busybox tools only)**

Behaviour, in order:
1. Parse `ID` from `$MTX_PATH` by stripping `live/` and everything from the first `_`.
2. Create `/hls/$ID` and touch `/hls/$ID/.started`.
3. POST `online` with `wget -T 3`, ignoring failure. All hook calls use this short timeout.
4. Read source width and height with `ffprobe` on `rtmp://127.0.0.1:1935/$MTX_PATH`.
5. Build the variants: pass-through first, labelled from the source's short side, then each `short:kbps` rung from `$LADDER` (default `480:1200 360:700`) strictly below the source's short side.
6. Write `master.m3u8` atomically via a temp file, with `BANDWIDTH=(kbps+128)*1000` and `RESOLUTION` for each variant. Use `$PASSTHROUGH_KBPS` (default 2500) for pass-through. Write it by hand because FFmpeg can skip copied variants that have no known bitrate.
7. Start a background subshell that waits until every variant directory has a `.ts` newer than `.started`, then POSTs `hls-ready`, ignoring failure.
8. `exec ffmpeg`, so MediaMTX's SIGINT reaches it directly.

FFmpeg decisions the signature doesn't determine:

```
-i rtmp://127.0.0.1:1935/$MTX_PATH
pass-through: -map 0:v:0 -c:v:0 copy
each rung:    -map [vN] -c:v:N libx264 -preset veryfast -b:v:N <kbps>k -maxrate:v:N <kbps>k
              -bufsize:v:N <2*kbps>k -force_key_frames:v:N source -sc_threshold:v:N 0
scale filter: scale='if(gt(iw,ih),-2,S)':'if(gt(iw,ih),S,-2)'    (S = rung short side)
audio:        -map 0:a:0 for each variant, -c:a copy
output:       -f hls -hls_time 2 -hls_list_size 6 -hls_delete_threshold 2
              -hls_start_number_source epoch
              -hls_flags delete_segments+append_list+discont_start+independent_segments+temp_file
              -hls_segment_filename /hls/$ID/%v/seg_%d.ts
              -var_stream_map "v:0,a:0,name:720p v:1,a:1,name:480p ..." /hls/$ID/%v/index.m3u8
```

If `-force_key_frames source` doesn't align through the filter graph, fall back to `expr:gte(t,n_forced*2)`.

- [ ] **Step 6: Write `on-offline.sh`, `media/Dockerfile`, `Caddyfile`, `docker-compose.yml`, `.env.example`**

- `Dockerfile`: `FROM bluenviron/mediamtx:1.21.3-ffmpeg`, copy config and scripts. First confirm that `ffprobe` and `wget` exist in the image, and add them with `apk` if not.
- `Caddyfile`: `:80`, `/v1/*` and `/health` proxied to `api:3000`, `/hls/*` as a file server on `/srv` with `Cache-Control: no-store` on `*.m3u8`, and 404 for everything else.
- Compose: `name: live-streaming`; ports `${HTTP_PORT:-8080}:80` and `${RTMP_PORT:-1935}:1935`; `hls` mounted read-write on `media` at `/hls` and read-only on `web` at `/srv/hls`; `restart: unless-stopped`.

- [ ] **Step 7: Run the test**

Run: `bash deploy/test/video-chain.sh`
Expected: every case passes. Then play one landscape stream with `ffplay http://localhost:8080/hls/<id>/master.m3u8` as a sanity check.

- [ ] **Step 8: Measure and commit**

While a landscape stream runs, record the media container's CPU from `docker stats --no-stream` and note it in the commit message. It should be near the spec's 1–1.5 core estimate. Then:

```bash
git add .gitignore deploy && git commit -m "feat: prove RTMP to multi-quality HLS video chain"
```

### Task 2: Stream registry

**Files:**
- Create: `api/Cargo.toml`, `api/src/lib.rs`, `api/src/registry.rs`
- Test: inline `#[cfg(test)]` in `registry.rs`

**Interfaces:**
- Produces, in `api::registry`:

```rust
pub enum Status { Starting, Live, Reconnecting, Ended }    // serde lowercase
pub enum Orientation { Portrait, Landscape }               // serde lowercase
pub struct Timeouts { pub start: Duration, pub grace: Duration, pub viewer_window: Duration, pub tombstone: Duration }
// Timeouts::default(): 60s, 60s, 30s, 600s
pub struct NewStream { pub name: String, pub title: String, pub orientation: Orientation }
pub struct Created { pub id: String, pub manage_token: String }
pub struct StreamInfo { pub id: String, pub name: String, pub title: String, pub orientation: Orientation,
                        pub status: Status, pub viewer_count: usize, pub started_at_unix: Option<u64> }
pub enum ValidationError { Name, Title }
pub enum EndError { NotFound, Forbidden }
pub enum HeartbeatError { NotFound, Ended, BadViewerId }

impl StreamRegistry {
    pub fn new(t: Timeouts) -> Self;
    pub fn create(&mut self, s: NewStream, now: Instant) -> Result<Created, ValidationError>;
    pub fn list_visible(&self, now: Instant) -> Vec<StreamInfo>;   // Live + Reconnecting, newest first
    pub fn get(&self, id: &str, now: Instant) -> Option<StreamInfo>;
    pub fn end(&mut self, id: &str, token: &str, now: Instant) -> Result<(), EndError>;  // idempotent
    pub fn heartbeat(&mut self, id: &str, viewer: &str, now: Instant) -> Result<usize, HeartbeatError>;
    pub fn authorize_publish(&self, id: &str, token: &str) -> bool;   // false once Ended
    pub fn on_online(&mut self, id: &str, now: Instant);
    pub fn on_hls_ready(&mut self, id: &str, now: Instant, unix: u64);   // Starting/Reconnecting -> Live
    pub fn on_offline(&mut self, id: &str, now: Instant);                // Live -> Reconnecting
    pub fn sweep(&mut self, now: Instant) -> Vec<String>;                // ids newly ended; HLS dirs to delete
    pub fn restore(&mut self, id: &str, token: &str, now: Instant, unix: u64);  // after API restart
}
```

Handlers never touch registry internals, so a database can replace this later. IDs are a UUID v4 in simple form. Tokens are two of those concatenated. Neither contains `_`.

- [ ] **Step 1: Write the failing tests**

```rust
#[test] fn created_stream_is_not_listed_until_hls_ready() { /* create -> list empty; on_online -> empty; on_hls_ready -> 1 Live */ }
#[test] fn never_started_stream_is_removed_after_start_timeout() { /* create; sweep(now+61s) -> contains id; get -> Ended */ }
#[test] fn offline_keeps_stream_listed_during_grace() { /* Live; on_offline; sweep(+59s) empty; status Reconnecting; listed */ }
#[test] fn stream_ends_when_grace_expires() { /* on_offline; sweep(+61s) contains id; status Ended; not listed */ }
#[test] fn reconnect_within_grace_returns_to_live() { /* on_offline; on_online; on_hls_ready(+30s); sweep(+200s) empty; Live */ }
#[test] fn end_requires_correct_token_and_is_idempotent() { /* wrong -> Forbidden; right -> Ok; again -> Ok; unknown -> NotFound */ }
#[test] fn ended_stream_rejects_publish() { /* authorize_publish true, then end, then false */ }
#[test] fn viewer_count_uses_30_second_window() { /* a at t0; b at +20s; count at +25s == 2; count at +35s == 1 */ }
#[test] fn same_viewer_counts_once() { /* heartbeat twice -> 1 */ }
#[test] fn heartbeat_rejects_ended_and_oversized_viewer_id() { /* 65 chars -> BadViewerId; ended -> Ended */ }
#[test] fn tombstone_is_forgotten_after_10_minutes() { /* end; sweep(+601s); get -> None */ }
#[test] fn sweep_returns_each_ended_stream_once() { /* end; sweep -> [id]; sweep -> [] */ }
// Review Focus
#[test] fn name_and_title_are_trimmed_and_limited() {
    // "   " -> Err(Name); 51 chars -> Err(Name); 50 emoji -> Ok; title 101 chars -> Err(Title); "  Ravi " stored as "Ravi"
}
```

- [ ] **Step 2: Run them to verify they fail**

Run: `cd api && cargo test registry`
Expected: FAIL to compile, because the types don't exist.

- [ ] **Step 3: Implement `registry.rs`**

Limits: name 1–50 characters and title 1–100 characters after trimming, counted with `chars()`. Viewer id 1–64 bytes. `end` records the stream for the next `sweep`. Prune expired viewers on read and on sweep.

- [ ] **Step 4: Run the tests**

Run: `cd api && cargo test registry`
Expected: all pass.

- [ ] **Step 5: Commit**

```bash
git add api && git commit -m "feat(api): add stream registry state machine"
```

### Task 3: Public API

**Files:**
- Create: `api/src/config.rs`, `api/src/routes.rs`, `api/src/main.rs`
- Modify: `api/src/lib.rs`
- Test: `api/tests/public_api.rs`

**Interfaces:**
- Consumes: `StreamRegistry` from Task 2.
- Produces: `AppState { registry: Arc<Mutex<StreamRegistry>>, config: Arc<Config> }`, `build_router(state) -> axum::Router`, and `Config { bind_addr, public_http_url, public_rtmp_url, hls_root: PathBuf, mediamtx_api_url }` read from `BIND_ADDR`, `PUBLIC_HTTP_URL`, `PUBLIC_RTMP_URL`, `HLS_ROOT`, `MEDIAMTX_API_URL`.
- Produces the HTTP contract the apps depend on:

| Call | Request | Response |
|---|---|---|
| `POST /v1/streams` | `{"name","title","orientation"}` | 201 `{"id","manage_token","rtmp_url","hls_url"}`; 400 `{"error"}` |
| `GET /v1/streams` | | 200 `{"streams":[StreamView]}` |
| `GET /v1/streams/{id}` | | 200 `StreamView`; 404 |
| `POST /v1/streams/{id}/end` | `Authorization: Bearer <manage_token>` | 204; 403; 404 |
| `POST /v1/streams/{id}/heartbeat` | `{"viewer_id"}` | 200 `{"viewer_count"}`; 400; 404; 410 if ended |
| `GET /health` | | 200 `{"status":"ok"}` |

`StreamView` is `{"id","name","title","orientation","status","viewer_count","started_at_unix","hls_url"}`. `rtmp_url` is `{PUBLIC_RTMP_URL}/live/{id}_{manage_token}`, and `hls_url` is `{PUBLIC_HTTP_URL}/hls/{id}/master.m3u8`. `manage_token` and `rtmp_url` appear only in the create response.

- [ ] **Step 1: Write the failing tests**

Use `tower::ServiceExt::oneshot` against `build_router`:

```rust
#[tokio::test] async fn create_returns_urls_with_configured_hosts() { /* 201; rtmp_url starts with PUBLIC_RTMP_URL; contains id_token */ }
#[tokio::test] async fn invalid_name_is_400_with_error_body() { /* name "  " -> 400, body has "error" */ }
#[tokio::test] async fn unknown_orientation_is_rejected() { /* "sideways" -> 4xx */ }
#[tokio::test] async fn list_never_exposes_manage_token_or_rtmp_url() { /* make Live via registry; body lacks both keys */ }
#[tokio::test] async fn end_without_or_with_wrong_token_is_403() {}
#[tokio::test] async fn end_then_detail_shows_ended() { /* 204, then status "ended" */ }
#[tokio::test] async fn heartbeat_returns_count_and_410_after_end() {}
#[tokio::test] async fn unknown_stream_is_404_everywhere() {}
#[tokio::test] async fn health_is_ok() {}
```

- [ ] **Step 2: Run them to verify they fail**

Run: `cd api && cargo test --test public_api`
Expected: FAIL to compile.

- [ ] **Step 3: Implement `config.rs`, `routes.rs`, `build_router`, and a `main.rs` that serves**

Limit request bodies to 16 KB with Axum's `DefaultBodyLimit`. Trailing slashes on the public URLs are trimmed in `Config`. Every setting has a local default so `cargo run` works with no environment: `0.0.0.0:3000`, `http://localhost:8080`, `rtmp://localhost:1935`, `./hls`, `http://localhost:9997`.

- [ ] **Step 4: Run the tests**

Run: `cd api && cargo test`
Expected: all pass.

- [ ] **Step 5: Commit**

```bash
git add api && git commit -m "feat(api): add public stream endpoints"
```

### Task 4: Media hooks, sweeper and restart recovery

**Files:**
- Create: `api/src/media_hooks.rs`, `api/src/sweeper.rs`, `api/src/rebuild.rs`
- Modify: `api/src/lib.rs`, `api/src/main.rs`
- Test: `api/tests/media_hooks.rs`; inline tests in `sweeper.rs` and `rebuild.rs`

**Interfaces:**
- Consumes: registry methods from Task 2 and the hook bodies from Task 1.
- Produces:
  - `parse_media_path(path: &str) -> Option<(String, String)>`
  - `POST /internal/media/auth`, taking MediaMTX's JSON and using `action`, `path` and `ip`, ignoring other fields
  - `POST /internal/media/{online,hls-ready,offline}`
  - `sweeper::apply(registry: &mut StreamRegistry, hls_root: &Path, now: Instant)`, which also deletes `hls_root/<id>` for each id from `sweep`
  - `rebuild::streams_from_paths(json: &str) -> Vec<(String, String)>`, returning `(id, token)` for paths that are online

- [ ] **Step 1: Write the failing tests**

```rust
#[tokio::test] async fn publish_allowed_only_for_known_id_and_token() { /* known -> 200; wrong token, unknown id, malformed path -> 401 */ }
#[tokio::test] async fn publish_rejected_after_end() {}
#[tokio::test] async fn read_allowed_only_from_loopback() { /* ip 127.0.0.1 and ::1 -> 200; 203.0.113.9 -> 401 */ }
#[tokio::test] async fn other_actions_rejected() { /* playback -> 401 */ }
#[tokio::test] async fn hooks_move_stream_through_lifecycle() { /* online, hls-ready -> Live; offline -> Reconnecting */ }
#[tokio::test] async fn hook_with_wrong_token_changes_nothing() {}
#[test] fn parse_media_path_cases() { /* "live/a_b" -> (a,b); "live/a", "other/a_b", "live/_b", "live/a_" -> None */ }
#[test] fn apply_deletes_hls_dir_of_ended_stream_only() { /* tempdir with two ids; end one; apply; other survives */ }
#[test] fn apply_ignores_missing_dir() {}
// Review Focus: API restart
#[test] fn rebuild_keeps_online_live_paths_only() { /* sample /v3/paths/list JSON with online and offline items and a non-live path */ }
#[test] fn restored_stream_is_live_with_placeholder_labels() { /* restore -> Live; name "Live stream"; title "Live stream"; token still ends it */ }
```

Take the sample JSON for `/v3/paths/list` from the running 1.21.3 container, not from memory.

- [ ] **Step 2: Run them to verify they fail**

Run: `cd api && cargo test`
Expected: FAIL to compile.

- [ ] **Step 3: Implement the hooks, sweeper and rebuild**

- `/internal/media/*` routes live on the same router. They're protected because `api` publishes no port and Caddy doesn't proxy `/internal`, which Task 5 verifies.
- Hook handlers validate the token through `parse_media_path` and `authorize_publish`, and return 200 even for unknown streams so MediaMTX logs stay quiet. They just don't change state.
- `main.rs`: on startup, call `rebuild` with retries for about 10 seconds, because MediaMTX may start later. Then delete any HLS directory not belonging to a restored stream. Run `sweeper::apply` every 5 seconds.

- [ ] **Step 4: Run the tests**

Run: `cd api && cargo test`
Expected: all pass.

- [ ] **Step 5: Commit**

```bash
git add api && git commit -m "feat(api): add media hooks, cleanup and restart recovery"
```

### Task 5: Full server in Docker, with deployment runbook

**Files:**
- Create: `api/Dockerfile`, `deploy/check.sh`, `deploy/README.md`
- Modify: `deploy/docker-compose.yml`, `deploy/.env.example`, `deploy/media/mediamtx.yml`
- Test: `deploy/test/e2e.sh`

**Interfaces:**
- Consumes: the HTTP contract from Task 3 and the hooks from Task 4.
- Produces: `docker compose up -d --build` from `deploy/` starts the full server. `.env` keys: `HTTP_PORT`, `RTMP_PORT`, `PUBLIC_HTTP_URL`, `PUBLIC_RTMP_URL`, `LADDER`, `PASSTHROUGH_KBPS`.

- [ ] **Step 1: Write `deploy/test/e2e.sh`, the failing test**

It uses `curl`, `ffmpeg` and `python3 -I` for JSON, and asserts in order:
1. Publishing to a random unknown path fails.
2. `POST /v1/streams`, then publish with FFmpeg to the returned `rtmp_url`.
3. Within 20 seconds the stream is listed as `live`, and `hls_url` returns `200`.
4. A heartbeat returns `viewer_count` of 1, and the detail call confirms it.
5. **API restart:** `docker compose restart api`. The HLS playlist keeps advancing, and within 15 seconds the stream is listed again with the placeholder title.
6. Kill the publisher: status becomes `reconnecting`. Republish within the grace period: status returns to `live`.
7. `POST .../end` with the token (obtained from step 2): status `ended`, and within about 10 seconds `hls_url` returns `404`.
8. **Unreachable from outside:** `/internal/media/auth` through `web` returns `404`, and connections to host ports 3000 and 9997 are refused.
9. Compose project containers are the only ones started or stopped by the script.

- [ ] **Step 2: Run it to verify it fails**

Run: `bash deploy/test/e2e.sh`
Expected: FAIL at step 1, because auth is still open.

- [ ] **Step 3: Wire the API into Compose**

- `api/Dockerfile`: multi-stage, `rust:1.99-slim` to `debian:trixie-slim`, with `ENV CARGO_BUILD_JOBS=2` in the build stage.
- Compose `api` service: no published ports, `hls` mounted read-write at `/hls`.
- `mediamtx.yml`: `authMethod: http`, `authHTTPAddress: http://api:3000/internal/media/auth`, `authHTTPExclude` listing `api`, `metrics`, `pprof`; `api: true` on `:9997`, not published by Compose.
- `.env.example` defaults: `PUBLIC_HTTP_URL=http://CHANGE_ME:8080`, `PUBLIC_RTMP_URL=rtmp://CHANGE_ME:1935`, with a comment explaining each line in plain words.

- [ ] **Step 4: Run the full server tests**

Run: `bash deploy/test/video-chain.sh && bash deploy/test/e2e.sh`
Expected: both pass. `video-chain.sh` now has to create its streams through the API first.

- [ ] **Step 5: Write `deploy/check.sh` and `deploy/README.md`**

- `check.sh`: checks that `/health` returns OK through `web`, that `media` and `api` are running, and prints a clear pass or fail, plus the log lines to send back if something failed.
- `README.md`, in plain language for the owner: first check ports with `ss -ltn | grep -E ':(8080|1935) '`; open those two ports in the VPS firewall; `git clone`, copy `.env.example` to `.env` and fill in; `docker compose up -d --build`; `bash check.sh`; how to update; how to stop. It must also say that the build briefly uses up to 2 CPU cores, so the other software on the VPS may slow down for a few minutes, and that the commands only affect the `live-streaming` project. Advise a private GitHub repository.

- [ ] **Step 6: Commit**

```bash
git add api deploy && git commit -m "feat(deploy): run full server in Docker with runbook"
```

### Task 6: Load test tools

**Files:**
- Create: `deploy/loadtest/hls_viewers.py`, `deploy/loadtest/fake_stream.sh`, `deploy/loadtest/record_cpu.sh`
- Test: inline `python3 -I -m unittest` in `hls_viewers.py`, plus a local run

**Interfaces:**
- Produces: `hls_viewers.py --master URL[,URL...] --viewers 100 --seconds 300`, Python standard library only. Viewers are split evenly across the URLs. It prints a JSON summary with `viewers`, `total_bytes`, `avg_mbps`, `segments_downloaded`, `missed_segments`, `p99_segment_seconds`, and `pass`.
- `pass` is true when `missed_segments == 0` and `p99_segment_seconds < 2`. That's this plan's measurable form of the spec's "keeping up with the live edge".

- [ ] **Step 1: Write the failing tests**

```python
def test_parse_variant_picks_highest_bandwidth(self): ...   # sample master -> 720p URL
def test_detects_missed_segment_from_sequence_gap(self): ... # sequence 10 then 13 with 2 listed -> missed 1
def test_summary_pass_rules(self): ...                       # missed 1 -> False; p99 2.5 -> False; clean -> True
```

- [ ] **Step 2: Run them to verify they fail**

Run: `python3 -I deploy/loadtest/hls_viewers.py --self-test`
Expected: FAIL because the functions don't exist.

- [ ] **Step 3: Implement the tools**

- `hls_viewers.py`: one thread per viewer. Each one polls the top-quality variant playlist every 2 seconds and downloads new segments.
- `fake_stream.sh BASE_URL NAME`: creates a stream through the API, publishes a 720p test source, and prints the `hls_url`.
- `record_cpu.sh SECONDS OUTFILE`: run on the server. Logs `vmstat 5` and `docker stats --no-stream` for the project's containers.

- [ ] **Step 4: Run it locally**

Run: `fake_stream.sh` against local Compose, then `hls_viewers.py --viewers 20 --seconds 60`.
Expected: `pass: true`.

- [ ] **Step 5: Commit**

```bash
git add deploy/loadtest && git commit -m "feat(deploy): add HLS load test tools"
```

---

## Part 2: Streamer app

### Task 7: Streamer project, API client and session logic

**Files:**
- Create: `streamer-app/` Gradle project with wrapper, `settings.gradle.kts`, `build.gradle.kts`, `gradle/libs.versions.toml`, `gradle.properties`, `app/build.gradle.kts`, `app/src/main/AndroidManifest.xml`
- Create under `app/src/main/java/com/ctpl/livestreamer/`: `api/StreamerApi.kt`, `session/SessionState.kt`, `session/StreamSession.kt`, `stream/Broadcaster.kt`, `stream/VideoConfig.kt`
- Test: `app/src/test/java/com/ctpl/livestreamer/StreamerApiTest.kt`, `StreamSessionTest.kt`

**Interfaces:**
- Consumes: the HTTP contract from Task 3.
- Produces:

```kotlin
class StreamerApi(baseUrl: String, client: OkHttpClient) {
    suspend fun createStream(name: String, title: String, orientation: StreamOrientation): CreatedStream // throws ApiException
    suspend fun getStream(id: String): StreamStatus?     // null on 404
    suspend fun endStream(id: String, token: String)
}
enum class StreamOrientation { PORTRAIT, LANDSCAPE }

sealed interface SessionState {
    data object Idle : SessionState
    data object Connecting : SessionState
    data class Live(val startedAtMillis: Long, val viewerCount: Int, val muted: Boolean) : SessionState
    data class Reconnecting(val startedAtMillis: Long, val viewerCount: Int, val muted: Boolean) : SessionState
    data class Ended(val reason: EndReason) : SessionState
}
enum class EndReason { BY_USER, CONNECTION_LOST, COULD_NOT_START }

interface Broadcaster {
    fun start(rtmpUrl: String, orientation: StreamOrientation)
    fun retry(rtmpUrl: String)
    fun stop()
    fun setMuted(muted: Boolean)
    fun switchCamera()
    var listener: BroadcastListener?   // onConnected(), onDisconnected()
}

class StreamSession(api: StreamerApi, broadcaster: Broadcaster, scope: CoroutineScope, clock: () -> Long) {
    val state: StateFlow<SessionState>
    fun goLive(name: String, title: String, orientation: StreamOrientation)
    fun endStream()
    fun toggleMute()
    fun reset()   // Ended -> Idle
}

object VideoConfig { WIDTH = 1280; HEIGHT = 720; VIDEO_BITRATE = 2_500_000; FPS = 30; KEYFRAME_SECONDS = 2;
                     AUDIO_BITRATE = 128_000; AUDIO_SAMPLE_RATE = 44_100; AUDIO_STEREO = true }
```

- [ ] **Step 1: Create the Gradle project**

Generate the wrapper by downloading Gradle 9.9.0 to the scratchpad and running `gradle wrapper`. Pin AGP 9.5.1, Kotlin 2.4.21, Compose BOM 2026.09.00, and `com.github.pedroSG94.RootEncoder:library:2.8.1` from JitPack. If AGP 9.5.1 rejects Gradle 9.9.0, use the Gradle version it asks for. `BuildConfig.API_BASE_URL` comes from the `API_BASE_URL` Gradle property, defaulting to `http://10.0.2.2:8080`. The manifest sets `android:usesCleartextTraffic="true"`.

- [ ] **Step 2: Write the failing tests**

`StreamerApiTest` uses MockWebServer. `StreamSessionTest` uses a fake `Broadcaster`, virtual time and a fake API server:

```kotlin
@Test fun createStream_sendsFieldsAndParsesResponse()
@Test fun createStream_serverError_throwsApiException()
@Test fun getStream_404_returnsNull()
@Test fun endStream_sendsBearerToken()
@Test fun goLive_connected_becomesLive()
@Test fun goLive_apiFails_endsWithCouldNotStart()
// Review Focus
@Test fun goLive_twice_createsOneStream()            // second call ignored unless Idle; server saw 1 POST
@Test fun disconnect_becomesReconnecting_andRetriesEvery3Seconds()
@Test fun reconnectWithin60s_returnsToLive_keepingStartTime()
@Test fun disconnectOver60s_endsWithConnectionLost_andStopsBroadcaster()
@Test fun apiSaysEnded_endsWithConnectionLost()      // poll returns ended or 404
@Test fun live_pollsViewerCountEvery5Seconds()
@Test fun pollFailure_keepsStreaming()                // API outage must not stop video
@Test fun endStream_stopsBroadcasterEvenIfApiCallFails()
```

- [ ] **Step 3: Run them to verify they fail**

Run: `cd streamer-app && JAVA_HOME=/snap/android-studio/current/jbr ./gradlew testDebugUnitTest`
Expected: FAIL to compile.

- [ ] **Step 4: Implement `StreamerApi`, `SessionState`, `StreamSession`, `Broadcaster` and `VideoConfig`**

Use OkHttp with kotlinx.serialization and ignore unknown JSON keys. The timer starts from the local clock at first connection.

- [ ] **Step 5: Run the tests**

Run: `cd streamer-app && JAVA_HOME=/snap/android-studio/current/jbr ./gradlew testDebugUnitTest`
Expected: all pass.

- [ ] **Step 6: Commit**

```bash
git add streamer-app && git commit -m "feat(streamer): add project, API client and session logic"
```

### Task 8: Camera streaming and background service

**Files:**
- Create: `stream/RootEncoderBroadcaster.kt`, `stream/StreamingService.kt`
- Modify: `app/src/main/AndroidManifest.xml`
- Test: build verification here; real behaviour in Task 12, because the emulator can't prove camera encoding

**Interfaces:**
- Consumes: `Broadcaster`, `StreamSession`, `VideoConfig` from Task 7.
- Produces:

```kotlin
class StreamingService : Service() {
    inner class LocalBinder : Binder() { val service: StreamingService }
    val session: StreamSession
    fun attachPreview(view: OpenGlView)
    fun detachPreview()
    fun goLive(name: String, title: String, orientation: StreamOrientation)  // calls startForeground; only while the UI is visible
    fun switchCamera()
}
```

- [ ] **Step 1: Read RootEncoder's sample for the pinned tag**

Read `app/src/main/java/com/pedro/streamer/rotation/CameraFragment.kt` and `RotationActivity.kt` at tag `2.8.1` on GitHub, plus `screen/ScreenService.kt` for the service pattern. Confirm how `GenericStream` handles `prepareVideo`, portrait rotation, `startPreview`/`stopPreview`, `Camera2Source` switching, `getStreamClient()` retry and `BitrateAdapter`. Base the implementation on what those files actually do.

- [ ] **Step 2: Implement `RootEncoderBroadcaster`**

- Landscape sends 1280x720, and portrait sends 720x1280, with the rotation fixed when `start` is called.
- Keyframe interval comes from `VideoConfig.KEYFRAME_SECONDS`.
- `BitrateAdapter` lowers the bitrate on a congested connection, with a floor of 800 kbps, so a weak upload degrades rather than drops.
- Report `ConnectChecker` callbacks through `BroadcastListener`.

- [ ] **Step 3: Implement `StreamingService` and the manifest**

- Bound on app open for the preview. `goLive` calls `startForegroundService` plus `startForeground` with camera and microphone types, while the app is visible.
- Manifest: `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_CAMERA`, `FOREGROUND_SERVICE_MICROPHONE`, `POST_NOTIFICATIONS`, `CAMERA`, `RECORD_AUDIO`, `INTERNET`, `ACCESS_NETWORK_STATE`, `WAKE_LOCK`. Service has `android:foregroundServiceType="camera|microphone"` and `android:stopWithTask="false"`.
- Notification: "You are live" with an End Stream action. To prevent accidental ends, the action opens the app's confirmation dialog through an intent extra `confirm_end=true`.
- When leaving the preview while live, the camera and encoders keep running. When not live, closing the preview releases the camera.
- Hold a partial wake lock while live, and release it when the session leaves Live or Reconnecting.

- [ ] **Step 4: Verify it builds and existing tests pass**

Run: `cd streamer-app && JAVA_HOME=/snap/android-studio/current/jbr ./gradlew testDebugUnitTest assembleDebug`
Expected: `BUILD SUCCESSFUL`, with no manifest merger errors.

- [ ] **Step 5: Commit**

```bash
git add streamer-app && git commit -m "feat(streamer): add RootEncoder broadcaster and foreground service"
```

### Task 9: Streamer screens

**Files:**
- Create: `MainActivity.kt`, `data/Prefs.kt`, `ui/GetReadyScreen.kt`, `ui/LiveScreen.kt`, `ui/EndedDialog.kt`, `ui/GoLiveValidation.kt`, `ui/Theme.kt`
- Test: `app/src/test/java/com/ctpl/livestreamer/GoLiveValidationTest.kt`

**Interfaces:**
- Consumes: `StreamingService`, `SessionState` from Tasks 7 and 8.
- Produces: `validateGoLive(name: String, title: String): GoLiveError?`, with `GoLiveError { NAME_MISSING, TITLE_MISSING, NAME_TOO_LONG, TITLE_TOO_LONG }`, using the same limits as the API (50 and 100 characters after trimming).

- [ ] **Step 1: Write the failing tests**

```kotlin
@Test fun blankName_isNameMissing()
@Test fun blankTitle_isTitleMissing()
@Test fun limitsMatchApi()      // 50/51 and 100/101 by code points
@Test fun validInput_isNull()
```

- [ ] **Step 2: Run them to verify they fail**

Run: `cd streamer-app && JAVA_HOME=/snap/android-studio/current/jbr ./gradlew testDebugUnitTest`
Expected: FAIL to compile.

- [ ] **Step 3: Implement the validation and screens from the approved mockup `app-screens.html`**

- **Permissions:** ask for camera, microphone and notifications. If refused, show a message with a button to Settings.
- **Get Ready:** full-screen preview, Flip, name (remembered in `Prefs`), title, Go Live. Go Live is disabled while connecting. The screen follows device rotation. The orientation at Go Live is read from the current display rotation and locked with `requestedOrientation = SCREEN_ORIENTATION_LOCKED` until the session ends.
- **Battery guidance:** if `PowerManager.isIgnoringBatteryOptimizations` is false, show a small note: "To keep streaming when you leave the app, allow this app to run in the background" with a button to the battery settings screen.
- **Live:** LIVE badge with `mm:ss` timer, viewer count, Flip, Mute, End Stream with confirmation. `FLAG_KEEP_SCREEN_ON` while live.
- **Reconnecting:** overlay "Reconnecting…", "Check your internet connection".
- **Ended:** message for connection lost and could-not-start, with a return to Get Ready.
- **Returning to the app:** binding to a running service shows the current session state.

- [ ] **Step 4: Run the tests and build**

Run: `cd streamer-app && JAVA_HOME=/snap/android-studio/current/jbr ./gradlew testDebugUnitTest assembleDebug`
Expected: `BUILD SUCCESSFUL`.

- [ ] **Step 5: Commit**

```bash
git add streamer-app && git commit -m "feat(streamer): add Get Ready and Live screens"
```

---

## Part 3: Viewer app

### Task 10: Viewer project, API client and screen logic

**Files:**
- Create: `viewer-app/` Gradle project, same layout and versions as Task 7, with Media3 1.11.1 (`media3-exoplayer`, `media3-exoplayer-hls`, `media3-ui`) in place of RootEncoder
- Create under `app/src/main/java/com/ctpl/liveviewer/`: `api/ViewerApi.kt`, `home/HomeViewModel.kt`, `watch/WatchViewModel.kt`, `watch/QualityOptions.kt`, `data/Prefs.kt`
- Test: `ViewerApiTest.kt`, `HomeViewModelTest.kt`, `WatchViewModelTest.kt`, `QualityOptionsTest.kt`

**Interfaces:**
- Consumes: the HTTP contract from Task 3.
- Produces:

```kotlin
class ViewerApi(baseUrl: String, client: OkHttpClient) {
    suspend fun listStreams(): List<StreamSummary>
    suspend fun getStream(id: String): StreamSummary?          // null on 404
    suspend fun heartbeat(id: String, viewerId: String): Int?  // null on 404 or 410
}
data class StreamSummary(val id: String, val name: String, val title: String, val status: String,
                         val viewerCount: Int, val hlsUrl: String)

sealed interface HomeState {
    data object Loading : HomeState
    data object Empty : HomeState
    data class Streams(val streams: List<StreamSummary>) : HomeState
    data object Unreachable : HomeState
}
class HomeViewModel(api: ViewerApi, ...) {
    val state: StateFlow<HomeState>
    val autoOpen: StateFlow<String?>   // stream id
    fun autoOpenHandled()
    fun start(); fun stop()
}

sealed interface WatchState {
    data class Watching(val stream: StreamSummary) : WatchState
    data object Ended : WatchState
}
class WatchViewModel(api: ViewerApi, streamId: String, viewerId: String, ...) {
    val state: StateFlow<WatchState>
    fun start(); fun stop()
}

data class QualityOption(val label: String, val trackIndex: Int?)   // null means Auto
fun qualityOptions(tracks: List<VideoTrack>): List<QualityOption>
data class VideoTrack(val index: Int, val width: Int, val height: Int)
```

- [ ] **Step 1: Create the Gradle project**

Same approach as Task 7, Step 1.

- [ ] **Step 2: Write the failing tests**

```kotlin
// HomeViewModelTest
@Test fun noStreams_isEmpty()
@Test fun twoStreams_isList_withoutAutoOpen()
@Test fun exactlyOneStreamOnFirstLoad_autoOpens()
@Test fun autoOpenOnlyOnLaunch()                  // dropping to 1 stream later doesn't auto-open
@Test fun pollsEvery5Seconds_andPicksUpNewStream()
@Test fun stopsPollingWhenStopped()
// Review Focus
@Test fun firstLoadFails_isUnreachable_notEmpty_andKeepsRetrying()
@Test fun failureAfterSuccess_keepsLastListAndRecovers()

// WatchViewModelTest
@Test fun heartbeatEvery12Seconds_withSameViewerId()
@Test fun viewerCountUpdatesFromPoll()
@Test fun statusEnded_becomesEnded()
@Test fun notFound_becomesEnded()
@Test fun reconnectingStatus_staysWatching()
@Test fun networkErrorDoesNotEndStream()

// QualityOptionsTest
@Test fun autoFirst_thenHighestToLowest()         // Auto, 720p, 480p, 360p
@Test fun portraitLabelsUseShortSide()            // 720x1280 -> 720p
@Test fun onlyOffersWhatTheStreamHas()            // one track -> Auto, 360p
@Test fun newRungAppearsWithoutCodeChange()       // 1080 track -> 1080p listed

// ViewerApiTest
@Test fun listStreams_parsesAndIgnoresUnknownKeys()
@Test fun getStream_404_isNull()
@Test fun heartbeat_410_isNull()
```

- [ ] **Step 3: Run them to verify they fail**

Run: `cd viewer-app && JAVA_HOME=/snap/android-studio/current/jbr ./gradlew testDebugUnitTest`
Expected: FAIL to compile.

- [ ] **Step 4: Implement `ViewerApi`, the view models, `qualityOptions` and `Prefs`**

`Prefs.viewerId()` creates a random UUID once and stores it in SharedPreferences.

- [ ] **Step 5: Run the tests**

Run: `cd viewer-app && JAVA_HOME=/snap/android-studio/current/jbr ./gradlew testDebugUnitTest`
Expected: all pass.

- [ ] **Step 6: Commit**

```bash
git add viewer-app && git commit -m "feat(viewer): add project, API client and screen logic"
```

### Task 11: Viewer screens and player

**Files:**
- Create: `MainActivity.kt`, `home/HomeScreen.kt`, `watch/WatchScreen.kt`, `watch/QualitySheet.kt`, `watch/EndedScreen.kt`, `ui/Theme.kt`
- Modify: `app/src/main/AndroidManifest.xml`
- Test: emulator run against local Compose with `fake_stream.sh`

**Interfaces:**
- Consumes: Task 10's view models and `qualityOptions`; `fake_stream.sh` from Task 6.

- [ ] **Step 1: Implement the screens from the approved mockups**

- **Navigation:** a simple Compose state in `MainActivity`, with no navigation library. Back from Watching or Ended returns to Home.
- **Home:** Empty ("No live streams right now"), Streams (grey placeholder, LIVE badge, title with ellipsis, name, viewer count), Unreachable ("Can't reach the server. Trying again…"). A list showing one stream is fine after pressing Back from an auto-open.
- **Watch:** Media3 `PlayerView` in `AndroidView`, `RESIZE_MODE_FIT`, no default seek controls, a spinner while buffering, LIVE badge, viewer count, title, name, and a quality button. `FLAG_KEEP_SCREEN_ON` while watching.
- **Live settings:** `MediaItem.LiveConfiguration` with `targetOffsetMs(6000)`. On `BehindLiveWindowException`, seek to the default position and prepare again. On other player errors, keep retrying every 3 seconds until `WatchState.Ended`.
- **Quality sheet:** lists `qualityOptions` from `player.currentTracks`. Auto clears the override, and any other choice sets a `TrackSelectionOverride`. The default is Auto, and the current choice is marked.
- **Rotation:** `android:configChanges="orientation|screenSize|screenLayout|keyboardHidden|smallestScreenSize"` so rotating doesn't restart playback, and `screenOrientation="fullSensor"`.
- **Background:** release the player on `ON_STOP` and stop heartbeats, then prepare again at the live edge on `ON_START`.
- **Ended:** "This live stream has ended", "Thanks for watching", Back.

- [ ] **Step 2: Verify on the emulator**

Run: `cd viewer-app && JAVA_HOME=/snap/android-studio/current/jbr ./gradlew testDebugUnitTest assembleDebug`, install on the emulator with `~/Android/Sdk/platform-tools/adb`, and run local Compose with two `fake_stream.sh` streams.
Expected: two streams show in the list; opening one plays; the quality menu shows Auto, 720p, 480p, 360p and switching works; rotating doesn't restart; ending the stream shows the ended screen within about 5 seconds; with one stream, a cold start opens straight into video. Take a screenshot of each screen with `adb exec-out screencap -p`.

- [ ] **Step 3: Commit**

```bash
git add viewer-app && git commit -m "feat(viewer): add screens, player and quality menu"
```

---

## Part 4: Checks only the owner can run

Claude can't complete these alone. Claude prepares the scripts and helps with results, and the owner runs them and reports back. Report them as not done until the owner confirms.

### Task 12: Real-phone test on the local network

**Files:**
- Create: `docs/test-scripts/phone-tests.md`

**Interfaces:**
- Consumes: both debug APKs and local Compose.

- [ ] **Step 1: Write `docs/test-scripts/phone-tests.md`**

Short steps with pass or fail for each, in plain language, for the owner's 2 phones. Setup covers finding the computer's local IP, setting `PUBLIC_HTTP_URL` and `PUBLIC_RTMP_URL` in `.env`, building both apps with `-PAPI_BASE_URL=http://<ip>:8080`, and installing them. Checks:

1. Every screen in spec section 11, on both apps
2. Portrait and landscape streams, with the viewer holding the phone both ways
3. Portrait stream stays portrait if the streamer rotates the phone while live
4. Delay: film a clock, compare the phones, must be 5–10 seconds
5. Quality switching while watching
6. Leave the app and lock the phone for at least 10 minutes while live, on **each** phone, because brand battery rules differ
7. Phone call while live: sound may drop during the call and must come back afterwards without action
8. Wi-Fi to mobile data while streaming
9. Force-stop the streamer app mid-stream: viewer sees buffering, then the ended screen after about 60 seconds
10. End from the notification asks for confirmation

- [ ] **Step 2: Build both APKs and hand over**

Run: `./gradlew assembleDebug` in each app, with the owner's local IP. Give the owner the APK paths and the script.

- [ ] **Step 3: Fix what the owner reports**

For each failure, use superpowers:systematic-debugging, add a regression test where the logic is testable, and commit the fix. If a phone's encoder doesn't produce keyframes every 2 seconds, or a brand's battery rules can't be worked around, report it to the owner rather than quietly lowering the bar.

### Task 13: VPS deployment and load test

**Files:**
- Create: `docs/test-scripts/vps-tests.md`

- [ ] **Step 1: Write `docs/test-scripts/vps-tests.md`**

Steps for the owner, following `deploy/README.md`, in order: push to a private GitHub repository; check ports; deploy; `check.sh`; rebuild both apps with `-PAPI_BASE_URL=http://<vps-ip>:8080`; repeat phone checks 1, 4 and 5 over mobile data; run the load test at a quiet time.

Load test steps:
1. `fake_stream.sh` for one stream
2. `record_cpu.sh` on the VPS
3. `hls_viewers.py --viewers 100 --seconds 300` from the test machine, then repeat with two and three streams

**Pass mark:** with one stream, `pass: true` and server CPU under 80%. Two and three stream results are for information. The other software's normal CPU use should be noted, since it shares the server.

The test machine must be able to download about 250 Mbps. If it can't, stop and ask the owner about renting a short-lived server, including the cost.

- [ ] **Step 2: Hand over to the owner and record the results**

Add the owner's numbers to `docs/test-scripts/vps-tests.md`, replacing the estimates in spec section 8. If the one-stream test fails, stop and report to the owner rather than adding hardware or dropping qualities.

- [ ] **Step 3: Commit**

```bash
git add docs && git commit -m "docs: add test scripts and record measured capacity"
```

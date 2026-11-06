# Live Streaming: Phase 1 Design

Date: 2026-11-06
Status: Approved by owner on 2026-11-06

In this document, **Owner's decision** means the project owner said it. **Builder's call** means Claude chose it during design and the owner can change it.

## 1. What this is and why

One person holds an Android phone and streams live video. Many other people watch it live on their own Android phones. The owner's examples are a teacher streaming to students and a shopkeeper streaming to customers.

Phase 1 is a **development phase** (owner's words). Its job is to prove the whole chain works on real phones and a real server: go live, see it on another phone, choose a quality, end the stream. Private streams and login come in a later phase, and the design must not make them hard to add.

The deliverables, in the owner's order, are an API and then two Android apps.

## 2. Goals

Phase 1 is successful when all of these are true:

1. A person opens the streamer app, enters a name and title, taps Go Live, and is streaming within a few seconds.
2. A person opens the viewer app with no login and reaches the stream. With one stream live it opens straight into the video. With two or more live they choose from a list.
3. The viewer sees the streamer 5–10 seconds behind real time.
4. The viewer can choose Auto, 720p, 480p or 360p while watching.
5. Portrait and landscape streams both work, and the viewer can hold their phone either way.
6. The system handles about 100 viewers on the KVM 4 VPS, confirmed by a load test.
7. The whole server side starts with Docker Compose and contains nothing specific to Hostinger.
8. The stream keeps sending camera and sound when the streamer leaves the app or locks the phone.

## 3. Non-goals for this phase

- Login, accounts or access codes, for streamers or viewers (owner's decision)
- Private streams (owner's decision, later phase)
- A limit on how many people can be live at once (owner's decision)
- Chat, comments and likes
- Saved recordings or replays
- Payments
- iPhone or web apps
- A delay under 5 seconds

## 4. Anti-goals

The owner hasn't stated any of these. They are builder's calls, so the owner should check them.

- **Writing a media server by hand.** The Rust API must not handle video data.
- **A phase 1 shortcut that blocks later work.** Adding login later must not need a rewrite of the apps or the API, and moving to AWS must not need code changes.
- **A viewer who is stuck.** Viewers must never be left on a frozen frame or a spinner after a stream has ended.

## 5. Constraints

| Constraint | Detail | Source |
|---|---|---|
| API language | Rust | Owner |
| Android apps | Two separate apps in Kotlin + Jetpack Compose | Owner |
| Deployment | Docker | Owner |
| Hosting now | Hostinger KVM 4: 4 vCPU, 16 GB RAM, 200 GB NVMe, 16 TB bandwidth a month | Owner |
| Hosting later | AWS | Owner |
| Delay | 5–10 seconds is acceptable | Owner |
| Audience | About 100 viewers at the start | Owner |
| Dev machine | Android Studio installed via snap, Android SDK platform 37, build-tools 36.0.0, Docker 29, FFmpeg 8, Rust 1.99.1 (installed with rustup at the owner's request) | Checked on the machine |
| Location | The VPS, streamers and viewers are all in India | Owner |
| Shared VPS | Something else already runs on the KVM 4 and must not be disturbed | Owner |
| Deployment route | The owner uploads to GitHub and deploys to the VPS themselves. Claude has no SSH access. | Owner |
| Test phones | 2 Android phones. Models not yet known. | Owner |
| Test before VPS | The owner must be able to run and check everything on the dev machine before publishing to the VPS | Owner |

## 6. How it works

```
Streamer app ──RTMP──▶ MediaMTX ──▶ FFmpeg ──HLS files──▶ Web server ──HLS──▶ Viewer app
     │                    │                                                      │
     │                    │ tells the API when a stream                          │
     │                    ▼ starts and stops                                     │
     └───── HTTP ─────▶ Rust API ◀───────────────── HTTP ────────────────────────┘
       create/end stream                        list streams, viewer count
```

Parts on the server, each its own Docker Compose service:

- **Rust API.** Tracks which streams exist and who is watching. Never touches video. Framework is a builder's call: Axum.
- **MediaMTX.** Receives the RTMP video from phones. Builder's call.
- **FFmpeg.** Produces the HLS output in all qualities, one process per live stream. Builder's call.
- **Web server.** Serves HLS files to viewers and routes API traffic. Builder's call: Caddy or Nginx, whichever is simpler. Caddy makes adding HTTPS later very easy.

Parts on Android:

- **Streamer app.** Uses RootEncoder for camera capture and RTMP sending. Builder's call.
- **Viewer app.** Uses Media3 ExoPlayer for HLS playback and quality switching. Builder's call.

**Why RTMP in and HLS out (builder's call).** The owner accepted a 5–10 second delay, so HLS is the simplest fit. It's plain files over HTTP, which suits a low-power server and 100 viewers, and it can sit behind a CDN like CloudFront after the AWS move. WebRTC would give under a second of delay but is much harder to run and scale, and the owner doesn't need that.

## 7. Video details

**Qualities.** The phone sends 720p. The server passes 720p through unchanged and creates only 480p and 360p, which is what makes 4 CPU cores workable. Auto is the player's own adaptive switching.

"720p" means the short side of the picture is 720 pixels, so the same ladder works for portrait and landscape.

| Quality | Video bitrate, builder's starting value | Made by |
|---|---|---|
| 720p | about 2.5 Mbps | Phone, passed through |
| 480p | about 1.2 Mbps | FFmpeg |
| 360p | about 0.7 Mbps | FFmpeg |

Video is H.264 and audio is AAC. Tune the values during testing.

**1080p later (owner's request).** Phase 1 stays at 720p, but moving to 1080p later must not need a redesign. The list of qualities and their bitrates, on both the phone and the server, must be configuration rather than scattered through the code, and the viewer app must build its quality menu from what the stream actually offers rather than a fixed list. The 1080p ladder would be 1080p passed through, plus 720p, 480p and 360p created by the server. Rough cost: about 50% more CPU per stream, about 4.5 Mbps upload from the streamer's phone, and about 450 Mbps out with about 200 GB per hour for 100 viewers at 1080p, so 16 TB covers about 80 hours. It should wait for the AWS move or a server upgrade.

**Quality switching needs aligned segments.** The phone must send a keyframe every 2 seconds, and FFmpeg's 480p and 360p keyframes must line up with the pass-through 720p, or switching will glitch.

**Known risk to prove first.** As far as the builder knows, MediaMTX's own HLS output serves each stream separately and doesn't produce one master playlist across qualities. That's why FFmpeg writes the HLS here. The first implementation task must be a small test that proves this chain end to end, with a phone or an FFmpeg test source sending RTMP and a player switching qualities. If a simpler wiring turns up, use it.

**Delay.** Start with 2-second HLS segments and have the player sit about 3 segments behind live. Measure the delay with a real phone. The target is 5–10 seconds.

**Orientation (owner's decision).** The way the phone is held when the streamer taps Go Live sets the video's shape, and it stays locked until the stream ends. The streamer screen locks to that orientation too. Viewers always see the whole video, with black bars if the shapes differ.

## 8. Capacity

These are estimates and have to be confirmed on the real server.

- **Bandwidth use.** 100 viewers at 720p is about 250 Mbps out, or about 110 GB per hour. The 16 TB monthly allowance covers about 145 hours at that rate.
- **CPU.** About 1–1.5 cores per live stream to make 480p and 360p, so about 2 streams at once, possibly 3. This assumes all 4 cores are free. The VPS also runs something else (owner), so the real number may be lower.
- **Shared allowance.** The 16 TB also covers whatever else runs on the VPS, so the 145 hours above is a best case.
- **No limit on streams (owner's decision).** The owner knows that too many streams at once may make video stutter for everyone. There must be no enforced limit, but the code should keep this easy to add later as a single setting.
- **Disk.** Only a short rolling window of HLS segments is kept, and each stream's files are deleted when it ends.

## 9. API

No authentication in phase 1. Exact names and fields are the builder's to settle. It needs to do the following:

| Purpose | Suggested call | Notes |
|---|---|---|
| Start a stream | `POST /v1/streams` with name, title, orientation | Returns the stream id, the RTMP URL and a private `manage_token` |
| List live streams | `GET /v1/streams` | Only streams actually sending video |
| Stream details | `GET /v1/streams/{id}` | Status, title, name, viewer count, HLS URL |
| End a stream | `POST /v1/streams/{id}/end` | Requires `manage_token` |
| Viewer heartbeat | `POST /v1/streams/{id}/heartbeat` with a random per-install viewer id | Viewer count source |
| Media server events | Internal endpoints MediaMTX calls | Not reachable from outside |
| Health check | `GET /health` | For Docker and monitoring |

- **Paths are versioned** (`/v1`) so the later login phase can change things safely.
- **`manage_token`** stops one streamer's phone from ending another's stream. It isn't a login. It's there because the stream id is public.
- **Who can go live.** Anyone with the app, as the owner decided. The owner should only share the streamer app with people they trust until logins exist.

**Storage (builder's call).** There's no database in phase 1. The API keeps live stream state in memory, because it only describes what's happening right now, and restarting the API should cause only a brief interruption. Put storage behind a small internal interface so a database can be added with logins. On restart, the API should rebuild what it can from MediaMTX's own list of active streams.

**Viewer count.** HLS has no connection to count, so each viewer app sends a heartbeat every 10–15 seconds. A viewer counts as watching if a heartbeat arrived in the last 30 seconds. The number is shown to both streamer and viewers.

**Keeping lists current.** Apps poll the API every 5 seconds. This is a builder's call: it's simpler than WebSockets and fast enough for this use.

## 10. Stream lifecycle

1. The streamer taps Go Live. The app calls the API and gets the RTMP URL.
2. The app starts sending video. MediaMTX tells the API the stream is ready, and FFmpeg starts.
3. The stream appears in the viewer list once the first HLS segments exist, so viewers don't open a stream that can't play yet.
4. **The streamer taps End.** The stream ends immediately, and viewers see "This live stream has ended".
5. **Connection lost.** The API keeps the stream for a **60-second grace period** (builder's call) while the app reconnects. If the phone comes back, it continues. If not, the stream ends.
6. **The streamer leaves the app or locks the phone (owner's decision).** Camera and sound keep sending in the background through an Android foreground service, which shows a permanent "You are live" notification with an End Stream action. Returning to the app shows the Live screen again. The screen stays awake while the app is open. If Android or the phone maker kills the service anyway, it's treated as connection lost and the grace period starts.
7. **Stale streams.** Anything created but never sending video is removed after about 60 seconds.

## 11. Screens

Mockups were shown to the owner, who approved them ("is like that"), adding portrait and landscape support. They're saved in `.superpowers/brainstorm/207005-1793981505/content/`, in `app-screens.html` and `orientation.html`.

### Viewer app

| Screen | Behaviour |
|---|---|
| No streams live | "No live streams right now". Updates by itself when someone goes live. |
| Two or more live | List of streams with LIVE badge, title, streamer name and viewer count. Tap to watch. |
| Watching | Video with LIVE badge, viewer count, title and name, plus the quality selector. If exactly one stream is live, the app opens straight here. |
| Stream ended | "This live stream has ended", with a Back button to the list or empty screen. |

- **Quality selector:** Auto, 720p, 480p, 360p. Default is Auto. Not in the mockups, so its look is a builder's call.
- **Thumbnails (builder's call):** the mockups show a grey preview box. Phase 1 uses a plain placeholder with no live picture, because real previews use extra CPU.
- **Which stream auto-opens:** the app only auto-opens on launch. If a viewer is on the list and streams drop to one, they stay on the list.
- **Streamer reconnecting:** the viewer may see buffering during the grace period, then the ended screen if the stream doesn't come back.

### Streamer app

| Screen | Behaviour |
|---|---|
| Get ready | Camera preview, flip camera, name and title fields, Go Live button. Name is remembered on the phone. |
| Live | LIVE badge with timer, viewer count, flip camera, mute mic, End Stream. |
| Connection lost | "Reconnecting…" and retries automatically. |

- **Permissions:** asks for camera and microphone, with a clear message if they're refused.
- **Required fields:** name and title are both required (builder's call).
- **Ending:** End Stream asks for confirmation first, to prevent accidental taps (builder's call).
- **Background streaming:** the service must start while the app is open, as Android requires, and needs foreground service permissions for camera and microphone plus notification permission. The video stays locked to the shape chosen at Go Live.
- **Known limits of background streaming:** some phone brands common in India, such as Xiaomi, Realme, Oppo and Vivo, stop background apps more aggressively, so the app should guide the streamer to the battery setting if needed. During a normal phone call, Android may give the microphone to the call, so viewers may get video with no sound until it ends. The app must recover by itself afterwards. Viewers aren't told why.

## 12. Project layout

Builder's call. One git repository:

```
api/                Rust API and its Dockerfile
streamer-app/       Android Studio project
viewer-app/         Android Studio project
deploy/             docker-compose.yml, MediaMTX, FFmpeg and web server config, .env.example
docs/
```

- **Android settings (builder's call):** minSdk 26. compileSdk and targetSdk set to what the installed SDK supports.
- **Separate projects:** the two apps have different application ids and are built separately. Any shared code stays small enough to copy for now.
- **Server address:** set in one build setting per app, so moving to a new server only needs a rebuild.

## 13. Security in this phase

This is a development setup and is **not safe for real users**:

- Traffic isn't encrypted (plain HTTP and RTMP), so the apps must explicitly allow unencrypted traffic to the configured server.
- The apps use the VPS's IP address directly. A domain and HTTPS should be added before real users.
- Anyone with the streamer app can broadcast to all viewers.
- Only the public ports are open: RTMP (default 1935) and one HTTP port. Internal API endpoints and MediaMTX's control API must not be reachable from outside.

These measures apply even in this phase:

- Validate and limit the length of name and title.
- Reject RTMP publishing for any stream the API didn't create.

## 14. Deploying to the VPS

Claude has no access to the VPS. The owner deploys, so everything must work from a written runbook in `deploy/README.md`:

1. The owner pushes the repository to GitHub, then clones or pulls it on the VPS.
2. The owner copies `.env.example` to `.env` and fills it in.
3. `docker compose up -d --build`
4. A check script confirms the services are healthy and prints what to send back if something fails.

**Protecting what's already on the VPS:**

- **Ports.** The HTTP port is set in `.env` and defaults to 8080, not 80, since port 80 may already be taken (builder's call). The runbook includes a command to check that the chosen ports are free before starting.
- **Isolation.** Everything runs in its own Compose project and Docker network. It must never stop, change or reuse anything outside itself.
- **Build load.** Compiling Rust on the VPS uses a lot of CPU, so the Docker build is limited to 2 parallel jobs (builder's call).
- **Secrets.** `.env` is never committed to GitHub.

Which GitHub repository, public or private, is up to the owner. The owner should use a private one while this is in development. Automated deployment through GitHub Actions can be added later.

## 15. Moving to AWS later

All server settings come from environment variables in one `.env` file. To move: start the same Compose setup on an AWS server, then rebuild the apps with the new address (or just repoint the domain, once one exists). The Mumbai region (ap-south-1) is the natural choice, because the users are in India. If bandwidth becomes the problem, HLS can go behind CloudFront without app changes beyond the address.

## 16. Testing and what counts as done

- **Local check first (owner's decision):** the full server side runs on the dev machine with the same Docker Compose setup, and the API can also run directly with `cargo run`. Phones on the same Wi-Fi connect using the dev machine's local address, set through the same per-app build setting. Only after this passes does anything go to the VPS.
- **API:** automated tests covering the stream lifecycle, grace period, heartbeat counting and token checks.
- **Video chain:** the first test described in section 7, then a real-phone test.
- **Apps:** tested by hand on the owner's 2 Android phones, one streaming and one watching, checking every screen in section 11. A little unit testing for app logic where it helps. With only 2 phones, the "two or more live" case uses a simulated stream sent by FFmpeg from the dev machine.
- **Who runs what:** Claude can't reach the phones or the VPS unless the owner connects them, so each phone and VPS check needs a short written test script and a clear pass or fail.
- **Load test (pass mark is a builder's call):** simulate 100 HLS viewers against the KVM 4, split across the live streams, and record bandwidth and CPU with one, two and three live streams, so the section 8 estimates become measured numbers. The owner runs it using a provided script, at a quiet time, because it may slow down the other software on the VPS. To pass, one stream must serve all 100 viewers with server CPU under 80% and simulated viewers keeping up with the live edge. The two and three stream results are for information, because the owner chose no stream limit. If the one stream test fails, stop and report to the owner rather than adding hardware or dropping qualities. The test machine must be able to download about 250 Mbps; if the dev machine's connection can't, use a short-lived rented server, with the owner's approval for the cost.
- **Delay:** film a clock with the streamer and compare it with the viewer phone. Must be 5–10 seconds.
- **Moves:** portrait and landscape streams, quality switching, Wi-Fi to mobile data while streaming, killing the streamer app mid-stream, leaving the app and locking the phone for at least 10 minutes on each of the owner's phones, and receiving a phone call while live.

## 17. Left to the builder

Exact API field names, code structure inside each service, FFmpeg flags, final bitrates, and visual styling within the approved mockups.

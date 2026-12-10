<p align="center">
  <img src="docs/hero.svg" alt="Live Streaming: the streamer phone taps Go Live, the Rust API returns an RTMP address, camera and sound go to the MediaMTX and FFmpeg server over RTMP, the server makes 720p, 480p and 360p HLS, the viewer phone plays it and is counted, and End Stream ends it for every viewer" width="100%">
</p>

<div align="center">

![Android](https://img.shields.io/badge/Android-8.0%2B-3DDC84?style=for-the-badge&logo=android&logoColor=white)
![Kotlin](https://img.shields.io/badge/Kotlin-2.4.21-7F52FF?style=for-the-badge&logo=kotlin&logoColor=white)
![Jetpack Compose](https://img.shields.io/badge/Jetpack%20Compose-Material%203-4285F4?style=for-the-badge&logo=jetpackcompose&logoColor=white)
![Rust](https://img.shields.io/badge/Rust-axum%200.8-DEA584?style=for-the-badge&logo=rust&logoColor=white)
![Docker](https://img.shields.io/badge/Docker-Compose-2496ED?style=for-the-badge&logo=docker&logoColor=white)

**Go live from one Android phone and watch on another, through a server you run yourself**

<a href="#-get-started"><img src="docs/get-started.svg" alt="Get started: setup steps" width="222"></a>

[🚀 Get Started](#-get-started) • [🐛 Report Bug](https://github.com/atanucsejgec/Video-Live-Streaming-Android-App/issues/new) • [💡 Request Feature](https://github.com/atanucsejgec/Video-Live-Streaming-Android-App/issues/new)

</div>

---

## ✨ Features

### 🎥 Streamer app

* **Go Live in two fields**: your name and a stream title, then one button
* **Camera and microphone over RTMP** at 1280×720, 30 fps, 2.5 Mbps video and 128 kbps audio
* **Bitrate that follows the network**: video drops as low as 800 kbps on a weak connection and climbs back
* **Portrait or landscape**: the stream keeps the shape the phone was held in when it started
* **Flip camera and mute** while live
* **Live timer and viewer count** on screen
* **Keeps streaming in the background**: a foreground service holds the camera and microphone, with a
  "You are live" notification and an End Stream action
* **Camera recovery**: if another app takes the camera, the stream keeps its sound and tries to get the picture back

### 👀 Viewer app

* **Live list** that refreshes every 5 seconds, and opens the stream straight away when only one is live
* **HLS playback** with Media3 ExoPlayer, about 6 seconds behind live
* **Quality menu**: Auto, or any quality the stream offers
* **Honest states**: a spinner while loading, "Streamer is reconnecting…", "Can't reach the server. Trying again…"
  and "This live stream has ended"
* **Anonymous viewer count**: each phone counts once, with no account or sign-in

### 🎚️ Quality

<p align="center"><img src="docs/quality.svg" alt="Quality: the streamer phone uploads one 1280×720 stream at 2.5 Mbps over RTMP; FFmpeg on the server passes it through as 720p and makes 480p at 1200k and 360p at 700k as HLS; the viewer's Quality sheet offers Auto, 720p, 480p and 360p" width="100%"></p>

* The phone uploads **one** stream; the server does the rest
* The source quality is passed through untouched, so it costs the server almost no CPU
* FFmpeg adds **480p at 1200 kbps** and **360p at 700 kbps** (change the list with `LADDER` in `deploy/.env`)
* Qualities at or above the source size are skipped
* HLS in 2-second segments, served as plain files by Caddy

### 🔁 Reconnect

<p align="center"><img src="docs/reconnect.svg" alt="Reconnect: when the streamer's connection drops, the streamer app shows Reconnecting and retries every 3 seconds, the server marks the stream reconnecting, and the viewer sees Streamer is reconnecting; a connection within 60 seconds returns to live, otherwise the stream ends" width="100%"></p>

* A dropped connection does not end the stream: the streamer app retries **every 3 seconds for 60 seconds**
* The server keeps the stream listed as `reconnecting` for the same 60 seconds
* Viewers stay on the watch screen and return to live video when the streamer is back
* After 60 seconds the stream ends for everyone, and its video files are deleted from the server

### 🖥️ Server

* **Rust API** (axum) that creates streams, lists them, counts viewers and ends them
* **MediaMTX** takes the RTMP upload and asks the API to approve every publisher
* **One Docker Compose project**: `media`, `api` and `web`, with only two ports open
* **Restart recovery**: after an API restart, running streams are found again from the media server
* **Test and load tools**: an end-to-end script, a fake stream and an HLS viewer load test

---

## 🚀 Get Started

You need the server running first, then the two apps built to point at it.

### 1. Run the server

On a machine with Docker and the Docker Compose plugin:

```bash
git clone https://github.com/atanucsejgec/Video-Live-Streaming-Android-App.git live-streaming
cd live-streaming/deploy
cp .env.example .env        # then put your server's address in place of CHANGE_ME
docker compose up -d --build
bash check.sh               # prints ALL GOOD when everything works
```

Open TCP ports **8080** (web and API) and **1935** (video in) in the firewall. The full runbook, with updating and
stopping, is in [`deploy/README.md`](deploy/README.md).

### 2. Build the apps

```bash
# Streamer
cd streamer-app
./gradlew assembleDebug -PAPI_BASE_URL=http://YOUR_SERVER:8080

# Viewer
cd ../viewer-app
./gradlew assembleDebug -PAPI_BASE_URL=http://YOUR_SERVER:8080
```

Each APK is written to `app/build/outputs/apk/debug/`. Install the streamer on one phone and the viewer on another.

> Without `-PAPI_BASE_URL` the apps use `http://10.0.2.2:8080`, which is the Android emulator's address for a
> server running on the same computer.

---

## 🛠️ Build from Source

### Prerequisites

* Android Studio with JDK 17 or newer (the bundled JDK works)
* Android SDK with API 37
* Docker with the Compose plugin, for the server
* Rust, only if you want to run the API tests outside Docker
* Git

### Tests

```bash
cd streamer-app && ./gradlew testDebugUnitTest     # session, API client, validation, camera recovery
cd viewer-app && ./gradlew testDebugUnitTest       # list, watch screen logic, API client, quality options
cd api && cargo test                               # stream rules, public API, media hooks
```

`deploy/test/e2e.sh` and `deploy/test/video-chain.sh` test the whole server on a development machine.
**Never run them on a live server**: they delete the project's containers and data when they finish.

### Build Requirements

* **minSdk**: 26 (Android 8.0)
* **targetSdk**: 37
* **Kotlin**: 2.4.21, Android Gradle Plugin 9.5.1

---

## 🏗️ Tech Stack

<div align="center">

[![My Skills](https://skillicons.dev/icons?i=kotlin,androidstudio,gradle,rust,docker,git,github&theme=dark)](https://skillicons.dev)

</div>

| Technology              | Purpose                                             |
| ----------------------- | --------------------------------------------------- |
| Kotlin                  | Language of both apps                               |
| Jetpack Compose         | UI of both apps (Material 3)                        |
| RootEncoder 2.8.1       | Camera, microphone and RTMP upload in the streamer  |
| Media3 ExoPlayer 1.11.1 | HLS playback in the viewer                          |
| OkHttp 4.12             | API calls from both apps                            |
| kotlinx.serialization   | JSON                                                |
| Kotlin Coroutines       | Polling, heartbeats and retries                     |
| Foreground Service      | Streaming while the app is in the background        |
| Rust + axum 0.8         | The stream API                                      |
| MediaMTX                | RTMP ingest                                         |
| FFmpeg                  | Extra qualities and HLS packaging                   |
| Caddy 2                 | Serves the API and the HLS files on one port        |
| Docker Compose          | Runs the whole server                               |

---

## 🗺️ Architecture

```mermaid
flowchart LR
    S([📱 Streamer app]) -->|POST /v1/streams| W[Caddy :8080]
    S ==>|RTMP :1935| M[MediaMTX]
    M -->|auth, online, offline hooks| A[Rust API]
    M -->|on publish| F[FFmpeg]
    F -->|720p copy, 480p, 360p| H[(HLS files)]
    W -->|/v1/*| A
    W -->|/hls/*| H
    V([📱 Viewer app]) -->|list, heartbeat| W
    V ==>|HLS| W

    style S fill:#E0262F,color:#fff
    style V fill:#3DDC84,color:#000
    style A fill:#DEA584,color:#000
    style H fill:#00D4FF,color:#000
```

| Call                              | Who uses it | What it does                                      |
| --------------------------------- | ----------- | ------------------------------------------------- |
| `POST /v1/streams`                | Streamer    | Creates a stream; returns its RTMP and HLS addresses and a manage token |
| `GET /v1/streams`                 | Viewer      | Lists the streams that are live or reconnecting   |
| `GET /v1/streams/{id}`            | Both        | Status and viewer count of one stream             |
| `POST /v1/streams/{id}/heartbeat` | Viewer      | Counts this viewer; sent every 12 seconds         |
| `POST /v1/streams/{id}/end`       | Streamer    | Ends the stream; needs the manage token           |

---

## 📁 Project Structure

```text
├── streamer-app/                 # Android app that goes live
│   └── app/src/main/java/com/ctpl/livestreamer/
│       ├── MainActivity.kt       # Permissions, orientation lock, screens
│       ├── api/                  # StreamerApi: create, status, end
│       ├── session/              # StreamSession: connect, reconnect, poll, end
│       ├── stream/               # RootEncoder broadcaster, foreground service, camera recovery
│       └── ui/                   # Get Ready and Live screens
├── viewer-app/                   # Android app that watches
│   └── app/src/main/java/com/ctpl/liveviewer/
│       ├── api/                  # ViewerApi: list, status, heartbeat
│       ├── home/                 # Live list
│       └── watch/                # Player, quality menu, ended screen
├── api/                          # Rust API: registry, routes, media hooks, sweeper
├── deploy/                       # Docker Compose, MediaMTX and Caddy config, runbook
│   ├── media/                    # MediaMTX image and the FFmpeg hook scripts
│   ├── test/                     # End-to-end scripts (development machines only)
│   └── loadtest/                 # Fake stream, HLS viewer load test, CPU recorder
└── docs/                         # Design, plans and the pictures in this README
```

---

## 🔑 Permissions

**Streamer app**

| Permission                    | Reason                                              |
| ----------------------------- | --------------------------------------------------- |
| CAMERA                        | The video you stream                                |
| RECORD_AUDIO                  | The sound you stream                                |
| INTERNET                      | Send the stream and call the API                    |
| ACCESS_NETWORK_STATE          | Notice when the connection drops                    |
| FOREGROUND_SERVICE            | Keep streaming with the app in the background       |
| FOREGROUND_SERVICE_CAMERA     | Camera access for that service                      |
| FOREGROUND_SERVICE_MICROPHONE | Microphone access for that service                  |
| POST_NOTIFICATIONS            | Show the "You are live" notification                |
| WAKE_LOCK                     | Keep the phone awake while live                     |

**Viewer app**: INTERNET and ACCESS_NETWORK_STATE only.

---

## 📖 How to Use

### Go live

1. Open **Streamer** and allow the camera and microphone
2. Hold the phone the way you want the video: upright or sideways
3. Enter your name and a stream title
4. Tap **Go Live**
5. Tap **End Stream** when you are done

### Watch

1. Open **Viewer**
2. Tap a stream in **Live now** (a single live stream opens by itself)
3. Tap **Quality** to pick a quality, or leave it on Auto

---

## ❓ FAQ

**Q: The viewer says "Can't reach the server. Trying again…". What is wrong?**
The app can't reach the address it was built with. Check that `API_BASE_URL` is your server's address and port, that
port 8080 is open in the firewall, and that `bash check.sh` prints `ALL GOOD` on the server.

**Q: How far behind live is the video?**
A few seconds. HLS is cut into 2-second segments and the player stays about 6 seconds behind.

**Q: What happens when the streamer loses the connection?**
The stream is kept for 60 seconds while the app retries. Viewers see "Streamer is reconnecting…". If it does not come
back in that time, the stream ends.

**Q: Can I change the qualities?**
Yes. Set `LADDER` in `deploy/.env`, as "short side:video kbps" pairs, highest first. The default is `480:1200 360:700`.

**Q: Are streams recorded?**
No. A stream's video files are deleted from the server when it ends.

**Q: Does it use HTTPS?**
Not by itself. The server speaks plain HTTP on port 8080 and RTMP on port 1935.

---

## 👨‍💻 Developer

<div align="center">

**Atanu Biswas**

[![GitHub](https://img.shields.io/badge/GitHub-181717?style=for-the-badge&logo=github&logoColor=white)](https://github.com/atanucsejgec)
[![LinkedIn](https://img.shields.io/badge/LinkedIn-0A66C2?style=for-the-badge&logo=linkedin&logoColor=white)](https://www.linkedin.com/in/atanu-biswas-58aa0b28b/)
[![Instagram](https://img.shields.io/badge/Instagram-E4405F?style=for-the-badge&logo=instagram&logoColor=white)](https://www.instagram.com/atanubiswas7450/)

Built with ❤️ for the Android community

</div>

---

## 🤝 Contributors

<div align="center">

[![Contributors](https://contrib.rocks/image?repo=atanucsejgec/Video-Live-Streaming-Android-App)](https://github.com/atanucsejgec/Video-Live-Streaming-Android-App/graphs/contributors)

*Thank you to everyone who has contributed to this project!*

</div>

---

## 🙏 Acknowledgements

* [RootEncoder](https://github.com/pedroSG94/RootEncoder)
* [AndroidX Media3](https://github.com/androidx/media)
* [MediaMTX](https://github.com/bluenviron/mediamtx)
* [FFmpeg](https://ffmpeg.org)
* [Caddy](https://caddyserver.com)
* [axum](https://github.com/tokio-rs/axum)
* Jetpack Compose

---

<div align="center">

⭐ If you find this project useful, please star the repository! ⭐

[🚀 Get Started](#-get-started) • [🐛 Report Bug](https://github.com/atanucsejgec/Video-Live-Streaming-Android-App/issues/new)

</div>

<p align="center">
  <img src="https://capsule-render.vercel.app/api?type=waving&color=0:7F52FF,100:00D4FF&height=120&section=footer&animation=fadeIn" width="100%"/>
</p>

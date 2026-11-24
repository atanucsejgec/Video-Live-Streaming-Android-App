# App Hardening and Cleanup Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Make the streamer and viewer Android apps more reliable on failure paths and remove repeated or tangled code, with no new features.

**Architecture:** Seven targeted changes inside the existing structure. Pure logic (`StreamSession`, the API clients, the view models) changes test-first; the manifest change and the player move are checked by a build.

**Tech Stack:** Kotlin 2.4, Jetpack Compose, OkHttp 4.12, kotlinx.serialization 1.9, kotlinx.coroutines 1.10, Media3 1.11, JUnit 4, MockWebServer.

**Spec:** `docs/superpowers/specs/2026-11-24-app-hardening-design.md`

## Global Constraints

- No new dependencies and no version changes in either `libs.versions.toml`.
- No change under `api/` or `deploy/`.
- No change to what the user sees when nothing fails.
- RAM on the machine stays under 95%: run `free -m` before each Gradle run, run one Gradle build at a time, and run `./gradlew --stop` before switching between `streamer-app` and `viewer-app`. Never stop other processes or containers to free memory.
- Commits go on `phase-1`, one per task, each ending with the `Co-Authored-By` line.
- Test commands run from the app directory: `./gradlew :app:testDebugUnitTest`. Build check: `./gradlew :app:assembleDebug`.

## Review Focus

1. The end call gets a 4xx answer: no second try (Task 2 test).
2. The end call fails with a plain `IOException`, the no-network case: retried like a 5xx (Task 2 test).
3. A request is cancelled while the server is still silent: the caller is released at once, not after the timeout (Task 3 tests, both apps).
4. The server sends a status this app version does not know, or none: read as `LIVE`, not a decode failure (Task 4 tests, both apps).
5. A second Go Live starts while the first stream's end call is still retrying: the old call still goes out for the old stream (Task 2 test).

---

### Task 1: Streamer session without repeated logic (spec item 5)

**Files:**
- Modify: `streamer-app/app/src/main/java/com/ctpl/livestreamer/session/SessionState.kt`
- Modify: `streamer-app/app/src/main/java/com/ctpl/livestreamer/session/StreamSession.kt`
- Modify: `streamer-app/app/src/main/java/com/ctpl/livestreamer/MainActivity.kt`
- Test: `streamer-app/app/src/test/java/com/ctpl/livestreamer/SessionStateTest.kt` (new)

**Interfaces — produces:**
- `sealed interface SessionState.OnAir : SessionState { val startedAtMillis: Long; val viewerCount: Int; val muted: Boolean }`, implemented by `Live` and `Reconnecting` (constructors unchanged).
- `val SessionState.isRunning: Boolean` — true for `Connecting` and any `OnAir`.
- `fun SessionState.OnAir.withViewerCount(count: Int): SessionState.OnAir` and `fun SessionState.OnAir.withMuted(muted: Boolean): SessionState.OnAir` — same subtype, other fields kept.

- [ ] **Step 1:** Write `SessionStateTest`: `isRunning` is false for `Idle` and `Ended(BY_USER)`, true for `Connecting`, `Live(1, 2, false)`, `Reconnecting(1, 2, false)`; `Reconnecting(1, 2, false).withViewerCount(9) == Reconnecting(1, 9, false)`; `Live(1, 2, false).withMuted(true) == Live(1, 2, true)`.
- [ ] **Step 2:** Run `./gradlew :app:testDebugUnitTest --tests '*SessionStateTest'`. Expected: compile failure, unresolved `isRunning`.
- [ ] **Step 3:** Add the interface, property and helpers to `SessionState.kt`.
- [ ] **Step 4:** In `StreamSession`: drop `running()` and `viewers()` in favour of the new members; replace the three `when` blocks over `Live`/`Reconnecting` with the helpers; merge `endStream` and `giveUp` into `private fun end(reason: EndReason, notifyServer: Boolean = true)`, with `endStream()` calling `end(EndReason.BY_USER)`.
- [ ] **Step 5:** In `MainActivity.Root`: `val running = state.isRunning`; one `is SessionState.OnAir` branch calling `LiveContent(svc, s)`, where `LiveContent` takes the `OnAir` state and derives `reconnecting = s is SessionState.Reconnecting`.
- [ ] **Step 6:** Run `./gradlew :app:testDebugUnitTest`. Expected: all pass, including the untouched `StreamSessionTest`.
- [ ] **Step 7:** Commit `refactor(streamer): share running check, on-air state and end path in the session`.

### Task 2: Retry the final end call (spec item 1)

**Files:**
- Modify: `streamer-app/app/src/main/java/com/ctpl/livestreamer/session/StreamSession.kt`
- Test: `streamer-app/app/src/test/java/com/ctpl/livestreamer/StreamSessionTest.kt`

**Interfaces — produces:** `StreamSession.END_CALL_ATTEMPTS = 3`, `StreamSession.END_CALL_RETRY_MS = 2_000L`.

Rule for `sendEndCall`: try, and on failure wait `END_CALL_RETRY_MS` and try again, up to `END_CALL_ATTEMPTS` tries in total. Stop on success, on `CancellationException` (rethrown), and on `ApiException` with status 400..499.

- [ ] **Step 1:** Extend `FakeApi`: `var endFailTimes = 0` (the first N calls fail), `var endFailure: Exception = ApiException(500, "down")` (what a failing call throws; `endFails` keeps meaning "always"), and `val endedIds = mutableListOf<String>()`. Make `createStream` return ids `id1`, `id2`, … by `createCalls`, with tokens `tok1`, `tok2`, ….
- [ ] **Step 2:** Add tests:
  - `endCall_failsOnce_isSentAgainAfter2Seconds`: `endFailTimes = 1`; `endStream()`; `runCurrent()` → `endCalls == 1`; `advanceTimeBy(1_999)` → 1; `advanceTimeBy(2)` → 2; `advanceTimeBy(60_000)` → 2.
  - `endCall_keepsFailing_stopsAfter3Tries`: `endFails = true`; after `advanceTimeBy(60_000)`, `endCalls == 3`.
  - `endCall_noNetwork_isRetried`: `endFails = true`, `endFailure = IOException("offline")`; after 60 s, `endCalls == 3`.
  - `endCall_refused_isNotRetried`: `endFails = true`, `endFailure = ApiException(403, "no")`; after 60 s, `endCalls == 1`.
  - `awaitEndCall_waitsThroughRetries`: `endFailTimes = 1`; a waiter on `awaitEndCall()` is not finished after `runCurrent()`, and is finished after `advanceTimeBy(2_001)`.
  - `endCall_stillRetrying_whenNextStreamStarts_goesToOldStream`: `endFailTimes = 1`; `endStream()`; `runCurrent()`; `reset()`; `goLive(...)`; `advanceTimeBy(2_001)` → `endedIds == listOf("id1", "id1")` and state is `Connecting`.
- [ ] **Step 3:** Run `./gradlew :app:testDebugUnitTest --tests '*StreamSessionTest'`. Expected: the new tests fail on the `endCalls` counts.
- [ ] **Step 4:** Implement the rule and the two constants.
- [ ] **Step 5:** Run `./gradlew :app:testDebugUnitTest`. Expected: all pass.
- [ ] **Step 6:** Commit `fix(streamer): retry the final end call so viewers see the stream end at once`.

### Task 3: Cancellable network requests (spec item 3, plus the `body!!` part of item 7)

**Files:**
- Modify: `streamer-app/app/src/main/java/com/ctpl/livestreamer/api/StreamerApi.kt`
- Modify: `viewer-app/app/src/main/java/com/ctpl/liveviewer/api/ViewerApi.kt`
- Test: `streamer-app/app/src/test/java/com/ctpl/livestreamer/StreamerApiTest.kt`, `viewer-app/app/src/test/java/com/ctpl/liveviewer/ViewerApiTest.kt`

In each client, `private suspend fun <T> call(request: Request, handle: (Response) -> T): T` keeps its signature and becomes `suspendCancellableCoroutine` over `Call.enqueue`: `invokeOnCancellation { call.cancel() }`; `onFailure` resumes with the exception; `onResponse` resumes with `runCatching { response.use(handle) }`. A `private fun Response.text(): String` returns the body text or throws `IOException("Empty response")`, replacing every `response.body!!.string()`.

- [ ] **Step 1:** Add to each API test `cancelledRequest_releasesTheCallerAtOnce`: enqueue `MockResponse().setHeadersDelay(2, TimeUnit.SECONDS).setBody("{}")`; inside `runBlocking`, `val job = launch(Dispatchers.Default) { api.getStream("abc") }`; `server.takeRequest()`; then `withTimeout(1_000) { job.cancelAndJoin() }` must not throw.
- [ ] **Step 2:** Run that test in `streamer-app`. Expected: FAIL with `TimeoutCancellationException`.
- [ ] **Step 3:** Change `StreamerApi`. Run `./gradlew :app:testDebugUnitTest`. Expected: all pass. Then `./gradlew --stop`.
- [ ] **Step 4:** Repeat steps 2 and 3 in `viewer-app` for `ViewerApi`.
- [ ] **Step 5:** Commit `fix(apps): cancel network requests that are no longer needed`.

### Task 4: Typed stream status (spec item 4)

**Files:**
- Modify: `streamer-app/.../api/StreamerApi.kt`, `streamer-app/.../session/StreamSession.kt`
- Modify: `viewer-app/.../api/ViewerApi.kt`, `viewer-app/.../watch/WatchViewModel.kt`, `viewer-app/.../watch/WatchScreen.kt`
- Test: both `*ApiTest.kt`, `StreamSessionTest.kt` (`FakeApi`), `FakeViewerApi.kt`, `WatchViewModelTest.kt`

**Interfaces — produces (same in each app's `api` package):**
`@Serializable enum class LiveStatus { STARTING, LIVE, RECONNECTING, ENDED }` with `@SerialName` values `starting`, `live`, `reconnecting`, `ended`. `StreamStatus.status` and `StreamSummary.status` become `LiveStatus = LiveStatus.LIVE`. Each client's `Json` adds `coerceInputValues = true`.

- [ ] **Step 1:** Add to each API test `getStream_unknownOrMissingStatus_readsAsLive` (a body with `"status":"paused"` and a body with no `status` both give `LiveStatus.LIVE`) and `getStream_endedStatus_isParsed` (`"ended"` gives `LiveStatus.ENDED`). Change existing assertions and fakes from strings to the enum: `FakeApi.status: LiveStatus?`, `summary(id, status: LiveStatus = LiveStatus.LIVE, viewers)`.
- [ ] **Step 2:** Run the streamer tests. Expected: compile failure, unresolved `LiveStatus`.
- [ ] **Step 3:** Add the enum and field change in `StreamerApi.kt`; compare with `LiveStatus.ENDED` in `StreamSession.pollLoop`. Run all streamer tests: pass. `./gradlew --stop`.
- [ ] **Step 4:** Same in the viewer: `WatchViewModel.poll` compares with `LiveStatus.ENDED`, `WatchScreen` with `LiveStatus.RECONNECTING`. Run all viewer tests: pass.
- [ ] **Step 5:** Commit `refactor(apps): use a typed stream status that tolerates unknown values`.

### Task 5: Viewer keeps its place on system changes (spec item 2)

**Files:**
- Modify: `viewer-app/app/src/main/AndroidManifest.xml`

- [ ] **Step 1:** Set the activity's `android:configChanges` to exactly the streamer's list: `orientation|screenSize|smallestScreenSize|screenLayout|keyboard|keyboardHidden|uiMode|density|fontScale|layoutDirection|locale|colorMode`. Extend the comment above it to name dark mode, font size and language.
- [ ] **Step 2:** Run `./gradlew :app:assembleDebug`. Expected: BUILD SUCCESSFUL.
- [ ] **Step 3:** Commit `fix(viewer): keep playing through dark mode, font size and language changes`.

### Task 6: Viewer player in its own file (spec item 6)

**Files:**
- Create: `viewer-app/app/src/main/java/com/ctpl/liveviewer/watch/LivePlayer.kt`
- Modify: `viewer-app/app/src/main/java/com/ctpl/liveviewer/watch/WatchScreen.kt`

**Interfaces — produces:**
- `data class Quality(val options: List<QualityOption>, val selected: Int?)`
- `class LivePlayer(context: Context, hlsUrl: String, isReconnecting: () -> Boolean, onLoading: (Boolean) -> Unit, onQuality: (Quality) -> Unit)` with `val exo: ExoPlayer`, `fun setQuality(option: QualityOption)`, `fun release()`. Main thread only.

`LivePlayer` takes everything now in `createPlayer`, `applyQuality` and the `onTracks` lambda, and owns the track reference list. The listener bodies, constants (`LIVE_OFFSET_MS`, `RETRY_DELAY_MS`), comments and the order of calls on the player move unchanged. `WatchContent` keeps `player: LivePlayer?` state, passes `player?.exo` to the `PlayerView`, and calls `player?.setQuality(option)`.

- [ ] **Step 1:** Create `LivePlayer.kt` and reduce `WatchScreen.kt` as described.
- [ ] **Step 2:** Run `./gradlew :app:testDebugUnitTest :app:assembleDebug`. Expected: tests pass, BUILD SUCCESSFUL.
- [ ] **Step 3:** Compare the moved code with `git show HEAD:viewer-app/app/src/main/java/com/ctpl/liveviewer/watch/WatchScreen.kt` and confirm every listener branch and retry rule is present.
- [ ] **Step 4:** Commit `refactor(viewer): move the live player out of the watch screen`.

### Task 7: Small rough edges (rest of spec item 7)

**Files:**
- Modify: `streamer-app/.../MainActivity.kt`, `streamer-app/.../ui/GetReadyScreen.kt`
- Modify: `viewer-app/.../ui/Theme.kt`, `viewer-app/.../watch/WatchScreen.kt`, `viewer-app/app/src/test/.../FakeViewerApi.kt`

- [ ] **Step 1:** In `MainActivity.Root`, replace the suppressed `tick` variable with `val permissions = remember(permissionTick) { permissionStatus() }` and `val showBatteryNote = remember(permissionTick) { batteryNoteNeeded() }`.
- [ ] **Step 2:** Replace inline package names with imports (`MaterialTheme` in `GetReadyScreen`, any left in `WatchScreen` and `FakeViewerApi`) and sort the imports in `MainActivity.kt` and the viewer's `Theme.kt`.
- [ ] **Step 3:** In each app run `./gradlew :app:testDebugUnitTest :app:assembleDebug`, with `./gradlew --stop` between them. Expected: tests pass, BUILD SUCCESSFUL.
- [ ] **Step 4:** Commit `refactor(apps): tidy permission refresh and imports`.

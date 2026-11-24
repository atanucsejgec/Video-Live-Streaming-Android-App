# App hardening and cleanup: design

Date: 2026-11-24. Approved by Atanu in conversation ("yes go ahead with all seven").

## Intent

Make the streamer and viewer Android apps stronger and more reliable, and tidy the code,
without adding features. The apps must look and behave as they do today except where a
reliability fix changes what happens on a failure.

## Goals

- Four reliability fixes, each with a test where a unit test is possible.
- Three cleanups that remove repeated or tangled code.

## Non-goals

- No new screens, options, settings or libraries.
- No change to the Rust API, the media server or the deploy scripts.
- No move to AndroidX ViewModel, Hilt, Retrofit or Navigation.

## Anti-goals

- A change that alters what the user sees in the normal, no-failure path.
- A build or test run that pushes RAM use on the machine above 95%.

## Constraints

- Kotlin and Compose as they are; dependency versions unchanged.
- One Gradle build at a time; other projects on the machine keep running.
- Work lands on `phase-1`, one commit per item.

## Approaches

1. **Targeted fixes in place (chosen).** Fix the seven named spots and leave the structure
   alone. Small diffs, each one testable, nothing new to learn in the code.
2. **Cleanup only.** Leaves the real failure cases untouched, which is not what "more
   powerful" asked for.
3. **Rebuild on standard architecture libraries.** Adds dependencies and changes behaviour
   across the apps for no gain the user asked for; ruled out by "no extra features".

## Design

### 1. Retry the final end call (streamer)

`StreamSession.sendEndCall` tries up to 3 times, 2 s apart. It stops early on success, on
cancellation, and on a 4xx answer (the stream is already gone or the token is wrong, so
another try cannot help). `StreamingService` already waits up to 25 s for this job before
stopping; that budget stays. Without the retry a single failed request leaves viewers on
"Streamer is reconnecting…" for the server's 60 s grace period.

### 2. Viewer keeps its place on system changes

The viewer activity's `configChanges` gets the same list the streamer activity has, so dark
mode, font size, language and similar switches no longer recreate the activity and stop
playback. Manifest only; checked by a build, not a unit test.

### 3. Cancellable network requests (both apps)

`StreamerApi.call` and `ViewerApi.call` move from a blocking `execute()` on `Dispatchers.IO`
to `enqueue` inside `suspendCancellableCoroutine`, cancelling the OkHttp call when the
coroutine is cancelled. Response handling is unchanged.

### 4. Typed stream status (both apps)

A `LiveStatus` enum (`STARTING`, `LIVE`, `RECONNECTING`, `ENDED`) replaces the `String`
status field in `StreamStatus` (streamer) and `StreamSummary` (viewer). The field defaults
to `LIVE` and the `Json` instance sets `coerceInputValues`, so an unknown or missing status
reads as `LIVE`, which is how both apps treat an unknown status today.

### 5. Streamer session without repeated logic

- `SessionState.isRunning` replaces the two hand-written checks.
- `SessionState.OnAir` is the shared shape of `Live` and `Reconnecting`, with
  `withViewerCount` and `withMuted` helpers, replacing three duplicated `when` blocks.
- `endStream` and `giveUp` share one private `end(reason, notifyServer)`.

### 6. Viewer player in its own file

`LivePlayer.kt` holds the ExoPlayer setup, the retry rules, the track-to-quality mapping
and quality selection, as a class with `exo`, `setQuality` and `release`. `WatchScreen.kt`
keeps only layout. No behaviour change.

### 7. Small rough edges

- `response.body!!` becomes a helper that throws `IOException` on a missing body.
- The permission refresh uses `remember(permissionTick)` instead of an unused variable.
- Inline package names become imports; imports are sorted.

## Left to the builder

Names of private helpers, test names, and the exact split of lines between files.

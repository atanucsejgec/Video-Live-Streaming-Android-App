package com.ctpl.liveviewer.watch

import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.ctpl.liveviewer.api.StreamSummary
import com.ctpl.liveviewer.ui.Backdrop
import com.ctpl.liveviewer.ui.LightSystemBarIcons
import com.ctpl.liveviewer.ui.LiveBadge
import com.ctpl.liveviewer.ui.Scrim

private const val LIVE_OFFSET_MS = 6_000L
private const val RETRY_DELAY_MS = 3_000L
private const val TAG = "LivePlayer"

@Composable
fun WatchScreen(viewModel: WatchViewModel, onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    LightSystemBarIcons()
    val state by viewModel.state.collectAsState()
    when (val s = state) {
        // Leaving Watching drops WatchContent, which stops the view model and the player.
        WatchState.Ended -> EndedScreen(onBack)
        is WatchState.Watching -> WatchContent(viewModel, s.stream)
    }
}

/** What the quality sheet shows: the options, and the trackIndex of the chosen one (null is Auto). */
private data class Quality(val options: List<QualityOption>, val selected: Int?)

@Composable
private fun WatchContent(viewModel: WatchViewModel, stream: StreamSummary) {
    val hlsUrl = remember { stream.hlsUrl }
    val unreachable by viewModel.unreachable.collectAsState()
    val reconnecting = stream.status == "reconnecting"
    val reconnectingNow by rememberUpdatedState(reconnecting)
    var player by remember { mutableStateOf<ExoPlayer?>(null) }
    var loading by remember { mutableStateOf(true) }
    var quality by remember { mutableStateOf(Quality(qualityOptions(emptyList()), null)) }
    var sheetOpen by remember { mutableStateOf(false) }
    // Where each quality option's trackIndex points: a track group and a track inside it.
    val trackRefs = remember { mutableListOf<Pair<Tracks.Group, Int>>() }

    val activity = LocalActivity.current
    DisposableEffect(activity) {
        activity?.window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose { activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    }

    // In front: poll, send heartbeats and play. Out of sight: stop all three.
    LifecycleStartEffect(hlsUrl) {
        viewModel.start()
        val live = createPlayer(
            context = (activity ?: error("no activity")),
            hlsUrl = hlsUrl,
            isReconnecting = { reconnectingNow },
            onLoading = { loading = it },
            onTracks = { tracks, params ->
                trackRefs.clear()
                val videoTracks = mutableListOf<VideoTrack>()
                tracks.groups.filter { it.type == C.TRACK_TYPE_VIDEO }.forEach { group ->
                    for (i in 0 until group.length) {
                        if (!group.isTrackSupported(i)) continue
                        val format = group.getTrackFormat(i)
                        videoTracks += VideoTrack(trackRefs.size, format.width, format.height)
                        trackRefs += group to i
                    }
                }
                val override = params.overrides.values.firstOrNull { it.type == C.TRACK_TYPE_VIDEO }
                val chosen = override?.let { o ->
                    trackRefs.indexOfFirst { (g, i) -> g.mediaTrackGroup == o.mediaTrackGroup && o.trackIndices == listOf(i) }
                        .takeIf { it >= 0 }
                }
                quality = Quality(qualityOptions(videoTracks), chosen)
            },
        )
        player = live.exo
        onStopOrDispose {
            viewModel.stop()
            player = null
            live.release()
        }
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { context ->
                PlayerView(context).apply {
                    useController = false
                    resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                    setShutterBackgroundColor(android.graphics.Color.BLACK)
                }
            },
            update = { it.player = player },
            onRelease = { it.player = null },
        )
        if (loading || reconnecting) CircularProgressIndicator(Modifier.align(Alignment.Center), color = Color.White)

        if (unreachable) {
            Text(
                "Can't reach the server. Trying again…",
                color = Color.White,
                fontSize = 15.sp,
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(top = 72.dp)
                    .background(Scrim, RoundedCornerShape(8.dp))
                    .padding(horizontal = 12.dp, vertical = 6.dp),
            )
        }

        Column(Modifier.fillMaxSize().safeDrawingPadding().padding(12.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                // Old video that is still on screen during a reconnect or a stall is not live.
                if (!reconnecting && !loading) LiveBadge()
                Pill("👁 ${stream.viewerCount}", Modifier.padding(start = 8.dp))
                Box(Modifier.weight(1f))
                Pill("Quality", Modifier.clickable { sheetOpen = true })
            }
            Box(Modifier.weight(1f))
            Column(
                Modifier
                    .fillMaxWidth()
                    .background(Scrim, RoundedCornerShape(8.dp))
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                if (reconnecting) {
                    Text("Streamer is reconnecting…", color = Color.White.copy(alpha = 0.85f), fontSize = 12.sp)
                }
                Text(stream.title, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(stream.name, color = Color.White.copy(alpha = 0.85f), fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }

    if (sheetOpen) {
        QualitySheet(
            options = quality.options,
            selected = quality.selected,
            onChoose = { option ->
                player?.let { applyQuality(it, option, trackRefs) }
                sheetOpen = false
            },
            onDismiss = { sheetOpen = false },
        )
    }
}

@Composable
private fun Pill(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        modifier = modifier.background(Scrim, RoundedCornerShape(12.dp)).padding(horizontal = 10.dp, vertical = 4.dp),
        color = Color.White,
        fontSize = 13.sp,
    )
}

private class LivePlayer(val exo: ExoPlayer, val release: () -> Unit)

private fun applyQuality(player: ExoPlayer, option: QualityOption, refs: List<Pair<Tracks.Group, Int>>) {
    val builder = player.trackSelectionParameters.buildUpon()
    val index = option.trackIndex
    if (index == null) {
        builder.clearOverridesOfType(C.TRACK_TYPE_VIDEO)
    } else {
        val (group, trackInGroup) = refs.getOrNull(index) ?: return
        builder.setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, trackInGroup))
    }
    player.trackSelectionParameters = builder.build()
}

private fun createPlayer(
    context: android.content.Context,
    hlsUrl: String,
    isReconnecting: () -> Boolean,
    onLoading: (Boolean) -> Unit,
    onTracks: (Tracks, androidx.media3.common.TrackSelectionParameters) -> Unit,
): LivePlayer {
    val exo = ExoPlayer.Builder(context).build()
    val handler = Handler(Looper.getMainLooper())
    // prepare() does nothing unless the player is idle, so stop first: that rebuilds the source
    // and reads the playlist again.
    fun restart() {
        exo.stop()
        exo.seekToDefaultPosition()
        exo.prepare()
    }
    lateinit var retry: Runnable
    retry = Runnable {
        // While the streamer is reconnecting the playlist is stale, and starting over would
        // replay its last seconds. Keep the spinner up and look again once the server says live.
        if (isReconnecting()) handler.postDelayed(retry, RETRY_DELAY_MS) else restart()
    }
    exo.addListener(object : Player.Listener {
        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_READY) handler.removeCallbacks(retry)
            if (playbackState == Player.STATE_ENDED) {
                // The server leaves the playlist open, so a live stream should not end for the
                // player. If it does, start over every few seconds until this screen sees the
                // server say the stream has ended and drops the player.
                handler.removeCallbacks(retry)
                handler.postDelayed(retry, RETRY_DELAY_MS)
            }
            onLoading(
                playbackState == Player.STATE_BUFFERING ||
                    playbackState == Player.STATE_IDLE ||
                    playbackState == Player.STATE_ENDED,
            )
        }

        override fun onPlayerError(error: PlaybackException) {
            Log.w(TAG, "Playback error ${error.errorCodeName}", error)
            if (error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW) {
                // The playlist moved past where we were, for example after the streamer reconnected.
                restart()
            } else {
                // Keep trying until the screen sees the stream has ended and drops this player.
                handler.removeCallbacks(retry)
                handler.postDelayed(retry, RETRY_DELAY_MS)
            }
        }

        override fun onTracksChanged(tracks: Tracks) = onTracks(tracks, exo.trackSelectionParameters)

        override fun onTrackSelectionParametersChanged(parameters: androidx.media3.common.TrackSelectionParameters) =
            onTracks(exo.currentTracks, parameters)
    })
    exo.setMediaItem(
        MediaItem.Builder()
            .setUri(hlsUrl)
            .setLiveConfiguration(MediaItem.LiveConfiguration.Builder().setTargetOffsetMs(LIVE_OFFSET_MS).build())
            .build(),
    )
    exo.playWhenReady = true
    exo.prepare()
    // Releasing the player must also stop a retry that is waiting.
    return LivePlayer(exo) {
        handler.removeCallbacksAndMessages(null)
        exo.release()
    }
}

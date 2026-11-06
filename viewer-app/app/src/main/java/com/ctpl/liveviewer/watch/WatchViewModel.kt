package com.ctpl.liveviewer.watch

import com.ctpl.liveviewer.api.StreamSummary
import com.ctpl.liveviewer.api.ViewerApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

sealed interface WatchState {
    /** The stream being watched; the screen opens with the summary it already has. */
    data class Watching(val stream: StreamSummary) : WatchState
    data object Ended : WatchState
}

class WatchViewModel(
    private val api: ViewerApi,
    private val streamId: String,
    private val viewerId: String,
    initial: StreamSummary,
    private val scope: CoroutineScope,
    private val pollIntervalMs: Long = 5_000,
    private val heartbeatIntervalMs: Long = 12_000,
) {
    private val _state = MutableStateFlow<WatchState>(WatchState.Watching(initial))
    val state: StateFlow<WatchState> = _state

    private val _unreachable = MutableStateFlow(false)
    /** True after two polls in a row failed, so a dead connection is not shown as a live stream. */
    val unreachable: StateFlow<Boolean> = _unreachable

    private var failedPolls = 0
    private var pollJob: Job? = null
    private var heartbeatJob: Job? = null

    fun start() {
        if (pollJob?.isActive == true) return
        pollJob = scope.launch {
            while (true) {
                poll()
                delay(pollIntervalMs)
            }
        }
        heartbeatJob = scope.launch {
            while (true) {
                heartbeat()
                delay(heartbeatIntervalMs)
            }
        }
    }

    fun stop() {
        pollJob?.cancel()
        heartbeatJob?.cancel()
        pollJob = null
        heartbeatJob = null
    }

    private suspend fun poll() {
        try {
            val stream = api.getStream(streamId)
            failedPolls = 0
            _unreachable.value = false
            _state.value = if (stream == null || stream.status == "ended") {
                WatchState.Ended
            } else {
                WatchState.Watching(stream)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // A network error says nothing about the stream, so keep watching, but say so if it lasts.
            failedPolls++
            if (failedPolls >= 2) _unreachable.value = true
        }
    }

    private suspend fun heartbeat() {
        try {
            val count = api.heartbeat(streamId, viewerId) ?: return
            val current = _state.value
            if (current is WatchState.Watching) {
                _state.value = WatchState.Watching(current.stream.copy(viewerCount = count))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Try again next time.
        }
    }
}

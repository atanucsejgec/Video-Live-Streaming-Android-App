package com.ctpl.liveviewer.home

import com.ctpl.liveviewer.api.StreamSummary
import com.ctpl.liveviewer.api.ViewerApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

sealed interface HomeState {
    data object Loading : HomeState
    data object Empty : HomeState
    /** [offline] is set when the latest poll failed; the list shown is the last one that loaded. */
    data class Streams(val streams: List<StreamSummary>, val offline: Boolean = false) : HomeState
    data object Unreachable : HomeState
}

class HomeViewModel(
    private val api: ViewerApi,
    private val scope: CoroutineScope,
    private val pollIntervalMs: Long = 5_000,
) {
    private val _state = MutableStateFlow<HomeState>(HomeState.Loading)
    val state: StateFlow<HomeState> = _state

    private val _autoOpen = MutableStateFlow<String?>(null)
    /** Stream id to open straight away; set only by the first successful load of a launch. */
    val autoOpen: StateFlow<String?> = _autoOpen

    private var firstLoadDone = false
    private var job: Job? = null

    fun autoOpenHandled() {
        _autoOpen.value = null
    }

    fun start() {
        if (job?.isActive == true) return
        job = scope.launch {
            while (true) {
                poll()
                delay(pollIntervalMs)
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
    }

    private suspend fun poll() {
        try {
            val streams = api.listStreams()
            if (!firstLoadDone) {
                firstLoadDone = true
                if (streams.size == 1) _autoOpen.value = streams[0].id
            }
            _state.value = if (streams.isEmpty()) HomeState.Empty else HomeState.Streams(streams)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // A list stays on screen, marked offline. With nothing to show, "no streams" would be
            // a claim we can no longer make, so it becomes unreachable.
            val current = _state.value
            _state.value = if (current is HomeState.Streams) current.copy(offline = true) else HomeState.Unreachable
        }
    }
}

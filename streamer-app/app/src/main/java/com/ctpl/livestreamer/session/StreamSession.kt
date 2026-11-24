package com.ctpl.livestreamer.session

import com.ctpl.livestreamer.api.ApiException
import com.ctpl.livestreamer.api.CreatedStream
import com.ctpl.livestreamer.api.StreamOrientation
import com.ctpl.livestreamer.api.StreamerApi
import com.ctpl.livestreamer.stream.BroadcastListener
import com.ctpl.livestreamer.stream.Broadcaster
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Drives one broadcast: creates the stream, starts the broadcaster, tracks
 * reconnects and polls the server. Free of Android classes; all mutation
 * happens on [scope] (expected to be single-threaded, e.g. Main).
 */
class StreamSession(
    private val api: StreamerApi,
    private val broadcaster: Broadcaster,
    private val scope: CoroutineScope,
    private val clock: () -> Long,
) {
    companion object {
        const val POLL_INTERVAL_MS = 5_000L
        const val RETRY_INTERVAL_MS = 3_000L
        const val GRACE_PERIOD_MS = 60_000L

        /** How often the final end call is tried before leaving it to the server's own timeout. */
        const val END_CALL_ATTEMPTS = 3
        const val END_CALL_RETRY_MS = 2_000L
    }

    private val _state = MutableStateFlow<SessionState>(SessionState.Idle)
    val state: StateFlow<SessionState> = _state.asStateFlow()

    private var stream: CreatedStream? = null
    private var startedAt: Long? = null
    private var muted = false
    private var startJob: Job? = null
    private var pollJob: Job? = null
    private var reconnectJob: Job? = null
    private var endCallJob: Job? = null

    private val listener = object : BroadcastListener {
        override fun onConnected() { scope.launch { handleConnected() } }
        override fun onDisconnected() { scope.launch { handleDisconnected() } }
        override fun onCameraLost() { scope.launch { handleCameraLost() } }
    }

    fun goLive(name: String, title: String, orientation: StreamOrientation) {
        if (_state.value != SessionState.Idle) return
        _state.value = SessionState.Connecting
        stream = null
        startedAt = null
        muted = false
        startJob = scope.launch {
            val created = try {
                api.createStream(name, title, orientation)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.value = SessionState.Ended(EndReason.COULD_NOT_START)
                return@launch
            }
            stream = created
            broadcaster.listener = listener
            try {
                broadcaster.start(created.rtmpUrl, orientation)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                end(EndReason.COULD_NOT_START)
            }
        }
    }

    /** The platform refused the start before any stream existed, for example a missing permission. */
    fun failToStart() {
        if (_state.value == SessionState.Idle) _state.value = SessionState.Ended(EndReason.COULD_NOT_START)
    }

    /** Suspends until the final end call to the server, if one was made, has finished. */
    suspend fun awaitEndCall() {
        endCallJob?.join()
    }

    fun endStream() = end(EndReason.BY_USER)

    fun toggleMute() {
        val current = _state.value as? SessionState.OnAir ?: return
        muted = !muted
        broadcaster.setMuted(muted)
        _state.value = current.withMuted(muted)
    }

    fun reset() {
        if (_state.value is SessionState.Ended) _state.value = SessionState.Idle
    }

    private fun cancelJobs() {
        startJob?.cancel(); pollJob?.cancel(); reconnectJob?.cancel()
        startJob = null; pollJob = null; reconnectJob = null
    }

    private fun viewers(s: SessionState) = (s as? SessionState.OnAir)?.viewerCount ?: 0

    private fun handleConnected() {
        val current = _state.value
        if (!current.isRunning) return
        reconnectJob?.cancel()
        reconnectJob = null
        val start = startedAt ?: clock().also { startedAt = it }
        _state.value = SessionState.Live(start, viewers(current), muted)
        if (pollJob == null) pollJob = scope.launch { pollLoop() }
    }

    private fun handleDisconnected() {
        val current = _state.value
        if (!current.isRunning || reconnectJob != null) return
        val start = startedAt
        if (start != null) _state.value = SessionState.Reconnecting(start, viewers(current), muted)
        val url = stream?.rtmpUrl ?: return
        reconnectJob = scope.launch {
            var waited = 0L
            while (isActive) {
                delay(RETRY_INTERVAL_MS)
                waited += RETRY_INTERVAL_MS
                if (waited >= GRACE_PERIOD_MS) {
                    end(if (startedAt != null) EndReason.CONNECTION_LOST else EndReason.COULD_NOT_START)
                    return@launch
                }
                broadcaster.retry(url)
            }
        }
    }

    private fun handleCameraLost() {
        end(if (startedAt != null) EndReason.CAMERA_LOST else EndReason.COULD_NOT_START)
    }

    private suspend fun pollLoop() {
        val id = stream?.id ?: return
        while (true) {
            delay(POLL_INTERVAL_MS)
            val status = try {
                api.getStream(id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                continue // API outage must not interrupt video
            }
            if (status == null || status.status == "ended") return serverEnded()
            val current = _state.value as? SessionState.OnAir ?: return
            _state.value = current.withViewerCount(status.viewerCount)
        }
    }

    /** The server already knows, so there is nothing to tell it. */
    private fun serverEnded() = end(EndReason.CONNECTION_LOST, notifyServer = false)

    /** The one way out of a running session, whoever asked for it. Does nothing once ended. */
    private fun end(reason: EndReason, notifyServer: Boolean = true) {
        if (!_state.value.isRunning) return
        val created = stream
        cancelJobs()
        broadcaster.stop()
        broadcaster.listener = null
        _state.value = SessionState.Ended(reason)
        if (notifyServer && created != null) sendEndCall(created)
    }

    /**
     * Tells the server the stream is over, so viewers see it end at once instead of a
     * reconnecting notice until the server's grace period runs out. Tried again on a network
     * or server error, because the reason for ending is often a network that is just coming back.
     */
    private fun sendEndCall(created: CreatedStream) {
        endCallJob = scope.launch {
            repeat(END_CALL_ATTEMPTS) { attempt ->
                if (attempt > 0) delay(END_CALL_RETRY_MS)
                try {
                    api.endStream(created.id, created.manageToken)
                    return@launch
                } catch (e: CancellationException) {
                    throw e
                } catch (e: ApiException) {
                    // Refused: the stream is already gone or the token is wrong. Asking again can't help.
                    if (e.status in 400..499) return@launch
                } catch (e: Exception) {
                    // Try again.
                }
            }
        }
    }
}

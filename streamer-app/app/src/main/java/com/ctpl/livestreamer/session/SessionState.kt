package com.ctpl.livestreamer.session

sealed interface SessionState {
    data object Idle : SessionState
    data object Connecting : SessionState

    /** A stream that has reached the server at least once: sending now, or trying to get back. */
    sealed interface OnAir : SessionState {
        val startedAtMillis: Long
        val viewerCount: Int
        val muted: Boolean
    }

    data class Live(
        override val startedAtMillis: Long,
        override val viewerCount: Int,
        override val muted: Boolean,
    ) : OnAir

    data class Reconnecting(
        override val startedAtMillis: Long,
        override val viewerCount: Int,
        override val muted: Boolean,
    ) : OnAir

    data class Ended(val reason: EndReason) : SessionState
}

enum class EndReason { BY_USER, CONNECTION_LOST, COULD_NOT_START, CAMERA_LOST }

/** True from Go Live until the stream ends, whether or not it has connected yet. */
val SessionState.isRunning: Boolean
    get() = this is SessionState.Connecting || this is SessionState.OnAir

fun SessionState.OnAir.withViewerCount(count: Int): SessionState.OnAir = when (this) {
    is SessionState.Live -> copy(viewerCount = count)
    is SessionState.Reconnecting -> copy(viewerCount = count)
}

fun SessionState.OnAir.withMuted(muted: Boolean): SessionState.OnAir = when (this) {
    is SessionState.Live -> copy(muted = muted)
    is SessionState.Reconnecting -> copy(muted = muted)
}

package com.ctpl.livestreamer.session

sealed interface SessionState {
    data object Idle : SessionState
    data object Connecting : SessionState
    data class Live(val startedAtMillis: Long, val viewerCount: Int, val muted: Boolean) : SessionState
    data class Reconnecting(val startedAtMillis: Long, val viewerCount: Int, val muted: Boolean) : SessionState
    data class Ended(val reason: EndReason) : SessionState
}

enum class EndReason { BY_USER, CONNECTION_LOST, COULD_NOT_START, CAMERA_LOST }

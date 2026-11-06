package com.ctpl.livestreamer.stream

import com.ctpl.livestreamer.api.StreamOrientation

interface BroadcastListener {
    fun onConnected()
    fun onDisconnected()

    /** The camera failed and is not coming back, so this broadcast can't continue. */
    fun onCameraLost()
}

interface Broadcaster {
    fun start(rtmpUrl: String, orientation: StreamOrientation)
    fun retry(rtmpUrl: String)
    fun stop()
    fun setMuted(muted: Boolean)
    fun switchCamera()
    var listener: BroadcastListener?
}

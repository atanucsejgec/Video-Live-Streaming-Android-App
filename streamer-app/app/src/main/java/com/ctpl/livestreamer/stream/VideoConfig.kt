package com.ctpl.livestreamer.stream

object VideoConfig {
    const val WIDTH = 1280
    const val HEIGHT = 720
    const val VIDEO_BITRATE = 2_500_000
    const val MIN_VIDEO_BITRATE = 800_000
    const val FPS = 30
    const val KEYFRAME_SECONDS = 2
    const val AUDIO_BITRATE = 128_000
    const val AUDIO_SAMPLE_RATE = 44_100
    const val AUDIO_STEREO = true

    /** Video bitrate to use when the connection carries [totalBitrate] of video and audio. */
    fun videoBitrateFor(totalBitrate: Int): Int =
        maxOf(totalBitrate - AUDIO_BITRATE, MIN_VIDEO_BITRATE)
}

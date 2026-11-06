package com.ctpl.livestreamer

import com.ctpl.livestreamer.stream.VideoConfig
import org.junit.Assert.assertEquals
import org.junit.Test

class VideoConfigTest {
    @Test fun videoBitrateFor_leavesRoomForAudio() {
        assertEquals(
            VideoConfig.VIDEO_BITRATE,
            VideoConfig.videoBitrateFor(VideoConfig.VIDEO_BITRATE + VideoConfig.AUDIO_BITRATE),
        )
    }

    @Test fun videoBitrateFor_neverGoesBelow800Kbps() {
        assertEquals(800_000, VideoConfig.videoBitrateFor(500_000))
        assertEquals(800_000, VideoConfig.videoBitrateFor(800_000 + VideoConfig.AUDIO_BITRATE))
        assertEquals(800_001, VideoConfig.videoBitrateFor(800_001 + VideoConfig.AUDIO_BITRATE))
    }
}

package com.ctpl.liveviewer

import com.ctpl.liveviewer.watch.QualityOption
import com.ctpl.liveviewer.watch.VideoTrack
import com.ctpl.liveviewer.watch.qualityOptions
import org.junit.Assert.assertEquals
import org.junit.Test

class QualityOptionsTest {
    private val landscape = listOf(
        VideoTrack(0, 640, 360), VideoTrack(1, 1280, 720), VideoTrack(2, 854, 480),
    )

    @Test fun autoFirst_thenHighestToLowest() {
        assertEquals(
            listOf(
                QualityOption("Auto", null), QualityOption("720p", 1),
                QualityOption("480p", 2), QualityOption("360p", 0),
            ),
            qualityOptions(landscape),
        )
    }

    @Test fun portraitLabelsUseShortSide() {
        val labels = qualityOptions(listOf(VideoTrack(0, 720, 1280), VideoTrack(1, 360, 640))).map { it.label }
        assertEquals(listOf("Auto", "720p", "360p"), labels)
    }

    @Test fun onlyOffersWhatTheStreamHas() {
        assertEquals(
            listOf(QualityOption("Auto", null), QualityOption("360p", 0)),
            qualityOptions(listOf(VideoTrack(0, 640, 360))),
        )
    }

    @Test fun newRungAppearsWithoutCodeChange() {
        val labels = qualityOptions(landscape + VideoTrack(3, 1920, 1080)).map { it.label }
        assertEquals(listOf("Auto", "1080p", "720p", "480p", "360p"), labels)
    }
}

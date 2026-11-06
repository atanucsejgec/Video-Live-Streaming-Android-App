package com.ctpl.liveviewer.watch

data class VideoTrack(val index: Int, val width: Int, val height: Int)

/** A null trackIndex means Auto. */
data class QualityOption(val label: String, val trackIndex: Int?)

/** Auto first, then the stream's own tracks from highest to lowest, labelled by their short side. */
fun qualityOptions(tracks: List<VideoTrack>): List<QualityOption> {
    val rungs = tracks
        .map { it to minOf(it.width, it.height) }
        .sortedByDescending { it.second }
        .distinctBy { it.second }
        .map { (track, shortSide) -> QualityOption("${shortSide}p", track.index) }
    return listOf(QualityOption("Auto", null)) + rungs
}

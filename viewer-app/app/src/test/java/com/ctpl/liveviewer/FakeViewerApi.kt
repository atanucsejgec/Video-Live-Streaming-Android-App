package com.ctpl.liveviewer

import com.ctpl.liveviewer.api.StreamSummary
import com.ctpl.liveviewer.api.ViewerApi
import java.io.IOException

fun summary(id: String, status: String = "live", viewers: Int = 0) =
    StreamSummary(id, "name", "title", status, viewers, "http://h/$id/index.m3u8")

class FakeViewerApi : ViewerApi("http://unused", okhttp3.OkHttpClient()) {
    var streams: () -> List<StreamSummary> = { emptyList() }
    var stream: () -> StreamSummary? = { null }
    var beat: () -> Int? = { 0 }
    var listCalls = 0
    var getCalls = 0
    val heartbeats = mutableListOf<Pair<String, String>>()

    override suspend fun listStreams(): List<StreamSummary> { listCalls++; return streams() }
    override suspend fun getStream(id: String): StreamSummary? { getCalls++; return stream() }
    override suspend fun heartbeat(id: String, viewerId: String): Int? {
        heartbeats += id to viewerId
        return beat()
    }
}

val offline: () -> Nothing = { throw IOException("offline") }

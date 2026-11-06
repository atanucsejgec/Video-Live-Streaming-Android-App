package com.ctpl.liveviewer.api

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

/** Only `id` and `hlsUrl` are required; the rest default so a server change cannot break polling. */
@Serializable
data class StreamSummary(
    val id: String,
    val name: String = "",
    val title: String = "",
    /** One of starting, live, reconnecting, ended. */
    val status: String = "live",
    @SerialName("viewer_count") val viewerCount: Int = 0,
    @SerialName("hls_url") val hlsUrl: String,
)

class ApiException(val status: Int, message: String) : Exception(message)

@Serializable
private data class StreamList(val streams: List<StreamSummary> = emptyList())

@Serializable
private data class HeartbeatRequest(@SerialName("viewer_id") val viewerId: String)

@Serializable
private data class HeartbeatResponse(@SerialName("viewer_count") val viewerCount: Int = 0)

/** Open so that screen logic tests can substitute a fake. */
open class ViewerApi(baseUrl: String, private val client: OkHttpClient) {
    private val base = baseUrl.trimEnd('/')
    private val json = Json { ignoreUnknownKeys = true }
    private val jsonType = "application/json".toMediaType()

    open suspend fun listStreams(): List<StreamSummary> {
        val request = Request.Builder().url("$base/v1/streams").get().build()
        return call(request) { response ->
            if (response.code != 200) throw failure(response)
            json.decodeFromString(StreamList.serializer(), response.body!!.string()).streams
        }
    }

    /** Returns null when the stream does not exist (404). */
    open suspend fun getStream(id: String): StreamSummary? {
        val request = Request.Builder().url("$base/v1/streams/$id").get().build()
        return call(request) { response ->
            when (response.code) {
                200 -> json.decodeFromString(StreamSummary.serializer(), response.body!!.string())
                404 -> null
                else -> throw failure(response)
            }
        }
    }

    /** Returns the viewer count, or null when the stream is gone (404) or ended (410). */
    open suspend fun heartbeat(id: String, viewerId: String): Int? {
        val body = json.encodeToString(HeartbeatRequest.serializer(), HeartbeatRequest(viewerId))
        val request = Request.Builder()
            .url("$base/v1/streams/$id/heartbeat")
            .post(body.toRequestBody(jsonType))
            .build()
        return call(request) { response ->
            when (response.code) {
                200 -> json.decodeFromString(HeartbeatResponse.serializer(), response.body!!.string()).viewerCount
                404, 410 -> null
                else -> throw failure(response)
            }
        }
    }

    private suspend fun <T> call(request: Request, handle: (Response) -> T): T =
        withContext(Dispatchers.IO) {
            client.newCall(request).execute().use(handle)
        }

    private fun failure(response: Response) = ApiException(response.code, "HTTP ${response.code}")
}

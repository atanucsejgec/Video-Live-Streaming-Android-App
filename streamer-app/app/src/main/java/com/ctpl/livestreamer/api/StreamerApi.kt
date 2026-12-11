package com.ctpl.livestreamer.api

import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import kotlin.coroutines.resumeWithException

enum class StreamOrientation(val wire: String) {
    PORTRAIT("portrait"),
    LANDSCAPE("landscape"),
}

@Serializable
data class CreatedStream(
    val id: String,
    @SerialName("manage_token") val manageToken: String,
    @SerialName("rtmp_url") val rtmpUrl: String,
    @SerialName("hls_url") val hlsUrl: String,
)

@Serializable
data class StreamStatus(
    val id: String,
    val name: String,
    val title: String,
    val orientation: String,
    /** One of starting, live, reconnecting, ended. */
    val status: String,
    @SerialName("viewer_count") val viewerCount: Int,
    @SerialName("started_at_unix") val startedAtUnix: Long? = null,
    @SerialName("hls_url") val hlsUrl: String,
)

class ApiException(val status: Int, message: String) : Exception(message)

@Serializable
private data class CreateRequest(val name: String, val title: String, val orientation: String)

@Serializable
private data class ErrorBody(val error: String? = null)

/** Open so that session tests can substitute a fake. */
open class StreamerApi(baseUrl: String, private val client: OkHttpClient) {
    private val base = baseUrl.trimEnd('/')
    private val json = Json { ignoreUnknownKeys = true }
    private val jsonType = "application/json".toMediaType()

    open suspend fun createStream(name: String, title: String, orientation: StreamOrientation): CreatedStream {
        val body = json.encodeToString(CreateRequest.serializer(), CreateRequest(name, title, orientation.wire))
        val request = Request.Builder()
            .url("$base/v1/streams")
            .post(body.toRequestBody(jsonType))
            .build()
        return call(request) { response ->
            if (response.code != 201) throw failure(response)
            json.decodeFromString(CreatedStream.serializer(), response.body!!.string())
        }
    }

    /** Returns null when the stream does not exist (404). */
    open suspend fun getStream(id: String): StreamStatus? {
        val request = Request.Builder().url("$base/v1/streams/$id").get().build()
        return call(request) { response ->
            when (response.code) {
                200 -> json.decodeFromString(StreamStatus.serializer(), response.body!!.string())
                404 -> null
                else -> throw failure(response)
            }
        }
    }

    open suspend fun endStream(id: String, token: String) {
        val request = Request.Builder()
            .url("$base/v1/streams/$id/end")
            .header("Authorization", "Bearer $token")
            .post(ByteArray(0).toRequestBody(null))
            .build()
        call(request) { response ->
            if (response.code != 204) throw failure(response)
        }
    }

    private suspend fun <T> call(request: Request, handle: (Response) -> T): T =
        suspendCancellableCoroutine { continuation ->
            val call = client.newCall(request)
            // A blocking execute() would keep a cancelled caller waiting for the server's reply.
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    continuation.resumeWithException(e)
                }

                override fun onResponse(call: Call, response: Response) {
                    continuation.resumeWith(runCatching { response.use(handle) })
                }
            })
        }

    private fun failure(response: Response): ApiException {
        val text = runCatching { response.body!!.string() }.getOrDefault("")
        val detail = runCatching { json.decodeFromString(ErrorBody.serializer(), text).error }.getOrNull()
        return ApiException(response.code, detail ?: "HTTP ${response.code}")
    }
}

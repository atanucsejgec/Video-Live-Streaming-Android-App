package com.ctpl.livestreamer

import com.ctpl.livestreamer.api.ApiException
import com.ctpl.livestreamer.api.StreamOrientation
import com.ctpl.livestreamer.api.StreamerApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.TimeUnit

class StreamerApiTest {
    private lateinit var server: MockWebServer
    private lateinit var api: StreamerApi

    @Before fun setUp() {
        server = MockWebServer().also { it.start() }
        api = StreamerApi(server.url("/").toString().trimEnd('/'), OkHttpClient())
    }

    @After fun tearDown() = server.shutdown()

    @Test fun createStream_sendsFieldsAndParsesResponse() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(201).setBody(
                """{"id":"abc","manage_token":"tok","rtmp_url":"rtmp://h/live/abc?t=1","hls_url":"http://h/abc/index.m3u8","extra":1}""",
            ),
        )
        val created = api.createStream("Ann", "My title", StreamOrientation.LANDSCAPE)
        assertEquals("abc", created.id)
        assertEquals("tok", created.manageToken)
        assertEquals("rtmp://h/live/abc?t=1", created.rtmpUrl)
        assertEquals("http://h/abc/index.m3u8", created.hlsUrl)

        val req = server.takeRequest()
        assertEquals("POST", req.method)
        assertEquals("/v1/streams", req.path)
        val body = Json.parseToJsonElement(req.body.readUtf8()).jsonObject
        assertEquals("Ann", body["name"]!!.jsonPrimitive.content)
        assertEquals("My title", body["title"]!!.jsonPrimitive.content)
        assertEquals("landscape", body["orientation"]!!.jsonPrimitive.content)
    }

    @Test fun createStream_serverError_throwsApiException() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(400).setBody("""{"error":"name required"}"""))
        val e = runCatching { api.createStream("", "t", StreamOrientation.PORTRAIT) }.exceptionOrNull()
        assertTrue(e is ApiException)
        assertEquals(400, (e as ApiException).status)
        assertTrue(e.message!!.contains("name required"))
    }

    @Test fun getStream_parsesStatus() = runBlocking {
        server.enqueue(
            MockResponse().setBody(
                """{"id":"abc","name":"Ann","title":"T","orientation":"portrait","status":"live","viewer_count":7,"started_at_unix":100,"hls_url":"u"}""",
            ),
        )
        val s = api.getStream("abc")
        assertNotNull(s)
        assertEquals("live", s!!.status)
        assertEquals(7, s.viewerCount)
        assertEquals("/v1/streams/abc", server.takeRequest().path)
    }

    @Test fun getStream_404_returnsNull() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(404))
        assertNull(api.getStream("nope"))
    }

    @Test fun cancelledRequest_releasesTheCallerAtOnce() = runBlocking {
        server.enqueue(MockResponse().setHeadersDelay(2, TimeUnit.SECONDS).setBody("{}"))
        val job = launch(Dispatchers.Default) { api.getStream("abc") }
        server.takeRequest()
        withTimeout(1_000) { job.cancelAndJoin() }
    }

    @Test fun endStream_sendsBearerToken() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(204))
        api.endStream("abc", "tok")
        val req = server.takeRequest()
        assertEquals("POST", req.method)
        assertEquals("/v1/streams/abc/end", req.path)
        assertEquals("Bearer tok", req.getHeader("Authorization"))
    }

    @Test fun endStream_forbidden_throwsApiException() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(403))
        val e = runCatching { api.endStream("abc", "bad") }.exceptionOrNull()
        assertEquals(403, (e as ApiException).status)
    }
}

package com.ctpl.liveviewer

import com.ctpl.liveviewer.api.ViewerApi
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
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import java.util.concurrent.TimeUnit

class ViewerApiTest {
    private lateinit var server: MockWebServer
    private lateinit var api: ViewerApi

    @Before fun setUp() {
        server = MockWebServer().also { it.start() }
        api = ViewerApi(server.url("/").toString().trimEnd('/'), OkHttpClient())
    }

    @After fun tearDown() = server.shutdown()

    @Test fun listStreams_parsesAndIgnoresUnknownKeys() = runBlocking {
        server.enqueue(
            MockResponse().setBody(
                """{"streams":[
                  {"id":"a","name":"Ann","title":"T1","orientation":"portrait","status":"live","viewer_count":3,"started_at_unix":null,"hls_url":"http://h/a/index.m3u8","future":true},
                  {"id":"b","hls_url":"http://h/b/index.m3u8"}]}""",
            ),
        )
        val streams = api.listStreams()
        assertEquals(2, streams.size)
        assertEquals("Ann", streams[0].name)
        assertEquals(3, streams[0].viewerCount)
        assertEquals("http://h/a/index.m3u8", streams[0].hlsUrl)
        assertEquals("b", streams[1].id)
        assertEquals("/v1/streams", server.takeRequest().path)
    }

    @Test fun getStream_404_isNull() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(404))
        assertNull(api.getStream("x"))
    }

    @Test fun getStream_parses() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"id":"x","name":"n","title":"t","status":"reconnecting","viewer_count":2,"hls_url":"u"}"""))
        assertEquals("reconnecting", api.getStream("x")!!.status)
        assertEquals("/v1/streams/x", server.takeRequest().path)
    }

    @Test fun heartbeat_sendsViewerIdAndReturnsCount() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"viewer_count":7}"""))
        assertEquals(7, api.heartbeat("x", "v1"))
        val req = server.takeRequest()
        assertEquals("POST", req.method)
        assertEquals("/v1/streams/x/heartbeat", req.path)
        assertEquals("v1", Json.parseToJsonElement(req.body.readUtf8()).jsonObject["viewer_id"]!!.jsonPrimitive.content)
    }

    @Test fun heartbeat_410_isNull() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(410))
        assertNull(api.heartbeat("x", "v1"))
    }

    @Test fun heartbeat_404_isNull() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(404))
        assertNull(api.heartbeat("x", "v1"))
    }

    @Test fun cancelledRequest_releasesTheCallerAtOnce() = runBlocking {
        server.enqueue(MockResponse().setHeadersDelay(2, TimeUnit.SECONDS).setBody("{}"))
        val job = launch(Dispatchers.Default) { api.getStream("x") }
        server.takeRequest()
        withTimeout(1_000) { job.cancelAndJoin() }
    }
}

package com.ctpl.livestreamer

import com.ctpl.livestreamer.api.ApiException
import com.ctpl.livestreamer.api.CreatedStream
import com.ctpl.livestreamer.api.StreamOrientation
import com.ctpl.livestreamer.api.StreamStatus
import com.ctpl.livestreamer.api.StreamerApi
import com.ctpl.livestreamer.session.EndReason
import com.ctpl.livestreamer.session.SessionState
import com.ctpl.livestreamer.session.StreamSession
import com.ctpl.livestreamer.stream.BroadcastListener
import com.ctpl.livestreamer.stream.Broadcaster
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class FakeBroadcaster : Broadcaster {
    override var listener: BroadcastListener? = null
    var startedUrl: String? = null
    var startedOrientation: StreamOrientation? = null
    var retries = 0
    var stops = 0
    var muted: Boolean? = null
    var startFails = false
    override fun start(rtmpUrl: String, orientation: StreamOrientation) {
        if (startFails) throw IllegalStateException("no camera")
        startedUrl = rtmpUrl; startedOrientation = orientation
    }
    override fun retry(rtmpUrl: String) { retries++ }
    override fun stop() { stops++ }
    override fun setMuted(muted: Boolean) { this.muted = muted }
    override fun switchCamera() {}
    fun connect() = listener!!.onConnected()
    fun disconnect() = listener!!.onDisconnected()
    fun cameraLost() = listener!!.onCameraLost()
}

class FakeApi : StreamerApi("http://unused", OkHttpClient()) {
    var createCalls = 0
    var createFails = false
    var getCalls = 0
    var getFails = false
    var viewers = 0
    var status: String? = "live"   // null => 404
    var endCalls = 0
    /** Every end call fails. */
    var endFails = false
    /** The first N end calls fail. */
    var endFailTimes = 0
    var endFailure: Exception = ApiException(500, "down")
    val endedIds = mutableListOf<String>()
    var endedWithToken: String? = null
    var endDelayMillis = 0L

    override suspend fun createStream(name: String, title: String, orientation: StreamOrientation): CreatedStream {
        createCalls++
        if (createFails) throw ApiException(500, "boom")
        val n = createCalls
        return CreatedStream("id$n", "tok$n", "rtmp://h/live/id$n?t=x", "http://h/id$n/index.m3u8")
    }

    override suspend fun getStream(id: String): StreamStatus? {
        getCalls++
        if (getFails) throw ApiException(500, "down")
        val s = status ?: return null
        return StreamStatus(id, "n", "t", "portrait", s, viewers, 0, "u")
    }

    override suspend fun endStream(id: String, token: String) {
        delay(endDelayMillis)
        endCalls++
        endedIds += id
        endedWithToken = token
        if (endFails || endCalls <= endFailTimes) throw endFailure
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class StreamSessionTest {
    private class Rig(scope: TestScope) {
        val api = FakeApi()
        val bc = FakeBroadcaster()
        val session = StreamSession(api, bc, scope.backgroundScope) { scope.currentTime }
    }

    private suspend fun TestScope.liveRig(): Rig {
        val r = Rig(this)
        r.session.goLive("n", "t", StreamOrientation.PORTRAIT)
        runCurrent()
        r.bc.connect()
        runCurrent()
        return r
    }

    @Test fun goLive_connected_becomesLive() = runTest {
        val r = Rig(this)
        r.session.goLive("n", "t", StreamOrientation.LANDSCAPE)
        runCurrent()
        assertEquals(SessionState.Connecting, r.session.state.value)
        assertEquals("rtmp://h/live/id1?t=x", r.bc.startedUrl)
        assertEquals(StreamOrientation.LANDSCAPE, r.bc.startedOrientation)
        advanceTimeBy(1000)
        r.bc.connect()
        runCurrent()
        assertEquals(SessionState.Live(1000, 0, false), r.session.state.value)
    }

    @Test fun goLive_apiFails_endsWithCouldNotStart() = runTest {
        val r = Rig(this)
        r.api.createFails = true
        r.session.goLive("n", "t", StreamOrientation.PORTRAIT)
        runCurrent()
        assertEquals(SessionState.Ended(EndReason.COULD_NOT_START), r.session.state.value)
        assertEquals(null, r.bc.startedUrl)
    }

    @Test fun goLive_twice_createsOneStream() = runTest {
        val r = Rig(this)
        r.session.goLive("n", "t", StreamOrientation.PORTRAIT)
        r.session.goLive("n", "t", StreamOrientation.PORTRAIT)
        runCurrent()
        r.session.goLive("n", "t", StreamOrientation.PORTRAIT)
        runCurrent()
        assertEquals(1, r.api.createCalls)
    }

    @Test fun disconnect_becomesReconnecting_andRetriesEvery3Seconds() = runTest {
        val r = liveRig()
        r.bc.disconnect()
        runCurrent()
        assertTrue(r.session.state.value is SessionState.Reconnecting)
        assertEquals(0, r.bc.retries)
        advanceTimeBy(3001)
        assertEquals(1, r.bc.retries)
        advanceTimeBy(3000)
        assertEquals(2, r.bc.retries)
    }

    @Test fun reconnectWithin60s_returnsToLive_keepingStartTime() = runTest {
        val r = liveRig()
        val start = (r.session.state.value as SessionState.Live).startedAtMillis
        advanceTimeBy(10_000)
        r.bc.disconnect()
        advanceTimeBy(30_000)
        assertTrue(r.session.state.value is SessionState.Reconnecting)
        r.bc.connect()
        runCurrent()
        val s = r.session.state.value as SessionState.Live
        assertEquals(start, s.startedAtMillis)
        val retries = r.bc.retries
        advanceTimeBy(20_000)
        assertEquals(retries, r.bc.retries)
    }

    @Test fun disconnectOver60s_endsWithConnectionLost_andStopsBroadcaster() = runTest {
        val r = liveRig()
        r.bc.disconnect()
        advanceTimeBy(59_000)
        assertTrue(r.session.state.value is SessionState.Reconnecting)
        advanceTimeBy(2_000)
        runCurrent()
        assertEquals(SessionState.Ended(EndReason.CONNECTION_LOST), r.session.state.value)
        assertEquals(1, r.bc.stops)
        assertEquals(1, r.api.endCalls)
    }

    @Test fun apiSaysEnded_endsWithConnectionLost() = runTest {
        val r = liveRig()
        r.api.status = "ended"
        advanceTimeBy(5_001)
        assertEquals(SessionState.Ended(EndReason.CONNECTION_LOST), r.session.state.value)
        assertEquals(1, r.bc.stops)
    }

    @Test fun api404_endsWithConnectionLost() = runTest {
        val r = liveRig()
        r.api.status = null
        advanceTimeBy(5_001)
        assertEquals(SessionState.Ended(EndReason.CONNECTION_LOST), r.session.state.value)
    }

    @Test fun live_pollsViewerCountEvery5Seconds() = runTest {
        val r = liveRig()
        assertEquals(0, r.api.getCalls)
        r.api.viewers = 4
        advanceTimeBy(5_001)
        assertEquals(1, r.api.getCalls)
        assertEquals(4, (r.session.state.value as SessionState.Live).viewerCount)
        r.api.viewers = 9
        advanceTimeBy(5_000)
        assertEquals(2, r.api.getCalls)
        assertEquals(9, (r.session.state.value as SessionState.Live).viewerCount)
    }

    @Test fun pollFailure_keepsStreaming() = runTest {
        val r = liveRig()
        r.api.getFails = true
        advanceTimeBy(16_000)
        assertTrue(r.api.getCalls >= 3)
        assertTrue(r.session.state.value is SessionState.Live)
        assertEquals(0, r.bc.stops)
    }

    @Test fun endStream_stopsBroadcasterEvenIfApiCallFails() = runTest {
        val r = liveRig()
        r.api.endFails = true
        r.session.endStream()
        runCurrent()
        assertEquals(SessionState.Ended(EndReason.BY_USER), r.session.state.value)
        assertEquals(1, r.bc.stops)
        assertEquals("tok1", r.api.endedWithToken)
        val polls = r.api.getCalls
        advanceTimeBy(20_000)
        assertEquals(polls, r.api.getCalls)
    }

    @Test fun toggleMute_flipsAndKeepsAcrossPoll() = runTest {
        val r = liveRig()
        r.session.toggleMute()
        assertEquals(true, r.bc.muted)
        advanceTimeBy(5_001)
        assertEquals(true, (r.session.state.value as SessionState.Live).muted)
    }

    @Test fun reset_endedToIdle() = runTest {
        val r = liveRig()
        r.session.endStream()
        runCurrent()
        r.session.reset()
        assertEquals(SessionState.Idle, r.session.state.value)
        r.session.goLive("n", "t", StreamOrientation.PORTRAIT)
        runCurrent()
        assertEquals(2, r.api.createCalls)
    }

    @Test fun failToStart_fromIdle_endsWithCouldNotStart_withoutCreatingStream() = runTest {
        val r = Rig(this)
        r.session.failToStart()
        runCurrent()
        assertEquals(SessionState.Ended(EndReason.COULD_NOT_START), r.session.state.value)
        assertEquals(0, r.api.createCalls)
        r.session.reset()
        assertEquals(SessionState.Idle, r.session.state.value)
    }

    @Test fun failToStart_whileRunning_isIgnored() = runTest {
        val r = liveRig()
        val before = r.session.state.value
        r.session.failToStart()
        assertEquals(before, r.session.state.value)
    }

    @Test fun broadcasterStartThrows_endsWithCouldNotStart_andClosesServerStream() = runTest {
        val r = Rig(this)
        r.bc.startFails = true
        r.session.goLive("n", "t", StreamOrientation.PORTRAIT)
        runCurrent()
        assertEquals(SessionState.Ended(EndReason.COULD_NOT_START), r.session.state.value)
        assertEquals(1, r.bc.stops)
        assertEquals("tok1", r.api.endedWithToken)
    }

    @Test fun awaitEndCall_returnsOnlyAfterFinalCallFinished() = runTest {
        val r = liveRig()
        r.api.endDelayMillis = 2_000
        r.session.endStream()
        var finished = false
        val waiter = launch { r.session.awaitEndCall(); finished = true }
        advanceTimeBy(1_000)
        assertFalse(finished)
        assertEquals(0, r.api.endCalls)
        advanceTimeBy(1_001)
        runCurrent()
        assertTrue(finished)
        assertEquals(1, r.api.endCalls)
        waiter.join()
    }

    @Test fun endCall_failsOnce_isSentAgainAfter2Seconds() = runTest {
        val r = liveRig()
        r.api.endFailTimes = 1
        r.session.endStream()
        runCurrent()
        assertEquals(1, r.api.endCalls)
        advanceTimeBy(1_999)
        assertEquals(1, r.api.endCalls)
        advanceTimeBy(2)
        assertEquals(2, r.api.endCalls)
        advanceTimeBy(60_000)
        assertEquals(2, r.api.endCalls)
    }

    @Test fun endCall_keepsFailing_stopsAfter3Tries() = runTest {
        val r = liveRig()
        r.api.endFails = true
        r.session.endStream()
        advanceTimeBy(60_000)
        assertEquals(3, r.api.endCalls)
    }

    @Test fun endCall_noNetwork_isRetried() = runTest {
        val r = liveRig()
        r.api.endFails = true
        r.api.endFailure = IOException("offline")
        r.session.endStream()
        advanceTimeBy(60_000)
        assertEquals(3, r.api.endCalls)
    }

    @Test fun endCall_refused_isNotRetried() = runTest {
        val r = liveRig()
        r.api.endFails = true
        r.api.endFailure = ApiException(403, "no")
        r.session.endStream()
        advanceTimeBy(60_000)
        assertEquals(1, r.api.endCalls)
    }

    @Test fun awaitEndCall_waitsThroughRetries() = runTest {
        val r = liveRig()
        r.api.endFailTimes = 1
        r.session.endStream()
        var finished = false
        val waiter = launch { r.session.awaitEndCall(); finished = true }
        runCurrent()
        assertFalse(finished)
        advanceTimeBy(2_001)
        assertTrue(finished)
        waiter.join()
    }

    @Test fun endCall_stillRetrying_whenNextStreamStarts_goesToOldStream() = runTest {
        val r = liveRig()
        r.api.endFailTimes = 1
        r.session.endStream()
        runCurrent()
        r.session.reset()
        r.session.goLive("n", "t", StreamOrientation.PORTRAIT)
        advanceTimeBy(2_001)
        assertEquals(listOf("id1", "id1"), r.api.endedIds)
        assertEquals(SessionState.Connecting, r.session.state.value)
    }

    @Test fun awaitEndCall_withoutFinalCall_returnsImmediately() = runTest {
        val r = Rig(this)
        r.session.awaitEndCall()
    }

    @Test fun cameraLost_whileConnecting_endsWithCouldNotStart() = runTest {
        val r = Rig(this)
        r.session.goLive("n", "t", StreamOrientation.PORTRAIT)
        runCurrent()
        r.bc.cameraLost()
        runCurrent()
        assertEquals(SessionState.Ended(EndReason.COULD_NOT_START), r.session.state.value)
        assertEquals(1, r.bc.stops)
        assertEquals("tok1", r.api.endedWithToken)
    }

    @Test fun cameraLost_whileLive_endsWithCameraLost_andStopsBroadcaster() = runTest {
        val r = liveRig()
        r.bc.cameraLost()
        runCurrent()
        assertEquals(SessionState.Ended(EndReason.CAMERA_LOST), r.session.state.value)
        assertEquals(1, r.bc.stops)
        assertEquals("tok1", r.api.endedWithToken)
    }

    @Test fun cameraLost_whileReconnecting_endsWithCameraLost_andStopsRetrying() = runTest {
        val r = liveRig()
        r.bc.disconnect()
        runCurrent()
        r.bc.cameraLost()
        runCurrent()
        assertEquals(SessionState.Ended(EndReason.CAMERA_LOST), r.session.state.value)
        assertEquals(1, r.bc.stops)
        val retries = r.bc.retries
        advanceTimeBy(10_000)
        assertEquals(retries, r.bc.retries)
    }

    @Test fun cameraLost_afterSessionEnded_isIgnored() = runTest {
        val r = liveRig()
        val lateListener = r.bc.listener!!
        r.session.endStream()
        runCurrent()
        lateListener.onCameraLost()
        runCurrent()
        assertEquals(SessionState.Ended(EndReason.BY_USER), r.session.state.value)
        assertEquals(1, r.bc.stops)
    }
}

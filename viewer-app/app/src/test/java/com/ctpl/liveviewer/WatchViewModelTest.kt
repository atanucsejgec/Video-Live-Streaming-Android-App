package com.ctpl.liveviewer

import com.ctpl.liveviewer.watch.WatchState
import com.ctpl.liveviewer.watch.WatchViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class WatchViewModelTest {
    private val api = FakeViewerApi().apply { stream = { summary("a") } }

    private fun TestScope.vm() = WatchViewModel(api, "a", "viewer-1", summary("a"), backgroundScope)

    @Test fun heartbeatEvery12Seconds_withSameViewerId() = runTest {
        val vm = vm(); vm.start(); runCurrent()
        assertEquals(1, api.heartbeats.size)
        advanceTimeBy(11_999)
        assertEquals(1, api.heartbeats.size)
        advanceTimeBy(2)
        advanceTimeBy(12_000)
        assertEquals(3, api.heartbeats.size)
        assertEquals(setOf("a" to "viewer-1"), api.heartbeats.toSet())
    }

    @Test fun heartbeatsStopWhenStopped() = runTest {
        val vm = vm(); vm.start(); runCurrent()
        vm.stop()
        advanceTimeBy(60_000)
        assertEquals(1, api.heartbeats.size)
        assertEquals(1, api.getCalls)
    }

    @Test fun viewerCountUpdatesFromPoll() = runTest {
        val vm = vm(); vm.start(); runCurrent()
        api.stream = { summary("a", viewers = 9) }
        advanceTimeBy(5_001)
        assertEquals(WatchState.Watching(summary("a", viewers = 9)), vm.state.value)
    }

    @Test fun statusEnded_becomesEnded() = runTest {
        val vm = vm(); vm.start(); runCurrent()
        api.stream = { summary("a", status = "ended") }
        advanceTimeBy(5_001)
        assertEquals(WatchState.Ended, vm.state.value)
    }

    @Test fun notFound_becomesEnded() = runTest {
        val vm = vm(); vm.start(); runCurrent()
        api.stream = { null }
        advanceTimeBy(5_001)
        assertEquals(WatchState.Ended, vm.state.value)
    }

    @Test fun reconnectingStatus_staysWatching() = runTest {
        val vm = vm(); vm.start(); runCurrent()
        api.stream = { summary("a", status = "reconnecting") }
        advanceTimeBy(5_001)
        assertEquals(WatchState.Watching(summary("a", status = "reconnecting")), vm.state.value)
    }

    @Test fun networkErrorDoesNotEndStream() = runTest {
        val vm = vm(); vm.start(); runCurrent()
        api.stream = offline
        api.beat = offline
        advanceTimeBy(30_000)
        assertEquals(WatchState.Watching(summary("a")), vm.state.value)
    }

    @Test fun heartbeatCountUpdatesViewers() = runTest {
        api.beat = { 4 }
        val vm = vm(); vm.start(); runCurrent()
        assertEquals(WatchState.Watching(summary("a", viewers = 4)), vm.state.value)
    }

    @Test fun twoFailedPollsInARow_setUnreachable_andOneSuccessClearsIt() = runTest {
        val vm = vm(); vm.start(); runCurrent()
        assertEquals(false, vm.unreachable.value)
        api.stream = offline
        advanceTimeBy(5_001)
        assertEquals(false, vm.unreachable.value)
        advanceTimeBy(5_000)
        assertEquals(true, vm.unreachable.value)
        assertEquals(WatchState.Watching(summary("a")), vm.state.value)
        api.stream = { summary("a") }
        advanceTimeBy(5_000)
        assertEquals(false, vm.unreachable.value)
    }
}

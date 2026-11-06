package com.ctpl.liveviewer

import com.ctpl.liveviewer.home.HomeState
import com.ctpl.liveviewer.home.HomeViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class HomeViewModelTest {
    private val api = FakeViewerApi()

    private fun TestScope.vm() = HomeViewModel(api, backgroundScope)

    @Test fun noStreams_isEmpty() = runTest {
        val vm = vm(); vm.start(); runCurrent()
        assertEquals(HomeState.Empty, vm.state.value)
        assertNull(vm.autoOpen.value)
    }

    @Test fun twoStreams_isList_withoutAutoOpen() = runTest {
        api.streams = { listOf(summary("a"), summary("b")) }
        val vm = vm(); vm.start(); runCurrent()
        assertEquals(HomeState.Streams(listOf(summary("a"), summary("b"))), vm.state.value)
        assertNull(vm.autoOpen.value)
    }

    @Test fun exactlyOneStreamOnFirstLoad_autoOpens() = runTest {
        api.streams = { listOf(summary("a")) }
        val vm = vm(); vm.start(); runCurrent()
        assertEquals("a", vm.autoOpen.value)
        vm.autoOpenHandled()
        assertNull(vm.autoOpen.value)
        advanceTimeBy(5_001)
        assertNull(vm.autoOpen.value)
    }

    @Test fun autoOpenOnlyOnLaunch() = runTest {
        api.streams = { listOf(summary("a"), summary("b")) }
        val vm = vm(); vm.start(); runCurrent()
        api.streams = { listOf(summary("a")) }
        advanceTimeBy(5_001)
        assertEquals(HomeState.Streams(listOf(summary("a"))), vm.state.value)
        assertNull(vm.autoOpen.value)
    }

    @Test fun pollsEvery5Seconds_andPicksUpNewStream() = runTest {
        val vm = vm(); vm.start(); runCurrent()
        assertEquals(1, api.listCalls)
        api.streams = { listOf(summary("a"), summary("b")) }
        advanceTimeBy(4_999)
        assertEquals(1, api.listCalls)
        advanceTimeBy(2)
        assertEquals(2, api.listCalls)
        assertEquals(HomeState.Streams(listOf(summary("a"), summary("b"))), vm.state.value)
    }

    @Test fun stopsPollingWhenStopped() = runTest {
        val vm = vm(); vm.start(); runCurrent()
        vm.stop()
        advanceTimeBy(30_000)
        assertEquals(1, api.listCalls)
    }

    @Test fun firstLoadFails_isUnreachable_notEmpty_andKeepsRetrying() = runTest {
        api.streams = offline
        val vm = vm(); vm.start(); runCurrent()
        assertEquals(HomeState.Unreachable, vm.state.value)
        api.streams = { listOf(summary("a")) }
        advanceTimeBy(5_001)
        assertEquals(2, api.listCalls)
        assertEquals(HomeState.Streams(listOf(summary("a"))), vm.state.value)
        assertEquals("a", vm.autoOpen.value)
    }

    @Test fun failureAfterSuccess_keepsLastListAndRecovers() = runTest {
        api.streams = { listOf(summary("a"), summary("b")) }
        val vm = vm(); vm.start(); runCurrent()
        api.streams = offline
        advanceTimeBy(5_001)
        assertEquals(HomeState.Streams(listOf(summary("a"), summary("b")), offline = true), vm.state.value)
        api.streams = { listOf(summary("c"), summary("d")) }
        advanceTimeBy(5_000)
        assertEquals(HomeState.Streams(listOf(summary("c"), summary("d"))), vm.state.value)
    }

    @Test fun bannerShowsWhileOfflineAfterList_andClearsOnNextSuccess() = runTest {
        api.streams = { listOf(summary("a"), summary("b")) }
        val vm = vm(); vm.start(); runCurrent()
        assertEquals(false, (vm.state.value as HomeState.Streams).offline)
        api.streams = offline
        advanceTimeBy(5_001)
        assertEquals(true, (vm.state.value as HomeState.Streams).offline)
        api.streams = { listOf(summary("a"), summary("b")) }
        advanceTimeBy(5_000)
        assertEquals(false, (vm.state.value as HomeState.Streams).offline)
    }

    @Test fun failureAfterSuccessfulEmptyLoad_isUnreachable_thenRecovers() = runTest {
        val vm = vm(); vm.start(); runCurrent()
        assertEquals(HomeState.Empty, vm.state.value)
        api.streams = offline
        advanceTimeBy(5_001)
        assertEquals(HomeState.Unreachable, vm.state.value)
        api.streams = { emptyList() }
        advanceTimeBy(5_000)
        assertEquals(HomeState.Empty, vm.state.value)
    }
}

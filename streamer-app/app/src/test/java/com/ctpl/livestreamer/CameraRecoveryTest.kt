package com.ctpl.livestreamer

import com.ctpl.livestreamer.stream.CameraRecovery
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CameraRecoveryTest {
    private class Rig(scope: TestScope) {
        var reopens = 0
        var gaveUp = 0
        val recovery = CameraRecovery(scope.backgroundScope, { reopens++ }, { gaveUp++ })
    }

    @Test fun lost_reopensEvery3Seconds() = runTest {
        val r = Rig(this)
        r.recovery.lost()
        runCurrent()
        assertEquals(0, r.reopens)
        advanceTimeBy(3_001)
        assertEquals(1, r.reopens)
        advanceTimeBy(3_000)
        assertEquals(2, r.reopens)
    }

    @Test fun lost_givesUpOnceAfter60Seconds_withoutReopeningAgain() = runTest {
        val r = Rig(this)
        r.recovery.lost()
        advanceTimeBy(59_999)
        assertEquals(19, r.reopens)
        assertEquals(0, r.gaveUp)
        advanceTimeBy(2)
        assertEquals(19, r.reopens)
        assertEquals(1, r.gaveUp)
        advanceTimeBy(30_000)
        assertEquals(19, r.reopens)
        assertEquals(1, r.gaveUp)
    }

    @Test fun recovered_stopsRetryingAndNeverGivesUp() = runTest {
        val r = Rig(this)
        r.recovery.lost()
        advanceTimeBy(6_001)
        r.recovery.recovered()
        advanceTimeBy(120_000)
        assertEquals(2, r.reopens)
        assertEquals(0, r.gaveUp)
    }

    @Test fun lostAgainDuringRecovery_keepsTheOriginalDeadline() = runTest {
        val r = Rig(this)
        r.recovery.lost()
        advanceTimeBy(30_000)
        r.recovery.lost()
        advanceTimeBy(30_001)
        assertEquals(1, r.gaveUp)
    }

    @Test fun lostAfterRecovery_startsAFullNewPeriod() = runTest {
        val r = Rig(this)
        r.recovery.lost()
        advanceTimeBy(30_000)
        r.recovery.recovered()
        r.recovery.lost()
        advanceTimeBy(59_999)
        assertEquals(0, r.gaveUp)
        advanceTimeBy(2)
        assertEquals(1, r.gaveUp)
    }

    @Test fun lostAfterGivingUp_startsAgain() = runTest {
        val r = Rig(this)
        r.recovery.lost()
        advanceTimeBy(60_001)
        assertEquals(1, r.gaveUp)
        r.recovery.lost()
        advanceTimeBy(60_001)
        assertEquals(2, r.gaveUp)
    }
}

package com.ctpl.livestreamer

import com.ctpl.livestreamer.session.EndReason
import com.ctpl.livestreamer.session.SessionState
import com.ctpl.livestreamer.session.isRunning
import com.ctpl.livestreamer.session.withMuted
import com.ctpl.livestreamer.session.withViewerCount
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionStateTest {
    @Test fun idleAndEnded_areNotRunning() {
        assertFalse(SessionState.Idle.isRunning)
        assertFalse(SessionState.Ended(EndReason.BY_USER).isRunning)
    }

    @Test fun connectingLiveAndReconnecting_areRunning() {
        assertTrue(SessionState.Connecting.isRunning)
        assertTrue(SessionState.Live(1, 2, false).isRunning)
        assertTrue(SessionState.Reconnecting(1, 2, false).isRunning)
    }

    @Test fun withViewerCount_keepsTheStateAndItsOtherFields() {
        assertEquals(SessionState.Reconnecting(1, 9, false), SessionState.Reconnecting(1, 2, false).withViewerCount(9))
        assertEquals(SessionState.Live(1, 9, true), SessionState.Live(1, 2, true).withViewerCount(9))
    }

    @Test fun withMuted_keepsTheStateAndItsOtherFields() {
        assertEquals(SessionState.Live(1, 2, true), SessionState.Live(1, 2, false).withMuted(true))
        assertEquals(SessionState.Reconnecting(1, 2, false), SessionState.Reconnecting(1, 2, true).withMuted(false))
    }
}

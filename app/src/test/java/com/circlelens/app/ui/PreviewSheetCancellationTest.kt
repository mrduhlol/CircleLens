package com.circlelens.app.ui

import com.circlelens.app.service.SessionLaunchGate
import org.junit.Assert.*
import org.junit.Test

class PreviewSheetCancellationTest {
    @Test fun recircleInvalidatesExportBeforeUiResetAndAllowsNextSelection() {
        val gate = SessionLaunchGate()
        val previous = gate.beginSession()
        assertTrue(gate.tryCommitLaunch(previous)) // Open in Lens worker already queued.
        var reset = false
        PreviewSheetCancellation(gate::cancelActive).recircle {
            // This is precisely the boundary where the old view cleared the invalidation callback.
            assertFalse(gate.isTokenCurrent(previous))
            reset = true
        }
        assertTrue(reset)
        assertFalse(gate.isTokenCurrent(previous))
        val next = gate.acquireToken()
        assertTrue(gate.isTokenCurrent(next))
        assertTrue(gate.tryCommitLaunch(next))
        assertFalse(gate.tryCommitLaunch(next))
    }

    @Test fun swipeInvalidatesPendingExportBeforeExitAnimation() {
        val gate = SessionLaunchGate()
        val previous = gate.beginSession()
        assertTrue(gate.tryCommitLaunch(previous))
        val cancellation = PreviewSheetCancellation(gate::cancelActive)
        assertTrue(cancellation.finishSwipe(true, 105f, 400f, 180f))
        // A worker completion during the 140ms exit animation must not launch.
        assertFalse(gate.isTokenCurrent(previous))
    }

    @Test fun cancelledGestureNeverInvalidatesEvenPastThreshold() {
        val gate = SessionLaunchGate()
        val token = gate.beginSession()
        val cancellation = PreviewSheetCancellation(gate::cancelActive)
        assertFalse(cancellation.finishSwipe(false, 250f, 400f, 180f))
        assertTrue(gate.isTokenCurrent(token))
    }

    @Test fun shortOrUpwardReleaseDoesNotInvalidate() {
        val gate = SessionLaunchGate()
        val token = gate.beginSession()
        val cancellation = PreviewSheetCancellation(gate::cancelActive)
        for (dy in listOf(-150f, 0f, 20f, 99f)) {
            assertFalse(cancellation.finishSwipe(true, dy, 400f, 180f))
            assertTrue(gate.isTokenCurrent(token))
        }
    }
}

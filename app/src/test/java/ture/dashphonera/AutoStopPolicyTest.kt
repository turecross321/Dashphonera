package ture.dashphonera

import ture.dashphonera.service.AutoStopPolicy
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AutoStopPolicyTest {
    private val min = 60_000L
    private fun policy() = AutoStopPolicy(idleMs = 10 * min, fastMps = 20 / 3.6f)

    @Test fun neverStopsWhileConnected() {
        val p = policy()
        p.onConnection(true, 0)
        assertNull(p.remainingMs(60 * min))
        assertFalse(p.shouldStop(60 * min))
    }

    @Test fun manualRecordingWithoutAndroidAutoNeverStops() {
        val p = policy()
        p.onConnection(false, 0)
        assertFalse(p.shouldStop(60 * min))
    }

    @Test fun stopsTenMinutesAfterDisconnectWhenParked() {
        val p = policy()
        p.onConnection(true, 0)
        p.onConnection(false, 5 * min)
        p.onSpeed(0f, 6 * min)
        assertEquals(1 * min, p.remainingMs(14 * min))
        assertFalse(p.shouldStop(14 * min))
        assertTrue(p.shouldStop(15 * min))
    }

    @Test fun drivingFastKeepsItRecording() {
        val p = policy()
        p.onConnection(true, 0)
        p.onConnection(false, 1 * min)
        p.onSpeed(25f, 9 * min)          // 90 km/h, still driving
        assertFalse(p.shouldStop(15 * min))
        assertTrue(p.shouldStop(19 * min))
    }

    @Test fun slowCrawlDoesNotCount() {
        val p = policy()
        p.onConnection(true, 0)
        p.onConnection(false, 1 * min)
        p.onSpeed(3f, 9 * min)            // 11 km/h, parking lot
        assertTrue(p.shouldStop(11 * min))
    }

    @Test fun reconnectCancelsCountdown() {
        val p = policy()
        p.onConnection(true, 0)
        p.onConnection(false, 1 * min)
        p.onConnection(true, 5 * min)
        assertNull(p.remainingMs(20 * min))
        p.onConnection(false, 20 * min)
        assertEquals(10 * min, p.remainingMs(20 * min))
    }
}

package com.lulabs.consolu.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 0.2 lane conn-fix, gap 9: the "Background connections" wake-lock policy. */
class BackgroundHoldTest {
    private var now = 1_000L
    private class FakeLock(var available: Boolean = true) : BackgroundHold.Lock {
        var held = false; var acquires = 0; var releases = 0; var lastTimeout = 0L
        override fun acquire(timeoutMs: Long): Boolean {
            if (!available) return false
            held = true; acquires++; lastTimeout = timeoutMs; return true
        }
        override fun release() { held = false; releases++ }
    }
    private val lock = FakeLock()
    private val h = BackgroundHold(lock, { now }, leaseMs = 600_000, maxHoldMs = 3_600_000)

    @Test fun heldOnlyWhileLiveAndAway() {
        h.update(enabled = true, liveCount = 0, visible = true); assertFalse(lock.held)
        h.update(liveCount = 1); assertFalse(lock.held)                // live but on screen
        h.update(visible = false); assertTrue(lock.held); assertTrue(h.isHeld)
        assertEquals(600_000, lock.lastTimeout)                        // always a timed lock
        now += 30_000; h.update(visible = true); assertFalse(lock.held) // back in the app → released
        assertEquals(1, lock.releases)
        assertEquals(30, h.heldMsTotal / 1000)
    }

    @Test fun releasedWithTheLastSession() {
        h.update(enabled = true, liveCount = 2, visible = false); assertTrue(lock.held)
        h.update(liveCount = 1); assertTrue(lock.held)
        h.update(liveCount = 0); assertFalse(lock.held)
        assertEquals(1, lock.acquires); assertEquals(1, lock.releases)
    }

    @Test fun settingOffNeverHolds() {
        h.update(enabled = false, liveCount = 1, visible = false); assertFalse(lock.held)
        assertEquals(0, lock.acquires)
        h.update(enabled = true); assertTrue(lock.held)
        h.update(enabled = false); assertFalse(lock.held)
        assertTrue(h.toString().startsWith("bg_hold=off"))
    }

    @Test fun renewedAtHalfLease() {
        h.update(enabled = true, liveCount = 1, visible = false); assertEquals(1, lock.acquires)
        now += 299_000; h.tick(); assertEquals(1, lock.acquires)
        now += 1_000; h.tick(); assertEquals(2, lock.acquires)         // 300 s = half of 600 s
        assertEquals(1, h.holds)                                       // a renewal is not a new hold
    }

    @Test fun cappedAfterAnHourAway() {
        h.update(enabled = true, liveCount = 1, visible = false)
        now += 3_599_000; h.tick(); assertTrue(lock.held)
        now += 1_000; h.tick(); assertFalse(lock.held)                  // 60 min: let go, session stays open
        assertTrue(h.toString().startsWith("bg_hold=capped"))
        now += 60_000; h.update(liveCount = 2); assertFalse(lock.held)  // still capped in this stretch
        h.update(visible = true); h.update(visible = false); assertTrue(lock.held) // new stretch
    }

    @Test fun unavailableLockIsHarmless() {
        val l = FakeLock(available = false)
        val x = BackgroundHold(l, { now })
        x.update(enabled = true, liveCount = 1, visible = false)
        assertFalse(x.isHeld); assertEquals(0, l.releases)
        assertTrue(x.toString().startsWith("bg_hold=unavailable"))
        x.update(visible = true); x.update(visible = false); assertFalse(x.isHeld)
    }

    @Test fun startsVisibleByDefault() {
        h.update(liveCount = 1); assertFalse(lock.held) // default visible=true: never holds before the first "away"
    }
}

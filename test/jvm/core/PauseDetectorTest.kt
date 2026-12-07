package com.lulabs.consolu.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

/** 0.2 lane conn-fix, gap 9: PauseDetector tells "Android froze Consolu" from "the phone slept" from normal ticks. */
class PauseDetectorTest {
    private var e = 1_000_000L
    private var u = 500_000L
    private fun d() = PauseDetector({ e }, { u }, intervalMs = 5_000, slackMs = 10_000)
    private fun run(ms: Long) { e += ms; u += ms }   // CPU awake, our thread scheduled
    private fun sleep(ms: Long) { e += ms }           // CPU in deep sleep (uptime stops)

    @Test fun normalTicksAreNotPauses() {
        val p = d(); assertNull(p.tick())
        repeat(20) { run(5_000); assertNull(p.tick()) }
        run(14_000); assertNull(p.tick()) // late but within the slack (busy main thread, GC)
        assertEquals(0, p.count)
    }

    @Test fun frozenProcess() { // HyperOS freezer: CPU on, our process held for 5 min 43 s
        val p = d(); p.tick()
        run(343_000)
        val x = p.tick()!!
        assertEquals(PauseDetector.Kind.FROZEN, x.kind)
        assertEquals(338_000, x.pausedMs); assertEquals(338_000, x.awakeMs)
        assertEquals(1, p.frozenCount); assertSame(x, p.last)
        assertEquals("frozen 338s (cpu awake 338s)", x.toString())
    }

    @Test fun deepSleep() { // screen off, CPU suspended; a 5 s tick needs 5 s of awake time
        val p = d(); p.tick()
        sleep(600_000); run(5_000)
        val x = p.tick()!!
        assertEquals(PauseDetector.Kind.DEEP_SLEEP, x.kind)
        assertEquals(600_000, x.pausedMs); assertEquals(0, x.awakeMs)
        assertEquals(0, p.frozenCount); assertEquals(1, p.count)
    }

    @Test fun sleepWithBriefWakeupsIsStillSleep() { // WS pings wake the CPU for a moment every 54 s
        val p = d(); p.tick()
        repeat(10) { sleep(54_000); run(300) }
        run(5_000)
        assertEquals(PauseDetector.Kind.DEEP_SLEEP, p.tick()!!.kind)
    }

    @Test fun mostlyAwakeGapIsFrozen() {
        val p = d(); p.tick()
        sleep(20_000); run(100_000) // 120 s lost, 100 s of it with the CPU on
        assertEquals(PauseDetector.Kind.FROZEN, p.tick()!!.kind)
    }

    @Test fun stopAndResetDoNotCountTheIdleTime() {
        val p = d(); p.tick(); p.stop()
        run(3_600_000) // no session live for an hour: ticker stopped
        assertNull(p.tick()) // first tick after stop only arms
        run(5_000); assertNull(p.tick())
        p.reset(); run(5_000); assertNull(p.tick())
        assertEquals(0, p.count)
    }

    @Test fun justResumedWindow() {
        val p = d(); p.tick(); run(200_000); val x = p.tick()!!
        assertSame(x, p.justResumed(e))
        assertSame(x, p.justResumed(e + 15_000))
        assertNull(p.justResumed(e + 15_001))
        assertNull(p.justResumed(e - 5_000)) // a drop before the pause ended isn't blamed on it
    }
}

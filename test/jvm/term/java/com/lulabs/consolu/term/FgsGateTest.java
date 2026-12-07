package com.lulabs.consolu.term;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * Lu Labs (Consolu) RC3-01: the sessions notification gate. Every ordering the device could produce after a fast
 * failure (an unknown name fails in milliseconds) must end with no notification and no plain notify() after the stop.
 */
public class FgsGateTest {

    /** The RC3-01 case: start while CONNECTING, the session fails at once. Stop waits out the dwell, then nothing posts. */
    @Test
    public void fastFailureStopsAfterDwellAndNeverPostsAgain() {
        FgsGate g = new FgsGate();
        assertTrue(g.onStart());
        g.onPosted(1000); // startForeground with "1 session connecting"
        assertEquals(FgsGate.Action.STOP, g.onChange(0)); // FAILED 5 ms later
        assertEquals(FgsGate.MIN_DWELL_MS - 5, g.stopDelayMs(1005));
        assertTrue(g.shouldStopNow(0));
        g.onStopped();
        // A late CONNECTING snapshot / a new listener callback after the stop: no plain notify (the orphan).
        assertEquals(FgsGate.Action.NONE, g.onChange(1));
        assertEquals(FgsGate.Action.NONE, g.onChange(0));
        assertFalse(g.isForeground());
        assertEquals(FgsGate.Action.NONE, g.onStopRequested(0));
        assertTrue("destroy with nothing live cancels the id", g.onDestroy(0));
    }

    /** A session that goes live again during the dwell keeps the service (and re-posts). */
    @Test
    public void newSessionDuringDwellKeepsService() {
        FgsGate g = new FgsGate();
        g.onPosted(0);
        assertEquals(FgsGate.Action.STOP, g.onChange(0));
        assertFalse(g.shouldStopNow(1));
        assertEquals(FgsGate.Action.UPDATE, g.onChange(1));
        g.onPosted(400);
        assertEquals(FgsGate.MIN_DWELL_MS, g.stopDelayMs(400));
        assertTrue(g.isForeground());
    }

    /** onStartCommand after a stop on the same instance (a newer start id): foreground again, updates allowed. */
    @Test
    public void restartAfterStopReentersForeground() {
        FgsGate g = new FgsGate();
        g.onPosted(0);
        g.onStopped();
        assertEquals(FgsGate.Action.NONE, g.onChange(1));
        assertTrue(g.onStart());
        g.onPosted(5000);
        assertTrue(g.isForeground());
        assertEquals(FgsGate.Action.UPDATE, g.onChange(1));
        assertEquals(FgsGate.Action.STOP, g.onChange(0));
    }

    /** A start that arrives when nothing is live any more still calls startForeground, then stops through the dwell. */
    @Test
    public void lateStartWithNothingLive() {
        FgsGate g = new FgsGate();
        assertTrue(g.onStart());
        g.onPosted(10);
        assertEquals(FgsGate.Action.STOP, g.onChange(0));
        assertEquals(FgsGate.MIN_DWELL_MS, g.stopDelayMs(10));
        assertEquals(0, g.stopDelayMs(10 + FgsGate.MIN_DWELL_MS + 1));
    }

    @Test
    public void beforeAnyPostNoUpdateAndNoDelay() {
        FgsGate g = new FgsGate();
        assertEquals("not foreground yet: never a plain notify", FgsGate.Action.NONE, g.onChange(1));
        assertEquals(0, g.stopDelayMs(123));
        assertEquals(FgsGate.Action.STOP, g.onStopRequested(0));
        assertEquals(FgsGate.Action.NONE, g.onStopRequested(2));
    }

    @Test
    public void destroyedRefusesEverything() {
        FgsGate g = new FgsGate();
        g.onPosted(0);
        assertFalse("live session at destroy: don't cancel (a new instance owns the id)", g.onDestroy(1));
        assertFalse(g.onStart());
        g.onPosted(10);
        assertFalse(g.isForeground());
        assertEquals(FgsGate.Action.NONE, g.onChange(1));
        assertFalse(g.shouldStopNow(0));
    }

    @Test
    public void sweepOnlyWhenIdleAndNoForegroundInstance() {
        assertTrue(FgsGate.sweepAllowed(0, false));
        assertFalse(FgsGate.sweepAllowed(1, false));
        assertFalse(FgsGate.sweepAllowed(0, true));
    }
}

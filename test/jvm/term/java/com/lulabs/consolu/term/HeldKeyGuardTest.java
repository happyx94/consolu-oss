package com.lulabs.consolu.term;

import junit.framework.TestCase;

/**
 * Lu Labs (Consolu) 0.4, sec-0.4 SN-8 (review-sec-sn7, vc29): the terminal types a held key's repeats only when it saw that
 * press start. Key codes are plain ints here (66 = KEYCODE_ENTER, 23 = KEYCODE_DPAD_CENTER, 67 = KEYCODE_DEL).
 */
public class HeldKeyGuardTest extends TestCase {

    private static final int ENTER = 66, DPAD_CENTER = 23, DEL = 67;

    public void testRepeatOfAPressTheTerminalSawIsTyped() {
        HeldKeyGuard g = new HeldKeyGuard();
        assertFalse(g.dropDown(DEL, 0, 1000L, false, true));
        assertFalse("first repeat", g.dropDown(DEL, 1, 1000L, false, true));
        assertFalse("later repeat", g.dropDown(DEL, 7, 1000L, false, true));
        g.up(DEL);
    }

    public void testRepeatOfAPressThatStartedElsewhereIsDropped() {
        // Enter went down on a focused chip (its long-press moved focus to the terminal); only repeats reach the terminal.
        HeldKeyGuard g = new HeldKeyGuard();
        assertTrue(g.dropDown(ENTER, 1, 5000L, false, true));
        assertTrue(g.dropDown(ENTER, 2, 5000L, false, true));
        assertTrue(g.dropDown(DPAD_CENTER, 1, 6000L, false, true));
    }

    public void testStaleEntryFromAnEarlierPressDoesNotLetANewHoldThrough() {
        // The terminal saw Enter at t=1000 but its key-up went elsewhere; a later hold (t=9000) starts on a chip.
        HeldKeyGuard g = new HeldKeyGuard();
        assertFalse(g.dropDown(ENTER, 0, 1000L, false, true));
        assertTrue(g.dropDown(ENTER, 1, 9000L, false, true));
    }

    public void testKeyUpForgetsThePress() {
        HeldKeyGuard g = new HeldKeyGuard();
        assertFalse(g.dropDown(ENTER, 0, 1000L, false, true));
        g.up(ENTER);
        assertTrue("a repeat after the up is never typed", g.dropDown(ENTER, 1, 1000L, false, true));
        assertFalse("a fresh press is typed", g.dropDown(ENTER, 0, 2000L, false, true));
    }

    public void testSystemKeysAndNonDownEventsAreNeverDropped() {
        HeldKeyGuard g = new HeldKeyGuard();
        assertFalse("system key repeat (Back / volume)", g.dropDown(4, 3, 7000L, true, true));
        assertFalse("ACTION_MULTIPLE / not a down", g.dropDown(0, 2, 7000L, false, false));
    }

    public void testKeysAreTrackedSeparately() {
        HeldKeyGuard g = new HeldKeyGuard();
        assertFalse(g.dropDown(DEL, 0, 1000L, false, true));
        assertTrue("Enter repeat while Backspace is the seen press", g.dropDown(ENTER, 1, 1000L, false, true));
        assertFalse(g.dropDown(DEL, 1, 1000L, false, true));
    }
}

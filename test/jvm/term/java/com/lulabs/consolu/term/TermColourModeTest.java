package com.lulabs.consolu.term;

import junit.framework.TestCase;

/** Lu Labs (Consolu 0.2, term-polish): Settings → Terminal → Colours (Match app / Dark / Light). */
public class TermColourModeTest extends TestCase {

    public void testFollowIsTheDefaultAndTracksTheApp() {
        assertEquals(TermColourMode.FOLLOW, TermColourMode.parse(null));
        assertEquals(TermColourMode.FOLLOW, TermColourMode.parse("solarized")); // a value from a newer version
        assertTrue(TermColourMode.isDark(null, true));
        assertFalse(TermColourMode.isDark(null, false));
        assertSame(TermPalette.LIGHT, TermColourMode.palette(TermColourMode.FOLLOW, false));
        assertSame(TermPalette.DARK, TermColourMode.palette(TermColourMode.FOLLOW, true));
    }

    public void testPinnedModesIgnoreTheApp() {
        for (boolean night : new boolean[]{true, false}) {
            assertTrue(TermColourMode.isDark(TermColourMode.DARK, night));
            assertFalse(TermColourMode.isDark(TermColourMode.LIGHT, night));
        }
    }

    public void testSegmentOrder() {
        assertEquals(0, TermColourMode.index(TermColourMode.FOLLOW));
        assertEquals(1, TermColourMode.index(TermColourMode.DARK));
        assertEquals(2, TermColourMode.index(TermColourMode.LIGHT));
        assertEquals(0, TermColourMode.index("?"));
        for (int i = 0; i < TermColourMode.ORDER.length; i++) assertEquals(i, TermColourMode.index(TermColourMode.ORDER[i]));
    }
}

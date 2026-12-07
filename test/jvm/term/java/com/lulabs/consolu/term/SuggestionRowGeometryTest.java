package com.lulabs.consolu.term;

import junit.framework.TestCase;

/**
 * Lu Labs (Consolu 0.5, term05): {@link SuggestionRowGeometry}, the JVM-testable part of TermSuggestionRow. SN-9
 * (review-sec-sn7, vc29: a chip only partly on screen or under the row's fading edge counts as cut, so a long-press
 * only types it) and SN-10 (review-sec-vc29: in RTL the row showed the END of the chip list after an update).
 * Numbers: a 400 px row at x 0..400 with a 44 px fade (16 dp at 2.75x), chips 120 px wide.
 */
public class SuggestionRowGeometryTest extends TestCase {

    private static boolean shown(int left, int right, boolean canRight, boolean canLeft) {
        return SuggestionRowGeometry.fullyShown(true, left, right, 120, true, true, 0, 400, 44, canRight, canLeft);
    }

    public void testWholeChipClearOfTheFadeIsShown() {
        assertTrue(shown(100, 220, true, true));
        assertTrue(shown(44, 164, true, true));   // exactly at the left fade
        assertTrue(shown(236, 356, true, true));  // exactly at the right fade
    }

    public void testChipUnderAFadeThatCanStillScrollIsCut() {
        assertFalse(shown(237, 357, true, false)); // 1 px into the right fade
        assertFalse(shown(43, 163, false, true));  // 1 px into the left fade
        // the same chips when that side can't scroll any further (the fade isn't drawn there): shown
        assertTrue(shown(237, 357, false, true));
        assertTrue(shown(43, 163, true, false));
        // flush with the row's edges at either end of the scroll
        assertTrue(shown(280, 400, false, true));
        assertTrue(shown(0, 120, true, false));
    }

    public void testClippedOrInvisibleChipIsCut() {
        // part of the chip is off screen: its visible rect is narrower than the chip
        assertFalse(SuggestionRowGeometry.fullyShown(true, 340, 400, 120, true, true, 0, 400, 44, false, true));
        assertFalse(SuggestionRowGeometry.fullyShown(true, 0, 119, 120, false, false, 0, 0, 0, false, false));
        assertFalse(SuggestionRowGeometry.fullyShown(false, 0, 0, 120, true, true, 0, 400, 44, false, false));
        // the row itself isn't visible (under a state card): never shown
        assertFalse(SuggestionRowGeometry.fullyShown(true, 100, 220, 120, true, false, 0, 0, 44, false, false));
        // not in a scrolling row: only the clip counts
        assertTrue(SuggestionRowGeometry.fullyShown(true, 0, 120, 120, false, false, 0, 0, 0, false, false));
    }

    public void testRtlRowStartsAtTheRightEnd() {
        assertEquals(0, SuggestionRowGeometry.startScrollX(false, 1000, 400));
        assertEquals(600, SuggestionRowGeometry.startScrollX(true, 1000, 400));
        assertEquals(0, SuggestionRowGeometry.startScrollX(true, 300, 400)); // fits: nothing to scroll
        assertEquals(0, SuggestionRowGeometry.startScrollX(true, 0, 400));
        assertEquals(1000, SuggestionRowGeometry.startScrollX(true, 1000, -5)); // not laid out yet: clamp, no exception
    }
}

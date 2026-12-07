package com.lulabs.consolu.term;

import com.termux.view.EscapeSelection;

import junit.framework.TestCase;

/** Lu Labs (Consolu 0.2, term-polish): Esc with a terminal selection only ends the selection (no ESC to the shell). */
public class EscapeSelectionTest extends TestCase {

    public void testConstantsMatchAndroid() {
        assertEquals(android.view.KeyEvent.KEYCODE_ESCAPE, EscapeSelection.KEYCODE_ESCAPE);
        assertEquals(android.view.KeyEvent.META_SHIFT_ON | android.view.KeyEvent.META_ALT_ON | android.view.KeyEvent.META_CTRL_ON
            | android.view.KeyEvent.META_META_ON, EscapeSelection.MODIFIERS);
    }

    public void testBareFirstEscWithASelection() {
        assertTrue(EscapeSelection.endsSelectionOnly(111, 0, 0, true));
        assertFalse("no selection: Esc is the shell's (vim)", EscapeSelection.endsSelectionOnly(111, 0, 0, false));
        assertFalse("a repeat never starts it", EscapeSelection.endsSelectionOnly(111, 0, 1, true));
        assertFalse("Ctrl+Esc etc. keep their way", EscapeSelection.endsSelectionOnly(111, android.view.KeyEvent.META_CTRL_ON, 0, true));
        assertFalse(EscapeSelection.endsSelectionOnly(111, android.view.KeyEvent.META_SHIFT_ON, 0, true));
        assertFalse(EscapeSelection.endsSelectionOnly(111, android.view.KeyEvent.META_ALT_ON, 0, true));
        assertTrue("Num Lock / Caps Lock state is not a modifier",
            EscapeSelection.endsSelectionOnly(111, android.view.KeyEvent.META_NUM_LOCK_ON | android.view.KeyEvent.META_CAPS_LOCK_ON, 0, true));
        assertFalse("other keys end the selection AND type", EscapeSelection.endsSelectionOnly(29 /* A */, 0, 0, true));
    }

    public void testRepeatsAndReleaseOfThatPressAreSwallowed() {
        assertTrue(EscapeSelection.swallow(111, true));
        assertFalse(EscapeSelection.swallow(111, false));
        assertFalse(EscapeSelection.swallow(66, true));
    }
}

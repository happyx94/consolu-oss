package com.lulabs.consolu.term;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * Lu Labs (Consolu 1.2.2, fix55): virtual keys (adb input, test drivers, accessibility tools; never the soft keyboard)
 * go into the find query before the IME at any time (E47-1 / DC-2), physical keys keep the 1.2.1 timed rule, a virtual
 * key reaching the terminal while unchosen strays to the query before the IME, and the diagnostic caller line.
 */
public class Fix55RulesTest {

    private static final long G = TermSearchRules.IME_BIND_GRACE_MS;

    @Test
    public void virtualKeysAreTakenWhateverTheBindStateOrTime() {
        long[] times = {-1, 0, 10, 300, G, G + 1, 60_000};
        for (boolean bound : new boolean[]{false, true}) {
            for (long t : times) {
                assertTrue("virtual x bound=" + bound + " t=" + t, TermSearchRules.preImeTakes(true, bound, t, 'x', false, false, false, false));
                assertTrue("virtual 中 bound=" + bound + " t=" + t, TermSearchRules.preImeTakes(true, bound, t, '中', false, false, false, false));
            }
        }
    }

    @Test
    public void virtualKeysStillSkipNonPrintableSystemAndChords() {
        assertFalse("Enter", TermSearchRules.preImeTakes(true, false, 10, '\n', false, false, false, false));
        assertFalse("Esc", TermSearchRules.preImeTakes(true, false, 10, 0x1b, false, false, false, false));
        assertFalse("DEL 0x7f", TermSearchRules.preImeTakes(true, false, 10, 0x7f, false, false, false, false));
        assertFalse("not printable", TermSearchRules.preImeTakes(true, false, 10, 0, false, false, false, false));
        assertFalse("system key", TermSearchRules.preImeTakes(true, false, 10, 'x', true, false, false, false));
        assertFalse("Ctrl", TermSearchRules.preImeTakes(true, false, 10, 'x', false, true, false, false));
        assertFalse("Alt", TermSearchRules.preImeTakes(true, false, 10, 'x', false, false, true, false));
        assertFalse("Meta", TermSearchRules.preImeTakes(true, false, 10, 'x', false, false, false, true));
    }

    @Test
    public void physicalKeysKeepThe121Rule() {
        long[] times = {-1, 0, 10, 300, G, G + 1};
        int[] cps = {'x', '中', ' ', '\n', 0x1b, 0};
        for (boolean bound : new boolean[]{false, true}) {
            for (long t : times) {
                for (int cp : cps) {
                    assertEquals("bound=" + bound + " t=" + t + " cp=" + cp,
                        TermSearchRules.preImeTakes(bound, t, cp, false, false, false, false),
                        TermSearchRules.preImeTakes(false, bound, t, cp, false, false, false, false));
                }
            }
        }
        assertFalse("physical, bound → the keyboard's (zh composition, R48-7)", TermSearchRules.preImeTakes(false, true, 10, 'x', false, false, false, false));
    }

    /** The vc48 E47-1 / DC-2 loss: keys after the settle went to an IME still on an inactive connection. Modelled: none lost now. */
    @Test
    public void e47_1_burstAfterSettleNoLongerReachesTheIme() {
        String typed = "xyz";
        long[] at = {320, 340, 360}; // after IME_SETTLE_MS: vc48 had marked the keyboard bound by then
        StringBuilder query = new StringBuilder();
        for (int i = 0; i < typed.length(); i++) {
            if (TermSearchRules.preImeTakes(true, true, at[i], typed.charAt(i), false, false, false, false)) query.append(typed.charAt(i));
        }
        assertEquals("xyz", query.toString());
    }

    @Test
    public void strayBeforeImeOnlyForAVirtualPrintableKeyOnTheUnchosenTerminal() {
        assertTrue(TermSearchRules.strayBeforeIme(true, false, true, true, 'a', false, false, false, false));
        assertFalse("bar closed", TermSearchRules.strayBeforeIme(false, false, true, true, 'a', false, false, false, false));
        assertFalse("terminal chosen (tap / key bar / keyboard button)", TermSearchRules.strayBeforeIme(true, true, true, true, 'a', false, false, false, false));
        assertFalse("terminal not focused", TermSearchRules.strayBeforeIme(true, false, false, true, 'a', false, false, false, false));
        assertFalse("physical keyboard: post-IME stray route as before", TermSearchRules.strayBeforeIme(true, false, true, false, 'a', false, false, false, false));
        assertFalse("Enter", TermSearchRules.strayBeforeIme(true, false, true, true, '\n', false, false, false, false));
        assertFalse("system", TermSearchRules.strayBeforeIme(true, false, true, true, 'a', true, false, false, false));
        assertFalse("Ctrl", TermSearchRules.strayBeforeIme(true, false, true, true, 'a', false, true, false, false));
        assertFalse("Alt", TermSearchRules.strayBeforeIme(true, false, true, true, 'a', false, false, true, false));
        assertFalse("Meta", TermSearchRules.strayBeforeIme(true, false, true, true, 'a', false, false, false, true));
    }

    @Test
    public void callerLineIsClassAndMethodOnly() {
        StackTraceElement[] st = {
            new StackTraceElement("com.lulabs.consolu.term.TerminalScreen", "lossCaller", "TerminalScreen.java", 12),
            new StackTraceElement("android.view.View", "clearFocus", "View.java", 345),
            new StackTraceElement("Top", "run", null, -1),
        };
        assertEquals("TerminalScreen.lossCaller < View.clearFocus < Top.run", TermSearchRules.callerLine(st, 14));
        assertEquals("TerminalScreen.lossCaller < View.clearFocus", TermSearchRules.callerLine(st, 2));
        assertEquals("?", TermSearchRules.callerLine(new StackTraceElement[0], 14));
        assertEquals("?", TermSearchRules.callerLine(null, 14));
        String line = TermSearchRules.callerLine(st, 14);
        assertFalse("no file names", line.contains(".java"));
        assertFalse("no line numbers", line.matches(".*\\d.*"));
    }
}

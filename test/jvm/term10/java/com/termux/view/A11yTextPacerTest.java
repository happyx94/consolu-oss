package com.termux.view;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import org.junit.Test;

/**
 * Lu Labs (Consolu 1.0, lane term10): terminal accessibility text. {@link A11yTextPacer} rules (JVM), plus a source
 * contract on TerminalView for dev-emu-vc36 O3 (after an in-app language switch the text read only "Terminal" until the
 * keyboard was shown): the view itself can't run on the JVM, so this pins the calls the fix relies on. The device check
 * (TalkBack, switch language in Settings, back to the terminal, swipe to it: reads the screen rows) stays C19's.
 */
public class A11yTextPacerTest {

    @Test
    public void firstChangeAppliesNowThenPacesWithOneTrailingRebuild() {
        A11yTextPacer p = new A11yTextPacer();
        assertEquals(A11yTextPacer.APPLY_NOW, p.onChange(10_000));
        p.applied(10_000);
        long d = p.onChange(10_016); // next frame of a flood
        assertEquals(234, d);
        assertTrue(p.isPending());
        for (long t = 10_032; t < 10_250; t += 16) assertEquals(A11yTextPacer.ALREADY_POSTED, p.onChange(t));
        p.applied(10_250); // the posted rebuild runs: reads the screen as it is then (current, not stale)
        assertFalse(p.isPending());
        assertEquals(250, p.onChange(10_250));
    }

    @Test
    public void quietScreenAppliesImmediately() {
        A11yTextPacer p = new A11yTextPacer();
        p.applied(5_000);
        assertEquals(A11yTextPacer.APPLY_NOW, p.onChange(5_251));
        assertEquals(A11yTextPacer.APPLY_NOW, p.onChange(5_250));
    }

    @Test
    public void cancelForgetsThePostedRebuild() {
        A11yTextPacer p = new A11yTextPacer();
        p.applied(1_000);
        assertTrue(p.onChange(1_100) > 0);
        p.cancel(); // input blocked / detached: the runnable was removed
        assertFalse(p.isPending());
        assertEquals(150, p.onChange(1_100)); // a later change posts again instead of waiting forever
    }

    @Test
    public void flood60HzForTwoSecondsRebuildsAtMostEvery250ms() {
        A11yTextPacer p = new A11yTextPacer();
        long due = -1;
        int rebuilds = 0;
        long last = Long.MIN_VALUE;
        for (long t = 0; t <= 2_000; t++) {
            if (due >= 0 && t >= due) {
                p.applied(t);
                assertTrue(t - last >= 250);
                last = t;
                rebuilds++;
                due = -1;
            }
            if (t % 16 == 0) {
                long d = p.onChange(t);
                if (d == A11yTextPacer.APPLY_NOW) {
                    p.applied(t);
                    assertTrue(last == Long.MIN_VALUE || t - last >= 250);
                    last = t;
                    rebuilds++;
                } else if (d > 0) {
                    due = t + d;
                }
            }
        }
        // 60 screen updates per second would have been 125 rebuilds; paced: one per 250 ms.
        assertTrue("rebuilds " + rebuilds, rebuilds >= 8 && rebuilds <= 9);
        assertTrue("never more than 250 ms behind", 2_000 - last <= 250);
    }

    private static String terminalViewSource() throws IOException {
        String root = System.getProperty("consolu.root", ".");
        File f = new File(root, "third_party/termux/terminal-view/src/main/java/com/termux/view/TerminalView.java");
        return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
    }

    private static String body(String src, String signature) {
        int i = src.indexOf(signature);
        assertTrue("missing " + signature, i >= 0);
        int open = src.indexOf('{', i), depth = 0;
        for (int k = open; k < src.length(); k++) {
            char c = src.charAt(k);
            if (c == '{') depth++;
            else if (c == '}' && --depth == 0) return src.substring(open, k + 1);
        }
        throw new AssertionError("unbalanced " + signature);
    }

    @Test
    public void terminalViewSourceContractForO3() throws IOException {
        String src = terminalViewSource();
        assertFalse("a11y state is followed live, not read once", src.contains("private final boolean mAccessibilityEnabled"));
        String update = body(src, "public void updateSize()");
        int emu = update.indexOf("mEmulator = mTermSession.getEmulator();");
        int apply = update.indexOf("applyAccessibilityText();");
        assertTrue("updateSize exposes the rows as soon as the emulator is known", emu >= 0 && apply > emu);
        assertTrue(body(src, "protected void onAttachedToWindow()").contains("addAccessibilityStateChangeListener"));
        assertTrue(body(src, "protected void onDetachedFromWindow()").contains("removeAccessibilityStateChangeListener"));
        assertTrue(body(src, "public boolean attachSession(TerminalSession session)").contains("applyAccessibilityText();"));
        String screen = body(src, "public void onScreenUpdated()");
        assertTrue("output paces the rebuild", screen.contains("scheduleAccessibilityText();"));
        assertFalse("no unpaced rebuild per batch", screen.contains("setContentDescription(getText())"));
        String apply2 = body(src, "public void applyAccessibilityText()");
        assertTrue("never while input is blocked", apply2.contains("mInputBlocked") && apply2.contains("mEmulator == null"));
        assertTrue(body(src, "public void setInputBlocked(boolean blocked)").contains("removeCallbacks(mA11yTextRunnable)"));
    }
}

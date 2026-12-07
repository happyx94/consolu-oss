package com.lulabs.consolu.term;

import com.termux.terminal.TerminalColors;
import com.termux.terminal.TerminalEmulator;
import com.termux.terminal.TerminalOutput;
import com.termux.terminal.TextStyle;

import junit.framework.TestCase;

import java.util.Locale;

/**
 * Lu Labs (Consolu 0.2 RC10, lane fix10b-core) — RC9-E12: a session that was already running under DARK, then shown on
 * a LIGHT terminal screen, must render LIGHT's default fg / cursor (it kept DARK's #D8DEE6 / #F4B544 = 1.31:1 / 1.76:1
 * on #FAFBFC). TerminalScreen.applyPaletteToSessions() = {@code theme.applyTo(null)} + {@code theme.rebase(emulator)}
 * for every attached session; this test drives exactly those two calls on a real Termux emulator. Measured ratios are
 * printed as "CONTRAST e12 ..." into build-term/test-report.txt.
 */
public class TermSessionPaletteTest extends TestCase {

    private static final int FG = TextStyle.COLOR_INDEX_FOREGROUND, BG = TextStyle.COLOR_INDEX_BACKGROUND,
        CURSOR = TextStyle.COLOR_INDEX_CURSOR;

    @Override protected void tearDown() {
        TermTheme.defaults(TermPalette.DARK).applyTo(null); // the global scheme is static: leave the default for other tests
    }

    public void testRunningDarkSessionTakesLightPalette() {
        TermTheme dark = TermTheme.defaults(TermPalette.DARK), light = TermTheme.defaults(TermPalette.LIGHT);
        dark.applyTo(null);
        TerminalEmulator emu = emulator();                     // the session started under DARK (e.g. the first screen)
        int[] c = emu.mColors.mCurrentColors;
        assertEquals(0xFFD8DEE6, c[FG]);

        light.applyTo(null);                                   // control: the old fix (global scheme only)
        double oldFg = TermPalette.contrast(c[FG], TermPalette.LIGHT.background);
        double oldCursor = TermPalette.contrast(c[CURSOR], TermPalette.LIGHT.background);
        assertEquals("old path leaves the dark fg", 0xFFD8DEE6, c[FG]);
        assertTrue(oldFg < 1.5 && oldCursor < 2.0);

        int changed = light.rebase(emu);                       // RC10: TerminalScreen.applyPaletteToSessions()
        assertTrue("slots changed: " + changed, changed >= 3); // fg, bg, cursor + every ANSI slot that differs
        assertEquals(TermPalette.LIGHT.foreground, c[FG]);
        assertEquals(TermPalette.LIGHT.cursor, c[CURSOR]);
        assertEquals(TermPalette.LIGHT.background, c[BG]);
        for (int i = 0; i < 16; i++) assertEquals("ansi " + i, TermPalette.LIGHT.ansi[i], c[i]);
        double fg = TermPalette.contrast(c[FG], c[BG]), cursor = TermPalette.contrast(c[CURSOR], c[BG]);
        assertTrue("fg " + fg, fg >= 4.5);
        assertTrue("cursor " + cursor, cursor >= 4.5);
        System.out.println(String.format(Locale.US,
            "CONTRAST e12 running-DARK session on LIGHT screen: before fg %.2f:1 cursor %.2f:1 -> after fg #%06X %.2f:1"
                + " cursor #%06X %.2f:1 on #%06X (slots changed %d)", oldFg, oldCursor, c[FG] & 0xFFFFFF, fg,
            c[CURSOR] & 0xFFFFFF, cursor, c[BG] & 0xFFFFFF, changed));

        assertEquals("idempotent", 0, light.rebase(emu));
        dark.applyTo(null);                                    // and back (Settings → terminal colours → Dark)
        dark.rebase(emu);
        assertEquals(TermPalette.DARK.foreground, c[FG]);
        assertEquals(TermPalette.DARK.cursor, c[CURSOR]);
        assertTrue(TermPalette.contrast(c[FG], c[BG]) >= 4.5);
    }

    public void testOscColoursSurviveThePaletteMove() {
        TermTheme dark = TermTheme.defaults(TermPalette.DARK), light = TermTheme.defaults(TermPalette.LIGHT);
        dark.applyTo(null);
        TerminalEmulator emu = emulator();
        // The shell set colour 1 (OSC 4) and the default fg (OSC 10); a full reset would wipe both.
        feed(emu, "\033]4;1;rgb:12/34/56\007\033]10;rgb:aa/bb/cc\007");
        int[] c = emu.mColors.mCurrentColors;
        assertEquals(0xFF123456, c[1]);
        assertEquals(0xFFAABBCC, c[FG]);
        light.applyTo(null);
        light.rebase(emu);
        assertEquals("OSC 4 colour kept", 0xFF123456, c[1]);
        assertEquals("OSC 10 fg kept", 0xFFAABBCC, c[FG]);
        assertEquals("untouched slots move", TermPalette.LIGHT.cursor, c[CURSOR]);
        assertEquals(TermPalette.LIGHT.background, c[BG]);
        assertEquals(TermPalette.LIGHT.ansi[2], c[2]);
        feed(emu, "\033]104\007\033]110\007");                   // OSC 104 / 110 reset now land on LIGHT
        assertEquals(TermPalette.LIGHT.ansi[1], c[1]);
        assertEquals(TermPalette.LIGHT.foreground, c[FG]);
    }

    public void testEmulatorFromTermuxDefaultsAlsoMoves() {
        // An emulator created before any Consolu screen set the scheme carries Termux's built-in defaults.
        TerminalColors.COLOR_SCHEME.mDefaultColors[FG] = 0xffffffff;
        TerminalColors.COLOR_SCHEME.mDefaultColors[BG] = 0xff000000;
        TerminalColors.COLOR_SCHEME.mDefaultColors[CURSOR] = 0xffffffff;
        TerminalEmulator emu = emulator();
        TermTheme light = TermTheme.defaults(TermPalette.LIGHT);
        light.applyTo(null);
        light.rebase(emu);
        int[] c = emu.mColors.mCurrentColors;
        assertEquals(TermPalette.LIGHT.foreground, c[FG]);
        assertEquals(TermPalette.LIGHT.background, c[BG]);
        assertEquals(TermPalette.LIGHT.cursor, c[CURSOR]);
    }

    private static TerminalEmulator emulator() {
        TerminalOutput out = new TerminalOutput() {
            @Override public void write(byte[] data, int offset, int count) { }
            @Override public void titleChanged(String oldTitle, String newTitle) { }
            @Override public void onCopyTextToClipboard(String text) { }
            @Override public void onPasteTextFromClipboard() { }
            @Override public void onBell() { }
            @Override public void onColorsChanged() { }
        };
        return new TerminalEmulator(out, 40, 10, 10, 20, 500, new BaseSessionClient());
    }

    private static void feed(TerminalEmulator e, String s) {
        byte[] b = s.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        e.append(b, b.length);
    }
}

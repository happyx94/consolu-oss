package com.termux.terminal;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;

import java.util.Random;

import org.junit.Test;

/**
 * Lu Labs (Consolu 1.0, lane term10, P-3): the TerminalRow scan checkpoint and the WcWidth BMP table change speed only.
 * Fuzzes the 1.0 {@link TerminalRow} against {@link RefTerminalRow} (verbatim vc38 copy): same text, char count, styles,
 * wrap / padding flags, column starts and exceptions after every operation (sequential and random writes of ASCII,
 * CJK, emoji, combining and zero-width characters, clears and copies), and WcWidth.width == widthUncached for every
 * code point.
 */
public class TerminalRowCheckpointTest {

    @Test
    public void wcwidthTableMatchesUpstreamForEveryCodePoint() {
        int checked = 0;
        for (int cp = -2; cp <= 0x10FFFF + 2; cp++) {
            int got = WcWidth.width(cp), want = WcWidth.widthUncached(cp);
            if (got != want) throw new AssertionError("U+" + Integer.toHexString(cp) + ": " + got + " != " + want);
            checked++;
        }
        assertEquals(0x110000 + 4, checked);
    }

    static int randomCodePoint(Random r) {
        int k = r.nextInt(100);
        if (k < 45) return 0x21 + r.nextInt(0x5E);
        if (k < 50) return ' ';
        if (k < 64) return 0x4E00 + r.nextInt(0x5200);
        if (k < 70) return 0x1F300 + r.nextInt(0x150);
        if (k < 78) return 0x0300 + r.nextInt(0x70);
        if (k < 83) return 0xAC00 + r.nextInt(0x2BA4);
        if (k < 88) return 0xA0 + r.nextInt(0x60);
        if (k < 91) return 0x200B + r.nextInt(5);
        if (k < 95) return 0xFF01 + r.nextInt(0x5E); // fullwidth forms
        return 0x10000 + r.nextInt(0x2000); // other non-BMP (mostly width 1)
    }

    static void same(String where, TerminalRow a, RefTerminalRow b) {
        assertEquals(where + " spaceUsed", b.getSpaceUsed(), a.getSpaceUsed());
        char[] ta = new char[a.getSpaceUsed()], tb = new char[b.getSpaceUsed()];
        System.arraycopy(a.mText, 0, ta, 0, ta.length);
        System.arraycopy(b.mText, 0, tb, 0, tb.length);
        assertArrayEquals(where + " text", tb, ta);
        assertArrayEquals(where + " style", b.mStyle, a.mStyle);
        assertEquals(where + " wrap", b.mLineWrap, a.mLineWrap);
        assertEquals(where + " widePad", b.mWidePad, a.mWidePad);
        assertEquals(where + " nonOne", b.mHasNonOneWidthOrSurrogateChars, a.mHasNonOneWidthOrSurrogateChars);
    }

    static void sameColumns(String where, TerminalRow a, RefTerminalRow b, int cols, Random r, boolean all) {
        if (all) {
            for (int c = 0; c <= cols; c++) assertEquals(where + " col " + c, b.findStartOfColumn(c), a.findStartOfColumn(c));
        } else {
            int c = r.nextInt(cols + 1);
            assertEquals(where + " col " + c, b.findStartOfColumn(c), a.findStartOfColumn(c));
        }
    }

    @Test
    public void fuzzAgainstVc38Row() {
        Random r = new Random(20261115L);
        int[] widths = {4, 7, 10, 80, 200};
        long ops = 0, throwsBoth = 0;
        for (int trial = 0; trial < 400; trial++) {
            int cols = widths[r.nextInt(widths.length)];
            TerminalRow a = new TerminalRow(cols, 0);
            RefTerminalRow b = new RefTerminalRow(cols, 0);
            TerminalRow a2 = new TerminalRow(cols, 0);
            RefTerminalRow b2 = new RefTerminalRow(cols, 0);
            int col = 0;
            for (int op = 0; op < 500; op++, ops++) {
                String where = "trial " + trial + " op " + op + " cols " + cols;
                int k = r.nextInt(1000);
                if (k < 8) {
                    long st = r.nextInt(5);
                    a.clear(st);
                    b.clear(st);
                    col = 0;
                } else if (k < 20) {
                    int x1 = r.nextInt(cols), x2 = x1 + r.nextInt(cols - x1 + 1), dx = r.nextInt(cols - (x2 - x1) + 1);
                    boolean self = r.nextBoolean();
                    Throwable ea = null, eb = null;
                    try {
                        if (self) a.copyInterval(a, x1, x2, dx); else a.copyInterval(a2, x1, x2, dx);
                    } catch (RuntimeException e) {
                        ea = e;
                    }
                    try {
                        if (self) b.copyInterval(b, x1, x2, dx); else b.copyInterval(b2, x1, x2, dx);
                    } catch (RuntimeException e) {
                        eb = e;
                    }
                    assertEquals(where + " copy throws", eb == null ? null : eb.getClass(), ea == null ? null : ea.getClass());
                } else if (k < 40) {
                    // write into the second row (copy source)
                    int c2 = r.nextInt(cols), cp = randomCodePoint(r);
                    if (WcWidth.width(cp) == 2 && c2 == cols - 1) cp = 'w';
                    try {
                        a2.setChar(c2, cp, 1);
                    } catch (RuntimeException ignored) {
                    }
                    try {
                        b2.setChar(c2, cp, 1);
                    } catch (RuntimeException ignored) {
                    }
                } else {
                    int cp = randomCodePoint(r);
                    int w = WcWidth.width(cp);
                    if (r.nextInt(100) < 25) col = r.nextInt(cols);
                    if (col >= cols) col = 0;
                    if (w == 2 && col == cols - 1 && r.nextInt(10) > 0) col = 0; // mostly what the emulator does (wrap)
                    long st = r.nextInt(7);
                    Throwable ea = null, eb = null;
                    try {
                        a.setChar(col, cp, st);
                    } catch (RuntimeException e) {
                        ea = e;
                    }
                    try {
                        b.setChar(col, cp, st);
                    } catch (RuntimeException e) {
                        eb = e;
                    }
                    assertEquals(where + " setChar(" + col + ", U+" + Integer.toHexString(cp) + ") throws",
                        eb == null ? null : eb.getClass(), ea == null ? null : ea.getClass());
                    if (ea != null) throwsBoth++;
                    if (w > 0) col += w;
                }
                same(where, a, b);
                sameColumns(where, a, b, cols, r, op % 25 == 0);
            }
        }
        assertEquals(400L * 500L, ops);
        System.out.println("TerminalRowCheckpointTest: " + ops + " operations identical to vc38 (" + throwsBoth + " identical throws)");
    }
}

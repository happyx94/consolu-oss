package com.lulabs.consolu.term;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.lulabs.consolu.term10.FloodBench;
import com.termux.terminal.TerminalBuffer;
import com.termux.terminal.TerminalEmulator;
import com.termux.view.OverlayRows;

import java.nio.charset.StandardCharsets;
import java.util.Locale;

import org.junit.Test;

/**
 * Lu Labs (Consolu 1.2, term12): the find bar's pure rules (TermSearchRules), the split-screen budget cap
 * (ScrollbackBudget.viewedCap), the theme highlight colours (TermSearch / TermPalette, UX45-9) and the onDraw top-row
 * clamp against a real trimmed buffer (SEC45-1 test gap). PURE mode: no android.*.
 * <p>
 * Widths in the layout cases are a dp model (density 1): margins 8 + 8, bar padding 12 + 4, 48 dp controls; text widths
 * estimated for Roboto (15 sp hint 「Search in terminal」 ≈ 124 dp, 「Search」 ≈ 44 dp, 13 sp 「10000 / 10000+」 ≈ 93 dp
 * + 12 padding, 「99 / 999」 ≈ 50 dp + 8, 「Aa」 ≈ 18 dp) and ×1.3 at Largest (TermTextScale.CHIP_MAX). Model numbers, not
 * device measurements: the device checks are in the design notes.
 */
public class TermSearchRulesTest {

    // ------------------------------------------------------------------ E46-3

    @Test
    public void preImeTakesPrintableKeysOnlyBeforeTheKeyboardBinds() {
        assertTrue("x before bind, 10 ms after open", TermSearchRules.preImeTakes(false, 10, 'x', false, false, false, false));
        assertTrue("中 before bind", TermSearchRules.preImeTakes(false, 300, '中', false, false, false, false));
        assertTrue("space before bind", TermSearchRules.preImeTakes(false, 0, ' ', false, false, false, false));
        assertTrue("at the grace limit", TermSearchRules.preImeTakes(false, TermSearchRules.IME_BIND_GRACE_MS, 'y', false, false, false, false));
        assertFalse("bound → the keyboard's", TermSearchRules.preImeTakes(true, 10, 'x', false, false, false, false));
        assertFalse("after the grace window", TermSearchRules.preImeTakes(false, TermSearchRules.IME_BIND_GRACE_MS + 1, 'x', false, false, false, false));
        assertFalse("not armed", TermSearchRules.preImeTakes(false, -1, 'x', false, false, false, false));
        assertFalse("Enter (unicode \\n)", TermSearchRules.preImeTakes(false, 10, '\n', false, false, false, false));
        assertFalse("Esc (0x1b)", TermSearchRules.preImeTakes(false, 10, 0x1b, false, false, false, false));
        assertFalse("not printable (0)", TermSearchRules.preImeTakes(false, 10, 0, false, false, false, false));
        assertFalse("system key", TermSearchRules.preImeTakes(false, 10, 'x', true, false, false, false));
        assertFalse("Ctrl", TermSearchRules.preImeTakes(false, 10, 'x', false, true, false, false));
        assertFalse("Alt", TermSearchRules.preImeTakes(false, 10, 'x', false, false, true, false));
        assertFalse("Meta", TermSearchRules.preImeTakes(false, 10, 'x', false, false, false, true));
    }

    /** E46-3 model: 「xyz」 typed while the keyboard restarts: every key is taken in order, none lost, none to the shell. */
    @Test
    public void typeAheadKeepsEveryCharacterInOrder() {
        StringBuilder query = new StringBuilder(), shell = new StringBuilder();
        long[] at = {5, 40, 90};
        String typed = "xyz";
        boolean bound = false;
        for (int i = 0; i < typed.length(); i++) {
            if (i == 2) bound = true; // the keyboard binds before the 3rd key: it then types into the field itself
            char ch = typed.charAt(i);
            if (TermSearchRules.preImeTakes(bound, at[i], ch, false, false, false, false)) query.append(ch);
            else if (bound) query.append(ch); // the IME commits into the field's (live) connection
            else shell.append(ch);
        }
        assertEquals("xyz", query.toString());
        assertEquals("", shell.toString());
    }

    // ------------------------------------------------------------------ SEC45C-3

    @Test
    public void strayTextKeepsPrintableCodePointsInOrder() {
        assertArrayEquals(new int[]{'a', 'b', 'c'}, TermSearchRules.strayText("abc"));
        assertArrayEquals("controls dropped", new int[]{'a', 'b'}, TermSearchRules.strayText("a\u001b\rb\n"));
        int[] cjk = TermSearchRules.strayText("中文😀");
        assertEquals("surrogate pair = one code point", 3, cjk.length);
        assertEquals(0x1F600, cjk[2]);
        assertEquals(0, TermSearchRules.strayText(null).length);
        assertEquals(0, TermSearchRules.strayText("").length);
    }

    // ------------------------------------------------------------------ SEC45C-2 / N3

    @Test
    public void terminalChosenOnlyWhenTheFieldLostFocus() {
        assertTrue("tap moved focus to the terminal", TermSearchRules.terminalChosen(true, false));
        assertFalse("tap, field kept focus (IME up) → guard stays on", TermSearchRules.terminalChosen(true, true));
        assertFalse("not requested", TermSearchRules.terminalChosen(false, false));
        assertFalse("not requested, field focused", TermSearchRules.terminalChosen(false, true));
    }

    // ------------------------------------------------------------------ E46-1 / UX45B-3

    /** dp model of TermSearchBar.prepare (see the class note). */
    private static String layoutFor(float screenDp, float scale) {
        float inner = screenDp - 16 - 16;
        float widest = 93 * scale + 12, hint = 124 * scale + 4, shortHint = 44 * scale + 4, typical = 50 * scale + 8, aa = 18 * scale;
        boolean full = TermTextScale.stackSearchBar(inner, Math.max(48, aa + 20) + 144, widest, Math.max(120, hint));
        if (!full) return "full";
        for (int dp : new int[]{48, TermSearchRules.COMPACT_CONTROL_DP, 40}) {
            float fixed = Math.max(dp, aa + 20) + 3 * dp;
            int l = TermSearchRules.barLayout(true, inner, fixed, typical, TermSearchRules.COMPACT_TYPE_MIN_DP, shortHint);
            if (l == TermSearchRules.ROW_COMPACT) {
                boolean sh = TermSearchRules.shortHint(l, inner, fixed, hint);
                return "compact" + dp + (sh ? "+short" : "");
            }
        }
        return "stacked";
    }

    @Test
    public void oneRowOnPortraitPhonesTwoRowsOnlyAsFallback() {
        StringBuilder t = new StringBuilder("## Find bar layout (TermSearchRulesTest, dp model)\n\n| width | Default | Largest |\n|---|---|---|\n");
        for (int w : new int[]{280, 320, 360, 393, 412, 600}) {
            t.append(String.format(Locale.ROOT, "| %d dp | %s | %s |%n", w, layoutFor(w, 1f), layoutFor(w, 1.3f)));
        }
        System.out.print(t);
        FloodBench.appendOut(t.toString());
        assertEquals("360 Default: one compact row, 48 dp", "compact48", layoutFor(360, 1f));
        assertEquals("360 Largest: one compact row, 48 dp, short hint", "compact48+short", layoutFor(360, 1.3f));
        assertEquals("393 Default", "compact48", layoutFor(393, 1f));
        assertEquals("393 Largest: the full hint still fits", "compact48", layoutFor(393, 1.3f));
        assertEquals("600 dp: the full row", "full", layoutFor(600, 1f));
        assertEquals("280 dp split screen: two rows (fallback)", "stacked", layoutFor(280, 1f));
        assertEquals("not measured → full (re-decided later)", TermSearchRules.ROW_FULL, TermSearchRules.barLayout(true, 0f, 100, 50, 48, 40));
        assertEquals("full row fits → full", TermSearchRules.ROW_FULL, TermSearchRules.barLayout(false, 900f, 100, 50, 48, 40));
        assertTrue("compact controls never under 40 dp", TermSearchRules.COMPACT_CONTROL_DP >= 40);
    }

    // ------------------------------------------------------------------ 1.2 fix52 (ux-vc47 UX47-1)

    /**
     * dp model of TermSearchBar.showCount on the compact row: widths for Roboto 13 sp (digit 7.3, space 3.2, "/" 5.3, "K" 8.1,
     * "+" 7.4, CJK 13 dp; ×1.3 at Largest) + 8 dp padding. Returns e.g. "compact44 short" / "compact48 full" / "stacked".
     */
    private static float w13(String s, float scale) {
        float w = 0;
        for (char ch : s.toCharArray()) {
            if (ch >= '0' && ch <= '9') w += 7.3f;
            else if (ch == ' ') w += 3.2f;
            else if (ch == '/') w += 5.3f;
            else if (ch == 'K') w += 8.1f;
            else if (ch == '+') w += 7.4f;
            else w += 13f;
        }
        return w * scale + 8;
    }

    private static String countFor(float screenDp, float scale, String full, String shortText) {
        float inner = screenDp - 16 - 16, aa = 18 * scale;
        int[] sizes = {48, TermSearchRules.COMPACT_CONTROL_DP, 40};
        float[] fixed = new float[sizes.length];
        for (int i = 0; i < sizes.length; i++) fixed[i] = Math.max(sizes[i], aa + 20) + 3 * sizes[i];
        int plan = TermSearchRules.compactCountPlan(inner, fixed, 0, w13(full, scale), shortText == null ? Float.MAX_VALUE : w13(shortText, scale),
            TermSearchRules.COMPACT_TYPE_MIN_DP);
        if (plan < 0) return "stacked";
        int mode = plan % TermSearchRules.PLAN_SIZE;
        return "compact" + sizes[plan / TermSearchRules.PLAN_SIZE] + (mode == TermSearchRules.COUNT_SHORT ? " short" : " full");
    }

    @Test
    public void wideCountKeeps48dpForTheQuery() {
        StringBuilder t = new StringBuilder("## Compact count (TermSearchRulesTest, dp model, fix52 UX47-1)\n\n| width | count | Default | Largest |\n|---|---|---|---|\n");
        String[][] counts = {{"523 / 10000+", "523 / 10K+"}, {"523 / 10000+", "523 / 1萬+"}, {"99 / 999", null}, {"5234 / 10000+", "5234 / 10K+"}};
        for (int w : new int[]{360, 393}) for (String[] c : counts)
            t.append(String.format(Locale.ROOT, "| %d dp | %s → %s | %s | %s |%n", w, c[0], c[1], countFor(w, 1f, c[0], c[1]), countFor(w, 1.3f, c[0], c[1])));
        System.out.print(t);
        FloodBench.appendOut(t.toString());
        assertEquals("360 Default, 523 / 10000+: as it is", "compact48 full", countFor(360, 1f, "523 / 10000+", "523 / 10K+"));
        assertEquals("360 Largest EN: shortened (10K+), 44 dp controls", "compact" + TermSearchRules.COMPACT_CONTROL_DP + " short",
            countFor(360, 1.3f, "523 / 10000+", "523 / 10K+"));
        assertEquals("360 Largest zh: 1萬+ fits at 48 dp", "compact48 short", countFor(360, 1.3f, "523 / 10000+", "523 / 1萬+"));
        assertEquals("360 Largest typical count: unchanged", "compact48 full", countFor(360, 1.3f, "99 / 999", null));
        assertEquals("393 Largest EN: the full count still leaves 48 dp", "compact48 full", countFor(393, 1.3f, "523 / 10000+", "523 / 10K+"));
        // the rules themselves
        assertEquals(TermSearchRules.COUNT_FULL, TermSearchRules.compactCount(200, 100, 60, 48));
        assertEquals(TermSearchRules.COUNT_SHORT, TermSearchRules.compactCount(120, 100, 60, 48));
        assertEquals(TermSearchRules.COUNT_STACK, TermSearchRules.compactCount(100, 100, 60, 48));
        assertEquals("negative room → stack", TermSearchRules.COUNT_STACK, TermSearchRules.compactCount(-5, 10, 10, 48));
        assertEquals("not measured → current size, full", 1 * TermSearchRules.PLAN_SIZE + TermSearchRules.COUNT_FULL,
            TermSearchRules.compactCountPlan(0f, new float[]{192, 176, 160}, 1, 500, 400, 48));
        assertEquals("nothing fits → two rows", -1, TermSearchRules.compactCountPlan(200f, new float[]{192, 176, 160}, 0, 500, 400, 48));
        assertEquals("never back up to a larger size", -1, TermSearchRules.compactCountPlan(260f, new float[]{100, 176, 250}, 1, 200, 100, 48));
        assertEquals("under 1,000 → exact", 0, TermSearchRules.shortTotalUnit(999, true));
        assertEquals("EN thousands", 1000, TermSearchRules.shortTotalUnit(10000, false));
        assertEquals("zh 千 under 10,000", 1000, TermSearchRules.shortTotalUnit(9999, true));
        assertEquals("zh 萬 from 10,000", 10000, TermSearchRules.shortTotalUnit(10000, true));
    }

    @Test
    public void crowdedKeepsThreeRowsMarker() {
        assertTrue(TermSearchRules.MIN_TERMINAL_ROWS >= 3);
    }

    @Test
    public void crowdedKeepsThreeRows() {
        assertTrue("55 px terminal, 40 px cells (E46-1) → 1 row → crowded", TermSearchRules.crowded(55, 40));
        assertTrue("2 rows", TermSearchRules.crowded(119, 40));
        assertFalse("3 rows", TermSearchRules.crowded(120, 40));
        assertFalse("not measured", TermSearchRules.crowded(10, 0));
        assertTrue("negative room = 0 rows", TermSearchRules.crowded(-30, 40));
        assertEquals(3, TermSearchRules.MIN_TERMINAL_ROWS);
    }

    // ------------------------------------------------------------------ UX45-10

    @Test
    public void trimNoticeOncePerBurst() {
        TermSearchRules.TrimNotice n = new TermSearchRules.TrimNotice();
        assertFalse("nothing dropped = no trim", n.onTrim(1_000, 0));
        assertTrue("first trim", n.onTrim(1_000, 1));
        assertFalse("same burst (+5 s)", n.onTrim(6_000, 1));
        assertFalse("same burst, chained (+29 s after the last)", n.onTrim(35_000, 1));
        assertTrue("a new burst (> 30 s quiet)", n.onTrim(35_000 + TermSearchRules.TRIM_BURST_MS + 1, 1));
        n.reset();
        assertTrue("after reset", n.onTrim(70_000, 1));
        assertTrue("clock went back (reboot of uptime) → new burst", n.onTrim(10, 1));
    }

    // ------------------------------------------------------------------ SEC45B-3

    @Test
    public void viewedCapKeepsTheSecondScreensRows() {
        int share = ScrollbackBudget.backgroundShare(8, true); // 30,000 / 7 = 4,285
        assertEquals(4285, share);
        assertEquals("scrolled 6,000 back on a 40-row screen", 6080, ScrollbackBudget.viewedCap(share, 6000, 40));
        assertEquals("at the bottom: the share already covers it", share, ScrollbackBudget.viewedCap(share, 0, 40));
        assertEquals("bounded by FOREGROUND_ROWS", ScrollbackBudget.FOREGROUND_ROWS, ScrollbackBudget.viewedCap(share, 50_000, 40));
        assertEquals("never lowers a cap", 9000, ScrollbackBudget.viewedCap(9000, 10, 40));
        int many = ScrollbackBudget.backgroundShare(100, true); // floor 500
        assertEquals(500, many);
        assertEquals("floor share, viewed 800 back", 880, ScrollbackBudget.viewedCap(many, 800, 40));
    }

    // ------------------------------------------------------------------ UX45-9

    @Test
    public void lightHighlightsStandOutFromTheLightTerminal() {
        StringBuilder t = new StringBuilder("## Highlight pairs (TermSearchRulesTest, UX45-9)\n\n| palette | pair | ratio | bar |\n|---|---|---|---|\n");
        for (TermPalette p : new TermPalette[]{TermPalette.DARK, TermPalette.LIGHT}) {
            int[] c = p.dark ? TermSearch.darkColors() : TermSearch.lightColors();
            double[] r = {TermPalette.contrast(c[1], c[0]), TermPalette.contrast(c[3], c[2]), TermPalette.contrast(c[0], p.background),
                TermPalette.contrast(c[2], p.background)};
            String[] n = {"match text on match bg", "current text on current bg", "match bg vs terminal bg", "current bg vs terminal bg"};
            double[] bar = {4.5, 4.5, 3, 3};
            for (int i = 0; i < 4; i++) {
                t.append(String.format(Locale.ROOT, "| %s | %s | %.2f | %.1f |%n", p.name, n[i], r[i], bar[i]));
                assertTrue(p.name + " " + n[i] + " " + r[i], r[i] >= bar[i]);
            }
            double cm = TermPalette.contrast(c[2], c[0]);
            t.append(String.format(Locale.ROOT, "| %s | current vs match bg (info) | %.2f | – |%n", p.name, cm));
        }
        System.out.print(t);
        FloodBench.appendOut(t.toString());
        TermSearch s = new TermSearch();
        s.setColors(new int[]{1, 2, 3, 4});
        assertArrayEquals(new int[]{1, 2, 3, 4}, s.colors());
        s.setColors(null);
        assertArrayEquals("null keeps", new int[]{1, 2, 3, 4}, s.colors());
        s.setColors(new int[]{9});
        assertArrayEquals("short keeps", new int[]{1, 2, 3, 4}, s.colors());
    }

    // ------------------------------------------------------------------ SEC45-1 test gap

    /**
     * SEC45-1: onDraw's clamp against a REAL buffer after a trim: a view scrolled into rows the trim dropped draws from the
     * oldest row still held (no TerminalBuffer.externalToInternalRow throw), a selection on dropped rows is lost, and the
     * rows still held stay where they were (no snap to the bottom).
     */
    @Test
    public void drawClampAfterARealTrim() {
        TerminalEmulator e = FloodBench.emulator(80, 24, 2000);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 1500; i++) sb.append("row ").append(i).append("\r\n");
        byte[] b = sb.toString().getBytes(StandardCharsets.UTF_8);
        e.append(b, b.length);
        TerminalBuffer buf = e.getScreen();
        int before = buf.getActiveTranscriptRows();
        assertTrue("scrollback filled: " + before, before > 1000);
        int topRow = -1200; // the view was 1,200 rows back
        int selY1 = -1100;
        int dropped = e.trimTranscript(500);
        assertTrue("trim dropped rows: " + dropped, dropped > 0);
        int active = buf.getActiveTranscriptRows();
        assertTrue("kept ≤ 500: " + active, active <= 500);
        int top = OverlayRows.clampTopRow(topRow, active, 0);
        assertEquals("draws from the oldest row held", -active, top);
        for (int row = top; row < top + 24; row++) buf.externalToInternalRow(row); // would throw above the oldest row
        assertTrue("selection on dropped rows is lost", OverlayRows.selectionLost(selY1, active));
        assertFalse("a selection still held is kept", OverlayRows.selectionLost(-active, active));
        assertEquals("a top row still held stays (no snap)", -100, OverlayRows.clampTopRow(-100, active, 0));
        assertEquals("the live bottom stays", 0, OverlayRows.clampTopRow(0, active, 0));
    }
}

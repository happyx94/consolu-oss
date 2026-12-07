package com.lulabs.consolu.term;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import com.lulabs.consolu.term10.FloodBench;
import com.termux.terminal.TerminalBuffer;
import com.termux.terminal.TerminalEmulator;
import com.termux.terminal.TerminalSession;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

/**
 * Lu Labs (Consolu 1.1, term11, SEC39-1): TermSessions applies the app-wide scrollback budget to real sessions and
 * trims them on onTrimMemory: 3 sessions × 200 columns stay within the budget; 6 sessions are cut to their share; the
 * foreground session (its screen, its scrollback, the rows its view is scrolled into) is untouched; the trimmed
 * emulators stay consistent (screen text identical before / after). Full mode only (TerminalSession + transports).
 */
public class TermSessionsBudgetTest {

    static final int COLS = 200, ROWS = 24;
    private final List<String> ids = new ArrayList<>();

    @Before
    public void setUp() {
        TermSessions.resetForTests();
        TermSessions.sTestExecutor = Runnable::run;
    }

    @After
    public void tearDown() {
        TermSessions.resetForTests();
        TermSessions.sTestExecutor = null;
    }

    private TerminalSession open(String id) {
        BytePipe in = new BytePipe(1024), out = new BytePipe(1024);
        TerminalSession s = TermSessions.obtain(id, new StreamTerminalTransport(in.in, out.out, null, null));
        s.updateSize(COLS, ROWS, 10, 20);
        ids.add(id);
        return s;
    }

    static void fill(TerminalSession s, String tag, int lines) {
        TerminalEmulator e = s.getEmulator();
        StringBuilder sb = new StringBuilder();
        for (int i = 1; i <= lines; i++) {
            sb.setLength(0);
            sb.append(tag).append(' ').append(i).append(' ');
            while (sb.length() < COLS - 1) sb.append('.');
            sb.append("\r\n");
            byte[] b = sb.toString().getBytes(StandardCharsets.US_ASCII);
            e.append(b, b.length);
        }
        byte[] p = "$ ".getBytes(StandardCharsets.US_ASCII);
        e.append(p, p.length);
    }

    static String screen(TerminalSession s) {
        TerminalEmulator e = s.getEmulator();
        return e.getScreen().getSelectedText(0, 0, e.mColumns, e.mRows - 1);
    }

    static int totalCapacity(TerminalSession... ss) {
        int n = 0;
        for (TerminalSession s : ss) n += s.getEmulator().getTranscriptRows();
        return n;
    }

    static int totalHeld(TerminalSession... ss) {
        int n = 0;
        for (TerminalSession s : ss) n += s.getEmulator().getScreen().getActiveRows();
        return n;
    }

    static final class View implements TermSessions.ViewState {
        TerminalSession shown;
        int scrolledBack;
        boolean selecting;
        int trimmedCalls;

        @Override public TerminalSession shownSession() { return shown; }
        @Override public int scrolledBackRows() { return scrolledBack; }
        @Override public boolean isSelectingText() { return selecting; }
        @Override public void onScrollbackTrimmed() { trimmedCalls++; }
    }

    @Test
    public void foregroundCapIsTheOnePointZeroPerSessionCap() {
        assertEquals(TerminalScreen.DEFAULT_TRANSCRIPT_ROWS, ScrollbackBudget.FOREGROUND_ROWS);
    }

    @Test
    public void threeSessionsAtTwoHundredColumnsStayWithinTheBudget() {
        TerminalSession a = open("a"), b = open("b"), c = open("c");
        TermSessions.onShown(b);
        for (TerminalSession s : new TerminalSession[]{a, b, c}) fill(s, "x", 12_000);
        assertTrue(totalCapacity(a, b, c) <= ScrollbackBudget.TOTAL_ROWS);
        assertTrue(totalHeld(a, b, c) <= ScrollbackBudget.TOTAL_ROWS);
        assertEquals(10_000, b.getEmulator().getTranscriptRows());
        assertEquals("3 sessions: nobody is cut (fits 3 × 10,000)", 30_000, totalHeld(a, b, c));
        report("3 sessions × 200 cols", a, b, c);
    }

    @Test
    public void sixSessionsAreCutToTheirShareForegroundUntouched() {
        TerminalSession[] s = new TerminalSession[6];
        for (int i = 0; i < 6; i++) s[i] = open("s" + i);
        TermSessions.onShown(s[0]);
        for (int i = 0; i < 6; i++) fill(s[i], "s" + i, 12_000);
        assertEquals(10_000, s[0].getEmulator().getTranscriptRows());
        for (int i = 1; i < 6; i++) assertEquals(6_000, s[i].getEmulator().getTranscriptRows());
        assertTrue(totalHeld(s) <= ScrollbackBudget.TOTAL_ROWS);
        assertEquals(10_000 + 5 * 6_000, totalHeld(s));

        // Switching the foreground: the old one shrinks to its share keeping its newest rows + screen, byte-identical.
        TerminalBuffer old = s[0].getEmulator().getScreen();
        String screen0 = screen(s[0]);
        int cr = s[0].getEmulator().getCursorRow(), cc = s[0].getEmulator().getCursorCol();
        String newest0 = old.getSelectedText(0, -5_976, COLS, -1);
        TerminalBuffer nb = s[5].getEmulator().getScreen();
        String screen5 = screen(s[5]);
        String all5 = nb.getTranscriptText();
        TermSessions.onShown(s[5]);
        assertEquals(6_000, s[0].getEmulator().getTranscriptRows());
        assertEquals(10_000, s[5].getEmulator().getTranscriptRows());
        assertEquals(screen0, screen(s[0]));
        assertEquals(cr, s[0].getEmulator().getCursorRow());
        assertEquals(cc, s[0].getEmulator().getCursorCol());
        assertEquals(newest0, old.getSelectedText(0, -5_976, COLS, -1));
        assertEquals("the new foreground grows without losing anything", all5, nb.getTranscriptText());
        assertEquals(screen5, screen(s[5]));
        assertTrue(totalCapacity(s) <= ScrollbackBudget.TOTAL_ROWS);
        fill(s[5], "more", 6_000);
        assertEquals(10_000 - ROWS, nb.getActiveTranscriptRows());
        assertTrue(totalHeld(s) <= ScrollbackBudget.TOTAL_ROWS);
        report("6 sessions × 200 cols", s);

        // Closing sessions gives the share back (no reflow, nothing lost).
        TermSessions.forget("s1");
        TermSessions.forget("s2");
        assertEquals("4 left: 10,000 each again", 10_000, s[3].getEmulator().getTranscriptRows());
    }

    @Test
    public void trimTouchesBackgroundFirstAndNeverTheRowsOnScreen() {
        TerminalSession fg = open("fg"), b1 = open("b1"), b2 = open("b2");
        TerminalSession idle = TermSessions.obtain("idle", new StreamTerminalTransport(new BytePipe(16).in, new BytePipe(16).out, null, null));
        TermSessions.onShown(b1);
        TermSessions.onShown(b2);
        TermSessions.onShown(fg);
        for (TerminalSession s : new TerminalSession[]{fg, b1, b2}) fill(s, "t", 12_000);
        View v = new View();
        v.shown = fg;
        v.scrolledBack = 3_000;
        TermSessions.setViewState(v);
        TerminalBuffer fb = fg.getEmulator().getTranscriptRows() > 0 ? fg.getEmulator().getScreen() : null;
        assertNotNull(fb);
        String fgAll = fb.getTranscriptText();
        String b1Screen = screen(b1);

        // App visible, memory getting low: background only.
        int d = TermSessions.trim(ScrollbackBudget.TRIM_RUNNING_LOW);
        assertEquals(2 * (10_000 - ROWS - 2_000), d);
        assertEquals(2_000, b1.getEmulator().getScreen().getActiveTranscriptRows());
        assertEquals(b1Screen, screen(b1));
        assertEquals("foreground untouched while visible", fgAll, fb.getTranscriptText());
        // fix48 (SEC45-5): only background rows were dropped, so the foreground's screen isn't told (it kept its place).
        assertEquals(0, v.trimmedCalls);
        assertSame("a never-started session has nothing to trim", null, idle.getEmulator());

        // UI hidden: background again (already below 2,000 → nothing), foreground still untouched.
        assertEquals(0, TermSessions.trim(ScrollbackBudget.TRIM_UI_HIDDEN));
        assertEquals(fgAll, fb.getTranscriptText());

        // Backgrounded, critical: the foreground keeps the rows its view is scrolled into + a screen above.
        String viewRows = fb.getSelectedText(0, -3_000, COLS, -3_000 + ROWS - 1);
        v.selecting = true;
        TermSessions.trim(ScrollbackBudget.TRIM_COMPLETE);
        assertEquals("never while the user selects text there", fgAll, fb.getTranscriptText());
        v.selecting = false;
        TermSessions.trim(ScrollbackBudget.TRIM_COMPLETE);
        assertEquals(3_000 + ROWS, fb.getActiveTranscriptRows());
        assertEquals("the rows on screen in the view are still there", viewRows,
            fb.getSelectedText(0, -3_000, COLS, -3_000 + ROWS - 1));
        assertEquals(200, b2.getEmulator().getScreen().getActiveTranscriptRows());
        assertEquals("capacity is kept: the session can fill up again", 10_000, fg.getEmulator().getTranscriptRows());
        assertEquals(ScrollbackBudget.TRIM_COMPLETE, TermSessions.sLastTrimLevel);
        assertTrue(TermSessions.sTrimDropped > 0);
    }

    /**
     * fix48b (review-sec-vc45 SEC45-1 b): every attached screen is told when ITS session loses rows — a trim of a
     * background session shown on a second screen reaches that screen, not the foreground one; that screen's own scroll
     * position + a screen above are kept (it doesn't snap), and nothing is cut while it selects text.
     */
    @Test
    public void trimTellsEveryAttachedScreenOfItsOwnSession() {
        TerminalSession fg = open("fg"), b1 = open("b1"), b2 = open("b2");
        TermSessions.onShown(b1);
        TermSessions.onShown(b2);
        TermSessions.onShown(fg);
        for (TerminalSession s : new TerminalSession[]{fg, b1, b2}) fill(s, "m", 12_000);
        View vf = new View(), v1 = new View(), v2 = new View();
        vf.shown = fg;
        v1.shown = b1;
        v1.scrolledBack = 5_000;
        v2.shown = b2;
        v2.selecting = true;
        TermSessions.setViewState(vf);
        TermSessions.setViewState(v1);
        TermSessions.setViewState(v2);
        TermSessions.setViewState(v1); // re-registering moves it, never adds a second copy
        assertEquals(3, TermSessions.viewCount());
        TerminalBuffer bb1 = b1.getEmulator().getScreen();
        String b1Viewed = bb1.getSelectedText(0, -5_000, COLS, -5_000 + ROWS - 1);
        String b2All = b2.getEmulator().getScreen().getTranscriptText();
        int d = TermSessions.trim(ScrollbackBudget.TRIM_RUNNING_LOW);
        assertEquals("b1 keeps its viewed rows + a screen", 5_000 + ROWS, bb1.getActiveTranscriptRows());
        assertEquals("b1's second screen still shows the same rows (no snap)", b1Viewed,
            bb1.getSelectedText(0, -5_000, COLS, -5_000 + ROWS - 1));
        assertEquals("b2 is selecting on its screen: untouched", b2All, b2.getEmulator().getScreen().getTranscriptText());
        assertEquals((10_000 - ROWS) - (5_000 + ROWS), d);
        assertEquals("b1's screen told once", 1, v1.trimmedCalls);
        assertEquals("b2's screen: nothing cut, not told", 0, v2.trimmedCalls);
        assertEquals("the foreground's screen: nothing cut, not told", 0, vf.trimmedCalls);
        TermSessions.clearViewState(v1);
        assertEquals(2, TermSessions.viewCount());
        TermSessions.trim(ScrollbackBudget.TRIM_COMPLETE);
        assertEquals("a detached screen is never told again", 1, v1.trimmedCalls);
    }

    /** fix48b (SEC45-1 b): a budget cut (rebalance on a foreground switch) tells the screens of the cut session only. */
    @Test
    public void rebalanceTellsTheScreensOfTheCutSession() {
        TerminalSession[] s = new TerminalSession[6];
        for (int i = 0; i < 6; i++) s[i] = open("r" + i);
        TermSessions.onShown(s[0]);
        for (int i = 0; i < 6; i++) fill(s[i], "r" + i, 12_000);
        View a = new View(), a2 = new View(), b = new View();
        a.shown = s[0];
        a2.shown = s[0]; // two screens on the same session (split screen): both told
        b.shown = s[3];
        TermSessions.setViewState(a);
        TermSessions.setViewState(a2);
        TermSessions.setViewState(b);
        TermSessions.onShown(s[5]); // s[0] 10,000 → 6,000: cut; s[5] grows; s[3] unchanged
        assertEquals(6_000, s[0].getEmulator().getTranscriptRows());
        assertEquals(1, a.trimmedCalls);
        assertEquals(1, a2.trimmedCalls);
        assertEquals("s[3] lost nothing", 0, b.trimmedCalls);
    }

    private static void report(String label, TerminalSession... ss) {
        long rows = 0, alloc = 0;
        for (TerminalSession s : ss) {
            rows += s.getEmulator().getScreen().getActiveRows();
            alloc += s.getEmulator().getScreen().allocatedRows();
        }
        long model = FloodBench.rowBytesModel(COLS);
        long vc44Rows = (long) ss.length * TerminalScreen.DEFAULT_TRANSCRIPT_ROWS;
        String t = String.format(Locale.ROOT, "| %s | %d | %.1f | %d | %.1f |%n", label, rows, rows * model / 1048576.0,
            vc44Rows, vc44Rows * model / 1048576.0);
        System.out.print(t);
        FloodBench.appendOut("<!-- budget -->\n" + t.trim() + " allocated rows " + alloc);
    }
}

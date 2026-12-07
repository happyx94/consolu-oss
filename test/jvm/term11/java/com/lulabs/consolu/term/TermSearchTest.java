package com.lulabs.consolu.term;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

import com.lulabs.consolu.term10.FloodBench;
import com.termux.terminal.TerminalBuffer;
import com.termux.terminal.TerminalEmulator;
import com.termux.view.CellMarks;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Locale;

import org.junit.Test;

/**
 * Lu Labs (Consolu 1.1, term11, UX10-18): the pure find-in-scrollback engine. Soft-wrapped lines, CJK wide cells, the
 * wide-char pad of a wrapped row, combining marks, case folding, numbering + stepping, refresh while output flows (the
 * current match stays on the same text), trims, reflows, the 10,000-match cap and the speed on a 10k-row transcript.
 */
public class TermSearchTest {

    static TerminalEmulator emu(int cols, int rows, int transcript) {
        return FloodBench.emulator(cols, rows, transcript);
    }

    static void feed(TerminalEmulator e, String s) {
        byte[] b = s.getBytes(StandardCharsets.UTF_8);
        e.append(b, b.length);
    }

    static byte[] marks(TermSearch s, TerminalBuffer b, int row) {
        byte[] out = new byte[b.getColumns()];
        if (!s.rowMarks(b, row, b.getColumns(), out)) Arrays.fill(out, CellMarks.NONE);
        return out;
    }

    static String markString(byte[] m) {
        StringBuilder sb = new StringBuilder();
        for (byte x : m) sb.append(x == CellMarks.NONE ? '.' : x == CellMarks.MATCH ? 'm' : 'C');
        return sb.toString();
    }

    static TermSearch query(String q) {
        TermSearch s = new TermSearch();
        s.setQuery(q);
        return s;
    }

    @Test
    public void caseInsensitiveByDefaultWithCaseToggle() {
        TerminalEmulator e = emu(20, 5, 200);
        feed(e, "alpha\r\nbeta ALPHA\r\nalphabet\r\n");
        TermSearch s = query("alpha");
        TerminalBuffer b = e.getScreen();
        assertEquals(3, s.search(b, 4));
        assertTrue(s.setCaseSensitive(true));
        assertEquals(2, s.search(b, 4));
        assertTrue(s.setCaseSensitive(false));
        assertEquals(3, s.search(b, 4));
        assertEquals("non-ASCII folds too", 1, searchCount(e, "ärger", "ÄRGER und mehr\r\n"));
        assertEquals("Greek folds (Σ/σ/ς share upper case)", 1, searchCount(e, "σοφία", "ΣΟΦΊΑ\r\n"));
    }

    private static int searchCount(TerminalEmulator e, String q, String text) {
        feed(e, "\033[2J\033[3J\033[H" + text); // clear screen + scrollback
        TermSearch s = query(q);
        return s.search(e.getScreen(), e.mRows - 1);
    }

    @Test
    public void matchAcrossASoftWrapCountsAndMarksBothRows() {
        TerminalEmulator e = emu(10, 4, 200);
        feed(e, "0123456789abc");
        TerminalBuffer b = e.getScreen();
        assertTrue("row 0 soft-wraps", b.getLineWrap(0));
        TermSearch s = query("89ab");
        assertEquals(1, s.search(b, 3));
        assertEquals("........CC", markString(marks(s, b, 0)));
        assertEquals("CC........", markString(marks(s, b, 1)));
        assertEquals(0, s.currentExternalRow(b));
        assertEquals(1, s.currentEndExternalRow(b));
        // A hard line break is not joined.
        TerminalEmulator h = emu(10, 4, 200);
        feed(h, "0123456789\r\nabc");
        assertEquals(0, query("89ab").search(h.getScreen(), 3));
    }

    @Test
    public void cjkWideCellsAndTheWidePadOfAWrappedRow() {
        TerminalEmulator e = emu(10, 4, 200);
        feed(e, "中文測試ab\r\n");
        TerminalBuffer b = e.getScreen();
        TermSearch s = query("測試");
        assertEquals(1, s.search(b, 3));
        assertEquals("....CCCC..", markString(marks(s, b, 0)));
        s.setQuery("試a");
        assertEquals(1, s.search(b, 3));
        assertEquals("......CCC.", markString(marks(s, b, 0)));
        // 9 columns: 'h' ends at col 7, 中 doesn't fit in col 8 → the row wraps with a pad cell, the match still counts.
        TerminalEmulator w = emu(9, 4, 200);
        feed(w, "abcdefgh中x\r\n");
        TerminalBuffer wb = w.getScreen();
        assertTrue(wb.getLineWrap(0));
        TermSearch ws = query("h中x");
        assertEquals(1, ws.search(wb, 3));
        assertEquals("the pad cell joins the highlight to the next row", ".......CC", markString(marks(ws, wb, 0)));
        assertEquals("CCC......", markString(marks(ws, wb, 1)));
        // Mixed: a zh query in a line of English and Chinese.
        TerminalEmulator m = emu(40, 4, 200);
        feed(m, "build 成功 · 3 個警告 warning\r\n");
        assertEquals(1, query("個警告").search(m.getScreen(), 3));
        assertEquals(1, query("WARNING").search(m.getScreen(), 3));
    }

    @Test
    public void combiningMarksAndSurrogatePairs() {
        TerminalEmulator e = emu(20, 4, 200);
        feed(e, "cafe\u0301 ok \uD83D\uDE00x\r\n"); // café (e + U+0301), then 😀 (2 cells) + x
        TerminalBuffer b = e.getScreen();
        TermSearch s = query("e\u0301");
        assertEquals(1, s.search(b, 3));
        assertEquals("...C................", markString(marks(s, b, 0)));
        s.setQuery("\uD83D\uDE00x");
        assertEquals(1, s.search(b, 3));
        assertEquals("........CCC.........", markString(marks(s, b, 0)));
        s.setQuery("\uDE00"); // a lone low surrogate never matches half a pair
        assertEquals(0, s.search(b, 3));
    }

    @Test
    public void numberingStepsAndWraps() {
        TerminalEmulator e = emu(20, 4, 200);
        for (int i = 1; i <= 10; i++) feed(e, "hit " + i + "\r\n");
        TerminalBuffer b = e.getScreen();
        TermSearch s = query("hit");
        assertEquals(10, s.search(b, e.mRows - 1));
        assertEquals("a new search starts at the newest match at or above the view's bottom", 10, s.currentNumber());
        s.step(1);
        assertEquals("Enter / up = older", 9, s.currentNumber());
        s.step(-1);
        s.step(-1);
        assertEquals("down past the newest wraps to the oldest", 1, s.currentNumber());
        s.step(1);
        assertEquals("up past the oldest wraps to the newest", 10, s.currentNumber());
        // Anchor in the scrollback: the newest match at or above it.
        assertEquals(10, s.search(b, -5));
        assertTrue(s.currentNumber() < 10);
        assertEquals(b.toAbsoluteRow(-5), s.startRow(s.current()));
    }

    @Test
    public void liveOutputRefreshKeepsTheCurrentMatchOnTheSameText() {
        TerminalEmulator e = emu(20, 4, 200);
        for (int i = 1; i <= 6; i++) feed(e, "hit " + i + "\r\n");
        TerminalBuffer b = e.getScreen();
        TermSearch s = query("hit");
        s.search(b, e.mRows - 1);
        s.step(1);
        s.step(1); // "hit 4"
        long abs = s.startRow(s.current());
        int ext = s.currentExternalRow(b);
        for (int i = 7; i <= 9; i++) feed(e, "hit " + i + "\r\n"); // 3 more lines: everything scrolls 3 rows
        assertEquals(9, s.refresh(b));
        assertEquals("same text after refresh", abs, s.startRow(s.current()));
        assertEquals(4, s.currentNumber());
        assertEquals("pinned view: the match moved 3 rows up in external rows", ext - 3, s.currentExternalRow(b));
        assertEquals("hit 4", b.getSelectedText(0, s.currentExternalRow(b), 19, s.currentExternalRow(b)).trim());
    }

    @Test
    public void trimDropsOldMatchesAndKeepsTheRest() {
        TerminalEmulator e = emu(20, 4, 300);
        for (int i = 1; i <= 100; i++) feed(e, "hit " + i + "\r\n");
        TerminalBuffer b = e.getScreen();
        TermSearch s = query("hit");
        assertEquals(100, s.search(b, e.mRows - 1));
        s.step(1); // hit 99
        long abs = s.startRow(s.current());
        int dropped = e.trimTranscript(20);
        assertTrue(dropped > 0);
        int n = s.refresh(b);
        assertEquals("the screen (4 rows, 3 hits + the prompt row) + 20 kept rows", 23, n);
        assertEquals(abs, s.startRow(s.current()));
        assertEquals("hit 99", b.getSelectedText(0, s.currentExternalRow(b), 19, s.currentExternalRow(b)).trim());
        // The current match itself dropped: the nearest newer one.
        s.search(b, -b.getActiveTranscriptRows()); // oldest
        assertEquals(1, s.currentNumber());
        long oldest = s.startRow(0);
        e.trimTranscript(5);
        s.refresh(b);
        assertTrue(s.startRow(s.current()) > oldest);
        assertEquals(1, s.currentNumber());
    }

    @Test
    public void reflowMakesResultsStaleUntilRefreshed() {
        TerminalEmulator e = emu(20, 4, 200);
        feed(e, "needle here\r\n");
        TerminalBuffer b = e.getScreen();
        TermSearch s = query("needle");
        assertEquals(1, s.search(b, 3));
        assertTrue(s.isCurrentFor(b));
        e.resize(12, 4, 10, 20); // column change = reflow
        assertFalse("a reflow invalidates absolute positions", s.isCurrentFor(b));
        byte[] out = new byte[12];
        assertFalse("no stale highlight is drawn", s.rowMarks(b, 0, 12, out));
        assertEquals(1, s.refresh(b));
        assertTrue(s.isCurrentFor(b));
        assertNotEquals(Integer.MIN_VALUE, s.currentExternalRow(b));
    }

    @Test
    public void alternateScreenIsAnotherBuffer() {
        TerminalEmulator e = emu(20, 4, 200);
        feed(e, "main needle\r\n");
        TermSearch s = query("needle");
        assertEquals(1, s.search(e.getScreen(), 3));
        TerminalBuffer main = e.getScreen();
        feed(e, "\033[?1049h\033[Halt screen\r\n");
        TerminalBuffer alt = e.getScreen();
        assertFalse(s.isCurrentFor(alt));
        assertFalse(s.rowMarks(alt, 0, 20, new byte[20]));
        assertEquals(0, s.refresh(alt));
        feed(e, "\033[?1049l");
        assertEquals(1, s.refresh(main));
    }

    @Test
    public void capKeepsTheNewestTenThousand() {
        TerminalEmulator e = emu(80, 24, 2000);
        StringBuilder sb = new StringBuilder();
        // 1,600 rows × 8 hits = 12,800 matches > 10,000.
        for (int i = 0; i < 1600; i++) {
            sb.setLength(0);
            for (int k = 0; k < 8; k++) sb.append("ab ");
            sb.append(i).append("\r\n");
            feed(e, sb.toString());
        }
        TerminalBuffer b = e.getScreen();
        TermSearch s = query("ab");
        assertEquals(TermSearch.MAX_MATCHES, s.search(b, e.mRows - 1));
        assertTrue(s.isCapped());
        for (int i = 1; i < s.count(); i++) {
            assertTrue("ordered oldest → newest", s.startRow(i) > s.startRow(i - 1)
                || (s.startRow(i) == s.startRow(i - 1) && s.startCol(i) > s.startCol(i - 1)));
        }
        int lastExt = (int) (s.startRow(s.count() - 1) - b.toAbsoluteRow(0));
        assertTrue("the newest match is kept", b.getSelectedText(0, lastExt, 79, lastExt).trim().endsWith("1599"));
    }

    @Test
    public void searchesATenThousandRowTranscriptFast() {
        TerminalEmulator e = emu(80, 24, 10_000);
        StringBuilder sb = new StringBuilder();
        for (int i = 1; i <= 10_050; i++) {
            sb.setLength(0);
            sb.append("line ").append(i).append(" the quick brown fox jumps over the lazy dog 中文 ").append(i % 97).append("\r\n");
            feed(e, sb.toString());
        }
        TerminalBuffer b = e.getScreen();
        assertEquals(10_000 - 24, b.getActiveTranscriptRows());
        String[] queries = {"9999", "LAZY DOG", "中文", "zzzz-not-there"};
        StringBuilder t = new StringBuilder("## Terminal search speed (TermSearchTest, JVM)\n\n");
        t.append("10,000-row buffer (9,976 scrollback + 24 screen rows), 80 columns, median of 7 runs.\n\n");
        t.append("| query | matches | median ms | max ms |\n|---|---|---|---|\n");
        for (String q : queries) {
            TermSearch s = query(q);
            double[] ms = new double[7];
            int n = 0;
            for (int r = 0; r < 3; r++) s.search(b, 23); // warm-up
            for (int r = 0; r < ms.length; r++) {
                n = s.search(b, 23);
                ms[r] = s.lastSearchNanos / 1e6;
            }
            Arrays.sort(ms);
            t.append(String.format(Locale.ROOT, "| %s | %d | %.2f | %.2f |%n", q, n, ms[3], ms[6]));
            assertTrue(q + ": median " + ms[3] + " ms (JVM budget 250 ms)", ms[3] < 250);
        }
        assertEquals("every row has one lazy dog", 10_000 - 1, query("lazy dog").search(b, 23)); // the cursor row is blank
        System.out.print(t);
        FloodBench.appendOut(t.toString());
    }

    @Test
    public void selectionSeedAndLiveRefreshTiming() {
        assertEquals("", TermSearch.seed(null));
        assertEquals("", TermSearch.seed("  \n x"));
        assertEquals("error: disk full", TermSearch.seed("  error: disk full \nsecond line"));
        StringBuilder big = new StringBuilder();
        for (int i = 0; i < 255; i++) big.append('a');
        big.append("\uD83D\uDE00tail"); // the pair would straddle the 256-char cut
        String s = TermSearch.seed(big.toString());
        assertEquals(255, s.length());
        // 350 ms trailing debounce, at most 1.5 s after the first unrefreshed output.
        assertEquals(350, TermSearch.refreshDelay(1_000, 1_000, 350, 1_500));
        assertEquals(350, TermSearch.refreshDelay(2_000, 1_000, 350, 1_500));
        assertEquals(100, TermSearch.refreshDelay(2_400, 1_000, 350, 1_500));
        assertEquals(0, TermSearch.refreshDelay(3_000, 1_000, 350, 1_500));
    }

    @Test
    public void emptyQueryHasNoMatchesAndQueryIsCapped() {
        TerminalEmulator e = emu(20, 4, 200);
        feed(e, "abc\r\n");
        TermSearch s = query("");
        assertEquals(0, s.search(e.getScreen(), 3));
        assertEquals(0, s.currentNumber());
        assertEquals(-1, s.step(1));
        char[] big = new char[400];
        Arrays.fill(big, 'q');
        s.setQuery(new String(big));
        assertEquals(TermSearch.MAX_QUERY, s.query().length());
    }
}

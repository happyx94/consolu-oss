package com.lulabs.consolu.term;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import com.lulabs.consolu.term10.FloodBench;
import com.termux.terminal.TerminalBuffer;
import com.termux.terminal.TerminalEmulator;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

import org.junit.Test;

/**
 * Lu Labs (Consolu 1.1, term11, SEC39-1): shrinking / trimming a live emulator's scrollback keeps it consistent: the
 * screen text, the cursor, styles, soft wraps, the alternate screen and the newest scrollback rows are byte-identical
 * before and after, absolute rows don't move, and the buffer keeps working (and refilling) afterwards.
 */
public class TranscriptResizeTest {

    static void feed(TerminalEmulator e, String s) {
        byte[] b = s.getBytes(StandardCharsets.UTF_8);
        e.append(b, b.length);
    }

    static void fill(TerminalEmulator e, int from, int to, int cols) {
        StringBuilder sb = new StringBuilder();
        for (int i = from; i <= to; i++) {
            sb.setLength(0);
            if (i % 7 == 0) sb.append("\033[1;31m");
            sb.append("row ").append(i).append(' ');
            if (i % 50 == 0) while (sb.length() < cols + 30) sb.append('w'); // soft-wraps to a 2nd row
            if (i % 7 == 0) sb.append("\033[0m");
            sb.append("\r\n");
            feed(e, sb.toString());
        }
    }

    static String[] lines(String transcript) {
        return transcript.split("\n", -1);
    }

    static String screen(TerminalEmulator e) {
        TerminalBuffer b = e.getScreen();
        return b.getSelectedText(0, 0, e.mColumns, e.mRows - 1);
    }

    @Test
    public void shrinkKeepsScreenCursorStylesWrapsAndNewestRows() {
        int cols = 200;
        TerminalEmulator e = FloodBench.emulator(cols, 24, 10_000);
        fill(e, 1, 12_000, cols);
        feed(e, "$ partial input\033[5D"); // cursor mid-line
        TerminalBuffer b = e.getScreen();
        assertEquals(10_000 - 24, b.getActiveTranscriptRows());
        String screenBefore = screen(e);
        int curRow = e.getCursorRow(), curCol = e.getCursorCol();
        String[] before = lines(b.getTranscriptText());
        long abs0 = b.toAbsoluteRow(0);
        long styleBefore = b.getStyleAt(0, 0);

        int dropped = e.setTranscriptRows(3_000);
        assertEquals(10_000 - 3_000, dropped);
        assertEquals(3_000, e.getTranscriptRows());
        assertEquals(3_000 - 24, b.getActiveTranscriptRows());
        assertEquals("screen text unchanged", screenBefore, screen(e));
        assertEquals(curRow, e.getCursorRow());
        assertEquals(curCol, e.getCursorCol());
        assertEquals(styleBefore, b.getStyleAt(0, 0));
        assertEquals("absolute rows don't move", abs0, b.toAbsoluteRow(0));
        String[] after = lines(b.getTranscriptText());
        // The transcript text joins soft wraps, so compare logical lines from the end.
        String[] tail = Arrays.copyOfRange(before, before.length - after.length + 1, before.length);
        String[] afterTail = Arrays.copyOfRange(after, 1, after.length); // the oldest kept line may be a wrap's 2nd half
        assertTrue("kept rows are the newest, text identical", Arrays.equals(tail, afterTail));
        assertTrue("a soft-wrapped line in the kept scrollback stays joined",
            b.getTranscriptText().contains("row 11950 " + "w".substring(0, 1)));
        assertTrue(b.getTranscriptText().contains("row 11950 www"));
        for (int r = -b.getActiveTranscriptRows(); r < 0; r++) {
            if (b.getSelectedText(0, r, cols, r).startsWith("row 11950 ")) assertTrue("wrap flag kept", b.getLineWrap(r));
        }

        // Keeps working: more output, the ring wraps at the new capacity, nothing breaks.
        feed(e, "\r\n");
        fill(e, 12_001, 17_001, cols); // ends on a 1-row line (every 50th line wraps)
        assertEquals(3_000 - 24, b.getActiveTranscriptRows());
        assertEquals("row 17001", FloodBench.lastLine(e).substring(0, 9));
        // Growing back keeps everything and refills up to the old cap.
        assertEquals(0, e.setTranscriptRows(10_000));
        assertEquals(3_000 - 24, b.getActiveTranscriptRows());
        fill(e, 17_002, 30_000, cols);
        assertEquals(10_000 - 24, b.getActiveTranscriptRows());
    }

    @Test
    public void trimKeepsCapacityAndTheNewestRows() {
        TerminalEmulator e = FloodBench.emulator(80, 24, 10_000);
        fill(e, 1, 11_000, 80);
        TerminalBuffer b = e.getScreen();
        String screenBefore = screen(e);
        String newest = b.getSelectedText(0, -1, 80, -1);
        assertEquals(10_000 - 24 - 100, e.trimTranscript(100));
        assertEquals("capacity restored", 10_000, e.getTranscriptRows());
        assertEquals(100, b.getActiveTranscriptRows());
        assertEquals(screenBefore, screen(e));
        assertEquals(newest, b.getSelectedText(0, -1, 80, -1));
        assertTrue("dropped rows are freed (allocated " + b.allocatedRows() + ")", b.allocatedRows() <= 124);
        fill(e, 11_001, 12_000, 80);
        assertEquals("100 + 1,000 lines + 20 wrapped 2nd rows", 1_120, b.getActiveTranscriptRows());
    }

    @Test
    public void alternateScreenIsUntouchedAndMainComesBackIntact() {
        TerminalEmulator e = FloodBench.emulator(80, 24, 5_000);
        fill(e, 1, 6_000, 80);
        String mainScreen = screen(e);
        String mainNewest = e.getScreen().getSelectedText(0, -1, 80, -1);
        feed(e, "\033[?1049h\033[2J\033[Hvim-like screen\033[5;10Hx");
        assertTrue(e.isAlternateBufferActive());
        String altScreen = screen(e);
        int cr = e.getCursorRow(), cc = e.getCursorCol();
        e.setTranscriptRows(1_000);
        e.trimTranscript(200);
        assertEquals(altScreen, screen(e));
        assertEquals(cr, e.getCursorRow());
        assertEquals(cc, e.getCursorCol());
        feed(e, "\033[?1049l");
        assertEquals(mainScreen, screen(e));
        assertEquals(mainNewest, e.getScreen().getSelectedText(0, -1, 80, -1));
        assertEquals(200, e.getScreen().getActiveTranscriptRows());
        assertEquals(1_000, e.getTranscriptRows());
    }

    @Test
    public void clampsToTermuxLimitsAndTheScreen() {
        TerminalEmulator e = FloodBench.emulator(80, 150, 5_000);
        e.setTranscriptRows(10);
        assertEquals("more than the screen rows", 151, e.getTranscriptRows());
        e.setTranscriptRows(1_000_000);
        assertEquals(TerminalEmulator.TERMINAL_TRANSCRIPT_ROWS_MAX, e.getTranscriptRows());
        TerminalEmulator s = FloodBench.emulator(80, 24, 5_000);
        s.setTranscriptRows(10);
        assertEquals(TerminalEmulator.TERMINAL_TRANSCRIPT_ROWS_MIN, s.getTranscriptRows());
    }

    @Test
    public void resizeAfterAShrinkUsesTheNewCapacity() {
        TerminalEmulator e = FloodBench.emulator(80, 24, 10_000);
        fill(e, 1, 4_001, 80);
        e.setTranscriptRows(2_000);
        e.resize(60, 30, 10, 20); // reflow
        assertEquals(2_000, e.getTranscriptRows());
        assertTrue(e.getScreen().getActiveTranscriptRows() <= 2_000 - 30);
        assertEquals("row 4001", FloodBench.lastLine(e).substring(0, 8));
    }
}

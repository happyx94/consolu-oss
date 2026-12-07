package com.termux.terminal;

import com.lulabs.consolu.term.ScreenText;

/**
 * Lu Labs (Consolu) 0.4, F-1 (dev-emu-vc29, vc29 emulator round): after Ctrl-U on a shell input line that had wrapped
 * onto a second row, followed by a command with no output, the chip row went empty and the next Enter recorded the
 * bogus history entry "cd /tmp             consolu-testbed:/tmp$".
 *
 * <p>Cause: Ctrl-U makes bash/readline go back to the first row and erase it from the input start with EL
 * ({@code ESC[K}), then erase the second row. The emulator left the first row's soft-wrap flag set, so every
 * logical-line read (history capture, the suggestion row, accessibility text) joined the old command row with the next
 * prompt row. A second source of stale flags: {@link TerminalRow#clear} kept {@code mLineWrap}, so rows recycled after
 * the scrollback filled started out "wrapped".
 *
 * <p>Fix (TerminalEmulator EL/ED + TerminalRow.clear): an erase that blanks a row's last cell also clears that row's
 * wrap flag, and a cleared row starts unwrapped.
 *
 * <p>The Ctrl-U bytes below are bash 5 / readline's real output at 42 columns (captured from a pty on the build VM,
 * TERM=xterm-256color, PS1 = the test bed's prompt, Sat Nov 14 2026).
 */
public class StaleWrapFlagTest extends TerminalTestCase {

    private static final String PROMPT = "consolu-testbed:/tmp$ ";
    private static final String TYPED = "echo vc29 a very long chip command for sn7 ok"; // 22 + 45 = 67 cells > 42

    private String row(int r) {
        TerminalRow l = mTerminal.getScreen().allocateFullLineIfNecessary(mTerminal.getScreen().externalToInternalRow(r));
        return new String(l.mText, 0, l.getSpaceUsed()).replaceAll("\\s+$", "");
    }

    private static String ctrlUBytesAt42Cols() {
        StringBuilder sb = new StringBuilder("\u001b[A\b\b\b\u001b[K\r\n\r\u001b[K\u001b[A");
        for (int i = 0; i < PROMPT.length(); i++) sb.append("\u001b[C");
        return sb.toString();
    }

    private static String promptBytes() {
        return "\u001b[?2004h" + PROMPT;
    }

    /** The wrapped command itself still reads as one line (control: the flag is set by the real wrap). */
    public void testWrappedInputStillJoins() {
        withTerminalSized(42, 8).enterString(promptBytes() + TYPED);
        assertEquals((PROMPT + TYPED).substring(0, 42), row(0));
        assertEquals((PROMPT + TYPED).substring(42), row(1));
        assertLineWraps(true, false, false, false, false, false, false, false);
        assertEquals(PROMPT + TYPED, ScreenText.textAtEnter(mTerminal)); // 0.5: was textThroughCursorRow (removed)
    }

    /** F-1: Ctrl-U erases the first row from the input start → its wrap flag goes, the next prompt reads empty. */
    public void testCtrlUOnWrappedInputClearsWrapFlag() {
        withTerminalSized(42, 8).enterString(promptBytes() + TYPED + ctrlUBytesAt42Cols());
        assertEquals(PROMPT.trim(), row(0));
        assertEquals("", row(1));
        assertCursorAt(0, PROMPT.length());
        assertLineWraps(false, false, false, false, false, false, false, false);
        // `cd /tmp` (no output), then the next prompt on row 1.
        enterString("cd /tmp\r\n\u001b[?2004l\r" + promptBytes());
        assertEquals(PROMPT + "cd /tmp", row(0));
        assertEquals(PROMPT.trim(), row(1));
        assertCursorAt(1, PROMPT.length());
        // What beforeEnter reads when Enter is pressed on the empty prompt: just the prompt, no joined "cd /tmp".
        assertEquals(PROMPT.trim(), ScreenText.textAtEnter(mTerminal)); // 0.5: was textThroughCursorRow (removed)
        assertEquals(PROMPT, ScreenText.textBeforeCursor(mTerminal));
        assertEquals(1, ScreenText.logicalLine(mTerminal, 1).startRow);
    }

    public void testEraseInLineFlagRules() {
        // EL 0 from mid-row: the row's last cell is blanked → not wrapped.
        withTerminalSized(5, 3).enterString("abcdefg\u001b[1;3H\u001b[K");
        assertLinesAre("ab   ", "fg   ", "     ");
        assertLineWraps(false, false, false);
        // EL 2: whole row → not wrapped.
        withTerminalSized(5, 3).enterString("abcdefg\u001b[1;3H\u001b[2K");
        assertLineWraps(false, false, false);
        // EL 1 from mid-row keeps the last cell → the row still continues on the next one.
        withTerminalSized(5, 3).enterString("abcdefg\u001b[1;3H\u001b[1K");
        assertLinesAre("   de", "fg   ", "     ");
        assertLineWraps(true, false, false);
        // EL 1 at the last column blanks the whole row → not wrapped.
        withTerminalSized(5, 3).enterString("abcdefg\u001b[1;5H\u001b[1K");
        assertLineWraps(false, false, false);
    }

    public void testEraseInDisplayFlagRules() {
        // ED 0 from row 0: row 0's tail and every row below are blank → none wrapped.
        withTerminalSized(5, 4).enterString("abcdefghijkl\u001b[1;3H\u001b[J");
        assertLineWraps(false, false, false, false);
        // ED 0 from row 1 leaves row 0 (still continuing onto row 1's kept cells).
        withTerminalSized(5, 4).enterString("abcdefghijkl\u001b[2;3H\u001b[J");
        assertLinesAre("abcde", "fg   ", "     ", "     ");
        assertLineWraps(true, false, false, false);
        // ED 1 from row 1 mid-row: row 0 is blank (not wrapped); row 1 keeps its last cell (still wrapped).
        withTerminalSized(5, 4).enterString("abcdefghijkl\u001b[2;3H\u001b[1J");
        assertLinesAre("     ", "   ij", "kl   ", "     ");
        assertLineWraps(false, true, false, false);
        // ED 2: everything.
        withTerminalSized(5, 4).enterString("abcdefghijkl\u001b[2J");
        assertLineWraps(false, false, false, false);
    }

    /** Rows recycled once the scrollback is full start unwrapped (TerminalRow.clear resets the flag). */
    public void testRecycledRowsStartUnwrapped() {
        mTerminal = new TerminalEmulator(mOutput, 3, 4, INITIAL_CELL_WIDTH_PIXELS, INITIAL_CELL_HEIGHT_PIXELS, 100, null);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 80; i++) sb.append("abcdef\r\n"); // 160 rows, every other one wrapped
        for (int i = 0; i < 150; i++) sb.append("x\r\n"); // every row of the 100-row ring is reused at least once
        enterString(sb.toString());
        TerminalBuffer screen = mTerminal.getScreen();
        int checked = 0;
        for (int r = -screen.getActiveTranscriptRows(); r < mTerminal.mRows; r++) {
            assertFalse("row " + r + " (\"" + row(r) + "\") still wrapped", screen.getLineWrap(r));
            checked++;
        }
        assertEquals(100, checked);
    }

    /** Unchanged: a plain wrap while printing still sets the flag, and BS across the wrap still clears it. */
    public void testPrintedWrapAndBackspaceUnchanged() {
        withTerminalSized(3, 3).enterString("abcd");
        assertLineWraps(true, false, false);
        enterString("\b\b");
        assertCursorAt(0, 2);
        assertLineWraps(false, false, false);
    }
}

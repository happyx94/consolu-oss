package com.termux.terminal;

/**
 * Lu Labs (Consolu) 0.3, lane conn03 — RC12-X01 (Xiaomi 14, vc12, seen once): after connect the marker command's output
 * was READ as "consolu-testbed:~$ echo X01MARK-0123456789abcdefgX01MARK-0123456789abcdefg" (no line break). The
 * screenshot shows the output on its own row:
 * the Xiaomi's terminal is 49 columns wide (its MOTD row "Samples: ~/samples, ~/apps/stack, /etc/nginx, /et" = 49
 * chars) and prompt + command = 19 + 30 = 49 chars filled the row exactly. GNU readline then forces the wrap itself
 * (" \r": a space at column 0 of the next row), so that row was marked as wrapped and any logical-line read
 * (accessibility text, a test tool's screen dump) joined it with the output row below.
 *
 * <p>The bytes below are bash 5 / readline's real output for that line at 49 columns (captured from a pty on this
 * build VM, TERM=xterm-256color). The test pins the emulator's rendering: two rows, nothing lost. Since 0.4 F-1 (vc30)
 * readline's own Enter rewrite (EL on row 0's last cell, then the cell redrawn) clears the forced-wrap flag, so the
 * output row is no longer joined to the command after Enter; before Enter the flag still joins the command's rows.
 */
public class ReadlineExactWidthTest extends TerminalTestCase {

    private static final String PROMPT = "consolu-testbed:~$ ";
    private static final String CMD = "echo X01MARK-0123456789abcdefg";
    private static final String OUT = "X01MARK-0123456789abcdefg";

    private String row(int r) {
        TerminalRow l = mTerminal.getScreen().allocateFullLineIfNecessary(mTerminal.getScreen().externalToInternalRow(r));
        return new String(l.mText, 0, l.getSpaceUsed()).replaceAll("\\s+$", "");
    }

    private static String bashBytesAt49Cols() {
        StringBuilder sb = new StringBuilder();
        sb.append("\u001b[?2004h").append(PROMPT);
        sb.append(CMD).append(" \r"); // readline: the row is full → force the wrap
        sb.append("\u001b[A"); // Enter: back up to the command row …
        for (int i = 0; i < 48; i++) sb.append("\u001b[C");
        sb.append("\u001b[Kg"); // … rewrite its last cell
        sb.append("\r\n\u001b[?2004l\r").append(OUT).append("\r\n");
        sb.append("\u001b[?2004h").append(PROMPT);
        return sb.toString();
    }

    public void testExactWidthCommandOutputOnItsOwnRow() {
        assertEquals(49, (PROMPT + CMD).length());
        withTerminalSized(49, 6).enterString(bashBytesAt49Cols());
        assertEquals(PROMPT + CMD, row(0));
        assertEquals(OUT, row(1));
        assertEquals(PROMPT.trim(), row(2));
        assertCursorAt(2, PROMPT.length());
    }

    public void testExactWidthForcedWrapThenEnterRewriteClearsIt() {
        // Before Enter: readline's forced wrap (" \r") marks row 0 wrapped, so the history read at Enter time still
        // sees the whole command (the cursor sits at column 0 of row 1).
        StringBuilder typed = new StringBuilder("\u001b[?2004h").append(PROMPT).append(CMD).append(" \r");
        withTerminalSized(49, 6).enterString(typed.toString());
        assertLineWraps(true, false, false);
        // 0.5 (term05): textThroughCursorRow is gone; textAtEnter (the read Enter uses since vc31) reads the same here.
        assertEquals(PROMPT + CMD, com.lulabs.consolu.term.ScreenText.textAtEnter(mTerminal));
        // 0.4 F-1 (vc30): readline's Enter rewrite erases row 0's last cell with EL before redrawing it, and an erase of a
        // row's last cell now clears the row's wrap flag. So after the command runs, row 0 no longer joins the output row:
        // the RC12-X01 read ("…abcdefgX01MARK-…" with no break) is gone. (Was assertLineWraps(true, false, false).)
        withTerminalSized(49, 6).enterString(bashBytesAt49Cols());
        assertLineWraps(false, false, false);
        assertEquals(PROMPT + CMD, com.lulabs.consolu.term.ScreenText.logicalLine(mTerminal, 0).text);
    }

    public void testOneColumnWiderNoForcedWrap() {
        // At 50 columns the same command leaves one free cell: no forced wrap, the row is not wrapped (synthetic bytes:
        // the 49-column sequence without the " \r" and the cursor dance).
        withTerminalSized(50, 6).enterString("\u001b[?2004h" + PROMPT + CMD + "\r\n\u001b[?2004l\r" + OUT + "\r\n" + PROMPT);
        assertEquals(PROMPT + CMD, row(0));
        assertEquals(OUT, row(1));
        assertLineWraps(false, false, false);
    }
}

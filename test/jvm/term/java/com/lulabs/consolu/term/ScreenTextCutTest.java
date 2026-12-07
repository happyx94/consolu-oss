package com.lulabs.consolu.term;

import junit.framework.TestCase;

/**
 * Lu Labs (Consolu, lane ux-fix): the command recorded at Enter stops at the end of the cursor's row when the next
 * prompt joined below it. 0.5 (term05): moved from the removed {@code throughRow} (the 0.3 read, unused at Enter since
 * vc31) to {@link ScreenText#atEnter}, the read Enter uses; plus the W-6 right-prompt cut and the F-3z blank-before-a-
 * wide-char rule on plain lines (real-screen versions: EnterReadTerm05Test).
 */
public class ScreenTextCutTest extends TestCase {

    /** A logical line from its rows' joined cells (no row objects: atEnter only reads the text). */
    private static ScreenText.Line line(int columns, String... rows) {
        return line(columns, new boolean[rows.length], rows);
    }

    private static ScreenText.Line line(int columns, boolean[] pad, String... rows) {
        int[] starts = new int[rows.length];
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < rows.length; i++) {
            starts[i] = sb.length();
            sb.append(rows[i]);
        }
        return new ScreenText.Line(sb.toString(), 0, rows.length - 1, starts, null, columns, pad);
    }

    public void testWrappedRowBelowTheCursorIsLeftOut() {
        // Row 0 = prompt + command + blanks, row 1 = the SAME prompt joined by a stale wrap flag: the command ends there.
        String r0 = "consolu@box:~$ vim -R notes.txt          ";
        String r1 = "consolu@box:~$                           ";
        assertEquals("consolu@box:~$ vim -R notes.txt", ScreenText.atEnter(line(r0.length(), r0, r1), 0));
        // The 0.3 shape with ANOTHER prompt below (throughRow cut it too): since vc31 the join may be the user's own
        // text, so nothing is recorded rather than a guess; with the cursor on the second row likewise.
        String other = "consolu-test:~$                          ";
        assertEquals("", ScreenText.atEnter(line(r0.length(), r0, other), 0));
        assertEquals("", ScreenText.atEnter(line(r0.length(), r0, other), 1));
    }

    public void testLongCommandWrappedUpToTheCursorIsKept() {
        String r0 = "$ echo aaaaaaaaaaaaaaaaaaaaaaaa"; // full row, wraps
        String r1 = "bbbbbbbb";
        assertEquals(r0 + r1, ScreenText.atEnter(line(r0.length(), r0, r1), 1));
        assertEquals(r0 + r1, ScreenText.atEnter(line(r0.length(), r0, r1), 0)); // EMU-F-2: rows below count too
    }

    public void testOutOfRangeRowsAreSafe() {
        assertEquals("$ ls", ScreenText.atEnter(line(7, "$ ls   "), 0));
        assertEquals("", ScreenText.atEnter(line(7, "$ ls   "), 3));
        assertEquals("", ScreenText.atEnter(line(7, "$ ls   "), -1));
        assertEquals("", ScreenText.atEnter(line(0, ""), 0));
    }

    /** One 42-column row, the cursor at column {@code col} (W-6 needs the cursor's char index), record mode. */
    private static String oneRow(String row, int col) {
        assertEquals("test row width", 42, row.length());
        return ScreenText.atEnter(line(42, row), 0, true, null, col);
    }

    public void testRightPromptIsCutAtTheCursor() {
        // zsh 5.9, RPROMPT='[rp]' / '%~', default ZLE_RPROMPT_INDENT=1 (ends in column 40) or 0 (column 41); the cursor at
        // the end of the input (shapes of the QA captures r1 / r7, cap5.tsv p / q)
        assertEquals("consolu-testbed:/tmp% : short", oneRow("consolu-testbed:/tmp% : short        [rp] ", 29));
        assertEquals("consolu-testbed:/tmp% : short", oneRow("consolu-testbed:/tmp% : short        /tmp ", 29));
        assertEquals("consolu-testbed:/tmp% : short", oneRow("consolu-testbed:/tmp% : short         [rp]", 29));
        // an empty prompt with a right prompt: nothing typed, nothing recorded
        assertNull(PromptParser.enteredCommand(oneRow("consolu-testbed:/tmp%" + "                " + "[rp] ", 22)));
    }

    public void testRightPromptWithTheCursorOnTypedTextRecordsNothing() {
        // r4 (Home), r8 (← onto "short"): can't be told from the user's own right-aligned words (r6) -> a miss
        assertEquals("", oneRow("consolu-testbed:/tmp% : short        [rp] ", 22));
        assertEquals("", oneRow("consolu-testbed:/tmp% : short        [rp] ", 26));
        assertEquals("", oneRow("consolu-testbed:/tmp% : a            zzzz ", 22)); // r6: the user's own text, Home
        // one blank before it (r2 ": a          b [rp]"), or the cursor right after a blank: a miss too
        assertEquals("", oneRow("consolu-testbed:/tmp% : a          b [rp] ", 36));
        assertEquals("", oneRow("consolu-testbed:/tmp% : short        [rp] ", 31));
    }

    public void testTextThatDoesNotReachTheEdgeIsLeftAlone() {
        // r5: the user's own right-aligned text with the cursor after it (nothing after the cursor)
        assertEquals("consolu-testbed:/tmp% : a            zzzz", oneRow("consolu-testbed:/tmp% : a            zzzz ", 41));
        // r3 near: zsh hid the RPROMPT
        assertEquals("consolu-testbed:/tmp% : xxxxx      yy", oneRow("consolu-testbed:/tmp% : xxxxx      yy     ", 37));
        // text after the cursor that stops short of the last two columns: the user's own (Home on a short line)
        assertEquals("consolu-testbed:/tmp$ ls -la /tmp", oneRow("consolu-testbed:/tmp$ ls -la /tmp         ", 22));
        // no cursor index (-1): the 0.4 read
        assertEquals("consolu-testbed:/tmp% : short        [rp]",
            ScreenText.atEnter(line(42, "consolu-testbed:/tmp% : short        [rp] "), 0, true, null, -1));
    }

    public void testCursorOnAWordThatReachesTheEdgeRecordsNothing() {
        // 0.5 (term05, REAL fish 4.6.0 cap7 fi#0): fish draws its right prompt right after the input when it just fits,
        // with the cursor on its first cell; vc31 / the 13:42 build recorded "true aaa bbb ccc[rp]". The same screen as the
        // cursor moved left into the user's own last word: a miss (it was recorded as typed text before)
        assertEquals("", oneRow("consolu-testbed:/tmp$ true aaa bbb ccc[rp]", 38));
        assertEquals("", oneRow("consolu-testbed:/tmp$ : aaaaaaaaaaaaaaaaaa", 30));
        assertEquals("", oneRow("consolu-testbed:/tmp$ : aaaaaaaaaaaaaaaaa ", 30)); // ends in the second-to-last column
        // the cursor at the end (past the text): nothing after it, recorded
        assertEquals("consolu-testbed:/tmp$ : aaaaaaaaaaaaaaaaa", oneRow("consolu-testbed:/tmp$ : aaaaaaaaaaaaaaaaa ", 41));
    }

    public void testRightPromptRuleNeedsOneRow() {
        // a wrapped line: zsh doesn't draw RPROMPT there; the rule is off
        String r0 = "consolu-testbed:/tmp% : aaaaaaaaaaaaaaaaaa";
        String r1 = "bbbb         cccc                         ";
        assertEquals(r0 + "bbbb         cccc", ScreenText.atEnter(line(42, r0, r1), 1, true, null, 42 + 4));
    }

    public void testOneBlankBeforeAWideCharIsSuspect() {
        // F-3z: zsh's plain pad (zle_highlight=(none)) or the user's own space in the last column: the same screen
        String r0 = "consolu-testbed:/tmp% : aaaaaaaaaaaaaaaaa ";
        String r1 = "中中中中中";
        assertEquals("", ScreenText.atEnter(line(42, r0, r1), 1));
        // a marked pad (bash's unwritten cell, zsh's inverse one): the blank before it is the user's own
        String p0 = "consolu-testbed:/tmp% : aaaaaaaaaaaaaaaa "; // 41 cells + the pad (not in the text)
        assertEquals(p0 + r1, ScreenText.atEnter(line(42, new boolean[] {true, false}, p0, r1), 1));
        // a blank before a narrow char is still an ordinary soft wrap
        assertEquals(r0 + "x中", ScreenText.atEnter(line(42, r0, "x中"), 1));
    }

    public void testPromptOf() {
        assertEquals("consolu-testbed:/tmp$", ScreenText.promptOf("consolu-testbed:/tmp$ ls"));
        assertEquals("consolu-testbed:/tmp%", ScreenText.promptOf("consolu-testbed:/tmp% "));
        assertNull(ScreenText.promptOf(">>> print(1)"));
        assertNull(ScreenText.promptOf(""));
        assertNull(ScreenText.promptOf(null));
    }
}

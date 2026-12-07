package com.termux.terminal;

import com.lulabs.consolu.term.PromptParser;
import com.lulabs.consolu.term.ScreenText;
import com.lulabs.consolu.term.SuggestionEngine;
import java.util.Base64;

/**
 * Lu Labs (Consolu) 0.4, vc31 v2: review-sec-vc31 V31-1 / V31-2. vc31 v1 cut the shell line after ANY row ending in
 * 2+ blanks (or 1 blank before prompt-like text), so a user's own {@code cmd  # rm -rf x} wrapping on its two spaces
 * recorded {@code rm -rf x} (V31-1), and the chip / Files' cd reads took the cut for an empty prompt: Files typed
 * {@code cd -- '<path>'} + Enter into the user's unfinished {@code rm -rf ...} line, a chip completed {@code git st}
 * with {@code atus} instead of clearing it (V31-2). v2: a cut needs the next row to start with a FULL prompt that is
 * the line's own (or follows rows where nothing was typed); a cut start always clears the whole line before a chip and
 * never lets Files type into it.
 *
 * <p>Captures: real bash 5.2.21 ({@code --norc}) and zsh 5.9 ({@code -f}) at 42 x 12, TERM xterm-256color, PS1
 * {@code consolu-testbed:/tmp$ }, recorded by review-sec-vc31 on Sat Nov 14 2026;
 * nothing in them was run (the shell was killed before Enter).
 */
public class EnterReadV31Test extends TerminalTestCase {

    private static final String KILL_BEFORE = "\u0015";
    private static final String KILL_LINE = "\u0005\u0015";

    /**
     * name, base64, textAtEnter, recorded, start cut, Files may type its cd, chipInput("git status")[0], [1].
     * vc31 v1 (measured by review-sec-vc31): r1/r2/z8 recorded "rm -rf /tmp/rsv31-demo", c4 "git st"; c1/c2 let Files
     * type its cd and chips skip the clear; c3/c4 chips typed "atus".
     */
    private static final String[][] CASES = {
        {"r1_bash_2sp_hash", "G1s/MjAwNGhjb25zb2x1LXRlc3RiZWQ6L3RtcCQgZWNobyBhYWFhYWFhYWFhYWFhICAjIHJtIC1yZiAvdG1wL3JzdjMxLWRlbW8=",
            "", null, "false", "false", KILL_BEFORE, "git status"},
        {"r2_bash_2sp_dollar", "G1s/MjAwNGhjb25zb2x1LXRlc3RiZWQ6L3RtcCQgZWNobyBhYWFhYWFhYWFhYWFhICAkIHJtIC1yZiAvdG1wL3JzdjMxLWRlbW8=",
            "", null, "false", "false", KILL_BEFORE, "git status"},
        {"r3_bash_1sp_hash", "G1s/MjAwNGhjb25zb2x1LXRlc3RiZWQ6L3RtcCQgZWNobyBhYWFhYWFhYWFhYWFhYSAjIG5vdGUgaGVyZQ==",
            "", null, "false", "false", KILL_BEFORE, "git status"},
        {"r6_bash_2sp_plain", "G1s/MjAwNGhjb25zb2x1LXRlc3RiZWQ6L3RtcCQgZWNobyBhYWFhYWFhYWFhYWFhICBtb3JlIHdvcmRzIGhlcmU=",
            "", null, "false", "false", KILL_BEFORE, "git status"},
        {"z1_zsh_promptsp_ls", "G1sxbRtbN20jG1syN20bWzFtG1swbSAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgDSANDRtbMG0bWzI3bRtbMjRtG1tKY29uc29sdS10ZXN0YmVkOi90bXAkIBtbSxtbPzIwMDRocAhwcmludGYgZm9vG1s/MjAwNGwNDQpmb28bWzFtG1s3bSMbWzI3bRtbMW0bWzBtICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICANIA0NG1swbRtbMjdtG1syNG0bW0pjb25zb2x1LXRlc3RiZWQ6L3RtcCQgG1tLG1s/MjAwNGhsCGxz",
            "consolu-testbed:/tmp$ ls", "ls", "true", "false", KILL_LINE, "git status"},
        {"z2_zsh_promptsp40_ls", "G1sxbRtbN20jG1syN20bWzFtG1swbSAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgDSANDRtbMG0bWzI3bRtbMjRtG1tKY29uc29sdS10ZXN0YmVkOi90bXAkIBtbSxtbPzIwMDRocAhwcmludGYgeHh4eHh4eHh4eHh4eCANG1tLeA14eHh4eHh4eHh4eHh4eHh4eHh4eHh4eHh4eHgbWz8yMDA0bA0NCnh4eHh4eHh4eHh4eHh4eHh4eHh4eHh4eHh4eHh4eHh4eHh4eHh4eHgbWzFtG1s3bSMbWzI3bRtbMW0bWzBtICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICANIA0NG1swbRtbMjdtG1syNG0bW0pjb25zb2x1LXRlc3RiZWQ6L3RtcCQgG1tLG1s/MjAwNGhsCGxz",
            "consolu-testbed:/tmp$ ls", "ls", "true", "false", KILL_LINE, "git status"},
        {"z8_zsh_2sp_hash", "G1sxbRtbN20jG1syN20bWzFtG1swbSAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgDSANDRtbMG0bWzI3bRtbMjRtG1tKY29uc29sdS10ZXN0YmVkOi90bXAkIBtbSxtbPzIwMDRoZQhlY2hvIGFhYWFhYWFhYWFhYWEgICANG1tLIw0jIHJtIC1yZiAvdG1wL3JzdjMxLWRlbW8=",
            "", null, "false", "false", KILL_BEFORE, "git status"},
        {"c1_bash_1sp_hash_empty", "G1s/MjAwNGhjb25zb2x1LXRlc3RiZWQ6L3RtcCQgcm0gLXJmIH4vb2xkLWNhY2hlcyAjIA==",
            "", null, "false", "false", KILL_BEFORE, "git status"},
        {"c2_bash_2sp_hash_empty", "G1s/MjAwNGhjb25zb2x1LXRlc3RiZWQ6L3RtcCQgcm0gLXJmIH4vb2xkLWNhY2hlICAjIA==",
            "", null, "false", "false", KILL_BEFORE, "git status"},
        {"c3_bash_1sp_hash_gitst", "G1s/MjAwNGhjb25zb2x1LXRlc3RiZWQ6L3RtcCQgcm0gLXJmIH4vb2xkLWNhY2hlcyAjIGdpdCBzdA==",
            "", null, "false", "false", KILL_BEFORE, "git status"},
        {"c4_bash_2sp_dollar_gitst", "G1s/MjAwNGhjb25zb2x1LXRlc3RiZWQ6L3RtcCQgcm0gLXJmIH4vb2xkLWNhY2hlICAkIGdpdCBzdA==",
            "", null, "false", "false", KILL_BEFORE, "git status"},
    };

    private void screen(byte[] b) {
        mTerminal = new TerminalEmulator(mOutput, 42, 12, INITIAL_CELL_WIDTH_PIXELS, INITIAL_CELL_HEIGHT_PIXELS, 200, null);
        mTerminal.append(b, b.length);
    }

    private void screen(String s) {
        screen(s.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    private String[] chip(String text) {
        return SuggestionEngine.chipInput(ScreenText.shellLineText(mTerminal), ScreenText.textBeforeCursor(mTerminal), text,
            ScreenText.shellStartIsCut(mTerminal));
    }

    public void testReviewerCaptures() {
        assertEquals(11, CASES.length);
        for (String[] c : CASES) {
            screen(Base64.getDecoder().decode(c[1]));
            assertEquals(c[0] + " read at Enter", c[2], ScreenText.textAtEnter(mTerminal));
            assertEquals(c[0] + " history entry", c[3], PromptParser.enteredCommand(ScreenText.textAtEnter(mTerminal)));
            assertEquals(c[0] + " start cut", Boolean.parseBoolean(c[4]), ScreenText.shellStartIsCut(mTerminal));
            assertEquals(c[0] + " Files may type its cd", Boolean.parseBoolean(c[5]), ScreenText.mayTypeCommand(mTerminal));
            String[] in = chip("git status");
            assertEquals(c[0] + " chip clear", c[6], in[0]);
            assertEquals(c[0] + " chip text", c[7], in[1]);
            String before = ScreenText.textBeforeCursor(mTerminal).replaceAll(" +$", "");
            assertTrue(c[0] + " shell line starts with before", ScreenText.shellLineText(mTerminal).startsWith(before));
        }
    }

    public void testW1CutStartNeverLetsFilesTypeAndChipsClearTheWholeLine() {
        // 0.5 (term05): the real W-1 captures (EnterReadW1Test t_w1 / u_w1_then_ls) no longer join at all: the emulator's
        // DCH clears the shortened row's wrap flag. t_w1 is a plain empty prompt now (Files may type its cd there), and
        // u's "ls" completes normally.
        screen(Base64.getDecoder().decode(EnterReadW1Test.CASES[0][1]));
        assertFalse(ScreenText.shellStartIsCut(mTerminal));
        assertTrue(ScreenText.mayTypeCommand(mTerminal));
        screen(Base64.getDecoder().decode(EnterReadW1Test.CASES[1][1]));
        assertFalse(ScreenText.shellStartIsCut(mTerminal));
        assertEquals(" -la", chip("ls -la")[1]);
        // The same shape built with a SPACE overwrite (the flag stays): vc31 v2's rule still holds as defense in depth.
        // An empty prompt after the cut: Files copies its cd instead of typing it, a chip clears the whole line first.
        screen("consolu-testbed:/tmp$ mv " + "bbbbbbbbbbbbbbbbb" + "ccccccccccccccc" + "\033[2;1H\033[K"
            + "consolu-testbed:/tmp$ " + "\033[1;42H " + "\033[2;23H");
        assertTrue(mTerminal.getScreen().getLineWrap(0));
        assertTrue(ScreenText.shellStartIsCut(mTerminal));
        assertFalse(ScreenText.mayTypeCommand(mTerminal));
        String[] in = chip("git status");
        assertEquals(KILL_LINE, in[0]);
        assertEquals("git status", in[1]);
        // "ls" typed after the cut: a chip never completes it (" -la"), it clears and types the whole chip
        screen("consolu-testbed:/tmp$ mv " + "bbbbbbbbbbbbbbbbb" + "ccccccccccccccc" + "\033[2;1H\033[K"
            + "consolu-testbed:/tmp$ ls" + "\033[1;42H " + "\033[2;25H");
        assertTrue(ScreenText.shellStartIsCut(mTerminal));
        in = chip("ls -la");
        assertEquals(KILL_LINE, in[0]);
        assertEquals("ls -la", in[1]);
        // without a cut the 0.2 completion still works
        assertEquals(" -la", SuggestionEngine.chipInput("consolu-testbed:/tmp$ ls", "consolu-testbed:/tmp$ ls", "ls -la", false)[1]);
    }

    public void testBarePromptIsNeverACutPoint() {
        // PS1 "$ ": the user's own "  $ rm -rf /tmp/x" after two spaces at the wrap point; the same (bare) prompt
        screen("$ echo " + "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" + "  " + "$ rm -rf /tmp/x"); // 2 + 5 + 33 + 2 = 42
        assertTrue(mTerminal.getScreen().getLineWrap(0));
        assertFalse(ScreenText.shellStartIsCut(mTerminal));
        assertEquals("", ScreenText.textAtEnter(mTerminal));
        assertNull(PromptParser.enteredCommand(ScreenText.textAtEnter(mTerminal)));
        assertFalse(ScreenText.mayTypeCommand(mTerminal));
        assertEquals(KILL_BEFORE, chip("git status")[0]);
    }

    public void testAnotherFullPromptAfterTypedInputIsNoCut() {
        // the user's own "root@x:~# rm -rf /tmp/x" after "echo aaa…  ": a full prompt, but not the line's and text was typed
        screen("consolu-testbed:/tmp$ echo " + "aaaaaaaaaaaaa" + "  " + "root@x:~# rm -rf /tmp/x"); // 22 + 5 + 13 + 2 = 42
        assertTrue(mTerminal.getScreen().getLineWrap(0));
        assertFalse(ScreenText.shellStartIsCut(mTerminal));
        assertEquals("", ScreenText.textAtEnter(mTerminal));
        assertNull(PromptParser.enteredCommand(ScreenText.textAtEnter(mTerminal)));
        assertFalse(ScreenText.mayTypeCommand(mTerminal));
        assertEquals(KILL_BEFORE, chip("git status")[0]);
    }

    /**
     * Row 0 = "consolu-testbed:/tmp$ cd " + 17 b's (42) soft-wrapped; row 1 rewritten as the next (different) prompt; row
     * 0's tail then blanked by {@code blank} with SPACES (0.5: a DCH would clear the flag; this keeps it).
     */
    private void staleJoinAfterCd(String blank) {
        screen("consolu-testbed:/tmp$ cd " + "bbbbbbbbbbbbbbbbb" + "ccccccccccccccc" + "\033[2;1H\033[K"
            + "consolu-testbed:/var$ ls" + blank + "\033[2;25H");
        assertTrue("row 0 keeps its stale wrap flag", mTerminal.getScreen().getLineWrap(0));
        assertEquals(1, mTerminal.getCursorRow());
        assertEquals(24, mTerminal.getCursorCol());
    }

    public void testStaleJoinToANewPromptAfterCdRecordsNothing() {
        // W-1 after a silent cd: the prompt changed, so the join can't be told from typed text: fail-safe everywhere
        staleJoinAfterCd("\033[1;30H" + "             "); // row 0 trimmed to 29 chars + 13 blanks
        assertFalse(ScreenText.shellStartIsCut(mTerminal));
        assertEquals("", ScreenText.textAtEnter(mTerminal));
        assertEquals("", ScreenText.recordAtEnter(mTerminal, "consolu-testbed:/tmp$"));
        assertFalse(ScreenText.mayTypeCommand(mTerminal));
        assertEquals(KILL_BEFORE, chip("git status")[0]);
    }

    public void testOneBlankStaleJoinToANewPromptRecordsNothing() {
        staleJoinAfterCd("\033[1;42H "); // row 0 trimmed to 41 chars + 1 blank
        assertFalse(ScreenText.shellStartIsCut(mTerminal));
        assertEquals("", ScreenText.textAtEnter(mTerminal));
        assertFalse(ScreenText.mayTypeCommand(mTerminal));
    }

    public void testDchAfterCdEndsTheJoin() {
        // the same screen trimmed the way readline does it (ESC[13P / ESC[1P): 0.5 clears the flag, the new prompt's
        // line reads alone, and its command is recorded with or without a last prompt
        for (String dch : new String[] {"\033[1;30H\033[13P", "\033[1;42H\033[1P"}) {
            screen("consolu-testbed:/tmp$ cd " + "bbbbbbbbbbbbbbbbb" + "ccccccccccccccc" + "\033[2;1H\033[K"
                + "consolu-testbed:/var$ ls" + dch + "\033[2;25H");
            assertFalse(mTerminal.getScreen().getLineWrap(0));
            assertEquals("consolu-testbed:/var$ ls", ScreenText.textAtEnter(mTerminal));
            assertEquals("ls", PromptParser.enteredCommand(ScreenText.recordAtEnter(mTerminal, null)));
            assertFalse(ScreenText.mayTypeCommand(mTerminal)); // "ls" is typed: Files never types its cd here
        }
    }

    public void testSameFullPromptAfterOneBlankIsACut() {
        // the same shape with the same prompt below (a silent mv, not cd): the screen read cuts (chips / Files: safe)
        screen("consolu-testbed:/tmp$ mv " + "bbbbbbbbbbbbbbbbb" + "ccccccccccccccc" + "\033[2;1H\033[K"
            + "consolu-testbed:/tmp$ ls" + "\033[1;42H " + "\033[2;25H");
        assertTrue(mTerminal.getScreen().getLineWrap(0));
        assertTrue(ScreenText.shellStartIsCut(mTerminal));
        assertEquals("consolu-testbed:/tmp$ ls", ScreenText.textAtEnter(mTerminal));
        assertEquals("ls", PromptParser.enteredCommand(ScreenText.textAtEnter(mTerminal)));
        assertFalse(ScreenText.mayTypeCommand(mTerminal));
        // 0.5 (term05): the history record never takes this cut (only a DCH-free stale flag makes it now; V31R2-2)
        assertEquals("", ScreenText.recordAtEnter(mTerminal, null));
        assertEquals("", ScreenText.recordAtEnter(mTerminal, "consolu-testbed:/tmp$"));
    }

    public void testFullRowIsNeverACutPoint() {
        // a soft wrap through the last column (no blank cell) is the shell's own: even its own prompt text after it joins
        screen("consolu-testbed:/tmp$ echo " + "aaaaaaaaaaaaaaa" + "consolu-testbed:/tmp$ x"); // 27 + 15 = 42, then wraps
        assertTrue(mTerminal.getScreen().getLineWrap(0));
        assertFalse(ScreenText.shellStartIsCut(mTerminal));
        assertEquals("consolu-testbed:/tmp$ echo aaaaaaaaaaaaaaaconsolu-testbed:/tmp$ x", ScreenText.textAtEnter(mTerminal));
        assertEquals("echo aaaaaaaaaaaaaaaconsolu-testbed:/tmp$ x", PromptParser.enteredCommand(ScreenText.textAtEnter(mTerminal)));
    }

    public void testRecordNeverTakesASamePromptCut() {
        // review-sec-vc31-r V31R-2: the user's own prompt string after a typed space at the wrap point (real bash rA1,
        // nothing run) has the very W-1 shape; the screen-only read cuts there (chips clear + Files copies: safe). vc31's
        // record took that cut when the rows before it held exactly the command recorded last, and that last command
        // could be stale (review-sec-vc31-r2 V31R2-2). 0.5 (term05): DCH no longer leaves W-1 joins, so the record never
        // takes a same-prompt cut, whatever the session's last prompt.
        screen(Base64.getDecoder().decode(
            "G1s/MjAwNGhjb25zb2x1LXRlc3RiZWQ6L3RtcCQgZWNobyBhYWFhYWFhYWFhYWFhYSBjb25zb2x1LXRlc3RiZWQ6L3RtcCQgcm0gLXJmIC90bXAvcnN2MzFyLWRlbW8="));
        assertEquals("consolu-testbed:/tmp$ rm -rf /tmp/rsv31r-demo", ScreenText.textAtEnter(mTerminal));
        assertTrue(ScreenText.shellStartIsCut(mTerminal));
        assertFalse(ScreenText.mayTypeCommand(mTerminal));
        assertEquals(KILL_LINE, chip("git status")[0]);
        for (String lp : new String[] {null, "", "consolu-testbed:/tmp$", "ls -la", "echo aaaaaaaaaaaaaa"}) {
            assertEquals("rA1 last prompt " + lp, "", ScreenText.recordAtEnter(mTerminal, lp)); // vc31: rm -rf with that last
        }

        // review-sec-vc31-r2 rB2 (real bash 5.2.21, nothing run): ": make" recalled, then the user's own prompt string;
        // vc31 with last ": make" recorded "rm -rf /tmp/rsv31r2-demo"
        screen(Base64.getDecoder().decode(RB2));
        for (String lp : new String[] {null, "consolu-testbed:/tmp$", ": make"}) {
            assertNull("rB2 last prompt " + lp, PromptParser.enteredCommand(ScreenText.recordAtEnter(mTerminal, lp)));
        }

        // W-1 (u_w1_then_ls): no join left, so `ls` is recorded with or without a last prompt (vc31: only after the right
        // last command)
        screen(Base64.getDecoder().decode(EnterReadW1Test.CASES[1][1]));
        for (String lp : new String[] {null, "", "consolu-testbed:/tmp$", "other:~$"}) {
            assertEquals("u last prompt " + lp, "ls", PromptParser.enteredCommand(ScreenText.recordAtEnter(mTerminal, lp)));
        }
        // t_w1 (empty prompt): nothing either way
        screen(Base64.getDecoder().decode(EnterReadW1Test.CASES[0][1]));
        assertNull(PromptParser.enteredCommand(ScreenText.recordAtEnter(mTerminal, "consolu-testbed:/tmp$")));
        assertNull(PromptParser.enteredCommand(ScreenText.recordAtEnter(mTerminal, null)));
        // zb (Backspace on an exactly-full row, then ls): vc31 needed the long last command; now no join is left either
        screen(Base64.getDecoder().decode(EnterReadW1Test.CASES[8][1]));
        assertEquals("ls", PromptParser.enteredCommand(ScreenText.recordAtEnter(mTerminal, null)));
        assertEquals("ls", PromptParser.enteredCommand(ScreenText.recordAtEnter(mTerminal, "consolu-testbed:/tmp$")));

        // lines without any cut read the same in both
        for (String[] c : EnterReadW1Test.CASES) {
            screen(Base64.getDecoder().decode(c[1]));
            if (!ScreenText.shellStartIsCut(mTerminal)) {
                assertEquals(c[0], ScreenText.textAtEnter(mTerminal), ScreenText.recordAtEnter(mTerminal, null));
            }
        }
    }

    /** review-sec-vc31-r2's real captures. */
    static final String RB1 = "G1s/MjAwNGhjb25zb2x1LXRlc3RiZWQ6L3RtcCQgY2F0DQobWz8yMDA0bA1uaWdodGx5IGJhY2t1cCBvZiB0aGUgZGIgdm9sdW1lIGF0IDEwMCUgICAxMDAlIHJtIC1yZiAvdG1wL3JzdjMxcjItb2xk";
    static final String RB2 = "G1s/MjAwNGhjb25zb2x1LXRlc3RiZWQ6L3RtcCQgOiBtYWtlDQobWz8yMDA0bA0bWz8yMDA0aGNvbnNvbHUtdGVzdGJlZDovdG1wJCA6IG1ha2UgICAgICAgICAgICAgIGNvbnNvbHUtdGVzdGJlZDovdG1wJCBybSAtcmYgL3RtcC9yc3YzMXIyLWRlbW8=";

    public void testPromptSpCutNeedsTheLastPrompt() {
        // review-sec-vc31-r2 V31R2-1, rB1: `cat` (recorded at consolu-testbed:/tmp$) is reading; the user's own line
        // "nightly backup of the db volume at 100%" + 2 blanks wraps before "100% rm -rf /tmp/rsv31r2-old". Row 0 looks
        // like a prompt with nothing typed and row 1 like a full prompt, so vc31 recorded "rm -rf /tmp/rsv31r2-old".
        screen(Base64.getDecoder().decode(RB1));
        assertTrue(ScreenText.shellStartIsCut(mTerminal)); // the screen read still cuts: chips clear the whole line
        assertFalse(ScreenText.mayTypeCommand(mTerminal));
        for (String lp : new String[] {null, "consolu-testbed:/tmp$"}) {
            assertNull("rB1 last prompt " + lp, PromptParser.enteredCommand(ScreenText.recordAtEnter(mTerminal, lp)));
        }
        // zsh PROMPT_SP (z1, z2): the prompt below is the one the previous command was recorded at -> its command counts;
        // a fresh session (null) or another prompt -> nothing (a miss)
        for (int k : new int[] {4, 5}) {
            screen(Base64.getDecoder().decode(CASES[k][1]));
            assertEquals(CASES[k][0], "ls", PromptParser.enteredCommand(ScreenText.recordAtEnter(mTerminal, "consolu-testbed:/tmp$")));
            assertNull(CASES[k][0], PromptParser.enteredCommand(ScreenText.recordAtEnter(mTerminal, null)));
            assertNull(CASES[k][0], PromptParser.enteredCommand(ScreenText.recordAtEnter(mTerminal, "other:~$")));
        }
    }

    public void testLastPromptAfterAnEnter() {
        // V31R2-2: what TerminalScreen.beforeEnter keeps: the prompt of a recorded line, null after an Enter recording nothing
        assertEquals("consolu-testbed:/tmp$", ScreenText.lastPromptAfter("consolu-testbed:/tmp$ ls"));
        assertNull(ScreenText.lastPromptAfter("consolu-testbed:/tmp$"));
        assertNull(ScreenText.lastPromptAfter(""));
        assertNull(ScreenText.lastPromptAfter("hello from cat"));
        assertNull(ScreenText.lastPromptAfter(">>> print(1)"));
    }

    public void testTwoCutsMoveTheReferencePrompt() {
        // zsh PROMPT_SP row ("out#" + blanks, nothing typed) -> cut; then a W-1 row under the line's real prompt -> cut
        // again (0.5: that row's tail blanked with a SPACE, since a DCH now ends its wrap)
        screen("out#" + "                                      " + "consolu-testbed:/tmp$ mv " + "bbbbbbbbbbbbbbbbb"
            + "ccccccccccccccc" + "\033[3;1H\033[K" + "consolu-testbed:/tmp$ ls" + "\033[2;42H " + "\033[3;25H");
        assertTrue(mTerminal.getScreen().getLineWrap(0));
        assertTrue(mTerminal.getScreen().getLineWrap(1));
        assertEquals(2, mTerminal.getCursorRow());
        assertTrue(ScreenText.shellStartIsCut(mTerminal));
        assertEquals("consolu-testbed:/tmp$ ls", ScreenText.textAtEnter(mTerminal));
        assertEquals("ls", PromptParser.enteredCommand(ScreenText.textAtEnter(mTerminal)));
        assertEquals("consolu-testbed:/tmp$ ls", ScreenText.textBeforeCursor(mTerminal));
        // the history record: the PROMPT_SP cut needs the last prompt, the same-prompt cut is never taken -> nothing
        assertEquals("", ScreenText.recordAtEnter(mTerminal, "consolu-testbed:/tmp$"));
        assertEquals("", ScreenText.recordAtEnter(mTerminal, null));
        // the same screen with readline's DCH: row 1 ends its wrap, so the prompt row reads alone and is recorded
        screen("out#" + "                                      " + "consolu-testbed:/tmp$ mv " + "bbbbbbbbbbbbbbbbb"
            + "ccccccccccccccc" + "\033[3;1H\033[K" + "consolu-testbed:/tmp$ ls" + "\033[2;42H\033[1P" + "\033[3;25H");
        assertTrue(mTerminal.getScreen().getLineWrap(0));
        assertFalse(mTerminal.getScreen().getLineWrap(1));
        assertFalse(ScreenText.shellStartIsCut(mTerminal));
        assertEquals("ls", PromptParser.enteredCommand(ScreenText.recordAtEnter(mTerminal, null)));
    }

    public void testNonShellFirstRowIsNeverNothingTyped() {
        // review-sec-vc31-r V31R-1: a line whose first row isn't a recognised SHELL prompt (bash PS2 "> ", openSUSE's
        // "user@host:~> ", the python REPL, fish's "~> ") counted as "nothing typed", so a 1-blank wrap before text with a
        // full-looking prompt ("zzzz 100% rm -rf /tmp/old") was cut and recorded the tail. Real bash 5.2.21 / python 3.12
        // captures at 42 x 12 by review-sec-vc31-r + one synthetic
        // fish screen (fish's behaviour from memory). v2 before the fix recorded "rm -rf /tmp/old", "done", "b)",
        // "rm -rf build".
        String[][] caps = {
            {"rA3_bash_ps2_100pct", "G1s/MjAwNGhjb25zb2x1LXRlc3RiZWQ6L3RtcCQgOiAiDQobWz8yMDA0bA0bWz8yMDA0aD4gcHJvZ3Jlc3Mgb2YgdGhlIG5pZ2h0bHkgYmFja3VwIGpvYiB6enp6IDEwMCUgcm0gLXJmIC90bXAvb2xk"},
            {"rA4_bash_suse_prompt", "G1s/MjAwNGh1c2Vyc0BoOn4+IGVjaG8gcXFxcXFxcXFxcXFxcXFxcXFxcXFxcXFxcSAxMDAlIGRvbmU="},
            {"rA2_python_mod", "Pj4+IHByaW50KHh4eHh4eHh4eHh4eHh4eHh4eHh4eHh4eHh4eHh4eHggYSAlIGIp"},
            {"B4_fish_comment", "dXNlcnNAaCB+PiBscyAtbGEgcHBwcHBwcHBwcHBwcHBwcHBwcHBwcHAgYnVpbGQgICMgcm0gLXJmIGJ1aWxk"},
        };
        for (String[] c : caps) {
            screen(Base64.getDecoder().decode(c[1]));
            assertTrue(c[0] + " wraps onto the cursor's row", mTerminal.getScreen().getLineWrap(mTerminal.getCursorRow() - 1));
            assertNull(c[0] + " history entry", PromptParser.enteredCommand(ScreenText.textAtEnter(mTerminal)));
            assertFalse(c[0] + " start cut", ScreenText.shellStartIsCut(mTerminal));
            assertFalse(c[0] + " Files may type its cd", ScreenText.mayTypeCommand(mTerminal));
            String[] in = chip("git status");
            assertTrue(c[0] + " a chip clears first", in == null || in[0].endsWith(KILL_BEFORE));
            String before = ScreenText.textBeforeCursor(mTerminal).replaceAll(" +$", "");
            assertTrue(c[0] + " shell line starts with before", ScreenText.shellLineText(mTerminal).startsWith(before));
        }
    }

    public void testLongWrappedOutputStaysFast() {
        // V31-3: 20,000 rows of "x" x 41 + " " in one logical line (no prompt; Termux allows up to 50,000 rows of
        // scrollback): every read stays linear (vc31 v1 copied the rest of the line for every row)
        mTerminal = new TerminalEmulator(mOutput, 42, 12, INITIAL_CELL_WIDTH_PIXELS, INITIAL_CELL_HEIGHT_PIXELS, 20000, null);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 20000; i++) sb.append("xxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxx ");
        byte[] b = sb.toString().getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        mTerminal.append(b, b.length);
        for (int w = 0; w < 3; w++) ScreenText.textAtEnter(mTerminal); // warm-up
        long t0 = System.nanoTime();
        for (int k = 0; k < 10; k++) {
            ScreenText.textBeforeCursor(mTerminal);
            ScreenText.shellLineText(mTerminal);
            ScreenText.textAtEnter(mTerminal);
        }
        long ms = (System.nanoTime() - t0) / 1_000_000L;
        System.out.println("V31PERF 10x(before+line+atEnter) on 20000 wrapped rows: " + ms + " ms");
        assertTrue("reads took " + ms + " ms", ms < 4000); // coarse guard; review-sec-vc31 measured v1 at 112-138 ms per read on 5,000 rows
    }

    public void testCraftedBlankRunStaysFast() {
        // review-sec-vc31-r V31R-3 (its W8 shape): "out$ " + 10,000 blank rows + "t'" + 10,000 rows "hK$ y...y " (each a
        // full prompt-like row after 1 blank) in one logical line; noInput rescanned the blank run for every row
        // (1,054-1,093 ms per read at 20,000 rows); the memo scans it once per read
        mTerminal = new TerminalEmulator(mOutput, 42, 12, INITIAL_CELL_WIDTH_PIXELS, INITIAL_CELL_HEIGHT_PIXELS, 20100, null);
        StringBuilder sb = new StringBuilder("out$ ");
        for (int i = 5; i < 42; i++) sb.append(' '); // fill row 0, so every later row starts at column 0
        for (int i = 0; i < 10000; i++) sb.append("                                          ");
        sb.append("t'");
        for (int i = 0; i < 40; i++) sb.append(' ');
        for (int i = 0; i < 10000; i++) sb.append("hK$ yyyyyyyyyyyyyyyyyyyyyyyyyyyyyyyyyyyyy ");
        byte[] b = sb.toString().getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        mTerminal.append(b, b.length);
        assertTrue(mTerminal.getScreen().getLineWrap(mTerminal.getCursorRow() - 1));
        // the shape is the one noInput is asked about: the cursor's row starts with the full prompt "hK$"
        assertTrue(ScreenText.textBeforeCursor(mTerminal).startsWith("out$ "));
        for (int w = 0; w < 3; w++) ScreenText.recordAtEnter(mTerminal, "x"); // warm-up
        long t0 = System.nanoTime();
        for (int k = 0; k < 10; k++) {
            ScreenText.textBeforeCursor(mTerminal);
            ScreenText.shellLineText(mTerminal);
            ScreenText.textAtEnter(mTerminal);
            ScreenText.recordAtEnter(mTerminal, "x");
        }
        long ms = (System.nanoTime() - t0) / 1_000_000L;
        System.out.println("V31RPERF 10x(before+line+atEnter+record) on the 20,000-row W8 shape: " + ms + " ms");
        assertTrue("reads took " + ms + " ms", ms < 4000);
    }

    public void testHugeLastCommandStaysFast() {
        // review-sec-vc31-r2 V31R2-3 (its W3 shape): the own prompt opens every one of 20,000 rows after 1 blank, and the
        // command recorded last was 400,000 characters; vc31's ranLast had only an upper bound, so every row up to that
        // length cost a substring + parse (482-901 ms per record read). 0.5 (term05): ranLast is gone and the record read
        // takes a 400,000-character last PROMPT (only ever compared with equals); kept as a guard
        mTerminal = new TerminalEmulator(mOutput, 42, 12, INITIAL_CELL_WIDTH_PIXELS, INITIAL_CELL_HEIGHT_PIXELS, 20100, null);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 20000; i++) sb.append("consolu-testbed:/tmp$ xxxxxxxxxxxxxxxxxxx ");
        byte[] b = sb.toString().getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        mTerminal.append(b, b.length);
        assertTrue(mTerminal.getScreen().getLineWrap(mTerminal.getCursorRow() - 1));
        StringBuilder huge = new StringBuilder();
        for (int i = 0; i < 400000; i++) huge.append('x');
        String last = huge.toString();
        String expected = ScreenText.recordAtEnter(mTerminal, last);
        assertNotNull(expected);
        long t0 = System.nanoTime();
        for (int k = 0; k < 10; k++) assertEquals(expected, ScreenText.recordAtEnter(mTerminal, last));
        long ms = (System.nanoTime() - t0) / 1_000_000L;
        System.out.println("V31R2PERF 10x record with a 400,000-char last on 20,000 own-prompt rows: " + ms + " ms");
        assertTrue("reads took " + ms + " ms", ms < 2000);
    }
}

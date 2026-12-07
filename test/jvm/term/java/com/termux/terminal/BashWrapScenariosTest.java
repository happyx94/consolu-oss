package com.termux.terminal;

import com.lulabs.consolu.term.ScreenText;
import java.util.Base64;

/**
 * Lu Labs (Consolu) 0.4, F-1 + F-3 (vc30): 18 real bash 5 / GNU readline sessions at 42 columns (captured from a pty on
 * the build VM, Sat Nov 14 2026: TERM=xterm-256color, PS1 = the test bed's prompt, INPUTRC=/dev/null) replayed through
 * the emulator. Each case pins the rows' soft-wrap flags and what the history capture reads at the cursor's prompt
 * ({@link ScreenText#textAtEnter} since vc31; {@link ScreenText#textThroughCursorRow} in vc30), i.e. what Enter would
 * record.
 *
 * <p>Measured against the pre-vc30 emulator + ScreenText (build-manual/pre-vc30/bash-capture/pre2.out vs post2.out):
 * stale wrap flags in 9 of 18 cases and 5 wrong reads. i_f1_full and p_cjk_ctrl_u_cd read
 * "cd /tmp             consolu-testbed:/tmp$" (F-1); j_three_rows_ctrl_u_pwd read the previous command, its output and
 * the prompt as one line (F-1); g_cjk and s_cjk_three_rows inserted a space where readline padded the last cell before a
 * wide character (F-3). q_cjk_real_space keeps its typed space (readline wrapped it with " \\r", not
 * padding); since 0.5 (term05, F-3z) Enter records nothing there, as zsh's zle_highlight=(none) pad looks the same. a_left_insert pinned a pre-existing limit in vc30 (EMU-F-2): with the cursor moved back onto the first row,
 * the read stopped at the end of the cursor's row (the NIT-05 cut), so Enter there recorded the cut command
 * 「consolu-testbed:/tmp$ echo vc29 a verXy lo」; vc31's read takes the whole line (more cases: EnterReadW1Test).
 */
public class BashWrapScenariosTest extends TerminalTestCase {

    /** name, columns, base64 of the bytes bash wrote, wrap flags of the 12 screen rows, expected read. */
    private static final String[][] CASES = {
        {"a_left_insert", "42", "G1s/MjAwNGhjb25zb2x1LXRlc3RiZWQ6L3RtcCQgZWNobyB2YzI5IGEgdmVyeSBsb25nIGNoaXAgY29tbWFuZCBmb3Igc243IG9rCAgICAgICAgICAgICAgICAgICAgICAgIDRtbQRtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQwgICAhYeSBsb24bWzFAZxtbQRtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQw==",
            "100000000000", "consolu-testbed:/tmp$ echo vc29 a verXy long chip command for sn7 ok"},
        {"b_ctrl_w", "42", "G1s/MjAwNGhjb25zb2x1LXRlc3RiZWQ6L3RtcCQgZWNobyB2YzI5IGEgdmVyeSBsb25nIGNoaXAgY29tbWFuZCBmb3Igc243IG9rCAgbW0s=",
            "100000000000", "consolu-testbed:/tmp$ echo vc29 a very long chip command for sn7"},
        {"c_backspace_to_one_row", "42", "G1s/MjAwNGhjb25zb2x1LXRlc3RiZWQ6L3RtcCQgZWNobyB2YzI5IGEgdmVyeSBsb25nIGNoaXAgY29tbWFuZCBmb3Igc243IG9rCBtbSwgbW0sIG1tLCBtbSwgbW0sIG1tLCBtbSwgbW0sIG1tLCBtbSwgbW0sIG1tLCBtbSwgbW0sIG1tLCBtbSwgbW0sIG1tLCBtbSwgbW0sIG1tLCBtbSwgbW0sIG1tLDRtbSxtbQRtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbSw0KDRtbSxtbQRtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQwgbW0sIG1tLCBtbSwgbW0s=",
            "000000000000", "consolu-testbed:/tmp$ echo vc29 a ver"},
        {"d_history_recall", "42", "G1s/MjAwNGhjb25zb2x1LXRlc3RiZWQ6L3RtcCQgZWNobyB2YzI5IGEgdmVyeSBsb25nIGNoaXAgY29tbWFuZCBmb3Igc243IG9rDQobWz8yMDA0bA12YzI5IGEgdmVyeSBsb25nIGNoaXAgY29tbWFuZCBmb3Igc243IG9rDQobWz8yMDA0aGNvbnNvbHUtdGVzdGJlZDovdG1wJCBlY2hvIHZjMjkgYSB2ZXJ5IGxvbmcgY2hpcCBjb21tYW5kIGZvciBzbjcgb2s=",
            "100100000000", "consolu-testbed:/tmp$ echo vc29 a very long chip command for sn7 ok"},
        {"e_home_kill", "42", "G1s/MjAwNGhjb25zb2x1LXRlc3RiZWQ6L3RtcCQgZWNobyB2YzI5IGEgdmVyeSBsb25nIGNoaXAgY29tbWFuZCBmb3Igc243IG9rG1tBCAgIG1tLDQoNG1tLG1tBG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tD",
            "000000000000", "consolu-testbed:/tmp$"},
        {"f_ctrl_l", "42", "G1s/MjAwNGhjb25zb2x1LXRlc3RiZWQ6L3RtcCQgZWNobyB2YzI5IGEgdmVyeSBsb25nIGNoaXAgY29tbWFuZCBmb3Igc243IG9rG1tIG1sySmNvbnNvbHUtdGVzdGJlZDovdG1wJCBlY2hvIHZjMjkgYSB2ZXJ5IGxvbmcgY2hpcCBjb21tYW5kIGZvciBzbjcgb2s=",
            "100000000000", "consolu-testbed:/tmp$ echo vc29 a very long chip command for sn7 ok"},
        {"g_cjk", "42", "G1s/MjAwNGhjb25zb2x1LXRlc3RiZWQ6L3RtcCQgZWNobyDkuK3mloflrZfkuK3mloflrZfkuK0gG1tL5paH5a2X5Lit5paH5a2X5Lit5paH5a2X5Lit5paH5a2X5Lit5paH5a2X5Lit5paH5a2X",
            "100000000000", "consolu-testbed:/tmp$ echo \u4e2d\u6587\u5b57\u4e2d\u6587\u5b57\u4e2d\u6587\u5b57\u4e2d\u6587\u5b57\u4e2d\u6587\u5b57\u4e2d\u6587\u5b57\u4e2d\u6587\u5b57\u4e2d\u6587\u5b57"},
        {"h_ctrl_u_then_ls", "42", "G1s/MjAwNGhjb25zb2x1LXRlc3RiZWQ6L3RtcCQgZWNobyB2YzI5IGEgdmVyeSBsb25nIGNoaXAgY29tbWFuZCBmb3Igc243IG9rG1tBCAgIG1tLDQoNG1tLG1tBG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDbHM=",
            "000000000000", "consolu-testbed:/tmp$ ls"},
        {"i_f1_full", "42", "G1s/MjAwNGhjb25zb2x1LXRlc3RiZWQ6L3RtcCQgZWNobyB2YzI5IGEgdmVyeSBsb25nIGNoaXAgY29tbWFuZCBmb3Igc243IG9rG1tBCAgIG1tLDQoNG1tLG1tBG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDY2QgL3RtcA0KG1s/MjAwNGwNG1s/MjAwNGhjb25zb2x1LXRlc3RiZWQ6L3RtcCQg",
            "000000000000", "consolu-testbed:/tmp$"},
        {"j_three_rows_ctrl_u_pwd", "42", "G1s/MjAwNGhjb25zb2x1LXRlc3RiZWQ6L3RtcCQgZWNobyBhYmNkZWZnaGlqIGFiY2RlZmdoaWogYWJjZGVmZ2hpaiBhYmNkZWZnaGlqIGFiY2RlZmdoaWogYWJjZGVmZ2hpaiBhYmNkZWZnaGlqIGFiY2RlZmdoaWogYWJjZGVmZ2hpaiAgDRtbQRtbQRtbQRtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbSw0KDRtbSw0KDRtbSw0KDRtbSxtbQRtbQRtbQRtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQ3B3ZA0KG1s/MjAwNGwNL3RtcA0KG1s/MjAwNGhjb25zb2x1LXRlc3RiZWQ6L3RtcCQg",
            "000000000000", "consolu-testbed:/tmp$"},
        {"l_left40_kill", "42", "G1s/MjAwNGhjb25zb2x1LXRlc3RiZWQ6L3RtcCQgZWNobyB2YzI5IGEgdmVyeSBsb25nIGNoaXAgY29tbWFuZCBmb3Igc243IG9rCAgICAgICAgICAgICAgICAgICAgICAgIDRtbQRtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQwgICAgICAgICAgICAgIG1tLDQoNG1tLG1tBG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tD",
            "000000000000", "consolu-testbed:/tmp$ echo"},
        {"m_recall_then_down", "42", "G1s/MjAwNGhjb25zb2x1LXRlc3RiZWQ6L3RtcCQgZWNobyBoaQ0KG1s/MjAwNGwNaGkNChtbPzIwMDRoY29uc29sdS10ZXN0YmVkOi90bXAkIGVjaG8gdmMyOSBhIHZlcnkgbG9uZyBjaGlwIGNvbW1hbmQgZm9yIHNuNyBvaw0KG1s/MjAwNGwNdmMyOSBhIHZlcnkgbG9uZyBjaGlwIGNvbW1hbmQgZm9yIHNuNyBvaw0KG1s/MjAwNGhjb25zb2x1LXRlc3RiZWQ6L3RtcCQgZWNobyB2YzI5IGEgdmVyeSBsb25nIGNoaXAgY29tbWFuZCBmb3Igc243IG9rG1tBCAgIG1tLDQoNG1tLG1tBG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tD",
            "001000000000", "consolu-testbed:/tmp$"},
        {"n_clear_then_long", "42", "G1s/MjAwNGhjb25zb2x1LXRlc3RiZWQ6L3RtcCQgY2xlYXINChtbPzIwMDRsDRtbSBtbMkobWzNKG1s/MjAwNGhjb25zb2x1LXRlc3RiZWQ6L3RtcCQgZWNobyB2YzI5IGEgdmVyeSBsb25nIGNoaXAgY29tbWFuZCBmb3Igc243IG9r",
            "100000000000", "consolu-testbed:/tmp$ echo vc29 a very long chip command for sn7 ok"},
        {"o_recall_long_then_short", "42", "G1s/MjAwNGhjb25zb2x1LXRlc3RiZWQ6L3RtcCQgZWNobyB2YzI5IGEgdmVyeSBsb25nIGNoaXAgY29tbWFuZCBmb3Igc243IG9rDQobWz8yMDA0bA12YzI5IGEgdmVyeSBsb25nIGNoaXAgY29tbWFuZCBmb3Igc243IG9rDQobWz8yMDA0aGNvbnNvbHUtdGVzdGJlZDovdG1wJCBlY2hvIGhpDQobWz8yMDA0bA1oaQ0KG1s/MjAwNGhjb25zb2x1LXRlc3RiZWQ6L3RtcCQgZWNobyBoaQgIdmMyOSBhIHZlcnkgbG9uZyBjaGlwIGNvbW1hbmQgZm9yIHNuNyBvaxtbQRtbQxtbQ2hpG1tLDQoNG1tLG1tBG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tD",
            "100000000000", "consolu-testbed:/tmp$ echo hi"},
        {"p_cjk_ctrl_u_cd", "42", "G1s/MjAwNGhjb25zb2x1LXRlc3RiZWQ6L3RtcCQgZWNobyDkuK3mloflrZfkuK3mloflrZfkuK0gG1tL5paH5a2X5Lit5paH5a2X5Lit5paH5a2X5Lit5paH5a2X5Lit5paH5a2X5Lit5paH5a2XG1tBCAgICAgICAgICAgIG1tLDQoNG1tLG1tBG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDY2QgL3RtcA0KG1s/MjAwNGwNG1s/MjAwNGhjb25zb2x1LXRlc3RiZWQ6L3RtcCQg",
            "000000000000", "consolu-testbed:/tmp$"},
        {"q_cjk_real_space", "42", "G1s/MjAwNGhjb25zb2x1LXRlc3RiZWQ6L3RtcCQgZWNobyDkuK3mloflrZfkuK3mloflrZfkuK0gIA3mloflrZfkuK0=",
            "100000000000", ""}, // 0.5 (term05) F-3z: one blank before a wide char = suspect -> nothing recorded
        {"r_cjk_pad_then_run", "42", "G1s/MjAwNGhjb25zb2x1LXRlc3RiZWQ6L3RtcCQgZWNobyDkuK3mloflrZfkuK3mloflrZfkuK0gG1tL5paH5a2X5Lit5paH5a2X5Lit5paH5a2X5Lit5paH5a2X5Lit5paH5a2X5Lit5paH5a2XDQobWz8yMDA0bA3kuK3mloflrZfkuK3mloflrZfkuK3mloflrZfkuK3mloflrZfkuK3mloflrZfkuK3mloflrZfkuK3mloflrZfkuK3mloflrZcNChtbPzIwMDRoY29uc29sdS10ZXN0YmVkOi90bXAkIA==",
            "101000000000", "consolu-testbed:/tmp$"},
        {"s_cjk_three_rows", "42", "G1s/MjAwNGhjb25zb2x1LXRlc3RiZWQ6L3RtcCQgZWNobyDkuK3mloflrZfkuK3mloflrZfkuK0gG1tL5paH5a2X5Lit5paH5a2X5Lit5paH5a2X5Lit5paH5a2X5Lit5paH5a2X5Lit5paH5a2X5Lit5paH5a2X5Lit5paH5a2X5Lit5paH5a2X5Lit5paH5a2X5Lit5paH5a2X5Lit5paH5a2X",
            "110000000000", "consolu-testbed:/tmp$ echo \u4e2d\u6587\u5b57\u4e2d\u6587\u5b57\u4e2d\u6587\u5b57\u4e2d\u6587\u5b57\u4e2d\u6587\u5b57\u4e2d\u6587\u5b57\u4e2d\u6587\u5b57\u4e2d\u6587\u5b57\u4e2d\u6587\u5b57\u4e2d\u6587\u5b57\u4e2d\u6587\u5b57\u4e2d\u6587\u5b57\u4e2d\u6587\u5b57\u4e2d\u6587\u5b57"}
    };

    public void testRealBashSessions() {
        assertEquals(18, CASES.length);
        for (String[] c : CASES) {
            byte[] b = Base64.getDecoder().decode(c[2]);
            mTerminal = new TerminalEmulator(mOutput, Integer.parseInt(c[1]), 12, INITIAL_CELL_WIDTH_PIXELS,
                INITIAL_CELL_HEIGHT_PIXELS, 200, null);
            mTerminal.append(b, b.length);
            StringBuilder flags = new StringBuilder();
            for (int r = 0; r < mTerminal.mRows; r++) flags.append(mTerminal.getScreen().getLineWrap(r) ? '1' : '0');
            assertEquals(c[0] + " wrap flags", c[3], flags.toString());
            assertEquals(c[0] + " read at Enter", c[4], ScreenText.textAtEnter(mTerminal));
        }
    }

    public void testWidePadIsTheOnlyDroppedCell() {
        // g_cjk: row 0 = prompt + "echo " (27 cells) + 7 wide chars (14) = 41 cells, readline pads cell 41 → marked.
        String[] g = CASES[6];
        assertEquals("g_cjk", g[0]);
        byte[] b = Base64.getDecoder().decode(g[2]);
        withTerminalSized(42, 12);
        mTerminal.append(b, b.length);
        assertTrue(mTerminal.getScreen().getLineWidePad(0));
        assertFalse(mTerminal.getScreen().getLineWidePad(1));
        // q_cjk_real_space: the typed space sits in cell 41 → not padding.
        String[] q = CASES[15];
        assertEquals("q_cjk_real_space", q[0]);
        b = Base64.getDecoder().decode(q[2]);
        withTerminalSized(42, 12);
        mTerminal.append(b, b.length);
        assertTrue(mTerminal.getScreen().getLineWrap(0));
        assertFalse(mTerminal.getScreen().getLineWidePad(0));
        // the line's text keeps the typed space (a11y, copy); Enter records nothing since 0.5 (F-3z): zsh with
        // zle_highlight=(none) draws its pad as the very same plain space (the QA captures u vs v)
        assertEquals("consolu-testbed:/tmp$ echo \u4e2d\u6587\u5b57\u4e2d\u6587\u5b57\u4e2d \u6587\u5b57\u4e2d",
            ScreenText.logicalLine(mTerminal, 1).text.trim());
        assertEquals("", ScreenText.textAtEnter(mTerminal));
    }

    public void testWidePadClearedWhenLastCellWritten() {
        withTerminalSized(5, 3).enterString("abcd\u4e2d"); // 4 cells + a wide char that doesn't fit in cell 4
        assertTrue(mTerminal.getScreen().getLineWrap(0));
        assertTrue(mTerminal.getScreen().getLineWidePad(0));
        assertEquals("abcd\u4e2d", ScreenText.logicalLine(mTerminal, 1).text);
        enterString("\u001b[1;4Hd"); // write cell 3 (0-based) only: still padding in cell 4
        assertTrue(mTerminal.getScreen().getLineWidePad(0));
        enterString("\u001b[1;5He"); // now the last cell holds text
        assertFalse(mTerminal.getScreen().getLineWidePad(0));
        assertEquals("abcde\u4e2d", ScreenText.logicalLine(mTerminal, 1).text);
        // a narrow char wrapping from a written last cell never marks padding
        withTerminalSized(5, 3).enterString("abcde\u4e2d");
        assertTrue(mTerminal.getScreen().getLineWrap(0));
        assertFalse(mTerminal.getScreen().getLineWidePad(0));
        assertEquals("abcde\u4e2d", ScreenText.logicalLine(mTerminal, 1).text);
        // cleared rows start unpadded
        withTerminalSized(5, 3).enterString("abcd\u4e2d\u001b[2J");
        assertFalse(mTerminal.getScreen().getLineWidePad(0));
    }
}

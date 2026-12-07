package com.termux.terminal;

import com.lulabs.consolu.term.PromptParser;
import com.lulabs.consolu.term.ScreenText;
import java.util.Base64;

/**
 * Lu Labs (Consolu) 0.4, vc31: review-sec-vc30 W-1 + EMU-F-2. Nine more real bash 5 / GNU readline sessions at 42
 * columns (captured from a pty on the build VM, Sat Nov 14 2026, same setup as BashWrapScenariosTest:
 * build-manual/pre-vc31/bash-capture/cap4.py) replayed through the emulator, plus synthetic screens for the edges.
 *
 * <p>W-1: readline sometimes shortens a line's last row with DCH (ESC[nP), which keeps the row's old soft-wrap flag;
 * after a silent command the next prompt row joined the previous command and Enter recorded
 * 「: vc29 a very long chip command for sn7 ok」 + 20 blanks + 「consolu-testbed:/tmp$」 (t_w1_recall_3to2_silent,
 * measured on the vc30 code). EMU-F-2: Enter with the cursor moved back onto an earlier row of a wrapped command recorded
 * only up to the end of the cursor's row (y_f2_three_rows_left60, z_f2_left_then_home_typo, x_exact3_mid_bs_before_enter).
 * vc31's {@link ScreenText#textAtEnter} reads the whole shell line; a joined row ending in a blank cell followed by the
 * line's own full prompt is a stale join (readline only wraps by printing through the last column), and any other join
 * that may be stale (2+ blanks, or 1 blank before prompt-like text) records nothing. vc31 v2 (review-sec-vc31 V31-1/V31-2)
 * tightened the cut to the same full prompt: w/zb now cut at the 1-blank join to the same prompt (zb records its ls), the
 * user's own 2 spaces before plain text record nothing. More cases: EnterReadV31Test.
 */
public class EnterReadW1Test extends TerminalTestCase {

    /**
     * name, base64 of the bytes bash wrote (42 x 12), wrap flags, textAtEnter, textBeforeCursor, shellLineText, recorded.
     * 0.5 (term05): the DCH fix clears the flag of the row readline shortens: t/u/v lose row 6's (vc31: 110101100000),
     * w/x/zb row 2's (vc31: 111000000000); every read stays the same.
     */
    static final String[][] CASES = {
        {"t_w1_recall_3to2_silent", "G1s/MjAwNGhjb25zb2x1LXRlc3RiZWQ6L3RtcCQgOiBhYmNkZWZnaGlqIGFiY2RlZmdoaWogYWJjZGVmZ2hpaiBhYmNkZWZnaGlqIGFiY2RlZmdoaWogYWJjZGVmZ2hpaiBhYmNkZWZnaGlqIGFiY2RlZmdoaWogYWJjZGVmZ2hpaiB6eg0KG1s/MjAwNGwNG1s/MjAwNGhjb25zb2x1LXRlc3RiZWQ6L3RtcCQgOiB2YzI5IGEgdmVyeSBsb25nIGNoaXAgY29tbWFuZCBmb3Igc243IG9rDQobWz8yMDA0bA0bWz8yMDA0aGNvbnNvbHUtdGVzdGJlZDovdG1wJCA6IHZjMjkgYSB2ZXJ5IGxvbmcgY2hpcCBjb21tYW5kIGZvciBzbjcgb2sbW0EbW0MbW0NhYmNkZWZnaGlqIGFiY2RlZmdoG1tDaiBhYmNkZWZnaGlqIGFiY2RlZmdoaWogYWJjZGVmZ2hpaiBhYmNkZWZnaGlqIGFiY2RlZmdoaWogYWJjZGVmZ2hpaiBhYmNkZWZnaGlqIHp6G1tBG1tBCAgICAgICAgICAgICAgICAh2YzI5IGEgdmVyeSBsb25nIGNoG1tDG1syMFBwIGNvbW1hbmQgZm9yIHNuNyBvaw0KDRtbSxtbQRtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQw0KG1s/MjAwNGwNG1s/MjAwNGhjb25zb2x1LXRlc3RiZWQ6L3RtcCQg",
            "110101000000", "consolu-testbed:/tmp$", "consolu-testbed:/tmp$ ", "consolu-testbed:/tmp$", null},
        {"u_w1_then_ls", "G1s/MjAwNGhjb25zb2x1LXRlc3RiZWQ6L3RtcCQgOiBhYmNkZWZnaGlqIGFiY2RlZmdoaWogYWJjZGVmZ2hpaiBhYmNkZWZnaGlqIGFiY2RlZmdoaWogYWJjZGVmZ2hpaiBhYmNkZWZnaGlqIGFiY2RlZmdoaWogYWJjZGVmZ2hpaiB6eg0KG1s/MjAwNGwNG1s/MjAwNGhjb25zb2x1LXRlc3RiZWQ6L3RtcCQgOiB2YzI5IGEgdmVyeSBsb25nIGNoaXAgY29tbWFuZCBmb3Igc243IG9rDQobWz8yMDA0bA0bWz8yMDA0aGNvbnNvbHUtdGVzdGJlZDovdG1wJCA6IHZjMjkgYSB2ZXJ5IGxvbmcgY2hpcCBjb21tYW5kIGZvciBzbjcgb2sbW0EbW0MbW0NhYmNkZWZnaGlqIGFiY2RlZmdoG1tDaiBhYmNkZWZnaGlqIGFiY2RlZmdoaWogYWJjZGVmZ2hpaiBhYmNkZWZnaGlqIGFiY2RlZmdoaWogYWJjZGVmZ2hpaiBhYmNkZWZnaGlqIHp6G1tBG1tBCAgICAgICAgICAgICAgICAh2YzI5IGEgdmVyeSBsb25nIGNoG1tDG1syMFBwIGNvbW1hbmQgZm9yIHNuNyBvaw0KDRtbSxtbQRtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQw0KG1s/MjAwNGwNG1s/MjAwNGhjb25zb2x1LXRlc3RiZWQ6L3RtcCQgbHM=",
            "110101000000", "consolu-testbed:/tmp$ ls", "consolu-testbed:/tmp$ ls", "consolu-testbed:/tmp$ ls", "ls"},
        {"v_recall3_to2_before_enter", "G1s/MjAwNGhjb25zb2x1LXRlc3RiZWQ6L3RtcCQgOiBhYmNkZWZnaGlqIGFiY2RlZmdoaWogYWJjZGVmZ2hpaiBhYmNkZWZnaGlqIGFiY2RlZmdoaWogYWJjZGVmZ2hpaiBhYmNkZWZnaGlqIGFiY2RlZmdoaWogYWJjZGVmZ2hpaiB6eg0KG1s/MjAwNGwNG1s/MjAwNGhjb25zb2x1LXRlc3RiZWQ6L3RtcCQgOiB2YzI5IGEgdmVyeSBsb25nIGNoaXAgY29tbWFuZCBmb3Igc243IG9rDQobWz8yMDA0bA0bWz8yMDA0aGNvbnNvbHUtdGVzdGJlZDovdG1wJCA6IHZjMjkgYSB2ZXJ5IGxvbmcgY2hpcCBjb21tYW5kIGZvciBzbjcgb2sbW0EbW0MbW0NhYmNkZWZnaGlqIGFiY2RlZmdoG1tDaiBhYmNkZWZnaGlqIGFiY2RlZmdoaWogYWJjZGVmZ2hpaiBhYmNkZWZnaGlqIGFiY2RlZmdoaWogYWJjZGVmZ2hpaiBhYmNkZWZnaGlqIHp6G1tBG1tBCAgICAgICAgICAgICAgICAh2YzI5IGEgdmVyeSBsb25nIGNoG1tDG1syMFBwIGNvbW1hbmQgZm9yIHNuNyBvaw0KDRtbSxtbQRtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQw==",
            "110101000000", "consolu-testbed:/tmp$ : vc29 a very long chip command for sn7 ok",
            "consolu-testbed:/tmp$ : vc29 a very long chip command for sn7 ok",
            "consolu-testbed:/tmp$ : vc29 a very long chip command for sn7 ok", ": vc29 a very long chip command for sn7 ok"},
        {"w_exact3_mid_bs_silent", "G1s/MjAwNGhjb25zb2x1LXRlc3RiZWQ6L3RtcCQgOiBhYmNkZWZnaGlqYWJjZGVmZ2hpamFiY2RlZmdoaWphYmNkZWZnaGlqYWJjZGVmZ2hpamFiY2RlZmdoaWphYmNkZWZnaGlqYWJjZGVmZ2hpamFiY2RlZmdoaWphYmNkZWZnaGlqYWIgDRtbQRtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQwgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgNG1tBG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDCAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICA0bW0EbW0MbW0MbW0MbW0MbW0MbW0MbW0MbW0MbW0MbW0MbW0MbW0MbW0MbW0MbW0MbW0MbW0MbW0MbW0MbW0MbW0MbW0MbW0MbW0MbW0MbW0MbW0MbW0MbW0MbW0MbW0MbW0MbW0MbW0MbW0MbW0MbW0MbW0MbW0MbW0MbW0MICAgICAhjZGVmZ2hpamFiY2RlZmdoaWphYmNkZWZnaGlqYWJjZGVmZ2hpamFiY2RlZmdoaWphYhtbMVBjZGVmZ2hpamFiY2RlZmdoaWphYmNkZWZnaGlqYWJjZGVmZ2hpamFiDQoNG1tLG1tBG1tBG1tBG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDDQoNCg0NChtbPzIwMDRsDRtbPzIwMDRoY29uc29sdS10ZXN0YmVkOi90bXAkIA==",
            "110000000000", "consolu-testbed:/tmp$", "consolu-testbed:/tmp$ ", "consolu-testbed:/tmp$", null},
        {"x_exact3_mid_bs_before_enter", "G1s/MjAwNGhjb25zb2x1LXRlc3RiZWQ6L3RtcCQgOiBhYmNkZWZnaGlqYWJjZGVmZ2hpamFiY2RlZmdoaWphYmNkZWZnaGlqYWJjZGVmZ2hpamFiY2RlZmdoaWphYmNkZWZnaGlqYWJjZGVmZ2hpamFiY2RlZmdoaWphYmNkZWZnaGlqYWIgDRtbQRtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQwgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgNG1tBG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDCAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICA0bW0EbW0MbW0MbW0MbW0MbW0MbW0MbW0MbW0MbW0MbW0MbW0MbW0MbW0MbW0MbW0MbW0MbW0MbW0MbW0MbW0MbW0MbW0MbW0MbW0MbW0MbW0MbW0MbW0MbW0MbW0MbW0MbW0MbW0MbW0MbW0MbW0MbW0MbW0MbW0MbW0MbW0MICAgICAhjZGVmZ2hpamFiY2RlZmdoaWphYmNkZWZnaGlqYWJjZGVmZ2hpamFiY2RlZmdoaWphYhtbMVBjZGVmZ2hpamFiY2RlZmdoaWphYmNkZWZnaGlqYWJjZGVmZ2hpamFiDQoNG1tLG1tBG1tBG1tBG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tD",
            "110000000000",
            "consolu-testbed:/tmp$ : abcdefghijacdefghijabcdefghijabcdefghijabcdefghijabcdefghijabcdefghijabcdefghijabcdefghijabcdefghijab",
            "consolu-testbed:/tmp$ : abcdefghija",
            "consolu-testbed:/tmp$ : abcdefghijacdefghijabcdefghijabcdefghijabcdefghijabcdefghijabcdefghijabcdefghijabcdefghijabcdefghijab",
            ": abcdefghijacdefghijabcdefghijabcdefghijabcdefghijabcdefghijabcdefghijabcdefghijabcdefghijabcdefghijab"},
        {"y_f2_three_rows_left60", "G1s/MjAwNGhjb25zb2x1LXRlc3RiZWQ6L3RtcCQgZWNobyBhYmNkZWZnaGlqIGFiY2RlZmdoaWogYWJjZGVmZ2hpaiBhYmNkZWZnaGlqIGFiY2RlZmdoaWogYWJjZGVmZ2hpaiBhYmNkZWZnaGlqIGFiY2RlZmdoaWogYWJjZGVmZ2hpaiAgDRtbQRtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQwgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgNG1tBG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDCAgICAgICAgICAgICAgICAg=",
            "111000000000",
            "consolu-testbed:/tmp$ echo abcdefghij abcdefghij abcdefghij abcdefghij abcdefghij abcdefghij abcdefghij abcdefghij abcdefghij",
            "consolu-testbed:/tmp$ echo abcdefghij abcdefghij abcdefghij abcdef",
            "consolu-testbed:/tmp$ echo abcdefghij abcdefghij abcdefghij abcdefghij abcdefghij abcdefghij abcdefghij abcdefghij abcdefghij",
            "echo abcdefghij abcdefghij abcdefghij abcdefghij abcdefghij abcdefghij abcdefghij abcdefghij abcdefghij"},
        {"z_f2_left_then_home_typo", "G1s/MjAwNGhjb25zb2x1LXRlc3RiZWQ6L3RtcCQgZWNobyB2YzI5IGEgdmVyeSBsb25nIGNoaXAgY29tbWFuZCBmb3Igc243IG9rG1tBCAgIc3VkbyBlY2hvIHZjMjkgYSB2ZXJ5G1tDG1s1QGxvbmcgG1tBG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tD",
            "100000000000", "consolu-testbed:/tmp$ sudo echo vc29 a very long chip command for sn7 ok",
            "consolu-testbed:/tmp$ sudo ", "consolu-testbed:/tmp$ sudo echo vc29 a very long chip command for sn7 ok",
            "sudo echo vc29 a very long chip command for sn7 ok"},
        {"za_ctrlw_3to2_silent", "G1s/MjAwNGhjb25zb2x1LXRlc3RiZWQ6L3RtcCQgOiBhYmNkZWZnaGlqYWJjZGVmZ2hpamFiY2RlZmdoaWphYmNkZWZnaGlqYWJjZGVmZ2hpamFiY2RlZmdoaWphYmNkZWZnaGlqYWJjZGVmZ2hpamFiY2RlZmdoaWphYmNkZWZnaGlqYWIgDRtbQRtbQRtbQRtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbSw0KDRtbSw0KDRtbSw0KDRtbSxtbQRtbQRtbQRtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQwgIG1tLBw0KG1s/MjAwNGwNG1s/MjAwNGhjb25zb2x1LXRlc3RiZWQ6L3RtcCQg",
            "000000000000", "consolu-testbed:/tmp$", "consolu-testbed:/tmp$ ", "consolu-testbed:/tmp$", null},
        {"zb_exact3_mid_bs_then_ls", "G1s/MjAwNGhjb25zb2x1LXRlc3RiZWQ6L3RtcCQgOiBhYmNkZWZnaGlqYWJjZGVmZ2hpamFiY2RlZmdoaWphYmNkZWZnaGlqYWJjZGVmZ2hpamFiY2RlZmdoaWphYmNkZWZnaGlqYWJjZGVmZ2hpamFiY2RlZmdoaWphYmNkZWZnaGlqYWIgDRtbQRtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQxtbQwgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgNG1tBG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDCAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICA0bW0EbW0MbW0MbW0MbW0MbW0MbW0MbW0MbW0MbW0MbW0MbW0MbW0MbW0MbW0MbW0MbW0MbW0MbW0MbW0MbW0MbW0MbW0MbW0MbW0MbW0MbW0MbW0MbW0MbW0MbW0MbW0MbW0MbW0MbW0MbW0MbW0MbW0MbW0MbW0MbW0MbW0MICAgICAhjZGVmZ2hpamFiY2RlZmdoaWphYmNkZWZnaGlqYWJjZGVmZ2hpamFiY2RlZmdoaWphYhtbMVBjZGVmZ2hpamFiY2RlZmdoaWphYmNkZWZnaGlqYWJjZGVmZ2hpamFiDQoNG1tLG1tBG1tBG1tBG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDG1tDDQoNCg0NChtbPzIwMDRsDRtbPzIwMDRoY29uc29sdS10ZXN0YmVkOi90bXAkIGxz",
            "110000000000", "consolu-testbed:/tmp$ ls", "consolu-testbed:/tmp$ ls", "consolu-testbed:/tmp$ ls", "ls"},
    };

    private void screen(int cols, byte[] b) {
        mTerminal = new TerminalEmulator(mOutput, cols, 12, INITIAL_CELL_WIDTH_PIXELS, INITIAL_CELL_HEIGHT_PIXELS, 200, null);
        mTerminal.append(b, b.length);
    }

    private void screen(String s) {
        screen(42, s.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    private String flags() {
        StringBuilder f = new StringBuilder();
        for (int r = 0; r < mTerminal.mRows; r++) f.append(mTerminal.getScreen().getLineWrap(r) ? '1' : '0');
        return f.toString();
    }

    public void testRealBashSessions() {
        assertEquals(9, CASES.length);
        for (String[] c : CASES) {
            screen(42, Base64.getDecoder().decode(c[1]));
            assertEquals(c[0] + " wrap flags", c[2], flags());
            assertEquals(c[0] + " read at Enter", c[3], ScreenText.textAtEnter(mTerminal));
            assertEquals(c[0] + " before cursor", c[4], ScreenText.textBeforeCursor(mTerminal));
            assertEquals(c[0] + " shell line", c[5], ScreenText.shellLineText(mTerminal));
            assertEquals(c[0] + " history entry", c[6], PromptParser.enteredCommand(ScreenText.textAtEnter(mTerminal)));
            // chips: the line read always starts with the text before the cursor (SuggestionEngine.chipInput relies on it)
            String before = ScreenText.textBeforeCursor(mTerminal).replaceAll(" +$", "");
            assertTrue(c[0] + " shell line starts with before", ScreenText.shellLineText(mTerminal).startsWith(before));
        }
    }

    public void testDchEndsTheW1JoinAtTheSource() {
        // vc30 read (textThroughCursorRow, removed in 0.5) here: 「: vc29 a very long chip command for sn7 ok」 + 20 blanks +
        // 「consolu-testbed:/tmp$ ls」; vc31 cut it on screen and needed the last command to record "ls". 0.5 (term05): the
        // emulator's DCH clears the row's wrap flag, so the prompt row is its own line and no cut or gate is needed.
        screen(42, Base64.getDecoder().decode(CASES[1][1]));
        int cy = mTerminal.getCursorRow();
        assertEquals(cy, ScreenText.logicalLine(mTerminal, cy).startRow);
        assertFalse(ScreenText.shellStartIsCut(mTerminal));
        assertEquals("consolu-testbed:/tmp$ ls", ScreenText.textAtEnter(mTerminal));
        assertEquals("ls", PromptParser.enteredCommand(ScreenText.recordAtEnter(mTerminal, null)));
    }

    /**
     * Row 0 = prompt + "echo " + 15 a's (exactly 42), wrapped onto row 1; then row 1 rewritten and row 0's tail blanked
     * with SPACES (0.5: a DCH no longer leaves the flag, so the stale join is built the way only a program overwriting the
     * cells itself could; the screen rules stay as defense in depth).
     */
    private void staleJoin(String row1) {
        screen("consolu-testbed:/tmp$ echo " + "aaaaaaaaaaaaaaa" + "bbbbbbbbbbbbbbb"
            + "\033[2;1H\033[K" + row1 + "\033[1;30H" + "             " + "\033[1;30H");
        assertTrue("row 0 keeps its stale wrap flag", mTerminal.getScreen().getLineWrap(0));
        assertEquals(0, mTerminal.getCursorRow());
        assertEquals(29, mTerminal.getCursorCol());
    }

    public void testDchOnTheFirstRowClearsItsWrapFlag() {
        // the same screen trimmed the way readline does it (ESC[13P): 0.5 clears the flag, so row 1 is its own line
        screen("consolu-testbed:/tmp$ echo " + "aaaaaaaaaaaaaaa" + "bbbbbbbbbbbbbbb"
            + "\033[2;1H\033[K" + "consolu-testbed:/tmp$ ls" + "\033[1;30H\033[13P");
        assertFalse(mTerminal.getScreen().getLineWrap(0));
        assertEquals("consolu-testbed:/tmp$ echo aa", ScreenText.textAtEnter(mTerminal));
        assertEquals("echo aa", PromptParser.enteredCommand(ScreenText.recordAtEnter(mTerminal, null)));
    }

    public void testStaleJoinToAPromptBelowTheCursorEndsTheCommand() {
        // the 0.3 NIT-05 shape: a prompt row joined below the cursor's row is cut off, the command still recorded
        staleJoin("consolu-testbed:/tmp$ ls");
        assertEquals("consolu-testbed:/tmp$ echo aa", ScreenText.textAtEnter(mTerminal));
        assertEquals("echo aa", PromptParser.enteredCommand(ScreenText.textAtEnter(mTerminal)));
    }

    public void testStaleJoinToOtherTextBelowTheCursorRecordsNothing() {
        staleJoin("zzz not a prompt");
        assertEquals("", ScreenText.textAtEnter(mTerminal));
        assertNull(PromptParser.enteredCommand(ScreenText.textAtEnter(mTerminal)));
    }

    public void testUsersOwnDoubleSpaceAtTheWrapPointIsFailSafe() {
        // 22 + 5 + 13 = 40 cells, then the user's own two spaces fill the row, "tail" wraps: looks like a stale join
        screen("consolu-testbed:/tmp$ echo " + "bbbbbbbbbbbbb" + "  " + "tail");
        assertEquals("100000000000", flags());
        assertEquals("", ScreenText.textAtEnter(mTerminal)); // vc31 v2: 2+ blanks, no confirmed prompt after: nothing
        assertNull(PromptParser.enteredCommand(ScreenText.textAtEnter(mTerminal)));
        assertFalse(ScreenText.shellStartIsCut(mTerminal)); // the chips read the whole line (and clear it first)
        mTerminal.append("\033[1;10H".getBytes(), 7); // cursor back onto the first row
        assertEquals("", ScreenText.textAtEnter(mTerminal));
        assertNull(PromptParser.enteredCommand(ScreenText.textAtEnter(mTerminal)));
    }

    public void testOneTypedSpaceAtTheWrapPointStillJoins() {
        // 22 + 5 + 14 = 41 cells + one typed space = 42, then "next" wraps: a soft wrap, the whole command counts
        screen("consolu-testbed:/tmp$ echo " + "bbbbbbbbbbbbbb" + " " + "next");
        assertEquals("100000000000", flags());
        assertEquals("consolu-testbed:/tmp$ echo bbbbbbbbbbbbbb next", ScreenText.textAtEnter(mTerminal));
        assertEquals("echo bbbbbbbbbbbbbb next", PromptParser.enteredCommand(ScreenText.textAtEnter(mTerminal)));
    }

    public void testCursorOnTheFirstRowReadsTheWholeWrappedCommand() {
        // EMU-F-2 on a synthetic screen: 22 + 30 = 52 cells, cursor moved back to row 0 column 30
        screen("consolu-testbed:/tmp$ rm -rf ~/projects/old-build-cache" + "\033[1;31H");
        assertEquals("100000000000", flags());
        assertEquals("consolu-testbed:/tmp$ rm -rf ~/projects/old-build-cache", ScreenText.textAtEnter(mTerminal));
        // (the vc30 read stopped at the cursor's row: "consolu-testbed:/tmp$ rm -rf ~/projects/ol"; removed in 0.5)
        assertEquals("rm -rf ~/projects/old-build-cache", PromptParser.enteredCommand(ScreenText.recordAtEnter(mTerminal, null)));
    }
}

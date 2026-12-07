package com.termux.terminal;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Consolu (Lu Labs) emulator checks on top of upstream's suite: true color, 256 colors, alternate screen (vim/htop),
 * scroll regions, wrap, bracketed paste, mouse tracking modes, OSC title, OSC 7 cwd, OSC 52 (java.util.Base64),
 * wide CJK (zh-TW) alignment, locale-proof replies.
 */
public class ConsoluEmulatorTest extends TerminalTestCase {

    /** Mock output that also records OSC 7 reports. */
    static final class CwdOutput extends MockTerminalOutput {
        final List<String> cwds = new ArrayList<>();

        @Override
        public void onWorkingDirectoryChanged(String uri) {
            cwds.add(uri);
        }
    }

    private CwdOutput mCwdOutput;

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        mCwdOutput = new CwdOutput();
    }

    private void sizedWithCwdOutput(int cols, int rows) {
        mOutput = mCwdOutput;
        mTerminal = new TerminalEmulator(mOutput, cols, rows, INITIAL_CELL_WIDTH_PIXELS, INITIAL_CELL_HEIGHT_PIXELS, rows * 2, null);
    }

    public void testTrueColorForegroundAndBackground() {
        withTerminalSized(4, 2).enterString("\033[38;2;10;20;30mA\033[48;2;200;100;50mB\033[0mC");
        assertForegroundColorAt(0, 0, 0xff0a141e);
        assertForegroundColorAt(0, 1, 0xff0a141e);
        assertBackgroundColorAt(0, 1, 0xffc86432);
        // After SGR 0: default colors (indices, not ARGB).
        assertEquals(TextStyle.COLOR_INDEX_FOREGROUND, TextStyle.decodeForeColor(getStyleAt(0, 2)));
        assertEquals(TextStyle.COLOR_INDEX_BACKGROUND, TextStyle.decodeBackColor(getStyleAt(0, 2)));
    }

    public void testTrueColorColonSyntax() {
        // ITU T.416 colon form used by some apps (e.g. newer vim with termguicolors).
        withTerminalSized(4, 2).enterString("\033[38:2::1:2:3mA");
        assertForegroundColorAt(0, 0, 0xff010203);
    }

    public void testSgr256And16() {
        withTerminalSized(6, 2).enterString("\033[38;5;196mA\033[48;5;21mB\033[31mC\033[91mD\033[0;1;32mE");
        assertEquals(196, TextStyle.decodeForeColor(getStyleAt(0, 0)));
        assertEquals(21, TextStyle.decodeBackColor(getStyleAt(0, 1)));
        assertEquals(1, TextStyle.decodeForeColor(getStyleAt(0, 2)));
        assertEquals(9, TextStyle.decodeForeColor(getStyleAt(0, 3)));
        assertEquals(2, TextStyle.decodeForeColor(getStyleAt(0, 4)));
        assertTrue((TextStyle.decodeEffect(getStyleAt(0, 4)) & TextStyle.CHARACTER_ATTRIBUTE_BOLD) != 0);
    }

    public void testAlternateScreenLikeVim() {
        withTerminalSized(5, 3).enterString("$ ls\r\nfile1");
        assertLinesAre("$ ls ", "file1", "     ");
        // vim: save cursor + switch to alt screen + clear.
        enterString("\033[?1049h\033[H\033[2J~\r\n~\r\n:wq");
        assertTrue(mTerminal.isAlternateBufferActive());
        assertLinesAre("~    ", "~    ", ":wq  ");
        // quit: restore main screen and cursor.
        enterString("\033[?1049l");
        assertFalse(mTerminal.isAlternateBufferActive());
        assertLinesAre("$ ls ", "file1", "     ");
        assertCursorAt(1, 4);
    }

    public void testAlternateScreenHasNoScrollback() {
        withTerminalSized(3, 2).enterString("\033[?1049h1\r\n2\r\n3\r\n4");
        assertEquals(0, mTerminal.getScreen().getActiveTranscriptRows());
        enterString("\033[?1049l");
    }

    public void testScrollRegionLikeHtop() {
        // Rows 2..3 scroll, row 1 (header) and 4 (footer) stay.
        withTerminalSized(3, 4).enterString("HHH\r\nAAA\r\nBBB\r\nFFF");
        enterString("\033[2;3r\033[3;1H\nCCC");
        assertLinesAre("HHH", "BBB", "CCC", "FFF");
    }

    public void testAutoWrapAndNoWrap() {
        withTerminalSized(3, 3).enterString("abcdef");
        assertLinesAre("abc", "def", "   ");
        assertLineWraps(true, false, false);
        enterString("\033[?7l\033[3;1Hxyzw"); // DECAWM off: last column is overwritten.
        assertLineIs(2, "xyw");
    }

    public void testBracketedPaste() {
        withTerminalSized(3, 3);
        mTerminal.paste("ls -la\n");
        assertEquals("ls -la\r", mOutput.getOutputAndClear());
        enterString("\033[?2004h");
        mTerminal.paste("echo hi\n");
        assertEquals("\033[200~echo hi\r\033[201~", mOutput.getOutputAndClear());
        // A pasted bracket terminator must not escape the bracket (paste injection).
        mTerminal.paste("x\033[201~rm -rf /\n");
        String out = mOutput.getOutputAndClear();
        assertTrue(out.startsWith("\033[200~"));
        assertTrue(out.endsWith("\033[201~"));
        assertEquals("only one end marker", out.indexOf("\033[201~"), out.lastIndexOf("\033[201~"));
    }

    public void testMouseTrackingFlagsAndSgrReports() {
        withTerminalSized(80, 24);
        assertFalse(mTerminal.isMouseTrackingActive());
        enterString("\033[?1000h");
        assertTrue(mTerminal.isMouseTrackingActive());
        mTerminal.sendMouseEvent(TerminalEmulator.MOUSE_LEFT_BUTTON, 3, 4, true);
        assertEquals("\033[M" + (char) 32 + (char) (32 + 3) + (char) (32 + 4), mOutput.getOutputAndClear());
        enterString("\033[?1006h"); // SGR protocol (htop, vim mouse=a, tmux)
        mTerminal.sendMouseEvent(TerminalEmulator.MOUSE_LEFT_BUTTON, 120, 30, true);
        assertEquals("\033[<0;80;24M", mOutput.getOutputAndClear()); // clipped to the screen
        mTerminal.sendMouseEvent(TerminalEmulator.MOUSE_WHEELUP_BUTTON, 5, 5, true);
        assertEquals("\033[<64;5;5M", mOutput.getOutputAndClear());
        enterString("\033[?1002h"); // button-event tracking replaces press/release
        assertTrue(mTerminal.isMouseTrackingActive());
        enterString("\033[?1002l");
        assertFalse(mTerminal.isMouseTrackingActive());
    }

    public void testSgrMouseReportIsLocaleProof() {
        java.util.Locale old = java.util.Locale.getDefault();
        try {
            java.util.Locale.setDefault(java.util.Locale.forLanguageTag("ar-EG"));
            withTerminalSized(10, 10).enterString("\033[?1000h\033[?1006h");
            mTerminal.sendMouseEvent(TerminalEmulator.MOUSE_LEFT_BUTTON, 7, 8, false);
            assertEquals("\033[<0;7;8m", mOutput.getOutputAndClear());
        } finally {
            java.util.Locale.setDefault(old);
        }
    }

    public void testOscTitle() {
        withTerminalSized(3, 3).enterString("\033]0;demo@box: ~\007");
        assertEquals("demo@box: ~", mTerminal.getTitle());
        enterString("\033]2;vim config.yaml\033\\");
        assertEquals("vim config.yaml", mTerminal.getTitle());
    }

    public void testOsc7WorkingDirectory() {
        sizedWithCwdOutput(10, 3);
        enterString("\033]7;file://web-1/home/consolu/my%20dir\007");
        enterString("\033]7;file:///etc/nginx\033\\");
        assertEquals(2, mCwdOutput.cwds.size());
        assertEquals("file://web-1/home/consolu/my%20dir", mCwdOutput.cwds.get(0));
        assertEquals("file:///etc/nginx", mCwdOutput.cwds.get(1));
        // Screen untouched.
        assertLinesAre("          ", "          ", "          ");
    }

    public void testOsc52ClipboardWithJavaBase64() {
        withTerminalSized(3, 3);
        String b64 = java.util.Base64.getEncoder().encodeToString("你好, tmux".getBytes(StandardCharsets.UTF_8));
        enterString("\033]52;c;" + b64 + "\007");
        assertEquals(1, mOutput.clipboardPuts.size());
        assertEquals("你好, tmux", mOutput.clipboardPuts.get(0));
    }

    public void testWideCjkAlignment() {
        // zh-TW: each Han character takes two cells; ASCII after it must land on the right column.
        withTerminalSized(10, 3).enterString("繁體ab中");
        assertCursorAt(0, 8);
        assertLineIs(0, "繁體ab中  ");
        assertEquals(2, WcWidth.width('繁'));
        assertEquals(2, WcWidth.width('，')); // fullwidth comma
        assertEquals(1, WcWidth.width('a'));
        // ls-style column output: two columns separated by spaces line up under each other.
        withTerminalSized(12, 3).enterString("文件  x\r\nab    y");
        assertEquals('x', mTerminal.getScreen().getSelectedText(6, 0, 6, 0).charAt(0));
        assertEquals('y', mTerminal.getScreen().getSelectedText(6, 1, 6, 1).charAt(0));
    }

    public void testWideCharWrapsInsteadOfSplitting() {
        // A wide char that doesn't fit in the last column wraps to the next line.
        withTerminalSized(5, 3).enterString("abcd中");
        assertLineIs(0, "abcd ");
        assertLineIs(1, "中   ");
        assertCursorAt(1, 2);
    }

    public void testCursorMovement() {
        withTerminalSized(10, 5);
        enterString("\033[3;4H").assertCursorAt(2, 3);
        enterString("\033[2A").assertCursorAt(0, 3);
        enterString("\033[5C").assertCursorAt(0, 8);
        enterString("\033[B\033[2D").assertCursorAt(1, 6);
        enterString("\033[99;99H").assertCursorAt(4, 9);
        enterString("\0337\033[H\0338").assertCursorAt(4, 9); // DECSC/DECRC
    }

    public void testDeviceStatusReplyUsesAsciiDigits() {
        java.util.Locale old = java.util.Locale.getDefault();
        try {
            java.util.Locale.setDefault(java.util.Locale.forLanguageTag("ar-EG"));
            withTerminalSized(10, 10).enterString("\033[3;5H");
            assertEnteringStringGivesResponse("\033[6n", "\033[3;5R");
        } finally {
            java.util.Locale.setDefault(old);
        }
    }
}

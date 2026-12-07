package com.lulabs.consolu.term;

import com.termux.terminal.TerminalEmulator;
import com.termux.terminal.TerminalSession;

import junit.framework.TestCase;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * Lu Labs (Consolu): the demo LoopbackTransport driven through a real TerminalSession + emulator (reader thread,
 * main-thread batches via a test looper), plus ScreenText / PromptParser on the resulting screen: prompt + OSC 0/7,
 * zh-TW column alignment, soft-wrapped logical lines, vim's alternate screen entered and left via the :q chip bytes,
 * history ↑, Ctrl-C, flood output, bell, and a clean exit reported as EXITED(0).
 */
public class LoopbackSessionTest extends TestCase {

    static final class Looper implements Executor {
        final LinkedBlockingQueue<Runnable> q = new LinkedBlockingQueue<>();

        @Override
        public void execute(Runnable r) {
            q.add(r);
        }

        boolean pumpUntil(java.util.function.BooleanSupplier cond, long timeoutMs) throws InterruptedException {
            long end = System.currentTimeMillis() + timeoutMs;
            while (!cond.getAsBoolean()) {
                long left = end - System.currentTimeMillis();
                if (left <= 0) return false;
                Runnable r = q.poll(Math.min(left, 20), TimeUnit.MILLISECONDS);
                if (r != null) r.run();
            }
            return true;
        }
    }

    static final class Client extends BaseSessionClient {
        int finished, bells, titles;
        final List<String> cwds = new ArrayList<>();

        @Override
        public void onSessionFinished(TerminalSession s) {
            finished++;
        }

        @Override
        public void onBell(TerminalSession s) {
            bells++;
        }

        @Override
        public void onTitleChanged(TerminalSession s) {
            titles++;
        }

        @Override
        public void onWorkingDirectoryChanged(TerminalSession s, String uri) {
            cwds.add(uri);
        }
    }

    private static final String PROMPT = "demo@consolu:~$ ";
    private Looper looper;
    private Client client;
    private LoopbackTransport transport;
    private TerminalSession session;

    @Override
    protected void setUp() {
        looper = new Looper();
        client = new Client();
        transport = new LoopbackTransport();
        session = new TerminalSession(transport, 2000, client, looper);
        session.updateSize(60, 20, 10, 20);
    }

    @Override
    protected void tearDown() {
        session.finishIfRunning();
    }

    private TerminalEmulator emu() {
        return session.getEmulator();
    }

    private String row(int r) {
        TerminalEmulator e = emu();
        return e.getScreen().getSelectedText(0, r, e.mColumns, r);
    }

    private String screen() {
        StringBuilder sb = new StringBuilder();
        for (int r = 0; r < emu().mRows; r++) sb.append(row(r)).append('\n');
        return sb.toString();
    }

    private int rowContaining(String s) {
        for (int r = emu().mRows - 1; r >= 0; r--) if (row(r).contains(s)) return r;
        return -1;
    }

    private void type(String s) {
        byte[] b = s.getBytes(StandardCharsets.UTF_8);
        session.write(b, 0, b.length);
    }

    private boolean cursorLineIs(final String text) throws InterruptedException {
        return looper.pumpUntil(() -> ScreenText.textBeforeCursor(emu()).equals(text), 3000);
    }

    private void awaitPrompt() throws InterruptedException {
        assertTrue("prompt; screen:\n" + screen(), cursorLineIs(PROMPT));
    }

    public void testPromptTitleAndCwd() throws Exception {
        awaitPrompt();
        assertTrue(screen().contains("Consolu demo shell"));
        assertEquals("demo@consolu: ~", session.getTitle());
        assertTrue(client.titles > 0);
        assertEquals("file://consolu-demo/home/demo", session.getWorkingDirectoryUri());
        assertEquals("/home/demo", session.getCwd());
        assertTrue(client.cwds.contains("file://consolu-demo/home/demo"));
        assertTrue("first layout resizes the transport", transport.getResizeCount() >= 1);
        // What the screen feeds the suggestion row while typing:
        type("ls -l");
        assertTrue(cursorLineIs(PROMPT + "ls -l"));
        String before = ScreenText.textBeforeCursor(emu());
        assertTrue(PromptParser.isShellPrompt(before));
        assertEquals("ls -l", PromptParser.commandOf(before));
        type("\u0003"); // Ctrl-C abandons the line
        awaitPrompt();
    }

    public void testZhTwAlignmentInCells() throws Exception {
        awaitPrompt();
        type("cjk\r");
        assertTrue(looper.pumpUntil(() -> rowContaining("資料庫") >= 0, 3000));
        int header = rowContaining("名稱");
        int web = rowContaining("網頁伺服器");
        assertTrue(header >= 0 && web == header + 1);
        // "名稱" (4 cells) + 8 spaces and "網頁伺服器" (10 cells) + 2 spaces: the second column starts at cell 12 on both.
        assertEquals("狀", emu().getScreen().getSelectedText(12, header, 13, header));
        assertEquals("運", emu().getScreen().getSelectedText(12, web, 13, web));
        int ascii = rowContaining("aha-web");
        assertEquals("U", emu().getScreen().getSelectedText(12, ascii, 12, ascii));
        // ScreenText maps both halves of a wide cell to the same char.
        int mixed = rowContaining("|中|ab|");
        ScreenText.Line line = ScreenText.logicalLine(emu(), mixed);
        assertEquals("|中|ab|文|34|", line.text);
        assertEquals(1, line.charIndexAt(1, mixed));
        assertEquals(1, line.charIndexAt(2, mixed));
        assertEquals(2, line.charIndexAt(3, mixed));
        assertEquals(5, line.charIndexAt(6, mixed)); // '|' after "ab"
        awaitPrompt();
    }

    public void testSoftWrappedLogicalLine() throws Exception {
        awaitPrompt();
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 25; i++) sb.append("中a"); // 75 cells > 60 columns
        String text = sb.toString();
        type("echo " + text + "\r");
        assertTrue(looper.pumpUntil(() -> rowContaining("a中a中") >= 0 && ScreenText.textBeforeCursor(emu()).equals(PROMPT), 3000));
        // The echoed output starts on a row of its own and wraps once.
        int first = -1;
        for (int r = 1; r < emu().mRows; r++) {
            // the command line's own continuation row also starts with "中a": take the row that starts a new line
            if (row(r).startsWith("中a中a") && !emu().getScreen().getLineWrap(r - 1)) first = r;
        }
        assertTrue(first >= 0);
        ScreenText.Line line = ScreenText.logicalLine(emu(), first + 1);
        assertEquals(first, line.startRow);
        assertEquals(first + 1, line.endRow);
        assertEquals(text, line.text);
        assertEquals("https://example.com/x", UrlFinder.urlAt("see https://example.com/x", 6));
    }

    public void testVimAlternateScreenAndQuitChip() throws Exception {
        awaitPrompt();
        type("vim\r");
        assertTrue(looper.pumpUntil(() -> emu().isAlternateBufferActive(), 3000));
        // The suggestion row's ":q" chip sends ESC ":q\r" in one write.
        type(SuggestionEngine.ESC + ":q\r");
        assertTrue(looper.pumpUntil(() -> !emu().isAlternateBufferActive(), 3000));
        awaitPrompt();
        // History: ↑ brings back "vim"
        type("\033[A");
        assertTrue(cursorLineIs(PROMPT + "vim"));
        type("\u0015"); // Ctrl-U
        awaitPrompt();
    }

    public void testLessQuitsWithQ() throws Exception {
        awaitPrompt();
        type("less\r");
        assertTrue(looper.pumpUntil(() -> emu().isAlternateBufferActive(), 3000));
        type("q");
        assertTrue(looper.pumpUntil(() -> !emu().isAlternateBufferActive(), 3000));
        awaitPrompt();
    }

    public void testFloodBellAndExit() throws Exception {
        awaitPrompt();
        type("seq 3000\r");
        assertTrue("flood; screen:\n" + screen(), looper.pumpUntil(() -> rowContaining("3000") >= 0
            && ScreenText.textBeforeCursor(emu()).equals(PROMPT), 10000));
        // transcriptRows is the whole buffer (Termux semantics): 2000 total = 1980 scrollback + 20 screen rows.
        assertEquals(2000 - 20, emu().getScreen().getActiveTranscriptRows());
        type("bell\r");
        assertTrue(looper.pumpUntil(() -> client.bells > 0, 3000));
        awaitPrompt();
        type("exit\r");
        assertTrue(looper.pumpUntil(() -> client.finished == 1, 3000));
        assertFalse(session.isRunning());
        TerminalExit exit = session.getExit();
        assertNotNull(exit);
        assertEquals(TerminalExit.Kind.EXITED, exit.kind);
        assertEquals(0, exit.exitStatus);
        assertEquals(1, client.finished);
    }

    public void testUserCloseFinishesAsClosed() throws Exception {
        awaitPrompt();
        session.finishIfRunning();
        assertTrue(looper.pumpUntil(() -> client.finished == 1, 3000));
        assertEquals(TerminalExit.Kind.CLOSED, session.getExit().kind);
    }
}

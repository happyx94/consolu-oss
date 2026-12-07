package com.termux.terminal;

import com.lulabs.consolu.term.TerminalExit;
import com.lulabs.consolu.term.TerminalTransport;

import junit.framework.TestCase;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/** Stream-backed {@link TerminalSession} (Consolu replacement for Termux's JNI pty) against a fake transport. */
public class StreamSessionTest extends TestCase {

    /** Runs posted "main thread" work on the test thread when pumped. */
    static final class TestLooper implements Executor {
        final LinkedBlockingQueue<Runnable> queue = new LinkedBlockingQueue<>();

        @Override
        public void execute(Runnable command) {
            queue.add(command);
        }

        /** Pump until cond is true or timeout. */
        boolean pumpUntil(java.util.function.BooleanSupplier cond, long timeoutMs) throws InterruptedException {
            long end = System.currentTimeMillis() + timeoutMs;
            while (!cond.getAsBoolean()) {
                long left = end - System.currentTimeMillis();
                if (left <= 0) return false;
                Runnable r = queue.poll(Math.min(left, 20), TimeUnit.MILLISECONDS);
                if (r != null) r.run();
            }
            return true;
        }
    }

    static final class FakeTransport implements TerminalTransport {
        final PipedOutputStream remoteWrites = new PipedOutputStream();
        final PipedInputStream input;
        final ByteArrayOutputStream sent = new ByteArrayOutputStream();
        final List<int[]> resizes = new ArrayList<>();
        volatile ClosedListener listener;
        volatile boolean closed;
        volatile int flushes;
        volatile IOException readFailure;

        FakeTransport() throws IOException {
            input = new PipedInputStream(remoteWrites, 1 << 20);
        }

        final InputStream in = new InputStream() {
            @Override
            public int read() throws IOException {
                byte[] b = new byte[1];
                int n = read(b, 0, 1);
                return n < 0 ? -1 : (b[0] & 0xff);
            }

            @Override
            public int read(byte[] b, int off, int len) throws IOException {
                if (readFailure != null) throw readFailure;
                try {
                    return input.read(b, off, len);
                } catch (IOException e) {
                    if (readFailure != null) throw readFailure;
                    if (closed) return -1;
                    throw e;
                }
            }
        };

        final OutputStream out = new OutputStream() {
            @Override
            public void write(int b) {
                synchronized (sent) {
                    sent.write(b);
                }
            }

            @Override
            public void write(byte[] b, int off, int len) {
                synchronized (sent) {
                    sent.write(b, off, len);
                }
            }

            @Override
            public void flush() {
                flushes++;
            }
        };

        @Override
        public InputStream getInput() {
            return in;
        }

        @Override
        public OutputStream getOutput() {
            return out;
        }

        @Override
        public synchronized void resize(int columns, int rows, int widthPixels, int heightPixels) {
            resizes.add(new int[]{columns, rows, widthPixels, heightPixels});
        }

        @Override
        public void close() {
            if (closed) return;
            closed = true;
            try {
                remoteWrites.close();
            } catch (IOException ignored) {
            }
        }

        @Override
        public void setClosedListener(ClosedListener l) {
            listener = l;
        }

        void remoteSends(String s) throws IOException {
            remoteWrites.write(s.getBytes(StandardCharsets.UTF_8));
            remoteWrites.flush();
        }

        /** Remote process exits: EOF on the stream, then (like SSH) exit-status shortly after. */
        void remoteExits(final int status, final long statusDelayMs) throws IOException {
            remoteWrites.close();
            new Thread() {
                @Override
                public void run() {
                    try {
                        Thread.sleep(statusDelayMs);
                    } catch (InterruptedException ignored) {
                    }
                    listener.onTransportClosed(TerminalExit.exited(status));
                }
            }.start();
        }

        String sentText() {
            synchronized (sent) {
                return new String(sent.toByteArray(), StandardCharsets.UTF_8);
            }
        }

        byte[] sentBytes() {
            synchronized (sent) {
                return sent.toByteArray();
            }
        }
    }

    static final class RecordingClient implements TerminalSessionClient {
        int textChanged, titleChanged, finished, bells;
        final List<String> cwds = new ArrayList<>();
        final List<String> logs = new ArrayList<>();

        @Override public void onTextChanged(TerminalSession s) { textChanged++; }
        @Override public void onTitleChanged(TerminalSession s) { titleChanged++; }
        @Override public void onSessionFinished(TerminalSession s) { finished++; }
        @Override public void onCopyTextToClipboard(TerminalSession s, String text) { }
        @Override public void onPasteTextFromClipboard(TerminalSession s) { }
        @Override public void onBell(TerminalSession s) { bells++; }
        @Override public void onColorsChanged(TerminalSession s) { }
        @Override public void onTerminalCursorStateChange(boolean state) { }
        @Override public Integer getTerminalCursorStyle() { return null; }
        @Override public void onWorkingDirectoryChanged(TerminalSession s, String uri) { cwds.add(uri); }
        @Override public void logError(String tag, String message) { logs.add(message); }
        @Override public void logWarn(String tag, String message) { }
        @Override public void logInfo(String tag, String message) { }
        @Override public void logDebug(String tag, String message) { }
        @Override public void logVerbose(String tag, String message) { }
        @Override public void logStackTraceWithMessage(String tag, String message, Exception e) { }
        @Override public void logStackTrace(String tag, Exception e) { }
    }

    private TestLooper looper;
    private FakeTransport transport;
    private RecordingClient client;
    private TerminalSession session;

    @Override
    protected void setUp() throws Exception {
        looper = new TestLooper();
        transport = new FakeTransport();
        client = new RecordingClient();
        session = new TerminalSession(transport, 1000, client, looper);
    }

    @Override
    protected void tearDown() {
        session.finishIfRunning();
    }

    private String line(int row) {
        TerminalEmulator e = session.getEmulator();
        return e.getScreen().getSelectedText(0, row, e.mColumns, row);
    }

    public void testNothingStartsBeforeSize() {
        assertFalse(session.isStarted());
        session.writeCodePoint(false, 'x'); // dropped, must not block or throw
        assertTrue(transport.resizes.isEmpty());
        assertNull(session.getEmulator());
    }

    public void testInitialSizeGoesToTransportThenOutputRenders() throws Exception {
        session.updateSize(40, 10, 9, 18);
        assertTrue(session.isRunning());
        assertEquals(1, transport.resizes.size());
        assertEquals(40, transport.resizes.get(0)[0]);
        assertEquals(10, transport.resizes.get(0)[1]);
        assertEquals(360, transport.resizes.get(0)[2]);
        assertEquals(180, transport.resizes.get(0)[3]);

        transport.remoteSends("hello \033[1;32mworld\033[0m\r\n$ ");
        assertTrue(looper.pumpUntil(() -> line(1).startsWith("$"), 3000));
        assertEquals("hello world", line(0).trim());
        assertTrue(client.textChanged > 0);
    }

    public void testResizeForwarded() throws Exception {
        session.updateSize(80, 24, 10, 20);
        session.updateSize(100, 30, 10, 20);
        assertEquals(2, transport.resizes.size());
        assertEquals(100, transport.resizes.get(1)[0]);
        assertEquals(30, transport.resizes.get(1)[1]);
        assertEquals(100, session.getEmulator().mColumns);
    }

    public void testKeyboardInputIsUtf8AndFlushed() throws Exception {
        session.updateSize(80, 24, 10, 20);
        session.writeCodePoint(false, 'l');
        session.writeCodePoint(false, 's');
        session.writeCodePoint(false, '中');      // E4 B8 AD
        session.writeCodePoint(true, 'b');        // Alt+b = ESC b
        session.writeCodePoint(false, 0x1F600);   // emoji, 4 bytes
        session.write("\r");
        long end = System.currentTimeMillis() + 3000;
        while (transport.sentBytes().length < 12 && System.currentTimeMillis() < end) Thread.sleep(5);
        byte[] b = transport.sentBytes();
        assertEquals("ls中\033b\uD83D\uDE00\r", new String(b, StandardCharsets.UTF_8));
        assertEquals(12, b.length);
        assertTrue(transport.flushes > 0);
    }

    public void testTerminalRepliesGoBackThroughTransport() throws Exception {
        session.updateSize(80, 24, 10, 20);
        transport.remoteSends("\033[5;7H\033[6n"); // cursor position report request
        long end = System.currentTimeMillis() + 3000;
        while (!transport.sentText().contains("R") && System.currentTimeMillis() < end) {
            looper.pumpUntil(() -> false, 20);
        }
        assertEquals("\033[5;7R", transport.sentText());
    }

    public void testTitleBellAndOsc7Callbacks() throws Exception {
        session.updateSize(80, 24, 10, 20);
        transport.remoteSends("\033]0;consolu@web-1: ~\007\007\033]7;file://web-1/srv/app\007X");
        assertTrue(looper.pumpUntil(() -> line(0).startsWith("X"), 3000));
        assertEquals("consolu@web-1: ~", session.getTitle());
        assertEquals(1, client.titleChanged);
        assertEquals(1, client.bells);
        assertEquals(1, client.cwds.size());
        assertEquals("/srv/app", session.getCwd());
    }

    public void testRemoteExitWithStatusArrivingAfterEof() throws Exception {
        session.updateSize(80, 24, 10, 20);
        transport.remoteSends("bye\r\n");
        transport.remoteExits(3, 100);
        assertTrue(looper.pumpUntil(() -> client.finished == 1, 4000));
        assertFalse(session.isRunning());
        TerminalExit exit = session.getExit();
        assertEquals(TerminalExit.Kind.EXITED, exit.kind);
        assertEquals(3, exit.exitStatus);
        assertEquals(3, session.getExitStatus());
        assertEquals("bye", line(0).trim());   // output before EOF was not lost
        assertTrue(transport.closed);
        session.writeCodePoint(false, 'x');   // dropped after finish
    }

    /** fix12 (RC10-E04): typing into a shell that has ended reaches nothing — no byte to the transport (the registry never sees it). */
    public void testTypingIntoAnEndedSessionSendsNothing() throws Exception {
        session.updateSize(80, 24, 10, 20);
        session.write("a");
        long end = System.currentTimeMillis() + 3000;
        while (transport.sentBytes().length < 1 && System.currentTimeMillis() < end) Thread.sleep(5);
        assertEquals(1, transport.sentBytes().length);
        transport.remoteExits(0, 20);
        assertTrue(looper.pumpUntil(() -> client.finished == 1, 4000));
        assertFalse(session.isRunning());
        int flushes = transport.flushes;
        session.write("ls -la\r");
        session.writeCodePoint(false, 'x');
        session.writeCodePoint(true, 'b');
        Thread.sleep(150);
        assertEquals("no byte after the end", 1, transport.sentBytes().length);
        assertEquals(flushes, transport.flushes);
    }

    public void testUserCloseFinishesAsClosed() throws Exception {
        session.updateSize(80, 24, 10, 20);
        session.finishIfRunning();
        assertTrue(looper.pumpUntil(() -> client.finished == 1, 4000));
        assertEquals(TerminalExit.Kind.CLOSED, session.getExit().kind);
        assertFalse(session.getExit().canReconnect());
    }

    public void testConnectionLossFinishesAsDisconnected() throws Exception {
        session.updateSize(80, 24, 10, 20);
        transport.readFailure = new IOException("Connection reset");
        transport.remoteSends("x"); // wake the reader
        assertTrue(looper.pumpUntil(() -> client.finished == 1, 4000));
        assertEquals(TerminalExit.Kind.DISCONNECTED, session.getExit().kind);
        assertEquals("Connection reset", session.getExit().reason);
        assertTrue(session.getExit().canReconnect());
    }

    public void testTransportClosedWithoutEofStillFinishes() throws Exception {
        // A transport whose stream never reports EOF: the closed listener alone must end the session (<= ~2 s).
        session.updateSize(80, 24, 10, 20);
        long t0 = System.currentTimeMillis();
        transport.listener.onTransportClosed(TerminalExit.disconnected("keepalive timeout"));
        assertTrue(looper.pumpUntil(() -> client.finished == 1, 5000));
        long ms = System.currentTimeMillis() - t0;
        assertTrue("took " + ms + " ms", ms < 4000);
        assertEquals("keepalive timeout", session.getExit().reason);
    }

    public void testLargeOutputIsFullyProcessedInBatches() throws Exception {
        session.updateSize(80, 24, 10, 20);
        final int lines = 20000; // ~1.2 MB
        Thread producer = new Thread() {
            @Override
            public void run() {
                try {
                    StringBuilder sb = new StringBuilder();
                    for (int i = 0; i < lines; i++) {
                        sb.append("line ").append(i).append(" ................................................\r\n");
                        if (sb.length() > 32768) {
                            transport.remoteSends(sb.toString());
                            sb.setLength(0);
                        }
                    }
                    sb.append("END");
                    transport.remoteSends(sb.toString());
                } catch (IOException ignored) {
                }
            }
        };
        long t0 = System.nanoTime();
        producer.start();
        assertTrue(looper.pumpUntil(() -> session.getEmulator() != null && line(23).startsWith("END"), 30000));
        long ms = (System.nanoTime() - t0) / 1000000;
        assertEquals("line 19999 ................................................", line(22).trim());
        int history = session.getEmulator().getScreen().getActiveTranscriptRows();
        assertTrue("scrollback rows " + history, history > 900 && history <= 1000); // capped by transcriptRows=1000
        System.out.println("StreamSessionTest: 20000 lines (~1.2 MB) processed in " + ms + " ms");
    }
}

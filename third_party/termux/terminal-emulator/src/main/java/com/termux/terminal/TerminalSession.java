package com.termux.terminal;

import android.os.Handler;
import android.os.Looper;

import com.lulabs.consolu.term.TerminalExit;
import com.lulabs.consolu.term.TerminalTransport;
import com.lulabs.consolu.term.WorkingDirectory;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * A terminal session, consisting of a {@link TerminalTransport} (byte pipe to a remote shell) coupled to a terminal
 * emulator.
 * <p>
 * MODIFIED BY LU LABS (Consolu, Nov 2026): upstream Termux v0.118.3 ran a local subprocess on a pseudo-terminal
 * through JNI (libtermux.so). This version is stream-backed: bytes come from {@link TerminalTransport#getInput()}
 * and keyboard input goes to {@link TerminalTransport#getOutput()}; window size changes go to
 * {@link TerminalTransport#resize}. The public API used by {@code TerminalView} is kept (updateSize, getEmulator,
 * write, writeCodePoint, getTitle, isRunning, reset, finishIfRunning, clipboard/bell callbacks).
 * <p>
 * Emulation starts when the size is first known ({@link #updateSize} from the view, or
 * {@link #initializeEmulator} directly for a session that starts without a view). All emulation and client
 * callbacks run on the main thread (or the supplied {@link Executor} in tests).
 * <p>
 * Lu Labs 1.0 (term10, P-3): main-thread batches are time-budgeted ({@link #BATCH_TIME_BUDGET_NS}) instead of a
 * fixed 64 KiB, so a flood drains at the phone's speed instead of 64 KiB per frame.
 * <p>
 * NOTE: The terminal session may outlive the view, so be careful with callbacks!
 */
public final class TerminalSession extends TerminalOutput {

    /**
     * Lu Labs 1.0 (term10, P-3): a main-thread batch ends once it has used this much time, so a flood keeps the UI
     * responsive (input and the draw get the rest of the frame). It was a fixed 64 KiB: after the screen is invalidated
     * the next batch waits for the next frame (the main looper's traversal barrier), so output drained at 64 KiB per
     * frame (~3.8 MB/s at 60 Hz) whatever the phone's speed, and a key's echo queued behind everything in flight.
     */
    static final long BATCH_TIME_BUDGET_NS = 8_000_000L;
    /** Upper bound of one batch on a fast phone (bounds one message; also the JVM tests' unit). */
    static final int MAX_BYTES_PER_BATCH = 1024 * 1024;
    /** How long the reader waits, after input EOF, for the transport's exit status. */
    private static final long EXIT_STATUS_GRACE_MS = 750;
    /** After the transport reports closed, how long to wait for the reader to drain before finishing anyway. */
    private static final long READER_DRAIN_TIMEOUT_MS = 2000;

    public final String mHandle = UUID.randomUUID().toString();

    TerminalEmulator mEmulator;

    /**
     * A queue written to from the reader thread when the remote outputs, and read by the main thread to process by
     * the terminal emulator. Bounded: a full queue blocks the reader (back-pressure onto the SSH window).
     */
    final ByteQueue mProcessToTerminalIOQueue = new ByteQueue(256 * 1024);

    /**
     * Written from the main thread (keyboard, paste, terminal replies), drained by the writer thread. Unbounded so
     * the UI thread never blocks on a slow network.
     */
    private final LinkedBlockingQueue<byte[]> mTerminalToProcessQueue = new LinkedBlockingQueue<>();
    private static final byte[] WRITER_POISON = new byte[0];

    /** Buffer to write translate code points into utf8 before writing. */
    private final byte[] mUtf8InputBuffer = new byte[5];

    /** Callback which gets notified when a session finishes or changes title. */
    TerminalSessionClient mClient;

    private final TerminalTransport mTransport;
    private final Executor mMainThread;
    /** Lu Labs 1.1 (term11): mutable (SEC39-1 budget); read when the emulator is created, main thread after that. */
    private volatile Integer mTranscriptRows;

    /** 0 = not started, 1 = running, 2 = finished. Guarded by this. */
    private int mState;
    /** Why the session ended; valid once finished. Guarded by this. */
    private TerminalExit mExit;
    private volatile boolean mClosedByUser;
    private volatile TerminalExit mTransportExit;
    private volatile Thread mReaderThread;
    private final CountDownLatch mTransportClosedLatch = new CountDownLatch(1);
    private final AtomicBoolean mProcessPending = new AtomicBoolean(false);
    private final AtomicBoolean mExitPosted = new AtomicBoolean(false);

    /** Set by the application for user identification of session, not by terminal. */
    public String mSessionName;

    /** Last working directory reported by the remote shell through OSC 7 (a file:// URI), or null. */
    private volatile String mWorkingDirectoryUri;

    private static final String LOG_TAG = "TerminalSession";

    /**
     * Lu Labs (fix12, RC10-E01): bytes the emulator shows before anything this transport sends (the previous shell's
     * transcript + a "reconnected" divider on a same-session reconnect). Fed once, on the main thread, when the
     * emulator is created; null after that.
     */
    private volatile byte[] mPreamble;

    public TerminalSession(TerminalTransport transport, Integer transcriptRows, TerminalSessionClient client) {
        this(transport, transcriptRows, client, null);
    }

    /**
     * @param mainThread executor that runs emulation + callbacks; null = the Android main looper. Tests pass a
     *                   synchronous or queued executor.
     */
    public TerminalSession(TerminalTransport transport, Integer transcriptRows, TerminalSessionClient client, Executor mainThread) {
        if (transport == null) throw new IllegalArgumentException("transport == null");
        this.mTransport = transport;
        this.mTranscriptRows = transcriptRows;
        this.mClient = client;
        this.mMainThread = mainThread != null ? mainThread : MainLooperExecutor.create();
    }

    /**
     * @param client The {@link TerminalSessionClient} interface implementation to allow
     *               for communication between {@link TerminalSession} and its client.
     */
    public void updateTerminalSessionClient(TerminalSessionClient client) {
        mClient = client;

        if (mEmulator != null)
            mEmulator.updateTerminalSessionClient(client);
    }

    /** Lu Labs: the current client (so a screen can wrap the owner's client and restore it on detach). */
    public TerminalSessionClient getClient() {
        return mClient;
    }

    public TerminalTransport getTransport() {
        return mTransport;
    }

    /** Lu Labs (fix12): see {@link #mPreamble}. Ignored once the emulator exists (call right after construction). */
    public void setPreamble(byte[] preamble) {
        if (mEmulator == null) mPreamble = preamble;
    }

    /** Lu Labs (fix12): the preamble not yet shown (the emulator was never created), or null. */
    public byte[] getPendingPreamble() {
        return mEmulator == null ? mPreamble : null;
    }

    /** Inform the remote pty of the new size and reflow or initialize the emulator. */
    public void updateSize(int columns, int rows, int cellWidthPixels, int cellHeightPixels) {
        if (mEmulator == null) {
            initializeEmulator(columns, rows, cellWidthPixels, cellHeightPixels);
        } else {
            mEmulator.resize(columns, rows, cellWidthPixels, cellHeightPixels);
            if (isRunning()) safeResize(columns, rows, cellWidthPixels, cellHeightPixels);
        }
    }

    private void safeResize(int columns, int rows, int cellWidthPixels, int cellHeightPixels) {
        try {
            mTransport.resize(columns, rows, columns * cellWidthPixels, rows * cellHeightPixels);
        } catch (RuntimeException e) {
            Logger.logStackTraceWithMessage(mClient, LOG_TAG, "transport.resize failed", e);
        }
    }

    /** The terminal title as set through escape sequences or null if none set. */
    public String getTitle() {
        return (mEmulator == null) ? null : mEmulator.getTitle();
    }

    /**
     * Set the terminal emulator's window size and start terminal emulation (reader + writer threads).
     * Safe to call once; later calls are ignored (use {@link #updateSize}).
     *
     * @param columns The number of columns in the terminal window.
     * @param rows    The number of rows in the terminal window.
     */
    public void initializeEmulator(int columns, int rows, int cellWidthPixels, int cellHeightPixels) {
        synchronized (this) {
            if (mState != 0) return;
            mState = 1;
        }
        mEmulator = new TerminalEmulator(this, columns, rows, cellWidthPixels, cellHeightPixels, mTranscriptRows, mClient);
        byte[] pre = mPreamble;
        mPreamble = null;
        if (pre != null && pre.length > 0) mEmulator.append(pre, pre.length); // before the reader starts: always first

        mTransport.setClosedListener(new TerminalTransport.ClosedListener() {
            @Override
            public void onTransportClosed(TerminalExit exit) {
                if (mTransportExit == null) mTransportExit = exit;
                mTransportClosedLatch.countDown();
                // Normally the reader sees EOF and finishes the session after draining. If the transport's input
                // never reports EOF, finish anyway after a short drain window.
                Thread watchdog = new Thread("TermSessionExitWatchdog") {
                    @Override
                    public void run() {
                        Thread reader = mReaderThread;
                        try {
                            if (reader != null) reader.join(READER_DRAIN_TIMEOUT_MS);
                        } catch (InterruptedException ignored) {
                            Thread.currentThread().interrupt();
                        }
                        postExit();
                    }
                };
                watchdog.setDaemon(true);
                watchdog.start();
            }
        });
        safeResize(columns, rows, cellWidthPixels, cellHeightPixels);

        final String name = "TermSession[" + mHandle.substring(0, 8) + "]";

        Thread reader = new Thread(name + "Reader") {
            @Override
            public void run() {
                TerminalExit readerExit = null;
                try {
                    InputStream termIn = mTransport.getInput();
                    final byte[] buffer = new byte[8192];
                    while (true) {
                        int read = termIn.read(buffer);
                        if (read == -1) break;
                        if (read == 0) continue;
                        if (!mProcessToTerminalIOQueue.write(buffer, 0, read)) break;
                        if (mProcessPending.compareAndSet(false, true)) mMainThread.execute(mProcessRunnable);
                    }
                } catch (IOException | RuntimeException e) {
                    readerExit = TerminalExit.disconnected(shortReason(e));
                }
                if (mTransportExit == null && !mClosedByUser) {
                    try {
                        // SSH usually delivers exit-status around EOF; give it a moment to arrive.
                        mTransportClosedLatch.await(EXIT_STATUS_GRACE_MS, TimeUnit.MILLISECONDS);
                    } catch (InterruptedException ignored) {
                        Thread.currentThread().interrupt();
                    }
                }
                if (mTransportExit == null && readerExit != null) mTransportExit = readerExit;
                postExit();
            }
        };
        reader.setDaemon(true);
        mReaderThread = reader;
        reader.start();

        Thread writer = new Thread(name + "Writer") {
            @Override
            public void run() {
                try {
                    OutputStream termOut = mTransport.getOutput();
                    while (true) {
                        byte[] chunk = mTerminalToProcessQueue.take();
                        if (chunk == WRITER_POISON) return;
                        termOut.write(chunk);
                        // Coalesce whatever else is already queued before flushing (paste, key repeat).
                        byte[] more;
                        while ((more = mTerminalToProcessQueue.poll()) != null) {
                            if (more == WRITER_POISON) {
                                termOut.flush();
                                return;
                            }
                            termOut.write(more);
                        }
                        termOut.flush();
                    }
                } catch (IOException | RuntimeException e) {
                    if (mTransportExit == null && !mClosedByUser) mTransportExit = TerminalExit.disconnected(shortReason(e));
                    postExit();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        };
        writer.setDaemon(true);
        writer.start();
    }

    private static String shortReason(Throwable e) {
        String m = e.getMessage();
        if (m == null || m.isEmpty()) return e.getClass().getSimpleName();
        if (m.length() > 120) m = m.substring(0, 120);
        return m;
    }

    private void postExit() {
        if (mExitPosted.compareAndSet(false, true)) mMainThread.execute(mExitRunnable);
    }

    /** Write data to the remote. Dropped (not queued) when the session is not running. */
    @Override
    public void write(byte[] data, int offset, int count) {
        if (count <= 0 || !isRunning()) return;
        byte[] copy = new byte[count];
        System.arraycopy(data, offset, copy, 0, count);
        mTerminalToProcessQueue.offer(copy);
    }

    /** Write the Unicode code point to the terminal encoded in UTF-8. */
    public void writeCodePoint(boolean prependEscape, int codePoint) {
        if (codePoint > 1114111 || (codePoint >= 0xD800 && codePoint <= 0xDFFF)) {
            // 1114111 (= 2**16 + 1024**2 - 1) is the highest code point, [0xD800,0xDFFF] is the surrogate range.
            throw new IllegalArgumentException("Invalid code point: " + codePoint);
        }

        int bufferPosition = 0;
        if (prependEscape) mUtf8InputBuffer[bufferPosition++] = 27;

        if (codePoint <= /* 7 bits */0b1111111) {
            mUtf8InputBuffer[bufferPosition++] = (byte) codePoint;
        } else if (codePoint <= /* 11 bits */0b11111111111) {
            /* 110xxxxx leading byte with leading 5 bits */
            mUtf8InputBuffer[bufferPosition++] = (byte) (0b11000000 | (codePoint >> 6));
            /* 10xxxxxx continuation byte with following 6 bits */
            mUtf8InputBuffer[bufferPosition++] = (byte) (0b10000000 | (codePoint & 0b111111));
        } else if (codePoint <= /* 16 bits */0b1111111111111111) {
            /* 1110xxxx leading byte with leading 4 bits */
            mUtf8InputBuffer[bufferPosition++] = (byte) (0b11100000 | (codePoint >> 12));
            /* 10xxxxxx continuation byte with following 6 bits */
            mUtf8InputBuffer[bufferPosition++] = (byte) (0b10000000 | ((codePoint >> 6) & 0b111111));
            /* 10xxxxxx continuation byte with following 6 bits */
            mUtf8InputBuffer[bufferPosition++] = (byte) (0b10000000 | (codePoint & 0b111111));
        } else { /* We have checked codePoint <= 1114111 above, so we have max 21 bits = 0b111111111111111111111 */
            /* 11110xxx leading byte with leading 3 bits */
            mUtf8InputBuffer[bufferPosition++] = (byte) (0b11110000 | (codePoint >> 18));
            /* 10xxxxxx continuation byte with following 6 bits */
            mUtf8InputBuffer[bufferPosition++] = (byte) (0b10000000 | ((codePoint >> 12) & 0b111111));
            /* 10xxxxxx continuation byte with following 6 bits */
            mUtf8InputBuffer[bufferPosition++] = (byte) (0b10000000 | ((codePoint >> 6) & 0b111111));
            /* 10xxxxxx continuation byte with following 6 bits */
            mUtf8InputBuffer[bufferPosition++] = (byte) (0b10000000 | (codePoint & 0b111111));
        }
        write(mUtf8InputBuffer, 0, bufferPosition);
    }

    public TerminalEmulator getEmulator() {
        return mEmulator;
    }

    /**
     * Lu Labs 1.1 (term11, SEC39-1): this session's scrollback capacity (screen + scrollback rows). Before the emulator
     * exists it is only stored; after, the main buffer's capacity changes now, keeping the newest rows (main thread).
     *
     * @return rows dropped (0 before the emulator exists).
     */
    public int setTranscriptRows(int totalRows) {
        mTranscriptRows = totalRows;
        TerminalEmulator em = mEmulator;
        return em != null ? em.setTranscriptRows(totalRows) : 0;
    }

    /** Lu Labs 1.1 (term11): the capacity in effect (the emulator's when it exists, else the stored request). */
    public int getTranscriptRows() {
        TerminalEmulator em = mEmulator;
        if (em != null) return em.getTranscriptRows();
        Integer r = mTranscriptRows;
        return r != null ? r : TerminalEmulator.DEFAULT_TERMINAL_TRANSCRIPT_ROWS;
    }

    /** Notify the {@link #mClient} that the screen has changed. */
    protected void notifyScreenUpdate() {
        if (mClient != null) mClient.onTextChanged(this);
    }

    /** Reset state for terminal emulator state. */
    public void reset() {
        if (mEmulator == null) return;
        mEmulator.reset();
        notifyScreenUpdate();
    }

    /**
     * Close this session on purpose (user tapped close): closes the transport; the session then finishes with
     * {@link TerminalExit.Kind#CLOSED} and {@link TerminalSessionClient#onSessionFinished} fires as usual.
     */
    public void finishIfRunning() {
        boolean started;
        synchronized (this) {
            if (mState == 2) return;
            started = mState == 1;
            if (!started) {
                mState = 2;
                mExit = TerminalExit.closedByUser();
            }
        }
        mClosedByUser = true;
        try {
            mTransport.close();
        } catch (RuntimeException e) {
            Logger.logStackTraceWithMessage(mClient, LOG_TAG, "transport.close failed", e);
        }
    }

    /** Cleanup resources when the session ends. */
    void cleanupResources(TerminalExit exit) {
        synchronized (this) {
            mState = 2;
            mExit = exit;
        }
        // Stop the reader and writer threads, and close the transport.
        mTerminalToProcessQueue.clear();
        mTerminalToProcessQueue.offer(WRITER_POISON);
        mProcessToTerminalIOQueue.close();
        try {
            mTransport.close();
        } catch (RuntimeException ignored) {
        }
    }

    @Override
    public void titleChanged(String oldTitle, String newTitle) {
        if (mClient != null) mClient.onTitleChanged(this);
    }

    public synchronized boolean isRunning() {
        return mState == 1;
    }

    /** True once emulation has started (size known). */
    public synchronized boolean isStarted() {
        return mState != 0;
    }

    /** Why the session ended; null while running. */
    public synchronized TerminalExit getExit() {
        return mExit;
    }

    /** Remote exit status if the remote process exited with one, else -1. Only meaningful once finished. */
    public synchronized int getExitStatus() {
        return mExit == null ? -1 : mExit.exitStatus;
    }

    @Override
    public void onCopyTextToClipboard(String text) {
        if (mClient != null) mClient.onCopyTextToClipboard(this, text);
    }

    @Override
    public void onPasteTextFromClipboard() {
        if (mClient != null) mClient.onPasteTextFromClipboard(this);
    }

    @Override
    public void onBell() {
        if (mClient != null) mClient.onBell(this);
    }

    @Override
    public void onColorsChanged() {
        if (mClient != null) mClient.onColorsChanged(this);
    }

    @Override
    public void onWorkingDirectoryChanged(String uri) {
        mWorkingDirectoryUri = uri;
        if (mClient != null) mClient.onWorkingDirectoryChanged(this, uri);
    }

    /** Last OSC 7 working directory URI reported by the remote shell (e.g. "file://host/home/me"), or null. */
    public String getWorkingDirectoryUri() {
        return mWorkingDirectoryUri;
    }

    /** Absolute path of the last OSC 7 working directory (percent-decoded), or null if never reported. */
    public String getCwd() {
        return WorkingDirectory.pathFromUri(mWorkingDirectoryUri);
    }

    private final byte[] mReceiveBuffer = new byte[16 * 1024];

    /** Main thread: drain the input queue into the emulator. */
    private final Runnable mProcessRunnable = new Runnable() {
        @Override
        public void run() {
            mProcessPending.set(false);
            if (mEmulator == null) return;
            int total = 0;
            int bytesRead;
            final long start = System.nanoTime();
            while ((bytesRead = mProcessToTerminalIOQueue.read(mReceiveBuffer, false)) > 0) {
                mEmulator.append(mReceiveBuffer, bytesRead);
                total += bytesRead;
                // 1.0 (term10, P-3): time-budgeted, at least one 16 KiB read per batch.
                if (total >= MAX_BYTES_PER_BATCH || System.nanoTime() - start >= BATCH_TIME_BUDGET_NS) {
                    // Yield to the UI; continue in a fresh message.
                    if (mProcessPending.compareAndSet(false, true)) mMainThread.execute(this);
                    break;
                }
            }
            if (total > 0) notifyScreenUpdate();
        }
    };

    /** Main thread: drain remaining output, then finish. */
    private final Runnable mExitRunnable = new Runnable() {
        @Override
        public void run() {
            if (mEmulator != null) {
                int bytesRead;
                boolean any = false;
                while ((bytesRead = mProcessToTerminalIOQueue.read(mReceiveBuffer, false)) > 0) {
                    mEmulator.append(mReceiveBuffer, bytesRead);
                    any = true;
                }
                if (any) notifyScreenUpdate();
            }
            TerminalExit exit;
            if (mClosedByUser) exit = TerminalExit.closedByUser();
            else if (mTransportExit != null) exit = mTransportExit;
            else exit = TerminalExit.disconnected(null);
            cleanupResources(exit);
            if (mClient != null) mClient.onSessionFinished(TerminalSession.this);
        }
    };

    /** Default main-thread executor (Android main looper). Kept in a nested class so JVM tests never load Handler. */
    static final class MainLooperExecutor implements Executor {
        private final Handler mHandler = new Handler(Looper.getMainLooper());

        static Executor create() {
            return new MainLooperExecutor();
        }

        @Override
        public void execute(Runnable command) {
            mHandler.post(command);
        }
    }

}

package com.lulabs.consolu.term;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Lu Labs (Consolu): adapts any pair of streams (e.g. an SSH shell channel's) to {@link TerminalTransport}.
 * The connection code supplies a {@link Resizer} (send window-change), a {@link Closer} (close the channel) and
 * calls {@link #notifyClosed(TerminalExit)} when the remote side ends (exit-status, disconnect...).
 *
 * <pre>
 * // e.g. with a JSch ChannelShell (lane net decides the real API):
 * StreamTerminalTransport t = new StreamTerminalTransport(ch.getInputStream(), ch.getOutputStream(),
 *     (cols, rows, w, h) -> ch.setPtySize(cols, rows, w, h),
 *     () -> ch.disconnect());
 * // when the channel closes: t.notifyClosed(TerminalExit.exited(ch.getExitStatus())) or
 * //                          t.notifyClosed(TerminalExit.disconnected("Connection lost"))
 * </pre>
 */
public final class StreamTerminalTransport implements TerminalTransport {

    public interface Resizer {
        void resize(int columns, int rows, int widthPixels, int heightPixels) throws Exception;
    }

    public interface Closer {
        void close() throws Exception;
    }

    private final InputStream mIn;
    private final OutputStream mOut;
    private final Resizer mResizer;
    private final Closer mCloser;
    private final AtomicBoolean mClosed = new AtomicBoolean();
    private final AtomicBoolean mNotified = new AtomicBoolean();
    private volatile ClosedListener mListener;
    private volatile TerminalExit mPendingExit;

    public StreamTerminalTransport(InputStream in, OutputStream out, Resizer resizer, Closer closer) {
        if (in == null || out == null) throw new IllegalArgumentException("streams");
        mIn = in;
        mOut = out;
        mResizer = resizer;
        mCloser = closer;
    }

    @Override
    public InputStream getInput() {
        return mIn;
    }

    @Override
    public OutputStream getOutput() {
        return mOut;
    }

    @Override
    public void resize(int columns, int rows, int widthPixels, int heightPixels) {
        if (mResizer == null || mClosed.get()) return;
        try {
            mResizer.resize(columns, rows, widthPixels, heightPixels);
        } catch (Exception ignored) {
            // a failed window-change is not fatal; the channel's own error path reports real failures
        }
    }

    @Override
    public void close() {
        if (!mClosed.compareAndSet(false, true)) return;
        try {
            if (mCloser != null) mCloser.close();
        } catch (Exception ignored) {
        }
        try {
            mIn.close();
        } catch (IOException ignored) {
        }
        try {
            mOut.close();
        } catch (IOException ignored) {
        }
    }

    @Override
    public void setClosedListener(ClosedListener listener) {
        TerminalExit deliver = null;
        synchronized (this) {
            mListener = listener;
            if (listener != null && mPendingExit != null && mNotified.compareAndSet(false, true)) deliver = mPendingExit;
        }
        if (deliver != null) listener.onTransportClosed(deliver);
    }

    /** Report how the remote side ended. Only the first call counts. Safe from any thread. */
    public void notifyClosed(TerminalExit exit) {
        ClosedListener l;
        synchronized (this) {
            l = mListener;
            if (l == null) {
                if (mPendingExit == null) mPendingExit = exit;
                return;
            }
            if (!mNotified.compareAndSet(false, true)) return;
        }
        l.onTransportClosed(exit);
    }

    public boolean isClosed() {
        return mClosed.get();
    }
}

package com.lulabs.consolu.term.ssh;

import com.lulabs.consolu.core.net.ConnectError;
import com.lulabs.consolu.core.ssh.ShellChannel;
import com.lulabs.consolu.core.ssh.ShellEnd;
import com.lulabs.consolu.term.TerminalExit;
import com.lulabs.consolu.term.TerminalTransport;

import java.io.InputStream;
import java.io.OutputStream;
import java.util.concurrent.atomic.AtomicBoolean;

import kotlin.Unit;
import kotlin.jvm.functions.Function1;

/**
 * Lu Labs (Consolu): lane net's {@link ShellChannel} (core/ssh, Kotlin) as a {@link TerminalTransport}, per net.md
 * "API FOR OTHER LANES" draft 1 ("term: adapt 1:1"). Lives in its own package because it is the only term class that
 * needs core/ssh + kotlin-stdlib on the classpath: tools/term_build.sh skips {@code term/ssh/}; the app build compiles it.
 *
 * <pre>
 * ShellChannel ch = sshSession.openShell("xterm-256color", cols, rows, wPx, hPx, env, null); // off the main thread
 * TerminalSession s = TerminalScreen.createSession(new ShellChannelTransport(ch), 0, backgroundClient);
 * </pre>
 * The first {@link #resize} (from the terminal's first layout) sends window-change, so opening the PTY at 80x24 is fine.
 */
public final class ShellChannelTransport implements TerminalTransport {

    private final ShellChannel mChannel;
    private final AtomicBoolean mNotified = new AtomicBoolean();
    private final AtomicBoolean mClosedByUs = new AtomicBoolean();
    private volatile ClosedListener mListener;
    private volatile TerminalExit mPending;

    public ShellChannelTransport(ShellChannel channel) {
        if (channel == null) throw new IllegalArgumentException("channel == null");
        mChannel = channel;
        // net: "set before reading"; called once, on an internal thread (immediately if already ended).
        channel.setOnClosed(new Function1<ShellEnd, Unit>() {
            @Override
            public Unit invoke(ShellEnd end) {
                deliver(toExit(end, mClosedByUs.get()));
                return Unit.INSTANCE;
            }
        });
    }

    public ShellChannel getChannel() {
        return mChannel;
    }

    @Override
    public InputStream getInput() {
        return mChannel.getInput();
    }

    @Override
    public OutputStream getOutput() {
        return mChannel.getOutput();
    }

    @Override
    public void resize(int columns, int rows, int widthPixels, int heightPixels) {
        try {
            mChannel.resize(columns, rows, widthPixels, heightPixels);
        } catch (RuntimeException ignored) {
            // ignored after close per net's contract; never fatal for the terminal
        }
    }

    @Override
    public void close() {
        mClosedByUs.set(true);
        try {
            mChannel.close();
        } catch (Exception ignored) {
        }
    }

    @Override
    public void setClosedListener(ClosedListener listener) {
        TerminalExit pending;
        synchronized (this) {
            mListener = listener;
            pending = mPending;
            if (listener == null || pending == null || !mNotified.compareAndSet(false, true)) return;
        }
        listener.onTransportClosed(pending);
    }

    private void deliver(TerminalExit exit) {
        ClosedListener l;
        synchronized (this) {
            l = mListener;
            if (l == null) {
                if (mPending == null) mPending = exit;
                return;
            }
            if (!mNotified.compareAndSet(false, true)) return;
        }
        l.onTransportClosed(exit);
    }

    /** ShellEnd → TerminalExit. Error text is net's short EN message (never secrets per net.md); code kept for the UI. */
    static TerminalExit toExit(ShellEnd end, boolean closedByUs) {
        if (end == null) return closedByUs ? TerminalExit.closedByUser() : TerminalExit.disconnected(null);
        ConnectError err = end.getError();
        switch (end.getKind()) {
            case EXITED: {
                Integer st = end.getExitStatus();
                if (end.getExitSignal() != null && st == null) return TerminalExit.signaled(end.getExitSignal());
                return TerminalExit.exited(st != null ? st : 0);
            }
            case DISCONNECTED:
                return TerminalExit.disconnected(err != null ? messageOf(err) : null);
            default: // CLOSED: by this app, or by the server without an exit status
                if (closedByUs) return TerminalExit.closedByUser();
                Integer st = end.getExitStatus();
                return st != null ? TerminalExit.exited(st) : TerminalExit.disconnected(null);
        }
    }

    private static String messageOf(ConnectError err) {
        String m = err.getMessage();
        return m != null && !m.isEmpty() ? m : err.getCode();
    }
}

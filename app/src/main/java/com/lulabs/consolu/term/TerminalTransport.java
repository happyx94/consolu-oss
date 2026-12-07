package com.lulabs.consolu.term;

import java.io.InputStream;
import java.io.OutputStream;

/**
 * The byte pipe behind one terminal session (Consolu replaces Termux's local pty/JNI process with this).
 * <p>
 * Implementations: an SSH shell channel (lane net's {@code ShellChannel} via {@code ShellChannelTransport}),
 * {@link LoopbackTransport} (local demo shell, no server).
 * <p>
 * Contract (all methods may be called from any thread unless noted):
 * <ul>
 * <li>{@link #getInput()} — remote → terminal bytes (raw, usually UTF-8). Read by one dedicated session thread.
 *     Must return -1 (or throw) once the transport is closed, so {@link #close()} unblocks a pending read.</li>
 * <li>{@link #getOutput()} — terminal → remote bytes (keyboard input, pastes, terminal replies). Written by one
 *     dedicated session thread, which calls {@code flush()} after each batch.</li>
 * <li>{@link #resize} — called once right before the session starts reading (initial size) and again on every
 *     size change. Columns/rows are character cells; widthPixels/heightPixels the drawable area (may be 0).
 *     Map to SSH "window-change". Must not block for long (called on the main thread).</li>
 * <li>{@link #close()} — idempotent; closes the channel/streams. Called when the user closes the session.</li>
 * <li>{@link #setClosedListener} — the session registers exactly one listener before starting. The transport
 *     calls {@link ClosedListener#onTransportClosed} at most once, from any thread, when the remote side ends
 *     (process exit with status/signal, connection lost, error). Passing the exit status lets the UI say
 *     "exited (0)" vs "connection lost". If the transport never calls it, the session still ends on input EOF.</li>
 * </ul>
 */
public interface TerminalTransport {

    /** Remote → terminal stream. Same instance on every call. */
    InputStream getInput();

    /** Terminal → remote stream. Same instance on every call. */
    OutputStream getOutput();

    /** Tell the remote pty the new window size (SSH window-change). Main thread; must not block. */
    void resize(int columns, int rows, int widthPixels, int heightPixels);

    /** Close the transport (idempotent). Must unblock a reader blocked in {@code getInput().read()}. */
    void close();

    /** Register the single closed listener (the session does this before reading). */
    void setClosedListener(ClosedListener listener);

    /** Remote end notification. */
    interface ClosedListener {
        /** Called at most once, from any thread. */
        void onTransportClosed(TerminalExit exit);
    }
}

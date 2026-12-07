package com.lulabs.consolu.term;

/** Why a terminal session ended. Immutable. Never carries secrets: {@link #reason} is a short technical phrase. */
public final class TerminalExit {

    public enum Kind {
        /** The remote shell/process exited ({@link #exitStatus} and/or {@link #signal} set when known). */
        EXITED,
        /** The connection dropped (network change, server gone, keepalive timeout). Reconnect makes sense. */
        DISCONNECTED,
        /** The user (or app) closed the session on purpose. */
        CLOSED,
        /** Any other failure (I/O error, protocol error). */
        ERROR
    }

    /** Exit status of the remote process, or -1 if unknown / not applicable. */
    public final int exitStatus;
    /** Signal name that killed the remote process (e.g. "KILL"), or null. */
    public final String signal;
    /** Short technical reason (e.g. "Connection reset"), or null. Shown in the session-ended banner. */
    public final String reason;
    public final Kind kind;

    public TerminalExit(Kind kind, int exitStatus, String signal, String reason) {
        this.kind = kind == null ? Kind.ERROR : kind;
        this.exitStatus = exitStatus;
        this.signal = signal;
        this.reason = reason;
    }

    public static TerminalExit exited(int status) { return new TerminalExit(Kind.EXITED, status, null, null); }

    public static TerminalExit signaled(String signal) { return new TerminalExit(Kind.EXITED, -1, signal, null); }

    public static TerminalExit disconnected(String reason) { return new TerminalExit(Kind.DISCONNECTED, -1, null, reason); }

    public static TerminalExit closedByUser() { return new TerminalExit(Kind.CLOSED, -1, null, null); }

    public static TerminalExit error(String reason) { return new TerminalExit(Kind.ERROR, -1, null, reason); }

    /** True when reconnecting is a sensible next step (connection lost or error, not a clean exit or user close). */
    public boolean canReconnect() { return kind == Kind.DISCONNECTED || kind == Kind.ERROR; }

    @Override
    public String toString() {
        StringBuilder sb = new StringBuilder("TerminalExit{").append(kind);
        if (exitStatus >= 0) sb.append(", status=").append(exitStatus);
        if (signal != null) sb.append(", signal=").append(signal);
        if (reason != null) sb.append(", reason=").append(reason);
        return sb.append('}').toString();
    }
}

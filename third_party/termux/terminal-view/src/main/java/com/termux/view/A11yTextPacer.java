package com.termux.view;

/**
 * Lu Labs 1.0 (Consolu, term10): when the terminal's accessibility text (its content description: the visible rows) is
 * rebuilt. Output can change the screen every frame during a flood; the text is rebuilt at most once per
 * {@link #MIN_INTERVAL_MS}, and a change inside that window is applied when the window ends (trailing), so a screen
 * reader never keeps stale text: at most {@link #MIN_INTERVAL_MS} behind the screen. Pure Java (JVM-tested).
 */
final class A11yTextPacer {

    static final long MIN_INTERVAL_MS = 250;

    /** {@link #onChange} result: rebuild the text now. */
    static final long APPLY_NOW = -1;
    /** {@link #onChange} result: a trailing rebuild is already posted; nothing to do. */
    static final long ALREADY_POSTED = 0;

    private long mLastApplied = Long.MIN_VALUE / 4;
    private boolean mPending;

    /**
     * The screen changed at {@code nowMs}. Returns {@link #APPLY_NOW}, {@link #ALREADY_POSTED}, or the delay in ms after
     * which the caller posts one trailing rebuild (then calls {@link #applied} when it runs).
     */
    long onChange(long nowMs) {
        if (mPending) return ALREADY_POSTED;
        long wait = mLastApplied + MIN_INTERVAL_MS - nowMs;
        if (wait <= 0) return APPLY_NOW;
        mPending = true;
        return wait;
    }

    /** The text was rebuilt at {@code nowMs} (immediate, forced or the posted trailing rebuild). */
    void applied(long nowMs) {
        mLastApplied = nowMs;
        mPending = false;
    }

    /** A posted rebuild was removed (input blocked, view detached): the next change decides afresh. */
    void cancel() {
        mPending = false;
    }

    boolean isPending() {
        return mPending;
    }
}

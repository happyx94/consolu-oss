package com.lulabs.consolu.term;

/**
 * Lu Labs (Consolu): a sticky modifier key (key bar Ctrl / Alt). Tap = on for the next key only; a second tap within
 * {@link #DOUBLE_TAP_MS} = locked on (until tapped again); a slower second tap = off. Pure Java (JVM-tested).
 */
public final class StickyModifier {

    public static final int OFF = 0, ONCE = 1, LOCKED = 2;
    public static final long DOUBLE_TAP_MS = 350;

    private int mState = OFF;
    private long mLastTapAt = Long.MIN_VALUE / 2;

    /** Next state after a tap at {@code now} given the previous tap time. */
    static int next(int state, long lastTapAt, long now) {
        if (state == OFF) return ONCE;
        if (state == ONCE) return (now - lastTapAt) <= DOUBLE_TAP_MS ? LOCKED : OFF;
        return OFF;
    }

    public void tap(long nowMs) {
        mState = next(mState, mLastTapAt, nowMs);
        mLastTapAt = nowMs;
    }

    /** True if the modifier applies to this key; a one-shot modifier turns off. */
    public boolean consume() {
        boolean on = mState != OFF;
        if (mState == ONCE) mState = OFF;
        return on;
    }

    public int getState() {
        return mState;
    }

    public boolean isOn() {
        return mState != OFF;
    }

    public boolean isLocked() {
        return mState == LOCKED;
    }

    public void clear() {
        mState = OFF;
    }
}

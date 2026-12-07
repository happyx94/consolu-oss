package com.lulabs.consolu.term;

/**
 * Lu Labs (Consolu) RC3-01: decides what the sessions foreground service (service/SessionService.kt) may do with its
 * ongoing notification, so no ordering of events can leave a stale "1 session connecting" notification behind.
 *
 * <p>Pure Java with no Android types so the JVM suite (tools/term_test.sh compiles term/**) can drive every ordering;
 * the service is the only user. Rules:
 * <ul>
 *   <li>Every start (onCreate / onStartCommand) must call startForeground (Android's startForegroundService contract),
 *       even when nothing is live any more; it then stops through the normal path.</li>
 *   <li>A plain notify() is allowed only while the service is foreground and not stopping. A notify() after
 *       stopForeground() would be an ordinary notification that nothing ever removes (the RC3-01 orphan).</li>
 *   <li>Stopping waits until the last post is at least {@link #MIN_DWELL_MS} old. The notification post and the
 *       cancel that stopForeground(REMOVE) sends travel through two async queues (activity manager, then
 *       notification manager; some vendor builds add their own); a fast failure (an unknown name fails in
 *       milliseconds) could otherwise let the cancel overtake the post. The service also cancels the id itself and the
 *       manager sweeps once more {@link #SWEEP_MS} later.</li>
 *   <li>Every decision uses the live-session count read at that moment, never an older snapshot.</li>
 * </ul>
 */
public final class FgsGate {

    /** What the service should do now. */
    public enum Action {
        /** Nothing (stopping, stopped or destroyed: never post outside the foreground). */
        NONE,
        /** Re-post the notification with the current sessions (service is foreground). */
        UPDATE,
        /** Nothing is live: stop after {@link #stopDelayMs(long)} (stopForeground REMOVE + cancel + stopSelf). */
        STOP
    }

    /** Minimum time between the last notification post and its removal. */
    public static final long MIN_DWELL_MS = 1200;

    /** Second cancel sweep after a stop, when still nothing is live and no instance is foreground. */
    public static final long SWEEP_MS = 1500;

    private boolean foreground;
    private boolean stopped;
    private boolean destroyed;
    private long lastPostAtMs;
    private boolean posted;

    /** A start (onCreate / onStartCommand): the caller must call startForeground now. false once destroyed. */
    public boolean onStart() {
        return !destroyed;
    }

    /** startForeground / notify() was just called at [nowMs] (monotonic clock). */
    public void onPosted(long nowMs) {
        if (destroyed) return;
        foreground = true;
        stopped = false;
        posted = true;
        lastPostAtMs = nowMs;
    }

    /** Sessions changed (or a start finished): [live] = live sessions right now. */
    public Action onChange(int live) {
        if (destroyed || stopped || !foreground) return Action.NONE;
        return live > 0 ? Action.UPDATE : Action.STOP;
    }

    /** A stop request from the manager (the registry emptied, or the last live session ended). */
    public Action onStopRequested(int live) {
        if (destroyed || stopped) return Action.NONE;
        return live > 0 ? Action.NONE : Action.STOP;
    }

    /** How long to wait before stopping, so the last post is at least {@link #MIN_DWELL_MS} old. */
    public long stopDelayMs(long nowMs) {
        if (!posted) return 0;
        long due = lastPostAtMs + MIN_DWELL_MS;
        return Math.max(0, due - nowMs);
    }

    /** The delayed stop fired: true = really stop now ([live] is the count at this moment); false = something is live again. */
    public boolean shouldStopNow(int live) {
        return !destroyed && !stopped && live == 0;
    }

    /** stopForeground + cancel + stopSelf were called. Later notify()s are refused until the next start. */
    public void onStopped() {
        foreground = false;
        stopped = true;
    }

    /** onDestroy: true = cancel the id too (nothing is live, so any notification with it is stale). */
    public boolean onDestroy(int live) {
        destroyed = true;
        foreground = false;
        return live == 0;
    }

    public boolean isForeground() {
        return foreground && !stopped && !destroyed;
    }

    /** For the manager's sweep: may a cancel run now? Only when nothing is live and no instance is foreground. */
    public static boolean sweepAllowed(int live, boolean anyInstanceForeground) {
        return live == 0 && !anyInstanceForeground;
    }
}

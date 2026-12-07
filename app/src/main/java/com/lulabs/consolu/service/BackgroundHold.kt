package com.lulabs.consolu.service

/**
 * 0.2 lane conn-fix, gap 9: when Consolu should hold a partial wake lock so open sessions keep running while the user
 * is in another app ("Background connections", Settings; default on).
 *
 * Held only while ALL of: the setting is on, at least one session is live (connecting / connected / reconnecting),
 * and no Consolu screen is started (in the foreground the screen is on anyway). Released the moment any of those
 * stops, and in any case after [maxHoldMs] in one background stretch (a session left open overnight must not keep the
 * CPU awake for hours; the session itself stays open under the foreground service). The lock is taken with a timeout
 * ([leaseMs]) and renewed from [tick], so a missed release can never leak it for long.
 *
 * No Wi-Fi lock: on Android 14+ WIFI_MODE_FULL_HIGH_PERF is replaced by WIFI_MODE_FULL_LOW_LATENCY, which is only
 * active with the screen on and the app in the foreground (WifiManager reference) — exactly when we don't need it.
 *
 * Pure JVM (lock and clock injected; BackgroundHoldTest). SessionManager drives it on the main thread.
 */
class BackgroundHold(
    private val lock: Lock,
    private val nowMs: () -> Long,
    val leaseMs: Long = 10 * 60_000L,
    val maxHoldMs: Long = 60 * 60_000L,
) {
    /** The wake lock. [acquire] false = not available (permission missing, no PowerManager): we just don't hold. */
    interface Lock {
        fun acquire(timeoutMs: Long): Boolean
        fun release()
    }

    var enabled = true
        private set
    var liveCount = 0
        private set
    var visible = true
        private set

    /** Is the lock held right now. */
    var isHeld = false
        private set

    /** When the current background stretch started (ms, [nowMs] clock); -1 = in the foreground / not counting. */
    private var awaySince = -1L
    private var lastAcquire = -1L
    /** The cap was hit in this background stretch: don't re-take until the app is visible again. */
    private var capped = false

    @Volatile var holds = 0
        private set
    @Volatile var heldMsTotal = 0L
        private set
    @Volatile var unavailable = false
        private set

    fun update(enabled: Boolean = this.enabled, liveCount: Int = this.liveCount, visible: Boolean = this.visible) {
        if (visible != this.visible) {
            awaySince = if (visible) -1 else nowMs()
            if (visible) capped = false
        } else if (!visible && awaySince < 0) awaySince = nowMs()
        this.enabled = enabled; this.liveCount = liveCount; this.visible = visible
        apply()
    }

    /** Call now and then (SessionManager's 5 s ticker): renews the timed lock, enforces [maxHoldMs]. */
    fun tick() = apply()

    fun wanted(): Boolean = enabled && liveCount > 0 && !visible && !capped && !unavailable

    private fun apply() {
        val now = nowMs()
        if (isHeld && !visible && awaySince >= 0 && now - awaySince >= maxHoldMs) capped = true
        val want = wanted()
        if (want && (!isHeld || now - lastAcquire >= leaseMs / 2)) {
            // Timed: the lock frees itself after leaseMs even if a release is ever missed; renewed at half-time.
            if (lock.acquire(leaseMs)) {
                if (!isHeld) { holds++; lastAcquire = now; isHeld = true } else { heldMsTotal += now - lastAcquire; lastAcquire = now }
            } else {
                unavailable = true
                if (isHeld) drop(now)
            }
        } else if (!want && isHeld) drop(now)
    }

    private fun drop(now: Long) {
        lock.release()
        heldMsTotal += now - lastAcquire
        isHeld = false
    }

    override fun toString(): String =
        "bg_hold=" + (if (unavailable) "unavailable" else if (isHeld) "held" else if (!enabled) "off" else if (capped) "capped" else "idle") +
            " holds=" + holds + " held_s=" + (heldMsTotal / 1000)
}

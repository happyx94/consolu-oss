package com.lulabs.consolu.service

/**
 * 0.2 lane conn-fix, gap 9 ("sessions over Access drop ~2 min after Consolu leaves the screen" on the Xiaomi 14):
 * tells, from inside the app, whether Android stopped running Consolu while sessions were open, and how.
 *
 * A ticker calls [tick] every [intervalMs] while at least one session is live. Two clocks are read on every tick:
 *  - elapsed (SystemClock.elapsedRealtime: always runs, deep sleep included),
 *  - uptime (SystemClock.uptimeMillis: stops while the CPU is in deep sleep).
 * A tick that comes much later than asked for means our thread did not run:
 *  - uptime advanced about as much as elapsed → the CPU was awake but this process was not scheduled = [Kind.FROZEN]
 *    (an OEM / cached-app freezer). Android 15 also destroys a frozen app's TCP sockets, which closes every session at
 *    once — the gap-9 signature (two sessions closed in the same millisecond, no reconnect attempt until the screen
 *    came back);
 *  - uptime advanced much less than elapsed → the device slept = [Kind.DEEP_SLEEP] (sockets survive; sessions can
 *    still drop if the server or a middlebox gives up meanwhile).
 * Pure JVM (clocks injected) so the classification is unit-tested; SessionManager wires the Android clocks.
 */
class PauseDetector(
    private val elapsedMs: () -> Long,
    private val uptimeMs: () -> Long,
    val intervalMs: Long = 5_000,
    /** A tick later than interval + this counts as a pause (scheduler jitter and a busy main thread stay below it). */
    private val slackMs: Long = 10_000,
) {
    enum class Kind { FROZEN, DEEP_SLEEP }

    /** One pause: [endedAtElapsed] = when we ran again; [pausedMs] = elapsed time lost; [awakeMs] = of which CPU awake. */
    data class Pause(val kind: Kind, val endedAtElapsed: Long, val pausedMs: Long, val awakeMs: Long) {
        override fun toString() = "${kind.name.lowercase()} ${pausedMs / 1000}s (cpu awake ${awakeMs / 1000}s)"
    }

    private var lastE = -1L
    private var lastU = -1L

    @Volatile var last: Pause? = null
        private set
    @Volatile var count = 0
        private set
    @Volatile var frozenCount = 0
        private set

    /** Start (or restart after a stop) without counting the time in between. */
    @Synchronized fun reset() { lastE = elapsedMs(); lastU = uptimeMs() }

    /** Stop counting (no session live): the next [tick] / [reset] starts afresh. */
    @Synchronized fun stop() { lastE = -1; lastU = -1 }

    /** Call every [intervalMs]. Returns the pause that just ended, if this tick came late. */
    @Synchronized fun tick(): Pause? {
        val e = elapsedMs(); val u = uptimeMs()
        if (lastE < 0) { lastE = e; lastU = u; return null }
        val dE = e - lastE; val dU = u - lastU
        lastE = e; lastU = u
        if (dE <= intervalMs + slackMs) return null
        val lost = dE - intervalMs
        // Deep sleep: at least half of the gap with the CPU off. Otherwise the process was held while the CPU ran.
        val awake = (dU - intervalMs).coerceIn(0, lost)
        val kind = if (awake * 2 < lost) Kind.DEEP_SLEEP else Kind.FROZEN
        val p = Pause(kind, e, lost, awake)
        last = p; count++
        if (kind == Kind.FROZEN) frozenCount++
        return p
    }

    /** True when the last pause ended within [withinMs] before [atElapsed] (a drop right after it was most likely caused by it). */
    fun justResumed(atElapsed: Long, withinMs: Long = 15_000): Pause? =
        last?.takeIf { atElapsed >= it.endedAtElapsed - 1_000 && atElapsed - it.endedAtElapsed <= withinMs }
}

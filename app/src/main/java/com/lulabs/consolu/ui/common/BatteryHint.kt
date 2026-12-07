package com.lulabs.consolu.ui.common

import com.lulabs.consolu.service.FailureCause
import com.lulabs.consolu.service.SessionState

/**
 * Lu Labs (Consolu) fix6 / RC4-03: when to tell the user that the phone's battery rules cut a session. Pure JVM (no
 * android.*), so tools/core_test.sh runs BatteryHintTest on it; ui/settings/BatteryGuide feeds it and shows the hint.
 *
 * Device evidence (Xiaomi 14, HyperOS default battery saver for Consolu): the session closed ~5 s after the screen
 * went off, and after each wake it reconnected and dropped again 13.7 s after the next screen-off; the process never
 * died. Consolu holds no wake / Wi-Fi lock (and asks for no new permission in 0.1), so the fix is guidance: a
 * Settings row (Background connections → Battery) and this one-shot hint.
 *
 * The hint shows when ALL hold:
 *  - a live session dropped ([isDrop]: CONNECTED → RECONNECTING, or → FAILED by a network cause) while no Consolu
 *    screen was on screen, or soon after one came back ([droppedWhileAway]: the phone often only notices the dead
 *    connection after the wake, so a drop seen within [GRACE_MS] of coming back from an absence of at least
 *    [MIN_AWAY_MS] counts too);
 *  - Consolu is still battery-optimized (PowerManager.isIgnoringBatteryOptimizations is false);
 *  - the user never chose 「不再顯示」, and it hasn't shown in the last 24 h ([DAY_MS]);
 *  - a Consolu screen is in front with no sheet or dialog open (it is a snackbar: never takes focus or the IME, and
 *    never covers a password prompt).
 */
object BatteryHint {
    const val DAY_MS = 24L * 60 * 60 * 1000
    /** A drop noticed this long after a Consolu screen came back still happened "while away" (late detection on wake). */
    const val GRACE_MS = 60_000L
    /** Absences shorter than this (a system dialog, a quick app switch) don't make a later drop "while away". */
    const val MIN_AWAY_MS = 3_000L
    /** The screen-off broadcast and the screen's onStop arrive in either order. */
    const val SCREEN_OFF_SLACK_MS = 2_000L

    enum class Oem { XIAOMI, SAMSUNG, OTHER }

    /**
     * Whose battery settings the how-to describes: Xiaomi / Redmi / POCO (MIUI, HyperOS: 「省電策略」 → 「無限制」),
     * Samsung (One UI: 「電池」 → 「不受限制」), else stock Android wording. From Build.MANUFACTURER / Build.BRAND.
     */
    @JvmStatic
    fun oem(manufacturer: String?, brand: String?): Oem {
        val m = (manufacturer.orEmpty() + " " + brand.orEmpty()).lowercase()
        return when {
            listOf("xiaomi", "redmi", "poco").any { it in m } -> Oem.XIAOMI
            "samsung" in m -> Oem.SAMSUNG
            else -> Oem.OTHER
        }
    }

    /**
     * A working session lost its connection (not the user's close, not the shell's exit): CONNECTED → RECONNECTING, or
     * CONNECTED → FAILED by a network cause (auto-reconnect off / gave up). [before] null = first seen: never a drop.
     */
    @JvmStatic
    fun isDrop(before: SessionState?, after: SessionState, failure: FailureCause?): Boolean {
        if (before != SessionState.CONNECTED) return false
        return when (after) {
            SessionState.RECONNECTING -> true
            SessionState.FAILED -> failure == FailureCause.CONNECTION_DROPPED || failure == FailureCause.NETWORK_LOST ||
                failure == FailureCause.TIMEOUT
            else -> false
        }
    }

    /**
     * Was a drop seen at [at] (ms) "while away"? [awayAt] = when the last Consolu screen stopped (0 = never), [backAt]
     * = when one started again after that (<= awayAt: still away). Counts while still away, or within [GRACE_MS] after
     * coming back from an absence of at least [MIN_AWAY_MS].
     */
    @JvmStatic
    fun droppedWhileAway(at: Long, awayAt: Long, backAt: Long): Boolean {
        if (awayAt <= 0 || at < awayAt) return false
        if (backAt <= awayAt) return true // still away
        return backAt - awayAt >= MIN_AWAY_MS && at >= backAt && at - backAt <= GRACE_MS
    }

    /**
     * The screen went off during that absence ([screenOffAt] = last screen-off seen, 0 = never): the screen wording.
     * ACTION_SCREEN_OFF can arrive just before the screen's onStop, so a screen-off up to [SCREEN_OFF_SLACK_MS] before
     * [awayAt] still counts.
     */
    @JvmStatic
    fun screenWasOff(screenOffAt: Long, awayAt: Long, at: Long): Boolean =
        awayAt > 0 && screenOffAt > 0 && screenOffAt >= awayAt - SCREEN_OFF_SLACK_MS && screenOffAt <= at

    /** Not shown in the last 24 h ([lastShownAt] 0 = never). A stored time > 1 day ahead (clock moved back) doesn't block. */
    @JvmStatic
    fun dayAllows(now: Long, lastShownAt: Long): Boolean {
        if (lastShownAt <= 0) return true
        val since = now - lastShownAt
        return since >= DAY_MS || since < -DAY_MS
    }

    /**
     * A pending hint is still worth keeping: battery-optimized, no 「不再顯示」, not shown today. When false the pending
     * drop is forgotten (not saved for tomorrow); when true but [shouldShow] says no (a sheet is up, no screen in
     * front), it waits for the next resume / session change.
     */
    @JvmStatic
    fun stillWanted(optimized: Boolean, now: Long, lastShownAt: Long, neverAgain: Boolean): Boolean =
        optimized && !neverAgain && dayAllows(now, lastShownAt)

    /** Show the hint now? [dropAt] = the pending drop (0 = none), [lastShownAt] = when it last showed (0 = never). */
    @JvmStatic
    fun shouldShow(optimized: Boolean, dropAt: Long, now: Long, lastShownAt: Long, neverAgain: Boolean, onScreen: Boolean,
                   overlayUp: Boolean): Boolean =
        dropAt > 0 && onScreen && !overlayUp && stillWanted(optimized, now, lastShownAt, neverAgain)
}

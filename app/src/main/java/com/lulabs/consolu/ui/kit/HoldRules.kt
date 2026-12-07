package com.lulabs.consolu.ui.kit

/**
 * 1.2.39 C74-B (fix101 item 2): a press held almost as long as the long-press time is a hold, never a tap. Pure (no
 * android.*), pinned by tools/fix101_test.sh.
 *
 * The test phone 1.2.38 cleanup saw 「long-press began acting as a tap/connect」 on Hosts rows (2 extra connects). Android runs a
 * view's click on ACTION_UP unless its long-press callback has ALREADY run; that callback is a delayed message on the main
 * thread, so a hold released a little before the device's touch-and-hold delay (Samsung lets users raise it), or one whose
 * callback is late because the main thread is busy (the Hosts list re-renders on every session change), ends as a click —
 * on a host row that means Connect. The hold time is measured from the touch events' own clocks (eventTime − downTime),
 * so a late main thread can't shorten it; [isHold] = true turns that click into the long-press action (the row's menu).
 */
object HoldRules {
    /** A hold counts from this share of the long-press timeout (400 ms default → 300 ms). */
    const val SHARE_NUM = 3L
    const val SHARE_DEN = 4L
    /** …and never below this (a deliberate tap can last ~250 ms). */
    const val FLOOR_MS = 300L

    /** The hold threshold for a device long-press timeout of [longPressMs] (never above it). */
    fun threshold(longPressMs: Long): Long {
        val lp = if (longPressMs > 0L) longPressMs else 400L
        return Math.min(lp, Math.max(FLOOR_MS, lp * SHARE_NUM / SHARE_DEN))
    }

    /** Was a press of [heldMs] (UP eventTime − downTime; ≤ 0 = unknown, e.g. a keyboard or TalkBack click) a hold? */
    fun isHold(heldMs: Long, longPressMs: Long): Boolean = heldMs > 0L && heldMs >= threshold(longPressMs)

    /** A touch click runs from the UP's posted PerformClick, a few ms after the UP; a hold time older than this is stale. */
    const val FRESH_MS = 500L

    /**
     * 1.2.39 C74-F (rev-vc86 SHOULD-1): the hold time a click may use. A touch that ends without a click (a real
     * long-press, or a slow press that slides off the row) leaves its hold time behind; a later click that isn't a touch
     * (TalkBack double-tap, switch / Voice Access, D-pad or keyboard Enter) must not read it. So the hold counts only when
     * the click comes ≤ [FRESH_MS] after that UP ([upAtMs] = the UP's eventTime, [nowMs] = SystemClock.uptimeMillis(),
     * the same clock); otherwise 0 (= unknown = a tap).
     */
    fun freshHold(heldMs: Long, upAtMs: Long, nowMs: Long): Long {
        if (heldMs <= 0L || upAtMs <= 0L) return 0L
        val age = nowMs - upAtMs
        return if (age in 0L..FRESH_MS) heldMs else 0L
    }

    /**
     * 1.2.40 C75-B (item 1): the one ConsoluConn line a host-row click logs, so a phone round can read the device's
     * long-press timeout and the hold judgement from logcat: `hold: lp=<timeout> thr=<threshold> held=<raw UP−DOWN ms>
     * fresh=<freshHold result> -> sheet|connect`. Numbers only: no host name, no address.
     */
    fun clickLine(longPressMs: Long, rawHeldMs: Long, freshMs: Long, sheet: Boolean): String =
        "hold: lp=$longPressMs thr=${threshold(longPressMs)} held=$rawHeldMs fresh=$freshMs -> " + (if (sheet) "sheet" else "connect")
}

package com.lulabs.consolu.service

/**
 * Consolu 1.2.24 C59-B (fix87 item 5, phone report 1.2.23 note 5): during a drop storm every registry change re-posted
 * the ongoing session notification — more than Android's 5 updates per second for one app, so the system dropped some and
 * logged `Shedding notify (update) … rate limit (5.0) exceeded` (244 + 574 lines on the test phone). That log line is the
 * system's own; the app can only stop asking that often.
 *
 * Rule (pure, main-thread use, JVM-tested by tools/fix87_test.sh):
 *  - an update at least [minGapMs] after the last post is posted now (POST);
 *  - a sooner one is not posted; ONE trailing re-post is scheduled for the end of the gap (DEFER, [delayMs]) and further
 *    asks inside the gap only join it (JOINED). The trailing post reads the sessions as they are then, so the newest
 *    state always lands (latest wins) and nothing is lost — only the in-between frames;
 *  - a forced ask (permission / channel just enabled, privacy mode changed) posts now and cancels nothing it needs;
 *  - [summary] gives at most one log line per [SUMMARY_MS] window with how many updates were folded and the window's
 *    real length, instead of a line each; [flush] logs an open window's count when the service stops.
 * With [MIN_GAP_MS] = 500 ms the service posts at most 2 updates per second (+ the forced ones), under the 5 / s limit.
 */
class NotifyThrottle(private val minGapMs: Long = MIN_GAP_MS) {
    companion object {
        const val MIN_GAP_MS = 500L
        const val SUMMARY_MS = 10_000L
        /** 1.2.25 C60-B (fix88 item 10): a storm counts as over after this long with no folded update. */
        const val QUIET_MS = 5_000L
    }

    enum class Decision { POST, DEFER, JOINED }

    private var lastPostAt = Long.MIN_VALUE
    private var trailing = false
    private var folded = 0
    private var foldedTotal = 0L
    private var windowStart = Long.MIN_VALUE
    private var lastFoldAt = Long.MIN_VALUE

    /** Folded (not posted at once) updates since this instance started. */
    val foldedCount: Long get() = foldedTotal

    /** A trailing re-post is scheduled. */
    val trailingPending: Boolean get() = trailing

    fun ask(now: Long, force: Boolean = false): Decision {
        if (force || lastPostAt == Long.MIN_VALUE || now - lastPostAt >= minGapMs || now < lastPostAt) return Decision.POST
        folded++; foldedTotal++; lastFoldAt = now
        if (trailing) return Decision.JOINED
        trailing = true
        return Decision.DEFER
    }

    /** How long a DEFER waits: until [minGapMs] after the last post (at least 1 ms). */
    fun delayMs(now: Long): Long = if (lastPostAt == Long.MIN_VALUE) 1L else (lastPostAt + minGapMs - now).coerceIn(1L, minGapMs)

    fun onPosted(now: Long) { lastPostAt = now }

    /** The trailing re-post ran (or was cancelled): the next sooner ask schedules a new one. */
    fun onTrailingDone() { trailing = false }

    /**
     * At most one line per [SUMMARY_MS]: the count of updates folded in the window that just closed, null = nothing to say
     * (no folding, or the window is still open). The counter restarts with each line.
     */
    fun summary(now: Long): String? {
        if (windowStart == Long.MIN_VALUE || now < windowStart) { windowStart = now; return null }
        if (now - windowStart < SUMMARY_MS) return null
        return close(now)
    }

    /**
     * 1.2.24 C59-B2 (rev-vc71 NIT-4): the service is stopping — log what the open window folded (null = nothing), so
     * the last storm's count isn't lost when no later refresh closes its window.
     */
    fun flush(now: Long): String? = if (windowStart == Long.MIN_VALUE || folded == 0) null else close(now)

    /**
     * 1.2.25 C60-B (fix88 item 10, phone report 1.2.24 note): a storm that ends while the app keeps running left its
     * last window's count unsaid until the next refresh or the service's stop. The service now runs a timer: [quietDelayMs]
     * = how long until the storm counts as over ([QUIET_MS] after the last folded update; null = nothing folded / open);
     * [quietFlush] = the line for the open window once it is over (" (storm over)" at the end), else null.
     */
    fun quietDelayMs(now: Long): Long? =
        if (folded == 0 || lastFoldAt == Long.MIN_VALUE) null else (lastFoldAt + QUIET_MS - now).coerceIn(1L, QUIET_MS)

    fun quietFlush(now: Long): String? {
        if (folded == 0 || lastFoldAt == Long.MIN_VALUE || windowStart == Long.MIN_VALUE || now - lastFoldAt < QUIET_MS) return null
        return close(now)?.let { "$it (storm over)" }
    }

    // C59-B2 (rev-vc71 NIT-4): the line states the window's real length (it closes only on a later ask, so it can run
    // longer than SUMMARY_MS), e.g. "folded in 10.0 s", "folded in 37.4 s".
    private fun close(now: Long): String? {
        val n = folded
        val ms = (now - windowStart).coerceAtLeast(0L)
        folded = 0; windowStart = now
        return if (n > 0) "notify throttled: $n update(s) folded in ${ms / 1000}.${(ms % 1000) / 100} s" else null
    }
}

/** 1.2.24 C59-B (fix87 item 6): pure rule for the notification block-state broadcasts (JVM-tested by fix87). */
object NotifyRules {
    /**
     * Re-post the ongoing notification now? Only when notifications became allowed: the app was unblocked ([appBlock] =
     * NotificationManager.ACTION_APP_BLOCK_STATE_CHANGED), or OUR channel ([ours]) was ([channelBlock] =
     * ACTION_NOTIFICATION_CHANNEL_BLOCK_STATE_CHANGED with EXTRA_NOTIFICATION_CHANNEL_ID [channel]). A block
     * ([blocked] = EXTRA_BLOCKED_STATE true) or another channel changes nothing.
     */
    fun repostOnBlockChange(appBlock: Boolean, channelBlock: Boolean, blocked: Boolean, channel: String?, ours: String): Boolean = when {
        blocked -> false
        appBlock -> true
        channelBlock -> channel == ours
        else -> false
    }
}

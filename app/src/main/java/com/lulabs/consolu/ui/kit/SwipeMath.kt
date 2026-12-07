package com.lulabs.consolu.ui.kit

/**
 * Lu Labs (Consolu 1.2.10, lane fix66 / C43-B): the pure maths behind [SwipeRow]'s action layer (no android.*, so
 * test/jvm/fix66 runs it on a plain JVM).
 *
 * Why: vc56 crashed on the test phone (09:34:58 UTC Nov 20) with "Cannot set 'scaleX' to Float.NaN" in
 * SwipeRow.setOffset, driven by the Hosts swipe-tip peek() animation. The old progress was
 * `(abs(dx) / (width * 0.30f)).coerceIn(0f, 1f)`: with a row that is attached but not laid out (width 0) and dx 0 (the
 * first animation frame) that is 0/0 = NaN, and coerceIn passes NaN through, so the icon's scaleX became NaN and
 * View threw. Every value here is finite whatever comes in (width 0 or negative, dx NaN / ±Infinity).
 */
internal object SwipeMath {
    /** The share of the row's width a drag must cross to arm the action. */
    const val ARM_FRACTION = 0.30f

    /** A finite offset: NaN / ±Infinity read as 0 (no offset). */
    fun safeOffset(dx: Float): Float = if (dx.isNaN() || dx.isInfinite()) 0f else dx

    /** How far the drag is towards arming, 0..1, always finite; 0 for a row with no width yet. */
    fun progress(dx: Float, width: Int): Float {
        val d = Math.abs(safeOffset(dx))
        if (width <= 0) return 0f
        val p = d / (width * ARM_FRACTION)
        if (p.isNaN()) return 0f
        return if (p < 0f) 0f else if (p > 1f) 1f else p
    }

    /** Armed once the drag crosses [ARM_FRACTION] of the width; never for a row with no width yet. */
    fun armed(dx: Float, width: Int): Boolean = width > 0 && Math.abs(safeOffset(dx)) > width * ARM_FRACTION

    /** The action icon/label alpha for a progress (finite in, finite out; clamped to 0.4..1). */
    fun iconAlpha(p: Float): Float = 0.4f + 0.6f * clamp01(p)

    /** The action icon/label scale for a progress (clamped to 0.9..1). */
    fun iconScale(p: Float): Float = 0.9f + 0.1f * clamp01(p)

    /** A finite 0..1 ratio of [num] / [den]; 0 when den ≤ 0 or either side isn't finite (shared by other view ratios). */
    fun ratio01(num: Float, den: Float): Float {
        if (num.isNaN() || den.isNaN() || num.isInfinite() || den.isInfinite() || den <= 0f) return 0f
        return clamp01(num / den)
    }

    fun clamp01(p: Float): Float = if (p.isNaN()) 0f else if (p < 0f) 0f else if (p > 1f) 1f else p

    /** peek() may only animate a row that is attached and laid out with a real width (else 0/0, or a lost animation). */
    fun canPeek(attached: Boolean, laidOut: Boolean, width: Int): Boolean = attached && laidOut && width > 0

    /**
     * rev-vc57b SHOULD-1: a nudge may only start on a row at rest — no finger drag, no swipe fire animation in flight,
     * offset exactly 0. Otherwise the nudge's translationX animation would replace the fire's on the same
     * ViewPropertyAnimator and drop its end action (the swipe's connect / edit). A busy row counts as "tip learned".
     */
    fun rowAtRest(dragging: Boolean, firing: Boolean, offset: Float): Boolean = !dragging && !firing && offset == 0f

    /**
     * rev-vc57b NIT-1: the touch-down x a finger drag is measured from. When the drag stopped a running peek, the row
     * keeps its current (finite) offset and follows the finger from there, instead of snapping back from up to 56 dp;
     * otherwise it starts 1 px past 0 in the drag's direction ([dir] = ±1), as before.
     */
    fun dragDownX(fingerX: Float, dir: Float, stoppedPeek: Boolean, offset: Float): Float =
        fingerX - (if (stoppedPeek) safeOffset(offset) else 0f) - dir * 1f

    /** The share of the row's width a fling must travel (from where the finger took over) to fire. */
    const val FLING_FRACTION = 0.12f

    /**
     * 1.2.11 rev-vc57c NIT-1: where a drag's fling distance is measured from — the row's offset when the finger took
     * over a running peek ([stoppedPeek]), else 0 (an ordinary drag, unchanged). The display offset keeps the carry.
     */
    fun takeoverDx(stoppedPeek: Boolean, offset: Float): Float = if (stoppedPeek) safeOffset(offset) else 0f

    /**
     * 1.2.11 rev-vc57c NIT-1: a release fires on a fling only when the finger itself travelled more than
     * [FLING_FRACTION] of the width since the takeover (|dx − takeoverDx|), fast enough ([fast]) and the same way
     * as the row's offset; before, a carried 56 dp nudge offset counted toward it (a flick with almost no travel fired).
     */
    fun flingFires(fast: Boolean, vx: Float, dx: Float, takeoverDx: Float, width: Int): Boolean {
        val d = safeOffset(dx); val t = safeOffset(takeoverDx)
        // rev-vc58 NIT-1 (C44-C): the finger's own travel since the takeover must point the way the row fires, too — a
        // drag back from a +154 px carry to ~+14 px and a quick right flick no longer fires connect with 14 px shown.
        // For an ordinary drag t = 0, so d − t = d and this adds nothing.
        return fast && width > 0 && d != 0f && Math.signum(vx) == Math.signum(d) && Math.signum(d - t) == Math.signum(d) &&
            Math.abs(d - t) > width * FLING_FRACTION
    }

    /**
     * 1.2.11 rev-vc57c NIT-2: no new drag starts on a row whose swipe is still firing (the 120 ms fire animation whose
     * end action runs connect / edit): a re-grab released un-armed would settle() over it and drop that action. Safety
     * valve: a fire flag older than [staleMs] (its animation was cancelled from outside, so its end action never ran)
     * no longer blocks, so a row can't become un-swipeable.
     */
    fun dragBlocked(firing: Boolean, firingSinceMs: Long, nowMs: Long, staleMs: Long): Boolean =
        firing && nowMs - firingSinceMs in 0..staleMs

    /**
     * 1.2.13 (C46-B, rev-vc58 NIT-2 "settle re-grab"): no new drag during the settle that follows a FIRED swipe either
     * (until [blockUntilMs], set when the fire's end action starts the settle). A re-grab there started from the old
     * downX, jumped the row to the full finger travel, fought the settle animation and could fire the action a second
     * time. Safety valve: a deadline more than [maxMs] ahead (the clock went back) never blocks.
     */
    fun settleBlocked(blockUntilMs: Long, nowMs: Long, maxMs: Long): Boolean =
        nowMs < blockUntilMs && blockUntilMs - nowMs <= maxMs
}

/**
 * Lu Labs (Consolu 1.2.10, rev-vc57 SHOULD-1 + NIT-1): the swipe-tip peek's lifecycle, pure (no android.*) so
 * test/jvm/fix66 drives it with a fake animator and a fake message queue. [SwipeRow] owns the View side through [Ops].
 *
 * A peek is [queued] (its start step posted) and then [animating] from the slide through the 380 ms hold and the
 * settle back, until [finished]. While it is [active]:
 *  - a finger drag ([onDragStart]) removes the queued steps AND stops a running peek animation (listener nulled, then
 *    cancelled — a cancelled ViewPropertyAnimator drops its end action, so no settle can be queued mid-drag); the finger
 *    owns the row from then on, and the nudge counts as done (the user is swiping);
 *  - a detach / list rebuild ([cancel]) does the same, puts the row back at rest, and calls the caller's
 *    `onInterrupted` once, so the caller can try the nudge again on its next render;
 *  - a queued step that finds the row no longer ready ([skipped]) also calls `onInterrupted`.
 * When nothing is active, [onDragStart] and [cancel] never touch the row's animation (a swipe's fire animation keeps
 * its end action, which runs the chosen action).
 */
internal class PeekGate(private val ops: Ops) {
    interface Ops {
        /** Remove the peek's posted steps (start / settle). */
        fun removeQueued()
        /** Null the running animation's update listener, then cancel it (which drops its end action). */
        fun stopAnimation()
        /** Put the row back at rest (offset 0, action layer hidden). */
        fun rest()
    }

    var queued = false; private set
    var animating = false; private set
    val active: Boolean get() = queued || animating
    private var onInterrupted: (() -> Unit)? = null

    /** A new peek: any earlier one is cancelled first (its onInterrupted runs), then this one is queued. */
    fun begin(onInterrupted: (() -> Unit)?) {
        cancel()
        queued = true
        this.onInterrupted = onInterrupted
    }

    /** The queued step ran and the slide animation starts now. */
    fun started() { queued = false; animating = true }

    /** The queued step found the row no longer ready: nothing animated; the caller may try again. */
    fun skipped() { queued = false; animating = false; interrupted() }

    /** The peek ran to its end (settled back), or ended without needing a retry (a drag was already going). */
    fun finished() { queued = false; animating = false; onInterrupted = null }

    /** A finger drag starts. Returns true when it stopped a running peek animation. */
    fun onDragStart(): Boolean {
        ops.removeQueued()
        val was = animating
        queued = false; animating = false; onInterrupted = null
        if (was) ops.stopAnimation()
        return was
    }

    /** Detach / list rebuild: drop queued steps, stop a running peek and rest the row, tell the caller once. */
    fun cancel() {
        ops.removeQueued()
        if (!active) return
        val was = animating
        queued = false; animating = false
        if (was) { ops.stopAnimation(); ops.rest() }
        interrupted()
    }

    private fun interrupted() { val cb = onInterrupted; onInterrupted = null; cb?.invoke() }
}

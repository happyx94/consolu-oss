package com.lulabs.consolu.ui.kit

/**
 * Consolu 1.2.29 C64-B (test phone 1.2.28 round, 09:14–09:16 UTC Nov 25: "the editor ignored ← Back ×3"). A ⋮ sheet was still
 * open (a harness tap meant for its "Go to line" row never landed). The editor's ⋮ menu has 13 rows, taller than
 * [capPx], so Sheet.onMeasure caps the panel and its top sits 24 dp under the status bar. On the test phone
 * (2340 px, 2.8125 px/dp, 100 px status bar) that is y = 168 px, so the 22 dp drag handle (168–230 px) covers the
 * middle of the app bar's ← (111–246 px, centre 178). A tap there landed on the handle, whose touch listener took it
 * and did nothing: no close, no log. The scrim above it is only 168 px high.
 * Since 1.2.29 a tap on the handle ([isTap]: within the touch slop both ways, shorter than a long press) closes the sheet, as a scrim tap does ([tapCloses]:
 * cancelable only, and not the 2nd tap of the double tap that opened it). The handle's TalkBack label already says
 * "Drag down to close", and it now has a click action that closes the sheet too.
 * Pure Kotlin (JVM-tested by tools/fix92_test.sh). [capPx] mirrors Sheet.onMeasure: `(h - top) - dp(ctx, 24)`.
 */
object SheetHandle {
    /** Sheet.onMeasure's panel height cap: stage height minus the status bar inset minus 24 dp. */
    fun capPx(stageH: Int, topInset: Int, dp24: Int): Int = (stageH - topInset) - dp24

    /** Where the panel's top edge sits on the stage for a panel that would like [naturalH] px. */
    fun panelTopPx(stageH: Int, topInset: Int, dp24: Int, naturalH: Int): Int =
        stageH - minOf(naturalH, capPx(stageH, topInset, dp24))

    /** True when stage y [y] falls on the drag handle ([handleH] px tall, at the panel's top). */
    fun onHandle(y: Int, panelTop: Int, handleH: Int): Boolean = y >= panelTop && y < panelTop + handleH

    /**
     * A touch on the handle ended (ACTION_UP). It closes the sheet when it never became a drag, the sheet is
     * [cancelable], and it isn't the 2nd tap of the double tap that opened it ([ageMs] since show ≥ [doubleTapMs]).
     * The same rule as the scrim's tap.
     */
    fun tapCloses(dragging: Boolean, cancelable: Boolean, ageMs: Long, doubleTapMs: Long): Boolean =
        !dragging && cancelable && ageMs >= doubleTapMs

    /**
     * 1.2.29 C64-B2 (rev-vc76 SHOULD-2): was the touch on the handle a TAP? Only when the finger never left the touch
     * slop in either direction ([maxDx], [maxDy] = the largest |dx|, |dy| from the down point) and was lifted before the
     * long-press timeout ([durMs] = up − down). A swipe up (to scroll a capped sheet's rows), a sideways swipe and a long
     * press are no taps: they spring back as in vc75. A downward drag past the slop is decided by the drag rule.
     */
    fun isTap(maxDx: Float, maxDy: Float, slop: Float, durMs: Long, longPressMs: Long): Boolean =
        maxDx <= slop && maxDy <= slop && durMs < longPressMs
}

package com.lulabs.consolu.ui.files.model

/*
 * files10 (Consolu 1.0, dev-emu-vc35 N4): when a tap on the file sheet counts. 「Follow log」's first tap closed the sheet
 * without opening the viewer (2 of 3): the tap landed while the sheet was still animating in, and the action ran while it
 * animated out. A tap is taken only once the sheet has finished its enter animation (or at once with animations off, or
 * when the open time isn't known), and only the first one; FileSheet then runs the chosen action from the sheet's
 * onDismiss, after the exit. Pure Kotlin (JVM-tested: test/jvm/files10/SheetTapsTest).
 */
object SheetTaps {
    /** [enterMs] = the sheet's enter animation (Motion.EMPH, 280 ms). */
    fun accept(nowMs: Long, openedAtMs: Long, enterMs: Long, reducedMotion: Boolean, alreadyChosen: Boolean, showing: Boolean): Boolean {
        if (alreadyChosen || !showing) return false
        if (openedAtMs <= 0L || reducedMotion) return true
        return nowMs - openedAtMs >= enterMs
    }
}

package com.lulabs.consolu.ui.edit.recent

/**
 * Consolu 0.3 (lane fix17r, RC16-P02): the Recent sheet's own Undo, pure Kotlin (no android.*) so the JVM test
 * (tools/fix17r_test.sh, test/jvm/fix17r) runs it with core/edit's RecentFiles and [RecentRules].
 *
 * The Undo lives IN the sheet (an inline row pinned above "Clear the list" / Close), not in a stage snackbar: on the
 * test phone (HyperOS, vc16) the 6 s snack was missed after three removals, and it was a second surface over a modal sheet.
 *
 * - One removal is undoable at a time: the newest ([removed] replaces the older one, which stays removed).
 * - It ends at the next action in the sheet ([end]: another ✕, opening a file, "Clear the list" confirmed, closing)
 *   or when its own timer runs out ([expire]). A timer of an OLDER removal never ends a newer one ([Pending.token]).
 * - [undo] hands back the entry once (its own opened-at time, so [RecentRules.restore] puts it back in its old place).
 * - Right after the row times out (it collapses, and the list slides under the finger), row taps and ✕ taps are
 *   ignored for [TAP_GUARD_MS], so a late tap aimed at Undo can't open or remove the file that moved there.
 */
class RecentUndo {
    class Pending(val path: String, val atMillis: Long, val token: Int)

    var pending: Pending? = null
        private set
    private var seq = 0
    private var guardUntil = Long.MIN_VALUE

    /** [path] (opened at [atMillis]) was just removed from the list: it is now the one undoable removal. */
    fun removed(path: String, atMillis: Long): Pending {
        val p = Pending(path, atMillis, ++seq)
        pending = p
        return p
    }

    /** Undo tapped for [token]: the entry to put back, or null when that undo already ended (newer removal, timeout). */
    fun undo(token: Int): Pending? {
        val p = pending ?: return null
        if (p.token != token) return null
        pending = null
        return p
    }

    /** The timer of [token] ran out at [nowMs]: true when that removal was still undoable (then the row should go). */
    fun expire(token: Int, nowMs: Long): Boolean {
        val p = pending ?: return false
        if (p.token != token) return false
        pending = null
        guardUntil = nowMs + TAP_GUARD_MS
        return true
    }

    /** Any other action in the sheet: nothing is undoable any more. */
    fun end() { pending = null }

    /** True while a tap at [nowMs] could be a late tap aimed at the Undo row that just collapsed. */
    fun tapsBlocked(nowMs: Long): Boolean = nowMs < guardUntil

    companion object {
        /** How long the inline Undo stays (before the accessibility timeout preference stretches it). */
        const val WINDOW_MS = 8_000L
        const val TAP_GUARD_MS = 450L
    }
}

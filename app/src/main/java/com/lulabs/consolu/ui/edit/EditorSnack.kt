package com.lulabs.consolu.ui.edit

/**
 * Consolu 1.2.31 C66-B (fix94, phone report 1.2.30 row 3 UX observation): the Trim snackbar's Undo sat over the save
 * bar's 「Review & save」 (the snack is bottom-aligned on the stage, and the editor never lifted it), so a quick tap meant
 * for Review & save undid the trim instead. Two guards, both pure (JVM-tested by tools/fix94_test.sh):
 * - [lift]: the editor's snackbars sit ABOVE the bottom bar (Edit / the save bar) and the key row while they show, as
 *   Files and the workspace already lift theirs (Stage.snackLiftPx);
 * - [undoArmed]: the Trim snack's Undo ignores taps for [UNDO_GUARD_MS] after the snack appeared (a tap already on its
 *   way to the button underneath when the snack slid in). An ignored tap leaves the snack (and its Undo) up.
 */
object EditorSnack {
    /** How long after the snack appears its Undo ignores taps. */
    const val UNDO_GUARD_MS = 600L

    /** Stage.snackLiftPx for the editor: the visible bottom bar's and key row's heights (px, with their margins). */
    fun lift(bottomShown: Boolean, bottomPx: Int, keysShown: Boolean, keysPx: Int): Int =
        (if (bottomShown) bottomPx.coerceAtLeast(0) else 0) + (if (keysShown) keysPx.coerceAtLeast(0) else 0)

    /** The Undo acts only from [UNDO_GUARD_MS] after [shownAt] (uptime ms); a clock that went back counts as armed. */
    fun undoArmed(shownAt: Long, now: Long): Boolean = now - shownAt >= UNDO_GUARD_MS || now < shownAt
}

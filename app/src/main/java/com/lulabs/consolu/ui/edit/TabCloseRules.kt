package com.lulabs.consolu.ui.edit

/**
 * Consolu 1.2.30 C65-B (fix93, phone report 1.2.29 new candidate bug): system Back on a CLEAN editor dropped the tab
 * set. The editor's BackHandle registers only while the text is dirty or find is open (backWanted), so a clean system Back
 * (key, gesture, predictive back) took Android's own path → finish() without rememberTabsForBack, and onStop skipped its
 * keep because isFinishing. Reopening the Editor then offered 2 of the 3 tabs (whatever an earlier keep had stored).
 *
 * 1.2.30: every close path keeps the set exactly once. A close path that decides the set itself marks the close DECIDED:
 * - the editor's own leave (← / system Back with changes → LeaveGate FINISH, Discard → dropDirty), Back to Hosts
 *   (WorkspaceNav.afterEditorCheck → rememberTabsForNav, Discard → dropDirty), the host's last session closed
 *   (closeForLastSession), and closing the LAST tab with its ✕ (the user closed it: nothing is kept, as before);
 * - any other finish (Android's default Back, predictive back, "Back to Files", finish() from anywhere) keeps the set
 *   in EditorActivity.finish() — never with dropDirty, so a discarded tab is never brought back by this rule, and a
 *   close that already discarded never reaches it (DECIDED);
 * - onStop / onDestroy while finishing keep it if nothing did yet (finishAndRemoveTask and other finishes that don't
 *   go through the overridable finish()); onStop while NOT finishing keeps it for a process kill, as fix88 did.
 * Pure Kotlin (JVM-tested by tools/fix93_test.sh).
 */
object TabCloseRules {
    /** How a close keeps the tab set. */
    enum class Keep { NONE, FOR_CLOSE, FOR_RETURN }

    /** finish(): keep the set unless a close path already decided it (or there is no tab). */
    fun onFinish(hasTab: Boolean, decided: Boolean): Keep = if (hasTab && !decided) Keep.FOR_CLOSE else Keep.NONE

    /** onStop: not finishing = kept for a process kill (forgotten in onStart); finishing and undecided = kept for the close. */
    fun onStop(hasTab: Boolean, finishing: Boolean, decided: Boolean): Keep = when {
        !hasTab -> Keep.NONE
        !finishing -> Keep.FOR_RETURN
        !decided -> Keep.FOR_CLOSE
        else -> Keep.NONE
    }

    /** onDestroy: the last chance while finishing (before the tabs' sessions close). */
    fun onDestroy(hasTab: Boolean, finishing: Boolean, decided: Boolean): Keep =
        if (hasTab && finishing && !decided) Keep.FOR_CLOSE else Keep.NONE

    /** Whether a FOR_CLOSE keep may drop dirty tabs: never — only an explicit Discard answer drops them (DiscardRules). */
    fun dropDirtyOnDefault(): Boolean = false

    /** The set kept by a close (order kept): [dropDirty] only from a Discard answer. */
    fun <T> keptOnClose(tabs: List<T>, dropDirty: Boolean, dirty: (T) -> Boolean): List<T> = DiscardRules.kept(tabs, dropDirty, dirty)
}

package com.lulabs.consolu.ui.workspace

/**
 * Consolu 1.2.26 C61-B (fix89 item 1: disconnecting should take one tap, not a trip through a menu): a one-tap Disconnect (power icon) in the workspace top bar for the session on screen. It runs the same
 * closeSession(s, confirm = true) as the ⋮ menu's Disconnect row (which stays), so the "Disconnect from %s?" confirm and its
 * rules are unchanged; the confirm now counts the files with unsaved changes. Pure Kotlin (no android imports;
 * JVM-tested by tools/fix89_test.sh and tools/fix90_test.sh).
 * 1.2.27 C62-B (fix90 item 1b/1c): the unsaved line's names come from ui/edit/UnsavedNames (one formatter with the editor's
 * 「Discard changes?」); the 1.2.26 names()/labels() here (「· ….」 with 3+ files) are gone.
 */
object DisconnectRules {
    /** The bar button shows only while there is a session on screen and it is live (connecting, connected, reconnecting). */
    fun buttonVisible(hasSession: Boolean, live: Boolean): Boolean = hasSession && live

    /** The confirm shows when asked for, the session is live, and either a file is unsaved or the confirm setting is on. */
    fun mustAsk(confirm: Boolean, live: Boolean, unsavedFiles: Int, confirmOnExit: Boolean): Boolean =
        confirm && live && (unsavedFiles > 0 || confirmOnExit)

    /** The confirm body: the base text, then (unsaved > 0) a blank line and the unsaved line. */
    fun body(base: String, unsavedFiles: Int, unsavedLine: (Int) -> String): String =
        if (unsavedFiles > 0) base + "\n\n" + unsavedLine(unsavedFiles) else base

    /**
     * 1.2.27 C62-B (fix90 item 1a): what the workspace does once a session is closed. Some left → it stays (snack
     * "Session closed"). None left → the whole workspace of the task closes and Hosts shows — every screen of it, not
     * only the terminal: in 1.2.26 a Files screen still below it then showed 「The session to … ended」 (test phone, confirm
     * setting off). The same either way the close came (asked or not).
     */
    enum class After { STAY, LEAVE_TO_HOSTS }

    fun afterClose(sessionsLeft: Int): After = if (sessionsLeft > 0) After.STAY else After.LEAVE_TO_HOSTS
}

package com.lulabs.consolu.ui.edit

/**
 * Consolu 1.2.27 C62-B (fix90 item 2, phone report 1.2.26 open item 6): which tabs a closing editor keeps in its
 * host's tab set (TabSetStore — offered again by that host's next editor, and kept for a relaunch after Android ends the
 * process). In 1.2.26 Back to Hosts' Discard (WorkspaceNav.afterEditorCheck) and the editor's own Discard kept the set
 * BEFORE discarding, so the tabs whose changes the user had just discarded came back after the notifications-off
 * relaunch (two a.conf tabs, drafts discarded at 05:14). A tab the user discarded is left out; a clean tab, and any tab
 * when nothing was discarded (Back with no changes, onStop's keep, a closed last session), stays. Pure Kotlin
 * (JVM-tested by tools/fix90_test.sh).
 */
object DiscardRules {
    /** Whether a tab goes into the kept tab set: not when its unsaved changes were just discarded. */
    fun keepTab(dirty: Boolean, discarded: Boolean): Boolean = !(dirty && discarded)

    /** The kept subset of [tabs] (order kept). */
    fun <T> kept(tabs: List<T>, discarded: Boolean, dirty: (T) -> Boolean): List<T> = tabs.filter { keepTab(dirty(it), discarded) }
}

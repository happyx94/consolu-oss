package com.lulabs.consolu.ui.edit

/*
 * Consolu 0.5 (lane tabs05, NEXT_0.5 D-2): which parts of the find bar's flag controls show — pure Kotlin (no android.*),
 * JVM-tested by tools/tabs05_test.sh, applied by EditorFind.
 *   room = the screen has room for the toggle row (EditorSpace: false while a short screen has the keyboard up);
 *   forced = the user opened the row anyway with "Aa▾".
 * The flags (Aa · .* · ab) must stay reachable in every state: the row shows, or "Aa▾" does.
 */
internal object FindFlags {
    class Shown(val row: Boolean, val opener: Boolean, val searchIcon: Boolean) {
        val reachable: Boolean get() = row || opener
        override fun toString() = "row=$row opener=$opener icon=$searchIcon"
    }

    fun shown(room: Boolean, forced: Boolean): Shown = Shown(row = room || forced, opener = !room, searchIcon = room)

    /** Room came back → the plain row, no forced state left over for the next time it runs short. */
    fun forcedAfterRoom(room: Boolean, forced: Boolean): Boolean = if (room) false else forced

    /** "Aa▾" tapped: toggles the forced state (only meaningful while there is no room). */
    fun forcedAfterTap(room: Boolean, forced: Boolean): Boolean = if (room) false else !forced
}

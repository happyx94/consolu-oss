package com.lulabs.consolu.core.edit

import com.lulabs.consolu.core.sftp.EntryType
import com.lulabs.consolu.core.sftp.RemoteEntry

/**
 * Consolu 1.2.16 fix75 (C49-B): "changed on the server since you opened it", noticed when the editor comes back (screen
 * re-shown after another app / the terminal, or the tab shown again) instead of only at save time. Pure Kotlin.
 *
 *  - One cheap lstat of the opened file ([SaveEngine.peek]) per return, never a read: size + mtime (+ type) against the
 *    stat taken at open ([Opened.entry]). [Gate] keeps it to one in flight per tab and at most one per [MIN_GAP_MS].
 *  - The banner only informs: Keep mine (no more asking until the server changes again — [Stamp]), Compare (the save
 *    conflict's diff), Reload (a confirm first when there are unsaved edits). Nothing is ever written or overwritten
 *    here; Save still re-checks by sha-256 and shows its own conflict sheet.
 *  - Same size and second-granularity mtime = SAME (SFTP v3 times are whole seconds): an edit in the same second with the
 *    same length is left to the save check.
 */
object ServerDrift {
    enum class Kind { SAME, CHANGED, REMOVED, NOT_A_FILE }

    /** A server state the banner was about; Keep mine remembers it so the same state isn't raised again. */
    data class Stamp(val kind: Kind, val size: Long, val mtimeSec: Long)

    /** At most one stat per tab per this long (screen flips / quick tab switches don't stat again). */
    const val MIN_GAP_MS = 15_000L

    /** [opened] = the stat at open (or after the last save / reload); [now] = lstat of the real path now, null = gone. */
    fun kind(opened: RemoteEntry, now: RemoteEntry?): Kind = when {
        now == null -> Kind.REMOVED
        now.type != EntryType.FILE -> Kind.NOT_A_FILE
        now.size != opened.size || now.mtimeSec != opened.mtimeSec -> Kind.CHANGED
        else -> Kind.SAME
    }

    /**
     * 1.2.17 fix78d (rev-vc63 NIT-6): the baseline time after a save whose VERIFY stat failed — the server's real time is
     * unknown, so size + time can't tell "changed" from "just saved". (SFTP times are unsigned: no real file has it.)
     */
    const val UNKNOWN_MTIME = -1L

    fun baselineUnknown(opened: RemoteEntry): Boolean = opened.mtimeSec == UNKNOWN_MTIME

    /**
     * Settle by the bytes (one capped read + sha-256) instead of size + time: only for an unknown baseline and a file now
     * of the baseline's size. rev-vc64 NIT-1: a different size can't hash the same, so it's CHANGED from the lstat alone —
     * e.g. after Keep mine on a real change (the baseline stays unknown) each return no longer re-reads the whole file.
     */
    fun needsBytes(opened: RemoteEntry, now: RemoteEntry?): Boolean =
        baselineUnknown(opened) && now != null && now.type == EntryType.FILE && now.size == opened.size

    /**
     * After [needsBytes]: the server's bytes hash to the baseline's sha ([sameBytes]) → re-baseline silently (SAME, the
     * baseline takes [now]'s stat); anything else (different bytes, unreadable, too big) → [kind] as usual (CHANGED).
     */
    fun settle(opened: RemoteEntry, now: RemoteEntry?, sameBytes: Boolean): Kind =
        if (needsBytes(opened, now) && sameBytes) Kind.SAME else kind(opened, now)

    fun stamp(kind: Kind, now: RemoteEntry?): Stamp = Stamp(kind, now?.size ?: -1L, now?.mtimeSec ?: -1L)

    /** Raise the banner? Not for SAME, and not again for the state the user already answered with Keep mine. */
    fun show(stamp: Stamp, dismissed: Stamp?): Boolean = stamp.kind != Kind.SAME && stamp != dismissed

    /**
     * Is a check worth one stat now? Only for an opened, editable text file on a live connection, with nothing in the way
     * (opening, a sheet/page up — e.g. Review & save, which re-checks itself).
     */
    fun eligible(opened: Boolean, editable: Boolean, live: Boolean, busy: Boolean): Boolean = opened && editable && live && !busy

    /** Which actions the banner offers for [kind] (Reload and Compare need a file to read). */
    fun actions(kind: Kind): List<Action> = when (kind) {
        Kind.CHANGED -> listOf(Action.KEEP, Action.COMPARE, Action.RELOAD)
        Kind.REMOVED, Kind.NOT_A_FILE -> listOf(Action.KEEP)
        Kind.SAME -> emptyList()
    }

    enum class Action { KEEP, COMPARE, RELOAD }

    /** Reload discards unsaved text: confirm first when the tab is dirty. */
    fun reloadNeedsConfirm(dirty: Boolean): Boolean = dirty

    /**
     * 1.2.24 C59-B (fix87 item 4, test phone 1.2.23 observation 4): in Read-only (viewing, not editing) nothing re-checked while
     * the screen just stayed up — 6 server edits gave no banner and the text went stale. Now, while the screen is started
     * and the tab is viewed (not edited), the drift check runs every [POLL_MS] (one lstat; the [Gate] still applies).
     * Not while a banner for it is already up. Editing keeps the return / tab-shown checks of 1.2.16.
     */
    const val POLL_MS = 30_000L

    fun pollWanted(started: Boolean, opened: Boolean, editing: Boolean, driftShown: Boolean): Boolean =
        started && opened && !editing && !driftShown

    /**
     * Item 4: the drift banner in Read-only with no unsaved text — Reload goes first and needs no confirm (nothing local to
     * lose); while editing (or dirty) the 1.2.16 order and the confirm stay.
     */
    fun reloadFirst(editing: Boolean, dirty: Boolean): Boolean = !editing && !dirty

    /**
     * 1.2.25 C60-B (fix88 item 5, phone report 1.2.24 observation): the Files quick viewer (View, read-only) went stale
     * with no banner. It now takes the same check as the editor's read-only tab: one stat of the path at open, then one
     * every [POLL_MS] while it is on screen (not while a banner is up), [kind] / [stamp] / [show] as above. Its banner offers
     * Reload (read the file again) and Not now (no more asking until the server changes again — [Stamp]); a removed or
     * not-a-file path offers only Not now. Nothing is written. [viewerPollWanted]: open, shown, idle, no banner.
     */
    enum class ViewerAction { RELOAD, NOT_NOW }

    fun viewerActions(kind: Kind): List<ViewerAction> = when (kind) {
        Kind.CHANGED -> listOf(ViewerAction.NOT_NOW, ViewerAction.RELOAD)
        Kind.REMOVED, Kind.NOT_A_FILE -> listOf(ViewerAction.NOT_NOW)
        Kind.SAME -> emptyList()
    }

    fun viewerPollWanted(open: Boolean, shown: Boolean, loaded: Boolean, busy: Boolean, bannerUp: Boolean): Boolean =
        open && shown && loaded && !busy && !bannerUp

    /**
     * 1.2.25 C60-B (fix88 item 9, phone report 1.2.24 observation): the editor's drift banner in Read-only with nothing
     * unsaved ([reloadFirst]) says Not now instead of Keep mine — there is no "mine" to keep there. Editing / dirty keep
     * Keep mine.
     */
    fun keepLabelIsNotNow(editing: Boolean, dirty: Boolean): Boolean = reloadFirst(editing, dirty)

    /** One stat in flight per tab; at most one per [minGapMs] per tab. Main-thread only. */
    class Gate(private val minGapMs: Long = MIN_GAP_MS) {
        private val last = HashMap<Int, Long>()
        private val busy = HashSet<Int>()

        fun begin(tab: Int, nowMs: Long): Boolean {
            if (tab in busy) return false
            val l = last[tab]
            if (l != null && nowMs - l < minGapMs) return false
            busy.add(tab); last[tab] = nowMs
            return true
        }

        fun end(tab: Int) { busy.remove(tab) }

        /** The tab closed. */
        fun forget(tab: Int) { busy.remove(tab); last.remove(tab) }
    }
}

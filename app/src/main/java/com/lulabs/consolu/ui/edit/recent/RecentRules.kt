package com.lulabs.consolu.ui.edit.recent

import com.lulabs.consolu.core.edit.RecentFiles

/**
 * Consolu 0.3 (lane nav03): the Recent sheet's small rules, pure Kotlin (no android.*) so the JVM tests
 * (tools/nav03_test.sh, test/jvm/nav03; tools/fix17r_test.sh) run them with core/edit's RecentFiles.
 * - RC14-E03 "Just now": an entry opened less than a minute ago (or "in the future", after the clock moved back) reads
 *   "Just now" / 「剛剛」 instead of DateUtils' "0 minutes ago".
 * - RC14-E03 Undo: a removed entry comes back with its own time; RecentFiles sorts by time, so it lands where it was.
 *   fix20-host (RC18-E05): and with its own root mode.
 * - fix20-host (RC18-E05): a pick reopens in the mode the entry was opened in ([openAsRoot]); a login-user open that the
 *   server refused with "permission denied" offers "Open as root" when this connection's `sudo -n` works ([offerRoot]).
 * - 1.0 fix46b (O43c-2): entries of hosts that no longer exist are dropped on load ([orphans] / [prune]).
 */
object RecentRules {
    const val JUST_NOW_MS = 60_000L

    fun isJustNow(atMillis: Long, nowMillis: Long): Boolean = nowMillis - atMillis < JUST_NOW_MS

    fun restore(r: RecentFiles, hostId: String, path: String, atMillis: Long) = r.add(hostId, path, atMillis)

    /** fix20-host: Undo with the entry's own root mode. */
    fun restore(r: RecentFiles, hostId: String, path: String, atMillis: Long, asRoot: Boolean) = r.add(hostId, path, atMillis, asRoot)

    /**
     * 1.2.37 C72-B (dev-emu-vc42 N-2: after a tab-set restore every Recent entry read 「10 minutes ago」 in the order the
     * restored tabs finished opening, not the user's open order): a file opened at [nowMillis]. A user's open moves it to the
     * top (as before). A restored tab's open ([keepTime]) keeps a listed file's own time and only updates its root mode; a
     * file not listed (cleared, or pushed out) is added with [nowMillis].
     */
    fun noteOpen(r: RecentFiles, hostId: String, path: String, nowMillis: Long, asRoot: Boolean, keepTime: Boolean) {
        val had = if (keepTime) r.entries(hostId).firstOrNull { it.path == path } else null
        r.add(hostId, path, had?.atMillis ?: nowMillis, asRoot)
    }

    /**
     * 1.2.38 C73-B (fix100 item 5, rev-vc84 SHOULD-3): the user opened a file that already has a tab (Files › Edit, Recent,
     * a terminal link): the editor only switches to that tab, so before this nothing touched Recent and the file kept its
     * old place. Now a user's open of an [opened] tab moves the file to the top at [nowMillis] with the tab's own root mode
     * ([asRoot]). A tab still opening adds nothing here: its own open ([noteOpen]) stamps it when it lands. Returns
     * whether Recent changed.
     */
    fun noteSwitch(r: RecentFiles, hostId: String, path: String, nowMillis: Long, opened: Boolean, asRoot: Boolean): Boolean {
        if (!opened) return false
        r.add(hostId, path, nowMillis, asRoot)
        return true
    }

    /**
     * 1.2.44 C79-B (phone report 1.2.43 R5): the user opened a file whose tab is there but still opening — a tab-set or
     * process-death restore that hasn't landed yet ([restored]). Its own open, when it lands, is now the USER's: it stamps
     * Recent "now" ([noteOpen] with keepTime false) instead of keeping the file's old time. An [opened] tab was stamped by
     * [noteSwitch] already; its flag stays as it is. Returns the tab's new `restored` flag.
     */
    fun restoredAfterUserOpen(restored: Boolean, opened: Boolean): Boolean = if (opened) restored else false

    /**
     * 1.2.45 C80-B (phone report 1.2.44 F2): the `restored` flag of an editor's launched tab. A process-death restore
     * ([processRestore]) and the Editor tab's kept tab set ([tabSetRestore], EditorLauncher.EXTRA_RESTORE) are not the user's
     * open: the file keeps its Recent time when it lands ([noteOpen] keepTime). Every other launch (Files → Edit, a Recent
     * pick, Find / workspace, Open as root) is the user's open and stamps Recent "now".
     */
    fun launchRestored(processRestore: Boolean, tabSetRestore: Boolean): Boolean = processRestore || tabSetRestore

    /**
     * fix20-host (RC18-E05): the root mode a Recent pick opens in. A root entry opens as root (it was opened through the
     * root channel: a root-only file reads only that way). A login-user entry opens as the login user (UX N11: the D-11
     * probe upgrades to root at Edit when the file needs it), whatever mode the screen it is picked from is in.
     */
    fun openAsRoot(entryRoot: Boolean): Boolean = entryRoot

    /**
     * fix20-host (RC18-E05): offer "Open as root" on a failed open? Only for an open as the login user ([viaRoot] false)
     * that failed with permission denied, on a connection whose `sudo -n` probe said yes ([rootProbe] true; null = not
     * asked yet / unknown, false = no root here: no offer).
     */
    fun offerRoot(viaRoot: Boolean, permissionDenied: Boolean, rootProbe: Boolean?): Boolean =
        !viaRoot && permissionDenied && rootProbe == true

    /**
     * fix20-host (RC19-P04): the tallest the Recent list may be (px) so the sheet's footer (Undo row + "Clear the list")
     * always stays on screen. The list scrolls inside its own box, so the panel never reaches the Sheet's cap
     * ([stageH] − [topInset] − [capMargin], ui/kit Sheet.onMeasure) — the capped branch that lost the footer on the
     * re-measure after a removal. [chrome] = handle + header + margins +
     * the panel's bottom padding (nav bar / keyboard); [footerReserve] = Undo row (always reserved, shown or not) +
     * Clear. Never below [minPx] (a very short window still shows a row or so), never negative.
     */
    fun listMaxPx(stageH: Int, topInset: Int, capMargin: Int, chrome: Int, footerReserve: Int, minPx: Int): Int {
        val cap = stageH - topInset - capMargin
        return maxOf(minPx, cap - chrome - footerReserve, 0)
    }

    /** = service HostGoneGuard.QUICK_PREFIX (not imported: this file stays pure). A quick connect's host is never saved. */
    const val QUICK_PREFIX = "quick-"

    /** 1.2.19 C53-B (rev-vc65b NIT-2): = FilesPrefsRules.maySweep (kept identical; fix81 compares them). */
    fun mayPrune(known: Set<String>?, setAside: Boolean, cleanRead: Boolean): Boolean =
        known != null && known.isNotEmpty() && !setAside && cleanRead

    /**
     * 1.0 fix46b (O43c-2): the hosts in [hostIds] (RecentFiles.hosts()) whose Recent files belong to no host any more — not
     * in [known] (the saved hosts' ids), not a quick connect's own host ([QUICK_PREFIX], never in the store) and not held
     * by a delete's open Undo window ([held] = HostGoneGuard.isHeld: Undo must bring its Recent files back too).
     */
    fun orphans(hostIds: Set<String>, known: Set<String>, held: (String) -> Boolean): Set<String> =
        hostIds.filterTo(LinkedHashSet()) { it !in known && !it.startsWith(QUICK_PREFIX) && !held(it) }

    /**
     * 1.0 fix46b (O43c-2): drops [orphans] from [r] (so a deleted host's paths don't stay in storage, hidden; existing
     * orphans on phones go on the first load after the update). [known] null = the host list couldn't be read reliably
     * (a damaged or newer hosts file): nothing is dropped. True when something was dropped (the caller saves).
     * 1.2.19 C53-B (rev-vc65b NIT-2): nor while the host list is empty, a `hosts.json.corrupt-*` copy exists ([setAside]:
     * the next process after a damaged file was set aside sees no file → an empty list, and every saved host's Recent
     * files would go) or the hosts file wasn't a clean read ([cleanRead]) — the same rule as FilesPrefsRules.maySweep,
     * repeated here (not imported) because this file stays pure for the nav03 / fix17r / fix46 tests. Pinned by fix81.
     */
    fun prune(r: RecentFiles, known: Set<String>?, held: (String) -> Boolean): Boolean =
        prune(r, known, false, true, held)

    /** C53-B: the full form ([held] last so a trailing lambda still binds to it). */
    fun prune(r: RecentFiles, known: Set<String>?, setAside: Boolean, cleanRead: Boolean, held: (String) -> Boolean): Boolean {
        if (!mayPrune(known, setAside, cleanRead)) return false
        known ?: return false
        val gone = orphans(r.hosts(), known, held)
        for (id in gone) r.clear(id)
        return gone.isNotEmpty()
    }
}

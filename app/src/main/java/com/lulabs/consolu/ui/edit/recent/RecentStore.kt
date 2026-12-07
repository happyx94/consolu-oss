package com.lulabs.consolu.ui.edit.recent

import android.content.Context
import android.content.SharedPreferences
import com.lulabs.consolu.core.edit.RecentFiles
import com.lulabs.consolu.service.HostGoneGuard

/**
 * Consolu 0.3 "Edit" (lane editor-save): recently edited files, per host, newest first, at most 20 per host (core/edit
 * [RecentFiles] does the list rules + encode/decode). Kept in the editor's own prefs file ("consolu_edit", key
 * "recent.v1"); only host ids, paths, times and (fix20-host, RC18-E05) the root mode, never file content. editor-host
 * calls [add] on every successful open. A damaged value reads as an empty list (and is replaced on the next add).
 * The key stays "recent.v1": the value's own header says v1 or v2 (RecentFiles reads both).
 * 1.0 fix46b (O43c-2): a host delete's commit (ui/hosts HostUndo.finalize, after the Undo window) clears that host's
 * entries; every load also drops the entries of hosts that no longer exist ([RecentRules.prune]). Encrypted backups
 * (data/BackupIo) never carry this list.
 */
class RecentStore(ctx: Context) {
    private val app: Context = ctx.applicationContext
    private val sp: SharedPreferences = app.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun add(hostId: String, path: String) = add(hostId, path, false)

    /** fix20-host (RC18-E05): [asRoot] = opened through the root channel; Recent reopens it that way. */
    fun add(hostId: String, path: String, asRoot: Boolean) = add(hostId, path, asRoot, false)

    /**
     * 1.2.37 C72-B (dev-emu-vc42 N-2): [keepTime] = a restored tab's open (tab set / process death), not the user's: a
     * listed file keeps its own time (so Recent stays in the user's open order), only its root mode follows
     * ([RecentRules.noteOpen]).
     */
    fun add(hostId: String, path: String, asRoot: Boolean, keepTime: Boolean) = synchronized(LOCK) {
        val r = load()
        RecentRules.noteOpen(r, hostId, path, System.currentTimeMillis(), asRoot, keepTime)
        save(r)
    }

    /** 1.2.38 C73-B (fix100 item 5): a user's open of a file whose tab is already there ([RecentRules.noteSwitch]). */
    fun touch(hostId: String, path: String, opened: Boolean, asRoot: Boolean) = synchronized(LOCK) {
        val r = load()
        if (RecentRules.noteSwitch(r, hostId, path, System.currentTimeMillis(), opened, asRoot)) save(r)
    }

    /**
     * nav03 (RC14-E03): Undo of a removal — the entry comes back with its own opened-at time, so in its old place
     * (RecentFiles keeps the list sorted by time; [RecentRules.restore]), not on top with a fresh one; fix20-host: and
     * with its own root mode.
     */
    fun restore(hostId: String, path: String, atMillis: Long, asRoot: Boolean = false) = synchronized(LOCK) {
        val r = load()
        RecentRules.restore(r, hostId, path, atMillis, asRoot)
        save(r)
    }

    /** (path, opened-at epoch ms), newest first. */
    fun list(hostId: String): List<Pair<String, Long>> = synchronized(LOCK) { load().list(hostId) }

    /** fix20-host: the entries with their root mode, newest first. */
    fun entries(hostId: String): List<RecentFiles.Entry> = synchronized(LOCK) { load().entries(hostId) }

    /** fix20-host: [path] was last opened as root on [hostId]. */
    fun isRoot(hostId: String, path: String): Boolean = synchronized(LOCK) { load().isRoot(hostId, path) }

    fun remove(hostId: String, path: String) = synchronized(LOCK) {
        val r = load()
        r.remove(hostId, path)
        save(r)
    }

    /** Removes every recent file of [hostId] (Recent sheet "Clear the list"). */
    fun clear(hostId: String) = synchronized(LOCK) {
        val r = load()
        r.clear(hostId)
        save(r)
    }

    private fun load(): RecentFiles {
        val s = sp.getString(KEY, null) ?: return RecentFiles()
        val r = try { RecentFiles.decode(s) } catch (_: Throwable) { return RecentFiles() }
        // 1.0 fix46b (O43c-2): a deleted host's entries are dropped here too (orphans left by older versions, a process that
        // died in a delete's Undo window, an import's Undo); quick connects and hosts still in an Undo window are kept.
        // 1.2.19 C53-B (rev-vc65b NIT-2): never after a damaged hosts file was set aside / an empty or unclean read.
        val (setAside, cleanRead) = hostsReadState(app)
        if (RecentRules.prune(r, knownHostIds(app), setAside, cleanRead, HostGoneGuard::isHeld)) save(r)
        return r
    }

    private fun save(r: RecentFiles) { sp.edit().putString(KEY, r.encode()).apply() }

    companion object {
        const val FILE = "consolu_edit"
        private const val KEY = "recent.v1"
        private val LOCK = Any()

        /**
         * 1.0 fix46b (O43c-2): the saved hosts' ids, or null when the hosts file couldn't be read reliably (damaged and set
         * aside, or written by a newer version — its list then reads empty and must not prune anything).
         */
        fun knownHostIds(ctx: Context): Set<String>? = try {
            val hs = com.lulabs.consolu.ui.port.Backend.stores(ctx).hosts
            val all = hs.all()
            if (hs.lastLoadProblem != null || hs.readOnlyReason != null) null else all.mapTo(HashSet()) { it.id }
        } catch (_: Throwable) { null }

        /**
         * 1.2.19 C53-B (rev-vc65b NIT-2): (a `hosts.json.corrupt-*` copy exists, the hosts file was a clean read) — the
         * same two facts FilesHub.sweepOrphans passes to FilesPrefsRules.orphanIds. Unknown = (true, false): prune nothing.
         */
        fun hostsReadState(ctx: Context): Pair<Boolean, Boolean> = try {
            val hs = com.lulabs.consolu.ui.port.Backend.stores(ctx).hosts
            val f = hs.file
            val setAside = com.lulabs.consolu.ui.files.FilesPrefsRules.hasSetAside(f.parentFile?.list()?.toList() ?: emptyList(), f.name)
            setAside to (hs.lastLoadProblem == null && hs.readOnlyReason == null && f.isFile)
        } catch (_: Throwable) { true to false }
    }
}

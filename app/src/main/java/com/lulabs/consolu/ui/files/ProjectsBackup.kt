package com.lulabs.consolu.ui.files

import android.content.Context
import com.lulabs.consolu.data.AppStores
import com.lulabs.consolu.data.BackupProject
import com.lulabs.consolu.data.BackupProjects
import com.lulabs.consolu.data.ProjectsPort
import com.lulabs.consolu.ui.files.model.FsPath
import com.lulabs.consolu.ui.files.model.HostPrefs

/*
 * Consolu 0.5 "Workspace" (lane backup05, WORKSPACE_CONTRACT W-11): Files' pinned project folders + their labels in the
 * encrypted backup. This is the app's [ProjectsPort] for data/BackupIo (pure JVM; wired in data/AppStores.kt `BackupIo(stores)`).
 * It reads and writes the same per-host HostPrefs FilesHub keeps in SharedPreferences, and only through HostPrefs itself
 * (decode / togglePin / withLabel / encode), so the Files rules (FsPath.normalize, ProjectLabel, HostPrefs.MAX_PINS) have the
 * last word and a host without labels still encodes byte-identically to 0.4. Saves go through Projects.save, so the Glance
 * Projects card (Projects.observe) hears about a restore. Only pins + labels move: sort, hidden files, grid and the last
 * folder stay as they are on this phone. Paths and labels are never logged. Any thread (BackupIo runs off the main thread).
 */
object ProjectsBackup : ProjectsPort {
    @Volatile private var app: Context? = null

    /** Binds the application context (AppStores.get does it once per process) and returns the port. */
    fun bind(ctx: Context): ProjectsBackup {
        app = ctx.applicationContext
        return this
    }

    private fun ctx(): Context = app ?: throw IllegalStateException("ProjectsBackup isn't bound")

    /** Every saved host's pins, pin order (the ★ chip order); hosts without pins are left out. */
    override fun all(): Map<String, List<BackupProject>> {
        val c = ctx()
        val out = LinkedHashMap<String, List<BackupProject>>()
        for (h in AppStores.get(c).hosts.all()) {
            val list = FilesHub.prefs(c, h.id).projects()
            if (list.isNotEmpty()) out[h.id] = list.map { BackupProject(it.path, it.label) }
        }
        return out
    }

    /** See [ProjectsPort.restore]: replace = exactly [list]; merge = [BackupProjects.merge] (local pins + labels first). */
    override fun restore(hostId: String, list: List<BackupProject>, replace: Boolean) {
        val c = ctx()
        val old = FilesHub.prefs(c, hostId)
        val incoming = BackupProjects.sanitize(list, HostPrefs.MAX_PINS)
        val target = if (replace) incoming
        else BackupProjects.merge(old.projects().map { BackupProject(it.path, it.label) }, incoming, HostPrefs.MAX_PINS)
        val next = withProjects(old, target)
        if (next.pinned == old.pinned && next.labels == old.labels) return // nothing to save, nobody to tell
        Projects.save(c, hostId, old, next)
    }

    /**
     * [p] with exactly [list] as its pins (in order) and labels, built with HostPrefs' own togglePin / withLabel (so a path
     * is normalized and a label ProjectLabel-checked once more); every other per-host pref is kept.
     */
    internal fun withProjects(p: HostPrefs, list: List<BackupProject>): HostPrefs {
        var n = p.copy(pinned = emptyList(), labels = emptyMap())
        for (e in list) {
            if (n.pinned.size >= HostPrefs.MAX_PINS) break
            if (n.isPinned(FsPath.normalize(e.path))) continue // togglePin would UNpin a repeat
            n = n.togglePin(e.path).withLabel(e.path, e.label)
        }
        return n
    }
}

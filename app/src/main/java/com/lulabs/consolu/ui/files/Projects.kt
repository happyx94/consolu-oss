package com.lulabs.consolu.ui.files

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.lulabs.consolu.ui.files.model.FsPath
import com.lulabs.consolu.ui.files.model.HostPrefs
import com.lulabs.consolu.ui.files.model.Project
import com.lulabs.consolu.ui.files.model.RepoHints

/*
 * Consolu 0.5 "Workspace" (lane files05, WORKSPACE_CONTRACT W-11): the read API other lanes use for pinned project folders
 * (lane glance05's Projects card). Projects = Files' per-host pins (HostPrefs.pinned, ≤ HostPrefs.MAX_PINS, pin order =
 * the ★ chip order) with their optional labels. Files owns the writes (pin / unpin / label in FilesActivity).
 */
object Projects {
    /**
     * The pinned project folders of [hostId], oldest pin first (the ★ chip order). Main-thread-safe: the same
     * SharedPreferences read FilesActivity already does on the main thread (FilesHub.prefs); no server call, no other I/O.
     */
    fun forHost(ctx: Context, hostId: String): List<Project> = FilesHub.prefs(ctx, hostId).projects()

    /**
     * Glance's git probe result for a project folder (GitProbe.Repo → true, GitProbe.NotARepo → false; leave other
     * outcomes unreported). Files then shows "Git status" in that folder's ⋮ (and in folders below it). Memory only,
     * any thread.
     */
    fun noteRepo(hostId: String, dir: String, isRepo: Boolean) = RepoHints.note(hostId, dir, isRepo)

    /** true / false = known for this host's [dir]; null = nobody has looked yet. Any thread. */
    fun knownRepo(hostId: String, dir: String): Boolean? = RepoHints.known(hostId, dir)

    // ---------------------------------------------------------------------------------------------------- change signal
    private val main = Handler(Looper.getMainLooper())
    private val observers = ArrayList<(hostId: String) -> Unit>()

    /** [cb] (main thread) runs after Files pins, unpins or labels a folder of a host. Returns the unsubscribe call. */
    fun observe(cb: (hostId: String) -> Unit): () -> Unit {
        synchronized(observers) { observers.add(cb) }
        return { synchronized(observers) { observers.remove(cb) } }
    }

    /** Files' write path: saves [p] for [hostId] (FilesHub.savePrefs) and tells observers when the projects changed. */
    internal fun save(ctx: Context, hostId: String, old: HostPrefs, p: HostPrefs) {
        FilesHub.savePrefs(ctx, hostId, p)
        if (old.pinned != p.pinned || old.labels != p.labels) {
            for (gone in old.pinned - p.pinned.toSet()) RepoHints.forget(hostId, gone)
            val list = synchronized(observers) { ArrayList(observers) }
            main.post { for (o in list) o(hostId) }
        }
    }

    /** "Project nginx, /etc/nginx" for TalkBack ([title] = label or folder name as shown on the chip). */
    fun a11y(ctx: Context, title: String, path: String): String =
        ctx.getString(com.lulabs.consolu.R.string.p5f_chip_project_a11y, title,
            com.lulabs.consolu.ui.files.model.Names.visible(FsPath.normalize(path)))
}

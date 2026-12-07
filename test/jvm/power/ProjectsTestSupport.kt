package com.lulabs.consolu.power

import com.lulabs.consolu.data.BackupProject
import com.lulabs.consolu.data.BackupProjects
import com.lulabs.consolu.data.ProjectsPort

/*
 * 0.5 lane backup05 (WORKSPACE_CONTRACT W-11): a JVM stand-in for ui/files/ProjectsBackup (Files' per-host pins + labels in
 * Android SharedPreferences). restore() follows the app port's steps: BackupProjects.sanitize, then replace = exactly the
 * list, merge = BackupProjects.merge (the same pure function the app port calls). all() hands back what it holds as is, so
 * a test can feed BackupIo more than MAX_PINS or unnormalized paths. All paths and labels here are synthetic.
 */
class FakeProjectsPort(initial: Map<String, List<BackupProject>> = emptyMap()) : ProjectsPort {
    class Call(val hostId: String, val list: List<BackupProject>, val replace: Boolean) {
        override fun toString() = "Call($hostId n=${list.size} replace=$replace)"
    }

    val pins = LinkedHashMap<String, List<BackupProject>>(initial)
    val calls = ArrayList<Call>()
    /** restore() throws for these host ids (a SharedPreferences failure stand-in). */
    val failFor = HashSet<String>()

    override fun all(): Map<String, List<BackupProject>> = LinkedHashMap(pins)

    override fun restore(hostId: String, list: List<BackupProject>, replace: Boolean) {
        calls.add(Call(hostId, list, replace))
        if (hostId in failFor) throw IllegalStateException("synthetic prefs failure")
        val incoming = BackupProjects.sanitize(list, BackupProjects.MAX_PINS)
        val next = if (replace) incoming else BackupProjects.merge(pins[hostId].orEmpty(), incoming, BackupProjects.MAX_PINS)
        if (next.isEmpty()) pins.remove(hostId) else pins[hostId] = next
    }

    /** host id → "path|label" strings (label "-" when none), for readable assertions. */
    fun dump(hostId: String): List<String> = pins[hostId].orEmpty().map(::show)

    companion object {
        fun show(p: BackupProject) = p.path + "|" + (p.label ?: "-")
        fun pr(path: String, label: String? = null) = BackupProject(path, label)
    }
}

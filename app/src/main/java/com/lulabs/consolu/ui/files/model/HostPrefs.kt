package com.lulabs.consolu.ui.files.model

/*
 * Consolu 0.2 Files (lane files-ui): the Docker quick chip, the root probe and the per-host prefs. Pure Kotlin.
 */
object DockerPick {
    const val VOLUMES = "/var/lib/docker/volumes"

    /**
     * Cheap exec that lists compose projects under the login home (depth ≤ 3, ≤ 40 hits, no node_modules/.git, errors
     * dropped). One path per line on stdout. POSIX sh + find only.
     */
    const val COMPOSE_FIND = "find \"\$HOME\" -maxdepth 3 \\( -name node_modules -o -name .git -o -name .cache \\) -prune -o " +
        "-type f \\( -name docker-compose.yml -o -name docker-compose.yaml -o -name compose.yml -o -name compose.yaml \\) " +
        "-print 2>/dev/null | head -n 40"

    sealed class Pick {
        /** /var/lib/docker/volumes is listable: open it. */
        data class Volumes(val path: String) : Pick()
        /** Exactly one compose project: open its folder. */
        data class One(val path: String) : Pick()
        /** Several: show a picker (folders, sorted). */
        data class Many(val paths: List<String>) : Pick()
        /** Nothing found: explain (needs root for volumes, or no compose files in ~). */
        object None : Pick()
    }

    /** Compose file paths (exec stdout) -> their folders, deduplicated, natural-sorted, only absolute paths kept. */
    fun composeDirs(stdout: String): List<String> = stdout.split('\n').map { it.trim() }
        .filter { it.startsWith("/") && !it.contains('\u0000') }
        .map { FsPath.parent(FsPath.normalize(it)) }
        .distinct()
        .sortedWith(Comparator { a, b -> Listing.naturalCompare(a, b) })

    fun pick(volumesListable: Boolean, composeDirs: List<String>): Pick = when {
        volumesListable -> Pick.Volumes(VOLUMES)
        composeDirs.size == 1 -> Pick.One(composeDirs[0])
        composeDirs.size > 1 -> Pick.Many(composeDirs)
        else -> Pick.None
    }
}

object RootProbe {
    /** Non-interactive: never prompts for a password (sudo -n), so a missing NOPASSWD rule just fails fast. */
    const val COMMAND = "sudo -n true 2>/dev/null && echo consolu-root-ok"
    fun ok(exitCode: Int?, stdout: String): Boolean = exitCode == 0 && stdout.contains("consolu-root-ok")
}

/**
 * fix10 S3 + RC9-E02: the quick-chip row. Home, then the pins (his most-used folders, as in mock 04), then the fixed
 * /etc and /var/log chips, then Docker. A fixed chip whose folder is pinned is left out (no "/etc" + "★ /etc").
 */
object QuickChips {
    sealed class Chip {
        object Home : Chip()
        data class Pin(val path: String) : Chip()
        data class Fixed(val path: String) : Chip()
        object Docker : Chip()
    }

    val FIXED = listOf("/etc", "/var/log")

    fun plan(pinned: List<String>): List<Chip> {
        val pins = pinned.map { FsPath.normalize(it) }.distinct()
        return listOf<Chip>(Chip.Home) + pins.map { Chip.Pin(it) } + FIXED.filter { it !in pins }.map { Chip.Fixed(it) } + Chip.Docker
    }
}

/**
 * What Files remembers per host (Host.id): pinned folders, hidden toggle, sort, list/grid, last folder; since 0.5 (files05,
 * W-11) an optional label per pin. Stored as `label=<path>\t<label>` lines (both Esc-encoded) AFTER the `pin=` lines; the
 * 0.4 decoder ignores unknown keys, so a 0.5 file still loads its pins in 0.4, and a 0.4 file loads unchanged here
 * (test/jvm/files/Files05Test.prefsCompat*). A prefs value without labels encodes byte-identically to 0.4.
 */
data class HostPrefs(
    val pinned: List<String> = emptyList(),
    val showHidden: Boolean = false,
    val sort: SortSpec = SortSpec(),
    val grid: Boolean = false,
    val lastPath: String? = null,
    /** files05: pin path (normalized, always one of [pinned]) → label (ProjectLabel-checked, non-empty). */
    val labels: Map<String, String> = emptyMap(),
) {
    fun isPinned(path: String) = path in pinned
    /** Pin / unpin; newest pin last (chip order = pin order), at most [MAX_PINS] (oldest dropped). A label goes with its pin. */
    fun togglePin(path: String): HostPrefs {
        val p = FsPath.normalize(path)
        if (p in pinned) return copy(pinned = pinned - p, labels = labels - p)
        val next = (pinned + p).takeLast(MAX_PINS)
        return copy(pinned = next, labels = labels.filterKeys { it in next })
    }

    /** files05: the label of pin [path], null when none (or not pinned). */
    fun labelOf(path: String): String? = labels[FsPath.normalize(path)]

    /**
     * files05: sets (or with null / blank, removes) the label of pin [path]. Unpinned paths and labels that fail
     * [ProjectLabel.check] leave the prefs unchanged (the dialog shows the error before it gets here).
     */
    fun withLabel(path: String, label: String?): HostPrefs {
        val p = FsPath.normalize(path)
        if (p !in pinned) return this
        return when (val c = ProjectLabel.check(label)) {
            is ProjectLabel.Check.Ok -> {
                val l = c.label
                if (l == null) copy(labels = labels - p) else copy(labels = labels + (p to l))
            }
            else -> this
        }
    }

    /** files05: the pins as projects, pin order (the ★ chip order). */
    fun projects(): List<Project> = pinned.map { Project(it, labels[it]) }

    fun encode(): String {
        val sb = StringBuilder("v1\n")
        sb.append("hidden=").append(if (showHidden) 1 else 0).append('\n')
        sb.append("sort=").append(sort.key.name).append(',').append(if (sort.descending) "desc" else "asc")
            .append(',').append(if (sort.foldersFirst) "ff" else "mixed").append('\n')
        sb.append("grid=").append(if (grid) 1 else 0).append('\n')
        lastPath?.let { sb.append("last=").append(Esc.enc(it)).append('\n') }
        for (p in pinned) sb.append("pin=").append(Esc.enc(p)).append('\n')
        for (p in pinned) labels[p]?.let { l -> sb.append("label=").append(Esc.enc(p)).append('\t').append(Esc.enc(l)).append('\n') }
        return sb.toString()
    }

    companion object {
        const val MAX_PINS = 12

        /** Lenient: unknown keys, bad values and other versions fall back to defaults field by field. */
        fun decode(s: String?): HostPrefs {
            if (s.isNullOrEmpty()) return HostPrefs()
            var hidden = false; var grid = false; var last: String? = null
            var sort = SortSpec()
            val pins = ArrayList<String>()
            val rawLabels = LinkedHashMap<String, String>()
            for (line in s.split('\n')) {
                val i = line.indexOf('=')
                if (i <= 0) continue
                val k = line.substring(0, i); val v = line.substring(i + 1)
                when (k) {
                    "hidden" -> hidden = v == "1"
                    "grid" -> grid = v == "1"
                    "last" -> Esc.dec(v).takeIf { it.startsWith("/") }?.let { last = FsPath.normalize(it) }
                    "pin" -> Esc.dec(v).takeIf { it.startsWith("/") }?.let { val n = FsPath.normalize(it); if (n !in pins) pins.add(n) }
                    "sort" -> {
                        val f = v.split(',')
                        val key = SortKey.values().firstOrNull { it.name == f.getOrNull(0) } ?: SortKey.NAME
                        sort = SortSpec(key, f.getOrNull(1) == "desc", f.getOrNull(2) != "mixed")
                    }
                    // files05: the tab is literal (Esc.enc writes a tab inside a value as "\t" escaped), so split on it.
                    "label" -> {
                        val t = v.indexOf('\t')
                        if (t > 0) {
                            val p = Esc.dec(v.substring(0, t))
                            val l = ProjectLabel.clean(Esc.dec(v.substring(t + 1)))
                            if (p.startsWith("/") && l != null) rawLabels[FsPath.normalize(p)] = l
                        }
                    }
                }
            }
            val kept = pins.takeLast(MAX_PINS)
            return HostPrefs(kept, hidden, sort, grid, last, rawLabels.filterKeys { it in kept })
        }
    }
}

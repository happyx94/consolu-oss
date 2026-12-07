package com.lulabs.consolu.ui.files.model

/*
 * Consolu 0.5 "Workspace" (lane files05, WORKSPACE_CONTRACT W-11): pinned project folders. A project = one of Files'
 * per-host pins (HostPrefs.pinned, ≤ MAX_PINS) plus an optional label. Pure Kotlin, JVM-tested
 * (test/jvm/files/Files05Test.kt). The Android read API other lanes use is ui/files/Projects.kt.
 */

/** One pinned project folder. [path] = normalized absolute remote path; [label] = the user's label, null = none. */
data class Project(val path: String, val label: String?) {
    /** Folder name shown when there is no label: last segment, "~" for the login home, "/" for the root. */
    fun folderName(home: String?): String {
        val t = FsPath.tilde(path, home)
        if (t == "~") return "~"
        if (path == "/") return "/"
        return FsPath.name(path)
    }

    /** What a chip / card shows: the label, else the folder name (hidden characters shown as U+FFFD, Names.visible). */
    fun title(home: String?): String = label ?: Names.visible(folderName(home))
}

/** Label rules (W-11): ≤ 32 characters after trimming, no control or text-direction characters, empty = no label. */
object ProjectLabel {
    const val MAX = 32

    sealed class Check {
        /** Fine; [label] = the trimmed text, null when it was empty (= remove the label). */
        data class Ok(val label: String?) : Check()
        /** More than [MAX] characters (code points) after trimming; [count] = how many. */
        data class TooLong(val count: Int) : Check()
        /** Holds a C0/C1 control, DEL, a bidi embedding / override / isolate / mark, zero-width space, word joiner, BOM or
         *  line / paragraph separator (Names.isHiddenChar — the set Files already refuses to show raw), or a lone surrogate. */
        object Hidden : Check()
    }

    /** Characters are counted as code points (one emoji or one 中 = 1), after trimming whitespace at both ends. */
    fun check(raw: String?): Check {
        val t = (raw ?: "").trim()
        if (t.isEmpty()) return Check.Ok(null)
        var i = 0
        var n = 0
        while (i < t.length) {
            val c = t[i]
            if (Character.isHighSurrogate(c) && (i + 1 >= t.length || !Character.isLowSurrogate(t[i + 1]))) return Check.Hidden
            if (Character.isLowSurrogate(c)) return Check.Hidden
            val cp = t.codePointAt(i)
            if (Names.isHiddenChar(cp)) return Check.Hidden
            n++
            i += Character.charCount(cp)
        }
        return if (n > MAX) Check.TooLong(n) else Check.Ok(t)
    }

    /** A stored label, re-checked on read (a hand-edited or damaged prefs file can't put a bidi override on a chip). */
    fun clean(raw: String?): String? = (check(raw) as? Check.Ok)?.label

    /** Code points in [s] after trimming (the dialog's live count). */
    fun length(s: String?): Int { val t = (s ?: "").trim(); return t.codePointCount(0, t.length) }

    /**
     * Chip texts for [projects] (same order): [Project.title]; two unlabelled projects with the same folder name (nginx in
     * /etc and in /srv) show their ~-path instead, so the chips stay tellable apart. Labels are the user's words and
     * are kept as typed, even when two match.
     */
    fun chipTexts(projects: List<Project>, home: String?): List<String> {
        val names = projects.map { if (it.label == null) it.folderName(home) else null }
        val dup = names.filterNotNull().groupingBy { it }.eachCount().filterValues { it > 1 }.keys
        return projects.mapIndexed { i, p ->
            val n = names[i]
            val l = p.label
            when {
                l != null -> l
                n != null && n in dup -> Names.visible(FsPath.tilde(p.path, home))
                else -> p.title(home)
            }
        }
    }
}

/**
 * In-memory "is this pinned folder a git repo?" answers per host (never on disk: a server's repos change, W-13).
 * Fed by Files (a pinned folder's finished listing showed `.git`) and by the Glance Projects card's git probe
 * (Projects.noteRepo). Read by WsEntryRules.showGitStatus. Thread-safe; bounded.
 */
object RepoHints {
    const val MAX_ENTRIES = 512
    private val map = LinkedHashMap<String, Boolean>(64, 0.75f, true)

    private fun key(hostId: String, dir: String) = hostId + "\u0000" + FsPath.normalize(dir)

    @Synchronized fun note(hostId: String, dir: String, isRepo: Boolean) {
        map[key(hostId, dir)] = isRepo
        while (map.size > MAX_ENTRIES) map.remove(map.keys.first())
    }

    /** true / false when known for this host, null when nobody has looked. */
    @Synchronized fun known(hostId: String, dir: String): Boolean? = map[key(hostId, dir)]

    @Synchronized fun forget(hostId: String, dir: String) { map.remove(key(hostId, dir)) }

    @Synchronized fun clear() = map.clear()

    @Synchronized fun size(): Int = map.size
}

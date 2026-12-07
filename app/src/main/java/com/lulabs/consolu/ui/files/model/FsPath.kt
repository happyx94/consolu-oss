package com.lulabs.consolu.ui.files.model

/*
 * Consolu 0.2 Files (lane files-ui): POSIX path helpers + breadcrumb model. Pure Kotlin (no android.*), JVM-tested in
 * test/jvm/files. Paths are absolute remote POSIX strings, as in core/sftp RemoteFs.
 */
object FsPath {
    /** "/a//b/./c/../d/" -> "/a/b/d". Never goes above "/". Relative input is resolved against [base] (default "/"). */
    fun normalize(path: String, base: String = "/"): String {
        val p = if (path.startsWith("/")) path else (if (base.endsWith("/")) base else "$base/") + path
        val out = ArrayList<String>()
        for (seg in p.split('/')) {
            when (seg) {
                "", "." -> {}
                ".." -> if (out.isNotEmpty()) out.removeAt(out.size - 1)
                else -> out.add(seg)
            }
        }
        return "/" + out.joinToString("/")
    }

    fun join(dir: String, name: String): String = if (dir.endsWith("/")) dir + name else "$dir/$name"

    /** Parent of a normalized absolute path; "/" for "/" and for top-level entries. */
    fun parent(path: String): String {
        if (path == "/" || path.isEmpty()) return "/"
        val t = path.trimEnd('/')
        val i = t.lastIndexOf('/')
        return if (i <= 0) "/" else t.substring(0, i)
    }

    /** Last segment ("" for "/"). */
    fun name(path: String): String {
        if (path == "/") return ""
        val t = path.trimEnd('/')
        return t.substring(t.lastIndexOf('/') + 1)
    }

    /** true when [path] is [dir] itself or anything below it. */
    fun isWithin(path: String, dir: String): Boolean {
        val d = dir.trimEnd('/').ifEmpty { "/" }
        if (d == "/") return path.startsWith("/")
        return path == d || path.startsWith("$d/")
    }

    /** The "/etc" rule (typed-name delete, root warnings): /etc itself or anything under it. */
    fun isUnderEtc(path: String): Boolean = isWithin(normalize(path), "/etc")

    /** [path] shown with the home directory as "~" ("/home/u/apps" -> "~/apps"), for chips and labels. */
    fun tilde(path: String, home: String?): String {
        if (home.isNullOrEmpty() || home == "/") return path
        val h = home.trimEnd('/')
        return when {
            path == h -> "~"
            path.startsWith("$h/") -> "~" + path.substring(h.length)
            else -> path
        }
    }

    /**
     * fix10 RC9-E04: an initial path from the terminal may be the prompt's `~` form. "~" -> [home], "~/sub" ->
     * [home]/sub (normalized). An absolute path comes back normalized. null when it can't be resolved: [home] unknown
     * for a "~" path, "~user" forms (another user's home isn't known over SFTP), or a relative path; the caller then
     * falls back exactly as before (last folder, then home, then "/").
     */
    fun expandTilde(path: String?, home: String?): String? {
        if (path.isNullOrEmpty()) return null
        if (path.startsWith("/")) return normalize(path)
        if (path != "~" && !path.startsWith("~/")) return null
        if (home.isNullOrEmpty() || !home.startsWith("/")) return null
        return normalize(if (path == "~") "" else path.substring(2), home)
    }

    /** A target folder can't be the moved item itself or inside it (move /a into /a/b). */
    fun isSelfOrDescendant(target: String, source: String): Boolean = isWithin(target, source)
}

/** One breadcrumb segment: [label] shown, [path] it opens. [hidden] = the crumbs folded into an ellipsis crumb. */
data class Crumb(val label: String, val path: String, val isRoot: Boolean = false, val hidden: List<Crumb> = emptyList()) {
    val isEllipsis: Boolean get() = hidden.isNotEmpty()
}

object Crumbs {
    /** "/etc/nginx/sites-available" -> [/] [etc] [nginx] [sites-available]. */
    fun of(path: String): List<Crumb> {
        val p = FsPath.normalize(path)
        val out = ArrayList<Crumb>()
        out.add(Crumb("/", "/", isRoot = true))
        if (p == "/") return out
        var acc = ""
        for (seg in p.removePrefix("/").split('/')) {
            acc = "$acc/$seg"
            out.add(Crumb(seg, acc))
        }
        return out
    }

    /**
     * Folds the middle when there are more than [maxVisible] crumbs: keeps the root, an ellipsis crumb holding the
     * folded ones (tap = pick one), and the last ([maxVisible] - 2) crumbs. The current folder is always last.
     */
    fun collapse(crumbs: List<Crumb>, maxVisible: Int): List<Crumb> {
        val keepTail = (maxVisible - 2).coerceAtLeast(1)
        if (crumbs.size <= maxVisible || crumbs.size <= keepTail + 1) return crumbs
        val head = crumbs.first()
        val tail = crumbs.takeLast(keepTail)
        val folded = crumbs.subList(1, crumbs.size - keepTail)
        if (folded.isEmpty()) return crumbs
        return listOf(head, Crumb("…", folded.last().path, hidden = folded.toList())) + tail
    }

    /**
     * How many crumbs fit: [widths] are each crumb's measured width (px, separators included), [ellipsisW] the "…"
     * crumb's, [avail] the bar's width. Returns the largest maxVisible for [collapse] that fits (≥ 2 when possible).
     */
    fun fit(widths: List<Int>, ellipsisW: Int, avail: Int): Int {
        if (widths.sum() <= avail) return widths.size
        val n = widths.size
        // keepTail = n-3 is the first real fold (2 crumbs into "…"); collapse(maxVisible = keepTail + 2)
        for (keepTail in n - 3 downTo 1) {
            val w = widths[0] + ellipsisW + widths.takeLast(keepTail).sum()
            if (w <= avail) return keepTail + 2
        }
        return 3 // root + … + current (the current crumb ellipsizes itself)
    }
}

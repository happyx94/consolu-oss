package com.lulabs.consolu.core.edit

/**
 * Consolu 1.0 (lane ed10, dev-emu-vc36 O1): the editor's last tab set for one host, kept when Back to Hosts closes the
 * editor (WorkspaceNav.afterEditorCheck) and opened again with that host's next editor (its tabs come back read-only, each
 * on its last line + column; a file with unsaved text still offers its draft under the drafts' own rules). Paths, root
 * mode and caret only — never file content. Pure JVM (test/jvm/ed10).
 *
 * Wire form (one SharedPreferences string per host): `ts1\t<savedAtMillis>` then one line per tab,
 * `<root 0|1>\t<line>\t<col>\t<active 0|1>\t<path>`, the path last and escaped (`\\` → `\\\\`, newline → `\\n`, tab → `\\t`).
 * A damaged value reads as no set.
 */
object TabSet {
    const val MAX = 8 // TabRules.MAX_TABS (W-10)
    /** A set older than this is not offered back (the files have likely moved on; drafts have their own 7-day sweep). */
    const val MAX_AGE_MS = 7L * 24 * 60 * 60 * 1000
    private const val HEAD = "ts1"

    data class Entry(val path: String, val asRoot: Boolean, val line: Int, val col: Int, val active: Boolean)

    /**
     * Absolute paths only, one entry per path (the first wins; a trailing "/" and the root mode don't make another tab, as
     * in TabRules.find), at most [MAX], exactly one active (else the first).
     */
    fun normalize(list: List<Entry>): List<Entry> {
        val seen = HashSet<String>()
        val kept = list.filter { it.path.startsWith("/") && seen.add(key(it.path)) }
            .map { it.copy(line = it.line.coerceAtLeast(1), col = it.col.coerceAtLeast(1)) }
            .take(MAX)
        if (kept.isEmpty()) return kept
        val act = kept.indexOfFirst { it.active }.let { if (it < 0) 0 else it }
        return kept.mapIndexed { i, e -> e.copy(active = i == act) }
    }

    fun encode(list: List<Entry>, savedAt: Long): String {
        val n = normalize(list)
        val sb = StringBuilder(HEAD).append('\t').append(savedAt)
        for (e in n) {
            sb.append('\n').append(if (e.asRoot) '1' else '0').append('\t').append(e.line).append('\t').append(e.col)
                .append('\t').append(if (e.active) '1' else '0').append('\t').append(esc(e.path))
        }
        return sb.toString()
    }

    /** The set in [s] if it is well formed and not older than [MAX_AGE_MS] at [now] (a clock set back counts as fresh). */
    fun decode(s: String?, now: Long): List<Entry> {
        if (s.isNullOrEmpty()) return emptyList()
        val lines = s.split('\n')
        val head = lines[0].split('\t')
        if (head.size != 2 || head[0] != HEAD) return emptyList()
        val at = head[1].toLongOrNull() ?: return emptyList()
        if (now - at > MAX_AGE_MS) return emptyList()
        val out = ArrayList<Entry>()
        for (l in lines.drop(1)) {
            val f = l.split('\t', limit = 5)
            if (f.size != 5) return emptyList()
            val root = when (f[0]) { "0" -> false; "1" -> true; else -> return emptyList() }
            val line = f[1].toIntOrNull() ?: return emptyList()
            val col = f[2].toIntOrNull() ?: return emptyList()
            val act = when (f[3]) { "0" -> false; "1" -> true; else -> return emptyList() }
            val path = unesc(f[4]) ?: return emptyList()
            out.add(Entry(path, root, line, col, act))
        }
        return normalize(out)
    }

    /**
     * The order to open [set] (a [normalize]d set) in when the editor was asked for [path]: (the entries before that
     * file, its own entry — the launched tab, null when it isn't in the set —, the entries after it), so the strip keeps
     * the saved order. Not in the set → all of it goes before the launched tab. [asRoot] doesn't split a path (TabRules).
     */
    @Suppress("UNUSED_PARAMETER")
    fun around(set: List<Entry>, path: String, asRoot: Boolean): Triple<List<Entry>, Entry?, List<Entry>> {
        val k = key(path)
        val i = set.indexOfFirst { key(it.path) == k }
        if (i < 0) return Triple(set, null, emptyList())
        return Triple(set.subList(0, i), set[i], set.subList(i + 1, set.size))
    }

    /**
     * fix40 (1.0, review-sec-vc39 SEC39-2): a kept set belongs to the SERVER it was kept on, not just the host id — edit the
     * entry's address, port, user or route (or import over it) and the old paths must not re-open (root ones via `sudo -n`)
     * on another machine. Wire form: `ep1\t<endpoint, escaped like a path>` then the unchanged `ts1` set above. A plain `ts1`
     * value (kept by vc39, before this) has no endpoint: it reads as a mismatch, i.e. it is dropped once.
     */
    private const val BOUND = "ep1"

    /** [endpoint] (see [endpoint]) + [encode]. */
    fun encodeFor(endpoint: String, list: List<Entry>, savedAt: Long): String =
        BOUND + '\t' + esc(endpoint) + '\n' + encode(list, savedAt)

    /** The set in [s] only when it was kept for exactly [endpoint] (and [decode] accepts it); else empty. */
    fun decodeFor(s: String?, now: Long, endpoint: String?): List<Entry> {
        if (s.isNullOrEmpty() || endpoint.isNullOrEmpty()) return emptyList()
        val nl = s.indexOf('\n')
        if (nl < 0) return emptyList()
        val head = s.substring(0, nl).split('\t', limit = 2)
        if (head.size != 2 || head[0] != BOUND || unesc(head[1]) != endpoint) return emptyList()
        return decode(s.substring(nl + 1), now)
    }

    /**
     * Which server a host entry reaches: user, hostname, port, then [route] (the caller's words for the route: nothing for
     * a direct one, the Access hostname, the jump hops' own endpoints). Exact text (a changed letter case counts as a
     * change: fail closed), fields joined with U+001F so no two entries share one.
     */
    fun endpoint(user: String, hostname: String, port: Int, route: List<String> = emptyList()): String =
        (listOf(user, hostname, port.toString()) + route).joinToString("\u001F")

    private fun key(p: String): String = p.trimEnd('/').ifEmpty { "/" }

    private fun esc(p: String): String = buildString(p.length + 4) {
        for (c in p) when (c) { '\\' -> append("\\\\"); '\n' -> append("\\n"); '\t' -> append("\\t"); else -> append(c) }
    }

    private fun unesc(p: String): String? {
        val sb = StringBuilder(p.length)
        var i = 0
        while (i < p.length) {
            val c = p[i]
            if (c != '\\') { sb.append(c); i++; continue }
            if (i + 1 >= p.length) return null
            when (p[i + 1]) { '\\' -> sb.append('\\'); 'n' -> sb.append('\n'); 't' -> sb.append('\t'); else -> return null }
            i += 2
        }
        return sb.toString()
    }
}

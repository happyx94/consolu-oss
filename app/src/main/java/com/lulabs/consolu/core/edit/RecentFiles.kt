package com.lulabs.consolu.core.edit

/*
 * Consolu core/edit — recent files per host (pure model; editor-save's RecentStore keeps encode() in prefs). Pure JVM.
 * Newest first, at most [max] per host; re-adding a path moves it to the top. encode()/decode() are a small line
 * format ("consolu-recent v1", then host \t millis \t path with \\ \t \n escaped); decode() skips damaged lines.
 *
 * fix20-host (RC18-E05): each entry also remembers whether it was opened through the root channel ([isRoot] /
 * [entries]), so Recent reopens a root-only file (600 root, opened via "Browse as root") as root instead of failing with
 * "permission denied". Stored compatibly: the header stays "consolu-recent v1"; a root line carries a 4th field "r",
 * a non-root line is byte-identical to before. vc19 and older skip any line that hasn't exactly 3 fields, so an older
 * build reading this list keeps every non-root entry and drops only the root ones (never the whole list). decode() reads
 * 3- and 4-field lines (4th field "r" = root, anything else = not root), also under a "consolu-recent v2" header.
 * The Pair<path, millis> API ([list], 3-arg [add]) is unchanged; 3-arg add = not root.
 */
class RecentFiles(val max: Int = 20) {
    /** One entry with its root mode (fix20-host). */
    data class Entry(val path: String, val atMillis: Long, val asRoot: Boolean)

    private val byHost = LinkedHashMap<String, ArrayList<Entry>>()

    @Synchronized
    fun add(hostId: String, path: String, atMillis: Long) = add(hostId, path, atMillis, false)

    /** fix20-host: add (or move to its time's place) with the root mode it was opened in. */
    @Synchronized
    fun add(hostId: String, path: String, atMillis: Long, asRoot: Boolean) {
        val l = byHost.getOrPut(hostId) { ArrayList() }
        l.removeAll { it.path == path }
        l.add(Entry(path, atMillis, asRoot))
        l.sortByDescending { it.atMillis }
        while (l.size > max) l.removeAt(l.size - 1)
    }

    @Synchronized
    fun remove(hostId: String, path: String) {
        val l = byHost[hostId] ?: return
        l.removeAll { it.path == path }
        if (l.isEmpty()) byHost.remove(hostId)
    }

    /** Added: forget every entry of a host (host deleted). */
    @Synchronized
    fun clear(hostId: String) { byHost.remove(hostId) }

    @Synchronized
    fun list(hostId: String): List<Pair<String, Long>> = byHost[hostId]?.map { Pair(it.path, it.atMillis) } ?: emptyList()

    /** fix20-host: the entries with their root mode, newest first. */
    @Synchronized
    fun entries(hostId: String): List<Entry> = byHost[hostId]?.toList() ?: emptyList()

    /** fix20-host: [path] of [hostId] was last opened through the root channel (false when unknown / not listed). */
    @Synchronized
    fun isRoot(hostId: String, path: String): Boolean = byHost[hostId]?.firstOrNull { it.path == path }?.asRoot == true

    /** Added: hosts with entries. */
    @Synchronized
    fun hosts(): Set<String> = LinkedHashSet(byHost.keys)

    @Synchronized
    fun encode(): String {
        val sb = StringBuilder(HEADER).append('\n')
        for ((h, l) in byHost) for (e in l) {
            sb.append(esc(h)).append('\t').append(e.atMillis).append('\t').append(esc(e.path))
            if (e.asRoot) sb.append('\t').append(ROOT_FLAG)
            sb.append('\n')
        }
        return sb.toString()
    }

    companion object {
        private const val HEADER = "consolu-recent v1"
        /** Read only (never written): accepted in case a later format bump writes it. */
        private const val HEADER_V2 = "consolu-recent v2"
        private const val ROOT_FLAG = "r"

        fun decode(s: String): RecentFiles = decode(s, 20)

        /** Added: decode with a cap. Unknown header / damaged lines → skipped (never throws). Reads v1 and v2. */
        fun decode(s: String, max: Int): RecentFiles {
            val r = RecentFiles(max)
            val lines = s.split('\n')
            if (lines.isEmpty()) return r
            when (lines[0].trim()) { HEADER, HEADER_V2 -> {}; else -> return r }
            for (i in 1 until lines.size) {
                val ln = lines[i]
                if (ln.isEmpty()) continue
                val parts = ln.split('\t')
                // 3 fields (not root) or 4 (4th = flags; "r" = root, anything else = not root)
                if (parts.size != 3 && parts.size != 4) continue
                val h = unesc(parts[0]) ?: continue
                val t = parts[1].toLongOrNull() ?: continue
                val p = unesc(parts[2]) ?: continue
                if (h.isEmpty() || p.isEmpty()) continue
                val root = parts.size == 4 && parts[3].trim() == ROOT_FLAG
                r.add(h, p, t, root)
            }
            return r
        }

        private fun esc(s: String): String {
            val sb = StringBuilder(s.length)
            for (c in s) when (c) { '\\' -> sb.append("\\\\"); '\t' -> sb.append("\\t"); '\n' -> sb.append("\\n"); '\r' -> sb.append("\\r"); else -> sb.append(c) }
            return sb.toString()
        }

        private fun unesc(s: String): String? {
            val sb = StringBuilder(s.length)
            var i = 0
            while (i < s.length) {
                val c = s[i]
                if (c != '\\') { sb.append(c); i++; continue }
                if (i + 1 >= s.length) return null
                when (s[i + 1]) { '\\' -> sb.append('\\'); 't' -> sb.append('\t'); 'n' -> sb.append('\n'); 'r' -> sb.append('\r'); else -> return null }
                i += 2
            }
            return sb.toString()
        }
    }
}

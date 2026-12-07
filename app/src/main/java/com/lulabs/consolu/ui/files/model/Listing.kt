package com.lulabs.consolu.ui.files.model

import com.lulabs.consolu.core.sftp.EntryType
import com.lulabs.consolu.core.sftp.RemoteEntry

/*
 * Consolu 0.2 Files (lane files-ui): sort / filter / folders-first / hidden for one folder listing. Pure Kotlin.
 * Name order is "natural" (file2 < file10), case-insensitive, and ignores a leading dot so ".env" sits next to
 * "env.example" (as in CX / Nautilus). Folders (and symlinks to folders) always come first, in both directions.
 */
enum class SortKey { NAME, SIZE, MODIFIED, TYPE }

data class SortSpec(val key: SortKey = SortKey.NAME, val descending: Boolean = false, val foldersFirst: Boolean = true) {
    /** Tapping the active key flips direction; a new key starts in its natural direction (size/modified: newest/biggest first). */
    fun tap(k: SortKey): SortSpec = if (k == key) copy(descending = !descending)
        else copy(key = k, descending = k == SortKey.SIZE || k == SortKey.MODIFIED)
}

object Listing {
    /**
     * files10 (1.0 P-3): same order and same return values as before (String.compareTo of the digit runs once their
     * leading '0's are dropped), without the two substrings per digit run (a 10,000-entry sort made ~280k of them).
     */
    fun naturalCompare(a: String, b: String): Int {
        var i = 0; var j = 0
        while (i < a.length && j < b.length) {
            val ca = a[i]; val cb = b[j]
            if (ca.isDigit() && cb.isDigit()) {
                var ei = i; while (ei < a.length && a[ei].isDigit()) ei++
                var ej = j; while (ej < b.length && b[ej].isDigit()) ej++
                var si = i; while (si < ei && a[si] == '0') si++
                var sj = j; while (sj < ej && b[sj] == '0') sj++
                val la = ei - si; val lb = ej - sj
                if (la != lb) return la - lb
                for (k in 0 until la) { val d = a[si + k] - b[sj + k]; if (d != 0) return d }
                // equal value: fewer leading zeros first ("1" < "01")
                val lz = (ei - i) - (ej - j)
                if (lz != 0) return lz
                i = ei; j = ej
            } else {
                val la = ca.lowercaseChar(); val lb = cb.lowercaseChar()
                if (la != lb) return la.compareTo(lb)
                i++; j++
            }
        }
        return (a.length - i) - (b.length - j)
    }

    private fun nameKey(e: RemoteEntry) = e.name.trimStart('.').ifEmpty { e.name }

    val byName: Comparator<RemoteEntry> = Comparator { x, y ->
        val c = naturalCompare(nameKey(x), nameKey(y))
        if (c != 0) c else {
            val d = x.name.length.compareTo(y.name.length) // "env" before ".env"
            if (d != 0) d else x.name.compareTo(y.name)
        }
    }

    /** "a.tar.gz" -> "tar.gz", "nginx.conf" -> "conf", ".bashrc" -> "", "Makefile" -> "". Lowercase. */
    fun extension(name: String): String {
        val n = name.trimStart('.')
        val lower = n.lowercase()
        for (k in DOT_MULTI.indices) if (lower.endsWith(DOT_MULTI[k]) && lower.length > DOT_MULTI[k].length) return Names.MULTI_EXT[k]
        val i = n.lastIndexOf('.')
        return if (i <= 0 || i == n.length - 1) "" else lower.substring(i + 1)
    }

    /** files10 (P-3): ".tar.gz" … built once (the loop above built 6 strings per call, twice per row bind). */
    private val DOT_MULTI: List<String> = Names.MULTI_EXT.map { ".$it" }

    fun isFolder(e: RemoteEntry) = e.isDirectoryLike

    fun comparator(spec: SortSpec): Comparator<RemoteEntry> {
        // the direction flips the primary key only; ties always fall back to name A→Z
        val primary: Comparator<RemoteEntry>? = when (spec.key) {
            SortKey.NAME -> null
            SortKey.SIZE -> Comparator<RemoteEntry> { x, y ->
                // folders have no comparable size: they keep name order among themselves
                if (isFolder(x) && isFolder(y)) 0 else x.size.compareTo(y.size)
            }
            SortKey.MODIFIED -> compareBy<RemoteEntry> { it.mtimeSec }
            SortKey.TYPE -> compareBy<RemoteEntry> { extension(it.name) }
        }
        val dir: Comparator<RemoteEntry> = if (primary == null) (if (spec.descending) byName.reversed() else byName)
            else (if (spec.descending) primary.reversed() else primary).then(byName)
        if (!spec.foldersFirst) return dir
        return Comparator { x, y ->
            val fx = isFolder(x); val fy = isFolder(y)
            if (fx != fy) (if (fx) -1 else 1)
            else if (spec.key == SortKey.SIZE && fx) byName.compare(x, y) // folders: name asc even in size-desc
            else dir.compare(x, y)
        }
    }

    fun sort(list: List<RemoteEntry>, spec: SortSpec): List<RemoteEntry> {
        if (list.size < 2) return list.toList()
        // files10 (1.0 P-3): each row's keys are computed once (name key, extension, folder flag) instead of in every
        // comparison (~n log n times: a 10,000-entry Type sort lowercased + scanned ~270k names). Same comparator
        // logic as [comparator] and the same stable TimSort, so the order is identical (SortKeysTest checks it).
        val keyed = arrayOfNulls<Keyed>(list.size)
        val type = spec.key == SortKey.TYPE
        for (i in list.indices) { val e = list[i]; keyed[i] = Keyed(e, nameKey(e), if (type) extension(e.name) else "", isFolder(e)) }
        java.util.Arrays.sort(keyed, keyedComparator(spec))
        val out = ArrayList<RemoteEntry>(keyed.size)
        for (k in keyed) out.add(k!!.e)
        return out
    }

    private class Keyed(val e: RemoteEntry, val nameKey: String, val ext: String, val folder: Boolean)

    private val keyedByName: Comparator<Keyed?> = Comparator { x, y ->
        val c = naturalCompare(x!!.nameKey, y!!.nameKey)
        if (c != 0) c else {
            val d = x.e.name.length.compareTo(y.e.name.length) // "env" before ".env"
            if (d != 0) d else x.e.name.compareTo(y.e.name)
        }
    }

    /** [comparator] over precomputed keys (keep the two in step). */
    private fun keyedComparator(spec: SortSpec): Comparator<Keyed?> {
        val primary: Comparator<Keyed?>? = when (spec.key) {
            SortKey.NAME -> null
            SortKey.SIZE -> Comparator { x, y -> if (x!!.folder && y!!.folder) 0 else x.e.size.compareTo(y!!.e.size) }
            SortKey.MODIFIED -> Comparator { x, y -> x!!.e.mtimeSec.compareTo(y!!.e.mtimeSec) }
            SortKey.TYPE -> Comparator { x, y -> x!!.ext.compareTo(y!!.ext) }
        }
        val dir: Comparator<Keyed?> = if (primary == null) (if (spec.descending) keyedByName.reversed() else keyedByName)
            else (if (spec.descending) primary.reversed() else primary).then(keyedByName)
        if (!spec.foldersFirst) return dir
        return Comparator { x, y ->
            val fx = x!!.folder; val fy = y!!.folder
            if (fx != fy) (if (fx) -1 else 1)
            else if (spec.key == SortKey.SIZE && fx) keyedByName.compare(x, y)
            else dir.compare(x, y)
        }
    }

    /**
     * Filter-as-you-type: case-insensitive substring of the name; "*" / "?" make it a glob ("*.conf").
     * Hidden entries are dropped unless [showHidden] or the query itself starts with "." (typing ".env" finds it).
     */
    fun filter(list: List<RemoteEntry>, query: String, showHidden: Boolean): List<RemoteEntry> {
        val q = query.trim()
        val includeHidden = showHidden || q.startsWith(".")
        val m = matcher(q)
        return list.filter { (includeHidden || !it.isHidden) && m(it.name) }
    }

    fun matcher(query: String): (String) -> Boolean {
        val q = query.trim()
        if (q.isEmpty()) return { true }
        if (q.contains('*') || q.contains('?')) {
            val re = Regex(globToRegex(q), RegexOption.IGNORE_CASE)
            return { re.matches(it) }
        }
        val lq = q.lowercase()
        return { it.lowercase().contains(lq) }
    }

    fun globToRegex(glob: String): String {
        val sb = StringBuilder()
        for (c in glob) when (c) {
            '*' -> sb.append(".*")
            '?' -> sb.append('.')
            else -> sb.append(Regex.escape(c.toString()))
        }
        return sb.toString()
    }

    /** Sort + filter in one go (what the list shows). */
    fun view(list: List<RemoteEntry>, spec: SortSpec, query: String, showHidden: Boolean): List<RemoteEntry> =
        sort(filter(list, query, showHidden), spec)

    /** Counts for the meta row ("7 items"), and how many are hidden right now (for "+3 hidden" hint). */
    data class Counts(val shown: Int, val hidden: Int, val folders: Int, val files: Int)

    fun counts(all: List<RemoteEntry>, shown: List<RemoteEntry>): Counts =
        Counts(shown.size, all.count { it.isHidden } - shown.count { it.isHidden }, shown.count { isFolder(it) },
            shown.count { !isFolder(it) })

    /** Index of [path] in [shown] (to restore a row / scroll), -1 if gone. */
    fun indexOf(shown: List<RemoteEntry>, path: String): Int = shown.indexOfFirst { it.path == path }

    fun isLinkTo(e: RemoteEntry, t: EntryType) = e.type == EntryType.SYMLINK && e.linkTargetType == t
}

/**
 * Progressive render buffer: [RemoteFs.list]'s onBatch delivers batches; the UI shows what has arrived, re-sorted
 * at most every [minGapMs] (big folders stay smooth), and the final list replaces it.
 */
class ListingBuffer(private val minGapMs: Long = 120) {
    private val items = ArrayList<RemoteEntry>()
    private var lastEmitMs = Long.MIN_VALUE / 2
    var complete = false; private set

    fun reset() { items.clear(); complete = false; lastEmitMs = Long.MIN_VALUE / 2 }
    /** Adds a batch; true when the UI should re-render now (rate-limited). */
    fun add(batch: List<RemoteEntry>, nowMs: Long): Boolean {
        items.addAll(batch)
        if (nowMs - lastEmitMs >= minGapMs) { lastEmitMs = nowMs; return true }
        return false
    }
    fun finish(all: List<RemoteEntry>) { items.clear(); items.addAll(all); complete = true }
    fun snapshot(): List<RemoteEntry> = ArrayList(items)
    val size: Int get() = items.size
}

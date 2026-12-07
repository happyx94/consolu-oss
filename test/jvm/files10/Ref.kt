package com.lulabs.consolu.files10test

import com.lulabs.consolu.core.sftp.RemoteEntry
import com.lulabs.consolu.ui.files.model.Names
import com.lulabs.consolu.ui.files.model.SortKey
import com.lulabs.consolu.ui.files.model.SortSpec

/*
 * files10 (Consolu 1.0 P-3): the vc38 code that files10 replaced, copied verbatim from the baseline
 * (the QA captures: ui/files/model/Listing.kt, core/sftp/SftpClient.kt entry()). Test-only:
 * the new code must give the same answers (SortKeysTest, LongnameTest) and the benchmark prints old vs new side by side.
 */
object Ref {
    fun naturalCompare(a: String, b: String): Int {
        var i = 0; var j = 0
        while (i < a.length && j < b.length) {
            val ca = a[i]; val cb = b[j]
            if (ca.isDigit() && cb.isDigit()) {
                var ei = i; while (ei < a.length && a[ei].isDigit()) ei++
                var ej = j; while (ej < b.length && b[ej].isDigit()) ej++
                val na = a.substring(i, ei).trimStart('0'); val nb = b.substring(j, ej).trimStart('0')
                if (na.length != nb.length) return na.length - nb.length
                val c = na.compareTo(nb)
                if (c != 0) return c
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
            val d = x.name.length.compareTo(y.name.length)
            if (d != 0) d else x.name.compareTo(y.name)
        }
    }

    fun extension(name: String): String {
        val n = name.trimStart('.')
        val lower = n.lowercase()
        for (multi in Names.MULTI_EXT) if (lower.endsWith(".$multi") && lower.length > multi.length + 1) return multi
        val i = n.lastIndexOf('.')
        return if (i <= 0 || i == n.length - 1) "" else lower.substring(i + 1)
    }

    private fun isFolder(e: RemoteEntry) = e.isDirectoryLike

    fun comparator(spec: SortSpec): Comparator<RemoteEntry> {
        val primary: Comparator<RemoteEntry>? = when (spec.key) {
            SortKey.NAME -> null
            SortKey.SIZE -> Comparator<RemoteEntry> { x, y -> if (isFolder(x) && isFolder(y)) 0 else x.size.compareTo(y.size) }
            SortKey.MODIFIED -> compareBy<RemoteEntry> { it.mtimeSec }
            SortKey.TYPE -> compareBy<RemoteEntry> { extension(it.name) }
        }
        val dir: Comparator<RemoteEntry> = if (primary == null) (if (spec.descending) byName.reversed() else byName)
            else (if (spec.descending) primary.reversed() else primary).then(byName)
        if (!spec.foldersFirst) return dir
        return Comparator { x, y ->
            val fx = isFolder(x); val fy = isFolder(y)
            if (fx != fy) (if (fx) -1 else 1)
            else if (spec.key == SortKey.SIZE && fx) byName.compare(x, y)
            else dir.compare(x, y)
        }
    }

    fun sort(list: List<RemoteEntry>, spec: SortSpec): List<RemoteEntry> = list.sortedWith(comparator(spec))

    private val WS = Regex("\\s+")

    /** vc38 SftpClient.entry(): owner/group from the longname (null pair = unknown). */
    fun ownerGroup(longname: String): Pair<String, String>? {
        val t = longname.trim().split(WS, limit = 6)
        if (t.size >= 5 && t[0].length >= 10 && t[0][0] in "-dlcbpsD") return t[2] to t[3]
        return null
    }
}

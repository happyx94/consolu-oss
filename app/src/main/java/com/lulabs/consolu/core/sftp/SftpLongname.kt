package com.lulabs.consolu.core.sftp

/*
 * files10 (Consolu 1.0 P-3, big folders): owner + group out of a READDIR longname ("-rw-r--r--  1 root adm 812 Nov 9
 * 14:05 nginx.conf") without a regex split per entry. Same answer as the 0.2 code it replaces,
 * `longname.trim().split(Regex("\\s+"), limit = 6)` + "≥ 5 fields, field 0 is a 10+ char mode starting with one of
 * -dlcbpsD" → fields 2 and 3: the ends are trimmed with Kotlin's isWhitespace, fields split on runs of the six ASCII
 * whitespace characters Java's \s matches (an NBSP inside a name stays part of its field). JVM-tested against the old
 * code (test/jvm/files10/LongnameTest). Pure Kotlin, no android.* (core/sftp gate).
 */
object SftpLongname {
    class OwnerGroup(val owner: String, val group: String)

    private fun sep(c: Char) = c == ' ' || c == '\t' || c == '\n' || c == '\u000B' || c == '\u000C' || c == '\r'

    /** Owner + group, or null when [longname] doesn't look like an ls -l line. */
    fun ownerGroup(longname: String): OwnerGroup? {
        var start = 0
        var end = longname.length
        while (start < end && longname[start].isWhitespace()) start++
        while (end > start && longname[end - 1].isWhitespace()) end--
        if (start >= end) return null
        // field bounds of fields 0..3, then whether a 5th field exists
        val fs = IntArray(4); val fe = IntArray(4)
        var i = start
        var n = 0
        while (n < 4) {
            if (i >= end) return null
            fs[n] = i
            while (i < end && !sep(longname[i])) i++
            fe[n] = i
            n++
            while (i < end && sep(longname[i])) i++
        }
        if (i >= end) return null // only 4 fields
        if (fe[0] - fs[0] < 10 || "-dlcbpsD".indexOf(longname[fs[0]]) < 0) return null
        return OwnerGroup(longname.substring(fs[2], fe[2]), longname.substring(fs[3], fe[3]))
    }
}

package com.lulabs.consolu.core.sftp

/*
 * Consolu core/sftp — path helpers (pure JVM). Lane sftp-core, Nov 11, 2026.
 *
 * Remote names are raw bytes. Valid UTF-8 decodes normally. Each byte of an invalid sequence decodes to the lone
 * surrogate U+DC80+byte ("surrogate escape", as Python's os.fsdecode does), so a path string always encodes back to
 * the exact bytes the server sent: operations on an odd-byte entry hit the right file. [display] turns those escapes
 * into U+FFFD for the screen (RemoteEntry.name); RemoteEntry.path keeps the escapes.
 */
object SftpPaths {
    /** Strict UTF-8 → String, invalid bytes as U+DC80+b. */
    fun decode(b: ByteArray, off: Int = 0, len: Int = b.size - off): String {
        val sb = StringBuilder(len)
        var i = off
        val end = off + len
        while (i < end) {
            val c = b[i].toInt() and 0xFF
            if (c < 0x80) { sb.append(c.toChar()); i++; continue }
            val need: Int
            var cp: Int
            val min: Int
            when {
                c in 0xC2..0xDF -> { need = 1; cp = c and 0x1F; min = 0x80 }
                c in 0xE0..0xEF -> { need = 2; cp = c and 0x0F; min = 0x800 }
                c in 0xF0..0xF4 -> { need = 3; cp = c and 0x07; min = 0x10000 }
                else -> { sb.append((0xDC00 + c).toChar()); i++; continue }
            }
            var ok = i + need < end // all continuation bytes inside the buffer
            if (ok) {
                for (k in 1..need) {
                    val cc = b[i + k].toInt() and 0xFF
                    if (cc and 0xC0 != 0x80) { ok = false; break }
                    cp = (cp shl 6) or (cc and 0x3F)
                }
            }
            if (ok && (cp < min || cp > 0x10FFFF || cp in 0xD800..0xDFFF)) ok = false
            if (!ok) { sb.append((0xDC00 + c).toChar()); i++; continue }
            sb.appendCodePoint(cp)
            i += need + 1
        }
        return sb.toString()
    }

    /** String → bytes: UTF-8, except lone surrogates U+DC80..U+DCFF become the single byte they escape. */
    fun encode(s: String): ByteArray {
        val out = java.io.ByteArrayOutputStream(s.length + 8)
        var i = 0
        while (i < s.length) {
            val ch = s[i]
            if (ch in '\uDC80'..'\uDCFF' && !(i > 0 && Character.isHighSurrogate(s[i - 1]))) {
                out.write(ch.code - 0xDC00); i++; continue
            }
            val cp = s.codePointAt(i)
            val n = Character.charCount(cp)
            when {
                cp < 0x80 -> out.write(cp)
                cp < 0x800 -> { out.write(0xC0 or (cp shr 6)); out.write(0x80 or (cp and 0x3F)) }
                cp < 0x10000 -> {
                    if (cp in 0xD800..0xDFFF) { out.write(0xEF); out.write(0xBF); out.write(0xBD) } // other lone surrogate → U+FFFD
                    else { out.write(0xE0 or (cp shr 12)); out.write(0x80 or ((cp shr 6) and 0x3F)); out.write(0x80 or (cp and 0x3F)) }
                }
                else -> {
                    out.write(0xF0 or (cp shr 18)); out.write(0x80 or ((cp shr 12) and 0x3F))
                    out.write(0x80 or ((cp shr 6) and 0x3F)); out.write(0x80 or (cp and 0x3F))
                }
            }
            i += n
        }
        return out.toByteArray()
    }

    /** true when [s] holds escaped (non-UTF-8) bytes. */
    fun hasEscapes(s: String): Boolean = s.any { it in '\uDC80'..'\uDCFF' }

    /** The on-screen form of a decoded name: escapes → U+FFFD. */
    fun display(s: String): String = if (!hasEscapes(s)) s else buildString(s.length) {
        for (c in s) append(if (c in '\uDC80'..'\uDCFF') '\uFFFD' else c)
    }

    fun join(parent: String, name: String): String = when {
        parent.isEmpty() -> name
        parent.endsWith("/") -> parent + name
        else -> "$parent/$name"
    }

    /** "/a/b" → "/a"; "/a" → "/"; "/" → "/"; "a" → ".". */
    fun parent(path: String): String {
        val p = path.trimEnd('/')
        if (p.isEmpty()) return "/"
        val i = p.lastIndexOf('/')
        return when {
            i < 0 -> "."
            i == 0 -> "/"
            else -> p.substring(0, i)
        }
    }

    fun name(path: String): String {
        val p = path.trimEnd('/')
        if (p.isEmpty()) return "/"
        return p.substring(p.lastIndexOf('/') + 1)
    }

    /** A name a server sent in READDIR that is safe to join under its directory (no "/", not "." / "..", not empty, no NUL). */
    fun isSafeEntryName(name: String): Boolean =
        name.isNotEmpty() && name != "." && name != ".." && name.indexOf('/') < 0 && name.indexOf('\u0000') < 0

    /**
     * KEEP_BOTH name #[n] (n ≥ 1): "nginx.conf" → "nginx (1).conf", ".env" → ".env (1)", "archive.tar.gz" → "archive.tar (1).gz",
     * "Makefile" → "Makefile (1)". Directories (isDir) never split an extension: "conf.d" → "conf.d (1)".
     */
    fun keepBothName(name: String, n: Int, isDir: Boolean = false): String {
        val dot = name.lastIndexOf('.')
        return if (isDir || dot <= 0 || dot == name.length - 1) "$name ($n)" else "${name.substring(0, dot)} ($n)${name.substring(dot)}"
    }

    /**
     * Temp name used by atomic upload / copy for [target]'s final name: ".<name>.consolu-<rand>.tmp".
     * NIT-2-03 (fix10-core): the name part is shortened (on a code-point boundary) so the whole temp name stays within
     * [MAX_NAME_BYTES] UTF-8 bytes; a 240-byte name can still be uploaded and replaced. Deterministic for the same inputs
     * (a retry finds its own leftover), and unique through [rand].
     */
    fun tempName(name: String, rand: String): String {
        val suffix = ".consolu-$rand.tmp"
        val room = MAX_NAME_BYTES - 1 - utf8Len(suffix)
        return ".${fitUtf8(name, room)}$suffix"
    }

    /** NAME_MAX of the usual server file systems (ext4, xfs, btrfs, zfs): 255 bytes. */
    const val MAX_NAME_BYTES = 255

    /** Bytes [s] takes on the wire ([encode]: escaped raw bytes count 1). */
    private fun utf8Len(s: String): Int = encode(s).size

    /**
     * The longest prefix of [s] whose [encode] fits in [maxBytes] bytes, never splitting a surrogate pair (an escaped
     * raw byte U+DC80..U+DCFF is one byte and may end the prefix).
     */
    internal fun fitUtf8(s: String, maxBytes: Int): String {
        if (maxBytes <= 0) return ""
        if (utf8Len(s) <= maxBytes) return s
        var bytes = 0
        var i = 0
        while (i < s.length) {
            val ch = s[i]
            val escaped = ch in '\uDC80'..'\uDCFF' && !(i > 0 && Character.isHighSurrogate(s[i - 1]))
            val cp = if (escaped) 0 else s.codePointAt(i)
            val n = when {
                escaped -> 1
                cp < 0x80 -> 1
                cp < 0x800 -> 2
                cp < 0x10000 -> 3
                else -> 4
            }
            if (bytes + n > maxBytes) break
            bytes += n
            i += if (escaped) 1 else Character.charCount(cp)
        }
        return s.substring(0, i)
    }

    /**
     * Single-quotes [s] for the command line an exec channel hands to the account's LOGIN shell (and for the `sh -c`
     * script inside it): ' → '\'' and, 0.4 (net04, testbed04's fish 4.6 finding), every \ → '\\' — close the quote, an
     * escaped backslash outside quotes (one backslash in sh, bash, zsh, fish and csh alike), reopen. fish treats \\ and \'
     * as escapes even inside single quotes, so a bare backslash in '…' lost one level there. And (review sec-0.4 Q-1, same
     * as core/edit Validators.quote) every ! → '\!': csh/tcsh history expansion works even inside single quotes; \! outside
     * the quotes is a plain ! in sh, bash (non-interactive), zsh, fish and csh.
     */
    fun shellQuote(s: String): String {
        val b = StringBuilder(s.length + 2).append('\'')
        for (c in s) when (c) {
            '\'' -> b.append("'\\''")
            '\\' -> b.append("'\\\\'")
            '!' -> b.append("'\\!'")
            else -> b.append(c)
        }
        return b.append('\'').toString()
    }
}

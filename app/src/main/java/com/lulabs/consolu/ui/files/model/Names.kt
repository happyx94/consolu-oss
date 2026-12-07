package com.lulabs.consolu.ui.files.model

/*
 * Consolu 0.2 Files (lane files-ui): file-name rules. Pure Kotlin.
 * - validate(): what a new name may not be (POSIX: no "/", no NUL, not "." / "..", ≤ 255 bytes UTF-8).
 * - keepBoth(): the "name (1).ext" pattern for New file / New folder / Copy here / KEEP_BOTH, multi-part extensions
 *   (".tar.gz") and dotfiles (".bashrc" -> ".bashrc (1)") handled; an existing " (n)" suffix counts up.
 */
object Names {
    val MULTI_EXT = listOf("tar.gz", "tar.bz2", "tar.xz", "tar.zst", "tar.lz4", "tar.lzma")

    enum class Problem { EMPTY, SLASH, NUL, DOT, TOO_LONG, EXISTS, LEADING_SPACE, TRAILING_SPACE }

    /** First blocking problem, or null. [existing] = names in the target folder (case-sensitive, POSIX). */
    fun validate(name: String, existing: Set<String> = emptySet(), current: String? = null): Problem? = when {
        name.isEmpty() -> Problem.EMPTY
        name.contains('/') -> Problem.SLASH
        name.contains('\u0000') -> Problem.NUL
        name == "." || name == ".." -> Problem.DOT
        name.toByteArray(Charsets.UTF_8).size > 255 -> Problem.TOO_LONG
        name != current && name in existing -> Problem.EXISTS
        else -> null
    }

    /** Non-blocking hints (legal, but almost always a typo on a phone keyboard). */
    fun hints(name: String): List<Problem> {
        val out = ArrayList<Problem>()
        if (name.isNotEmpty() && name.first() == ' ') out.add(Problem.LEADING_SPACE)
        if (name.isNotEmpty() && name.last() == ' ') out.add(Problem.TRAILING_SPACE)
        return out
    }

    /** ("nginx", ".conf") for "nginx.conf"; (".bashrc", "") for ".bashrc"; ("a", ".tar.gz"); ("Makefile", ""). */
    fun split(name: String): Pair<String, String> {
        val lower = name.lowercase()
        val lead = name.length - name.trimStart('.').length
        for (m in MULTI_EXT) {
            val suf = ".$m"
            if (lower.endsWith(suf) && name.length - suf.length > lead) return name.substring(0, name.length - suf.length) to name.substring(name.length - suf.length)
        }
        val i = name.lastIndexOf('.')
        if (i <= lead - 1 || i <= 0 || i == name.length - 1) return name to ""
        if (i < lead) return name to ""
        return name.substring(0, i) to name.substring(i)
    }

    private val COUNTER = Regex("^(.*) \\((\\d{1,6})\\)$")

    /** First free "base (n)ext" not in [existing]; [name] itself when free. */
    fun keepBoth(name: String, existing: Set<String>): String {
        if (name !in existing) return name
        val (stem0, ext) = split(name)
        var stem = stem0
        var n = 1
        COUNTER.find(stem0)?.let { m -> stem = m.groupValues[1]; n = m.groupValues[2].toInt() + 1 }
        while (true) {
            val cand = "$stem ($n)$ext"
            if (cand !in existing) return cand
            n++
        }
    }

    /**
     * fix10 NIT-2-01: characters a server name may carry that change how it LOOKS: C0/DEL/C1 controls, bidi
     * embeddings / overrides / isolates and marks (U+202A-U+202E, U+2066-U+2069, U+200E/U+200F, U+061C), zero-width
     * space / word joiner / BOM (U+200B, U+2060, U+FEFF) and line / paragraph separators (U+2028/U+2029). ZWJ / ZWNJ
     * (U+200D / U+200C) stay: emoji sequences and Persian / Indic text need them.
     */
    fun isHiddenChar(cp: Int): Boolean = cp < 0x20 || cp in 0x7F..0x9F || cp in 0x202A..0x202E || cp in 0x2066..0x2069 ||
        cp == 0x200E || cp == 0x200F || cp == 0x061C || cp == 0x200B || cp == 0x2060 || cp == 0xFEFF || cp == 0x2028 || cp == 0x2029

    fun hasHidden(name: String): Boolean {
        var i = 0
        while (i < name.length) { val cp = name.codePointAt(i); if (isHiddenChar(cp)) return true; i += Character.charCount(cp) }
        return false
    }

    /** [name] for display: each hidden character shown as U+FFFD, so "invoice\u202Efdp.exe" can't pass as a PDF. */
    fun visible(name: String): String = if (!hasHidden(name)) name else buildString {
        var i = 0
        while (i < name.length) {
            val cp = name.codePointAt(i)
            if (isHiddenChar(cp)) append('\uFFFD') else appendCodePoint(cp)
            i += Character.charCount(cp)
        }
    }

    /**
     * A name safe as ONE file name on the phone (Share cache, Downloads): "/", "\\" and hidden characters -> "_",
     * trimmed, "", "." and ".." -> "file", and at most [maxBytes] UTF-8 bytes (phone file systems stop at 255), cut on
     * code-point boundaries as head + "…" + tail so the extension survives (fix10 NIT-2-02; was 120 UTF-16 units).
     */
    fun localFileName(name: String, maxBytes: Int = 200): String {
        val sb = StringBuilder()
        var i = 0
        while (i < name.length) {
            val cp = name.codePointAt(i)
            if (cp == '/'.code || cp == '\\'.code || isHiddenChar(cp) || cp in 0xD800..0xDFFF) sb.append('_') else sb.appendCodePoint(cp)
            i += Character.charCount(cp)
        }
        val t = sb.toString().trim()
        val s = if (t.isEmpty() || t == "." || t == "..") "file" else t
        if (utf8(s) <= maxBytes) return s
        val cps = s.codePoints().toArray()
        val tailBudget = maxBytes / 3
        var tail = ""
        var k = cps.size - 1
        while (k >= 0) { val c = String(Character.toChars(cps[k])); if (utf8(c + tail) > tailBudget) break; tail = c + tail; k-- }
        val headBudget = maxBytes - 3 - utf8(tail) // "…" = 3 bytes
        val head = StringBuilder()
        var j = 0
        while (j <= k) { val c = String(Character.toChars(cps[j])); if (utf8(head.toString()) + utf8(c) > headBudget) break; head.append(c); j++ }
        return head.toString() + "…" + tail
    }

    private fun utf8(s: String): Int = s.toByteArray(Charsets.UTF_8).size

    /** fix10 S7: the clashing names a conflict dialog lists: the first [max] (display-safe), plus how many more. */
    fun clashSummary(names: List<String>, max: Int = 5): Pair<List<String>, Int> {
        val shown = names.take(max).map { visible(it) }
        return shown to (names.size - shown.size).coerceAtLeast(0)
    }

    /** Where the rename field's selection goes: the stem only ("nginx|.conf"), the whole name for dotfiles/folders. */
    fun stemSelection(name: String, isFolder: Boolean): IntRange {
        if (isFolder) return 0 until name.length
        val (stem, _) = split(name)
        return 0 until stem.length
    }
}

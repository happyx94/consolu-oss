package com.lulabs.consolu.ui.find.model

import com.lulabs.consolu.core.ws.FindCommands
import com.lulabs.consolu.core.ws.FindMatch
import com.lulabs.consolu.core.ws.FindResult

/*
 * Consolu 0.5 "Workspace" — Find in folder (W-7), lane tools05: the screen's pure logic. No android.* (gate in
 * tools/tools05_test.sh; tests in test/jvm/tools05/FindModelTest.kt).
 *
 *  - [FindRows]: the result list (a sticky header per file + its match rows), relative paths, the sticky-header lookup.
 *  - [FindOutcome]: what the screen says when a search ends (results / no results / timeout / permission / no rg and no
 *    grep / bad pattern / folder gone / failed) + the header notes (capped, per-file cap, .gitignore, skipped paths,
 *    unreadable files, stopped, timed out), all as enums the screen turns into localized words.
 *  - [FindBuffer]: the capped stdout buffer the reader thread fills (4 MiB, W-7) with the "complete lines only" copy used
 *    for progressive parses.
 */

/** One list row. */
sealed class FindRow {
    /** A file: [rel] = its path relative to the search folder; [count] matches shown; [perFileCapped] = it hit 200. */
    data class Header(val file: Int, val path: String, val rel: String, val count: Int, val perFileCapped: Boolean,
                      val collapsed: Boolean) : FindRow()

    /** One match of file [file]. */
    data class Match(val file: Int, val m: FindMatch) : FindRow()
}

object FindRows {
    /**
     * Header + match rows per file, in the parser's order (rg/grep output order). Files whose path is in [collapsed] keep
     * their header only.
     */
    fun build(r: FindResult, root: String, collapsed: Set<String> = emptySet()): List<FindRow> {
        val out = ArrayList<FindRow>(r.total + r.files.size)
        r.files.forEachIndexed { i, f ->
            val c = f.path in collapsed
            out.add(FindRow.Header(i, f.path, rel(root, f.path), f.matches.size, f.matches.size >= FindCommands.MAX_PER_FILE, c))
            if (!c) for (m in f.matches) out.add(FindRow.Match(i, m))
        }
        return out
    }

    /** Index of the header row that owns row [pos] (the sticky header); -1 when [pos] is out of range. */
    fun headerAt(rows: List<FindRow>, pos: Int): Int {
        if (pos < 0 || pos >= rows.size) return -1
        var i = pos
        while (i >= 0) { if (rows[i] is FindRow.Header) return i; i-- }
        return -1
    }

    /** [path] relative to [root] ("/srv/app" + "/srv/app/src/a.py" → "src/a.py"); unchanged when it isn't under it. */
    fun rel(root: String, path: String): String {
        val r = if (root.length > 1) root.trimEnd('/') else root
        if (r == "/") return path.removePrefix("/").ifEmpty { path }
        if (path.startsWith("$r/")) return path.substring(r.length + 1).ifEmpty { path }
        return path
    }

    /** The absolute path the editor opens ([path] as rg/grep printed it under the absolute [root]). */
    fun abs(root: String, path: String): String {
        if (path.startsWith("/")) return path
        val r = if (root.length > 1) root.trimEnd('/') else root
        return if (r == "/") "/$path" else "$r/$path"
    }

    /** "src/app/main.kt" → ("main.kt", "src/app"); a bare name has dir "". */
    fun split(rel: String): Pair<String, String> {
        val i = rel.lastIndexOf('/')
        return if (i < 0) rel to "" else rel.substring(i + 1) to rel.substring(0, i)
    }
}

/** How the reading of one search ended (the screen's own view; the exit status is separate). */
enum class FindEnd {
    /** The command exited by itself. */
    EXITED,
    /** The user tapped Stop (the channel was closed). */
    STOPPED,
    /** The 30 s client timer closed the channel. */
    TIMED_OUT,
    /** The 4 MiB output cap or the 2,000-match cap closed the channel. */
    CAPPED,
    /** The connection dropped mid-search. */
    LOST,
}

object FindOutcome {
    enum class Kind { RESULTS, NO_RESULTS, TIMEOUT, PERMISSION, NO_ENGINE, BAD_PATTERN, MISSING_FOLDER, LOST, FAILED }

    enum class Note {
        /** 2,000 matches shown — more exist (or the 4 MiB output cap was reached). */
        CAPPED,
        /** At least one file hit the 200-per-file limit. */
        PER_FILE_CAPPED,
        /** rg skips what .gitignore lists. */
        GITIGNORE,
        /** [Summary.skipped] paths weren't valid UTF-8 and were skipped. */
        SKIPPED_PATHS,
        /** [Summary.unreadable] files or folders couldn't be read (permission). */
        UNREADABLE,
        /** Stopped by the user: what was found so far. */
        STOPPED,
        /** Stopped after 30 s: what was found so far. */
        TIMED_OUT,
        /** The connection dropped: what was found so far. */
        LOST,
    }

    data class Summary(val kind: Kind, val engine: String, val total: Int, val files: Int, val notes: List<Note>, val skipped: Int,
                       val unreadable: Int, val detail: String?)

    /**
     * What the screen shows when a search is over. [r] = FindParser.parse(...); [exit] = the channel's exit status (null
     * when the screen closed it); [end] = why reading ended; [stderr] = the first ≤ 64 KiB of stderr.
     */
    fun summarize(r: FindResult, exit: Int?, end: FindEnd, stderr: String): Summary {
        val errLines = stderr.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        val unreadable = errLines.count { it.contains("Permission denied", ignoreCase = true) }
        val missing = errLines.any { it.contains("No such file or directory", ignoreCase = true) }
        val noEngine = exit == 127 || errLines.any { isNotFound(it) }
        val badPattern = errLines.any { isBadPattern(it) }
        val notes = ArrayList<Note>()
        val perFile = r.files.any { it.matches.size >= FindCommands.MAX_PER_FILE }
        if (r.total >= FindCommands.MAX_TOTAL || (r.capped && end == FindEnd.CAPPED)) notes.add(Note.CAPPED)
        if (perFile) notes.add(Note.PER_FILE_CAPPED)
        if (r.engine == "rg") notes.add(Note.GITIGNORE)
        if (r.skippedPaths > 0) notes.add(Note.SKIPPED_PATHS)
        if (unreadable > 0) notes.add(Note.UNREADABLE)
        val timedOut = end == FindEnd.TIMED_OUT || exit == 124
        when {
            end == FindEnd.STOPPED -> notes.add(Note.STOPPED)
            timedOut -> notes.add(Note.TIMED_OUT)
            end == FindEnd.LOST -> notes.add(Note.LOST)
        }
        val firstErr = errLines.firstOrNull { !it.contains("Permission denied", ignoreCase = true) }?.take(300)
        val kind = when {
            r.total > 0 -> Kind.RESULTS
            end == FindEnd.LOST -> Kind.LOST
            noEngine && end == FindEnd.EXITED -> Kind.NO_ENGINE
            badPattern -> Kind.BAD_PATTERN
            timedOut -> Kind.TIMEOUT
            end == FindEnd.STOPPED -> Kind.NO_RESULTS
            missing && (exit ?: 0) >= 2 && unreadable == 0 -> Kind.MISSING_FOLDER
            unreadable > 0 -> Kind.PERMISSION
            exit == 0 || exit == 1 -> Kind.NO_RESULTS
            exit == null -> Kind.NO_RESULTS
            else -> Kind.FAILED
        }
        val detail = when (kind) {
            Kind.BAD_PATTERN -> badPatternBlock(stderr) ?: firstErr ?: r.error // review-ux-0.5 N4 (1.0)
            Kind.FAILED -> firstErr ?: r.error
            else -> null
        }
        return Summary(kind, r.engine, r.total, r.files.size, notes, r.skippedPaths, unreadable, detail)
    }

    /**
     * review-ux-0.5 N4 (1.0, tools10): the bad-pattern message as the tool printed it, for a mono box — rg's "regex parse
     * error:" + the pattern line + the caret line + "error: …" (indentation kept, so the caret lines up), GNU grep's one
     * line. Stops at a blank line or the next "rg:" / "grep:" message; ≤ 8 lines and ≤ 600 chars; controls, bidi controls
     * and invisible characters show as U+FFFD (tab = a space). null when no line looks like a bad pattern.
     */
    internal fun badPatternBlock(stderr: String): String? {
        val lines = stderr.split('\n').map { it.removeSuffix("\r").trimEnd() }
        val i = lines.indexOfFirst { isBadPattern(it.trim()) }
        if (i < 0) return null
        val out = ArrayList<String>()
        var j = i
        while (j < lines.size && out.size < 8) {
            val l = lines[j]
            if (j > i && (l.isEmpty() || l.startsWith("rg:") || l.startsWith("grep:"))) break
            out.add(l); j++
        }
        val sb = StringBuilder()
        for (ch in out.joinToString("\n").take(600)) sb.append(when {
            ch == '\n' -> ch
            ch == '\t' -> ' '
            ch < ' ' || ch in '\u007f'..'\u009f' -> '\uFFFD'
            ch in '\u200b'..'\u200f' || ch in '\u2028'..'\u202e' || ch in '\u2060'..'\u2069' || ch == '\ufeff' -> '\uFFFD'
            else -> ch
        })
        return sb.toString().ifBlank { null }
    }

    /** "sh: rg: not found", "grep: command not found", "exec: grep: not found". */
    internal fun isNotFound(l: String): Boolean {
        val s = l.lowercase()
        return (s.contains("grep") || s.contains("rg:")) && (s.endsWith("not found") || s.contains("command not found"))
    }

    /** rg "regex parse error", GNU grep "Unmatched ( or \(", "Invalid regular expression", "Trailing backslash", … */
    internal fun isBadPattern(l: String): Boolean {
        val s = l.lowercase()
        return s.contains("regex parse error") || s.contains("unmatched") || s.contains("invalid regular expression") ||
            s.contains("trailing backslash") || s.contains("invalid preceding regular expression") ||
            s.contains("invalid content of \\{\\}") || s.contains("invalid range end") || s.contains("invalid character class") ||
            s.contains("unclosed") || s.contains("error parsing regex")
    }
}

/**
 * review-ux-0.5 N13 (1.0, tools10): where the editor selects a Find match — ed10's EditorLauncher.open(…, line, col, len)
 * (col 1-based, UTF-16 units, as FindMatch's offsets). A preview that starts with "…" is a window into a long line, so its
 * offsets aren't the line's own: then (and when no span was found) only the line is sent.
 */
object FindOpen {
    class Target(val line: Int, val col: Int?, val len: Int?)

    fun of(m: FindMatch): Target {
        val span = m.matchEnd - m.matchStart
        if (m.line <= 0 || span <= 0 || m.matchStart < 0 || m.preview.startsWith("…")) return Target(m.line, null, null)
        return Target(m.line, m.matchStart + 1, span)
    }
}

/**
 * The search's stdout as the reader thread receives it, capped at [cap] bytes (W-7: 4 MiB). One thread only (the reader).
 */
class FindBuffer(val cap: Int = FindCommands.MAX_OUTPUT) {
    private var buf = ByteArray(minOf(cap, 64 * 1024))
    var size = 0; private set
    /** The cap was reached and bytes were dropped. */
    var full = false; private set
    private var lastNl = -1

    /** Appends up to the cap; false once the cap is reached (the reader then closes the channel). */
    fun add(b: ByteArray, off: Int, len: Int): Boolean {
        if (full) return false
        val room = cap - size
        val n = minOf(len, room)
        if (n > 0) {
            if (size + n > buf.size) buf = buf.copyOf(minOf(cap, maxOf(buf.size * 2, size + n)))
            System.arraycopy(b, off, buf, size, n)
            for (i in size + n - 1 downTo size) if (buf[i] == '\n'.code.toByte()) { lastNl = i; break }
            size += n
        }
        if (n < len) { full = true; return false }
        return true
    }

    /** Everything up to and including the last line break (what a progressive parse may read). */
    fun completeLines(): ByteArray = if (lastNl < 0) ByteArray(0) else buf.copyOf(lastNl + 1)

    /** Every byte kept; when [full] the last line may be cut (the parser skips a cut line). */
    fun all(): ByteArray = buf.copyOf(size)
}

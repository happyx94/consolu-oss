package com.lulabs.consolu.core.ws

import com.lulabs.consolu.core.sftp.SftpPaths

/*
 * Consolu 0.5 — Find in folder (W-7, §3.3): rg when the server has it, else grep -rn, in ONE script; NUL-separated output.
 * Pure JVM. Lane ws-core05.
 *
 * Script (one line, run through WsQuote.wrap), user parts only as WsQuote.q words:
 *   t=; command -v timeout >/dev/null 2>&1 && t='timeout 30';
 *   if command -v rg >/dev/null 2>&1; then printf '@@engine rg\n'; W{ $t rg --no-config --null --line-number --column
 *     --no-heading --with-filename --color never --max-count 200 --max-columns 1000 --max-columns-preview [-F] [-i|-s|-S] [-w]
 *     [--hidden] [-g GLOB] -g '!.git' -e PATTERN -- ROOT };
 *   elif printf 'a\n' | grep -qZ a >/dev/null 2>&1; then printf '@@engine grep\n'; cd -- ROOT || exit 2; W{ $t grep -rnIZ -m 200
 *     [-F|-E] [-i] [-w] [--include=GLOB] [--exclude=.* --exclude-dir=.*] --exclude-dir=.git -e PATTERN -- . };
 *   else printf '@@engine grep-noz\n'; cd -- ROOT || exit 2; W{ $t grep -rnI -m 200 [-F|-E] [-i] [-w] -e PATTERN -- . }; fi
 *     (busybox: no -Z / --include / --exclude-dir — FindParser.NozFilter applies the glob, hidden and .git filters)
 *   W{ CMD } = sec-0.5 N-6 (1.0, contract rev 5): `{ CMD & p=$!; ` + [LogCommands.WATCH_TAIL] — Logs' stdin watchdog (the
 *     channel closing = EOF on fd 3 → kill "$p"), stderr NOT merged; it replaced `exec CMD`, so a stopped search ends on the
 *     server at once instead of at its next write. The app never sends EOF on a Find channel (it would stop the search).
 * Output: rg `path NUL line:col:text`, grep `relpath NUL line:text` (grep-noz: `relpath:line:text`, see [FindParser]).
 */

data class FindQuery(val root: String, val pattern: String, val regex: Boolean, val matchCase: Boolean?, val wholeWord: Boolean,
                     val includeGlob: String?, val includeHidden: Boolean)

/** rg-or-grep in one script; the first output line names the engine (§3.3). */
object FindCommands {
    /** W-7 limits. */
    const val MAX_TOTAL = 2_000
    const val MAX_PER_FILE = 200
    const val MAX_PREVIEW = 240
    const val MAX_OUTPUT = 4 shl 20
    const val TIMEOUT_MS = 35_000L // the server-side `timeout 30` fires first when the server has it
    const val MAX_PATTERN_BYTES = 1024
    const val MAX_GLOB_BYTES = 256

    fun search(q: FindQuery): WsCommand {
        val root = WsArgs.path(q.root, "folder")
        val pattern = WsQuote.checkArg(q.pattern, "pattern")
        if (pattern.toByteArray(Charsets.UTF_8).size > MAX_PATTERN_BYTES) throw WsArgError("pattern", "pattern is longer than $MAX_PATTERN_BYTES bytes")
        val glob = q.includeGlob?.takeIf { it.isNotEmpty() }?.let {
            WsQuote.checkArg(it, "glob")
            if (it.toByteArray(Charsets.UTF_8).size > MAX_GLOB_BYTES) throw WsArgError("glob", "include pattern is longer than $MAX_GLOB_BYTES bytes")
            it
        }
        val qp = WsQuote.q(pattern)
        val qr = WsQuote.q(root)

        val rg = StringBuilder("rg --no-config --null --line-number --column --no-heading --with-filename --color never ")
        rg.append("--max-count $MAX_PER_FILE --max-columns 1000 --max-columns-preview ")
        if (!q.regex) rg.append("-F ")
        rg.append(when (q.matchCase) { null -> "-S "; true -> "-s "; false -> "-i " })
        if (q.wholeWord) rg.append("-w ")
        if (q.includeHidden) rg.append("--hidden ")
        if (glob != null) rg.append("-g ").append(WsQuote.q(glob)).append(' ')
        rg.append("-g '!.git' -e ").append(qp).append(" -- ").append(qr)

        fun grepFlags(z: Boolean): String {
            val g = StringBuilder(if (z) "grep -rnIZ " else "grep -rnI ")
            g.append("-m $MAX_PER_FILE ")
            g.append(if (q.regex) "-E " else "-F ")
            val ci = when (q.matchCase) { null -> !hasUpper(pattern); true -> false; false -> true }
            if (ci) g.append("-i ")
            if (q.wholeWord) g.append("-w ")
            if (!z) {
                // a grep without -Z (busybox 1.37 on the bed + hop, measured by testbed05): it also lacks --include /
                // --exclude / --exclude-dir (each → rc 2 "unrecognized option"), so the glob, hidden and .git filters run in
                // FindParser instead (engine "grep-noz"). Those lines still cost output bytes (the 4 MiB cap).
                g.append("-e ").append(qp).append(" -- .")
                return g.toString()
            }
            if (glob != null) g.append(WsQuote.q("--include=$glob")).append(' ')
            if (!q.includeHidden) g.append("'--exclude=.?*' '--exclude-dir=.?*' ")
            // `cd -- ROOT` + operand ".": GNU grep matches --exclude-dir un-anchored against command-line operands too, so a
            // ROOT with a hidden component ("/home/u/.config") given as the operand would be skipped whole with '.*' (measured,
            // grep 3.11). After cd the only operand is ".", which '.?*' (2+ chars) never matches; an explicit operand also keeps
            // a grep that reads stdin without one (busybox) from waiting on the channel. Output paths are "./rel" (FindParser
            // joins them onto the root).
            g.append("--exclude-dir=.git -e ").append(qp).append(" -- .")
            return g.toString()
        }

        // N-6 (contract rev 5, tools10): every search runs under Logs' stdin watchdog ([LogCommands.watched]) instead of `exec`:
        // when Consolu closes the channel (Stop, the caps, the 31 s client timer, leaving the screen, a drop) sshd closes the
        // script's stdin, `read` returns and the search is killed at once — without it a stopped search on a server without
        // `timeout` ran until its next write (sec-0.5 N-6). stderr stays apart (no 2>&1: FindOutcome reads it); a background
        // list's own stdin is /dev/null, so rg/grep never read the channel. The client must never half-close stdin (sendEof):
        // that would kill the search at once (rev 3 R3's follow rule now covers Find too).
        val script = "t=; command -v timeout >/dev/null 2>&1 && t='timeout 30'; " +
            "if command -v rg >/dev/null 2>&1; then printf '@@engine rg\\n'; ${LogCommands.watchedNoMerge("\$t $rg")}; " +
            "elif printf 'a\\n' | grep -qZ a >/dev/null 2>&1; then printf '@@engine grep\\n'; cd -- $qr || exit 2; ${LogCommands.watchedNoMerge("\$t ${grepFlags(true)}")}; " +
            "else printf '@@engine grep-noz\\n'; cd -- $qr || exit 2; ${LogCommands.watchedNoMerge("\$t ${grepFlags(false)}")}; fi"
        return WsCommand(WsQuote.wrap(script), TIMEOUT_MS, MAX_OUTPUT, "find")
    }

    /** Smart case: the pattern has an upper-case letter. */
    internal fun hasUpper(s: String): Boolean = s.any { Character.isUpperCase(it) }
}

data class FindMatch(val path: String, val line: Int, val preview: String, val matchStart: Int, val matchEnd: Int)

data class FindResult(val engine: String /* "rg" | "grep" */, val files: List<FindFile>, val total: Int, val capped: Boolean,
                      val skippedPaths: Int, val error: String?)

data class FindFile(val path: String, val matches: List<FindMatch>)

object FindParser {
    /**
     * Parses the bytes of [FindCommands.search]. [exit]: 0 = matches, 1 = none (both fine), 2 = an error (rg/grep still print
     * the matches they found; [FindResult.error] = the first stderr lines), 124 = the server's `timeout 30` cut it (capped =
     * true, error says so), null = cut by the exec cap / timeout or closed by Stop (capped = true).
     * Paths that aren't valid UTF-8 are skipped and counted ([FindResult.skippedPaths]). Never throws.
     */
    fun parse(stdout: ByteArray, stderr: String, exit: Int?, q: FindQuery): FindResult {
        var pos = 0
        var engine = "grep"
        var noz = false
        // header line
        val nl = indexOf(stdout, '\n'.code.toByte(), 0)
        if (nl >= 0) {
            val head = String(stdout, 0, nl, Charsets.UTF_8)
            if (head.startsWith("@@engine ")) {
                when (head.substring(9).trim()) {
                    "rg" -> engine = "rg"
                    "grep" -> engine = "grep"
                    "grep-noz" -> { engine = "grep"; noz = true }
                }
                pos = nl + 1
            }
        }
        val files = LinkedHashMap<String, MutableList<FindMatch>>()
        var total = 0
        var capped = false
        var skipped = 0
        val skippedSet = HashSet<String>()
        val matcher = MatchFinder(q)
        val nozFilter = NozFilter(q)
        val rg = engine == "rg"

        while (pos < stdout.size) {
            val eol = indexOf(stdout, '\n'.code.toByte(), pos).let { if (it < 0) stdout.size else it }
            val lineEnd = eol
            val pathBytes: ByteArray
            val restStart: Int
            if (!noz) {
                val nul = indexOf(stdout, 0, pos)
                if (nul < 0 || nul > lineEnd) {
                    // not a match line (a warning on stdout, or a cut last line)
                    pos = eol + 1; continue
                }
                pathBytes = stdout.copyOfRange(pos, nul)
                restStart = nul + 1
            } else {
                // grep without -Z: `path:line:text` — take the FIRST `:<digits>:` (a path holding ":<digits>:" is misread;
                // documented fallback, busybox grep only)
                var k = pos; var found = -1; var numEnd = -1
                while (k < lineEnd) {
                    if (stdout[k] == ':'.code.toByte()) {
                        var j = k + 1
                        while (j < lineEnd && stdout[j] in '0'.code.toByte()..'9'.code.toByte()) j++
                        if (j > k + 1 && j < lineEnd && stdout[j] == ':'.code.toByte()) { found = k; numEnd = j; break }
                    }
                    k++
                }
                if (found < 0) { pos = eol + 1; continue }
                pathBytes = stdout.copyOfRange(pos, found)
                restStart = found + 1
                @Suppress("UNUSED_VARIABLE") val unused = numEnd
            }
            // line number (and rg's column)
            var j = restStart
            var lineNo = 0L
            while (j < lineEnd && stdout[j] in '0'.code.toByte()..'9'.code.toByte()) { lineNo = lineNo * 10 + (stdout[j] - '0'.code.toByte()); if (lineNo > Int.MAX_VALUE) break; j++ }
            if (j == restStart || j >= lineEnd + 1 || (j < lineEnd && stdout[j] != ':'.code.toByte())) { pos = eol + 1; continue }
            j++ // ':'
            var col = -1L
            if (rg) {
                val c0 = j
                var c = 0L
                while (j < lineEnd && stdout[j] in '0'.code.toByte()..'9'.code.toByte()) { c = c * 10 + (stdout[j] - '0'.code.toByte()); if (c > Int.MAX_VALUE) break; j++ }
                if (j > c0 && j < lineEnd && stdout[j] == ':'.code.toByte()) { col = c; j++ } else j = c0
            }
            val textBytes = stdout.copyOfRange(minOf(j, lineEnd), lineEnd)
            pos = eol + 1
            // a cut stream (exec cap / Stop) ends in a partial line: drop it
            if (eol >= stdout.size && exit == null) break

            val rel = SftpPaths.decode(pathBytes)
            // grep-noz: the filters busybox grep can't apply (.git always; hidden components unless includeHidden; the glob)
            if (noz && !nozFilter.keep(rel)) continue
            // grep runs after `cd -- ROOT` with operand ".": its paths are relative to the root ("./x"; "x" tolerated)
            val path = if (rg || rel.startsWith("/") || rel.isEmpty()) rel else joinRoot(q.root, rel)
            if (SftpPaths.hasEscapes(path) || rel.isEmpty()) {
                if (skippedSet.add(path)) skipped++
                continue
            }
            if (total >= FindCommands.MAX_TOTAL) { capped = true; break }
            val list = files.getOrPut(path) { ArrayList() }
            if (list.size >= FindCommands.MAX_PER_FILE) { capped = true; continue }
            // the column rg gives is a 1-based BYTE offset into the line: map it to a char index
            val text = String(textBytes, Charsets.UTF_8).trimEnd('\r').let { if (rg) RG_CUT_TAIL.replace(it, "") else it }
            val colChar = if (col > 0) charIndexOfByte(textBytes, (col - 1).toInt()) else -1
            list.add(matcher.match(path, lineNo.toInt(), text, colChar))
            total++
        }
        if (pos < stdout.size && total >= FindCommands.MAX_TOTAL) capped = true
        var error: String? = null
        when {
            exit == 124 -> { capped = true; error = "Stopped after 30 s" }
            exit == null -> capped = true
            exit >= 2 -> error = stderr.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.take(3).joinToString("\n")
                .ifEmpty { "Search failed (exit $exit)" }.take(400)
        }
        return FindResult(engine, files.map { (p, m) -> FindFile(p, m) }, total, capped, skipped, error)
    }

    /**
     * rg's `--max-columns-preview` tail on a line longer than 1,000 columns (measured, rg 14.1: " [... 1 more match]"; also
     * " [... omitted end of long line]"). Stripped; when the match lies past the preview there is no highlight (0, 0).
     */
    private val RG_CUT_TAIL = Regex(" \\[\\.\\.\\. (?:omitted end of long line|\\d+ more match(?:es)?)]$")

    private fun indexOf(b: ByteArray, v: Byte, from: Int): Int {
        var i = from
        while (i < b.size) { if (b[i] == v) return i; i++ }
        return -1
    }

    private fun indexOf(b: ByteArray, v: Int, from: Int): Int = indexOf(b, v.toByte(), from)

    /**
     * The grep-noz filters (busybox grep has no --include / --exclude / --exclude-dir): drops paths with a `.git` component,
     * paths with a hidden component (a name of 2+ chars starting with '.', like GNU's `'.?*'` excludes) unless includeHidden,
     * and — with a glob — files whose base name (or, for a glob holding '/', whose root-relative path) doesn't match it
     * (`*` `?` `[…]` `[!…]`; '/' never matched by a wildcard). [rel] is grep's path ("./a/b" or "a/b").
     */
    internal class NozFilter(q: FindQuery) {
        private val hidden = q.includeHidden
        private val glob = q.includeGlob?.takeIf { it.isNotEmpty() }
        private val globRe: Regex? = glob?.let { globToRegex(it) }

        fun keep(rel: String): Boolean {
            var r = rel
            while (r.startsWith("./")) r = r.substring(2)
            val parts = r.split('/').filter { it.isNotEmpty() && it != "." }
            for (p in parts) {
                if (p == ".git") return false
                if (!hidden && p.length >= 2 && p[0] == '.' && p != "..") return false
            }
            val re = globRe ?: return true
            val subject = if (glob!!.contains('/')) parts.joinToString("/") else (parts.lastOrNull() ?: "")
            return re.matches(subject)
        }
    }

    /** fnmatch-style glob → Regex (no FNM_PERIOD); an unclosed '[' is a literal. */
    internal fun globToRegex(g: String): Regex {
        val sb = StringBuilder()
        var i = 0
        while (i < g.length) {
            val c = g[i]
            when (c) {
                '*' -> sb.append("[^/]*")
                '?' -> sb.append("[^/]")
                '[' -> {
                    var j = i + 1
                    if (j < g.length && (g[j] == '!' || g[j] == '^')) j++
                    if (j < g.length && g[j] == ']') j++
                    while (j < g.length && g[j] != ']') j++
                    if (j >= g.length) { sb.append("\\["); i++; continue }
                    var body = g.substring(i + 1, j)
                    val neg = body.startsWith("!") || body.startsWith("^")
                    if (neg) body = body.substring(1)
                    val esc = StringBuilder()
                    for (ch in body) { if (ch == '\\' || ch == '[' || ch == ']' || ch == '&' || ch == '~' || ch == '|') esc.append('\\'); esc.append(ch) }
                    sb.append('[').append(if (neg) "^/" else "").append(esc).append(']')
                    i = j
                }
                else -> sb.append(Regex.escape(c.toString()))
            }
            i++
        }
        return try { Regex(sb.toString()) } catch (e: Exception) { Regex(Regex.escape(g)) }
    }

    /** root + "/" + rel, without "./" and without a doubled slash. */
    internal fun joinRoot(root: String, rel: String): String {
        var r = rel
        while (r.startsWith("./")) r = r.substring(2)
        val base = root.trimEnd('/')
        return if (base.isEmpty()) "/$r" else "$base/$r"
    }

    /** Char index in the decoded string of the UTF-8 byte offset [byteOff] (clamped). */
    internal fun charIndexOfByte(b: ByteArray, byteOff: Int): Int {
        if (byteOff <= 0) return 0
        val n = minOf(byteOff, b.size)
        return String(b, 0, n, Charsets.UTF_8).length
    }

    /**
     * Finds the match span in a line on the phone (W-7 "match kept in view"): rg's column when given, else a literal
     * (case-folded when the search was case-insensitive) or java.util.regex search with the same case/word flags; when no
     * span is found (an rg/grep regex Java can't read) the span is 0..0 and the preview starts at the line start.
     */
    internal class MatchFinder(private val q: FindQuery) {
        private val ci: Boolean = when (q.matchCase) { null -> !FindCommands.hasUpper(q.pattern); true -> false; false -> true }
        private val re: Regex? = try {
            val opts = HashSet<RegexOption>()
            if (ci) opts.add(RegexOption.IGNORE_CASE)
            val body = if (q.regex) q.pattern else Regex.escape(q.pattern)
            Regex(if (q.wholeWord) "(?<![\\p{L}\\p{N}_])(?:$body)(?![\\p{L}\\p{N}_])" else body, opts)
        } catch (e: Exception) { null }

        fun match(path: String, line: Int, text: String, colChar: Int): FindMatch {
            var s = -1; var e = -1
            val r = re
            if (r != null) {
                val from = if (colChar in 0..text.length) colChar else 0
                val m = try { r.find(text, from) ?: if (from > 0) r.find(text, 0) else null } catch (x: Exception) { null }
                if (m != null && m.range.last >= m.range.first) { s = m.range.first; e = m.range.last + 1 }
            }
            if (s < 0 && colChar in 0 until text.length) { s = colChar; e = colChar }
            return preview(path, line, text, s, e)
        }

        private fun preview(path: String, line: Int, text: String, s: Int, e: Int): FindMatch {
            val max = FindCommands.MAX_PREVIEW
            if (s < 0) {
                val p = if (text.length <= max) text else cut(text, 0, max - 1)
                return FindMatch(path, line, p, 0, 0)
            }
            if (text.length <= max) return FindMatch(path, line, text, s, e)
            // keep the match in view: start ~40 chars before it, never splitting a surrogate pair; the window leaves room
            // for both "…" so the whole preview stays ≤ MAX_PREVIEW chars
            val win = max - 2
            var start = maxOf(0, s - 40)
            val matchLen = e - s
            if (matchLen > win - 40) start = s
            var end = minOf(text.length, start + win)
            if (end - start < win) start = maxOf(0, end - win)
            if (start > 0 && Character.isLowSurrogate(text[start])) start++
            if (end < text.length && end > 0 && Character.isHighSurrogate(text[end - 1])) end--
            val pre = if (start > 0) "…" else ""
            val post = if (end < text.length) "…" else ""
            val body = text.substring(start, end)
            val ms = (s - start + pre.length).coerceIn(0, pre.length + body.length)
            val me = (minOf(e, end) - start + pre.length).coerceIn(ms, pre.length + body.length)
            return FindMatch(path, line, pre + body + post, ms, me)
        }

        private fun cut(t: String, a: Int, b: Int): String {
            var end = b
            if (end < t.length && end > 0 && Character.isHighSurrogate(t[end - 1])) end--
            return t.substring(a, end) + if (end < t.length) "…" else ""
        }
    }
}

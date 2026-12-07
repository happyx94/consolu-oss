package com.lulabs.consolu.core.ws

/*
 * Consolu 0.5 — log viewer core (W-8, §3.4): follow commands, line splitting, ring buffer, level detection, filter.
 * LogSource itself lives in LogSource.kt (C10's seam, byte-compatible). Pure JVM. Lane ws-core05.
 *
 * Follow scripts (one line each, through WsQuote.wrap; stderr merged into stdout with 2>&1 so messages arrive in order):
 *   file    : guard lines (@@ws missing / isdir / noread), then `tail -n N -F -- '<path>'` (`-f` when a 0.2 s probe shows
 *             the server's tail has no -F), `sudo -n sh -c …` for "Read with sudo" (W-3)
 *   journal : `journalctl --no-pager -o short-iso -n N -f [-u '<unit>']`
 *   docker  : `docker logs --tail N -f --timestamps -- '<name>'`
 *   each follow runs under the stdin watcher (see [LogCommands.follow]): closing the channel ends it on the server.
 * The first line can be a marker `@@ws <word>` ([LogMarker]); everything else is log text for [LogLineSplitter].
 */

/** For RawChannelRequest.Exec; timeoutMs = 0 (until closed). */
object LogCommands {
    /** W-8: backlog choices 100 / 500 / 2,000 (default 500); Resume = 0. */
    const val DEFAULT_BACKLOG = 500
    const val MAX_BACKLOG = 10_000

    /**
     * The follow runs in the background and a watcher waits for the channel's stdin to end: when Consolu closes the channel
     * (or the connection drops), sshd closes the command's stdin, `read` returns and the watcher kills the follow. Without
     * it a QUIET follow (an idle file, `journalctl -f` on a silent unit) outlives the closed non-PTY channel forever — it would
     * only die at its next write (testbed05 F4, measured 21:12 UTC on the bed: 1 and 5 processes left). fd 3 carries the
     * channel's stdin into the watcher (a background list's own stdin is /dev/null in sh). `wait` returns the follow's exit
     * status, so a follow that ends by itself (docker logs -f of a container that stops) still ends the channel with it — and
     * then the script kills its own watcher (`$w`), so no `read` lingers and a later `kill "$p"` can never hit a reused pid.
     * Both kills are quoted (`kill "$p"`, `kill "$w"`: contract §3.0 / sec-0.5 N-2).
     */
    private fun watched(follow: String): String = "{ $follow 2>&1 & p=\$!; $WATCH_TAIL"

    /**
     * N-6 (rev 5, tools10): the same watchdog for Find's search, with stderr NOT merged (FindOutcome reads the search's own
     * stderr for bad patterns / permissions). Same text after `p=$!; ` ([WATCH_TAIL]), so one reviewed form serves both.
     */
    internal fun watchedNoMerge(cmd: String): String = "{ $cmd & p=\$!; $WATCH_TAIL"

    /** The watcher text every follow carries (for tests and the allow-list check). */
    internal const val WATCH_TAIL = "{ read -r x <&3; kill \"\$p\"; } >/dev/null 2>&1 & w=\$!; wait \"\$p\"; r=\$?; kill \"\$w\" 2>/dev/null; exit \$r; } 3<&0"

    fun follow(src: LogSource, backlog: Int): WsCommand {
        val n = WsArgs.count(backlog, 0, MAX_BACKLOG, "lines")
        return when (src) {
            is LogSource.File -> {
                val q = WsQuote.q(WsArgs.path(src.path))
                val script = "if [ ! -e $q ]; then printf '@@ws missing\\n'; exit 3; fi; " +
                    "if [ -d $q ]; then printf '@@ws isdir\\n'; exit 5; fi; " +
                    "if [ ! -r $q ]; then printf '@@ws noread\\n'; exit 4; fi; " +
                    "f=-F; if command -v timeout >/dev/null 2>&1; then timeout 0.2 tail -n 0 -F -- /dev/null >/dev/null 2>&1; " +
                    "[ \$? -eq 1 ] && f=-f; fi; " +
                    watched("tail -n $n \$f -- $q")
                WsCommand(WsQuote.wrap(script, sudo = src.sudo), 0L, 0, if (src.sudo) "log file (sudo)" else "log file")
            }
            is LogSource.Journal -> {
                val u = src.unit?.let { " -u " + WsQuote.q(WsArgs.unit(it)) } ?: ""
                val script = "command -v journalctl >/dev/null 2>&1 || { printf '@@ws nojournal\\n'; exit 3; }; " +
                    watched("journalctl --no-pager -o short-iso -n $n -f$u")
                WsCommand(WsQuote.wrap(script), 0L, 0, if (src.unit != null) "journal unit" else "journal")
            }
            is LogSource.Docker -> {
                val c = WsQuote.q(WsArgs.container(src.container))
                val script = "command -v docker >/dev/null 2>&1 || { printf '@@ws nodocker\\n'; exit 3; }; " +
                    watched("docker logs --tail $n -f --timestamps -- $c")
                WsCommand(WsQuote.wrap(script), 0L, 0, "container log")
            }
        }
    }

    /** Additive: the marker a follow script prints instead of log text, or null for an ordinary line. */
    fun marker(line: String): LogMarker? = when (line.trimEnd()) {
        "@@ws missing" -> LogMarker.MISSING
        "@@ws isdir" -> LogMarker.IS_DIR
        "@@ws noread" -> LogMarker.NO_READ
        "@@ws nojournal" -> LogMarker.NO_JOURNAL
        "@@ws nodocker" -> LogMarker.NO_DOCKER
        else -> null
    }

    /**
     * Additive: a plain-words class for a docker/journal/sudo error line that ended the follow (the UI shows its sentence,
     * W-3), or null. Fixed substrings of the tools' C-locale messages.
     */
    fun errorOf(line: String): LogMarker? {
        val l = line.lowercase()
        return when {
            "permission denied" in l && "docker" in l -> LogMarker.DOCKER_NO_PERMISSION
            "cannot connect to the docker daemon" in l || "is the docker daemon running" in l ||
                "failed to connect to the docker api" in l -> LogMarker.DOCKER_DOWN
            "no such container" in l -> LogMarker.NO_SUCH_CONTAINER
            "sudo: a password is required" in l || "sudo: a terminal is required" in l -> LogMarker.SUDO_NEEDS_PASSWORD
            else -> null
        }
    }
}

/** Additive (ws-core05): why a follow produced no log (first-line marker or a recognised error line). */
enum class LogMarker { MISSING, IS_DIR, NO_READ, NO_JOURNAL, NO_DOCKER, DOCKER_NO_PERMISSION, DOCKER_DOWN, NO_SUCH_CONTAINER, SUDO_NEEDS_PASSWORD }

/**
 * Splits a byte stream into lines (CR/LF/CRLF), strips ANSI/VT sequences, cuts > 8 KiB lines, U+FFFD for bad UTF-8.
 * [maxLine] counts UTF-16 chars of the stripped line (a cut never splits a surrogate pair); a cut line ends with "…" and the
 * rest up to the next line break is dropped. Escape sequences that never end are dropped up to the next line break (a CSI
 * after 64 chars, a string — OSC/DCS/APC/PM/SOS — after 4,096). C0 controls except TAB, DEL and C1 controls are dropped.
 * Not thread-safe: one reader thread feeds it.
 */
class LogLineSplitter(val maxLine: Int = 8192) {
    private val sb = StringBuilder()
    private var cut = false
    private var pendingCR = false
    // UTF-8 decoder state
    private var need = 0
    private var cp = 0
    private var lower = 0x80
    private var upper = 0xBF
    // escape state
    private var esc = NONE
    private var escLen = 0

    fun feed(b: ByteArray, off: Int, len: Int, out: (String) -> Unit) {
        var i = off
        val end = off + len
        while (i < end) {
            val x = b[i].toInt() and 0xFF
            if (need == 0) {
                when {
                    x < 0x80 -> onCp(x, out)
                    x in 0xC2..0xDF -> { need = 1; cp = x and 0x1F; lower = 0x80; upper = 0xBF }
                    x in 0xE0..0xEF -> {
                        need = 2; cp = x and 0x0F
                        lower = if (x == 0xE0) 0xA0 else 0x80; upper = if (x == 0xED) 0x9F else 0xBF
                    }
                    x in 0xF0..0xF4 -> {
                        need = 3; cp = x and 0x07
                        lower = if (x == 0xF0) 0x90 else 0x80; upper = if (x == 0xF4) 0x8F else 0xBF
                    }
                    else -> onCp(0xFFFD, out)
                }
                i++
            } else {
                if (x in lower..upper) {
                    cp = (cp shl 6) or (x and 0x3F); lower = 0x80; upper = 0xBF
                    need--
                    if (need == 0) onCp(cp, out)
                    i++
                } else {
                    need = 0
                    onCp(0xFFFD, out) // maximal subpart replaced; reprocess this byte
                }
            }
        }
    }

    fun flush(out: (String) -> Unit) {
        if (need > 0) { need = 0; onCp(0xFFFD, out) }
        esc = NONE; escLen = 0
        pendingCR = false
        if (sb.isNotEmpty() || cut) emit(out)
    }

    private fun emit(out: (String) -> Unit) {
        val s = if (cut) sb.toString() + "…" else sb.toString()
        sb.setLength(0); cut = false
        out(s)
    }

    private fun lineBreak(out: (String) -> Unit) {
        esc = NONE; escLen = 0
        emit(out)
    }

    private fun onCp(c: Int, out: (String) -> Unit) {
        if (pendingCR) { pendingCR = false; if (c == 0x0A) return }
        if (c == 0x0D) { lineBreak(out); pendingCR = true; return }
        if (c == 0x0A) { lineBreak(out); return }
        when (esc) {
            ESC -> {
                when {
                    c == '['.code -> { esc = CSI; escLen = 0 }
                    c == ']'.code || c == 'P'.code || c == 'X'.code || c == '^'.code || c == '_'.code -> { esc = STR; escLen = 0 }
                    c in 0x20..0x2F -> { esc = INTER; escLen = 0 }
                    c in 0x30..0x7E -> esc = NONE
                    c == 0x1B -> {}
                    else -> { esc = NONE; text(c) }
                }
                return
            }
            INTER -> {
                when {
                    c in 0x20..0x2F -> { if (++escLen > 16) esc = NONE }
                    c in 0x30..0x7E -> esc = NONE
                    else -> { esc = NONE; text(c) }
                }
                return
            }
            CSI -> {
                when {
                    c in 0x30..0x3F || c in 0x20..0x2F -> { if (++escLen > 64) esc = DROP }
                    c in 0x40..0x7E -> esc = NONE
                    c == 0x1B -> esc = ESC
                    else -> { esc = NONE; text(c) }
                }
                return
            }
            STR -> {
                when (c) {
                    0x07, 0x9C -> esc = NONE
                    0x1B -> esc = STR_ESC
                    else -> if (++escLen > 4096) esc = DROP
                }
                return
            }
            STR_ESC -> {
                esc = if (c == '\\'.code) NONE else STR
                if (esc == STR && ++escLen > 4096) esc = DROP
                return
            }
            DROP -> return // an escape that never ended: drop to the next line break
        }
        text(c)
    }

    private fun text(c0: Int) {
        var c = c0
        when {
            c == 0x1B -> { esc = ESC; return }
            c == 0x9B -> { esc = CSI; escLen = 0; return }
            c == 0x9D || c == 0x90 || c == 0x98 || c == 0x9E || c == 0x9F -> { esc = STR; escLen = 0; return }
            c == 0x09 -> {}
            c < 0x20 || c == 0x7F || c in 0x80..0x9F -> return
            // sec-0.5 N-3: bidi controls (embeddings/overrides, isolates, LRM/RLM, ALM) can make a server line reorder itself
            // on screen (spoof a path or a level); dropped like WorkspaceEntry.typeable refuses them
            c in 0x202A..0x202E || c in 0x2066..0x2069 || c == 0x200E || c == 0x200F || c == 0x061C -> return
            // sec-vc32 NIT 2 (tools10): LINE/PARAGRAPH SEPARATOR would break one log row into two on screen, and the invisible
            // ZERO WIDTH SPACE / WORD JOINER / ZWNBSP (BOM) can hide or glue text — each becomes a plain space (not dropped, so
            // the words either side stay apart)
            c == 0x2028 || c == 0x2029 || c == 0x200B || c == 0x2060 || c == 0xFEFF -> c = 0x20
        }
        if (cut) return
        val n = if (c >= 0x10000) 2 else 1
        if (sb.length + n > maxLine) { cut = true; return }
        sb.appendCodePoint(c)
    }

    private companion object {
        const val NONE = 0; const val ESC = 1; const val CSI = 2; const val STR = 3; const val STR_ESC = 4; const val INTER = 5; const val DROP = 6
    }
}

/**
 * Keeps the newest lines: ≤ [maxLines] AND ≤ [maxBytes] (UTF-8 bytes of each line + 1 for its line break); the oldest are
 * dropped and counted in [dropped]. Thread-safe (the reader thread adds, the UI thread snapshots).
 */
class LogRing(val maxLines: Int = 10_000, val maxBytes: Int = 4 shl 20) {
    private val lines = ArrayDeque<String>()
    private val sizes = ArrayDeque<Int>()
    private var bytes = 0L
    private var droppedCount = 0L
    private var addedCount = 0L

    fun add(line: String) {
        val n = utf8Len(line) + 1
        synchronized(this) {
            lines.addLast(line); sizes.addLast(n); bytes += n; addedCount++
            while (lines.size > maxLines || (bytes > maxBytes && lines.size > 1)) {
                lines.removeFirst(); bytes -= sizes.removeFirst(); droppedCount++
            }
        }
    }

    val size: Int get() = synchronized(this) { lines.size }
    val dropped: Long get() = synchronized(this) { droppedCount }

    /** Additive: every line ever added (dropped + kept), for the "N new lines ↓" pill. */
    val added: Long get() = synchronized(this) { addedCount }

    /** Additive: current byte total ([maxBytes] accounting). */
    val bytesUsed: Long get() = synchronized(this) { bytes }

    fun snapshot(): List<String> = synchronized(this) { ArrayList(lines) }

    /** Additive: empties the ring (counters kept). */
    fun clear() = synchronized(this) { lines.clear(); sizes.clear(); bytes = 0 }

    private fun utf8Len(s: String): Int {
        var n = 0; var i = 0
        while (i < s.length) {
            val c = s[i]
            when {
                c.code < 0x80 -> n += 1
                c.code < 0x800 -> n += 2
                Character.isHighSurrogate(c) && i + 1 < s.length && Character.isLowSurrogate(s[i + 1]) -> { n += 4; i++ }
                else -> n += 3
            }
            i++
        }
        return n
    }
}

enum class LogLevel { ERROR, WARN, INFO, DEBUG, NONE }

/**
 * Fixed keyword detection (no user regex): the FIRST whole word (letters only, case-insensitive) among the first 200 chars
 * that is a level keyword decides — error/err/fatal/crit/critical/emerg/emergency/alert/panic/severe → ERROR, warn/warning →
 * WARN, info/notice/information → INFO, debug/trace/verbose/dbg → DEBUG; else NONE. "errors", "stderr", "information_schema"
 * are not keywords (whole words only; '_' and digits join a word).
 */
object LogLevels {
    const val SCAN = 200
    private val WORDS: Map<String, LogLevel> = buildMap {
        for (w in listOf("error", "err", "fatal", "crit", "critical", "emerg", "emergency", "alert", "panic", "severe")) put(w, LogLevel.ERROR)
        for (w in listOf("warn", "warning")) put(w, LogLevel.WARN)
        for (w in listOf("info", "notice", "information")) put(w, LogLevel.INFO)
        for (w in listOf("debug", "trace", "verbose", "dbg")) put(w, LogLevel.DEBUG)
    }

    fun of(line: String): LogLevel {
        val n = minOf(line.length, SCAN)
        var i = 0
        while (i < n) {
            val c = line[i]
            if (isWordChar(c)) {
                val s = i
                while (i < line.length && isWordChar(line[i])) i++
                val len = i - s
                if (len in 3..11) {
                    val w = line.substring(s, i)
                    if (w.all { it in 'a'..'z' || it in 'A'..'Z' }) WORDS[w.lowercase()]?.let { return it }
                }
                continue
            }
            i++
        }
        return LogLevel.NONE
    }

    private fun isWordChar(c: Char) = c.isLetterOrDigit() || c == '_'
}

object LogFilter {
    /**
     * [needle] = literal substring ("" = any; case-insensitive unless [matchCase]); [levels] = the level chips that are on
     * (empty = no level filter). Both must pass.
     */
    fun matches(line: String, needle: String, matchCase: Boolean, levels: Set<LogLevel>): Boolean {
        if (levels.isNotEmpty() && LogLevels.of(line) !in levels) return false
        if (needle.isEmpty()) return true
        return if (matchCase) line.contains(needle) else line.contains(needle, ignoreCase = true)
    }
}

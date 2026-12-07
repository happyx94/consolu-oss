package com.lulabs.consolu.ui.logs.model

import com.lulabs.consolu.core.ws.LogFilter
import com.lulabs.consolu.core.ws.LogLevel
import com.lulabs.consolu.core.ws.LogLevels
import com.lulabs.consolu.core.ws.LogMarker

/*
 * Consolu 0.5 "Workspace" — log viewer (W-8), lane tools05: the screen's pure logic. No android.* (tests:
 * test/jvm/tools05/LogModelTest.kt, perf numbers in the QA captures).
 *  - [LogSep]: the "Resumed" separator line (a NUL-prefixed sentinel: LogLineSplitter drops every C0 control, so no
 *    server line can ever look like one).
 *  - [LogFollow]: Follow / scrolled-up ("N new lines ↓" pill) / Pause state machine.
 *  - [LogWindow]: the filtered rows the list shows (filter + Aa + level chips over core/ws LogRing lines), updated
 *    incrementally from the reader's batches (append + head drops in step with the ring), full refilter on a filter change.
 *  - [LogEnd]: why a follow stopped, in words the screen localizes.
 */

object LogSep {
    const val PREFIX = "\u0000consolu-resumed:"
    fun line(atMs: Long): String = PREFIX + atMs
    fun isSep(s: String): Boolean = s.startsWith(PREFIX)
    fun time(s: String): Long? = if (isSep(s)) s.substring(PREFIX.length).toLongOrNull() else null
}

class LogFollow {
    enum class Mode { FOLLOW, SCROLLED, PAUSED }

    var mode = Mode.FOLLOW; private set
    /** Lines that arrived while scrolled up or paused (the pill / status count). */
    var unseen = 0L; private set

    /** What the list should do after [onLines]. */
    enum class Act { SCROLL_TO_END, KEEP_POSITION, NONE }

    /** [n] new lines reached the window (after the filter). */
    fun onLines(n: Int): Act = when (mode) {
        Mode.FOLLOW -> Act.SCROLL_TO_END
        Mode.SCROLLED -> { unseen += n; Act.KEEP_POSITION }
        Mode.PAUSED -> { unseen += n; Act.NONE }
    }

    /** The user scrolled; [atBottom] = the last row is fully in view. */
    fun onScroll(atBottom: Boolean) {
        when (mode) {
            Mode.FOLLOW -> if (!atBottom) mode = Mode.SCROLLED
            Mode.SCROLLED -> if (atBottom) { mode = Mode.FOLLOW; unseen = 0 }
            Mode.PAUSED -> {}
        }
    }

    fun pause() { if (mode != Mode.PAUSED) { mode = Mode.PAUSED; unseen = 0 } }

    /** Follow again (the Follow button, the pill, Resume): back to the newest line. */
    fun follow() { mode = Mode.FOLLOW; unseen = 0 }

    /**
     * dev-emu-vc36 N10: a filter change while scrolled up re-counts the new lines for the new filter ([n] = the shown rows
     * that arrived since the list left the newest line), so lines that came in under a filter matching nothing still count
     * once the filter is cleared. Only while scrolled; paused / following keep their own count.
     */
    fun recount(n: Long) { if (mode == Mode.SCROLLED) unseen = maxOf(0L, n) }

    /**
     * review-sec-vc37 NIT 1 (1.0): the batch overflowed and the window was rebuilt from the ring. Scrolled up, the count is
     * re-taken from the shown rows since the list left the newest line ([shownSince] = window.countFrom(sinceSeq)) — the
     * [raw] batch count includes lines the filter hides and lines the ring already dropped; else the raw count as before.
     */
    fun onOverflow(raw: Int, shownSince: Long): Act =
        if (mode == Mode.SCROLLED) { recount(shownSince); Act.KEEP_POSITION } else onLines(raw)

    /** The pill shows only when scrolled up with new lines below. */
    val pill: Long get() = if (mode == Mode.SCROLLED) unseen else 0
    val rendering: Boolean get() = mode != Mode.PAUSED
}

/** One shown row: [seq] = its place in the stream (ring.added − 1 when it arrived). */
class LogItem(val seq: Long, val text: String, val level: LogLevel) {
    val sep: Boolean get() = LogSep.isSep(text)
}

class LogWindow {
    var needle = ""; private set
    var matchCase = false; private set
    var levels: Set<LogLevel> = emptySet(); private set
    private val items = ArrayList<LogItem>()
    /** Highest seq offered so far (shown or filtered out). */
    var lastSeq = -1L; private set

    val size: Int get() = items.size
    operator fun get(i: Int): LogItem = items[i]
    val filtering: Boolean get() = needle.isNotEmpty() || levels.isNotEmpty()

    fun setFilter(needle: String, matchCase: Boolean, levels: Set<LogLevel>): Boolean {
        val changed = needle != this.needle || matchCase != this.matchCase || levels != this.levels
        this.needle = needle; this.matchCase = matchCase; this.levels = levels.toSet()
        return changed
    }

    private fun accept(text: String): LogItem? {
        if (LogSep.isSep(text)) return LogItem(-1, text, LogLevel.NONE)
        val lv = LogLevels.of(text)
        if (levels.isNotEmpty() && lv !in levels) return null
        if (needle.isNotEmpty() && !LogFilter.matches(text, needle, matchCase, emptySet())) return null
        return LogItem(-1, text, lv)
    }

    /** Result of one update: rows removed from the top, rows appended at the end. */
    data class Delta(val removedHead: Int, val appended: Int)

    /**
     * Appends the batch ([seqs][i] belongs to [lines][i], ascending) and drops rows the ring no longer holds
     * ([firstKept] = the ring's oldest seq = added − size). Lines at or below [lastSeq] are ignored (no duplicates).
     */
    fun append(seqs: LongArray, lines: List<String>, count: Int, firstKept: Long): Delta {
        var appended = 0
        for (i in 0 until count) {
            val s = seqs[i]
            if (s <= lastSeq) continue
            lastSeq = s
            if (s < firstKept) continue
            val it = accept(lines[i]) ?: continue
            items.add(LogItem(s, it.text, it.level)); appended++
        }
        val removed = dropBefore(firstKept)
        return Delta(removed, appended)
    }

    /** Drops rows older than [firstKept] (in step with the ring); returns how many. */
    fun dropBefore(firstKept: Long): Int {
        var k = 0
        while (k < items.size && items[k].seq < firstKept) k++
        if (k > 0) items.subList(0, k).clear()
        return k
    }

    /** Rebuilds from the ring's lines ([snapshot][0] has seq [firstSeq]) after a filter change or a pause. */
    fun refill(snapshot: List<String>, firstSeq: Long) {
        items.clear()
        for ((i, l) in snapshot.withIndex()) {
            val it = accept(l) ?: continue
            items.add(LogItem(firstSeq + i, it.text, it.level))
        }
        lastSeq = maxOf(lastSeq, firstSeq + snapshot.size - 1)
    }

    /** Shown rows (not the "resumed" separators) with seq ≥ [seq]: the new-lines count after a filter change (N10). */
    fun countFrom(seq: Long): Long {
        var n = 0L
        for (i in items.indices.reversed()) { val it = items[i]; if (it.seq < seq) break; if (!it.sep) n++ }
        return n
    }

    /** Index of the row with seq ≥ [seq] (to keep the reading position over a refill); size when none. */
    fun indexOfSeq(seq: Long): Int {
        var lo = 0; var hi = items.size
        while (lo < hi) { val mid = (lo + hi) ushr 1; if (items[mid].seq < seq) lo = mid + 1 else hi = mid }
        return lo
    }
}

/**
 * The reader's hand-off to the main thread: lines with their seqs, drained at most every frame tick. Bounded: past
 * [max] lines the oldest pending are dropped and [overflow] is set (the main thread then refills from the ring).
 * Thread-safe.
 */
class LogBatch(val max: Int = 10_000) {
    private var seqs = LongArray(256)
    private var lines = ArrayList<String>(256)
    private var n = 0
    private var overflowFlag = false

    fun add(seq: Long, line: String) = synchronized(this) {
        if (n >= max) {
            overflowFlag = true
            // keep the newest: drop the older half at once (amortized O(1))
            val keep = max / 2
            System.arraycopy(seqs, n - keep, seqs, 0, keep)
            val tail = ArrayList(lines.subList(n - keep, n)); lines = tail; n = keep
        }
        if (n == seqs.size) seqs = seqs.copyOf(seqs.size * 2)
        seqs[n] = seq; lines.add(line); n++
    }

    val pending: Int get() = synchronized(this) { n }

    /** Takes everything pending: (seqs, lines, count, overflowed). */
    fun drain(): Drained = synchronized(this) {
        val d = Drained(seqs.copyOf(n), lines, n, overflowFlag)
        seqs = LongArray(256); lines = ArrayList(256); n = 0; overflowFlag = false
        d
    }

    class Drained(val seqs: LongArray, val lines: List<String>, val count: Int, val overflow: Boolean)
}

/** Why a follow stopped (the end card / status line). */
object LogEnd {
    enum class Kind {
        STOPPED, LOST, MISSING, IS_DIR, NO_READ, NO_JOURNAL, NO_DOCKER, DOCKER_NO_PERMISSION, DOCKER_DOWN, NO_SUCH_CONTAINER,
        SUDO_NEEDS_PASSWORD, ENDED, FAILED
    }

    /**
     * [marker] = the script's first-line marker (LogCommands.marker); [errorLine] = LogCommands.errorOf of the last lines;
     * [exit] = the channel's exit status; [lost] = RawChannelEnd.connectionLost; [stopped] = the screen closed it.
     */
    fun of(marker: LogMarker?, errorLine: LogMarker?, exit: Int?, lost: Boolean, stopped: Boolean): Kind {
        if (stopped) return Kind.STOPPED
        marker?.let { return kind(it) }
        if (lost) return Kind.LOST
        if (errorLine != null && exit != 0) return kind(errorLine)
        return if (exit == 0) Kind.ENDED else if (exit == null) Kind.LOST else Kind.FAILED
    }

    private fun kind(m: LogMarker): Kind = when (m) {
        LogMarker.MISSING -> Kind.MISSING
        LogMarker.IS_DIR -> Kind.IS_DIR
        LogMarker.NO_READ -> Kind.NO_READ
        LogMarker.NO_JOURNAL -> Kind.NO_JOURNAL
        LogMarker.NO_DOCKER -> Kind.NO_DOCKER
        LogMarker.DOCKER_NO_PERMISSION -> Kind.DOCKER_NO_PERMISSION
        LogMarker.DOCKER_DOWN -> Kind.DOCKER_DOWN
        LogMarker.NO_SUCH_CONTAINER -> Kind.NO_SUCH_CONTAINER
        LogMarker.SUDO_NEEDS_PASSWORD -> Kind.SUDO_NEEDS_PASSWORD
    }

    /** "Read with sudo" is offered (W-3) only for an unreadable file when `sudo -n true` already works. */
    fun offerSudo(k: Kind, isFile: Boolean, sudoOk: Boolean?, alreadySudo: Boolean): Boolean =
        k == Kind.NO_READ && isFile && sudoOk == true && !alreadySudo

    /** Resume makes sense after a drop or an ordinary end; not for a missing file / tool / permission. */
    fun canResume(k: Kind): Boolean = k == Kind.LOST || k == Kind.STOPPED || k == Kind.ENDED || k == Kind.FAILED
}

/** The backlog choices (W-8). */
object LogLines {
    val CHOICES = intArrayOf(100, 500, 2_000)
    const val DEFAULT = 500
}

/**
 * dev-phone-vc37 N9 (1.0, tools10): the reading line across filter changes while scrolled up. A filter that hides the line on
 * top of the view puts the next shown line there (a stand-in); changing or clearing the filter again — without scrolling in
 * between — returns to the line that was being read, not to the stand-in (the vc37 "2 lines lower").
 */
class LogAnchor {
    private var keptSeq = -1L
    private var keptTop = 0
    private var landedSeq = -1L

    /** The (seq, top px) a refill keeps: the hidden line while the view still sits on its stand-in, else what is on top now. */
    fun target(firstSeq: Long, firstTop: Int): Pair<Long, Int> =
        if (keptSeq >= 0 && firstSeq == landedSeq) keptSeq to keptTop else firstSeq to firstTop

    /** After a refill placed [landed] on top for [wanted] (indexOfSeq's next line when [wanted] is filtered out). */
    fun placed(wanted: Long, top: Int, landed: Long) {
        if (wanted >= 0 && landed != wanted) { keptSeq = wanted; keptTop = top; landedSeq = landed } else clear()
    }

    fun clear() { keptSeq = -1L; keptTop = 0; landedSeq = -1L }
}

/**
 * review-ux-0.5 N17 (1.0, tools10): a log row shows a leading timestamp as its time only ("04:05:09", dimmed), so on a phone
 * the message starts at once instead of after a 19–59-char date prefix. Only a stamp at the very start of the line is
 * recognised (ISO 8601 / RFC 3339 incl. journal short-iso and docker --timestamps, syslog "Nov 15 04:05:09", nginx
 * "2026/11/15 04:05:09", each optionally in [ ]); anything else is shown unchanged. The raw line is what Copy copies.
 */
object LogStamp {
    class Stamp(val time: String, val rest: String)

    private const val MON = "(?:Jan|Feb|Mar|Apr|May|Jun|Jul|Aug|Sep|Oct|Nov|Dec)"
    private val ISO = Regex("^(\\[?)\\d{4}-\\d{2}-\\d{2}[T ](\\d{2}:\\d{2}:\\d{2})(?:[.,]\\d{1,9})?(?:Z|[+-]\\d{2}(?::?\\d{2})?)?(\\]?)(?: +|$)")
    private val SLASH = Regex("^(\\[?)\\d{4}/\\d{2}/\\d{2} (\\d{2}:\\d{2}:\\d{2})(?:[.,]\\d{1,9})?(\\]?)(?: +|$)")
    private val SYSLOG = Regex("^(\\[?)$MON [ 0-3]\\d (\\d{2}:\\d{2}:\\d{2})(?:\\.\\d{1,9})?(\\]?)(?: +|$)")

    /** The time + the rest of [line], or null when the line doesn't start with a recognised stamp. */
    fun of(line: String): Stamp? {
        if (line.length < 15 || line.length > 100_000) return null
        val c = line[0]
        val m = when {
            c.isDigit() -> ISO.find(line) ?: SLASH.find(line)
            c == '[' -> ISO.find(line) ?: SLASH.find(line) ?: SYSLOG.find(line)
            else -> SYSLOG.find(line)
        } ?: return null
        // a "[" must close with "]" (and only then), so "[2026-…" alone or "…09]" alone is not taken as a stamp
        if (m.groupValues[1].isEmpty() != m.groupValues[3].isEmpty()) return null
        return Stamp(m.groupValues[2], line.substring(m.range.last + 1))
    }
}

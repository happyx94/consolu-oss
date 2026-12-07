package com.lulabs.consolu.ui.glance

import com.lulabs.consolu.core.ws.ContainersState
import com.lulabs.consolu.core.ws.CpuTicks
import com.lulabs.consolu.core.ws.GlanceCommands
import com.lulabs.consolu.core.ws.GlanceLine
import com.lulabs.consolu.core.ws.GlanceParser
import com.lulabs.consolu.core.ws.GlanceSnapshot
import com.lulabs.consolu.core.ws.LogSource
import com.lulabs.consolu.core.ws.UnitsState
import com.lulabs.consolu.core.ws.WsCommand
import java.util.Locale

/*
 * Consolu 0.5 lane glance05: the Glance tab's and the host cards' logic, pure Kotlin (no android.*) so the JVM suite
 * (tools/glance05_test.sh) runs it on a fake clock. WORKSPACE_CONTRACT W-6 (refresh), W-13 (honest values), §5.
 * Main thread only on the phone (GlanceHub drives it from the session manager's main-thread callbacks).
 */

/** ⋮ Refresh interval (W-6). [ms] null = Off: the tab refreshes on open, on pull and on the refresh button only. */
enum class GlanceInterval(val ms: Long?) {
    S10(10_000L), S30(30_000L), OFF(null);
    companion object {
        val DEFAULT = S10
        fun of(name: String?): GlanceInterval = values().firstOrNull { it.name == name } ?: DEFAULT
    }
}

/** Why a value shows "—" (W-13): the reason goes into TalkBack and the "About these numbers" sheet. */
enum class Missing {
    /** CPU %: one sample so far (the delta needs two consecutive answers). */
    FIRST_SAMPLE,
    /** The server's answer had no such value (no /proc, no df, …). */
    NOT_REPORTED,
    /** The answer was cut at the 256 KiB cap before this part. */
    CUT_OFF,
    /** Nothing has come back yet (first refresh in flight). */
    LOADING,
}

/** What one Glance exec returned, as the store sees it (GlanceHub maps ExecOutput / ConnectFailure into this). */
sealed class ExecResult {
    data class Output(val stdout: String, val exitCode: Int?, val timedOut: Boolean, val truncated: Boolean) : ExecResult()
    /** The session isn't CONNECTED (the session manager never dials for an exec). */
    data class NotConnected(val detail: String?) : ExecResult()
    data class Failed(val detail: String?) : ExecResult()
}

/** The last refresh failed (the previous snapshot, if any, stays on screen with its age). */
enum class GlanceError { TIMED_OUT, NOT_CONNECTED, FAILED }

/** A Glance view of one session. [snapshot] = the last good answer (memory only); [error] = the newest refresh failed. */
data class GlanceState(
    val snapshot: GlanceSnapshot?,
    val cpuPct: Int?,
    /** Why [cpuPct] is null (null when it has a value). */
    val cpuMissing: Missing?,
    /** [snapshot] came from an answer cut at the output cap (missing parts are [Missing.CUT_OFF], not NOT_REPORTED). */
    val truncated: Boolean,
    val error: GlanceError?,
    val errorDetail: String?,
    val errorAtMs: Long?,
    val inFlight: Boolean,
    /** When the newest answer (good or failed) came back; drives the refresh periods. */
    val lastAnswerAtMs: Long?,
)

/** Runs one exec on session [sessionId]; [done] once, on the caller's (main) thread. */
fun interface GlanceRunner { fun run(sessionId: String, cmd: WsCommand, done: (ExecResult) -> Unit) }

/**
 * W-6: one store for the whole process. At most ONE Glance exec in flight per session — a second [refresh] while one
 * runs joins it (no second exec), whoever asked (the Glance tab, a host card). Values live in memory only.
 */
class GlanceStore(
    private val clock: () -> Long,
    private val runner: GlanceRunner,
    private val command: () -> WsCommand = { GlanceCommands.snapshot() },
) {
    private class Entry {
        var snap: GlanceSnapshot? = null
        var prevTicks: CpuTicks? = null
        var prevTicksAt = 0L
        var cpuPct: Int? = null
        var cpuMissing: Missing? = Missing.LOADING
        var truncated = false
        var error: GlanceError? = null
        var errorDetail: String? = null
        var errorAt: Long? = null
        var inFlight = false
        var lastAnswerAt: Long? = null
        var gen = 0
        val waiters = ArrayList<(GlanceState) -> Unit>()
    }

    private val entries = HashMap<String, Entry>()
    private val listeners = ArrayList<(String, GlanceState) -> Unit>()

    /** Execs started so far (tests + the lane's evidence). */
    var execCount = 0; private set

    fun addListener(l: (String, GlanceState) -> Unit) { if (l !in listeners) listeners.add(l) }
    fun removeListener(l: (String, GlanceState) -> Unit) { listeners.remove(l) }

    fun state(sessionId: String): GlanceState? = entries[sessionId]?.let { view(it) }
    fun inFlight(sessionId: String): Boolean = entries[sessionId]?.inFlight == true

    /**
     * Starts one Glance exec for [sessionId] unless one is already in flight (then [done] joins that one). Returns true
     * when an exec started. [done] gets the state after the answer.
     */
    fun refresh(sessionId: String, done: ((GlanceState) -> Unit)? = null): Boolean {
        val e = entries.getOrPut(sessionId) { Entry() }
        if (done != null) e.waiters.add(done)
        if (e.inFlight) return false
        e.inFlight = true
        execCount++
        val gen = e.gen
        notify(sessionId, e)
        runner.run(sessionId, command()) { r -> answer(sessionId, gen, r) }
        return true
    }

    /** The session ended / was closed: drop its values (memory only — nothing to delete anywhere else). */
    fun forget(sessionId: String) {
        val e = entries.remove(sessionId) ?: return
        e.gen++
        e.waiters.clear()
    }

    /** Keeps only [liveIds] (sessions that still exist). */
    fun prune(liveIds: Set<String>) { for (k in entries.keys.filter { it !in liveIds }) forget(k) }

    private fun answer(sessionId: String, gen: Int, r: ExecResult) {
        val e = entries[sessionId] ?: return
        if (e.gen != gen) return // forgotten meanwhile
        val now = clock()
        e.inFlight = false
        e.lastAnswerAt = now
        when (r) {
            is ExecResult.Output -> when {
                r.timedOut && !r.stdout.contains("@@end") -> fail(e, GlanceError.TIMED_OUT, null, now)
                !r.stdout.contains("@@uptime") && !r.stdout.contains("@@load") ->
                    fail(e, GlanceError.FAILED, r.exitCode?.let { "exit $it" }, now)
                else -> take(e, GlanceParser.parse(r.stdout, r.exitCode, now), r.truncated, now)
            }
            is ExecResult.NotConnected -> fail(e, GlanceError.NOT_CONNECTED, r.detail, now)
            is ExecResult.Failed -> fail(e, GlanceError.FAILED, r.detail, now)
        }
        val st = view(e)
        val ws = ArrayList(e.waiters); e.waiters.clear()
        for (w in ws) w(st)
        notify(sessionId, e)
    }

    private fun take(e: Entry, s: GlanceSnapshot, truncated: Boolean, now: Long) {
        val cur = s.cpuTicks
        val prev = e.prevTicks
        if (cur == null) {
            e.cpuPct = null; e.cpuMissing = if (truncated) Missing.CUT_OFF else Missing.NOT_REPORTED
        } else if (prev == null || now - e.prevTicksAt > CPU_MAX_GAP_MS) {
            e.cpuPct = null; e.cpuMissing = Missing.FIRST_SAMPLE
        } else {
            val p = GlanceParser.cpuPct(prev, cur)
            e.cpuPct = p; e.cpuMissing = if (p == null) Missing.FIRST_SAMPLE else null
        }
        if (cur != null) { e.prevTicks = cur; e.prevTicksAt = now }
        e.snap = s
        e.truncated = truncated
        e.error = null; e.errorDetail = null; e.errorAt = null
    }

    private fun fail(e: Entry, err: GlanceError, detail: String?, now: Long) {
        e.error = err; e.errorDetail = detail?.take(200); e.errorAt = now
        if (e.snap == null) e.cpuMissing = null
    }

    private fun view(e: Entry) = GlanceState(e.snap, e.cpuPct, if (e.cpuPct != null) null else e.cpuMissing, e.truncated,
        e.error, e.errorDetail, e.errorAt, e.inFlight, e.lastAnswerAt)

    private fun notify(sessionId: String, e: Entry) {
        val st = view(e)
        for (l in ArrayList(listeners)) l(sessionId, st)
    }

    companion object {
        /** Two samples further apart than this aren't a "current" CPU % (e.g. the tab was closed for an hour). */
        const val CPU_MAX_GAP_MS = 120_000L
    }
}

/**
 * W-6 timing for one consumer, pure. "Due" = visible, a period is set, nothing in flight, and the newest answer is at
 * least one period old (an answer fetched for the host cards counts for the Glance tab too, so they never double up).
 */
object RefreshRules {
    const val HOST_CARD_PERIOD_MS = 60_000L

    fun due(visible: Boolean, periodMs: Long?, inFlight: Boolean, lastAnswerAtMs: Long?, now: Long): Boolean {
        if (!visible || periodMs == null || inFlight) return false
        return lastAnswerAtMs == null || now - lastAnswerAtMs >= periodMs
    }

    /** ms until the next check, or null = nothing scheduled (hidden or Off). Never read → 0; in flight → [periodMs]. */
    fun delayMs(visible: Boolean, periodMs: Long?, inFlight: Boolean, lastAnswerAtMs: Long?, now: Long): Long? {
        if (!visible || periodMs == null) return null
        if (inFlight) return periodMs
        if (lastAnswerAtMs == null) return 0L
        return (lastAnswerAtMs + periodMs - now).coerceIn(0L, periodMs)
    }

    /** Coming back into view (onStart / tab shown): refresh at once only when the newest answer is a period old. */
    fun onVisible(periodMs: Long?, inFlight: Boolean, lastAnswerAtMs: Long?, now: Long): Boolean {
        if (inFlight) return false
        if (lastAnswerAtMs == null) return true
        return periodMs != null && now - lastAnswerAtMs >= periodMs
    }

    /** Host cards: which connected sessions are due now (the others wait). */
    fun hostCardsDue(connected: List<String>, visible: Boolean, store: (String) -> GlanceState?, now: Long): List<String> =
        connected.filter { sid ->
            val st = store(sid)
            due(visible, HOST_CARD_PERIOD_MS, st?.inFlight == true, st?.lastAnswerAtMs, now)
        }

    /** Host cards: the soonest next check over [connected], or null (hidden / none connected). */
    fun hostCardsDelay(connected: List<String>, visible: Boolean, store: (String) -> GlanceState?, now: Long): Long? =
        connected.mapNotNull { sid ->
            val st = store(sid)
            delayMs(visible, HOST_CARD_PERIOD_MS, st?.inFlight == true, st?.lastAnswerAtMs, now)
        }.minOrNull()
}

/** Warn thresholds (§5): disk ≥ 90 % or a failed unit → warn colour AND a word, never colour alone. */
object GlanceRules {
    const val DISK_WARN_PCT = 90

    fun diskWarn(pct: Int?): Boolean = pct != null && pct >= DISK_WARN_PCT
    fun failedWarn(n: Int?): Boolean = n != null && n > 0
    fun warn(l: GlanceLine): Boolean = diskWarn(l.worstDiskPct) || failedWarn(l.failed)

    fun memUsedKiB(s: GlanceSnapshot): Long? {
        val t = s.memTotalKiB ?: return null; val a = s.memAvailKiB ?: return null
        return (t - a).coerceAtLeast(0)
    }

    fun memPct(s: GlanceSnapshot): Int? {
        val t = s.memTotalKiB ?: return null; val u = memUsedKiB(s) ?: return null
        if (t <= 0) return null
        return ((u * 100.0 / t) + 0.5).toInt().coerceIn(0, 100)
    }

    /** Swap: null = not reported; total 0 = no swap configured (a value, shown as "No swap"). */
    fun swapUsedKiB(s: GlanceSnapshot): Long? {
        val t = s.swapTotalKiB ?: return null; val f = s.swapFreeKiB ?: return null
        return (t - f).coerceAtLeast(0)
    }

    fun failedCount(u: UnitsState): Int? = (u as? UnitsState.Failed)?.let { it.units.size + it.more }

    /** Container state → dot tone (the state word is always shown next to it). */
    enum class Tone { OK, BUSY, IDLE, BAD }

    fun containerTone(state: String): Tone = when (state.lowercase(Locale.ROOT)) {
        "running" -> Tone.OK
        "restarting", "removing" -> Tone.BUSY
        "dead" -> Tone.BAD
        else -> Tone.IDLE // exited, created, paused, unknown
    }

    fun runningCount(c: ContainersState): Int? = (c as? ContainersState.Listed)?.items?.count { it.state == "running" }
}

/**
 * Localised words for the host-card line and the Glance values. The app fills it from p5g_* resources (raw templates,
 * formatted here with Locale.ROOT so digits and the decimal point never change with the language); the JVM suite fills
 * it from the same XML files, so EN and zh-TW are tested exactly as shipped.
 */
class GlanceWords(
    val load: String,      // "load %s"
    val mem: String,       // "mem %s"
    val disk: String,      // "disk %s"
    val up: String,        // "up %s"
    val sep: String,       // " · " / "・"
    val failed: String,    // "%d failed"
    val diskFull: String,  // "disk %d%% full"
    val pct: String,       // "%d%%"
    val days: String,      // "%d d"
    val hours: String,     // "%d h"
    val mins: String,      // "%d min"
    val secs: String,      // "%d s"
    val dash: String,      // "—"
)

object GlanceFmt {
    /**
     * 1.0 (home10, dev-emu-vc33 NIT): a typed command for a caption with its `-- 'name'` kept on one line — the space after
     * `--` becomes a no-break space (U+00A0), so the quoted unit / container name never starts the next line alone (EN + zh).
     * Display only: the terminal still gets the plain command.
     */
    fun captionCommand(cmd: String): String = cmd.replace(" -- ", " --\u00A0")

    fun load(v: Double?): String? = v?.let { String.format(Locale.ROOT, "%.2f", it) }

    fun pct(w: GlanceWords, v: Int?): String = if (v == null) w.dash else String.format(Locale.ROOT, w.pct, v)

    /** Uptime / ages: "12 d", "5 h", "34 min" (whole units, rounded down). */
    fun duration(w: GlanceWords, sec: Long?): String {
        if (sec == null || sec < 0) return w.dash
        return when {
            sec >= 86_400 -> String.format(Locale.ROOT, w.days, sec / 86_400)
            sec >= 3_600 -> String.format(Locale.ROOT, w.hours, sec / 3_600)
            else -> String.format(Locale.ROOT, w.mins, sec / 60)
        }
    }

    /** "Updated 3 s ago": seconds under a minute, then [duration]. Clock steps back → 0 s. */
    fun age(w: GlanceWords, ms: Long): String {
        val s = (ms / 1000).coerceAtLeast(0)
        return if (s < 60) String.format(Locale.ROOT, w.secs, s) else duration(w, s)
    }

    /** KiB → "1.2 GiB" / "512 MiB" (binary units, one decimal under 10). */
    fun size(kib: Long?): String? {
        if (kib == null || kib < 0) return null
        val units = arrayOf("KiB", "MiB", "GiB", "TiB", "PiB")
        var v = kib.toDouble(); var i = 0
        while (v >= 1024 && i < units.size - 1) { v /= 1024; i++ }
        return if (v < 10 && i > 0) String.format(Locale.ROOT, "%.1f %s", v, units[i]) else String.format(Locale.ROOT, "%d %s", v.toLong(), units[i])
    }
}

/**
 * The host card's muted mono line (§5): `load 0.42 · mem 61% · disk 72% · up 12 d`, zh `負載 0.42・記憶體 61%・磁碟 72%・運作 12 天`.
 * Warn (disk ≥ 90 % or failed > 0) puts its word FIRST (`1 failed · …`, `disk 93% full · …`). [variants] = the full line
 * then shorter ones for narrow cards (drop order: uptime → load → memory; a warn word is never dropped); the view shows the
 * longest that fits, TalkBack always reads [full].
 */
object HostLine {
    /**
     * 1.2.36 C71-B (NEXT_POST vc43b 「2  個失敗」 / 「磁碟  85%」): the line's face is mono (JetBrains Mono), whose space is a whole
     * cell (0.60 em) — beside a CJK word that reads as a double gap (zh proportional text: 0.22 em). The view scales each
     * space that touches a CJK character by [GAP_SCALE] (0.60 → 0.24 em, tools/fix98_monogap.py); the text, TalkBack's
     * reading and the EN line are unchanged. [cjkGaps] = the indexes of those spaces in [s].
     */
    const val GAP_SCALE = 0.4f

    fun cjkGaps(s: CharSequence): IntArray {
        val out = ArrayList<Int>()
        for (i in 0 until s.length) {
            if (s[i] != ' ') continue
            if ((i > 0 && cjk(s[i - 1])) || (i + 1 < s.length && cjk(s[i + 1]))) out.add(i)
        }
        return out.toIntArray()
    }

    // 1.2.37 C72-B (rev-vc83 NIT-4): 3000–303F (CJK symbols and punctuation) was listed twice — it lies inside 2E80–9FFF;
    // membership unchanged (tools/fix99_test.sh checks every BMP char against a Unicode-block oracle)
    private fun cjk(c: Char): Boolean =
        c in '\u2E80'..'\u9FFF' || c in '\uFF00'..'\uFFEF' || c in '\uF900'..'\uFAFF'

    /**
     * 1.2.37 C72-B (rev-vc83 NIT-3): the variant the card shows — the first (longest) whose width AS DRAWN ([width]: the
     * view measures the text with its [cjkGaps] spaces scaled by [GAP_SCALE]) fits [avail]; [avail] ≤ 0 (not laid out yet)
     * = the first; none fits = the last (ellipsized at its end by the view, the old backstop). Before, the plain width
     * decided, so a zh card whose shrunk line fitted still dropped a value.
     */
    fun pickFit(variants: List<String>, avail: Int, width: (String) -> Float): String? {
        if (variants.isEmpty()) return null
        if (avail <= 0) return variants.first()
        return variants.firstOrNull { width(it) <= avail } ?: variants.last()
    }
    fun warnWords(l: GlanceLine, w: GlanceWords): List<String> {
        val out = ArrayList<String>()
        if (GlanceRules.failedWarn(l.failed)) out.add(String.format(Locale.ROOT, w.failed, l.failed))
        if (GlanceRules.diskWarn(l.worstDiskPct)) out.add(String.format(Locale.ROOT, w.diskFull, l.worstDiskPct))
        return out
    }

    private fun parts(l: GlanceLine, w: GlanceWords, up: Boolean, load: Boolean, mem: Boolean): List<String> {
        val p = ArrayList<String>()
        p.addAll(warnWords(l, w))
        if (load) p.add(String.format(Locale.ROOT, w.load, GlanceFmt.load(l.load1) ?: w.dash))
        if (mem) p.add(String.format(Locale.ROOT, w.mem, GlanceFmt.pct(w, l.memPct)))
        // disk: when the warn word already names the worst disk, the plain part would repeat it
        if (!GlanceRules.diskWarn(l.worstDiskPct)) p.add(String.format(Locale.ROOT, w.disk, GlanceFmt.pct(w, l.worstDiskPct)))
        if (up) p.add(String.format(Locale.ROOT, w.up, GlanceFmt.duration(w, l.uptimeSec)))
        return p
    }

    fun full(l: GlanceLine, w: GlanceWords): String = parts(l, w, up = true, load = true, mem = true).joinToString(w.sep)

    /**
     * 1.0 (home10, review-ux-0.5 N7): how many leading chars of [variant] are the warn words (`2 failed · disk 93%`), 0 = none —
     * the card tints only that span cl_err, the values after it stay muted (0.5 tinted the whole line).
     */
    fun warnSpan(l: GlanceLine, w: GlanceWords, variant: String): Int {
        val ww = warnWords(l, w)
        if (ww.isEmpty()) return 0
        val head = ww.joinToString(w.sep)
        return if (variant.startsWith(head)) head.length else 0
    }

    fun variants(l: GlanceLine, w: GlanceWords): List<String> = listOf(
        parts(l, w, up = true, load = true, mem = true),
        parts(l, w, up = false, load = true, mem = true),
        parts(l, w, up = false, load = false, mem = true),
        parts(l, w, up = false, load = false, mem = false),
    ).map { it.joinToString(w.sep) }.distinct()
}

/** Recent log sources per host (§5 Logs card): newest first, ≤ [max], memory only, a re-open moves it to the top. */
class RecentLogs(private val max: Int = MAX) {
    private val byHost = HashMap<String, ArrayList<LogSource>>()

    fun note(hostId: String, src: LogSource) {
        val l = byHost.getOrPut(hostId) { ArrayList() }
        l.removeAll { key(it) == key(src) }
        l.add(0, src)
        while (l.size > max) l.removeAt(l.size - 1)
    }

    fun list(hostId: String): List<LogSource> = byHost[hostId]?.toList() ?: emptyList()
    fun clear(hostId: String) { byHost.remove(hostId) }

    companion object {
        const val MAX = 8
        /** Same file with or without sudo = one entry (the newest mode wins). */
        fun key(s: LogSource): String = when (s) {
            is LogSource.File -> "f:" + s.path
            is LogSource.Journal -> "j:" + (s.unit ?: "")
            is LogSource.Docker -> "d:" + s.container
        }
    }
}

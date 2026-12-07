package com.lulabs.consolu.ui.logs.model

import com.lulabs.consolu.core.ws.LogLevel
import com.lulabs.consolu.core.ws.LogLineSplitter
import com.lulabs.consolu.core.ws.LogMarker
import com.lulabs.consolu.core.ws.LogRing

// Lane tools05: pure-JVM test of ui/logs/model/LogModel.kt over ws-core05's LogRing / LogLineSplitter / LogFilter, plus
// the W-8 smoothness numbers (2 lines/s ticker, 2,000-line burst, refill, splitter throughput). No JUnit: run by
// tools/tools05_test.sh (main → "TOOLS05 LOGS: N/N passed", exit 1 on fail; "PERF ..." lines carry the numbers).

private var passed = 0
private var failed = 0

private fun check(name: String, ok: Boolean, detail: () -> String = { "" }) {
    if (ok) { passed++; println("[PASS] $name") } else { failed++; println("[FAIL] $name ${detail()}") }
}

/** The reader side as LogActivity runs it: ring.add + batch.add with seq = ring.added − 1 (single writer). */
private class Reader(val ring: LogRing, val batch: LogBatch) {
    fun add(line: String) { ring.add(line); batch.add(ring.added - 1, line) }
}

/** The main-thread tick as LogActivity runs it: drain → window.append (or refill on overflow). */
private fun tick(ring: LogRing, batch: LogBatch, w: LogWindow): LogWindow.Delta {
    val d = batch.drain()
    val firstKept = ring.added - ring.size
    if (d.overflow) {
        val snap = ring.snapshot(); val first = ring.added - snap.size
        val before = w.size
        w.refill(snap, first)
        return LogWindow.Delta(before, w.size)
    }
    return w.append(d.seqs, d.lines, d.count, firstKept)
}

private fun median(xs: List<Double>): Double = xs.sorted()[xs.size / 2]

fun main() {
    // ---- separator
    val sep = LogSep.line(1_763_000_000_000)
    check("sep_roundtrip", LogSep.isSep(sep) && LogSep.time(sep) == 1_763_000_000_000 && !LogSep.isSep("consolu-resumed:1"))
    val sp = LogLineSplitter()
    val got = ArrayList<String>()
    val fake = (sep + "\n").toByteArray()
    sp.feed(fake, 0, fake.size, { got.add(it) })
    check("server_cannot_forge_sep", got.size == 1 && !LogSep.isSep(got[0])) { "$got" }

    // ---- follow / pill / pause
    val f = LogFollow()
    check("follow_scrolls", f.onLines(2) == LogFollow.Act.SCROLL_TO_END && f.pill == 0L)
    f.onScroll(false)
    check("scrolled_up", f.mode == LogFollow.Mode.SCROLLED)
    check("scrolled_keeps_position", f.onLines(3) == LogFollow.Act.KEEP_POSITION && f.pill == 3L)
    f.onLines(4)
    check("pill_counts", f.pill == 7L)
    f.onScroll(true)
    check("bottom_follows_again", f.mode == LogFollow.Mode.FOLLOW && f.pill == 0L)
    f.pause()
    check("pause_no_render", f.onLines(5) == LogFollow.Act.NONE && !f.rendering && f.unseen == 5L && f.pill == 0L)
    f.onScroll(true)
    check("pause_survives_scroll", f.mode == LogFollow.Mode.PAUSED)
    f.follow()
    check("follow_resets", f.mode == LogFollow.Mode.FOLLOW && f.unseen == 0L && f.rendering)
    f.onScroll(false); f.onLines(9); f.follow()
    check("pill_tap_follows", f.mode == LogFollow.Mode.FOLLOW && f.pill == 0L)
    // dev-emu-vc36 N10: a filter change while scrolled re-counts; not while following or paused
    val g = LogFollow()
    g.recount(5); check("recount_ignored_when_following", g.pill == 0L && g.unseen == 0L)
    g.onScroll(false); g.onLines(2); g.recount(9); check("recount_sets_scrolled", g.pill == 9L)
    g.recount(-3); check("recount_never_negative", g.pill == 0L)
    g.pause(); g.onLines(4); g.recount(1); check("recount_ignored_when_paused", g.unseen == 4L && g.pill == 0L)

    // ---- window: append in step with the ring, head drops, filters, separators
    val ring = LogRing(maxLines = 5)
    val batch = LogBatch()
    val rd = Reader(ring, batch)
    val w = LogWindow()
    for (l in listOf("INFO a", "ERROR b", "debug c", "WARN d", "plain e", "error f")) rd.add(l)
    val d1 = tick(ring, batch, w)
    check("window_tracks_ring", w.size == 5 && w[0].text == "ERROR b" && w[4].text == "error f" && w[0].seq == 1L) {
        "size=${w.size} first=${if (w.size > 0) w[0].text else "-"} delta=$d1" }
    check("levels_cached", w[0].level == LogLevel.ERROR && w[1].level == LogLevel.DEBUG && w[2].level == LogLevel.WARN && w[3].level == LogLevel.NONE)
    rd.add("INFO g"); val d2 = tick(ring, batch, w)
    check("head_drop_in_step", d2.removedHead == 1 && d2.appended == 1 && w[0].text == "debug c" && w.size == 5) { "$d2" }
    check("no_duplicates", w.append(longArrayOf(6), listOf("INFO g"), 1, ring.added - ring.size).appended == 0 && w.size == 5)
    w.setFilter("", false, setOf(LogLevel.ERROR))
    w.refill(ring.snapshot(), ring.added - ring.size)
    check("level_filter", w.size == 1 && w[0].text == "error f") { "${(0 until w.size).map { w[it].text }}" }
    w.setFilter("D", true, emptySet()); w.refill(ring.snapshot(), ring.added - ring.size)
    check("needle_match_case", w.size == 0)
    w.setFilter("d", false, emptySet()); w.refill(ring.snapshot(), ring.added - ring.size)
    check("needle_ignore_case", (0 until w.size).map { w[it].text } == listOf("debug c", "WARN d")) { "${(0 until w.size).map { w[it].text }}" }
    check("filter_change_detected", !w.setFilter("d", false, emptySet()) && w.setFilter("d", true, emptySet()))
    w.setFilter("", false, setOf(LogLevel.WARN))
    w.refill(ring.snapshot(), ring.added - ring.size)
    rd.add(LogSep.line(5)); rd.add("INFO after")
    tick(ring, batch, w)
    check("sep_always_shown", (0 until w.size).any { w[it].sep } && (0 until w.size).none { w[it].text == "INFO after" }) {
        "${(0 until w.size).map { w[it].text }}" }
    // dev-emu-vc36 N10: countFrom = shown rows from a seq on, never the "resumed" separators
    val nr = LogRing(); val nb = LogBatch(); val nw = LogWindow(); val nrd = Reader(nr, nb)
    for (i in 0 until 6) nrd.add("INFO l$i")
    tick(nr, nb, nw)
    val since = nw.lastSeq + 1
    nrd.add(LogSep.line(7)); nrd.add("ERROR x"); nrd.add("INFO y")
    tick(nr, nb, nw)
    check("count_from_new_rows", nw.countFrom(since) == 2L && nw.countFrom(0) == 8L && nw.countFrom(nw.lastSeq + 1) == 0L) {
        "since=$since n=${nw.countFrom(since)} all=${nw.countFrom(0)}" }
    nw.setFilter("zzqq", false, emptySet()); nw.refill(nr.snapshot(), nr.added - nr.size)
    check("count_from_zero_match", nw.countFrom(since) == 0L) { "n=${nw.countFrom(since)} size=${nw.size}" }
    nw.setFilter("", false, emptySet()); nw.refill(nr.snapshot(), nr.added - nr.size)
    check("count_from_after_clear", nw.countFrom(since) == 2L) { "n=${nw.countFrom(since)}" }
    check("index_of_seq", w.indexOfSeq(0) == 0 && w.indexOfSeq(Long.MAX_VALUE) == w.size)

    // ---- batch overflow (paused / slow main thread)
    val b2 = LogBatch(max = 10)
    for (i in 0 until 25) b2.add(i.toLong(), "l$i")
    val dr = b2.drain()
    check("batch_overflow_keeps_newest", dr.overflow && dr.count <= 10 && dr.seqs[dr.count - 1] == 24L && dr.lines.last() == "l24") {
        "count=${dr.count} last=${dr.seqs.getOrNull(dr.count - 1)}" }
    check("batch_drained", b2.pending == 0 && !b2.drain().overflow)

    // review-sec-vc37 NIT 1 (1.0, tools10): an overflow while scrolled up re-counts the SHOWN rows since the list left the
    // newest line (a filter hides some of the raw batch), never the raw batch count; following/paused keep onLines.
    val orr = LogRing(); val ob = LogBatch(max = 10); val ow = LogWindow(); val ord = Reader(orr, ob)
    for (i in 0 until 4) ord.add("INFO o$i")
    tick(orr, ob, ow)
    val of = LogFollow(); of.onScroll(false)
    val oSince = ow.lastSeq + 1
    ow.setFilter("ERROR", true, emptySet())
    for (i in 0 until 30) ord.add(if (i % 10 == 0) "ERROR e$i" else "INFO n$i")
    val odr = ob.drain()
    ow.refill(orr.snapshot(), orr.added - orr.size)
    val oAct = of.onOverflow(odr.count, ow.countFrom(oSince))
    check("overflow_scrolled_recounts_shown", odr.overflow && oAct == LogFollow.Act.KEEP_POSITION && of.pill == 3L) {
        "overflow=${odr.overflow} act=$oAct pill=${of.pill} raw=${odr.count}" }
    val of2 = LogFollow()
    check("overflow_following_uses_raw", of2.onOverflow(7, 3) == LogFollow.Act.SCROLL_TO_END && of2.pill == 0L)
    of2.pause()
    check("overflow_paused_counts_raw", of2.onOverflow(7, 3) == LogFollow.Act.NONE && of2.unseen == 7L && of2.pill == 0L)

    // ---- end classification + sudo offer (W-3)
    check("end_stopped", LogEnd.of(null, null, null, lost = true, stopped = true) == LogEnd.Kind.STOPPED)
    check("end_marker", LogEnd.of(LogMarker.NO_READ, null, 4, false, false) == LogEnd.Kind.NO_READ)
    check("end_lost", LogEnd.of(null, null, null, lost = true, stopped = false) == LogEnd.Kind.LOST)
    check("end_sudo_password", LogEnd.of(null, LogMarker.SUDO_NEEDS_PASSWORD, 1, false, false) == LogEnd.Kind.SUDO_NEEDS_PASSWORD)
    check("end_docker_perm", LogEnd.of(null, LogMarker.DOCKER_NO_PERMISSION, 1, false, false) == LogEnd.Kind.DOCKER_NO_PERMISSION)
    check("end_ok_exit", LogEnd.of(null, LogMarker.DOCKER_DOWN, 0, false, false) == LogEnd.Kind.ENDED)
    check("end_failed", LogEnd.of(null, null, 2, false, false) == LogEnd.Kind.FAILED)
    check("sudo_offer_only_when_allowed", LogEnd.offerSudo(LogEnd.Kind.NO_READ, true, true, false) &&
        !LogEnd.offerSudo(LogEnd.Kind.NO_READ, true, false, false) && !LogEnd.offerSudo(LogEnd.Kind.NO_READ, true, null, false) &&
        !LogEnd.offerSudo(LogEnd.Kind.NO_READ, false, true, false) && !LogEnd.offerSudo(LogEnd.Kind.NO_READ, true, true, true) &&
        !LogEnd.offerSudo(LogEnd.Kind.MISSING, true, true, false))
    check("resume_rules", LogEnd.canResume(LogEnd.Kind.LOST) && LogEnd.canResume(LogEnd.Kind.STOPPED) && !LogEnd.canResume(LogEnd.Kind.MISSING) &&
        !LogEnd.canResume(LogEnd.Kind.NO_READ))
    check("lines_choices", LogLines.CHOICES.toList() == listOf(100, 500, 2000) && LogLines.DEFAULT == 500)

    // ================================================================ PERF (W-8 smoothness)
    fun logLine(i: Int): String = when (i % 10) {
        0 -> "2026-11-14T12:00:00.000Z ERROR [worker-3] request $i failed: upstream timed out after 30000 ms (GET /api/v1/items?page=$i)"
        1, 2 -> "2026-11-14T12:00:00.000Z WARN  [pool] slow query $i took 812 ms: SELECT * FROM items WHERE id = $i"
        3, 4, 5, 6 -> "2026-11-14T12:00:00.000Z INFO  [http] 200 GET /api/v1/items/$i 12 ms ua=Mozilla/5.0"
        else -> "2026-11-14T12:00:00.000Z DEBUG [cache] hit key=items:$i ttl=300 size=1532"
    }
    // warm-up (JIT)
    run {
        val r = LogRing(); val b = LogBatch(); val ww = LogWindow(); val rr = Reader(r, b)
        for (i in 0 until 60_000) { rr.add(logLine(i)); if (i % 100 == 0) tick(r, b, ww) }
    }
    // 1) ticker: ring full (10,000), 2 lines/s → 1 line per 500 ms tick; per-tick cost, filter off and on
    for (filtered in listOf(false, true)) {
        val r = LogRing(); val b = LogBatch(); val ww = LogWindow(); val rr = Reader(r, b)
        if (filtered) ww.setFilter("items", false, setOf(LogLevel.ERROR, LogLevel.WARN))
        for (i in 0 until 10_000) rr.add(logLine(i))
        tick(r, b, ww)
        val per = ArrayList<Double>()
        for (k in 0 until 7_200) { // one simulated hour at 2 lines/s
            val t = System.nanoTime()
            rr.add(logLine(10_000 + k)); tick(r, b, ww)
            per.add((System.nanoTime() - t) / 1e3)
        }
        val p99 = per.sorted()[(per.size * 0.99).toInt()]
        println("PERF log_ticker_1line_tick_us filtered=$filtered median=${"%.1f".format(median(per))} p99=${"%.1f".format(p99)} max=${"%.1f".format(per.max())} window=${ww.size} ring=${r.size}")
        check("ticker_tick_under_1ms_p99 filtered=$filtered", p99 < 1000.0) { "p99=$p99 us" }
        check("ticker_ring_capped filtered=$filtered", r.size == 10_000 && r.dropped == 7_200L)
    }
    // 2) burst: 2,000 lines at once into a full ring (reader adds + one main tick)
    for (filtered in listOf(false, true)) {
        val readerMs = ArrayList<Double>(); val tickMs = ArrayList<Double>()
        var lastDelta = LogWindow.Delta(0, 0)
        for (rep in 0 until 21) {
            val r = LogRing(); val b = LogBatch(); val ww = LogWindow(); val rr = Reader(r, b)
            if (filtered) ww.setFilter("items", false, setOf(LogLevel.ERROR, LogLevel.WARN))
            for (i in 0 until 10_000) rr.add(logLine(i))
            tick(r, b, ww)
            val burst = (0 until 2_000).map { logLine(20_000 + it) }
            val t0 = System.nanoTime()
            for (l in burst) rr.add(l)
            val t1 = System.nanoTime()
            lastDelta = tick(r, b, ww)
            val t2 = System.nanoTime()
            readerMs.add((t1 - t0) / 1e6); tickMs.add((t2 - t1) / 1e6)
        }
        println("PERF log_burst_2000 filtered=$filtered reader_ms_median=${"%.2f".format(median(readerMs))} main_tick_ms_median=${"%.2f".format(median(tickMs))} main_tick_ms_max=${"%.2f".format(tickMs.max())} delta=$lastDelta")
        check("burst_main_tick_under_16ms filtered=$filtered", median(tickMs) < 16.0) { "median=${median(tickMs)} ms" }
        check("burst_delta filtered=$filtered", lastDelta.removedHead == (if (filtered) 600 else 2000) && lastDelta.appended == (if (filtered) 600 else 2000)) { "$lastDelta" }
    }
    // 3) refill (filter typed / chip tapped / resume from pause): 10,000-line ring
    run {
        val r = LogRing(); val b = LogBatch(); val rr = Reader(r, b)
        for (i in 0 until 10_000) rr.add(logLine(i))
        val ww = LogWindow()
        val ms = ArrayList<Double>()
        for (rep in 0 until 21) {
            ww.setFilter(if (rep % 2 == 0) "items" else "slow", rep % 3 == 0, if (rep % 2 == 0) setOf(LogLevel.ERROR) else emptySet())
            val t = System.nanoTime()
            val snap = r.snapshot(); ww.refill(snap, r.added - snap.size)
            ms.add((System.nanoTime() - t) / 1e6)
        }
        println("PERF log_refill_10000 ms_median=${"%.2f".format(median(ms))} ms_max=${"%.2f".format(ms.max())}")
        check("refill_under_50ms", median(ms) < 50.0) { "median=${median(ms)}" }
    }
    // 4) splitter + ring throughput (ANSI-coloured lines, 4 MiB)
    run {
        val sb = StringBuilder()
        var i = 0
        while (sb.length < 4 shl 20) { sb.append("\u001b[32m").append(logLine(i)).append("\u001b[0m\r\n"); i++ }
        val bytes = sb.toString().toByteArray()
        val best = ArrayList<Double>()
        var n = 0
        for (rep in 0 until 5) {
            val r = LogRing(); val s = LogLineSplitter()
            n = 0
            val t = System.nanoTime()
            var off = 0
            while (off < bytes.size) { val len = minOf(32 * 1024, bytes.size - off); s.feed(bytes, off, len) { r.add(it); n++ }; off += len }
            s.flush { r.add(it); n++ }
            best.add((System.nanoTime() - t) / 1e6)
        }
        val ms = best.min()
        println("PERF log_split_ring_4MiB lines=$n ms_best=${"%.1f".format(ms)} MBps=${"%.1f".format(bytes.size / 1e6 / (ms / 1000))}")
        check("split_lines_count", n == i) { "n=$n i=$i" }
    }

    println("TOOLS05 LOGS: $passed/${passed + failed} passed")
    if (failed > 0) System.exit(1)
}

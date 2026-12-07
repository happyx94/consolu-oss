package com.lulabs.consolu.ui.logs.model

import com.lulabs.consolu.core.ws.LogLineSplitter
import kotlin.system.exitProcess

// Lane tools10 (Consolu 1.0): pure-JVM tests of the log viewer's 1.0 logic — sec-vc32 NIT 2 (the line splitter turns
// LINE/PARAGRAPH SEPARATOR and the invisible ZWSP / WJ / BOM into a space) and review-sec-vc37 NIT 1 (an overflow while
// scrolled up re-counts the shown rows). Run by tools/tools10_test.sh (main → "TOOLS10 LOGS: N/N passed").

private var passed = 0
private var failed = 0

private fun check(name: String, ok: Boolean, detail: () -> String = { "" }) {
    if (ok) { passed++; println("[PASS] $name") } else { failed++; println("[FAIL] $name ${detail()}") }
}

private fun split(s: String): List<String> {
    val sp = LogLineSplitter()
    val out = ArrayList<String>()
    val b = s.toByteArray(Charsets.UTF_8)
    sp.feed(b, 0, b.size, out::add)
    sp.flush(out::add)
    return out
}

fun main() {
    // ---- NIT 2: one server line stays one row; invisible characters can't hide or glue words
    check("ls_u2028_one_row", split("a\u2028b\n") == listOf("a b")) { split("a\u2028b\n").toString() }
    check("ls_u2029_one_row", split("a\u2029b\n") == listOf("a b"))
    check("ls_zwsp_space", split("ERR\u200BOR x\n") == listOf("ERR OR x")) { split("ERR\u200BOR x\n").toString() }
    check("ls_wj_space", split("a\u2060b\n") == listOf("a b"))
    check("ls_bom_space", split("\uFEFFstart\n") == listOf(" start"))
    // the existing rules still hold (N-3 bidi dropped, tab kept, CJK kept)
    check("ls_bidi_still_dropped", split("a\u202Eb\n") == listOf("ab"))
    check("ls_tab_cjk_kept", split("時間\t錯誤\n") == listOf("時間\t錯誤"))
    // split across feeds (a 3-byte U+2028 cut between two reads)
    val sp = LogLineSplitter(); val out = ArrayList<String>()
    val b = "x\u2028y\n".toByteArray(Charsets.UTF_8)
    sp.feed(b, 0, 2, out::add); sp.feed(b, 2, b.size - 2, out::add)
    check("ls_split_feed", out == listOf("x y")) { out.toString() }

    // ---- NIT 1: overflow while scrolled = shown rows since the list left the newest line, not the raw batch
    val f = LogFollow(); f.onScroll(false)
    check("of_scrolled_recount", f.onOverflow(400, 12) == LogFollow.Act.KEEP_POSITION && f.pill == 12L)
    check("of_scrolled_recount_never_negative", f.onOverflow(400, -1) == LogFollow.Act.KEEP_POSITION && f.pill == 0L)
    val g = LogFollow()
    check("of_follow_scrolls", g.onOverflow(400, 12) == LogFollow.Act.SCROLL_TO_END && g.pill == 0L)

    // ---- dev-phone-vc37 N9: a filter hides the line being read; clearing it returns to that line, not 2 lines lower
    val snap = (0 until 20).map { if (it == 10 || it == 11) "noise $it" else "keep $it" }
    val w = LogWindow(); w.refill(snap, 100) // seqs 100..119; 110 + 111 are "noise"
    val a = LogAnchor()
    fun place(seq: Long, top: Int): Long { val i = w.indexOfSeq(seq).coerceIn(0, w.size - 1); val landed = w[i].seq; a.placed(seq, top, landed); return landed }
    var (t, tp) = a.target(110, -7)                         // reading seq 110 (scrolled up), row top -7 px
    w.setFilter("keep", false, emptySet()); w.refill(snap, 100)
    val stand = place(t, tp)
    check("an_hidden_goes_to_next", stand == 112L) { "stand=$stand" }
    w.setFilter("", false, emptySet()); w.refill(snap, 100)
    val back = a.target(stand, 0); t = back.first; tp = back.second
    check("an_clear_returns_to_read_line", t == 110L && tp == -7) { "t=$t tp=$tp" }
    check("an_back_clears", place(t, tp) == 110L && a.target(110, 0) == (110L to 0))
    // the user scrolled after the filter hid the line: the stand-in no longer on top → what is on top now wins
    w.setFilter("keep", false, emptySet()); w.refill(snap, 100)
    place(110, -7)
    check("an_user_scroll_wins", a.target(115, 3) == (115L to 3))
    // a second filter that still hides it keeps the original line
    val b2 = LogAnchor(); b2.placed(110, -7, 112)
    b2.placed(b2.target(112, 0).first, -7, 113)
    check("an_chain_keeps_original", b2.target(113, 0) == (110L to -7))

    // ---- review-ux-0.5 N17: a leading stamp shows as its time only; anything else unchanged
    fun st(s: String): String? = LogStamp.of(s)?.let { it.time + "|" + it.rest }
    check("ts_journal_iso", st("2026-11-15T04:05:09+00:00 consolu-testbed sshd[812]: Accepted") == "04:05:09|consolu-testbed sshd[812]: Accepted") { st("2026-11-15T04:05:09+00:00 consolu-testbed sshd[812]: Accepted").toString() }
    check("ts_docker_nanos", st("2026-11-15T04:05:09.123456789Z GET /health 200") == "04:05:09|GET /health 200")
    check("ts_space_comma", st("2026-11-15 04:05:09,481 INFO [api] ready") == "04:05:09|INFO [api] ready")
    check("ts_syslog", st("Nov  5 04:05:09 host cron[1]: x") == "04:05:09|host cron[1]: x") { st("Nov  5 04:05:09 host cron[1]: x").toString() }
    check("ts_nginx", st("2026/11/15 04:05:09 [error] 7#7: oops") == "04:05:09|[error] 7#7: oops")
    check("ts_bracketed", st("[2026-11-15 04:05:09] app.ERROR: boom") == "04:05:09|app.ERROR: boom")
    check("ts_offset_compact", st("2026-11-15T04:05:09+0800 x") == "04:05:09|x")
    check("ts_unbalanced_bracket", st("[2026-11-15 04:05:09 half") == null)
    check("ts_not_at_start", st("GET 2026-11-15T04:05:09Z /x") == null)
    check("ts_plain_text", st("Starting Consolu test service…") == null)
    check("ts_glued_word", st("2026-11-15T04:05:09Zabc") == null)
    check("ts_stamp_only", st("2026-11-15T04:05:09Z") == "04:05:09|")

    // ---- testbed10 (test bed 1.0): bash's job notice for the -F probe / a TERMed follow arrives on stderr; stderr only feeds
    // the error classifier, so it must classify as nothing (no error card, never a log line)
    val notices = listOf("Terminated                 timeout 0.2 tail -n 0 -F -- /dev/null > /dev/null 2>&1",
        "bash: line 1: 4242 Terminated              tail -n 200 -F -- '/var/log/app.log' 2>&1",
        "sh: 1: Terminated", "Terminated")
    check("tb_terminated_not_error", notices.all { com.lulabs.consolu.core.ws.LogCommands.errorOf(it) == null })
    // the classifier still catches the real stderr errors next to it
    check("tb_real_error_kept", com.lulabs.consolu.core.ws.LogCommands.errorOf("sudo: a password is required") != null)

    println("TOOLS10 LOGS: $passed/${passed + failed} passed")
    if (failed > 0) exitProcess(1)
}

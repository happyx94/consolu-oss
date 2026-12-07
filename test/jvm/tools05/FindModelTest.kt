package com.lulabs.consolu.ui.find.model

import com.lulabs.consolu.core.ws.FindParser
import com.lulabs.consolu.core.ws.FindQuery
import com.lulabs.consolu.core.ws.FindResult

// Lane tools05: pure-JVM test of ui/find/model/FindModel.kt over ws-core05's FindParser. No JUnit: run by
// tools/tools05_test.sh (main → "TOOLS05 FIND: N/N passed", exit 1 on fail).

private var passed = 0
private var failed = 0

private fun check(name: String, ok: Boolean, detail: () -> String = { "" }) {
    if (ok) { passed++; println("[PASS] $name") } else { failed++; println("[FAIL] $name ${detail()}") }
}

private val Q = FindQuery("/srv/app", "hello", regex = false, matchCase = null, wholeWord = false, includeGlob = null, includeHidden = false)

private fun bytes(s: String) = s.toByteArray(Charsets.UTF_8)

private fun rg(vararg lines: String) = bytes("@@engine rg\n" + lines.joinToString("") { it + "\n" })

fun main() {
    // ---- rows: a header per file + its matches, parser order
    val out = rg("/srv/app/a.py\u00002:5:say hello world", "/srv/app/a.py\u00009:1:hello again", "/srv/app/sub/b.txt\u00001:3:a hello")
    val r = FindParser.parse(out, "", 0, Q)
    check("parse_total_3", r.total == 3 && r.files.size == 2) { "$r" }
    val rows = FindRows.build(r, "/srv/app")
    check("rows_5", rows.size == 5) { "${rows.size}" }
    val h0 = rows[0] as? FindRow.Header
    check("header_rel_count", h0 != null && h0.rel == "a.py" && h0.count == 2 && !h0.perFileCapped) { "$h0" }
    check("header2_rel", (rows[3] as? FindRow.Header)?.rel == "sub/b.txt") { "${rows[3]}" }
    check("match_line_no", (rows[2] as? FindRow.Match)?.m?.line == 9)
    val m1 = (rows[1] as FindRow.Match).m
    check("match_span_highlight", m1.preview.substring(m1.matchStart, m1.matchEnd) == "hello") { "$m1" }
    check("sticky_header_at", FindRows.headerAt(rows, 0) == 0 && FindRows.headerAt(rows, 2) == 0 && FindRows.headerAt(rows, 4) == 3 &&
        FindRows.headerAt(rows, 5) == -1 && FindRows.headerAt(rows, -1) == -1)
    val col = FindRows.build(r, "/srv/app", setOf("/srv/app/a.py"))
    check("collapsed_file_keeps_header", col.size == 3 && (col[0] as FindRow.Header).collapsed && col[1] is FindRow.Header) { "$col" }

    // ---- paths
    check("rel_root_slash", FindRows.rel("/", "/etc/x.conf") == "etc/x.conf")
    check("rel_trailing_slash", FindRows.rel("/srv/app/", "/srv/app/x") == "x")
    check("rel_not_under", FindRows.rel("/srv/app", "/srv/application/x") == "/srv/application/x")
    check("abs_kept", FindRows.abs("/srv/app", "/srv/app/x") == "/srv/app/x")
    check("abs_relative", FindRows.abs("/srv/app", "x/y") == "/srv/app/x/y" && FindRows.abs("/", "x") == "/x")
    check("split_name_dir", FindRows.split("src/app/main.kt") == ("main.kt" to "src/app") && FindRows.split("a") == ("a" to ""))

    // ---- outcomes
    val s0 = FindOutcome.summarize(r, 0, FindEnd.EXITED, "")
    check("results_kind", s0.kind == FindOutcome.Kind.RESULTS && s0.total == 3 && s0.files == 2)
    check("rg_gitignore_note", FindOutcome.Note.GITIGNORE in s0.notes && FindOutcome.Note.CAPPED !in s0.notes) { "${s0.notes}" }
    val none = FindParser.parse(bytes("@@engine grep\n"), "", 1, Q)
    val s1 = FindOutcome.summarize(none, 1, FindEnd.EXITED, "")
    check("no_results", s1.kind == FindOutcome.Kind.NO_RESULTS && s1.engine == "grep" && FindOutcome.Note.GITIGNORE !in s1.notes) { "$s1" }
    val noeng = FindParser.parse(bytes("@@engine grep-noz\n"), "sh: 1: exec: grep: not found", 127, Q)
    check("no_rg_no_grep", FindOutcome.summarize(noeng, 127, FindEnd.EXITED, "sh: 1: exec: grep: not found").kind == FindOutcome.Kind.NO_ENGINE)
    check("no_rg_no_grep_busybox_text", FindOutcome.summarize(noeng, 127, FindEnd.EXITED, "sh: grep: command not found").kind == FindOutcome.Kind.NO_ENGINE)
    val badErr = "rg: regex parse error:\n    (?:hel(lo)\n    ^\nerror: unclosed group"
    val bad = FindParser.parse(rg(), badErr, 2, Q)
    val sb = FindOutcome.summarize(bad, 2, FindEnd.EXITED, badErr)
    check("bad_pattern_rg", sb.kind == FindOutcome.Kind.BAD_PATTERN && sb.detail != null) { "$sb" }
    val gErr = "grep: Unmatched ( or \\("
    check("bad_pattern_grep", FindOutcome.summarize(FindParser.parse(bytes("@@engine grep\n"), gErr, 2, Q), 2, FindEnd.EXITED, gErr).kind == FindOutcome.Kind.BAD_PATTERN)
    val pErr = "rg: /srv/app/secret: Permission denied (os error 13)"
    val perm0 = FindOutcome.summarize(FindParser.parse(rg(), pErr, 2, Q), 2, FindEnd.EXITED, pErr)
    check("permission_no_results", perm0.kind == FindOutcome.Kind.PERMISSION && perm0.unreadable == 1) { "$perm0" }
    val perm1 = FindOutcome.summarize(FindParser.parse(out, pErr + "\n" + pErr, 2, Q), 2, FindEnd.EXITED, pErr + "\n" + pErr)
    check("permission_with_results_note", perm1.kind == FindOutcome.Kind.RESULTS && FindOutcome.Note.UNREADABLE in perm1.notes && perm1.unreadable == 2) { "$perm1" }
    val tmo = FindParser.parse(rg(), "", 124, Q)
    check("timeout_server", FindOutcome.summarize(tmo, 124, FindEnd.EXITED, "").kind == FindOutcome.Kind.TIMEOUT)
    val tmo2 = FindOutcome.summarize(FindParser.parse(out, "", null, Q), null, FindEnd.TIMED_OUT, "")
    check("timeout_client_partial", tmo2.kind == FindOutcome.Kind.RESULTS && FindOutcome.Note.TIMED_OUT in tmo2.notes) { "$tmo2" }
    val st = FindOutcome.summarize(FindParser.parse(rg(), "", null, Q), null, FindEnd.STOPPED, "")
    check("stopped_no_results", st.kind == FindOutcome.Kind.NO_RESULTS && FindOutcome.Note.STOPPED in st.notes) { "$st" }
    val st2 = FindOutcome.summarize(FindParser.parse(out, "", null, Q), null, FindEnd.STOPPED, "")
    check("stopped_partial", st2.kind == FindOutcome.Kind.RESULTS && FindOutcome.Note.STOPPED in st2.notes)
    check("lost", FindOutcome.summarize(FindParser.parse(rg(), "", null, Q), null, FindEnd.LOST, "").kind == FindOutcome.Kind.LOST)
    val mErr = "rg: /nope: No such file or directory (os error 2)"
    check("missing_folder", FindOutcome.summarize(FindParser.parse(rg(), mErr, 2, Q), 2, FindEnd.EXITED, mErr).kind == FindOutcome.Kind.MISSING_FOLDER)
    val fErr = "rg: something odd happened"
    val ff = FindOutcome.summarize(FindParser.parse(rg(), fErr, 2, Q), 2, FindEnd.EXITED, fErr)
    check("failed_with_detail", ff.kind == FindOutcome.Kind.FAILED && ff.detail == fErr) { "$ff" }

    // ---- caps: 2,000 total, 200 per file
    val many = StringBuilder("@@engine rg\n")
    for (f in 0 until 21) for (l in 1..100) many.append("/srv/app/f$f.txt\u0000$l:1:hello $l\n")
    val rm = FindParser.parse(bytes(many.toString()), "", 0, Q)
    val sm = FindOutcome.summarize(rm, 0, FindEnd.EXITED, "")
    check("cap_2000", rm.total == 2000 && FindOutcome.Note.CAPPED in sm.notes) { "total=${rm.total} ${sm.notes}" }
    val one = StringBuilder("@@engine rg\n")
    for (l in 1..250) one.append("/srv/app/big.txt\u0000$l:1:hello\n")
    val r1 = FindParser.parse(bytes(one.toString()), "", 0, Q)
    val s1f = FindOutcome.summarize(r1, 0, FindEnd.EXITED, "")
    check("cap_200_per_file", r1.files.single().matches.size == 200 && FindOutcome.Note.PER_FILE_CAPPED in s1f.notes &&
        (FindRows.build(r1, "/srv/app")[0] as FindRow.Header).perFileCapped) { "${r1.files.single().matches.size} ${s1f.notes}" }

    // ---- skipped non-UTF-8 paths
    val bad8 = byteArrayOf(*bytes("@@engine rg\n/srv/app/"), 0xFF.toByte(), *bytes(".txt\u00001:1:hello\n/srv/app/ok.txt\u00001:1:hello\n"))
    val r8 = FindParser.parse(bad8, "", 0, Q)
    val s8 = FindOutcome.summarize(r8, 0, FindEnd.EXITED, "")
    check("skipped_path_counted", r8.total == 1 && s8.skipped == 1 && FindOutcome.Note.SKIPPED_PATHS in s8.notes) { "$r8" }

    // ---- long line: the match stays in view within the 240-char preview
    val longLine = "x".repeat(800) + "hello" + "y".repeat(400)
    val rl = FindParser.parse(rg("/srv/app/l.txt\u00001:801:$longLine"), "", 0, Q)
    val ml = rl.files.single().matches.single()
    check("preview_keeps_match", ml.preview.length <= 242 && ml.preview.substring(ml.matchStart, ml.matchEnd) == "hello") {
        "len=${ml.preview.length} span=${ml.matchStart}..${ml.matchEnd}" }

    // ---- grep without -Z (busybox)
    val rz = FindParser.parse(bytes("@@engine grep-noz\n/srv/app/z.txt:7:say hello\n"), "", 0, Q)
    check("grep_noz_parse", rz.total == 1 && rz.files.single().matches.single().line == 7 && rz.engine == "grep") { "$rz" }

    // ---- FindBuffer
    val fb = FindBuffer(10)
    check("buf_add", fb.add(bytes("abc\nde"), 0, 6) && fb.size == 6)
    check("buf_complete_lines", String(fb.completeLines()) == "abc\n")
    check("buf_cap", !fb.add(bytes("fghij"), 0, 5) && fb.full && fb.size == 10 && String(fb.all()) == "abc\ndefghi") { String(fb.all()) }
    check("buf_after_full", !fb.add(bytes("k"), 0, 1) && fb.size == 10)
    val fb2 = FindBuffer()
    var ok2 = true
    val chunk = ByteArray(32 * 1024) { if (it % 64 == 63) '\n'.code.toByte() else 'a'.code.toByte() }
    var adds = 0
    while (fb2.add(chunk, 0, chunk.size)) adds++
    ok2 = ok2 && fb2.size == 4 shl 20 && fb2.full
    check("buf_4mib_cap", ok2 && adds == 128) { "size=${fb2.size} adds=$adds" }
    val lines = fb2.completeLines()
    check("buf_complete_ends_nl", lines.isNotEmpty() && lines.last() == '\n'.code.toByte())

    // ---- empty FindResult (no output at all, e.g. a closed channel before the header)
    val empty = FindParser.parse(ByteArray(0), "", null, Q)
    check("empty_output_stopped", FindOutcome.summarize(empty, null, FindEnd.STOPPED, "").kind == FindOutcome.Kind.NO_RESULTS)
    check("empty_result_rows", FindRows.build(FindResult("rg", emptyList(), 0, false, 0, null), "/").isEmpty())

    println("TOOLS05 FIND: $passed/${passed + failed} passed")
    if (failed > 0) System.exit(1)
}

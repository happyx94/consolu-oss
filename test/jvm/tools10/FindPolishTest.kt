package com.lulabs.consolu.ui.find.model

import kotlin.system.exitProcess

// Lane tools10 (Consolu 1.0): pure-JVM tests of Find's 1.0 logic — review-ux-0.5 N4 (a bad pattern shows the tool's own
// lines, caret kept under the right character, instead of only "rg: regex parse error:"). Run by tools/tools10_test.sh
// (main → "TOOLS10 FIND: N/N passed").

private var passed = 0
private var failed = 0

private fun check(name: String, ok: Boolean, detail: () -> String = { "" }) {
    if (ok) { passed++; println("[PASS] $name") } else { failed++; println("[FAIL] $name ${detail()}") }
}

fun main() {
    // rg 14's exact shape (pattern line + caret line indented by 4, then "error: …")
    val rg = "rg: regex parse error:\n    (?:hel(lo)\n    ^\nerror: unclosed group\n"
    val b = FindOutcome.badPatternBlock(rg)
    check("bp_rg_block", b == "rg: regex parse error:\n    (?:hel(lo)\n    ^\nerror: unclosed group") { b.toString() }
    // the caret's column is kept (it sits under the "(" it points at)
    val lines = b?.split('\n') ?: emptyList()
    check("bp_caret_aligned", lines.size == 4 && lines[2].indexOf('^') == 4 && lines[1][4] == '(') { lines.toString() }
    // CRLF, a later unrelated message and a permission line don't join the block
    val mixed = "rg: regex parse error:\r\n    a[b\r\n     ^\r\nerror: unclosed character class\r\nrg: /srv/x: Permission denied (os error 13)\n"
    val m = FindOutcome.badPatternBlock(mixed)
    check("bp_stops_at_next_message", m == "rg: regex parse error:\n    a[b\n     ^\nerror: unclosed character class") { m.toString() }
    // GNU grep: one line
    check("bp_grep_one_line", FindOutcome.badPatternBlock("grep: Unmatched ( or \\(\n") == "grep: Unmatched ( or \\(")
    // controls / bidi / invisibles can't reorder or hide text; tab = space
    val odd = FindOutcome.badPatternBlock("rg: regex parse error:\n    a\u202Eb\u200Bc\td\u0007\nerror: x")
    check("bp_sanitised", odd == "rg: regex parse error:\n    a\uFFFDb\uFFFDc d\uFFFD\nerror: x") { odd.toString() }
    // bounded: ≤ 8 lines, ≤ 600 chars
    val long = "rg: regex parse error:\n" + (1..30).joinToString("\n") { "    " + "x".repeat(60) }
    val lb = FindOutcome.badPatternBlock(long) ?: ""
    check("bp_bounded", lb.split('\n').size <= 8 && lb.length <= 600) { "${lb.split('\n').size} lines, ${lb.length} chars" }
    // nothing pattern-like → null; the summary falls back to the first line (unchanged rule)
    check("bp_none", FindOutcome.badPatternBlock("rg: /x: No such file or directory (os error 2)") == null)

    // ---- N13: the editor selects the match (col 1-based, UTF-16; long-line windows send the line only)
    fun t(m: com.lulabs.consolu.core.ws.FindMatch) = FindOpen.of(m).let { "${it.line}:${it.col}:${it.len}" }
    check("op_plain", t(com.lulabs.consolu.core.ws.FindMatch("a.kt", 12, "val port = 22", 4, 8)) == "12:5:4")
    check("op_first_col", t(com.lulabs.consolu.core.ws.FindMatch("a.kt", 3, "port: 22", 0, 4)) == "3:1:4")
    check("op_cjk_surrogate", t(com.lulabs.consolu.core.ws.FindMatch("a.md", 7, "通訊埠 😀 port", 7, 11)) == "7:8:4")
    check("op_window_line_only", t(com.lulabs.consolu.core.ws.FindMatch("a.min.js", 1, "…xx port yy…", 4, 8)) == "1:null:null")
    check("op_no_span_line_only", t(com.lulabs.consolu.core.ws.FindMatch("a.kt", 9, "whatever", 0, 0)) == "9:null:null")
    // end to end with the real parser: a > 240-char line gets a "…" window → line only; a short one → its own column
    val q = com.lulabs.consolu.core.ws.FindQuery("/srv", "needle", false, null, false, "", false)
    val longLine = "x".repeat(300) + "needle" + "y".repeat(10)
    val f = com.lulabs.consolu.core.ws.FindParser.MatchFinder(q).match("big.txt", 2, longLine, -1)
    check("op_parser_window", f.preview.startsWith("…") && t(f) == "2:null:null") { "${f.preview.take(5)} ${t(f)}" }
    val g = com.lulabs.consolu.core.ws.FindParser.MatchFinder(q).match("s.txt", 4, "a needle b", -1)
    check("op_parser_short", t(g) == "4:3:6") { t(g) }
    val qp = com.lulabs.consolu.core.ws.FindQuery("/srv", "port", false, null, false, "", false)
    val c = com.lulabs.consolu.core.ws.FindParser.MatchFinder(qp).match("z.md", 5, "通訊埠 😀 port", -1)
    check("op_parser_utf16", t(c) == "5:8:4") { t(c) }

    println("TOOLS10 FIND: $passed/${passed + failed} passed")
    if (failed > 0) exitProcess(1)
}

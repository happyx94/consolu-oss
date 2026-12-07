package com.lulabs.consolu.ui.git

import com.lulabs.consolu.core.ws.GitParser
import com.lulabs.consolu.core.ws.GitProbe
import java.io.File

/*
 * Consolu 1.2.43 lane C78-B — fix103 (phone report 1.2.42 finding 1 + rev-vc89 NIT-2 / NIT-5). No JUnit; tools/fix103_test.sh.
 * GitParser.errorOf is called directly (it exists in vc89 too); GitParser.kept / MAX_TEXT and GitErrorText.stateDetail / own
 * are reached by reflection, so the vc89 CONTROL (Git.kt MAX_TEXT = 400 private, no kept, no own) compiles and FAILS row by row.
 *  E. end to end: git's text → GitParser.errorOf → GitProbe.Error.text → GitErrorText.stateDetail (what the card shows):
 *     30 lines → 16 + 「…」; 2,000 chars with no newline → 1,200 ending 「…」; exactly 16 lines / exactly 1,200 chars kept
 *     whole; a surrogate pair at the 1,200 cut never split; the phone's 25 × ~120-char lines end 「…」; the DubiousOwnership
 *     fallback path uses the same rule; a huge message is kept ≤ 8 KB (memory bound) yet ≥ 1,200.
 *  K. GitParser.kept: ≤ MAX_TEXT, surrogate-safe at the 8 KB cut, short text unchanged.
 *  C. ANSI CSI (ESC [ … final byte) dropped before the cut (NIT-5).
 *  O. GitErrorText.own: Consolu's own fallbacks recognised (with exit codes), git's words never (NIT-2).
 *  S. sources (comments stripped): Git.kt has no `.take(MAX_TEXT)`; GitActivity errorState / page.error route own words to a
 *     localized body and use stateDetail (no `take(4000)`); 5 new strings in EN + 繁中 with matching %1$d.
 *  N. 1.2.44 C79-B (rev-vc90 NIT-1..3) + C79-C (rev-vc91 SHOULD-1): full ECMA-48 / OSC / C1 strip; strip before the 8 KB cut
 *     on the card path too (GitParser.failure / probe / errorOf → stateDetail, N2.card_*); the strip's 65,536 scan bound.
 *     1.2.45 C80-B (rev-vc91b NIT-1 / NIT-3): an OSC cut by the scan bound leaves nothing (N2.strip_scan_bound_osc_*); the strip
 *     runs to a bounded fixed point so parser text == card text (N4.*).
 *     1.2.46 C81-B (rev-vc92b NIT-1 / NIT-2): the bound + fallback is exercised by nested OSCs (N4.nested_bounded_fixed_point);
 *     a CSI cut short by ESC / U+009B is cancelled on its own and never eats the text after it (N4.nit2_*).
 */

private var passed = 0
private var failed = 0

private fun check(name: String, ok: Boolean, detail: () -> String = { "" }) {
    if (ok) { passed++; println("[PASS] $name") } else { failed++; println("[FAIL] $name ${detail()}") }
}

private val missing = LinkedHashSet<String>()
private const val RU = "com.lulabs.consolu.ui.git.model.GitErrorText"
private const val GP = "com.lulabs.consolu.core.ws.GitParser"

private fun call(cls: String, name: String, vararg args: Any?): Any? = try {
    val c = Class.forName(cls)
    val inst = c.getField("INSTANCE").get(null)
    val m = c.methods.firstOrNull { it.name == name && it.parameterTypes.size == args.size }
        ?: throw NoSuchMethodException("$cls.$name/${args.size}")
    m.invoke(inst, *args)
} catch (t: Throwable) {
    val r = (t as? java.lang.reflect.InvocationTargetException)?.targetException ?: t
    missing.add("${r.javaClass.simpleName}: ${r.message}"); null
}

private fun constInt(cls: String, name: String): Int? = try {
    Class.forName(cls).getField(name).getInt(null)
} catch (t: Throwable) { missing.add("${t.javaClass.simpleName}: $name"); null }

private fun shown(raw: String?): String? = call(RU, "stateDetail", raw) as String?
private fun kept(s: String): String? = call(GP, "kept", s) as String?
private fun ownKind(e: GitProbe.Error?): String? = call(RU, "own", e)?.let { o ->
    try { o.javaClass.getMethod("getKind").invoke(o).toString() } catch (t: Throwable) { missing.add("own.kind"); null }
}
private fun ownExit(e: GitProbe.Error?): Int? = call(RU, "own", e)?.let { o ->
    try { o.javaClass.getMethod("getExit").invoke(o) as Int? } catch (t: Throwable) { missing.add("own.exit"); null }
}
/** 1.2.44 C79-B (rev-vc90 NIT-4): GitErrorText.own takes the parser's typed GitProbe.Error (vc90: a String — CONTROL fails). */
private val typedOwn: Boolean = try {
    Class.forName(RU).methods.any { it.name == "own" && it.parameterTypes.size == 1 && it.parameterTypes[0] == GitProbe.Error::class.java }
} catch (_: Throwable) { false }
/** GitProbe.Error.own by reflection (vc90 has no such field), as its enum name; null = none / missing. */
private fun typedField(e: GitProbe.Error?): String? = try { e?.javaClass?.getMethod("getOwn")?.invoke(e)?.toString() } catch (_: Throwable) { missing.add("Error.own"); null }

/** What the Status / History card shows for git's [text] (the app's whole path). */
private fun card(text: String, dir: String = "/srv/r"): String? {
    val p = GitParser.errorOf(text, dir)
    return if (p is GitProbe.Error) shown(p.text) else null
}

private fun noLoneSurrogate(s: String): Boolean {
    var i = 0
    while (i < s.length) {
        val c = s[i]
        if (Character.isHighSurrogate(c)) { if (i + 1 >= s.length || !Character.isLowSurrogate(s[i + 1])) return false; i += 2; continue }
        if (Character.isLowSurrogate(c)) return false
        i++
    }
    return true
}

// ------------------------------------------------------------------------------------------------ E
private fun groupE() {
    val thirty = (1..30).joinToString("\n") { "error: line %02d of a long git message".format(it) }
    val d30 = card(thirty)
    val l30 = d30?.split('\n') ?: emptyList()
    check("E.30_lines_cut_to_16_plus_ellipsis", l30.size == 17 && l30[0] == "error: line 01 of a long git message" &&
        l30[15] == "error: line 16 of a long git message" && l30[16] == "…") { "lines=${l30.size} last=${l30.lastOrNull()} len=${d30?.length}" }

    val two = "w".repeat(2000)
    val d2 = card(two)
    check("E.2000_chars_no_newline_cut_to_1200_ellipsis", d2 != null && d2.length == 1200 && d2.endsWith("…") && d2.startsWith("www")) {
        "len=${d2?.length} end=${d2?.takeLast(3)}" }

    val sixteen = (1..16).joinToString("\n") { "hint: exactly sixteen lines, this is line %02d, kept whole".format(it) }
    check("E.exactly_16_lines_kept_whole", sixteen.length > 400 && card(sixteen) == sixteen) { "srclen=${sixteen.length} got=${card(sixteen)?.length}" }

    val exact = "y".repeat(1200)
    check("E.exactly_1200_chars_kept_whole", card(exact) == exact) { "len=${card(exact)?.length}" }

    val emoji = "a".repeat(1198) + "\uD83D\uDE00" + "b".repeat(300)
    val de = card(emoji)
    check("E.surrogate_pair_at_1200_cut_never_split", de != null && de.length <= 1200 && de.endsWith("…") && noLoneSurrogate(de) &&
        de.startsWith("a".repeat(1198))) { "len=${de?.length} end=${de?.takeLast(2)?.map { it.code }}" }

    // the 1.2.42 phone case: 24 alternates lines (~120 chars) + fatal → 「…」 at the end
    val phone = (1..24).joinToString("\n") {
        "error: unable to normalize alternate object path: /nonexistent/c77/alt-%02d-a-fairly-long-path-segment-so-the-line-is-wider-than-the-phone".format(it)
    } + "\nfatal: bad object HEAD"
    val dp = card(phone)
    // 1.2.44 C79-B (rev-vc90 NIT-3, expectation changed): the 1,200 cut now ends at the line break 104 chars before it — 8 whole
    // 136-char lines + "\n…" (1,097 chars); vc90 cut mid-line at 1,200 (the old row wanted > 1,100)
    val pl = dp?.split('\n') ?: emptyList()
    check("E.phone_25_long_lines_cut_at_line_break", dp != null && dp.endsWith("\n…") && dp.length == 1097 && pl.size == 9 &&
        pl.dropLast(1).withIndex().all { (i, l) -> l == phone.split('\n')[i] }) { "len=${dp?.length} nl=${dp?.count { it == '\n' }}" }

    val dub = "fatal: detected dubious ownership in repository at '/'\n" + (1..29).joinToString("\n") { "To add an exception, line $it" }
    val pd = GitParser.errorOf(dub, "/")
    val dd = (pd as? GitProbe.Error)?.let { shown(it.text) }
    check("E.dubious_fallback_same_rule", pd is GitProbe.Error && dd != null && dd.split('\n').size == 17 && dd.endsWith("\n…")) {
        "probe=${pd.javaClass.simpleName} lines=${dd?.split('\n')?.size}" }

    val huge = (1..4000).joinToString("\n") { "warning: huge output line $it" }
    val ph = GitParser.errorOf(huge, "/srv/r") as? GitProbe.Error
    check("E.huge_kept_within_memory_bound", ph != null && ph.text.length in 1200..8192) { "kept=${ph?.text?.length}" }
    val dh = ph?.let { shown(it.text) }
    check("E.huge_shown_16_plus_ellipsis", dh != null && dh.split('\n').size == 17 && dh.endsWith("\n…")) { "lines=${dh?.split('\n')?.size}" }
}

// ------------------------------------------------------------------------------------------------ K
private fun groupK() {
    val max = constInt(GP, "MAX_TEXT")
    check("K.max_text_8192", max == 8192) { "MAX_TEXT=$max" }
    check("K.short_unchanged", kept("fatal: x") == "fatal: x")
    val k = kept("a".repeat(8191) + "\uD83D\uDE00" + "z")
    check("K.surrogate_safe_at_8k", k != null && k.length == 8191 && noLoneSurrogate(k)) { "len=${k?.length}" }
    val k2 = kept("q".repeat(20000))
    check("K.bounded", k2 != null && k2.length == 8192) { "len=${k2?.length}" }
}

// ------------------------------------------------------------------------------------------------ C
private fun groupC() {
    val esc = "\u001B"
    check("C.csi_color_dropped", card("error: ${esc}[31mred${esc}[0m path") == "error: red path") { "got=${card("error: ${esc}[31mred${esc}[0m path")}" }
    check("C.csi_params_and_private_dropped", shown("a${esc}[1;33;40mb${esc}[?25lc${esc}[2Kd") == "abcd") { "got=${shown("a${esc}[1;33;40mb${esc}[?25lc${esc}[2Kd")}" }
    // dropped BEFORE the cut: 16 lines of 70 visible chars + colour codes stay whole (with codes they'd pass 1,200)
    val col = (1..16).joinToString("\n") { "${esc}[31m" + "e".repeat(70) + "${esc}[0m" }
    val dc = shown(col)
    check("C.csi_dropped_before_cut", dc != null && dc == (1..16).joinToString("\n") { "e".repeat(70) }) { "len=${dc?.length}" }
    check("C.plain_question_mark_text_kept", shown("git says ?[31m literally") == "git says ?[31m literally")
}

// ------------------------------------------------------------------------------------------------ N (1.2.44 C79-B, rev-vc90 NIT-1..3)
private fun groupN() {
    val esc = '\u001B'
    // NIT-1: full ECMA-48 parameter bytes (0x30–0x3F: colon SGR, private < = > ?), OSC strings, C1 CSI U+009B
    check("N1.colon_sgr_dropped", shown("a${esc}[38:2:255:0:0mred${esc}[0m b") == "ared b") { "got=${shown("a${esc}[38:2:255:0:0mred${esc}[0m b")}" }
    check("N1.private_gt_params_dropped", shown("x${esc}[>4;2my${esc}[=1;2cz${esc}[<0;1;2Mw") == "xyzw") { "got=${shown("x${esc}[>4;2my${esc}[=1;2cz${esc}[<0;1;2Mw")}" }
    check("N1.osc_title_bel_dropped", shown("before${esc}]0;window title\u0007after") == "beforeafter") { "got=${shown("before${esc}]0;window title\u0007after")}" }
    check("N1.osc_link_st_dropped", shown("${esc}]8;;https://x.example/${esc}\\link${esc}]8;;${esc}\\ end") == "link end") {
        "got=${shown("${esc}]8;;https://x.example/${esc}\\link${esc}]8;;${esc}\\ end")}" }
    check("N1.c1_csi_9b_dropped", shown("p\u009B31mq\u009B0mr\u009B?25ls") == "pqrs") { "got=${shown("p\u009B31mq\u009B0mr\u009B?25ls")}" }
    check("N1.card_end_to_end_mixed", card("error: ${esc}]0;t\u0007${esc}[1:4mbold${esc}[m \u009B2Kdone") == "error: bold done") {
        "got=${card("error: ${esc}]0;t\u0007${esc}[1:4mbold${esc}[m \u009B2Kdone")}" }
    // git's own '?' text (git prints ESC as '?') is plain text and is KEPT, as the owner left it
    check("N1.git_question_mark_text_kept", card("error: ?[31mred?[0m path") == "error: ?[31mred?[0m path") { "got=${card("error: ?[31mred?[0m path")}" }
    // NIT-2: strip first, then the 8 KB memory cut — a sequence straddling 8,192 is gone whole (vc90: "ESC[31" stayed)
    val pre = "$esc[0m".repeat(2047) // 8,188 chars of escapes only
    val straddle = pre + "$esc[31mVISIBLE"
    check("N2.straddle_8192_stripped_whole", straddle.length > 8192 && shown(straddle) == "VISIBLE") {
        "got=${shown(straddle)?.map { it.code }?.take(12)}" }
    // 1.2.44 C79-C (rev-vc91 SHOULD-1): the same input through the app's whole card path — GitParser.failure → errorOf →
    // GitProbe.Error.text → stateDetail (the reviewer's probe). The vc91 candidate cut at 8,192 in errorOf first: "ESC[31".
    val cf = GitParser.failure(ByteArray(0), straddle, 1, "/srv/r") as? GitProbe.Error
    check("N2.card_straddle_8192", cf != null && typedField(cf) == null && shown(cf.text) == "VISIBLE") {
        "got=${cf?.let { shown(it.text) }?.map { it.code }?.take(12)}" }
    check("N2.card_straddle_8192_error_text_clean", cf != null && cf.text == "VISIBLE") {
        "len=${cf?.text?.length} esc=${cf?.text?.count { it == esc }}" }
    val cp = GitParser.probe("", straddle, 128, "/srv/r") as? GitProbe.Error
    check("N2.card_straddle_8192_probe_path", cp != null && shown(cp.text) == "VISIBLE") { "got=${cp?.let { shown(it.text) }?.take(12)}" }
    check("N2.card_straddle_8192_via_card", card(straddle) == "VISIBLE") { "got=${card(straddle)?.map { it.code }?.take(12)}" }
    // the strip's own memory bound: only the first 65,536 units are scanned; a CSI cut short there is dropped too
    val huge = "$esc[0m".repeat(16383) + "$esc[31mTAIL" // 65,532 escape chars, then a CSI across 65,536
    val ch = GitParser.failure(ByteArray(0), huge, 1, "/srv/r") as? GitProbe.Error
    check("N2.strip_scan_bound_no_remnant", ch != null && ch.text.none { it == esc || it == '\u009B' } && ch.text.length <= 8192 &&
        constInt(GP, "STRIP_SCAN") == 65536) { "len=${ch?.text?.length} esc=${ch?.text?.count { it == esc }}" }
    val words = "$esc[2m" + "w".repeat(70_000) // plain words past the scan bound: still a full 8 KB kept, surrogate rule intact
    val cw = GitParser.failure(ByteArray(0), words, 1, "/srv/r") as? GitProbe.Error
    check("N2.strip_scan_bound_keeps_8k_words", cw != null && cw.text.length == 8192 && cw.text.all { it == 'w' }) { "len=${cw?.text?.length}" }
    // 1.2.45 C80-B (rev-vc91b NIT-1): an OSC string cut by the 65,536 scan bound is dropped too (vc91: `ESC]0;titl` stayed)
    val oscCut = "$esc[0m".repeat(16382) + "$esc]0;title-goes-on\u0007 after" // 65,528 + `ESC]0;titl` = 65,536
    val co = GitParser.failure(ByteArray(0), oscCut, 1, "/srv/r") as? GitProbe.Error
    check("N2.strip_scan_bound_osc_no_remnant", co != null && co.text.none { it == esc } && co.text.isEmpty()) {
        "len=${co?.text?.length} esc=${co?.text?.count { it == esc }} head=${co?.text?.take(10)?.map { it.code }}" }
    val stCut = "$esc[0m".repeat(16382) + "$esc]0;tit$esc\\after" // the bound falls between the ST's ESC and its backslash
    val cs = GitParser.failure(ByteArray(0), stCut, 1, "/srv/r") as? GitProbe.Error
    check("N2.strip_scan_bound_osc_st_cut_no_remnant", cs != null && cs.text.none { it == esc } && cs.text.isEmpty()) {
        "len=${cs?.text?.length} esc=${cs?.text?.count { it == esc }}" }
    check("N2.osc_inside_bound_unterminated_kept_as_before", (call(GP, "stripEscapes", "a$esc]0;open title") as String?) == "a$esc]0;open title")
    // 1.2.45 C80-B (rev-vc91b NIT-3): the strip runs to a fixed point, so the parser's text and the card's second strip agree
    val dbl = "x $esc$esc[0m[1] item"
    val cd = GitParser.errorOf(dbl, "/srv/r") as? GitProbe.Error
    // 1.2.45 C80-C (rev-vc92 SHOULD-1): a lone ESC before ESC / U+009B is dropped on its own, so `[1]` survives
    check("N4.double_strip_parser_equals_card", cd != null && cd.text == "x [1] item" && shown(cd.text) == "x [1] item") {
        "text=${cd?.text?.map { it.code }} card=${cd?.let { shown(it.text) }}" }
    check("N4.strip_idempotent_stray_esc", cd != null && (call(GP, "stripEscapes", cd.text) as String?) == cd.text)
    val brief = "$esc$esc[0m[1] item"
    val cb = GitParser.errorOf(brief, "/srv/r") as? GitProbe.Error
    check("N4.reviewer_probe_same_on_both", cb != null && cb.text == "[1] item" && cb.text.none { it == esc } && shown(cb.text) == cb.text.trim()) {
        "text=${cb?.text?.map { it.code }} card=${cb?.let { shown(it.text) }}" }
    val s1 = call(GP, "stripEscapes", brief) as String?
    check("N4.lone_esc_strip_twice_unchanged", s1 == "[1] item" && (call(GP, "stripEscapes", s1) as String?) == s1) { "got=${s1?.map { it.code }}" }
    val s9b = call(GP, "stripEscapes", "a $esc\u009B31m[2] b") as String?
    check("N4.lone_esc_before_c1_csi_dropped", s9b == "a [2] b") { "got=${s9b?.map { it.code }}" }
    check("N4.lone_esc_keeps_git_question_mark", (call(GP, "stripEscapes", "$esc${esc}[31m?[31m x") as String?) == "?[31m x")
    // 1.2.46 C81-B (rev-vc92b NIT-1): the old nested input ends in ONE pass since C80-C's lone-ESC rule (kept as a one-pass row);
    // C81-B's cut-CSI rule (NIT-2) also cancels the reviewer's `ESC[`×40 shape in one pass, so the 16-pass bound + drop-all
    // fallback is reached with nested unterminated OSCs: each pass can only remove the innermost `ESC]x BEL`.
    val nest = "$esc".repeat(40) + "[0m".repeat(40) + "end"
    val sn = call(GP, "stripEscapes", nest) as String?
    check("N4.nested_one_pass_fixed_point", sn == "[0m".repeat(39) + "end" && (call(GP, "stripEscapes", sn) as String?) == sn) {
        "got=${sn?.take(12)} len=${sn?.length}" }
    val osn = "$esc]x".repeat(40) + "\u0007".repeat(40) + "end" // 40 passes > the bound: 16 pass, then leftovers' ESC dropped
    val so = call(GP, "stripEscapes", osn) as String?
    check("N4.nested_bounded_fixed_point", so != null && so == "]x".repeat(24) + "\u0007".repeat(24) + "end" && so.none { it == esc } &&
        (call(GP, "stripEscapes", so) as String?) == so && so.endsWith("end")) { "got=${so?.take(12)} len=${so?.length}" }
    val csn = "$esc[".repeat(40) + "0m" + "1m".repeat(40) + "end" // rev-vc92b NIT-1's shape: vc92 hit the bound; now cancelled in 1 pass
    val sc = call(GP, "stripEscapes", csn) as String?
    check("N4.nit2_nested_cut_csi_cancelled", sc == "1m".repeat(40) + "end" && (call(GP, "stripEscapes", sc) as String?) == sc) {
        "got=${sc?.take(12)} len=${sc?.length}" }
    // 1.2.46 C81-B (rev-vc92b NIT-2): a CSI cut short by ESC / U+009B is cancelled on its own, so it never eats the text after
    val n2a = call(GP, "stripEscapes", "$esc[$esc[0m1m tail") as String?
    check("N4.nit2_cut_csi_keeps_text", n2a == "1m tail") { "got=${n2a?.map { it.code }}" }
    val n2b = call(GP, "stripEscapes", "a \u009B$esc[0m b") as String?
    check("N4.nit2_cut_c1_csi_keeps_text", n2b == "a  b") { "got=${n2b?.map { it.code }}" }
    val n2c = call(GP, "stripEscapes", "a $esc[31\u009B0m b") as String?
    check("N4.nit2_csi_params_cut_by_c1", n2c == "a  b") { "got=${n2c?.map { it.code }}" }
    val n2d = call(GP, "stripEscapes", "a \u009B1;\u009B0m b") as String?
    check("N4.nit2_c1_params_cut_by_c1", n2d == "a  b") { "got=${n2d?.map { it.code }}" }
    val n2e = call(GP, "stripEscapes", "a $esc[ $esc[0m!b") as String?
    check("N4.nit2_cut_csi_intermediate_keeps_text", n2e == "a !b") { "got=${n2e?.map { it.code }}" }
    val n2f = GitParser.errorOf("fatal: $esc[$esc[0m1m tail", "/srv/r") as? GitProbe.Error
    check("N4.nit2_card_text_same", n2f != null && n2f.text == "fatal: 1m tail" && shown(n2f.text) == "fatal: 1m tail") {
        "text=${n2f?.text?.map { it.code }}" }
    check("N4.nit2_cut_csi_at_end_unchanged", (call(GP, "stripEscapes", "a $esc[31") as String?) == "a $esc[31")
    check("N4.nit2_sgr_untouched", (call(GP, "stripEscapes", "$esc[1;31merror$esc[0m: x") as String?) == "error: x")
    check("N4.nit2_osc_rows_unchanged", (call(GP, "stripEscapes", "a$esc]0;t\u0007b") as String?) == "ab" &&
        (call(GP, "stripEscapes", "a$esc]0;t$esc\\b") as String?) == "ab")
    check("N4.strip_passes_const_16", constInt(GP, "STRIP_PASSES") == 16)
    check("N4.plain_text_untouched", (call(GP, "stripEscapes", "git says ?[31m [1] item") as String?) == "git says ?[31m [1] item")
    // NIT-3: the 1,200 cut ends at a line break within the last 200 chars (then "\n…"), else mid-line as before
    val nl = (1..20).joinToString("\n") { "n".repeat(99) } // 100-char lines: break at 1,099 (100 before the 1,199 cut)
    val dn = shown(nl)
    check("N3.cut_at_line_break_within_200", dn != null && dn.length == 1101 && dn.endsWith("\n…") && dn.split('\n').size == 12 &&
        dn.split('\n').dropLast(1).all { it == "n".repeat(99) }) { "len=${dn?.length} lines=${dn?.split('\n')?.size}" }
    val far = "h".repeat(900) + "\n" + "v".repeat(1000) // the only break is 298 chars before the cut → old behaviour
    val df = shown(far)
    check("N3.no_break_within_200_cut_mid_line", df != null && df.length == 1200 && df.endsWith("v…") && df.count { it == '\n' } == 1) {
        "len=${df?.length}" }
    val none = "w".repeat(1500)
    check("N3.no_break_at_all_unchanged", shown(none).let { it != null && it.length == 1200 && it.endsWith("…") })
    val sur = "a".repeat(1100) + "\n" + "b".repeat(97) + "\uD83D\uDE00" + "c".repeat(300) // break at 1,100; pair at 1,198
    val ds = shown(sur)
    check("N3.break_cut_keeps_surrogates_whole", ds != null && ds == "a".repeat(1100) + "\n…" && noLoneSurrogate(ds)) { "len=${ds?.length}" }
    val l16 = (1..30).joinToString("\n") { "k".repeat(90) } // 16 × 91 = 1,456 > 1,200: lines cap, then the char cap at a break
    val dk = shown(l16)
    check("N3.max_16_lines_and_1200_rule_kept", dk != null && dk.length <= 1200 && dk.split('\n').size <= 17 && dk.endsWith("\n…") &&
        dk.split('\n').dropLast(1).all { it == "k".repeat(90) }) { "len=${dk?.length} lines=${dk?.split('\n')?.size}" }
    check("N3.cut_back_const_200", constInt(RU, "CUT_BACK") == 200)
}

// ------------------------------------------------------------------------------------------------ O
// 1.2.44 C79-B (rev-vc90 NIT-4, expectations changed): own() now reads the parser's TYPED fallback (GitProbe.Error.own), not
// the text, so every O row builds its Error through GitParser (the vc90 rows passed bare strings to own(String)).
private fun groupO() {
    val dir = "/srv/r"
    val na3 = GitParser.probe("", "", 3, dir) as? GitProbe.Error
    check("O.no_answer_exit", typedOwn && ownKind(na3) == "NO_ANSWER" && ownExit(na3) == 3 && na3?.text == "No answer from git (exit 3)") { "text=${na3?.text}" }
    val nam = GitParser.probeMany("@@dir 0\n", listOf("/a"))["/a"] as? GitProbe.Error
    check("O.no_answer", typedOwn && ownKind(nam) == "NO_ANSWER" && ownExit(nam) == null && nam?.text == "No answer from git") { "text=${nam?.text}" }
    val f = GitParser.errorOf("", dir) as? GitProbe.Error
    check("O.parser_fallback_recognised", typedOwn && ownKind(f) == "FAILED" && ownExit(f) == null && f?.text == "git failed") { "text=${f?.text}" }
    val f128 = GitParser.failure(ByteArray(0), "", 128, dir) as? GitProbe.Error
    check("O.failed_exit", typedOwn && ownKind(f128) == "FAILED" && ownExit(f128) == 128 && f128?.text == "git failed (exit 128)") { "text=${f128?.text}" }
    val t = GitParser.failure(ByteArray(0), "", null, dir) as? GitProbe.Error
    check("O.parser_timeout_recognised", typedOwn && ownKind(t) == "TIMEOUT" && ownExit(t) == null && t?.text == "git didn't answer in time") { "text=${t?.text}" }
    val pt = GitParser.probe("", "", null, dir) as? GitProbe.Error
    check("O.timeout", typedOwn && ownKind(pt) == "TIMEOUT" && ownExit(pt) == null) { "text=${pt?.text}" }
    check("O.typed_field_on_error", typedField(f128) == "FAILED" && typedField(na3) == "NO_ANSWER" && typedField(t) == "TIMEOUT") {
        "f128=${typedField(f128)}" }
    check("O.class_present", typedOwn)
    // git's own words are never taken for Consolu's — not even when they read exactly like a fallback (NIT-4)
    for ((i, s) in listOf("fatal: git failed", "git failed\nhint: more", "error: No answer from git", "git didn't answer in time (exit 2)",
            "git failed", "No answer from git", "git failed (exit 128)", "git didn't answer in time").withIndex()) {
        val e = GitParser.errorOf(s, dir) as? GitProbe.Error
        check("O.not_own_$i", typedOwn && e != null && call(RU, "own", e) == null && typedField(e) == null) { "s=$s" }
    }
    // NIT-4 end to end: git printing exactly "git failed" is shown as git's words (What git said: + the text)
    val g = GitParser.errorOf("git failed", dir) as? GitProbe.Error
    check("O.git_text_git_failed_shown_as_git_text", typedOwn && g != null && call(RU, "own", g) == null && shown(g.text) == "git failed") {
        "text=${g?.text}" }
}

// ------------------------------------------------------------------------------------------------ S
private fun read(prop: String): String {
    val p = System.getProperty(prop) ?: return ""
    val f = File(p)
    return if (f.isFile) stripComments103(f.readText()) else ""
}

private fun fnBody(s: String, sig: String): String {
    val i = s.indexOf(sig)
    if (i < 0) return ""
    val j = s.indexOf("\n    private fun ", i + sig.length).let { if (it < 0) s.indexOf("\n    fun ", i + sig.length) else it }
    return if (j < 0) s.substring(i) else s.substring(i, j)
}

private fun groupS() {
    val g = read("fix103.parser")
    check("S.parser_src_present", g.isNotEmpty())
    check("S.parser_no_400_cut", g.isNotEmpty() && !g.contains("take(MAX_TEXT)") && !Regex("""MAX_TEXT\s*=\s*400\b""").containsMatchIn(g))
    // 1.2.44 C79-B (rev-vc90 NIT-4, expectation changed): git's words go through kept() on both errorOf paths; a blank text is
    // the typed FAILED fallback (was `kept(text.ifEmpty { FAILED })`), and no fallback Error is built from a bare string
    // 1.2.44 C79-C (rev-vc91 SHOULD-1, expectation changed again): both errorOf paths keep git's words through gitText —
    // strip first, then kept() — never a bare kept(text) (the vc91 candidate's `GitProbe.Error(kept(text))` cut before the strip)
    check("S.parser_errors_use_kept", Regex("""GitProbe\.Error\(gitText\(text\)\)""").findAll(g).count() == 2 &&
        !g.contains("GitProbe.Error(kept(text))") && g.contains("fun gitText(s: String): String = kept(stripEscapes(s))") &&
        g.contains("if (text.isEmpty()) ownError(GitOwn.FAILED, null) else GitProbe.Error(gitText(text))"))
    check("S.parser_fallbacks_typed", g.isNotEmpty() && !Regex("""GitProbe\.Error\((NO_ANSWER|FAILED|TIMEOUT|if \(exit)""").containsMatchIn(g) &&
        Regex("""ownError\(GitOwn\.""").findAll(g).count() >= 8 && g.contains("data class Error(val text: String, val own: GitOwn? = null, val exit: Int? = null)"))
    val a = read("fix103.activity")
    val es = fnBody(a, "private fun errorState(raw: String, own: GitErrorText.OwnText?)")
    check("S.errorState_own_first", es.indexOf("own?.let {") in 0 until (es.indexOf("GitErrorText.stateDetail(raw)").takeIf { it >= 0 } ?: -1)) { "len=${es.length}" }
    check("S.errorState_own_is_body", es.contains("showState(R.drawable.ic_cl_alert, getString(R.string.p5t_git_error_t), ownText(it), true)"))
    check("S.errorState_no_text_match", es.isNotEmpty() && !es.contains("GitErrorText.own(raw)") && a.contains("else errorState(p.text, GitErrorText.own(p))"))
    val ot = fnBody(a, "private fun ownText(")
    check("S.ownText_5_strings", listOf("p5t_git_own_timeout", "p5t_git_own_none", "p5t_git_own_none_exit", "p5t_git_own_failed",
        "p5t_git_own_failed_exit").all { ot.contains("R.string.$it") })
    val pe = fnBody(a, "fun error(detail: String?, own: GitErrorText.OwnText? = null)").let { it.substring(0, it.indexOf("\n        fun ").takeIf { x -> x > 0 } ?: it.length) }
    check("S.page_error_uses_stateDetail", pe.contains("GitErrorText.stateDetail(detail)") && !pe.contains("take(4000)")) { "len=${pe.length}" }
    check("S.page_error_own_sentence", pe.contains("ownText(own)") && !pe.contains("GitErrorText.own(detail)") &&
        a.contains("f is GitProbe.Error -> page.error(f.text, GitErrorText.own(f))") && a.contains("page.error(fe?.text, GitErrorText.own(fe))"))
    val en = System.getProperty("fix103.en")?.let { File(it) }?.takeIf { it.isFile }?.readText() ?: ""
    val zh = System.getProperty("fix103.zh")?.let { File(it) }?.takeIf { it.isFile }?.readText() ?: ""
    for (n in listOf("p5t_git_own_none", "p5t_git_own_none_exit", "p5t_git_own_failed", "p5t_git_own_failed_exit", "p5t_git_own_timeout")) {
        val re = Regex("<string name=\"$n\">([^<]*)</string>")
        val e = re.find(en)?.groupValues?.get(1); val z = re.find(zh)?.groupValues?.get(1)
        val fmtOk = e != null && z != null && (e.contains("%1\$d") == z.contains("%1\$d")) && (n.endsWith("_exit") == e.contains("%1\$d"))
        check("S.string_${n}_en_zh", fmtOk) { "en=$e zh=$z" }
    }
}

/** Kotlin source with every comment removed, string aware (copy of fix102's C77-B stripComments). */
internal fun stripComments103(s: String): String {
    val out = StringBuilder(s.length)
    var i = 0
    val n = s.length
    fun at(k: Int, t: String) = s.startsWith(t, k)
    lateinit var code: (Int, Boolean) -> Int
    fun str(start: Int, raw: Boolean): Int {
        var k = start + if (raw) 3 else 1
        out.append(s, start, k)
        while (k < n) {
            if (raw && at(k, "\"\"\"")) {
                var e = k; while (e < n && s[e] == '"') e++
                out.append(s, k, e); return e
            }
            val c = s[k]
            if (!raw && c == '\\' && k + 1 < n) { out.append(s, k, k + 2); k += 2; continue }
            if (!raw && c == '"') { out.append(c); return k + 1 }
            if (!raw && c == '\n') { out.append(c); return k + 1 }
            if (c == '$' && k + 1 < n && s[k + 1] == '{') { out.append("\${"); k = code(k + 2, true); continue }
            out.append(c); k++
        }
        return k
    }
    code = { start, inTemplate ->
        var k = start; var depth = 0; var stop = -1
        while (k < n && stop < 0) {
            when {
                at(k, "//") -> { while (k < n && s[k] != '\n') k++; out.append(' ') }
                at(k, "/*") -> {
                    var d = 0
                    while (k < n) {
                        if (at(k, "/*")) { d++; k += 2 } else if (at(k, "*/")) { d--; k += 2; if (d == 0) break }
                        else { if (s[k] == '\n') out.append('\n'); k++ }
                    }
                    out.append(' ')
                }
                at(k, "\"\"\"") -> k = str(k, true)
                s[k] == '"' -> k = str(k, false)
                s[k] == '\'' -> {
                    var e = k + 1
                    while (e < n && s[e] != '\'' && s[e] != '\n') { if (s[e] == '\\') e++; e++ }
                    e = Math.min(n, e + 1); out.append(s, k, e); k = e
                }
                s[k] == '{' -> { depth++; out.append('{'); k++ }
                s[k] == '}' -> {
                    if (inTemplate && depth == 0) { out.append('}'); stop = k + 1 } else { depth--; out.append('}'); k++ }
                }
                else -> { out.append(s[k]); k++ }
            }
        }
        if (stop >= 0) stop else k
    }
    while (i < n) i = code(i, false).let { if (it <= i) i + 1 else it }
    return out.toString()
}

fun main() {
    groupE(); groupK(); groupC(); groupN(); groupO(); groupS()
    if (missing.isNotEmpty()) println("missing (CONTROL expects these): ${missing.take(6)}")
    println("SUMMARY fix103 $passed/${passed + failed} passed")
    if (failed > 0) System.exit(1)
}

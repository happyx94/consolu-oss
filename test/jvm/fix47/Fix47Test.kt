// Lu Labs — Consolu 1.1, lane fix47 (coordinator C29): JVM tests for the 1.1 NIT polish items (→ 1.1.0 vc45).
// Phase 1 (this file): pure rules (no android.*; tools/fix47_test.sh gates that), compiled with ui/kit/Rules11.kt,
// ui/kit/HeaderRules.kt (+ FitRules.kt) and ui/sessions/SessionCardRules.kt; plus the code shapes of every call site, read by
// path:  -Dfix47.src=app/src/main/java   -Dfix47.res=app/src/main/res   -Dfix47.test=test/jvm
// Phase 2 (net/Fix47NetTest.kt): core/net TcpTransport's Dialer classification (fix45 REQUEST 1).
// Groups: 1 ime (N44-2) · 2 selftest (N44-3) · 3 quick (UX44-1) · 4 banner (UX44-2) · 5 pair (N44-1) · 6 ended (UX43-4)
//         7 save (UX43-7) · 9 r2r3 (fix43 R2/R3) · 10 strings (UX39-9) · fixtures
package com.lulabs.consolu.fix47

import com.lulabs.consolu.ui.kit.AsciiImeRule
import com.lulabs.consolu.ui.kit.HeaderRules
import com.lulabs.consolu.ui.kit.PairRules
import com.lulabs.consolu.ui.kit.StackRules
import com.lulabs.consolu.ui.sessions.EndedShell
import com.lulabs.consolu.ui.sessions.SessionCardRules
import java.io.File

private var pass = 0
private var fail = 0
private val failures = ArrayList<String>()
private val groups = LinkedHashMap<String, IntArray>()
private var group = "?"

private fun check(name: String, ok: Boolean, detail: String = "") {
    val g = groups.getOrPut(group) { IntArray(2) }
    if (ok) { pass++; g[0]++ } else { fail++; g[1]++; failures.add("[$group] $name${if (detail.isNotEmpty()) " — $detail" else ""}") }
}

private fun eq(name: String, got: Any?, want: Any?) = check(name, got == want, "got <$got> want <$want>")

private fun read(src: File, rel: String): String = File(src, "com/lulabs/consolu/$rel").readText()

private fun count(hay: String, needle: String): Int {
    var n = 0; var i = hay.indexOf(needle)
    while (i >= 0) { n++; i = hay.indexOf(needle, i + needle.length) }
    return n
}

/** The text of the block whose header line contains [header] (its braces, balanced). */
private fun fnBody(text: String, header: String): String {
    val i = text.indexOf(header)
    if (i < 0) return ""
    var depth = 0; var j = text.indexOf('{', i); if (j < 0) return ""
    val start = j
    while (j < text.length) {
        when (text[j]) { '{' -> depth++; '}' -> { depth--; if (depth == 0) return text.substring(start, j + 1) } }
        j++
    }
    return text.substring(start)
}

private fun before(text: String, a: String, b: String): Boolean {
    val i = text.indexOf(a); val j = text.indexOf(b, if (i >= 0) i else 0)
    return i >= 0 && j > i
}

/** Code lines only (drops // comments and KDoc / block-comment lines). */
private fun code(text: String): String = text.lines().filterNot {
    val t = it.trim(); t.startsWith("//") || t.startsWith("*") || t.startsWith("/*")
}.joinToString("\n") { it.substringBefore(" // ") }

/** A string resource's value in a values file, or null. */
private fun str(res: File, file: String, name: String): String? =
    Regex("""<string name="$name">([^<]*)</string>""").find(File(res, file).readText())?.groupValues?.get(1)

// ------------------------------------------------------------------------------------------------ 1 ime (N44-2)
private fun imeCases(src: File) {
    group = "ime"
    check("zh → en-US hint", AsciiImeRule.wants("zh"))
    check("en → no hint", !AsciiImeRule.wants("en"))
    check("EN (case) → no hint", !AsciiImeRule.wants("EN"))
    check("null → no hint", !AsciiImeRule.wants(null))
    check("empty → no hint", !AsciiImeRule.wants(""))
    check("ja (system language, English fallback) → hint", AsciiImeRule.wants("ja"))
    val ime = read(src, "ui/kit/AsciiIme.kt")
    check("AsciiIme.pin sets LocaleList(Locale.US) under AsciiImeRule.wants",
        before(ime, "if (AsciiImeRule.wants(lang))", "e.imeHintLocales = LocaleList(Locale.US)"))
    check("AsciiIme reads the app's language from the field's configuration",
        ime.contains("e.context.resources.configuration.locales[0]?.language"))
    val fields = read(src, "ui/kit/Fields.kt")
    val pa = fnBody(fields, "fun plainAscii(): FieldRow")
    check("plainAscii keeps its input type", pa.contains("InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS"))
    check("plainAscii → asciiIme (one rule)", pa.contains("return asciiIme()"))
    check("asciiIme → AsciiIme.pin(edit)", fields.contains("fun asciiIme(): FieldRow { AsciiIme.pin(edit); return this }"))
    val bar = fnBody(fields, "class SearchBar(")
    // fix48b (review-ux-vc45 UX45-5): the Hosts search filters Chinese names too — no en-US hint there any more
    // (quick connect folds full-width ＠ ： instead; test/jvm/fix48 covers it).
    check("SearchBar (Hosts search) does NOT pin the hint (UX45-5)", !code(bar).contains("AsciiIme.pin(edit)"))
    check("SearchBar keeps IME_ACTION_SEARCH (fix45 N-4)", bar.contains("edit.imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_EXTRACT_UI"))
    val he = read(src, "ui/hosts/HostEditActivity.kt")
    check("Host editor Username: asciiIme", Regex("""user = FieldRow\([^\n]*\n\s*\.input\([^\n]*VISIBLE_PASSWORD\)\n\s*\.asciiIme\(\)""").containsMatchIn(he))
    check("Host editor Client ID: asciiIme", Regex("""cfId = FieldRow\([^\n]*\n\s*\.input\([^\n]*VISIBLE_PASSWORD\)\n\s*\.asciiIme\(\)""").containsMatchIn(he))
    // Every plainAscii() field inherits it: Address, Access hostname (host editor), quick-connect Username (ConnectFlow),
    // forward destination (HostForwards, ForwardsSheet test), owner / group (PropsSheet), import username.
    // fix48b (UX45-5): snippet variable values and the Find glob take Chinese text → plainText() (no hint).
    val sites = listOf("ui/hosts/HostEditActivity.kt" to 2, "ui/connect/ConnectFlow.kt" to 1, "ui/hosts/HostForwards.kt" to 1,
        "ui/files/PropsSheet.kt" to 2, "ui/importer/ImportPreview.kt" to 1)
    for ((f, n) in sites) check("$f: $n plainAscii() field(s)", count(code(read(src, f)), ".plainAscii()") >= n)
    for (f in listOf("ui/snippets/SnippetSheets.kt", "ui/find/FindActivity.kt"))
        check("$f: plainText(), no plainAscii() (UX45-5)", count(code(read(src, f)), ".plainAscii()") == 0 && code(read(src, f)).contains(".plainText()"))
    val ef = read(src, "ui/edit/EditorFind.kt")
    check("EditorFind's own en-US hint unchanged (ed10 O4)", ef.contains("imeHintLocales = android.os.LocaleList(java.util.Locale.US)"))
}

// ------------------------------------------------------------------------------------------------ 2 selftest (N44-3)
private fun selfTestCases(src: File) {
    group = "selftest"
    val s = read(src, "ui/settings/SelfTestSheet.kt")
    val c = code(s)
    check("result line goes in the pinned footer", c.contains("sheet.footer.addView(st, lp(MATCH, WRAP).m(act, 22, 4, 22, 0))"))
    check("result line no longer in the scrolling body", !c.contains("sheet.body.addView(st"))
    check("result line above the buttons", before(c, "sheet.footer.addView(st", "sheet.footer.addView(btns"))
    check("status: ≤ 3 lines + END on screen", c.contains("maxLines = 3; ellipsize = android.text.TextUtils.TruncateAt.END"))
    eq("status keeps exactly one live region", count(c, "accessibilityLiveRegion"), 1)
    check("results still scroll in the body", c.contains("sheet.body.addView(results, lp(MATCH, WRAP))"))
}

// ------------------------------------------------------------------------------------------------ 3 quick (UX44-1)
private fun quickCases(src: File) {
    group = "quick"
    val hosts = read(src, "ui/hosts/HostsTab.kt")
    val q = fnBody(hosts, "private fun quickRow(q: String): View")
    check("quickRow found", q.length > 400)
    check("title 2 lines at Largest, else 1", before(q, "Ui.oneLine(Ui.text(act, act.getString(R.string.cl_quick_connect_row, label), Type.ROW_TITLE))",
        "titleV.maxLines = if (Ui.hugeText(act)) 2 else 1"))
    check("maxLines set before the title is added", before(q, "titleV.maxLines = if (Ui.hugeText(act)) 2 else 1", "t.addView(titleV)"))
    check("stack decision still uses the peek (unchanged)", q.contains("whole(titleV to act.getString(R.string.cl_quick_connect_row, QuickRowRules.peek(label)))"))
}

// ------------------------------------------------------------------------------------------------ 4 banner (UX44-2)
private fun bannerCases(src: File) {
    group = "banner"
    // ux-vc44 sim44_extra: 「Browsing」 104.5–122.9 dp fits the 136–174 dp column at EN Largest → words alone keep it beside.
    check("EN 360 nl Largest: words fit (136 ≥ 122.9) → byWords false", !HeaderRules.stackWords(true, 136f, listOf(122.9f)))
    check("… but the banner asks stackAtHuge at Largest → stacks", StackRules.stack(false, true, true, true))
    check("Default size: stackAtHuge alone doesn't stack", !StackRules.stack(false, true, true, false))
    check("other StackRows (stackAtHuge false) unchanged at Largest", !StackRules.stack(false, true, false, true))
    check("words rule still stacks on its own", StackRules.stack(true, true, false, false))
    check("no action showing → never stacks by size", !StackRules.stack(false, false, true, true))
    val sr = read(src, "ui/kit/StackRow.kt")
    check("StackRow decides with StackRules + Ui.hugeText", code(sr).contains("val want = StackRules.stack(HeaderRules.stackWords(on, room, px), on, stackAtHuge, Ui.hugeText(context))"))
    check("stackAtHuge resets the cached decision", sr.contains("set(v) { field = v; key = null; requestLayout() }"))
    check("StackRow init kept", sr.contains("init { orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }"))
    val fa = read(src, "ui/files/FilesActivity.kt")
    check("root banner: stackAtHuge = true after stackable(Leave root)",
        before(fa, "banner.stackable(Controls.textButton(this, getString(R.string.fl_root_leave)", "banner.stackAtHuge = true"))
    eq("only the root banner opts in", count(code(fa), "stackAtHuge = true"), 1)
}

// ------------------------------------------------------------------------------------------------ 5 pair (N44-1)
private fun pairCases(src: File) {
    group = "pair"
    // dev-emu-vc44 44-24: 「Test again」 / 「Copy report」 side by side at EN Largest 360, each 2 lines broken at the space.
    check("N44-1: whole words, 2 + 2 lines → stacks", PairRules.stack(listOf(true, true), listOf(2, 2)))
    check("one pill on 2 lines → stacks", PairRules.stack(listOf(true, true), listOf(1, 2)))
    check("mid-word break (fix46b rule) → stacks", PairRules.stack(listOf(false, true), listOf(1, 1)))
    check("all one line, whole → side by side", !PairRules.stack(listOf(true, true), listOf(1, 1)))
    check("no visible pills → side by side", !PairRules.stack(emptyList(), emptyList()))
    // Default-size line counts at the 4 sites (from QA captures).
    check("Snippet output EN 360 default (Copy output 2 lines) → stacks now", PairRules.stack(listOf(true, true), listOf(2, 1)))
    check("Snippet output EN 393 default (1 + 1) → side by side", !PairRules.stack(listOf(true, true), listOf(1, 1)))
    check("Import paste EN 393 default (Paste from clipboard 2) → stacks now", PairRules.stack(listOf(true, true), listOf(2, 1)))
    val pr = read(src, "ui/kit/PairRow.kt")
    val c = code(pr)
    check("PairRow decides with PairRules (whole + lines of visible pills)",
        c.contains("val shown = (0 until childCount).map { getChildAt(it) }.filter { it.visibility != GONE }") &&
            c.contains("if (PairRules.stack(shown.map { whole(it) }, shown.map { lines(it) })) arrange(true)"))
    check("lines() reads the side-by-side layout", c.contains("private fun lines(v: android.view.View): Int = (v as? TextView)?.layout?.lineCount ?: 1"))
    check("decided after the side-by-side measure", before(c, "arrange(false)", "PairRules.stack("))
    check("old all-whole test replaced", !c.contains("if (!(0 until childCount).all { whole(getChildAt(it)) }) arrange(true)"))
    eq("the 4 PairRow sites unchanged", listOf("ui/snippets/SnippetSheets.kt", "ui/settings/SelfTestSheet.kt", "ui/files/FilesActivity.kt",
        "ui/importer/ImportFlow.kt").sumOf { count(code(read(src, it)), "com.lulabs.consolu.ui.kit.PairRow(") }, 4)
}

// ------------------------------------------------------------------------------------------------ 6 ended (UX43-4)
private fun endedCases(src: File, res: File) {
    group = "ended"
    eq("1 live, 1 ended → 0 open, 1 ended", EndedShell.headerCounts(1, 1), 0 to 1)
    eq("2 live, 1 ended (UX43-4 case) → 1 open, 1 ended", EndedShell.headerCounts(2, 1), 1 to 1)
    eq("3 live, 0 ended → 3 open", EndedShell.headerCounts(3, 0), 3 to 0)
    eq("0 live → 0, 0", EndedShell.headerCounts(0, 0), 0 to 0)
    eq("ended > live clamps", EndedShell.headerCounts(1, 4), 0 to 1)
    eq("negative counts clamp", EndedShell.headerCounts(-1, -2), 0 to 0)
    eq("EN cl_ws_ended = Shell ended", str(res, "values/strings.xml", "cl_ws_ended"), "Shell ended")
    eq("zh cl_ws_ended = shell 已結束 (the notification's word)", str(res, "values-zh-rTW/strings.xml", "cl_ws_ended"), "shell 已結束")
    eq("notification row (zh) still shell 已結束", str(res, "values-zh-rTW/p10x_strings.xml", "p10x_notif_row_shell_ended"), "shell 已結束")
    val st = code(read(src, "ui/sessions/SessionsTab.kt"))
    check("Sessions header: headerCounts over CONNECTED + shellEnded",
        st.contains("val (open, ended) = EndedShell.headerCounts(live, list.count { it.isLive && it.state == SessionState.CONNECTED && it.shellEnded })"))
    check("Sessions header: open part + ended part joined by cl_sep",
        st.contains("R.plurals.cl_sessions_open, open, open") && st.contains("R.plurals.p10x_notif_title_some_ended, ended, ended") &&
            st.contains("parts.joinToString(act.getString(R.string.cl_sep))"))
    check("Disconnect all still counts connections (live > 1)", st.contains("allBtn.visibility = if (live > 1) View.VISIBLE else View.GONE"))
    val hosts = code(read(src, "ui/hosts/HostsTab.kt"))
    check("Hosts header counts running shells only", hosts.contains("com.lulabs.consolu.ui.sessions.EndedShell.headerCounts(sessions.count { it.isLive },") &&
        hosts.contains("sessions.count { it.isLive && it.state == SessionState.CONNECTED && it.shellEnded }).first"))
    check("Hosts header: old count gone", !hosts.contains("val open = sessions.count { it.isLive }"))
}

// ------------------------------------------------------------------------------------------------ 7 save (UX43-7)
private fun saveCases(src: File, res: File) {
    group = "save"
    eq("EN note", str(res, "values/p11a_strings.xml", "p11a_saved_old_settings"), "Saved. Open sessions keep the old settings until you reconnect.")
    eq("zh note", str(res, "values-zh-rTW/p11a_strings.xml", "p11a_saved_old_settings"), "已儲存。開啟中的工作階段會沿用舊設定，直到重新連線。")
    // Same rule as UX42-1 (pure): a changed connection field + a CONNECTED / CONNECTING session.
    check("changed + connected → note", SessionCardRules.oldSettingsHint(true, connected = true, connecting = false))
    check("changed + connecting → note", SessionCardRules.oldSettingsHint(true, connected = false, connecting = true))
    check("name / colour only (unchanged) → no note", !SessionCardRules.oldSettingsHint(false, connected = true, connecting = false))
    check("changed, nothing running → no note", !SessionCardRules.oldSettingsHint(true, connected = false, connecting = false))
    val he = read(src, "ui/hosts/HostEditActivity.kt")
    val save = fnBody(he, "private fun save(connect: Boolean = false)")
    check("save() found", save.length > 2000)
    val c = code(save)
    check("plain Save branch: else if (orig != null) after the connect branch", before(c, "if (connect) {", "} else if (orig != null) {"))
    // 1.2 int12 (misc12 O-1, deliberate edit): oldSettingsHintFor = this rule + the auto-reconnect case
    check("plain Save: same rule, this host's live sessions", c.contains("it.host.id == saved.id && it.isLive && SessionCardRules.oldSettingsHint(changed,") ||
        c.contains("it.host.id == saved.id && it.isLive && SessionCardRules.oldSettingsHintFor(changed,"))
    check("plain Save: note handed to the next screen", c.contains("if (running) HostUndo.noteOnReturn(getString(R.string.p11a_saved_old_settings))"))
    check("note before finish()", before(c, "HostUndo.noteOnReturn(", "finish()"))
    val undo = read(src, "ui/hosts/HostUndo.kt")
    val sp = code(fnBody(undo, "fun showPending(act: BaseActivity)"))
    check("showPending shows a fresh note once, 6 s", sp.contains("note = null") &&
        sp.contains("if (android.os.SystemClock.uptimeMillis() - at <= HANDOFF_GRACE_MS) act.stage.snack(text, durationMs = NOTE_MS)"))
    check("note handled before the deleted-host path", before(sp, "note?.let", "val h = pending ?: return"))
    check("NOTE_MS = 6000 (UX42-1's snack time)", undo.contains("const val NOTE_MS = 6000L"))
    val base = read(src, "ui/common/BaseActivity.kt")
    check("BaseActivity.onResume still calls HostUndo.showPending (the hook)", base.contains("com.lulabs.consolu.ui.hosts.HostUndo.showPending(this)"))
}

// ------------------------------------------------------------------------------------------------ 9 r2r3 (fix43 R2 / R3)
private fun r2r3Cases(src: File) {
    group = "r2r3"
    check("marked quick connect → not recorded", !SessionCardRules.recordsResult("quick-u@h:22", quick = true, saved = false))
    check("saved \"quick-\" host (Remember / restore) → recorded", SessionCardRules.recordsResult("quick-u@h:22", quick = false, saved = true))
    check("unmarked unsaved \"quick-\" id (after restart) → not recorded", !SessionCardRules.recordsResult("quick-u@h:22", quick = false, saved = false))
    check("normal saved host → recorded", SessionCardRules.recordsResult("h-123", quick = false, saved = true))
    check("marked wins even if saved", !SessionCardRules.recordsResult("quick-x", quick = true, saved = true))
    val lr = code(read(src, "ui/common/LastResults.kt"))
    check("LastResults: no bare prefix test", !lr.contains("startsWith(\"quick-\")"))
    check("LastResults: HostGoneGuard.isQuick + recordsResult", lr.contains("quick = com.lulabs.consolu.service.HostGoneGuard.isQuick(id)") &&
        lr.contains("com.lulabs.consolu.ui.sessions.SessionCardRules.recordsResult(id,"))
    check("LastResults: store lookup only for quick- ids", lr.contains("saved = !id.startsWith(com.lulabs.consolu.ui.sessions.SessionCardRules.QUICK_PREFIX) || hosts.get(id) != null"))
    val fit = read(src, "ui/kit/Fit.kt")
    check("FitRow: isBaselineAligned = false kit-wide", code(fnBody(fit, "open class FitRow(ctx: Context)")).contains("isBaselineAligned = false"))
    check("FitRow onMeasure kept", fit.contains("if (fitGroup.settle(this)) super.onMeasure(widthMeasureSpec, heightMeasureSpec)"))
    check("Segmented's own (fix44) kept", read(src, "ui/kit/Controls.kt").contains("isBaselineAligned = false"))
}

// ------------------------------------------------------------------------------------------------ 10 strings (UX39-9)
private fun stringCases(src: File, res: File) {
    group = "strings"
    val gone = listOf("ed_textsize", "cl_set_font", "cl_ws_duplicate", "cl_ws_duplicate_soon", "p5t_git_stats_a11y")
    val allRes = res.walkTopDown().filter { it.isFile && it.name.endsWith(".xml") && (it.parentFile.name == "values" || it.parentFile.name == "values-zh-rTW") }.toList()
    for (k in gone) {
        val defs = allRes.filter { it.readText().contains("name=\"$k\"") }.map { it.parentFile.name + "/" + it.name }
        eq("$k: no definition (EN + zh)", defs, emptyList<String>())
    }
    val java = src.walkTopDown().filter { it.isFile && (it.name.endsWith(".kt") || it.name.endsWith(".java")) }.toList()
    for (k in gone) {
        val refs = java.filter { Regex("""R\.string\.$k\b|"$k"""").containsMatchIn(it.readText()) }.map { it.name }
        eq("$k: 0 references in app/src/main/java", refs, emptyList<String>())
    }
    check("cl_set_font_value (kept, used) still defined", allRes.any { it.readText().contains("name=\"cl_set_font_value\"") })
}

fun main() {
    val src = File(System.getProperty("fix47.src") ?: "app/src/main/java")
    val res = File(System.getProperty("fix47.res") ?: "app/src/main/res")
    val test = File(System.getProperty("fix47.test") ?: "test/jvm")
    imeCases(src)
    selfTestCases(src)
    quickCases(src)
    bannerCases(src)
    pairCases(src)
    endedCases(src, res)
    saveCases(src, res)
    r2r3Cases(src)
    stringCases(src, res)
    group = "fixtures"
    val nm = Regex("(?i)\\b(example-" + "owner|example-" + "assistant)\\b")
    val left = File(test, "fix47").walkTopDown().filter { it.isFile }.flatMap { f ->
        f.readLines().mapIndexedNotNull { i, l -> if (nm.containsMatchIn(l)) "${f.name}:${i + 1}" else null } }.toList()
    eq("no personal / agent name in test/jvm/fix47", left, emptyList<String>())
    for ((g, n) in groups) println("  $g: ${n[0]} pass, ${n[1]} fail")
    for (f in failures) println("FAIL $f")
    println("Fix47Test: $pass passed, $fail failed")
    if (fail > 0) System.exit(1)
}

// Lu Labs — Consolu 1.0, round-3 lane fix41 (coordinator C21): JVM tests for the vc39 device findings fixed for vc40.
// Pure JVM (no android.*; tools/fix41_test.sh gates that), compiled with three pure app files:
//   ui/kit/FitRules.kt (fitted labels, items 1–3, 5, 7, 8, 10), ui/sessions/SessionCardRules.kt (A1-18) and
//   core/edit/TabSet.kt (A1-21). Reads the tree by path:
//   -Dfix41.src=app/src/main/java   -Dfix41.res=app/src/main/res   -Dfix41.test=test/jvm
// Groups:
//  1. "fitrules"  — floor / steps / pick / wordBreaksOnly (「跟隨系統」 and "Cloudflare" never split inside the word) /
//                   keepWholeDy / labelColumn / words;
//  2. "sessions"  — A1-18: a deleted host's failed card never reconnects, the visible ✕, what a delete ends and when;
//                   + the HostUndo / SessionsTab call shapes;
//  3. "tabset"    — A1-21: a set kept on the editor's own Back comes back for the same endpoint (save → Editor tab), not
//                   for another; + the EditorActivity leave / discard shapes;
//  4. "source"    — the code shapes of items 1–13, 17, 19, 22;
//  5. "strings"   — the p10x keys (EN = zh-TW), their values, and item 14's two test lines.
package com.lulabs.consolu.fix41

import com.lulabs.consolu.core.edit.TabSet
import com.lulabs.consolu.ui.kit.FitRules
import com.lulabs.consolu.ui.sessions.SessionCardRules
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

private var pass = 0
private var fail = 0
private val failures = ArrayList<String>()

private fun check(name: String, ok: Boolean, detail: String = "") {
    if (ok) pass++ else { fail++; failures.add("$name${if (detail.isNotEmpty()) " — $detail" else ""}") }
}

private fun eq(name: String, got: Any?, want: Any?) = check(name, got == want, "got <$got> want <$want>")

private fun near(name: String, got: Float, want: Float) = check(name, Math.abs(got - want) < 0.001f, "got <$got> want <$want>")

private fun read(src: File, rel: String): String = File(src, "com/lulabs/consolu/$rel").readText()

private fun count(hay: String, needle: String): Int {
    var n = 0; var i = hay.indexOf(needle)
    while (i >= 0) { n++; i = hay.indexOf(needle, i + needle.length) }
    return n
}

// ------------------------------------------------------------------------------------------------ 1 fitrules
private fun fitCases() {
    // floor = max(system size, 60 % of the style size), never above the style size
    near("floor: 60 % wins over a smaller system size", FitRules.floor(40f, 20f), 24f)
    near("floor: the system size wins when larger", FitRules.floor(40f, 30f), 30f)
    near("floor: never above the style size", FitRules.floor(40f, 50f), 40f)
    near("floor: NaN system size → 60 %", FitRules.floor(40f, Float.NaN), 24f)
    near("floor: zero base → 0", FitRules.floor(0f, 20f), 0f)
    eq("steps 40→24 by 4", FitRules.steps(40f, 24f, 4f), listOf(40f, 36f, 32f, 28f, 24f))
    eq("steps end on the floor", FitRules.steps(40f, 26f, 4f), listOf(40f, 36f, 32f, 28f, 26f))
    eq("steps: base = floor → one size", FitRules.steps(30f, 30f, 2f), listOf(30f))
    eq("steps: zero base → none", FitRules.steps(0f, 0f, 2f), emptyList<Float>())
    // pick: the largest size that fits; one line preferred while ≥ 85 % of the style size
    eq("pick 1 line: largest fitting size", FitRules.pick(40f, 24f, 2f, 1) { s, _ -> s <= 30f }, FitRules.Pick(30f, 1, true))
    eq("pick 2 lines: no one-line size ≥ 85 % → 2 lines at the style size",
        FitRules.pick(40f, 24f, 2f, 2) { s, l -> (l == 1 && s <= 32f) || l == 2 }, FitRules.Pick(40f, 2, true))
    eq("pick 2 lines: one line at 34 (≥ 85 %) is preferred",
        FitRules.pick(40f, 24f, 2f, 2) { s, l -> (l == 1 && s <= 34.5f) || l == 2 }, FitRules.Pick(34f, 1, true))
    eq("pick: nothing fits → floor, 1 line, not ok (ellipsis is the last resort)",
        FitRules.pick(40f, 24f, 2f, 2) { _, _ -> false }, FitRules.Pick(24f, 1, false))
    eq("pick: no sizes → base, ok", FitRules.pick(0f, 0f, 2f, 1) { _, _ -> false }, FitRules.Pick(0f, 1, true))
    // word breaks only (FAIL-3 「Cloudflar/e」, 「跟隨系/統」; R5 「Modifie|d」; R8 「Contain|ers」)
    check("「跟隨系 / 統」 refused", !FitRules.wordBreaksOnly("跟隨系統", intArrayOf(3, 4)))
    check("「跟隨系統」 on one line ok", FitRules.wordBreaksOnly("跟隨系統", intArrayOf(4)))
    check("\"Cloudflar / e\" refused", !FitRules.wordBreaksOnly("Cloudflare", intArrayOf(9, 10)))
    check("\"Modifie / d\" refused", !FitRules.wordBreaksOnly("Modified", intArrayOf(7, 8)))
    check("\"Contain / ers\" refused", !FitRules.wordBreaksOnly("Containers", intArrayOf(7, 10)))
    check("\"Save & / connect\" ok (after a space)", FitRules.wordBreaksOnly("Save & connect", intArrayOf(7, 14)))
    check("\"Save & connect\" break before the space ok", FitRules.wordBreaksOnly("Save & connect", intArrayOf(6, 14)))
    check("\"Read/ Write\" after a slash ok", FitRules.wordBreaksOnly("Read/Write", intArrayOf(5, 10)))
    check("zh after 「、」 ok", FitRules.wordBreaksOnly("讀取、寫入", intArrayOf(3, 5)))
    check("dropped text refused (\"Sessio…\")", !FitRules.wordBreaksOnly("Sessions", intArrayOf(6)))
    check("empty text, no lines ok", FitRules.wordBreaksOnly("", IntArray(0)))
    check("text with no lines refused", !FitRules.wordBreaksOnly("Hosts", IntArray(0)))
    // keepWholeDy (item 10): the focused row's helper comes into view above the pinned button
    eq("row below the visible part scrolls down", FitRules.keepWholeDy(100, 200, 0, 150), 50)
    eq("row above scrolls up", FitRules.keepWholeDy(50, 100, 60, 300), -10)
    eq("row already whole → 0", FitRules.keepWholeDy(100, 200, 0, 300), 0)
    eq("row taller than the visible part → 0 (ScrollView's own choice stands)", FitRules.keepWholeDy(10, 500, 0, 300), 0)
    // labelColumn (item 7): the longest word + gap, between min and max; null = stack the label over its value
    eq("labelColumn min", FitRules.labelColumn(150, 12, 184, 300), 184)
    eq("labelColumn grows for a long word", FitRules.labelColumn(200, 12, 184, 300), 212)
    eq("labelColumn too wide → null (label above value)", FitRules.labelColumn(300, 12, 184, 300), null)
    eq("words split at whitespace", FitRules.words("  Last  modified "), listOf("Last", "modified"))
    check("breakAfter: space, slash, 「，」, middle dot; not a letter",
        FitRules.breakAfter(' ') && FitRules.breakAfter('/') && FitRules.breakAfter('，') && FitRules.breakAfter('·') && !FitRules.breakAfter('a'))
}

// ------------------------------------------------------------------------------------------------ 2 sessions (A1-18)
private fun sessionCases(src: File) {
    val R = SessionCardRules
    check("quick connect is never 'gone'", !R.hostGone("quick-u@h:22", saved = false))
    check("a deleted saved host is gone", R.hostGone("h1", saved = false))
    check("a saved host isn't gone", !R.hostGone("h1", saved = true))
    eq("tap: failed + gone → remove (never reconnect)", R.tap(failed = true, gone = true), SessionCardRules.Tap.REMOVE_GONE)
    eq("tap: failed → retry", R.tap(failed = true, gone = false), SessionCardRules.Tap.RETRY)
    eq("tap: live + gone → open what's there (no connect)", R.tap(failed = false, gone = true), SessionCardRules.Tap.OPEN)
    eq("tap: live → open", R.tap(failed = false, gone = false), SessionCardRules.Tap.OPEN)
    eq("buttons: failed → ↻ + visible ✕", R.buttons(failed = true, gone = false), listOf(SessionCardRules.Btn.RETRY, SessionCardRules.Btn.REMOVE))
    eq("buttons: failed + gone → ✕ only", R.buttons(failed = true, gone = true), listOf(SessionCardRules.Btn.REMOVE))
    eq("buttons: live → close", R.buttons(failed = false, gone = false), listOf(SessionCardRules.Btn.CLOSE))
    val cards = listOf(SessionCardRules.Card("s1", "h1", live = true), SessionCardRules.Card("s2", "h1", live = false),
        SessionCardRules.Card("s3", "h2", live = false))
    eq("delete h1: the failed card ends at once", R.toEnd(cards, "h1", undoOver = false), listOf("s2"))
    eq("Undo window over: the live one too", R.toEnd(cards, "h1", undoOver = true), listOf("s1", "s2"))
    eq("another host's cards stay", R.toEnd(cards, "h3", undoOver = true), emptyList<String>())
    val hu = read(src, "ui/hosts/HostUndo.kt")
    eq("HostUndo: delete + handOff end the ended sessions at once", count(hu, "endSessions(act, h.id, undoOver = false)"), 2)
    eq("HostUndo: finalize ends the rest", count(hu, "endSessions(act, h.id, undoOver = true)"), 1)
    check("HostUndo: via SessionCardRules.toEnd + close", hu.contains("SessionCardRules.toEnd(cards, hostId, undoOver)) sm.close(id)"))
    val st = read(src, "ui/sessions/SessionsTab.kt")
    check("SessionsTab: buttons from the rule", st.contains("SessionCardRules.buttons(failed, gone)"))
    check("SessionsTab: the tap re-reads the store", st.contains("SessionCardRules.tap(failed, goneNow(s))"))
    check("SessionsTab: ✕ labelled for TalkBack", st.contains("R.string.p10x_session_remove_a11y, s.host.displayName"))
    check("SessionsTab: gone → close + snack", st.contains("R.string.p10x_session_host_gone"))
    check("SessionsTab: the old silent retry-on-tap is gone", !st.contains("if (failed) main.flow.retry(s) else main.flow.openWorkspace(s.id)"))
    check("SessionsTab: the ↻ button re-checks before retrying", st.contains("if (goneNow(s)) removeGone(s) else main.flow.retry(s)"))
}

// ------------------------------------------------------------------------------------------------ 3 tabset (A1-21)
private fun tabSetCases(src: File) {
    val ep = TabSet.endpoint("consolu", "bed.example", 22)
    val other = TabSet.endpoint("consolu", "bed.example", 2222)
    val set = listOf(TabSet.Entry("/etc/nginx/nginx.conf", false, 12, 3, false), TabSet.Entry("/srv/app.yml", true, 1, 1, true))
    val now = 1_800_000_000_000L
    val saved = TabSet.encodeFor(ep, set, now) // EditorActivity.leave → rememberTabsForBack → TabSetStore.save
    eq("kept on Back, offered on the Editor tab (same endpoint)", TabSet.decodeFor(saved, now + 60_000, ep), TabSet.normalize(set))
    check("the restored set has its active tab (WorkspaceNav.editorTab opens it)", TabSet.decodeFor(saved, now + 60_000, ep).any { it.active })
    eq("another endpoint gets nothing", TabSet.decodeFor(saved, now + 60_000, other), emptyList<TabSet.Entry>())
    eq("older than MAX_AGE_MS gets nothing", TabSet.decodeFor(saved, now + TabSet.MAX_AGE_MS + 1, ep), emptyList<TabSet.Entry>())
    val ea = read(src, "ui/edit/EditorActivity.kt")
    check("leave(): FINISH keeps the set", ea.contains("LeaveGate.Action.FINISH -> { cancelDiscardWait(); rememberTabsForBack(); finish() }"))
    check("leave tick: FINISH keeps the set", ea.contains("LeaveGate.Tick.FINISH -> { cancelDiscardWait(); rememberTabsForBack(); finish() }"))
    // 1.2.27 C62-B RETARGET (fix90 item 2): the Discard keeps the set WITHOUT the discarded tabs (dropDirty = true)
    check("Discard keeps the set (as Back to Hosts' Discard)", ea.contains("rememberTabsForBack(dropDirty = true) // fix41 A1-21"))
    // 1.2.31 C66-B RETARGET (row intent unchanged: Back still keeps the set through rememberTabsForNav in a try): the
    // close log now prints the kept count, so the call's result is stored (`kept = …`); either form passes
    check("rememberTabsForBack = rememberTabsForNav", ea.contains("try { rememberTabsForNav(dropDirty) } catch (e: Exception)") || ea.contains("try { kept = rememberTabsForNav(dropDirty) } catch (e: Exception)"))
    check("still bound to the tabs' session (fix40 SEC39-2)", ea.contains("}, list.first().st.sessionId) // fix40 (SEC39-2)"))
    val wn = read(src, "ui/workspace/WorkspaceNav.kt")
    check("Editor tab peeks the kept set for this session", wn.contains("TabSetStore.peek(from, hostId, sessionId).firstOrNull { it.active }"))
}

// ------------------------------------------------------------------------------------------------ 4 source shapes
private fun sourceCases(src: File) {
    val fields = read(src, "ui/kit/Fields.kt")
    check("1 SearchBar: hint fitted to the field", fields.contains("private fun fitHint(): Boolean"))
    check("1 SearchBar: ⚡ only at 2.0×", fields.contains("pill.text = if (compactChip) chip.trim().substringBefore(' ') else chip"))
    check("2 BottomNav: fitted labels", read(src, "ui/kit/Nav.kt").contains("Fit.label(ctx, it.label, Type.NAV, R.color.cl_muted, 1, fitGroup)"))
    check("2 WorkspaceBar: fitted labels", read(src, "ui/workspace/WorkspaceBar.kt").contains("Fit.label(ctx, label, Type.NAV, R.color.cl_text, 1, fitGroup)"))
    val controls = read(src, "ui/kit/Controls.kt")
    check("3 Segmented: fitted labels", controls.contains("Fit.label(ctx, s.label, Type.Style(13.5f, 600), R.color.cl_text"))
    check("3 Segmented: stacks when a label can't fit", controls.contains("private fun stack()"))
    val ui = read(src, "ui/kit/Ui.kt")
    check("4 padForInsets asks again on attach", ui.contains("fun requestInsetsWhenAttached(v: View)") && ui.contains("        requestInsetsWhenAttached(v)\n    }"))
    eq("4 / A1-19 MainActivity: on build + on show", count(read(src, "ui/MainActivity.kt"), "Ui.requestInsetsWhenAttached(t.view)"), 2)
    val files = read(src, "ui/files/FilesActivity.kt")
    check("5 Files bar: FitRow + fitted labels", files.contains("FitRow") && files.contains("Fit.label(this, label, Type.Style(11.5f, 600), color, 1, bottomBar.fitGroup)"))
    check("11 View on > 1 MiB: 8 s snack + Download", files.contains("VIEW_REFUSED_SNACK_MS = 8000L") && files.contains("R.string.fl_act_download"))
    check("6 Find Aa▾ sizes to its text", read(src, "ui/edit/EditorFind.kt").contains("addView(optsT, lp(WRAP, MATCH).m(context, 0, 0, 2, 0))"))
    val props = read(src, "ui/files/PropsSheet.kt")
    check("7 Props: label column from the longest word", props.contains("FitRules.labelColumn("))
    check("13 Props: Path through Names.visible", props.contains("Names.visible(one.path)"))
    val stage = read(src, "ui/kit/Stage.kt")
    check("7 Sheet: footer hairline + fading edge", stage.contains("private val footLine") && stage.contains("scroll.setFadingEdgeLength(dp(ctx, 20))"))
    check("10 Sheet: keeps the focused row whole", stage.contains("private fun keepFocusedWhole()") && stage.contains("scroll.post { keepFocusedWhole() }"))
    val glance = read(src, "ui/glance/GlanceViews.kt")
    check("8 Glance: fitted 2-line card title + HeadRow", glance.contains("Fit.label(ctx, title, Type.CARD_TITLE, R.color.cl_text, 2)") && glance.contains("inner class HeadRow"))
    val ws = read(src, "ui/workspace/WorkspaceActivity.kt")
    check("9 terminal subtitle: 2 lines at 2.0×", ws.contains("if (Ui.hugeText(c)) bar.subV.maxLines = 2") && ws.contains("private fun fitsTwoLines("))
    check("9 fix40's call kept", ws.contains("fitSubLine(user, rest, restNoTiming, sep)"))
    val git = read(src, "ui/git/GitActivity.kt")
    check("12 Git: compact header at 2.0×", git.contains("compactHeader") && git.contains("R.string.p10x_git_readonly_short"))
    eq("17 / A1-22 Git: a dropped connection isn't 'didn't answer in time'", count(git, "timeoutWords()"), 5)
    eq("17 Git: no raw p5t_git_timeout getString left at the call sites", count(git, "getString(R.string.p5t_git_timeout)"), 0)
    check("13 SaveFlow owner via Names.visible", read(src, "ui/edit/save/SaveFlow.kt").contains("Names.visible(SaveRules.owner("))
    // fix42 (SEC40-2): SaveSheet now also cleans rv.name (3 more Names.visible); the owner sites stay exactly 2
    eq("13 SaveSheet owner via Names.visible", count(read(src, "ui/edit/save/SaveSheet.kt"), "Names.visible(it.ownerName") +
        count(read(src, "ui/edit/save/SaveSheet.kt"), "Names.visible(e.ownerName"), 2)
    check("A1-22 Sessions footer: balanced lines", read(src, "ui/sessions/SessionsTab.kt").contains("breakStrategy = android.text.Layout.BREAK_STRATEGY_BALANCED"))
    val fit = read(src, "ui/kit/Fit.kt")
    check("Fit.kt: word-only greedy breaks, ellipsis last (TalkBack keeps the full node text)",
        fit.contains("ellipsize = TextUtils.TruncateAt.END") && fit.contains("setBreakStrategy(Layout.BREAK_STRATEGY_SIMPLE)") &&
            fit.contains("setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE)"))
}

// ------------------------------------------------------------------------------------------------ 5 strings
private fun strings(f: File): Map<String, String> {
    val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(f)
    val nl = doc.getElementsByTagName("string"); val m = LinkedHashMap<String, String>()
    for (i in 0 until nl.length) { val e = nl.item(i) as org.w3c.dom.Element; m[e.getAttribute("name")] = e.textContent }
    return m
}

private fun stringCases(res: File, test: File) {
    val en = strings(File(res, "values/p10x_strings.xml")); val zh = strings(File(res, "values-zh-rTW/p10x_strings.xml"))
    eq("p10x keys EN = zh-TW", en.keys.sorted(), zh.keys.sorted())
    eq("p10x key count", en.size, 6) // fix43 UX41-3 (deliberate): + p10x_host_gone_connect; fix44 (deliberate): + p10x_ws_old_settings, p10x_notif_row_shell_ended
    eq("EN p10x_git_readonly_short", en["p10x_git_readonly_short"], "Read-only")
    eq("zh p10x_git_readonly_short", zh["p10x_git_readonly_short"], "唯讀")
    eq("EN p10x_session_remove_a11y", en["p10x_session_remove_a11y"], "Remove %s from Sessions")
    eq("zh p10x_session_remove_a11y", zh["p10x_session_remove_a11y"], "從工作階段清單移除 %s") // fix42 UX40-4
    eq("EN p10x_session_host_gone", en["p10x_session_host_gone"], "%s was deleted, so its session was removed") // fix42 UX40-4
    eq("zh p10x_session_host_gone", zh["p10x_session_host_gone"], "%s 已刪除，工作階段已關閉")
    for ((k, v) in zh) check("zh $k: full-width punctuation", !v.contains(",") && !v.contains(": "))
    for ((k, v) in en) eq("EN/zh $k: same placeholders", Regex("%[0-9$]*s").findAll(v).count(), Regex("%[0-9$]*s").findAll(zh[k] ?: "").count())
    // item 14 (fix40's two test REQUESTs)
    val st = File(test, "files10/StringsTest.kt").readText()
    check("14 files10 StringsTest expects 「位於：%1\$s」", st.contains("assertEquals(\"位於：%1\\\$s\", v)"))
    val kr = File(test, "kit10/KitRulesTest.kt").readText()
    check("14 kit10 KitRulesTest zh 「時間在未來」 (Traditional 來)", kr.contains("eq(\"zh 時間在未來\", zh.strings[\"p10k_rel_future\"], \"時間在未來\")"))
    check("14 no simplified 来 left in that assertion", !kr.contains("時間在未来"))
}

fun main() {
    val src = File(System.getProperty("fix41.src") ?: "app/src/main/java")
    val res = File(System.getProperty("fix41.res") ?: "app/src/main/res")
    val test = File(System.getProperty("fix41.test") ?: "test/jvm")
    val groups = listOf<Pair<String, () -> Unit>>("fitrules" to { fitCases() }, "sessions" to { sessionCases(src) },
        "tabset" to { tabSetCases(src) }, "source" to { sourceCases(src) }, "strings" to { stringCases(res, test) })
    for ((name, f) in groups) {
        val p0 = pass; val f0 = fail
        try { f() } catch (t: Throwable) { fail++; failures.add("$name threw ${t.javaClass.simpleName}: ${t.message}") }
        println("  $name: ${pass - p0} pass, ${fail - f0} fail")
    }
    for (x in failures) println("FAIL $x")
    println("Fix41Test: ${pass + fail} checks, $pass pass, $fail fail")
    if (fail > 0) System.exit(1)
}

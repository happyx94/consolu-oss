// Lu Labs — Consolu 1.1, lane fix48b (coordinator C29): JVM tests for review-sec-vc45 SEC45-4/-6/-9 and review-ux-vc45
// UX45-1..8/-11/-12 (the Kotlin half; the termux / TermSearch half is java/com/lulabs/consolu/term/Fix48TermTest.java).
// Phase 1 (this file): pure rules (no android.*; tools/fix48_test.sh gates that) — ui/forwards/ForwardListRules.kt
// (+ ui/files/model/Names.kt, core/model/*: QuickConnect), ui/connect/ConnectRoute.kt; plus the code shapes of every call
// site and the string resources, read by path:  -Dfix48.src=app/src/main/java  -Dfix48.res=app/src/main/res  -Dfix48.test=test/jvm
// Groups: route (SEC45-4/UX45-3) · forwards (UX45-2/-4/-12, SEC45-9) · ime (UX45-5) · fold (UX45-5) · bar (UX45-1/-6/-7/-8/-11)
//         · strings · fixtures
package com.lulabs.consolu.fix48

import com.lulabs.consolu.core.model.ForwardKind
import com.lulabs.consolu.core.model.ForwardSpec
import com.lulabs.consolu.core.model.QuickConnect
import com.lulabs.consolu.ui.connect.ConnectRoute
import com.lulabs.consolu.ui.forwards.ForwardListRules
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

/** Code lines only (drops // comments and KDoc / block-comment lines). */
private fun code(text: String): String = text.lines().filterNot {
    val t = it.trim(); t.startsWith("//") || t.startsWith("*") || t.startsWith("/*")
}.joinToString("\n") { it.substringBefore(" // ") }

private fun str(res: File, file: String, name: String): String? =
    Regex("""<string name="$name">([^<]*)</string>""").find(File(res, file).readText())?.groupValues?.get(1)

// ------------------------------------------------------------------------------------------------ route (SEC45-4, UX45-3)
private fun routeCases(src: File) {
    group = "route"
    eq("Hosts / Sessions taps: a new Workspace on top", ConnectRoute.of(false), ConnectRoute.NEW_ON_TOP)
    eq("Port forwards list: the open Workspace to the front", ConnectRoute.of(true), ConnectRoute.REORDER_TO_FRONT)
    val cf = read(src, "ui/connect/ConnectFlow.kt")
    val c = code(fnBody(cf, "fun connect(host: Host, bringToFront: Boolean = false)"))
    check("connect(host, bringToFront) exists, default false", c.isNotEmpty())
    check("connect keeps the gone-host check first", c.indexOf("goneHost(host)") in 0 until c.indexOf("ConnectRoute.of"))
    check("connect: the username prompt carries bringToFront", c.contains("askUser(host) { connect(it, bringToFront) }"))
    check("connect: REORDER_TO_FRONT → openFront", c.contains("if (ConnectRoute.of(bringToFront) == ConnectRoute.REORDER_TO_FRONT) openFront(host) else open(host)"))
    val fi = code(fnBody(cf, "private fun frontIntent(sessionId: String)"))
    check("frontIntent: CLEAR_TOP removed", fi.contains("i.removeFlags(android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP)"))
    check("frontIntent: REORDER_TO_FRONT | SINGLE_TOP", fi.contains("FLAG_ACTIVITY_REORDER_TO_FRONT or android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP"))
    check("openFront sends frontIntent", code(fnBody(cf, "private fun openFront(host: Host)")).contains("act.startActivity(frontIntent(s.id))"))
    check("connectAndOpen uses the same intent", code(fnBody(cf, "fun connectAndOpen(")).contains("val i = frontIntent(s.id)"))
    val fl = code(read(src, "ui/forwards/ForwardListActivity.kt"))
    check("ForwardList Connect → flow.connect(saved, bringToFront = true)", fl.contains("flow.connect(saved, bringToFront = true)"))
    check("ForwardList: no plain flow.connect(saved) left", !fl.contains("flow.connect(saved)"))
    val nav = read(src, "ui/workspace/WorkspaceNav.kt")
    check("WorkspaceNav doesn't finish ForwardListActivity (Back returns to the list)", !nav.contains("ForwardListActivity"))
}

// ------------------------------------------------------------------------------------------------ forwards (UX45-2/-4/-12, SEC45-9)
private fun forwardCases(src: File) {
    group = "forwards"
    val loc = ForwardSpec(id = "f1", kind = ForwardKind.LOCAL, bindPort = 8080, destHost = "db", destPort = 5432)
    val socks = ForwardSpec(id = "f2", kind = ForwardKind.DYNAMIC, bindPort = 1080)
    eq("SOCKS row item: just the address (badge says SOCKS)", ForwardListRules.bindItem(socks), "127.0.0.1:1080")
    eq("Local row item", ForwardListRules.bindItem(loc), "127.0.0.1:8080")
    eq("spoken Local = host editor's p4h_fwd_a11y_local args", ForwardListRules.spoken(loc), ForwardListRules.Spoken(true, listOf(8080, "db", 5432)))
    eq("spoken SOCKS = p4h_fwd_a11y_socks args", ForwardListRules.spoken(socks), ForwardListRules.Spoken(false, listOf(1080)))
    eq("spoken runs the server text through visible()", ForwardListRules.spoken(loc) { "<$it>" }.args[1], "<db>")
    // focus tags + refocus
    val head = ForwardListRules.headTag("h1"); val row = ForwardListRules.rowTag("h1", "f1"); val sw = ForwardListRules.switchTag("h1", "f1")
    eq("tags", listOf(head, row, sw), listOf("fwd/h1", "fwd/h1/f1", "fwd/h1/f1/sw"))
    eq("refocus: same switch after a rebuild", ForwardListRules.refocus(sw, setOf(head, row, sw)), sw)
    eq("refocus: switch gone → its row", ForwardListRules.refocus(sw, setOf(head, row)), row)
    eq("refocus: row gone → its host header", ForwardListRules.refocus(row, setOf(head, "fwd/h2")), head)
    eq("refocus: Connect button gone (connected) → host header", ForwardListRules.refocus("fwd/h1/connect", setOf(head, row, sw)), head)
    eq("refocus: host gone → null (system decides)", ForwardListRules.refocus(sw, setOf("fwd/h2")), null)
    eq("refocus: nothing focused → null", ForwardListRules.refocus(null, setOf(head)), null)
    eq("refocus: never another host's view", ForwardListRules.refocus("fwd/h1/f9/sw", setOf("fwd/h11", "fwd/h11/f9/sw")), null)
    // empty state
    eq("no forwards, one host → its editor", ForwardListRules.emptyAction(ForwardListRules.Empty.NO_FORWARDS, 1), ForwardListRules.EmptyAction.EDIT_HOST)
    eq("no forwards, 2+ hosts → Hosts", ForwardListRules.emptyAction(ForwardListRules.Empty.NO_FORWARDS, 2), ForwardListRules.EmptyAction.GO_HOSTS)
    eq("no hosts → Hosts", ForwardListRules.emptyAction(ForwardListRules.Empty.NO_HOSTS, 0), ForwardListRules.EmptyAction.GO_HOSTS)
    eq("Settings sub spoken (EN)", ForwardListRules.spokenSub("3 saved · 1 on", ", "), "3 saved, 1 on")
    eq("Settings sub spoken (zh)", ForwardListRules.spokenSub("已儲存 3 個・已開啟 1 個", "，"), "已儲存 3 個，已開啟 1 個")
    eq("no separator → unchanged", ForwardListRules.spokenSub("None", ", "), "None")
    // code shapes
    val a = read(src, "ui/forwards/ForwardListActivity.kt"); val c = code(a)
    check("SEC45-9: statuses read once per render (snapshot cache)", c.contains("val cache = sessions.associate { s -> s.id to statuses(s.id) }") && c.contains("statusCache = cache"))
    check("SEC45-9: rowView reads the cache, not statuses()", code(fnBody(a, "private fun rowView(")).let { it.contains("statusCache[g.sessionId]") && !it.contains("statuses(") })
    check("UX45-4: row a11y = spokenLine (no kind + arrow line)", c.contains("a11y.add(spokenLine(r.spec))") && !c.contains("a11y.add(kindLabel(r.spec))"))
    check("UX45-4: bindItem for both kinds", c.contains("val bindText = ForwardListRules.bindItem(r.spec)"))
    check("UX45-4: switch + edit action say spokenLine", c.contains("sw.contentDescription = spokenLine(r.spec)") && c.contains("getString(R.string.p11f_row_edit_a11y, spokenLine(r.spec))")) // fix49 UX45B-5 (deliberate pin update)
    check("UX45-4: old line() gone", !c.contains("private fun line("))
    check("UX45-2: focus kept across removeAllViews", c.contains("val focusWas = a11yTag") && c.indexOf("val focusWas = a11yTag") < c.indexOf("list.removeAllViews()"))
    check("UX45-2: refocus via ACTION_ACCESSIBILITY_FOCUS", c.contains("ForwardListRules.refocus(focusWas, tags)") && c.contains("AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS"))
    check("UX45-2: focus-cleared during a rebuild doesn't wipe the tag", c.contains("if (!rebuilding && a11yTag == tag) a11yTag = null"))
    check("UX45-2: head, row, switch tracked", c.contains("trackFocus(title, ForwardListRules.headTag(g.hostId))") && c.contains("trackFocus(row, ForwardListRules.rowTag(g.hostId, r.spec.id)") && c.contains("trackFocus(sw, ForwardListRules.switchTag(hostId, specId))")) // fix49 UX45B-4: head tag on the title (deliberate pin update)
    check("UX45-2: switch stateDescription", c.contains("sw.stateDescription = stateLabel(r.state)"))
    check("UX45-12b: only an editable row is clickable", c.contains("if (editable) row.onClick { v -> openEditor(g, r, v) }") && !c.contains("\n        row.onClick { v -> openEditor(g, r, v) }"))
    check("UX45-12c: one host → p10s_fwd_edit_host to its Port forwards", c.contains("getString(R.string.p11f_fwd_edit)") && c.contains("contentDescription = getString(R.string.p10s_fwd_edit_host, hostName(only))") && c.contains("focus = HostEditActivity.FOCUS_FORWARDS")) // fix49 UX45B-6 (deliberate pin update)
    val st = code(read(src, "ui/settings/SettingsActivity.kt"))
    check("UX45-12a: Settings row spoken with cl_a11y_join", st.contains("ForwardListRules.spokenSub(sub, getString(R.string.cl_a11y_join))"))
}

// ------------------------------------------------------------------------------------------------ ime (UX45-5)
private fun imeCases(src: File) {
    group = "ime"
    val fields = read(src, "ui/kit/Fields.kt")
    val bar = code(fnBody(fields, "class SearchBar("))
    check("SearchBar (Hosts search) no longer pins en-US", bar.isNotEmpty() && !bar.contains("AsciiIme.pin"))
    // fix49: C30's SEC45B-1 made plainText() a block body with IME_FLAG_NO_PERSONALIZED_LEARNING (deliberate pin update)
    val pt = fnBody(fields, "fun plainText(): FieldRow")
    check("plainText(): no-suggestions text, no pin", pt.contains("input(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS)") &&
        pt.contains("IME_FLAG_NO_PERSONALIZED_LEARNING") && !pt.contains("AsciiIme.pin"))
    val sn = code(read(src, "ui/snippets/SnippetSheets.kt")); val fa = code(read(src, "ui/find/FindActivity.kt"))
    check("snippet variable values: plainText, not plainAscii", sn.contains("FieldRow(c, v.name, mono = true).plainText()") && !sn.contains("FieldRow(c, v.name, mono = true).plainAscii()"))
    check("Find glob: plainText, not plainAscii", fa.contains(".hint(getString(R.string.p5t_find_glob_hint)).plainText()") && !fa.contains(".plainAscii()"))
    // ASCII-only fields keep the pin
    val keep = listOf("ui/hosts/HostEditActivity.kt" to 2, "ui/connect/ConnectFlow.kt" to 1, "ui/hosts/HostForwards.kt" to 1,
        "ui/files/PropsSheet.kt" to 2, "ui/importer/ImportPreview.kt" to 1)
    for ((f, n) in keep) check("$f keeps $n plainAscii() field(s)", count(code(read(src, f)), ".plainAscii()") >= n)
    val he = read(src, "ui/hosts/HostEditActivity.kt")
    check("Host editor Username + Client ID keep asciiIme", count(code(he), ".asciiIme()") >= 2)
    check("plainAscii still → asciiIme", fnBody(fields, "fun plainAscii(): FieldRow").contains("return asciiIme()"))
}

// ------------------------------------------------------------------------------------------------ fold (UX45-5)
private fun foldCases(src: File) {
    group = "fold"
    eq("＠ ： ． → @ : .", QuickConnect.foldFullWidth("root＠192．168．1．20：2222"), "root@192.168.1.20:2222")
    eq("full-width letters + digits", QuickConnect.foldFullWidth("ＡＢＣ１２３ａｂｃ"), "ABC123abc")
    eq("ideographic space → space", QuickConnect.foldFullWidth("a\u3000b"), "a b")
    eq("CJK kept", QuickConnect.foldFullWidth("伺服器＠家"), "伺服器@家")
    eq("ASCII unchanged (same instance)", QuickConnect.foldFullWidth("user@host").let { it === "user@host" || it == "user@host" }, true)
    eq("bounds: U+FF00 / U+FF5F kept", QuickConnect.foldFullWidth("\uFF00\uFF5F"), "\uFF00\uFF5F")
    val ok = QuickConnect.parse("root＠example．org：2222")
    check("parse folds full-width", ok is QuickConnect.Result.Ok, ok.toString())
    if (ok is QuickConnect.Result.Ok) eq("parsed target", Triple(ok.target.username, ok.target.hostname, ok.target.port), Triple("root", "example.org", 2222))
    val ascii = QuickConnect.parse("root@example.org:2222")
    eq("same result as ASCII input", ok, ascii)
    val ht = code(read(src, "ui/hosts/HostsTab.kt"))
    check("HostsTab folds the query", ht.contains("query = com.lulabs.consolu.core.model.QuickConnect.foldFullWidth(q).trim()"))
}

// ------------------------------------------------------------------------------------------------ bar (UX45-1/-6/-7/-8/-11)
private fun barCases(src: File) {
    group = "bar"
    val b = read(src, "term/TermSearchBar.java"); val c = code(b)
    check("UX45-1: decided from measured room (fix49: prepare / onSizeChanged, not onMeasure)", c.contains("TermTextScale.stackSearchBar(") && c.contains("void prepare(int widthPx)") && !c.contains("onMeasure(")) // fix49 UX45B-1 (deliberate pin update)
    check("UX45-1: no font-scale stacking left", !c.contains("stackSearchBar(fontScale") && !c.contains("TermTextScale.stackSearch(") )
    check("UX45-1: compact 0 / 0 on one row", c.contains("TermTextScale.compactNoMatches("))
    check("UX45-6: the field has no contentDescription of its own", !Regex("""mField\.setContentDescription""").containsMatchIn(c))
    check("UX45-7: Aa is a checkable switch with a state", c.contains("setCheckable(true)") && c.contains("setStateDescription("))
    check("UX45-8: pane title + touch swallowed without a click action", c.contains("setAccessibilityPaneTitle(") && c.contains("onTouchEvent(MotionEvent"))
    val ts = code(read(src, "term/TerminalScreen.java"))
    check("UX45-7: count spoken after typing pauses", ts.contains("SEARCH_ANNOUNCE_IDLE_MS = 700") && ts.contains("removeCallbacks(mSearchAnnounce)"))
    check("UX45-11: re-run on a size / font change while open", ts.contains("addOnLayoutChangeListener") && count(ts, "scheduleSearchRefresh()") >= 3)
}

// ------------------------------------------------------------------------------------------------ strings
private fun stringCases(res: File) {
    group = "strings"
    eq("UX45-3 EN: Connect label says what it does", str(res, "values/p11f_strings.xml", "p11f_connect_a11y"), "Connect to %s so you can turn its forwards on")
    eq("UX45-3 zh-TW", str(res, "values-zh-rTW/p11f_strings.xml", "p11f_connect_a11y"), "連線到 %s 後即可開啟轉送")
    for (k in listOf("p4h_fwd_a11y_local", "p4h_fwd_a11y_socks", "p10s_fwd_edit_host", "p11t_search_a11y_field")) {
        val f = when { k.startsWith("p4h") -> "p4h_strings.xml"; k.startsWith("p10s") -> "p10s_strings.xml"; else -> "p11t_strings.xml" }
        check("$k defined EN + zh", str(res, "values/$f", k) != null && str(res, "values-zh-rTW/$f", k) != null)
    }
}

fun main() {
    val src = File(System.getProperty("fix48.src") ?: "app/src/main/java")
    val res = File(System.getProperty("fix48.res") ?: "app/src/main/res")
    val test = File(System.getProperty("fix48.test") ?: "test/jvm")
    routeCases(src)
    forwardCases(src)
    imeCases(src)
    foldCases(src)
    barCases(src)
    stringCases(res)
    group = "fixtures"
    val nm = Regex("(?i)\\b(example-" + "owner|example-" + "assistant)\\b")
    val left = File(test, "fix48").walkTopDown().filter { it.isFile }.flatMap { f ->
        f.readLines().mapIndexedNotNull { i, l -> if (nm.containsMatchIn(l)) "${f.name}:${i + 1}" else null } }.toList()
    eq("no personal / agent name in test/jvm/fix48", left, emptyList<String>())
    for ((g, n) in groups) println("  $g: ${n[0]} pass, ${n[1]} fail")
    for (f in failures) println("FAIL $f")
    println("Fix48Test: $pass passed, $fail failed")
    if (fail > 0) System.exit(1)
}

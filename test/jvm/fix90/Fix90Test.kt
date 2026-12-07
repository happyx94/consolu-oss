// Lu Labs — Consolu 1.2.27 vc74, lane C62-B: fix90 `rules` + `shape`.
//   item 1a : the last session closed (Disconnect, asked or not) closes the task's whole workspace (DisconnectRules.afterClose,
//             WorkspaceNav.leaveAfterLastSession, EditorActivity.closeForLastSession — drafts kept, never discarded)
//   item 1b : the unsaved-files list ends once (", " / 「、」 then "and N more" / 「及另外 N 個」) — no 「· ….」
//   item 1c : ONE formatter (ui/edit/UnsavedNames, path form) for the Disconnect confirm and the 「Discard changes?」
//   item 1d : the workspace title shrinks (≥ 14/17; 1.2.28 C63-B retarget from 15/17) then cuts in the middle (ui/workspace/BarTitleFit + fitTitle)
//   item 2  : a Discard keeps the tab set WITHOUT the discarded tabs (ui/edit/DiscardRules, rememberTabsForNav(dropDirty))
//   item 3  : trim.js root fix (page side: tools/trim_js_test.mjs; here only that the bundle source has it)
//   item 4  : the editor's logcat tag is ConsoluEditor (SealedWebView.LOG_TAG)
// Every 1.2.27 API is reached by REFLECTION, so the CONTROL (vc73 sources) compiles and its misses are counted fails.
// Each row is tagged [new] (1.2.27 behaviour: the CONTROL must fail it) or [keep] (unchanged behaviour: both pass).
// 1.2.27 C62-B2 (rev-vc74 SHOULD-1 + NIT-1..4): rows tagged [fix] check the fix-lane changes — the vc73 CONTROL
// (C62-B's sources) must fail exactly those and pass every [keep] and [new] row; the vc73 CONTROL fails [new] and [fix].
package com.lulabs.consolu.fix90

import java.io.File

private var pass = 0
private var fail = 0
private val groups = LinkedHashMap<String, IntArray>()
private val tags = LinkedHashMap<String, IntArray>()
private fun check(g: String, name: String, ok: Boolean, detail: String = "") {
    val a = groups.getOrPut(g) { IntArray(2) }
    val tag = if (name.startsWith("[keep]")) "keep" else if (name.startsWith("[fix]")) "fix" else "new"
    val t = tags.getOrPut(tag) { IntArray(2) }
    if (ok) { pass++; a[0]++; t[0]++ } else { fail++; a[1]++; t[1]++; println("FAIL [$g] $name${if (detail.isNotEmpty()) " — $detail" else ""}") }
}

private fun fnBody(src: String, header: String): String {
    val i = src.indexOf(header); if (i < 0) return ""
    var j = src.indexOf('{', i); if (j < 0) return ""
    var d = 0; val st = j
    while (j < src.length) { when (src[j]) { '{' -> d++; '}' -> { d--; if (d == 0) return src.substring(st, j + 1) } }; j++ }
    return ""
}

private fun obj(cls: String): Pair<Class<*>, Any?>? = try {
    val c = Class.forName(cls); c to (try { c.getField("INSTANCE").get(null) } catch (_: Throwable) { null })
} catch (_: Throwable) { null }

private fun call(o: Pair<Class<*>, Any?>?, name: String, vararg args: Any?): Any? {
    if (o == null) return null
    val m = o.first.methods.firstOrNull { it.name == name && it.parameterTypes.size == args.size } ?: return null
    return try { m.invoke(o.second, *args) } catch (_: Throwable) { null }
}
private fun const(o: Pair<Class<*>, Any?>?, n: String): Any? = try { o?.first?.getField(n)?.get(null) } catch (_: Throwable) { null }
private fun name(v: Any?): String? = (v as? Enum<*>)?.name

private val disc = obj("com.lulabs.consolu.ui.workspace.DisconnectRules")
private val un = obj("com.lulabs.consolu.ui.edit.UnsavedNames")
private val dr = obj("com.lulabs.consolu.ui.edit.DiscardRules")
private val fit = obj("com.lulabs.consolu.ui.workspace.BarTitleFit")

/** UnsavedNames.File(host, path, hostLabel), null when absent (CONTROL). */
private fun uf(host: String, path: String, label: String = host): Any? = try {
    Class.forName("com.lulabs.consolu.ui.edit.UnsavedNames\$File").getConstructor(String::class.java, String::class.java, String::class.java).newInstance(host, path, label)
} catch (_: Throwable) { null }
private fun labelsOf(vararg f: Any?): List<*>? = (call(un, "labels", call(un, "distinct", f.toList())) as? List<*>)
private fun shownOf(vararg f: Any?): List<*>? = (call(un, "shown", call(un, "distinct", f.toList())) as? List<*>)
private val moreEn = { s: String, n: Int -> "$s and $n more" }
private val moreZh = { s: String, n: Int -> "$s 及另外 $n 個" }
private fun listOf2(l: List<String>, sep: String, more: (String, Int) -> String): Any? = call(un, "list", l, sep, more, 2)
/** C62-B2: UnsavedNames.list with the two-name wording (5 parameters); null when absent (vc73 CONTROL). */
private fun listTwo(l: List<String>, sep: String, more: (String, Int) -> String, two: (String, String) -> String): Any? = call(un, "list", l, sep, more, two, 2)
private val twoEn = { a: String, b: String -> "$a and $b" }
private val twoZh = { a: String, b: String -> "$a 和 $b" }

/** C62-B2 (NIT-1): a CloseWait(pending) { fired++ } by reflection + its methods; null when absent. */
private class CW(val o: Any, val fired: IntArray) {
    fun run(m: String) { o.javaClass.getMethod(m).invoke(o) }
}
private fun closeWait(pending: Int): CW? = try {
    val c = Class.forName("com.lulabs.consolu.ui.edit.CloseWait")
    val fired = IntArray(1)
    val f: () -> Unit = { fired[0]++ }
    CW(c.getConstructor(Int::class.javaPrimitiveType, kotlin.jvm.functions.Function0::class.java).newInstance(pending, f), fired)
} catch (_: Throwable) { null }

fun main() {
    val src = File(System.getProperty("fix90.src") ?: error("-Dfix90.src"))
    val res = File(System.getProperty("fix90.res") ?: error("-Dfix90.res"))
    val tools = File(System.getProperty("fix90.tools") ?: error("-Dfix90.tools"))
    fun rd(rel: String): String = File(src, rel).let { if (it.isFile) it.readText() else "" }

    // ------------------------------------------------------------------ 1a: what a close leaves
    var g = "close"
    check(g, "[keep] DisconnectRules exists", disc != null)
    check(g, "[keep] mustAsk: setting off, nothing unsaved → no ask", call(disc, "mustAsk", true, true, 0, false) == false)
    check(g, "[keep] mustAsk: setting off but 1 unsaved file → ask", call(disc, "mustAsk", true, true, 1, false) == true)
    check(g, "[new] afterClose: sessions left → STAY", name(call(disc, "afterClose", 1)) == "STAY" && name(call(disc, "afterClose", 3)) == "STAY")
    check(g, "[new] afterClose: none left → LEAVE_TO_HOSTS", name(call(disc, "afterClose", 0)) == "LEAVE_TO_HOSTS")
    check(g, "[new] afterClose doesn't depend on how the close came (one input: sessions left)",
        disc?.first?.methods?.firstOrNull { it.name == "afterClose" }?.parameterTypes?.size == 1)

    // ------------------------------------------------------------------ 1b/1c: one formatter
    g = "names"
    check(g, "[new] UnsavedNames exists, MAX_NAMES = 2", un != null && const(un, "MAX_NAMES") == 2)
    check(g, "[new] labels: path form — base names when they differ", labelsOf(uf("h", "/etc/a.conf"), uf("h", "/opt/b.conf")) == listOf("a.conf", "b.conf"))
    check(g, "[new] labels: /etc/a.conf + /opt/a.conf → etc/a.conf, opt/a.conf (never the chip's 「a.conf · opt」)",
        labelsOf(uf("h", "/etc/a.conf"), uf("h", "/opt/a.conf")) == listOf("etc/a.conf", "opt/a.conf"), "${labelsOf(uf("h", "/etc/a.conf"), uf("h", "/opt/a.conf"))}")
    check(g, "[new] labels: no label holds the list separator · (can't be misread as more files)",
        labelsOf(uf("h", "/etc/a.conf"), uf("h", "/opt/a.conf"), uf("h", "/x/y/a.conf"))?.none { it.toString().contains("·") } == true)
    check(g, "[new] labels: same path on two hosts → host:path", labelsOf(uf("h1", "/etc/a.conf", "web"), uf("h2", "/etc/a.conf", "db")) == listOf("web:/etc/a.conf", "db:/etc/a.conf"),
        "${labelsOf(uf("h1", "/etc/a.conf", "web"), uf("h2", "/etc/a.conf", "db"))}")
    check(g, "[new] labels: same file twice (/a//b, /a/b/) → one", labelsOf(uf("h", "/a//b"), uf("h", "/a/b/")) == listOf("b"))
    check(g, "[new] labels: count = distinct names (4 colliding)", labelsOf(uf("h", "/p/q/x"), uf("h", "/r/q/x"), uf("h", "/s/t/x"), uf("h", "/x"))?.let { it.size == 4 && it.distinct().size == 4 } == true)
    check(g, "[new] shown: a hidden bidi character is shown as U+FFFD (fix42 SEC40-2; 1.2.26's Disconnect line skipped it)",
        shownOf(uf("h", "/tmp/invoice\u202Efdp.exe"))?.firstOrNull()?.toString()?.let { !it.contains('\u202E') && it.contains('\uFFFD') } == true, "${shownOf(uf("h", "/tmp/invoice\u202Efdp.exe"))}")
    check(g, "[new] list EN: one / two", listOf2(listOf("a.conf"), ", ", moreEn) == "a.conf" && listOf2(listOf("a.conf", "b.conf"), ", ", moreEn) == "a.conf, b.conf")
    check(g, "[new] list EN: three → \"a, b and 1 more\" (no 「· ….」)", listOf2(listOf("a", "b", "c"), ", ", moreEn) == "a, b and 1 more")
    check(g, "[new] list EN: five → \"and 3 more\"", listOf2(listOf("a", "b", "c", "d", "e"), ", ", moreEn) == "a, b and 3 more")
    check(g, "[new] list zh: three → 「a、b 及另外 1 個」", listOf2(listOf("a", "b", "c"), "、", moreZh) == "a、b 及另外 1 個")
    val enLine = (listOf2(listOf("a.conf", "b.conf", "c.conf"), ", ", moreEn) as? String)?.let { "3 files have unsaved changes: $it." }
    val zhLine = (listOf2(listOf("a.conf", "b.conf", "c.conf"), "、", moreZh) as? String)?.let { "3 個檔案有尚未儲存的變更：$it。" }
    check(g, "[new] the full EN / zh unsaved line (3 files) ends in ONE stop", enLine != null && !enLine.contains("….") && !enLine.contains("..") && enLine.endsWith("more.") &&
        zhLine != null && !zhLine.contains("…。") && zhLine.endsWith("個。"), "$enLine | $zhLine")

    // ------------------------------------------------------------------ C62-B2: rev-vc74 NIT-3 / NIT-4 / NIT-1
    g = "c62b2"
    check(g, "[fix] list: two names → \"a.conf and b.conf\" / 「a.conf 和 b.conf」 (rev-vc74 NIT-3)",
        listTwo(listOf("a.conf", "b.conf"), ", ", moreEn, twoEn) == "a.conf and b.conf" && listTwo(listOf("a.conf", "b.conf"), "、", moreZh, twoZh) == "a.conf 和 b.conf",
        "${listTwo(listOf("a.conf", "b.conf"), ", ", moreEn, twoEn)}")
    check(g, "[fix] list with the two-name wording: one name / three names unchanged",
        listTwo(listOf("a.conf"), ", ", moreEn, twoEn) == "a.conf" && listTwo(listOf("a", "b", "c"), ", ", moreEn, twoEn) == "a, b and 1 more" &&
            listTwo(listOf("a", "b", "c"), "、", moreZh, twoZh) == "a、b 及另外 1 個")
    fun one(s: String, l: String): Any? = call(un, "oneStop", s, l)
    check(g, "[fix] oneStop: a name ending in \".\" gets no second stop (EN + zh)",
        one("1 file has unsaved changes: notes..", "notes.") == "1 file has unsaved changes: notes." &&
            one("2 files have unsaved changes: a.conf and notes.. Going back to Hosts closes the editor.", "a.conf and notes.") == "2 files have unsaved changes: a.conf and notes. Going back to Hosts closes the editor." &&
            one("1 個檔案有尚未儲存的變更：notes.。", "notes.") == "1 個檔案有尚未儲存的變更：notes.", "${one("1 file has unsaved changes: notes..", "notes.")}")
    check(g, "[fix] oneStop: a name ending in \"…\" too; otherwise nothing changes",
        one("1 file has unsaved changes: a….", "a…") == "1 file has unsaved changes: a…" && one("1 file has unsaved changes: a.conf.", "a.conf") == "1 file has unsaved changes: a.conf." &&
            one("3 files have unsaved changes: a, b and 1 more.", "a, b and 1 more") == "3 files have unsaved changes: a, b and 1 more.")
    val sh2 = shownOf(uf("h", "/etc/a\u202E.conf"), uf("h", "/etc/a\u202D.conf"))
    check(g, "[fix] shown: two names that DISPLAY the same (hidden chars) are told apart (rev-vc74 NIT-4)",
        sh2 != null && sh2.size == 2 && sh2[0] != sh2[1] && sh2 == listOf("/etc/a<U+202E>.conf", "/etc/a<U+202D>.conf"), "$sh2")
    val sh3 = shownOf(uf("h", "/x/a\u202E.conf"), uf("h", "/y/a\u202D.conf"))
    check(g, "[fix] shown: the clash check runs on the displayed names → grows by folder (x/a\uFFFD.conf, y/a\uFFFD.conf)",
        sh3 == listOf("x/a\uFFFD.conf", "y/a\uFFFD.conf"), "$sh3")
    check(g, "[keep] shown: no hidden characters → the same labels as before", shownOf(uf("h", "/etc/a.conf"), uf("h", "/opt/a.conf")) == listOf("etc/a.conf", "opt/a.conf"))
    val w2 = closeWait(2); w2?.run("one"); val afterOne = w2?.fired?.get(0); w2?.run("one"); w2?.run("start"); w2?.run("timeout")
    check(g, "[fix] CloseWait: 2 reads → fires once, after BOTH answers (rev-vc74 NIT-1)", w2 != null && afterOne == 0 && w2.fired[0] == 1, "${w2?.fired?.get(0)}")
    val w3 = closeWait(2); w3?.run("one"); w3?.run("timeout"); w3?.run("one"); w3?.run("start")
    check(g, "[fix] CloseWait: the page doesn't answer → the fallback fires once; late answers don't fire again", w3 != null && w3.fired[0] == 1)
    val w0 = closeWait(0); w0?.run("start")
    check(g, "[fix] CloseWait: nothing dirty → finishes at once", w0 != null && w0.fired[0] == 1)
    check(g, "[fix] CloseWait.FALLBACK_MS = 1500", (try { Class.forName("com.lulabs.consolu.ui.edit.CloseWait").getField("FALLBACK_MS").get(null) } catch (_: Throwable) { null }) == 1500L)

    // ------------------------------------------------------------------ 2: draft hygiene
    g = "discard"
    check(g, "[new] DiscardRules exists", dr != null)
    check(g, "[new] keepTab: dirty + discarded → left out", call(dr, "keepTab", true, true) == false)
    check(g, "[new] keepTab: clean tab → kept, discarded or not", call(dr, "keepTab", false, true) == true && call(dr, "keepTab", false, false) == true)
    check(g, "[new] keepTab: dirty, nothing discarded (onStop keep / Back with no changes / last session) → kept", call(dr, "keepTab", true, false) == true)
    @Suppress("UNCHECKED_CAST")
    val kept = call(dr, "kept", listOf("a.conf*", "b.conf", "a.conf*"), true, { s: String -> s.endsWith("*") }) as? List<*>
    check(g, "[new] kept: the test-phone case (two dirty a.conf tabs + a clean one, Discard) → only the clean one", kept == listOf("b.conf"), "$kept")

    // ------------------------------------------------------------------ 1d: title fit
    g = "title"
    // 1.2.28 C63-B RETARGET (scope 4): the floor is 14/17 since 1.2.28 (was 15/17); the two floor rows follow it
    check(g, "[new] BarTitleFit exists, MIN_SCALE = 14/17 (1.2.28; 1.2.27: 15/17)", fit != null && (const(fit, "MIN_SCALE") as? Float)?.let { kotlin.math.abs(it - 14f / 17f) < 1e-6f } == true)
    check(g, "[new] scale: fits → 1", call(fit, "scale", 100f, 120f) == 1f)
    check(g, "[new] scale: a little too wide → room/width × FIT_MARGIN (0.98)", (call(fit, "scale", 100f, 95f) as? Float)?.let { kotlin.math.abs(it - 0.95f * 0.98f) < 1e-6f } == true)
    check(g, "[new] scale: much too wide → floor 14/17 (1.2.28)", (call(fit, "scale", 200f, 100f) as? Float)?.let { kotlin.math.abs(it - 14f / 17f) < 1e-6f } == true)
    check(g, "[new] scale: no room yet (width 0 before layout) → 1 (no shrink)", call(fit, "scale", 100f, 0f) == 1f)
    check(g, "[new] cut: only when still wider than the room", call(fit, "cut", 101f, 100f) == true && call(fit, "cut", 100f, 100f) == false && call(fit, "cut", 50f, 0f) == false)

    // ------------------------------------------------------------------ shape
    g = "shape"
    val ws = rd("com/lulabs/consolu/ui/workspace/WorkspaceActivity.kt")
    val nav = rd("com/lulabs/consolu/ui/workspace/WorkspaceNav.kt")
    val ea = rd("com/lulabs/consolu/ui/edit/EditorActivity.kt")
    check(g, "[keep] sources found", ws.isNotEmpty() && nav.isNotEmpty() && ea.isNotEmpty())
    val cs = fnBody(ws, "private fun closeSession(")
    check(g, "[new] closeSession: afterClose → leaveAfterLastSession / snack (no bare finish())", cs.contains("DisconnectRules.afterClose(sm.sessions().size)") &&
        cs.contains("DisconnectRules.After.LEAVE_TO_HOSTS -> WorkspaceNav.leaveAfterLastSession(this)") && !cs.contains("isEmpty()) finish()"))
    check(g, "[new] closeSession: names via UnsavedNames.list + p5e_names_sep / p5e_names_more", cs.contains("UnsavedNames.list(dirty,") &&
        cs.contains("getString(R.string.p5e_names_sep)") && cs.contains("getString(R.string.p5e_names_more, first, more)") && !cs.contains("DisconnectRules.names("))
    check(g, "[keep] closeSession keeps the destructive confirm + plural line", cs.contains("R.plurals.fx89_ws_disconnect_unsaved") && cs.contains("destructive = true) { go() }"))
    val leave = fnBody(nav, "fun leaveAfterLastSession(")
    check(g, "[new] leaveAfterLastSession: every other screen of the task closes; editors via closeForLastSession; Hosts when a root closes",
        leave.contains("open(from.taskId).filter { it !== from }") && leave.contains("is EditorActivity -> o.closeForLastSession()") &&
            leave.contains("is WorkspaceActivity -> o.finishForNav(homeStarted = needHome)") && leave.contains("else -> o.finish()") &&
            leave.contains("Intent(from, MainActivity::class.java)") && leave.contains("from.finishFromNav(homeStarted = needHome)"))
    val cl = fnBody(ea, "internal fun closeForLastSession(")
    check(g, "[new] closeForLastSession keeps drafts + tab set, never discards", cl.contains("closingWithLastSession = true") && cl.contains("refreshMirror(force = true)") &&
        cl.contains("rememberTabsForNav()") && !cl.contains("cleanDraft") && !cl.contains("dropDirty"))
    check(g, "[new] draftable lets that close write its last mirror", ea.contains("(!isFinishing || closingWithLastSession)"))
    check(g, "[fix] closeForLastSession finishes from CloseWait (each dirty tab's getText answer, or the 1.5 s fallback), not at once (rev-vc74 NIT-1)",
        cl.contains("val wait = CloseWait(dirty.size) {") && cl.contains("refreshMirror(force = true) { wait.one() }") && cl.contains("wait.start()") &&
            cl.contains("main.postDelayed(lastCloseTimeout, LAST_CLOSE_WAIT_MS)") && cl.split("finish()").size == 2 &&
            cl.indexOf("finish()") in (cl.indexOf("CloseWait(dirty.size) {") + 1) until cl.indexOf("lastCloseWait = wait"))
    check(g, "[fix] refreshMirror reports back (done) on every path, the getText answer included",
        fnBody(ea, "private fun refreshMirror(").let { it.contains("{ done?.invoke(); return }") && it.contains("queueDraft(t, force) }; done?.invoke() }") })
    check(g, "[new] Back to Hosts' Discard drops the discarded tabs", fnBody(nav, "fun afterEditorCheck(").contains("it.rememberTabsForNav(dropDirty = true); it.discardForNav()"))
    check(g, "[new] the editor's own Discard drops them too", fnBody(ea, "private fun showDiscard(").contains("rememberTabsForBack(dropDirty = true)"))
    val rt = fnBody(ea, "internal fun rememberTabsForNav(")
    check(g, "[new] rememberTabsForNav filters by DiscardRules and forgets a host whose tabs were all discarded",
        rt.contains("DiscardRules.kept(all0, dropDirty) { it.ui.dirty }") && rt.contains("TabSetStore.forget(this, hostId); continue"))
    check(g, "[keep] onStop's keep (for a kill) keeps every tab (no dropDirty)", ea.contains("rememberTabsForNav(); stopKeptHosts ="))
    val lm = fnBody(ea, "private fun leaveMessage(")
    check(g, "[new] 「Discard changes?」 names via UnsavedNames (path form) + the same list", lm.contains("UnsavedNames.shown(UnsavedNames.distinct(") &&
        lm.contains("UnsavedNames.list(labels, getString(R.string.p5e_names_sep)") && !lm.contains("TabRules.leaveText(") && lm.contains("compareByDescending<Int> { inf[it].lastUsed }"))
    check(g, "[new] dirtyEditorNames via UnsavedNames.shown", nav.contains("fun dirtyEditorNames(from: Activity, hostId: String): List<String> = UnsavedNames.shown(UnsavedNames.distinct("))
    check(g, "[fix] both questions use the two-name wording + oneStop (Disconnect, 「Discard changes?」) (rev-vc74 NIT-3)",
        cs.contains("getString(R.string.fx90_names_two, a, b)") && cs.contains("UnsavedNames.oneStop(Fmt.plural(this, R.plurals.fx89_ws_disconnect_unsaved, n, n, names), names)") &&
            lm.contains("getString(R.string.fx90_names_two, a, b)") && lm.contains("return UnsavedNames.oneStop(Fmt.plural("))
    check(g, "[fix] fx90_names_two in EN (\"%1\$s and %2\$s\") and zh-TW (「%1\$s 和 %2\$s」)",
        File(res, "values/fx90_strings.xml").let { it.isFile && it.readText().contains("<string name=\"fx90_names_two\">%1\$s and %2\$s</string>") } &&
            File(res, "values-zh-rTW/fx90_strings.xml").let { it.isFile && it.readText().contains("<string name=\"fx90_names_two\">%1\$s 和 %2\$s</string>") })
    check(g, "[keep] the tab chip keeps its name-first labels (TabRules.labels in tabLabels)", ea.contains("private fun tabLabels(): List<String> = TabRules.labels(infos()).map { shown(it) }"))
    val rb = fnBody(ws, "private fun renderBar(")
    check(g, "[new] renderBar fits the title after the title + pill are set", rb.indexOf("bar.title(h.displayName,") in 0 until rb.indexOf("fitTitle(h.displayName)") &&
        rb.indexOf("compoundDrawablePadding = dp(this, 8)") < rb.indexOf("fitTitle(h.displayName)"))
    check(g, "[new] the empty workspace's title goes back to the base size", rb.contains("if (titleBasePx > 0f) bar.titleV.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, titleBasePx)"))
    val ft = fnBody(ws, "private fun fitTitle(")
    check(g, "[new] fitTitle: BarTitleFit.scale, then a MIDDLE cut", ft.contains("BarTitleFit.scale(p.measureText(name), room)") && ft.contains("TextUtils.TruncateAt.MIDDLE") &&
        ft.contains("tv.compoundPaddingLeft"))
    check(g, "[keep] TalkBack keeps the whole host name (contentDescription from h.displayName)", rb.contains("getString(R.string.cl_ws_a11y_terminal, h.displayName)"))
    check(g, "[keep] the editor's logcat tag is ConsoluEditor", rd("com/lulabs/consolu/ui/edit/web/SealedWebView.kt").contains("const val LOG_TAG = \"ConsoluEditor\""))
    // item 4: a force stop (user_requested / user_stopped) gives no note (intended, kept); the log line now names the record decide judged
    val xn = rd("com/lulabs/consolu/service/ExitNote.kt")
    check(g, "[keep] ExitNote.decide: the user's own stop → no note", xn.contains("e.reason == REASON_USER_REQUESTED || e.reason == REASON_USER_STOPPED -> null"))
    check(g, "[new] ExitNote.logLine2 ends in paired=<the record decide judged>", xn.contains("\" paired=\" + (e?.let { reasonName(it.reason) } ?: \"none\")"))
    // pure files: no android imports, no personal names
    val pure = listOf("ui/edit/UnsavedNames.kt", "ui/edit/DiscardRules.kt", "ui/workspace/BarTitleFit.kt", "ui/workspace/DisconnectRules.kt").map { rd("com/lulabs/consolu/$it") }
    check(g, "[new] the new pure files exist and import no android.*", pure.all { it.isNotEmpty() && !it.contains("import android.") })
    val leaks = listOf("example-" + "surname", "example-" + "owner", "example-" + "family", "example-" + "assistant ", "example-" + "domain-a", "example-" + "domain-b")
    // [keep], not [new]: a guard that must hold on both trees (vacuous on vc73, where three of the four files don't exist)
    check(g, "[keep] no personal names in the new / changed pure files", pure.none { p -> leaks.any { p.contains(it) } })
    // strings (EN = zh for the names list)
    fun str(dir: String, n: String): String? = File(res, dir).listFiles()?.filter { it.name.endsWith(".xml") }?.firstNotNullOfOrNull { f ->
        Regex("""<string name="$n">(.*?)</string>""").find(f.readText())?.groupValues?.get(1) }
    check(g, "[keep] p5e_names_sep / p5e_names_more in EN and zh-TW", listOf("values", "values-zh-rTW").all { str(it, "p5e_names_sep") != null && str(it, "p5e_names_more") != null })
    // trim.js (page side tested by tools/trim_js_test.mjs)
    val tj = File(System.getProperty("fix90.trim") ?: error("-Dfix90.trim")).let { if (it.isFile) it.readText() else "" }
    check(g, "[new] trim.js has the quote/escape-aware heredocsOf and the frozen copy's own YAML rules", tj.contains("export function heredocsOf(code)") && tj.contains("const V72_YAML_BLOCK = ") && tj.contains("const v72IndentOf = "))
    check(g, "[new] fix90_barfit.py exists (host characters shown, vc73 vs vc74)", File(tools, "fix90_barfit.py").isFile)
    check(g, "[fix] trim.js carries the quote state across lines (closeOf / openAfter; rev-vc74 SHOULD-1; page side: trim_js_test.mjs)",
        tj.contains("function closeOf(t, open)") && tj.contains("function openAfter(code)") && tj.contains("rev-vc74 SHOULD-1"))
    val cw = rd("com/lulabs/consolu/ui/edit/CloseWait.kt")
    check(g, "[fix] CloseWait.kt exists, imports no android.*, no personal names", cw.isNotEmpty() && !cw.contains("import android.") && leaks.none { cw.contains(it) })

    println("== fix90 groups: " + groups.entries.joinToString(", ") { "${it.key} ${it.value[0]}/${it.value[0] + it.value[1]}" })
    println("== fix90 tags: " + tags.entries.joinToString(", ") { "${it.key} pass=${it.value[0]} fail=${it.value[1]}" })
    println("FIX90 RULES+SHAPE: $pass pass, $fail fail")
    System.exit(if (fail == 0) 0 else 1)
}

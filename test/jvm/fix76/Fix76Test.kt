// Lu Labs — Consolu 1.2.16 vc63 rebuild, lane C49-B2: rev-vc63 SHOULD-1 + NIT-1/2/3/4/5/7 pins (code shapes + strings by path).
// -Dfix76.src / -Dfix76.res (FIX76_SRC / FIX76_RES may point at an older source tree,res}_full_vc63pre: every
// group below must fail there).
// Groups:
//   should1 — the drift check, Compare and Reload capture `val s = session` on the main thread and run their background work
//             as `s.io({ s.engine.… })`, never through the `session` getter (which follows `cur`).
//   nit1    — closeTabNow and rebind call driftGate.forget after closing the session.
//   nit2    — the root-upgrade reopen in beginEdit clears ui.drift / ui.driftKept.
//   nit3    — Compare on a failed read shows errText (before the "can't be shown" text).
//   nit4    — Compare reads the page text only while its tab is still the shown one.
//   nit5    — the connection turning OPEN runs the drift check once for the shown tab (root files only with the root channel).
//   nit7    — EN ed_drift_same, zh-TW ed_drift_notfile + ed_drift_same wording.
package com.lulabs.consolu.fix76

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

private fun fnBody(text: String, sig: String): String {
    val s = text.indexOf(sig); if (s < 0) return ""
    val open = text.indexOf('{', s); if (open < 0) return ""
    var depth = 0; var i = open
    while (i < text.length) {
        val ch = text[i]
        if (ch == '{') depth++ else if (ch == '}' && --depth == 0) return text.substring(s, i + 1)
        i++
    }
    return text.substring(s)
}

/** [a] occurs, then [b] after it. */
private fun order(body: String, a: String, b: String): Boolean {
    val i = body.indexOf(a); if (i < 0) return false
    return body.indexOf(b, i + a.length) > i
}

private fun should1(ea: String) {
    group = "should1"
    val chk = fnBody(ea, "private fun checkServerDrift()")
    val cmp = fnBody(ea, "private fun compareDrift()")
    val rel = fnBody(ea, "private fun reloadDrift()")
    check("found the three drift functions", chk.isNotEmpty() && cmp.isNotEmpty() && rel.isNotEmpty())
    // 1.2.17 (C50-B fix78d): the stat now sits on its own line inside s.io({ … })
    check("check: captures the session before the stat", order(chk, "val s = session", "s.io({") && order(chk, "s.io({", "s.engine.peek(base)"))
    check("check: no stat through the getter", !chk.contains("session.engine") && !chk.contains("session.io("))
    check("Compare: captures the session before the read", order(cmp, "val s = session", "s.io({ s.engine.readNow(base)"))
    check("Compare: the baseline from the captured session", cmp.contains("val base = s.opened"))
    check("Compare: no read through the getter", !cmp.contains("session.engine") && !cmp.contains("session.io("))
    check("Reload: captures the session before the open", order(rel, "val s = session", "s.io({ s.engine.open(path, root) })"))
    check("Reload: no open through the getter", !rel.contains("session.engine") && !rel.contains("session.io("))
}

private fun nit1(ea: String) {
    group = "nit1"
    val close = fnBody(ea, "private fun closeTabNow(t: Tab)")
    check("closeTabNow: forget after the session closes", order(close, "t.session.close()", "driftGate.forget(t.id)"))
    val rb = fnBody(ea, "private fun rebind(newSid: String)")
    check("rebind: forget after the old session closes", order(rb, "session.close()", "driftGate.forget(cur.id)"))
    check("rebind: forget before the tab takes the new session", order(rb, "driftGate.forget(cur.id)", "t.session = EditSession("))
}

private fun nit2(ea: String) {
    group = "nit2"
    val be = fnBody(ea, "private fun beginEdit()")
    check("beginEdit: root reopen clears the drift banner after the upgrade", order(be, "RootUpgrade.KEEP_TEXT ->", "ui.drift = null; ui.driftKept = null"))
    val i = be.indexOf("ui.drift = null; ui.driftKept = null")
    check("beginEdit: … before enterEditing()", i >= 0 && be.indexOf("enterEditing()", i) > i)
}

private fun nit3(ea: String) {
    group = "nit3"
    val cmp = fnBody(ea, "private fun compareDrift()")
    val failLine = "if (r.isFailure) { stage.snack(errText(r.exceptionOrNull())); return@io }"
    check("Compare: a failed read says why", cmp.contains(failLine))
    check("Compare: … before the binary / too-big text", order(cmp, failLine, "R.string.ed_sv_conflict_cant_show"))
}

private fun nit4(ea: String) {
    group = "nit4"
    val cmp = fnBody(ea, "private fun compareDrift()")
    check("Compare: still the shown tab before getText", order(cmp, "if (cur !== active) return@io", "bridge.getText"))
    check("Compare: the page answer re-checks the tab", cmp.contains("inTab(t) { if (!isDestroyed && t === active) SaveFlow.conflictView("))
}

private fun nit5(ea: String) {
    group = "nit5"
    val conn = fnBody(ea, "private fun onTabConn(c: FilesHub.Conn)")
    val guard = "if (hubOpen && t === active && session.isOpened && (!session.opened.viaRoot || c.rootOpen)) checkServerDrift()"
    check("onTabConn: OPEN → drift check for the shown tab", conn.contains(guard))
    check("onTabConn: … after render()", order(conn, "FilesHub.openRoot(c)", guard) && order(conn, "render()\n", guard))
    check("check stays gated (one stat)", fnBody(ea, "private fun checkServerDrift()").contains("driftGate.begin(t.id, SystemClock.uptimeMillis())"))
}

private fun str(res: File, dir: String, key: String): String? {
    val all = File(res, dir).listFiles { f -> f.name.endsWith(".xml") }?.joinToString("\n") { it.readText() } ?: ""
    return Regex("<string name=\"$key\">([^<]*)</string>").find(all)?.groupValues?.get(1)
}

private fun nit7(res: File) {
    group = "nit7"
    check("EN ed_drift_same", str(res, "values", "ed_drift_same") == "Same text as on the server. Only its modified time changed.",
        "got <${str(res, "values", "ed_drift_same")}>")
    check("zh-TW ed_drift_notfile", str(res, "values-zh-rTW", "ed_drift_notfile") == "伺服器上的這個路徑已不是一般檔案。你的文字還在。",
        "got <${str(res, "values-zh-rTW", "ed_drift_notfile")}>")
    check("zh-TW ed_drift_same", str(res, "values-zh-rTW", "ed_drift_same") == "與伺服器上的內容相同，只是修改時間變了。",
        "got <${str(res, "values-zh-rTW", "ed_drift_same")}>")
    for (k in listOf("ed_drift_same", "ed_drift_notfile")) for (d in listOf("values", "values-zh-rTW"))
        check("$d/$k: no format args", str(res, d, k)?.contains('%') == false)
}

fun main() {
    val src = File(System.getProperty("fix76.src") ?: error("-Dfix76.src"))
    val res = File(System.getProperty("fix76.res") ?: error("-Dfix76.res"))
    val ea = File(src, "com/lulabs/consolu/ui/edit/EditorActivity.kt").let { if (it.isFile) it.readText() else "" }
    group = "file"; check("EditorActivity found", ea.isNotEmpty())
    should1(ea); nit1(ea); nit2(ea); nit3(ea); nit4(ea); nit5(ea); nit7(res)
    for ((g, c) in groups) println("  $g: ${c[0]} pass, ${c[1]} fail")
    for (f in failures) println("FAIL $f")
    println("FIX76 TESTS: ${pass + fail} run, $pass pass, $fail fail")
    if (fail > 0) System.exit(1)
}

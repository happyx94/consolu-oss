// Lu Labs — Consolu 1.2.16, lane fix75 (C49-B): "Changed on the server since you opened it" when the editor comes back.
// Compiled with the test: core/{net,cf,ssh,sftp,edit} (ServerDrift + SaveEngine.peek/readNow) + test/jvm/edit/unit/FakeRemote.kt.
// Code shapes + strings by path (-Dfix75.src / -Dfix75.res; FIX75_SRC / FIX75_RES may point at the vc62 copies).
// Groups:
//   kind    — ServerDrift.kind/stamp/show: size or mtime moved → CHANGED; gone → REMOVED; dir / link → NOT_A_FILE; same → SAME;
//             Keep mine's stamp silences only that server state.
//   gate    — one stat in flight per tab, ≤ 1 per 15 s per tab, tabs independent, forget on close.
//   rules   — eligible (opened + editable + live + nothing in the way), actions per kind, Reload confirms only when dirty.
//   engine  — SaveEngine.peek on the fake server: one lstat, 0 reads, 0 writes; sees size/mtime/removal/replacement;
//             root-opened files go through the root channel; readNow returns the bytes (and null for dirs / too big).
//   shape   — EditorActivity wires it: onStart (after a stop) + showActive call checkServerDrift; the check goes through
//             driftGate + engine.peek only; the drift code never calls save / force; Reload confirms when dirty; the banner
//             sits after the connection banners; a baseline clears it. FAILS on the vc62 sources.
//   strings — the 7 new strings in EN and zh-TW, no format args.
package com.lulabs.consolu.fix75

import com.lulabs.consolu.core.edit.Opened
import com.lulabs.consolu.core.edit.SaveEngine
import com.lulabs.consolu.core.edit.ServerDrift
import com.lulabs.consolu.core.edit.ServerDrift.Kind
import com.lulabs.consolu.core.sftp.EntryType
import com.lulabs.consolu.core.sftp.RemoteEntry
import com.lulabs.consolu.edittest.unit.FakeExec
import com.lulabs.consolu.edittest.unit.FakeFs
import com.lulabs.consolu.edittest.unit.FakeServer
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

private fun e(size: Long, mtime: Long, type: EntryType = EntryType.FILE) =
    RemoteEntry(name = "f", path = "/etc/nginx/f", type = type, size = size, mtimeSec = mtime, mode = 0x81A4, uid = 0, gid = 0)

private fun kindCases() {
    group = "kind"
    val o = e(120, 1_763_000_000)
    eq("same size + mtime → SAME", ServerDrift.kind(o, e(120, 1_763_000_000)), Kind.SAME)
    eq("mtime moved → CHANGED", ServerDrift.kind(o, e(120, 1_763_000_007)), Kind.CHANGED)
    eq("size moved → CHANGED", ServerDrift.kind(o, e(121, 1_763_000_000)), Kind.CHANGED)
    eq("gone → REMOVED", ServerDrift.kind(o, null), Kind.REMOVED)
    eq("now a folder → NOT_A_FILE", ServerDrift.kind(o, e(4096, 1_763_000_000, EntryType.DIRECTORY)), Kind.NOT_A_FILE)
    eq("now a link → NOT_A_FILE", ServerDrift.kind(o, e(12, 1_763_000_000, EntryType.SYMLINK)), Kind.NOT_A_FILE)
    eq("owner/mode only → SAME (Save checks those)", ServerDrift.kind(o, e(120, 1_763_000_000).copy(uid = 33, mode = 0x8180)), Kind.SAME)
    val s1 = ServerDrift.stamp(Kind.CHANGED, e(130, 1_763_000_010))
    val s2 = ServerDrift.stamp(Kind.CHANGED, e(131, 1_763_000_020))
    check("SAME never shows", !ServerDrift.show(ServerDrift.stamp(Kind.SAME, o), null))
    check("CHANGED shows", ServerDrift.show(s1, null))
    check("Keep mine silences that state", !ServerDrift.show(ServerDrift.stamp(Kind.CHANGED, e(130, 1_763_000_010)), s1))
    check("a newer server change shows again", ServerDrift.show(s2, s1))
    check("REMOVED shows; Keep mine silences it", ServerDrift.show(ServerDrift.stamp(Kind.REMOVED, null), null) &&
        !ServerDrift.show(ServerDrift.stamp(Kind.REMOVED, null), ServerDrift.stamp(Kind.REMOVED, null)))
    eq("removed stamp", ServerDrift.stamp(Kind.REMOVED, null), ServerDrift.Stamp(Kind.REMOVED, -1, -1))
}

private fun gateCases() {
    group = "gate"
    val g = ServerDrift.Gate()
    check("first check runs", g.begin(1, 1_000))
    check("second while one is in flight → no", !g.begin(1, 1_001))
    g.end(1)
    check("within 15 s → no", !g.begin(1, 1_000 + ServerDrift.MIN_GAP_MS - 1))
    check("after 15 s → yes", g.begin(1, 1_000 + ServerDrift.MIN_GAP_MS))
    check("another tab is independent", g.begin(2, 1_002))
    g.end(1); g.end(2)
    g.forget(2)
    check("forget: a closed tab's id starts fresh", g.begin(2, 1_003))
    eq("MIN_GAP_MS", ServerDrift.MIN_GAP_MS, 15_000L)
    // a burst of 10 returns inside 15 s = exactly 1 stat
    val g2 = ServerDrift.Gate(); var n = 0
    for (i in 0 until 10) { if (g2.begin(7, 50_000L + i * 1_000)) { n++; g2.end(7) } }
    eq("10 returns in 10 s → 1 stat", n, 1)
}

private fun ruleCases() {
    group = "rules"
    check("eligible: opened editable live idle", ServerDrift.eligible(true, true, true, false))
    check("not when not opened", !ServerDrift.eligible(false, true, true, false))
    check("not when read-only text (binary / lossy)", !ServerDrift.eligible(true, false, true, false))
    check("not offline (the connection banner speaks)", !ServerDrift.eligible(true, true, false, false))
    check("not while a sheet / Review is up", !ServerDrift.eligible(true, true, true, true))
    eq("CHANGED actions", ServerDrift.actions(Kind.CHANGED), listOf(ServerDrift.Action.KEEP, ServerDrift.Action.COMPARE, ServerDrift.Action.RELOAD))
    eq("REMOVED actions", ServerDrift.actions(Kind.REMOVED), listOf(ServerDrift.Action.KEEP))
    eq("NOT_A_FILE actions", ServerDrift.actions(Kind.NOT_A_FILE), listOf(ServerDrift.Action.KEEP))
    eq("SAME actions", ServerDrift.actions(Kind.SAME), emptyList<ServerDrift.Action>())
    check("Reload confirms when dirty", ServerDrift.reloadNeedsConfirm(true))
    check("Reload is direct when clean", !ServerDrift.reloadNeedsConfirm(false))
}

private class Bed {
    val srv = FakeServer()
    val user = FakeFs(srv, 1000, false, "/home/consolu")
    val root = FakeFs(srv, 0, true, "/root")
    val eng = SaveEngine(user, FakeExec(srv), "/home/consolu", "consolu", { 1_763_000_000_000L }, root)
    init {
        srv.dir("/home/consolu", 0x1ED, 1000, 1000); srv.dir("/etc/nginx"); srv.dir("/tmp", 0x3FF)
        srv.rootOnly += listOf("/etc")
    }
}

private fun engineCases() {
    group = "engine"
    val b = Bed()
    b.srv.file("/home/consolu/app.conf", "server { listen 80; }\n".toByteArray())
    val o: Opened = b.eng.open("/home/consolu/app.conf", false)
    val reads0 = b.srv.reads; val writes0 = b.srv.writes.size
    val p0 = b.eng.peek(o)
    check("peek: found", p0 != null)
    eq("peek: unchanged → SAME", ServerDrift.kind(o.entry, p0), Kind.SAME)
    eq("peek: 0 reads", b.srv.reads - reads0, 0)
    eq("peek: 0 writes", b.srv.writes.size - writes0, 0)
    // someone else edits it (same second, longer)
    b.srv.nodes["/home/consolu/app.conf"]!!.bytes = "server { listen 8080; }\n".toByteArray()
    eq("peek: size moved → CHANGED", ServerDrift.kind(o.entry, b.eng.peek(o)), Kind.CHANGED)
    // same length, later second
    b.srv.nodes["/home/consolu/app.conf"]!!.bytes = "server { listen 80; }\n".toByteArray()
    b.srv.nodes["/home/consolu/app.conf"]!!.mtime = b.srv.now + 5
    eq("peek: mtime moved → CHANGED", ServerDrift.kind(o.entry, b.eng.peek(o)), Kind.CHANGED)
    val rn = b.eng.readNow(o)
    check("readNow: bytes are the server's now", rn != null && String(rn.second) == "server { listen 80; }\n")
    check("readNow: same text → same sha (touch only)", rn != null && com.lulabs.consolu.core.edit.TextCodec.sha256(rn.second) == o.sha256)
    eq("readNow: its stat has the new mtime", rn?.first?.mtimeSec, b.srv.now + 5)
    eq("peek+readNow: 0 writes", b.srv.writes.size - writes0, 0)
    b.srv.nodes.remove("/home/consolu/app.conf")
    eq("peek: removed → REMOVED", ServerDrift.kind(o.entry, b.eng.peek(o)), Kind.REMOVED)
    b.srv.dir("/home/consolu/app.conf")
    eq("peek: replaced by a folder → NOT_A_FILE", ServerDrift.kind(o.entry, b.eng.peek(o)), Kind.NOT_A_FILE)
    check("readNow: a folder → null", b.eng.readNow(o) == null)
    // root-opened file: peek goes through the root channel (the user one is made to fail)
    b.srv.file("/etc/nginx/nginx.conf", "events {}\n".toByteArray(), mode = 0x180, uid = 0, gid = 0)
    val ro = b.eng.open("/etc/nginx/nginx.conf", true)
    check("root open", ro.viaRoot)
    b.user.failAll = com.lulabs.consolu.core.sftp.FsError.PERMISSION_DENIED
    val rp = try { b.eng.peek(ro) } catch (t: Throwable) { null }
    check("root-opened: peek uses the root channel", rp != null && ServerDrift.kind(ro.entry, rp) == Kind.SAME)
    b.user.failAll = null
    // a symlink opened: peek follows nothing new — lstat of the real path
    b.srv.file("/home/consolu/real.yml", "a: 1\n".toByteArray()); b.srv.link("/home/consolu/link.yml", "/home/consolu/real.yml")
    val lo = b.eng.open("/home/consolu/link.yml", false)
    eq("link: realPath", lo.realPath, "/home/consolu/real.yml")
    eq("link: peek of the real file → SAME", ServerDrift.kind(lo.entry, b.eng.peek(lo)), Kind.SAME)
    // too big for the editor → readNow null
    b.srv.nodes["/home/consolu/real.yml"]!!.bytes = ByteArray(com.lulabs.consolu.core.edit.TextCodec.EDIT_LIMIT + 1) { 'a'.code.toByte() }
    check("readNow: over the edit limit → null", b.eng.readNow(lo) == null)
}

private fun shapeCases(src: File) {
    group = "shape"
    val ea = File(src, "com/lulabs/consolu/ui/edit/EditorActivity.kt").let { if (it.isFile) it.readText() else "" }
    check("EditorActivity found", ea.isNotEmpty())
    val start = fnBody(ea, "override fun onStart()")
    check("onStart: after a stop → checkServerDrift()", start.contains("if (stoppedOnce) checkServerDrift()"))
    check("onStop marks stoppedOnce", fnBody(ea, "override fun onStop()").contains("stoppedOnce = true"))
    check("showActive → checkServerDrift()", fnBody(ea, "private fun showActive()").contains("checkServerDrift()"))
    val chk = fnBody(ea, "private fun checkServerDrift()")
    check("check: gated (one in flight, 15 s)", chk.contains("driftGate.begin(t.id, SystemClock.uptimeMillis())") && chk.contains("driftGate.end(t.id)"))
    // 1.2.17 (C50-B fix78d): the one read allowed is behind ServerDrift.needsBytes (unknown baseline time after a save)
    val iRead = chk.indexOf("readNow")
    check("check: one lstat (engine.peek); a read only for an unknown baseline", chk.contains("val s = session") && chk.contains("s.engine.peek(base)") && chk.contains("s.io({") &&
        !chk.contains("session.engine.peek(base)") && !chk.contains(".open(") &&
        (iRead < 0 || (chk.lastIndexOf("ServerDrift.needsBytes(base.entry, now)", iRead) in 0 until iRead && chk.indexOf("readNow", iRead + 1) < 0 && !chk.contains("session.engine.readNow"))))
    check("check: eligible first", chk.indexOf("ServerDrift.eligible(") in 0 until chk.indexOf("driftGate.begin("))
    check("check: drops a stale answer (baseline changed meanwhile)", chk.contains("session.opened !== base"))
    val drift = listOf("private fun checkServerDrift()", "private fun showDriftBanner(", "private fun keepMineDrift()",
        "private fun compareDrift()", "private fun reloadDrift()").joinToString("\n") { fnBody(ea, it) }
    check("drift code never saves / forces", !drift.contains(".save(") && !drift.contains("force") && !drift.contains("SaveFlow.review"))
    val reload = fnBody(ea, "private fun reloadDrift()")
    check("Reload: confirm when dirty", reload.contains("if (ServerDrift.reloadNeedsConfirm(ui.dirty))") && reload.contains("CDialog.confirm("))
    check("Reload: through onBaseline", reload.contains("session.onBaseline(o)"))
    check("Compare: the conflict diff", fnBody(ea, "private fun compareDrift()").contains("SaveFlow.conflictView(session, mine, theirs,"))
    check("Keep mine: remembers the state", fnBody(ea, "private fun keepMineDrift()").contains("ui.driftKept = ui.drift; ui.drift = null"))
    val chrome = fnBody(ea, "private fun renderChrome()")
    // 1.2.18 C52-B: the branch order lives in EditorBannerRules.pick (pinned by Fix80Test `banner`); here the screen's
    // mapping keeps the same order (FAILED → DRIFT → DRAFT)
    val iFailed = chrome.indexOf("EditorBannerRules.Pick.FAILED ->"); val iDrift = chrome.indexOf("EditorBannerRules.Pick.DRIFT -> showDriftBanner(ui.drift!!)")
    val iDraft = chrome.indexOf("EditorBannerRules.Pick.DRAFT ->")
    check("banner after the connection banners, before drafts", iFailed in 0 until iDrift && iDrift < iDraft, "failed@$iFailed drift@$iDrift draft@$iDraft")
    check("baseline clears the banner", fnBody(ea, "private fun onTabBaseline(").contains("ui.drift = null; ui.driftKept = null"))
    // C52-B2 (rev-vc65 NIT-1): `bannerAction.text = top` also matched `= topLabel` and a comment; pin the two-button choice itself.
    check("showBanner: Keep mine beside the text (row keeps 2 buttons)", fnBody(ea, "private fun showBanner(").let {
        it.contains("if (two) top?.takeIf { onTop != null }") && it.contains("bannerAction.text = topLabel") })
}

private fun stringCases(res: File) {
    group = "strings"
    val keys = listOf("ed_drift_changed", "ed_drift_removed", "ed_drift_notfile", "ed_drift_keep", "ed_drift_compare", "ed_drift_reload", "ed_drift_same")
    for (dir in listOf("values", "values-zh-rTW")) {
        val all = File(res, dir).listFiles { f -> f.name.endsWith(".xml") }?.joinToString("\n") { it.readText() } ?: ""
        for (k in keys) {
            val m = Regex("<string name=\"$k\">([^<]*)</string>").find(all)
            check("$dir/$k present", m != null)
            if (m != null) check("$dir/$k: no format args", !m.groupValues[1].contains('%'))
        }
    }
}

fun main() {
    val src = File(System.getProperty("fix75.src") ?: error("-Dfix75.src"))
    val res = File(System.getProperty("fix75.res") ?: error("-Dfix75.res"))
    kindCases(); gateCases(); ruleCases(); engineCases(); shapeCases(src); stringCases(res)
    for ((g, c) in groups) println("  $g: ${c[0]} pass, ${c[1]} fail")
    for (f in failures) println("FAIL $f")
    println("FIX75 TESTS: ${pass + fail} run, $pass pass, $fail fail")
    if (fail > 0) System.exit(1)
}

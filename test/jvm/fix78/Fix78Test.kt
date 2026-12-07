// Lu Labs — Consolu 1.2.17 vc64, lane C50-B: fix78 carry-overs. Compiled with core/{net,cf,ssh,sftp,edit} +
// test/jvm/edit/unit/FakeRemote.kt (FIX78_CORE may point at the vc63 copy; the new API is reached by reflection so the
// vc63 core still compiles and its groups fail as counts). Shapes by path (-Dfix78.src; FIX78_SRC = vc63 copy → fail).
// Groups:
//   a      — rev-vc63b NIT-1: Compare's "same text" snack only while its tab is shown (`if (t === active)`).
//   b      — startOpen and beginEdit's root-upgrade reopen capture `val s = session` and run their background work through
//            `s` (never the `session` getter, which follows `cur`). C50-B2 (rev-vc64 SHOULD-1): startOpen also captures the
//            tab's state (`val es = s.state`), and no background work lambda in EditorActivity (startOpen, beginEdit, all
//            `.io({…})` / `Bg.run({…})`) reads a bare `st` / `ui` / `session` / `cur` / `active` / `hostLabel` / `startLine`.
//   c      — the other hideSnack() callers take down only their own snack (fix74 identity form): KeyDetailSheet (×2,
//            "Installing…"), FilesActivity.followLog ("Checking…"), MainActivity.select (the snack up when the switch
//            began); no bare hideSnack() call is left outside Stage.
//   engine — rev-vc63 NIT-6 on the fake server: VERIFY's stat fails after a save → the new baseline does NOT keep the
//            pre-save mtime; it carries the unknown marker (-1).
//   drift  — ServerDrift.needsBytes / settle (reflection): unknown baseline + same bytes → SAME (silent re-baseline); unknown
//            + other bytes → CHANGED; a known baseline never needs bytes; gone / not a file unchanged. C50-B2 (rev-vc64 NIT-1):
//            unknown + a different size → no read, CHANGED.
//   dshape — EditorActivity.checkServerDrift reads bytes only behind needsBytes, settles through ServerDrift.settle and
//            re-baselines on the stat the bytes came with; SaveEngine marks the fallback entry unknown.
//   pin    — 1.2.18 C52-B (rev-vc64b NIT-2): bareGetters' self-test — writes to cur/active/st (also `+=`) and qualified
//            uses (`this.st`, `this@EditorActivity.session`) are caught; locals, lambda params and named args are not.
//   e      — a deleted host's Files settings go when its Undo window ends (HostUndo.finalize → FilesHub.forgetPrefs, after
//            the restored-meanwhile return); not on delete / hand-off (Undo keeps them); one per-host key helper.
package com.lulabs.consolu.fix78

import com.lulabs.consolu.core.edit.Opened
import com.lulabs.consolu.core.edit.SaveEngine
import com.lulabs.consolu.core.edit.SaveOptions
import com.lulabs.consolu.core.edit.SaveResult
import com.lulabs.consolu.core.edit.ServerDrift
import com.lulabs.consolu.core.edit.ServerDrift.Kind
import com.lulabs.consolu.core.sftp.EntryType
import com.lulabs.consolu.core.sftp.FsError
import com.lulabs.consolu.core.sftp.FsException
import com.lulabs.consolu.core.sftp.RemoteEntry
import com.lulabs.consolu.core.sftp.RemoteFs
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

private fun order(body: String, a: String, b: String): Boolean {
    val i = body.indexOf(a); if (i < 0) return false
    return body.indexOf(b, i + a.length) > i
}

private fun read(src: File, rel: String): String = File(src, rel).let { if (it.isFile) it.readText() else "" }

private fun a(ea: String) {
    group = "a"
    val cmp = fnBody(ea, "private fun compareDrift()")
    check("Compare: same-text snack only for the shown tab", cmp.contains("if (t === active) stage.snack(getString(R.string.ed_drift_same))"))
    check("Compare: no unguarded same-text snack", Regex("(?m)^\\s*stage\\.snack\\(getString\\(R\\.string\\.ed_drift_same\\)\\)").find(cmp) == null)
}

private fun b(ea: String) {
    group = "b"
    val so = fnBody(ea, "private fun startOpen()")
    check("startOpen found", so.isNotEmpty())
    check("startOpen: captures the session before the open", order(so, "val s = session", "s.io({"))
    check("startOpen: the engine from the captured session", order(so, "s.io({", "val e = s.engine"))
    check("startOpen: no work through the getter", !so.contains("session.engine") && !so.contains("session.io("))
    // C50-B2 (rev-vc64 SHOULD-1): the tab's state is captured with the session; the work never reads the `st` getter
    check("startOpen: captures the tab's state on the main thread", order(so, "val s = session", "val es = s.state") && order(so, "val es = s.state", "s.io({"))
    check("startOpen: home lands in the captured state", work(so, "s.io({").contains("if (es.home == null) es.home = "))
    val soHits = bareGetters(work(so, "s.io({"))
    check("startOpen: background work has no bare st./ui./session/cur read", work(so, "s.io({").isNotEmpty() && soHits.isEmpty(), soHits.joinToString())
    val be = fnBody(ea, "private fun beginEdit()")
    check("beginEdit: root reopen captures the session", order(be, "val s = session", "s.io({ s.engine.open(path, true) })"))
    check("beginEdit: the path from the captured session", order(be, "val s = session", "val path = s.path"))
    check("beginEdit: no reopen through the getter", !be.contains("session.engine") && !be.contains("session.io("))
    val beHits = bareGetters(work(be, "s.io({"))
    check("beginEdit: background work has no bare st./ui./session/cur read", work(be, "s.io({").isNotEmpty() && beHits.isEmpty(), beHits.joinToString())
    // every background work lambda on this screen (.io({ … }) / Bg.run({ … })) — the getters follow `cur`
    val all = Regex("""(\b\w+\.io|\bBg\.run)\(\s*\{""").findAll(ea).map { m ->
        val line = ea.substring(0, m.range.first).count { it == '\n' } + 1
        "$line" to bareGetters(lambdaAt(ea, m.range.last))
    }.toList()
    check("EditorActivity: background work lambdas found (≥ 6)", all.size >= 6, "found ${all.size}")
    val bad = all.filter { it.second.isNotEmpty() }
    check("EditorActivity: no background work lambda reads a cur-following getter", bad.isEmpty(), bad.joinToString { ":${it.first} ${it.second}" })
}

/** The `{ … }` lambda whose `{` is at [open]. */
private fun lambdaAt(text: String, open: Int): String {
    var depth = 0; var i = open
    while (i < text.length) {
        val ch = text[i]
        if (ch == '{') depth++ else if (ch == '}' && --depth == 0) return text.substring(open, i + 1)
        i++
    }
    return text.substring(open)
}

/** The work lambda of the first [call] (e.g. "s.io({") in [body]; "" when absent. */
private fun work(body: String, call: String): String { val i = body.indexOf(call); return if (i < 0) "" else lambdaAt(body, i + call.length - 1) }

/**
 * Uses of the screen's `cur`-following getters inside a background lambda (comments and string literals stripped).
 * 1.2.18 C52-B (rev-vc64b NIT-2): writes count too (`cur = …`, `active = …`, `st = …`, compound `+=`), and so do
 * qualified uses (`this.st`, `this@EditorActivity.session`). Only a name the lambda itself declares (`val st = …`,
 * `var ui = …`, a lambda parameter `st ->`) is a local and skipped; named arguments (`f(st = x)`) are not getter uses.
 * C52-B2 (rev-vc65 NIT-1): a declaration hides only what is in its scope — a `val|var` from the declaration to the end of
 * the block it sits in, a lambda parameter inside its own `{ … -> … }` — so a use BEFORE the declaration, or outside the
 * nested lambda that declares the name, is still caught.
 */
private val GETTERS = "session|st|ui|hostLabel|startLine|cur|active"
private val GETTER_SET = GETTERS.split('|').toSet()

/** C52-B2: index of the `}` that closes the block [from] sits in (text.length when unbalanced). */
private fun blockEnd(text: String, from: Int): Int {
    var depth = 0; var i = from
    while (i < text.length) {
        val ch = text[i]
        if (ch == '{') depth++ else if (ch == '}') { if (depth == 0) return i; depth-- }
        i++
    }
    return text.length
}

/** C52-B2: for each getter name the code declares, the ranges where that declaration hides it. */
internal fun localScopes(clean: String): Map<String, List<IntRange>> {
    val out = HashMap<String, MutableList<IntRange>>()
    for (d in Regex("""\b(?:val|var)\s+($GETTERS)\b""").findAll(clean))
        out.getOrPut(d.groupValues[1]) { ArrayList() }.add(d.range.first..blockEnd(clean, d.range.last + 1))
    val paramList = Regex("""^\s*\w+(?:\s*:\s*[\w.<>?]+)?(?:\s*,\s*\w+(?:\s*:\s*[\w.<>?]+)?)*\s*$""")
    for (a in Regex("->").findAll(clean)) {
        val ob = clean.lastIndexOf('{', a.range.first); if (ob < 0) continue
        val params = clean.substring(ob + 1, a.range.first)
        if (!paramList.matches(params)) continue
        val end = blockEnd(clean, ob + 1)
        for (p in params.split(',')) {
            val n = p.substringBefore(':').trim()
            if (n in GETTER_SET) out.getOrPut(n) { ArrayList() }.add(ob..end)
        }
    }
    return out
}

internal fun bareGetters(code: String): List<String> {
    val clean = code.lines().joinToString("\n") { l -> l.replace(Regex(""""(?:\\.|[^"\\])*""""), "\"\"").let { s -> s.indexOf("//").let { k -> if (k < 0) s else s.substring(0, k) } } }
    val scopes = localScopes(clean)
    val out = LinkedHashSet<String>()
    // qualified: always the activity's getter, even when a local of that name exists
    Regex("""\bthis(?:@\w+)?\s*\.\s*($GETTERS)\b""").findAll(clean).forEach { out += "this." + it.groupValues[1] }
    for (m in Regex("""(?<![\w.$])($GETTERS)\b""").findAll(clean)) {
        val name = m.groupValues[1]
        if (scopes[name]?.any { m.range.first in it } == true) continue             // a local in scope here
        val before = clean.substring(0, m.range.first)
        if (Regex("""\b(?:val|var)\s+$""").containsMatchIn(before)) continue           // the declaration itself
        val after = clean.substring(m.range.last + 1)
        if (Regex("""^\s*->""").containsMatchIn(after)) continue                         // a lambda parameter
        if (Regex("""^\s*=[^=]""").containsMatchIn(after) && Regex("""[(,]\s*$""").containsMatchIn(before)) continue // named argument
        out += if (Regex("""^\s*(?:[-+*/%]?=)(?!=)""").containsMatchIn(after)) "$name=" else name
    }
    return out.toList()
}

/** 1.2.18 C52-B: the pin's own self-test: each injected violation is caught; legit local code is not flagged. */
private fun pinSelfTest() {
    group = "pin"
    check("write `cur = …` caught", bareGetters("{ cur = tabs[0] }") == listOf("cur="))
    check("write `active = …` caught", bareGetters("{ active = t }") == listOf("active="))
    check("compound `st += …` caught", "st=" in bareGetters("{ st += 1 }"))
    check("qualified `this.st` caught", "this.st" in bareGetters("{ val x = this.st.conn }"))
    check("qualified `this@EditorActivity.session` caught", "this.session" in bareGetters("{ this@EditorActivity.session.io({}) }"))
    check("qualified read caught even beside a local of that name", "this.st" in bareGetters("{ val st = 1; this.st.home = null }"))
    check("bare read `ui.dirty` caught", bareGetters("{ if (ui.dirty) x() }") == listOf("ui"))
    check("`==` comparison is a read", bareGetters("{ if (cur == t) x() }") == listOf("cur"))
    check("captured local `val s = …` not flagged", bareGetters("{ val es = s.state; es.home = h }").isEmpty())
    check("a local named like a getter is skipped", bareGetters("{ val st = s.state; st.home = h }").isEmpty())
    check("a lambda parameter is skipped", bareGetters("{ list.forEach { st -> st.close() } }").isEmpty())
    check("a named argument is skipped", bareGetters("{ f(st = x, ui = y) }").isEmpty())
    check("qualified other.st not flagged", bareGetters("{ t.st.conn; tab.ui.dirty }").isEmpty())
    check("comments and strings stripped", bareGetters("{ log(\"cur = 1\") // st = 2\n }").isEmpty())
    // C52-B2 (rev-vc65 NIT-1): scope-aware locals.
    check("B2: a nested lambda's parameter does not hide an outer use", bareGetters("{ ui.dirty; list.forEach { ui -> } }") == listOf("ui"),
        bareGetters("{ ui.dirty; list.forEach { ui -> } }").toString())
    check("B2: … nor a use after the nested lambda", bareGetters("{ list.forEach { ui -> ui.x() }; ui.dirty }") == listOf("ui"))
    check("B2: a use BEFORE `val st = …` is caught", bareGetters("{ st.conn; val st = s.state; st.home = h }") == listOf("st"),
        bareGetters("{ st.conn; val st = s.state; st.home = h }").toString())
    check("B2: a `val` inside an inner block does not hide a later outer use", bareGetters("{ run { val ui = 1; ui + 1 }; ui.dirty }") == listOf("ui"),
        bareGetters("{ run { val ui = 1; ui + 1 }; ui.dirty }").toString())
    check("B2: a nested lambda's parameter hides uses inside it", bareGetters("{ list.forEach { st -> st.close(); st.x = 1 } }").isEmpty())
    check("B2: a two-parameter lambda hides both", bareGetters("{ m.forEach { cur, ui -> cur.x(ui) } }").isEmpty())
    check("B2: a typed lambda parameter hides", bareGetters("{ l.map { st: State -> st.home } }").isEmpty())
    check("B2: a later `val` in the same block hides later uses only", bareGetters("{ val ui = mk(); ui.a(); run { ui.b() } }").isEmpty())
    check("B2: localScopes ranges: decl → block end", localScopes("{ x(); val st = 1; st }")["st"]?.single()?.let { it.first == 7 && it.last == 22 } == true,
        localScopes("{ x(); val st = 1; st }").toString())
}

private fun c(src: File) {
    group = "c"
    val kd = read(src, "com/lulabs/consolu/ui/vault/KeyDetailSheet.kt")
    val inst = fnBody(kd, "private fun install(")
    check("KeyDetailSheet: keeps its Installing snack", order(inst, "R.string.cl_key_installing", "val installing = act.stage.currentSnack"))
    check("KeyDetailSheet: both answers hide only it", Regex(Regex.escape("act.stage.hideSnack(installing)")).findAll(inst).count() == 2)
    val fa = read(src, "com/lulabs/consolu/ui/files/FilesActivity.kt")
    val fl = fnBody(fa, "internal fun followLog(")
    check("FilesActivity.followLog: keeps its Checking snack", order(fl, "R.string.p5f_follow_checking", "val checking = stage.currentSnack"))
    check("FilesActivity.followLog: the answer hides only it", fl.contains("stage.hideSnack(checking)"))
    val ma = read(src, "com/lulabs/consolu/ui/MainActivity.kt")
    val sel = fnBody(ma, "private fun select(i: Int)")
    check("MainActivity.select: the snack up when the switch began", order(sel, "val before = stage.currentSnack", "t.onShown()"))
    check("MainActivity.select: hides only that one", order(sel, "t.onShown()", "stage.hideSnack(before)"))
    val bare = src.walkTopDown().filter { it.isFile && it.name.endsWith(".kt") && it.name != "Stage.kt" }
        .flatMap { f -> f.readLines().mapIndexedNotNull { i, l -> if (l.contains("hideSnack()") && !l.trimStart().startsWith("//")) "${f.name}:${i + 1}" else null } }.toList()
    check("no bare hideSnack() call outside Stage", bare.isEmpty(), bare.joinToString())
}

/** The user's file system with stat(path) of one path failing on demand (VERIFY's re-stat). */
private class StatFail(val d: RemoteFs) : RemoteFs by d {
    var failFor: String? = null
    override fun stat(path: String): RemoteEntry {
        if (path == failFor) throw FsException(FsError.PERMISSION_DENIED, path, "injected stat failure")
        return d.stat(path)
    }
}

private fun engine() {
    group = "engine"
    val srv = FakeServer()
    val user = StatFail(FakeFs(srv, 1000, false, "/home/consolu"))
    val root = FakeFs(srv, 0, true, "/root")
    val eng = SaveEngine(user, FakeExec(srv), "/home/consolu", "consolu", { 1_763_000_000_000L }, root)
    srv.dir("/home/consolu", 0x1ED, 1000, 1000); srv.dir("/tmp", 0x3FF)
    srv.file("/home/consolu/app.yml", "a: 1\n".toByteArray())
    val o: Opened = eng.open("/home/consolu/app.yml", false)
    val old = o.entry.mtimeSec
    srv.now = old + 60 // the save lands a minute later
    user.failFor = o.realPath
    val r = eng.save(o, "a: 2\n", SaveOptions(backup = false))
    check("save went through", r is SaveResult.Saved, "got ${r.javaClass.simpleName}")
    val s = r as? SaveResult.Saved ?: return
    val v = s.steps.firstOrNull { it.id == com.lulabs.consolu.core.edit.StepId.VERIFY }
    check("VERIFY step failed (stat injected)", v?.status == com.lulabs.consolu.core.edit.StepStatus.FAILED, "got ${v?.status}")
    check("the new baseline does not keep the pre-save mtime", s.reopened.entry.mtimeSec != old, "mtime ${s.reopened.entry.mtimeSec}, old $old")
    check("the new baseline's time is the unknown marker (-1)", s.reopened.entry.mtimeSec == -1L, "got ${s.reopened.entry.mtimeSec}")
    check("size is the written size", s.reopened.entry.size == "a: 2\n".length.toLong())
    // the server copy really is the saved text: the engine's bytes match the new baseline sha (what settle needs)
    user.failFor = null
    val now = eng.readNow(s.reopened)
    check("readNow after the save: bytes = the baseline", now != null && com.lulabs.consolu.core.edit.TextCodec.sha256(now.second) == s.reopened.sha256)
    group = "drift"
    val inst = ServerDrift
    val needs = try { inst.javaClass.getMethod("needsBytes", RemoteEntry::class.java, RemoteEntry::class.java) } catch (_: NoSuchMethodException) { null }
    val settle = try { inst.javaClass.getMethod("settle", RemoteEntry::class.java, RemoteEntry::class.java, java.lang.Boolean.TYPE) } catch (_: NoSuchMethodException) { null }
    check("ServerDrift.needsBytes exists", needs != null)
    check("ServerDrift.settle exists", settle != null)
    if (needs == null || settle == null || now == null) return
    val base = s.reopened.entry; val live = now.first
    check("unknown baseline + a file now → needs bytes", needs.invoke(inst, base, live) == true)
    check("unknown baseline + same bytes → SAME (no false Changed)", settle.invoke(inst, base, live, true) == Kind.SAME)
    check("unknown baseline + other bytes → CHANGED", settle.invoke(inst, base, live, false) == Kind.CHANGED)
    check("unknown baseline + gone → REMOVED, no read", settle.invoke(inst, base, null, true) == Kind.REMOVED && needs.invoke(inst, base, null) == false)
    val dir = live.copy(type = EntryType.DIRECTORY)
    check("unknown baseline + a folder → NOT_A_FILE, no read", settle.invoke(inst, base, dir, true) == Kind.NOT_A_FILE && needs.invoke(inst, base, dir) == false)
    // C50-B2 (rev-vc64 NIT-1): a different size can't hash the same — no read (e.g. each return after Keep mine), CHANGED
    val grown = live.copy(size = live.size + 1)
    check("unknown baseline + a different size → no read", needs.invoke(inst, base, grown) == false)
    check("unknown baseline + a different size → CHANGED", settle.invoke(inst, base, grown, false) == Kind.CHANGED && settle.invoke(inst, base, grown, true) == Kind.CHANGED)
    check("unknown baseline + the same size → still needs bytes", needs.invoke(inst, base, live.copy(mtimeSec = live.mtimeSec + 5)) == true)
    val known = o.entry
    check("known baseline never needs bytes", needs.invoke(inst, known, live) == false)
    check("known baseline: settle = kind (mtime moved → CHANGED even with sameBytes)", settle.invoke(inst, known, live, true) == ServerDrift.kind(known, live))
    check("known baseline unchanged → SAME", settle.invoke(inst, known, known, false) == Kind.SAME)
}

private fun dshape(ea: String, se: String) {
    group = "dshape"
    val chk = fnBody(ea, "private fun checkServerDrift()")
    val iRead = chk.indexOf("s.engine.readNow(base)")
    check("check: bytes read only behind needsBytes", iRead > 0 && chk.lastIndexOf("ServerDrift.needsBytes(base.entry, now)", iRead) in 0 until iRead)
    check("check: same = sha of the bytes vs the baseline", chk.contains("TextCodec.sha256(read.second) == base.sha256"))
    check("check: settles through ServerDrift.settle", chk.contains("ServerDrift.settle(base.entry, now, same)"))
    check("check: re-baselines on the stat the bytes came with", chk.contains("session.opened = Opened(base.path, base.realPath, now, base.bytes, base.sha256"))
    check("SaveEngine: the VERIFY fallback is marked unknown", se.contains("mtimeSec = ServerDrift.UNKNOWN_MTIME)"))
}

private fun e(src: File) {
    group = "e"
    val hu = read(src, "com/lulabs/consolu/ui/hosts/HostUndo.kt")
    val fin = fnBody(hu, "private fun finalize(id: String)")
    check("finalize: forgets the host's Files settings", fin.contains("FilesHub.forgetPrefs(act, h.id)"))
    check("finalize: … only after the restored-meanwhile return", order(fin, "hosts.get(h.id) != null", "FilesHub.forgetPrefs(act, h.id)"))
    check("delete / hand-off keep them (Undo)", !fnBody(hu, "fun delete(act: BaseActivity, h: Host)").contains("forgetPrefs") && !fnBody(hu, "fun handOff(").contains("forgetPrefs"))
    val fh = read(src, "com/lulabs/consolu/ui/files/FilesHub.kt")
    val fp = fnBody(fh, "fun forgetPrefs(ctx: Context, hostId: String)")
    check("FilesHub.forgetPrefs removes the per-host key", fp.contains(".edit().remove(prefsKey(hostId)).apply()"))
    check("one key helper, same key as before", fh.contains("internal fun prefsKey(hostId: String): String = \"host.\$hostId\""))
    check("prefs + savePrefs use the helper", fnBody(fh, "fun prefs(ctx: Context, hostId: String)").contains("prefsKey(hostId)") || fh.contains("getString(prefsKey(hostId), null)"))
    check("savePrefs uses the helper", fh.contains("putString(prefsKey(hostId), p.encode())"))
}

fun main() {
    val src = File(System.getProperty("fix78.src") ?: "app/src/main/java")
    val ea = read(src, "com/lulabs/consolu/ui/edit/EditorActivity.kt")
    val se = read(src, "com/lulabs/consolu/core/edit/SaveEngine.kt")
    group = "setup"; check("EditorActivity + SaveEngine found", ea.isNotEmpty() && se.isNotEmpty())
    a(ea); b(ea); c(src); pinSelfTest()
    try { engine() } catch (t: Throwable) { group = "engine"; check("engine ran", false, t.toString()) }
    dshape(ea, se); e(src)
    for ((g, c) in groups) println("  $g: ${c[0]} pass, ${c[1]} fail")
    for (f in failures) println("FAIL $f")
    println("FIX78 TEST: $pass pass, $fail fail")
    if (fail > 0) System.exit(1)
}

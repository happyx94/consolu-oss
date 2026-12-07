// Lu Labs — Consolu 1.2.23 vc70, lane C57-B: fix86 `rules` + `shape`.
//   Compiled against the pure files the script passes (tree, or the vc69 copies for the CONTROL). Every 1.2.23 API is
//   reached by REFLECTION, so the CONTROL compiles and its misses are counted fails, not compile errors.
//   probe   : FilesOpenGen.probeAnswer (scope b: a timeout / signal is no answer) + rootRow 4-arg NO_ANSWER
//   guard   : FilesOpenGen.rootTap / ROOT_ENTER_GUARD_MS (rev-vc69 NIT-1: a CHECKING tap only re-shows the banner)
//   timing  : rootAnswerApplies / pendingOnOpen / execFailedOpen 5-arg (rev-vc69 NIT-2 i, ii, iii)
//   queued  : lostLine / ROOT_QUEUED_SNACK_MS (scope a: the queued snack + the banner line)
//   trim    : TrimRules.isDiff / offer 6-arg / CONT_LANGS = trim.js CONT_LANGS (rev-vc69 NIT-3)
//   lines   : EditLines.linesShown / deleteOffer / deleteUndo (scope c + scope i)
//   strings : fx86 EN = zh-TW, wording, fx85 continuation wording softened, no leaks (NIT-4 needle list)
//   shape   : the app code uses them (FilesActivity, FilesHub, EditorActivity, EditorBridge) — shape-only wiring (NIT-4)
//   edsudo  : 1.2.23 C57-B2 — EditLines.sudoCheck + FilesOpenGen.probeSettles (rev-vc70 SHOULD-1 + NIT-1), fx86b strings,
//             the zh banner comma, EditorActivity / FilesHub / dellines.js wiring (NIT-3). CONTROL = 616a75d9's source.
package com.lulabs.consolu.fix86

import java.io.File

private var pass = 0
private var fail = 0
private val groups = LinkedHashMap<String, IntArray>()
private fun check(g: String, name: String, ok: Boolean, detail: String = "") {
    val a = groups.getOrPut(g) { IntArray(2) }
    if (ok) { pass++; a[0]++ } else { fail++; a[1]++; println("FAIL [$g] $name${if (detail.isNotEmpty()) " — $detail" else ""}") }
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

private val gen = obj("com.lulabs.consolu.ui.files.FilesOpenGen")
private val trim = obj("com.lulabs.consolu.ui.edit.TrimRules")
private val lines = obj("com.lulabs.consolu.ui.edit.EditLines")

private fun call(o: Pair<Class<*>, Any?>?, name: String, vararg args: Any?): Any? {
    if (o == null) return null
    val m = o.first.methods.firstOrNull { it.name == name && it.parameterTypes.size == args.size } ?: return null
    return try { m.invoke(o.second, *args) } catch (_: Throwable) { null }
}
private fun constLong(o: Pair<Class<*>, Any?>?, name: String): Long? = try { o?.first?.getField(name)?.get(null) as Long? } catch (_: Throwable) {
    try { o?.first?.getDeclaredField(name)?.let { it.isAccessible = true; it.get(o.second) as Long? } } catch (_: Throwable) { null }
}
private fun getter(o: Pair<Class<*>, Any?>?, prop: String): Any? = call(o, "get" + prop.replaceFirstChar { it.uppercase() })
private fun name(v: Any?): String? = (v as? Enum<*>)?.name
private fun enumOf(o: Pair<Class<*>, Any?>?, cls: String, n: String): Any? = try {
    Class.forName(cls).enumConstants?.firstOrNull { (it as Enum<*>).name == n }
} catch (_: Throwable) { null }

fun main() {
    val src = File(System.getProperty("fix86.src") ?: error("-Dfix86.src"))
    val res = File(System.getProperty("fix86.res") ?: error("-Dfix86.res"))
    val web = File(System.getProperty("fix86.web") ?: error("-Dfix86.web"))

    // ------------------------------------------------------------------ probe (scope b)
    var g = "probe"
    for (exit in listOf<Int?>(0, 1, 127, null)) for (to in listOf(true, false)) for (yes in listOf(true, false)) {
        val want: Boolean? = if (to || exit == null) null else yes
        val got = call(gen, "probeAnswer", exit, to, yes)
        val has = gen?.first?.methods?.any { it.name == "probeAnswer" } == true
        check(g, "probeAnswer(exit=$exit, timedOut=$to, yes=$yes) = $want", has && got == want, "has=$has got=$got")
    }
    val rowNames = obj("com.lulabs.consolu.ui.files.FilesOpenGen\$RootRow")?.first?.enumConstants?.map { (it as Enum<*>).name }.orEmpty()
    check(g, "RootRow has NO_ANSWER", "NO_ANSWER" in rowNames, "$rowNames")
    for (open in listOf(true, false)) for (probe in listOf<Boolean?>(null, true, false)) for (pending in listOf(true, false)) for (na in listOf(true, false)) {
        val three = name(call(gen, "rootRow", open, probe, pending))
        val want = if (three == "CHECKING" && na) "NO_ANSWER" else three
        val got = name(call(gen, "rootRow", open, probe, pending, na))
        check(g, "rootRow(open=$open, probe=$probe, pending=$pending, noAnswer=$na) = $want", got != null && got == want, "$got (3-arg $three)")
    }
    val naRow = enumOf(gen, "com.lulabs.consolu.ui.files.FilesOpenGen\$RootRow", "NO_ANSWER")
    check(g, "NO_ANSWER row is enabled (a tap asks again)", naRow != null && call(gen, "rootRowEnabled", naRow) == true)

    // ------------------------------------------------------------------ guard (rev-vc69 NIT-1)
    g = "guard"
    val gms = constLong(gen, "ROOT_ENTER_GUARD_MS")
    check(g, "ROOT_ENTER_GUARD_MS = 30 000", gms == 30_000L, "$gms")
    val t0 = 9_000_000L
    for ((at, now, want) in listOf(Triple(-1L, t0, "ENTER"), Triple(t0, t0, "SHOW_CHECKING"), Triple(t0, t0 + 14_000, "SHOW_CHECKING"),
        Triple(t0, t0 + 29_999, "SHOW_CHECKING"), Triple(t0, t0 + 30_000, "ENTER"), Triple(t0, t0 - 1, "ENTER")))
        check(g, "rootTap(enteringAt=${if (at < 0) "none" else "t0"}, now=t0${if (now >= t0) "+" else ""}${now - t0}) = $want", name(call(gen, "rootTap", at, now)) == want, "${name(call(gen, "rootTap", at, now))}")

    // ------------------------------------------------------------------ timing (rev-vc69 NIT-2)
    g = "timing"
    for (st in listOf(true, false)) for (de in listOf(true, false)) for (same in listOf(true, false))
        check(g, "rootAnswerApplies(stopped=$st, destroyed=$de, sameConn=$same) = ${!st && !de && same}", call(gen, "rootAnswerApplies", st, de, same) == (!st && !de && same))
    for ((args, want) in listOf(listOf<Any>(false, false, t0, t0) to "NONE", listOf<Any>(true, true, t0, t0) to "NONE", listOf<Any>(true, false, t0, t0 + 10_000) to "APPLY",
        listOf<Any>(true, false, t0, t0 + 44_999) to "APPLY", listOf<Any>(true, false, t0, t0 + 45_000) to "EXPIRED", listOf<Any>(true, false, t0, t0 + 3_600_000) to "EXPIRED"))
        check(g, "pendingOnOpen($args) = $want", name(call(gen, "pendingOnOpen", *args.toTypedArray())) == want, "${name(call(gen, "pendingOnOpen", *args.toTypedArray()))}")
    for (ok in listOf(true, false)) for (pn in listOf<Boolean?>(null, false)) for (open in listOf(true, false)) for (stale in listOf(true, false)) for (conn in listOf(true, false)) {
        val want = !ok && pn == null && open && !stale && conn
        check(g, "execFailedOpen(ok=$ok, probe=$pn, open=$open, stale=$stale, connected=$conn) = $want", call(gen, "execFailedOpen", ok, pn, open, stale, conn) == want)
    }
    check(g, "NIT-2 iii: a failure while the session isn't CONNECTED keeps the request (not root-failed)", call(gen, "execFailedOpen", false, null, true, false, false) == false)

    // ------------------------------------------------------------------ queued (scope a)
    g = "queued"
    check(g, "lostLine(pending=true) = ROOT_QUEUED", name(call(gen, "lostLine", true)) == "ROOT_QUEUED")
    check(g, "lostLine(pending=false) = PLAIN", name(call(gen, "lostLine", false)) == "PLAIN")
    val qms = constLong(gen, "ROOT_QUEUED_SNACK_MS")
    check(g, "ROOT_QUEUED_SNACK_MS = 8000 (fix41's 8 s, not the 3.2 s default)", qms == 8000L, "$qms")

    // ------------------------------------------------------------------ trim (rev-vc69 NIT-3)
    g = "trim"
    for ((p, want) in listOf("/srv/a.diff" to true, "/srv/fix.PATCH" to true, "x.rej" to true, "pkg.debdiff" to true, "/etc/nginx/nginx.conf" to false,
        "/srv/patch" to false, "/srv/diff.d/x.conf" to false, ".diff" to true, null to false, "/a/b.patch.orig" to false))
        check(g, "isDiff($p) = $want", call(trim, "isDiff", p) == want, "${call(trim, "isDiff", p)}")
    for ((p, want) in listOf("/etc/nginx/sites-available/app.conf" to true, "/srv/x.patch" to false, "/srv/x.diff" to false, null to true))
        check(g, "offer(opened, editable, editing, text, nginx, $p) = $want", call(trim, "offer", true, true, true, true, "nginx", p) == want, "${call(trim, "offer", true, true, true, true, "nginx", p)}")
    check(g, "offer 6-arg still refuses markdown", call(trim, "offer", true, true, true, true, "markdown", "/a/README.md") == false)
    @Suppress("UNCHECKED_CAST")
    val kc = (getter(trim, "CONT_LANGS") as? List<String>)
    val js = File(web, "trim.js").let { if (it.isFile) it.readText() else "" }
    val jsList = Regex("""export const CONT_LANGS = \[([^\]]*)\]""").find(js)?.groupValues?.get(1)?.split(",")?.map { it.trim().trim('"') }
    check(g, "TrimRules.CONT_LANGS = trim.js CONT_LANGS (${kc})", kc != null && jsList != null && kc == jsList, "kotlin=$kc js=$jsList")
    check(g, "CONT_LANGS has shell + dockerfile, not yaml / nginx / json", kc?.containsAll(listOf("shell", "dockerfile")) == true && kc.none { it in setOf("yaml", "nginx", "json") }, "$kc")

    // ------------------------------------------------------------------ lines (scope c + scope i)
    g = "lines"
    for ((a, want) in listOf(Pair(2, 3) to 3, Pair(2, 2) to 0, Pair(1, 1) to 0, Pair(0, 0) to 0, Pair(1, 4) to 4, Pair(3, 2) to 0, Pair(0, 5) to 0))
        check(g, "linesShown(changes=${a.first}, changedLines=${a.second}) = $want", call(lines, "linesShown", a.first, a.second) == want, "${call(lines, "linesShown", a.first, a.second)}")
    check(g, "test-phone fixture: Trim of lines 2, 3, 5 → Review \"2 changes (3 lines)\"", call(lines, "linesShown", 2, 3) == 3)
    for (o in listOf(true, false)) for (e in listOf(true, false)) for (ed in listOf(true, false)) for (t in listOf(true, false))
        check(g, "deleteOffer(opened=$o, editable=$e, editing=$ed, text=$t) = ${o && e && ed && t}", call(lines, "deleteOffer", o, e, ed, t) == (o && e && ed && t))
    for ((n, want) in listOf(0 to false, 1 to true, 12 to true, -1 to false)) check(g, "deleteUndo($n) = $want", call(lines, "deleteUndo", n) == want)

    // ------------------------------------------------------------------ strings
    g = "strings"
    fun strs(rel: String): Map<String, String> {
        val f = File(res, rel); if (!f.isFile) return emptyMap()
        val t = f.readText()
        val m = LinkedHashMap<String, String>()
        Regex("""<string name="([a-z0-9_]+)">(.*?)</string>""").findAll(t).forEach { m[it.groupValues[1]] = it.groupValues[2] }
        Regex("""<plurals name="([a-z0-9_]+)">(.*?)</plurals>""", RegexOption.DOT_MATCHES_ALL).findAll(t).forEach { m["plurals:" + it.groupValues[1]] = it.groupValues[2] }
        return m
    }
    val en = strs("values/fx86_strings.xml"); val zh = strs("values-zh-rTW/fx86_strings.xml")
    check(g, "fx86: same keys EN = zh-TW (4 strings + 2 plurals)", en.keys == zh.keys && en.size == 6, "${en.keys} / ${zh.keys}")
    check(g, "banner line: reconnecting + opens as root, host as %1\$s (EN / zh)",
        en["fl_lost_title_root"]?.let { it.contains("%1\$s") && it.contains("root") } == true && zh["fl_lost_title_root"]?.let { it.contains("%1\$s") && it.contains("root") && it.contains("重新連線") } == true,
        "${en["fl_lost_title_root"]} / ${zh["fl_lost_title_root"]}")
    check(g, "no-answer note: didn't answer + tap again, never passwordless (EN / zh)",
        en["fl_root_no_answer"]?.let { it.contains("answer") && it.contains("Tap") && !it.contains("passwordless") } == true &&
            zh["fl_root_no_answer"]?.let { it.contains("沒有回應") && it.contains("點") && !it.contains("免密碼") } == true)
    check(g, "Delete lines: EN 'Delete lines' / zh 「刪除整行」", en["ed_del_lines"] == "Delete lines" && zh["ed_del_lines"] == "刪除整行", "${en["ed_del_lines"]} / ${zh["ed_del_lines"]}")
    check(g, "plurals ed_deleted_lines + ed_changed_lines: EN one+other, zh other with %d",
        listOf("plurals:ed_deleted_lines", "plurals:ed_changed_lines").all { k -> en[k]?.let { it.contains("quantity=\"one\"") && it.contains("quantity=\"other\"") } == true && zh[k]?.let { it.contains("quantity=\"other\"") && it.contains("%d") } == true })
    check(g, "ed_changes_lines takes the count + the lines (%1\$s, %2\$s)", listOf(en, zh).all { m -> m["ed_changes_lines"]?.let { it.contains("%1\$s") && it.contains("%2\$s") } == true })
    val en85 = strs("values/fx85_strings.xml"); val zh85 = strs("values-zh-rTW/fx85_strings.xml")
    check(g, "NIT-3: the continuation words say 'now end(s) in \\' (no 'broken' / 'fixed' claim) (EN / zh)",
        en85["plurals:ed_trimmed_cont"]?.let { it.contains("now end") && !it.contains("broken", true) && !it.contains("fix", true) } == true &&
            zh85["plurals:ed_trimmed_cont"]?.contains("現在以") == true, "${en85["plurals:ed_trimmed_cont"]} / ${zh85["plurals:ed_trimmed_cont"]}")
    val all = (en.values + zh.values + en85.values + zh85.values).joinToString("\n")
    // NIT-4: built, never spelled (fix42 item 9) — + the second home-server domain's digits
    val needles = listOf("emanrus-elpmaxe", "renwo-elpmaxe", "eldnah-elpmaxe", "b-niamod-elpmaxe", "a-niamod-elpmaxe", "c-niamod-elpmaxe", "tnatsissa-elpmaxe").map { it.reversed() }
    check(g, "no public-name / host leaks in fx85 + fx86 (${needles.size} needles incl. NIT-4's)", needles.none { all.contains(it, true) } && needles.size == 7)

    // ------------------------------------------------------------------ shape (wiring; NIT-4: shape only, no device)
    g = "shape"
    fun rd(rel: String) = File(src, rel).let { if (it.isFile) it.readText() else "" }
    val fa = rd("com/lulabs/consolu/ui/files/FilesActivity.kt")
    val er = fnBody(fa, "internal fun enterRoot()")
    val qs = fnBody(fa, "private fun rootQueuedSnack()")
    check(g, "scope a: WAIT_OPEN → pendingRoot + rootQueuedSnack()", er.contains("FilesOpenGen.RootEnter.WAIT_OPEN -> { pendingRoot = true; rootQueuedSnack(); return }"))
    check(g, "scope a: rootQueuedSnack posts after the sheet (stage.post), 8 s, only while still queued",
        qs.contains("stage.post {") && qs.contains("!pendingRoot") && qs.contains("durationMs = FilesOpenGen.ROOT_QUEUED_SNACK_MS") && qs.contains("R.string.fl_root_queued"))
    check(g, "scope a: the reconnect banner reads lostText() (lostLine → fl_lost_title_root)", fa.contains("statusText.text = lostText()") &&
        fa.substringAfter("private fun lostText()", "").take(400).let { it.contains("FilesOpenGen.lostLine(pendingRoot)") && it.contains("R.string.fl_lost_title_root") })
    check(g, "scope a: pendingRoot's setter refreshes the banner line", fa.substringAfter("private var pendingRoot = false").substringBefore("private var pendingRootAt").contains("renderLostLine()"))
    check(g, "NIT-1: enterRoot starts with the rootTap guard → showRootChecking only", er.contains("FilesOpenGen.rootTap(rootEnteringAt, SystemClock.elapsedRealtime()) == FilesOpenGen.RootTap.SHOW_CHECKING) { showRootChecking(); return }") &&
        er.indexOf("FilesOpenGen.rootTap(") in 0 until er.indexOf("FilesOpenGen.rootEnter("))
    check(g, "NIT-1: the guard is set before the probe and the open, cleared in both callbacks",
        Regex("rootEnteringAt = SystemClock.elapsedRealtime\\(\\)").findAll(er).count() == 2 && Regex("rootEnteringAt = -1L").findAll(er).count() == 2)
    check(g, "NIT-1: switching session clears the guard", fa.contains("rootEnteringAt = -1L // 1.2.23 C57-B (NIT-1)"))
    check(g, "NIT-2 i: onStop sets stopped, onStart clears it; both callbacks check rootAnswerApplies",
        fnBody(fa, "override fun onStop()").contains("stopped = true") && fnBody(fa, "override fun onStart()").contains("stopped = false") &&
            Regex("FilesOpenGen.rootAnswerApplies\\(stopped, isDestroyed, conn === c\\)").findAll(er).count() == 2)
    val oc = fnBody(fa, "override fun onConn(")
    check(g, "NIT-2 ii: onConn's expired request → fl_root_expired snack (pendingOnOpen EXPIRED)",
        oc.contains("FilesOpenGen.pendingOnOpen(pendingRoot, asRoot, pendingRootAt, SystemClock.elapsedRealtime())") && oc.contains("FilesOpenGen.PendingOnOpen.EXPIRED && lifecycleResumed) rootExpiredSnack(\"open\")") &&
            fnBody(fa, "private fun rootExpiredSnack(").contains("getString(R.string.fl_root_expired)")) // 1.2.24 C59-B: the snack moved into rootExpiredSnack (8 s + a log line, fix87 item 7)
    check(g, "NIT-2 iii: the probe callback's execFailedOpen reads FilesHub.sessionConnected(c)", er.contains("FilesOpenGen.execFailedOpen(ok, c.rootProbe, c.phase == FilesHub.Phase.OPEN, !fresh, FilesHub.sessionConnected(c))"))
    check(g, "scope b: onConn doesn't re-probe after no answer; the row gets the flag + its note",
        oc.contains("if (c.rootProbe == null && !c.rootNoAnswer) FilesHub.probeRoot(c)") && fa.contains("c?.rootNoAnswer == true") && fa.contains("FilesOpenGen.RootRow.NO_ANSWER -> getString(R.string.fl_root_no_answer)"))
    val hub = rd("com/lulabs/consolu/ui/files/FilesHub.kt")
    val pr = fnBody(hub, "fun probeRoot(")
    check(g, "scope b: FilesHub.probeRoot stores only real answers (probeAnswer), flags no-answer",
        pr.contains("FilesOpenGen.probeAnswer(out.exitCode, out.timedOut,") && pr.contains("if (answer != null && !FilesOpenGen.stale(gen, c.openGen)) c.rootProbe = ok") && pr.contains("c.rootNoAnswer = true"))
    check(g, "NIT-2 iii: an outright exec failure is answered CLOSE_SETTLE_MS later", pr.contains("main.postDelayed(") && pr.contains("FilesOpenGen.CLOSE_SETTLE_MS)"))
    check(g, "scope b: reopen() clears rootNoAnswer", fnBody(hub, "private fun reopen(").contains("rootNoAnswer = false") || fnBody(hub, "fun reopen(").contains("rootNoAnswer = false"))
    val ea = rd("com/lulabs/consolu/ui/edit/EditorActivity.kt")
    check(g, "NIT-3: Trim offered via the 6-arg offer with the real path + sends the language",
        ea.contains("TrimRules.offer(opened, editable, ui.editing, opened && session.opened.decoded is Decoded.Text, st.lang.id, if (opened) session.opened.realPath else null)") && ea.contains("\"lang\""))
    check(g, "scope i: ⋮ Delete lines via EditLines.deleteOffer → bridge.cmd(\"deleteLines\")",
        ea.contains("EditLines.deleteOffer(opened, editable, ui.editing,") && ea.contains("R.string.ed_del_lines") && ea.contains("bridge.cmd(\"deleteLines\")"))
    val od = fnBody(ea, "override fun onDeleted(")
    check(g, "scope i: onDeleted → snack with Undo on the Replace-all arm (deleteUndo, replaceUndoOk)",
        od.contains("EditLines.deleteUndo(lines)") && od.contains("R.plurals.ed_deleted_lines") && od.contains("EditorBack.replaceUndoOk(") && od.contains("bridge.cmd(\"undo\")"))
    check(g, "scope c: changesText adds the line count (EditLines.linesShown)", fnBody(ea, "private fun changesText()").let { it.contains("EditLines.linesShown(ui.changes, ui.changedLines)") && it.contains("R.string.ed_changes_lines") })
    val br = rd("com/lulabs/consolu/ui/edit/web/EditorBridge.kt")
    check(g, "EditorBridge: \"deleted\" → onDeleted", br.contains("\"deleted\" -> l?.onDeleted(") && br.contains("fun onDeleted(lines: Int)"))
    val mj = File(web, "main.js").let { if (it.isFile) it.readText() else "" }
    check(g, "page: deleteLines in CMDS + trimTrailing passes the language", mj.contains("deleteLines") && mj.contains("planTrim(lines, rs, { lang: a && typeof a.lang === \"string\" ? a.lang : undefined })"), "main.js ${mj.length} B")

    // ------------------------------------------------------------------ edsudo (1.2.23 C57-B2: rev-vc70 SHOULD-1, NIT-1, NIT-3, zh comma)
    g = "edsudo"
    for ((args, want) in listOf(
        listOf(true, true) to "YES", listOf(true, null) to "YES", listOf(false, false) to "NO",
        listOf(false, null) to "NO_ANSWER", listOf(false, true) to "NO_ANSWER")) {
        val has = lines?.first?.methods?.any { it.name == "sudoCheck" } == true
        val got = name(call(lines, "sudoCheck", args[0], args[1]))
        check(g, "EditLines.sudoCheck(ok=${args[0]}, probeNow=${args[1]}) = $want", has && got == want, "has=$has got=$got")
    }
    for ((args, want) in listOf(
        listOf(true, null, false) to true, listOf(false, null, false) to true, listOf(false, null, true) to false,
        listOf(false, 0, false) to false, listOf(false, 1, false) to false, listOf(false, 0, true) to false)) {
        val has = gen?.first?.methods?.any { it.name == "probeSettles" } == true
        val got = call(gen, "probeSettles", args[0], args[1], args[2])
        check(g, "FilesOpenGen.probeSettles(failed=${args[0]}, exit=${args[1]}, timedOut=${args[2]}) = $want", has && got == want, "has=$has got=$got")
    }
    val enB = strs("values/fx86b_strings.xml"); val zhB = strs("values-zh-rTW/fx86b_strings.xml")
    check(g, "fx86b: ed_sudo_no_answer EN = zh-TW keys (1 string)", enB.keys == zhB.keys && enB.keys == setOf("ed_sudo_no_answer"), "${enB.keys} / ${zhB.keys}")
    check(g, "ed_sudo_no_answer: didn't answer the sudo check, never passwordless (EN / zh)",
        enB["ed_sudo_no_answer"]?.let { it.contains("didn") && it.contains("answer the sudo check") && !it.contains("passwordless") } == true &&
            zhB["ed_sudo_no_answer"]?.let { it.contains("沒有回應 sudo 檢查") && !it.contains("免密碼") } == true,
        "${enB["ed_sudo_no_answer"]} / ${zhB["ed_sudo_no_answer"]}")
    check(g, "fx86b: no public-name / host leaks", needles.none { k -> (enB.values + zhB.values).any { it.contains(k, true) } })
    check(g, "zh banner line: no 「…，」 (rev-vc70 NIT-3 ii)", zh["fl_lost_title_root"]?.let { !it.contains("…，") && it.contains("…連上後") } == true, "${zh["fl_lost_title_root"]}")
    val ck = fnBody(ea, "private fun checkRoot(")
    check(g, "SHOULD-1: checkRoot reads EditLines.sudoCheck(ok, c.rootProbe): YES / NO (no-sudo block) / NO_ANSWER (ed_sudo_no_answer + flag)",
        ck.contains("when (EditLines.sudoCheck(ok, c.rootProbe))") && ck.contains("EditLines.SudoCheck.NO -> ui.writeBlock = getString(if (o.entry.uid == 0) R.string.ed_no_sudo_root else R.string.ed_no_sudo_other)") &&
            ck.contains("EditLines.SudoCheck.NO_ANSWER -> { ui.writeBlock = getString(R.string.ed_sudo_no_answer); ui.sudoNoAnswer = true }") &&
            !ck.contains("if (ok) { ui.rootNeeded = true; ui.writeBlock = null }\n            else"))
    val rs = fnBody(ea, "private fun retrySudoCheck(")
    check(g, "SHOULD-1: Try again clears the block + flag and asks again (checkRoot)", rs.contains("ui.writeBlock = null; ui.sudoNoAnswer = false; ui.accessKnown = false") && rs.contains("checkRoot(session.opened)"))
    val ch = fnBody(ea, "private fun renderChrome()")
    check(g, "SHOULD-1: the WRITE_BLOCK banner offers Try again (retrySudoCheck) for no answer, Terminal here otherwise",
        ch.contains("EditorBannerRules.Pick.WRITE_BLOCK -> if (ui.sudoNoAnswer) showBanner(ui.writeBlock ?: \"\", icon = R.drawable.ic_cl_lock,") &&
            ch.contains("action = getString(R.string.cl_retry), onAction = { retrySudoCheck() })") && ch.contains("R.string.ed_terminal_here"))
    // 1.2.25 C60-B (fix88 item 8): the note sits right above the page's own Try again, so it is fx88_root_no_answer_btn now
    // (no "Tap to try again"); either name passes here, fix88 pins the new one
    check(g, "SHOULD-1: the open-denied probe adds the no-answer note (fl_root_no_answer / fx88_root_no_answer_btn) instead of a silent no",
        ea.contains("if (EditLines.sudoCheck(ok, c.rootProbe) == EditLines.SudoCheck.NO_ANSWER) {") &&
            (ea.contains("val note = getString(R.string.fl_root_no_answer)") || ea.contains("val note = getString(R.string.fx88_root_no_answer_btn)")))
    check(g, "SHOULD-1: a new open resets the flag", ea.contains("ui.rootNeeded = false; ui.writeBlock = null; ui.sudoNoAnswer = false"))
    check(g, "NIT-1: probeRoot settles via probeSettles; no-answer after the settle only while sessionConnected(c)",
        pr.contains("FilesOpenGen.probeSettles(out == null, out?.exitCode, out?.timedOut == true)") && pr.contains("if (settle) main.postDelayed({") &&
            pr.contains("!FilesOpenGen.stale(gen, c.openGen) && sessionConnected(c)) c.rootNoAnswer = true") && !pr.contains("if (out == null) main.postDelayed("))
    val dl = File(web, "dellines.js").let { if (it.isFile) it.readText() else "" }
    check(g, "NIT-3: dellines.js skips an empty block (from === to) before counting", dl.contains("if (from === to) continue;") &&
        dl.indexOf("if (from === to) continue;") in 0 until dl.indexOf("count += end - start + 1;"))

    for ((k, v) in groups) println("  $k: ${v[0]} pass, ${v[1]} fail")
    println("FIX86 RULES+SHAPE: $pass pass, $fail fail")
    if (fail > 0) System.exit(1)
}

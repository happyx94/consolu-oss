// Lu Labs — Consolu 1.2.22 vc69, lane C56-B: fix85 `rules` + `shape`.
//   Compiled against the pure files the script passes (tree, or the vc68 copies for the CONTROL). Every 1.2.22 API is
//   reached by REFLECTION, so the CONTROL compiles and its misses are counted fails, not compile errors.
//   row     : FilesOpenGen.rootRow / rootRowEnabled (NIT-C: the ⋮ root row while reconnecting / after the probe)
//   pending : FilesOpenGen.ROOT_PENDING_MS / pendingLive (rev-vc68 NIT-2: a remembered request expires)
//   probe   : FilesOpenGen.afterProbe(ok, probeNow, execFailedOpen) + RootEnter.FAILED (rev-vc68 NIT-2)
//   word    : FilesOpenGen.ignoreWord (NIT-3)
//   trim    : TrimRules (scope f: Trim trailing spaces)
//   strings : fx85 EN = zh-TW, wording
//   shape   : the app code uses them (FilesActivity, FilesUi, FilesHub, EditorActivity, EditorBridge, EditLang)
package com.lulabs.consolu.fix85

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

/** Call [name] on [o] with [args] (matched by count); null when the method doesn't exist (CONTROL) or throws. */
private fun call(o: Pair<Class<*>, Any?>?, name: String, vararg args: Any?): Any? {
    if (o == null) return null
    val m = o.first.methods.firstOrNull { it.name == name && it.parameterTypes.size == args.size } ?: return null
    return try { m.invoke(o.second, *args) } catch (_: Throwable) { null }
}
private fun constLong(o: Pair<Class<*>, Any?>?, name: String): Long? = try { o?.first?.getField(name)?.get(null) as Long? } catch (_: Throwable) {
    try { o?.first?.getDeclaredField(name)?.let { it.isAccessible = true; it.get(o.second) as Long? } } catch (_: Throwable) { null }
}
private fun constStr(o: Pair<Class<*>, Any?>?, name: String): String? = try { o?.first?.getField(name)?.get(null) as String? } catch (_: Throwable) {
    try { o?.first?.getDeclaredField(name)?.let { it.isAccessible = true; it.get(o.second) as String? } } catch (_: Throwable) { null }
}
private fun name(v: Any?): String? = (v as? Enum<*>)?.name

fun main() {
    val src = File(System.getProperty("fix85.src") ?: error("-Dfix85.src"))
    val res = File(System.getProperty("fix85.res") ?: error("-Dfix85.res"))

    // ------------------------------------------------------------------ row
    var g = "row"
    for (open in listOf(true, false)) for (probe in listOf<Boolean?>(null, true, false)) for (pending in listOf(true, false)) {
        val want = when {
            probe == false -> "UNAVAILABLE"
            pending -> "QUEUED"
            !open -> "QUEUE"
            probe == true -> "READY"
            else -> "CHECKING"
        }
        val r = call(gen, "rootRow", open, probe, pending)
        check(g, "rootRow(open=$open, probe=$probe, pending=$pending) = $want", name(r) == want, "${name(r)}")
        val en = r?.let { call(gen, "rootRowEnabled", it) }
        check(g, "rootRowEnabled($want) = ${want != "UNAVAILABLE"}", en == (want != "UNAVAILABLE"), "$en")
    }
    check(g, "NIT-C: reconnecting, probe unknown, no request → QUEUE (tap remembers it; was a greyed Checking sudo…)", name(call(gen, "rootRow", false, null, false)) == "QUEUE")

    // ------------------------------------------------------------------ pending
    g = "pending"
    val ms = constLong(gen, "ROOT_PENDING_MS")
    check(g, "ROOT_PENDING_MS = 45 000", ms == 45_000L, "$ms")
    val t0 = 5_000_000L
    for ((now, want) in listOf(t0 to true, t0 + 1 to true, t0 + 44_999 to true, t0 + 45_000 to false, t0 + 600_000 to false, t0 - 1 to false))
        check(g, "pendingLive(asked=t0, now=t0${if (now >= t0) "+" else ""}${now - t0}) = $want", call(gen, "pendingLive", t0, now) == want, "${call(gen, "pendingLive", t0, now)}")
    check(g, "pendingLive(none = -1, now) = false", call(gen, "pendingLive", -1L, t0) == false)

    // ------------------------------------------------------------------ probe
    g = "probe"
    val re = obj("com.lulabs.consolu.ui.files.FilesOpenGen\$RootEnter")
    val names = re?.first?.enumConstants?.map { (it as Enum<*>).name }.orEmpty()
    check(g, "RootEnter has FAILED", "FAILED" in names, "$names")
    for (ok in listOf(true, false)) for (probe in listOf<Boolean?>(null, true, false)) for (ef in listOf(true, false)) {
        val two = name(call(gen, "afterProbe", ok, probe))
        val want = if (two == "WAIT_OPEN" && ef) "FAILED" else two
        val got = name(call(gen, "afterProbe", ok, probe, ef))
        check(g, "afterProbe(ok=$ok, probe=$probe, execFailedOpen=$ef) = $want", got != null && got == want, "$got (2-arg $two)")
    }
    check(g, "NIT-2: exec failed while OPEN (ok=false, no answer) → FAILED", name(call(gen, "afterProbe", false, null, true)) == "FAILED")
    check(g, "a drop-time failure (execFailedOpen=false) keeps the request", name(call(gen, "afterProbe", false, null, false)) == "WAIT_OPEN")

    // ------------------------------------------------------------------ word (NIT-3)
    g = "word"
    for (stale in listOf(true, false)) for (ended in listOf(true, false)) for (held in listOf(true, false))
        for (conn in listOf(true, false)) for (same in listOf(true, false)) {
            val want = when {
                ended -> "ended"
                stale && (!conn || !same) -> "drop"
                stale -> "stale"
                held -> "held"
                else -> "drop"
            }
            val got = call(gen, "ignoreWord", stale, ended, held, conn, same)
            check(g, "ignoreWord(stale=$stale, ended=$ended, held=$held, connected=$conn, same=$same) = $want", got == want, "$got")
        }

    // ------------------------------------------------------------------ trim
    g = "trim"
    check(g, "TrimRules exists", trim != null)
    check(g, "MARKDOWN_ID = markdown", constStr(trim, "MARKDOWN_ID") == "markdown", "${constStr(trim, "MARKDOWN_ID")}")
    for (o in listOf(true, false)) for (e in listOf(true, false)) for (ed in listOf(true, false)) for (t in listOf(true, false))
        for (lang in listOf<String?>("yaml", "markdown", null, "shell")) {
            val want = o && e && ed && t && lang != "markdown"
            check(g, "offer(opened=$o, editable=$e, editing=$ed, text=$t, lang=$lang) = $want", call(trim, "offer", o, e, ed, t, lang) == want)
        }
    for ((args, want) in listOf(Pair(3, "all") to "TRIMMED", Pair(1, "sel") to "TRIMMED", Pair(0, "sel") to "NONE_SEL", Pair(0, "all") to "NONE_FILE", Pair(0, null) to "NONE_FILE"))
        check(g, "say(${args.first}, ${args.second}) = $want", name(call(trim, "say", args.first, args.second)) == want, "${name(call(trim, "say", args.first, args.second))}")
    // 1.2.34 C69-F (rev-vc81 SHOULD-2): say(lines, scope, held) — nothing trimmed but some held → NONE_HELD (file or selection)
    for ((a, want) in listOf(Triple(0, "all", 2) to "NONE_HELD", Triple(0, "sel", 1) to "NONE_HELD", Triple(0, "all", 0) to "NONE_FILE", Triple(0, "sel", 0) to "NONE_SEL",
            Triple(3, "all", 2) to "TRIMMED", Triple(1, "sel", 0) to "TRIMMED", Triple(0, null, -1) to "NONE_FILE"))
        check(g, "say(${a.first}, ${a.second}, held=${a.third}) = $want", name(call(trim, "say", a.first, a.second, a.third)) == want, "${name(call(trim, "say", a.first, a.second, a.third))}")
    for ((a, want) in listOf(Pair(3, 2) to 2, Pair(0, 2) to 0, Pair(3, 0) to 0, Pair(3, -1) to 0, Pair(-1, 4) to 0))
        check(g, "heldShown(${a.first}, ${a.second}) = $want", call(trim, "heldShown", a.first, a.second) == want, "${call(trim, "heldShown", a.first, a.second)}")
    for ((n, want) in listOf(0 to false, 1 to true, 40 to true, -1 to false)) check(g, "offerUndo($n) = $want", call(trim, "offerUndo", n) == want)
    for ((a, want) in listOf(Pair(5, 2) to 2, Pair(5, 0) to 0, Pair(0, 3) to 0, Pair(2, 9) to 2, Pair(3, -1) to 0))
        check(g, "contShown(${a.first}, ${a.second}) = $want", call(trim, "contShown", a.first, a.second) == want, "${call(trim, "contShown", a.first, a.second)}")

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
    val en = strs("values/fx85_strings.xml"); val zh = strs("values-zh-rTW/fx85_strings.xml")
    check(g, "fx85: same keys EN = zh-TW (8 strings + 4 plurals; 1.2.34 C69-F + ed_trim_held_none, ed_trimmed_held)", en.keys == zh.keys && en.size == 12, "${en.keys} / ${zh.keys}")
    // 1.2.34 C69-F (rev-vc81 SHOULD-2): blanks kept for safety are said, never "No trailing spaces"
    check(g, "held: EN one+other with %d, never 'No trailing spaces'; zh other with %d, never 「沒有行尾空白」",
        listOf("plurals:ed_trim_held_none", "plurals:ed_trimmed_held").all { k -> en[k]?.let { it.contains("quantity=\"one\"") && it.contains("quantity=\"other\"") && it.contains("%d") && !it.contains("No trailing", true) } == true &&
            zh[k]?.let { it.contains("quantity=\"other\"") && it.contains("%d") && !it.contains("沒有行尾空白") } == true },
        "${en["plurals:ed_trim_held_none"]} / ${zh["plurals:ed_trim_held_none"]}")
    check(g, "queued text says it will open as root when reconnected (EN / zh)",
        en["fl_root_queued"]?.contains("reconnect", true) == true && zh["fl_root_queued"]?.contains("重新連線") == true, "${en["fl_root_queued"]} / ${zh["fl_root_queued"]}")
    check(g, "queue note says a tap remembers it (EN / zh)", en["fl_root_queue_note"]?.contains("Tap", true) == true && zh["fl_root_queue_note"]?.contains("點") == true)
    check(g, "expiry text says it was cancelled (EN / zh)", en["fl_root_expired"]?.contains("cancel", true) == true && zh["fl_root_expired"]?.contains("取消") == true)
    check(g, "probe-failed reason never claims 'needs passwordless sudo' (that text is only for a real no)",
        en["fl_root_probe_failed"]?.let { it.isNotEmpty() && !it.contains("passwordless") } == true && zh["fl_root_probe_failed"]?.let { it.isNotEmpty() && !it.contains("免密碼") } == true)
    check(g, "trim item EN 'Trim trailing spaces' / zh 「移除行尾空白」", en["ed_trim_ws"] == "Trim trailing spaces" && zh["ed_trim_ws"] == "移除行尾空白", "${en["ed_trim_ws"]} / ${zh["ed_trim_ws"]}")
    check(g, "plurals: EN one+other, zh other with %d", en["plurals:ed_trimmed"]?.let { it.contains("quantity=\"one\"") && it.contains("quantity=\"other\"") } == true &&
        zh["plurals:ed_trimmed"]?.let { it.contains("quantity=\"other\"") && it.contains("%d") } == true)
    check(g, "the \\ in continuations is escaped for aapt (\\\\)", en["plurals:ed_trimmed_cont"]?.contains("\\\\") == true && zh["plurals:ed_trimmed_cont"]?.contains("\\\\") == true)
    val all = (en.values + zh.values).joinToString("\n")
    check(g, "no public-name / host leaks in fx85", listOf("emanrus-elpmaxe", "renwo-elpmaxe", "eldnah-elpmaxe", "b-niamod-elpmaxe", "a-niamod-elpmaxe", "tnatsissa-elpmaxe").map { it.reversed() }.none { all.contains(it, true) }) // built, never spelled (fix42 item 9)

    // ------------------------------------------------------------------ shape
    g = "shape"
    fun rd(rel: String) = File(src, rel).let { if (it.isFile) it.readText() else "" }
    val fa = rd("com/lulabs/consolu/ui/files/FilesActivity.kt")
    val oc = fnBody(fa, "override fun onConn(")
    check(g, "FilesActivity.onConn re-renders an open sheet's root row (refreshRootRow) every change", oc.contains("refreshRootRow()") && oc.indexOf("refreshRootRow()") < oc.indexOf("when (c.phase)"))
    check(g, "FilesActivity.onConn: the OPEN probe callback refreshes the row", oc.contains("FilesHub.probeRoot(c) { renderChrome(); refreshRootRow() }"))
    check(g, "FilesActivity.onConn: a remembered request goes only while pendingLive", oc.contains("if (pendingRoot && !asRoot)") && oc.contains("FilesOpenGen.pendingLive(pendingRootAt, SystemClock.elapsedRealtime())"))
    check(g, "FilesActivity: pendingRoot setter stamps the time + arms the ROOT_PENDING_MS expiry", fa.contains("main.postDelayed(rootExpiry, FilesOpenGen.ROOT_PENDING_MS)") && fa.contains("pendingRootAt = SystemClock.elapsedRealtime()"))
    check(g, "FilesActivity: the expiry snack fl_root_expired", fnBody(fa, "private val rootExpiry = Runnable").contains("rootExpiredSnack(\"timer\")") && fnBody(fa, "private fun rootExpiredSnack(").contains("R.string.fl_root_expired")) // 1.2.24 C59-B: via rootExpiredSnack (fix87 item 7)
    check(g, "FilesActivity.onStop drops the request", fnBody(fa, "override fun onStop()").contains("pendingRoot = false"))
    val ri = fnBody(fa, "private fun rootItem(")
    check(g, "FilesActivity.rootItem: enabled = rootRowEnabled, notes for QUEUE / QUEUED", ri.contains("enabled = FilesOpenGen.rootRowEnabled(r)") && ri.contains("R.string.fl_root_queue_note") && ri.contains("R.string.fl_root_queued"))
    // 1.2.23 C57-B: three pins below follow fix86's wiring (4-arg rootRow with the no-answer flag, the queued snack posted
    // after the sheet, trimTrailing with the language); the CONTROL (vc68) still fails them as before
    check(g, "FilesActivity.rootRowOf = FilesOpenGen.rootRow(OPEN, rootProbe, pendingRoot[, noAnswer])", fa.contains("FilesOpenGen.rootRow(c?.phase == FilesHub.Phase.OPEN, c?.rootProbe, pendingRoot"))
    val rr = fnBody(fa, "private fun refreshRootRow()")
    check(g, "FilesActivity.refreshRootRow: only a showing sheet, only on change, FilesUi.replaceRow", rr.contains("sh.isShowing") && rr.contains("if (r == rootRowShown) return") && rr.contains("FilesUi.replaceRow(sh, rootRowAt, rootItem(c))"))
    check(g, "FilesActivity.moreMenu keeps the sheet + the row index", fa.contains("moreSheet = FilesUi.menu(") && fa.contains("rootRowAt = m.size; m += rootItem(c)"))
    val er = fnBody(fa, "internal fun enterRoot()")
    check(g, "enterRoot: WAIT_OPEN snack = fl_root_queued (was Checking sudo…)", er.contains("FilesOpenGen.RootEnter.WAIT_OPEN -> { pendingRoot = true; stage.snack(getString(R.string.fl_root_queued)); return }") ||
        (er.contains("FilesOpenGen.RootEnter.WAIT_OPEN -> { pendingRoot = true; rootQueuedSnack(); return }") && fnBody(fa, "private fun rootQueuedSnack()").contains("stage.snack(getString(R.string.fl_root_queued)")))
    check(g, "enterRoot: execFailedOpen on the same generation → afterProbe 3-arg → FAILED → rootFailed(fl_root_probe_failed)",
        er.contains("val gen = c.openGen") && er.contains("!FilesOpenGen.stale(gen, c.openGen)") && er.contains("FilesOpenGen.afterProbe(ok, c.rootProbe, execFailedOpen)") &&
            er.contains("FilesOpenGen.RootEnter.FAILED -> rootFailed(getString(R.string.fl_root_probe_failed))"))
    check(g, "enterRoot keeps the fix84 pins", er.contains("FilesOpenGen.rootEnter(") && er.contains("FilesHub.probeRoot(c) { ok ->") && er.contains("else pendingRoot = true"))
    val fu = rd("com/lulabs/consolu/ui/files/FilesUi.kt")
    check(g, "FilesUi.menu rows tagged + replaceRow", fu.contains("tag = ROW_TAG + i") && fnBody(fu, "fun replaceRow(").contains("body.addView(menuRow(sh, item)"))
    val hub = rd("com/lulabs/consolu/ui/files/FilesHub.kt")
    check(g, "FilesHub.closeSettled logs FilesOpenGen.ignoreWord (NIT-3)", fnBody(hub, "private fun closeSettled(").contains("verdict=\${FilesOpenGen.ignoreWord(stale, ended, clientHeld, connected, same)}"))
    val ea = rd("com/lulabs/consolu/ui/edit/EditorActivity.kt")
    check(g, "EditorActivity ⋮: Trim trailing spaces via TrimRules.offer → trimTrailing", ea.contains("TrimRules.offer(opened, editable, ui.editing,") && ea.contains("bridge.cmd(\"trimTrailing\""))
    val ot = fnBody(ea, "override fun onTrimmed(")
    check(g, "EditorActivity.onTrimmed: TrimRules.say / offerUndo + the Replace-all Undo arm (replaceUndoOk)",
        ot.contains("TrimRules.say(lines, scope") && ot.contains("TrimRules.offerUndo(lines)") && ot.contains("EditorBack.replaceUndoOk(") && ot.contains("dropReplaceUndo()"))
    check(g, "1.2.34 C69-F: onTrimmed says held lines (say(lines, scope, held), ed_trim_held_none, heldShown → ed_trimmed_held)",
        ot.contains("TrimRules.say(lines, scope, held)") && ot.contains("R.plurals.ed_trim_held_none") && ot.contains("TrimRules.heldShown(lines, held)") && ot.contains("R.plurals.ed_trimmed_held"))
    // 1.2.35 C70-B (rev-vc81b NIT-1): EditorActivity also overrides the older 4-arg form, delegating with held = 0, and the
    // 5-arg form stays the first onTrimmed override (the shape pins above read the first one)
    check(g, "[new] 1.2.35 C70-B: EditorActivity overrides the 4-arg onTrimmed → the 5-arg one with held 0",
        ea.contains("override fun onTrimmed(lines: Int, cont: Int, scope: String, esc: Int) { onTrimmed(lines, cont, scope, esc, 0) }"))
    check(g, "[new] 1.2.35 C70-B: exactly 2 onTrimmed overrides, the 5-arg (held) one first",
        Regex("override fun onTrimmed\\(").findAll(ea).count() == 2 &&
            ea.indexOf("override fun onTrimmed(").let { it >= 0 && ea.startsWith("override fun onTrimmed(lines: Int, cont: Int, scope: String, esc: Int, held: Int)", it) })
    val br = rd("com/lulabs/consolu/ui/edit/web/EditorBridge.kt")
    check(g, "EditorBridge: \"trimmed\" → onTrimmed", br.contains("\"trimmed\" -> l?.onTrimmed(") && br.contains("fun onTrimmed(lines: Int, cont: Int, scope: String)"))
    check(g, "1.2.34 C69-F: EditorBridge passes held (5-arg onTrimmed, optInt(\"held\", 0))", br.contains("o.optInt(\"held\", 0).coerceAtLeast(0)") &&
        br.contains("fun onTrimmed(lines: Int, cont: Int, scope: String, esc: Int, held: Int) { onTrimmed(lines, cont, scope, esc) }"))
    val langSrc = rd("com/lulabs/consolu/ui/edit/EditLang.kt")
    check(g, "TrimRules.MARKDOWN_ID = EditLang.MARKDOWN's id", langSrc.contains("val MARKDOWN = Lang(\"markdown\""), langSrc.lineSequence().firstOrNull { it.contains("val MARKDOWN") }.orEmpty())

    for ((k, v) in groups) println("  $k: ${v[0]} pass, ${v[1]} fail")
    println("FIX85 RULES+SHAPE: $pass pass, $fail fail")
    if (fail > 0) System.exit(1)
}

// Lu Labs — Consolu 1.2.25 vc72, lane C60-B: fix88 `rules` + `strings` + `shape`. C60-B2: + rev-vc72 N1/N2 (trim.js shape),
//   N5 (servers wording), N6 (zh), N7 (no Try again in the shell body), N8 (age from the exit record), N9 (drafts since).
//   Compiled against the pure files tools/fix88_test.sh passes (the tree's, or the vc71 copies for the CONTROL). Every 1.2.25
//   API is reached by REFLECTION, so the CONTROL compiles and its misses are counted fails, not compile errors.
//   exit    : ExitNote encode / decode / decide / logLine / reconnectable (item 1: notifications Off ends the process)
//   edit    : EditLines.reconnectFailed (item 4), sudoBanner + SUDO_FIRST_BANNER_MS (item 3)
//   goto    : EditLines.gotoTarget on test/jvm/fix88/goto_corpus.txt (item 6; -Dfix88.corpus)
//   drift   : ServerDrift.viewerActions / viewerPollWanted / keepLabelIsNotNow (items 5 + 9)
//   notify  : NotifyThrottle.quietDelayMs / quietFlush on a simulated 3 s storm (item 10)
//   drafts  : DraftStore.countFor counts a host's drafts by file name (item 1's note)
//   strings : fx88 EN = zh-TW key sets, exact texts, no leaks
//   shape   : the app code uses them (SessionManager, BaseActivity, ExitNoteUi, Fmt, EditorActivity, FilesActivity,
//             FileViewer, SessionService, trim.js)
package com.lulabs.consolu.fix88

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

private val exitNote = obj("com.lulabs.consolu.service.ExitNote")
private val lines = obj("com.lulabs.consolu.ui.edit.EditLines")
private val drift = obj("com.lulabs.consolu.core.edit.ServerDrift")
private val draftRules = obj("com.lulabs.consolu.ui.edit.drafts.DraftRules")

private fun call(o: Pair<Class<*>, Any?>?, name: String, vararg args: Any?): Any? {
    if (o == null) return null
    val m = o.first.methods.firstOrNull { it.name == name && it.parameterTypes.size == args.size } ?: return null
    return try { m.invoke(o.second, *args) } catch (_: Throwable) { null }
}
private fun const(o: Pair<Class<*>, Any?>?, n: String): Any? = try { o?.first?.getField(n)?.get(null) } catch (_: Throwable) { null }
private fun name(v: Any?): String? = (v as? Enum<*>)?.name
private fun enumOf(cls: String, n: String): Any? = try { Class.forName(cls).enumConstants?.firstOrNull { (it as Enum<*>).name == n } } catch (_: Throwable) { null }
private fun prop(o: Any?, getter: String): Any? = try { o?.javaClass?.methods?.firstOrNull { it.name == getter && it.parameterTypes.isEmpty() }?.invoke(o) } catch (_: Throwable) { null }

private const val EN = "com.lulabs.consolu.service.ExitNote"
private fun marker(at: Long, ids: List<String>): Any? = try {
    Class.forName("$EN\$Marker").getConstructor(java.lang.Long.TYPE, List::class.java).newInstance(at, ids)
} catch (_: Throwable) { null }
/** C60-B2 (rev-vc72 N9): a marker with its own since (null when the 3-arg constructor is absent: CONTROL / 246e). */
private fun marker3(at: Long, ids: List<String>, since: Long): Any? = try {
    Class.forName("$EN\$Marker").getConstructor(java.lang.Long.TYPE, List::class.java, java.lang.Long.TYPE).newInstance(at, ids, since)
} catch (_: Throwable) { null }
/** decide → the note's since, or null (no note / no API). */
private fun noteSince(m: Any?, exits: List<Any?>?, now: Long): Any? = try {
    val meth = exitNote!!.first.methods.first { it.name == "decide" && it.parameterTypes.size == 3 }
    prop(meth.invoke(exitNote.second, m, exits, now), "getSince")
} catch (_: Throwable) { null }
private fun exit(reason: Int, ts: Long): Any? = try {
    Class.forName("$EN\$Exit").getConstructor(Integer.TYPE, java.lang.Long.TYPE).newInstance(reason, ts)
} catch (_: Throwable) { null }
/** decide → "KIND|ids|reason" or "null" (no note) or "MISSING" (no API: CONTROL). */
private fun decide(m: Any?, exits: List<Any?>?, now: Long): String {
    if (exitNote == null) return "MISSING"
    val meth = exitNote.first.methods.firstOrNull { it.name == "decide" && it.parameterTypes.size == 3 } ?: return "MISSING"
    val r = try { meth.invoke(exitNote.second, m, exits, now) } catch (t: Throwable) { return "THREW ${t.cause ?: t}" } ?: return "null"
    return "${name(prop(r, "getKind"))}|${(prop(r, "getHostIds") as? List<*>)?.joinToString(",")}|${prop(r, "getReason")}"
}

/** NotifyThrottle by reflection: null members when the class / 1.2.25 API is absent (CONTROL). */
private class Throttle(gapMs: Long) {
    val o: Any? = try { Class.forName("com.lulabs.consolu.service.NotifyThrottle").getConstructor(java.lang.Long.TYPE).newInstance(gapMs) } catch (_: Throwable) { null }
    private fun m(n: String, k: Int) = o?.javaClass?.methods?.firstOrNull { it.name == n && it.parameterTypes.size == k }
    val hasQuiet: Boolean get() = m("quietFlush", 1) != null && m("quietDelayMs", 1) != null
    fun ask(now: Long): String? = name(m("ask", 2)?.invoke(o, now, false))
    fun posted(now: Long) { m("onPosted", 1)?.invoke(o, now) }
    fun summary(now: Long): String? = m("summary", 1)?.invoke(o, now) as String?
    fun flush(now: Long): String? = m("flush", 1)?.invoke(o, now) as String?
    fun quietDelay(now: Long): Long? = m("quietDelayMs", 1)?.invoke(o, now) as Long?
    fun quietFlush(now: Long): String? = m("quietFlush", 1)?.invoke(o, now) as String?
}

fun main() {
    val src = File(System.getProperty("fix88.src") ?: error("-Dfix88.src"))
    val res = File(System.getProperty("fix88.res") ?: error("-Dfix88.res"))
    val web = File(System.getProperty("fix88.web") ?: error("-Dfix88.web"))
    val corpus = File(System.getProperty("fix88.corpus") ?: error("-Dfix88.corpus"))
    fun rd(rel: String): String = File(src, rel).let { if (it.isFile) it.readText() else "" }

    // ------------------------------------------------------------------ exit (item 1)
    var g = "exit"
    val now = 1_800_000_000_000L
    check(g, "ExitNote exists", exitNote != null)
    check(g, "REASON_PERMISSION_CHANGE = 8 (ApplicationExitInfo)", const(exitNote, "REASON_PERMISSION_CHANGE") == 8)
    check(g, "REASON_USER_REQUESTED = 10, REASON_USER_STOPPED = 11", const(exitNote, "REASON_USER_REQUESTED") == 10 && const(exitNote, "REASON_USER_STOPPED") == 11)
    check(g, "MAX_AGE_MS = 24 h, SLACK_MS = 2 s", const(exitNote, "MAX_AGE_MS") == 86_400_000L && const(exitNote, "SLACK_MS") == 2_000L)
    val enc = call(exitNote, "encode", 123L, listOf("h1", "h2"))
    check(g, "encode(123, [h1, h2]) = \"v1|123|123|h1\\nh2\" (since = savedAt; C60-B2 N9)", enc == "v1|123|123|h1\nh2", "$enc")
    check(g, "encode(200, [h1], since 100) = \"v1|200|100|h1\" (C60-B2 N9)", call(exitNote, "encode", 200L, listOf("h1"), 100L) == "v1|200|100|h1")
    check(g, "encode drops ids with | or a line break, and duplicates", call(exitNote, "encode", 5L, listOf("a|b", "c\nd", "ok", "ok", "e\r")) == "v1|5|5|ok")
    check(g, "encode drops ids over 128 chars", call(exitNote, "encode", 5L, listOf("x".repeat(129), "y")) == "v1|5|5|y")
    check(g, "encode of no usable id = null (the marker is removed, not written empty)", exitNote != null && call(exitNote, "encode", 5L, emptyList<String>()) == null && call(exitNote, "encode", 5L, listOf("a|b")) == null)
    val dec = call(exitNote, "decode", "v1|123|h1\nh2")
    check(g, "decode of a 3-field marker round-trips (since = savedAt)", dec != null && dec == marker(123L, listOf("h1", "h2")), "$dec")
    val dec4 = call(exitNote, "decode", "v1|200|100|h1\nh2")
    check(g, "decode(\"v1|200|100|h1\\nh2\") = Marker(200, [h1, h2], since 100) (C60-B2 N9)", dec4 != null && dec4 == marker3(200L, listOf("h1", "h2"), 100L), "$dec4")
    check(g, "decode(encode(300, [a], 250)) round-trips", call(exitNote, "decode", call(exitNote, "encode", 300L, listOf("a"), 250L)).let { it != null && it == marker3(300L, listOf("a"), 250L) })
    for (bad in listOf(null, "", "v2|1|a", "v1|x|a", "v1|1|", "v1|1", "garbage", "v1|1|x|a", "v1|1|2|"))
        check(g, "decode(${bad?.let { "\"$it\"" }}) = null", exitNote != null && call(exitNote, "decode", bad) == null)
    val m0 = marker(now - 60_000, listOf("h1", "h2"))
    check(g, "no marker → no note", decide(null, listOf(exit(8, now - 30_000)), now) == "null")
    check(g, "marker + PERMISSION_CHANGE after it → PERMISSION (names the reason)", decide(m0, listOf(exit(8, now - 30_000)), now) == "PERMISSION|h1,h2|permission_change", decide(m0, listOf(exit(8, now - 30_000)), now))
    check(g, "user Force stop (10) → no note", decide(m0, listOf(exit(10, now - 30_000)), now) == "null")
    check(g, "user stopped (11) → no note", decide(m0, listOf(exit(11, now - 30_000)), now) == "null")
    check(g, "low memory (3) → OTHER, reason low_memory", decide(m0, listOf(exit(3, now - 30_000)), now) == "OTHER|h1,h2|low_memory")
    check(g, "crash (4) → OTHER crash", decide(m0, listOf(exit(4, now - 30_000)), now) == "OTHER|h1,h2|crash")
    check(g, "an unnamed code → OTHER code99", decide(m0, listOf(exit(99, now - 30_000)), now) == "OTHER|h1,h2|code99")
    check(g, "no exit record → OTHER not_recorded", decide(m0, emptyList(), now) == "OTHER|h1,h2|not_recorded")
    check(g, "records unavailable (API < 30 / call failed) → OTHER unavailable", decide(m0, null, now) == "OTHER|h1,h2|unavailable")
    check(g, "a record older than the marker (an earlier process) → OTHER not_recorded, never PERMISSION",
        decide(m0, listOf(exit(8, now - 70_000)), now) == "OTHER|h1,h2|not_recorded")
    check(g, "a record within the 2 s slack before the marker still counts", decide(m0, listOf(exit(8, now - 61_500)), now).startsWith("PERMISSION"))
    // 1.2.26 C61-B (rev-vc72b NIT-2): the OLDEST record at/after the marker ended the marker's process (a newer one is a later
    // process), so [crash 10 s ago, permission change 20 s ago] is the permission change. Was (vc72): newest decides → OTHER crash.
    check(g, "the oldest record after the marker decides (permission change, then a later process crashed → PERMISSION; NIT-2)",
        decide(m0, listOf(exit(4, now - 10_000), exit(8, now - 20_000)), now) == "PERMISSION|h1,h2|permission_change")
    // C60-B2 (rev-vc72 N8): the 24 h window counts from the exit record's time when there is one, else the marker's write
    check(g, "a 25 h old marker + a fresh PERMISSION record → note (age from the record; C60-B2 N8)",
        decide(marker(now - 25L * 3_600_000, listOf("h1")), listOf(exit(8, now - 1_000)), now) == "PERMISSION|h1|permission_change",
        decide(marker(now - 25L * 3_600_000, listOf("h1")), listOf(exit(8, now - 1_000)), now))
    check(g, "a 30 h old marker + a 23 h old record → note", decide(marker(now - 30L * 3_600_000, listOf("h1")), listOf(exit(3, now - 23L * 3_600_000)), now) == "OTHER|h1|low_memory")
    check(g, "a 26 h old marker + a 25 h old record → no note", decide(marker(now - 26L * 3_600_000, listOf("h1")), listOf(exit(8, now - 25L * 3_600_000)), now) == "null")
    check(g, "a 25 h old marker, no record → no note (falls back to the marker's time)", decide(marker(now - 25L * 3_600_000, listOf("h1")), emptyList(), now) == "null")
    check(g, "a 25 h old marker, records unavailable → no note", decide(marker(now - 25L * 3_600_000, listOf("h1")), null, now) == "null")
    check(g, "a 25 h old marker + only an older record (earlier process) → no note", decide(marker(now - 25L * 3_600_000, listOf("h1")), listOf(exit(8, now - 26L * 3_600_000)), now) == "null")
    check(g, "a record 5 s in the future → no note", decide(marker(now - 60_000, listOf("h1")), listOf(exit(8, now + 5_000)), now) == "null")
    check(g, "the note carries the marker's since (C60-B2 N9)", noteSince(marker3(now - 60_000, listOf("h1"), now - 500_000), listOf(exit(8, now - 30_000)), now) == now - 500_000)
    check(g, "a 3-field marker's note has since = its savedAt", noteSince(marker(now - 60_000, listOf("h1")), listOf(exit(8, now - 30_000)), now) == now - 60_000)
    check(g, "a marker 5 s in the future → no note", decide(marker(now + 5_000, listOf("h1")), listOf(exit(8, now)), now) == "null")
    check(g, "a marker with no host → no note", decide(marker(now - 1_000, emptyList()), listOf(exit(8, now)), now) == "null")
    val logM = exitNote?.first?.methods?.firstOrNull { it.name == "logLine" && it.parameterTypes.size == 4 }
    fun log(m: Any?, ex: List<Any?>?): String? = try {
        val dm = exitNote!!.first.methods.first { it.name == "decide" && it.parameterTypes.size == 3 }
        logM?.invoke(exitNote.second, m, ex, dm.invoke(exitNote.second, m, ex, now), now) as String?
    } catch (_: Throwable) { null }
    val l1 = log(m0, listOf(exit(8, now - 30_000)))
    check(g, "logLine = \"previous exit reason=permission_change age=30s sessions=2 note=permission\"", l1 == "previous exit reason=permission_change age=30s sessions=2 note=permission", "$l1")
    val l2 = log(null, listOf(exit(10, now - 5_000)))
    check(g, "logLine with no marker = \"… reason=user_requested age=5s sessions=0 note=none\"", l2 == "previous exit reason=user_requested age=5s sessions=0 note=none", "$l2")
    check(g, "logLine with no records = \"previous exit reason=unavailable sessions=2 note=other\"", log(m0, null) == "previous exit reason=unavailable sessions=2 note=other")
    check(g, "logLine with an empty record list = \"previous exit reason=none sessions=0 note=none\"", log(null, emptyList()) == "previous exit reason=none sessions=0 note=none")
    check(g, "logLine names no host (ids are never logged)", l1 != null && !l1.contains("h1") && !l1.contains("h2"))
    val noteCls = try { Class.forName("$EN\$Note") } catch (_: Throwable) { null }
    val kindOther = enumOf("$EN\$Kind", "OTHER")
    val note = try { noteCls?.getConstructor(kindOther!!.javaClass, List::class.java, String::class.java)?.newInstance(kindOther, listOf("a", "b", "c"), "x") } catch (_: Throwable) { null }
    val rc = try { exitNote?.first?.methods?.firstOrNull { it.name == "reconnectable" }?.invoke(exitNote.second, note, { id: String -> id != "b" }) } catch (_: Throwable) { null }
    check(g, "reconnectable keeps the saved hosts in order (a deleted one is skipped)", rc == listOf("a", "c"), "$rc")

    // ------------------------------------------------------------------ edit (items 3, 4)
    g = "edit"
    for ((args, want) in listOf(listOf(true, true) to "CHANGES_REASON", listOf(true, false) to "CHANGES_PLAIN",
            listOf(false, true) to "CLEAN_REASON", listOf(false, false) to "CLEAN_PLAIN")) {
        val got = name(call(lines, "reconnectFailed", args[0], args[1]))
        check(g, "reconnectFailed(changes=${args[0]}, reason=${args[1]}) = $want", got == want, "$got")
    }
    check(g, "SUDO_FIRST_BANNER_MS = 1000", const(lines, "SUDO_FIRST_BANNER_MS") == 1_000L)
    for (checking in listOf(true, false)) for (first in listOf(true, false)) for (slow in listOf(true, false))
        for (opened in listOf(true, false)) for (editing in listOf(true, false)) {
            val want = when { !checking || !opened || editing -> "NONE"; !first -> "AGAIN"; slow -> "FIRST"; else -> "NONE" }
            val got = name(call(lines, "sudoBanner", checking, first, slow, opened, editing))
            check(g, "sudoBanner(checking=$checking, first=$first, slow=$slow, opened=$opened, editing=$editing) = $want", got == want, "$got")
        }
    // item 3 + fix87 item 2: the first check hides Edit (editButton checking=true → HIDDEN); the 1.2.24 rule is kept
    check(g, "editButton(checking=true) stays HIDDEN (first check too)", name(call(lines, "editButton", false, true, true, true)) == "HIDDEN")

    // ------------------------------------------------------------------ goto (item 6)
    g = "goto"
    fun gt(s: String?): String {
        val r = call(lines, "gotoTarget", s) ?: return "null"
        val l = prop(r, "getLine") as Int?; val c = prop(r, "getCol") as Int?
        return if (l == null || c == null) "null" else "$l:$c"
    }
    val rows = corpus.readLines(Charsets.UTF_8).filter { it.isNotEmpty() && !it.startsWith("#") }.mapNotNull { ln ->
        val p = ln.split(" ==> "); if (p.size != 3) null else Triple(p[0], p[1].trim(), p[2].trim())
    }
    check(g, "corpus has 45 C59-B3 rows + the 1.2.25 rows (>= 64)", rows.size >= 64 && rows.count { it.third.startsWith("c59b3-goto_port#") } == 45, "${rows.size}")
    var gp = 0
    for ((inp, want, from) in rows) { val got = gt(inp); if (got == want) gp++; check(g, "gotoTarget(\"$inp\") = $want [$from]", got == want, got) }
    println("GOTO CORPUS: $gp/${rows.size}")

    // ------------------------------------------------------------------ drift (items 5, 9)
    g = "drift"
    fun kind(n: String) = enumOf("com.lulabs.consolu.core.edit.ServerDrift\$Kind", n)
    fun acts(n: String): String? = (call(drift, "viewerActions", kind(n)) as? List<*>)?.joinToString(",") { name(it) ?: "?" }
    check(g, "viewerActions(CHANGED) = NOT_NOW,RELOAD", acts("CHANGED") == "NOT_NOW,RELOAD", "${acts("CHANGED")}")
    check(g, "viewerActions(REMOVED) = NOT_NOW", acts("REMOVED") == "NOT_NOW", "${acts("REMOVED")}")
    check(g, "viewerActions(NOT_A_FILE) = NOT_NOW", acts("NOT_A_FILE") == "NOT_NOW", "${acts("NOT_A_FILE")}")
    check(g, "viewerActions(SAME) = (none)", acts("SAME") == "", "${acts("SAME")}")
    for (open in listOf(true, false)) for (shown in listOf(true, false)) for (loaded in listOf(true, false))
        for (busy in listOf(true, false)) for (up in listOf(true, false)) {
            val want = open && shown && loaded && !busy && !up
            check(g, "viewerPollWanted($open,$shown,$loaded,$busy,$up) = $want", call(drift, "viewerPollWanted", open, shown, loaded, busy, up) == want)
        }
    for (editing in listOf(true, false)) for (dirty in listOf(true, false)) {
        val want = !editing && !dirty
        check(g, "keepLabelIsNotNow(editing=$editing, dirty=$dirty) = $want (Read-only clean → Not now)", call(drift, "keepLabelIsNotNow", editing, dirty) == want)
    }
    check(g, "the viewer polls at the editor's POLL_MS (30 s)", const(drift, "POLL_MS") == 30_000L)

    // ------------------------------------------------------------------ notify (item 10)
    g = "notify"
    val t = Throttle(500)
    check(g, "NotifyThrottle.quietFlush / quietDelayMs exist", t.hasQuiet)
    check(g, "QUIET_MS = 5000", try { Class.forName("com.lulabs.consolu.service.NotifyThrottle").getField("QUIET_MS").get(null) == 5_000L } catch (_: Throwable) { false })
    var posts = 0; var folded = 0; var midLines = 0
    for (i in 0 until 300) { // 3 s storm: one ask per 10 ms, like SessionService.refresh (summary first, then ask)
        val tn = i * 10L
        if (t.summary(tn) != null) midLines++
        when (t.ask(tn)) { "POST" -> { posts++; t.posted(tn) }; null -> {}; else -> folded++ }
    }
    check(g, "the storm: 6 posts, 294 folded, no summary line inside the 10 s window", posts == 6 && folded == 294 && midLines == 0, "posts=$posts folded=$folded mid=$midLines")
    val qd = t.quietDelay(3_000L)
    check(g, "quietDelayMs(3000) = 4990 (5 s after the last fold at 2990)", qd == 4_990L, "$qd")
    check(g, "quietFlush before 5 s of quiet = null", t.hasQuiet && t.quietFlush(7_989L) == null)
    val qf = t.quietFlush(7_990L)
    check(g, "quietFlush after 5 s of quiet = \"notify throttled: 294 update(s) folded in 7.9 s (storm over)\"",
        qf == "notify throttled: 294 update(s) folded in 7.9 s (storm over)", "$qf")
    check(g, "after the flush: nothing left (quietFlush null, quietDelayMs null, flush null)", t.hasQuiet && t.quietFlush(20_000L) == null && t.quietDelay(20_000L) == null && t.flush(20_000L) == null)
    check(g, "the next summary window doesn't count the storm twice", t.summary(30_000L) == null)
    val t2 = Throttle(500)
    t2.summary(0L); t2.ask(0L); t2.posted(0L)
    check(g, "no folding → quietDelayMs null, quietFlush null", t2.hasQuiet && t2.quietDelay(10_000L) == null && t2.quietFlush(10_000L) == null)

    // ------------------------------------------------------------------ drafts (item 1's note)
    g = "drafts"
    val dir = java.nio.file.Files.createTempDirectory("fix88d").toFile()
    try {
        fun dn(h: String, p: String) = call(draftRules, "name", h, p) as String?
        listOf(dn("h1", "/etc/a.conf"), dn("h1", "/etc/b.conf"), dn("h2", "/x"), "junk.txt").forEach { it?.let { n -> File(dir, n).writeText("not a real draft") } }
        val cipherCls = Class.forName("com.lulabs.consolu.ui.edit.drafts.DraftCipher")
        val cipher = java.lang.reflect.Proxy.newProxyInstance(cipherCls.classLoader, arrayOf(cipherCls)) { _, _, _ -> throw IllegalStateException("countFor must not decrypt") }
        val store = Class.forName("com.lulabs.consolu.ui.edit.drafts.DraftStore").getConstructor(File::class.java, cipherCls).newInstance(dir, cipher)
        val cf = store.javaClass.methods.firstOrNull { it.name == "countFor" && it.parameterTypes.size == 1 }
        fun count(ids: List<String>): Int? = try { cf?.invoke(store, ids) as Int? } catch (_: Throwable) { null }
        check(g, "DraftStore.countFor exists", cf != null)
        check(g, "countFor([h1]) = 2", count(listOf("h1")) == 2, "${count(listOf("h1"))}")
        check(g, "countFor([h2]) = 1", count(listOf("h2")) == 1)
        check(g, "countFor([h1, h2]) = 3 (junk.txt not counted)", count(listOf("h1", "h2")) == 3)
        check(g, "countFor([h3]) = 0, countFor([]) = 0", count(listOf("h3")) == 0 && count(emptyList()) == 0)
        // C60-B2 (rev-vc72 N9): countFor(ids, since) counts only drafts written at or after since (file time, 2 s slack)
        val t0 = 1_700_000_000_000L
        dn("h1", "/etc/a.conf")?.let { File(dir, it).setLastModified(t0 - 600_000) } // written 10 min before the sessions went live
        dn("h1", "/etc/b.conf")?.let { File(dir, it).setLastModified(t0 + 60_000) }
        dn("h2", "/x")?.let { File(dir, it).setLastModified(t0 - 1_500) } // inside the 2 s slack
        val cf2 = store.javaClass.methods.firstOrNull { it.name == "countFor" && it.parameterTypes.size == 2 }
        fun count2(ids: List<String>, since: Long): Int? = try { cf2?.invoke(store, ids, since) as Int? } catch (_: Throwable) { null }
        check(g, "DraftStore.countFor(ids, since) exists (C60-B2 N9)", cf2 != null)
        check(g, "countFor([h1], since) = 1 (the older draft is not this end's text)", count2(listOf("h1"), t0) == 1, "${count2(listOf("h1"), t0)}")
        check(g, "countFor([h2], since) = 1 (1.5 s before since: inside the slack)", count2(listOf("h2"), t0) == 1)
        check(g, "countFor([h1, h2], since) = 2; since 0 = all 3", count2(listOf("h1", "h2"), t0) == 2 && count2(listOf("h1", "h2"), 0L) == 3)
        check(g, "countFor([h1, h2]) (no since) = 3 as before", count(listOf("h1", "h2")) == 3)
    } catch (e: Throwable) { check(g, "drafts setup", false, "$e") } finally { dir.deleteRecursively() }

    // ------------------------------------------------------------------ strings
    g = "strings"
    fun strs(rel: String): Map<String, String> {
        val f = File(res, rel); if (!f.isFile) return emptyMap()
        val tx = f.readText()
        val m = LinkedHashMap<String, String>()
        Regex("""<string name="([a-z0-9_]+)">(.*?)</string>""").findAll(tx).forEach { m[it.groupValues[1]] = it.groupValues[2] }
        Regex("""<plurals name="([a-z0-9_]+)">(.*?)</plurals>""", RegexOption.DOT_MATCHES_ALL).findAll(tx).forEach { m["plurals:" + it.groupValues[1]] = it.groupValues[2].trim() }
        return m
    }
    val en = strs("values/fx88_strings.xml"); val zh = strs("values-zh-rTW/fx88_strings.xml")
    check(g, "fx88: same keys EN = zh-TW (10 strings + 2 plurals)", en.keys == zh.keys && en.size == 12, "${en.keys} / ${zh.keys}")
    val wantEn = mapOf(
        "fx88_exit_perm_t" to "Consolu was closed by Android when notifications were turned off",
        "fx88_exit_other_t" to "Consolu was closed while sessions were open",
        "fx88_err_shell_t" to "Couldn\\'t open a shell",
        "fx88_reconnect_failed_plain_clean" to "Couldn\\'t reconnect to %1\$s.",
        "fx88_view_removed" to "No longer on the server. This is the copy you opened.",
        "fx88_view_notfile" to "On the server this is no longer a regular file. This is the copy you opened.",
        "fx88_root_no_answer_btn" to "The server didn\\'t answer the sudo check.",
        "fx88_goto_hint" to "Line or line:column", "fx88_goto_eg" to "e.g. 42 or 42:7")
    val wantZh = mapOf(
        "fx88_exit_perm_t" to "關閉通知後，Android 結束了 Consolu",
        "fx88_exit_other_t" to "Consolu 在工作階段開啟時被關閉",
        "fx88_err_shell_t" to "無法開啟 shell",
        "fx88_reconnect_failed_plain_clean" to "無法重新連線到 %1\$s。",
        "fx88_view_removed" to "伺服器上已沒有這個檔案。這裡顯示的是你開啟時的內容。",
        "fx88_view_notfile" to "伺服器上的這個路徑已不是一般檔案。這裡顯示的是你開啟時的內容。",
        "fx88_root_no_answer_btn" to "伺服器沒有回應 sudo 檢查。",
        "fx88_goto_hint" to "行號或行:欄", "fx88_goto_eg" to "例如 42 或 42:7")
    for ((k, v) in wantEn) check(g, "EN $k = \"$v\"", en[k] == v, "${en[k]}")
    for ((k, v) in wantZh) check(g, "zh $k = 「$v」", zh[k] == v, "${zh[k]}")
    check(g, "EN shell body names the terminal refusal + MaxSessions + no-pty", en["fx88_err_shell_b"]?.let { it.contains("refused to open a terminal") && it.contains("MaxSessions") && it.contains("no-pty") } == true)
    check(g, "zh shell body names 拒絕開啟終端機 + MaxSessions + no-pty", zh["fx88_err_shell_b"]?.let { it.contains("拒絕開啟終端機") && it.contains("MaxSessions") && it.contains("no-pty") } == true)
    check(g, "EN plural fx88_exit_body one + other count servers (C60-B2 N5)", en["plurals:fx88_exit_body"]?.let { it.contains("quantity=\"one\">%d server was connected. Reconnect?<") && it.contains("quantity=\"other\">%d servers were connected. Reconnect?<") } == true, "${en["plurals:fx88_exit_body"]}")
    check(g, "zh plural fx88_exit_body other 「當時已連線到 %d 台伺服器。要重新連線嗎？」 (C60-B2 N5)", zh["plurals:fx88_exit_body"]?.contains("quantity=\"other\">當時已連線到 %d 台伺服器。要重新連線嗎？<") == true)
    check(g, "N5: the exit body says servers, not sessions (EN + zh)", en["plurals:fx88_exit_body"]?.contains("session") == false && zh["plurals:fx88_exit_body"]?.contains("工作階段") == false)
    check(g, "N7: the shell card body has no Try again (the card has the button) EN + zh",
        en["fx88_err_shell_b"]?.let { !it.contains("Try again") && it.startsWith("The server accepted the sign-in but refused to open a terminal. If it keeps happening,") } == true &&
            zh["fx88_err_shell_b"]?.let { !it.contains("請再試一次") && it.startsWith("伺服器已接受登入，但拒絕開啟終端機。如果一直發生") } == true)
    check(g, "N6: no space inside a CJK run in the fx88 zh strings (行號或行:欄 etc.)", zh.values.none { Regex("""[\u4e00-\u9fff\u3000-\u303f\uff00-\uffef] [\u4e00-\u9fff]""").containsMatchIn(it) }, zh.values.filter { Regex("""[\u4e00-\u9fff\u3000-\u303f\uff00-\uffef] [\u4e00-\u9fff]""").containsMatchIn(it) }.joinToString(" / "))
    check(g, "EN + zh plural fx88_exit_drafts carry %d", en["plurals:fx88_exit_drafts"]?.contains("%d") == true && zh["plurals:fx88_exit_drafts"]?.contains("%d") == true)
    check(g, "item 4: the clean plain text has no 「Your changes are still here」", en["fx88_reconnect_failed_plain_clean"]?.contains("changes") == false && zh["fx88_reconnect_failed_plain_clean"]?.contains("變更") == false)
    check(g, "item 8: the no-answer note above Try again doesn't say Tap / 點", en["fx88_root_no_answer_btn"]?.contains("Tap") == false && zh["fx88_root_no_answer_btn"]?.contains("點") == false)
    val all = (File(res, "values/fx88_strings.xml").let { if (it.isFile) it.readText() else "" }) + (File(res, "values-zh-rTW/fx88_strings.xml").let { if (it.isFile) it.readText() else "" })
    // needles built reversed (as the apk name search does) so this file holds no personal fixture name (fix42 item 9)
    check(g, "no leaks (5 reversed needles: owner, assistant, host)", all.isNotEmpty() && listOf("emanrus-elpmaxe", "tnatsissa-elpmaxe", "renwo-elpmaxe", "b-niamod-elpmaxe", ".hss").map { it.reversed() }.none { all.contains(it) })
    check(g, "reused labels exist: cl_reconnect, cl_not_now (EN + zh)", File(res, "values").listFiles()!!.any { it.readText().contains("<string name=\"cl_reconnect\">") } &&
        File(res, "values-zh-rTW").listFiles()!!.any { it.readText().contains("<string name=\"cl_not_now\">") })

    // ------------------------------------------------------------------ shape
    g = "shape"
    val sm = rd("com/lulabs/consolu/service/SessionManager.kt")
    check(g, "SessionManager: liveWatch marks the live hosts", sm.contains("markLive(registry.sessions().filter { it.isLive }.map { it.host.id })"))
    check(g, "SessionManager: init checks the previous exit first", fnBody(sm, "    init {").let { it.indexOf("exitCheck()") in 0..120 })
    // 1.2.26 C61-B (fix89): exitCheck reads up to ExitNote.MAX_EXITS records with the description flag and logs logLine2
    // (the same line + notif/desc flags); markLive's since goes through ExitNote.nextSince (rev-vc72b NIT-3). Both forms count.
    check(g, "SessionManager: exitCheck reads Android's exit record (API 30+) and logs the ConsoluConn line",
        fnBody(sm, "private fun exitCheck()").let { (it.contains("getHistoricalProcessExitReasons(app.packageName, 0, 1)") || it.contains("getHistoricalProcessExitReasons(app.packageName, 0, ExitNote.MAX_EXITS)")) && it.contains("SDK_INT >= 30") &&
            (it.contains("connLog(ExitNote.logLine(marker, exits, note, now))") || it.contains("connLog(ExitNote.logLine2(marker, exits, note, now, notifNow))")) && it.contains("remove(EXIT_KEY)") })
    check(g, "SessionManager: takeExitNote hands the note out once", fnBody(sm, "fun takeExitNote()").contains("pendingExitNote = null"))
    check(g, "SessionManager: markLive keeps since (set when the live set goes from empty to non-empty) in the marker (C60-B2 N9)",
        fnBody(sm, "private fun markLive(").let {
            (it.contains("if (liveMarked.isEmpty()) liveSince = now") && it.contains("ExitNote.encode(now, d, liveSince)") && it.indexOf("liveSince = now") < it.indexOf("liveMarked = d")) ||
            (it.contains("if (liveMarked.isEmpty() && d.isNotEmpty()) liveSince = ExitNote.nextSince(liveSince, liveEmptyAt, now)") && it.contains("ExitNote.encode(now, d, liveSince, notif)") &&
                it.indexOf("liveSince = ExitNote.nextSince") < it.indexOf("liveMarked = d")) })
    val ba = rd("com/lulabs/consolu/ui/common/BaseActivity.kt")
    check(g, "BaseActivity: the note shows after HostUndo, off the lock screen path", ba.contains("ExitNoteUi.showPending(this)") && ba.indexOf("ExitNoteUi.showPending(this)") > ba.indexOf("HostUndo.showPending(this)"))
    val eu = rd("com/lulabs/consolu/ui/common/ExitNoteUi.kt")
    check(g, "ExitNoteUi: titles by kind, plural body, Not now + Reconnect, drafts count",
        eu.contains("R.string.fx88_exit_perm_t") && eu.contains("R.string.fx88_exit_other_t") && eu.contains("R.plurals.fx88_exit_body") &&
            eu.contains("R.string.cl_not_now") && eu.contains("R.string.cl_reconnect") && eu.contains("Drafts.countFor(") && eu.contains("R.plurals.fx88_exit_drafts"))
    check(g, "ExitNoteUi: reconnect only to saved hosts that may connect", eu.contains("HostGoneGuard.mayConnect(") && eu.contains("stores.hosts.get(id)") && eu.contains("sm.open(h)"))
    check(g, "ExitNoteUi: shows no host name", !eu.contains("displayName") && !eu.contains("hostname"))
    check(g, "ExitNoteUi: the drafts count is limited to the note's since (C60-B2 N9)", eu.contains("Drafts.countFor(act, note.hostIds, note.since)"))
    val fmt = rd("com/lulabs/consolu/ui/common/Fmt.kt")
    check(g, "Fmt.causeError: a refused shell → fx88_err_shell_t / _b, before ErrorCards.pick",
        fnBody(fmt, "private fun causeError(").let { it.contains("ErrorCards.shellRefused(cause, netCode)") && it.indexOf("shellRefused") < it.indexOf("ErrorCards.pick(") && it.contains("R.string.fx88_err_shell_b") })
    val ea = rd("com/lulabs/consolu/ui/edit/EditorActivity.kt")
    check(g, "EditorActivity: the first sudo check is marked first (Edit hidden until it settles)",
        ea.contains("checkRoot(o, first = true)") && fnBody(ea, "private fun checkRoot(").contains("ui.sudoChecking = true; ui.sudoFirst = true"))
    check(g, "EditorActivity: the banner uses EditLines.sudoBanner", ea.contains("EditLines.sudoBanner(ui.sudoChecking, ui.sudoFirst, ui.sudoSlow, opened, ui.editing)"))
    check(g, "EditorActivity: reconnect-failed text via EditLines.reconnectFailed(EditorBack.endedWithChanges(…))",
        ea.contains("EditLines.reconnectFailed(EditorBack.endedWithChanges(ui.dirty, ui.mirror != null), why != null)") && ea.contains("R.string.fx88_reconnect_failed_plain_clean"))
    check(g, "EditorActivity: Read-only drift banner → Not now + the viewer texts", fnBody(ea, "private fun showDriftBanner(").let {
        it.contains("ServerDrift.keepLabelIsNotNow(ui.editing, ui.dirty)") && it.contains("R.string.cl_not_now") && it.contains("R.string.fx88_view_removed") })
    check(g, "EditorActivity: Go to line label fx88_goto_hint + helper fx88_goto_eg", fnBody(ea, "private fun gotoLine()").let {
        it.contains("FieldRow(this, getString(R.string.fx88_goto_hint)).input(") && it.contains("R.string.fx88_goto_eg") })
    check(g, "EditorActivity: the no-answer note above Try again is fx88_root_no_answer_btn", ea.contains("val note = getString(R.string.fx88_root_no_answer_btn)"))
    check(g, "EditorActivity: onStop keeps the tab set for a kill", ea.contains("rememberTabsForNav(); stopKeptHosts ="))
    val fa = rd("com/lulabs/consolu/ui/files/FilesActivity.kt")
    check(g, "FilesActivity: the follow-log dialog (has Try again) uses fx88_root_no_answer_btn", fa.contains("getString(R.string.p5f_denied_msg, shown) + \"\\n\\n\" + getString(R.string.fx88_root_no_answer_btn)"))
    check(g, "FilesActivity: the root row (no button) keeps fl_root_no_answer", fa.contains("FilesOpenGen.RootRow.NO_ANSWER -> getString(R.string.fl_root_no_answer)"))
    val fv = rd("com/lulabs/consolu/ui/files/FileViewer.kt")
    check(g, "FileViewer: drift poll + banner (viewerActions, Not now, Reload, removed / not-a-file)",
        fv.contains("ServerDrift.viewerPollWanted(") && fv.contains("ServerDrift.viewerActions(kind)") && fv.contains("R.string.cl_not_now") &&
            fv.contains("R.string.ed_drift_reload") && fv.contains("R.string.fx88_view_removed") && fv.contains("R.string.fx88_view_notfile") && fv.contains("ServerDrift.POLL_MS"))
    val svc = rd("com/lulabs/consolu/service/SessionService.kt")
    check(g, "SessionService: a folded update arms quietFlush; stop / destroy remove it",
        svc.contains("if (d != NotifyThrottle.Decision.POST) { mainHandler.removeCallbacks(quietFlush); mainHandler.postDelayed(quietFlush, NotifyThrottle.QUIET_MS) }") &&
            svc.contains("val line = throttle.quietFlush(now)") && Regex("""removeCallbacks\(quietFlush\)""").findAll(svc).count() >= 3)
    val sc = rd("com/lulabs/consolu/service/SshConnector.kt")
    check(g, "SshConnector: ErrorCards.shellRefused = channel_failed with PROTOCOL / no cause", sc.contains("netCode == \"channel_failed\" && (cause == null || cause == FailureCause.PROTOCOL)"))
    val tj = File(web, "trim.js").let { if (it.isFile) it.readText() else "" }
    // 1.2.26 C61-B3 (rev-vc73b MUST-1/NIT-1): the `;|&` clause also skips a character taken by a `\` escape (escAt)
    // 1.2.27 C62-B RETARGET (fix90 item 3): the escAt test moved to the top of the `#` checks, braceEnd is the frozen
    // v72BraceEnd (bundle size), and the heredoc scan is heredocsOf on stripArith(codeOf(…))
    // 1.2.27 C62-B2 RETARGET (rev-vc74 SHOULD-1): the tree now scans the line after its quoted head (s, not t) and keeps the
    // openers in `hs` (they wait in `pend` while a quote is open) — still stripArith before heredocsOf
    check(g, "trim.js: # after ; | & is a comment (not inside [[ ]] / \${}); stripArith before the heredoc scan; unclosed (( kept (C60-B2 N1/N2)",
        tj.contains("if (ch !== \"#\" || (i > 0 && i - 1 === escAt)) continue;") && tj.contains("(!cond && /[;|&]/.test(p))") && tj.contains("{ i++; escAt = i; continue; }") && tj.contains("function v72BraceEnd(") && tj.contains("if (ch === \"\$\" && t[i + 1] === \"{\") { i = v72BraceEnd(t, i + 1); continue; }") &&
            tj.contains("if (depth !== 0) { out += ch; continue; }") &&
            tj.contains("export function stripArith(") && tj.contains("const code = stripArith(codeOf(s, lang === \"dockerfile\"));") && tj.contains("const hs = heredocsOf(code);"))

    val gs = groups.entries.joinToString(", ") { "${it.key} ${it.value[0]}/${it.value[1]}" }
    println("groups: $gs")
    println("FIX88 RULES+SHAPE: $pass pass, $fail fail")
    System.exit(if (fail == 0) 0 else 1)
}

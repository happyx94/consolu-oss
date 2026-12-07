// Lu Labs — Consolu 1.2.26 vc73, lane C61-B: fix89 `rules` + `strings` + `shape`.
//   item 1  : the owner's one-tap Disconnect ask (DisconnectRules + WorkspaceActivity bar button + plural unsaved line)
//   BUG-A   : ExitNote names the notification revoke only when it can be told (REASON_OTHER + grant flip / v1 + wording)
//   BUG-B   : HostLabels (never a raw host id) + an ended editor tab follows its host's returned session
//   NIT-2/3 : ExitNote oldest-after-marker record, 3-day marker cap; nextSince keeps since across a < 5 min empty gap
//   item 5  : DraftFlow.undoRestore (Undo of a restored draft)
//   carried : ed_goto_hint / ed_goto_col_hint / ed_goto_col_hint_alone + p4p_ws_disconnect_unsaved removed (EN = zh)
// Every 1.2.26 API is reached by REFLECTION, so the CONTROL (vc72 sources) compiles and its misses are counted fails.
// Each row is tagged [new] (1.2.26 behaviour: the CONTROL must fail it) or [keep] (unchanged behaviour: both pass).
package com.lulabs.consolu.fix89

import java.io.File

private var pass = 0
private var fail = 0
private val groups = LinkedHashMap<String, IntArray>()
private val tags = LinkedHashMap<String, IntArray>()
private fun check(g: String, name: String, ok: Boolean, detail: String = "") {
    val a = groups.getOrPut(g) { IntArray(2) }
    val tag = if (name.startsWith("[keep]")) "keep" else "new"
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
private fun prop(o: Any?, getter: String): Any? = try { o?.javaClass?.methods?.firstOrNull { it.name == getter && it.parameterTypes.isEmpty() }?.invoke(o) } catch (_: Throwable) { null }

private const val EN = "com.lulabs.consolu.service.ExitNote"
private val exitNote = obj(EN)
private val disc = obj("com.lulabs.consolu.ui.workspace.DisconnectRules")
private val labels = obj("com.lulabs.consolu.ui.edit.HostLabels")
/** 1.2.27 C62-B retarget: UnsavedNames (labels of distinct files on one host "h"); null when absent. */
private val unsaved = obj("com.lulabs.consolu.ui.edit.UnsavedNames")
private fun ulabels(paths: List<String>): List<*>? = try {
    val k = Class.forName("com.lulabs.consolu.ui.edit.UnsavedNames\$File").getConstructor(String::class.java, String::class.java, String::class.java)
    call(unsaved, "labels", call(unsaved, "distinct", paths.map { k.newInstance("h", it, "h") })) as? List<*>
} catch (_: Throwable) { null }

private fun marker(at: Long, ids: List<String>): Any? = try {
    Class.forName("$EN\$Marker").getConstructor(java.lang.Long.TYPE, List::class.java).newInstance(at, ids)
} catch (_: Throwable) { null }
/** 1.2.26: a marker with since + notif (null when the 4-arg constructor is absent: CONTROL). */
private fun marker4(at: Long, ids: List<String>, since: Long, notif: Boolean?): Any? = try {
    Class.forName("$EN\$Marker").getConstructor(java.lang.Long.TYPE, List::class.java, java.lang.Long.TYPE, java.lang.Boolean::class.java)
        .newInstance(at, ids, since, notif)
} catch (_: Throwable) { null }
private fun exit(reason: Int, ts: Long): Any? = try {
    Class.forName("$EN\$Exit").getConstructor(Integer.TYPE, java.lang.Long.TYPE).newInstance(reason, ts)
} catch (_: Throwable) { null }
/** 1.2.26: an exit record with the description's permission flag (null when absent: CONTROL). */
private fun exit3(reason: Int, ts: Long, perm: Boolean): Any? = try {
    Class.forName("$EN\$Exit").getConstructor(Integer.TYPE, java.lang.Long.TYPE, java.lang.Boolean.TYPE).newInstance(reason, ts, perm)
} catch (_: Throwable) { null }
/** 1.2.26 C61-B2 (rev-vc73 NIT-3): an exit record with the permission flag and the has-description flag (null when absent). */
private fun exit4(reason: Int, ts: Long, perm: Boolean, desc: Boolean): Any? = try {
    Class.forName("$EN\$Exit").getConstructor(Integer.TYPE, java.lang.Long.TYPE, java.lang.Boolean.TYPE, java.lang.Boolean.TYPE).newInstance(reason, ts, perm, desc)
} catch (_: Throwable) { null }
private fun fmt(r: Any?): String = if (r == null) "null" else "${name(prop(r, "getKind"))}|${(prop(r, "getHostIds") as? List<*>)?.joinToString(",")}|${prop(r, "getReason")}"
/** decide (3 args: vc72 API) → "KIND|ids|reason" / "null" / "MISSING". */
private fun decide3(m: Any?, exits: List<Any?>?, now: Long): String {
    val meth = exitNote?.first?.methods?.firstOrNull { it.name == "decide" && it.parameterTypes.size == 3 } ?: return "MISSING"
    return try { fmt(meth.invoke(exitNote.second, m, exits, now)) } catch (t: Throwable) { "THREW ${t.cause ?: t}" }
}
/** decide with notifNow (1.2.26 API) → as above, "MISSING" on the CONTROL. */
private fun decide4(m: Any?, exits: List<Any?>?, now: Long, notifNow: Boolean?): String {
    val meth = exitNote?.first?.methods?.firstOrNull { it.name == "decide" && it.parameterTypes.size == 4 } ?: return "MISSING"
    return try { fmt(meth.invoke(exitNote.second, m, exits, now, notifNow)) } catch (t: Throwable) { "THREW ${t.cause ?: t}" }
}

fun main() {
    val src = File(System.getProperty("fix89.src") ?: error("-Dfix89.src"))
    val res = File(System.getProperty("fix89.res") ?: error("-Dfix89.res"))
    val tools = File(System.getProperty("fix89.tools") ?: error("-Dfix89.tools"))
    fun rd(rel: String): String = File(src, rel).let { if (it.isFile) it.readText() else "" }
    val now = 1_800_000_000_000L
    val H = 3_600_000L

    // ------------------------------------------------------------------ disconnect (item 1)
    var g = "disconnect"
    check(g, "[new] DisconnectRules exists", disc != null)
    check(g, "[new] button visible: session on screen + live", call(disc, "buttonVisible", true, true) == true)
    check(g, "[new] button hidden: session not live (ended / failed: it has Close)", call(disc, "buttonVisible", true, false) == false)
    check(g, "[new] button hidden: no session", call(disc, "buttonVisible", false, false) == false && call(disc, "buttonVisible", false, true) == false)
    check(g, "[new] mustAsk: confirm + live + setting on → ask", call(disc, "mustAsk", true, true, 0, true) == true)
    check(g, "[new] mustAsk: setting off but 1 unsaved file → still ask", call(disc, "mustAsk", true, true, 1, false) == true)
    check(g, "[new] mustAsk: setting off, nothing unsaved → no ask", call(disc, "mustAsk", true, true, 0, false) == false)
    check(g, "[new] mustAsk: not live → no ask (closes at once)", call(disc, "mustAsk", true, false, 3, true) == false)
    check(g, "[new] mustAsk: confirm=false → no ask", call(disc, "mustAsk", false, true, 3, true) == false)
    val line: (Int) -> String = { n -> "$n file(s) unsaved" }
    check(g, "[new] body: unsaved 0 → base only (no unsaved line)", call(disc, "body", "BASE", 0, line) == "BASE")
    check(g, "[new] body: unsaved 1 → base + blank line + the unsaved line", call(disc, "body", "BASE", 1, line) == "BASE\n\n1 file(s) unsaved")
    check(g, "[new] body: unsaved 3 → the count reaches the line", call(disc, "body", "BASE", 3, line) == "BASE\n\n3 file(s) unsaved")
    // 1.2.27 C62-B (fix90 item 1b/1c) RETARGET: DisconnectRules.names / labels moved to ui/edit/UnsavedNames (one formatter
    // for the Disconnect confirm and the editor's 「Discard changes?」); names() ended 3+ in 「· ….」 and is gone — the rows
    // below check the same label rules on UnsavedNames, and the list in its new form (", " then "and N more").
    val more = { s: String, n: Int -> "$s and $n more" }
    check(g, "[new] names: one", call(unsaved, "list", listOf("dl.conf"), ", ", more, 2) == "dl.conf")
    check(g, "[new] names: two", call(unsaved, "list", listOf("a.conf", "b.conf"), ", ", more, 2) == "a.conf, b.conf")
    check(g, "[new] names: three → two + and 1 more (no 「· ….」)", call(unsaved, "list", listOf("a", "b", "c"), ", ", more, 2) == "a, b and 1 more")
    check(g, "[new] names: duplicates count once", ulabels(listOf("/x/a", "/x/a")) == listOf("a"))
    // 1.2.26 C61-B2 (rev-vc73 NIT-2): one label per distinct path; colliding base names grow by parent folders
    check(g, "[new] labels: different base names → base names", ulabels(listOf("/etc/a.conf", "/etc/b")) == listOf("a.conf", "b"), "${ulabels(listOf("/etc/a.conf", "/etc/b"))}")
    check(g, "[new] labels: /etc/a.conf + /opt/a.conf → etc/a.conf, opt/a.conf (count 2 = 2 names)", ulabels(listOf("/etc/a.conf", "/opt/a.conf")) == listOf("etc/a.conf", "opt/a.conf") &&
        call(unsaved, "list", ulabels(listOf("/etc/a.conf", "/opt/a.conf")), ", ", more, 2) == "etc/a.conf, opt/a.conf", "${ulabels(listOf("/etc/a.conf", "/opt/a.conf"))}")
    check(g, "[new] labels: deeper collision grows until they differ", ulabels(listOf("/x/b/a", "/y/b/a", "/z/c")) == listOf("x/b/a", "y/b/a", "c"), "${ulabels(listOf("/x/b/a", "/y/b/a", "/z/c"))}")
    check(g, "[new] labels: one path is a suffix of the other → whole path vs grown", ulabels(listOf("/b/a", "/c/b/a")) == listOf("/b/a", "c/b/a"), "${ulabels(listOf("/b/a", "/c/b/a"))}")
    check(g, "[new] labels: same segments, relative vs absolute → the whole paths", ulabels(listOf("a/b", "/a/b")) == listOf("a/b", "/a/b"), "${ulabels(listOf("a/b", "/a/b"))}")
    check(g, "[new] labels: same file spelled /a/b/, /a//b, /a/b → one label", ulabels(listOf("/a/b/", "/a//b", "/a/b")) == listOf("b"), "${ulabels(listOf("/a/b/", "/a//b", "/a/b"))}")
    check(g, "[new] labels: count always equals distinct names (3 colliding)", ulabels(listOf("/p/q/x", "/r/q/x", "/s/t/x"))?.let { it.size == 3 && it.distinct().size == 3 } == true, "${ulabels(listOf("/p/q/x", "/r/q/x", "/s/t/x"))}")

    // ------------------------------------------------------------------ exit (BUG-A, NIT-2, NIT-3)
    g = "exit"
    check(g, "[keep] ExitNote exists", exitNote != null)
    check(g, "[new] REASON_OTHER = 13, MAX_EXITS = 5, MAX_MARKER_AGE_MS = 3 d, SINCE_GAP_MS = 5 min",
        const(exitNote, "REASON_OTHER") == 13 && const(exitNote, "MAX_EXITS") == 5 &&
            const(exitNote, "MAX_MARKER_AGE_MS") == 3L * 24 * H && const(exitNote, "SINCE_GAP_MS") == 300_000L)
    val enc4 = exitNote?.first?.methods?.firstOrNull { it.name == "encode" && it.parameterTypes.size == 4 }
    fun encode4(at: Long, ids: List<String>, since: Long, n: Boolean?): String? = try { enc4?.invoke(exitNote!!.second, at, ids, since, n) as String? } catch (_: Throwable) { null }
    check(g, "[new] encode with notif=true → v2|at|since|1|ids", encode4(5, listOf("a", "b"), 3, true) == "v2|5|3|1|a\nb", "${encode4(5, listOf("a", "b"), 3, true)}")
    check(g, "[new] encode with notif=false → …|0|…", encode4(5, listOf("a"), 3, false) == "v2|5|3|0|a")
    check(g, "[new] encode with notif=null → the v1 form", encode4(5, listOf("a"), 3, null) == "v1|5|3|a")
    check(g, "[keep] encode(3 args) still writes v1", call(exitNote, "encode", 5L, listOf("a"), 3L) == "v1|5|3|a")
    val dv2 = call(exitNote, "decode", "v2|5|3|1|a\nb")
    check(g, "[new] decode v2 → notif true, since 3, ids a,b", prop(dv2, "getNotif") == true && prop(dv2, "getSince") == 3L && (prop(dv2, "getHostIds") as? List<*>) == listOf("a", "b"), "$dv2")
    check(g, "[new] decode v2 notif 0 → false", prop(call(exitNote, "decode", "v2|5|3|0|a"), "getNotif") == false)
    check(g, "[keep] decode v2 with a bad notif field → null", call(exitNote, "decode", "v2|5|3|x|a") == null)
    check(g, "[keep] decode v2 with too few fields → null", call(exitNote, "decode", "v2|5|3|1") == null)
    val dv1 = call(exitNote, "decode", "v1|5|3|a")
    check(g, "[keep] decode old v1 4-field marker still works (since 3)", prop(dv1, "getSince") == 3L && (prop(dv1, "getHostIds") as? List<*>) == listOf("a"))
    check(g, "[new] decode old v1 → notif unknown (null)", dv1 != null && prop(dv1, "getNotif") == null && exitNote?.first?.let { c -> try { Class.forName("$EN\$Marker").getMethod("getNotif"); true } catch (_: Throwable) { false } } == true)
    check(g, "[keep] decode old v1 3-field marker (since = savedAt)", prop(call(exitNote, "decode", "v1|7|a"), "getSince") == 7L)
    // BUG-A rows
    val mT = marker4(now - 60_000, listOf("h1", "h2"), now - 60_000, true)
    val mF = marker4(now - 60_000, listOf("h1"), now - 60_000, false)
    val mU = marker4(now - 60_000, listOf("h1"), now - 60_000, null)
    check(g, "[new] BUG-A: OTHER + granted at write + denied now → PERMISSION", decide4(mT, listOf(exit(13, now - 30_000)), now, false) == "PERMISSION|h1,h2|other", decide4(mT, listOf(exit(13, now - 30_000)), now, false))
    check(g, "[new] BUG-A: OTHER + granted at write + still granted → neutral OTHER", decide4(mT, listOf(exit(13, now - 30_000)), now, true) == "OTHER|h1,h2|other")
    check(g, "[new] BUG-A: OTHER + granted at write + grant unknown now → neutral OTHER", decide4(mT, listOf(exit(13, now - 30_000)), now, null) == "OTHER|h1,h2|other")
    // 1.2.26 C61-B2 (rev-vc73 NIT-3): a record WITH a description must also name a permission before notifications are blamed
    check(g, "[new] NIT-3b: granted at write + OTHER with an unrelated description + denied now → neutral OTHER", decide4(mT, listOf(exit4(13, now - 30_000, false, true)), now, false) == "OTHER|h1,h2|other", decide4(mT, listOf(exit4(13, now - 30_000, false, true)), now, false))
    check(g, "[new] NIT-3b: granted at write + OTHER whose description names a permission + denied now → PERMISSION", decide4(mT, listOf(exit4(13, now - 30_000, true, true)), now, false) == "PERMISSION|h1,h2|other", decide4(mT, listOf(exit4(13, now - 30_000, true, true)), now, false))
    check(g, "[new] NIT-3b: granted at write + OTHER with no description + denied now → PERMISSION (grant flip alone)", decide4(mT, listOf(exit4(13, now - 30_000, false, false)), now, false) == "PERMISSION|h1,h2|other", decide4(mT, listOf(exit4(13, now - 30_000, false, false)), now, false))
    check(g, "[new] BUG-A: OTHER + already denied at write + denied now → neutral OTHER", decide4(mF, listOf(exit(13, now - 30_000)), now, false) == "OTHER|h1|other")
    check(g, "[new] BUG-A: v1 marker (unknown) + OTHER + PermissionHelper wording + denied now → PERMISSION", decide4(mU, listOf(exit3(13, now - 30_000, true)), now, false) == "PERMISSION|h1|other")
    check(g, "[new] BUG-A: v1 marker + OTHER, no wording, denied now → neutral OTHER", decide4(mU, listOf(exit3(13, now - 30_000, false)), now, false) == "OTHER|h1|other")
    check(g, "[new] BUG-A: v1 marker + wording but granted now → neutral OTHER", decide4(mU, listOf(exit3(13, now - 30_000, true)), now, true) == "OTHER|h1|other")
    check(g, "[new] BUG-A: LOW_MEMORY (3) + grant flip → neutral OTHER (only OTHER / PERMISSION_CHANGE count)", decide4(mT, listOf(exit(3, now - 30_000)), now, false) == "OTHER|h1,h2|low_memory")
    check(g, "[new] BUG-A: user stop (10) + grant flip → no note", decide4(mT, listOf(exit(10, now - 30_000)), now, false) == "null")
    check(g, "[new] BUG-A: no record + grant flip → neutral (not_recorded)", decide4(mT, emptyList(), now, false) == "OTHER|h1,h2|not_recorded")
    check(g, "[keep] PERMISSION_CHANGE (8) → PERMISSION (3-arg decide)", decide3(marker(now - 60_000, listOf("h1")), listOf(exit(8, now - 30_000)), now) == "PERMISSION|h1|permission_change")
    check(g, "[keep] OTHER without the 1.2.26 inputs → neutral OTHER (3-arg decide)", decide3(marker(now - 60_000, listOf("h1")), listOf(exit(13, now - 30_000)), now) == "OTHER|h1|other")
    check(g, "[new] mentionsPermission: 「PermissionHelper」 / \"permission revoked\" yes; null / \"lmk\" no",
        call(exitNote, "mentionsPermission", "PermissionHelper") == true && call(exitNote, "mentionsPermission", "permission revoked") == true &&
            call(exitNote, "mentionsPermission", null) == false && call(exitNote, "mentionsPermission", "lmk") == false)
    // NIT-2 rows
    val m2 = marker(now - 10 * 60_000, listOf("h1"))
    check(g, "[new] NIT-2: records newest-first [share-provider exit (user stop, newer), marker process exit (OTHER, older)] → the older one decides (note)",
        decide3(m2, listOf(exit(10, now - 60_000), exit(13, now - 5 * 60_000)), now) == "OTHER|h1|other", decide3(m2, listOf(exit(10, now - 60_000), exit(13, now - 5 * 60_000)), now))
    check(g, "[new] NIT-2: [newer OTHER, older PERMISSION_CHANGE (the marker's process)] → PERMISSION",
        decide3(m2, listOf(exit(13, now - 60_000), exit(8, now - 5 * 60_000)), now) == "PERMISSION|h1|permission_change")
    check(g, "[keep] NIT-2: a record from before the marker is skipped, the one after it decides",
        decide3(m2, listOf(exit(8, now - 60_000), exit(13, now - 20 * 60_000)), now) == "PERMISSION|h1|permission_change")
    check(g, "[new] NIT-2: a 4-day-old marker with a fresh record → no note (marker cap 3 d)", decide3(marker(now - 96 * H, listOf("h1")), listOf(exit(13, now - 60_000)), now) == "null")
    check(g, "[keep] NIT-2: a 30 h marker with a fresh record → note (inside the cap, record < 24 h)", decide3(marker(now - 30 * H, listOf("h1")), listOf(exit(13, now - 60_000)), now) == "OTHER|h1|other")
    check(g, "[keep] NIT-2: only the first MAX_EXITS records are looked at (a 6th, older PERMISSION_CHANGE is ignored)",
        decide3(m2, listOf(exit(13, now - 5_000), exit(13, now - 6_000), exit(13, now - 7_000), exit(13, now - 8_000), exit(13, now - 9_000), exit(8, now - 9 * 60_000)), now) == "OTHER|h1|other")
    // NIT-3 rows
    check(g, "[new] NIT-3: refill 2 min after the set emptied keeps since", call(exitNote, "nextSince", 1_000L, now - 120_000, now) == 1_000L)
    check(g, "[new] NIT-3: refill 6 min after → since = now", call(exitNote, "nextSince", 1_000L, now - 360_000, now) == now)
    check(g, "[new] NIT-3: first live set (no since yet) → now", call(exitNote, "nextSince", 0L, 0L, now) == now)
    check(g, "[new] NIT-3: never emptied (emptyAt 0) → now", call(exitNote, "nextSince", 1_000L, 0L, now) == now)
    check(g, "[new] NIT-3: an emptyAt in the future (clock) → now", call(exitNote, "nextSince", 1_000L, now + 10_000, now) == now)
    val log2 = exitNote?.first?.methods?.firstOrNull { it.name == "logLine2" && it.parameterTypes.size == 5 }
    val l2 = try {
        val dm = exitNote!!.first.methods.first { it.name == "decide" && it.parameterTypes.size == 4 }
        val ex = listOf(exit3(13, now - 30_000, true))
        log2?.invoke(exitNote.second, mT, ex, dm.invoke(exitNote.second, mT, ex, now, false), now, false) as String?
    } catch (_: Throwable) { null }
    // 1.2.27 C62-B retarget (fix90 item 4): logLine2 now ends in " paired=<reason>" (the record decide judged)
    check(g, "[new] logLine2 = \"previous exit reason=other age=30s sessions=2 note=permission notif=g->d desc_perm=1 paired=other\"",
        l2 == "previous exit reason=other age=30s sessions=2 note=permission notif=g->d desc_perm=1 paired=other", "$l2")
    check(g, "[new] logLine2 names no host", l2 != null && !l2.contains("h1") && !l2.contains("h2"))
    // 1.2.27 C62-B (fix90 item 4), added row: the test phone force-stop control — newest record other, the paired (oldest after
    // the marker) record user_requested → no note, and the log line shows both
    val fs = try {
        val dm = exitNote!!.first.methods.first { it.name == "decide" && it.parameterTypes.size == 4 }
        val ex = listOf(exit3(13, now - 17_000, false), exit3(10, now - 20_000, false))
        val nt = dm.invoke(exitNote.second, mT, ex, now, true)
        Pair(nt, log2?.invoke(exitNote.second, mT, ex, nt, now, true) as String?)
    } catch (_: Throwable) { null }
    check(g, "[new] force stop then an 'other' record: no note; log reason=other … paired=user_requested",
        fs != null && fs.first == null && fs.second?.startsWith("previous exit reason=other age=17s sessions=2 note=none") == true &&
            fs.second?.endsWith(" paired=user_requested") == true, "${fs?.second}")

    // ------------------------------------------------------------------ label (BUG-B)
    g = "label"
    val uid = "7317e2f2-0647-4a9d-949e-9ac6f75bfdfd"
    check(g, "[new] HostLabels exists", labels != null)
    check(g, "[new] session name wins", call(labels, "pick", "lab box 2", "old", uid, "the server") == "lab box 2")
    check(g, "[new] no session (process death) → the saved host's name", call(labels, "pick", null, "lab box 2", uid, "the server") == "lab box 2")
    check(g, "[new] neither → the fallback word, never the id", call(labels, "pick", null, null, uid, "the server") == "the server")
    check(g, "[new] a name equal to the host id is skipped", call(labels, "pick", uid, null, uid, "伺服器") == "伺服器")
    check(g, "[new] any UUID-shaped name is skipped", call(labels, "pick", "0b1c2d3e-0000-4000-8000-123456789abc", "web-01", uid, "x") == "web-01")
    check(g, "[new] blank names are skipped", call(labels, "pick", "  ", "", uid, "x") == "x")
    check(g, "[new] looksLikeId: id yes, uuid yes, name no", call(labels, "looksLikeId", uid, uid) == true &&
        call(labels, "looksLikeId", "0B1C2D3E-0000-4000-8000-123456789ABC", "h") == true && call(labels, "looksLikeId", "prod-db", uid) == false)
    check(g, "[new] adoptWanted: ended tab + host CONNECTED under a new id → move", call(labels, "adoptWanted", true, false, "old", "new", true, null) == true)
    check(g, "[new] adoptWanted: once per returned id", call(labels, "adoptWanted", true, false, "old", "new", true, "new") == false)
    check(g, "[new] adoptWanted: tab not ended → no", call(labels, "adoptWanted", false, false, "old", "new", true, null) == false)
    check(g, "[new] adoptWanted: host session still connecting → no", call(labels, "adoptWanted", true, false, "old", "new", false, null) == false)
    check(g, "[new] adoptWanted: no live session → no", call(labels, "adoptWanted", true, false, "old", null, false, null) == false)
    check(g, "[new] adoptWanted: same id (a Retry of this one) → no", call(labels, "adoptWanted", true, false, "s", "s", true, null) == false)
    check(g, "[new] adoptWanted: closed tab → no", call(labels, "adoptWanted", true, true, "old", "new", true, null) == false)

    // ------------------------------------------------------------------ drafts (item 5)
    g = "drafts"
    val flow = try { Class.forName("com.lulabs.consolu.ui.edit.drafts.DraftFlow").getConstructor().newInstance() } catch (_: Throwable) { null }
    val draftCls = try { Class.forName("com.lulabs.consolu.ui.edit.drafts.Draft") } catch (_: Throwable) { null }
    val d = try { draftCls?.getConstructor(java.lang.Long.TYPE, String::class.java, String::class.java)?.newInstance(1L, "sha", "TEXT") } catch (_: Throwable) { null }
    val found = try { Class.forName("com.lulabs.consolu.ui.edit.drafts.DraftLoad\$Found").getConstructor(draftCls).newInstance(d) } catch (_: Throwable) { null }
    fun fm(n: String, k: Int) = flow?.javaClass?.methods?.firstOrNull { it.name == n && it.parameterTypes.size == k }
    fun kept(): String? = name(fm("getKept", 0)?.invoke(flow))
    try { fm("startLoad", 0)?.invoke(flow); fm("loaded", 1)?.invoke(flow, found) } catch (_: Throwable) { }
    check(g, "[keep] a found draft is offered", kept() == "OFFER")
    val restored = try { fm("restore", 2)?.invoke(flow, false, "sha") } catch (_: Throwable) { null }
    check(g, "[keep] Restore → LIVE, returns the draft", restored === d && kept() == "LIVE")
    val undo = fm("undoRestore", 2)
    check(g, "[new] undoRestore exists", undo != null)
    val u1 = try { undo?.invoke(flow, d, false) } catch (_: Throwable) { null }
    check(g, "[new] undoRestore refused when the text changed after the Restore (edits never thrown away)", u1 == false && kept() == "LIVE")
    val u2 = try { undo?.invoke(flow, d, true) } catch (_: Throwable) { null }
    check(g, "[new] undoRestore unchanged → OFFER again with the same draft", u2 == true && kept() == "OFFER" && prop(flow, "getOffer") === d)
    check(g, "[new] after Undo the banner offers Restore again", name(fm("banner", 2)?.invoke(flow, false, "sha")) == "RESTORE")
    val u3 = try { undo?.invoke(flow, d, true) } catch (_: Throwable) { null }
    check(g, "[new] a second Undo (not LIVE any more) → refused", u3 == false)
    check(g, "[new] after Undo the offered draft can be restored again", (try { fm("restore", 2)?.invoke(flow, false, "sha") } catch (_: Throwable) { null }) === d)

    // ------------------------------------------------------------------ strings
    g = "strings"
    fun strs(rel: String): Map<String, String> {
        val f = File(res, rel); if (!f.isFile) return emptyMap()
        val t = f.readText(); val m = LinkedHashMap<String, String>()
        Regex("""<string name="([a-z0-9_]+)">(.*?)</string>""").findAll(t).forEach { m[it.groupValues[1]] = it.groupValues[2] }
        Regex("""<plurals name="([a-z0-9_]+)">(.*?)</plurals>""", RegexOption.DOT_MATCHES_ALL).findAll(t).forEach { m["plurals:" + it.groupValues[1]] = it.groupValues[2].trim() }
        return m
    }
    val en = strs("values/fx89_strings.xml"); val zh = strs("values-zh-rTW/fx89_strings.xml")
    check(g, "[new] fx89: EN = zh-TW keys (3 strings + 1 plural)", en.isNotEmpty() && en.keys == zh.keys && en.size == 4, "${en.keys} / ${zh.keys}")
    check(g, "[new] EN fx89_ws_disconnect_cd = \"Disconnect session\"", en["fx89_ws_disconnect_cd"] == "Disconnect session")
    check(g, "[new] zh fx89_ws_disconnect_cd = 「中斷連線」", zh["fx89_ws_disconnect_cd"] == "中斷連線")
    check(g, "[new] EN plural: one \"%1\$d file has unsaved changes: %2\$s.\" + other \"%1\$d files have …\"",
        en["plurals:fx89_ws_disconnect_unsaved"]?.let { it.contains("quantity=\"one\">%1\$d file has unsaved changes: %2\$s.<") && it.contains("quantity=\"other\">%1\$d files have unsaved changes: %2\$s.<") } == true)
    check(g, "[new] zh plural other 「%1\$d 個檔案有尚未儲存的變更：%2\$s。」",
        zh["plurals:fx89_ws_disconnect_unsaved"]?.contains("quantity=\"other\">%1\$d 個檔案有尚未儲存的變更：%2\$s。<") == true)
    check(g, "[new] host fallback EN \"the server\" / zh 「伺服器」", en["fx89_host_fallback"] == "the server" && zh["fx89_host_fallback"] == "伺服器")
    check(g, "[new] undo-refused EN + zh present", en["fx89_draft_undo_edited"]?.startsWith("Not undone") == true && zh["fx89_draft_undo_edited"]?.startsWith("未復原") == true)
    val allEn = File(res, "values").listFiles()?.filter { it.name.endsWith(".xml") }?.joinToString("\n") { it.readText() } ?: ""
    val allZh = File(res, "values-zh-rTW").listFiles()?.filter { it.name.endsWith(".xml") }?.joinToString("\n") { it.readText() } ?: ""
    for (k in listOf("ed_goto_hint", "ed_goto_col_hint", "ed_goto_col_hint_alone", "p4p_ws_disconnect_unsaved"))
        check(g, "[new] unused string $k removed from EN and zh", allEn.isNotEmpty() && !allEn.contains("name=\"$k\"") && !allZh.contains("name=\"$k\""))
    check(g, "[new] no leak words in fx89 strings", en.isNotEmpty() && zh.isNotEmpty() && (en.values + zh.values).none { v -> listOf("example-" + "surname", "example-" + "owner", "example-" + "assistant", "example-" + "domain-a", "example-" + "domain-b").any { v.contains(it) } })

    // ------------------------------------------------------------------ shape
    g = "shape"
    val ws = rd("com/lulabs/consolu/ui/workspace/WorkspaceActivity.kt")
    val build = fnBody(ws, "private fun build()")
    check(g, "[new] bar: power icon button with the fx89 content description", build.contains("Controls.iconButton(c, R.drawable.ic_cl_power, getString(R.string.fx89_ws_disconnect_cd), wc(R.color.cl_ws_text))"))
    check(g, "[new] bar: it calls the confirm path closeSession(s, confirm = true)", build.contains("currentInfo()?.let { s -> closeSession(s, confirm = true) }"))
    val iF = build.indexOf("bar.action(filesBtn)"); val iD = build.indexOf("bar.action(disconnectBtn)"); val iM = build.indexOf("R.drawable.ic_cl_more")
    check(g, "[new] bar order: Files · Disconnect · ⋮", iF in 0 until iD && iD < iM, "$iF $iD $iM")
    check(g, "[new] visibility follows DisconnectRules.buttonVisible(s != null, s?.isLive == true)", ws.contains("disconnectBtn.visibility = if (DisconnectRules.buttonVisible(s != null, s?.isLive == true)) View.VISIBLE else View.GONE"))
    val cs = fnBody(ws, "private fun closeSession(")
    check(g, "[new] closeSession counts unsaved files and uses the plural line", cs.contains("WorkspaceNav.dirtyEditorNames(this, s.host.id)") && cs.contains("DisconnectRules.mustAsk(") &&
        cs.contains("R.plurals.fx89_ws_disconnect_unsaved") && cs.contains("R.string.cl_ws_disconnect_title, s.host.displayName"))
    check(g, "[keep] closeSession keeps the destructive Disconnect confirm", cs.contains("getString(R.string.cl_ws_disconnect), destructive = true) { go() }"))
    check(g, "[keep] the ⋮ menu keeps its Disconnect row", fnBody(ws, "private fun sessionMenu(").contains("MenuItem(R.drawable.ic_cl_power, getString(R.string.cl_ws_disconnect), destructive = true) { closeSession(s, confirm = true) }"))
    check(g, "[keep] Controls.iconButton is a 48 dp target", rd("com/lulabs/consolu/ui/kit/Controls.kt").let { it.contains("minimumWidth = dp(ctx, 48); minimumHeight = dp(ctx, 48)") && it.contains("layoutParams = lp(dp(ctx, 48), dp(ctx, 48))") })
    val nav = rd("com/lulabs/consolu/ui/workspace/WorkspaceNav.kt")
    check(g, "[new] WorkspaceNav.dirtyEditorNames lists every dirty file of the host", nav.contains("fun dirtyEditorNames(from: Activity, hostId: String): List<String>") &&
        // 1.2.27 C62-B RETARGET (fix90 1c): was DisconnectRules.labels(…distinct()); now UnsavedNames (same rules + Names.visible)
        nav.contains("UnsavedNames.shown(UnsavedNames.distinct(") && nav.contains("editors(from).asReversed().flatMap { it.navDirtyPaths(hostId) }.map { UnsavedNames.File(hostId, it) }"))
    val sm = rd("com/lulabs/consolu/service/SessionManager.kt")
    check(g, "[new] SessionManager records the notification grant in the marker and passes it to decide", fnBody(sm, "private fun markLive(").contains("ExitNote.encode(now, d, liveSince, notif)") &&
        fnBody(sm, "private fun exitCheck()").let { it.contains("ExitNote.decide(marker, exits, now, notifNow)") && it.contains("ExitNote.mentionsPermission(it.description)") && it.contains("!it.description.isNullOrBlank()") && it.contains("ExitNote.MAX_EXITS") })
    check(g, "[new] SessionManager notifGranted reads POST_NOTIFICATIONS on API 33+", sm.contains("private fun notifGranted(): Boolean? = if (android.os.Build.VERSION.SDK_INT >= 33)") &&
        sm.contains("app.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)"))
    check(g, "[new] SessionManager markLive: since via ExitNote.nextSince (NIT-3)", fnBody(sm, "private fun markLive(").contains("ExitNote.nextSince(liveSince, liveEmptyAt, now)"))
    val ea = rd("com/lulabs/consolu/ui/edit/EditorActivity.kt")
    check(g, "[new] newTab labels via labelFor (never `?: hostId`)", fnBody(ea, "private fun newTab(").let { it.contains("labelFor(info?.host?.displayName, hostId)") && !it.contains("displayName ?: hostId") })
    check(g, "[new] labelFor = HostLabels.pick(session, saved, id, fx89_host_fallback)", fnBody(ea, "private fun labelFor(").contains("HostLabels.pick(sessionName, saved, hostId, getString(R.string.fx89_host_fallback))"))
    check(g, "[new] rebind refreshes the tab's label from the new session", fnBody(ea, "private fun rebind(").contains("t.hostLabel = labelFor("))
    check(g, "[new] onStart listens for sessions and adopts returned ones", fnBody(ea, "override fun onStart()").let { it.contains("addListener(sessionsBack)") && it.contains("adoptReturnedSessions()") })
    check(g, "[new] onStop stops listening", fnBody(ea, "override fun onStop()").contains("removeListener(sessionsBack)"))
    check(g, "[new] adoptReturnedSessions goes through reconnect() (its checks), once per id", fnBody(ea, "private fun adoptReturnedSessions()").let { it.contains("HostLabels.adoptWanted(") && it.contains("t.adoptTriedFor = ") && it.contains("inTab(t) { quietReconnect = true; try { reconnect() } finally { quietReconnect = false } }") })
    // 1.2.26 C61-B2 (rev-vc73 NIT-4): the automatic move shows no reconnect-refused snacks (log only); a tapped Reconnect still does
    fnBody(ea, "private fun reconnect()").let { rc ->
        check(g, "[new] NIT-4: reconnect's 4 refusal snacks are all behind !quietReconnect", rc.isNotEmpty() && Regex("stage\\.snack\\(").findAll(rc).count() == 4 &&
            Regex("if \\(!quietReconnect\\) stage\\.snack\\(").findAll(rc).count() == 4, "${Regex("stage\\.snack\\(").findAll(rc).count()} / ${Regex("if \\(!quietReconnect\\) stage\\.snack\\(").findAll(rc).count()}")
        check(g, "[new] NIT-4: quiet refusals log (no host / no path)", ea.contains("private fun quietLog(why: String) { if (quietReconnect) Log.i(SealedWebView.LOG_TAG, \"editor adopt: automatic move refused (\$why), no snack\") }") &&
            rc.contains("quietLog(\"host deleted\")") && rc.contains("quietLog(\"open failed\")") && rc.contains("quietLog(\"no saved host\")"))
        check(g, "[new] NIT-4: tapped Reconnect paths still call reconnect() plainly (quiet off by default)", ea.contains("private var quietReconnect = false") && ea.contains("onAction = { reconnect() }") && ea.contains("retry = { reconnect() }"))
    }
    check(g, "[new] restoreDraft's snack offers Undo", fnBody(ea, "private fun restoreDraft()").contains("action = getString(R.string.cl_undo), onAction = { inTab(t) { undoRestoreDraft(d) } }"))
    check(g, "[new] undoRestoreDraft checks the text is unchanged before DraftFlow.undoRestore", fnBody(ea, "private fun undoRestoreDraft(").let { it.contains("ui.drafts.undoRestore(d, same)") && it.contains("s == d.text") && it.contains("R.string.fx89_draft_undo_edited") })
    // contrast + fit tools cover the new button
    val uc = File(tools, "ui_contrast.py").let { if (it.isFile) it.readText() else "" }
    check(g, "[new] ui_contrast has the fx89 Disconnect pairs (ws dark + pressed, light terminal + pressed, dialog)",
        uc.contains("fx89: ws Disconnect power icon") && uc.contains("fx89: light-terminal Disconnect power icon") && uc.contains("fx89: Disconnect dialog unsaved line"))
    check(g, "[new] fix89_barfit.py exists (360 dp bar fit)", File(tools, "fix89_barfit.py").isFile)

    println("== fix89 groups: " + groups.entries.joinToString(", ") { "${it.key} ${it.value[0]}/${it.value[0] + it.value[1]}" })
    println("== fix89 tags: " + tags.entries.joinToString(", ") { "${it.key} pass=${it.value[0]} fail=${it.value[1]}" })
    println("FIX89 RULES+SHAPE: $pass pass, $fail fail")
    if (fail > 0) System.exit(1)
}

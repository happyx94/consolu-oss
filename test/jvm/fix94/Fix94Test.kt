// Lu Labs — Consolu 1.2.31 vc78, lane C66-B: fix94 `rules` + `paths` + `shape`.
//   rev-vc77 NIT-3 / phone report 1.2.30 row 9: 「Back to Files」 on a tab's error screen finished the editor without the
//   unsaved-changes question while ANOTHER tab was dirty (up to ~5 s of its text could be lost). 1.2.31: it goes through
//   leave() (LeaveGate) like ←, carrying Files as the leave's target (leaveTo), which finish() opens once.
//   test phone 1.2.30 row 3: the Trim snackbar's Undo sat over 「Review & save」 → ui/edit/EditorSnack (the editor lifts its
//   snackbars above the bottom bar + key row; the Trim Undo ignores taps for 600 ms after the snack appears).
//   rev-vc77 NIT-1 / test phone T4 nit: the Discard close log printed the tab count BEFORE the discarded tab was dropped.
// 1.2.31 C66-B2 (rev-vc78): SHOULD-1 the close log / rememberTabsForNav count = the entries really saved (error-screen tabs
//   are never saved); NIT-1 a double tap keeps once, ✕ on the last tab and a clean Back to Hosts drop a pending leave
//   target; NIT-2 a lift change re-pads a showing snack, and the lift is clamped so Undo stays on screen (KitRules.snackLift).
// Every 1.2.31 API is reached by REFLECTION (and the wiring by source shape), so the CONTROL (vc77 sources) compiles and its
// misses are counted fails. Rows are tagged [new] (the vc77 CONTROL must fail it) or [keep] (unchanged: both pass).
package com.lulabs.consolu.fix94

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

private fun order(s: String, vararg parts: String): Boolean {
    var at = -1
    for (p in parts) { val i = s.indexOf(p, at + 1); if (i < 0 || i <= at) return false; at = i }
    return true
}

private fun obj(cls: String): Pair<Class<*>, Any?>? = try {
    val c = Class.forName(cls); c to (try { c.getField("INSTANCE").get(null) } catch (_: Throwable) { null })
} catch (_: Throwable) { null }

private fun call(o: Pair<Class<*>, Any?>?, name: String, vararg args: Any?): Any? {
    if (o == null) return null
    val m = o.first.methods.firstOrNull { it.name == name && it.parameterTypes.size == args.size } ?: return null
    return try { m.invoke(o.second, *args) } catch (_: Throwable) { null }
}

private fun enumOf(cls: String, name: String): Any? = try {
    Class.forName(cls).enumConstants.firstOrNull { (it as Enum<*>).name == name }
} catch (_: Throwable) { null }

private val es = obj("com.lulabs.consolu.ui.edit.EditorSnack")
private val kr = obj("com.lulabs.consolu.ui.common.KitRules")
private val tr = obj("com.lulabs.consolu.ui.edit.TabCloseRules")
private val lg = obj("com.lulabs.consolu.ui.files.model.LeaveGate")
private const val DLG = "com.lulabs.consolu.ui.files.model.LeaveGate\$Dialog"

/** [err] = the tab shows the error screen (ui.openError != null): saveOn never stores it (C66-B2, rev-vc78 SHOULD-1). */
private data class T(val path: String, val dirty: Boolean, val err: Boolean = false)

/** How the source wires the C66-B2 changes (read from the shape) — the sim follows the real code, so the CONTROL fails. */
private class Wiring(val viaLeave: Boolean, val countsSaved: Boolean = false, val guardFinishing: Boolean = false,
                     val xClears: Boolean = false, val navClears: Boolean = false)

/**
 * A model of 「Back to Files」 on a tab's error screen, driven by the REAL LeaveGate + TabCloseRules (reflection) and by
 * how the source wires the button ([Wiring.viaLeave] = the button calls leave(to = Files); false = the vc77 FilesEntry.open +
 * finish()). [store] = the tab set kept (error tabs never stored, as saveOn), [opened] = Files opens, [asked] = the
 * unsaved-changes question was shown, [writes] = how many times the set was written, [logged] = the close log's tabs=.
 * C66-B2: finish() is no longer guarded here (a real second finish() runs the target again), as Activity.finish isn't.
 */
private class FilesSim(val tabs: List<T>, val w: Wiring) {
    constructor(tabs: List<T>, viaLeave: Boolean) : this(tabs, Wiring(viaLeave))
    var store: List<String>? = null; var opened = 0; var asked = false; var finished = false; var leaveTo = false
    var decided = false; var broken = false; var waiting = false; var writes = 0; var logged = -1; var cleanNow = false
    private fun keep(dropDirty: Boolean) {
        decided = true; writes++
        @Suppress("UNCHECKED_CAST")
        val kept = call(tr, "keptOnClose", tabs, dropDirty, { x: Any? -> (x as T).dirty && !cleanNow }) as? List<T>
        if (kept == null) { broken = true; return }
        val saved = kept.filter { !it.err }                       // saveOn(… kept.filter { it.ui.openError == null } …)
        store = saved.map { it.path }.ifEmpty { null }
        logged = if (w.countsSaved) saved.size else kept.size     // rememberTabsForNav's return → tabs=
    }
    private fun finish() {                                       // EditorActivity.finish()
        if (call(tr, "onFinish", true, decided)?.toString() == "FOR_CLOSE") keep(false)
        if (leaveTo) { leaveTo = false; opened++ }
        finished = true
    }
    private fun dirtyNow() = !cleanNow && tabs.any { it.dirty }
    fun tap(imeUp: Boolean = false) {
        if (w.guardFinishing && finished) return                 // leave(): if (isFinishing) return
        if (!w.viaLeave) { opened++; finish(); return }          // vc77: FilesEntry.open(…); finish()
        leaveTo = true
        when (call(lg, "onLeave", false, dirtyNow(), imeUp, enumOf(DLG, "NONE"), null, false)?.toString()) {
            "FINISH" -> { keep(false); finish() }
            "SHOW_DIALOG" -> asked = true
            "WAIT_IME" -> waiting = true
            "SNACK_SAVING" -> leaveTo = false
            else -> broken = true
        }
    }
    fun tick(dirtyNow: Boolean, imeStill: Boolean, ageMs: Long) {  // discardWait.run
        if (!waiting) return
        when (call(lg, "onTick", false, dirtyNow, imeStill, ageMs, enumOf(DLG, "NONE"), finished)?.toString()) {
            "FINISH" -> { waiting = false; keep(false); finish() }
            "SHOW_DIALOG" -> { waiting = false; asked = true }
            "KEEP_WAITING" -> {}
            "DROP" -> waiting = false
            else -> broken = true
        }
    }
    fun keepEditing() { if (asked) { asked = false; leaveTo = false } }
    fun discard() { if (asked) { asked = false; keep(true); finish() } }
    fun systemBackClean() = finish()                               // later: the default finish (no leave)
    fun saveLands() { cleanNow = true }                            // the keyboard save landed (every tab clean now)
    /** ✕ on the last tab: closeTabNow → (C66-B2: leaveTo = null) → decided, cancelDiscardWait, finish(). */
    fun closeLastTab() { if (w.xClears) leaveTo = false; decided = true; waiting = false; finish() }
    /** Back to Hosts, every editor clean: rememberTabsForNav() then (C66-B2) finishForNav() = leaveTo = null + wait off + finish. */
    fun navClean() { keep(false); if (w.navClears) { leaveTo = false; waiting = false }; finish() }
}

fun main() {
    val src = File(System.getProperty("fix94.src") ?: error("-Dfix94.src"))
    fun rd(rel: String): String = File(src, rel).let { if (it.isFile) it.readText() else "" }
    val ea = rd("com/lulabs/consolu/ui/edit/EditorActivity.kt")
    val sk = rd("com/lulabs/consolu/ui/kit/Stage.kt")
    val esk = rd("com/lulabs/consolu/ui/edit/EditorSnack.kt")
    val wn = rd("com/lulabs/consolu/ui/workspace/WorkspaceNav.kt")
    val tss = rd("com/lulabs/consolu/ui/edit/TabSetStore.kt")
    val krs = rd("com/lulabs/consolu/ui/common/KitRules.kt")

    // ------------------------------------------------------------------ rules: EditorSnack (pure)
    var g = "rules"
    val guard = try { es?.first?.getField("UNDO_GUARD_MS")?.get(null) } catch (_: Throwable) { null }
        ?: try { es?.first?.getDeclaredField("UNDO_GUARD_MS")?.also { it.isAccessible = true }?.get(null) } catch (_: Throwable) { null }
    check(g, "[new] EditorSnack.UNDO_GUARD_MS = 600 (ms the Trim Undo ignores taps after the snack appears)", guard == 600L, "got $guard")
    check(g, "[new] undoArmed(shown 1000, now 1000) = false (a tap already on its way when the snack slid in)", call(es, "undoArmed", 1000L, 1000L) == false)
    check(g, "[new] undoArmed(1000, 1599) = false (599 ms)", call(es, "undoArmed", 1000L, 1599L) == false)
    check(g, "[new] undoArmed(1000, 1600) = true (600 ms: armed)", call(es, "undoArmed", 1000L, 1600L) == true)
    check(g, "[new] undoArmed(1000, 7000) = true (late Undo still works)", call(es, "undoArmed", 1000L, 7000L) == true)
    check(g, "[new] undoArmed(1000, 999) = true (a clock that went back never blocks Undo for good)", call(es, "undoArmed", 1000L, 999L) == true)
    check(g, "[new] lift(bar 132, keys 138) = 270 (the snack sits above both)", call(es, "lift", true, 132, true, 138) == 270, "got ${call(es, "lift", true, 132, true, 138)}")
    check(g, "[new] lift(bar only) = 132; lift(keys only) = 138; lift(neither) = 0",
        call(es, "lift", true, 132, false, 138) == 132 && call(es, "lift", false, 132, true, 138) == 138 && call(es, "lift", false, 132, false, 138) == 0)
    check(g, "[new] lift never goes negative (an unlaid-out view's -1 counts as 0)", call(es, "lift", true, -1, true, -5) == 0)
    // the Undo tap model: armed rule from the real EditorSnack, ignored tap keeps the snack up (Stage.Snack actionView)
    fun tapAt(ms: Long): String { val a = call(es, "undoArmed", 0L, ms) as? Boolean ?: return "<rules missing>"; return if (a) "undone" else "ignored" }
    check(g, "[new] a tap 150 ms after the Trim snack appears is ignored (the trim stays; the snack stays up)", tapAt(150) == "ignored", tapAt(150))
    check(g, "[new] a tap 700 ms after it appears undoes the trim", tapAt(700) == "undone", tapAt(700))
    check(g, "[keep] TabCloseRules.keptOnClose(3 tabs, 1 dirty, Discard) keeps 2 (the count the close log must print)",
        (call(tr, "keptOnClose", listOf(T("a", false), T("b", true), T("c", false)), true, { x: Any? -> (x as T).dirty }) as? List<*>)?.size == 2)
    // C66-B2 (rev-vc78 NIT-2): the snack lift clamp (pure, KitRules.snackLift) — Undo stays on screen
    fun sl(lift: Int, h: Int, top: Int, bot: Int, room: Int): Int? = call(kr, "snackLift", lift, h, top, bot, room) as? Int
    val room = try { kr?.first?.getField("SNACK_ACTION_ROOM_DP")?.get(null) } catch (_: Throwable) { null }
        ?: try { kr?.first?.getDeclaredField("SNACK_ACTION_ROOM_DP")?.also { it.isAccessible = true }?.get(null) } catch (_: Throwable) { null }
    check(g, "[new] KitRules.SNACK_ACTION_ROOM_DP = 72 (48 dp action + 4 dp bar padding + 12 dp margin + 8 dp)", room == 72, "got $room")
    check(g, "[new] snackLift: room to spare → the lift as asked (portrait 2400 px, IME 800, lift 270 → 270)", sl(270, 2400, 80, 800, 198) == 270, "got ${sl(270, 2400, 80, 800, 198)}")
    check(g, "[new] snackLift: landscape + IME + large text → clamped to stage − top − bottom − room (1080−60−700−198 = 122)",
        sl(400, 1080, 60, 700, 198) == 122, "got ${sl(400, 1080, 60, 700, 198)}")
    check(g, "[new] snackLift: no room at all → 0 (never negative); a negative lift → 0", sl(400, 900, 60, 700, 198) == 0 && sl(-5, 2400, 80, 800, 198) == 0)
    check(g, "[new] snackLift: stage not laid out (height 0) → the lift unclamped", sl(270, 0, 80, 800, 198) == 270)
    // the rule's promise, over a grid (DPR 2.75, 393×870 dp phone both ways, IME 0/260/300 dp, lift 0..300 dp): the Undo's
    // top edge (stage − bottom − lift − 12 dp margin − 4 dp padding − 48 dp) never goes above the status bar while any
    // room is left; with no room the lift is 0
    var gridBad = 0; var gridN = 0
    if (sl(1, 1000, 0, 0, 0) != null) for (hDp in listOf(870, 393, 360, 320)) for (ime in listOf(0, 260, 300)) for (liftDp in 0..300 step 10) {
        val d = 2.75; fun px(v: Int) = (v * d).toInt()
        val h = px(hDp); val top = px(24); val bot = px(ime + 24); val rm = px(72)
        val l = sl(px(liftDp), h, top, bot, rm)!!
        gridN++
        val undoTop = h - bot - l - px(12) - px(4) - px(48)
        if (l < 0 || l > px(liftDp) || (h - top - bot - rm >= 0 && undoTop < top)) gridBad++
    }
    check(g, "[new] snackLift grid: Undo stays below the status bar in every case with room ($gridN cases)", gridN > 0 && gridBad == 0, "bad $gridBad of $gridN")

    // ------------------------------------------------------------------ paths: 「Back to Files」 on a tab's error screen
    g = "paths"
    val esb = fnBody(ea, "private fun emptyState(")
    val viaLeave = esb.contains("leave(to = { FilesEntry.open(this, sid, path) })")
    val oneDirty = listOf(T("/t/bad.conf", false), T("/t/j2.sh", true), T("/t/mv.sh", false))
    val clean = listOf(T("/t/bad.conf", false), T("/t/j2.sh", false))
    var s = FilesSim(oneDirty, viaLeave).also { it.tap() }
    check(g, "[new] another tab dirty → 「Back to Files」 asks the unsaved-changes question (vc77 finished without it)",
        s.asked && !s.finished && s.opened == 0 && !s.broken, "asked=${s.asked} finished=${s.finished} opened=${s.opened}")
    s = FilesSim(oneDirty, viaLeave).also { it.tap(); it.keepEditing(); it.systemBackClean() }
    check(g, "[new] → Keep editing: the editor stays; the Files target is dropped (a later plain close doesn't open Files)",
        s.opened == 0 && s.store == oneDirty.map { it.path } && !s.broken && viaLeave, "opened=${s.opened} store=${s.store}")
    s = FilesSim(oneDirty, viaLeave).also { it.tap(); it.discard() }
    check(g, "[new] → Discard: Files opens once; the set is kept without the discarded tab",
        s.opened == 1 && s.finished && s.store == listOf("/t/bad.conf", "/t/mv.sh") && viaLeave, "opened=${s.opened} store=${s.store}")
    s = FilesSim(oneDirty, viaLeave).also { it.tap(imeUp = true); it.tick(false, false, 300) }
    check(g, "[new] keyboard up + dirty: the leave waits; the save lands (clean) → finish → Files opens once",
        s.opened == 1 && s.finished && s.store == oneDirty.map { it.path } && viaLeave, "opened=${s.opened} store=${s.store}")
    s = FilesSim(oneDirty, viaLeave).also { it.tap(imeUp = true); it.tick(true, false, 300) }
    check(g, "[new] keyboard up + still dirty after the wait: the question, not a finish",
        s.asked && !s.finished && s.opened == 0 && viaLeave, "asked=${s.asked} finished=${s.finished}")
    s = FilesSim(clean, viaLeave).also { it.tap() }
    check(g, "[keep] every tab clean: straight to Files, the set kept once (as before)",
        s.opened == 1 && s.finished && s.store == clean.map { it.path } && !s.asked && !s.broken, "opened=${s.opened} store=${s.store}")

    // C66-B2 (rev-vc78): the sims follow the source's wiring (shape), so the vc77 CONTROL fails these rows
    val lv0 = fnBody(ea, "private fun leave(")
    val navB = fnBody(ea, "internal fun rememberTabsForNav(")
    val wire = Wiring(viaLeave,
        countsSaved = navB.contains("saved += TabSetStore.saveOn(") && navB.contains("return saved") && !navB.contains("return keptCount"),
        guardFinishing = order(lv0, "if (isFinishing) return", "val now = SystemClock.uptimeMillis()"),
        xClears = fnBody(ea, "private fun closeTabNow(t: Tab)").contains("if (tabs.size == 1) leaveTo = null"),
        navClears = wn.contains("eds.forEach { it.rememberTabsForNav(); it.finishForNav() }") &&
            order(fnBody(ea, "internal fun finishForNav()"), "leaveTo = null", "cancelDiscardWait()", "finish()"))
    // SHOULD-1: A dirty, B on the error screen, C clean → Back to Files on B → the question → Discard
    val withErr = listOf(T("/t/a.sh", true), T("/t/bad.conf", false, err = true), T("/t/c.sh", false))
    s = FilesSim(withErr, wire).also { it.tap(); it.discard() }
    check(g, "[new] error tab + Discard (rev-vc78 B1): Files opens once, only C comes back, and the log says tabs=1 (= what was saved)",
        s.asked.not() && s.opened == 1 && s.store == listOf("/t/c.sh") && s.logged == 1 && s.writes == 1 && !s.broken,
        "opened=${s.opened} store=${s.store} logged=${s.logged} writes=${s.writes}")
    s = FilesSim(withErr, wire).also { it.tap(); it.keepEditing(); it.tap() }
    check(g, "[new] error tab: Keep editing → the editor stays (A still dirty), then 「Back to Files」 again → the question again (B1b)",
        s.asked && !s.finished && s.opened == 0 && s.store == null && viaLeave, "asked=${s.asked} opened=${s.opened}")
    // NIT-1a: double tap with every tab clean
    s = FilesSim(clean, wire).also { it.tap(); it.tap() }
    check(g, "[new] double tap on 「Back to Files」 (all clean): the set is written once and Files opens once",
        s.writes == 1 && s.opened == 1 && s.store == clean.map { it.path } && !s.broken, "writes=${s.writes} opened=${s.opened}")
    // NIT-1b: the keyboard wait, then ✕ on the last tab
    val one = listOf(T("/t/j2.sh", true))
    s = FilesSim(one, wire).also { it.tap(imeUp = true); it.closeLastTab(); it.tick(false, false, 300) }
    check(g, "[new] keyboard wait, then ✕ on the last tab: the editor closes, Files does NOT open, nothing kept",
        viaLeave && s.opened == 0 && s.finished && s.store == null && !s.broken, "opened=${s.opened} store=${s.store}")
    // NIT-1b: the keyboard wait, the save lands, then a clean Back to Hosts
    s = FilesSim(one, wire).also { it.tap(imeUp = true); it.saveLands(); it.navClean(); it.tick(false, false, 300) }
    check(g, "[new] keyboard wait, then a clean Back to Hosts: the set kept once, Files does NOT open (Hosts does)",
        viaLeave && s.opened == 0 && s.finished && s.writes == 1 && s.store == one.map { it.path } && !s.broken,
        "opened=${s.opened} writes=${s.writes} store=${s.store}")

    // ------------------------------------------------------------------ shape: EditorActivity / Stage wiring
    g = "shape"
    check(g, "[keep] EditorActivity.kt + Stage.kt read", ea.length > 100000 && sk.length > 20000)
    check(g, "[new] EditorSnack.kt exists and imports no android.*", esk.isNotEmpty() && !esk.contains("import android."))
    check(g, "[new] 「Back to Files」 goes through leave(to = Files); the direct FilesEntry.open(…); finish() is gone",
        viaLeave && !esb.contains("FilesEntry.open(this, session.sessionId, session.path); finish()"))
    val lv = fnBody(ea, "private fun leave(")
    check(g, "[new] leave(to): the target is set after dialogState() and before the LeaveGate decision",
        ea.contains("private fun leave(to: (() -> Unit)? = null)") && order(lv, "val dlg = dialogState()", "leaveTo = to", "when (LeaveGate.onLeave("))
    check(g, "[new] leave: 「Saving…」 (no leave) drops the target", lv.contains("LeaveGate.Action.SNACK_SAVING -> { leaveTo = null; stage.snack(getString(R.string.cl_saving)) }"))
    val fin = fnBody(ea, "override fun finish()")
    check(g, "[new] finish(): keeps the set, then runs the leave target once (cleared first, in a try), then super.finish()",
        order(fin, "rememberTabsForBack(TabCloseRules.dropDirtyOnDefault(), via = \"finish\")", "leaveTo?.let { go -> leaveTo = null; try { go() }", "super.finish()"))
    val sd = fnBody(ea, "private fun showDiscard(")
    check(g, "[new] the question's Keep editing drops the target", sd.contains("action(getString(R.string.cl_keep_editing)) { leaveTo = null }"))
    check(g, "[new] the question dismissed without a finish drops the target", sd.contains("if (!isFinishing) leaveTo = null"))
    check(g, "[new] a question that vanished unanswered (dialogState null-out) drops the target",
        fnBody(ea, "private fun dialogState()").contains("discardDlg = null; discardReasserted = false; leaveTo = null; return LeaveGate.Dialog.NONE"))
    check(g, "[new] Disconnect (closeForLastSession) and Back to Hosts → Discard (discardForNav) never run a leave target",
        fnBody(ea, "internal fun closeForLastSession()").contains("leaveTo = null") && fnBody(ea, "internal fun discardForNav()").contains("leaveTo = null"))
    check(g, "[new] Back to Hosts, all clean (C66-B2): WorkspaceNav calls finishForNav(), which drops the target and the wait before finish()",
        wire.navClears)
    check(g, "[new] ✕ on the last tab drops a pending leave target before its finish() (C66-B2), fix93's pinned line intact",
        order(fnBody(ea, "private fun closeTabNow(t: Tab)"), "if (tabs.size == 1) leaveTo = null",
            "if (tabs.size == 1) { closeTabsDecided = true; inTab(t) { cleanDraft() }; cancelDiscardWait(); back.disable(); finish(); return }"))
    check(g, "[new] leave() starts with `if (isFinishing) return` (C66-B2: a double tap keeps once, opens Files once)", wire.guardFinishing)
    check(g, "[new] leaveTo field", ea.contains("private var leaveTo: (() -> Unit)? = null"))
    val nav = fnBody(ea, "internal fun rememberTabsForNav(")
    check(g, "[new] rememberTabsForNav still computes the post-Discard count via TabCloseRules.keptOnClose (logged as afterDiscard=)",
        ea.contains("internal fun rememberTabsForNav(dropDirty: Boolean = false): Int") && nav.contains("val keptCount = TabCloseRules.keptOnClose(tabs, dropDirty) { it.ui.dirty }.size") &&
            nav.contains("tabs=\${tabs.size} afterDiscard=\$keptCount saved=\$saved") && nav.contains("if (!hasTab) return 0"))
    check(g, "[new] rememberTabsForNav returns the count of entries SAVED (C66-B2, rev-vc78 SHOULD-1): summed from saveOn, after the openError filter",
        wire.countsSaved && order(nav, "var saved = 0", "saved += TabSetStore.saveOn(this, hostId, bound, recent, kept.filter { it.ui.openError == null }.map { t ->", "return saved"))
    check(g, "[new] TabSetStore.put returns what it stored (0 when the set is empty or the binding moved), saveOn hands it back",
        tss.contains("check: Boolean, expect: String?): Int {") && tss.contains("return if (n.isEmpty() || ep == null) 0 else n.size") &&
            tss.contains("fun saveOn(ctx: Context, hostId: String, expect: String?, recent: List<String>, set: List<TabSet.Entry>, sessionId: String?) =\n        put("))
    val rb = fnBody(ea, "private fun rememberTabsForBack(")
    check(g, "[new] the close log prints the saved count (tabs=\$kept = rememberTabsForNav's return: after the Discard drop and the error-tab filter)",
        order(rb, "try { kept = rememberTabsForNav(dropDirty) } catch (e: Exception)", "\"editor close keeps the tab set: via=\$via dropDirty=\$dropDirty tabs=\$kept\""))
    val usl = fnBody(ea, "private fun updateSnackLift()")
    check(g, "[new] updateSnackLift: EditorSnack.lift(bottom, keys) → stage.snackLiftPx",
        usl.contains("EditorSnack.lift(bottom.visibility == View.VISIBLE, bottom.height, keys.visibility == View.VISIBLE, keys.height + dp(this, 2))") &&
            usl.contains("stage.snackLiftPx = lift"))
    check(g, "[new] the editor column re-lifts on every layout", ea.contains("col.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> updateSnackLift() }"))
    val ot = fnBody(ea, "override fun onTrimmed(lines: Int, cont: Int, scope: String, esc: Int") // 1.2.34 C69-F: prefix (5-arg + held now)
    check(g, "[new] onTrimmed: lift first, then the Undo snack with actionArmed = EditorSnack.undoArmed(shownAt, now)",
        order(ot, "updateSnackLift()", "val shownAt = SystemClock.uptimeMillis()", "stage.snack(say, getString(R.string.ed_undo)", "actionArmed = { EditorSnack.undoArmed(shownAt, SystemClock.uptimeMillis()) }"))
    val sn = fnBody(sk, "fun snack(message: CharSequence")
    check(g, "[new] Stage.snack takes actionArmed (before onGone) and hands it to the Snack",
        order(sk, "onAction2: (() -> Unit)? = null,\n              actionArmed: (() -> Boolean)? = null,\n              onGone: ((acted: Boolean) -> Unit)? = null)") &&
            sn.contains("Snack(this, message, action, onAction, onGone, action2, onAction2, actionArmed)"))
    check(g, "[new] the Snack's main action honours actionArmed (an unarmed tap is ignored, the snack stays up)",
        sk.contains("Ui.clickable(this, 12f) { if (armed?.invoke() != false) { acted = true; run(); hide(true) } }") &&
            Regex("""actionView\(action!?!?, R\.color\.cl_snack_action, actionArmed\)""").findAll(sk).count() == 2)
    // keep: the old pins stay
    check(g, "[keep] leave(): FINISH keeps the set (fix41)", ea.contains("LeaveGate.Action.FINISH -> { cancelDiscardWait(); rememberTabsForBack(); finish() }"))
    check(g, "[keep] leave tick: FINISH keeps the set (fix41)", ea.contains("LeaveGate.Tick.FINISH -> { cancelDiscardWait(); rememberTabsForBack(); finish() }"))
    check(g, "[keep] Discard: rememberTabsForBack(dropDirty = true) → cleanDraft → finish (fix90 item 2)", order(sd, "rememberTabsForBack(dropDirty = true)", "cleanDraft()", "finish()"))
    check(g, "[keep] rememberTabsForNav filters by DiscardRules.kept(all0, dropDirty)", nav.contains("val all = DiscardRules.kept(all0, dropDirty) { it.ui.dirty }"))
    check(g, "[keep] 「Back to Files」 still opens Files itself (nav03 REORDER_TO_FRONT entry)", esb.contains("FilesEntry.open(this, "))
    check(g, "[keep] onTrimmed keeps the Replace-all Undo arm (replaceUndoOk)", ot.contains("EditorBack.replaceUndoOk(active.id == arm.tab, arm.changes, ui.editing)"))
    check(g, "[keep] Stage.snack: onGone is still the last parameter (HostSnacks' trailing lambda)", sn.isNotEmpty() && Regex("""onGone: \(\(acted: Boolean\) -> Unit\)\? = null\) \{""").containsMatchIn(sk))
    check(g, "[keep] the snack slides up above Stage.snackLiftPx", sk.contains("+ stage.snackLiftPx)") || sk.contains("KitRules.snackLift(stage.snackLiftPx, stage.height"))
    // C66-B2 (rev-vc78 NIT-2)
    check(g, "[new] Stage.snackLiftPx is a property whose setter re-pads a showing snack (posted), via reSnack()",
        sk.contains("var snackLiftPx = 0\n        set(v) { if (field != v) { field = v; if (snack != null) post { reSnack() } } }") &&
            sk.contains("private fun reSnack() { val i = lastInsets ?: return; snack?.applyInsets(i) }"))
    check(g, "[new] Stage re-pads the snack when its height changes (rotation / window resize: the clamp uses it)",
        order(fnBody(sk, "override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int)"), "super.onSizeChanged(w, h, oldw, oldh)", "if (h != oldh) post { reSnack() }"))
    val ai = fnBody(sk, "    fun applyInsets(insets: WindowInsets) {\n        val i = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.ime())\n        // 1.2.31 C66-B2")
    check(g, "[new] Snack.applyInsets pads with KitRules.snackLift(lift, stage height, top, bottom, SNACK_ACTION_ROOM_DP)",
        ai.contains("KitRules.snackLift(stage.snackLiftPx, stage.height, i.top, Math.max(i.bottom, 0),") &&
            ai.contains("KitRules.SNACK_ACTION_ROOM_DP))") && ai.contains("setPadding(i.left, 0, i.right, Math.max(i.bottom, 0) + lift)"))
    check(g, "[new] KitRules.kt still imports no android.*", krs.contains("fun snackLift(") && !krs.contains("import android."))

    // ------------------------------------------------------------------ hygiene
    g = "hygiene"
    val leaks = listOf("example-" + "surname", "example-" + "owner", "example-" + "family", "example-" + "assistant ", "example-" + "domain-a", "example-" + "domain-b")
    check(g, "[keep] no personal names in EditorActivity.kt / Stage.kt", ea.isNotEmpty() && sk.isNotEmpty() && leaks.none { ea.contains(it) || sk.contains(it) })
    check(g, "[new] no personal names in EditorSnack.kt", esk.isNotEmpty() && leaks.none { esk.contains(it) })
    check(g, "[keep] no personal names in KitRules.kt / TabSetStore.kt / WorkspaceNav.kt", krs.isNotEmpty() && tss.isNotEmpty() && wn.isNotEmpty() &&
        leaks.none { krs.contains(it) || tss.contains(it) || wn.contains(it) })

    println("== fix94 groups: " + groups.entries.joinToString(", ") { "${it.key} ${it.value[0]}/${it.value[0] + it.value[1]}" })
    println("== fix94 tags: " + tags.entries.joinToString(", ") { "${it.key} pass=${it.value[0]} fail=${it.value[1]}" })
    println("FIX94 RULES+PATHS+SHAPE: $pass pass, $fail fail")
    System.exit(if (fail == 0) 0 else 1)
}

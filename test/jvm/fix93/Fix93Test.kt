// Lu Labs — Consolu 1.2.30 vc77, lane C65-B: fix93 `rules` + `paths` + `shape`.
//   The test phone 1.2.29 round (phone report 1.2.29, "NEW candidate bug", 15:36 / 15:41 UTC Nov 25): open j2.sh + goto.conf +
//   mv.sh (no edits) → system Back → reopen the Editor → 2 tabs, not 3. The system-Back closes logged no "tab set kept for
//   Back to Hosts"; every toolbar ← close did. Cause: the editor's BackHandle registers only while backWanted() (dirty or
//   find open), so a clean system Back took Android's own finish() without rememberTabsForBack, and onStop skipped its
//   keep because isFinishing.
//   1.2.30: ui/edit/TabCloseRules + EditorActivity.finish()/onStop/onDestroy keep the set on every close path exactly once;
//   a close path that decided the set itself (leave, Discard, Back to Hosts, the last session, ✕ on the last tab) marks it.
// Every 1.2.30 API is reached by REFLECTION, so the CONTROL (vc76 sources) compiles and its misses are counted fails.
// Each row is tagged [new] (1.2.30 behaviour: the vc76 CONTROL must fail it) or [keep] (unchanged: both pass).
package com.lulabs.consolu.fix93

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

private val tr = obj("com.lulabs.consolu.ui.edit.TabCloseRules")
private val dr = obj("com.lulabs.consolu.ui.edit.DiscardRules")

private fun k(name: String, vararg a: Any?): String? = call(tr, name, *a)?.toString()

/** [err] = the tab is on the error screen: saveOn never stores it (1.2.31 C66-B2, rev-vc78 SHOULD-1; the sim filters as the save does). */
private data class T(val path: String, val dirty: Boolean, val err: Boolean = false)

/**
 * A model of one EditorActivity close, driven by the REAL TabCloseRules (reflection). [store] = what TabSetStore holds for
 * the host (null = nothing kept). Each method mirrors the activity code it names. Returns null when the rules are missing.
 */
private class Sim(val tabs: List<T>) {
    var decided = false; var finishing = false; var store: List<String>? = null; var broken = false
    val vias = ArrayList<String>()                      // 1.2.31 C66-B (rev-vc77 NIT-1): which hook kept the set, in order
    var leaveTo: String? = null; val opened = ArrayList<String>() // 1.2.31 C66-B: leave(to = …) / finish() runs it once
    private fun keep(dropDirty: Boolean, via: String = "nav") { // rememberTabsForNav (sets decided, filters by DiscardRules)
        vias.add(via)
        decided = true
        @Suppress("UNCHECKED_CAST")
        val kept = call(tr, "keptOnClose", tabs, dropDirty, { x: Any? -> (x as T).dirty }) as? List<T>
        if (kept == null) { broken = true; return }
        store = kept.filter { !it.err }.map { it.path }.ifEmpty { null } // saveOn(… kept.filter { it.ui.openError == null } …)
    }
    fun leaveFinish(to: String? = null) { leaveTo = to; keep(false, "leave") } // leave(to) → LeaveGate FINISH → rememberTabsForBack()
    fun discard() = keep(true)                          // showDiscard / afterEditorCheck Discard → rememberTabsFor…(dropDirty = true)
    fun navKeep() = keep(false)                         // WorkspaceNav.afterEditorCheck clean → rememberTabsForNav()
    fun lastSession() = keep(false)                     // closeForLastSession → rememberTabsForNav()
    fun closeLastTab() { decided = true }               // ✕ on the last tab: nothing kept (as before)
    fun discardForNav() { decided = true }
    fun finish() {                                      // override fun finish()
        when (k("onFinish", true, decided)) { "FOR_CLOSE" -> keep(false, "finish"); "NONE" -> {}; else -> broken = true }
        leaveTo?.let { opened.add(it); leaveTo = null }  // 1.2.31: the leave's target opens once, before super.finish()
        finishing = true
    }
    fun finishNoHook() { finishing = true }             // finishAndRemoveTask etc. (skips the overridable finish())
    fun stop() {
        when (k("onStop", true, finishing, decided)) {
            "FOR_RETURN" -> { val d = decided; keep(false, "stop-return"); decided = d }
            "FOR_CLOSE" -> keep(false, "stop")
            "NONE" -> {}
            else -> broken = true
        }
    }
    fun start() { if (!finishing) store = null }        // onStart forgets onStop's keep (stopKeptHosts)
    fun destroy() { when (k("onDestroy", true, finishing, decided)) { "FOR_CLOSE" -> keep(false, "destroy"); "NONE" -> {}; else -> broken = true } }
    fun result(): List<String>? = if (broken) listOf("<rules missing>") else store
}

fun main() {
    val src = File(System.getProperty("fix93.src") ?: error("-Dfix93.src"))
    fun rd(rel: String): String = File(src, rel).let { if (it.isFile) it.readText() else "" }

    // ------------------------------------------------------------------ rules: TabCloseRules (pure)
    var g = "rules"
    check(g, "[new] onFinish(tab, undecided) = FOR_CLOSE (Android's own Back / predictive back / Back to Files)", k("onFinish", true, false) == "FOR_CLOSE", "got ${k("onFinish", true, false)}")
    check(g, "[new] onFinish(tab, decided) = NONE (leave, Discard, Back to Hosts, last session, ✕ last tab kept it)", k("onFinish", true, true) == "NONE")
    check(g, "[new] onFinish(no tab) = NONE (onCreate's early finish)", k("onFinish", false, false) == "NONE")
    check(g, "[new] onStop(not finishing) = FOR_RETURN (kept for a process kill, as fix88)", k("onStop", true, false, false) == "FOR_RETURN")
    check(g, "[new] onStop(not finishing, decided) = FOR_RETURN (a pending last-session close still keeps for a kill)", k("onStop", true, false, true) == "FOR_RETURN")
    check(g, "[new] onStop(finishing, undecided) = FOR_CLOSE (was: skipped because isFinishing)", k("onStop", true, true, false) == "FOR_CLOSE")
    check(g, "[new] onStop(finishing, decided) = NONE (no second keep, never over a Discard)", k("onStop", true, true, true) == "NONE")
    check(g, "[new] onStop(no tab) = NONE", k("onStop", false, true, false) == "NONE" && k("onStop", false, false, false) == "NONE")
    check(g, "[new] onDestroy(finishing, undecided) = FOR_CLOSE (last chance, before the sessions close)", k("onDestroy", true, true, false) == "FOR_CLOSE")
    check(g, "[new] onDestroy(finishing, decided) = NONE", k("onDestroy", true, true, true) == "NONE")
    check(g, "[new] onDestroy(recreate: not finishing) = NONE (RETAINED hands the tabs over)", k("onDestroy", true, false, false) == "NONE")
    check(g, "[new] dropDirtyOnDefault() = false (only a Discard answer drops dirty tabs)", call(tr, "dropDirtyOnDefault") == false)
    check(g, "[keep] DiscardRules.keepTab(dirty, discarded) = false; clean or not discarded = true",
        call(dr, "keepTab", true, true) == false && call(dr, "keepTab", false, true) == true && call(dr, "keepTab", true, false) == true)

    // ------------------------------------------------------------------ paths: every close path, 3 tabs (test phone repro files)
    g = "paths"
    val clean = listOf(T("/t/j2.sh", false), T("/t/goto.conf", false), T("/t/mv.sh", false))
    val oneDirty = listOf(T("/t/j2.sh", false), T("/t/goto.conf", true), T("/t/mv.sh", false))
    val all3 = clean.map { it.path }
    fun run(tabs: List<T>, steps: (Sim) -> Unit): List<String>? = Sim(tabs).also(steps).result()
    // 1.2.31 C66-B (rev-vc77 NIT-1): rows 1–3 were three identical finish → stop → destroy sims. Now: (1) system Back and
    // the predictive back gesture (both reach Android's default finish(); finishAfterTransition calls the same finish())
    // keep the set in finish() itself, ONCE; (2) a finish whose stop came first — the onStop kill keep doesn't count,
    // finish() keeps; (3) 「Back to Files」 goes through leave() (fix94): kept once by the leave, Files opened once by
    // finish(), nothing kept again.
    // 1. the test phone repro: clean, system Back / predictive back (BackHandle disabled → Activity default → finish) → stop → destroy
    var s1 = Sim(clean).also { it.finish(); it.stop(); it.destroy() }
    check(g, "[new] system Back / predictive back on a CLEAN editor (default finish) keeps all 3 tabs, once, in finish() (test phone, 1.2.29: 2 came back)",
        s1.result() == all3 && s1.vias == listOf("finish"), "got ${s1.result()} via ${s1.vias}")
    // 2. stopped first, then the default finish
    s1 = Sim(clean).also { it.stop(); it.finish(); it.destroy() }
    check(g, "[new] stop (kill keep) then default finish: finish() still keeps the set (the kill keep is no close)",
        s1.result() == all3 && s1.vias == listOf("stop-return", "finish"), "got ${s1.result()} via ${s1.vias}")
    // 3. "Back to Files" (error screen button; 1.2.31: leave(to = Files) → FINISH → finish() runs the target)
    s1 = Sim(clean).also { it.leaveFinish("files"); it.finish(); it.stop(); it.destroy() }
    check(g, "[new] \"Back to Files\" (leave → finish) keeps the set once and opens Files once",
        s1.result() == all3 && s1.vias == listOf("leave") && s1.opened == listOf("files"), "got ${s1.result()} via ${s1.vias} opened ${s1.opened}")
    var r: List<String>?
    // 4. finishAndRemoveTask-like finish (no overridable finish()): onStop while finishing keeps it
    r = run(clean) { it.finishNoHook(); it.stop(); it.destroy() }
    check(g, "[new] a finish that skips finish(): onStop(isFinishing) keeps the set", r == all3, "got $r")
    // 5. only onDestroy sees the finish (stop already ran before the finish). 1.2.31 C66-B (rev-vc77 NIT-1): no start() —
    // a stopped screen the system closes never starts again; the vias prove onDestroy (not the kill keep) kept the close.
    s1 = Sim(clean).also { it.stop(); it.finishNoHook(); it.destroy() }
    check(g, "[new] finish after onStop (stopped screen closed by the system): onDestroy keeps the set",
        s1.result() == all3 && s1.vias == listOf("stop-return", "destroy"), "got ${s1.result()} via ${s1.vias}")
    // 6. stop → start (screen came back; onStart forgets the kill keep) → system Back
    r = run(clean) { it.stop(); it.start(); it.finish(); it.stop(); it.destroy() }
    check(g, "[new] background + return, then system Back: the set is kept again (the kill keep doesn't count as the close)", r == all3, "got $r")
    // 7. toolbar ← clean: LeaveGate FINISH → rememberTabsForBack → finish
    r = run(clean) { it.leaveFinish(); it.finish(); it.stop(); it.destroy() }
    check(g, "[new] toolbar ← (clean): kept once, finish() doesn't keep again (decided)", r == all3 && Sim(clean).let { s -> s.leaveFinish(); k("onFinish", true, s.decided) == "NONE" }, "got $r")
    // 8. system Back with changes → Discard: the dirty tab stays gone through finish/stop/destroy
    r = run(oneDirty) { it.discard(); it.finish(); it.stop(); it.destroy() }
    check(g, "[new] system Back with changes → Discard: goto.conf stays out (finish/stop/destroy never re-add it)", r == listOf("/t/j2.sh", "/t/mv.sh"), "got $r")
    // 9. Back to Hosts → Discard (afterEditorCheck: rememberTabsForNav(dropDirty = true); discardForNav → finish)
    r = run(oneDirty) { it.discard(); it.discardForNav(); it.finish(); it.stop(); it.destroy() }
    check(g, "[new] Back to Hosts → Discard: the discarded tab never comes back", r == listOf("/t/j2.sh", "/t/mv.sh"), "got $r")
    // 10. discardForNav alone (caller didn't keep): finish must not keep the dirty tab
    r = run(oneDirty) { it.discardForNav(); it.finish(); it.stop(); it.destroy() }
    check(g, "[new] discardForNav marks the close decided: nothing re-kept with the discarded tab", r == null, "got $r")
    // 11. Back to Hosts clean
    r = run(clean) { it.navKeep(); it.finish(); it.stop(); it.destroy() }
    check(g, "[new] Back to Hosts (clean): kept once", r == all3, "got $r")
    // 12. Disconnect = the host's last session (closeForLastSession keeps all, drafts stay)
    r = run(oneDirty) { it.lastSession(); it.stop(); it.finish(); it.stop(); it.destroy() }
    check(g, "[new] finish from Disconnect (last session): every tab kept incl. the unsaved one (its draft stays)", r == oneDirty.map { it.path }, "got $r")
    // 13. ✕ on the last tab: nothing kept, as before
    r = run(listOf(T("/t/j2.sh", false))) { it.closeLastTab(); it.finish(); it.stop(); it.destroy() }
    check(g, "[new] ✕ on the last tab: finish() keeps nothing (the user closed it)", r == null, "got $r")
    // 14. process kill while stopped (best effort): onStop not finishing keeps it
    r = run(clean) { it.stop() }
    check(g, "[new] process kill while stopped: onStop's keep holds all 3", r == all3, "got $r")
    // 15. recreate (theme / language): nothing written
    r = run(clean) { it.destroy() }
    check(g, "[new] recreate (onDestroy not finishing): nothing kept, RETAINED carries the tabs", r == null, "got $r")
    // 16. system Back with changes, keyboard down, LeaveGate FINISH after save (clean by then) — same as ←
    r = run(clean) { it.leaveFinish(); it.finish(); it.destroy() }
    check(g, "[new] system Back with the BackHandle on (leave → FINISH) keeps the set once", r == all3, "got $r")
    // 17. 1.2.31 C66-B2 (rev-vc78 SHOULD-1): a tab on the error screen is never in the kept set, whichever path keeps it
    val withErr = listOf(T("/t/j2.sh", false), T("/t/bad.conf", false, err = true), T("/t/mv.sh", false))
    r = run(withErr) { it.finish(); it.stop(); it.destroy() }
    val r2 = run(withErr) { it.navKeep(); it.finish() }
    check(g, "[keep] an error-screen tab is never kept (model filters openError like saveOn): default finish and Back to Hosts",
        r == listOf("/t/j2.sh", "/t/mv.sh") && r2 == listOf("/t/j2.sh", "/t/mv.sh"), "got $r / $r2")

    // ------------------------------------------------------------------ shape: EditorActivity wires the rules
    g = "shape"
    val ea = rd("com/lulabs/consolu/ui/edit/EditorActivity.kt")
    val trk = rd("com/lulabs/consolu/ui/edit/TabCloseRules.kt")
    check(g, "[keep] EditorActivity.kt read", ea.length > 100000)
    check(g, "[new] TabCloseRules.kt exists and imports no android.*", trk.isNotEmpty() && !trk.contains("import android."))
    val fin = fnBody(ea, "override fun finish()")
    check(g, "[new] EditorActivity overrides finish(): TabCloseRules.onFinish → rememberTabsForBack(…, via = \"finish\") BEFORE super.finish()",
        order(fin, "TabCloseRules.onFinish(hasTab, closeTabsDecided) == TabCloseRules.Keep.FOR_CLOSE", "rememberTabsForBack(TabCloseRules.dropDirtyOnDefault(), via = \"finish\")", "super.finish()"))
    val stop = fnBody(ea, "override fun onStop()")
    check(g, "[new] onStop: TabCloseRules.onStop(hasTab, isFinishing, closeTabsDecided)", stop.contains("when (TabCloseRules.onStop(hasTab, isFinishing, closeTabsDecided))"))
    check(g, "[new] onStop FOR_CLOSE → rememberTabsForBack(…, via = \"stop\")", stop.contains("TabCloseRules.Keep.FOR_CLOSE -> rememberTabsForBack(TabCloseRules.dropDirtyOnDefault(), via = \"stop\")"))
    check(g, "[new] onStop FOR_RETURN: the kill keep restores closeTabsDecided (it is no close)",
        order(stop, "TabCloseRules.Keep.FOR_RETURN ->", "val decided = closeTabsDecided", "rememberTabsForNav(); stopKeptHosts =", "closeTabsDecided = decided"))
    check(g, "[new] onStop no longer skips the keep while finishing (the old `hasTab && !isFinishing` gate is gone)", stop.isNotEmpty() && !stop.contains("if (hasTab && !isFinishing) try"))
    val od = fnBody(ea, "override fun onDestroy()")
    check(g, "[new] onDestroy (finishing): TabCloseRules.onDestroy keep runs before the page and the sessions close",
        order(od, "TabCloseRules.onDestroy(hasTab, isFinishing, closeTabsDecided) == TabCloseRules.Keep.FOR_CLOSE", "via = \"destroy\"", "web?.destroySealed(\"closed\")", "for (t in tabs) t.session.close()"))
    val nav = fnBody(ea, "internal fun rememberTabsForNav(")
    check(g, "[new] rememberTabsForNav marks the close decided first", nav.indexOf("closeTabsDecided = true") in 0 until maxOf(0, nav.indexOf("if (!hasTab) return")))
    val ctn = fnBody(ea, "private fun closeTabNow(t: Tab)")
    check(g, "[new] ✕ on the last tab marks the close decided before finish() (nothing kept, as before)", ctn.contains("if (tabs.size == 1) { closeTabsDecided = true; inTab(t) { cleanDraft() }; cancelDiscardWait(); back.disable(); finish(); return }"))
    val dfn = fnBody(ea, "internal fun discardForNav()")
    check(g, "[new] discardForNav marks the close decided before finish()", order(dfn, "closeTabsDecided = true", "cleanDraft()", "finish()"))
    val rb = fnBody(ea, "private fun rememberTabsForBack(")
    // 1.2.31 C66-B RETARGET (fix94): tabs= is now the post-Discard count rememberTabsForNav returns (`tabs=\$kept`); the
    // 1.2.30 literal (`tabs=\${if (hasTab) tabs.size else 0}`) is accepted too, so this row stays a vc76-CONTROL [new] row.
    check(g, "[new] every close logs \"editor close keeps the tab set: via=… dropDirty=… tabs=…\"",
        rb.contains("\"editor close keeps the tab set: via=\$via dropDirty=\$dropDirty tabs=\${if (hasTab) tabs.size else 0}\"") ||
            rb.contains("\"editor close keeps the tab set: via=\$via dropDirty=\$dropDirty tabs=\$kept\""))
    check(g, "[new] closeTabsDecided field (false at start)", ea.contains("private var closeTabsDecided = false"))
    // keep: the old close paths and rules stay as they were
    check(g, "[keep] leave(): FINISH keeps the set (fix41)", ea.contains("LeaveGate.Action.FINISH -> { cancelDiscardWait(); rememberTabsForBack(); finish() }"))
    check(g, "[keep] leave tick: FINISH keeps the set (fix41)", ea.contains("LeaveGate.Tick.FINISH -> { cancelDiscardWait(); rememberTabsForBack(); finish() }"))
    val sd = fnBody(ea, "private fun showDiscard(")
    check(g, "[keep] Discard: rememberTabsForBack(dropDirty = true) → cleanDraft → finish (fix90 item 2)",
        order(sd, "rememberTabsForBack(dropDirty = true)", "cleanDraft()", "finish()"))
    // 1.2.31 C66-B RETARGET (fix94): the try now takes the kept count (`try { kept = rememberTabsForNav(dropDirty) }`); either form
    check(g, "[keep] rememberTabsForBack = rememberTabsForNav(dropDirty) in a try (fix41)",
        rb.contains("try { rememberTabsForNav(dropDirty) } catch (e: Exception)") || rb.contains("try { kept = rememberTabsForNav(dropDirty) } catch (e: Exception)"))
    check(g, "[keep] rememberTabsForNav filters by DiscardRules.kept(all0, dropDirty)", nav.contains("val all = DiscardRules.kept(all0, dropDirty) { it.ui.dirty }"))
    check(g, "[keep] the BackHandle still registers only when wanted (dirty / find): predictive back animates a clean close",
        ea.contains("private fun backWanted(): Boolean = hasTab && (active.ui.findOpen || anyDirty())"))
    check(g, "[keep] a draft is not written back after Discard → finish (mirror rule)", ea.contains("(!isFinishing || closingWithLastSession) // after Discard → finish()"))
    val cl = fnBody(ea, "internal fun closeForLastSession()")
    check(g, "[keep] closeForLastSession keeps every tab (no dropDirty)", cl.contains("rememberTabsForNav()") && !cl.contains("dropDirty"))
    check(g, "[keep] onStart forgets the kill keep (stopKeptHosts)", fnBody(ea, "override fun onStart()").contains("for (h in stopKeptHosts) TabSetStore.forget(this, h)"))
    val wn = rd("com/lulabs/consolu/ui/workspace/WorkspaceNav.kt")
    // 1.2.31 C66-B2 RETARGET (fix94, rev-vc78 NIT-1b): the clean branch now closes with finishForNav() (drops a pending
    // leave target, then finish()); row intent unchanged — either form
    check(g, "[keep] Back to Hosts: clean keeps, Discard drops the discarded tabs (WorkspaceNav.afterEditorCheck)",
        (wn.contains("eds.forEach { it.rememberTabsForNav(); it.finish() }") || wn.contains("eds.forEach { it.rememberTabsForNav(); it.finishForNav() }")) &&
            wn.contains("it.rememberTabsForNav(dropDirty = true); it.discardForNav()"))
    check(g, "[keep] the closing log line \"editor closed: tabs=…\" is still there", ea.contains("\"editor closed: tabs=\${tabs.size} renderLosses=\$pageLosses\""))

    // ------------------------------------------------------------------ hygiene
    g = "hygiene"
    val leaks = listOf("example-" + "surname", "example-" + "owner", "example-" + "family", "example-" + "assistant ", "example-" + "domain-a", "example-" + "domain-b")
    check(g, "[keep] no personal names in EditorActivity.kt", ea.isNotEmpty() && leaks.none { ea.contains(it) })
    check(g, "[new] no personal names in TabCloseRules.kt", trk.isNotEmpty() && leaks.none { trk.contains(it) })

    println("== fix93 groups: " + groups.entries.joinToString(", ") { "${it.key} ${it.value[0]}/${it.value[0] + it.value[1]}" })
    println("== fix93 tags: " + tags.entries.joinToString(", ") { "${it.key} pass=${it.value[0]} fail=${it.value[1]}" })
    println("FIX93 RULES+PATHS+SHAPE: $pass pass, $fail fail")
    System.exit(if (fail == 0) 0 else 1)
}

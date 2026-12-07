package com.lulabs.consolu.ui.edit

import com.lulabs.consolu.core.edit.RecentFiles
import com.lulabs.consolu.core.edit.TabSet
import com.lulabs.consolu.ui.edit.recent.RecentRules
import java.io.File

/*
 * Consolu 1.2.45 lane C80-B — fix105 (phone report 1.2.44 F2: every tab-set restore from the workspace's Editor tab re-stamped
 * the active file "Just now" at the top of Recent). No JUnit, no sockets, no android.*; tools/fix105_test.sh.
 * Cause (test phone logcat 23:20:12 / 23:22:26 "tab editor: kept tab set" → "tab set restored"): WorkspaceNav.editorTab launched the
 * editor for the kept set's ACTIVE file through EditorLauncher.open exactly like a user's open, so its launched tab was not
 * marked restored and its onOpened stamped Recent "now" (the set's other tabs were restored → kept their time).
 * Fix: the Editor tab's launch carries EditorLauncher.EXTRA_RESTORE; the launched tab's flag is RecentRules.launchRestored(
 * processRestore, tabSetRestore); openFile / addTab take userOpen (a restore that finds the file in a tab only shows it);
 * the failure screen's Open as root is the user's open. R5 (1.2.44) kept: a USER's re-open of an open or still-opening tab
 * stamps it. The new rule is reached by reflection so the vc91 CONTROL (base copies) compiles and FAILS row by row.
 *  M. a model of the editor's launch / open / land paths over the real RecentFiles + RecentRules + TabRules + TabSet.
 *  T. truth table of RecentRules.launchRestored.
 *  S. sources (comments stripped): EditorActivity, EditorLauncher, WorkspaceNav wire the rule where the model says.
 */

private var passed = 0
private var failed = 0
private val missing = LinkedHashSet<String>()

private fun check(name: String, ok: Boolean, detail: () -> String = { "" }) {
    if (ok) { passed++; println("[PASS] $name") } else { failed++; println("[FAIL] $name ${detail()}") }
}

private const val RR = "com.lulabs.consolu.ui.edit.recent.RecentRules"

/** RecentRules.launchRestored (new); null = missing (CONTROL). */
private fun launchRestored(process: Boolean, tabSet: Boolean): Boolean? = try {
    val c = Class.forName(RR)
    val m = c.methods.firstOrNull { it.name == "launchRestored" && it.parameterTypes.size == 2 }
        ?: throw NoSuchMethodException("RecentRules.launchRestored/2")
    m.invoke(c.getField("INSTANCE").get(null), process, tabSet) as Boolean?
} catch (t: Throwable) { missing.add("${t.javaClass.simpleName}: ${t.message}"); null }

private class FTab(val id: Int, val path: String, var root: Boolean, var opened: Boolean, var restored: Boolean)

/**
 * The editor as EditorActivity does it (1.2.45 tree). [open] = openFile: an existing tab → switch; a USER's open then
 * RecentStore.touch (noteSwitch) + restoredAfterUserOpen; a restore only shows it. A new tab → addTab, restored =
 * launchRestored(false, !user). [launch] = onCreate: the launched tab's restored = launchRestored(processRestore,
 * tabSetRestore); restoreTabSet brings the kept set's other tabs back restored. [land] = onOpened (noteOpen keepTime =
 * restored, then restored = false). A missing rule (CONTROL) behaves as vc91 did: only a process restore was marked.
 */
private class Editor(val recent: RecentFiles, val host: String = "h") {
    val tabs = ArrayList<FTab>()
    var nextId = 1
    var active: FTab? = null
    private fun infos() = tabs.map { TabRules.Info(it.id, host, it.path, false, 0L, 0L) }

    fun open(path: String, now: Long, user: Boolean = true): FTab {
        TabRules.find(infos(), host, path)?.let { info ->
            val t = tabs.first { it.id == info.id }
            active = t
            if (!user && launchRestored(false, true) != null) return t // vc91: no restore path — it stamped like a user
            RecentRules.noteSwitch(recent, host, t.path, now, t.opened, t.opened && t.root)
            t.restored = RecentRules.restoredAfterUserOpen(t.restored, t.opened)
            return t
        }
        val t = FTab(nextId++, path, false, false, launchRestored(false, !user) ?: false)
        tabs.add(t); active = t
        return t
    }

    fun launch(set: List<TabSet.Entry>, path: String, askRoot: Boolean, processRestore: Boolean, tabSetRestore: Boolean): FTab {
        val t = FTab(nextId++, path, askRoot, false, launchRestored(processRestore, tabSetRestore) ?: processRestore)
        tabs.add(t); active = t
        val (before, own, after) = TabSet.around(TabSet.normalize(set), path, askRoot)
        if (!t.root) t.root = TabRules.launchAsRoot(t.root, own?.asRoot)
        for (e in before + after) if (TabRules.find(infos(), host, e.path) == null) tabs.add(FTab(nextId++, e.path, e.asRoot, false, true))
        return t
    }

    fun land(t: FTab, now: Long) {
        if (t.opened) return
        t.opened = true
        RecentRules.noteOpen(recent, host, t.path, now, t.root, t.restored)
        t.restored = false
    }

    fun landAll(now: Long) = tabs.forEach { land(it, now) }

    /** Back to Hosts / ← Back: the set is kept (opened tabs, the active one marked), the editor closes. */
    fun closeKeepingSet(): List<TabSet.Entry> {
        val s = tabs.filter { it.opened }.map { TabSet.Entry(it.path, it.root, 1, 1, it === active) }
        tabs.clear(); active = null
        return s
    }

    /** The Editor tab (WorkspaceNav.editorTab, kept set): EditorLauncher.open for the set's active file with restore = true. */
    fun editorTab(set: List<TabSet.Entry>): FTab {
        val a = set.first { it.active }
        return launch(set, a.path, a.asRoot, processRestore = false, tabSetRestore = true)
    }
}

private fun order(r: RecentFiles, h: String = "h") = r.list(h).map { it.first }
private fun at(r: RecentFiles, p: String, h: String = "h") = r.list(h).firstOrNull { it.first == p }?.second

private fun groupM() {
    // M1 = the test phone F2 case: open a (1000), open b (2000, active), Back (set kept); the Editor tab restores the set at 9000 →
    // Recent order and times unchanged (vc91: b re-stamped 9000)
    run {
        val r = RecentFiles(); val ed = Editor(r)
        ed.land(ed.open("/srv/a.conf", 1000), 1000)
        ed.land(ed.open("/srv/b.conf", 2000), 2000)
        val set = ed.closeKeepingSet()
        val t = ed.editorTab(set)
        ed.landAll(9000)
        check("M.editor_tab_restore_does_not_restamp_active", t.path == "/srv/b.conf" && at(r, "/srv/b.conf") == 2000L) { "b=${at(r, "/srv/b.conf")}" }
        check("M.editor_tab_restore_order_unchanged", order(r) == listOf("/srv/b.conf", "/srv/a.conf") && at(r, "/srv/a.conf") == 1000L) {
            "order=${order(r)} a=${at(r, "/srv/a.conf")}" }
        check("M.editor_tab_restore_tabs_back", ed.tabs.map { it.path }.sorted() == listOf("/srv/a.conf", "/srv/b.conf")) { "${ed.tabs.map { it.path }}" }
        // then the user re-opens a (Files → Edit / Recent) → a on top, stamped now (R5 kept)
        ed.open("/srv/a.conf", 9500)
        check("M.after_restore_user_reopen_still_stamps", order(r) == listOf("/srv/a.conf", "/srv/b.conf") && at(r, "/srv/a.conf") == 9500L &&
            at(r, "/srv/b.conf") == 2000L) { "order=${order(r)} a=${at(r, "/srv/a.conf")}" }
    }
    // M2 the active file was the OLDER entry: restoring must not move it above the newer one
    run {
        val r = RecentFiles(); val ed = Editor(r)
        ed.land(ed.open("/srv/old.conf", 1000), 1000)
        ed.land(ed.open("/srv/new.conf", 2000), 2000)
        ed.open("/srv/old.conf", 2500) // the user switches back to old.conf: Recent old 2500, new 2000
        ed.land(ed.open("/srv/third.conf", 3000), 3000)
        ed.open("/srv/old.conf", 3500) // old.conf is the active tab when the editor closes
        val set = ed.closeKeepingSet()
        val before = r.list("h")
        ed.editorTab(set); ed.landAll(9000)
        check("M.editor_tab_restore_recent_identical", r.list("h") == before) { "before=$before after=${r.list("h")}" }
    }
    // M3 repeated restores (23:20 and 23:22 on the phone): still unchanged after two rounds
    run {
        val r = RecentFiles(); val ed = Editor(r)
        ed.land(ed.open("/srv/ro.conf", 1000), 1000)
        ed.land(ed.open("/srv/open.conf", 2000), 2000)
        val first = r.list("h")
        ed.editorTab(ed.closeKeepingSet()); ed.landAll(5000)
        ed.editorTab(ed.closeKeepingSet()); ed.landAll(7000)
        check("M.two_restores_recent_unchanged", r.list("h") == first) { "first=$first now=${r.list("h")}" }
    }
    // M4 a user's open (Files → Edit) into a closed editor still stamps (the launched tab), its siblings keep their time
    run {
        val r = RecentFiles(); val ed = Editor(r)
        ed.land(ed.open("/srv/x.conf", 1000), 1000)
        ed.land(ed.open("/srv/y.conf", 2000), 2000)
        val set = ed.closeKeepingSet()
        ed.launch(set, "/srv/x.conf", false, processRestore = false, tabSetRestore = false)
        ed.landAll(4000)
        check("M.user_open_launch_still_stamps", order(r) == listOf("/srv/x.conf", "/srv/y.conf") && at(r, "/srv/x.conf") == 4000L && at(r, "/srv/y.conf") == 2000L) {
            "order=${order(r)} x=${at(r, "/srv/x.conf")}" }
    }
    // M5 R5 kept: a user's re-open of an OPENED tab in a running editor stamps now
    run {
        val r = RecentFiles(); val ed = Editor(r)
        ed.land(ed.open("/srv/a.conf", 1000), 1000)
        ed.land(ed.open("/srv/b.conf", 2000), 2000)
        ed.open("/srv/a.conf", 3000)
        check("M.r5_reopen_opened_tab_stamps", order(r).first() == "/srv/a.conf" && at(r, "/srv/a.conf") == 3000L && ed.tabs.size == 2)
    }
    // M6 R5 kept (reconciled): a RESTORED tab still opening that the user re-opens is stamped when it lands …
    run {
        val r = RecentFiles(); val ed = Editor(r)
        ed.land(ed.open("/srv/x.conf", 1000), 1000)
        ed.land(ed.open("/srv/y.conf", 2000), 2000)
        val l = ed.editorTab(ed.closeKeepingSet()) // y.conf active; x.conf restored, still opening
        ed.land(l, 3000)
        val x = ed.tabs.first { it.path == "/srv/x.conf" }
        ed.open("/srv/x.conf", 4000) // the user's open (Recent / Files → Edit) before x lands
        ed.land(x, 4200)
        check("M.restored_still_opening_user_reopen_stamps_on_land", order(r).first() == "/srv/x.conf" && at(r, "/srv/x.conf") == 4200L &&
            at(r, "/srv/y.conf") == 2000L) { "order=${order(r)} x=${at(r, "/srv/x.conf")} y=${at(r, "/srv/y.conf")}" }
    }
    // M7 … but one NOT re-opened by the user keeps its time when it lands (the launched tab of a restore too)
    run {
        val r = RecentFiles(); val ed = Editor(r)
        ed.land(ed.open("/srv/x.conf", 1000), 1000)
        ed.land(ed.open("/srv/y.conf", 2000), 2000)
        val l = ed.editorTab(ed.closeKeepingSet())
        ed.land(ed.tabs.first { it.path == "/srv/x.conf" }, 5000) // the restored sibling lands first
        ed.land(l, 5100) // then the launched (restored) one
        check("M.restored_still_opening_not_reopened_no_stamp", at(r, "/srv/x.conf") == 1000L && at(r, "/srv/y.conf") == 2000L &&
            order(r) == listOf("/srv/y.conf", "/srv/x.conf")) { "order=${order(r)} x=${at(r, "/srv/x.conf")} y=${at(r, "/srv/y.conf")}" }
    }
    // M8 a restore handed to a RUNNING editor that already shows the file: switch only, no stamp
    run {
        val r = RecentFiles(); val ed = Editor(r)
        ed.land(ed.open("/srv/a.conf", 1000), 1000)
        ed.land(ed.open("/srv/b.conf", 2000), 2000)
        ed.open("/srv/a.conf", 6000, user = false)
        check("M.restore_into_running_editor_existing_tab_no_stamp", at(r, "/srv/a.conf") == 1000L && order(r).first() == "/srv/b.conf" &&
            ed.active?.path == "/srv/a.conf") { "order=${order(r)} a=${at(r, "/srv/a.conf")}" }
    }
    // M9 a restore handed to a running editor (another host's tabs open) adds a restored tab: its landing keeps the time
    run {
        val r = RecentFiles(); val ed = Editor(r)
        r.add("h", "/srv/k.conf", 1000, false)
        r.add("h", "/srv/z.conf", 2000, false)
        val t = ed.open("/srv/k.conf", 7000, user = false)
        ed.land(t, 7100)
        check("M.restore_into_running_editor_new_tab_keeps_time", at(r, "/srv/k.conf") == 1000L && order(r).first() == "/srv/z.conf") {
            "order=${order(r)} k=${at(r, "/srv/k.conf")}" }
    }
    // M10 (carried guard) a process-death restore keeps the time (vc91 already did)
    run {
        val r = RecentFiles(); val ed = Editor(r)
        r.add("h", "/srv/p.conf", 1000, false); r.add("h", "/srv/q.conf", 2000, false)
        val t = ed.launch(emptyList(), "/srv/p.conf", false, processRestore = true, tabSetRestore = false)
        ed.land(t, 8000)
        check("M.process_restore_keeps_time", at(r, "/srv/p.conf") == 1000L && order(r).first() == "/srv/q.conf") { "order=${order(r)}" }
    }
    // M11 a user's open of a file not yet in Recent always adds it on top, also right after a restore
    run {
        val r = RecentFiles(); val ed = Editor(r)
        ed.land(ed.open("/srv/a.conf", 1000), 1000)
        ed.editorTab(ed.closeKeepingSet()); ed.landAll(2000)
        ed.land(ed.open("/srv/new.conf", 3000), 3000)
        check("M.user_open_new_file_after_restore_on_top", order(r) == listOf("/srv/new.conf", "/srv/a.conf") && at(r, "/srv/a.conf") == 1000L) { "order=${order(r)}" }
    }
}

private fun groupT() {
    check("T.launchRestored_user_open", launchRestored(false, false) == false)
    check("T.launchRestored_tab_set_restore", launchRestored(false, true) == true)
    check("T.launchRestored_process_restore", launchRestored(true, false) == true)
    check("T.launchRestored_both", launchRestored(true, true) == true)
}

// ------------------------------------------------------------------------------------------------ S
private fun read(prop: String): String {
    val p = System.getProperty(prop) ?: return ""
    val f = File(p)
    return if (f.isFile) strip105(f.readText()) else ""
}

private fun fnBody(s: String, sig: String): String {
    val i = s.indexOf(sig)
    if (i < 0) return ""
    val j = listOf(s.indexOf("\n    private fun ", i + sig.length), s.indexOf("\n    internal fun ", i + sig.length),
        s.indexOf("\n    override fun ", i + sig.length), s.indexOf("\n    fun ", i + sig.length)).filter { it >= 0 }.minOrNull() ?: -1
    return if (j < 0) s.substring(i) else s.substring(i, j)
}

private fun groupS() {
    val ed = read("fix105.editor"); val la = read("fix105.launcher"); val nav = read("fix105.nav")
    check("S.sources_present", ed.isNotEmpty() && la.isNotEmpty() && nav.isNotEmpty())
    check("S.onCreate_launch_tab_uses_launchRestored",
        ed.contains("it.restored = RecentRules.launchRestored(savedInstanceState != null, intent.getBooleanExtra(EditorLauncher.EXTRA_RESTORE, false))"))
    check("S.launcher_restore_extra_only_when_asked", la.contains("const val EXTRA_RESTORE = \"tabSetRestore\"") &&
        la.contains("col: Int? = null, len: Int? = null, restore: Boolean = false)") && la.contains("if (restore) i.putExtra(EXTRA_RESTORE, true)"))
    check("S.launcher_files_edit_is_user_open", la.contains("open(a, a.sessionId, hostId, e.path, a.asRoot)"))
    check("S.nav_kept_set_launch_is_restore", nav.contains("EditorLauncher.open(from, sessionId, hostId, a.path, a.asRoot, a.line, a.col, restore = true)"))
    check("S.nav_recent_pick_is_user_open", nav.contains("EditorLauncher.open(from, sessionId, hostId, p, root)\n") && nav.split("restore = true").size == 2)
    val ni = fnBody(ed, "override fun onNewIntent(")
    check("S.onNewIntent_passes_userOpen", ni.contains("openFile(sid, hostId, path, intent.getBooleanExtra(EditorLauncher.EXTRA_ROOT, false)") &&
        ni.contains("userOpen = !intent.getBooleanExtra(EditorLauncher.EXTRA_RESTORE, false))"))
    val of = fnBody(ed, "private fun openFile(")
    val branch = of.substringBefore("when (val room = TabRules.room(")
    val guard = branch.indexOf("if (!userOpen) return")
    val touch = branch.indexOf("RecentStore(this).touch(ts.hostId, ts.path, tsOpened, tsOpened && ts.opened.viaRoot)")
    val rst = branch.indexOf("t.restored = RecentRules.restoredAfterUserOpen(t.restored, tsOpened)")
    check("S.openFile_signature_userOpen_default_true", of.contains("len: Int = 0,\n                         userOpen: Boolean = true)"))
    check("S.openFile_restore_shows_tab_before_touch", guard > branch.indexOf("activate(t)") && branch.indexOf("activate(t)") > 0 && touch > guard) {
        "activate@${branch.indexOf("activate(t)")} guard@$guard touch@$touch" }
    check("S.openFile_r5_touch_and_rule_kept", touch > 0 && rst > touch) { "touch@$touch rule@$rst" }
    check("S.openFile_passes_userOpen_to_addTab", Regex("""addTab\(sid, hostId, path, asRoot, line, col, len, userOpen\)""").findAll(of).count() == 3)
    val at = fnBody(ed, "private fun addTab(")
    val ar = at.indexOf("t.restored = RecentRules.launchRestored(processRestore = false, tabSetRestore = !userOpen)")
    check("S.addTab_restored_from_userOpen_before_open", ar > 0 && at.indexOf("tabs.add(t)") > ar && at.indexOf("onTabConn(c)") > ar) { "rule@$ar" }
    val ar0 = fnBody(ed, "private fun openAsRootNow()")
    val ur = ar0.indexOf("cur.restored = RecentRules.restoredAfterUserOpen(cur.restored, opened = false)")
    check("S.openAsRootNow_is_user_open", ur > 0 && ar0.indexOf("startOpen()") > ur) { "rule@$ur" }
    val oo = fnBody(ed, "private fun onOpened(")
    check("S.onOpened_keepTime_unchanged", oo.contains("val keepTime = cur.restored") && oo.contains("cur.restored = false") &&
        oo.contains("RecentStore(this).add(session.hostId, session.path, o.viaRoot, keepTime)"))
    check("S.restoreTabSet_siblings_restored", fnBody(ed, "private fun restoreTabSet(").contains("it.lastUsed = 0L; it.restored = true"))
    check("S.restoreTabList_process_tabs_restored", fnBody(ed, "private fun restoreTabList(").contains("it.lastUsed = 0L; it.restored = true"))
}

/** Kotlin source with every comment removed (string aware enough for these files). */
internal fun strip105(s: String): String {
    val out = StringBuilder(s.length)
    var i = 0
    val n = s.length
    var inStr = false
    while (i < n) {
        val c = s[i]
        if (inStr) {
            out.append(c)
            if (c == '\\' && i + 1 < n) { out.append(s[i + 1]); i += 2; continue }
            if (c == '"' || c == '\n') inStr = false
            i++; continue
        }
        if (c == '"') { inStr = true; out.append(c); i++; continue }
        if (c == '\'' && i + 2 < n) {
            val e = if (s[i + 1] == '\\') s.indexOf('\'', i + 3) else if (s[i + 2] == '\'') i + 2 else -1
            if (e > i) { out.append(s, i, e + 1); i = e + 1; continue }
        }
        if (s.startsWith("//", i)) { while (i < n && s[i] != '\n') i++; continue }
        if (s.startsWith("/*", i)) {
            var d = 0
            while (i < n) {
                if (s.startsWith("/*", i)) { d++; i += 2 } else if (s.startsWith("*/", i)) { d--; i += 2; if (d == 0) break }
                else { if (s[i] == '\n') out.append('\n'); i++ }
            }
            continue
        }
        out.append(c); i++
    }
    return out.toString()
}

fun main() {
    groupM(); groupT(); groupS()
    if (missing.isNotEmpty()) println("missing (CONTROL expects these): ${missing.take(6)}")
    println("SUMMARY fix105 $passed/${passed + failed} passed")
    if (failed > 0) System.exit(1)
}

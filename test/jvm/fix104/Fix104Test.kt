package com.lulabs.consolu.ui.edit

import com.lulabs.consolu.core.edit.RecentFiles
import com.lulabs.consolu.core.edit.TabSet
import com.lulabs.consolu.ui.edit.recent.RecentRules
import java.io.File

/*
 * Consolu 1.2.44 lane C79-B — fix104 (phone report 1.2.43 R5: re-opening an already-open file did not re-stamp Recent).
 * No JUnit, no sockets, no android.*; tools/fix104_test.sh. Cause (test phone logcat 19:33:29–19:34:27): the editor had been closed
 * by ← Back (its tab set kept), so Files › Edit ro.conf launched a NEW editor as the login user; the kept ROOT tab's mode was
 * ignored → "open denied: root offer=true" → the file never opened → never stamped. Second gap: a user's re-open of a
 * RESTORED tab still opening kept its old time when it landed.
 * New rules are reached by reflection (TabRules.launchAsRoot, RecentRules.restoredAfterUserOpen), so the vc90 CONTROL
 * (base copies) compiles and FAILS row by row.
 *  M. a model of the editor's open paths (EditorActivity.openFile / restoreTabSet / onOpened) over the real RecentFiles,
 *     RecentRules, TabRules and TabSet: normal + root tab re-open in a running editor, normal + root kept-tab re-open after
 *     the editor closed (the phone case), a restored tab still opening, no duplicate tab, unsaved text kept, Recent's
 *     dedupe and 20-entry limit.
 *  T. truth tables of the two new rules.
 *  N. 1.2.44 C79-C (rev-vc91 NIT-2): negative escalation rows over the real TabSet.encodeFor / decodeFor (TabSetStore's host-id
 *     key + endpoint binding): another host's / a re-pointed entry's kept root set and a root tab closed before ← Back all
 *     give a login-user open; a kept login entry never upgrades; the same host + endpoint does open as root (positive guard).
 *  S. sources (comments stripped): EditorActivity wires both rules where the model says; every open path reaches openFile;
 *     restoreTabSet takes the set before `around`, and addTab decides it before FilesHub.attach (rev-vc91 NIT-1).
 *     1.2.45 C80-B (rev-vc91b NIT-2): addTab wires the kept sibling tabs only after the launched tab's own open (3 S rows).
 */

private var passed = 0
private var failed = 0
private val missing = LinkedHashSet<String>()

private fun check(name: String, ok: Boolean, detail: () -> String = { "" }) {
    if (ok) { passed++; println("[PASS] $name") } else { failed++; println("[FAIL] $name ${detail()}") }
}

private fun call(cls: String, name: String, vararg args: Any?): Any? = try {
    val c = Class.forName(cls)
    val inst = c.getField("INSTANCE").get(null)
    val m = c.methods.firstOrNull { it.name == name && it.parameterTypes.size == args.size }
        ?: throw NoSuchMethodException("$cls.$name/${args.size}")
    m.invoke(inst, *args)
} catch (t: Throwable) {
    val r = (t as? java.lang.reflect.InvocationTargetException)?.targetException ?: t
    missing.add("${r.javaClass.simpleName}: ${r.message}"); null
}

private const val TR = "com.lulabs.consolu.ui.edit.TabRules"
private const val RR = "com.lulabs.consolu.ui.edit.recent.RecentRules"

/** TabRules.launchAsRoot (new); null = missing (CONTROL). */
private fun launchAsRoot(want: Boolean, kept: Boolean?): Boolean? = call(TR, "launchAsRoot", want, kept) as Boolean?
/** RecentRules.restoredAfterUserOpen (new); null = missing (CONTROL). */
private fun restoredAfter(restored: Boolean, opened: Boolean): Boolean? = call(RR, "restoredAfterUserOpen", restored, opened) as Boolean?

// ------------------------------------------------------------------------------------------------ model
/** One editor tab as the model sees it. [text] = its buffer (unsaved edits live here). */
private class FTab(val id: Int, val path: String, var root: Boolean, var opened: Boolean, var restored: Boolean, var text: String?)

/**
 * The editor's open paths, as EditorActivity does them (1.2.44 tree): [userOpen] = openFile (an existing tab → switch,
 * RecentStore.touch = noteSwitch, then restored = restoredAfterUserOpen); [launch] = a new editor (onCreate / addTab +
 * restoreTabSet: the launched tab takes launchAsRoot(ask, its kept entry's root), the other kept tabs come back restored);
 * [land] = onOpened (noteOpen with keepTime = restored, then restored = false). [rootOnly] files fail as the login user
 * ("permission denied": no onOpened, nothing stamped). A missing rule (CONTROL) behaves as vc90 did.
 */
private class Editor(val recent: RecentFiles, val host: String = "h", val rootOnly: Set<String> = emptySet()) {
    val tabs = ArrayList<FTab>()
    var nextId = 1
    var active: FTab? = null

    fun userOpen(path: String, askRoot: Boolean, now: Long): FTab {
        val info = TabRules.find(tabs.map { TabRules.Info(it.id, host, it.path, it.text != null, 0L, 0L) }, host, path)
        if (info != null) {
            val t = tabs.first { it.id == info.id }
            active = t
            RecentRules.noteSwitch(recent, host, t.path, now, t.opened, t.opened && t.root)
            t.restored = restoredAfter(t.restored, t.opened) ?: t.restored // vc90: unchanged
            return t
        }
        val t = FTab(nextId++, path, askRoot, false, false, null)
        tabs.add(t); active = t
        return t
    }

    /** A new editor for [path] with the host's kept [set] (Back to Hosts / ← Back kept it). */
    fun launch(set: List<TabSet.Entry>, path: String, askRoot: Boolean): FTab {
        val t = FTab(nextId++, path, askRoot, false, false, null)
        tabs.add(t); active = t
        val norm = TabSet.normalize(set)
        val (before, own, after) = TabSet.around(norm, path, askRoot)
        if (!t.root) t.root = launchAsRoot(t.root, own?.asRoot) ?: false // vc90: the ask only
        for (e in before + after) if (TabRules.find(tabs.map { TabRules.Info(it.id, host, it.path, false, 0L, 0L) }, host, e.path) == null)
            tabs.add(FTab(nextId++, e.path, e.asRoot, false, true, null))
        return t
    }

    /** The tab's open answers. True = it opened (onOpened ran). */
    fun land(t: FTab, now: Long): Boolean {
        if (t.opened) return true
        if (!t.root && t.path in rootOnly) return false
        t.opened = true
        RecentRules.noteOpen(recent, host, t.path, now, t.root, t.restored)
        t.restored = false
        return true
    }

    fun closeKeepingSet(): List<TabSet.Entry> {
        val s = tabs.filter { it.opened }.map { TabSet.Entry(it.path, it.root, 1, 1, it === active) }
        tabs.clear(); active = null
        return s
    }

    /** The user closes one tab (its × ) while the editor stays open: it is gone from [tabs], so no later set keeps it. */
    fun closeTab(path: String) {
        tabs.removeAll { it.path == path }
        if (active?.path == path) active = tabs.lastOrNull()
    }
}

/**
 * 1.2.44 C79-C (rev-vc91 NIT-2): TabSetStore's boundary as the model sees it — a per-HOST-ID key whose value is bound to the
 * endpoint it was kept on (TabSet.encodeFor / decodeFor: user, hostname, port, route), taken once. Another host id, or the same
 * id re-pointed (another user / port / route), gets an empty set → the launched tab is the login user's.
 */
private class Store {
    private val kept = HashMap<String, String>()
    fun keep(hostId: String, endpoint: String, set: List<TabSet.Entry>, now: Long) { kept[hostId] = TabSet.encodeFor(endpoint, set, now) }
    fun take(hostId: String, endpoint: String, now: Long): List<TabSet.Entry> = TabSet.decodeFor(kept.remove(hostId), now, endpoint)
}

private fun groupN() {
    val epS = TabSet.endpoint("consolu", "bed.example", 2222)
    val ro = "/home/c/ro.conf"
    // positive guard (the R5 fix): the same host id + the same endpoint → the kept root tab opens as root
    run {
        val r = RecentFiles(); val ed = Editor(r, rootOnly = setOf(ro)); val st = Store()
        ed.land(ed.userOpen(ro, true, 1000), 1000); ed.land(ed.userOpen("/home/c/open.conf", false, 2000), 2000)
        st.keep("S", epS, ed.closeKeepingSet(), 2500)
        val t = ed.launch(st.take("S", epS, 3000), ro, false)
        check("N.same_host_same_endpoint_root_kept", ed.land(t, 3000) && t.root && at(r, ro) == 3000L) { "root=${t.root} at=${at(r, ro)}" }
    }
    // another host id's kept root set → nothing for this host → a login-user open (denied: no root, nothing stamped)
    run {
        val r = RecentFiles(); val ed = Editor(r, rootOnly = setOf(ro)); val st = Store()
        ed.land(ed.userOpen(ro, true, 1000), 1000)
        st.keep("S", epS, ed.closeKeepingSet(), 1500)
        val got = st.take("T", epS, 2000)
        val t = ed.launch(got, ro, false)
        check("N.other_host_root_set_opens_login_user", got.isEmpty() && !t.root && !ed.land(t, 2000) && at(r, ro) == 1000L &&
            ed.tabs.size == 1) { "set=${got.size} root=${t.root} at=${at(r, ro)} tabs=${ed.tabs.size}" }
    }
    // the same host id re-pointed: another port, another user, another route → the endpoint-bound set is dropped
    for ((name, ep) in listOf("port" to TabSet.endpoint("consolu", "bed.example", 2223),
            "user" to TabSet.endpoint("root", "bed.example", 2222),
            "route" to TabSet.endpoint("consolu", "bed.example", 2222, listOf("access.example")))) {
        val r = RecentFiles(); val ed = Editor(r, rootOnly = setOf(ro)); val st = Store()
        ed.land(ed.userOpen(ro, true, 1000), 1000)
        st.keep("S", epS, ed.closeKeepingSet(), 1500)
        val got = st.take("S", ep, 2000)
        val t = ed.launch(got, ro, false)
        check("N.other_endpoint_${name}_root_set_opens_login_user", got.isEmpty() && !t.root && !ed.land(t, 2000) && at(r, ro) == 1000L) {
            "set=${got.size} root=${t.root}" }
    }
    // a root tab the user closed before ← Back is not in the kept set → its next open is the login user's
    run {
        val r = RecentFiles(); val ed = Editor(r, rootOnly = setOf(ro)); val st = Store()
        ed.land(ed.userOpen(ro, true, 1000), 1000); ed.land(ed.userOpen("/home/c/open.conf", false, 2000), 2000)
        ed.closeTab(ro)
        val set = ed.closeKeepingSet()
        st.keep("S", epS, set, 2500)
        val t = ed.launch(st.take("S", epS, 3000), ro, false)
        check("N.closed_before_back_not_kept", set.map { it.path } == listOf("/home/c/open.conf") && !t.root && !ed.land(t, 3000) &&
            at(r, ro) == 1000L) { "set=${set.map { it.path }} root=${t.root}" }
    }
    // a kept LOGIN-user entry never upgrades the launched tab; a set is taken once (a second launch gets nothing)
    run {
        val r = RecentFiles(); val ed = Editor(r); val st = Store()
        ed.land(ed.userOpen("/srv/a.conf", false, 1000), 1000)
        st.keep("S", epS, ed.closeKeepingSet(), 1500)
        val t = ed.launch(st.take("S", epS, 2000), "/srv/a.conf", false)
        check("N.kept_login_entry_never_upgrades", !t.root && st.take("S", epS, 2100).isEmpty()) { "root=${t.root}" }
    }
}

private fun order(r: RecentFiles, h: String = "h") = r.list(h).map { it.first }
private fun at(r: RecentFiles, p: String, h: String = "h") = r.list(h).firstOrNull { it.first == p }?.second

private fun groupM() {
    // M1 normal tab, running editor: open a, then b; re-open a → a on top, re-stamped, one tab each
    run {
        val r = RecentFiles(); val ed = Editor(r)
        ed.land(ed.userOpen("/etc/a.conf", false, 1000), 1000)
        ed.land(ed.userOpen("/etc/b.conf", false, 2000), 2000)
        val before = ed.tabs.size
        ed.userOpen("/etc/a.conf", false, 3000)
        check("M.normal_tab_reopen_running_editor_restamped_top", order(r) == listOf("/etc/a.conf", "/etc/b.conf") && at(r, "/etc/a.conf") == 3000L &&
            ed.tabs.size == before && ed.active?.path == "/etc/a.conf") { "order=${order(r)} at=${at(r, "/etc/a.conf")} tabs=${ed.tabs.size}" }
    }
    // M2 root tab, running editor (ro.conf opened through the root channel), re-opened from a login-user Files screen
    run {
        val r = RecentFiles(); val ed = Editor(r, rootOnly = setOf("/srv/ro.conf"))
        ed.land(ed.userOpen("/srv/ro.conf", true, 1000), 1000)
        ed.land(ed.userOpen("/srv/open.conf", false, 2000), 2000)
        ed.userOpen("/srv/ro.conf", false, 3000)
        check("M.root_tab_reopen_running_editor_restamped_top", order(r).first() == "/srv/ro.conf" && at(r, "/srv/ro.conf") == 3000L &&
            r.isRoot("h", "/srv/ro.conf") && ed.tabs.size == 2) { "order=${order(r)} root=${r.isRoot("h", "/srv/ro.conf")}" }
    }
    // M3 = the test phone R5 sequence: ro.conf (root) 19:32, open.conf 19:33, ← Back closes the editor (set kept), Files › Edit
    // ro.conf as the login user at 19:34 → a new editor; ro.conf must open as root and top Recent, open.conf keeps 19:33
    run {
        val r = RecentFiles(); val ed = Editor(r, rootOnly = setOf("/home/c/ro.conf"))
        ed.land(ed.userOpen("/home/c/ro.conf", true, 1_932_000), 1_932_000)
        ed.land(ed.userOpen("/home/c/open.conf", false, 1_933_000), 1_933_000)
        val set = ed.closeKeepingSet()
        val t = ed.launch(set, "/home/c/ro.conf", false)
        val ok = ed.land(t, 1_934_023)
        ed.tabs.filter { it !== t }.forEach { ed.land(it, 1_934_030) }
        check("M.closed_editor_root_tab_reopen_opens_as_root", ok && t.root) { "opened=$ok root=${t.root}" }
        check("M.closed_editor_root_tab_reopen_restamped_top", order(r) == listOf("/home/c/ro.conf", "/home/c/open.conf") &&
            at(r, "/home/c/ro.conf") == 1_934_023L && at(r, "/home/c/open.conf") == 1_933_000L && r.isRoot("h", "/home/c/ro.conf")) {
            "order=${order(r)} ro=${at(r, "/home/c/ro.conf")} open=${at(r, "/home/c/open.conf")}" }
        check("M.closed_editor_reopen_no_duplicate_tab", ed.tabs.size == 2 && ed.tabs.count { it.path == "/home/c/ro.conf" } == 1) { "tabs=${ed.tabs.map { it.path }}" }
    }
    // M4 normal kept tab after the editor closed: re-open from Files → re-stamped, stays a login-user open
    run {
        val r = RecentFiles(); val ed = Editor(r)
        ed.land(ed.userOpen("/srv/open.conf", false, 1000), 1000)
        ed.land(ed.userOpen("/srv/b.conf", false, 2000), 2000)
        val t = ed.launch(ed.closeKeepingSet(), "/srv/open.conf", false)
        ed.land(t, 3000); ed.tabs.filter { it !== t }.forEach { ed.land(it, 3100) }
        check("M.closed_editor_normal_tab_reopen_restamped_top", order(r) == listOf("/srv/open.conf", "/srv/b.conf") && at(r, "/srv/open.conf") == 3000L &&
            !t.root && !r.isRoot("h", "/srv/open.conf") && at(r, "/srv/b.conf") == 2000L) { "order=${order(r)} root=${t.root}" }
    }
    // M5 a restored tab still opening, re-opened by the user (Recent / Files › Edit) before it lands → stamped when it lands
    run {
        val r = RecentFiles(); val ed = Editor(r)
        ed.land(ed.userOpen("/srv/x.conf", false, 1000), 1000)
        ed.land(ed.userOpen("/srv/y.conf", false, 2000), 2000)
        val l = ed.launch(ed.closeKeepingSet(), "/srv/y.conf", false)
        ed.land(l, 3000) // y.conf (launched) lands first; x.conf is restored and still opening
        val x = ed.tabs.first { it.path == "/srv/x.conf" }
        val n = ed.tabs.size
        ed.userOpen("/srv/x.conf", false, 4000) // the user's open of the still-opening restored tab
        ed.land(x, 4200)
        check("M.restored_tab_still_opening_reopen_stamps_on_land", order(r).first() == "/srv/x.conf" && at(r, "/srv/x.conf") == 4200L && ed.tabs.size == n) {
            "order=${order(r)} x=${at(r, "/srv/x.conf")}" }
    }
    // M6 (carried vc42 N-2 guard) a restored tab the user did NOT re-open keeps its own time when it lands
    run {
        val r = RecentFiles(); val ed = Editor(r)
        ed.land(ed.userOpen("/srv/x.conf", false, 1000), 1000)
        ed.land(ed.userOpen("/srv/y.conf", false, 2000), 2000)
        val l = ed.launch(ed.closeKeepingSet(), "/srv/y.conf", false)
        ed.land(l, 3000); ed.tabs.filter { it !== l }.forEach { ed.land(it, 3500) }
        check("M.restored_tab_not_reopened_keeps_time", at(r, "/srv/x.conf") == 1000L && order(r) == listOf("/srv/y.conf", "/srv/x.conf")) { "order=${order(r)}" }
    }
    // M7 unsaved edits in the open tab survive a re-open (switch only: no reload, same buffer, same tab)
    run {
        val r = RecentFiles(); val ed = Editor(r)
        val a = ed.userOpen("/srv/a.conf", false, 1000); ed.land(a, 1000)
        a.text = "edited, not saved"
        ed.land(ed.userOpen("/srv/b.conf", false, 2000), 2000)
        val again = ed.userOpen("/srv/a.conf", false, 3000)
        check("M.reopen_keeps_dirty_buffer", again === a && a.text == "edited, not saved" && a.opened && order(r).first() == "/srv/a.conf") { "same=${again === a} text=${a.text}" }
    }
    // M8 Recent's own rules kept: one entry per path, newest first, at most 20 per host (a re-stamp never grows it)
    run {
        val r = RecentFiles(); val ed = Editor(r)
        val ts = (1..20).map { i -> ed.userOpen("/f/$i", false, 1000L + i).also { ed.land(it, 1000L + i) } }
        check("M.recent_has_20", r.list("h").size == 20)
        ed.tabs.clear(); ed.tabs.add(ts[0]) // the oldest file's tab is still open
        ed.userOpen("/f/1", false, 5000)
        check("M.recent_limit_kept_on_reopen", r.list("h").size == 20 && order(r).first() == "/f/1" && order(r).count { it == "/f/1" } == 1 &&
            order(r).last() == "/f/2") { "size=${r.list("h").size} first=${order(r).first()} last=${order(r).last()}" }
        ed.land(ed.userOpen("/f/21", false, 6000), 6000)
        check("M.recent_limit_20_after_new", r.list("h").size == 20 && order(r).first() == "/f/21" && "/f/2" !in order(r) && "/f/1" in order(r)) { "${order(r)}" }
        check("M.recent_dedupe_one_entry_per_path", order(r).toSet().size == order(r).size)
    }
    // M9 another host's Recent is untouched by a re-open
    run {
        val r = RecentFiles(); val ed = Editor(r)
        r.add("other", "/srv/a.conf", 500, false)
        ed.land(ed.userOpen("/srv/a.conf", false, 1000), 1000)
        ed.userOpen("/srv/a.conf", false, 2000)
        check("M.other_host_untouched", r.list("other") == listOf("/srv/a.conf" to 500L) && at(r, "/srv/a.conf") == 2000L)
    }
}

// ------------------------------------------------------------------------------------------------ T
private fun groupT() {
    check("T.launchAsRoot_kept_root_login_ask", launchAsRoot(false, true) == true)
    check("T.launchAsRoot_kept_login_login_ask", launchAsRoot(false, false) == false)
    check("T.launchAsRoot_not_kept_login_ask", launchAsRoot(false, null) == false)
    check("T.launchAsRoot_root_ask_always_root", launchAsRoot(true, false) == true && launchAsRoot(true, null) == true && launchAsRoot(true, true) == true)
    check("T.restoredAfter_still_opening_is_users", restoredAfter(true, false) == false && restoredAfter(false, false) == false)
    check("T.restoredAfter_opened_unchanged", restoredAfter(true, true) == true && restoredAfter(false, true) == false)
    // carried guards: noteSwitch / around / find (vc90 has them)
    val r = RecentFiles()
    check("T.noteSwitch_opening_tab_adds_nothing", !RecentRules.noteSwitch(r, "h", "/a", 1, false, false) && r.list("h").isEmpty())
    val (b, own, a) = TabSet.around(TabSet.normalize(listOf(TabSet.Entry("/r", true, 1, 1, false), TabSet.Entry("/o", false, 1, 1, true))), "/r/", false)
    check("T.around_own_entry_carries_root", own?.asRoot == true && b.isEmpty() && a.map { it.path } == listOf("/o"))
    check("T.find_same_path_one_tab", TabRules.find(listOf(TabRules.Info(1, "h", "/srv/ro.conf", false, 0, 0)), "h", "/srv/ro.conf/") != null)
}

// ------------------------------------------------------------------------------------------------ S
private fun read(prop: String): String {
    val p = System.getProperty(prop) ?: return ""
    val f = File(p)
    return if (f.isFile) strip104(f.readText()) else ""
}

private fun fnBody(s: String, sig: String): String {
    val i = s.indexOf(sig)
    if (i < 0) return ""
    val j = s.indexOf("\n    private fun ", i + sig.length).let { k -> val m = s.indexOf("\n    internal fun ", i + sig.length); listOf(k, m).filter { it >= 0 }.minOrNull() ?: -1 }
    return if (j < 0) s.substring(i) else s.substring(i, j)
}

private fun groupS() {
    val ed = read("fix104.editor")
    check("S.editor_src_present", ed.isNotEmpty())
    val of = fnBody(ed, "private fun openFile(")
    val branch = of.substringBefore("when (val room = TabRules.room(")
    val touch = branch.indexOf("RecentStore(this).touch(ts.hostId, ts.path, tsOpened, tsOpened && ts.opened.viaRoot)")
    val rst = branch.indexOf("t.restored = RecentRules.restoredAfterUserOpen(t.restored, tsOpened)")
    check("S.openFile_existing_tab_touch_kept", touch > 0) { "touch@$touch" }
    check("S.openFile_existing_tab_restored_rule_after_touch", rst > touch && touch > 0 && rst < branch.lastIndexOf("return")) { "touch@$touch rule@$rst" }
    check("S.openFile_existing_tab_returns_no_new_tab", branch.contains("activate(t)") && branch.contains("return") && !branch.contains("addTab("))
    check("S.openFile_existing_tab_keeps_buffer", branch.isNotEmpty() && !branch.contains("startOpen()") && !branch.contains("mirror = null") &&
        !branch.contains("discard") && !branch.contains("reload"))
    val rs = fnBody(ed, "private fun restoreTabSet(")
    val ar = rs.indexOf("val (before, own, after) = TabSet.around(set, launched.session.path, launched.session.asRoot)")
    val lr = rs.indexOf("TabRules.launchAsRoot(launched.session.asRoot, own?.asRoot)")
    val set = rs.indexOf("launched.session.asRoot = true")
    val sid = rs.indexOf("val sid = launched.st.sessionId")
    check("S.restoreTabSet_launched_takes_kept_root", ar > 0 && lr > ar && set > lr && sid > set) { "around@$ar rule@$lr set@$set sid@$sid" }
    // the launched tab's mode is set before its open starts: onCreate's restoreTabSet runs before the onTabConn loop; addTab's
    // before its own onTabConn
    val i1 = ed.indexOf("if (savedInstanceState == null) restoreTabSet(t, attach = false)")
    val i2 = ed.indexOf("for (t in ArrayList(tabs)) t.st.conn?.let { c -> inTab(t) { onTabConn(c) } }")
    check("S.onCreate_restore_before_open", i1 > 0 && i2 > i1) { "restore@$i1 open@$i2" }
    val at0 = fnBody(ed, "private fun addTab(")
    // 1.2.44 C79-C (rev-vc91 NIT-1, row extended): restoreTabSet also precedes the launched tab's FilesHub.attach (attach can
    // notify at once → onTabConn → a login-user startOpen before the kept root mode is applied)
    val atR = at0.indexOf("restoreTabSet(t, attach = true)")
    val atA = at0.indexOf("s.conn = FilesHub.attach(this, sid, t.hooks)")
    val atO = at0.indexOf("s.conn?.let { c -> inTab(t) { onTabConn(c) } }")
    check("S.addTab_restore_before_open", atR > 0 && atA > atR && atO > atA) { "restore@$atR attach@$atA open@$atO" }
    // 1.2.45 C80-B (rev-vc91b NIT-2): the kept sibling tabs are wired (attach + onTabConn → startOpen) only AFTER the launched
    // tab's own onTabConn, so the tapped file's open is issued first; restoreTabSet only collects them
    val atW = at0.indexOf("wireRestored(kept)")
    check("S.addTab_siblings_wired_after_launched_open", atO > 0 && atW > atO && at0.contains("val kept = if (firstOfHost) restoreTabSet(t, attach = true) else emptyList()")) {
        "open@$atO wire@$atW" }
    val rsNow = fnBody(ed, "private fun restoreTabSet(")
    check("S.restoreTabSet_add_collects_no_attach", rsNow.isNotEmpty() && !rsNow.contains("FilesHub.attach(") && !rsNow.contains("onTabConn(") &&
        rsNow.contains("if (attach) pending.add(t)") && rsNow.contains("return pending")) { "len=${rsNow.length}" }
    val wr = fnBody(ed, "private fun wireRestored(")
    val wrA = wr.indexOf("s.conn = FilesHub.attach(this, s.sessionId, t.hooks)")
    val wrO = wr.indexOf("s.conn?.let { c -> inTab(t) { onTabConn(c) } }")
    check("S.wireRestored_attach_then_open_skips_closed", wrA > 0 && wrO > wrA && wr.contains("if (t !in tabs) continue")) { "attach@$wrA open@$wrO" }
    // rev-vc91 NIT-2: the set is taken for THIS host id + live session's endpoint before the launched path is looked up in it
    val tk = rs.indexOf("val set = TabSetStore.take(this, hostId, launched.st.sessionId)")
    check("S.restoreTabSet_take_before_around", tk > 0 && ar > tk && rs.indexOf("val hostId = launched.session.hostId") in 0 until tk) { "take@$tk around@$ar" }
    val oo = fnBody(ed, "private fun onOpened(")
    check("S.onOpened_stamps_with_restored_keepTime", oo.contains("val keepTime = cur.restored") && oo.contains("RecentStore(this).add(session.hostId, session.path, o.viaRoot, keepTime)"))
    // every open path reaches openFile: Files › Edit / viewer Edit / Open as root / Find / Git (EditorLauncher.open →
    // WorkspaceNav.openEditor → bringToFront(file) → onNewIntent), and the editor's own Recent pick
    val ni = fnBody(ed, "override fun onNewIntent(")
    check("S.onNewIntent_routes_to_openFile", ni.contains("openFile(sid, hostId, path, intent.getBooleanExtra(EditorLauncher.EXTRA_ROOT, false)"))
    check("S.recent_pick_routes_to_openFile", fnBody(ed, "private fun recent(").contains("openFile(session.sessionId, session.hostId, p, RecentRules.openAsRoot(root), null)"))
    val la = read("fix104.launcher"); val nav = read("fix104.nav")
    check("S.launcher_files_edit_to_open", la.contains("open(a, a.sessionId, hostId, e.path, a.asRoot)") &&
        la.contains("WorkspaceNav.openEditor(ctx, hostId, path, asRoot, file = i)"))
    check("S.nav_bring_to_front_hands_file", nav.contains("if (file != null) i.putExtras(file)") && nav.contains("bringToFront(from, ed, file = file)"))
}

/** Kotlin source with every comment removed (string aware enough for these files). */
internal fun strip104(s: String): String {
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
    groupM(); groupN(); groupT(); groupS()
    if (missing.isNotEmpty()) println("missing (CONTROL expects these): ${missing.take(6)}")
    println("SUMMARY fix104 $passed/${passed + failed} passed")
    if (failed > 0) System.exit(1)
}

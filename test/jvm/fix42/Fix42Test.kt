// Lu Labs — Consolu 1.0, round-4 lane fix42 (coordinator C22): JVM tests for the vc40 review findings fixed for vc41.
// Pure JVM (no android.*; tools/fix42_test.sh gates that), compiled with:
//   - the REAL `object HostGoneGuard` block, extracted by tools/fix42_test.sh from service/SessionRegistry.kt (SEC40-1),
//   - ui/edit/TabRules.kt (SEC40-3 onEndpointOfLatest + SEC40-2 labels) and ui/files/model/Names.kt (Names.visible).
// Reads the tree by path:  -Dfix42.src=app/src/main/java   -Dfix42.res=app/src/main/res   -Dfix42.test=test/jvm
// Groups:
//  1. "guard"   — SEC40-1: a deleted host (Undo over) is refused, Undo pending (held) is allowed, quick connects and saved hosts
//                 are allowed; holds are per host, thread-safe; + the registry / ConnectFlow / editor-reconnect / HostUndo shapes;
//  2. "tabset"  — SEC40-3: only the most recently used tab's endpoint is kept per host; + the EditorActivity shape;
//  3. "names"   — SEC40-2: labels dedup on raw paths, display through Names.visible; the grep gate over every display site;
//  4. "source"  — U2, U3, U5, U6, items 1 (A1-20), 3 (R3), 4 (R1), 5 (A1-22a);
//  5. "strings" — U4 + the new plural (EN one/other, zh other), no personal names; item 9 (no personal fixture name in test/jvm);
//  6. "back"    — fix42b A-S1: the host editor's system Back on the REAL ui/edit/EditorBack.kt rule + the vc40 trace replayed;
//  7. "fit"     — fix42b A-M1: the REAL ui/kit/FitRules.actionWholeSideBySide (a dialog button label side by side = one line).
// (fix42b also compiles ui/edit/EditorBack.kt + ui/kit/FitRules.kt with this test; the "source" group pins the A-S1 / A-M1 /
//  A-N1 code shapes and that fix42's defensive A1-20 code is gone.)
package com.lulabs.consolu.fix42

import com.lulabs.consolu.service.HostGoneGuard
import com.lulabs.consolu.ui.edit.EditorBack
import com.lulabs.consolu.ui.edit.TabRules
import com.lulabs.consolu.ui.files.model.Names
import com.lulabs.consolu.ui.kit.FitRules
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

private var pass = 0
private var fail = 0
private val failures = ArrayList<String>()

private fun check(name: String, ok: Boolean, detail: String = "") {
    if (ok) pass++ else { fail++; failures.add("$name${if (detail.isNotEmpty()) " — $detail" else ""}") }
}

private fun eq(name: String, got: Any?, want: Any?) = check(name, got == want, "got <$got> want <$want>")

private fun read(src: File, rel: String): String = File(src, "com/lulabs/consolu/$rel").readText()

private fun count(hay: String, needle: String): Int {
    var n = 0; var i = hay.indexOf(needle)
    while (i >= 0) { n++; i = hay.indexOf(needle, i + needle.length) }
    return n
}

// ------------------------------------------------------------------------------------------------ 1 guard (SEC40-1)
private fun guardCases(src: File) {
    HostGoneGuard.clearForTest()
    check("saved host → allowed", HostGoneGuard.mayConnect("h1", saved = true))
    check("deleted + Undo over (never held / released) → refused", !HostGoneGuard.mayConnect("h1", saved = false))
    HostGoneGuard.hold("h1")
    check("deleted + Undo pending (held) → allowed", HostGoneGuard.mayConnect("h1", saved = false))
    check("isHeld while the window is open", HostGoneGuard.isHeld("h1"))
    check("a hold is per host (h2 still refused)", !HostGoneGuard.mayConnect("h2", saved = false))
    HostGoneGuard.release("h1")
    check("window over (released) → refused again", !HostGoneGuard.mayConnect("h1", saved = false))
    check("released → not held", !HostGoneGuard.isHeld("h1"))
    // fix43 (SEC41-1, deliberate edit): a quick connect is one ConnectFlow.quickConnect MARKED, not any "quick-" id
    HostGoneGuard.markQuick("quick-demo@box.example:22")
    check("quick connect (\"quick-…\", never saved) → allowed", HostGoneGuard.mayConnect("quick-demo@box.example:22", saved = false))
    check("quick connect allowed with no hold at all", !HostGoneGuard.isHeld("quick-demo@box.example:22"))
    check("\"quick-\" must be a prefix (\"xquick-1\" refused)", !HostGoneGuard.mayConnect("xquick-1", saved = false))
    check("an empty id is refused", !HostGoneGuard.mayConnect("", saved = false))
    check("heldNow parameter honoured", HostGoneGuard.mayConnect("h3", saved = false, heldNow = true))
    // Undo used: the host is back in the store (saved), then the hold is released — still allowed (saved)
    HostGoneGuard.hold("h4"); HostGoneGuard.release("h4")
    check("Undo used: back in the store → allowed after release", HostGoneGuard.mayConnect("h4", saved = true))
    // double hold / double release are harmless (a set, not a counter: the latest window decides)
    HostGoneGuard.hold("h5"); HostGoneGuard.hold("h5"); HostGoneGuard.release("h5")
    check("hold twice, release once → released (set semantics)", !HostGoneGuard.isHeld("h5"))
    HostGoneGuard.release("h5")
    check("release of an unheld id is a no-op", !HostGoneGuard.isHeld("h5"))
    // thread safety: 8 threads × 2,000 hold/release pairs on their own ids, then every id is released
    val threads = (0 until 8).map { k ->
        Thread { for (i in 0 until 2_000) { val id = "t$k-${i % 17}"; HostGoneGuard.hold(id); HostGoneGuard.release(id) } }
    }
    threads.forEach { it.start() }; threads.forEach { it.join() }
    val stuck = (0 until 8).flatMap { k -> (0 until 17).map { "t$k-$it" } }.count { HostGoneGuard.isHeld(it) }
    eq("8 threads × 2,000 hold/release: nothing left held", stuck, 0)
    HostGoneGuard.clearForTest()

    val reg = read(src, "service/SessionRegistry.kt")
    check("registry: every attempt re-checks the store and the guard",
        reg.contains("val stored = hosts.get(live.info.host.id)") && // fix43 (SEC41-1, deliberate edit): the hold is read first
            reg.contains("val heldNow = HostGoneGuard.isHeld(live.info.host.id)\n        val stored = hosts.get(live.info.host.id)") &&
            reg.contains("if (stored == null && !HostGoneGuard.mayConnect(live.info.host.id, saved = false, heldNow = heldNow)) {"))
    check("registry: a refused attempt logs and closes the session",
        reg.contains("event(live, \"attempt_refused host_deleted\")") && reg.contains("notifier.post(Runnable { close(id) })"))
    check("registry: falls back to the session's snapshot only when allowed", reg.contains("val host = stored ?: live.info.host"))
    eq("registry: the unguarded fallback line is gone", count(reg, "val host = hosts.get(live.info.host.id) ?: live.info.host"), 0)
    check("registry: HostGoneGuard has no android.* reference",
        reg.substringAfter("object HostGoneGuard {").let { !it.contains("android.") })
    val cf = read(src, "ui/connect/ConnectFlow.kt")
    // fix43 (UX41-3, deliberate edit): the connect refusal now says "…can't connect" (hostGoneConnectSnack)
    check("ConnectFlow.connect refuses a gone host first", cf.contains("fun connect(host: Host, bringToFront: Boolean = false) {\n        if (goneHost(host)) { hostGoneConnectSnack(host); return }")) // 1.2 C31: signature gained bringToFront in 1.1 fix48b; rule unchanged
    val retryAt = cf.indexOf("fun retry(s: SessionInfo) {")
    val goneAt = cf.indexOf("if (goneHost(s.host)) { Backend.sessions(act).close(s.id); hostGoneSnack(s.host); return }")
    val hkAt = cf.indexOf("FailureCause.HOST_KEY_CHANGED) { showHostKeyChanged(s)")
    check("ConnectFlow.retry: gone host → card removed + snack, before the host-key branch",
        retryAt in 0 until goneAt && goneAt < hkAt, "retry=$retryAt gone=$goneAt hk=$hkAt")
    check("ConnectFlow.goneHost asks the guard with saved = in the store",
        cf.contains("HostGoneGuard.mayConnect(host.id, saved = Backend.stores(act).hosts.get(host.id) != null)"))
    val ws = read(src, "ui/workspace/WorkspaceActivity.kt")
    eq("Workspace reconnects all go through flow.retry / flow.connect (no direct registry retry)",
        Regex("""sessions\([^)]*\)\.retry\(""").findAll(ws).count(), 0)
    val ea = read(src, "ui/edit/EditorActivity.kt")
    check("editor reconnect: a gone host's session copy is never dialled",
        ea.contains("if (!com.lulabs.consolu.service.HostGoneGuard.mayConnect(host.id, saved = stored != null)) {"))
    val hu = read(src, "ui/hosts/HostUndo.kt")
    check("HostUndo: the window holds the host and ends by its own timer",
        hu.contains("HostGoneGuard.hold(h.id)") && hu.contains("main.postDelayed(w.timer, ms)") && hu.contains("main.postDelayed(w.timer, windowMs(act))"))
    check("HostUndo: windows end when their activity is destroyed",
        hu.contains("registerActivityLifecycleCallbacks") && hu.contains("override fun onActivityDestroyed(activity: Activity)"))
    check("HostUndo: the window follows the a11y recommended timeout",
        hu.contains("getRecommendedTimeoutMillis(HostSnacks.ACTION_MS.toInt()") && hu.contains("+ Motion.STD + Motion.FAST + GRACE_MS"))
    check("HostUndo: finalize ends the sessions BEFORE releasing (then the registry refuses)",
        hu.indexOf("endSessions(act, h.id, undoOver = true)").let { e -> e >= 0 && e < hu.indexOf("HostGoneGuard.release(h.id) // after the sessions end") })
    check("HostUndo: restored meanwhile → just released", hu.contains("if (Backend.stores(act).hosts.get(h.id) != null) { HostGoneGuard.release(h.id); return }"))
    check("HostUndo: isPending = the guard's hold", hu.contains("fun isPending(hostId: String): Boolean = HostGoneGuard.isHeld(hostId)"))
    check("HostUndo: live-session delete snack uses the plural", hu.contains("Fmt.plural(act, R.plurals.p10x_host_deleted_live, live, h.displayName, live)"))
    eq("HostUndo: fix41 shape endSessions(undoOver = false) ×2", count(hu, "endSessions(act, h.id, undoOver = false)"), 2)
    eq("HostUndo: fix41 shape endSessions(undoOver = true) ×1", count(hu, "endSessions(act, h.id, undoOver = true)"), 1)
}

// ------------------------------------------------------------------------------------------------ 2 tabset (SEC40-3)
private class T(val id: Int, val ep: String?, val used: Long)

private fun tabsetCases(src: File) {
    fun pick(vararg t: T) = TabRules.onEndpointOfLatest(t.toList(), { it.used }, { it.ep }).map { it.id }
    eq("two endpoints, latest on B → only B's tabs", pick(T(1, "A", 10), T(2, "B", 30), T(3, "A", 20), T(4, "B", 5)), listOf(2, 4))
    eq("two endpoints, latest on A → only A's tabs (strip order kept)", pick(T(1, "A", 40), T(2, "B", 30), T(3, "A", 20)), listOf(1, 3))
    eq("one endpoint → every tab", pick(T(1, "A", 1), T(2, "A", 2), T(3, "A", 3)), listOf(1, 2, 3))
    eq("empty → empty", pick(), emptyList<Int>())
    eq("a single tab → itself", pick(T(7, "A", 1)), listOf(7))
    eq("ties on lastUsed keep the first max", pick(T(1, "A", 5), T(2, "B", 5)), listOf(1))
    eq("latest's endpoint unknown (null) → only unknown ones (TabSetStore.save then keeps nothing)",
        pick(T(1, "A", 1), T(2, null, 9), T(3, null, 2)), listOf(2, 3))
    val ea = read(src, "ui/edit/EditorActivity.kt")
    // 1.2.27 C62-B retarget (fix90 item 2): the loop now reads the host's tabs as `all0` and drops the discarded ones first
    // (`val all = DiscardRules.kept(all0, dropDirty) …`); the endpoint rule below still runs on that list, unchanged
    check("rememberTabsForNav: per host, only the latest tab's endpoint",
        ea.contains("for ((hostId, all0) in tabs.groupBy { it.session.hostId }) {") &&
            ea.contains("val all = DiscardRules.kept(all0, dropDirty) { it.ui.dirty }") &&
            ea.contains("val list = TabRules.onEndpointOfLatest(all, { it.lastUsed }, { TabSetStore.endpoint(this, hostId, it.st.sessionId) })") &&
            ea.contains("if (list.isEmpty()) continue"))
    check("rememberTabsForNav: still saved for that list's session (fix40 SEC39-2 shape)",
        ea.contains("}, list.first().st.sessionId) // fix40 (SEC39-2)"))
    val tr = read(src, "ui/edit/TabRules.kt")
    check("TabRules stays pure (no android.*)", !Regex("""(?m)^import android\.""").containsMatchIn(tr))
}

// ------------------------------------------------------------------------------------------------ 3 names (SEC40-2)
private fun info(id: Int, path: String, dirty: Boolean = false, used: Long = id.toLong()) =
    TabRules.Info(id, "h", path, dirty, 10, used)

private fun namesCases(src: File) {
    val rlo = "invoice\u202Efdp.exe"
    eq("Names.visible: U+202E shown as U+FFFD", Names.visible(rlo), "invoice\uFFFDfdp.exe")
    eq("Names.visible is idempotent", Names.visible(Names.visible(rlo)), Names.visible(rlo))
    eq("Names.visible leaves plain names alone", Names.visible("nginx.conf"), "nginx.conf")
    eq("Names.visible keeps ZWJ (emoji / Indic)", Names.visible("a\u200Db"), "a\u200Db")
    // the editor's labels: dedup on the raw paths, then cleaned (EditorActivity.tabLabels)
    val tabs = listOf(info(0, "/srv/a/$rlo"), info(1, "/srv/b/$rlo"), info(2, "/etc/x\u2066y.conf", dirty = true, used = 9))
    val shown = TabRules.labels(tabs).map { Names.visible(it) }
    eq("labels: same raw base name → folder suffix still tells them apart", shown.distinct().size, 3)
    check("labels: no bidi / isolate control survives", shown.none { s -> s.any { it == '\u202E' || it == '\u2066' } }, "$shown")
    eq("labels: the first label", shown[0], "invoice\uFFFDfdp.exe · a")
    val lt = TabRules.leaveText(tabs, shown)
    eq("leave question names come from the cleaned labels", lt.names, listOf("x\uFFFDy.conf"))

    // the grep gate (sec-vc40: "getString(R.string.fl_…, *.name)"): no raw server name / label / path at a display site
    val gate = Regex("""getString\(R\.string\.(fl_\w+|ed_sv_\w+|ed_failed_title|ed_editor_label|p5t_git_file_a11y|p5t_git_from),\s*(e\.name|rv\.name|f\.name|t\.label|s\.label|c\.path|h\.path|it\.name|baseName\([^)]*\))\s*[,)]""")
    val hits = ArrayList<String>()
    src.walkTopDown().filter { it.isFile && it.name.endsWith(".kt") }.forEach { f ->
        f.readLines().forEachIndexed { i, l -> if (gate.containsMatchIn(l)) hits.add("${f.name}:${i + 1}") }
    }
    eq("grep gate: no raw file name / label / path in a fl_ / ed_ / Git display string", hits, emptyList<String>())
    val ea = read(src, "ui/edit/EditorActivity.kt")
    eq("editor: TabRules.labels(infos()) only inside tabLabels()", count(ea, "TabRules.labels(infos())"), 1)
    check("editor: tabLabels cleans each label", ea.contains("private fun tabLabels(): List<String> = TabRules.labels(infos()).map { shown(it) }"))
    check("editor: shown = Names.visible", ea.contains("private fun shown(s: String): String = com.lulabs.consolu.ui.files.model.Names.visible(s)"))
    // 1.2.27 C62-B RETARGET (fix90 item 1c): the leave question's names come from UnsavedNames.shown (Names.visible on each)
    check("editor: leave question uses the cleaned labels", ea.contains("val labels = UnsavedNames.shown(UnsavedNames.distinct(dirty.map {"))
    val rawBase = ea.lines().filter { it.contains("baseName(session.path)") && !it.contains("shown(baseName(session.path))") && !it.contains("ClipData.newPlainText") }
    eq("editor: every displayed baseName(session.path) is cleaned (clip labels excepted)", rawBase, emptyList<String>())
    check("editor: title folder line cleaned", ea.contains("val dn = shown(dirName(session.path))") && ea.contains("shown(dirName(session.path)), 12f"))
    val fa = read(src, "ui/files/FilesActivity.kt")
    eq("Files: all 6 TransferJob labels stored through Names.visible", count(fa, "TransferJob("), 6)
    eq("Files: …and each one's label arg is cleaned",
        count(fa, "Names.visible(e.name), e.path") + count(fa, "Names.visible(e.name), dest") +
            count(fa, "Names.visible(it.name), it.path") + count(fa, "Names.visible(s.displayName), FsPath.join"), 6)
    check("Files: crumb TalkBack label cleaned", fa.contains("Names.visible(com.lulabs.consolu.core.sftp.SftpPaths.display(c.path))"))
    check("Files: crumb overflow menu cleaned (go keeps h.path)",
        fa.contains("MenuItem(R.drawable.ic_cl_folder, Names.visible(com.lulabs.consolu.core.sftp.SftpPaths.display(h.path))) { go(h.path) }"))
    val fv = read(src, "ui/files/FileViewer.kt")
    check("viewer: opening / failed / error title cleaned",
        fv.contains("fl_viewer_opening, com.lulabs.consolu.ui.files.model.Names.visible(e.name))") &&
            fv.contains("fl_viewer_failed, com.lulabs.consolu.ui.files.model.Names.visible(e.name)") &&
            // C73-B 1.2.38 (fix100 item 1): failed() names the cleaned title first, then sets it (same behaviour).
            // C73-T (rev-vc85 SHOULD-1): the two lines must be ONE adjacent block (FileViewer.kt failed()), so a raw
            // title in set() can't hide behind a stray comment carrying the set() text; old one-line shape dropped.
            fv.contains("val name = com.lulabs.consolu.ui.files.model.Names.visible(e.name)\n" +
                "        val st = EmptyState(a).set(R.drawable.ic_cl_alert, name, msg"))
    check("rename failed cleaned", read(src, "ui/files/FilesDialogs.kt").contains("fl_rename_failed, Names.visible(e.name)"))
    val tsh = read(src, "ui/files/TransfersSheet.kt")
    check("transfers: cancel / retry labels cleaned",
        tsh.contains("fl_tr_cancel, com.lulabs.consolu.ui.files.model.Names.visible(s.label))") &&
            tsh.contains("fl_tr_retry, com.lulabs.consolu.ui.files.model.Names.visible(s.label))"))
    val sv = read(src, "ui/edit/save/SaveSheet.kt")
    check("save sheet: title / sub cleaned",
        sv.contains("ed_sv_saving_title, com.lulabs.consolu.ui.files.model.Names.visible(rv.name))") &&
            sv.contains("subParts += com.lulabs.consolu.ui.files.model.Names.visible(rv.name)") &&
            sv.contains("subV?.text = com.lulabs.consolu.ui.files.model.Names.visible(rv.name)"))
    val git = read(src, "ui/git/GitActivity.kt")
    check("Git header: name / folder / branch / upstream / subject through GitLink.shown",
        git.contains("nameV.text = GitLink.shown(h.name)") && git.contains("GitLink.shown(SftpPaths.display(h.top))") &&
            git.contains("h.branch?.let { GitLink.shown(it) }") && git.contains("val up = h.upstream?.let { GitLink.shown(it) }") &&
            git.contains("val subj = h.subject?.let { GitLink.shown(it) }"))
    check("Git rows: name / from / folder through GitLink.shown; openDiff keeps the entry",
        git.contains("val fname = GitLink.shown(f.name)") && git.contains("p5t_git_file_a11y, fname,") &&
            git.contains("GitLink.shown(f.entry.origPath ?: \"\")") && git.contains("GitLink.shown(f.dir)") &&
            git.contains("row.setOnClickListener { openDiff(f.entry, f.badge) }"))
}

// ------------------------------------------------------------------------------------------------ 4 source shapes
private fun sourceCases(src: File) {
    val st = read(src, "ui/sessions/SessionsTab.kt")
    check("U2: the reason line gets 2 lines at the huge text sizes", st.contains(".apply { if (Ui.hugeText(act)) maxLines = 2 }"))
    check("U3: failed + gone → click label = remove, no custom Close session",
        st.contains("click = if (failed && gone) act.getString(R.string.p10x_session_remove_a11y, s.host.displayName)") &&
            st.contains("custom = if (failed && gone) emptyList() else listOf(act.getString(R.string.cl_ws_close_session) to { close(s) })"))
    val fa = read(src, "ui/files/FilesActivity.kt")
    check("U5: selection bar buttons carry a tooltip", fa.contains("b.tooltipText = label"))
    check("U5: …and keep their enabled state", fa.contains("b.isEnabled = enabled"))
    val git = read(src, "ui/git/GitActivity.kt").lines()
    val rel = git.indexOfFirst { it.contains("private fun relA11y(") }
    check("U6: the N3 KDoc sits right above relA11y", rel > 0 && git[rel - 1].trim().startsWith("/** review-ux-0.5 N3"), "line ${rel + 1}")
    val he = read(src, "ui/hosts/HostEditActivity.kt")
    // fix42b (A-S1): fix42's defensive A1-20 (a)/(b) code is reverted (the vc40 trace showed neither cause exists)
    check("1 (A-S1): fix42's insets-animation bar code is gone", !he.contains("setWindowInsetsAnimationCallback(") &&
        !he.contains("DISPATCH_MODE_STOP") && !he.contains("translationY"))
    check("1 (A-S1): fix42's clear-focus-on-IME-hide is gone", !he.contains("imeWasUp") && !he.contains("?.clearFocus()\n            imeWasUp"))
    check("1 (A-S1): system Back goes through onSystemBack (EditorBack rule)", he.contains("back = BackHandle(this, onBack = { onSystemBack() })") &&
        he.contains("when (EditorBack.step(stage.topShowing() != null, imeVisible(), imeHideAsked, findOpen = false)) {")) // fix43 SEC41-5 (deliberate edit)
    check("1 (A-S1): keyboard up → only hide it", he.contains("EditorBack.Step.HIDE_IME -> { imeHideAsked = true; hideImeNow() }"))
    check("1 (A-S1): otherwise leave() (LeaveGate)", he.contains("EditorBack.Step.CLOSE_FIND, EditorBack.Step.LEAVE -> leave()"))
    check("1 (A-S1): an overlay gets its own Back", he.contains("EditorBack.Step.NONE -> stage.topShowing()?.escape()"))
    check("1 (A-S1): insets clear the hide-asked flag", he.contains("imeHideAsked = EditorBack.afterInsets(imeHideAsked, imeSeenUp, imeUp)") &&
        he.contains("imeSeenUp = imeUp"))
    check("1 (A-S1): ✕ Close stays an explicit leave()", he.contains(".nav(R.drawable.ic_cl_x, getString(R.string.cl_close)) { leave() }"))
    eq("1 (A-S1): leave() is reached from ✕ + onSystemBack only (2 call sites + def)", Regex("""(?<![\w.])leave\(\)""").findAll(he).count(), 3)
    val sk = read(src, "ui/kit/Stage.kt")
    check("A-M1: ActionRow.clipped uses the one-line rule", sk.contains("return !FitRules.actionWholeSideBySide(n, ell, c.measuredWidth, c.minimumWidth)"))
    check("A-M1: ActionRow still stacks via KitRules.stackActions", sk.contains("KitRules.stackActions(avail, used, anyCut, count)") &&
        sk.contains("if (clipped(c)) cut = true"))
    val wsa = read(src, "ui/workspace/WorkspaceActivity.kt")
    check("A-N1: the note is placed before it shows", wsa.contains("        placeNote()\n        notePill.visibility = View.VISIBLE"))
    check("A-N1: one terminal row + 8 dp under the terminal's top",
        wsa.contains("val below = (a[1] - b[1]).coerceAtLeast(0) + tv.paddingTop + tv.cellHeight + dp(this, 8)") &&
            wsa.contains("top = below.coerceAtMost((termBody.height - dp(this, 56)).coerceAtLeast(dp(this, 8)))"))
    check("A-N1: timing unchanged (recommended timeout of ReconnectNote.SHOW_MS)", wsa.contains("am?.getRecommendedTimeoutMillis(ReconnectNote.SHOW_MS.toInt(),"))
    val imp = read(src, "ui/importer/ImportFlow.kt")
    check("3 (R3): paste field = NoAutofillEditText + no personalised learning",
        imp.contains("com.lulabs.consolu.ui.kit.NoAutofillEditText(c)") && imp.contains("EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING"))
    eq("3 (R3): no plain EditText(c) left", Regex("""(?<![\w.])EditText\(c\)""").findAll(imp).count(), 0)
    val ht = read(src, "ui/hosts/HostsTab.kt")
    check("4 (R1): group header speaks name + count words, one heading stop",
        ht.contains("Fmt.plural(act, R.plurals.p4h_group_hosts, hs.size, hs.size)") &&
            ht.contains("isScreenReaderFocusable = true; isAccessibilityHeading = true") &&
            ht.contains("getChildAt(0)?.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO"))
    val ea = read(src, "ui/edit/EditorActivity.kt")
    check("5 (A1-22a): Go to line focuses its field after the dialog shows",
        ea.contains("if (f.isAttachedToWindow && d.isShowing) f.focus()") && ea.contains("Motion.STD + 80L"))
}

// ------------------------------------------------------------------------------------------------ 5 strings + item 9
private fun strings(f: File): Map<String, String> {
    val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(f)
    val nl = doc.getElementsByTagName("string"); val m = LinkedHashMap<String, String>()
    for (i in 0 until nl.length) { val e = nl.item(i) as org.w3c.dom.Element; m[e.getAttribute("name")] = e.textContent }
    return m
}

private fun plural(f: File, name: String): Map<String, String> {
    val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(f)
    val nl = doc.getElementsByTagName("plurals")
    for (i in 0 until nl.length) {
        val e = nl.item(i) as org.w3c.dom.Element
        if (e.getAttribute("name") != name) continue
        val items = e.getElementsByTagName("item"); val m = LinkedHashMap<String, String>()
        for (k in 0 until items.length) { val it = items.item(k) as org.w3c.dom.Element; m[it.getAttribute("quantity")] = it.textContent }
        return m
    }
    return emptyMap()
}

private fun stringCases(res: File, test: File) {
    val enF = File(res, "values/p10x_strings.xml"); val zhF = File(res, "values-zh-rTW/p10x_strings.xml")
    val en = strings(enF); val zh = strings(zhF)
    eq("p10x string keys: EN = zh", en.keys, zh.keys)
    eq("U4 EN host_gone", en["p10x_session_host_gone"], "%s was deleted, so its session was removed")
    eq("U4 zh remove_a11y", zh["p10x_session_remove_a11y"], "從工作階段清單移除 %s")
    eq("zh host_gone unchanged (UX40-4: fine)", zh["p10x_session_host_gone"], "%s 已刪除，工作階段已關閉")
    val pe = plural(enF, "p10x_host_deleted_live"); val pz = plural(zhF, "p10x_host_deleted_live")
    eq("plural EN quantities", pe.keys, setOf("one", "other"))
    eq("plural zh quantities", pz.keys, setOf("other"))
    check("plural args %1\$s + %2\$d in EN other and zh other",
        listOf(pe["other"], pz["other"]).all { it != null && it.contains("%1\$s") && it.contains("%2\$d") })
    check("plural EN one names the host", pe["one"]?.contains("%1\$s") == true)
    val who = Regex("(?i)\\b(example-" + "owner|example-" + "assistant)\\b")
    check("no personal / agent name in the p10x strings", !who.containsMatchIn(enF.readText()) && !who.containsMatchIn(zhF.readText()))
    // item 9: no personal fixture user name left anywhere in test/jvm (this file uses neutral placeholder words)
    val nm = Regex("(?i)example-" + "owner")
    val left = test.walkTopDown().filter { it.isFile && (it.name.endsWith(".kt") || it.name.endsWith(".txt") || it.name.endsWith(".json")) }
        .flatMap { f -> f.readLines().mapIndexedNotNull { i, l -> if (nm.containsMatchIn(l)) "${f.path}:${i + 1}" else null } }.toList()
    eq("item 9: no personal fixture name in test/jvm", left, emptyList<String>())
}

// ------------------------------------------------------------------------------------------------ 6 back (fix42b A-S1)
private fun backCases() {
    fun s(overlay: Boolean, imeUp: Boolean, asked: Boolean) = EditorBack.step(overlay, imeUp, asked, findOpen = false)
    eq("A-S1: dirty form, keyboard up, Back #1 → hide the keyboard only", s(false, true, false), EditorBack.Step.HIDE_IME)
    eq("A-S1: keyboard down, Back → leave (LeaveGate: Discard? when dirty)", s(false, false, false), EditorBack.Step.LEAVE)
    eq("A-S1: lost hide (insets still up, already asked) → leave: two Backs never both do nothing", s(false, true, true), EditorBack.Step.LEAVE)
    eq("A-S1: an overlay up → its own Back (NONE), keyboard or not", listOf(s(true, true, false), s(true, false, false), s(true, true, true)),
        listOf(EditorBack.Step.NONE, EditorBack.Step.NONE, EditorBack.Step.NONE))
    var combos = 0; var finds = 0
    for (o in listOf(false, true)) for (u in listOf(false, true)) for (a in listOf(false, true)) { combos++; if (s(o, u, a) == EditorBack.Step.CLOSE_FIND) finds++ }
    eq("A-S1: no find step on the host editor (8 combos)", "$combos/$finds", "8/0")
    eq("A-S1: insets up → down clear the flag", EditorBack.afterInsets(true, wasUp = true, nowUp = false), false)
    eq("A-S1: keyboard back up for new typing clears the flag", EditorBack.afterInsets(true, wasUp = false, nowUp = true), false)
    eq("A-S1: no visibility change keeps the flag (lost hide)", EditorBack.afterInsets(true, wasUp = true, nowUp = true), true)
    // the vc40 row 7 trace (dirty form, Username focused, keyboard up → Back → tap 「Save & connect」), replayed on the rule
    var imeUp = true; var asked = false; var dialog = false
    fun back() = when (s(false, imeUp, asked)) {
        EditorBack.Step.HIDE_IME -> { asked = true; true }
        EditorBack.Step.LEAVE, EditorBack.Step.CLOSE_FIND -> { dialog = true; true }
        EditorBack.Step.NONE -> false
    }
    fun insets(up: Boolean) { asked = EditorBack.afterInsets(asked, imeUp, up); imeUp = up }
    back(); insets(false)
    check("A-S1 replay: Back #1 → keyboard gone, NO 「Discard changes?」 (the tap reaches Save & connect)", !imeUp && !dialog && !asked)
    back()
    check("A-S1 replay: Back #2 → 「Discard changes?」", dialog)
    imeUp = true; asked = false; dialog = false
    back(); back() // the keyboard never reported gone (lost hide): the 2nd Back still leaves
    check("A-S1 replay: lost hide → Back #2 still asks (never two silent Backs)", dialog)
}

// ------------------------------------------------------------------------------------------------ 7 fit (fix42b A-M1)
private fun fitCases() {
    check("A-M1: one line, not ellipsized, at/above the minimum → side by side", FitRules.actionWholeSideBySide(1, false, 200, 128))
    check("A-M1: exactly the minimum width → still whole", FitRules.actionWholeSideBySide(1, false, 128, 128))
    check("A-M1: 「Disc / ard」 shape (2 lines, no ellipsis, above the minimum) → not whole → the row stacks",
        !FitRules.actionWholeSideBySide(2, false, 242, 128))
    check("A-M1: 3 lines → not whole", !FitRules.actionWholeSideBySide(3, false, 300, 128))
    check("A-M1: ellipsized → not whole (kit10 rule kept)", !FitRules.actionWholeSideBySide(1, true, 200, 128))
    check("A-M1: squeezed under the minimum → not whole (kit10 rule kept)", !FitRules.actionWholeSideBySide(1, false, 127, 128))
    check("A-M1: no text layout (0 lines, not a TextView) → judged by width only", FitRules.actionWholeSideBySide(0, false, 128, 128))
}

fun main() {
    val src = File(System.getProperty("fix42.src") ?: "app/src/main/java")
    val res = File(System.getProperty("fix42.res") ?: "app/src/main/res")
    val test = File(System.getProperty("fix42.test") ?: "test/jvm")
    val groups = linkedMapOf<String, () -> Unit>(
        "guard" to { guardCases(src) }, "tabset" to { tabsetCases(src) }, "names" to { namesCases(src) },
        "source" to { sourceCases(src) }, "strings" to { stringCases(res, test) }, "back" to { backCases() }, "fit" to { fitCases() },
    )
    for ((g, run) in groups) {
        val p0 = pass; val f0 = fail
        try { run() } catch (e: Throwable) { fail++; failures.add("$g: threw $e") }
        println(String.format("   %-8s %3d pass %3d fail", g, pass - p0, fail - f0))
    }
    for ((i, f) in failures.withIndex()) println("FAIL ${i + 1}) $f")
    println("FIX42 TOTAL pass=$pass fail=$fail")
    println(if (fail == 0) "RESULT OK" else "RESULT FAILED")
    if (fail != 0) System.exit(1)
}

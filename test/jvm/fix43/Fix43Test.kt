// Lu Labs — Consolu 1.0, round-5 lane fix43 (coordinator C22): JVM tests for the vc41 review NITs + vc40c N-1..N-4 + A-N2.
// Pure JVM (no android.*; tools/fix43_test.sh gates that), compiled with:
//   - the REAL `object HostGoneGuard` block, extracted by tools/fix43_test.sh from service/SessionRegistry.kt (SEC41-1),
//   - ui/sessions/SessionCardRules.kt (UX41-1), ui/edit/TabRules.kt (SEC41-2 fromOrigin, N-3 keepForRestore / recentFirst),
//     ui/edit/EditorBack.kt (SEC41-5), ui/kit/FitRules.kt (UX41-4 wordBreaksOnly) and ui/files/model/Names.kt.
// Reads the tree by path:  -Dfix43.src=app/src/main/java   -Dfix43.res=app/src/main/res   -Dfix43.test=test/jvm
// Groups: 1 guard (SEC41-1) · 2 tabset (SEC41-2) · 3 glance (SEC41-3 + A-N2) · 4 fields (SEC41-4) · 5 back (SEC41-5)
//         6 cards (UX41-1) · 7 workspace (UX41-2 + N-4) · 8 strings (UX41-3) · 9 bar (UX41-4 = N-1) · 10 files (N-2)
//         11 restore (N-3)
package com.lulabs.consolu.fix43

import com.lulabs.consolu.service.HostGoneGuard
import com.lulabs.consolu.ui.edit.EditorBack
import com.lulabs.consolu.ui.edit.TabRules
import com.lulabs.consolu.ui.kit.FitRules
import com.lulabs.consolu.ui.sessions.SessionCardRules
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

private var pass = 0
private var fail = 0
private val failures = ArrayList<String>()
private val groups = LinkedHashMap<String, IntArray>()
private var group = "?"

private fun check(name: String, ok: Boolean, detail: String = "") {
    val g = groups.getOrPut(group) { IntArray(2) }
    if (ok) { pass++; g[0]++ } else { fail++; g[1]++; failures.add("[$group] $name${if (detail.isNotEmpty()) " — $detail" else ""}") }
}

private fun eq(name: String, got: Any?, want: Any?) = check(name, got == want, "got <$got> want <$want>")

private fun read(src: File, rel: String): String = File(src, "com/lulabs/consolu/$rel").readText()

private fun count(hay: String, needle: String): Int {
    var n = 0; var i = hay.indexOf(needle)
    while (i >= 0) { n++; i = hay.indexOf(needle, i + needle.length) }
    return n
}

/** The text of the function whose header line contains [header] (to the next line that starts a sibling member). */
private fun fnBody(text: String, header: String): String {
    val i = text.indexOf(header)
    if (i < 0) return ""
    var depth = 0; var j = text.indexOf('{', i); if (j < 0) return ""
    val start = j
    while (j < text.length) {
        when (text[j]) { '{' -> depth++; '}' -> { depth--; if (depth == 0) return text.substring(start, j + 1) } }
        j++
    }
    return text.substring(start)
}

// ------------------------------------------------------------------------------------------------ 1 guard (SEC41-1)
private fun guardCases(src: File) {
    group = "guard"
    HostGoneGuard.clearForTest()
    val q = "quick-ops@box.example:22"
    check("an unmarked \"quick-\" id that left the store (a Remember-saved or restored quick host) → refused",
        !HostGoneGuard.mayConnect(q, saved = false))
    HostGoneGuard.markQuick(q)
    check("a quick connect made by ConnectFlow.quickConnect (marked) → allowed", HostGoneGuard.mayConnect(q, saved = false))
    check("isQuick after markQuick", HostGoneGuard.isQuick(q))
    // Remember saved it (hosts.save keeps the id), then it is deleted: HostUndo.delete → hold
    HostGoneGuard.hold(q)
    check("a delete ends the quick mark", !HostGoneGuard.isQuick(q))
    check("saved \"quick-\" host deleted, Undo pending (held) → allowed", HostGoneGuard.mayConnect(q, saved = false))
    HostGoneGuard.release(q)
    check("saved \"quick-\" host deleted + Undo over → REFUSED (the SEC41-1 case)", !HostGoneGuard.mayConnect(q, saved = false))
    check("…and still allowed while it's in the store (Undo used)", HostGoneGuard.mayConnect(q, saved = true))
    HostGoneGuard.markQuick("h-saved-1")
    check("markQuick ignores an id without the quick prefix", !HostGoneGuard.isQuick("h-saved-1"))
    check("heldNow = true read before the store → allowed (the race note)", HostGoneGuard.mayConnect("h9", saved = false, heldNow = true))
    check("heldNow = false, not saved, not quick → refused", !HostGoneGuard.mayConnect("h9", saved = false, heldNow = false))
    check("firstNotice: once per session", HostGoneGuard.firstNotice("s1") && !HostGoneGuard.firstNotice("s1") && HostGoneGuard.firstNotice("s2"))
    HostGoneGuard.clearForTest()
    check("clearForTest forgets marks + notices", !HostGoneGuard.isQuick(q) && HostGoneGuard.firstNotice("s1"))
    HostGoneGuard.clearForTest()
    // thread safety of the new sets
    val ts = (1..8).map { k -> Thread { for (i in 0 until 500) { HostGoneGuard.markQuick("quick-$k-$i"); HostGoneGuard.firstNotice("t$k-$i") } } }
    ts.forEach { it.start() }; ts.forEach { it.join() }
    check("4000 concurrent marks all land", (1..8).all { k -> (0 until 500).all { HostGoneGuard.isQuick("quick-$k-$it") } })
    HostGoneGuard.clearForTest()

    val reg = read(src, "service/SessionRegistry.kt")
    val iHeld = reg.indexOf("val heldNow = HostGoneGuard.isHeld(live.info.host.id)")
    val iStore = reg.indexOf("val stored = hosts.get(live.info.host.id)")
    check("runAttemptInner reads the hold BEFORE the store", iHeld in 0 until iStore, "held@$iHeld store@$iStore")
    check("runAttemptInner passes heldNow", reg.contains("if (stored == null && !HostGoneGuard.mayConnect(live.info.host.id, saved = false, heldNow = heldNow)) {"))
    val iSaveIf = reg.indexOf("            if (p.save) {")
    val iSkip = reg.indexOf("if (HostGoneGuard.isHeld(host.id) && hosts.get(host.id) == null) return answer")
    val iPut = reg.indexOf("val ref = vault.putChars(VaultKind.PASSWORD, answer, label = host.displayName)")
    check("passwordFor: Remember during the Undo window skips the save (before putChars / hosts.save), the answer is still used",
        iSaveIf in 0 until iSkip && iSkip < iPut, "if@$iSaveIf skip@$iSkip put@$iPut")
    eq("passwordFor: one skip line", count(reg, "if (HostGoneGuard.isHeld(host.id) && hosts.get(host.id) == null) return answer"), 1)
    check("guard: no prefix-only quick test left", !reg.contains("saved || hostId.startsWith(QUICK_PREFIX) || heldNow") &&
        reg.contains("saved || isQuick(hostId) || heldNow"))
    check("guard: hold ends the quick mark", reg.contains("fun hold(hostId: String) { quick.remove(hostId); held.add(hostId) }"))
    val cf = read(src, "ui/connect/ConnectFlow.kt")
    val qc = fnBody(cf, "fun quickConnect(")
    check("quickConnect marks only a host it made (existing == null), before connect",
        qc.contains("if (existing == null) com.lulabs.consolu.service.HostGoneGuard.markQuick(host.id)") &&
            qc.indexOf("HostGoneGuard.markQuick(host.id)") < qc.lastIndexOf("connect(host)"))
    eq("markQuick has exactly one caller in the tree", src.walkTopDown().filter { it.isFile && it.name.endsWith(".kt") }
        .sumOf { count(it.readText(), "HostGoneGuard.markQuick(") }, 1)
    val st = read(src, "ui/sessions/SessionsTab.kt")
    check("Sessions card: gone uses the guard's quick mark",
        st.contains("quick = com.lulabs.consolu.service.HostGoneGuard.isQuick(s.host.id)) // fix43 SEC41-1"))
    eq("SessionCardRules.hostGone: a saved-then-deleted \"quick-\" id with no mark is gone",
        SessionCardRules.hostGone("quick-u@h:22", saved = false, quick = false), true)
    eq("SessionCardRules.hostGone: a marked quick connect is never gone", SessionCardRules.hostGone("quick-u@h:22", saved = false, quick = true), false)
    eq("SessionCardRules.hostGone: default keeps the prefix test (fix41 callers)", SessionCardRules.hostGone("quick-u@h:22", saved = false), false)
    eq("SessionCardRules.hostGone: saved never gone", SessionCardRules.hostGone("h1", saved = true, quick = false), false)
}

// ------------------------------------------------------------------------------------------------ 2 tabset (SEC41-2)
private class T(val id: Int, val origin: String?, val used: Long)

private fun tabsetCases(src: File) {
    group = "tabset"
    fun keep(bound: String?, vararg t: T) = TabRules.fromOrigin(t.toList(), bound) { it.origin }.map { it.id }
    // review case (a): S1 opened /etc/a on endpoint A, S1 died, the entry was re-pointed to B, S2 (on B) opened /etc/b.
    // TabSetStore.endpoint(S1) = the saved entry (B) — before, S1's tab then went into B's set. Origins: tab1 = A, tab2 = B.
    eq("case (a): dead S1 + re-pointed host: only the tab opened on B is kept for B", keep("B", T(1, "A", 10), T(2, "B", 20)), listOf(2))
    eq("case (a'): the latest tab is the old one (S1's) → the set binds to B and A's text still isn't kept",
        keep("B", T(1, "A", 30), T(2, "B", 20)), listOf(2))
    eq("case (b): S1 reconnected (snapshot now B) with text opened on A → dropped", keep("B", T(1, "A", 5)), emptyList<Int>())
    eq("same endpoint → all kept, strip order", keep("A", T(3, "A", 1), T(1, "A", 9), T(2, "A", 5)), listOf(3, 1, 2))
    eq("unknown origin (never opened, no live session) → not kept", keep("A", T(1, null, 1), T(2, "A", 2)), listOf(2))
    eq("unknown bound → nothing kept", keep(null, T(1, null, 1), T(2, "A", 2)), emptyList<Int>())
    eq("empty → empty", keep("A"), emptyList<Int>())
    val ea = read(src, "ui/edit/EditorActivity.kt")
    check("UiState records originEp", ea.contains("var originEp: String? = null"))
    check("newTab records the live session's endpoint", ea.contains("u.originEp = TabSetStore.liveEndpoint(this, hostId, sid)"))
    check("onOpened re-records it when the text arrives",
        ea.contains("TabSetStore.liveEndpoint(this, session.hostId, session.sessionId)?.let { ui.originEp = it }"))
    val nav = fnBody(ea, "internal fun rememberTabsForNav(dropDirty: Boolean = false)") // 1.2.27 C62-B RETARGET: fix90 item 2 parameter
    check("rememberTabsForNav: keeps only tabs from the bound endpoint", nav.contains("val bound = TabSetStore.endpoint(this, hostId, list.first().st.sessionId)") &&
        nav.contains("val kept = TabRules.fromOrigin(list, bound) { it.ui.originEp }"))
    check("rememberTabsForNav: saves kept (not list) via saveOn(expect = bound)",
        nav.contains("TabSetStore.saveOn(this, hostId, bound, recent, kept.filter { it.ui.openError == null }.map { t ->") &&
            !nav.contains("TabSetStore.save(this, hostId, list."))
    check("rememberTabsForNav: fix42's pinned lines intact", nav.contains("if (list.isEmpty()) continue") &&
        nav.contains("}, list.first().st.sessionId) // fix40 (SEC39-2)"))
    val tss = read(src, "ui/edit/TabSetStore.kt")
    val live = fnBody(tss, "internal fun liveEndpoint(")
    check("liveEndpoint: the live session only, never the saved entry", live.contains("Backend.sessions(ctx).session(sessionId)?.host?.takeIf { it.id == hostId }") &&
        !live.contains("hosts?.get(hostId)") && live.contains("?: return null"))
    check("saveOn: nothing kept when the binding moved", tss.contains("endpoint(ctx, hostId, sessionId)?.takeIf { !check || it == expect }"))
    check("TabSetStore: Access hostname, never its auth", !tss.contains(".auth"))
}

// ------------------------------------------------------------------------------------------------ 3 glance (SEC41-3, A-N2)
private fun glanceCases(src: File) {
    group = "glance"
    val g = read(src, "ui/glance/GlanceActivity.kt")
    val raw = listOf(
        "Controls.row(this, c.name, null)", ".sub(c.image, mono = true)", "getString(R.string.p5g_container_a11y, c.name, word, c.image)",
        "Menus.show(stage, c.name,", "stateWord(c.state), c.image)", "Controls.row(this, unit, null)",
        "getString(R.string.p5g_unit_a11y, unit)", "Menus.show(stage, unit,", "getString(R.string.p5g_units_error, u.text)",
        "getString(R.string.p5g_docker_error, c.text)", "Ui.monoText(this, d.mount,", "getString(R.string.p5g_disk_a11y, d.mount,",
        "p5g_disk_used, u, t), d.fs)", "val name = p.title(null)", "Ui.monoText(this, d, 12.5f", "Projects.a11y(this, name, d)",
        "listOfNotNull(head, ab, r.lastSubject)", "r.branch?.let { getString(R.string.p5g_git_branch, it) }",
        "val label = GlanceHub.logLabel(this, src)")
    val left = raw.filter { g.contains(it) }
    eq("grep gate: no raw server text on a shown / spoken Glance site (${raw.size} patterns)", left, emptyList<String>())
    val cleaned = listOf(
        "Controls.row(this, shown(c.name), null).sub(shown(c.image), mono = true)",
        "getString(R.string.p5g_container_a11y, shown(c.name), word, shown(c.image))",
        "Controls.row(this, shown(unit), null)", "getString(R.string.p5g_unit_a11y, shown(unit))",
        "getString(R.string.p5g_units_error, shownBlock(u.text))", "getString(R.string.p5g_docker_error, shownBlock(c.text))",
        "Ui.monoText(this, shown(d.mount)", "getString(R.string.p5g_disk_a11y, shown(d.mount)", "shown(d.fs)",
        "val name = shown(p.title(null))", "Projects.a11y(this, name, dShown)", "r.lastSubject?.let { shown(it) }",
        "getString(R.string.p5g_git_branch, shown(it))", "getString(R.string.p5g_git_detached, shown(it))",
        "shown(GlanceHub.logLabel(this, src))")
    val missing = cleaned.filter { !g.contains(it) }
    eq("every site goes through Names.visible / GitLink.shownMultiline (${cleaned.size} sites)", missing, emptyList<String>())
    check("helpers: shown = Names.visible, shownBlock = GitLink.shownMultiline",
        g.contains("private fun shown(s: String): String = Names.visible(s)") && g.contains("private fun shownBlock(s: String): String = GitLink.shownMultiline(s)"))
    check("commands keep the raw values", g.contains("restartUnit") && g.contains("restartContainer"))
    // A-N2
    check("A-N2: every card's heading floor ≥ its trailing text",
        g.contains("for (card in listOf(health, memory, disks, services, containers, projects, logs)) headAtLeastTrail(card)") &&
            g.contains("card.head.minRatio = maxOf(com.lulabs.consolu.ui.kit.FitRules.MIN_RATIO, minOf(1f, card.trail.textSize / base))"))
    // the rule it relies on: FitRules.floor never goes under basePx × minRatio
    val head = 31f; val trail = 26f // ≈ 15.5 sp vs 13 sp at 2.0× (px)
    val ratio = maxOf(FitRules.MIN_RATIO, minOf(1f, trail / head))
    check("A-N2: the floor at that ratio is the trailing size", kotlin.math.abs(FitRules.floor(head, 0f, ratio) - trail) < 0.01f,
        "floor ${FitRules.floor(head, 0f, ratio)}")
    check("A-N2: the old floor was smaller than the trailing text (the bug)", FitRules.floor(head, 0f, FitRules.MIN_RATIO) < trail)
}

// ------------------------------------------------------------------------------------------------ 4 fields (SEC41-4)
private fun fieldsCases(src: File) {
    group = "fields"
    val f = read(src, "ui/kit/Fields.kt")
    for (sig in listOf("final override fun getAutofillValue(): AutofillValue? = null", "final override fun getAutofillHints(): Array<String>? = null",
        "final override fun autofill(value: AutofillValue?) {}", "final override fun isCredential(): Boolean = false"))
        check("NoAutofillEditText: $sig", f.contains(sig))
    // fix44 (deliberate pin edit, fix43 REQUEST R1 done): getAutofillType is final too — all five overrides are final
    check("getAutofillType still returns NONE, final (fix44 R1)", f.contains("final override fun getAutofillType(): Int = View.AUTOFILL_TYPE_NONE"))
    // nothing else in the tree overrides the five (kept after R1: belt and braces)
    val others = src.walkTopDown().filter { it.isFile && it.name.endsWith(".kt") && it.name != "Fields.kt" }
        .filter { Regex("""override fun (getAutofillType|getAutofillValue|getAutofillHints|autofill|isCredential)\(""").containsMatchIn(it.readText()) }
        .map { it.name }.toList()
    eq("no other class overrides an autofill method", others, emptyList<String>())
    // subclasses are fine now (4 of 5 are final; the 5th is checked by count): the only one is Fields.kt's FieldEditText,
    // and Fields.kt overrides each autofill method exactly once (in NoAutofillEditText itself)
    eq("NoAutofillEditText subclasses live only in Fields.kt", src.walkTopDown().filter { it.isFile && it.name.endsWith(".kt") }
        .filter { Regex(""":\s*NoAutofillEditText\(""").containsMatchIn(it.readText()) }.map { it.name }.toList(), listOf("Fields.kt"))
    eq("Fields.kt: one NoAutofillEditText subclass (FieldEditText)", Regex(""":\s*NoAutofillEditText\(""").findAll(f).count(), 1)
    for (m in listOf("getAutofillType", "getAutofillValue", "getAutofillHints", "autofill", "isCredential"))
        eq("Fields.kt: $m overridden once", Regex("""override fun $m\(""").findAll(f).count(), 1)
}

// ------------------------------------------------------------------------------------------------ 5 back (SEC41-5)
private fun backCases(src: File) {
    group = "back"
    val he = read(src, "ui/hosts/HostEditActivity.kt")
    val sb = fnBody(he, "private fun onSystemBack()")
    check("onSystemBack: overlay = stage.topShowing() != null", sb.contains("EditorBack.step(stage.topShowing() != null, imeVisible(), imeHideAsked, findOpen = false)") &&
        !sb.contains("stage.hasOverlay()"))
    // replay: a sheet is closing (hasOverlay() true, topShowing() null), the form is dirty, keyboard down → Back
    val closing = EditorBack.step(overlay = false, imeUp = false, imeHideAsked = false, findOpen = false)
    eq("a closing overlay no longer swallows Back (→ LEAVE, LeaveGate asks)", closing, EditorBack.Step.LEAVE)
    eq("…the old argument (hasOverlay = true) did nothing", EditorBack.step(overlay = true, imeUp = false, imeHideAsked = false, findOpen = false), EditorBack.Step.NONE)
    check("NONE still escapes the top showing overlay", sb.contains("EditorBack.Step.NONE -> stage.topShowing()?.escape()"))
}

// ------------------------------------------------------------------------------------------------ 6 cards (UX41-1)
private fun cardCases(src: File) {
    group = "cards"
    eq("failed + gone → remove like the tap", SessionCardRules.remove(failed = true, gone = true), SessionCardRules.Remove.REMOVE_GONE)
    eq("failed, host saved → close", SessionCardRules.remove(failed = true, gone = false), SessionCardRules.Remove.CLOSE)
    eq("live, gone → close", SessionCardRules.remove(failed = false, gone = true), SessionCardRules.Remove.CLOSE)
    eq("live, saved → close", SessionCardRules.remove(failed = false, gone = false), SessionCardRules.Remove.CLOSE)
    val st = read(src, "ui/sessions/SessionsTab.kt")
    eq("✕ and swipe go through removeOrClose", count(st, "{ removeOrClose(s, failed) }"), 2)
    eq("no direct close(s, confirm = false) on ✕ / swipe", count(st, "R.color.cl_muted) { close(s, confirm = false) }") +
        count(st, "R.color.cl_err_soft) { close(s, confirm = false) }"), 0)
    val roc = fnBody(st, "private fun removeOrClose(")
    check("removeOrClose re-reads the store (goneNow) and routes REMOVE_GONE → removeGone",
        roc.contains("SessionCardRules.remove(failed, goneNow(s))") && roc.contains("SessionCardRules.Remove.REMOVE_GONE -> removeGone(s)"))
    check("removeGone: the …was deleted snack", fnBody(st, "private fun removeGone(").contains("R.string.p10x_session_host_gone"))
}

// ------------------------------------------------------------------------------------------------ 7 workspace (UX41-2, N-4)
private fun workspaceCases(src: File) {
    group = "workspace"
    val ws = read(src, "ui/workspace/WorkspaceActivity.kt")
    val sy = fnBody(ws, "private fun sync()")
    check("sync(): before → infos → noteGoneHosts(before)", sy.contains("val before = infos\n        infos = sm.sessions()\n        noteGoneHosts(before)"))
    val ng = fnBody(ws, "private fun noteGoneHosts(")
    check("noteGoneHosts: vanished + may not connect + first notice → the p10x_session_host_gone snack",
        ng.contains("it.id !in still && !HostGoneGuard.mayConnect(it.host.id, saved = isSaved(it.host))") &&
            ng.contains(".filter { HostGoneGuard.firstNotice(it.id) }") && ng.contains("R.string.p10x_session_host_gone"))
    check("noteGoneHosts: mayConnect is tested before firstNotice (a held host's notice isn't used up)",
        ng.indexOf("HostGoneGuard.mayConnect") in 0 until ng.indexOf("HostGoneGuard.firstNotice"))
    check("the user's own close / reconnect use up the notice first", count(ws, "HostGoneGuard.firstNotice(s.id)") >= 2)
    val cf = read(src, "ui/connect/ConnectFlow.kt")
    check("ConnectFlow.retry's gone snack uses up the notice", cf.contains("if (goneHost(s.host)) com.lulabs.consolu.service.HostGoneGuard.firstNotice(s.id)"))
    val st = read(src, "ui/sessions/SessionsTab.kt")
    eq("SessionsTab: removeGone + close use up the notice", count(st, "com.lulabs.consolu.service.HostGoneGuard.firstNotice(s.id)"), 2)
    // N-4: an ended shell (exit) on a connected session shows its ended state
    check("N-4 stateLine: ended", ws.contains("SessionState.CONNECTED -> if (s.shellEnded) getString(R.string.cl_ws_ended) else Fmt.stateLabel(this, s)"))
    // fix44 (UX42-2 / SEC42-2, deliberate): the dot goes OFF only when no forward listens (EndedShell.dotOff)
    check("N-4 dot: off when ended", ws.contains("SessionState.CONNECTED -> if (EndedShell.dotOff(endedLook(s, endedForwards(s)))) Controls.Dot.OFF else Controls.Dot.OK"))
    check("N-4 bar: an ended shell takes the stateLine path", ws.contains("if (s.state == SessionState.CONNECTED && !s.shellEnded) {"))
    check("N-4 Sessions card: ended", st.contains("SessionState.CONNECTED -> if (s.shellEnded) act.getString(R.string.cl_ws_ended) else {"))
}

// ------------------------------------------------------------------------------------------------ 8 strings (UX41-3)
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

private fun stringCases(src: File, res: File) {
    group = "strings"
    val enF = File(res, "values/p10x_strings.xml"); val zhF = File(res, "values-zh-rTW/p10x_strings.xml")
    val en = strings(enF); val zh = strings(zhF)
    eq("p10x keys EN = zh", en.keys, zh.keys)
    eq("EN p10x_host_gone_connect", en["p10x_host_gone_connect"]?.replace("\\'", "'"), "%s was deleted, so it can't connect")
    eq("zh p10x_host_gone_connect (no 。, as p10x_session_host_gone)", zh["p10x_host_gone_connect"], "%s 已刪除，無法連線")
    check("zh host_gone style: neither ends in 。", zh["p10x_session_host_gone"]?.endsWith("。") == false && zh["p10x_host_gone_connect"]?.endsWith("。") == false)
    val pe = plural(enF, "p10x_host_deleted_live")
    eq("EN plural one", pe["one"], "Deleted %1\$s. Its open session will close unless you undo.")
    eq("EN plural other", pe["other"], "Deleted %1\$s. Its %2\$d open sessions will close unless you undo.")
    check("no \"closes unless\" left", !enF.readText().contains("closes unless"))
    val cf = read(src, "ui/connect/ConnectFlow.kt")
    check("ConnectFlow.connect → hostGoneConnectSnack (p10x_host_gone_connect)", cf.contains("if (goneHost(host)) { hostGoneConnectSnack(host); return }") &&
        cf.contains("act.getString(R.string.p10x_host_gone_connect, host.displayName)"))
    check("ConnectFlow.retry keeps the removed-session wording", cf.contains("hostGoneSnack(") && cf.contains("R.string.p10x_session_host_gone"))
    val ea = read(src, "ui/edit/EditorActivity.kt")
    check("editor Reconnect refusal → p10x_host_gone_connect", ea.contains("stage.snack(getString(R.string.p10x_host_gone_connect, host.displayName)); return"))
    val who = Regex("(?i)\\b(example-" + "owner|example-" + "assistant)\\b")
    check("no personal / agent name in the p10x strings", !who.containsMatchIn(enF.readText()) && !who.containsMatchIn(zhF.readText()))
}

// ------------------------------------------------------------------------------------------------ 9 bar (UX41-4 = N-1)
private fun barCases(src: File) {
    group = "bar"
    val zh = "儲存並連線"
    check("「儲存並連 / 線」 is a mid-word break (BarRow stacks)", !FitRules.wordBreaksOnly(zh, intArrayOf(4, 5)))
    check("「儲存並連線」 on one line is whole", FitRules.wordBreaksOnly(zh, intArrayOf(5)))
    check("EN 「Save & / connect」 breaks between words (stays side by side)", FitRules.wordBreaksOnly("Save & connect", intArrayOf(7, 14)))
    check("EN 「Save & conn / ect」 is mid-word", !FitRules.wordBreaksOnly("Save & connect", intArrayOf(11, 14)))
    check("an ellipsized / cut label (last line short) is not whole", !FitRules.wordBreaksOnly(zh, intArrayOf(4)))
    val he = read(src, "ui/hosts/HostEditActivity.kt")
    val bb = fnBody(he, "private fun bottomBar(): View")
    check("huge text: BarRow with Save at its own width, Save & connect the rest", bb.contains("if (Ui.hugeText(c)) {") &&
        bb.contains("BarRow(c, bottomSave, bottomConnect)") && bb.contains("row.addView(bottomSave, lp(WRAP, WRAP).m(c, 0, 0, 8, 0))") &&
        bb.contains("row.addView(bottomConnect, lp(0, WRAP, 1f))"))
    check("other sizes: the 1 : 1.6 split unchanged", bb.contains("actions.addView(bottomSave, lp(0, WRAP, 1f).m(c, 0, 0, 8, 0))") &&
        bb.contains("actions.addView(bottomConnect, lp(0, WRAP, 1.6f))"))
    val br = fnBody(he, "private class BarRow(")
    check("BarRow decides once per width (no layout loop)", br.contains("w != decidedFor") && br.contains("decidedFor = w"))
    check("BarRow: stacks only on a mid-word break", br.contains("FitRules.wordBreaksOnly(go.text, IntArray(l.lineCount) { l.getLineEnd(it) })") &&
        br.contains("if (whole) return") && br.contains("arrange(true)"))
    check("BarRow: stacked = both full width", br.contains("width = if (stack) MATCH else WRAP") && br.contains("width = if (stack) MATCH else 0"))
}

// ------------------------------------------------------------------------------------------------ 10 files (N-2)
private fun filesCases(src: File) {
    group = "files"
    val fa = read(src, "ui/files/FilesActivity.kt")
    check("selection bar: baseline alignment off (one measure per cell)", fa.contains("bottomBar.isBaselineAligned = false"))
    check("every cell still shares the bar's FitGroup (More included)", fa.contains("bottomBar.fitGroup"))
}

// ------------------------------------------------------------------------------------------------ 11 restore (N-3)
private fun restoreCases(src: File) {
    group = "restore"
    val p = (1..8).map { "/srv/f$it.conf" }
    // the vc40c trace: 8 kept tabs (f8 most recent … f1 least), the editor is relaunched for a 9th file → 7 fit beside it
    val recent = p.reversed()
    eq("9th file: the least recently used kept tab stays closed (f1), not the newest (f8)",
        TabRules.keepForRestore(p, 7, recent, "/srv/f8.conf").map { p[it] }, p.drop(1))
    eq("the active (most recent) one always comes back", TabRules.keepForRestore(p, 1, recent.drop(1) + recent.take(1), "/srv/f8.conf").map { p[it] },
        listOf("/srv/f8.conf"))
    eq("recency, not strip order: f3 was used last but f1 next", TabRules.keepForRestore(p, 2, listOf("/srv/f3.conf", "/srv/f1.conf") + p, "/srv/f3.conf").map { p[it] },
        listOf("/srv/f1.conf", "/srv/f3.conf"))
    eq("room for all → all, strip order", TabRules.keepForRestore(p.take(3), 7, emptyList(), null), listOf(0, 1, 2))
    eq("no room → none", TabRules.keepForRestore(p, 0, recent, null), emptyList<Int>())
    eq("no recency list (a vc41 set): active first, then the later in the strip",
        TabRules.keepForRestore(p, 3, emptyList(), "/srv/f2.conf").map { p[it] }, listOf("/srv/f2.conf", "/srv/f7.conf", "/srv/f8.conf"))
    eq("a trailing / matches", TabRules.keepForRestore(p.take(3), 1, listOf("/srv/f2.conf/"), null), listOf(1))
    fun info(id: Int, path: String, used: Long) = TabRules.Info(id, "h", path, false, 0L, used)
    eq("recentFirst: lastUsed desc, ties → later opened first",
        TabRules.recentFirst(listOf(info(1, "/a", 5), info(2, "/b", 9), info(3, "/c", 5))), listOf("/b", "/c", "/a"))
    val ea = read(src, "ui/edit/EditorActivity.kt")
    val rs = fnBody(ea, "private fun restoreTabSet(")
    check("restoreTabSet reads recency before take", rs.indexOf("TabSetStore.recentFor(this, hostId)") in 0 until rs.indexOf("TabSetStore.take("))
    check("restoreTabSet: fix40 take line kept", rs.contains("val set = TabSetStore.take(this, hostId, launched.st.sessionId)"))
    check("restoreTabSet: room = MAX_TABS − open tabs (the opened file keeps its tab)", rs.contains("val room = TabRules.MAX_TABS - tabs.size") &&
        rs.contains("TabRules.keepForRestore(wanted.map { it.first.path }, room, recent, set.firstOrNull { it.active }?.path)"))
    check("restoreTabSet: the ones left out are named in the room snack", rs.contains("roomSnack(dropped)") &&
        fnBody(ea, "private fun roomSnack(").contains("R.string.p5e_tab_closed_lru") && fnBody(ea, "private fun roomSnack(").contains("LRU_SNACK_MS") &&
        fnBody(ea, "private fun roomSnack(").contains("announceForAccessibility(msg)"))
    check("restoreTabSet never closes an open tab", !rs.contains("closeTabNow") && !rs.contains("closeForRoom"))
    check("closeForRoom shares roomSnack", fnBody(ea, "private fun closeForRoom(").contains("roomSnack(names)"))
    val tss = read(src, "ui/edit/TabSetStore.kt")
    check("TabSetStore: recency kept beside the set and forgotten with it", tss.contains("private const val RECENT = \"recent.v1.\"") &&
        fnBody(tss, "fun forget(").contains("RECENT + hostId"))
    check("TabSetStore: fix40's PREFIX key unchanged", tss.contains("private const val PREFIX = \"set.v1.\""))
    var twoArg = 0
    src.walkTopDown().filter { it.isFile && it.name.endsWith(".kt") }.forEach { f ->
        twoArg += Regex("""TabSetStore\.(?:take|peek)\(\s*[\w.]+\s*,\s*[\w.]+\s*\)""").findAll(f.readText()).count()
    }
    eq("no 2-arg take/peek (fix40 gate)", twoArg, 0)
}

fun main() {
    val src = File(System.getProperty("fix43.src") ?: "app/src/main/java")
    val res = File(System.getProperty("fix43.res") ?: "app/src/main/res")
    val test = File(System.getProperty("fix43.test") ?: "test/jvm")
    guardCases(src)
    tabsetCases(src)
    glanceCases(src)
    fieldsCases(src)
    backCases(src)
    cardCases(src)
    workspaceCases(src)
    stringCases(src, res)
    barCases(src)
    filesCases(src)
    restoreCases(src)
    group = "fixtures"
    val nm = Regex("(?i)example-" + "owner")
    val left = File(test, "fix43").walkTopDown().filter { it.isFile }.flatMap { f ->
        f.readLines().mapIndexedNotNull { i, l -> if (nm.containsMatchIn(l)) "${f.name}:${i + 1}" else null } }.toList()
    eq("no personal fixture name in test/jvm/fix43", left, emptyList<String>())
    for ((g, n) in groups) println("  $g: ${n[0]} pass, ${n[1]} fail")
    for (f in failures) println("FAIL $f")
    println("Fix43Test: $pass passed, $fail failed")
    if (fail > 0) System.exit(1)
}

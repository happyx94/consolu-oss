// Lu Labs — Consolu 1.0, round-6 lane fix44 (coordinator C22): JVM tests for the vc42 review fixes (→ 1.0.0 vc43).
// Pure JVM (no android.*; tools/fix44_test.sh gates that), compiled with:
//   - the REAL `object HostGoneGuard` block, extracted by tools/fix44_test.sh from service/SessionRegistry.kt (SEC42-1, SEC42-4),
//   - ui/sessions/SessionCardRules.kt (SessionCardRules: UX42-1 + UX42-3; EndedShell: UX42-2 + SEC42-2 + R4),
//   - ui/edit/drafts/EditorChecks.kt (SEC42-3 endpointMoved).
// Reads the tree by path:  -Dfix44.src=app/src/main/java   -Dfix44.res=app/src/main/res   -Dfix44.test=test/jvm
//                          -Dfix44.tools=tools
// Groups: 1 ended (UX42-2 / SEC42-2 / R4) · 2 gone (UX42-3) · 3 oldsettings (UX42-1) · 4 segmented (UX42-4)
//         5 saveback (SEC42-1) · 6 moved (SEC42-3) · 7 delete (SEC42-4) · 8 privacy (SEC42-5) · 9 autofill (R1)
//         10 strings · 11 fixtures
package com.lulabs.consolu.fix44

import com.lulabs.consolu.service.HostGoneGuard
import com.lulabs.consolu.ui.edit.drafts.EditorChecks
import com.lulabs.consolu.ui.sessions.EndedShell
import com.lulabs.consolu.ui.sessions.EndedShell.Look as L
import com.lulabs.consolu.ui.sessions.EndedShell.Title as T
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

/** The text of the function whose header line contains [header] (its braces, balanced). */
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

/** [a] occurs in [hay] before [b] (both present). */
private fun before(hay: String, a: String, b: String): Boolean { val i = hay.indexOf(a); val j = hay.indexOf(b); return i >= 0 && j >= 0 && i < j }

// ------------------------------------------------------------------------------------------------ 1 ended (UX42-2 / SEC42-2 / R4)
private fun endedCases(src: File) {
    group = "ended"
    eq("shell running → NOT_ENDED", EndedShell.look(connected = true, shellEnded = false, forwardsListening = 0), L.NOT_ENDED)
    eq("shell running + forwards → NOT_ENDED", EndedShell.look(true, false, 2), L.NOT_ENDED)
    eq("not CONNECTED (a stale shellEnded flag) → NOT_ENDED", EndedShell.look(false, true, 0), L.NOT_ENDED)
    eq("not CONNECTED + forwards → NOT_ENDED", EndedShell.look(false, true, 3), L.NOT_ENDED)
    eq("ended, no listener → ENDED", EndedShell.look(true, true, 0), L.ENDED)
    eq("ended, 1 listener → FORWARDING", EndedShell.look(true, true, 1), L.FORWARDING)
    eq("ended, 4 listeners → FORWARDING", EndedShell.look(true, true, 4), L.FORWARDING)
    eq("a negative count is no listener", EndedShell.look(true, true, -1), L.ENDED)
    check("dot OFF only for ENDED", EndedShell.dotOff(L.ENDED) && !EndedShell.dotOff(L.FORWARDING) && !EndedShell.dotOff(L.NOT_ENDED))
    check("muted for ENDED + FORWARDING, never NOT_ENDED", EndedShell.muted(L.ENDED) && EndedShell.muted(L.FORWARDING) && !EndedShell.muted(L.NOT_ENDED))
    check("forwards shown while listening (running or FORWARDING)", EndedShell.showForwards(L.NOT_ENDED, 2) && EndedShell.showForwards(L.FORWARDING, 1))
    check("forwards never shown without a listener", !EndedShell.showForwards(L.NOT_ENDED, 0) && !EndedShell.showForwards(L.ENDED, 0))
    check("never 'nothing open' while a listener is: FORWARDING keeps a lit dot + the mark",
        L.values().all { l: L -> !(EndedShell.dotOff(l) && l == L.FORWARDING) } && EndedShell.showForwards(L.FORWARDING, 1))
    eq("title: none live", EndedShell.title(0, 0), T.NONE)
    eq("title: none live (ended count ignored)", EndedShell.title(0, 2), T.NONE)
    eq("title: 1 running", EndedShell.title(1, 0), T.SESSIONS)
    eq("title: 3 running", EndedShell.title(3, 0), T.SESSIONS)
    eq("title: 1 of 1 ended", EndedShell.title(1, 1), T.CONNECTIONS_ENDED)
    eq("title: 2 of 2 ended", EndedShell.title(2, 2), T.CONNECTIONS_ENDED)
    eq("title: 1 of 3 ended", EndedShell.title(3, 1), T.SESSIONS_SOME_ENDED)
    eq("title: 2 of 3 ended", EndedShell.title(3, 2), T.SESSIONS_SOME_ENDED)

    val rules = read(src, "ui/sessions/SessionCardRules.kt")
    check("EndedShell: pure (no android.* reference)", !Regex("""android\.[a-z]+\.[A-Za-z]""").containsMatchIn(rules))
    val fmt = read(src, "ui/common/Fmt.kt")
    check("Fmt.stateLabel: an ended shell → cl_ws_ended (Hosts strip, key detail)",
        fmt.contains("SessionState.CONNECTED -> if (s.shellEnded) R.string.cl_ws_ended else R.string.cl_state_connected"))
    check("Fmt.stateLabel: the dead tmux twin is gone", !fmt.contains("if (s.tmux) R.string.cl_state_connected else R.string.cl_state_connected"))

    val ws = read(src, "ui/workspace/WorkspaceActivity.kt")
    check("Workspace: helpers via EndedShell", ws.contains("EndedShell.look(s.state == SessionState.CONNECTED, s.shellEnded, listening)") &&
        ws.contains("if (s.state == SessionState.CONNECTED && s.shellEnded) ForwardCounts.listening(sm, s.id) else 0"))
    check("Workspace dot: OFF via EndedShell.dotOff", fnBody(ws, "private fun dotState(").contains("if (EndedShell.dotOff(endedLook(s, endedForwards(s)))) Controls.Dot.OFF else Controls.Dot.OK"))
    val bar = fnBody(ws, "private fun renderBar()")
    check("Workspace bar: the ended path keeps ⇄ n when FORWARDING",
        bar.contains("add(stateLine(s))") && bar.contains("if (endedLook(s, fwdN) == EndedShell.Look.FORWARDING) add(forwardsMark(fwdN), Fmt.plural(this@WorkspaceActivity, R.plurals.p4p_fwd_on_a11y, fwdN, fwdN))"))
    check("Workspace bar: snippet chips still pushed after the state line", bar.contains(
        "R.plurals.p4p_fwd_on_a11y, fwdN, fwdN))\n        }\n        pushSnippetChips()"))
    val chip = fnBody(ws, "private fun chip(s: SessionInfo)")
    check("Workspace chip: TalkBack says the listening forwards of an ended shell",
        chip.contains("endedForwards(s).takeIf { endedLook(s, it) == EndedShell.Look.FORWARDING }") && chip.contains("R.plurals.p4p_fwd_on_a11y"))
    check("Workspace: a forward change re-renders the chips while a shell has ended",
        ws.contains("renderBar(); if (infos.any { it.state == SessionState.CONNECTED && it.shellEnded }) renderChips()"))

    val st = read(src, "ui/sessions/SessionsTab.kt")
    val row = fnBody(st, "private fun row(s: SessionInfo)")
    check("Sessions card: look from EndedShell", row.contains("val look = EndedShell.look(s.state == SessionState.CONNECTED, s.shellEnded, fwdOn)"))
    check("Sessions card: tile muted / accent", row.contains("look == EndedShell.Look.ENDED -> R.color.cl_muted to R.color.cl_surface2") &&
        row.contains("look == EndedShell.Look.FORWARDING -> R.color.cl_tile_accent to R.color.cl_tile_term"))
    check("Sessions card: the ENDED/FORWARDING tiles come before CONNECTED's ok tile",
        before(row, "look == EndedShell.Look.FORWARDING ->", "s.state == SessionState.CONNECTED -> R.color.cl_tile_ok"))
    check("Sessions card: dot OFF via dotOff", row.contains("set(if (EndedShell.dotOff(look)) Controls.Dot.OFF else"))
    check("Sessions card: caption muted", row.contains("EndedShell.muted(look) -> R.color.cl_muted"))
    check("Sessions card: forwards badge via showForwards", row.contains("if (EndedShell.showForwards(look, fwdOn))"))
    check("Sessions card: TalkBack keeps the forwards count", row.contains("if (fwdOn > 0) Fmt.plural(act, R.plurals.p4p_fwd_on_a11y, fwdOn, fwdOn)"))
    check("Sessions tab: listens to forward changes (added + removed)",
        st.contains("forwards.addListener(fwdWatch)") && st.contains("forwards.removeListener(fwdWatch)"))

    val ht = read(src, "ui/hosts/HostsTab.kt")
    check("Hosts: forward listener added + removed", ht.contains("forwards.addListener(fwdWatch)") && ht.contains("forwards.removeListener(fwdWatch)"))
    check("Hosts: fwdWatch declared before the init that registers it", before(ht, "private val fwdWatch", "forwards.addListener(fwdWatch)"))
    val hr = fnBody(ht, "private fun hostRow(")
    check("Hosts row: dot OFF via dotOff", hr.contains("if (com.lulabs.consolu.ui.sessions.EndedShell.dotOff(look)) Controls.Dot.OFF"))
    check("Hosts row: 「Session ended」 in muted, not ok green",
        hr.contains("if (endedShell) R.string.cl_ws_ended else R.string.cl_state_connected") && hr.contains("if (live?.isLive == true && !endedShell) R.color.cl_ok else R.color.cl_muted"))
    check("Hosts row: the ended line goes under the address (any size)", hr.contains("if (Ui.hugeText(act) || endedShell) texts.addView(agoV, 2"))
    check("Hosts row: ⇄ n kept when FORWARDING", hr.contains("append(forwardsMark(fwdN))"))
    check("Hosts row: TalkBack says ended (+ forwards), never 'connected now'",
        hr.contains("a11y.add(act.getString(R.string.cl_ws_ended))") && hr.contains("R.plurals.p4p_fwd_on_a11y, fwdN, fwdN"))
    val strip = fnBody(ht, "private fun renderOpenNow(")
    check("OPEN NOW strip: lit only when not muted", strip.contains("val lit = ok && !com.lulabs.consolu.ui.sessions.EndedShell.muted(look)") &&
        // fix46 (review-ux-vc43 UX43-5): the tile is a `when` now — ENDED muted on surface2, lit ok, else accent (pinned in Fix46Test)
        strip.contains("lit -> R.color.cl_tile_ok to R.color.cl_tile_term") && strip.contains("else -> R.color.cl_tile_accent to R.color.cl_tile_term") &&
        strip.contains("if (lit) R.color.cl_ok else R.color.cl_muted"))
    check("OPEN NOW strip: ⇄ n + spoken count when FORWARDING", strip.contains("append(forwardsMark(fwdN))") &&
        strip.contains("Fmt.plural(act, R.plurals.p4p_fwd_on_a11y, fwdN, fwdN)"))
    check("OPEN NOW strip: the caption is sessionLine (Fmt.stateLabel → ended)", strip.contains("else sessionLine(s)"))

    val svc = read(src, "service/SessionService.kt")
    val build = fnBody(svc, "private fun build(all: List<SessionInfo>)")
    check("notification: ended = CONNECTED && shellEnded", build.contains("sessions.count { it.state == SessionState.CONNECTED && it.shellEnded }"))
    check("notification: title via EndedShell.title", build.contains("EndedShell.title(n, ended)"))
    check("notification: all ended → p10x_notif_title_ended(n)", build.contains("Fmt.plural(tx, R.plurals.p10x_notif_title_ended, n, n)"))
    check("notification: some ended → core title + cl_sep + p10x_notif_title_some_ended",
        // Since fix67 the notification text comes from the app-language context `tx`; since 1.2.14 fix70 every quantity
        // string goes through Fmt.plural (rev-vc60 NIT-5: only the current form is pinned; the guards against a revert to
        // bare getString / getQuantityString are Fix67Test "bare … left" and Fix70Test's audit).
        build.contains("sessionsTitle + tx.getString(R.string.cl_sep) + Fmt.plural(tx, R.plurals.p10x_notif_title_some_ended, ended, ended)"))
    check("notification: none live still says term_notif_none (RC3-01)", build.contains("Title.NONE -> tx.getString(R.string.term_notif_none)"))
    check("notification: app lock still hides names (countsOnly kept)", build.contains("if (countsOnly) {") && build.contains("big = text"))
    val sl = fnBody(svc, "private fun stateLabel(s: SessionInfo)")
    check("notification row: ended → ○/● + shell ended", sl.contains("if (!s.shellEnded) \"●\"") &&
        sl.contains("EndedShell.dotOff(look)) \"○\" else \"●\"") && sl.contains("R.string.p10x_notif_row_shell_ended"))
    check("notification row: listeners counted LISTENING, guarded", sl.contains("it.state == com.lulabs.consolu.core.fwd.ForwardState.LISTENING") &&
        sl.contains("catch (e: RuntimeException) { 0 }"))
}

// ------------------------------------------------------------------------------------------------ 2 gone (UX42-3)
private fun goneCases(src: File) {
    group = "gone"
    var s = SessionCardRules.goneStep(emptyList(), listOf("s1"), resumed = true)
    eq("resumed: shown now", s.show, listOf("s1")); eq("resumed: queue empty", s.queue, emptyList<String>())
    s = SessionCardRules.goneStep(emptyList(), listOf("s1"), resumed = false)
    eq("hidden: queued", s.queue, listOf("s1")); eq("hidden: nothing shown", s.show, emptyList<String>())
    s = SessionCardRules.goneStep(listOf("s1"), listOf("s2"), resumed = false)
    eq("hidden: the queue grows in order", s.queue, listOf("s1", "s2"))
    s = SessionCardRules.goneStep(listOf("s1", "s2"), emptyList(), resumed = true)
    eq("onResume flush: queue shown in order", s.show, listOf("s1", "s2")); eq("onResume flush: queue empty", s.queue, emptyList<String>())
    s = SessionCardRules.goneStep(listOf("s1"), listOf("s1", "s3"), resumed = true)
    eq("no duplicates, order kept", s.show, listOf("s1", "s3"))
    s = SessionCardRules.goneStep(emptyList(), emptyList(), resumed = true)
    check("nothing → nothing", s.show.isEmpty() && s.queue.isEmpty())
    eq("snack: 0", SessionCardRules.goneSnack(0), SessionCardRules.GoneSnack.NONE)
    eq("snack: 1 names it", SessionCardRules.goneSnack(1), SessionCardRules.GoneSnack.ONE)
    eq("snack: 2+ = first + count", SessionCardRules.goneSnack(2), SessionCardRules.GoneSnack.MORE)
    eq("snack: 5", SessionCardRules.goneSnack(5), SessionCardRules.GoneSnack.MORE)
    // once per session: the caller filters the shown ids by HostGoneGuard.firstNotice
    HostGoneGuard.clearForTest()
    val shown1 = SessionCardRules.goneStep(listOf("g1"), listOf("g2"), true).show.filter { HostGoneGuard.firstNotice(it) }
    val shown2 = SessionCardRules.goneStep(emptyList(), listOf("g1", "g2"), true).show.filter { HostGoneGuard.firstNotice(it) }
    eq("first flush notices both", shown1, listOf("g1", "g2")); eq("…and never again", shown2, emptyList<String>())
    HostGoneGuard.clearForTest()

    val ws = read(src, "ui/workspace/WorkspaceActivity.kt")
    val ng = fnBody(ws, "private fun noteGoneHosts(")
    check("noteGoneHosts: via goneStep(queue, vanished, resumed)", ng.contains("SessionCardRules.goneStep(goneQueue, vanished.map { it.id }, resumed)"))
    check("noteGoneHosts: the queue is replaced by the step's", ng.contains("goneQueue.clear(); goneQueue.addAll(step.queue)"))
    check("noteGoneHosts: an empty before still flushes a queue", ng.contains("if (before.isEmpty() && goneQueue.isEmpty()) return"))
    check("noteGoneHosts: names kept for later (the session left infos)", ng.contains("goneNames[s.id] = s.host.displayName"))
    check("noteGoneHosts: fix43 shapes kept (mayConnect, then firstNotice)",
        ng.contains("it.id !in still && !HostGoneGuard.mayConnect(it.host.id, saved = isSaved(it.host))") &&
            ng.contains(".filter { HostGoneGuard.firstNotice(it.id) }") && before(ng, "HostGoneGuard.mayConnect", "HostGoneGuard.firstNotice"))
    check("noteGoneHosts: firstNotice only on the shown list (after goneStep)", before(ng, "SessionCardRules.goneStep(", "HostGoneGuard.firstNotice"))
    check("noteGoneHosts: 1 → p10x_session_host_gone, 2+ → p10x_sessions_host_gone_more(first, n-1)",
        ng.contains("getString(R.string.p10x_session_host_gone, first.name)") &&
            ng.contains("R.plurals.p10x_sessions_host_gone_more,\n                gone.size - 1, first.name, gone.size - 1)"))
    val res = fnBody(ws, "override fun onResume()")
    check("onResume: resumed = true before sync() (the flush)", before(res, "resumed = true", "sync()"))
    val pause = fnBody(ws, "override fun onPause()")
    check("onPause: resumed = false (later notices queue)", pause.contains("resumed = false"))
}

// ------------------------------------------------------------------------------------------------ 3 oldsettings (UX42-1)
private fun oldSettingsCases(src: File) {
    group = "oldsettings"
    data class R(val k: String)
    val a = SessionCardRules.ConnFields("box.example", 22, "ops", R("direct"), R("key:k1"))
    check("same fields → unchanged", !SessionCardRules.connectionChanged(a, a.copy()))
    check("address", SessionCardRules.connectionChanged(a, a.copy(hostname = "box2.example")))
    check("port", SessionCardRules.connectionChanged(a, a.copy(port = 2222)))
    check("user", SessionCardRules.connectionChanged(a, a.copy(username = "deploy")))
    check("route (Access / jump hops)", SessionCardRules.connectionChanged(a, a.copy(route = R("jump:h2"))))
    check("sign-in", SessionCardRules.connectionChanged(a, a.copy(auth = R("password:p1"))))
    check("hostname case is a change (the app connects to what's typed)", SessionCardRules.connectionChanged(a, a.copy(hostname = "Box.example")))
    check("hint: changed + CONNECTED", SessionCardRules.oldSettingsHint(changed = true, connected = true, connecting = false))
    check("hint: changed + CONNECTING", SessionCardRules.oldSettingsHint(true, false, true))
    check("no hint: changed + RECONNECTING (re-reads the host)", !SessionCardRules.oldSettingsHint(true, false, false))
    check("no hint: nothing changed (name / colour / notes only)", !SessionCardRules.oldSettingsHint(false, true, false) &&
        !SessionCardRules.oldSettingsHint(false, false, true))

    val he = read(src, "ui/hosts/HostEditActivity.kt")
    check("editor: ConnFields = hostname, port, username, route, auth (no name / colour / notes)",
        he.contains("private fun connFields(h: Host) = SessionCardRules.ConnFields(h.hostname, h.port, h.username, h.route, h.auth)"))
    check("editor: live sessions read BEFORE the open", before(he, "val liveBefore = Backend.sessions(this).sessions().filter { it.host.id == saved.id && it.isLive }",
        "flow.connectAndOpen(saved) { s ->"))
    check("editor: changed = original vs saved", he.contains("val changed = orig != null && SessionCardRules.connectionChanged(connFields(orig), connFields(saved))"))
    // 1.2 int12 (misc12 O-1, deliberate edit): the call site now uses oldSettingsHintFor (= this rule + the auto-reconnect case)
    check("editor: the hint only for a session that was already live", he.contains("s.id in liveBefore && SessionCardRules.oldSettingsHint(changed,") ||
        he.contains("s.id in liveBefore && SessionCardRules.oldSettingsHintFor(changed,"))
    check("editor: the failed-card replace still runs first", before(he, "intent.getStringExtra(EXTRA_REPLACE)?.let { old ->", "val liveBefore ="))
    val cf = read(src, "ui/connect/ConnectFlow.kt")
    val cao = fnBody(cf, "fun connectAndOpen(")
    check("ConnectFlow: connectAndOpen(host, oldSettings)", cf.contains("fun connectAndOpen(host: Host, oldSettings: ((SessionInfo) -> Boolean)? = null)"))
    check("ConnectFlow: the extra names the returned session", cao.contains("if (oldSettings?.invoke(s) == true) i.putExtra(WorkspaceActivity.EXTRA_OLD_SETTINGS, s.id)"))
    // 1.1 C30: fix48b moved the flags into frontIntent() (shared with connect(bringToFront)); follow the helper.
    check("ConnectFlow: REORDER_TO_FRONT kept", cao.contains("FLAG_ACTIVITY_REORDER_TO_FRONT") ||
        (cao.contains("frontIntent(s.id)") && fnBody(cf, "private fun frontIntent(").let {
            it.contains("FLAG_ACTIVITY_REORDER_TO_FRONT") && it.contains("removeFlags(android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP)") }))
    val ws = read(src, "ui/workspace/WorkspaceActivity.kt")
    check("Workspace: EXTRA_OLD_SETTINGS const", ws.contains("const val EXTRA_OLD_SETTINGS = \"com.lulabs.consolu.extra.OLD_SETTINGS\""))
    check("Workspace: taken once in onCreate (not on recreate)", ws.contains("if (savedInstanceState == null) { takeCdExtra(intent); takeTypeExtra(intent); takeOldSettingsExtra(intent) }"))
    check("Workspace: taken in onNewIntent", fnBody(ws, "override fun onNewIntent(").contains("takeOldSettingsExtra(intent)"))
    val take = fnBody(ws, "private fun takeOldSettingsExtra(")
    check("Workspace: the extra is consumed", take.contains("i.removeExtra(EXTRA_OLD_SETTINGS)"))
    check("Workspace: shown on resume after sync()", before(fnBody(ws, "override fun onResume()"), "sync()", "showOldSettingsNote()"))
    val note = fnBody(ws, "private fun showOldSettingsNote()")
    check("note: once (cleared), only while resumed", note.contains("if (!resumed || !built || isDestroyed) return") && note.contains("pendingOldSettings = null"))
    check("note: nothing if the session ended meanwhile", note.contains("if (infos.none { it.id == sid && it.isLive }) return"))
    check("note: p10x_ws_old_settings + Reconnect → reconnect(s)",
        note.contains("stage.snack(getString(R.string.p10x_ws_old_settings), getString(R.string.cl_ws_reconnect), onAction = {") &&
            note.contains("infos.firstOrNull { it.id == sid && it.isLive }?.let { reconnect(it) }"))
    val rc = fnBody(ws, "private fun reconnect(s: SessionInfo)")
    check("reconnect(s) = close + connect (each attempt re-reads the saved host)", rc.contains("sm.close(s.id); flow.connect(s.host)"))
    val reg = read(src, "service/SessionRegistry.kt")
    check("runAttemptInner: the attempt uses the stored host", reg.contains("val host = stored ?: live.info.host"))
}

// ------------------------------------------------------------------------------------------------ 4 segmented (UX42-4)
private fun segmentedCases(src: File) {
    group = "segmented"
    val c = read(src, "ui/kit/Controls.kt")
    val i = c.indexOf("class Segmented")
    check("Segmented class found", i >= 0)
    val init = fnBody(c.substring(i), "init {")
    check("Segmented.init: isBaselineAligned = false", init.contains("isBaselineAligned = false"))
    check("fix41 shapes kept: fitted labels + stack()", c.contains("Fit.label(ctx, s.label, Type.Style(13.5f, 600), R.color.cl_text") && c.contains("private fun stack()"))
}

// ------------------------------------------------------------------------------------------------ 5 saveback (SEC42-1)
private fun saveBackCases(src: File) {
    group = "saveback"
    HostGoneGuard.clearForTest()
    check("saved → may save back", HostGoneGuard.maySaveBack("h1", saved = true))
    check("gone, never held → never", !HostGoneGuard.maySaveBack("h1", saved = false))
    HostGoneGuard.hold("h1")
    check("gone, Undo pending (held) → never (no re-add without Undo)", !HostGoneGuard.maySaveBack("h1", saved = false))
    HostGoneGuard.release("h1")
    check("gone, Undo over → never (the SEC42-1 case)", !HostGoneGuard.maySaveBack("h1", saved = false))
    check("back in the store (Undo used) → may", HostGoneGuard.maySaveBack("h1", saved = true))
    val q = "quick-ops@box.example:22"
    check("an unmarked quick id not in the store → never", !HostGoneGuard.maySaveBack(q, saved = false))
    HostGoneGuard.markQuick(q)
    check("a quick connect's own host → may (Remember saves it)", HostGoneGuard.maySaveBack(q, saved = false))
    HostGoneGuard.clearForTest()

    val reg = read(src, "service/SessionRegistry.kt")
    val pf = fnBody(reg, "fun passwordFor(")
    check("passwordFor found", pf.isNotEmpty())
    val f43 = "if (HostGoneGuard.isHeld(host.id) && hosts.get(host.id) == null) return answer"
    val f44 = "if (!HostGoneGuard.maySaveBack(host.id, saved = hosts.get(host.id) != null)) return answer"
    check("fix43's skip kept, then fix44's, then the vault write", before(pf, "if (p.save) {", f43) && before(pf, f43, f44) &&
        before(pf, f44, "vault.putChars(VaultKind.PASSWORD, answer"))
    check("hop branch: the stored entry only, never `?: host`", pf.contains("val stored = hosts.get(host.id)") &&
        pf.contains("hosts.save(stored.copy(auth = HostAuth.Password(ref)))") && !pf.contains("(hosts.get(host.id) ?: host)"))
    check("hop branch: gone meanwhile → the new vault entry is dropped", pf.contains("if (stored == null) { vault.delete(ref); return answer }"))
    // fix46 (review-sec-vc43 SEC43-1) adds one more skip-but-use exit (the stored entry was re-pointed while the sheet was
    // open: PasswordSaveBack.moved) — 4 → 5; pinned in test/jvm/fix46/Fix46Test.kt.
    eq("the answer is still used for the attempt (fix43 skip, fix44 skip, fix46 moved skip, hop gone, end)", count(pf, "return answer"), 5)
}

// ------------------------------------------------------------------------------------------------ 6 moved (SEC42-3)
private fun movedCases(src: File) {
    group = "moved"
    val a = "ops@box.example:22 direct"; val b = "ops@other.example:22 direct"
    check("same endpoint → not moved", !EditorChecks.endpointMoved(a, a))
    check("different → moved", EditorChecks.endpointMoved(a, b))
    check("origin unknown → not moved", !EditorChecks.endpointMoved(null, b))
    check("no live session → not moved", !EditorChecks.endpointMoved(a, null))
    check("both unknown → not moved", !EditorChecks.endpointMoved(null, null))

    val ea = read(src, "ui/edit/EditorActivity.kt")
    check("movedFromOrigin: only a tab with text; originEp vs liveEndpoint",
        ea.contains("private fun movedFromOrigin(): Boolean = session.isOpened &&\n        EditorChecks.endpointMoved(ui.originEp, TabSetStore.liveEndpoint(this, session.hostId, session.sessionId))"))
    val tc = fnBody(ea, "private fun onTabConn(c: FilesHub.Conn)")
    check("onTabConn: checked on OPEN, before startOpen / the root channel",
        before(tc, "if (hubOpen && movedFromOrigin()) {", "startOpen()") && before(tc, "if (hubOpen && movedFromOrigin()) {", "FilesHub.openRoot(c)"))
    check("onTabConn: said once per tab (movedNoted), then return", tc.contains("if (!ui.movedNoted) { ui.movedNoted = true; stage.snack(getString(R.string.ed_reconnect_moved)) }") &&
        tc.contains("render(); return"))
    val rv = fnBody(ea, "private fun review()")
    check("review(): refused before the text is taken for saving", before(rv, "if (movedFromOrigin())", "bridge.getText"))
    check("review(): the existing moved-host refusal text", rv.contains("stage.snack(getString(R.string.ed_reconnect_moved)); return"))
    val or = fnBody(ea, "private fun openReview(")
    check("openReview(): re-checked after the local check", before(or, "if (movedFromOrigin())", "SaveFlow.review("))
    check("UiState.movedNoted exists", ea.contains("var movedNoted = false"))
    check("the tab's text is untouched by the refusal (no setText / discard there)",
        !tc.substringBefore("render(); return").contains("discard") && !rv.substringBefore("bridge.getText").contains("discard"))
    check("Copy all still offered (EditorBack.Copy path unchanged)", ea.contains("R.plurals.ed_copied_chars"))
    check("liveEndpoint reads the live session only (fix43)", read(src, "ui/edit/TabSetStore.kt").contains("internal fun liveEndpoint(ctx: Context, hostId: String, sessionId: String?): String?"))
    check("EditorChecks stays pure", !read(src, "ui/edit/drafts/EditorChecks.kt").contains("import android"))
}

// ------------------------------------------------------------------------------------------------ 7 delete (SEC42-4)
private fun deleteCases(src: File) {
    group = "delete"
    HostGoneGuard.clearForTest()
    var heldDuring = false
    var ok = HostGoneGuard.holdThenRemove("d1") { heldDuring = HostGoneGuard.isHeld("d1"); true }
    check("held DURING the remove (never neither)", heldDuring)
    check("removed → true, still held (Undo window)", ok && HostGoneGuard.isHeld("d1"))
    check("a held, removed host may still connect (Undo pending)", HostGoneGuard.mayConnect("d1", saved = false))
    ok = HostGoneGuard.holdThenRemove("d2") { false }
    check("remove false (already gone) → false, hold put back (not held)", !ok && !HostGoneGuard.isHeld("d2"))
    var threw = false
    try { HostGoneGuard.holdThenRemove("d3") { throw IllegalStateException("disk") } } catch (e: IllegalStateException) { threw = true }
    check("remove throws → rethrown, hold put back", threw && !HostGoneGuard.isHeld("d3"))
    HostGoneGuard.hold("d4")
    ok = HostGoneGuard.holdThenRemove("d4") { false }
    check("an earlier hold stays held after a failed remove", !ok && HostGoneGuard.isHeld("d4"))
    val q = "quick-ops@box.example:22"
    HostGoneGuard.markQuick(q)
    ok = HostGoneGuard.holdThenRemove(q) { false }
    check("a failed remove puts the quick mark back", !ok && HostGoneGuard.isQuick(q) && !HostGoneGuard.isHeld(q))
    ok = HostGoneGuard.holdThenRemove(q) { true }
    check("a real delete ends the quick mark (as hold does)", ok && !HostGoneGuard.isQuick(q) && HostGoneGuard.isHeld(q))
    HostGoneGuard.clearForTest()

    val hu = read(src, "ui/hosts/HostUndo.kt")
    val del = fnBody(hu, "fun delete(act: BaseActivity, h: Host): Boolean")
    check("HostUndo.delete: holdThenRemove { hosts.remove }", del.contains("if (!HostGoneGuard.holdThenRemove(h.id) { Backend.stores(act).hosts.remove(h.id) }) return false"))
    check("HostUndo.delete: no bare remove before the hold", !del.contains("if (!Backend.stores(act).hosts.remove(h.id))"))
    check("HostUndo.delete: open() (hold + timer) after", before(del, "holdThenRemove", "open(act, h, HANDOFF_GRACE_MS)"))
    check("HostUndo.open still holds (fix42)", hu.contains("HostGoneGuard.hold(h.id)"))
    val he = read(src, "ui/hosts/HostEditActivity.kt")
    check("host editor delete: holdThenRemove { stores.hosts.remove }",
        he.contains("if (!com.lulabs.consolu.service.HostGoneGuard.holdThenRemove(h.id) { stores.hosts.remove(h.id) }) return@confirmIfHop"))
    check("host editor delete: handOff after", before(he, "holdThenRemove(h.id) { stores.hosts.remove(h.id) }", "HostUndo.handOff(this, h)"))
    val reg = read(src, "service/SessionRegistry.kt")
    val ra = fnBody(reg, "private fun runAttemptInner(")
    check("runAttemptInner: hold read before the store (never neither)", before(ra, "val heldNow = HostGoneGuard.isHeld(live.info.host.id)", "val stored = hosts.get(live.info.host.id)"))
    check("runAttemptInner: the comment names both directions", ra.contains("never neither") && ra.contains("HostGoneGuard.holdThenRemove"))
}

// ------------------------------------------------------------------------------------------------ 8 privacy (SEC42-5)
private fun privacyCases(src: File, test: File) {
    group = "privacy"
    val ps = read(src, "ui/settings/PassStrength.kt"); val pt = File(test, "ui04sec/PassStrengthTest.kt").readText()
    check("PassStrength example: fictional town + 00000", ps.contains("\"Rivertown00000!\""))
    check("PassStrengthTest: the same example", pt.contains("\"Rivertown00000!\""))
    // a word followed by a 5-digit (ZIP-like) number: only the 00000 placeholder is allowed in either file
    val zipLike = Regex("[A-Za-z][0-9]{5}")
    val found = (zipLike.findAll(ps) + zipLike.findAll(pt)).map { it.value }.filter { !it.endsWith("00000") }.toList()
    eq("no real-looking word + ZIP example left", found, emptyList<String>())
}

// ------------------------------------------------------------------------------------------------ 9 autofill (R1)
private fun autofillCases(src: File, tools: File) {
    group = "autofill"
    val f = read(src, "ui/kit/Fields.kt")
    check("getAutofillType is final", f.contains("final override fun getAutofillType(): Int = View.AUTOFILL_TYPE_NONE"))
    eq("all 5 overrides final", Regex("""final override fun (getAutofillType|getAutofillValue|getAutofillHints|autofill|isCredential)\(""").findAll(f).count(), 5)
    eq("no non-final one left", Regex("""(?<!final )override fun (getAutofillType|getAutofillValue|getAutofillHints|autofill|isCredential)\(""").findAll(f).count(), 0)
    val chk = File(tools, "autofill_input_check.py").readText()
    check("autofill_input_check B3 accepts the final javap header", chk.contains("r\"public (final )?int getAutofillType\\(\\);\""))
}

// ------------------------------------------------------------------------------------------------ 10 strings
private fun strings(f: File): Map<String, String> {
    val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(f)
    val nl = doc.getElementsByTagName("string"); val m = LinkedHashMap<String, String>()
    for (i in 0 until nl.length) { val e = nl.item(i) as org.w3c.dom.Element; m[e.getAttribute("name")] = e.textContent }
    return m
}

private fun plurals(f: File): Map<String, Map<String, String>> {
    val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(f)
    val nl = doc.getElementsByTagName("plurals"); val out = LinkedHashMap<String, Map<String, String>>()
    for (i in 0 until nl.length) {
        val e = nl.item(i) as org.w3c.dom.Element
        val items = e.getElementsByTagName("item"); val m = LinkedHashMap<String, String>()
        for (k in 0 until items.length) { val it = items.item(k) as org.w3c.dom.Element; m[it.getAttribute("quantity")] = it.textContent }
        out[e.getAttribute("name")] = m
    }
    return out
}

private fun stringCases(res: File) {
    group = "strings"
    val enF = File(res, "values/p10x_strings.xml"); val zhF = File(res, "values-zh-rTW/p10x_strings.xml")
    val en = strings(enF); val zh = strings(zhF); val pe = plurals(enF); val pz = plurals(zhF)
    eq("string keys EN = zh", en.keys, zh.keys)
    eq("plural keys EN = zh", pe.keys, pz.keys)
    eq("EN p10x_ws_old_settings", en["p10x_ws_old_settings"], "Saved. This session still uses the old settings.")
    eq("zh p10x_ws_old_settings", zh["p10x_ws_old_settings"], "已儲存。這個工作階段仍使用舊設定。")
    eq("EN p10x_notif_row_shell_ended", en["p10x_notif_row_shell_ended"], "shell ended")
    eq("zh p10x_notif_row_shell_ended (shell kept lower-case English)", zh["p10x_notif_row_shell_ended"], "shell 已結束")
    eq("EN gone_more", pe["p10x_sessions_host_gone_more"], mapOf(
        "one" to "%1\$s and %2\$d more host were deleted, so their sessions were removed",
        "other" to "%1\$s and %2\$d more hosts were deleted, so their sessions were removed"))
    eq("zh gone_more (other only)", pz["p10x_sessions_host_gone_more"], mapOf("other" to "%1\$s 和另外 %2\$d 台主機已刪除，工作階段已關閉"))
    eq("EN notif_title_ended", pe["p10x_notif_title_ended"], mapOf("one" to "%d connection open · shell ended", "other" to "%d connections open · shells ended"))
    eq("zh notif_title_ended", pz["p10x_notif_title_ended"], mapOf("other" to "%d 個連線開啟中・shell 已結束"))
    eq("EN notif_title_some_ended", pe["p10x_notif_title_some_ended"], mapOf("one" to "%d shell ended", "other" to "%d shells ended"))
    eq("zh notif_title_some_ended", pz["p10x_notif_title_some_ended"], mapOf("other" to "%d 個 shell 已結束"))
    for ((k, m) in pz) eq("zh plural $k: 'other' only", m.keys, setOf("other"))
    for ((k, m) in pe) check("EN plural $k: one + other", m.keys == setOf("one", "other"))
    val ph = Regex("%[0-9$]*[sd]")
    fun phs(v: String?) = ph.findAll(v ?: "").map { it.value }.toSet()
    // zh has `other` only: EN `other` carries every placeholder zh has; EN `one` may drop the count (fix42's one does)
    for ((k, m) in pe) {
        eq("EN/zh $k (other): same placeholders", phs(m["other"]), phs(pz[k]?.get("other")))
        m["one"]?.let { one -> check("EN $k (one): no placeholder zh lacks", (phs(one) - phs(pz[k]?.get("other"))).isEmpty()) }
    }
    check("zh gone_more like p10x_session_host_gone: no 。 at the end", pz["p10x_sessions_host_gone_more"]?.get("other")?.endsWith("。") == false)
    for ((k, v) in zh) check("zh $k: no ASCII comma / colon-space", !v.contains(",") && !v.contains(": "))
    for ((k, m) in pz) for (v in m.values) check("zh plural $k: no ASCII comma", !v.contains(","))
    val who = Regex("(?i)\\b(example-" + "owner|example-" + "assistant)\\b")
    check("no personal / agent name in the p10x strings", !who.containsMatchIn(enF.readText()) && !who.containsMatchIn(zhF.readText()))
}

fun main() {
    val src = File(System.getProperty("fix44.src") ?: "app/src/main/java")
    val res = File(System.getProperty("fix44.res") ?: "app/src/main/res")
    val test = File(System.getProperty("fix44.test") ?: "test/jvm")
    val tools = File(System.getProperty("fix44.tools") ?: "tools")
    endedCases(src)
    goneCases(src)
    oldSettingsCases(src)
    segmentedCases(src)
    saveBackCases(src)
    movedCases(src)
    deleteCases(src)
    privacyCases(src, test)
    autofillCases(src, tools)
    stringCases(res)
    group = "fixtures"
    val nm = Regex("(?i)\\b(example-" + "owner|example-" + "assistant)\\b")
    val left = File(test, "fix44").walkTopDown().filter { it.isFile }.flatMap { f ->
        f.readLines().mapIndexedNotNull { i, l -> if (nm.containsMatchIn(l)) "${f.name}:${i + 1}" else null } }.toList()
    eq("no personal / agent name in test/jvm/fix44", left, emptyList<String>())
    for ((g, n) in groups) println("  $g: ${n[0]} pass, ${n[1]} fail")
    for (f in failures) println("FAIL $f")
    println("Fix44Test: $pass passed, $fail failed")
    if (fail > 0) System.exit(1)
}

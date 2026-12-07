// Lu Labs — Consolu 1.1, lane fwd11 (coordinator C29): JVM tests for Settings › Port forwards (UX10-12 remainder).
// Pure JVM (no android.*; tools/fwd11_test.sh gates that), compiled with ui/forwards/ForwardListRules.kt, ui/files/model/Names.kt
// and core/model/*.kt only. Reads the tree by path for the call-site checks:
//   -Dfwd11.src=app/src/main/java  -Dfwd11.res=app/src/main/res  -Dfwd11.manifest=app/src/main/AndroidManifest.xml  -Dfwd11.test=test/jvm
// Groups: 1 map · 2 control · 3 group · 4 held · 5 sessions · 6 tap · 7 labels · 8 signature · 9 summary · 10 empty
//         11 act-src (server safety + live updates) · 12 entry-src (Settings row, sheet link, manifest) · 13 strings · 14 fixtures
package com.lulabs.consolu.fwd11

import com.lulabs.consolu.core.model.ForwardKind
import com.lulabs.consolu.core.model.ForwardSpec
import com.lulabs.consolu.core.model.Host
import com.lulabs.consolu.ui.files.model.Names
import com.lulabs.consolu.ui.forwards.ForwardListRules
import com.lulabs.consolu.ui.forwards.ForwardListRules.Control
import com.lulabs.consolu.ui.forwards.ForwardListRules.Empty
import com.lulabs.consolu.ui.forwards.ForwardListRules.Err
import com.lulabs.consolu.ui.forwards.ForwardListRules.Kind
import com.lulabs.consolu.ui.forwards.ForwardListRules.Link
import com.lulabs.consolu.ui.forwards.ForwardListRules.Live
import com.lulabs.consolu.ui.forwards.ForwardListRules.Sess
import com.lulabs.consolu.ui.forwards.ForwardListRules.State
import java.io.File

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

private fun count(hay: String, needle: String): Int {
    var n = 0; var i = hay.indexOf(needle)
    while (i >= 0) { n++; i = hay.indexOf(needle, i + needle.length) }
    return n
}

/** The text of the block whose header line contains [header] (its braces, balanced). */
private fun fnBody(text: String, header: String): String {
    val i = text.indexOf(header)
    if (i < 0) return ""
    var depth = 0; val start = text.indexOf('{', i); if (start < 0) return ""
    var j = start
    while (j < text.length) {
        when (text[j]) { '{' -> depth++; '}' -> { depth--; if (depth == 0) return text.substring(start, j + 1) } }
        j++
    }
    return text.substring(start)
}

private fun local(id: String, port: Int, dest: String = "db", dport: Int = 5432, label: String = "", auto: Boolean = false) =
    ForwardSpec(id, ForwardKind.LOCAL, port, dest, dport, label, auto)

private fun socks(id: String, port: Int) = ForwardSpec(id, ForwardKind.DYNAMIC, port)

private fun host(id: String, name: String, vararg f: ForwardSpec) = Host(id, name, "$id.example", 22, "u", forwards = f.toList())

private fun live(spec: ForwardSpec, st: State, code: String? = null, err: String? = null) = Live(spec.id, spec, st, code, err)

private fun mapCases() {
    group = "map"
    eq("LISTENING -> ON", ForwardListRules.stateOf("LISTENING"), State.ON)
    eq("STARTING", ForwardListRules.stateOf("STARTING"), State.STARTING)
    eq("FAILED", ForwardListRules.stateOf("FAILED"), State.FAILED)
    eq("STOPPED -> OFF", ForwardListRules.stateOf("STOPPED"), State.OFF)
    eq("null -> OFF", ForwardListRules.stateOf(null), State.OFF)
    eq("CONNECTED -> LIVE", ForwardListRules.linkOf("CONNECTED"), Link.LIVE)
    eq("CONNECTING", ForwardListRules.linkOf("CONNECTING"), Link.CONNECTING)
    eq("RECONNECTING", ForwardListRules.linkOf("RECONNECTING"), Link.RECONNECTING)
    eq("FAILED session -> NONE", ForwardListRules.linkOf("FAILED"), Link.NONE)
    eq("DISCONNECTED -> NONE", ForwardListRules.linkOf("DISCONNECTED"), Link.NONE)
    eq("err PORT_IN_USE", ForwardListRules.errOf("PORT_IN_USE"), Err.IN_USE)
    eq("err BIND_DENIED", ForwardListRules.errOf("BIND_DENIED"), Err.DENIED)
    eq("err SESSION_ENDED", ForwardListRules.errOf("SESSION_ENDED"), Err.ENDED)
    eq("err OPEN_FAILED", ForwardListRules.errOf("OPEN_FAILED"), Err.OPEN)
    eq("err BAD_SPEC", ForwardListRules.errOf("BAD_SPEC"), Err.BAD_SPEC)
    eq("err FAILED -> STOPPED", ForwardListRules.errOf("FAILED"), Err.STOPPED)
    eq("err unknown -> OTHER", ForwardListRules.errOf("WHATEVER"), Err.OTHER)
    eq("err null", ForwardListRules.errOf(null), null)
}

private fun controlCases() {
    group = "control"
    eq("saved live off", ForwardListRules.control(Kind.SAVED, Link.LIVE, State.OFF, true, false), Control.SWITCH)
    eq("saved live on", ForwardListRules.control(Kind.SAVED, Link.LIVE, State.ON, true, false), Control.SWITCH)
    eq("saved connecting", ForwardListRules.control(Kind.SAVED, Link.CONNECTING, State.OFF, true, false), Control.WAIT)
    eq("saved reconnecting on (D9 listener kept)", ForwardListRules.control(Kind.SAVED, Link.RECONNECTING, State.ON, true, false), Control.WAIT)
    eq("saved no session", ForwardListRules.control(Kind.SAVED, Link.NONE, State.OFF, true, false), Control.CONNECT)
    eq("held saved live off -> NONE (never startable)", ForwardListRules.control(Kind.SAVED, Link.LIVE, State.OFF, true, true), Control.NONE)
    eq("held saved live on -> STOP_ONLY", ForwardListRules.control(Kind.SAVED, Link.LIVE, State.ON, true, true), Control.STOP_ONLY)
    eq("held saved no session -> NONE (no Connect)", ForwardListRules.control(Kind.SAVED, Link.NONE, State.OFF, true, true), Control.NONE)
    eq("HELD kind starting -> STOP_ONLY", ForwardListRules.control(Kind.HELD, Link.LIVE, State.STARTING, false, true), Control.STOP_ONLY)
    eq("not saved running -> STOP_ONLY", ForwardListRules.control(Kind.SAVED, Link.LIVE, State.ON, false, false), Control.STOP_ONLY)
    eq("not saved off -> NONE", ForwardListRules.control(Kind.SAVED, Link.LIVE, State.OFF, false, false), Control.NONE)
    eq("UNSAVED on -> STOP_ONLY", ForwardListRules.control(Kind.UNSAVED, Link.LIVE, State.ON, false, false), Control.STOP_ONLY)
    eq("saved failed live -> SWITCH (retry)", ForwardListRules.control(Kind.SAVED, Link.LIVE, State.FAILED, true, false), Control.SWITCH)
}

private fun groupCases() {
    group = "group"
    val a1 = local("a1", 8080, "localhost", 80, "Web"); val a2 = socks("a2", 1080)
    val b1 = local("b1", 15432)
    val hA = host("A", "alpha", a1, a2); val hB = host("B", "beta", b1); val hC = host("C", "gamma")
    val sA = Sess("s1", hA, Link.LIVE)
    val lives = mapOf("s1" to listOf(live(a1, State.ON), live(a2, State.FAILED, "PORT_IN_USE")))
    val gs = ForwardListRules.groups(listOf(hB, hA, hC), listOf(sA), lives) { false }
    eq("hosts without forwards left out", gs.map { it.hostId }, listOf("B", "A"))
    eq("order = hosts order", gs.first().hostId, "B")
    val gA = gs.first { it.hostId == "A" }
    eq("A rows in saved order", gA.rows.map { it.spec.id }, listOf("a1", "a2"))
    eq("A link", gA.link, Link.LIVE)
    eq("A session id", gA.sessionId, "s1")
    eq("A on count", gA.onCount, 1)
    eq("A failed count", gA.failedCount, 1)
    eq("a2 error IN_USE", gA.rows[1].err, Err.IN_USE)
    eq("a1 no error", gA.rows[0].err, null)
    eq("A switches", gA.rows.map { it.control }, listOf(Control.SWITCH, Control.SWITCH))
    eq("A no Connect (live)", gA.canConnect, false)
    val gB = gs.first { it.hostId == "B" }
    eq("B off without session", gB.rows.single().state, State.OFF)
    eq("B Connect", gB.canConnect, true)
    eq("B row CONNECT", gB.rows.single().control, Control.CONNECT)
    eq("B session null", gB.sessionId, null)
    // A running spec no longer saved (edited away while on) shows after the saved ones, stop-only.
    val gone = local("zz", 9999)
    val gs2 = ForwardListRules.groups(listOf(hA), listOf(sA), mapOf("s1" to listOf(live(a1, State.OFF), live(gone, State.ON)))) { false }
    eq("unsaved running row appended", gs2.single().rows.map { it.spec.id }, listOf("a1", "a2", "zz"))
    eq("unsaved running row stop-only", gs2.single().rows.last().control, Control.STOP_ONLY)
    eq("unsaved running row saved=false", gs2.single().rows.last().saved, false)
    // A stopped unsaved status is not listed.
    val gs3 = ForwardListRules.groups(listOf(hA), listOf(sA), mapOf("s1" to listOf(live(gone, State.OFF)))) { false }
    eq("stopped unsaved not listed", gs3.single().rows.size, 2)
    // Duplicate host ids / spec ids are listed once.
    val dup = host("D", "dup", b1, b1)
    val gs4 = ForwardListRules.groups(listOf(dup, dup), emptyList(), emptyMap()) { false }
    eq("dup host once", gs4.size, 1)
    eq("dup spec once", gs4.single().rows.size, 1)
    // Other-error phrase passes through only for OTHER.
    val gs5 = ForwardListRules.groups(listOf(hA), listOf(sA), mapOf("s1" to listOf(live(a1, State.FAILED, "XYZ", "open failed")))) { false }
    eq("OTHER keeps phrase", gs5.single().rows[0].lastError, "open failed")
    val gs6 = ForwardListRules.groups(listOf(hA), listOf(sA), mapOf("s1" to listOf(live(a1, State.FAILED, "OPEN_FAILED", "x")))) { false }
    eq("known code drops phrase", gs6.single().rows[0].lastError, null)
    val gs7 = ForwardListRules.groups(listOf(hA), listOf(sA), mapOf("s1" to listOf(live(a1, State.FAILED, null)))) { false }
    eq("failed without code = OTHER", gs7.single().rows[0].err, Err.OTHER)
    // A FAILED status but no session now: shown as Off (the session ended; ForwardManager forgot it).
    val gs8 = ForwardListRules.groups(listOf(hA), emptyList(), mapOf("s1" to listOf(live(a1, State.FAILED, "PORT_IN_USE")))) { false }
    eq("no session -> off", gs8.single().rows[0].state, State.OFF)
}

private fun heldCases() {
    group = "held"
    val a1 = local("a1", 8080); val hA = host("A", "alpha", a1)
    // Deleted host in its Undo window: out of the store, held, session still running a forward.
    val s = Sess("s1", hA, Link.LIVE)
    val gs = ForwardListRules.groups(emptyList(), listOf(s), mapOf("s1" to listOf(live(a1, State.ON)))) { it == "A" }
    eq("held group shown while a forward runs", gs.map { it.kind }, listOf(Kind.HELD))
    eq("held rows stop-only", gs.single().rows.map { it.control }, listOf(Control.STOP_ONLY))
    eq("held no Connect", gs.single().canConnect, false)
    eq("held rows saved=false", gs.single().rows.single().saved, false)
    val gsOff = ForwardListRules.groups(emptyList(), listOf(s), mapOf("s1" to listOf(live(a1, State.OFF)))) { it == "A" }
    eq("held with nothing running hidden", gsOff.size, 0)
    // Held but still in the store (a race before the store write): never startable, no Connect.
    val gsIn = ForwardListRules.groups(listOf(hA), emptyList(), emptyMap()) { it == "A" }
    eq("held in store no Connect", gsIn.single().canConnect, false)
    eq("held in store row NONE", gsIn.single().rows.single().control, Control.NONE)
    // Quick connect (never saved, not held) with a running forward.
    val q = host("quick-1", "", local("q1", 18080))
    val gq = ForwardListRules.groups(emptyList(), listOf(Sess("s9", q, Link.LIVE)), mapOf("s9" to listOf(live(q.forwards[0], State.ON)))) { false }
    eq("unsaved group", gq.single().kind, Kind.UNSAVED)
    eq("unsaved stop-only", gq.single().rows.single().control, Control.STOP_ONLY)
}

private fun sessionCases() {
    group = "sessions"
    val h = host("A", "alpha", local("a1", 8080))
    val picked = ForwardListRules.pickSessions(listOf(Sess("c", h, Link.CONNECTING), Sess("l", h, Link.LIVE), Sess("r", h, Link.RECONNECTING)))
    eq("CONNECTED wins", picked["A"]?.id, "l")
    val p2 = ForwardListRules.pickSessions(listOf(Sess("c", h, Link.CONNECTING), Sess("r", h, Link.RECONNECTING)))
    eq("RECONNECTING over CONNECTING", p2["A"]?.id, "r")
    val p3 = ForwardListRules.pickSessions(listOf(Sess("x", h, Link.NONE)))
    eq("ended ignored", p3.isEmpty(), true)
    val p4 = ForwardListRules.pickSessions(listOf(Sess("l1", h, Link.LIVE), Sess("l2", h, Link.LIVE)))
    eq("tie: first wins", p4["A"]?.id, "l1")
    val gs = ForwardListRules.groups(listOf(h), listOf(Sess("c", h, Link.CONNECTING)), emptyMap()) { false }
    eq("connecting row WAIT", gs.single().rows.single().control, Control.WAIT)
    eq("connecting no Connect", gs.single().canConnect, false)
}

private fun tapCases() {
    group = "tap"
    val h = host("A", "alpha", local("a1", 8080))
    eq("mayStart ok", ForwardListRules.mayStart(h, false, Link.LIVE, "a1"), true)
    eq("mayStart held", ForwardListRules.mayStart(h, true, Link.LIVE, "a1"), false)
    eq("mayStart deleted host", ForwardListRules.mayStart(null, false, Link.LIVE, "a1"), false)
    eq("mayStart not live", ForwardListRules.mayStart(h, false, Link.RECONNECTING, "a1"), false)
    eq("mayStart spec gone", ForwardListRules.mayStart(h, false, Link.LIVE, "zz"), false)
    eq("mayConnect ok", ForwardListRules.mayConnect(h, false, Link.NONE), true)
    eq("mayConnect held", ForwardListRules.mayConnect(h, true, Link.NONE), false)
    eq("mayConnect already live", ForwardListRules.mayConnect(h, false, Link.LIVE), false)
    eq("mayConnect connecting", ForwardListRules.mayConnect(h, false, Link.CONNECTING), false)
    eq("mayConnect deleted", ForwardListRules.mayConnect(null, false, Link.NONE), false)
}

private fun labelCases() {
    group = "labels"
    val l = local("a", 8080, "db", 5432)
    eq("bind", ForwardListRules.bind(l), "127.0.0.1:8080")
    eq("dest", ForwardListRules.dest(l), "db:5432")
    eq("target", ForwardListRules.target(l), "→ db:5432")
    eq("v6 dest bracketed", ForwardListRules.dest(local("b", 8081, "fd00::5", 22)), "[fd00::5]:22")
    eq("socks no target", ForwardListRules.target(socks("s", 1080)), null)
    eq("socks bind", ForwardListRules.bind(socks("s", 1080)), "127.0.0.1:1080")
    // Server / user text through Names.visible: a bidi override can't reorder the shown destination.
    val tricky = local("t", 8082, "evil\u202Ecom", 80)
    eq("hidden char shown as U+FFFD", ForwardListRules.dest(tricky, Names::visible), "evil\uFFFDcom:80")
    eq("target visible", ForwardListRules.target(tricky, Names::visible), "→ evil\uFFFDcom:80")
}

private fun signatureCases() {
    group = "signature"
    val a1 = local("a1", 8080); val h = host("A", "alpha", a1); val s = Sess("s1", h, Link.LIVE)
    fun sig(st: State, link: Link = Link.LIVE, held: Boolean = false, name: String = "alpha") =
        ForwardListRules.signature(ForwardListRules.groups(listOf(h.copy(name = name)), listOf(s.copy(link = link)),
            mapOf("s1" to listOf(live(a1, st)))) { held }, null)
    eq("same inputs same signature", sig(State.OFF), sig(State.OFF))
    check("state change re-renders", sig(State.OFF) != sig(State.ON))
    check("link change re-renders", sig(State.OFF) != sig(State.OFF, Link.RECONNECTING))
    check("hold change re-renders", sig(State.ON) != sig(State.ON, held = true))
    check("rename re-renders", sig(State.OFF) != sig(State.OFF, name = "alpha2"))
    check("empty state in signature", ForwardListRules.signature(emptyList(), Empty.NO_HOSTS) != ForwardListRules.signature(emptyList(), Empty.NO_FORWARDS))
    val edited = ForwardListRules.signature(ForwardListRules.groups(listOf(host("A", "alpha", local("a1", 8090))), emptyList(), emptyMap()) { false }, null)
    val orig = ForwardListRules.signature(ForwardListRules.groups(listOf(h), emptyList(), emptyMap()) { false }, null)
    check("spec edit re-renders", edited != orig)
}

private fun summaryCases() {
    group = "summary"
    val a1 = local("a1", 8080); val a2 = socks("a2", 1080)
    val hA = host("A", "alpha", a1, a2); val hB = host("B", "beta", local("b1", 9000))
    val gs = ForwardListRules.groups(listOf(hA, hB), listOf(Sess("s1", hA, Link.LIVE)), mapOf("s1" to listOf(live(a1, State.ON), live(a2, State.ON)))) { false }
    eq("summary saved/on", ForwardListRules.summary(listOf(hA, hB), gs), 3 to 2)
    eq("summary none", ForwardListRules.summary(emptyList(), emptyList()), 0 to 0)
}

private fun emptyCases() {
    group = "empty"
    eq("0 hosts", ForwardListRules.empty(0, emptyList()), Empty.NO_HOSTS)
    eq("hosts, no forwards", ForwardListRules.empty(3, ForwardListRules.groups(listOf(host("A", "a"), host("B", "b")), emptyList(), emptyMap()) { false }), Empty.NO_FORWARDS)
    eq("list", ForwardListRules.empty(1, ForwardListRules.groups(listOf(host("A", "a", socks("x", 1080))), emptyList(), emptyMap()) { false }), null)
    // 0 saved hosts but a held host's forward still runs: the list shows it (not the empty state).
    val h = host("A", "a", socks("x", 1080))
    val gs = ForwardListRules.groups(emptyList(), listOf(Sess("s", h, Link.LIVE)), mapOf("s" to listOf(live(h.forwards[0], State.ON)))) { true }
    eq("held-only list beats NO_HOSTS", ForwardListRules.empty(0, gs), null)
}

private fun actSrcCases(src: File) {
    group = "act-src"
    val act = File(src, "com/lulabs/consolu/ui/forwards/ForwardListActivity.kt").readText()
    val rules = File(src, "com/lulabs/consolu/ui/forwards/ForwardListRules.kt").readText()
    eq("rules: no android import", Regex("(?m)^import android\\.").containsMatchIn(rules), false)
    eq("start called once (switch handler)", count(act, "sm.forwards.start("), 1)
    eq("stop called once (switch handler)", count(act, "sm.forwards.stop("), 1)
    val sw = fnBody(act, "private fun switchFor(")
    check("start inside switchFor", sw.contains("sm.forwards.start(") && sw.contains("sm.forwards.stop("))
    check("switch start re-checks mayStart at tap time", sw.contains("ForwardListRules.mayStart(") && sw.indexOf("mayStart(") < sw.indexOf("sm.forwards.start("))
    check("switch start uses the SAVED spec", sw.contains("saved?.forwards?.firstOrNull { it.id == specId }"))
    check("switch checks HostGoneGuard", sw.contains("HostGoneGuard.isHeld(hostId)"))
    check("onUserToggle only (no programmatic start)", sw.contains("sw.onUserToggle"))
    eq("connect through flow.connect once", count(act, "flow.connect("), 1)
    val cn = fnBody(act, "private fun connect(")
    check("connect re-checks mayConnect", cn.contains("ForwardListRules.mayConnect(") && cn.indexOf("mayConnect(") < cn.indexOf("flow.connect("))
    for (bad in listOf("sm.open(", ".open(host", "connectAndOpen", "registry.", "openRaw", "acquireLease", ".retry(", "exec(", "core.ssh", "core.net"))
        check("activity never calls $bad", !act.contains(bad))
    check("listeners added in onStart", fnBody(act, "override fun onStart(").let { it.contains("forwards.addListener") && it.contains("sm.addListener") && it.contains("hosts.addListener") })
    check("listeners removed in onStop", fnBody(act, "override fun onStop(").let { it.contains("forwards.removeListener") && it.contains("sm.removeListener") && it.contains("hosts.removeListener") })
    check("render gated by signature", fnBody(act, "private fun render(").contains("ForwardListRules.signature("))
    check("editor at FOCUS_FORWARDS", act.contains("focus = HostEditActivity.FOCUS_FORWARDS"))
    check("editor double-tap guard", fnBody(act, "private fun openEditor(").contains("OpenGuard.launch(HostEditActivity::class.java)"))
    check("host name through Names.visible", act.contains("private fun hostName(h: Host): String = Names.visible(h.displayName)"))
    check("label through Names.visible", act.contains("Names.visible(r.spec.label)"))
    check("dest through Names.visible", count(act, "Names::visible") >= 3)
    check("empty state goes to Hosts tab", fnBody(act, "private fun goHosts(").contains("EXTRA_SHOW_HOSTS"))
    check("no hardcoded user text in setText", !Regex("\\.text = \"[A-Za-z]").containsMatchIn(act))
    check("switch has a11y label", sw.contains("contentDescription"))
    check("connect button a11y", act.contains("p11f_connect_a11y"))
    check("rows a11y joined with cl_a11y_join", act.contains("R.string.cl_a11y_join"))
    check("address items never break mid-word (single line, middle ellipsis)", count(act, "setSingleLine(true); ellipsize = TextUtils.TruncateAt.MIDDLE") == 2)
    check("header stacks Connect at large text (StackRow)", fnBody(act, "private fun groupCard(").let { it.contains("StackRow(") && it.contains("head.stackable(") })
}

private fun entrySrcCases(src: File, manifest: File) {
    group = "entry-src"
    val set = File(src, "com/lulabs/consolu/ui/settings/SettingsActivity.kt").readText()
    check("Settings row opens ForwardListActivity", set.contains("ForwardListActivity.intent(this)"))
    check("Settings row titled Port forwards", set.contains("row(getString(R.string.p4p_fwd_title), getString(R.string.p11f_set_sub_none)"))
    check("Settings row refreshed on resume", set.contains("sync(); syncFwdRow()"))
    val sheet = File(src, "com/lulabs/consolu/ui/workspace/ForwardsSheet.kt").readText()
    eq("sheet link once", count(sheet, "R.string.p11f_sheet_all"), 1)
    check("sheet link dismisses then opens", sheet.indexOf("sh.dismiss()", sheet.indexOf("p11f_sheet_all")) in 0 until sheet.indexOf("ForwardListActivity.intent(act)"))
    val m = manifest.readText()
    eq("manifest one activity element", count(m, "android:name=\".ui.forwards.ForwardListActivity\""), 1)
    val el = m.substring(m.indexOf("android:name=\".ui.forwards.ForwardListActivity\""), m.indexOf("/>", m.indexOf("android:name=\".ui.forwards.ForwardListActivity\"")))
    check("not exported", el.contains("android:exported=\"false\""))
    check("no intent-filter on it", !el.contains("intent-filter"))
}

private fun strings(f: File): Map<String, String> =
    Regex("<string name=\"([a-z0-9_]+)\">(.*?)</string>", RegexOption.DOT_MATCHES_ALL).findAll(f.readText()).associate { it.groupValues[1] to it.groupValues[2] }

private fun stringCases(res: File, src: File) {
    group = "strings"
    val en = strings(File(res, "values/p11f_strings.xml")); val zh = strings(File(res, "values-zh-rTW/p11f_strings.xml"))
    eq("EN = zh keys", en.keys.sorted(), zh.keys.sorted())
    val fmt = Regex("%(\\d+\\$)?[ds]")
    for ((k, v) in en) eq("format args $k", fmt.findAll(zh[k] ?: "").map { it.value }.toList().sorted(), fmt.findAll(v).map { it.value }.toList().sorted())
    check("all keys prefixed p11f_", en.keys.all { it.startsWith("p11f_") })
    val act = File(src, "com/lulabs/consolu/ui/forwards/ForwardListActivity.kt").readText() +
        File(src, "com/lulabs/consolu/ui/settings/SettingsActivity.kt").readText() + File(src, "com/lulabs/consolu/ui/workspace/ForwardsSheet.kt").readText()
    val unused = en.keys.filter { !act.contains("R.string.$it") }
    eq("every p11f string used", unused, emptyList<String>())
    check("zh uses 通訊埠轉送 (never 埠轉發/連接埠轉送)", zh.values.none { it.contains("埠轉發") || it.contains("連接埠") })
    check("zh separator 「・」 (no ' · ')", zh.values.none { it.contains(" · ") })
    check("zh never 忘記 / 密鑰 / 路徑", zh.values.none { it.contains("忘記") || it.contains("密鑰") || it.contains("路徑") })
    check("EN apostrophes typographic or escaped", en.values.none { Regex("(?<!\\\\)'").containsMatchIn(it) })
}

fun main() {
    val src = File(System.getProperty("fwd11.src") ?: "app/src/main/java")
    val res = File(System.getProperty("fwd11.res") ?: "app/src/main/res")
    val manifest = File(System.getProperty("fwd11.manifest") ?: "app/src/main/AndroidManifest.xml")
    val test = File(System.getProperty("fwd11.test") ?: "test/jvm")
    mapCases(); controlCases(); groupCases(); heldCases(); sessionCases(); tapCases(); labelCases(); signatureCases(); summaryCases(); emptyCases()
    actSrcCases(src); entrySrcCases(src, manifest); stringCases(res, src)
    group = "fixtures"
    val nm = Regex("(?i)\\b(example-" + "owner|example-" + "assistant)\\b")
    val left = File(test, "fwd11").walkTopDown().filter { it.isFile }.flatMap { f ->
        f.readLines().mapIndexedNotNull { i, l -> if (nm.containsMatchIn(l)) "${f.name}:${i + 1}" else null } }.toList()
    eq("no personal / agent name in test/jvm/fwd11", left, emptyList<String>())
    for ((g, n) in groups) println("  $g: ${n[0]} pass, ${n[1]} fail")
    for (f in failures) println("FAIL $f")
    println("Fwd11Test: $pass passed, $fail failed")
    if (fail > 0) System.exit(1)
}

// Lu Labs — Consolu 1.0, round-7 lane fix45 (coordinator C22): JVM tests for the dev-emu-vc42 fixes (→ 1.0.0 vc43).
// Pure JVM (no android.*; tools/fix45_test.sh gates that), compiled with:
//   - ui/kit/HeaderRules.kt (new: header stacking + app-bar title lines) and ui/kit/FitRules.kt (its break characters),
//   - core/model/*.kt (QuickConnect for the N-4 flip count; Host / Route / KnownHost for the N-5 duplicate check).
// Reads the tree by path:  -Dfix45.src=app/src/main/java   -Dfix45.test=test/jvm
// Groups: 1 stack (N-3 rule + width math) · 2 words · 3 appbar (audit rule) · 4 header-src (N-3 / audit call sites)
//         5 search (N-4) · 6 duplicate (N-5) · 7 segmented (N-1) · 8 fixtures
package com.lulabs.consolu.fix45

import com.lulabs.consolu.core.model.AccessAuth
import com.lulabs.consolu.core.model.ForwardKind
import com.lulabs.consolu.core.model.ForwardSpec
import com.lulabs.consolu.core.model.Host
import com.lulabs.consolu.core.model.HostAuth
import com.lulabs.consolu.core.model.KnownHost
import com.lulabs.consolu.core.model.QuickConnect
import com.lulabs.consolu.core.model.Route
import com.lulabs.consolu.ui.kit.HeaderRules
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

private fun read(src: File, rel: String): String = File(src, "com/lulabs/consolu/$rel").readText()

private fun count(hay: String, needle: String): Int {
    var n = 0; var i = hay.indexOf(needle)
    while (i >= 0) { n++; i = hay.indexOf(needle, i + needle.length) }
    return n
}

/** The text of the block whose header line contains [header] (its braces, balanced). */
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

// ------------------------------------------------------------------------------------------------ 1 stack (N-3)
// Widths in dp from the QA captures (Noto stand-ins, conservative = Noto ×1.0; typical ≈ ×0.92), Text size Largest
// (API 34+ non-linear 2.0×), BigHeader pad 22/10, gear 48 dp, Disconnect all 199 dp (EN) / 174 dp (zh).
private fun stackCases() {
    group = "stack"
    val sessionsWordsEn = listOf(15.0f, 101.0f, 59.0f)   // 「2」「sessions」「open」 at BODY_SM 25.5 dp
    // dev-emu-vc42 N-3: 360 dp EN, 2 sessions → side by side the text column had ≈ 81 dp (conservative) / 97 dp (seen: 195 px).
    check("360 EN, 2 sessions: stacks (conservative room 81)", HeaderRules.stackActions(true, 81f, 159.8f, sessionsWordsEn))
    check("360 EN, 2 sessions: stacks (typical room 97 = the 195 px seen)", HeaderRules.stackActions(true, 97f, 159.8f * 0.92f, sessionsWordsEn.map { it * 0.92f }))
    check("393 EN, 2 sessions: stacks (room 114)", HeaderRules.stackActions(true, 114f, 159.8f, sessionsWordsEn))
    check("360 zh, 2 sessions: stacks (room 106 < 「工作階段」 153.5)", HeaderRules.stackActions(true, 106f, 153.5f, listOf(12.8f, 204f)))
    check("393 zh, 2 sessions: stacks (room 139)", HeaderRules.stackActions(true, 139f, 153.5f, listOf(12.8f, 204f)))
    // The title alone fits but a sub-line word doesn't (the 「2 ses / sions / open」 half of N-3) → stacks too.
    check("title fits, a sub word doesn't → stacks", HeaderRules.stackActions(true, 120f, 100f, listOf(15f, 130f)))
    // 1 session: Disconnect all is GONE → never stacks, whatever the width.
    check("1 session (no stackable showing) never stacks", !HeaderRules.stackActions(false, 81f, 159.8f, sessionsWordsEn))
    // Large (1.3×): title ≈ 127 dp vs room ≈ 136 dp (conservative), 「sessions」 ≈ 69 dp → side by side stays.
    check("Large 1.3×: no stacking", !HeaderRules.stackActions(true, 136f, 127f, listOf(10f, 69f, 40f)))
    check("default size: no stacking", !HeaderRules.stackActions(true, 200f, 80f, listOf(8f, 52f, 30f)))
    check("no room at all counts as cut", HeaderRules.stackActions(true, 0f, 10f, emptyList()))
    check("an empty sub-line is no obstacle", !HeaderRules.stackActions(true, 200f, 150f, emptyList()))
    // Stacked, everything is whole in the full text column (360: 280 dp, 393: 313 dp; linear API 31–33: title 254.8 / 244.8).
    for ((label, room) in listOf("360" to 280f, "393" to 313f)) {
        check("$label stacked: 「Sessions」 whole", !HeaderRules.cut(159.8f, room))
        check("$label stacked: 「工作階段」 whole", !HeaderRules.cut(153.5f, room))
        check("$label stacked: 「個工作階段開啟中」 whole", !HeaderRules.cut(204f, room))
        check("$label stacked: 「Disconnect all」 whole on its line", !HeaderRules.cut(199f, room))
        check("$label stacked: 「全部中斷連線」 whole on its line", !HeaderRules.cut(174f, room))
    }
    check("linear 2.0× stacked: 「Sessions」 254.8 ≤ 280", !HeaderRules.cut(254.8f, 280f))
    check("linear 2.0× stacked: 「工作階段」 244.8 ≤ 280", !HeaderRules.cut(244.8f, 280f))
    // Audit (other BigHeaders, no stackable actions): their side-by-side room already holds title + sub words.
    check("Hosts 360 EN: 「Hosts」 106.8 / 「sessions」 101 in 232", !HeaderRules.stackActions(true, 232f, 106.8f, listOf(101f)))
    check("Hosts 360 zh: 「個工作階段開啟中」 204 in 232", !HeaderRules.stackActions(true, 232f, 76.8f, listOf(204f)))
    check("Vault 360 zh: 「加密存在這支手機上，」 229.5 in 280", !HeaderRules.stackActions(true, 280f, 115.1f, listOf(229.5f, 102f)))
    check("Snippets 360 EN: 163.2 in 280", !HeaderRules.stackActions(true, 280f, 163.2f, listOf(30f, 101.7f)))
}

// ------------------------------------------------------------------------------------------------ 2 words
private fun wordCases() {
    group = "words"
    eq("EN sub-line", HeaderRules.words("2 sessions open"), listOf("2", "sessions", "open"))
    eq("Hosts sub-line with the joiner", HeaderRules.words("12 servers · 12 sessions open"), listOf("12", "servers", "·", "12", "sessions", "open"))
    eq("zh: a CJK run is one word", HeaderRules.words("2 個工作階段開啟中"), listOf("2", "個工作階段開啟中"))
    eq("zh: breaks after ，", HeaderRules.words("加密存在這支手機上，不會同步"), listOf("加密存在這支手機上，", "不會同步"))
    eq("zh joiner ・ breaks", HeaderRules.words("2 台伺服器・2 個工作階段開啟中"), listOf("2", "台伺服器・", "2", "個工作階段開啟中"))
    eq("/ and - break after", HeaderRules.words("a/b-c"), listOf("a/", "b-", "c"))
    eq("extra whitespace", HeaderRules.words("  one   two "), listOf("one", "two"))
    eq("empty", HeaderRules.words(""), emptyList<String>())
}

// ------------------------------------------------------------------------------------------------ 3 appbar (audit)
private fun appBarCases() {
    group = "appbar"
    eq("cut + word breaks → 2 lines", HeaderRules.titleLines(true, true), 2)
    eq("cut but a 2-line layout would break inside a word → 1 line + ellipsis", HeaderRules.titleLines(true, false), 1)
    eq("not cut → 1 line", HeaderRules.titleLines(false, true), 1)
    eq("not cut, no breaks → 1 line", HeaderRules.titleLines(false, false), 1)
    // Width math (headersim): Licenses 「Open-source licenses」 299.5 dp in 296 (nl 360, conservative); linear 323; Logs 211.6 / 228 in 200.
    check("Licenses nl 360 (conservative) is cut on 1 line", HeaderRules.cut(299.5f, 296f))
    check("Licenses linear 360 is cut on 1 line", HeaderRules.cut(323f, 296f))
    check("Logs journal linear 360 is cut on 1 line", HeaderRules.cut(228f, 200f))
    check("Logs journal: each word fits a line (「System」 / 「journal」 < 200)", HeaderRules.words("System journal").size == 2)
    check("Settings 115.7 in 296: 1 line", !HeaderRules.cut(115.7f, 296f))
    check("Git 「Git status」 136.3 in 200: 1 line", !HeaderRules.cut(136.3f, 200f))
}

// ------------------------------------------------------------------------------------------------ 4 header-src (call sites)
private fun headerSrcCases(src: File) {
    group = "header-src"
    val nav = read(src, "ui/kit/Nav.kt")
    val big = fnBody(nav, "class BigHeader(")
    check("BigHeader: stackable API", big.contains("fun stackable(v: View)"))
    check("BigHeader: decides with HeaderRules.stackActions", big.contains("HeaderRules.stackActions("))
    check("BigHeader: sub-line words via HeaderRules.words", big.contains("HeaderRules.words(sub)"))
    check("BigHeader: decided once per key (no layout loop)", big.contains("if (key != stackKey)") && big.contains("stackKey = key"))
    // fix46 (review-ux-vc43 UX43-6): the side-by-side trial (arrange(false) then arrange(true) on every key change) moved
    // 「Disconnect all」 out and back and dropped its focus; the decision is now made in the current arrangement
    // (HeaderRules.sideRoom) and the views move only when it flips. Pinned in test/jvm/fix46/Fix46Test.kt.
    check("BigHeader: re-parents only when the decision flips (fix46 UX43-6, was: side-by-side trial first)",
        big.contains("if (want != stacked) arrange(want)") && !big.contains("arrange(false)") && big.contains("HeaderRules.sideRoom("))
    check("BigHeader: the below line sits in the text column under the sub-line",
        big.indexOf("col.addView(subV") in 0 until big.indexOf("col.addView(below"))
    check("BigHeader: title stays one line + heading", big.contains("Ui.oneLine(titleV)") && big.contains("titleV.isAccessibilityHeading = true"))
    check("BigHeader: sub() re-decides when stackables exist", fnBody(big, "fun sub(s: CharSequence?)").contains("requestLayout()"))
    val bar = fnBody(nav, "class AppBar(")
    check("AppBar: titleWrap switch", bar.contains("var titleWrap = true"))
    check("AppBar: decides with HeaderRules.titleLines", bar.contains("HeaderRules.titleLines("))
    check("AppBar: 2 lines only on word breaks (FitRules.wordBreaksOnly)", bar.contains("FitRules.wordBreaksOnly("))
    check("AppBar: the check and the TextView break the same way (simple, no hyphens)",
        count(bar, "BREAK_STRATEGY_SIMPLE") >= 2 && count(bar, "HYPHENATION_FREQUENCY_NONE") >= 2)
    check("AppBar: decided once per key", bar.contains("if (key != wrapKey)") && bar.contains("wrapKey = key"))
    check("AppBar: still one-line sub + heading title", bar.contains("Ui.oneLine(titleV); Ui.oneLine(subV)") && bar.contains("titleV.isAccessibilityHeading = true"))
    val st = read(src, "ui/sessions/SessionsTab.kt")
    check("SessionsTab: Disconnect all is stackable", st.contains("header.stackable(allBtn)"))
    check("SessionsTab: no longer a plain trailing action", !st.contains("header.actions.addView(allBtn)"))
    check("SessionsTab: Disconnect all still destructive-coloured + confirms",
        st.contains("R.string.cl_disconnect_all), R.color.cl_err, Type.BUTTON_SM) { disconnectAll() }") &&
            fnBody(st, "private fun disconnectAll()").contains("destructive = true"))
    check("SessionsTab: shown only with > 1 live session", st.contains("allBtn.visibility = if (live > 1) View.VISIBLE else View.GONE"))
    check("SessionsTab: Settings stays a trailing action", st.contains("header.actions.addView(Controls.iconButton(act, R.drawable.ic_cl_gear"))
    val ws = read(src, "ui/workspace/WorkspaceActivity.kt")
    check("Workspace bar keeps its one-line host title", ws.contains("bar.titleWrap = false"))
}

// ------------------------------------------------------------------------------------------------ 5 search (N-4)
/** HostsTab.connectable without the saved-host name check (the store isn't here): parses + looks like a destination. */
private fun connectableLike(q: String): Boolean {
    if (q.isBlank()) return false
    if (QuickConnect.parse(q) !is QuickConnect.Result.Ok) return false
    return q.contains('@') || q.contains('.') || q.contains(':') || q.startsWith("ssh ")
}

private fun searchCases(src: File) {
    group = "search"
    // Why it lost characters: typed key by key, the query flips connectable at each label-ending '-' (a host label can't end in
    // one) — every flip ran setPill → imeOptions + imm.restartInput while the keyboard was still sending.
    val typed = "consolu@my-ssh-test.example.com"
    var flips = 0; var prev = false
    for (i in 1..typed.length) { val c = connectableLike(typed.substring(0, i)); if (c != prev) flips++; prev = c }
    println("  N-4: '$typed' typed key by key flips connectable $flips times")
    check("the N-4 address flips connectable ≥ 4 times while typed", flips >= 4, "flips=$flips")
    check("the whole N-4 address is connectable", connectableLike(typed))
    val hosts = read(src, "ui/hosts/HostsTab.kt")
    // fix49 (UX45B-2, deliberate pin update): the rule moved to QuickConnect.looksConnectable (full-width folded first);
    // HostsTab.connectable calls it with the saved-name check.
    val qcSrc = read(src, "core/model/QuickConnect.kt")
    check("HostsTab.connectable still = parse Ok + looks (this test mirrors it)",
        fnBody(hosts, "private fun connectable(q: String)").contains("QuickConnect.looksConnectable(q)") &&
            fnBody(qcSrc, "fun looksConnectable(").contains("val looks = f.contains('@') || f.contains('.') || f.contains(':') || f.startsWith(\"ssh \")"))
    val fields = read(src, "ui/kit/Fields.kt")
    val bar = fnBody(fields, "class SearchBar(")
    val pill = fnBody(bar, "private fun setPill(on: Boolean)")
    check("setPill found", pill.length > 200)
    check("setPill: no restartInput (it dropped in-flight IME input)", !pill.contains("restartInput"))
    check("setPill: no imeOptions switch", !pill.contains("imeOptions"))
    check("SearchBar: no restartInput anywhere", !bar.contains("restartInput"))
    eq("SearchBar: imeOptions set once (init, Search)", count(bar, "edit.imeOptions ="), 1)
    check("SearchBar: the one action is Search + no extract UI", bar.contains("edit.imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_EXTRACT_UI"))
    check("SearchBar: Search / Go connect while connectable",
        bar.contains("val go = (id == EditorInfo.IME_ACTION_GO || id == EditorInfo.IME_ACTION_SEARCH) && connectable"))
    check("SearchBar: still one Enter gate (FieldEnter.shared)", bar.contains("FieldEnter.shared.verdict(") && !bar.contains("EnterGate("))
    // fix46 (review-ux-vc43 UX43-2): the keyboard key also needs imeConnects (Hosts: no saved host in the list matches);
    // the pill / 「Connect to …」 row are not gated. Pinned in test/jvm/fix46/Fix46Test.kt.
    check("SearchBar: ACT connects only when connectable (+ fix46 imeConnects), else hides the IME",
        bar.contains("EnterGate.Verdict.ACT -> { if ((go || enter) && connectable && imeConnects(query())) onConnect?.invoke(query()) else hideIme(); true }"))
    check("SearchBar: the text watcher never sets text / selection", !fnBody(bar, "edit.addTextChangedListener(").let { it.contains("setText(") || it.contains("setSelection(") })
    check("SearchBar: still NoAutofillEditText (RC3-14)", bar.contains("val edit: EditText = NoAutofillEditText(ctx)"))
    check("fix41 shapes kept (fitHint, compact chip)", bar.contains("private fun fitHint(): Boolean") &&
        bar.contains("pill.text = if (compactChip) chip.trim().substringBefore(' ') else chip"))
    // The Hosts list rebuild never touches the field (outside listBox; focus restore only on other views).
    val render = fnBody(hosts, "private fun render()")
    check("HostsTab.render: no setText / setSelection on the search field", !render.contains("search.edit.setText") && !render.contains("setSelection"))
}

// ------------------------------------------------------------------------------------------------ 6 duplicate (N-5)
private fun duplicateCases(src: File) {
    group = "duplicate"
    val hosts = read(src, "ui/hosts/HostsTab.kt")
    val dup = fnBody(hosts, "private fun duplicate(h: Host)")
    check("duplicate found", dup.isNotEmpty())
    // The copy overrides only these fields; everything a connection needs is the data-class copy of the original.
    val at = dup.indexOf("h.copy(")
    var depth = 0; var end = -1
    if (at >= 0) for (k in at + 6 until dup.length) {
        when (dup[k]) { '(' -> depth++; ')' -> { depth--; if (depth == 0) { end = k; break } } }
    }
    val call = if (at >= 0 && end > at) dup.substring(at + 7, end) else ""
    val named = Regex("""(?:^|,)\s*(\w+)\s*=""").findAll(call).map { it.groupValues[1] }.toSet()
    eq("duplicate overrides exactly id, name, pinned, lastConnectedAt, auth, createdAt, updatedAt", named,
        setOf("id", "name", "pinned", "lastConnectedAt", "auth", "createdAt", "updatedAt"))
    check("duplicate: a saved password becomes ask-every-time, other auth is kept",
        dup.contains("val auth = if (h.auth is HostAuth.Password) HostAuth.AskEveryTime else h.auth"))
    // Same copy, on a host shaped like the vc42 one (Cloudflare route, separate Access hostname, service token, key, forward).
    fun duplicateOf(h: Host): Host = h.copy(id = "copy-1", name = h.displayName + " copy", pinned = false, lastConnectedAt = null,
        auth = if (h.auth is HostAuth.Password) HostAuth.AskEveryTime else h.auth, createdAt = 0L, updatedAt = 0L)
    val fwd = ForwardSpec("f1", ForwardKind.LOCAL, 18080, "localhost", 8080, "web", autoStart = true)
    val orig = Host(id = "h-1", name = "Bed", hostname = "testbed-alias", port = 22, username = "consolu", pinned = true,
        route = Route.CloudflareAccess("ssh.example.test", AccessAuth.ServiceToken("cf-tok-1")), auth = HostAuth.Key("key-1"),
        tmuxAutoAttach = true, keepAliveSec = 30, lastConnectedAt = 5L, createdAt = 1L, updatedAt = 2L, forwards = listOf(fwd))
    val c = duplicateOf(orig)
    check("copy: new id", c.id != orig.id)
    eq("copy: hostname", c.hostname, orig.hostname)
    eq("copy: port", c.port, orig.port)
    eq("copy: username", c.username, orig.username)
    eq("copy: route (Access hostname + service token ref)", c.route, orig.route)
    eq("copy: key auth", c.auth, orig.auth)
    eq("copy: keep-alive", c.keepAliveSec, orig.keepAliveSec)
    eq("copy: tmux", c.tmuxAutoAttach, orig.tmuxAutoAttach)
    eq("copy: forwards", c.forwards, orig.forwards)
    eq("copy: same known-host binding (route-based, not id-based)", KnownHost.idFor(c), KnownHost.idFor(orig))
    eq("known-host id of an Access route = its Access hostname", KnownHost.idFor(c), "cf:ssh.example.test")
    val browser = orig.copy(route = Route.CloudflareAccess("ssh.example.test", AccessAuth.BrowserSignIn))
    eq("copy: browser sign-in route kept", duplicateOf(browser).route, browser.route)
    val pw = orig.copy(auth = HostAuth.Password("secret-ref-1"))
    eq("copy of a saved-password host asks every time", duplicateOf(pw).auth, HostAuth.AskEveryTime)
    val jump = orig.copy(route = Route.Jump(listOf("hop-a", "hop-b")))
    eq("copy: jump hops kept", duplicateOf(jump).route, jump.route)
    eq("copy of a jump host: same binding", KnownHost.idFor(duplicateOf(jump)), KnownHost.idFor(jump))
    // The connect path reads nothing keyed by the host id: route → transport, token / sign-in by their own keys.
    val net = read(src, "service/NetSshConnector.kt")
    check("transport: Access WebSocket to the route's Access hostname",
        net.contains("is Route.CloudflareAccess -> AccessTransportFactory(route.accessHostname, accessCredential(route))"))
    val reg = read(src, "service/SessionRegistry.kt")
    val accessFor = fnBody(reg, "fun accessFor(route: Route.CloudflareAccess?")
    check("credential: service token by its token ref", accessFor.contains("cf.get(a.tokenRef)"))
    check("credential: browser sign-in by Access hostname", accessFor.contains("cf.browserFor(accessHostname)"))
    check("credential lookup never uses the host id", !accessFor.contains("host.id"))
    check("connect request binds by KnownHost.idFor(host)", reg.contains("ConnectRequest(host, KnownHost.idFor(host), host.effectiveKeepAliveSec(s), attempt = attempt"))
    val stores = read(src, "data/Stores.kt")
    check("HostStore.save stamps only createdAt / updatedAt",
        fnBody(stores, "fun save(host: Host): Host").contains("host.copy(createdAt = if (host.createdAt == 0L) now else host.createdAt, updatedAt = now)"))
}

// ------------------------------------------------------------------------------------------------ 7 segmented (N-1)
private fun segmentedCases(src: File) {
    group = "segmented"
    val c = read(src, "ui/kit/Controls.kt")
    val seg = fnBody(c, "class Segmented(")
    check("segments take the row's height side by side", seg.contains("addView(box, lp(0, MATCH, 1f))"))
    check("no WRAP-height segment left", !seg.contains("addView(box, lp(0, WRAP, 1f))"))
    check("stack() puts WRAP height back (a column never stretches a segment)",
        fnBody(seg, "private fun stack()").contains("it.width = MATCH; it.height = WRAP; it.weight = 0f"))
    check("labels stay centred in their segment", seg.contains("gravity = Gravity.CENTER") && seg.contains("minimumHeight = dp(ctx, 48)"))
    check("fix44 baseline alignment off kept", fnBody(seg, "init {").contains("isBaselineAligned = false"))
    check("fix41 shapes kept", seg.contains("Fit.label(ctx, s.label, Type.Style(13.5f, 600), R.color.cl_text") && seg.contains("private fun stack()"))
}

fun main() {
    val src = File(System.getProperty("fix45.src") ?: "app/src/main/java")
    val test = File(System.getProperty("fix45.test") ?: "test/jvm")
    stackCases()
    wordCases()
    appBarCases()
    headerSrcCases(src)
    searchCases(src)
    duplicateCases(src)
    segmentedCases(src)
    group = "fixtures"
    val nm = Regex("(?i)\\b(example-" + "owner|example-" + "assistant)\\b")
    val left = File(test, "fix45").walkTopDown().filter { it.isFile }.flatMap { f ->
        f.readLines().mapIndexedNotNull { i, l -> if (nm.containsMatchIn(l)) "${f.name}:${i + 1}" else null } }.toList()
    eq("no personal / agent name in test/jvm/fix45", left, emptyList<String>())
    for ((g, n) in groups) println("  $g: ${n[0]} pass, ${n[1]} fail")
    for (f in failures) println("FAIL $f")
    println("Fix45Test: $pass passed, $fail failed")
    if (fail > 0) System.exit(1)
}

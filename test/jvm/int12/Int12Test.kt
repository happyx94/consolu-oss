// Lu Labs — Consolu 1.2, lane int12 (coordinator C31): JVM tests for the four cross-lane REQUESTs + the optional fifth.
// Pure rules (no android.*; tools/int12_test.sh gates that): term/KeyRouting.java (findBarPress), core/cf/AccessHost.kt,
// ui/hosts/HostIdn.kt (connectsAsFor) against core/model, ui/sessions/SessionCardRules.kt; plus the code shapes of the call
// sites, read by path:  -Dint12.src=app/src/main/java
// Groups: o1 · n8 · idn · r2 · ime
package com.lulabs.consolu.int12

import com.lulabs.consolu.core.cf.AccessHost
import com.lulabs.consolu.core.model.AccessAuth
import com.lulabs.consolu.core.model.Host
import com.lulabs.consolu.core.model.QuickConnect
import com.lulabs.consolu.core.model.Route
import com.lulabs.consolu.term.KeyRouting
import com.lulabs.consolu.ui.hosts.HostIdn
import com.lulabs.consolu.ui.sessions.SessionCardRules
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

private fun before(hay: String, a: String, b: String): Boolean {
    val i = hay.indexOf(a); val j = hay.indexOf(b)
    return i >= 0 && j >= 0 && i < j
}

// ------------------------------------------------------------------------------------------------ o1 (misc12 REQUEST 1)
private fun o1Cases(src: File) {
    group = "o1"
    val he = read(src, "ui/hosts/HostEditActivity.kt")
    eq("no call site left on the 3-arg rule", count(he, "SessionCardRules.oldSettingsHint(changed,"), 0)
    eq("two call sites on oldSettingsHintFor", count(he, "SessionCardRules.oldSettingsHintFor(changed,"), 2)
    check("Save & connect: the session was already live", he.contains("s.id in liveBefore && SessionCardRules.oldSettingsHintFor(changed,"))
    check("plain Save: this host's live sessions", he.contains("it.host.id == saved.id && it.isLive && SessionCardRules.oldSettingsHintFor(changed,"))
    for (x in listOf("s", "it")) {
        check("$x: reconnecting = RECONNECTING", he.contains("reconnecting = $x.state == com.lulabs.consolu.service.SessionState.RECONNECTING,"))
        check("$x: attemptUsesOld = connFields(host) != connFields(saved)", he.contains("attemptUsesOld = connFields($x.host) != connFields(saved),"))
        check("$x: retryScheduled = nextRetryAtMs != null", he.contains("retryScheduled = $x.nextRetryAtMs != null)"))
        check("$x: connected / connecting kept", he.contains("connected = $x.state == com.lulabs.consolu.service.SessionState.CONNECTED,") &&
            he.contains("connecting = $x.state == com.lulabs.consolu.service.SessionState.CONNECTING,"))
    }
    check("connFields helper unchanged", he.contains("private fun connFields(h: Host) = SessionCardRules.ConnFields(h.hostname, h.port, h.username, h.route, h.auth)"))
    check("note + Reconnect path unchanged (connectAndOpen) / UX43-7 note", he.contains("flow.connectAndOpen(saved) { s ->") &&
        he.contains("if (running) HostUndo.noteOnReturn(getString(R.string.p11a_saved_old_settings))"))
    // the rule, as the call sites feed it (D4 scenario: auto-reconnecting on old fields, no timer → note)
    eq("D4: RECONNECTING, attempt on old fields, no timer → note", SessionCardRules.oldSettingsHintFor(true, false, false, true, true, false), true)
    eq("RECONNECTING, waiting on the retry timer → no note", SessionCardRules.oldSettingsHintFor(true, false, false, true, true, true), false)
    eq("RECONNECTING, attempt already on the new fields → no note", SessionCardRules.oldSettingsHintFor(true, false, false, true, false, false), false)
    eq("CONNECTED changed → note (as before)", SessionCardRules.oldSettingsHintFor(true, true, false, false, false, true), true)
    eq("unchanged → never", SessionCardRules.oldSettingsHintFor(false, true, true, true, true, false), false)
}

// ------------------------------------------------------------------------------------------------ n8 (term12 REQUEST 2)
private const val ENTER = 66
private const val NUMPAD_ENTER = 160
private const val SPACE = 62
private const val DPAD_CENTER = 23

private fun n8Cases(src: File) {
    group = "n8"
    fun press(k: Int, sys: Boolean = false, ctrl: Boolean = false, alt: Boolean = false, meta: Boolean = false,
              overlay: Boolean = false, inBar: Boolean = true, text: Boolean = false) =
        KeyRouting.findBarPress(sys, k, ctrl, alt, meta, overlay, inBar, text)
    for (k in listOf(ENTER, NUMPAD_ENTER, SPACE, DPAD_CENTER)) check("bar button + key $k → press", press(k))
    for (k in listOf(61 /* Tab */, 29 /* A */, 19, 20, 21, 22 /* arrows */, 111 /* Esc */, 67 /* Del */, 4 /* Back */, 92, 93))
        check("key $k → not a press (routing unchanged)", !press(k))
    check("the query field keeps its own Enter", !press(ENTER, text = true))
    check("focus outside the bar → unchanged", !press(ENTER, inBar = false) && !press(SPACE, inBar = false))
    check("a sheet / dialog on top → unchanged", !press(ENTER, overlay = true))
    check("system key → unchanged", !press(DPAD_CENTER, sys = true))
    check("Ctrl / Alt / Meta held → not a press", !press(ENTER, ctrl = true) && !press(SPACE, alt = true) && !press(ENTER, meta = true))
    // exhaustive: 4 keys × 2^7 flag combinations; true exactly when !sys && !overlay && inBar && !text && no ctrl/alt/meta
    var n = 0; var bad = 0
    for (k in listOf(ENTER, NUMPAD_ENTER, SPACE, DPAD_CENTER, 61, 29)) for (bits in 0 until 128) {
        val sys = bits and 1 != 0; val ctrl = bits and 2 != 0; val alt = bits and 4 != 0; val meta = bits and 8 != 0
        val ov = bits and 16 != 0; val inBar = bits and 32 != 0; val text = bits and 64 != 0
        val want = k in listOf(ENTER, NUMPAD_ENTER, SPACE, DPAD_CENTER) && !sys && !ov && inBar && !text && !ctrl && !alt && !meta
        n++; if (KeyRouting.findBarPress(sys, k, ctrl, alt, meta, ov, inBar, text) != want) bad++
    }
    eq("exhaustive 768 combinations: mismatches", bad, 0); eq("combinations", n, 768)
    eq("the constants are Android's KeyEvent codes", listOf(KeyRouting.KEYCODE_ENTER, KeyRouting.KEYCODE_NUMPAD_ENTER, KeyRouting.KEYCODE_SPACE,
        KeyRouting.KEYCODE_DPAD_CENTER), listOf(66, 160, 62, 23))
    // route() itself is unchanged: a non-text, non-terminal focus (a bar button) still sends other keys to the shell
    eq("route(): bar button + a typing key → TO_TERMINAL (unchanged)",
        KeyRouting.route(false, KeyRouting.KIND_OTHER, true, 0, true, false, true, false, false, false), KeyRouting.TO_TERMINAL)
    // wiring
    val ws = read(src, "ui/workspace/WorkspaceActivity.kt")
    val call = "if (KeyRouting.findBarPress(event.isSystem, event.keyCode, event.isCtrlPressed, event.isAltPressed,"
    eq("one findBarPress call", count(ws, "KeyRouting.findBarPress("), 1)
    check("findBarPress before the TO_TERMINAL route", before(ws, call, "when (KeyRouting.route(event.isSystem, kind, down, event.repeatCount, terminalReady(),"))
    check("findBarPress after the session chords", before(ws, "KeyRouting.SESSION_NEXT -> { upLatch.arm(event.keyCode); stepSession(+1); return true }", call))
    check("in-bar test: not the terminal + TerminalScreen.isInSearchBar", ws.contains("stage.hasOverlay(), f != null && f !== tv && term.isInSearchBar(f),"))
    val arm = ws.substringAfter(call, "").take(700)
    check("down: release latched, first press clicks", arm.contains("upLatch.arm(event.keyCode)") && arm.contains("if (event.repeatCount == 0) f?.performClick()"))
    check("consumed (never reaches the shell)", arm.contains("return true"))
    val ts = read(src, "term/TerminalScreen.java")
    check("TerminalScreen.isInSearchBar walks parents to mSearchBar", ts.contains("public boolean isInSearchBar(android.view.View v)") &&
        ts.contains("if (p == mSearchBar) return true;") && ts.contains("if (!mSearchOpen || v == null) return false;"))
    check("KeyRouting stays android-free", !read(src, "term/KeyRouting.java").contains("import android."))
}

// ------------------------------------------------------------------------------------------------ idn (host12 R-1)
private fun idnCases(src: File) {
    group = "idn"
    eq("例子.台灣 → punycode", AccessHost.ascii("例子.台灣"), "xn--fsqu00a.xn--kpry57d")
    eq("mixed case + trailing dot + spaces (IDN)", AccessHost.ascii(" 例子.台灣. "), "xn--fsqu00a.xn--kpry57d")
    eq("ASCII passthrough (old normalisation)", AccessHost.ascii(" SSH.Example.COM. "), "ssh.example.com")
    eq("ASCII already lower", AccessHost.ascii("consolu-ssh-test.example.org"), "consolu-ssh-test.example.org")
    eq("ASCII multiple trailing dots (as before)", AccessHost.ascii("a.example.."), "a.example")
    eq("punycode input unchanged", AccessHost.ascii("xn--fsqu00a.xn--kpry57d"), "xn--fsqu00a.xn--kpry57d")
    eq("idempotent", AccessHost.ascii(AccessHost.ascii("Bücher.例子.台灣")), AccessHost.ascii("Bücher.例子.台灣"))
    eq("German IDN", AccessHost.ascii("Bücher.example"), "xn--bcher-kva.example")
    for (h in listOf("例子.台灣", "Bücher.example", "ssh.example.com", "SSH.Example.COM", "例子.台灣.", "xn--fsqu00a.xn--kpry57d"))
        eq("agrees with QuickConnect.toAsciiHost: $h", AccessHost.ascii(h), QuickConnect.toAsciiHost(h))
    // 1.2 fix52 (sec-vc47 SHOULD-1): '_' stays a Direct / Jump SSH name only; the Access wire name is strict.
    eq("fix52: underscore → QuickConnect keeps it, AccessHost refuses it", listOf(QuickConnect.toAsciiHost("a-b_c.example.org"),
        AccessHost.asciiOrNull("a-b_c.example.org")), listOf("a-b_c.example.org", null))
    // wiring
    val f = read(src, "core/cf/AccessTransportFactory.kt")
    check("factory: host = accessWireHost(hostname) (fix52: strict, AccessHostRejected)", f.contains("val host = accessWireHost(hostname)"))
    check("factory: wss URI + classifier from that host", f.contains("URI(\"wss\", host, \"/\", null)") && f.contains("AccessClassifier.classify(e.response, host, cred)"))
    val l = read(src, "core/cf/AccessLogin.kt")
    eq("login: begin + verifyAtEdge + loginUrl use accessWireHost", count(l, "accessWireHost(hostname)"), 3)
    for (fn in listOf(f, l)) check("no old Unicode-keeping normalisation left", !fn.contains("hostname.trim().trimEnd('.').lowercase()"))
    val ah = read(src, "core/cf/AccessHost.kt")
    check("AccessHost: java.net.IDN, no core/model or android import", ah.contains("import java.net.IDN") && !ah.contains("import com.lulabs.consolu.core.model") &&
        !ah.contains("import android."))
    val web = read(src, "ui/connect/ConnectScreens.kt")
    check("in-app WebView sign-in: URL + cookie on the ASCII host (fix52: null → cancel, nothing loaded)",
        web.contains("private val wireHost: String? = com.lulabs.consolu.core.cf.AccessHost.asciiOrNull(hostname)") &&
        web.contains("if (wireHost == null) { onCancel(); return }") &&
        web.contains("w.loadUrl(\"https://\$wireHost/\")") && web.contains("cm.getCookie(\"https://\$host\")"))
    check("in-app WebView sign-in: titles keep the typed name", count(web, "R.string.cl_cf_web_sub, hostname)") == 2)
}

// ------------------------------------------------------------------------------------------------ r2 (host12 R-2)
private fun host(hostname: String, route: Route = Route.Direct) = Host(id = "h", name = "", hostname = hostname, username = "ops", route = route)

private fun r2Cases(src: File) {
    group = "r2"
    eq("Direct IDN → caption", HostIdn.connectsAsFor(host("例子.台灣")), "xn--fsqu00a.xn--kpry57d")
    eq("Jump IDN → caption", HostIdn.connectsAsFor(host("例子.台灣", Route.Jump(listOf("h2")))), "xn--fsqu00a.xn--kpry57d")
    // 1.2 fix52 (sec-vc47 MUST-1): Access hosts get their Access hostname's caption (what the sign-in + token go to).
    eq("Access route, ASCII Access hostname → none",
        HostIdn.connectsAsFor(host("例子.台灣", Route.CloudflareAccess("ssh.example.com", AccessAuth.BrowserSignIn))), null)
    eq("Access route, IDN Access hostname → its caption",
        HostIdn.connectsAsFor(host("ssh.example.com", Route.CloudflareAccess("例子.台灣", AccessAuth.BrowserSignIn))), "xn--fsqu00a.xn--kpry57d")
    eq("ASCII → none", HostIdn.connectsAsFor(host("ssh.example.com")), null)
    eq("IP → none", HostIdn.connectsAsFor(host("10.0.0.12")), null)
    eq("same as the editor's rule", HostIdn.connectsAsFor(host("Bücher.example")), HostIdn.connectsAs("Bücher.example"))
    val cf = read(src, "ui/connect/ConnectFlow.kt")
    eq("two sheets use idnCaption", count(cf, "val idn = idnCaption(host)"), 2)
    check("user-name sheet: address + caption", cf.contains("sh.header(act.getString(R.string.cl_field_user), joinLines(Fmt.address(host), idn))"))
    check("password sheet: hop, address, caption, prompt in order",
        cf.contains("joinLines(hopLine(p), Fmt.address(host).takeIf { it != host.displayName }, idn, cleanPrompt(p.prompt))"))
    eq("TalkBack text cleaned on both", count(cf, "if (idn != null) cleanSubA11y(hdr)"), 2)
    check("caption: the editor's string + mono span on the value only", cf.contains("act.getString(R.string.fx52_idn_connects_as, shown)") &&
        cf.contains("android.text.style.TypefaceSpan(Ui.mono(act)), at, at + shown.length"))
    check("caption: break marks only in the display text", cf.contains("BreakText.shown(idn)") && cf.contains("BreakText.clean(t)"))
    check("no new string resource needed (fx52_idn_connects_as reused)", !cf.contains("R.string.fx54_"))
}

// ------------------------------------------------------------------------------------------------ ime (term12 REQUEST 3)
private fun imeCases(src: File) {
    group = "ime"
    val m = read(src, "ui/common/Menus.kt")
    check("MenuItem.opensTextField defaults to false (opt-in)", m.contains("val opensTextField: Boolean = false,"))
    check("tap: keep the keyboard only for that row, then dismiss + onTap",
        m.contains("if (it.enabled) { if (it.opensTextField) sh.keepImeOnDismiss(); sh.dismiss(); it.onTap() } else it.onDisabled?.invoke()"))
    val s = read(src, "ui/kit/Stage.kt")
    check("Overlay.dismiss: one-shot skip, else hideIme as before", s.contains("if (keepImeOnce) keepImeOnce = false else hideIme()"))
    check("keepImeOnDismiss sets the one-shot flag", s.contains("fun keepImeOnDismiss() { keepImeOnce = true }"))
    eq("hideIme(): the dismiss call + its definition only (nothing else changed)", count(s, "hideIme()"), 2)
    val ws = read(src, "ui/workspace/WorkspaceActivity.kt")
    eq("only ⋮ › Search opts in", count(ws, "opensTextField = true"), 1)
    check("⋮ › Search opts in", ws.contains("getString(R.string.p11t_menu_search), opensTextField = true) { term.openSearch(null) }"))
}

fun main() {
    val src = File(System.getProperty("int12.src") ?: "app/src/main/java")
    val all = listOf(::o1Cases, ::n8Cases, ::idnCases, ::r2Cases, ::imeCases)
    for (c in all) try { c(src) } catch (t: Throwable) { check("group threw", false, t.toString()) }
    for ((g, v) in groups) println("  $g: ${v[0]} pass, ${v[1]} fail")
    for (f in failures) println("FAIL $f")
    println("INT12 TEST: $pass pass, $fail fail")
    if (fail > 0) System.exit(1)
}

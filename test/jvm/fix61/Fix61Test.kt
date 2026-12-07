// Lu Labs — Consolu 1.2.8, lane fix61 (C41-B) + fix62 (C41-C, rev-vc55 fixes): JVM tests for the vc54 follow-ups.
// Pure rules (no android.*; tools/fix61_test.sh gates that): term/KeyRouting.java (javac), ui/hosts/HostIdn.kt,
// HostText.kt, BreakText.kt, core/model (QuickConnect for HostIdn); plus the code shapes of the Android call sites and the
// strings, read by path:  -Dfix61.src=app/src/main/java  -Dfix61.res=app/src/main/res  -Dfix61.root=<repo>
// Groups: zh (1, 2) · chrome (3) · hint (4) · invisible + idn (5) · snack (6) · nits (8) · strings · fix63 (C41-D, rev-vc55b
// SHOULD-1 held-key repeats + NIT-3..6; also compiles term/KeyFocus.java for UpLatch)
package com.lulabs.consolu.fix61

import com.lulabs.consolu.core.model.AccessAuth
import com.lulabs.consolu.core.model.Host
import com.lulabs.consolu.core.model.HostField
import com.lulabs.consolu.core.model.ParseErrorCode
import com.lulabs.consolu.core.model.QuickConnect
import com.lulabs.consolu.core.model.Route
import com.lulabs.consolu.term.KeyFocus
import com.lulabs.consolu.term.KeyRouting
import com.lulabs.consolu.ui.hosts.BreakText
import com.lulabs.consolu.ui.hosts.HostIdn
import com.lulabs.consolu.ui.hosts.HostText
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

private fun fnBody(text: String, sig: String): String {
    val s = text.indexOf(sig); if (s < 0) return ""
    val open = text.indexOf('{', s); if (open < 0) return ""
    var depth = 0; var i = open
    while (i < text.length) {
        val ch = text[i]
        if (ch == '{') depth++ else if (ch == '}' && --depth == 0) return text.substring(s, i + 1)
        i++
    }
    return text.substring(s)
}

/** name → value for every <string> in the res dir [dir] (values or values-zh-rTW), all files. */
private fun strings(dir: File): Map<String, String> {
    val out = HashMap<String, String>()
    val re = Regex("<string name=\"([^\"]+)\"[^>]*>(.*?)</string>", RegexOption.DOT_MATCHES_ALL)
    dir.listFiles { f -> f.name.endsWith(".xml") }?.forEach { f -> for (m in re.findAll(f.readText())) out[m.groupValues[1]] = m.groupValues[2] }
    return out
}

private fun fmt(s: String, vararg a: Any): String = String.format(s.replace("%1\$s", "%s").replace("%1\$d", "%d"), *a)

// ------------------------------------------------------------------------------------------------ 1, 2 zh strings
private fun zhCases(res: File, src: File) {
    group = "zh"
    val zh = strings(File(res, "values-zh-rTW")); val en = strings(File(res, "values"))
    val rin = zh.getValue("cl_reconnect_in")
    for (n in listOf(0, 5, 59)) {
        val span = fmt(zh.getValue("cl_dur_s"), n)
        val line = fmt(rin, span)
        eq("zh reconnect $n s reads without a space before 後", line, "重新連線中・$n 秒後再試")
    }
    eq("zh reconnect 5 min", fmt(rin, fmt(zh.getValue("cl_dur_min"), 5)), "重新連線中・5 分鐘後再試")
    check("no ' 後' in cl_reconnect_in", !rin.contains(" 後"))
    eq("EN unchanged", en.getValue("cl_reconnect_in"), "Reconnecting · next try in %s")
    val div = zh.getValue("term_reconnected_divider")
    eq("zh divider = ── + p10h_ws_reconnected_shell + ──", div, "── " + zh.getValue("p10h_ws_reconnected_shell") + " ──")
    check("zh divider translated (not the EN text)", div != en.getValue("term_reconnected_divider") && div.contains("已重新連線"))
    val ts = read(src, "ui/workspace/TermSessions.kt")
    val inst = fnBody(ts, "fun install(ctx: Context)")
    // 1.2.11 fix67 (C44-B): the copy-at-create wiring is replaced by a source term asks each time it writes a divider
    // (test/jvm/fix67 covers the behaviour); this pin now follows the new wiring.
    val set = inst.indexOf("TermStore.setReconnectDividerSource {")
    val early = inst.indexOf("if (sm != null) return")
    check("divider source set on every install, before the once-per-process return", set > 0 && early > set, "set=$set early=$early")
    check("install is still called from the workspace", read(src, "ui/workspace/WorkspaceActivity.kt").contains("TermSessions.install(this)"))
}

// ------------------------------------------------------------------------------------------------ 3 chrome return
private fun chromeCases(src: File) {
    group = "chrome"
    eq("key exit, origin in the bar, usable → back to it", KeyRouting.chromeReturnToOrigin(true, true, true), true)
    eq("non-key exit → terminal", KeyRouting.chromeReturnToOrigin(false, true, true), false)
    eq("origin outside the bar (terminal / card) → terminal", KeyRouting.chromeReturnToOrigin(true, false, true), false)
    eq("origin gone / hidden / not focusable → terminal", KeyRouting.chromeReturnToOrigin(true, true, false), false)
    val ws = read(src, "ui/workspace/WorkspaceActivity.kt")
    val enter = fnBody(ws, "private fun enterChrome(forward: Boolean, chord: String)")
    val iOrigin = enter.indexOf("if (!chromeMode) chromeOrigin = currentFocus?.takeIf { it !== term.terminalView }")
    val iMode = enter.indexOf("chromeMode = true")
    check("origin captured before chrome mode starts (never the terminal)", iOrigin in 0 until iMode, "origin=$iOrigin mode=$iMode")
    val exit = fnBody(ws, "private fun exitChrome(focusTerminal: Boolean, reason: Int, cause: String? = null)")
    check("every exit forgets the origin", exit.contains("chromeOrigin = null"))
    // fix62 (rev-vc55 NIT-2): the automatic exit in updateFocusPolicy forgets it too
    val ufp = fnBody(ws, "private fun updateFocusPolicy()")
    check("auto exit (not ready / sheet) forgets the origin (fix62 NIT-2)",
        ufp.indexOf("chromeOrigin = null") in ufp.indexOf("chromeMode = false") until ufp.indexOf("chromeImeExit("))
    check("rule via KeyRouting.chromeReturnToOrigin with EXIT_KEY / EXIT_FAILED + isInSearchBar (fix62 NIT-3)",
        exit.contains("val keyExit = reason == ChromeIme.EXIT_KEY || reason == ChromeIme.EXIT_FAILED") &&
        exit.contains("KeyRouting.chromeReturnToOrigin(keyExit, term.isInSearchBar(origin),"))
    check("bar return works in touch mode via focusTouchSafe (fix62 SHOULD-2)", exit.contains("val backOk = toOrigin && focusTouchSafe(origin!!)"))
    val fts = fnBody(ws, "private fun focusTouchSafe(v: View): Boolean")
    check("focusTouchSafe grants focusable-in-touch-mode for one request, then restores",
        fts.contains("if (!window.decorView.isInTouchMode || v.isFocusableInTouchMode) return v.requestFocus()") &&
        fts.indexOf("v.isFocusableInTouchMode = true") in 0 until fts.indexOf("val ok = v.requestFocus()") &&
        fts.indexOf("v.isFocusableInTouchMode = false") > fts.indexOf("val ok = v.requestFocus()"))
    check("one chrome/return log line per key exit (fix62 SHOULD-3 / NIT-1)",
        exit.contains("if (keyExit) Log.i(KeyFocus.LOG_TAG, KeyRouting.chromeReturnLine("))
    check("key seq recorded at the return (fix62 SHOULD-4)", exit.contains("if (backOk) { chromeExitKeySeq = keyDownSeq; chromeReturnCheck(origin!!) }"))
    check("terminal fallback when the origin can't take focus", exit.contains("if (focusTerminal && terminalReady() && !backOk) term.terminalView"))
    check("grant released + terminal focusable before the focus move",
        exit.indexOf("chromeGrant.release(fitmAccess)") in 0 until exit.indexOf("val backOk"))
    check("no keyboard re-show for the terminal when back on a bar control",
        exit.contains("chromeImeExit(if (backOk) ChromeIme.EXIT_FOCUS else reason, cause)"))
    val chk = fnBody(ws, "private fun chromeReturnCheck(origin: View)")
    check("one-frame re-check via KeyRouting.chromeReturnRecheck with keySince (fix62 SHOULD-4)",
        chk.contains("val keySince = keyDownSeq != chromeExitKeySeq") &&
        chk.contains("KeyRouting.chromeReturnRecheck(chromeMode, stage.hasOverlay(), terminalReady(), keySince, now === origin,") &&
        chk.contains("val ok = if (go) focusTouchSafe(origin) else null") && chk.contains("chrome/return-check origin="))
    check("key DOWNs counted in both dispatch paths", ws.contains("else { noteKeyDown(event); routeKey(event, preIme = false)") &&
        ws.contains("else { noteKeyDown(event); preImeKey(event)"))
    check("Esc diag logs where focus landed, not always the terminal (fix62 NIT-1)",
        ws.contains("keyDiag(\"chrome\", KeyFocus.chordName(kind) ?: \"?\", KeyRouting.EXIT_CHROME, touchBefore, landed, landed?.isFocused)"))
    // fix62 (rev-vc55 SHOULD-4): the re-check truth table
    eq("recheck: focus dropped, no key since → reassert", KeyRouting.chromeReturnRecheck(false, false, true, false, false, true, true, false), true)
    eq("recheck: focus on another bar control, no key since → reassert", KeyRouting.chromeReturnRecheck(false, false, true, false, false, true, false, true), true)
    eq("recheck: a key since the exit (Esc → Tab) → leave it", KeyRouting.chromeReturnRecheck(false, false, true, true, false, true, false, true), false)
    eq("recheck: a key since, focus dropped → leave it", KeyRouting.chromeReturnRecheck(false, false, true, true, false, true, true, false), false)
    eq("recheck: already on the origin → nothing", KeyRouting.chromeReturnRecheck(false, false, true, false, true, true, false, true), false)
    eq("recheck: focus on the terminal / elsewhere → nothing", KeyRouting.chromeReturnRecheck(false, false, true, false, false, true, false, false), false)
    eq("recheck: chrome mode back on → nothing", KeyRouting.chromeReturnRecheck(true, false, true, false, false, true, true, false), false)
    eq("recheck: sheet up → nothing", KeyRouting.chromeReturnRecheck(false, true, true, false, false, true, true, false), false)
    eq("recheck: terminal not ready → nothing", KeyRouting.chromeReturnRecheck(false, false, false, false, false, true, true, false), false)
    eq("recheck: origin hidden → nothing", KeyRouting.chromeReturnRecheck(false, false, true, false, false, false, true, false), false)
    eq("return line", KeyRouting.chromeReturnLine("KEY", "bar/ImageButton#close@0", true, true, true, "bar/ImageButton#close@0", true),
        "chrome/return reason=KEY origin=bar/ImageButton#close@0 toOrigin=true ok=true touch=true focus=bar/ImageButton#close@0 focused=true")
    eq("return line, no origin", KeyRouting.chromeReturnLine("KEY", null, false, false, false, null, false),
        "chrome/return reason=KEY origin=none toOrigin=false ok=false touch=false focus=none focused=false")
    eq("same DOWN seen twice → same sig", KeyRouting.keyDownSig(100, 105, 61, 0), KeyRouting.keyDownSig(100, 105, 61, 0))
    check("next DOWN → new sig", KeyRouting.keyDownSig(100, 105, 111, 0) != KeyRouting.keyDownSig(110, 112, 61, 0))
    check("auto-repeat DOWN → new sig", KeyRouting.keyDownSig(100, 150, 61, 1) != KeyRouting.keyDownSig(100, 105, 61, 0))
    check("EXIT_CHROME branch still exits with EXIT_KEY", ws.contains("exitChrome(focusTerminal = true, reason = ChromeIme.EXIT_KEY, cause = KeyFocus.chordName(kind))"))
}

// ------------------------------------------------------------------------------------------------ 4 Client ID hint
private fun hintCases(src: File) {
    group = "hint"
    val g = "xxxx.access"
    eq("New token → generic", HostText.clientIdHint(null, false, g), g)
    eq("New token never gets another token's prefix", HostText.clientIdHint("1017d554…", false, g), g)
    eq("picked token → its own prefix", HostText.clientIdHint("1017d554…", true, g), "1017d554…")
    eq("picked token without a hint → generic", HostText.clientIdHint(" ", true, g), g)
    val act = read(src, "ui/hosts/HostEditActivity.kt")
    val rc = fnBody(act, "private fun renderCf()")
    check("hint set on every render via the pure rule",
        rc.contains("cfId.hint(HostText.clientIdHint(existing?.clientIdHint, existing != null, getString(R.string.cl_cf_client_id_hint)))"))
    check("old one-way hint gone", !act.contains("if (existing != null && cfId.value.isEmpty()) cfId.hint("))
}

// ------------------------------------------------------------------------------------------------ 5 invisible chars + IDN
private fun invisibleCases(src: File) {
    group = "invisible"
    // fix62 (rev-vc55 MUST-1 / SHOULD-1): only the set every IDNA version deletes the same way is stripped.
    eq("ZWSP stripped", HostText.stripInvisible("db01.\u200Bprod.example"), "db01.prod.example")
    eq("BOM / word joiner / soft hyphen / U+180E stripped", HostText.stripInvisible("\uFEFFho\u2060st\u00AD\u180E"), "host")
    eq("ZWNJ / ZWJ kept (refused later as IDN_AMBIGUOUS)", HostText.stripInvisible("a\u200Cb\u200D.example"), "a\u200Cb\u200D.example")
    eq("bidi controls kept (refused later)", HostText.stripInvisible("\u202Emoc.elgoog\u2066\u200E"), "\u202Emoc.elgoog\u2066\u200E")
    eq("clean text comes back equal", HostText.stripInvisible("ssh.example.com"), "ssh.example.com")
    val clean = "ssh.example.com"
    check("clean text comes back as the same object", HostText.stripInvisible(clean) === clean)
    eq("null → empty", HostText.stripInvisible(null), "")
    eq("IDN kept", HostText.stripInvisible("例子.台灣"), "例子.台灣")
    eq("emoji / CJK untouched", HostText.stripInvisible("台北-01"), "台北-01")
    for (c in listOf('\u200B', '\u2060', '\u2061', '\u2064', '\uFEFF', '\u180E', '\u00AD'))
        check("stripped U+%04X".format(c.code), HostText.isInvisible(c))
    for (c in listOf('\u200C', '\u200D', '\u200E', '\u200F', '\u202A', '\u202E', '\u2066', '\u2069'))
        check("not stripped U+%04X".format(c.code), !HostText.isInvisible(c))
    for (c in listOf('\u200E', '\u200F', '\u202A', '\u202B', '\u202C', '\u202D', '\u202E', '\u2066', '\u2067', '\u2068', '\u2069'))
        check("bidi control U+%04X".format(c.code), HostIdn.isBidiControl(c))
    for (c in listOf('a', '.', '-', '_', ' ', '例', '\u00A0', '\u2010', '\u200C')) {
        check("visible / other U+%04X".format(c.code), !HostText.isInvisible(c)) // fix63 (rev-vc55b NIT-5): a real check
        check("not bidi U+%04X".format(c.code), !HostIdn.isBidiControl(c))
    }
    // MUST-1 pin: the stripped set and fix52's ambiguous set never both claim ZWNJ / ZWJ
    for (cp in listOf(0x200C, 0x200D)) check("U+%04X: ambiguous, never stripped".format(cp),
        QuickConnect.idnAmbiguousCodePoint(cp) && !HostIdn.isInvisible(cp.toChar()))
    // every stripped char is one IDNA2003 also drops / refuses, so stripping can't pick another server
    for (c in listOf('\u200B', '\u2060', '\u2061', '\u2062', '\u2063', '\u2064', '\uFEFF', '\u00AD'))
        check("stripped U+%04X is in fix52's silently-dropped set".format(c.code), QuickConnect.idnAmbiguousCodePoint(c.code))
    // MUST-1: saving a\u200Cb.example is still refused — address and Access hostname
    val zw = HostText.stripInvisible("a\u200Cb.example").trim()
    val hz = Host(id = "h", name = "", hostname = zw, username = "u",
        route = Route.CloudflareAccess(zw, AccessAuth.BrowserSignIn)).validate()
    eq("ZWNJ address refused as IDN_AMBIGUOUS", hz.firstOrNull { it.field == HostField.HOSTNAME }?.error?.code, ParseErrorCode.IDN_AMBIGUOUS)
    eq("ZWNJ Access hostname refused as IDN_AMBIGUOUS", hz.firstOrNull { it.field == HostField.ACCESS_HOSTNAME }?.error?.code, ParseErrorCode.IDN_AMBIGUOUS)
    val zj = HostText.stripInvisible("a\u200Db.example").trim()
    eq("ZWJ address refused as IDN_AMBIGUOUS", (QuickConnect.validateHostname(zj) as? QuickConnect.Result.Err)?.error?.code, ParseErrorCode.IDN_AMBIGUOUS)
    // SHOULD-1: a bidi override in an address / Access hostname is refused (as base), never stripped to another name
    val bd0 = HostText.stripInvisible("\u202Emoc.elgoog").trim()
    val hb = Host(id = "h", name = "", hostname = bd0, username = "u", route = Route.CloudflareAccess(bd0, AccessAuth.BrowserSignIn)).validate()
    check("RLO address refused", hb.any { it.field == HostField.HOSTNAME }, hb.toString())
    check("RLO Access hostname refused", hb.any { it.field == HostField.ACCESS_HOSTNAME }, hb.toString())
    for (c in listOf('\u200E', '\u200F', '\u202A', '\u202E', '\u2066', '\u2069'))
        check("bidi U+%04X in an address refused".format(c.code), QuickConnect.validateHostname(HostText.stripInvisible("ssh${c}.example.com")) is QuickConnect.Result.Err)
    check("user name with a bidi control flagged", HostText.hasBidiControl("ro\u202Eot") && HostText.hasBidiControl("\u2066a") && !HostText.hasBidiControl("root") && !HostText.hasBidiControl(null))
    // harmless ones: the address saves as the clean name
    check("ZWSP address saves clean", QuickConnect.validateHostname(HostText.stripInvisible("db01.\u200Bexample.com")) is QuickConnect.Result.Ok)
    // write-back helper: indexes highest first, deleting in that order gives the saved text
    eq("invisibleAt highest first", HostText.invisibleAt("a\u200Bb\uFEFFc\u200C"), listOf(3, 1))
    val sb = StringBuilder("a\u200Bb\uFEFFc\u200C"); for (i in HostText.invisibleAt(sb)) sb.deleteCharAt(i)
    eq("field after write-back = saved text", sb.toString(), HostText.stripInvisible("a\u200Bb\uFEFFc\u200C"))
    eq("invisibleAt clean → empty", HostText.invisibleAt("ssh.example.com"), emptyList<Int>())
    eq("caption: pasted ZWSP in an ASCII host → no caption", HostIdn.connectsAs("db01.\u200Bexample.com"), null)
    eq("caption: IDN with a ZWSP → its punycode", HostIdn.connectsAs("例子\u200B.台灣"), "xn--fsqu00a.xn--kpry57d")
    eq("caption: ZWNJ name → none (refused)", HostIdn.connectsAs("a\u200Cb.example"), null)
    val act = read(src, "ui/hosts/HostEditActivity.kt")
    val bd = fnBody(act, "private fun buildDraft(strict: Boolean)")
    check("address stripped on save", bd.contains("val hn = HostText.stripInvisible(address.value).trim()"))
    check("user stripped on save", bd.contains("username = HostText.stripInvisible(user.value).trim()"))
    check("Access hostname stripped", act.contains("private fun accessHostDraft(): String = HostText.stripInvisible(cfHost.value).trim().ifEmpty { HostText.stripInvisible(address.value).trim() }"))
    val cl = fnBody(act, "private fun cleanNameFields()")
    check("write-back deletes in place from address / user / Access hostname", cl.contains("listOf(address, user, cfHost)") &&
        cl.contains("for (r in runs) e.delete(r[0], r[1])") && cl.contains("val runs = HostText.invisibleRuns(e)")) // 1.2.9 fix64: one delete per run
    val sv = fnBody(act, "private fun save(connect: Boolean = false)")
    check("save writes back before building the draft", sv.indexOf("cleanNameFields()") in 0 until sv.indexOf("val d = buildDraft(strict = true)"))
    val rt = fnBody(act, "private fun runTest()")
    check("test writes back before building the draft", rt.indexOf("if (!jumpTest) cleanNameFields()") in 0 until rt.indexOf("buildDraft(strict = false)"))
    // 1.2.9 fix64: the bidi refusal moved into core (Host.validate → QuickConnect.validateUsername, USER_HIDDEN_MARK);
    // the editor keeps only its one-tap fix (Fix64Test pins both).
    check("user bidi refused (core USER_HIDDEN_MARK) + editor fix-it", sv.contains("val userMarks = user in errors && HostText.hasBidiControl(user.value)") &&
        QuickConnect.validateUsername("ro\u202Eot", true)?.code == ParseErrorCode.USER_HIDDEN_MARK)
    check("blank address check uses the cleaned text (fix62 NIT-6)", sv.contains("if (HostText.stripInvisible(address.value).isBlank()) errors[address]"))
    check("blank Access hostname check uses the cleaned text (fix62 NIT-6)", sv.contains("HostField.ACCESS_HOSTNAME -> if (HostText.stripInvisible(cfHost.value).isBlank()) address else cfHost"))

    group = "idn"
    val s = BreakText.shown("xn--fsqu00a.xn--kpry57d")
    eq("punycode breaks only after the dot", s, "xn--fsqu00a.\u200Bxn--kpry57d")
    eq("idempotent", BreakText.shown(s), s)
    eq("clean = punycode", BreakText.clean(s), "xn--fsqu00a.xn--kpry57d")
    eq("mixed A-label with its own '-' delimiter keeps it whole", BreakText.shown("xn--bcher-kva.example.org"), "xn--bcher-kva.\u200Bexample.\u200Borg")
    eq("upper-case XN-- too", BreakText.shown("XN--FSQU00A.XN--KPRY57D"), "XN--FSQU00A.\u200BXN--KPRY57D")
    eq("ordinary hyphenated labels still break", BreakText.shown("build-runner-07.eu-west"), "build-\u200Brunner-\u200B07.\u200Beu-\u200Bwest")
    eq("a label merely containing xn-- later isn't an A-label", BreakText.shown("abc-xn--def.example"), "abc-\u200Bxn--\u200Bdef.\u200Bexample")
    // the IDN caption itself: "Connects to" (ux-vc47 UX47-2 changed it from "Connects as", which read like a login user)
    val en = strings(File(System.getProperty("fix61.res") ?: "app/src/main/res", "values"))
    eq("caption wording kept (UX47-2)", en["fx52_idn_connects_as"], "Connects to %1\$s")
}

// ------------------------------------------------------------------------------------------------ 6 snack time
private fun snackCases(src: File) {
    group = "snack"
    eq("typed-undo snack 8 s", HostText.TYPED_UNDO_MS, 8000L)
    check("≥ 6 s target with ≥ 1.5 s margin for tap latency", HostText.TYPED_UNDO_MS >= 7500L)
    val act = read(src, "ui/hosts/HostEditActivity.kt")
    val ud = fnBody(act, "private fun offerTypedUndo(c: ClearedTyped)")
    check("snack gets the explicit duration", ud.contains("durationMs = HostText.TYPED_UNDO_MS"))
    check("still no String copy / logging in the undo body", !Regex("Log\\.|println|(?<![A-Za-z])String\\(|\\.toString\\(|concatToString|putString|putCharArray").containsMatchIn(ud))
    val w = fnBody(act, "private fun typedUndoWipeMs()")
    check("wipe timer follows the snack's time (+1 s)", w.contains("val base = HostText.TYPED_UNDO_MS.toInt()") && w.contains("t.toLong() + 1000L") && !w.contains("6000"))
    check("wipe timer still armed", ud.contains("window.decorView.postDelayed(wipeTypedRun, typedUndoWipeMs())"))
}

// ------------------------------------------------------------------------------------------------ 8 rev-vc54b NITs
private fun nitCases(src: File, root: File) {
    group = "nits"
    val tsr = read(src, "term/TermSearchRules.java")
    check("NIT-1 TermSearchRules comment reworded", !tsr.contains("Ctrl+Tab is the workspace's chrome chord") && tsr.contains("from the field Ctrl+Tab does nothing"))
    val f60 = File(root, "test/jvm/fix60/java/com/lulabs/consolu/term/Fix60Test.java").readText()
    check("NIT-1 Fix60Test comment reworded", !f60.contains("// Ctrl+Tab: chrome chord"))
    val nsc = read(src, "service/NetSshConnector.kt")
    check("NIT-2 unused imports gone", !nsc.contains("import com.lulabs.consolu.core.net.NetError") && !nsc.contains("import com.lulabs.consolu.core.net.TlsReason"))
    check("NIT-2 no other use left behind", !Regex("\\bNetError\\b|\\bTlsReason\\b").containsMatchIn(nsc.substringAfter("class ")))
    check("NIT-2 KDoc says it delegates", fnBody(nsc, "fun netCodeOf(").isNotEmpty() && nsc.contains("delegates to core.net NetCodes.of"))
    val tls = File(root, "test/jvm/net/unit/TlsClassifyTests.kt").readText()
    check("NIT-3 constants check always registered", tls.contains("T.check(\"net-code constants\") {\n        if (") && !tls.contains("tls_rejected\")\n        T.check("))
    val kr = read(src, "term/KeyRouting.java")
    check("NIT-4 KDoc mentions the bar itself", kr.contains("(or the bar itself"))
    group = "nit5"
    for (k in listOf(57, 58, 59, 60, 113, 114, 117, 118, 63, 78, 119, 115, 116, 143)) {
        check("isModifierKey($k)", KeyRouting.isModifierKey(k))
        check("findBarModifier($k) on a bar button", KeyRouting.findBarModifier(false, k, false, true, false))
        check("findBarModifier($k) not on the field", !KeyRouting.findBarModifier(false, k, false, true, true))
    }
    for (k in listOf(61, 66, 62, 29, 19, 20, 21, 22, 111, 112, 4, 0)) check("not a modifier: $k", !KeyRouting.isModifierKey(k))
    // the same set as the chord layer's KC.isModifier (ui/kit/Chords.kt)
    val chords = read(src, "ui/kit/Chords.kt")
    check("KC.isModifier found", chords.contains("fun isModifier(k: Int) ="))
    val kc = chords.substringAfter("fun isModifier(k: Int) =").substringBefore("\n\n")
    for (n in listOf("ALT_LEFT", "ALT_RIGHT", "SHIFT_LEFT", "SHIFT_RIGHT", "CTRL_LEFT", "CTRL_RIGHT", "META_LEFT", "META_RIGHT", "SYM", "NUM", "FUNCTION", "CAPS_LOCK", "SCROLL_LOCK", "NUM_LOCK"))
        check("KC.isModifier lists $n", Regex("\\b$n\\b").containsMatchIn(kc))
}

// ------------------------------------------------------------------------------------------------ fix63 (rev-vc55b)
private fun fix63Cases(src: File) {
    group = "fix63"
    val esc = 111
    val tab = 61
    val escKind = KeyRouting.kind(esc, false, false, false, false)
    // SHOULD-1 model: focus on ✕ in the find bar, chrome mode just exited by the Esc DOWN (EXIT_CHROME arms Esc).
    eq("model: Esc DOWN in chrome mode → EXIT_CHROME",
        KeyRouting.route(false, escKind, true, 0, true, false, true, false, false, true), KeyRouting.EXIT_CHROME)
    eq("model: without the latch an Esc repeat on a bar button would go TO_TERMINAL (the bug)",
        KeyRouting.route(false, escKind, true, 1, true, false, true, false, false, false), KeyRouting.TO_TERMINAL)
    val l = KeyFocus.UpLatch()
    l.arm(esc)
    var leaked = 0
    for (r in 1..30) if (!l.swallowDown(esc, r)) leaked++
    eq("held Esc: 30 auto-repeats of the armed key all swallowed", leaked, 0)
    check("still armed after the repeats", l.holds(esc))
    check("the release is still swallowed once", l.takeUp(esc) && !l.holds(esc))
    check("after the release a new Esc repeat is not swallowed (unarmed → unchanged routing)", !l.swallowDown(esc, 1))
    val u = KeyFocus.UpLatch()
    check("unarmed: Esc repeat unchanged", !u.swallowDown(esc, 3))
    check("unarmed: Esc first press unchanged", !u.swallowDown(esc, 0))
    u.arm(esc)
    check("armed Esc: another key's repeat unchanged", !u.swallowDown(tab, 2) && u.holds(esc))
    check("armed Esc: another key's first press unchanged", !u.swallowDown(tab, 0) && u.holds(esc))
    // a fresh press of the armed key = its release was lost: the stale arm is dropped, the press routes normally
    val s = KeyFocus.UpLatch()
    s.arm(tab); s.afterHandledDown(tab, true)
    check("stale arm: fresh press not swallowed", !s.swallowDown(tab, 0))
    check("stale arm dropped (no longer held / claimed pre-IME)", !s.holds(tab) && !s.claimedPreIme(tab) && s.armed() == KeyFocus.UpLatch.NONE)
    check("stale arm: that press's own repeats are not swallowed", !s.swallowDown(tab, 1))
    check("stale arm: that press's release goes through (not swallowed)", !s.takeUp(tab))
    // re-armed by the routing after a handled fresh press: back to the normal rule
    s.arm(tab)
    check("re-armed: repeats swallowed again", s.swallowDown(tab, 1))
    // the call site: right after the release latch, before any routing (stage chords, find-bar rules, route, cards)
    val ws = read(src, "ui/workspace/WorkspaceActivity.kt")
    val rk = fnBody(ws, "private fun routeKeyInner(event: KeyEvent): Boolean")
    val iUp = rk.indexOf("if (!down && upLatch.takeUp(event.keyCode)) return true")
    val iRep = rk.indexOf("if (down && upLatch.swallowDown(event.keyCode, event.repeatCount)) return true")
    val iStage = rk.indexOf("if (stage.keys.route(event, kf)) return true")
    val iRoute = rk.indexOf("when (KeyRouting.route(")
    check("call site: after takeUp, before stage chords and KeyRouting.route", iUp in 0 until iRep && iRep < iStage && iStage < iRoute,
        "up=$iUp rep=$iRep stage=$iStage route=$iRoute")
    check("one call site only", Regex("upLatch\\.swallowDown\\(").findAll(ws).count() == 1)
    // NIT-4: find-bar views log with fixed names
    val vt = fnBody(ws, "private fun viewTag(v: View): String")
    check("NIT-4 viewTag names find-bar controls", vt.contains("val find = term.searchControlName(v)") &&
        vt.contains("find != null -> \"find\"") && vt.contains("val id = find ?: "))
    check("NIT-4 find role decided before the generic 'sugg'", vt.indexOf("find != null -> \"find\"") in 0 until vt.indexOf("-> \"sugg\""))
    val tsb = read(src, "term/TermSearchBar.java")
    val cn = fnBody(tsb, "String controlName(View v)")
    for ((fld, n) in listOf("mField" to "field", "mCount" to "count", "mCase" to "case", "mOlder" to "older", "mNewer" to "newer", "mClose" to "close"))
        check("NIT-4 controlName $fld → $n", cn.contains("if (v == $fld) return \"$n\";"))
    check("NIT-4 controlName: older = ↑ (chevu), newer = ↓ (chevd)",
        tsb.contains("mOlder = iconButton(c, \"ic_cl_chevu\"") && tsb.contains("mNewer = iconButton(c, \"ic_cl_chevd\""))
    val ts = read(src, "term/TerminalScreen.java")
    check("NIT-4 searchControlName only for views in the open bar",
        fnBody(ts, "public String searchControlName(android.view.View v)").contains("return isInSearchBar(v) ? mSearchBar.controlName(v) : null;"))
    // NIT-3: ChromeIme KDoc no longer claims EXIT_FAILED always puts the keyboard back
    val ci = read(src, "term/ChromeIme.java")
    check("NIT-3 ChromeIme KDoc: EXIT_FAILED from the terminal; bar return reported as EXIT_FOCUS",
        !ci.contains("({@link #EXIT_FAILED}) puts it back too: nothing visible happened. Every other") &&
        ci.contains("({@link #EXIT_FAILED}) from the terminal puts it back too") && ci.contains("{@link #EXIT_FOCUS} instead"))
    // NIT-5: KDoc wording
    val hi = read(src, "ui/hosts/HostIdn.kt")
    check("NIT-5 HostIdn KDoc: deleted or refused, not 'deletes the same way'", !hi.contains("deletes the same way") && hi.contains("either deletes or refuses"))
    val ht = read(src, "ui/hosts/HostText.kt")
    check("NIT-5 HostText KDoc reworded", !ht.contains("deletes the same way") && ht.contains("deletes or refuses"))
    // NIT-6 + NIT-1: one batch edit per field; the route watcher skips invalidateTest while cleaning
    val act = read(src, "ui/hosts/HostEditActivity.kt")
    val cl = fnBody(act, "private fun cleanNameFields()")
    check("NIT-6 batch edit around the deletes", cl.indexOf("f.edit.beginBatchEdit()") in 0 until cl.indexOf("e.delete(r[0], r[1])") &&
        cl.indexOf("f.edit.endBatchEdit()") > cl.indexOf("e.delete(r[0], r[1])")) // 1.2.9 fix64: per-run delete
    check("NIT-1 cleaning flag set and always cleared", cl.indexOf("cleaningFields = true") in 0 until cl.indexOf("e.delete(r[0], r[1])") &&
        cl.contains("} finally {\n            cleaningFields = false"))
    check("NIT-1 route watcher skips invalidateTest while cleaning", act.contains("override fun afterTextChanged(s: Editable?) { if (!cleaningFields) invalidateTest() }"))
    check("NIT-1 only the route watcher is gated (dirty watcher unchanged)", act.contains("override fun afterTextChanged(s: Editable?) { updateDirty() }"))
}

fun main() {
    val src = File(System.getProperty("fix61.src") ?: "app/src/main/java")
    val res = File(System.getProperty("fix61.res") ?: "app/src/main/res")
    val root = File(System.getProperty("fix61.root") ?: ".")
    try { zhCases(res, src) } catch (t: Throwable) { check("zh group threw", false, t.toString()) }
    try { chromeCases(src) } catch (t: Throwable) { check("chrome group threw", false, t.toString()) }
    try { hintCases(src) } catch (t: Throwable) { check("hint group threw", false, t.toString()) }
    try { invisibleCases(src) } catch (t: Throwable) { check("invisible group threw", false, t.toString()) }
    try { snackCases(src) } catch (t: Throwable) { check("snack group threw", false, t.toString()) }
    try { nitCases(src, root) } catch (t: Throwable) { check("nits group threw", false, t.toString()) }
    try { fix63Cases(src) } catch (t: Throwable) { check("fix63 group threw", false, t.toString()) }
    for ((g, v) in groups) println("  $g: ${v[0]} pass, ${v[1]} fail")
    for (f in failures) println("FAIL $f")
    println("FIX61 TEST: $pass pass, $fail fail")
    if (fail > 0) System.exit(1)
}

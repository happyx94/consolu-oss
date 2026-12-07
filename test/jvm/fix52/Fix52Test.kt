// Lu Labs — Consolu 1.2, lane fix52 (coordinator C31): JVM tests for the vc47 review fixes.
// Pure rules (no android.*; tools/fix52_test.sh gates that): core/cf/AccessHost.kt, core/model (QuickConnect, Model),
// ui/hosts/HostIdn.kt, HostTokenChoice.kt, BreakText.kt; plus the code shapes of the Android call sites, read by path:
//   -Dfix52.src=app/src/main/java  -Dfix52.res=app/src/main/res
// Groups: idn (sec MUST-1 / SHOULD-1 / NIT-6) · token (sec SHOULD-2, ux UX47-3) · shape · strings
package com.lulabs.consolu.fix52

import com.lulabs.consolu.core.cf.AccessHost
import com.lulabs.consolu.core.model.AccessAuth
import com.lulabs.consolu.core.model.CfIdentity
import com.lulabs.consolu.core.model.CfIdentityKind
import com.lulabs.consolu.core.model.Host
import com.lulabs.consolu.core.model.HostField
import com.lulabs.consolu.core.model.ParseErrorCode
import com.lulabs.consolu.core.model.QuickConnect
import com.lulabs.consolu.core.model.Route
import com.lulabs.consolu.ui.hosts.HostIdn
import com.lulabs.consolu.ui.hosts.HostTokenChoice
import java.io.File

private typealias F = HostTokenChoice.Fields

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

/** The body of the function whose declaration starts with [sig] (brace-matched), or "" when absent. */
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

private fun err(h: String): ParseErrorCode? = (QuickConnect.validateHostname(h) as? QuickConnect.Result.Err)?.error?.code

// ------------------------------------------------------------------------------------------------ idn
private val AMBIGUOUS = listOf(
    "straße.example" to "ß U+00DF",
    "σοφός.example" to "final ς U+03C2",
    "a\u200Db.example" to "ZWJ U+200D",
    "a\u200Cb.example" to "ZWNJ U+200C",
    "soft\u00ADhyphen.example" to "soft hyphen U+00AD",
    "a\u200Bb.example" to "zero-width space U+200B",
    "x\uFE0F.example" to "variation selector U+FE0F",
    "x\uFEFF.example" to "BOM U+FEFF",
    "a\u2060b.example" to "word joiner U+2060",
    "a\u034Fb.example" to "CGJ U+034F",
    "a\u180Bb.example" to "Mongolian FVS U+180B",
    "a\uDB40\uDD00b.example" to "VS17 U+E0100",
    "ß" to "bare ß",
    "ssh.ex\u00DFample.com" to "ß inside an ASCII-looking name",
)

private val FULLWIDTH = listOf("good.example＠evil.com", "good.example／evil.com", "good.example：22", "a＃b.example", "a？b.example",
    "good.example\uFF20evil.com")

private fun idnCases() {
    group = "idn"
    for ((h, why) in AMBIGUOUS) {
        eq("AccessHost refuses $why", AccessHost.asciiOrNull(h), null)
        eq("QuickConnect refuses $why (IDN_AMBIGUOUS)", err(h), ParseErrorCode.IDN_AMBIGUOUS)
        eq("toAsciiHost null for $why", QuickConnect.toAsciiHost(h), null)
        check("AccessHost.ascii throws for $why", runCatching { AccessHost.ascii(h) }.exceptionOrNull() is IllegalArgumentException)
        eq("no 'Connects to' caption for $why", HostIdn.connectsAs(h), null)
    }
    for (h in FULLWIDTH) {
        eq("AccessHost refuses fullwidth punctuation: $h", AccessHost.asciiOrNull(h), null)
        val e = err(h)
        check("QuickConnect refuses fullwidth punctuation: $h", e == ParseErrorCode.BAD_HOSTNAME_CHAR || e == ParseErrorCode.BAD_IDN, "got $e")
        eq("toAsciiHost null: $h", QuickConnect.toAsciiHost(h), null)
    }
    // still fine
    val good = listOf(
        "例子.台灣" to "xn--fsqu00a.xn--kpry57d", " 例子.台灣. " to "xn--fsqu00a.xn--kpry57d", "Bücher.example" to "xn--bcher-kva.example",
        " SSH.Example.COM. " to "ssh.example.com", "consolu-ssh-test.example.org" to "consolu-ssh-test.example.org",
        "xn--fsqu00a.xn--kpry57d" to "xn--fsqu00a.xn--kpry57d", "a.example.." to "a.example", "例子。台灣" to "xn--fsqu00a.xn--kpry57d",
        "ΣΟΦΟΣ.example" to AccessHost.asciiOrNull("σοφοσ.example"), "localhost" to "localhost",
    )
    for ((h, want) in good) eq("AccessHost ok: '$h'", AccessHost.asciiOrNull(h), want)
    for ((h, want) in good.filter { it.first != "a.example.." }) eq("QuickConnect agrees: '$h'", QuickConnect.toAsciiHost(h), want)
    eq("AccessHost.ascii == asciiOrNull for a good name", AccessHost.ascii("例子.台灣"), "xn--fsqu00a.xn--kpry57d")
    check("ΣΟΦΟΣ (no final-sigma form typed) converts", AccessHost.asciiOrNull("ΣΟΦΟΣ.example")?.startsWith("xn--") == true)
    // strict result
    val l63 = "a".repeat(63); val l64 = "a".repeat(64)
    check("strict: 63-char label ok", AccessHost.strict("$l63.example"))
    check("strict: 64-char label refused", !AccessHost.strict("$l64.example") && AccessHost.asciiOrNull("$l64.example") == null)
    val n253 = listOf(l63, l63, l63, "a".repeat(61)).joinToString("."); val n254 = n253 + "a"
    eq("253 chars", n253.length, 253)
    check("strict: 253 ok, 254 refused", AccessHost.strict(n253) && !AccessHost.strict(n254) && AccessHost.asciiOrNull(n254) == null)
    check("strict: edge hyphens refused", AccessHost.asciiOrNull("-a.example") == null && AccessHost.asciiOrNull("a-.example") == null)
    check("strict: empty label refused", AccessHost.asciiOrNull("a..b.example") == null && AccessHost.asciiOrNull(".a.example") == null)
    check("strict: blank refused", AccessHost.asciiOrNull("   ") == null && AccessHost.asciiOrNull(".") == null)
    check("strict: underscore refused on the Access wire", AccessHost.asciiOrNull("a_b.example") == null)
    check("strict: @ / : refused in ASCII too", AccessHost.asciiOrNull("good.example@evil.com") == null && AccessHost.asciiOrNull("a:b") == null &&
        AccessHost.asciiOrNull("a/b.example") == null)
    // the two reject sets agree on every code point
    var same = true; var n = 0; var firstDiff = -1
    for (cp in 0..0x10FFFF) {
        val a = AccessHost.ambiguousCodePoint(cp); val q = QuickConnect.idnAmbiguousCodePoint(cp)
        if (a != q) { same = false; if (firstDiff < 0) firstDiff = cp }
        if (a) n++
    }
    check("AccessHost / QuickConnect reject the same code points", same, "first diff U+%04X".format(firstDiff))
    // 1.2 fix53 (rev-vc47b MUST-A): + the CJK Compatibility Ideographs blocks U+F900–U+FAFF (512) and U+2F800–U+2FA1F (544)
    eq("reject set size (4 deviation + 274 mapped-to-nothing / ignorable + 1056 CJK compatibility, fix53)", n, 1334)
    // Direct, Jump and Access consistently (NIT-6)
    fun fields(h: Host) = h.validate().map { it.field to it.error.code }
    val direct = Host(id = "d", name = "", hostname = "straße.example", username = "ops")
    check("Direct: ß address refused", (HostField.HOSTNAME to ParseErrorCode.IDN_AMBIGUOUS) in fields(direct))
    val jump = direct.copy(id = "j", route = Route.Jump(listOf("h2")))
    check("Jump: ß address refused", (HostField.HOSTNAME to ParseErrorCode.IDN_AMBIGUOUS) in fields(jump))
    val acc = Host(id = "a", name = "", hostname = "ssh.example.com", username = "ops", route = Route.CloudflareAccess("straße.example", AccessAuth.BrowserSignIn))
    check("Access: ß Access hostname refused", (HostField.ACCESS_HOSTNAME to ParseErrorCode.IDN_AMBIGUOUS) in fields(acc))
    val accU = acc.copy(route = Route.CloudflareAccess("a_b.example.com", AccessAuth.BrowserSignIn))
    check("Access: underscore Access hostname refused", (HostField.ACCESS_HOSTNAME to ParseErrorCode.BAD_HOSTNAME_CHAR) in fields(accU))
    val accOk = acc.copy(route = Route.CloudflareAccess("例子.台灣", AccessAuth.BrowserSignIn))
    eq("Access: IDN Access hostname valid", fields(accOk), emptyList<Pair<HostField, ParseErrorCode>>())
    val dirU = direct.copy(hostname = "a_b.lan")
    eq("Direct: underscore address still valid (internal names)", fields(dirU), emptyList<Pair<HostField, ParseErrorCode>>())
    // caption for Access hosts (MUST-1 second half)
    eq("connectsAsFor: IDN Access hostname → caption", HostIdn.connectsAsFor(accOk), "xn--fsqu00a.xn--kpry57d")
    eq("connectsAsFor: ASCII Access hostname → none", HostIdn.connectsAsFor(acc.copy(route = Route.CloudflareAccess("ssh.example.com", AccessAuth.BrowserSignIn))), null)
    eq("connectsAsFor: ß Access hostname → none (validation speaks)", HostIdn.connectsAsFor(acc), null)
    eq("connectsAsFor: Direct unchanged", HostIdn.connectsAsFor(direct.copy(hostname = "例子.台灣")), "xn--fsqu00a.xn--kpry57d")
    // user-facing text
    val m = ParseErrorCode.IDN_AMBIGUOUS
    check("IDN_AMBIGUOUS EN + zh-TW, both name ß and xn--", m.en.contains("ß") && m.zhTW.contains("ß") && m.en.contains("xn--") && m.zhTW.contains("xn--"))
    check("IDN_AMBIGUOUS zh uses Taiwan terms", m.zhTW.contains("伺服器") && !m.zhTW.contains("服务器"))
}

// ------------------------------------------------------------------------------------------------ token
private fun tok(id: String, host: String, label: String = "") =
    CfIdentity(id = id, accessHostname = host, kind = CfIdentityKind.SERVICE_TOKEN, label = label, vaultRef = "v-$id")

private fun tokenCases() {
    group = "token"
    // SHOULD-2: autoPickStale
    eq("same host → keep", HostTokenChoice.autoPickStale("A", "A", "ssh.example.com", "ssh.example.com"), false)
    eq("case / trailing dot → keep", HostTokenChoice.autoPickStale("A", "A", "ssh.example.com", " SSH.Example.com. "), false)
    eq("IDN vs punycode → keep", HostTokenChoice.autoPickStale("A", "A", "例子.台灣", "xn--fsqu00a.xn--kpry57d"), false)
    eq("host changed → drop", HostTokenChoice.autoPickStale("A", "A", "ssh.example.com", "other.example.com"), true)
    eq("one more letter → drop", HostTokenChoice.autoPickStale("A", "A", "ssh.example.com", "ssh.example.co"), true)
    eq("token gone → drop", HostTokenChoice.autoPickStale("A", "A", null, "ssh.example.com"), true)
    eq("Access hostname blanked → drop", HostTokenChoice.autoPickStale("A", "A", "ssh.example.com", "  "), true)
    eq("ß draft → drop (never matches)", HostTokenChoice.autoPickStale("A", "A", "strasse.example", "straße.example"), true)
    eq("user's own pick (≠ auto) → never touched", HostTokenChoice.autoPickStale("A", "B", "ssh.example.com", "other.example.com"), false)
    eq("no auto pick → never", HostTokenChoice.autoPickStale(null, "A", "ssh.example.com", "other.example.com"), false)
    eq("back to New already → never", HostTokenChoice.autoPickStale("A", null, "ssh.example.com", "other.example.com"), false)
    val yes = { _: CfIdentity -> true }
    eq("preselect: ß token + ß host never match", HostTokenChoice.preselect(null, null, false, "straße.example", listOf(tok("S", "straße.example")), yes) { 0 }, null)
    eq("preselect: ß host doesn't match the ss token", HostTokenChoice.preselect(null, null, false, "straße.example", listOf(tok("S", "strasse.example")), yes) { 0 }, null)
    eq("preselect still works for IDN", HostTokenChoice.preselect(null, null, false, "例子.台灣", listOf(tok("I", "xn--fsqu00a.xn--kpry57d")), yes) { 0 }, "I")
    // UX47-3: own token whose Vault entry is missing
    val own = tok("O", "ssh.example.com")
    val no = { _: CfIdentity -> false }
    eq("OWN + secret missing → missing", HostTokenChoice.secretMissing(F.OWN, own, no), true)
    eq("OWN + secret there → not", HostTokenChoice.secretMissing(F.OWN, own, yes), false)
    eq("LOCKED + missing → not this rule (vanished handles it)", HostTokenChoice.secretMissing(F.LOCKED, own, no), false)
    eq("NEW → not", HostTokenChoice.secretMissing(F.NEW, null, no), false)
    eq("needsTyped(OWN, missing) → both required", HostTokenChoice.needsTyped(F.OWN, true), true)
    eq("needsTyped(OWN) unchanged → no", HostTokenChoice.needsTyped(F.OWN), false)
    eq("needsTyped(NEW) unchanged → yes", HostTokenChoice.needsTyped(F.NEW), true)
    eq("needsTyped(LOCKED, true) → no (fields hidden)", HostTokenChoice.needsTyped(F.LOCKED, true), false)
}

// ------------------------------------------------------------------------------------------------ shape
private fun shapeCases(src: File) {
    group = "shape"
    val act = read(src, "ui/hosts/HostEditActivity.kt")
    eq("SHOULD-2: both watchers re-check the auto pick", count(act, "dropStaleAutoPick(atAction = false)"), 2)
    val rt = fnBody(act, "private fun runTest()")
    val sv = fnBody(act, "private fun save(connect: Boolean = false)")
    for ((nm, b) in listOf("runTest" to rt, "save" to sv)) {
        val v = b.indexOf("if (dropVanishedPick())"); val s = b.indexOf("if (dropStaleAutoPick(atAction = true))")
        check("SHOULD-2: $nm drops a stale auto pick first (right after the vanished check, before the draft)",
            v >= 0 && s > v && s < b.indexOf("buildDraft"))
    }
    val ds = fnBody(act, "private fun dropStaleAutoPick(atAction: Boolean)")
    check("SHOULD-2: pure rule + reset to New + caption state cleared", ds.contains("HostTokenChoice.autoPickStale(autoPicked, tokenChoice, c?.accessHostname, accessHostDraft())") &&
        ds.contains("tokenChoice = null; autoPicked = null; preselectTried = false") && ds.contains("renderCf(); invalidateTest(); updateDirty()"))
    // 1.2 fix53 (rev-vc47b NIT-3): the snack (a polite live region) is the only announcement; the vanished wording when gone.
    check("SHOULD-2: snack (fix53: no second announce)", ds.contains("R.string.fx55_token_auto_dropped") && ds.contains("stage.snack(msg)") && !ds.contains("VaultUi.announce(tokenPick, msg)"))
    val rc = fnBody(act, "private fun renderCf()")
    check("UX47-3: helper says missing, never 'leave empty to keep'", rc.contains("missing -> getString(R.string.fx55_cf_secret_missing)") &&
        rc.indexOf("missing -> getString(R.string.fx55_cf_secret_missing)") < rc.indexOf("existing != null -> getString(R.string.cl_cf_client_key_saved)") &&
        rc.contains("missing -> getString(R.string.fx55_cf_id_missing)"))
    check("UX47-3: Save requires both", sv.contains("HostTokenChoice.needsTyped(HostTokenChoice.fields(existing?.id, originalTokenRef())) || ownSecretMissing()"))
    check("UX47-3: Test requires both", rt.contains("(tid == null || tkey == null) && (existingToken() == null || ownSecretMissing())"))
    check("UX47-3: sheet row line", fnBody(act, "private fun tokenSheet()").contains("if (!hasSecret(c)) r.extra.addView(Ui.text(this, getString(R.string.fx55_token_secret_missing)"))
    check("UX47-3: via the pure rule", act.contains("HostTokenChoice.secretMissing(tokenFields(), existingToken(), ::hasSecret)"))
    val ud = fnBody(act, "private fun offerTypedUndo(c: ClearedTyped)")
    check("NIT-4: deterministic timer wipe", ud.contains("window.decorView.postDelayed(wipeTypedRun, typedUndoWipeMs())") &&
        act.contains("private val wipeTypedRun = Runnable { clearedTyped?.wipe(); clearedTyped = null }"))
    check("NIT-4: wiped on onStop", fnBody(act, "override fun onStop()").contains("clearedTyped?.wipe(); clearedTyped = null"))
    check("NIT-5: typed values only into still-empty fields", ud.contains("if (cfId.value.isEmpty() && cfSecret.value.isEmpty()) {") &&
        ud.indexOf("if (cfId.value.isEmpty() && cfSecret.value.isEmpty()) {") < ud.indexOf("cfSecret.edit.setText(it, 0, it.size)"))
    check("NIT-5: still no String copy / logging", !Regex("Log\\.|println|(?<![A-Za-z])String\\(|\\.toString\\(|concatToString|putString|putCharArray").containsMatchIn(ud))
    val ch = fnBody(act, "private fun renderCfHostHelper()")
    check("MUST-1: Access hostname caption", ch.contains("HostIdn.connectsAs(accessHostDraft())") && ch.contains("R.string.fx52_idn_connects_as") &&
        ch.contains("TypefaceSpan(Ui.mono(this))") && ch.contains("R.string.cl_cf_hostname_helper"))
    check("MUST-1: caption re-rendered from the cfHost watcher + renderCf", act.contains("renderCfStatus(); renderCfHostHelper(); dropStaleAutoPick(atAction = false)") &&
        rc.contains("renderCfHostHelper()"))
    check("host12 pin kept: Address caption Direct/Jump only", fnBody(act, "private fun renderAddressHelper()").contains("if (cf) null else HostIdn.connectsAs(address.value)"))
    val net = read(src, "service/NetSshConnector.kt")
    val so = net.substring(net.indexOf("internal fun sshHostOf(host: Host)")).take(400)
    check("MUST-1/NIT-6: sshHostOf never falls back to raw Unicode", so.contains("?: host.hostname.takeIf { h -> h.all { it.code < 128 } }") &&
        so.contains("netCode = \"bad_host_name\"") && !so.startsWith("internal fun sshHostOf(host: Host): String = QuickConnect.toAsciiHost(host.hostname) ?: host.hostname\n"))
    val sc = read(src, "service/SshConnector.kt")
    check("bad_host_name: mapped, listed, own card", sc.contains("\"bad_host_name\" -> FailureCause.ACCESS_BAD_ORIGIN") &&
        // 1.2.6 fix59: the list goes on after it (NET_TLS_HANDSHAKE, NET_TLS_REJECTED); still listed
        sc.contains("            \"bad_host_name\",\n") && sc.contains("\"bad_host_name\" -> ErrorCard.HOST_NAME_UNSAFE"))
    val fmt = read(src, "ui/common/Fmt.kt")
    check("card text: fx55 title + body with the target, Edit host", fmt.contains("ErrorCard.HOST_NAME_UNSAFE -> ErrorText(ctx.getString(R.string.fx55_err_host_unsafe_t),") &&
        fmt.contains("ctx.getString(R.string.fx55_err_host_unsafe_b, target), ErrorAction.EDIT)"))
    val wire = read(src, "core/cf/AccessHostWire.kt")
    check("accessWireHost throws AccessHostRejected (a ConnectError, code bad_host_name)",
        wire.contains("AccessHost.asciiOrNull(hostname) ?: throw AccessHostRejected(hostname)") && wire.contains("ConnectError(CODE, RouteStep.ACCESS,") &&
        wire.contains("const val CODE = \"bad_host_name\""))
    val ah = read(src, "core/cf/AccessHost.kt")
    check("AccessHost: no raw-Unicode fallback left", !ah.contains("h.lowercase()\n        }") && ah.contains("return null"))
    val web = read(src, "ui/connect/ConnectScreens.kt")
    check("WebView sign-in: refused name → cancel before any load", fnBody(web, "fun show()").startsWith("fun show() {\n        if (wireHost == null) { onCancel(); return }"))
    val qc = read(src, "core/model/QuickConnect.kt")
    val vh = fnBody(qc, "fun validateHostname(raw: String): Result")
    check("QuickConnect: ambiguous check before the IDN call", vh.indexOf("if (idnAmbiguous(name)) return err(ParseErrorCode.IDN_AMBIGUOUS, h)") in 0 until vh.indexOf("IDN.toASCII(name"))
    val bar = read(src, "term/TermSearchBar.java")
    val sc2 = fnBody(bar, "private void showCount()")
    check("UX47-1: compact count via the pure plan, short total, smaller controls, two rows as the fallback",
        sc2.contains("TermSearchRules.compactCountPlan(mCompactInner, fixed, from, countPx(text)") &&
        sc2.contains("text = shortText;") && sc2.contains("arrange(true);") && sc2.contains("if (dp != mCompactDp) { mCompactDp = dp; arrange(false); }"))
    check("UX47-1: spoken count unchanged (set before the shortening)", sc2.indexOf("mSpoken = spoken;") < sc2.indexOf("TermSearchRules.compactCountPlan(") &&
        sc2.contains("mCount.setContentDescription(spoken);"))
    val pr = fnBody(bar, "void prepare(int widthPx)")
    check("UX47-1: compact width recorded + sticky two rows at the same width", pr.contains("mCompactInner = compact ? inner : 0f;") &&
        pr.contains("if (inner != mCountStackInner) mCountStackInner = -1f;"))
    check("NIT-2: taken-key record cleared when the field loses focus", bar.contains("if (!has) mTakenDown.clear();"))
    check("N3: full accessible hint", bar.contains("info.setHintText(mLongHint);"))
    val ts = read(src, "term/TerminalScreen.java")
    check("N1: trim notice honours the accessibility timeout", fnBody(ts, "private void showTrimNotice()").contains("am.getRecommendedTimeoutMillis((int) TRIM_NOTICE_MS,") &&
        fnBody(ts, "private void showTrimNotice()").contains("postDelayed(mTrimNoticeHide, Math.max(TRIM_NOTICE_MS, ms));"))
    check("N2: hidden + burst reset on a session switch", fnBody(ts, "public void selectSession(String id)").contains("hideTrimNoticeNow();") &&
        fnBody(ts, "private void hideTrimNoticeNow()").contains("mTrimBurst.reset();") && fnBody(ts, "private void hideTrimNoticeNow()").contains("removeCallbacks(mTrimNoticeHide);"))
}

// ------------------------------------------------------------------------------------------------ strings
private fun strings(res: File, d: String, prefix: String): Map<String, String> {
    val out = LinkedHashMap<String, String>()
    for (f in File(res, d).listFiles()!!.filter { it.name.endsWith(".xml") })
        for (m in Regex("""<string name="(${prefix}[a-z0-9_]+)">([^<]*)</string>""").findAll(f.readText())) out[m.groupValues[1]] = m.groupValues[2]
    return out
}

private fun stringCases(res: File) {
    group = "strings"
    val en = strings(res, "values", "fx55_"); val zh = strings(res, "values-zh-rTW", "fx55_")
    val want = listOf("fx55_cf_id_missing", "fx55_cf_secret_missing", "fx55_err_host_unsafe_b", "fx55_err_host_unsafe_t", "fx55_search_count_short",
        "fx55_search_total_ten_thousand", "fx55_search_total_thousand", "fx55_token_auto_dropped", "fx55_token_secret_missing")
    eq("EN has the 9 fx55 keys", en.keys.sorted(), want)
    eq("zh-TW has the same keys", zh.keys.sorted(), want)
    val fmt = Regex("%(\\d+\\$)?[sd]")
    eq("format specifiers match per key", want.filter { k -> fmt.findAll(en[k] ?: "").map { it.value }.toList() != fmt.findAll(zh[k] ?: "").map { it.value }.toList() }, emptyList<String>())
    val e52 = strings(res, "values", "fx52_"); val z52 = strings(res, "values-zh-rTW", "fx52_")
    eq("UX47-2 EN", e52["fx52_idn_connects_as"], "Connects to %1\$s")
    eq("UX47-2 zh (actual connection address)", z52["fx52_idn_connects_as"], "實際連線位址：%1\$s")
    check("N9: vanished snack without 'below'", !e52.getValue("fx52_token_vanished_none").contains("below") && !z52.getValue("fx52_token_vanished_none").contains("下方") &&
        e52.getValue("fx52_token_vanished_none").contains("Client ID") && z52.getValue("fx52_token_vanished_none").contains("用戶端 ID"))
    check("UX47-3 wording", en["fx55_cf_secret_missing"] == "The secret is missing from Vault. Enter it again." &&
        zh["fx55_cf_secret_missing"] == "保管庫裡缺少用戶端密碼，請重新輸入。" && zh["fx55_token_secret_missing"] == "缺少用戶端密碼" && en["fx55_token_secret_missing"] == "Secret missing")
    check("UX47-1 short totals", en["fx55_search_total_thousand"] == "%1\$dK+" && zh["fx55_search_total_ten_thousand"] == "%1\$d萬+" &&
        zh["fx55_search_total_thousand"] == "%1\$d千+" && String.format(en.getValue("fx55_search_total_ten_thousand"), 1) == "10K+")
    check("zh-TW Taiwan terms, no 令牌 / 客户端 / 删除 / 密钥 / 服务器", zh.values.none { v -> listOf("令牌", "客户端", "删除", "密钥", "服务器").any { v.contains(it) } })
    check("apostrophes escaped in EN", en.values.none { Regex("(?<!\\\\)'").containsMatchIn(it) })
    val nm = Regex("(?i)\\b(example-" + "owner|example-" + "assistant)\\b")
    check("no personal / agent name in the strings", (en.values + zh.values).none { nm.containsMatchIn(it) })
    check("one contiguous fx55 block right after fx52_idn_connects_as", listOf("values", "values-zh-rTW").all { d ->
        val t = File(res, "$d/strings.xml").readText()
        val a = t.indexOf("name=\"fx52_idn_connects_as\""); val b = t.indexOf("name=\"fx55_err_host_unsafe_t\""); val z = t.indexOf("name=\"fx55_search_total_ten_thousand\"")
        a in 0 until b && b < z && !t.substring(a, z).contains("name=\"cl_") && !t.substring(a, z).contains("name=\"p1")
    })
}

// ------------------------------------------------------------------------------------------------ count (UX47-1, pure)
private fun countCases() {
    group = "count"
    val R = com.lulabs.consolu.term.TermSearchRules::class.java
    eq("PLAN_SIZE", com.lulabs.consolu.term.TermSearchRules.PLAN_SIZE, 4)
    // 360 dp Largest model (term12 dp model): inner 328, Aa ↑ ↓ ✕ at 48 / 44 / 40 = 192 / 176 / 160
    val fixed = floatArrayOf(192f, 176f, 160f)
    eq("full fits at 48", com.lulabs.consolu.term.TermSearchRules.compactCountPlan(328f, fixed, 0, 70f, 60f, 48f), 0)
    eq("short at 48", com.lulabs.consolu.term.TermSearchRules.compactCountPlan(328f, fixed, 0, 109f, 87f, 48f), 1)
    eq("short at 44", com.lulabs.consolu.term.TermSearchRules.compactCountPlan(328f, fixed, 0, 109f, 91f, 48f), 4 + 1)
    eq("two rows", com.lulabs.consolu.term.TermSearchRules.compactCountPlan(328f, fixed, 0, 200f, 150f, 48f), -1)
    eq("zh 萬 from 10,000", com.lulabs.consolu.term.TermSearchRules.shortTotalUnit(10000, true), 10000)
    eq("EN K", com.lulabs.consolu.term.TermSearchRules.shortTotalUnit(10000, false), 1000)
    check("pure (no imports)", R.name.isNotEmpty())
}

fun main() {
    val src = File(System.getProperty("fix52.src") ?: "app/src/main/java")
    val res = File(System.getProperty("fix52.res") ?: "app/src/main/res")
    try { idnCases() } catch (t: Throwable) { check("idn group threw", false, t.toString()) }
    try { tokenCases() } catch (t: Throwable) { check("token group threw", false, t.toString()) }
    try { countCases() } catch (t: Throwable) { check("count group threw", false, t.toString()) }
    try { shapeCases(src) } catch (t: Throwable) { check("shape group threw", false, t.toString()) }
    try { stringCases(res) } catch (t: Throwable) { check("strings group threw", false, t.toString()) }
    for ((g, v) in groups) println("  $g: ${v[0]} pass, ${v[1]} fail")
    for (f in failures) println("FAIL $f")
    println("FIX52 TEST: $pass pass, $fail fail")
    if (fail > 0) System.exit(1)
}

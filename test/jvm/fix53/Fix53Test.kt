// Lu Labs — Consolu 1.2, lane fix53 (coordinator C31): JVM tests for rev-vc47b MUST-A / SHOULD-1 / SHOULD-2 / NIT-1 /
// NIT-3 / NIT-5 / NIT-7. Pure rules (no android.*; tools/fix53_test.sh gates that): core/cf/AccessHost.kt, core/model
// (QuickConnect, Model); plus the code shapes of the Android call sites and the strings, read by path:
//   -Dfix53.src=app/src/main/java  -Dfix53.res=app/src/main/res
// Groups: idn (MUST-A, SHOULD-1, NIT-1) · sweep (every code point) · text (SHOULD-2, NIT-7, NIT-5 strings) · shape
package com.lulabs.consolu.fix53

import com.lulabs.consolu.core.cf.AccessHost
import com.lulabs.consolu.core.model.Host
import com.lulabs.consolu.core.model.HostField
import com.lulabs.consolu.core.model.HostKind
import com.lulabs.consolu.core.model.ParseErrorCode
import com.lulabs.consolu.core.model.QuickConnect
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

private fun err(h: String): ParseErrorCode? = (QuickConnect.validateHostname(h) as? QuickConnect.Result.Err)?.error?.code
private fun cp(c: Int) = String(Character.toChars(c))
private fun hex(c: Int) = "U+%04X".format(c)

/** Refused everywhere: AccessHost null (and ascii throws), QuickConnect IDN_AMBIGUOUS, toAsciiHost null. */
private fun refused(h: String, why: String) {
    eq("AccessHost refuses $why", AccessHost.asciiOrNull(h), null)
    check("AccessHost.ascii throws for $why", runCatching { AccessHost.ascii(h) }.exceptionOrNull() is IllegalArgumentException)
    eq("QuickConnect refuses $why (IDN_AMBIGUOUS)", err(h), ParseErrorCode.IDN_AMBIGUOUS)
    eq("toAsciiHost null for $why", QuickConnect.toAsciiHost(h), null)
}

// ------------------------------------------------------------------------------------------------ idn
private fun idnCases() {
    group = "idn"
    // MUST-A: the five Corrigendum #4 characters + both whole blocks
    for (c in listOf(0x2F868, 0x2F874, 0x2F91F, 0x2F95F, 0x2F9BF)) refused("x${cp(c)}y.example", "Corrigendum #4 ${hex(c)}")
    for (c in listOf(0xF900, 0xF951, 0xFA0E, 0xFAFF, 0x2F800, 0x2FA1D, 0x2FA1F)) refused("a${cp(c)}b.example", "CJK compatibility ${hex(c)}")
    var blockOk = true; var firstBad = -1
    for (c in (0xF900..0xFAFF) + (0x2F800..0x2FA1F)) {
        if (!AccessHost.ambiguousCodePoint(c) || !QuickConnect.idnAmbiguousCodePoint(c)) { blockOk = false; if (firstBad < 0) firstBad = c }
    }
    check("every code point of U+F900–U+FAFF and U+2F800–U+2FA1F is in both reject sets", blockOk, "first missing ${hex(firstBad)}")
    check("neighbours stay allowed (U+2FA20 and U+FB00 are outside the blocks)",
        !AccessHost.ambiguousCodePoint(0x2FA20) && !QuickConnect.idnAmbiguousCodePoint(0x2FA20) && !AccessHost.ambiguousCodePoint(0xFB00))
    // SHOULD-1: unassigned in Unicode 3.2 → refused (no ALLOW_UNASSIGNED)
    refused("\u1E9E.de", "ẞ U+1E9E (unassigned in 3.2)")
    refused("stra\u1E9Ee.example", "ẞ inside a name")
    refused("a\u023Ab.example", "Ⱥ U+023A")
    refused("a\u1D2Cb.example", "ᴬ U+1D2C")
    refused("a\u1C90b.example", "Georgian Mtavruli U+1C90")
    eq("a really bad IDN (prohibited U+06DD) stays BAD_IDN", err("a\u06DDb.example"), ParseErrorCode.BAD_IDN)
    eq("AccessHost refuses prohibited U+06DD", AccessHost.asciiOrNull("a\u06DDb.example"), null)
    // still fine
    val good = listOf("例子.台灣" to "xn--fsqu00a.xn--kpry57d", " SSH.Example.COM. " to "ssh.example.com",
        "Bücher.example" to "xn--bcher-kva.example", "xn--fsqu00a.xn--kpry57d" to "xn--fsqu00a.xn--kpry57d", "localhost" to "localhost")
    for ((h, want) in good) {
        eq("AccessHost ok: '$h'", AccessHost.asciiOrNull(h), want)
        eq("QuickConnect ok: '$h'", QuickConnect.toAsciiHost(h), want)
    }
    eq("ASCII passthrough keeps '_' for Direct / Jump", QuickConnect.toAsciiHost("a_b.lan"), "a_b.lan")
    // NIT-1: label-cutting compatibility characters
    for ((c, why) in listOf(0x2488 to "⒈", 0x249B to "⒛", 0x2024 to "one dot leader ․", 0x2025 to "‥", 0x2026 to "…",
        0xFE52 to "small full stop ﹒", 0xFE30 to "︰", 0x33C2 to "㏂", 0x33C7 to "㏇", 0x33D8 to "㏘")) refused("a${cp(c)}b.com", "$why ${hex(c)}")
    // NIT-1 decision: the three ideographic / fullwidth / halfwidth full stops are '.', like browsers
    for ((h, why) in listOf("例子。台灣" to "U+3002", "例子．台灣" to "U+FF0E", "例子｡台灣" to "U+FF61", "例子.台灣。" to "trailing U+3002")) {
        eq("AccessHost: $why counts as '.'", AccessHost.asciiOrNull(h), "xn--fsqu00a.xn--kpry57d")
        eq("QuickConnect: $why counts as '.'", QuickConnect.toAsciiHost(h), "xn--fsqu00a.xn--kpry57d")
    }
    eq("AccessHost: ASCII name with U+3002", AccessHost.asciiOrNull("ssh。example。com"), "ssh.example.com")
    eq("QuickConnect: ASCII name with U+3002", QuickConnect.toAsciiHost("ssh。example。com"), "ssh.example.com")
    eq("AccessHost: 。。 is an empty label", AccessHost.asciiOrNull("a。。b.example"), null)
    eq("QuickConnect: 。。 is an empty label", err("a。。b.example"), ParseErrorCode.EMPTY_LABEL)
    val v4 = QuickConnect.validateHostname("1。2。3。4") as? QuickConnect.Result.Ok
    check("QuickConnect: 1。2。3。4 is the IPv4 1.2.3.4 (as in browsers)", v4?.target?.kind == HostKind.IPV4 && v4?.target?.asciiHostname == "1.2.3.4", "got $v4")
    eq("labelCount", listOf(AccessHost.labelCount("a"), AccessHost.labelCount("a.b.c")), listOf(1, 3))
    // Host.validate uses the same rule for every route
    fun fields(h: Host) = h.validate().map { it.field to it.error.code }
    check("Direct: ẞ address refused (IDN_AMBIGUOUS)", (HostField.HOSTNAME to ParseErrorCode.IDN_AMBIGUOUS) in
        fields(Host(id = "d", name = "", hostname = "stra\u1E9Ee.example", username = "ops")))
    check("Direct: ⒈ address refused (IDN_AMBIGUOUS)", (HostField.HOSTNAME to ParseErrorCode.IDN_AMBIGUOUS) in
        fields(Host(id = "d", name = "", hostname = "a\u2488b.com", username = "ops")))
}

// ------------------------------------------------------------------------------------------------ sweep
private fun sweepCases() {
    group = "sweep"
    // the two copies agree on every code point (MUST-A set and NIT-1 label-cut rule)
    var sameA = true; var sameC = true; var nA = 0; var nC = 0; var dA = -1; var dC = -1
    for (c in 0..0x10FFFF) {
        val a = AccessHost.ambiguousCodePoint(c); val q = QuickConnect.idnAmbiguousCodePoint(c)
        if (a != q) { sameA = false; if (dA < 0) dA = c }
        if (a) nA++
        val ca = AccessHost.labelCutCodePoint(c); val cq = QuickConnect.idnLabelCutCodePoint(c)
        if (ca != cq) { sameC = false; if (dC < 0) dC = c }
        if (ca) nC++
    }
    check("ambiguous sets identical over U+0000–U+10FFFF", sameA, "first diff ${hex(dA)}")
    eq("ambiguous set size (278 fix52 + 512 + 544)", nA, 1334)
    check("label-cut rules identical over U+0000–U+10FFFF", sameC, "first diff ${hex(dC)}")
    println("  (label-cut code points on this JDK: $nC)")
    check("label-cut rule covers the named ones and never the 3 accepted full stops",
        listOf(0x2024, 0x2025, 0x2026, 0x2488, 0x249B, 0x33C2, 0x33C7, 0x33D8, 0xFE30, 0xFE52).all { AccessHost.labelCutCodePoint(it) } &&
            listOf(0x3002, 0xFF0E, 0xFF61, '.'.code).none { AccessHost.labelCutCodePoint(it) })
    // every code point in a name: what AccessHost accepts keeps its labels, and QuickConnect gives the same wire name
    var accepted = 0; var relabel = 0; var disagree = 0; var qcOnly = 0; var firstR = -1; var firstD = -1; var firstQ = -1
    val seps = setOf(0x3002, 0xFF0E, 0xFF61)
    for (c in 0x80..0x10FFFF) {
        if (c in 0xD800..0xDFFF || c in seps) continue
        val h = "a${cp(c)}b.example"
        val a = AccessHost.asciiOrNull(h)
        val q = QuickConnect.toAsciiHost(h)
        if (a != null) {
            accepted++
            if (a.count { it == '.' } != 1) { relabel++; if (firstR < 0) firstR = c }
            if (q != a) { disagree++; if (firstD < 0) firstD = c }
        } else if (q != null && !q.contains('_')) { qcOnly++; if (firstQ < 0) firstQ = c }
        if (a != null && AccessHost.ambiguousCodePoint(c)) { relabel++; if (firstR < 0) firstR = c }
    }
    println("  (sweep: $accepted code points accepted inside a name)")
    check("sweep: something is still accepted (sanity)", accepted > 50000, "accepted $accepted")
    eq("sweep: no accepted name changes its label count", relabel, 0)
    if (relabel > 0) println("  first relabel ${hex(firstR)}")
    eq("sweep: QuickConnect gives the same wire name wherever AccessHost accepts", disagree, 0)
    if (disagree > 0) println("  first disagreement ${hex(firstD)}")
    eq("sweep: QuickConnect accepts nothing AccessHost refuses (except '_' names)", qcOnly, 0)
    if (qcOnly > 0) println("  first QuickConnect-only ${hex(firstQ)}")
}

// ------------------------------------------------------------------------------------------------ text
private fun strings(res: File, d: String): Map<String, String> {
    val out = LinkedHashMap<String, String>()
    for (m in Regex("""<string name="([a-z0-9_]+)">([^<]*)</string>""").findAll(File(res, "$d/strings.xml").readText())) out[m.groupValues[1]] = m.groupValues[2]
    return out
}

private fun textCases(res: File) {
    group = "text"
    val m = ParseErrorCode.IDN_AMBIGUOUS
    check("SHOULD-2 EN: no 'type it without', says DNS + xn--", !m.en.contains("without") && m.en.contains("DNS") && m.en.contains("xn--") &&
        m.en.contains("Remove invisible characters"))
    check("SHOULD-2 zh: no 請去掉這個字元, says DNS + xn-- (Taiwan terms)", !m.zhTW.contains("去掉這個字元") && m.zhTW.contains("DNS") &&
        m.zhTW.contains("xn--") && m.zhTW.contains("看不見的字元請直接刪除") && m.zhTW.contains("伺服器") && !m.zhTW.contains("服务器"))
    val en = strings(res, "values"); val zh = strings(res, "values-zh-rTW")
    val be = en.getValue("fx55_err_host_unsafe_b"); val bz = zh.getValue("fx55_err_host_unsafe_b")
    check("SHOULD-2 card EN", !be.contains("without it") && be.contains("xn--") && be.contains("DNS") && be.startsWith("%1\$s "))
    check("SHOULD-2 card zh", !bz.contains("不含這個字元") && bz.contains("xn--") && bz.contains("DNS") && bz.startsWith("%1\$s "))
    eq("NIT-7 EN wording", en["fx55_token_auto_dropped"], "The token picked for you was for another Access hostname, so Token is back to “New service token”.")
    eq("NIT-7 zh unchanged", zh["fx55_token_auto_dropped"], "自動選取的權杖屬於另一個 Access 主機名稱，這台主機已改回「新的服務權杖」。")
    check("NIT-7 matches the picker's own labels", en["fx50_token_pick"] == "Token" && en["fx50_token_new"] == "New service token")
    eq("NIT-5 detail EN", en["fx56_errd_host_name"], "The host name has a character that could lead to a different server, so nothing was sent.")
    eq("NIT-5 detail zh", zh["fx56_errd_host_name"], "主機名稱含有可能連到其他伺服器的字元，所以沒有送出任何資料。")
    check("NIT-5 detail: no Cloudflare wording", !en.getValue("fx56_errd_host_name").contains("Cloudflare") && !zh.getValue("fx56_errd_host_name").contains("Cloudflare"))
    eq("fx56 keys EN = zh", en.keys.filter { it.startsWith("fx56_") }, zh.keys.filter { it.startsWith("fx56_") })
    check("fx56 right after the fx55 block", listOf("values", "values-zh-rTW").all { d ->
        val t = File(res, "$d/strings.xml").readText()
        val a = t.indexOf("name=\"fx55_search_total_ten_thousand\""); val b = t.indexOf("name=\"fx56_errd_host_name\"")
        a in 0 until b && !t.substring(a, b).contains("name=\"cl_")
    })
    val nm = Regex("(?i)\\b(example-" + "owner|example-" + "assistant)\\b")
    check("no personal / agent name in the changed strings", listOf(be, bz, en.getValue("fx56_errd_host_name"), zh.getValue("fx56_errd_host_name"),
        m.en, m.zhTW, en.getValue("fx55_token_auto_dropped")).none { nm.containsMatchIn(it) })
}

// ------------------------------------------------------------------------------------------------ shape
private fun shapeCases(src: File) {
    group = "shape"
    val ah = read(src, "core/cf/AccessHost.kt")
    check("SHOULD-1: AccessHost converts with flags 0, no ALLOW_UNASSIGNED", ah.contains("IDN.toASCII(h, 0)") &&
        !fnBody(ah, "fun asciiOrNull(hostname: String)").contains("ALLOW_UNASSIGNED") && !ah.contains("IDN.ALLOW_UNASSIGNED"))
    check("AccessHost still self-contained (java.net.IDN, no core/model / android import)", ah.contains("import java.net.IDN") &&
        !ah.contains("import com.lulabs.consolu.core.model") && !ah.contains("import android."))
    val ao = fnBody(ah, "fun asciiOrNull(hostname: String)")
    check("NIT-1: AccessHost maps the full stops before the trim, then cutsLabels + label-count backstop",
        ao.contains("mapDots(hostname.trim()).trimEnd('.')") && ao.contains("ambiguous(h) || cutsLabels(h)") && ao.contains("labelCount(a) != labelCount(h)"))
    val qc = read(src, "core/model/QuickConnect.kt")
    val vh = fnBody(qc, "fun validateHostname(raw: String): Result")
    check("SHOULD-1: QuickConnect converts with flags 0 first; ALLOW_UNASSIGNED only to word the error",
        vh.indexOf("IDN.toASCII(name, 0)") in 0 until vh.indexOf("IDN.toASCII(name, IDN.ALLOW_UNASSIGNED)") &&
            vh.contains("if (unassigned) ParseErrorCode.IDN_AMBIGUOUS else ParseErrorCode.BAD_IDN"))
    check("NIT-1: QuickConnect maps full stops first + cut check + label-count backstop", vh.contains("val h = mapIdnDots(raw.trim())") &&
        vh.contains("if (idnCutsLabels(name)) return err(ParseErrorCode.IDN_AMBIGUOUS, h)") &&
        vh.contains("if (lowerAscii.count { it == '.' } != name.count { it == '.' }) return err(ParseErrorCode.IDN_AMBIGUOUS, h)"))
    val act = read(src, "ui/hosts/HostEditActivity.kt")
    val ds = fnBody(act, "private fun dropStaleAutoPick(atAction: Boolean)")
    check("NIT-3b: token gone → vanished wording, else 'another hostname'",
        ds.contains("val msg = if (c == null) getString(vanishedMsg()) else getString(R.string.fx55_token_auto_dropped)"))
    check("NIT-3a: one announcement (the snack's live region), no VaultUi.announce", ds.contains("stage.snack(msg)") && !ds.contains("VaultUi.announce("))
    val stage = read(src, "ui/kit/Stage.kt")
    check("NIT-3a premise: the snack is a polite live region", stage.contains("accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE"))
    val sc = read(src, "service/SshConnector.kt")
    val of = fnBody(sc, "fun of(cause: FailureCause?, netCode: String?): ErrorDetail")
    check("NIT-5: bad_host_name → ErrorDetail.HOST_NAME before the cause switch", of.indexOf("\"bad_host_name\" -> return HOST_NAME") in 0 until of.indexOf("return when (cause)"))
    // 1.2.6 fix59: TLS_HANDSHAKE was added after it (still additive: HOST_NAME, then the new entry last)
    check("NIT-5: HOST_NAME stays in order, additive entries after it", sc.contains("    HOST_NAME,\n") && sc.contains("    TLS_HANDSHAKE;\n") &&
        sc.indexOf("    HOST_NAME,\n") < sc.indexOf("    TLS_HANDSHAKE;\n"))
    check("fix52 pins kept: cause + card for bad_host_name", sc.contains("\"bad_host_name\" -> FailureCause.ACCESS_BAD_ORIGIN") &&
        sc.contains("\"bad_host_name\" -> ErrorCard.HOST_NAME_UNSAFE"))
    val fmt = read(src, "ui/common/Fmt.kt")
    check("NIT-5: Fmt.errorDetails words it", fnBody(fmt, "fun errorDetails(").contains("ErrorDetail.HOST_NAME -> R.string.fx56_errd_host_name"))
}

fun main() {
    val src = File(System.getProperty("fix53.src") ?: "app/src/main/java")
    val res = File(System.getProperty("fix53.res") ?: "app/src/main/res")
    try { idnCases() } catch (t: Throwable) { check("idn group threw", false, t.toString()) }
    val t0 = System.currentTimeMillis()
    try { sweepCases() } catch (t: Throwable) { check("sweep group threw", false, t.toString()) }
    println("  (sweep ${System.currentTimeMillis() - t0} ms)")
    try { textCases(res) } catch (t: Throwable) { check("text group threw", false, t.toString()) }
    try { shapeCases(src) } catch (t: Throwable) { check("shape group threw", false, t.toString()) }
    for ((g, v) in groups) println("  $g: ${v[0]} pass, ${v[1]} fail")
    for (f in failures) println("FAIL $f")
    println("FIX53 TEST: $pass pass, $fail fail")
    if (fail > 0) System.exit(1)
}

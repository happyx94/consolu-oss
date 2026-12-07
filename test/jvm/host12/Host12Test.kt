// Lu Labs — Consolu 1.2, lane host12 (coordinator C31): JVM tests for the host editor's token / IDN polish.
// Pure rules (no android.*; tools/host12_test.sh gates that): ui/hosts/BreakText.kt, HostIdn.kt, HostTokenChoice.kt (new rules),
// plus the code shapes of HostEditActivity / VaultTab and the fx52_* string resources, read by path:
//   -Dhost12.src=app/src/main/java  -Dhost12.res=app/src/main/res  -Dhost12.test=test/jvm
// Groups: breaks · wrap · idn · choice · shape · strings · fixtures
package com.lulabs.consolu.host12

import com.lulabs.consolu.core.model.CfIdentity
import com.lulabs.consolu.core.model.CfIdentityKind
import com.lulabs.consolu.ui.hosts.BreakText
import com.lulabs.consolu.ui.hosts.HostIdn
import com.lulabs.consolu.ui.hosts.HostTokenChoice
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

private const val Z = "\u200B"

// ------------------------------------------------------------------------------------------------ breaks
private fun breakCases() {
    group = "breaks"
    eq("bare hostname gets a mark after each dot", BreakText.shown("db01.prod.example.com"), "db01.${Z}prod.${Z}example.${Z}com")
    eq("clean(shown(x)) == x", BreakText.clean(BreakText.shown("db01.prod.example.com")), "db01.prod.example.com")
    eq("all six separators", BreakText.shown("a.b-c_d/e@f:g12345"), "a.${Z}b-${Z}c_${Z}d/${Z}e@${Z}f:${Z}g12345")
    eq("short run untouched (< MIN_RUN)", BreakText.shown("v1.2-beta"), "v1.2-beta")
    eq("sentence-like label: only the long run gets marks", BreakText.shown("Prod db01.prod.example.com"), "Prod db01.${Z}prod.${Z}example.${Z}com")
    eq("never after the run's last char", BreakText.shown("db01.prod.example.com."), "db01.${Z}prod.${Z}example.${Z}com.")
    eq("one mark after a separator group", BreakText.shown("build--runner--07"), "build--${Z}runner--${Z}07")
    eq("idempotent", BreakText.shown(BreakText.shown("db01.prod.example.com")), BreakText.shown("db01.prod.example.com"))
    eq("empty / null", listOf(BreakText.shown(""), BreakText.shown(null), BreakText.clean(null)), listOf("", "", ""))
    eq("plain words unchanged", BreakText.shown("New service token"), "New service token")
    eq("zh label unchanged", BreakText.shown("新的服務權杖"), "新的服務權杖")
    eq("ZWSP is not whitespace for the run split", '\u200B'.isWhitespace(), false)
    eq("no visible change: shown minus marks == input (10 samples)", listOf("db01.prod.example.com", "user@build-07.lan", "a_b_c_d_e_f_g_h",
        "ssh.internal.example.org", "x", "", "Token v1.2", "10.0.0.12:2222", "例子.台灣.example.com", "a/b/c/d/e/f/g/h").count {
        BreakText.clean(BreakText.shown(it)) != it }, 0)
    eq("IPv6 groups get marks after ':' (one per group)", BreakText.shown("2001:db8:85a3::8a2e"), "2001:${Z}db8:${Z}85a3::${Z}8a2e")
}

/**
 * A greedy line breaker with UAX#14-style opportunities for these strings: after a space or a ZWSP only (`.` before a letter
 * gives none, as on Minikin). Width = visible chars. Returns the number of FORCED (mid-word) breaks needed at [perLine].
 */
private fun forcedBreaks(s: String, perLine: Int): Int {
    var forced = 0
    var i = 0
    val n = s.length
    while (i < n) {
        var vis = 0; var j = i; var lastOpp = -1
        while (j < n) {
            val c = s[j]
            if (c != '\u200B') { if (vis == perLine) break; vis++ }
            if (c == ' ' || c == '\u200B') lastOpp = j + 1
            j++
        }
        if (j >= n) break
        if (lastOpp > i) i = lastOpp else { forced++; i = j }
        while (i < n && s[i] == ' ') i++
    }
    return forced
}

private fun wrapCases() {
    group = "wrap"
    // At Largest (2.0x, 26 sp) on 360 dp the chip has ~172 dp ≈ 11-13 chars; the sheet / Vault rows a bit more.
    val names = listOf("db01.prod.example.com", "build-runner-07.eu-west.example.org", "consolu-ssh-test.lab.example",
        "a1.b2.c3.d4.e5.f6.g7.h8.i9.j0", "edge_proxy_02.internal.example.net")
    for (w in listOf(10, 11, 12, 13, 14, 16, 18, 20)) {
        eq("raw names need mid-word breaks at $w chars/line (before the fix)", names.count { forcedBreaks(it, w) > 0 } > 0, true)
        eq("shown names need 0 mid-word breaks at $w chars/line", names.sumOf { forcedBreaks(BreakText.shown(it), w) }, 0)
    }
    // A single DNS label longer than a line can't be helped (no separator inside); stated, not hidden.
    eq("one 24-char label still needs a forced break at 12 (named limit)", forcedBreaks(BreakText.shown("averyveryverylonglabel24.example"), 12) > 0, true)
}

// ------------------------------------------------------------------------------------------------ idn
private fun idnCases() {
    group = "idn"
    eq("IDN name → punycode", HostIdn.connectsAs("例子.台灣"), "xn--fsqu00a.xn--kpry57d")
    eq("mixed IDN label", HostIdn.connectsAs("bücher.example"), "xn--bcher-kva.example")
    eq("trims and lowercases", HostIdn.connectsAs("  BÜCHER.example "), "xn--bcher-kva.example")
    eq("ASCII host → null", HostIdn.connectsAs("db01.prod.example.com"), null)
    eq("UPPER ASCII → null (wire form is only the lowercase)", HostIdn.connectsAs("DB01.Example.COM"), null)
    eq("IPv4 → null", HostIdn.connectsAs("10.0.0.12"), null)
    eq("blank / null → null", listOf(HostIdn.connectsAs(""), HostIdn.connectsAs("  "), HostIdn.connectsAs(null)), listOf(null, null, null))
    eq("invalid IDN → null (field validation speaks)", HostIdn.connectsAs("例子..台灣"), null)
    eq("matches QuickConnect.toAsciiHost (the connector's form)", HostIdn.connectsAs("例子.台灣"),
        com.lulabs.consolu.core.model.QuickConnect.toAsciiHost("例子.台灣"))
    val shown = BreakText.shown("xn--fsqu00a.xn--kpry57d")
    eq("caption value gets break marks too, clean = punycode", BreakText.clean(shown), "xn--fsqu00a.xn--kpry57d")
}

// ------------------------------------------------------------------------------------------------ choice (new HostTokenChoice rules)
private fun tok(id: String, host: String, label: String = "") =
    CfIdentity(id = id, accessHostname = host, kind = CfIdentityKind.SERVICE_TOKEN, label = label, vaultRef = "v-$id")

private fun choiceCases() {
    group = "choice"
    val a = tok("A", "ssh.example.com", "Alpha")
    val b = tok("B", "ssh.example.com", "Bravo")
    val c = tok("C", "other.example.com", "Charlie")
    val br = CfIdentity(id = "BR", accessHostname = "ssh.example.com", kind = CfIdentityKind.BROWSER, vaultRef = "v-BR")
    val all = listOf(a, b, c, br)
    val yes = { _: CfIdentity -> true }
    fun users(map: Map<String, Int>) = { id: String -> map[id] ?: 0 }
    // preselect: exactly one unused matching token with a secret
    eq("preselect: sole unused matching → it", HostTokenChoice.preselect(null, null, false, "ssh.example.com", all, yes, users(mapOf("B" to 1))), "A")
    eq("preselect: 2 unused matching → none", HostTokenChoice.preselect(null, null, false, "ssh.example.com", all, yes, users(emptyMap())), null)
    eq("preselect: case/trailing dot insensitive", HostTokenChoice.preselect(null, null, false, "SSH.Example.com.", all, yes, users(mapOf("B" to 2))), "A")
    eq("preselect: host has its own token → none", HostTokenChoice.preselect("B", null, false, "ssh.example.com", all, yes, users(mapOf("B" to 1))), null)
    eq("preselect: something already picked → none", HostTokenChoice.preselect(null, "C", false, "ssh.example.com", all, yes, users(mapOf("B" to 1))), null)
    eq("preselect: typed values → none", HostTokenChoice.preselect(null, null, true, "ssh.example.com", all, yes, users(mapOf("B" to 1))), null)
    eq("preselect: blank Access hostname → none", HostTokenChoice.preselect(null, null, false, " ", all, yes, users(mapOf("B" to 1))), null)
    eq("preselect: no match for the hostname → none", HostTokenChoice.preselect(null, null, false, "nope.example.com", all, yes, users(emptyMap())), null)
    eq("preselect: the unused one lacks its secret → none", HostTokenChoice.preselect(null, null, false, "ssh.example.com", all,
        { it.id != "A" }, users(mapOf("B" to 1))), null)
    eq("preselect: secret-less extra doesn't block the sole usable one", HostTokenChoice.preselect(null, null, false, "ssh.example.com", all,
        { it.id != "B" }, users(emptyMap())), "A")
    eq("preselect: browser identities never count", HostTokenChoice.preselect(null, null, false, "other.example.com", all, yes, users(emptyMap())), "C")
    val idn = tok("I", "例子.台灣")
    eq("preselect: IDN vs punycode compare equal", HostTokenChoice.preselect(null, null, false, "xn--fsqu00a.xn--kpry57d", listOf(idn), yes, users(emptyMap())), "I")
    // options keep / withOwn (NIT-3)
    val noSecretA = { x: CfIdentity -> x.id != "A" }
    eq("options without keep drops own secret-less A once moved off", HostTokenChoice.options(all, noSecretA, "B").map { it.id }, listOf("B", "C"))
    eq("options keep=A keeps it", HostTokenChoice.options(all, noSecretA, "B", "A").map { it.id }, listOf("A", "B", "C"))
    eq("withOwn == options(keep)", HostTokenChoice.withOwn(HostTokenChoice.options(all, noSecretA, "B"), all, "A").map { it.id },
        HostTokenChoice.options(all, noSecretA, "B", "A").map { it.id })
    eq("withOwn: own removed from Vault → unchanged", HostTokenChoice.withOwn(HostTokenChoice.options(all, noSecretA, "B"), all, "GONE").map { it.id }, listOf("B", "C"))
    eq("withOwn: null own → unchanged", HostTokenChoice.withOwn(listOf(b), all, null).map { it.id }, listOf("B"))
    eq("withOwn: no duplicate", HostTokenChoice.withOwn(listOf(a, b), all, "A").map { it.id }, listOf("A", "B"))
    eq("showChooser keep: only own secret-less → shown", HostTokenChoice.showChooser(listOf(a), { false }, null, "A"), true)
    eq("showChooser without keep: only own secret-less → hidden", HostTokenChoice.showChooser(listOf(a), { false }, null), false)
    eq("withOwn result never has a browser identity", HostTokenChoice.withOwn(HostTokenChoice.options(all, yes), all, "BR").any { it.kind == CfIdentityKind.BROWSER }, false)
    // clearsTyped (NIT-5) and announcePick (NIT-4)
    eq("clearsTyped: change + typed id", HostTokenChoice.clearsTyped(null, "A", true, false), true)
    eq("clearsTyped: change + typed secret", HostTokenChoice.clearsTyped("A", null, false, true), true)
    eq("clearsTyped: change, nothing typed", HostTokenChoice.clearsTyped(null, "A", false, false), false)
    eq("clearsTyped: same pick", HostTokenChoice.clearsTyped("A", "A", true, true), false)
    eq("announcePick: saved token yes, New no", listOf(HostTokenChoice.announcePick("A"), HostTokenChoice.announcePick(null)), listOf(true, false))
}

// ------------------------------------------------------------------------------------------------ shape
private fun code(text: String): String = text.lines().filterNot {
    val t = it.trim(); t.startsWith("//") || t.startsWith("*") || t.startsWith("/*")
}.joinToString("\n") { it.substringBefore(" // ") }

private fun fnBody(text: String, header: String): String {
    val i = text.indexOf(header); if (i < 0) return ""
    var depth = 0; var j = text.indexOf('{', i); if (j < 0) return ""
    val start = j
    while (j < text.length) { when (text[j]) { '{' -> depth++; '}' -> { depth--; if (depth == 0) return text.substring(start, j + 1) } }; j++ }
    return text.substring(start)
}

private fun shapeCases(src: File) {
    group = "shape"
    val dir = File(src, "com/lulabs/consolu/ui/hosts")
    val act = code(File(dir, "HostEditActivity.kt").readText())
    val vault = code(File(src, "com/lulabs/consolu/ui/vault/VaultTab.kt").readText())
    val noAndroid = Regex("(?m)^import android\\.")
    for (f in listOf("BreakText.kt", "HostIdn.kt", "HostTokenChoice.kt")) check("$f has no android.* import", !noAndroid.containsMatchIn(File(dir, f).readText()))
    val pick = fnBody(act, "private fun renderTokenPick()")
    check("SHOULD-1 chip shows BreakText.shown(title)", pick.contains("val text = BreakText.shown(title)") && pick.contains("PickerRow.keyChip(this, text,"))
    check("SHOULD-1 chip a11y reads the clean title", pick.contains("getString(R.string.fx50_token_pick_a11y, title)"))
    val sheet = fnBody(act, "private fun tokenSheet()")
    check("SHOULD-1 sheet title shown with marks, a11y clean", sheet.contains("RadioRow(this, BreakText.shown(title), null, R.color.cl_access)") && sheet.contains("cleanTitleA11y(r, title)"))
    check("SHOULD-1 sheet used-by line: marks shown, clean a11y", sheet.contains("BreakText.shown(used)") && sheet.contains("contentDescription = used"))
    check("SHOULD-1 Vault row title + used-by + clean row description", vault.contains("r.title(BreakText.shown(cfTitle(c)))") &&
        vault.contains("r.line(BreakText.shown(usedLine), R.color.cl_muted, maxLines = 2).contentDescription = usedLine") &&
        vault.contains("r.contentDescription = BreakText.clean(r.contentDescription)"))
    check("SHOULD-1 Vault menu + removed snack keep the clean title", vault.contains("Menus.show(act.stage, cfTitle(c), null") &&
        vault.contains("R.string.cl_cf_token_removed, cfTitle(c))"))
    val rc = fnBody(act, "private fun renderCf()")
    check("NIT-1 caption switches to fx52_token_gone_none with no chooser", rc.contains("tokenGone.setText(if (chooser) R.string.fx51_token_gone else R.string.fx52_token_gone_none)"))
    check("NIT-1 vanished snack has the no-chooser variant", fnBody(act, "private fun dropVanishedPick()").contains("R.string.fx52_token_vanished_none"))
    val rs = fnBody(act, "override fun onRestoreInstanceState(")
    check("NIT-2 restore snack only when the Token row is on screen", rs.contains("saved != originalTokenRef() && cf && cfUseToken) stage.snack("))
    check("NIT-3 sheet + chooser keep the host's own token", sheet.contains("HostTokenChoice.withOwn(HostTokenChoice.options(stores.cfIdentities.all(), ::hasSecret, tokenChoice), stores.cfIdentities.all(), originalTokenRef())") &&
        rc.contains("HostTokenChoice.showChooser(all, ::hasSecret, tokenChoice, originalTokenRef())"))
    check("NIT-4 no announce on a New pick", sheet.contains("if (HostTokenChoice.announcePick(id)) VaultUi.announce(tokenPick"))
    val undo = fnBody(act, "private fun offerTypedUndo(")
    check("NIT-5 typed values captured only when a pick clears them", sheet.contains("HostTokenChoice.clearsTyped(tokenChoice, id, cfId.value.isNotEmpty(), cfSecret.value.isNotEmpty())") &&
        sheet.contains("ClearedTyped(tokenChoice, chars(cfId), chars(cfSecret))"))
    check("NIT-5 snack with Undo restores + wipes", undo.contains("R.string.fx52_typed_cleared") && undo.contains("R.string.cl_undo") &&
        undo.contains("c.wipe()") && undo.contains("cfSecret.edit.setText(it, 0, it.size)"))
    check("NIT-5 no logging / no String copy / not saved", !Regex("Log\\.|println|(?<![A-Za-z])String\\(|\\.toString\\(|concatToString|putString|putCharArray").containsMatchIn(undo) &&
        !fnBody(act, "override fun onSaveInstanceState(").contains("clearedTyped"))
    check("NIT-5 wiped on destroy", fnBody(act, "override fun onDestroy()").contains("clearedTyped?.wipe()"))
    check("NIT-5 ClearedTyped wipes both arrays", act.contains("fun wipe() { id?.fill('\\u0000'); key?.fill('\\u0000') }"))
    val pre = fnBody(act, "private fun maybePreselect()")
    check("preselect via HostTokenChoice.preselect, once, only with a hostname", pre.contains("HostTokenChoice.preselect(originalTokenRef(), tokenChoice, typed, h,") &&
        pre.contains("if (preselectTried) return false") && pre.contains("if (h.isEmpty()) return false"))
    check("preselect runs on the Service token tap + caption shown while it's the pick", act.contains("val auto = maybePreselect()") &&
        rc.contains("tokenAuto.visibility = if (cfUseToken && autoPicked != null && tokenChoice == autoPicked) View.VISIBLE else View.GONE"))
    check("preselect caption is a muted CAPTION (existing pair)", act.contains("Ui.text(this, getString(R.string.fx52_token_auto), Type.CAPTION, R.color.cl_muted)"))
    val ah = fnBody(act, "private fun renderAddressHelper()")
    check("IDN caption via HostIdn.connectsAs, not over Cloudflare", ah.contains("if (cf) null else HostIdn.connectsAs(address.value)"))
    check("IDN caption: mono span on the ASCII form, clean a11y", ah.contains("TypefaceSpan(Ui.mono(this))") && ah.contains("getString(R.string.fx52_idn_connects_as, idn)"))
    check("IDN caption re-rendered on address edits + route changes", act.contains("renderAddressHelper()") &&
        fnBody(act, "private fun renderRoute()").contains("renderAddressHelper()"))
    check("jump helper kept", ah.contains("R.string.p4h_jump_address_helper"))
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
    val en = strings(res, "values", "fx52_"); val zh = strings(res, "values-zh-rTW", "fx52_")
    val want = listOf("fx52_idn_connects_as", "fx52_token_auto", "fx52_token_gone_none", "fx52_token_vanished_none", "fx52_typed_cleared")
    eq("EN has the 5 fx52 keys", en.keys.sorted(), want)
    eq("zh-TW has the same keys", zh.keys.sorted(), want)
    val fmt = Regex("%(\\d+\\$)?[sd]")
    eq("format specifiers match per key", want.filter { fmt.findAll(en[it] ?: "").count() != fmt.findAll(zh[it] ?: "").count() }, emptyList<String>())
    eq("only fx52_idn_connects_as has a format arg", want.filter { fmt.containsMatchIn(en[it] ?: "") }, listOf("fx52_idn_connects_as"))
    eq("NIT-1 EN wording (reviewer's)", en["fx52_token_gone_none"], "The token this host used was removed from Vault. Add a new one below.")
    eq("NIT-1 zh wording (reviewer's)", zh["fx52_token_gone_none"], "這台主機使用的權杖已從保管庫刪除，請在下方新增一個。")
    check("no 'Pick another' when nothing is left", !en.getValue("fx52_token_gone_none").contains("Pick") && !en.getValue("fx52_token_vanished_none").contains("Pick"))
    check("zh-TW Taiwan terms, no 令牌 / 客户端 / 删除 / 密钥", zh.values.none { v -> listOf("令牌", "客户端", "删除", "密钥").any { v.contains(it) } } &&
        zh.getValue("fx52_typed_cleared").contains("用戶端密碼") && zh.getValue("fx52_token_auto").contains("權杖"))
    check("no secret / ID-looking text in any string", (en.values + zh.values).none { it.contains(".access") })
    check("strings sit right after the fx51 block (one contiguous block)", listOf("values", "values-zh-rTW").all { d ->
        val t = File(res, "$d/strings.xml").readText()
        val i51 = t.indexOf("name=\"fx51_token_vanished\""); val i52 = t.indexOf("name=\"fx52_token_gone_none\"")
        i51 in 0 until i52 && !t.substring(i51, t.indexOf("name=\"fx52_idn_connects_as\"")).contains("name=\"cl_") })
}

fun main() {
    val src = File(System.getProperty("host12.src") ?: "app/src/main/java")
    val res = File(System.getProperty("host12.res") ?: "app/src/main/res")
    val test = File(System.getProperty("host12.test") ?: "test/jvm")
    breakCases(); wrapCases(); idnCases(); choiceCases()
    shapeCases(src)
    stringCases(res)
    group = "fixtures"
    val nm = Regex("(?i)\\b(example-" + "owner|example-" + "assistant)\\b")
    val left = File(test, "host12").walkTopDown().filter { it.isFile }.flatMap { f ->
        f.readLines().mapIndexedNotNull { i, l -> if (nm.containsMatchIn(l)) "${f.name}:${i + 1}" else null } }.toList()
    eq("no personal / agent name in test/jvm/host12", left, emptyList<String>())
    for ((g, n) in groups) println("  $g: ${n[0]} pass, ${n[1]} fail")
    for (f in failures) println("FAIL $f")
    println("Host12Test: $pass passed, $fail failed")
    if (fail > 0) System.exit(1)
}

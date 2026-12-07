// Lu Labs — Consolu 1.2.9, lane fix65 (C42-C): JVM tests for the rev-vc56 follow-ups on top of fix64.
// Pure rules (no android.*; tools/fix65_test.sh gates that): core/model (QuickConnect, Host), ui/kit/StageA11y.kt,
// ui/hosts/HostIdn.kt; plus the code shapes of the Android call sites and the strings, read by path:
//   -Dfix65.src=app/src/main/java  -Dfix65.res=app/src/main/res
// The restore behaviour itself (MUST-1: a bidi-user host, its pins and a Jump chain through it survive a backup restore)
// runs against real stores in test/jvm/power/BackupIoTest.kt (power suite), fix65_must1_* tests.
// Groups: must1 (restore rule + code shape) · should1 (U+061C) · nit1 (chrome origin order) · nit2 (stage a11y) · nit4 (strings)
package com.lulabs.consolu.fix65

import com.lulabs.consolu.core.model.Host
import com.lulabs.consolu.core.model.HostField
import com.lulabs.consolu.core.model.ParseErrorCode
import com.lulabs.consolu.core.model.QuickConnect
import com.lulabs.consolu.ui.hosts.HostIdn
import com.lulabs.consolu.ui.kit.StageA11y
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

private fun strings(dir: File): Map<String, String> {
    val out = HashMap<String, String>()
    val re = Regex("<string name=\"([^\"]+)\"[^>]*>(.*?)</string>", RegexOption.DOT_MATCHES_ALL)
    dir.listFiles { f -> f.name.endsWith(".xml") }?.forEach { f -> for (m in re.findAll(f.readText())) out[m.groupValues[1]] = m.groupValues[2] }
    return out
}

/** The restore rule as BackupIo.restoreProblems states it (the real one runs in BackupIoTest; this pins the model side). */
private fun restoreKeeps(h: Host): Boolean =
    h.validate().none { !(it.field == HostField.USERNAME && it.error.code == ParseErrorCode.USER_HIDDEN_MARK) }

// ------------------------------------------------------------------------------------------------ MUST-1
private fun must1Cases(src: File) {
    group = "must1"
    val base = Host(id = "a", name = "a", hostname = "a.example.com", username = "root")
    check("clean host kept", restoreKeeps(base))
    for (c in listOf('\u061C', '\u200E', '\u200F', '\u202E', '\u2066', '\u2069')) {
        val h = base.copy(username = "ro${c}ot")
        val errs = h.validate()
        check("U+%04X user: Host.validate has exactly one problem, USER_HIDDEN_MARK".format(c.code),
            errs.size == 1 && errs[0].field == HostField.USERNAME && errs[0].error.code == ParseErrorCode.USER_HIDDEN_MARK, "$errs")
        check("U+%04X user: restore keeps it".format(c.code), restoreKeeps(h))
    }
    // Still dropped, as before fix64.
    check("space + mark → BAD_USER wins → dropped", !restoreKeeps(base.copy(username = "ro ot\u202E")))
    check("too long + mark → USER_TOO_LONG wins → dropped", !restoreKeeps(base.copy(username = "\u202E" + "a".repeat(300))))
    check("empty user → dropped", !restoreKeeps(base.copy(username = "")))
    check("bad hostname with a mark user → dropped", !restoreKeeps(base.copy(hostname = "bad host!", username = "ro\u202Eot")))
    check("bad port with a mark user → dropped", !restoreKeeps(base.copy(port = 0, username = "ro\u202Eot")))
    // Code shape: sanitizeHost uses the rule, read() still drops via sanitizeHost, the editor still refuses.
    val bio = read(src, "data/BackupIo.kt")
    val san = fnBody(bio, "internal fun sanitizeHost(h: Host)")
    check("sanitizeHost uses restoreProblems", san.contains("restoreProblems(clean).isEmpty()") && !san.contains("clean.validate()"))
    val rp = fnBody(bio, "internal fun restoreProblems(h: Host)")
    check("restoreProblems filters only USERNAME + USER_HIDDEN_MARK",
        bio.contains("h.validate().filterNot { it.field == HostField.USERNAME && it.error.code == ParseErrorCode.USER_HIDDEN_MARK }"), rp)
    check("read() still routes hosts through sanitizeHost", bio.contains("val (clean, dropped) = sanitizeHost(h)"))
    check("editor still refuses on Save (validate, not restoreProblems)",
        !read(src, "ui/hosts/HostEditActivity.kt").contains("restoreProblems"))
}

// ------------------------------------------------------------------------------------------------ SHOULD-1
private fun should1Cases() {
    group = "should1"
    check("U+061C is a bidi control (core + HostIdn)", QuickConnect.isBidiControl('\u061C') && HostIdn.isBidiControl('\u061C'))
    eq("validateUsername refuses ro\\u061Cot", QuickConnect.validateUsername("ro\u061Cot", true)?.code, ParseErrorCode.USER_HIDDEN_MARK)
    eq("…detail = mark index", QuickConnect.validateUsername("ro\u061Cot", true)?.detail, "2")
    val r = QuickConnect.parse("ro\u061Cot@host.example")
    check("Quick Connect refuses U+061C", r is QuickConnect.Result.Err && r.error.code == ParseErrorCode.USER_HIDDEN_MARK, "$r")
    val r2 = QuickConnect.parse("ssh -l ro\u061Cot host.example")
    check("ssh -l form refuses U+061C", r2 is QuickConnect.Result.Err && r2.error.code == ParseErrorCode.USER_HIDDEN_MARK, "$r2")
    check("hostname with U+061C still refused", QuickConnect.validateHostname("ssh\u061C.example.com") is QuickConnect.Result.Err)
    // Unicode Bidi_Control = U+061C, U+200E/F, U+202A..202E, U+2066..2069 (12 code points); nothing else in the BMP.
    var n = 0; val extra = ArrayList<String>()
    for (cp in 0..0xFFFF) if (QuickConnect.isBidiControl(cp.toChar())) {
        n++
        val ok = cp == 0x061C || cp == 0x200E || cp == 0x200F || cp in 0x202A..0x202E || cp in 0x2066..0x2069
        if (!ok) extra.add("U+%04X".format(cp))
    }
    eq("isBidiControl = exactly the 12 Bidi_Control code points", n to extra, 12 to emptyList<String>())
    // Arabic letters themselves still pass (RTL letters in user names are allowed).
    eq("Arabic letters still OK", QuickConnect.validateUsername("\u0639\u0644\u064A", true), null)
}

// ------------------------------------------------------------------------------------------------ NIT-1
private fun nit1Cases(src: File) {
    group = "nit1"
    val ws = read(src, "ui/workspace/WorkspaceActivity.kt")
    val enter = fnBody(ws, "private fun enterChrome(forward: Boolean, chord: String)")
    val iFrom = enter.indexOf("val from = currentFocus")
    val iOrigin = enter.indexOf("if (!chromeMode) chromeOrigin = currentFocus")
    val iPolicy = enter.indexOf("updateFocusPolicy() // chrome focusable")
    val iRule = enter.indexOf("KeyRouting.chromeEnterIndex")
    check("from read once", iFrom >= 0 && enter.indexOf("val from = currentFocus", iFrom + 1) < 0)
    check("from read right after chromeOrigin", iOrigin in 0 until iFrom)
    check("from read before updateFocusPolicy()", iFrom in 0 until iPolicy, "from=$iFrom policy=$iPolicy")
    check("from read before chromeMode = true", iFrom in 0 until enter.indexOf("chromeMode = true"))
    check("rule still uses from", iPolicy in 0 until iRule &&
        enter.contains("order.getOrNull(KeyRouting.chromeEnterIndex(order.size, forward, order.indexOfFirst { it === from }))"))
}

// ------------------------------------------------------------------------------------------------ NIT-2
private fun nit2Cases(src: File) {
    group = "nit2"
    eq("content hidden while an overlay shows (NO_HIDE_DESCENDANTS 4)", StageA11y.contentImportance(true), 4)
    eq("content AUTO once none shows (0)", StageA11y.contentImportance(false), 0)
    val st = read(src, "ui/kit/Stage.kt")
    val trap = fnBody(st, "private fun refreshFocusTrap()")
    check("refreshFocusTrap sets content a11y from top != null",
        trap.contains("content.importantForAccessibility = StageA11y.contentImportance(top != null)"))
    check("…after the content focusability branch, so both change together",
        trap.indexOf("contentFocusability = -1") in 0 until trap.indexOf("StageA11y.contentImportance(top != null)"))
    check("leaving() refreshes the trap (so the screen is back as the last overlay starts closing)",
        fnBody(st, "internal fun leaving(o: Overlay)").contains("refreshFocusTrap()"))
    // Simulated close of the last overlay: showing=false → leaving → content AUTO before remove() runs.
    data class O(val name: String, var showing: Boolean)
    val stack = mutableListOf(O("sheet", true))
    fun content() = StageA11y.contentImportance(stack.any { it.showing })
    eq("sheet open: content hidden", content(), 4)
    stack[0].showing = false
    eq("sheet closing (still on the stage): content back", content(), 0)
    eq("closing sheet itself hidden", StageA11y.overlayImportance(false), 4)
    stack.add(O("dialog", true))
    eq("new overlay while the old one exits: content hidden again", content(), 4)
}

// ------------------------------------------------------------------------------------------------ NIT-4
private fun nit4Cases(src: File, res: File) {
    group = "nit4"
    val en = strings(File(res, "values")); val zh = strings(File(res, "values-zh-rTW"))
    val k = "fx65_user_marks_error"
    check("$k in EN + zh, translated, no format args", !en[k].isNullOrBlank() && !zh[k].isNullOrBlank() && en[k] != zh[k] &&
        en[k]?.contains('%') == false && zh[k]?.contains('%') == false)
    val btnEn = en["fx64_user_marks_remove"] ?: "?"; val btnZh = zh["fx64_user_marks_remove"] ?: "?"
    check("EN editor line names the button", en[k]?.contains("Tap $btnEn") == true, "${en[k]}")
    check("zh editor line names the button", zh[k]?.contains("「$btnZh」") == true, "${zh[k]}")
    val term = "隱藏標記"
    check("one zh term: button", btnZh.contains(term))
    check("one zh term: removed snack", zh["fx64_user_marks_removed"]?.contains(term) == true)
    check("one zh term: editor line", zh[k]?.contains(term) == true)
    check("one zh term: core message", ParseErrorCode.USER_HIDDEN_MARK.zhTW.contains(term))
    check("old zh term gone (看不見的文字方向標記)", !ParseErrorCode.USER_HIDDEN_MARK.zhTW.contains("看不見") && zh[k]?.contains("看不見") == false)
    check("EN: 'hidden mark' in the core message, editor line and button",
        ParseErrorCode.USER_HIDDEN_MARK.en.contains("hidden mark") && en[k]?.contains("hidden mark") == true && btnEn.contains("hidden mark"))
    check("core message (Quick Connect has no Remove button) doesn't name one",
        !ParseErrorCode.USER_HIDDEN_MARK.en.contains("Remove hidden marks") && !ParseErrorCode.USER_HIDDEN_MARK.zhTW.contains("移除隱藏標記"))
    check("core message says delete the name (the mark can't be seen)",
        ParseErrorCode.USER_HIDDEN_MARK.en.contains("Delete the name and type it again") && ParseErrorCode.USER_HIDDEN_MARK.zhTW.contains("請刪除名稱後重新輸入"))
    val act = read(src, "ui/hosts/HostEditActivity.kt")
    check("editor shows fx65 line for USER_HIDDEN_MARK",
        act.contains("e.field == HostField.USERNAME && e.error.code == ParseErrorCode.USER_HIDDEN_MARK -> getString(R.string.fx65_user_marks_error)"))
    check("…before the generic parse-error branch",
        act.indexOf("R.string.fx65_user_marks_error") in 0 until act.indexOf("else -> Fmt.parseError(this, e.error)"))
}

fun main() {
    val src = File(System.getProperty("fix65.src") ?: "app/src/main/java")
    val res = File(System.getProperty("fix65.res") ?: "app/src/main/res")
    for (step in listOf<() -> Unit>({ must1Cases(src) }, { should1Cases() }, { nit1Cases(src) }, { nit2Cases(src) }, { nit4Cases(src, res) })) {
        try { step() } catch (t: Throwable) { fail++; failures.add("[$group] threw ${t.javaClass.simpleName}: ${t.message}") }
    }
    for ((g, c) in groups) println("  $g: ${c[0]} pass, ${c[1]} fail")
    for (f in failures) println("FAIL $f")
    println("FIX65 TESTS: $pass pass, $fail fail")
    if (fail > 0) System.exit(1)
}

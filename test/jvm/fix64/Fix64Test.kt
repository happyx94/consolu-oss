// Lu Labs — Consolu 1.2.9, lane fix64 (C42-B): JVM tests for the vc55 follow-ups.
// Pure rules (no android.*; tools/fix64_test.sh gates that): term/KeyRouting.java (javac), ui/kit/StageA11y.kt,
// ui/hosts/HostIdn.kt, HostText.kt, BreakText.kt, core/model (QuickConnect, Host); plus the code shapes of the Android call
// sites and the strings, read by path:  -Dfix64.src=app/src/main/java  -Dfix64.res=app/src/main/res
// Groups: a11y (1, key-delete confirm) · nits (2) · bidi (3) · chrome (4) · strings
package com.lulabs.consolu.fix64

import com.lulabs.consolu.core.model.ParseErrorCode
import com.lulabs.consolu.core.model.QuickConnect
import com.lulabs.consolu.term.KeyRouting
import com.lulabs.consolu.ui.hosts.HostIdn
import com.lulabs.consolu.ui.hosts.HostText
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

// ------------------------------------------------------------------------------------------------ 1 a11y
private fun a11yCases(src: File) {
    group = "a11y"
    eq("top overlay AUTO (= View.IMPORTANT_FOR_ACCESSIBILITY_AUTO 0)", StageA11y.overlayImportance(true), 0)
    eq("lower / closing overlay hidden (= NO_HIDE_DESCENDANTS 4)", StageA11y.overlayImportance(false), 4)
    val st = read(src, "ui/kit/Stage.kt")
    val trap = fnBody(st, "private fun refreshFocusTrap()")
    check("focus trap loop sets importantForAccessibility per overlay", trap.contains("o.importantForAccessibility = StageA11y.overlayImportance(on)"))
    check("…with on = (o === top)", trap.indexOf("val on = o === top") in 0 until trap.indexOf("o.importantForAccessibility"))
    check("top = topShowing() (a closing overlay isn't top)", trap.contains("val top = topShowing()") && st.contains("internal fun topShowing(): Overlay? = overlays.lastOrNull { it.isShowing }"))
    val add = fnBody(st, "internal fun add(o: Overlay)")
    check("add: overlay listed before the trap refresh", add.indexOf("overlays.add(o)") in 0 until add.indexOf("refreshFocusTrap()"))
    val rm = fnBody(st, "internal fun remove(o: Overlay)")
    check("remove refreshes the trap", rm.indexOf("overlays.remove(o)") in 0 until rm.indexOf("refreshFocusTrap()"))
    check("leaving refreshes the trap", fnBody(st, "internal fun leaving(o: Overlay)").contains("refreshFocusTrap()"))
    val dm = fnBody(st, "open fun dismiss()")
    check("dismiss: showing=false before stage.leaving (so the closing one is hidden)", dm.indexOf("showing = false") in 0 until dm.indexOf("stage.leaving(this)"))
    val sh = fnBody(st, "fun show()")
    check("show: showing=true before stage.add (so the new one is top)", sh.indexOf("showing = true") in 0 until sh.indexOf("stage.add(this)"))
    check("screen behind still hidden while any overlay is open", st.contains("content.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS"))
    // Simulated stack: sheet, then a dialog on it (key delete), then the dialog closes.
    data class O(val name: String, var showing: Boolean)
    fun imp(stack: List<O>): Map<String, Int> { val top = stack.lastOrNull { it.showing }; return stack.associate { it.name to StageA11y.overlayImportance(it === top) } }
    val sheet = O("sheet", true); val dlg = O("dialog", true)
    eq("key sheet alone: sheet accessible", imp(listOf(sheet)), mapOf("sheet" to 0))
    eq("Delete confirm on the open sheet: only the dialog accessible", imp(listOf(sheet, dlg)), mapOf("sheet" to 4, "dialog" to 0))
    dlg.showing = false
    eq("dialog closing: sheet back, dialog hidden", imp(listOf(sheet, dlg)), mapOf("sheet" to 0, "dialog" to 4))
    val menu = O("menu", false); val d2 = O("dialog", true)
    eq("menu closing under Remove/Forget confirm: dialog accessible (unchanged case)", imp(listOf(menu, d2)), mapOf("menu" to 4, "dialog" to 0))
    // The structural difference that made the key delete the odd one out.
    val vault = read(src, "ui/vault/VaultTab.kt"); val kd = read(src, "ui/vault/KeyDetailSheet.kt")
    check("key Delete is tapped inside the key sheet (sheet stays open under the confirm)",
        kd.contains("act.getString(R.string.cl_delete), destructive = true) { actions.delete(k) }") && fnBody(vault, "private fun deleteKey(k: KeyEntry)").contains("CDialog.confirm("))
    check("menu rows dismiss their sheet before running the item (Remove / Forget)", read(src, "ui/common/Menus.kt").contains("sh.dismiss(); it.onTap()"))
}

// ------------------------------------------------------------------------------------------------ 2 NITs
private fun nitCases(src: File, root: File) {
    group = "nits"
    fun runs(s: String) = HostText.invisibleRuns(s).map { it[0] to it[1] }
    eq("runs: one contiguous run", runs("a\u200B\u200B\uFEFFb"), listOf(1 to 4))
    eq("runs: two runs, highest first", runs("\u200Ba\u00ADb\u2060\u2060"), listOf(4 to 6, 2 to 3, 0 to 1))
    eq("runs: none", runs("ssh.example.com"), emptyList<Pair<Int, Int>>())
    eq("runs: all invisible", runs("\u200B\u200B"), listOf(0 to 2))
    eq("runs: ZWNJ is not a harmless invisible (kept, refused elsewhere)", runs("a\u200Cb"), emptyList<Pair<Int, Int>>())
    // deleting the runs highest first = stripInvisible
    for (s in listOf("a\u200B\u200Bb\uFEFFc", "\u00ADx\u2060", "plain", "\u200B")) {
        val sb = StringBuilder(s); for (r in HostText.invisibleRuns(sb)) sb.delete(r[0], r[1])
        eq("per-run delete == stripInvisible for ${s.length} chars", sb.toString(), HostText.stripInvisible(s))
    }
    eq("bidiRuns", HostText.bidiRuns("\u202Ero\u200E\u200Fot").map { it[0] to it[1] }, listOf(3 to 5, 0 to 1))
    val act = read(src, "ui/hosts/HostEditActivity.kt")
    val cl = fnBody(act, "private fun cleanNameFields()")
    check("cleanNameFields: one delete per run inside the batch edit", cl.contains("val runs = HostText.invisibleRuns(e)") &&
        cl.indexOf("f.edit.beginBatchEdit()") in 0 until cl.indexOf("for (r in runs) e.delete(r[0], r[1])") &&
        cl.indexOf("f.edit.endBatchEdit()") > cl.indexOf("for (r in runs) e.delete(r[0], r[1])"))
    check("KDoc says one IME update and one undo step (rev-vc55c NIT-1)", act.contains("one IME update and one undo step") &&
        !act.contains("one text-change round for the input method /"))
    // rev-vc55c NIT-3 is a release-notes line: checked by hand.
}

// ------------------------------------------------------------------------------------------------ 3 bidi user names
private fun bidiCases(src: File) {
    group = "bidi"
    // fix65 (rev-vc56 SHOULD-1): + U+061C ARABIC LETTER MARK — Unicode's whole Bidi_Control set (12).
    val marks = listOf('\u061C', '\u200E', '\u200F', '\u202A', '\u202B', '\u202C', '\u202D', '\u202E', '\u2066', '\u2067', '\u2068', '\u2069')
    for (c in marks) {
        val u = "ro" + c + "ot"
        eq("validateUsername refuses U+%04X with USER_HIDDEN_MARK".format(c.code), QuickConnect.validateUsername(u, true)?.code, ParseErrorCode.USER_HIDDEN_MARK)
        eq("…detail = mark index", QuickConnect.validateUsername(u, true)?.detail, "2")
        val r = QuickConnect.parse("$u@host.example")
        check("Quick Connect refuses U+%04X the same way".format(c.code),
            r is QuickConnect.Result.Err && r.error.code == ParseErrorCode.USER_HIDDEN_MARK, "$r")
        check("core and HostIdn agree on U+%04X".format(c.code), QuickConnect.isBidiControl(c) && HostIdn.isBidiControl(c))
    }
    val r2 = QuickConnect.parse("ssh -l ro\u202Eot host.example")
    check("ssh -l form refuses too", r2 is QuickConnect.Result.Err && r2.error.code == ParseErrorCode.USER_HIDDEN_MARK, "$r2")
    for (c in listOf('\u200B', '\u200C', '\u200D', '\u00AD', 'a', '-', '\u00E9', '\u4E2D')) {
        check("U+%04X is not a bidi control".format(c.code), !QuickConnect.isBidiControl(c) && !HostIdn.isBidiControl(c))
    }
    eq("plain user OK", QuickConnect.validateUsername("root", true), null)
    eq("space still BAD_USER (first check wins)", QuickConnect.validateUsername("ro ot\u202E", true)?.code, ParseErrorCode.BAD_USER)
    val ok = QuickConnect.parse("root@host.example")
    check("plain quick connect still OK", ok is QuickConnect.Result.Ok)
    val host = (ok as QuickConnect.Result.Ok).target.toHost("t", 0L)
    check("Host.validate: clean user OK", host.validate().none { it.field == com.lulabs.consolu.core.model.HostField.USERNAME })
    val bad = host.copy(username = "ro\u202Eot")
    check("Host.validate (the editor's rule): a vc54-saved bidi user → USER_HIDDEN_MARK",
        bad.validate().any { it.field == com.lulabs.consolu.core.model.HostField.USERNAME && it.error.code == ParseErrorCode.USER_HIDDEN_MARK })
    // fix65 (rev-vc56 NIT-4): reworded; one zh term with the editor's button (「隱藏標記」).
    check("message EN + zh present and different", ParseErrorCode.USER_HIDDEN_MARK.en.contains("hidden mark that changes text direction") &&
        ParseErrorCode.USER_HIDDEN_MARK.zhTW.contains("改變文字方向的隱藏標記"))
    val act = read(src, "ui/hosts/HostEditActivity.kt")
    val sv = fnBody(act, "private fun save(connect: Boolean = false)")
    check("editor: old BAD_USER special case gone", !sv.contains("ParseErrorCode.BAD_USER"))
    check("editor: fix-it only when the user field has the marks (fix66: under the field, not on the snack)", sv.contains("val userMarks = user in errors && HostText.hasBidiControl(user.value)") &&
        sv.contains("if (userMarks) errors[user]?.let { user.error(it, getString(R.string.fx64_user_marks_remove)) { removeUserMarks() } }") &&
        !sv.contains("onAction = { removeUserMarks() })") && sv.contains("stage.snack(fixMsg)"))
    check("editor: cursor goes to the first mark", sv.contains("if (userMarks && first === user) user.edit.setSelection("))
    val rm = fnBody(act, "private fun removeUserMarks()")
    check("removeUserMarks edits the field only (no store write, no save call)", rm.isNotEmpty() && !rm.contains("stores.") && !rm.contains("save(") &&
        rm.contains("HostText.bidiRuns(e)") && rm.contains("user.edit.beginBatchEdit()") && rm.contains("user.edit.endBatchEdit()") &&
        rm.contains("for (r in runs) e.delete(r[0], r[1])") && rm.contains("user.error(null)") && rm.contains("R.string.fx64_user_marks_removed"))
    // Simulate the fix: runs removed highest first → no marks left, the name reads as typed
    val sb = StringBuilder("\u2066ro\u202E\u202Cot\u200E"); for (r in HostText.bidiRuns(sb)) sb.delete(r[0], r[1])
    eq("one-tap fix result", sb.toString(), "root")
    eq("…then validates", QuickConnect.validateUsername(sb.toString(), true), null)
    // ask-for-user sheet uses the same rule
    check("ask-for-user sheet uses QuickConnect.validateUsername", read(src, "ui/connect/ConnectFlow.kt").contains("val err = QuickConnect.validateUsername(u, required = true)"))
}

// ------------------------------------------------------------------------------------------------ 4 chrome entry
private fun chromeCases(src: File) {
    group = "chrome"
    eq("Ctrl+Tab from the terminal → first", KeyRouting.chromeEnterIndex(6, true, -1), 0)
    eq("Ctrl+Shift+Tab from the terminal → last", KeyRouting.chromeEnterIndex(6, false, -1), 5)
    eq("Ctrl+Shift+Tab on ✕ (the last control) → the one before it", KeyRouting.chromeEnterIndex(6, false, 5), 4)
    eq("Ctrl+Shift+Tab on ↑ (not last) → last", KeyRouting.chromeEnterIndex(6, false, 2), 5)
    eq("Ctrl+Tab on the first control → second", KeyRouting.chromeEnterIndex(6, true, 0), 1)
    eq("Ctrl+Tab on ✕ → first", KeyRouting.chromeEnterIndex(6, true, 5), 0)
    eq("one control, pressed on it → stays (nowhere else)", KeyRouting.chromeEnterIndex(1, false, 0), 0)
    eq("two controls", KeyRouting.chromeEnterIndex(2, false, 1), 0)
    eq("no controls → -1", KeyRouting.chromeEnterIndex(0, true, -1), -1)
    var moved = 0
    for (n in 2..8) for (o in -1 until n) for (f in listOf(true, false)) {
        val i = KeyRouting.chromeEnterIndex(n, f, o)
        if (i in 0 until n && i != o) moved++
    }
    eq("every case with ≥2 controls moves off the origin (7 sizes × origins × 2 directions)", moved, (2..8).sumOf { (it + 1) * 2 })
    val ws = read(src, "ui/workspace/WorkspaceActivity.kt")
    val enter = fnBody(ws, "private fun enterChrome(forward: Boolean, chord: String)")
    check("enterChrome uses the rule with the focused control's index",
        enter.contains("val target = order.getOrNull(KeyRouting.chromeEnterIndex(order.size, forward, order.indexOfFirst { it === from }))") &&
        enter.indexOf("val from = currentFocus") in 0 until enter.indexOf("KeyRouting.chromeEnterIndex"))
    check("origin (for the Esc return) still captured before chrome mode", enter.indexOf("if (!chromeMode) chromeOrigin = currentFocus") in 0 until enter.indexOf("chromeMode = true"))
    check("old first/last pick removed", !enter.contains("val target = if (forward) order.firstOrNull() else order.lastOrNull()"))
}

// ------------------------------------------------------------------------------------------------ strings
private fun stringCases(res: File) {
    group = "strings"
    val en = strings(File(res, "values")); val zh = strings(File(res, "values-zh-rTW"))
    for (k in listOf("fx64_user_marks_remove", "fx64_user_marks_removed")) {
        check("$k in EN", !en[k].isNullOrBlank()); check("$k in zh-TW", !zh[k].isNullOrBlank())
        check("$k translated", en[k] != zh[k])
        check("$k has no format args", en[k]?.contains('%') == false && zh[k]?.contains('%') == false)
    }
    eq("EN button", en["fx64_user_marks_remove"], "Remove hidden marks")
    eq("zh button", zh["fx64_user_marks_remove"], "移除隱藏標記")
}

fun main() {
    val src = File(System.getProperty("fix64.src") ?: "app/src/main/java")
    val res = File(System.getProperty("fix64.res") ?: "app/src/main/res")
    val root = File(System.getProperty("fix64.root") ?: ".")
    for (step in listOf<() -> Unit>({ a11yCases(src) }, { nitCases(src, root) }, { bidiCases(src) }, { chromeCases(src) }, { stringCases(res) })) {
        try { step() } catch (t: Throwable) { fail++; failures.add("[$group] threw ${t.javaClass.simpleName}: ${t.message}") }
    }
    for ((g, c) in groups) println("  $g: ${c[0]} pass, ${c[1]} fail")
    for (f in failures) println("FAIL $f")
    println("FIX64 TESTS: $pass pass, $fail fail")
    if (fail > 0) System.exit(1)
}

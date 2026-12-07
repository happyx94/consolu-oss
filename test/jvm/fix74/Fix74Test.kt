// Lu Labs — Consolu 1.2.16, lane fix74 (C49-B): the Replace all Undo snackbar takes down only its own snackbar
// (rev-vc62 NIT-1 / rev-vc62b NIT-4), plus failing controls for the 4 pure Undo-staleness checks (rev-vc62b NIT-5).
// Pure source compiled with the test: ui/edit/EditorBack.kt (FIX74_BACK may point at a mutant copy for the controls);
// code shapes by path (-Dfix74.src; FIX74_SRC may point at the vc62 copy).
// Groups:
//   hide    — EditorBack.undoSnackToHide(mine, current): only when the snackbar up now IS the one this Undo showed.
//             Race model: Replace all snack A up → another snack B shown (A still fading, its onGone ~120 ms later) → a 2nd
//             edit drops the Undo → B must stay. FAILS on the mutant that returns `current` (= vc62's hideSnack()).
//   stale   — the 4 replaceUndoStale checks from fix72 (each fails on at least one mutant — see tools/fix74_test.sh).
//   shape   — EditorActivity: dropReplaceUndo never calls the bare stage.hideSnack(); the arm keeps stage.currentSnack right
//             after stage.snack(...); Stage.hideSnack(only) checks identity. FAILS on the vc62 sources.
package com.lulabs.consolu.fix74

import com.lulabs.consolu.ui.edit.EditorBack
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

private fun read(src: File, rel: String): String = File(src, "com/lulabs/consolu/$rel").let { if (it.isFile) it.readText() else "" }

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

private class Tok(val name: String) { override fun toString() = name }

/** A model of Stage's one snackbar slot: show() replaces (the old one fades, its onGone runs later). */
private class Slot {
    var current: Tok? = null
    val hidden = ArrayList<Tok>()
    fun show(t: Tok) { current?.let { hidden.add(it) }; current = t }
    fun hideIfMine(mine: Tok?) { EditorBack.undoSnackToHide(mine, current)?.let { hidden.add(it); if (current === it) current = null } }
}

private fun hideCases() {
    group = "hide"
    val a = Tok("A"); val b = Tok("B")
    check("mine is up → hide mine", EditorBack.undoSnackToHide(a, a) === a)
    check("another snackbar is up → hide nothing", EditorBack.undoSnackToHide(a, b) == null)
    check("none up → hide nothing", EditorBack.undoSnackToHide(a, null) == null)
    check("no snackbar of mine → hide nothing", EditorBack.undoSnackToHide<Tok>(null, b) == null)
    check("identity, not equality", EditorBack.undoSnackToHide("x" + 1.toString(), StringBuilder("x1").toString()) == null)
    // race: A (Replace all, Undo) → B shown in A's ~120 ms fade → 2nd edit drops the Undo
    val s = Slot(); s.show(a); s.show(b); s.hideIfMine(a)
    check("race: B (newer, unrelated) stays up", s.current === b, "current=${s.current}")
    check("race: B never hidden", b !in s.hidden)
    // plain case: Undo dropped while its own snackbar is up → it goes
    val s2 = Slot(); s2.show(a); s2.hideIfMine(a)
    check("own snackbar up → it goes", s2.current == null && a in s2.hidden)
}

private fun staleCases() {
    group = "stale"
    check("no Undo offered → nothing to drop", !EditorBack.replaceUndoStale(null, 3, true) && !EditorBack.replaceUndoStale(null, 3, false))
    check("same tab, still editing → keep the Undo", !EditorBack.replaceUndoStale(3, 3, true))
    check("same tab, left edit mode → drop", EditorBack.replaceUndoStale(3, 3, false))
    check("other tab shown → drop (editing or not)", EditorBack.replaceUndoStale(3, 4, true) && EditorBack.replaceUndoStale(3, 4, false))
}

private fun shapeCases(src: File) {
    group = "shape"
    val ea = read(src, "ui/edit/EditorActivity.kt")
    val stage = read(src, "ui/kit/Stage.kt")
    check("sources found", ea.isNotEmpty() && stage.isNotEmpty())
    val drop = fnBody(ea, "private fun dropReplaceUndo()")
    check("dropReplaceUndo found", drop.isNotEmpty())
    check("dropReplaceUndo: no bare stage.hideSnack()", !drop.contains("stage.hideSnack()"))
    check("dropReplaceUndo: hides only its own snackbar",
        drop.contains("EditorBack.undoSnackToHide(arm.snack, stage.currentSnack)?.let { stage.hideSnack(it) }"))
    val onFind = fnBody(ea, "override fun onFind(")
    val iSnack = onFind.indexOf("stage.snack(Fmt.plural(this@EditorActivity, R.plurals.ed_replaced")
    val iKeep = onFind.indexOf("arm.snack = stage.currentSnack")
    check("onFind: the arm keeps its snackbar right after showing it", iSnack >= 0 && iKeep > iSnack, "snack@$iSnack keep@$iKeep")
    check("ReplaceArm carries a Snack", ea.contains("private class ReplaceArm(val tab: Int) { var changes = 0; var snack: com.lulabs.consolu.ui.kit.Snack? = null }"))
    check("Stage.currentSnack", stage.contains("val currentSnack: Snack? get() = snack"))
    check("Stage.hideSnack(only) checks identity", stage.contains("fun hideSnack(only: Snack?) { if (only != null && snack === only) only.hide(false) }"))
    check("Stage.hideSnack() kept for the other callers", stage.contains("fun hideSnack() { snack?.hide(false) }"))
}

fun main() {
    val src = File(System.getProperty("fix74.src") ?: error("-Dfix74.src"))
    hideCases(); staleCases(); shapeCases(src)
    for ((g, c) in groups) println("  $g: ${c[0]} pass, ${c[1]} fail")
    for (f in failures) println("FAIL $f")
    println("FIX74 TESTS: ${pass + fail} run, $pass pass, $fail fail")
    if (fail > 0) System.exit(1)
}

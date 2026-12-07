package com.lulabs.consolu.ui.kit.keys04.sets

import com.lulabs.consolu.ui.kit.Chord
import com.lulabs.consolu.ui.kit.ChordCore
import com.lulabs.consolu.ui.kit.ChordCore.Verdict
import com.lulabs.consolu.ui.kit.ChordFocus
import com.lulabs.consolu.ui.kit.ChordFocus.NONE
import com.lulabs.consolu.ui.kit.ChordFocus.TERMINAL
import com.lulabs.consolu.ui.kit.ChordFocus.TEXT
import com.lulabs.consolu.ui.kit.ChordFocus.VIEW
import com.lulabs.consolu.ui.kit.ChordFocus.WEB
import com.lulabs.consolu.ui.kit.ChordRules
import com.lulabs.consolu.ui.kit.ChordSets
import com.lulabs.consolu.ui.kit.ChordSpec
import com.lulabs.consolu.ui.kit.KC
import com.lulabs.consolu.ui.kit.Mods
import java.io.File

// Lane keys04: pure-JVM tests of the chord tables (ui/kit/ChordSets.kt) against P-10 and ChordRules.validate, plus the
// label resources (EN = zh-TW) when the script passes the project root. No JUnit; run by tools/keys04_test.sh:
// main(root?) → "KEYS04 CHORDSETS JVM: N/N passed", exit 1 on failure.

private var passed = 0
private var failed = 0
private var notRun = 0

private fun check(name: String, ok: Boolean, detail: () -> String = { "" }) {
    if (ok) { passed++; println("[PASS] $name") } else { failed++; println("[FAIL] $name ${detail()}") }
}

private fun spec(id: String, c: Chord, vararg f: ChordFocus, early: Boolean = false, listOnly: Boolean = false, label: String = "p4k_ks_refresh") =
    ChordSpec(id, c, label, ChordSets.G_GENERAL, f.toSet(), early = early, listOnly = listOnly)

// ------------------------------------------------------------------------------------------------- the real tables
private fun tables() {
    for ((name, t) in ChordSets.TABLES) {
        val p = ChordRules.validate(t)
        check("$name table valid (${t.size} rows, ${t.count { !it.listOnly }} fired)", p.isEmpty()) { p.joinToString("; ") }
    }
    // P-10: every fired workspace row is Ctrl+Shift and terminal-safe; nothing else is fired there
    val ws = ChordSets.WORKSPACE.filter { !it.listOnly }
    check("workspace: ${ws.size} fired rows, all Ctrl+Shift", ws.isNotEmpty() && ws.all { it.chord.mods == Mods.CTRL_SHIFT && ChordRules.terminalSafe(it.chord) }) {
        ws.filter { !ChordRules.terminalSafe(it.chord) }.toString()
    }
    check("workspace: no fired row allows a text field", ws.none { TEXT in it.focus })
    // the 0.3 list (WorkspaceActivity.onProvideKeyboardShortcuts, 11 chords) is kept, listed only
    val old = setOf(Chord.ctrl(KC.PAGE_DOWN), Chord.ctrl(KC.PAGE_UP), Chord.ctrl(KC.TAB), Chord.ctrlShift(KC.TAB), Chord.plain(KC.ESCAPE),
        Chord(KC.PAGE_UP, Mods.SHIFT), Chord(KC.PAGE_DOWN, Mods.SHIFT), Chord.ctrlShift(KC.EQUALS), Chord.ctrlShift(KC.MINUS),
        Chord.ctrlShift(KC.C), Chord.ctrlShift(KC.V))
    val listed = ChordSets.WORKSPACE.filter { it.listOnly }.map { it.chord }.toSet()
    check("workspace: all 11 chords of the 0.3 list still listed", listed.containsAll(old) && old.size == 11) { (old - listed).toString() }
    // every table's ids are unique app-wide per screen, and labels only use p4k_ / cl_ks_ / term_ks_ names
    val labels = ChordSets.TABLES.values.flatten().map { it.label }.toSet()
    check("labels: only p4k_ks_ / cl_ks_ / term_ks_ (${labels.size})", labels.all { it.startsWith("p4k_ks_") || it.startsWith("cl_ks_") || it.startsWith("term_ks_") })
    val groups = ChordSets.TABLES.values.flatten().map { it.group }.toSet()
    check("groups: all in GROUP_ORDER (${groups.size})", ChordSets.GROUP_ORDER.containsAll(groups)) { (groups - ChordSets.GROUP_ORDER.toSet()).toString() }
    // destructive rows: only the workspace close, which must go through the touch path's confirm (WS_CLOSE_SESSION)
    check("no Delete / Backspace chord fires anywhere", ChordSets.TABLES.values.flatten().none { !it.listOnly && (it.chord.keyCode == KC.DEL || it.chord.keyCode == KC.FORWARD_DEL) })
}

// ---------------------------------------------------------------------------------------- P-10 sweep: the shell keeps
private fun shellSweep() {
    val core = ChordCore()
    val keys = (KC.A..KC.Z) + (KC.D0..KC.D9) + listOf(KC.LEFT_BRACKET, KC.RIGHT_BRACKET, KC.BACKSLASH, KC.SEMICOLON, KC.APOSTROPHE,
        KC.COMMA, KC.PERIOD, KC.SLASH, KC.MINUS, KC.EQUALS, KC.GRAVE, KC.SPACE, KC.ENTER, KC.TAB, KC.DEL, KC.FORWARD_DEL,
        KC.DPAD_UP, KC.DPAD_DOWN, KC.DPAD_LEFT, KC.DPAD_RIGHT, KC.MOVE_HOME, KC.MOVE_END, KC.PAGE_UP, KC.PAGE_DOWN, KC.INSERT, KC.ESCAPE)
    val mods = listOf(Mods.NONE, Mods.SHIFT, Mods.CTRL, Mods.ALT, Mods.CTRL or Mods.ALT, Mods.ALT or Mods.SHIFT, Mods.META)
    var n = 0; var fires = 0; val bad = ArrayList<String>()
    var t = 1L
    for (k in keys) for (m in mods) for (phase in ChordCore.Phase.values()) {
        n++
        val r = core.decide(ChordSets.WORKSPACE, { true }, k, m, true, 0, t, TERMINAL, false, false, phase)
        core.decide(ChordSets.WORKSPACE, { true }, k, m, false, 0, t, TERMINAL, false, false, phase)
        t++
        if (r.verdict != Verdict.PASS) { fires++; bad.add(Chord(k, m).toString()) }
    }
    check("P-10 sweep: $n terminal keys without Ctrl+Shift (Ctrl+A…Z, Ctrl+[ ] \\, Alt+…, Meta+…) → $fires taken", fires == 0) { bad.take(8).toString() }
    // Ctrl+Shift chords that type a control character (Ctrl+@ ^ _ ? Space ~) stay the shell's too
    var cs = 0; var csFires = 0
    for (k in listOf(KC.D2, KC.D6, KC.MINUS, KC.SLASH, KC.SPACE, KC.GRAVE)) for (phase in ChordCore.Phase.values()) {
        cs++
        val r = core.decide(ChordSets.WORKSPACE, { true }, k, Mods.CTRL_SHIFT, true, 0, t, TERMINAL, false, false, phase)
        core.decide(ChordSets.WORKSPACE, { true }, k, Mods.CTRL_SHIFT, false, 0, t, TERMINAL, false, false, phase)
        t++
        if (r.verdict != Verdict.PASS) csFires++
    }
    check("P-10 sweep: $cs Shift-typed control characters → $csFires taken", csFires == 0)
    // Ctrl+Shift chords other layers own (copy, paste, font, toolbar) are never fired here
    var other = 0; var otherFires = 0
    for (k in listOf(KC.C, KC.V, KC.EQUALS, KC.MINUS, KC.TAB)) for (phase in ChordCore.Phase.values()) {
        other++
        val r = core.decide(ChordSets.WORKSPACE, { true }, k, Mods.CTRL_SHIFT, true, 0, t, TERMINAL, false, false, phase)
        core.decide(ChordSets.WORKSPACE, { true }, k, Mods.CTRL_SHIFT, false, 0, t, TERMINAL, false, false, phase)
        t++
        if (r.verdict != Verdict.PASS) otherFires++
    }
    check("terminal's own Ctrl+Shift chords: $other → $otherFires taken", otherFires == 0)
}

// ------------------------------------------------------------------------- list-only rows never fire, in any table
private fun listOnlyNeverFires() {
    var n = 0; var fires = 0
    var t = 1L
    for ((_, table) in ChordSets.TABLES) {
        val core = ChordCore()
        for (s in table.filter { it.listOnly }) for (f in ChordFocus.values()) for (phase in ChordCore.Phase.values()) {
            n++
            val r = core.decide(table, { true }, s.chord.keyCode, s.chord.mods, true, 0, t, f, false, false, phase)
            core.decide(table, { true }, s.chord.keyCode, s.chord.mods, false, 0, t, f, false, false, phase)
            t++
            if (r.verdict != Verdict.PASS) fires++
        }
    }
    check("list-only rows: $n presses (every focus, both phases) → $fires fired", n > 0 && fires == 0)
    // and every fired row does fire where its focus allows (late phase; early too for terminal / page / early rows)
    var m = 0; var miss = 0; val missed = ArrayList<String>()
    for ((name, table) in ChordSets.TABLES) {
        val core = ChordCore()
        for (s in table.filter { !it.listOnly }) for (f in s.focus) {
            m++
            val r = core.decide(table, { true }, s.chord.keyCode, s.chord.mods, true, 0, t, f, false, false, ChordCore.Phase.LATE)
            core.decide(table, { true }, s.chord.keyCode, s.chord.mods, false, 0, t, f, false, false, ChordCore.Phase.LATE)
            t++
            if (r.verdict != Verdict.FIRE || r.spec !== s) { miss++; missed.add("$name:${s.id}@$f") }
        }
    }
    check("fired rows: $m (row, focus) pairs → $miss not fired", miss == 0) { missed.take(6).toString() }
}

// ------------------------------------------------------------------------------------ validate() catches bad rows
private fun validateNegative() {
    fun bad(name: String, table: List<ChordSpec>, needle: String) {
        val p = ChordRules.validate(table)
        check("validate rejects $name", p.any { it.contains(needle) }) { p.toString() }
    }
    bad("Ctrl+A with a text field", listOf(spec("x", Chord.ctrl(KC.A), TEXT)), "may not fire in TEXT")
    bad("Ctrl+V with a text field", listOf(spec("x", Chord.ctrl(KC.V), TEXT)), "may not fire in TEXT")
    bad("Ctrl+Left with a text field", listOf(spec("x", Chord.ctrl(KC.DPAD_LEFT), TEXT)), "may not fire in TEXT")
    bad("Alt+Up with a text field", listOf(spec("x", Chord.alt(KC.DPAD_UP), TEXT)), "may not fire in TEXT")
    bad("plain key with a text field", listOf(spec("x", Chord.plain(KC.N), TEXT)), "may not fire in TEXT")
    bad("Ctrl+T in the terminal", listOf(spec("x", Chord.ctrl(KC.T), TERMINAL)), "may not fire in TERMINAL")
    bad("Ctrl+Shift+2 (Ctrl+@) in the terminal", listOf(spec("x", Chord.ctrlShift(KC.D2), TERMINAL)), "may not fire in TERMINAL")
    bad("Alt+X in the terminal", listOf(spec("x", Chord.alt(KC.X), TERMINAL)), "may not fire in TERMINAL")
    bad("Ctrl+Shift+F5 in the terminal", listOf(spec("x", Chord(KC.F5, Mods.CTRL_SHIFT), TERMINAL)), "may not fire in TERMINAL")
    bad("Ctrl+Z in the page", listOf(spec("x", Chord.ctrl(KC.Z), WEB)), "may not fire in WEB")
    bad("Ctrl+/ in the page", listOf(spec("x", Chord.ctrl(KC.SLASH), WEB)), "may not fire in WEB")
    bad("Ctrl+Shift+K in the page", listOf(spec("x", Chord.ctrlShift(KC.K), WEB)), "may not fire in WEB")
    bad("a plain key on a row", listOf(spec("x", Chord.plain(KC.Q), VIEW)), "may not fire in VIEW")
    bad("a Meta chord", listOf(spec("x", Chord(KC.N, Mods.META or Mods.CTRL), VIEW)), "may not fire in VIEW")
    bad("Esc as a fired row", listOf(spec("x", Chord.plain(KC.ESCAPE), NONE)), "may not fire in NONE")
    bad("no focus", listOf(spec("x", Chord.ctrl(KC.N))), "no focus")
    bad("early with a text field", listOf(spec("x", Chord.ctrl(KC.N), TEXT, VIEW, early = true)), "early with a text field")
    bad("a duplicate id", listOf(spec("x", Chord.ctrl(KC.N), VIEW), spec("x", Chord.ctrl(KC.M), VIEW)), "duplicate id")
    bad("one chord twice (same focus)", listOf(spec("x", Chord.ctrl(KC.N), VIEW, TEXT), spec("y", Chord.ctrl(KC.N), TEXT)), "same chord")
    bad("a fired row on a listed chord", listOf(spec("x", Chord.ctrl(KC.N), VIEW), spec("y", Chord.ctrl(KC.N), listOnly = true)), "already handled")
    bad("a bad label name", listOf(spec("x", Chord.ctrl(KC.N), VIEW, label = "P4K-New")), "bad label")
    val ok = ChordRules.validate(listOf(spec("x", Chord.ctrl(KC.N), TEXT), spec("y", Chord.ctrl(KC.N), VIEW)))
    check("validate allows one chord on disjoint focus kinds", ok.isEmpty()) { ok.toString() }
}

// -------------------------------------------------------------------- labels: resources, EN = zh-TW, Shortcuts.Labels
private val STRING = Regex("""<string\s+name="([a-z0-9_]+)"[^>]*>(.*?)</string>""", RegexOption.DOT_MATCHES_ALL)

private fun strings(f: File): Map<String, String> = STRING.findAll(f.readText()).associate { it.groupValues[1] to it.groupValues[2] }

private fun allStrings(dir: File): Map<String, String> {
    val out = HashMap<String, String>()
    dir.listFiles { f -> f.name.endsWith(".xml") }?.forEach { out.putAll(strings(it)) }
    return out
}

private fun resources(root: String?) {
    if (root == null || !File(root, "app/src/main/res/values/p4k_strings.xml").isFile) {
        notRun++; println("[NOT RUN] label resources (no project root argument)"); return
    }
    val res = File(root, "app/src/main/res")
    val en = strings(File(res, "values/p4k_strings.xml"))
    val zh = strings(File(res, "values-zh-rTW/p4k_strings.xml"))
    check("p4k strings: EN ${en.size} keys = zh-TW ${zh.size} keys", en.keys == zh.keys && en.isNotEmpty()) { ((en.keys - zh.keys) + (zh.keys - en.keys)).toString() }
    check("p4k strings: no empty value", (en.values + zh.values).none { it.isBlank() })
    val cjk = Regex("[\\u4e00-\\u9fff]")
    check("p4k strings: every zh-TW value has Chinese text", zh.values.all { cjk.containsMatchIn(it) }) { zh.filterValues { !cjk.containsMatchIn(it) }.keys.toString() }
    check("p4k strings: no Chinese in EN", en.values.none { cjk.containsMatchIn(it) })
    check("p4k strings: zh-TW never 忘記", zh.values.none { it.contains("忘記") })
    check("p4k strings: zh-TW uses POWER_CONTRACT terms (指令片段, 通訊埠轉送, 匯入 SSH 設定檔)",
        zh["p4k_ks_snippets"] == "指令片段" && zh["p4k_ks_port_forwards"] == "通訊埠轉送" && zh["p4k_ks_import_ssh"] == "匯入 SSH 設定檔")
    val allEn = allStrings(File(res, "values"))
    val allZh = allStrings(File(res, "values-zh-rTW"))
    val labels = ChordSets.TABLES.values.flatten().map { it.label }.toSet()
    val missingEn = labels.filter { it !in allEn }
    val missingZh = labels.filter { it !in allZh }
    check("every row label exists in values (${labels.size})", missingEn.isEmpty()) { missingEn.toString() }
    check("every row label exists in values-zh-rTW (${labels.size})", missingZh.isEmpty()) { missingZh.toString() }
    val groupKeys = listOf("p4k_ksg_hosts", "p4k_ksg_terminal", "p4k_ksg_files", "p4k_ksg_editor", "p4k_ksg_editor_text", "p4k_ksg_general")
    check("group titles exist in both", groupKeys.all { it in en && it in zh })
    check("no p4k string left unused by the tables",
        en.keys.filter { it.startsWith("p4k_ks_") }.all { it in labels }) { en.keys.filter { it.startsWith("p4k_ks_") && it !in labels }.toString() }
    // Shortcuts.Labels maps every label name to its own R.string id
    val src = File(root, "app/src/main/java/com/lulabs/consolu/ui/kit/Shortcuts.kt").readText()
    val unmapped = labels.filter { !src.contains("\"$it\" -> R.string.$it") }
    check("Shortcuts.Labels maps all ${labels.size} labels", unmapped.isEmpty()) { unmapped.toString() }
    val gUnmapped = groupKeys.filter { !src.contains("R.string.$it") }
    check("Shortcuts.Labels maps all group titles", gUnmapped.isEmpty() && src.contains("ChordSets.G_APP -> R.string.app_name")) { gUnmapped.toString() }
}

fun main(args: Array<String>) {
    tables(); shellSweep(); listOnlyNeverFires(); validateNegative(); resources(args.firstOrNull())
    println("KEYS04 CHORDSETS JVM: $passed/${passed + failed} passed" + if (notRun > 0) ", $notRun NOT RUN" else "")
    if (failed > 0) kotlin.system.exitProcess(1)
}

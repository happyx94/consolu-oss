package com.lulabs.consolu.ui.kit.keys04.r1

import com.lulabs.consolu.ui.kit.EnterGate
import com.lulabs.consolu.ui.kit.FieldEnter
import com.lulabs.consolu.ui.kit.FieldEnter.Outcome

// Lane keys04: fix19 R-1 (NEXT_0.4) — one Enter press = one action across a default-listener field and a field with its own
// `FieldRow.ime(action, onAction)` (or the hosts SearchBar). No JUnit; run by tools/keys04_test.sh:
// main → "KEYS04 R1 JVM: N/N passed", exit 1 on failure.
//
// Model (Fields.kt): a default field's listener asks FieldEnter.decide(gate, …) — NEXT_FIELD moves focus to the next field;
// an ime() field's listener asks gate.verdict(now, imeAction = id == action, enterKey, keyDown, repeatCount) and runs
// onAction on ACT. Before keys04 the ime() field had its OWN gate (`val gate = EnterGate(repeats = false)` per field);
// since keys04 both use FieldEnter.shared. The R-1 risk: a keyboard that delivers BOTH an IME action and a key event for one
// press, with the copy reaching the ime() field after the default field advanced focus to it.

private var passed = 0
private var failed = 0

private fun check(name: String, ok: Boolean, detail: () -> String = { "" }) {
    if (ok) { passed++; println("[PASS] $name") } else { failed++; println("[FAIL] $name ${detail()}") }
}

/** A form: field A (default listener, IME_ACTION_NEXT) above field B (ime(DONE / GO) with an onAction), e.g. a sheet. */
private class Form(val defaultGate: EnterGate, val imeGate: EnterGate) {
    var focus = "A"
    var actions = 0
    var advances = 0

    /** An event reaching the focused field. [ime] = the keyboard's action (no key event); else an Enter key event. */
    fun arrive(t: Long, ime: Boolean, down: Boolean = true, rep: Int = 0): String = if (focus == "A") {
        when (FieldEnter.decide(defaultGate, t, multiLine = false, nextAction = true, imeAction = ime, enterKey = !ime, keyDown = down, repeatCount = rep)) {
            Outcome.NEXT_FIELD -> { advances++; focus = "B"; "advance" }
            Outcome.HIDE_KEYBOARD -> "hide"
            Outcome.SWALLOW -> "swallow"
            Outcome.PASS -> "pass"
        }
    } else {
        when (imeGate.verdict(t, ime, !ime, down, rep)) {
            EnterGate.Verdict.ACT -> { actions++; "act" }
            EnterGate.Verdict.SWALLOW -> "swallow"
            EnterGate.Verdict.PASS -> "pass"
        }
    }
}

private fun oldGates() = Form(EnterGate(repeats = false), EnterGate(repeats = false))
private fun sharedGate(): Form { val g = EnterGate(repeats = false); return Form(g, g) }

private fun bothOrders() {
    // key then action: the key DOWN advances A → B; the keyboard's action copy lands on B 6 ms later
    val o1 = oldGates()
    o1.arrive(1000, ime = false); val r1 = o1.arrive(1006, ime = true)
    check("old gates, key-then-action: the copy fires B's onAction (R-1 reproduced)", r1 == "act" && o1.actions == 1 && o1.advances == 1)
    val s1 = sharedGate()
    s1.arrive(1000, ime = false); val q1 = s1.arrive(1006, ime = true)
    check("shared gate, key-then-action: the copy is swallowed (1 advance, 0 actions)", q1 == "swallow" && s1.actions == 0 && s1.advances == 1)
    check("shared gate, key-then-action: the key UP on B swallowed", s1.arrive(1080, ime = false, down = false) == "swallow" && s1.actions == 0)

    // action then key: the keyboard's action advances A → B; the hardware key DOWN copy lands on B
    val o2 = oldGates()
    o2.arrive(2000, ime = true); val r2 = o2.arrive(2009, ime = false)
    check("old gates, action-then-key: the key fires B's onAction (R-1 reproduced)", r2 == "act" && o2.actions == 1)
    val s2 = sharedGate()
    s2.arrive(2000, ime = true); val q2 = s2.arrive(2009, ime = false)
    check("shared gate, action-then-key: the key is swallowed (1 advance, 0 actions)", q2 == "swallow" && s2.actions == 0 && s2.advances == 1)
    check("shared gate, action-then-key: its UP swallowed", s2.arrive(2090, ime = false, down = false) == "swallow")
}

private fun window() {
    // a deliberate second press on B: 249 ms after the press that acted counts once (fix19's trade-off), 250 ms acts
    val a = sharedGate()
    a.arrive(5000, ime = false)
    check("249 ms after the advance: B's press swallowed", a.arrive(5249, ime = false) == "swallow" && a.actions == 0)
    val b = sharedGate()
    b.arrive(5000, ime = false)
    check("250 ms after the advance: B's press acts", b.arrive(5250, ime = false) == "act" && b.actions == 1)
    // a dropped copy doesn't move the window: measured from the press that acted
    val c = sharedGate()
    c.arrive(6000, ime = false); c.arrive(6200, ime = true)
    check("a swallowed copy at 200 ms doesn't extend the window (press at 250 ms acts)", c.arrive(6250, ime = false) == "act")
}

private fun ownField() {
    // B alone (focused from the start): one press = one onAction, whatever copies arrive (fix18 unchanged on the shared gate)
    val f = sharedGate(); f.focus = "B"
    check("B: key DOWN acts", f.arrive(10_000, ime = false) == "act")
    check("B: IME copy swallowed", f.arrive(10_010, ime = true) == "swallow")
    check("B: key UP swallowed", f.arrive(10_090, ime = false, down = false) == "swallow")
    check("B: held key repeats swallowed", f.arrive(10_400, ime = false, rep = 1) == "swallow" && f.arrive(10_450, ime = false, rep = 2) == "swallow")
    check("B: a copy 150 ms after the last repeat swallowed (repeats hold the window)", f.arrive(10_600, ime = true) == "swallow")
    check("B: a new press 250+ ms after the last repeat acts", f.arrive(10_700, ime = false) == "act")
    check("B: 2 presses → 2 actions", f.actions == 2) { "actions=${f.actions}" }

    // B acts and its onAction moves focus to a default field (a sheet closes onto a form): that field ignores the copy
    val g = EnterGate(repeats = false)
    check("ime field acts", g.verdict(20_000, true, false) == EnterGate.Verdict.ACT)
    check("its copy on the next default field = SWALLOW (no advance)",
        FieldEnter.decide(g, 20_007, multiLine = false, nextAction = true, imeAction = false, enterKey = true) == Outcome.SWALLOW)

    // a multi-line default field types its newline and doesn't use the gate: an ime() press right after still acts
    val h = EnterGate(repeats = false)
    check("multi-line: Enter = PASS (newline)", FieldEnter.decide(h, 30_000, multiLine = true, nextAction = false, imeAction = false, enterKey = true) == Outcome.PASS)
    check("multi-line: the gate stays free", h.verdict(30_010, false, true) == EnterGate.Verdict.ACT)

    // another action id / no key event (e.g. a Search field's IME_ACTION_UNSPECIFIED) passes and leaves the window alone
    val p = EnterGate(repeats = false)
    p.verdict(40_000, false, true)
    check("PASS (not ours) = PASS", p.verdict(40_100, false, false) == EnterGate.Verdict.PASS)
    check("PASS doesn't move the window", p.verdict(40_250, false, true) == EnterGate.Verdict.ACT)
}

private fun theRealShared() {
    // FieldEnter.shared is one EnterGate with repeats off (the object Fields.kt uses; times far from the cases above)
    val s = FieldEnter.shared
    val t = 9_000_000_000L
    check("FieldEnter.shared: press acts", s.verdict(t, false, true) == EnterGate.Verdict.ACT)
    check("FieldEnter.shared: repeat swallowed (repeats off)", s.verdict(t + 40, false, true, true, 1) == EnterGate.Verdict.SWALLOW)
    check("FieldEnter.shared: copy swallowed", s.verdict(t + 60, true, false) == EnterGate.Verdict.SWALLOW)
    check("FieldEnter.shared: same instance each time", FieldEnter.shared === s)
    check("FieldEnter.shared: next press acts", s.verdict(t + 1000, true, false) == EnterGate.Verdict.ACT)
}

fun main() {
    bothOrders(); window(); ownField(); theRealShared()
    println("KEYS04 R1 JVM: $passed/${passed + failed} passed")
    if (failed > 0) kotlin.system.exitProcess(1)
}

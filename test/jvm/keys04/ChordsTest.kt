package com.lulabs.consolu.ui.kit.keys04.chords

import com.lulabs.consolu.ui.kit.Chord
import com.lulabs.consolu.ui.kit.ChordCore
import com.lulabs.consolu.ui.kit.ChordCore.Phase.EARLY
import com.lulabs.consolu.ui.kit.ChordCore.Phase.LATE
import com.lulabs.consolu.ui.kit.ChordCore.Verdict
import com.lulabs.consolu.ui.kit.ChordFocus
import com.lulabs.consolu.ui.kit.ChordFocus.NONE
import com.lulabs.consolu.ui.kit.ChordFocus.TERMINAL
import com.lulabs.consolu.ui.kit.ChordFocus.TEXT
import com.lulabs.consolu.ui.kit.ChordFocus.VIEW
import com.lulabs.consolu.ui.kit.ChordFocus.WEB
import com.lulabs.consolu.ui.kit.ChordSets
import com.lulabs.consolu.ui.kit.ChordSpec
import com.lulabs.consolu.ui.kit.KC
import com.lulabs.consolu.ui.kit.Mods

// Lane keys04: pure-JVM tests of the shortcut dispatcher's state machine (ui/kit/Chords.kt ChordCore) — no JUnit; run by
// tools/keys04_test.sh: main → "KEYS04 CHORDS JVM: N/N passed", exit 1 on failure.

private var passed = 0
private var failed = 0

private fun check(name: String, ok: Boolean, detail: () -> String = { "" }) {
    if (ok) { passed++; println("[PASS] $name") } else { failed++; println("[FAIL] $name ${detail()}") }
}

private const val C = Mods.CTRL
private const val CS = Mods.CTRL_SHIFT
private const val SH = Mods.SHIFT

/** One dispatcher (one screen) with a table; [d] = one decision, [press] = Shortcuts' real call order for a whole event. */
private class Rig(val table: List<ChordSpec>, var available: (String) -> Boolean = { true }) {
    val core = ChordCore()
    val fired = ArrayList<String>()

    fun d(key: Int, mods: Int = 0, down: Boolean = true, rep: Int = 0, dt: Long = 1000, focus: ChordFocus = TEXT,
          overlay: Boolean = false, system: Boolean = false, phase: ChordCore.Phase = LATE): ChordCore.Result {
        val r = core.decide(table, available, key, mods, down, rep, dt, focus, overlay, system, phase)
        if (r.verdict == Verdict.FIRE) fired.add(r.spec!!.id)
        return r
    }

    /**
     * Shortcuts' order for one KeyEvent: pre-IME (only with something focused) → dispatch: early → normal → late (first
     * downs only). [viewUses] = the focused view / activity handles the key itself. Returns true if consumed by shortcuts
     * or the view.
     */
    fun event(key: Int, mods: Int = 0, down: Boolean = true, rep: Int = 0, dt: Long = 1000, focus: ChordFocus = TEXT,
              overlay: Boolean = false, viewUses: Boolean = false): String {
        if (focus != NONE && d(key, mods, down, rep, dt, focus, overlay, phase = EARLY).verdict != Verdict.PASS) return "keys-pre"
        if (d(key, mods, down, rep, dt, focus, overlay, phase = EARLY).verdict != Verdict.PASS) return "keys-early"
        if (viewUses) return "view"
        if (down && rep == 0 && d(key, mods, down, rep, dt, focus, overlay, phase = LATE).verdict != Verdict.PASS) return "keys-late"
        return "pass"
    }
}

private fun v(r: ChordCore.Result) = r.verdict
private fun fireOf(r: ChordCore.Result) = if (r.verdict == Verdict.FIRE) r.spec?.id else null

// --------------------------------------------------------------------------------------------- a press, start to end
private fun wholePress() {
    val m = Rig(ChordSets.MAIN)
    // Ctrl+N in the search field: not before the field (EARLY passes), after it (LATE) fires once
    check("text: Ctrl+N early = PASS", v(m.d(KC.N, C, phase = EARLY)) == Verdict.PASS)
    check("text: Ctrl+N late = FIRE hosts_new", fireOf(m.d(KC.N, C, dt = 1000)) == ChordSets.HOSTS_NEW)
    check("text: its auto-repeat = SWALLOW (early)", v(m.d(KC.N, C, rep = 1, phase = EARLY)) == Verdict.SWALLOW)
    check("text: its 2nd repeat = SWALLOW", v(m.d(KC.N, C, rep = 2, phase = EARLY)) == Verdict.SWALLOW)
    check("text: its release = SWALLOW", v(m.d(KC.N, C, down = false, phase = EARLY)) == Verdict.SWALLOW)
    check("text: claim gone after the release", !m.core.claimed(KC.N))
    check("one press = one fire", m.fired == listOf(ChordSets.HOSTS_NEW)) { m.fired.toString() }

    // modifier let go first: Ctrl UP passes, the N UP (no Ctrl any more) is still this press's and is swallowed
    val r = Rig(ChordSets.MAIN)
    r.d(KC.N, C, dt = 50)
    check("release order: Ctrl UP = PASS", v(r.d(KC.CTRL_LEFT, 0, down = false, dt = 40)) == Verdict.PASS)
    check("release order: N UP without Ctrl = SWALLOW", v(r.d(KC.N, 0, down = false, dt = 50, phase = EARLY)) == Verdict.SWALLOW)
    check("release order: modifier DOWN = PASS", v(r.d(KC.CTRL_LEFT, C, dt = 60)) == Verdict.PASS)

    // the real call order (Shortcuts.preIme + dispatch) for Ctrl+N held in a text field: 1 fire, every event consumed
    val e = Rig(ChordSets.MAIN)
    val trace = listOf(e.event(KC.N, C, dt = 7), e.event(KC.N, C, rep = 1, dt = 7), e.event(KC.N, C, rep = 2, dt = 7),
        e.event(KC.N, C, down = false, dt = 7))
    check("call order (text): late, swallow, swallow, swallow",
        trace == listOf("keys-late", "keys-pre", "keys-pre", "keys-pre")) { trace.toString() }
    check("call order (text): fired once", e.fired.size == 1)
    // ... and plain N typed in the field afterwards is the field's
    check("call order (text): plain N = field's", e.event(KC.N, 0, dt = 9) == "pass" && e.event(KC.N, 0, down = false, dt = 9) == "pass")
    // a focused view that uses the key keeps it (no late fire)
    check("call order: a view that uses Ctrl+N keeps it", e.event(KC.N, C, dt = 11, viewUses = true) == "view" && e.fired.size == 1)
    // nothing focused (no pre-IME pass): early passes, late fires
    val n = Rig(ChordSets.MAIN)
    check("call order (nothing focused): late fire", n.event(KC.COMMA, C, dt = 3, focus = NONE) == "keys-late" &&
        n.fired == listOf(ChordSets.MAIN_SETTINGS))
    check("call order (nothing focused): release swallowed early", n.event(KC.COMMA, C, down = false, dt = 3, focus = NONE) == "keys-early")
}

// ---------------------------------------------------------------------------------------------- orphans, stale claims
private fun orphans() {
    val r = Rig(ChordSets.MAIN)
    check("orphan UP (not claimed) = PASS", v(r.d(KC.N, C, down = false, dt = 5)) == Verdict.PASS)
    check("orphan repeat (press began elsewhere) = PASS, never fires", v(r.d(KC.N, C, rep = 3, dt = 5)) == Verdict.PASS && r.fired.isEmpty())

    // claimed press whose release never came here; a new plain press of the key is typing, and the claim is dropped
    r.d(KC.N, C, dt = 100)
    check("stale: new plain N press = PASS", v(r.d(KC.N, 0, dt = 200)) == Verdict.PASS)
    check("stale: claim dropped", !r.core.claimed(KC.N))
    check("stale: its UP = PASS", v(r.d(KC.N, 0, down = false, dt = 200)) == Verdict.PASS)

    // a release with another press's down time drops the claim and passes
    r.d(KC.K, C, dt = 300)
    check("stale UP (other down time) = PASS", v(r.d(KC.K, C, down = false, dt = 301)) == Verdict.PASS)
    check("stale UP drops the claim", !r.core.claimed(KC.K))
    check("then the real UP = PASS", v(r.d(KC.K, C, down = false, dt = 300)) == Verdict.PASS)

    // more than MAX_CLAIMS held presses: the oldest is forgotten (its UP passes), the newest still swallowed
    val w = Rig(ChordSets.WORKSPACE)
    val keys = listOf(KC.T, KC.W, KC.E, KC.O, KC.S)
    keys.forEachIndexed { i, k -> w.d(k, CS, dt = 10L + i, focus = TERMINAL, phase = EARLY) }
    check("5 held chords fired 5 times", w.fired.size == 5) { w.fired.toString() }
    check("oldest claim dropped (cap ${ChordCore.MAX_CLAIMS})", v(w.d(KC.T, CS, down = false, dt = 10, focus = TERMINAL)) == Verdict.PASS)
    check("newest claim kept", v(w.d(KC.S, CS, down = false, dt = 14, focus = TERMINAL)) == Verdict.SWALLOW)

    // reset() (screen gone): everything passes again
    w.d(KC.P, CS, dt = 20, focus = TERMINAL, phase = EARLY)
    w.core.reset()
    check("reset: the held chord's UP = PASS", v(w.d(KC.P, CS, down = false, dt = 20, focus = TERMINAL)) == Verdict.PASS)
}

// ----------------------------------------------------------------------------------------------- guards
private fun guards() {
    val r = Rig(ChordSets.MAIN)
    check("overlay up: no fire", v(r.d(KC.N, C, overlay = true)) == Verdict.PASS && r.fired.isEmpty())
    check("system key: no fire", v(r.d(KC.N, C, system = true)) == Verdict.PASS && r.fired.isEmpty())
    check("modifier key: PASS", v(r.d(KC.CTRL_LEFT, C)) == Verdict.PASS && v(r.d(KC.SHIFT_RIGHT, CS)) == Verdict.PASS)
    check("Esc (listed, Stage's): PASS everywhere", ChordFocus.values().all { f -> v(r.d(KC.ESCAPE, 0, focus = f)) == Verdict.PASS })
    check("Meta+N: PASS", v(r.d(KC.N, Mods.META or C)) == Verdict.PASS)
    check("Ctrl+Shift+N (not in the table): PASS", v(r.d(KC.N, CS)) == Verdict.PASS)
    check("Ctrl+Alt+N: PASS", v(r.d(KC.N, C or Mods.ALT)) == Verdict.PASS)

    // a claimed press while a sheet opens (the chord opened it): repeats and release still swallowed
    val w = Rig(ChordSets.WORKSPACE)
    check("chord opens a sheet: fire", fireOf(w.d(KC.S, CS, dt = 70, focus = TERMINAL, phase = EARLY)) == ChordSets.WS_SNIPPETS)
    check("sheet up: its repeat = SWALLOW", v(w.d(KC.S, CS, rep = 1, dt = 70, focus = VIEW, overlay = true, phase = EARLY)) == Verdict.SWALLOW)
    check("sheet up: its release = SWALLOW", v(w.d(KC.S, CS, down = false, dt = 70, focus = VIEW, overlay = true, phase = EARLY)) == Verdict.SWALLOW)
    check("sheet up: a new chord = PASS (the sheet's)", v(w.d(KC.P, CS, dt = 80, focus = VIEW, overlay = true, phase = EARLY)) == Verdict.PASS)

    // available = false (another tab / no session): the key keeps its normal path
    val a = Rig(ChordSets.MAIN, available = { it != ChordSets.HOSTS_NEW })
    check("unavailable row: PASS", v(a.d(KC.N, C)) == Verdict.PASS && a.fired.isEmpty())
    check("other rows still fire", fireOf(a.d(KC.D2, C, dt = 2)) == ChordSets.MAIN_TAB_SESSIONS)
}

// ---------------------------------------------------------------------------------------------- focus kinds and phases
private fun focusAndPhases() {
    val w = Rig(ChordSets.WORKSPACE)
    check("terminal: Ctrl+Shift+T early = FIRE", fireOf(w.d(KC.T, CS, dt = 1, focus = TERMINAL, phase = EARLY)) == ChordSets.WS_NEW_SESSION)
    check("terminal: Ctrl+T = PASS (shell's)", v(w.d(KC.T, C, dt = 2, focus = TERMINAL, phase = EARLY)) == Verdict.PASS)
    check("terminal: Ctrl+Shift+C (copy, TerminalScreen's) = PASS", v(w.d(KC.C, CS, dt = 3, focus = TERMINAL, phase = EARLY)) == Verdict.PASS)
    check("terminal: Ctrl+PageDown (KeyRouting's) = PASS", v(w.d(KC.PAGE_DOWN, C, dt = 4, focus = TERMINAL, phase = EARLY)) == Verdict.PASS)
    check("terminal: Shift+PageUp (scrollback) = PASS", v(w.d(KC.PAGE_UP, SH, dt = 5, focus = TERMINAL, phase = EARLY)) == Verdict.PASS)
    check("terminal: Ctrl+Shift+] = next session", fireOf(w.d(KC.RIGHT_BRACKET, CS, dt = 6, focus = TERMINAL, phase = EARLY)) == ChordSets.WS_NEXT_SESSION)
    check("workspace: chrome mode (VIEW) late = FIRE", fireOf(w.d(KC.W, CS, dt = 7, focus = VIEW)) == ChordSets.WS_CLOSE_SESSION)
    check("workspace: chrome mode (VIEW) early = PASS", v(w.d(KC.E, CS, dt = 8, focus = VIEW, phase = EARLY)) == Verdict.PASS)
    check("workspace: a text field (TEXT) = PASS", v(w.d(KC.E, CS, dt = 9, focus = TEXT)) == Verdict.PASS)

    val e = Rig(ChordSets.EDITOR)
    check("editor page: Ctrl+S early = FIRE", fireOf(e.d(KC.S, C, dt = 1, focus = WEB, phase = EARLY)) == ChordSets.ED_SAVE)
    check("editor page: Ctrl+Z (page's undo) = PASS", v(e.d(KC.Z, C, dt = 2, focus = WEB, phase = EARLY)) == Verdict.PASS)
    check("editor page: Ctrl+/ (page's comment) = PASS", v(e.d(KC.SLASH, C, dt = 3, focus = WEB, phase = EARLY)) == Verdict.PASS)
    check("editor page: Alt+Up (page's move line) = PASS", v(e.d(KC.DPAD_UP, Mods.ALT, dt = 4, focus = WEB, phase = EARLY)) == Verdict.PASS)
    check("editor find field: Ctrl+F early = PASS", v(e.d(KC.F, C, dt = 5, focus = TEXT, phase = EARLY)) == Verdict.PASS)
    check("editor find field: Ctrl+F late = FIRE", fireOf(e.d(KC.F, C, dt = 5, focus = TEXT)) == ChordSets.ED_FIND)
    check("editor find field: Ctrl+A (select all) = PASS", v(e.d(KC.A, C, dt = 6, focus = TEXT)) == Verdict.PASS)

    val f = Rig(ChordSets.FILES)
    check("files list: Alt+Up early = FIRE (before the ListView)", fireOf(f.d(KC.DPAD_UP, Mods.ALT, dt = 1, focus = VIEW, phase = EARLY)) == ChordSets.FILES_PARENT)
    check("files filter field: Alt+Up = PASS (caret move)", v(f.d(KC.DPAD_UP, Mods.ALT, dt = 2, focus = TEXT)) == Verdict.PASS &&
        v(f.d(KC.DPAD_UP, Mods.ALT, dt = 2, focus = TEXT, phase = EARLY)) == Verdict.PASS)
    check("files: F5 in the filter field = refresh", fireOf(f.d(KC.F5, 0, dt = 3, focus = TEXT)) == ChordSets.FILES_REFRESH_F5)
    check("files: plain R = PASS (typing)", v(f.d(KC.R, 0, dt = 4, focus = TEXT)) == Verdict.PASS)
    check("files: Enter (listed) = PASS", v(f.d(KC.ENTER, 0, dt = 5, focus = VIEW)) == Verdict.PASS)
    check("files: Ctrl+` = terminal", fireOf(f.d(KC.GRAVE, C, dt = 6, focus = VIEW)) == ChordSets.FILES_TERMINAL)

    // interleaved: a second chord while the first is still held; both releases swallowed, in any order
    val i = Rig(ChordSets.WORKSPACE)
    i.d(KC.T, CS, dt = 100, focus = TERMINAL, phase = EARLY)
    i.d(KC.W, CS, dt = 110, focus = TERMINAL, phase = EARLY)
    check("interleaved: both fired", i.fired == listOf(ChordSets.WS_NEW_SESSION, ChordSets.WS_CLOSE_SESSION)) { i.fired.toString() }
    check("interleaved: T UP first = SWALLOW", v(i.d(KC.T, CS, down = false, dt = 100, focus = TERMINAL, phase = EARLY)) == Verdict.SWALLOW)
    check("interleaved: W UP = SWALLOW", v(i.d(KC.W, Mods.SHIFT, down = false, dt = 110, focus = TERMINAL, phase = EARLY)) == Verdict.SWALLOW)

    // a repeating row (none in the tables today) steps on each repeat, never with a sheet up
    val rep = listOf(ChordSpec("step", Chord.ctrlShift(KC.J), "p4k_ks_refresh", ChordSets.G_TERMINAL, setOf(TERMINAL), repeats = true))
    val s = Rig(rep)
    s.d(KC.J, CS, dt = 1, focus = TERMINAL, phase = EARLY)
    s.d(KC.J, CS, rep = 1, dt = 1, focus = TERMINAL, phase = EARLY)
    check("repeats row: sheet up = SWALLOW", v(s.d(KC.J, CS, rep = 2, dt = 1, focus = TERMINAL, overlay = true, phase = EARLY)) == Verdict.SWALLOW)
    check("repeats row: fired twice (press + 1 repeat)", s.fired.size == 2) { s.fired.toString() }
}

// ------------------------------------------------------------------------------------- defence beyond the table's focus
private fun defence() {
    // rows a careless table could contain: the dispatcher still refuses (and validate() reports them, ChordSetsTest)
    val bad = listOf(
        ChordSpec("bad_select_all", Chord.ctrl(KC.A), "p4k_ks_refresh", ChordSets.G_GENERAL, setOf(TEXT, VIEW)),
        ChordSpec("bad_shell", Chord.ctrl(KC.D), "p4k_ks_refresh", ChordSets.G_GENERAL, setOf(TERMINAL)),
        ChordSpec("bad_web", Chord.ctrl(KC.Y), "p4k_ks_refresh", ChordSets.G_GENERAL, setOf(WEB)),
        ChordSpec("bad_plain", Chord.plain(KC.Q), "p4k_ks_refresh", ChordSets.G_GENERAL, setOf(TEXT, VIEW, NONE)),
        ChordSpec("bad_nul", Chord.ctrlShift(KC.D2), "p4k_ks_refresh", ChordSets.G_GENERAL, setOf(TERMINAL)),
    )
    val r = Rig(bad)
    check("defence: Ctrl+A in a text field = PASS", v(r.d(KC.A, C, dt = 1, focus = TEXT)) == Verdict.PASS)
    check("defence: Ctrl+A on a row (VIEW) may fire", fireOf(r.d(KC.A, C, dt = 2, focus = VIEW)) == "bad_select_all")
    check("defence: Ctrl+D in the terminal = PASS", v(r.d(KC.D, C, dt = 3, focus = TERMINAL, phase = EARLY)) == Verdict.PASS)
    check("defence: Ctrl+Y in the page = PASS", v(r.d(KC.Y, C, dt = 4, focus = WEB, phase = EARLY)) == Verdict.PASS)
    check("defence: plain Q never fires", ChordFocus.values().all { v(r.d(KC.Q, 0, dt = 5, focus = it)) == Verdict.PASS })
    check("defence: Ctrl+Shift+2 (Ctrl+@) in the terminal = PASS", v(r.d(KC.D2, CS, dt = 6, focus = TERMINAL, phase = EARLY)) == Verdict.PASS)
}

fun main() {
    wholePress(); orphans(); guards(); focusAndPhases(); defence()
    println("KEYS04 CHORDS JVM: $passed/${passed + failed} passed")
    if (failed > 0) kotlin.system.exitProcess(1)
}

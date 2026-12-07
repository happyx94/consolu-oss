package com.lulabs.consolu.ui.kit.fix19

import com.lulabs.consolu.ui.kit.EnterGate
import com.lulabs.consolu.ui.kit.FieldEnter
import com.lulabs.consolu.ui.kit.FieldEnter.Outcome.HIDE_KEYBOARD
import com.lulabs.consolu.ui.kit.FieldEnter.Outcome.NEXT_FIELD
import com.lulabs.consolu.ui.kit.FieldEnter.Outcome.PASS
import com.lulabs.consolu.ui.kit.FieldEnter.Outcome.SWALLOW

// Lane fix19: pure-JVM tests (no JUnit; run by tools/editux03_test.sh: main → "FIX19 JVM: N/N passed", exit 1 on failure).
//   - FieldEnter.decide (RC18-E03): Enter / keyboard action in a FieldRow without an onAction of its own.
//   - FieldEnter.orphan: an Enter UP / repeat whose press started on another field is consumed.
//   - FieldEnter.nextField: the forward walk to the next text box (skips rows / chips, no wrap, no loops).
//   - A model of the New host form (TextView + ViewRootImpl key routing, touch mode, FOCUSABLE_AUTO rows) that first
//     reproduces the vc18 emulator finding with the old code, then shows the fixed behaviour.

private var passed = 0
private var failed = 0

private fun check(name: String, ok: Boolean, detail: () -> String = { "" }) {
    if (ok) { passed++; println("[PASS] $name") } else { failed++; println("[FAIL] $name ${detail()}") }
}

// ------------------------------------------------------------------------------------------------ decide
private fun decide() {
    fun d(g: EnterGate, t: Long, multi: Boolean = false, next: Boolean = true, ime: Boolean = false, key: Boolean = false,
          down: Boolean = true, rep: Int = 0) = FieldEnter.decide(g, t, multi, next, ime, key, down, rep)

    // hardware Enter on a NEXT field: DOWN advances, its UP is consumed (TextView's focusSearch never runs)
    EnterGate().let { g -> check("next_key_down_up", listOf(d(g, 0, key = true), d(g, 80, key = true, down = false)) == listOf(NEXT_FIELD, SWALLOW)) }
    // the keyboard's own Next (Gboard on-screen key): one advance
    EnterGate().let { g -> check("next_ime_once", d(g, 0, ime = true) == NEXT_FIELD) }
    // both copies of one press, either order: one advance
    EnterGate().let { g ->
        val v = listOf(d(g, 0, ime = true), d(g, 3, key = true), d(g, 70, key = true, down = false))
        check("next_ime_then_key_one", v == listOf(NEXT_FIELD, SWALLOW, SWALLOW)) { "$v" }
    }
    EnterGate().let { g ->
        val v = listOf(d(g, 0, key = true), d(g, 4, ime = true), d(g, 70, key = true, down = false))
        check("next_key_then_ime_one", v == listOf(NEXT_FIELD, SWALLOW, SWALLOW)) { "$v" }
    }
    // a held key advances once (repeats off: forms never machine-gun through fields)
    EnterGate().let { g ->
        val v = listOf(d(g, 0, key = true), d(g, 500, key = true, rep = 1), d(g, 550, key = true, rep = 2), d(g, 600, key = true, rep = 3),
            d(g, 640, key = true, down = false))
        check("next_held_once", v.count { it == NEXT_FIELD } == 1 && v.drop(1).all { it == SWALLOW }) { "$v" }
    }
    // DONE / GO / SEARCH (any action other than Next) without an onAction: hide the keyboard, consume
    EnterGate().let { g -> check("done_key_hides", listOf(d(g, 0, next = false, key = true), d(g, 60, next = false, key = true, down = false)) == listOf(HIDE_KEYBOARD, SWALLOW)) }
    EnterGate().let { g -> check("done_ime_hides", d(g, 0, next = false, ime = true) == HIDE_KEYBOARD) }
    // multi-line: always PASS (Enter types a newline; the keyboard's Enter too), the gate isn't touched
    EnterGate().let { g ->
        val v = listOf(d(g, 0, multi = true, next = false, key = true), d(g, 50, multi = true, next = false, key = true, down = false),
            d(g, 100, multi = true, next = false, ime = true), d(g, 120, multi = true, key = true))
        check("multiline_passes", v.all { it == PASS }) { "$v" }
        check("multiline_leaves_gate", d(g, 130, key = true) == NEXT_FIELD) // 130 ms after a multi-line Enter: no window
    }
    // another action id than the field's (not ours) and no key: PASS → TextView's default, as before
    EnterGate().let { g -> check("other_action_passes", d(g, 0, ime = false, key = false) == PASS) }
    // one gate shared by the default-listener fields: after Name advanced, the same press's copy reaching Address is
    // swallowed (no second advance); a real second press 300 ms later on Address advances again
    EnterGate().let { g ->
        val v = listOf(d(g, 0, ime = true), d(g, 2, key = true), d(g, 60, key = true, down = false), d(g, 300, key = true))
        check("shared_gate_copy_on_next_field", v == listOf(NEXT_FIELD, SWALLOW, SWALLOW, NEXT_FIELD)) { "$v" }
    }
    // two deliberate presses 400 ms apart: two advances
    EnterGate().let { g ->
        val v = listOf(d(g, 0, key = true), d(g, 80, key = true, down = false), d(g, 400, key = true), d(g, 480, key = true, down = false))
        check("two_presses_two_advances", v == listOf(NEXT_FIELD, SWALLOW, NEXT_FIELD, SWALLOW)) { "$v" }
    }
}

// ------------------------------------------------------------------------------------------------ orphan
private fun orphan() {
    val np = FieldEnter.NO_PRESS
    check("orphan_first_down_never", !FieldEnter.orphan(np, 1000, keyDown = true, repeatCount = 0))
    check("orphan_up_no_press", FieldEnter.orphan(np, 1000, keyDown = false, repeatCount = 0))
    check("orphan_up_other_press", FieldEnter.orphan(500, 1000, keyDown = false, repeatCount = 0))
    check("orphan_up_own_press_not", !FieldEnter.orphan(1000, 1000, keyDown = false, repeatCount = 0))
    check("orphan_repeat_no_press", FieldEnter.orphan(np, 1000, keyDown = true, repeatCount = 3))
    check("orphan_repeat_own_press_not", !FieldEnter.orphan(1000, 1000, keyDown = true, repeatCount = 3))
    check("orphan_repeat_other_press", FieldEnter.orphan(900, 1000, keyDown = true, repeatCount = 1))
    check("orphan_down_time_zero_is_a_time", !FieldEnter.orphan(0, 0, keyDown = false, repeatCount = 0))
}

// ------------------------------------------------------------------------------------------------ nextField
private class N(val name: String, val field: Boolean) { override fun toString() = name }

private fun walk() {
    val a = N("a", true); val r1 = N("row1", false); val chip = N("chip", false); val b = N("b", true); val c = N("c", true)
    val order = listOf(a, r1, chip, b, c)
    fun nx(wrap: Boolean): (N) -> N? = { v -> val i = order.indexOf(v); if (i + 1 < order.size) order[i + 1] else if (wrap) order[0] else null }
    check("walk_skips_rows_and_chips", FieldEnter.nextField(a, order[0], nx(true), { it.field }) === b)
    check("walk_adjacent", FieldEnter.nextField(b, order[0], nx(true), { it.field }) === c)
    check("walk_end_null", FieldEnter.nextField(c, order[0], nx(false), { it.field }) == null)
    check("walk_wrap_to_first_null", FieldEnter.nextField(c, order[0], nx(true), { it.field }) == null)
    // the window's first focusable isn't a field (the app bar's ←): wrapping onto it still stops the walk
    val back = N("back", false); val o2 = listOf(back, a, r1, b)
    val nx2: (N) -> N? = { v -> val i = o2.indexOf(v); if (i + 1 < o2.size) o2[i + 1] else o2[0] }
    check("walk_wrap_to_first_button_null", FieldEnter.nextField(b, back, nx2, { it.field }) == null)
    check("walk_from_first_field", FieldEnter.nextField(a, back, nx2, { it.field }) === b)
    // a loop that never reaches a field or the first view (nextFocusForwardId cycle among rows)
    val x = N("x", false); val y = N("y", false)
    check("walk_loop_null", FieldEnter.nextField(a, null, { v -> if (v === a) x else if (v === x) y else x }, { it.field }) == null)
    check("walk_back_to_start_null", FieldEnter.nextField(a, null, { v -> if (v === a) x else a }, { it.field }) == null)
    // bounded: an endless chain of non-fields stops after the limit
    var made = 0
    check("walk_limit", FieldEnter.nextField(a, null, { made++; N("n$made", false) }, { it.field }, limit = 64) == null && made == 64) { "$made" }
    // a user-specified jump (nextFocusForwardId: Client ID → Client secret past the eye toggle)
    val id = N("cfId", true); val eye = N("eye", false); val sec = N("cfSecret", true)
    check("walk_user_specified", FieldEnter.nextField(id, back, { v -> if (v === id) sec else null }, { it.field }) === sec)
    check("walk_null_first_ok", FieldEnter.nextField(a, null, nx(false), { it.field }) === b)
    check("walk_eye_skipped", FieldEnter.nextField(id, null, { v -> if (v === id) eye else if (v === eye) sec else null }, { it.field }) === sec)
}

// ------------------------------------------------------------------------------------------------ form model
/**
 * The New host form as Android routes one Enter: views in FocusFinder order (ViewGroup sorts children by position, a
 * FOCUS_BEFORE_DESCENDANTS container comes before its children). Kinds: BUTTON (app bar ←, group chip, picker row: a
 * clickable View = focusable since API 26, NOT focusable in touch mode), ROW (FieldRow's clickable container: click =
 * focus its text box), FIELD (single-line EditText), MULTI (multi-line EditText). `line` = vertical band for FOCUS_DOWN.
 * Modelled TextView rules (API 26+ TextView.doKeyDown / onKeyUp / onEditorAction):
 *  - DOWN Enter: listener(IME_NULL, DOWN) if any; true → enterDown = true, consumed. Else single-line: consumed
 *    (no text), multi-line: a newline.
 *  - UP Enter: if listener && enterDown → enterDown = false, listener(UP); true → done. Else single-line →
 *    focusSearch(FOCUS_DOWN) → first focusable below (nearest band; a container's top is above its child's).
 *  - keyboard action id: listener; false + NEXT → focusSearch(FOCUS_FORWARD) (wraps to the first focusable).
 * Key events go to the view focused WHEN they are dispatched (ViewGroup.dispatchKeyEvent → mFocused). A hardware key
 * leaves touch mode (ViewRootImpl), so BUTTON / ROW views are focusable; the IME's own action keeps touch mode.
 */
private enum class K { BUTTON, ROW, FIELD, MULTI }

private class Form(val fixed: Boolean, val doneLast: Boolean = false) {
    inner class V(val name: String, val k: K, val line: Int) {
        var enterDown = false
        var press = FieldEnter.NO_PRESS
        var nextForward: V? = null
        val text = StringBuilder()
        var pressed = false
        val edit get() = k == K.FIELD || k == K.MULTI
        val listener get() = fixed && edit // old code: no listener on these rows (IME_ACTION_NEXT only)
        val next get() = k == K.FIELD && !(doneLast && name == "port")
        override fun toString() = name
    }
    val views = ArrayList<V>()
    private fun add(n: String, k: K, line: Int) = V(n, k, line).also { views.add(it) }
    val back = add("back", K.BUTTON, 0)
    val nameRow = add("nameRow", K.ROW, 1); val name = add("name", K.FIELD, 2); val chip = add("groupChip", K.BUTTON, 2)
    val addrRow = add("addressRow", K.ROW, 3); val address = add("address", K.FIELD, 4)
    val userRow = add("userRow", K.ROW, 5); val user = add("user", K.FIELD, 6)
    val portRow = add("portRow", K.ROW, 5); val port = add("port", K.FIELD, 6)
    val signIn = add("signInPicker", K.BUTTON, 7)
    val notesRow = add("notesRow", K.ROW, 8); val notes = add("notes", K.MULTI, 9)
    fun rowFor(v: V) = when (v) { nameRow -> name; addrRow -> address; userRow -> user; portRow -> port; notesRow -> notes; else -> null }

    var touch = true
    var focus: V = name
    var imeHidden = false
    var advances = 0
    private val gate = EnterGate(repeats = false)

    private fun focusables() = views.filter { if (touch) it.edit else true }
    fun forward(from: V): V? {
        from.nextForward?.let { return it }
        val l = focusables(); if (l.size < 2) return null
        val i = l.lastIndexOf(from)
        return if (i >= 0 && i + 1 < l.size) l[i + 1] else l[0]
    }
    private fun down(from: V): V? = focusables().filter { it.line > from.line }.minByOrNull { it.line }
    private fun listenerCall(v: V, t: Long, ime: Boolean, key: Boolean, keyDown: Boolean, rep: Int): Boolean {
        if (!v.listener) return false
        return when (FieldEnter.decide(gate, t, v.k == K.MULTI, v.next, ime, key, keyDown, rep)) {
            NEXT_FIELD -> { val first = focusables().firstOrNull()
                val target = FieldEnter.nextField(v, first, { forward(it) }, { it.edit })
                if (target != null) { focus = target; advances++ } else imeHidden = true; true }
            HIDE_KEYBOARD -> { imeHidden = true; true }
            SWALLOW -> true
            PASS -> false
        }
    }
    fun keyDown(t: Long, downTime: Long, rep: Int = 0) {
        touch = false
        val v = focus
        if (v.edit) {
            if (fixed) { if (rep == 0) v.press = downTime else if (FieldEnter.orphan(v.press, downTime, true, rep)) return }
            if (listenerCall(v, t, false, true, true, rep)) { v.enterDown = true; return }
            if (v.k == K.MULTI) v.text.append('\n')
        } else v.pressed = true
    }
    fun keyUp(t: Long, downTime: Long) {
        val v = focus
        if (v.edit) {
            if (fixed) { val o = FieldEnter.orphan(v.press, downTime, false, 0); v.press = FieldEnter.NO_PRESS; if (o) return }
            if (v.listener && v.enterDown) { v.enterDown = false; if (listenerCall(v, t, false, true, false, 0)) return }
            if (v.k == K.FIELD) down(v)?.let { focus = it }
        } else if (v.pressed) { v.pressed = false; rowFor(v)?.let { focus = it } }
    }
    fun imeAction(t: Long) { // the keyboard's Next key (Gboard), touch mode kept
        val v = focus
        if (listenerCall(v, t, true, false, true, 0)) return
        if (v.k == K.FIELD && v.next) forward(v)?.let { focus = it; advances++ }
    }
    fun enter(t: Long, holdRepeats: Int = 0) {
        keyDown(t, t)
        for (r in 1..holdRepeats) keyDown(t + 450 + 50L * r, t, r)
        keyUp(t + 80 + 50L * holdRepeats, t)
    }
}

private fun model() {
    // --- the vc18 finding, reproduced with the old code (no listener on Name / Address)
    Form(fixed = false).let { f ->
        f.enter(0)
        check("old_reproduces_rc18_e03_name", f.focus === f.addrRow && !f.focus.edit) { "focus=${f.focus}" }
        f.focus = f.address; f.enter(1000)
        check("old_reproduces_rc18_e03_address", !f.focus.edit) { "focus=${f.focus}" }
    }
    Form(fixed = false).let { f -> f.imeAction(0); check("old_gboard_next_ok", f.focus === f.address && f.advances == 1) { "focus=${f.focus}" } }

    // --- fixed: one hardware Enter per field walks the form text box by text box, never a row / chip / picker
    Form(fixed = true).let { f ->
        val seen = ArrayList<String>()
        f.enter(0); seen.add(f.focus.name)
        f.enter(1000); seen.add(f.focus.name)
        f.enter(2000); seen.add(f.focus.name)
        f.enter(3000); seen.add(f.focus.name)
        check("fixed_enter_walk", seen == listOf("address", "user", "port", "notes")) { "$seen" }
        check("fixed_enter_walk_advances_4", f.advances == 4) { "${f.advances}" }
        check("fixed_ime_stays_up", !f.imeHidden)
        // Notes is multi-line: Enter types a newline there, focus stays
        f.enter(4000)
        check("fixed_notes_newline", f.focus === f.notes && f.notes.text.toString() == "\n") { "focus=${f.focus} text=${f.notes.text.length}" }
        check("fixed_no_stray_text", listOf(f.name, f.address, f.user, f.port).all { it.text.isEmpty() })
    }
    // held Enter on Name: exactly one advance, no repeat lands in a later field, nothing typed anywhere
    Form(fixed = true).let { f ->
        f.enter(0, holdRepeats = 6)
        check("fixed_held_one_advance", f.focus === f.address && f.advances == 1) { "focus=${f.focus} adv=${f.advances}" }
    }
    // held Enter on Port (the next text box is the multi-line Notes): one advance, no newlines from the repeats
    Form(fixed = true).let { f ->
        f.focus = f.port; f.enter(0, holdRepeats = 5)
        check("fixed_held_into_multiline_no_newline", f.focus === f.notes && f.notes.text.isEmpty() && f.advances == 1) {
            "focus=${f.focus} text=${f.notes.text.length} adv=${f.advances}" }
    }
    // the keyboard's Next (touch mode): one advance, same as before
    Form(fixed = true).let { f -> f.imeAction(0); check("fixed_gboard_next_once", f.focus === f.address && f.advances == 1) }
    // both copies of one press (keyboard action first, then the key reaches the NEW field): one advance
    Form(fixed = true).let { f ->
        f.imeAction(0); f.keyDown(2, 2); f.keyUp(70, 2)
        check("fixed_ime_then_key_one_advance", f.focus === f.address && f.advances == 1) { "focus=${f.focus} adv=${f.advances}" }
    }
    // key first, keyboard action second (delivered to the field that now has focus): one advance
    Form(fixed = true).let { f ->
        f.keyDown(0, 0); f.imeAction(4); f.keyUp(70, 0)
        check("fixed_key_then_ime_one_advance", f.focus === f.address && f.advances == 1) { "focus=${f.focus} adv=${f.advances}" }
    }
    // a lone UP whose DOWN the keyboard kept (an IME that consumes only the DOWN): consumed, focus stays
    Form(fixed = true).let { f -> f.touch = false; f.keyUp(0, 0); check("fixed_lone_up_consumed", f.focus === f.name) { "focus=${f.focus}" } }
    // last single-line field with no text box after it (form variant without Notes): the keyboard hides, focus stays
    Form(fixed = true).let { f ->
        f.views.remove(f.notesRow); f.views.remove(f.notes)
        f.focus = f.port; f.enter(0)
        check("fixed_last_next_hides", f.focus === f.port && f.imeHidden && f.advances == 0) { "focus=${f.focus} hidden=${f.imeHidden}" }
        f.imeHidden = false; f.touch = true; f.imeAction(1000)
        check("fixed_last_gboard_next_hides_no_wrap", f.focus === f.port && f.imeHidden) { "focus=${f.focus}" }
    }
    // a DONE field without onAction (e.g. Files › Properties › Octal): Enter hides the keyboard, focus stays
    Form(fixed = true, doneLast = true).let { f ->
        f.focus = f.port; f.enter(0)
        check("fixed_done_hides", f.focus === f.port && f.imeHidden && f.advances == 0) { "focus=${f.focus}" }
    }
    // nextFocusForwardId still wins (Client ID → Client secret)
    Form(fixed = true).let { f ->
        f.name.nextForward = f.port
        f.enter(0)
        check("fixed_next_forward_id", f.focus === f.port) { "focus=${f.focus}" }
    }
}

// ------------------------------------------------------------------------------------------------ files follow (RC18-E04)
private fun follow() {
    val ff = com.lulabs.consolu.ui.files.model.FilesFollow
    fun s(id: String, host: String, c: Boolean) = com.lulabs.consolu.ui.files.model.FilesFollow.S(id, host, c)
    // the vc18 case: Files on ended s1 (V17 key), the editor's Reconnect opened s2 for the same host → follow s2
    val after = listOf(s("s1", "hV17", false), s("s2", "hV17", true))
    check("follow_new_session_same_host", ff.target(true, "hV17", "s1", after) == "s2")
    // s1 already gone from the list (Disconnect removes it): same answer
    check("follow_old_removed", ff.target(true, "hV17", "s1", listOf(s("s2", "hV17", true))) == "s2")
    // not while the new session is still connecting (attach then), and not to another host's session
    check("follow_waits_for_connected", ff.target(true, "hV17", "s1", listOf(s("s2", "hV17", false))) == null)
    check("follow_other_host_never", ff.target(true, "hV17", "s1", listOf(s("s9", "hOther", true))) == null)
    // a healthy screen never jumps (OPEN / LOST / FAILED / OPENING = ended false)
    check("follow_only_when_ended", ff.target(false, "hV17", "s1", after) == null)
    check("follow_unknown_host_never", ff.target(true, null, "s1", after) == null)
    // the same id CONNECTED again (Retry on the terminal's failed card) is preferred over another session
    check("follow_same_id_revived", ff.target(true, "hV17", "s1", listOf(s("s1", "hV17", true), s("s2", "hV17", true))) == "s1")
    // two live sessions of the host: the newest (sessions are oldest first)
    check("follow_newest", ff.target(true, "hV17", "s1", listOf(s("s1", "hV17", false), s("s2", "hV17", true), s("s3", "hV17", true))) == "s3")
    check("follow_nothing_live", ff.target(true, "hV17", "s1", listOf(s("s1", "hV17", false))) == null)
    // loop guard: the same target once per 5 s, a different one any time, the same again after 5 s
    val g = com.lulabs.consolu.ui.files.model.FilesFollow.Guard()
    val v = listOf(g.allow("s2", 1000), g.allow("s2", 1500), g.allow("s3", 1600), g.allow("s3", 6599), g.allow("s3", 6600))
    check("follow_guard", v == listOf(true, false, true, false, true)) { "$v" }
}

fun main() {
    decide(); orphan(); walk(); model(); follow()
    val total = passed + failed
    println("FIX19 JVM: $passed/$total passed")
    if (failed > 0) System.exit(1)
}

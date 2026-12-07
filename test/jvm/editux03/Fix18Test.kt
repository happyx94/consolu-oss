package com.lulabs.consolu.ui.edit.fix18

import com.lulabs.consolu.ui.edit.EditorBar
import com.lulabs.consolu.ui.edit.EditorSpace
import com.lulabs.consolu.ui.kit.EnterGate
import com.lulabs.consolu.ui.kit.EnterGate.Verdict.ACT
import com.lulabs.consolu.ui.kit.EnterGate.Verdict.PASS
import com.lulabs.consolu.ui.kit.EnterGate.Verdict.SWALLOW

// Lane fix18: pure-JVM tests (no JUnit; run by tools/editux03_test.sh: main → "FIX18 JVM: N/N passed", exit 1 on failure).
//   - EnterGate (RC17-E03): one Enter press = exactly one action, whichever path(s) it takes into the listener.
//   - EditorSpace (RC17-E02): ≥ 3 whole text rows with find + replace + keyboard up at 360 × 640 dp.
//   - EditorBar (RC17-E04): the file name keeps ≥ 96 dp in the editor app bar.
//md (emulator 360 × 640 dp, density 2, measured from the vc17 shots).

private var passed = 0
private var failed = 0

private fun check(name: String, ok: Boolean, detail: () -> String = { "" }) {
    if (ok) { passed++; println("[PASS] $name") } else { failed++; println("[FAIL] $name ${detail()}") }
}

private fun near(a: Float, b: Float, eps: Float = 0.05f) = Math.abs(a - b) <= eps

/** One arrival at a listener: a keyboard action (no event), or an Enter key event. */
private sealed class In(val t: Long) {
    class Ime(t: Long) : In(t)
    class Down(t: Long, val repeat: Int = 0) : In(t)
    class Up(t: Long) : In(t)
    class Other(t: Long) : In(t)
}

private fun feed(g: EnterGate, seq: List<In>): List<EnterGate.Verdict> = seq.map {
    when (it) {
        is In.Ime -> g.verdict(it.t, imeAction = true, enterKey = false)
        is In.Down -> g.verdict(it.t, imeAction = false, enterKey = true, keyDown = true, repeatCount = it.repeat)
        is In.Up -> g.verdict(it.t, imeAction = false, enterKey = true, keyDown = false)
        is In.Other -> g.verdict(it.t, imeAction = false, enterKey = false)
    }
}

private fun acts(v: List<EnterGate.Verdict>) = v.count { it == ACT }

private fun gate() {
    // IME action, then the hardware key reaches the field too (the RC17-E03 double): one action, all consumed
    feed(EnterGate(), listOf(In.Ime(1000), In.Down(1003), In.Up(1060))).let {
        check("ime_then_key_one_act", it == listOf(ACT, SWALLOW, SWALLOW)) { "$it" }
    }
    // key first, then the IME's action for the same press
    feed(EnterGate(), listOf(In.Down(1000), In.Ime(1004), In.Up(1070))).let {
        check("key_then_ime_one_act", it == listOf(ACT, SWALLOW, SWALLOW)) { "$it" }
    }
    // the same key event arriving twice (doubled DOWN, repeatCount 0)
    feed(EnterGate(), listOf(In.Down(1000), In.Down(1001), In.Up(1050), In.Up(1051))).let {
        check("two_keys_one_act", acts(it) == 1 && it.first() == ACT) { "$it" }
    }
    // the IME action twice (some keyboards send the action on DOWN and UP)
    feed(EnterGate(), listOf(In.Ime(1000), In.Ime(1090))).let { check("ime_twice_one_act", it == listOf(ACT, SWALLOW)) { "$it" } }
    // a held key in the find field keeps stepping (system repeat: first after ~500 ms, then every ~50 ms), and a
    // keyboard copy of a repeat can't double it
    val held = listOf(In.Down(0), In.Ime(2), In.Down(500, 1), In.Down(550, 2), In.Ime(552), In.Down(600, 3), In.Down(606, 3), In.Up(620))
    feed(EnterGate(repeats = true), held).let {
        check("autorepeat_find_steps_4", acts(it) == 4) { "$it" }
        check("autorepeat_find_order", it == listOf(ACT, SWALLOW, ACT, ACT, SWALLOW, ACT, SWALLOW, SWALLOW)) { "$it" }
    }
    // replace field / forms: a held key acts once (no machine-gun replaces, no resubmit)
    feed(EnterGate(repeats = false), held).let { check("autorepeat_replace_once", acts(it) == 1 && it.first() == ACT) { "$it" } }
    // ...its repeats keep the window open: a new press 300 ms after the last repeat acts, 100 ms after it doesn't
    feed(EnterGate(repeats = false), held + listOf(In.Down(906), In.Up(950))).let {
        check("after_hold_new_press_300ms_acts", acts(it) == 2 && it[8] == ACT) { "$it" }
    }
    feed(EnterGate(repeats = false), held + listOf(In.Down(706))).let {
        check("after_hold_press_100ms_swallowed", acts(it) == 1 && it[8] == SWALLOW) { "$it" }
    }
    // two deliberate presses 400 ms apart: two actions, by key or by the keyboard's action key
    feed(EnterGate(), listOf(In.Down(0), In.Up(80), In.Down(400), In.Up(480))).let {
        check("two_presses_400ms_key", it == listOf(ACT, SWALLOW, ACT, SWALLOW)) { "$it" }
    }
    feed(EnterGate(), listOf(In.Ime(0), In.Ime(400))).let { check("two_presses_400ms_ime", it == listOf(ACT, ACT)) { "$it" } }
    // each of two presses doubled (the emulator's 19:46:01 and 19:48:42 tries): exactly one replace per press
    feed(EnterGate(), listOf(In.Ime(0), In.Down(3), In.Up(70), In.Down(161_000), In.Ime(161_004), In.Up(161_080))).let {
        check("rc17_e03_replay_2_presses_2_acts", acts(it) == 2 && it[0] == ACT && it[3] == ACT) { "$it" }
    }
    // the window boundary: 249 ms = the same press, 250 ms = a new one; a dropped copy doesn't move the window
    feed(EnterGate(), listOf(In.Down(0), In.Down(249))).let { check("window_249_swallowed", it == listOf(ACT, SWALLOW)) { "$it" } }
    feed(EnterGate(), listOf(In.Down(0), In.Down(250))).let { check("window_250_acts", it == listOf(ACT, ACT)) { "$it" } }
    feed(EnterGate(), listOf(In.Down(0), In.Ime(200), In.Down(260))).let {
        check("dropped_copy_keeps_window", it == listOf(ACT, SWALLOW, ACT)) { "$it" }
    }
    // a key UP never acts, even alone (it must be consumed so TextView doesn't move focus down)
    feed(EnterGate(), listOf(In.Up(0))).let { check("lone_up_swallowed", it == listOf(SWALLOW)) { "$it" } }
    // anything else passes untouched and doesn't open a window
    feed(EnterGate(), listOf(In.Other(0), In.Down(10))).let { check("other_passes", it == listOf(PASS, ACT)) { "$it" } }
    // the first arrival ever acts at t = 0; a clock that went backwards doesn't swallow
    feed(EnterGate(), listOf(In.Down(0))).let { check("first_at_zero_acts", it == listOf(ACT)) { "$it" } }
    feed(EnterGate(), listOf(In.Down(5000), In.Down(4000))).let { check("clock_back_acts", it == listOf(ACT, ACT)) { "$it" } }
    // gates are per field: the find field and the replace field don't swallow each other's press
    val q = EnterGate(repeats = true); val r = EnterGate()
    check("per_field_gates", q.verdict(100, true, false) == ACT && r.verdict(101, true, false) == ACT)
    check("window_constants", EnterGate.WINDOW_MS == 250L && EnterGate.REPEAT_MIN_MS == 30L)
}

private fun space() {
    val row = 13.5f * EditorSpace.LINE_HEIGHT
    val min = EditorSpace.minCardDp(13.5f)
    println("  row ${"%.2f".format(row)} dp, min card ${"%.2f".format(min)} dp at the default 13.5 px")
    check("min_card_13_5", near(min, 89.48f)) { "$min" }
    check("min_card_is_4_rows_plus_pad", near(min, 4 * row + 2f))

    // vc17 emulator, 360 × 640 dp, density 2: column = (682 − 132) px / 2 = 275 dp (app bar top 132 px, IME top 682 px)
    val col = 275f
    val bar = 56f; val margins = 6f; val keys = 50f; val chips = 44f; val toggles = 46f
    val findReplace = 2f + 44f + 4f + 48f + 6f   // pad top + find row + replace row (+4 margin) + pad bottom = 104
    val findOnly = 2f + 44f + 6f                  // = 52
    // the vc17 arithmetic reproduces the measured bands: find open (no replace) → 21 dp card = 19 dp of text (38 px ✔)
    val oldFind = col - bar - findOnly - toggles - chips - margins - keys
    check("vc17_find_band_19dp_measured_38px", near(oldFind - EditorSpace.CARD_PAD_DP, 19f)) { "$oldFind" }
    val oldReplace = col - bar - findReplace - toggles - chips - margins - keys
    check("vc17_replace_card_negative_clipped", oldReplace < 0f) { "$oldReplace" }

    val fixedR = bar + findReplace + margins       // 166: bottom bar hidden (cramped), no banner
    val fixedF = bar + findOnly + margins          // 114
    // find field focused, replace open (the RC17-E02 target): keys, chips, toggles give way → 109 dp ≥ 89.5
    EditorSpace.plan(col, fixedR, keys, chips, toggles, min, true, true, findFocused = true, keysWanted = true).let {
        println("  360x640 replace+find focus: $it")
        check("e02_replace_focus_keys_hidden", !it.keys)
        check("e02_replace_focus_all_give_way", !it.chips && !it.toggles) { "$it" }
        check("e02_replace_focus_card_109", near(it.cardDp, 109f)) { "$it" }
        check("e02_replace_focus_ge_3_whole_rows", it.cardDp >= min && Math.floor(((it.cardDp - 2f) / row).toDouble()) - 1 >= 3) { "$it" }
    }
    // find field focused, replace closed: only keys + chips give way, the toggles stay → 115 dp
    EditorSpace.plan(col, fixedF, keys, chips, toggles, min, true, true, findFocused = true, keysWanted = true).let {
        println("  360x640 find focus: $it")
        check("e02_find_focus_toggles_stay", !it.keys && !it.chips && it.toggles) { "$it" }
        check("e02_find_focus_card_115", near(it.cardDp, 115f) && it.cardDp >= min) { "$it" }
    }
    // caret in the text with find + replace open: the key row stays (typing), chips + toggles give way (was 0 dp → 59)
    EditorSpace.plan(col, fixedR, keys, chips, toggles, min, true, true, findFocused = false, keysWanted = true).let {
        println("  360x640 replace+text focus: $it")
        check("text_focus_keys_stay", it.keys && !it.chips && !it.toggles) { "$it" }
        check("text_focus_card_59", near(it.cardDp, 59f)) { "$it" }
    }
    EditorSpace.plan(col, fixedF, keys, chips, toggles, min, true, true, findFocused = false, keysWanted = true).let {
        check("text_focus_find_only_card_111", it.keys && near(it.cardDp, 111f) && it.cardDp >= min) { "$it" }
    }
    // read-only (no key row wanted) with find focused: same as above minus nothing
    EditorSpace.plan(col, fixedF, keys, chips, toggles, min, true, true, findFocused = true, keysWanted = false).let {
        check("readonly_find_focus_no_keys", !it.keys) { "$it" }
    }
    // test phone 393 × 870 dp: IME top 1571 px / 2.75 = 571 dp, status bar ~32 dp → column ~539 dp, not cramped (save bar 62 dp)
    val phone393 = 539f; val save = 62f
    EditorSpace.plan(phone393, fixedR + save, keys, chips, toggles, min, true, true, findFocused = true, keysWanted = true).let {
        println("  393x870 replace+find focus: $it")
        check("phone_find_focus_only_keys_go", !it.keys && it.chips && it.toggles) { "$it" }
        check("phone_find_focus_more_room", near(it.cardDp, 221f)) { "$it" }
    }
    EditorSpace.plan(phone393, fixedR + save, keys, chips, toggles, min, true, true, findFocused = false, keysWanted = true).let {
        check("phone_text_focus_unchanged", it.keys && it.chips && it.toggles) { "$it" }
    }
    // the smallest not-cramped column (420 dp) still keeps chips + toggles with the find field focused
    EditorSpace.plan(420f, fixedR + save, keys, chips, toggles, min, true, true, findFocused = true, keysWanted = true).let {
        check("col420_find_focus_unchanged_but_keys", !it.keys && it.chips && it.toggles && it.cardDp >= min) { "$it" }
    }
    // keyboard down or find closed: nothing changes
    for (focus in listOf(false, true)) {
        EditorSpace.plan(col, fixedR, keys, chips, toggles, min, true, false, focus, keysWanted = false).let {
            check("ime_down_all_back_focus$focus", it.chips && it.toggles && !it.keys) { "$it" }
        }
        EditorSpace.plan(col, bar + margins, keys, chips, toggles, min, false, true, focus, keysWanted = true).let {
            check("find_closed_keys_follow_wanted_focus$focus", it.keys && it.chips && it.toggles) { "$it" }
        }
    }
    // no chips: hiding them gains nothing, the toggle row goes next
    EditorSpace.plan(col, fixedR, keys, 0f, toggles, min, true, true, findFocused = true, keysWanted = true).let {
        check("no_chips_toggles_go", !it.toggles && near(it.cardDp, 109f)) { "$it" }
    }
    // the largest text size (19 px): best effort, everything that can give way does
    EditorSpace.plan(col, fixedR, keys, chips, toggles, EditorSpace.minCardDp(19f), true, true, true, true).let {
        check("font19_best_effort", !it.keys && !it.chips && !it.toggles) { "$it" }
    }
}

private fun bar() {
    val all = setOf("undo", "redo", "save", "search", "more")
    check("title_360_all_54dp_vc17", near(EditorBar.titleDp(360f, 5), 54f)) { "${EditorBar.titleDp(360f, 5)}" }
    check("bar_360_all_moves_search", EditorBar.overflow(360f, all) == listOf("search")) { "${EditorBar.overflow(360f, all)}" }
    check("bar_360_all_title_102", near(EditorBar.titleDp(360f, 4), 102f))
    check("bar_360_typing_keeps_search", EditorBar.overflow(360f, setOf("undo", "save", "search", "more")).isEmpty())
    check("bar_360_redo_keeps_search", EditorBar.overflow(360f, setOf("undo", "redo", "search", "more")).isEmpty())
    check("bar_360_readonly", EditorBar.overflow(360f, setOf("search", "more")).isEmpty())
    check("bar_393_all_moves_search", EditorBar.overflow(393f, all) == listOf("search")) { "${EditorBar.overflow(393f, all)}" }
    check("bar_393_four_keeps", EditorBar.overflow(393f, setOf("undo", "redo", "search", "more")).isEmpty())
    check("bar_320_all_moves_search_redo", EditorBar.overflow(320f, all) == listOf("search", "redo")) { "${EditorBar.overflow(320f, all)}" }
    check("bar_320_title_110", near(EditorBar.titleDp(320f, 3), 110f))
    val tiny = EditorBar.overflow(280f, all)
    check("bar_never_moves_undo_save_more", tiny.all { it in EditorBar.MOVABLE }) { "$tiny" }
    // ed10 (1.0, P-1): at 2.0× text the title's minimum doubles — Search then Redo go into ⋮ sooner; 1.0× unchanged
    check("ed10_bar_min_title_scales", near(EditorBar.minTitleDp(1f), 96f) && near(EditorBar.minTitleDp(1.3f), 124.8f)
        && near(EditorBar.minTitleDp(2f), 192f) && near(EditorBar.minTitleDp(0.85f), 96f) && near(EditorBar.minTitleDp(3f), 192f))
    check("ed10_bar_360_2x_moves_both", EditorBar.overflow(360f, all, 2f) == listOf("search", "redo")) { "${EditorBar.overflow(360f, all, 2f)}" }
    check("ed10_bar_393_2x_reading_keeps", EditorBar.overflow(393f, setOf("search", "more"), 2f).isEmpty())
    check("ed10_bar_360_2x_typing_moves_search", EditorBar.overflow(360f, setOf("undo", "save", "search", "more"), 2f) == listOf("search"))
        { "${EditorBar.overflow(360f, setOf("undo", "save", "search", "more"), 2f)}" }
    check("ed10_bar_1x_default_same", EditorBar.overflow(360f, all, 1f) == EditorBar.overflow(360f, all))
    check("ed10_savebar_360", !EditorBar.stackSaveBar(360f, 1f) && EditorBar.stackSaveBar(360f, 1.3f) && EditorBar.stackSaveBar(360f, 2f))
    check("ed10_savebar_393", !EditorBar.stackSaveBar(393f, 1f) && !EditorBar.stackSaveBar(393f, 1.3f) && EditorBar.stackSaveBar(393f, 2f))
    check("ed10_savebar_tablet_2x", !EditorBar.stackSaveBar(600f, 2f))
    // after the rule the title is never left below 96 dp at the phone widths
    for (w in listOf(320f, 360f, 393f, 412f)) for (n in 2..5) {
        val shown = listOf("undo", "redo", "save", "search", "more").takeLast(n).toSet()
        val left = EditorBar.titleDp(w, shown.size - EditorBar.overflow(w, shown).size)
        check("title_ge_96_w${w.toInt()}_n$n", left >= EditorBar.MIN_TITLE_DP) { "$left" }
    }
}

fun main() {
    gate(); space(); bar()
    val total = passed + failed
    println("FIX18 JVM: $passed/$total passed")
    if (failed > 0) System.exit(1)
}

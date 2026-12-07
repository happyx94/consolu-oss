package com.lulabs.consolu.ui.edit

// Lane editux03: pure-JVM tests of the editor-screen rules (no JUnit; run by tools/editux03_test.sh:
// main → "EDITUX03 JVM: N/N passed", exit 1 on any failure).
//   - KeyRowLayout (UX S2 + N1): the coding-key row's fixed cluster and how much of the strip shows.
//   - EditorBack (RC14-E05): system Back with the keyboard up only hides the keyboard; never two dead Backs in a row.

private var passed = 0
private var failed = 0

private fun check(name: String, ok: Boolean, detail: () -> String = { "" }) {
    if (ok) { passed++; println("[PASS] $name") } else { failed++; println("[FAIL] $name ${detail()}") }
}

private fun near(a: Float, b: Float, eps: Float = 0.005f) = Math.abs(a - b) <= eps

private fun keyRow() {
    // ⇤ pinned only from 440 dp
    check("pin_outdent_439_no", !KeyRowLayout.pinOutdent(439.9f))
    check("pin_outdent_440_yes", KeyRowLayout.pinOutdent(440f))
    check("pinned_360", KeyRowLayout.pinnedKeys(360f) == listOf("indent", "left", "right")) { "${KeyRowLayout.pinnedKeys(360f)}" }
    check("pinned_393", KeyRowLayout.pinnedKeys(393f) == listOf("indent", "left", "right"))
    check("pinned_600", KeyRowLayout.pinnedKeys(600f) == listOf("outdent", "indent", "left", "right"))
    // touch targets
    check("key_target_48", KeyRowLayout.KEY_DP >= 48)
    check("tab_target_ge_key", KeyRowLayout.TAB_DP >= KeyRowLayout.KEY_DP)
    // strip widths (dp) and visible keys: values recorded in the design notes
    val w360 = KeyRowLayout.stripDp(360f); val w393 = KeyRowLayout.stripDp(393f); val w440 = KeyRowLayout.stripDp(440f)
    println("  strip dp: 360->$w360 393->$w393 440->$w440")
    check("strip_360_203dp", near(w360, 203f)) { "$w360" }
    check("strip_393_236dp", near(w393, 236f)) { "$w393" }
    check("strip_440_235dp", near(w440, 235f)) { "$w440" }
    val v320 = KeyRowLayout.visibleStripKeys(320f)
    val v360 = KeyRowLayout.visibleStripKeys(360f)
    val v393 = KeyRowLayout.visibleStripKeys(393f)
    val v440 = KeyRowLayout.visibleStripKeys(440f)
    println("  visible strip keys (Tab counted): 320->$v320 360->$v360 393->$v393 440->$v440")
    check("visible_360_3.96", near(v360, 3.958f, 0.01f)) { "$v360" }
    check("visible_393_4.65", near(v393, 4.646f, 0.01f)) { "$v393" }
    check("visible_440_4.62", near(v440, 4.625f, 0.01f)) { "$v440" }
    // the strip always shows Tab + at least 2 whole glyph keys, even at Android's smallest width (320 dp)
    check("visible_320_ge_3", v320 >= 3f) { "$v320" }
    // pinning ⇤ at 440 never leaves the strip with less than it had at 393 (minus a rounding sliver)
    check("pin_keeps_strip", v440 >= v393 - 0.05f) { "440=$v440 393=$v393" }
    // a partly shown key at the strip's end (the fading edge hint that it scrolls) on the two phone widths
    check("partial_key_360", v360 % 1f > 0.1f) { "$v360" }
    check("partial_key_393", v393 % 1f > 0.1f) { "$v393" }
}

private fun back() {
    val S = EditorBack.Step.values()
    // an overlay owns Back
    for (ime in listOf(false, true)) for (asked in listOf(false, true)) for (find in listOf(false, true))
        check("overlay_none_ime${ime}_asked${asked}_find$find", EditorBack.step(true, ime, asked, find) == EditorBack.Step.NONE)
    // keyboard up → only hide it (the RC14-E05 fix), find open or not
    check("ime_up_hides", EditorBack.step(false, true, false, false) == EditorBack.Step.HIDE_IME)
    check("ime_up_find_hides", EditorBack.step(false, true, false, true) == EditorBack.Step.HIDE_IME)
    // keyboard down → find first, then leave
    check("ime_down_find_closes", EditorBack.step(false, false, false, true) == EditorBack.Step.CLOSE_FIND)
    check("ime_down_leaves", EditorBack.step(false, false, false, false) == EditorBack.Step.LEAVE)
    // a hide that never showed up in the insets: the next Back goes on (find, then leave)
    check("lost_hide_find", EditorBack.step(false, true, true, true) == EditorBack.Step.CLOSE_FIND)
    check("lost_hide_leave", EditorBack.step(false, true, true, false) == EditorBack.Step.LEAVE)
    // flag bookkeeping
    check("insets_gone_clears", !EditorBack.afterInsets(true, wasUp = true, nowUp = false))
    check("insets_back_clears", !EditorBack.afterInsets(true, wasUp = false, nowUp = true))
    check("insets_same_keeps", EditorBack.afterInsets(true, wasUp = true, nowUp = true))
    check("insets_same_keeps_false", !EditorBack.afterInsets(false, wasUp = true, nowUp = true))
    // property: with no insets change in between, two Backs in a row never both do nothing visible (HIDE_IME twice)
    var pairs = 0; var bad = 0
    for (ime in listOf(false, true)) for (find in listOf(false, true)) {
        val s1 = EditorBack.step(false, ime, false, find)
        val asked = s1 == EditorBack.Step.HIDE_IME
        val s2 = EditorBack.step(false, ime, asked, find)
        pairs++; if (s1 == EditorBack.Step.HIDE_IME && s2 == EditorBack.Step.HIDE_IME) bad++
    }
    check("never_two_dead_backs ($pairs states)", bad == 0) { "bad=$bad" }
    // the vc15 sequence: dirty, keyboard up, Back → hide only; keyboard gone (insets) → flag cleared; no dialog path
    var asked = false
    val first = EditorBack.step(false, true, asked, false)
    if (first == EditorBack.Step.HIDE_IME) asked = true
    asked = EditorBack.afterInsets(asked, wasUp = true, nowUp = false)
    check("vc15_back_hides_only", first == EditorBack.Step.HIDE_IME)
    check("vc15_flag_cleared_after_hide", !asked)
    // …and a later Back (keyboard down) is the real leave, as before
    check("vc15_next_back_leaves", EditorBack.step(false, false, asked, false) == EditorBack.Step.LEAVE)
    // the keyboard comes back for more typing → Back hides it again (not leave)
    asked = EditorBack.afterInsets(asked, wasUp = false, nowUp = true)
    check("retype_back_hides_again", EditorBack.step(false, true, asked, false) == EditorBack.Step.HIDE_IME)
    check("steps_enum_4", S.size == 4)
}

/** RC16-E02: find open with the keyboard up → Back, Back, Back = hide keyboard, close find (no keyboard), ask/leave. */
private fun findBack() {
    check("find_close_ime_down_quiet", !EditorBack.imeAfterFindClose(false))
    check("find_close_ime_up_keeps", EditorBack.imeAfterFindClose(true))
    val t = 100_000L
    check("focus_quiet_suppressed", !EditorBack.showImeOnFocus(true, true, t, t + 40))
    check("focus_quiet_edge_suppressed", !EditorBack.showImeOnFocus(true, true, t, t + EditorBack.QUIET_FOCUS_MS))
    check("focus_quiet_expired_shows", EditorBack.showImeOnFocus(true, true, t, t + EditorBack.QUIET_FOCUS_MS + 1))
    check("focus_no_quiet_shows", EditorBack.showImeOnFocus(true, true, null, t))
    check("focus_readonly_never", !EditorBack.showImeOnFocus(true, false, null, t))
    check("blur_never", !EditorBack.showImeOnFocus(false, true, null, t))
    check("focus_clock_back_shows", EditorBack.showImeOnFocus(true, true, t, t - 1)) // a stale stamp never blocks forever
    // the dev-emu sequence on vc16: dirty, editing, find open + its keyboard up
    var ime = true; var asked = false; var find = true; var quiet: Long? = null; var now = t
    val b1 = EditorBack.step(false, ime, asked, find)
    if (b1 == EditorBack.Step.HIDE_IME) { asked = true; asked = EditorBack.afterInsets(asked, wasUp = true, nowUp = false); ime = false }
    now += 12_000
    val b2 = EditorBack.step(false, ime, asked, find)
    if (b2 == EditorBack.Step.CLOSE_FIND) { find = false; quiet = if (EditorBack.imeAfterFindClose(ime)) null else now }
    // the page answers the focus cmd ~ms later
    if (EditorBack.showImeOnFocus(true, true, quiet, now + 30)) ime = true
    quiet = null
    now += 19_000
    val b3 = EditorBack.step(false, ime, asked, find)
    check("seq_b1_hides_ime", b1 == EditorBack.Step.HIDE_IME)
    check("seq_b2_closes_find", b2 == EditorBack.Step.CLOSE_FIND)
    check("seq_no_keyboard_after_b2", !ime)
    check("seq_b3_leaves (dirty → Discard question)", b3 == EditorBack.Step.LEAVE) { "$b3" }
}

fun main() {
    keyRow()
    back()
    findBack()
    val total = passed + failed
    println("EDITUX03 JVM: $passed/$total passed")
    if (failed > 0) System.exit(1)
}

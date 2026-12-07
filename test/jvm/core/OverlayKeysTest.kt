package com.lulabs.consolu.ui.kit

import com.lulabs.consolu.ui.kit.OverlayKeys.CLAIM
import com.lulabs.consolu.ui.kit.OverlayKeys.CLOSE
import com.lulabs.consolu.ui.kit.OverlayKeys.ESC_BACK
import com.lulabs.consolu.ui.kit.OverlayKeys.ESC_CLOSE
import com.lulabs.consolu.ui.kit.OverlayKeys.ESC_HIDE_IME
import com.lulabs.consolu.ui.kit.OverlayKeys.ESC_PASS
import com.lulabs.consolu.ui.kit.OverlayKeys.ESC_SWALLOW
import com.lulabs.consolu.ui.kit.OverlayKeys.IME_SETTLE_MS
import com.lulabs.consolu.ui.kit.OverlayKeys.PASS
import com.lulabs.consolu.ui.kit.OverlayKeys.SWALLOW
import com.lulabs.consolu.ui.kit.OverlayKeys.UNHANDLED
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * fix4-rf (R1 item 3): Stage's key guard while a sheet / dialog is open ([OverlayKeys.route]). Times are uptime ms:
 * the overlay opened at [OPEN]; a key pressed after it has downTime [AFTER], one held from before has [BEFORE].
 * fix5 (NIT-Esc): Esc closes the top overlay itself ([CLOSE]) instead of relying on the system's Esc → Back fallback.
 */
class OverlayKeysTest {
    private companion object {
        const val OPEN = 1_000L
        const val BEFORE = 900L
        const val AFTER = 1_200L
    }

    private fun r(open: Boolean = true, inTop: Boolean = false, system: Boolean = false, esc: Boolean = false,
                  down: Boolean = true, repeat: Int = 0, downTime: Long = AFTER, claimed: Boolean = false) =
        OverlayKeys.route(open, inTop, system, esc, down, repeat, downTime, OPEN, claimed)

    @Test fun noOverlayEverythingPasses() {
        assertEquals(PASS, r(open = false))
        assertEquals(PASS, r(open = false, down = false))
        assertEquals(PASS, r(open = false, system = true))
        assertEquals(PASS, r(open = false, esc = true))
        assertEquals(PASS, r(open = false, downTime = BEFORE))
    }

    @Test fun focusInsideTheOverlayIsNormalDispatch() {
        assertEquals(PASS, r(inTop = true)) // Enter / Space / Tab / arrows act on the sheet's controls
        assertEquals(PASS, r(inTop = true, down = false))
        assertEquals(PASS, r(inTop = true, repeat = 3))
        assertEquals(CLOSE, r(inTop = true, esc = true)) // NIT-Esc: Esc closes the sheet even from a field in it
        assertEquals(PASS, r(inTop = true, system = true))
    }

    @Test fun focusBehindTheSheetFirstKeyOnlyLandsFocus() {
        // The bug: a sheet with no text field left focus on the shell, and keys went on reaching it.
        assertEquals(CLAIM, r()) // letter, Enter, Space, Tab, arrow: focus moves into the sheet, key swallowed
        assertEquals(SWALLOW, r(repeat = 1)) // a repeat whose press we never saw
        assertEquals(SWALLOW, r(down = false)) // a release whose press went elsewhere
    }

    @Test fun escClosesTheTopOverlayWhereverFocusIs() {
        // NIT-Esc (fix5): injected keys never got the system's Esc → Back fallback, so the sheet stayed open.
        assertEquals(CLOSE, r(esc = true)) // focus still behind the sheet (the shell)
        assertEquals(CLOSE, r(esc = true, inTop = true)) // a button in the sheet
        // Its release / repeats (Stage claimed the key on CLOSE) are swallowed: never Back, never the shell.
        assertEquals(SWALLOW, r(esc = true, claimed = true, down = false))
        assertEquals(SWALLOW, r(esc = true, claimed = true, repeat = 1))
        assertEquals(SWALLOW, r(esc = true, inTop = true, claimed = true, repeat = 5))
    }

    @Test fun escClosesOnceNeverTwice() {
        // The sheet is closing (or gone) when the release comes: still swallowed, so the overlay below (or the screen)
        // never sees the same Esc.
        assertEquals(SWALLOW, r(open = false, esc = true, claimed = true, down = false))
        assertEquals(SWALLOW, r(open = true, esc = true, claimed = true, down = false)) // a dialog under it stays open
        // A held Esc's auto-repeat never closes the next overlay down.
        for (n in 1..20) assertEquals(SWALLOW, r(esc = true, claimed = true, repeat = n))
        // Unclaimed leftovers (a release / repeat whose press we never saw) are swallowed, not closes.
        assertEquals(SWALLOW, r(esc = true, down = false))
        assertEquals(SWALLOW, r(esc = true, repeat = 2))
        assertEquals(SWALLOW, r(esc = true, inTop = true, down = false))
        // A fresh press after that is a new Esc: it closes the next one.
        assertEquals(CLOSE, r(esc = true, claimed = true))
    }

    @Test fun escWithNoOverlayStaysTheTerminals() {
        // vim / less / the shell need Esc: with nothing open it is never taken.
        assertEquals(PASS, r(open = false, esc = true))
        assertEquals(PASS, r(open = false, esc = true, down = false))
        assertEquals(PASS, r(open = false, esc = true, repeat = 3))
        assertEquals(PASS, r(open = false, esc = true, downTime = BEFORE))
    }

    @Test fun escPressedBeforeTheSheetOpenedNeverClosesIt() {
        assertEquals(CLAIM, r(esc = true, downTime = BEFORE)) // in flight: only lands focus
        assertEquals(SWALLOW, r(esc = true, inTop = true, downTime = BEFORE))
        assertEquals(SWALLOW, r(esc = true, inTop = true, downTime = BEFORE, repeat = 3))
        assertEquals(SWALLOW, r(esc = true, inTop = true, downTime = BEFORE, down = false))
        assertEquals(CLOSE, r(esc = true, inTop = true, downTime = OPEN)) // pressed the moment it opened: after
    }

    @Test fun onlyEscCloses() {
        for (inTop in listOf(false, true)) for (sys in listOf(false, true)) for (down in listOf(false, true))
            for (rep in 0..2) for (dt in listOf(BEFORE, AFTER)) for (cl in listOf(false, true)) {
                assertTrue(r(inTop = inTop, system = sys, down = down, repeat = rep, downTime = dt, claimed = cl) != CLOSE)
                assertTrue(r(open = false, inTop = inTop, system = sys, esc = true, down = down, repeat = rep,
                    downTime = dt, claimed = cl) != CLOSE)
            }
    }

    @Test fun systemKeysNeverReachTheScreenBehind() {
        assertEquals(UNHANDLED, r(system = true)) // volume / media / Back: the system's, not the terminal's
        assertEquals(UNHANDLED, r(system = true, down = false))
        assertEquals(UNHANDLED, r(system = true, downTime = BEFORE)) // a held volume key keeps working
    }

    @Test fun aKeyPressedBeforeTheSheetOpenedNeverActsInIt() {
        // Held Enter from the shell while a host-key prompt pops up and focus moves to its first control.
        assertEquals(SWALLOW, r(inTop = true, downTime = BEFORE, repeat = 4))
        assertEquals(SWALLOW, r(inTop = true, downTime = BEFORE, down = false))
        // Its press still in flight when the sheet opened: lands focus, swallowed.
        assertEquals(CLAIM, r(downTime = BEFORE))
        assertEquals(SWALLOW, r(inTop = true, downTime = BEFORE)) // focus already in: just swallowed
        assertEquals(SWALLOW, r(esc = true, downTime = BEFORE, down = false))
    }

    @Test fun theRestOfAClaimedKeyIsSwallowedEvenAfterFocusMovedIn() {
        assertEquals(SWALLOW, r(inTop = true, claimed = true, repeat = 1)) // no auto-repeat Enter on the first row
        assertEquals(SWALLOW, r(inTop = true, claimed = true, down = false)) // no click from the release
        assertEquals(SWALLOW, r(open = false, claimed = true, down = false)) // sheet already closed: still swallowed
        // A fresh press of that key is a new key (Stage clears the claim first): normal routing.
        assertEquals(PASS, r(inTop = true, claimed = true))
    }

    @Test fun constantsAreDistinct() {
        assertEquals(5, setOf(PASS, UNHANDLED, CLAIM, SWALLOW, CLOSE).size)
    }

    // ------------------------------------------------------------- fix6: Esc as Back on a screen with nothing open

    private fun esc(enabled: Boolean = true, overlay: Boolean = false, system: Boolean = false, bare: Boolean = true,
                    down: Boolean = true, repeat: Int = 0, downTime: Long = AFTER, focusAt: Long = OPEN) =
        OverlayKeys.screenEscape(enabled, overlay, system, bare, down, repeat, downTime, focusAt)

    /** The host editor / Sessions or Vault tab / Settings: a bare Esc pressed on the screen acts as Back. */
    @Test fun bareEscOnAScreenActsAsBack() {
        assertTrue(esc())
        assertTrue(esc(downTime = OPEN)) // pressed the same ms the window got focus
    }

    /** The workspace opts out (Esc is the shell's / vim's there). */
    @Test fun workspaceNeverTurnsEscIntoBack() {
        assertFalse(esc(enabled = false))
    }

    /** Close once: an open (or still closing) sheet / dialog owns Esc; the screen behind never also goes back. */
    @Test fun neverWithAnOverlayPresent() {
        assertFalse(esc(overlay = true))
        // ... and route() closes that overlay instead (the first press), swallowing the rest of the key.
        assertEquals(CLOSE, r(esc = true, inTop = true))
        assertEquals(SWALLOW, r(esc = true, down = false, claimed = true))
    }

    /** A held Esc never chain-closes screens: only its first press, never a repeat or the release. */
    @Test fun firstPressOnly() {
        assertFalse(esc(repeat = 1))
        assertFalse(esc(repeat = 30))
        assertFalse(esc(down = false))
        // After the first press acted, Stage claims the key: route() swallows its repeats and release.
        assertEquals(SWALLOW, r(open = false, esc = true, repeat = 1, claimed = true))
        assertEquals(SWALLOW, r(open = false, esc = true, down = false, claimed = true))
    }

    /** A key pressed before this screen got focus (held across the previous screen closing) never acts here. */
    @Test fun keyPressedBeforeTheScreenAppearedNeverActs() {
        assertFalse(esc(downTime = BEFORE))
        assertFalse(esc(downTime = OPEN - 1))
    }

    /** Only a bare Esc that isn't a system key: Ctrl / Alt / Meta / Shift+Esc and other keys keep their path. */
    @Test fun onlyABareEsc() {
        assertFalse(esc(bare = false))
        assertFalse(esc(system = true))
    }

    /** Exhaustive: exactly one combination of the boolean inputs acts (repeat / time fixed to the acting values). */
    @Test fun screenEscapeTruthTable() {
        var acts = 0
        for (bits in 0 until 32) {
            val en = bits and 1 != 0; val ov = bits and 2 != 0; val sys = bits and 4 != 0; val bare = bits and 8 != 0
            val down = bits and 16 != 0
            val got = OverlayKeys.screenEscape(en, ov, sys, bare, down, 0, AFTER, OPEN)
            assertEquals("bits=$bits", en && !ov && !sys && bare && down, got)
            if (got) acts++
        }
        assertEquals(1, acts)
    }

    // ------------------------------------------------------------------ fix7-flow: one Esc = exactly one Back press

    /** Never hid the keyboard (Stage's initial value). */
    private val neverHid = Long.MIN_VALUE / 4

    private fun e(optIn: Boolean = true, open: Boolean = false, present: Boolean = open, ime: Boolean = false,
                  hidAt: Long = neverHid, bare: Boolean = true, down: Boolean = true, repeat: Int = 0, downTime: Long = AFTER,
                  focusAt: Long = OPEN, openedAt: Long = OPEN, claimed: Boolean = false) =
        OverlayKeys.escape(optIn, open, present, ime, hidAt, bare, down, repeat, downTime, focusAt, openedAt, claimed)

    /**
     * RC5-01 (host editor, a field focused, no soft keyboard, 3/3 needed two Esc): the first Esc is the screen's Back.
     * Focus is not an input of the decision, and exactly one of Stage's passes asks: the pre-IME pass with focus in
     * the stage, the activity's dispatch without — so a focused field and no focus get the same single answer.
     */
    @Test fun focusedFieldWithoutKeyboardFirstEscIsBackRC501() {
        assertEquals(ESC_BACK, e())
        for (focused in listOf(true, false)) {
            val asks = listOf(true, false).count { pre -> OverlayKeys.escapeDecidedIn(preImePass = pre, focusInStage = focused) }
            assertEquals("focused=$focused: exactly one pass decides", 1, asks)
        }
        assertTrue(OverlayKeys.escapeDecidedIn(preImePass = true, focusInStage = true))
        assertFalse(OverlayKeys.escapeDecidedIn(preImePass = false, focusInStage = true))  // no second decision after pre-IME
        assertTrue(OverlayKeys.escapeDecidedIn(preImePass = false, focusInStage = false))  // touch mode: the activity's pass
        // The release of the Esc that acted is swallowed (Stage claimed it), never a second Back.
        assertEquals(ESC_SWALLOW, e(down = false, claimed = true))
    }

    /**
     * fix6 open item (Hosts root, search field focused, soft keyboard up: Esc left the app at once). Back's order: the
     * first Esc hides the keyboard (focus stays), the next one is the screen's Back (Hosts → leave the app). Vault,
     * Sessions and Settings are the same screens-with-Stage path (opted in), so the same two steps.
     */
    @Test fun keyboardUpFirstEscHidesItThenBack() {
        assertEquals(ESC_HIDE_IME, e(ime = true))
        // Next press: the keyboard is down → Back.
        assertEquals(ESC_BACK, e(ime = false, downTime = AFTER + 600))
        // Right after Stage asked it to hide, the keyboard still reports itself visible during its exit animation: an Esc
        // within IME_SETTLE_MS counts it as hidden (the next Back), never a second no-op hide.
        val hid = AFTER
        assertEquals(ESC_BACK, e(ime = true, hidAt = hid, downTime = hid + 120))
        assertEquals(ESC_BACK, e(ime = true, hidAt = hid, downTime = hid + IME_SETTLE_MS - 1))
        assertEquals(ESC_HIDE_IME, e(ime = true, hidAt = hid, downTime = hid + IME_SETTLE_MS))
        // A keyboard that came back later (the user tapped the field again) is hidden first again.
        assertEquals(ESC_HIDE_IME, e(ime = true, hidAt = hid, downTime = hid + 5_000))
    }

    /**
     * An open sheet or dialog: Esc = Back there too. Keyboard up → hide it, the sheet stays (RC5 16:20: Back 1 hid the
     * keyboard, Back 2 closed the sheet); else → close (fix5). Modifiers don't matter on an overlay (fix5).
     */
    @Test fun overlayKeyboardFirstThenClose() {
        assertEquals(ESC_HIDE_IME, e(open = true, ime = true))
        assertEquals(ESC_CLOSE, e(open = true, ime = false))
        assertEquals(ESC_CLOSE, e(open = true, bare = false))
        assertEquals(ESC_HIDE_IME, e(open = true, ime = true, bare = false))
        // The workspace's sheets too (its opt-out is only for Esc with nothing open: the shell's).
        assertEquals(ESC_CLOSE, e(optIn = false, open = true))
        assertEquals(ESC_HIDE_IME, e(optIn = false, open = true, ime = true))
        // Settling after a hide: the next quick Esc closes the sheet.
        assertEquals(ESC_CLOSE, e(open = true, ime = true, hidAt = AFTER, downTime = AFTER + 100))
        // The full RC5 16:20 Back sequence, as Esc: keyboard, sheet, screen.
        assertEquals(listOf(ESC_HIDE_IME, ESC_CLOSE, ESC_BACK),
            listOf(e(open = true, ime = true), e(open = true, ime = false, downTime = AFTER + 600), e(downTime = AFTER + 1_200)))
    }

    /** A held Esc acts once: repeats and the release of a claimed press are swallowed, overlay or not, keyboard or not. */
    @Test fun escRepeatAndReleaseNeverActAgain() {
        for (open in listOf(false, true)) for (ime in listOf(false, true)) for (optIn in listOf(false, true)) {
            val tag = "open=$open ime=$ime optIn=$optIn"
            assertEquals(tag, ESC_SWALLOW, e(optIn = optIn, open = open, ime = ime, repeat = 1, claimed = true))
            assertEquals(tag, ESC_SWALLOW, e(optIn = optIn, open = open, ime = ime, repeat = 25, claimed = true))
            assertEquals(tag, ESC_SWALLOW, e(optIn = optIn, open = open, ime = ime, down = false, claimed = true))
        }
        // Unclaimed: a repeat / release on an open overlay is swallowed (fix5); with nothing open it isn't Back.
        assertEquals(ESC_SWALLOW, e(open = true, repeat = 1))
        assertEquals(ESC_SWALLOW, e(open = true, down = false))
        assertEquals(ESC_PASS, e(repeat = 1))
        assertEquals(ESC_PASS, e(down = false))
        assertEquals(ESC_PASS, e(ime = true, repeat = 3))
    }

    /** Keys from before: pressed before the overlay opened → the route() guard (claim / swallow); before window focus → not Back. */
    @Test fun escPressedBeforeNeverActs() {
        assertEquals(ESC_PASS, e(open = true, downTime = BEFORE))
        assertEquals(ESC_PASS, e(open = true, ime = true, downTime = BEFORE))
        assertEquals(CLAIM, r(esc = true, downTime = BEFORE))      // ... and route() then claims it (focus moves in)
        assertEquals(ESC_PASS, e(downTime = BEFORE))
        assertEquals(ESC_PASS, e(ime = true, downTime = OPEN - 1))
        assertEquals(ESC_BACK, e(downTime = OPEN))
    }

    /** The workspace opts out with nothing open: Esc is the shell's (vim), keyboard up or not. Closing overlays: already acted. */
    @Test fun workspaceAndClosingOverlayPass() {
        assertEquals(ESC_PASS, e(optIn = false))
        assertEquals(ESC_PASS, e(optIn = false, ime = true))
        assertEquals(ESC_PASS, e(present = true))                  // a sheet's exit animation: its Esc already acted
        assertEquals(ESC_PASS, e(present = true, ime = true))
        assertEquals(ESC_PASS, e(bare = false))                    // Ctrl / Alt / Meta / Shift+Esc on a screen
        assertEquals(ESC_PASS, e(bare = false, ime = true))
    }

    /**
     * With the keyboard hidden and no overlay, escape() is exactly fix6's screenEscape (its tests above still hold):
     * ESC_BACK iff screenEscape, otherwise ESC_PASS. Exhaustive over the booleans, with repeat / time edge values.
     */
    @Test fun escapeMatchesScreenEscapeWithoutKeyboard() {
        var backs = 0; var n = 0
        for (bits in 0 until 16) for (repeat in listOf(0, 1)) for (t in listOf(BEFORE, OPEN, AFTER)) {
            val optIn = bits and 1 != 0; val present = bits and 2 != 0; val bare = bits and 4 != 0; val down = bits and 8 != 0
            val old = OverlayKeys.screenEscape(optIn, present, false, bare, down, repeat, t, OPEN)
            val got = e(optIn = optIn, open = false, present = present, bare = bare, down = down, repeat = repeat, downTime = t)
            assertEquals("bits=$bits repeat=$repeat t=$t", if (old) ESC_BACK else ESC_PASS, got)
            if (got == ESC_BACK) backs++
            n++
        }
        assertEquals(16 * 2 * 3, n)
        assertEquals(2, backs) // opted in, no overlay, bare, down, repeat 0, t ∈ {OPEN, AFTER}
    }

    /** Exhaustive: the keyboard only ever turns a would-be action into HIDE_IME; it never makes a pass act or a swallow act. */
    @Test fun keyboardOnlyEverAddsAHideStep() {
        for (bits in 0 until 64) for (repeat in listOf(0, 1)) for (t in listOf(BEFORE, AFTER)) {
            val optIn = bits and 1 != 0; val open = bits and 2 != 0; val present = open || bits and 4 != 0
            val bare = bits and 8 != 0; val down = bits and 16 != 0; val claimed = bits and 32 != 0
            val off = e(optIn = optIn, open = open, present = present, ime = false, bare = bare, down = down, repeat = repeat,
                downTime = t, claimed = claimed)
            val on = e(optIn = optIn, open = open, present = present, ime = true, bare = bare, down = down, repeat = repeat,
                downTime = t, claimed = claimed)
            val tag = "bits=$bits repeat=$repeat t=$t off=$off on=$on"
            if (off == ESC_BACK || off == ESC_CLOSE) assertEquals(tag, ESC_HIDE_IME, on) else assertEquals(tag, off, on)
            assertTrue(tag, off != ESC_HIDE_IME)
        }
    }

    /** term-polish UI-1 (C03): a bare first Esc in a field with a selection only collapses it; anything else is untouched. */
    @Test fun escapeCollapsesOnlyABareFirstPressOnASelection() {
        assertTrue(OverlayKeys.escapeCollapses(down = true, repeat = 0, bare = true, selStart = 2, selEnd = 5))
        assertTrue(OverlayKeys.escapeCollapses(down = true, repeat = 0, bare = true, selStart = 5, selEnd = 2)) // backwards drag
        assertFalse(OverlayKeys.escapeCollapses(down = true, repeat = 0, bare = true, selStart = 3, selEnd = 3)) // caret only
        assertFalse(OverlayKeys.escapeCollapses(down = true, repeat = 1, bare = true, selStart = 2, selEnd = 5)) // repeat
        assertFalse(OverlayKeys.escapeCollapses(down = true, repeat = 0, bare = false, selStart = 2, selEnd = 5)) // Ctrl+Esc
        assertFalse(OverlayKeys.escapeCollapses(down = false, repeat = 0, bare = true, selStart = 2, selEnd = 5)) // ACTION_UP
        assertFalse(OverlayKeys.escapeCollapses(down = true, repeat = 0, bare = true, selStart = -1, selEnd = -1)) // no text
    }

    /** UI-1's release: Stage claims the collapsing press, so its release and repeats are swallowed and never act. */
    @Test fun collapsedPressReleaseIsSwallowed() {
        for (optIn in listOf(true, false)) for (open in listOf(true, false)) {
            assertEquals(ESC_SWALLOW, e(optIn = optIn, open = open, present = open, down = false, claimed = true))
            assertEquals(ESC_SWALLOW, e(optIn = optIn, open = open, present = open, repeat = 2, claimed = true))
        }
    }
}

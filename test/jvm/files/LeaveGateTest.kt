package com.lulabs.consolu.ui.files.model

import com.lulabs.consolu.ui.files.model.LeaveGate.Action
import com.lulabs.consolu.ui.files.model.LeaveGate.Dialog
import com.lulabs.consolu.ui.files.model.LeaveGate.Tick
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * fix12-ui RC10-E03: Edit host's Close / Back may never do nothing on a dirty form. Every input combination of
 * [LeaveGate.onLeave] / [LeaveGate.onTick], plus adversarial 4-tap runs (dialogs that are never drawn, keyboard-wait
 * ticks that are lost, any spacing between taps).
 */
class LeaveGateTest {
    private val bools = listOf(false, true)
    private val ages: List<Long?> = listOf(null, 0L, 1L, 31L, 32L, 200L, 449L, 450L, 451L, 549L, 550L, 551L, 5_000L, 600_000L, -5L)

    @Test fun everyCombinationHasAnAnswer() {
        var n = 0
        for (saving in bools) for (dirty in bools) for (ime in bools) for (d in Dialog.values()) for (age in ages) for (re in bools) {
            val a = LeaveGate.onLeave(saving, dirty, ime, d, age, re)
            n++
            val what = "saving=$saving dirty=$dirty ime=$ime dialog=$d age=$age reasserted=$re -> $a"
            when {
                saving -> assertEquals(what, Action.SNACK_SAVING, a)
                !dirty -> assertEquals(what, Action.FINISH, a)
                else -> {
                    assertTrue(what, a == Action.SHOW_DIALOG || a == Action.REASSERT_DIALOG || a == Action.WAIT_IME)
                    // Re-assert only a dialog that is really up, and only once.
                    if (a == Action.REASSERT_DIALOG) { assertEquals(what, Dialog.VISIBLE, d); assertFalse(what, re) }
                    // Wait only with the keyboard up, nothing pending and no dialog at all.
                    if (a == Action.WAIT_IME) { assertTrue(what, ime); assertEquals(what, null, age); assertEquals(what, Dialog.NONE, d) }
                    // A stale dialog is never trusted; a pending wait is never waited for twice.
                    if (d == Dialog.STALE) assertEquals(what, Action.SHOW_DIALOG, a)
                    if (age != null && d != Dialog.VISIBLE) assertEquals(what, Action.SHOW_DIALOG, a)
                    if (d == Dialog.VISIBLE && re) assertEquals(what, Action.SHOW_DIALOG, a)
                    if (d == Dialog.NONE && age == null && !ime) assertEquals(what, Action.SHOW_DIALOG, a)
                }
            }
        }
        assertEquals(2 * 2 * 2 * 3 * ages.size * 2, n)
    }

    @Test fun rc10E03Sequence() {
        // The emulator run: Back with the keyboard up → wait; the dialog it showed was never drawn (gate: STALE once
        // its enter time is over, or VISIBLE if it claims to be) → the next Close must show a fresh one.
        assertEquals(Action.WAIT_IME, LeaveGate.onLeave(false, true, true, Dialog.NONE, null, false))
        assertEquals(Action.SHOW_DIALOG, LeaveGate.onLeave(false, true, false, Dialog.STALE, null, false))
        assertEquals(Action.REASSERT_DIALOG, LeaveGate.onLeave(false, true, false, Dialog.VISIBLE, null, false))
        assertEquals(Action.SHOW_DIALOG, LeaveGate.onLeave(false, true, false, Dialog.VISIBLE, null, true))
        // Old code: `discardPending != null → return` forever. Now any pending wait → show now.
        assertEquals(Action.SHOW_DIALOG, LeaveGate.onLeave(false, true, true, Dialog.NONE, 10_000L, false))
        assertEquals(Action.SHOW_DIALOG, LeaveGate.onLeave(false, true, true, Dialog.NONE, 5L, false))
        // Failed Save ×4 with the secret field focused: each Close shows / re-asserts / replaces, never nothing twice.
        var re = false
        var d = Dialog.NONE
        val got = ArrayList<Action>()
        repeat(4) {
            val a = LeaveGate.onLeave(false, true, false, d, null, re)
            got += a
            when (a) { Action.SHOW_DIALOG -> { d = Dialog.VISIBLE; re = false }; Action.REASSERT_DIALOG -> re = true; else -> {} }
        }
        assertEquals(listOf(Action.SHOW_DIALOG, Action.REASSERT_DIALOG, Action.SHOW_DIALOG, Action.REASSERT_DIALOG), got)
        // Saving: a snack each time; clean form: leave.
        assertEquals(Action.SNACK_SAVING, LeaveGate.onLeave(true, true, true, Dialog.STALE, 3L, true))
        assertEquals(Action.FINISH, LeaveGate.onLeave(false, false, true, Dialog.STALE, 3L, true))
    }

    @Test fun tickEndsWithinTheBudget() {
        for (saving in bools) for (dirty in bools) for (ime in bools) for (d in Dialog.values()) for (fin in bools)
            for (age in listOf(-1L, 0L, 31L, 32L, 448L, 449L, 450L, 451L, 482L, 549L, 550L, 10_000L)) {
                val t = LeaveGate.onTick(saving, dirty, ime, age, d, fin)
                val what = "saving=$saving dirty=$dirty ime=$ime age=$age dialog=$d finishing=$fin -> $t"
                when {
                    fin || saving || d == Dialog.VISIBLE -> assertEquals(what, Tick.DROP, t)
                    !dirty -> assertEquals(what, Tick.FINISH, t)
                    ime && age >= 0 && age < LeaveGate.IME_WAIT_MS -> assertEquals(what, Tick.KEEP_WAITING, t)
                    else -> assertEquals(what, Tick.SHOW_DIALOG, t)
                }
                if (t == Tick.KEEP_WAITING) assertTrue(what, age + LeaveGate.TICK_MS < LeaveGate.IME_WAIT_MS + LeaveGate.MARGIN_MS)
            }
        // A keyboard that never goes: ticks every 32 ms, the dialog shows by IME_WAIT_MS + one tick (< + MARGIN_MS).
        var age = 0L
        var shownAt = -1L
        while (age <= 2_000) {
            age += LeaveGate.TICK_MS
            if (LeaveGate.onTick(false, true, true, age, Dialog.NONE, false) == Tick.SHOW_DIALOG) { shownAt = age; break }
        }
        assertTrue("shown at $shownAt", shownAt in LeaveGate.IME_WAIT_MS..(LeaveGate.IME_WAIT_MS + LeaveGate.MARGIN_MS))
        // A dialog shown meanwhile (second tap) ends the wait; a stale one is replaced.
        assertEquals(Tick.DROP, LeaveGate.onTick(false, true, true, 100, Dialog.VISIBLE, false))
        assertEquals(Tick.SHOW_DIALOG, LeaveGate.onTick(false, true, false, 100, Dialog.STALE, false))
    }

    /**
     * Adversarial runs of 4 leave() calls on a dirty form. The environment may: never draw a shown dialog (the gate
     * still sees it VISIBLE until asked again) or leave it STALE; lose the keyboard-wait tick; space taps 5 ms – 3 s
     * apart; keep the keyboard up or not. Timeline entries: each tap's action, plus a wait tick that showed the
     * dialog. Never two non-visible entries in a row, never four no-ops, and a WAIT_IME is never followed by a wait.
     */
    @Test fun fourTapsNeverFourNoOps() {
        val gaps = listOf(5L, 300L, 600L, 3_000L) // two under the wait budget, two over
        var runs = 0
        fun walk(depth: Int, ime: Boolean, d: Dialog, pendingAge: Long?, re: Boolean, line: List<String>) {
            if (depth == 4) {
                runs++
                val noOp = line.map { it == "REASSERT_DIALOG" || it == "WAIT_IME" }
                for (i in 1 until noOp.size) assertFalse("two no-ops in a row: $line", noOp[i] && noOp[i - 1])
                assertTrue("four no-ops: $line", noOp.count { it } < 4)
                return
            }
            val a = LeaveGate.onLeave(false, true, ime, d, pendingAge, re)
            val l = line + a.name
            for (gap in gaps) for (imeNext in bools) when (a) {
                Action.SHOW_DIALOG -> for (after in listOf(Dialog.VISIBLE, Dialog.STALE)) walk(depth + 1, imeNext, after, null, false, l)
                Action.REASSERT_DIALOG -> walk(depth + 1, imeNext, d, pendingAge, true, l)
                Action.WAIT_IME -> {
                    // Tick lost: still pending, now [gap] old.
                    walk(depth + 1, imeNext, Dialog.NONE, gap, false, l)
                    // Tick ran: it showed the dialog by the budget (if the gap is long enough), else it is still waiting.
                    if (gap >= LeaveGate.IME_WAIT_MS + LeaveGate.TICK_MS)
                        for (after in listOf(Dialog.VISIBLE, Dialog.STALE)) walk(depth + 1, imeNext, after, null, false, l + "TICK_SHOW")
                    else walk(depth + 1, imeNext, Dialog.NONE, gap, false, l)
                }
                else -> fail("dirty form, not saving: $a")
            }
        }
        for (ime in bools) for (d in Dialog.values()) for (re in bools) for (p in listOf(null, 10L, 900L)) walk(0, ime, d, p, re, emptyList())
        assertTrue("runs=$runs", runs > 100_000)
    }

    @Test fun visibleNow() {
        assertTrue(LeaveGate.visibleNow(Action.SHOW_DIALOG)); assertTrue(LeaveGate.visibleNow(Action.FINISH))
        assertTrue(LeaveGate.visibleNow(Action.SNACK_SAVING))
        assertFalse(LeaveGate.visibleNow(Action.WAIT_IME)); assertFalse(LeaveGate.visibleNow(Action.REASSERT_DIALOG))
        assertTrue(LeaveGate.IME_WAIT_MS + LeaveGate.TICK_MS < LeaveGate.IME_WAIT_MS + LeaveGate.MARGIN_MS)
    }

    private fun fail(msg: String): Nothing = throw AssertionError(msg)
}

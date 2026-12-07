package com.lulabs.consolu.ui.files.model

/**
 * fix12-ui RC10-E03 (MUST): the host editor's Close / Back decision (ui/hosts/HostEditActivity.leave()), kept pure so
 * it is JVM-tested. It lives under ui/files/model only because tools/files_test.sh compiles this package; nothing in
 * Files uses it.
 *
 * The rule: every Close tap and every Back on a dirty form ends in a VISIBLE 「Discard changes?」 dialog or finish(),
 * never in nothing. RC10-E03: after a plain edit + Back (keyboard hidden) the dialog was "showing" but never drawn,
 * the next tap fell on its transparent scrim, the dismissed overlay then stayed on the stage eating taps, and
 * leave() trusted that state (`isShowing → reassert(); return`, `pending != null → return`) — Close ×3 and Back did
 * nothing. Now:
 *  - saving → the 「Saving…」 snack; not dirty → finish().
 *  - a dialog that is really up (attached, the stage's top overlay, opaque or still inside its enter time) is
 *    re-asserted ONCE; asked again, it is replaced by a fresh one (the user evidently can't see it).
 *  - a stale dialog (dismissed but still on the stage, detached, not on top, transparent after its enter time) is
 *    removed and a fresh one shown at once.
 *  - a keyboard wait already pending is never waited for twice: the second tap shows the dialog now (it also covers
 *    a wait whose tick was lost).
 *  - keyboard up, nothing pending → hide it and wait ([onTick]) at most [IME_WAIT_MS] + one [TICK_MS].
 * So no two taps in a row can both be without a visible result, and every wait ends visibly within
 * [IME_WAIT_MS] + [MARGIN_MS].
 */
object LeaveGate {
    /** Longest wait for the soft keyboard to go before the dialog shows anyway (fix10b RC9-E14's value). */
    const val IME_WAIT_MS = 450L
    /** Period of the keyboard-wait tick. */
    const val TICK_MS = 32L
    /** Slack on top of [IME_WAIT_MS] within which the dialog must be on screen. */
    const val MARGIN_MS = 100L
    /** A dialog younger than this may still be entering (kit CDialog: Motion.STD 200 ms + its 250 ms safety net). */
    const val ENTER_MS = 450L

    /** The discard dialog as the screen sees it. */
    enum class Dialog {
        /** No discard dialog. */
        NONE,
        /** Showing, attached, the stage's top overlay, and opaque (or younger than [ENTER_MS]). */
        VISIBLE,
        /** Anything else that still exists: dismissed but never removed, detached, under another overlay, transparent. */
        STALE,
    }

    enum class Action {
        /** 「Saving…」 snack; the save finishes the screen itself. */
        SNACK_SAVING,
        /** Nothing to lose: leave now. */
        FINISH,
        /** Drop any stale dialog and any pending wait; show a fresh, instantly opaque dialog now. */
        SHOW_DIALOG,
        /** The dialog is up: show it in full again, on top (once per dialog). */
        REASSERT_DIALOG,
        /** Hide the keyboard; [onTick] shows the dialog within [IME_WAIT_MS] + [TICK_MS]. */
        WAIT_IME,
    }

    /**
     * One Close tap or Back. [pendingAgeMs] = age of the pending keyboard wait (null = none); [reasserted] = this
     * dialog was already re-asserted once (a second ask means it didn't reach the user).
     */
    fun onLeave(saving: Boolean, dirty: Boolean, imeUp: Boolean, dialog: Dialog, pendingAgeMs: Long?,
                reasserted: Boolean): Action = when {
        saving -> Action.SNACK_SAVING
        !dirty -> Action.FINISH
        dialog == Dialog.VISIBLE && !reasserted -> Action.REASSERT_DIALOG
        dialog != Dialog.NONE -> Action.SHOW_DIALOG
        pendingAgeMs != null -> Action.SHOW_DIALOG
        imeUp -> Action.WAIT_IME
        else -> Action.SHOW_DIALOG
    }

    enum class Tick {
        /** Keyboard still going: tick again in [TICK_MS]. */
        KEEP_WAITING,
        /** Show the dialog now. */
        SHOW_DIALOG,
        /** The form is no longer dirty: leave (the user asked to). */
        FINISH,
        /** Nothing to do: the screen is finishing, a Save started (its 「Saving…」 button / errors answer), or the dialog is already up. */
        DROP,
    }

    /** One tick of the keyboard wait [ageMs] after it started. */
    fun onTick(saving: Boolean, dirty: Boolean, imeStill: Boolean, ageMs: Long, dialog: Dialog, finishing: Boolean): Tick = when {
        finishing -> Tick.DROP
        saving -> Tick.DROP
        dialog == Dialog.VISIBLE -> Tick.DROP
        !dirty -> Tick.FINISH
        imeStill && ageMs in 0 until IME_WAIT_MS -> Tick.KEEP_WAITING
        else -> Tick.SHOW_DIALOG
    }

    /** True for the actions that put something on screen at once (or leave it). */
    fun visibleNow(a: Action): Boolean = a == Action.SNACK_SAVING || a == Action.FINISH || a == Action.SHOW_DIALOG
}

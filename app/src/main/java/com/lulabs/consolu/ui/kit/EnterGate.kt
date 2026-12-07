package com.lulabs.consolu.ui.kit

/*
 * fix18 (RC17-E03): one Enter press = exactly one action, whatever path it takes into a field's editor-action listener.
 *
 * One press can reach `TextView.OnEditorActionListener` twice: the keyboard's own action (IME_ACTION_SEARCH / GO / DONE,
 * no KeyEvent) AND the Enter key event itself when the keyboard didn't consume a hardware Enter, or the same key event
 * twice. Seen on the emulator with Gboard up: a hardware Enter in the editor's replace field replaced BOTH matches
 * (2/2 tries, two separate replace transactions) and stepped the find field twice; Gboard's own Search key did one.
 * In a form field the same double could submit or connect twice.
 *
 * Rules, per field (one gate per listener); pure Kotlin, no android.* (test/jvm/editux03/Fix18Test.kt):
 *  - an Enter key UP is swallowed (never acts): the press already acted on its DOWN, and returning false for the UP
 *    lets TextView move focus down (focusSearch) after a consumed DOWN;
 *  - a first arrival (a keyboard action, or a key DOWN with repeatCount 0) acts unless an accepted arrival came less
 *    than [windowMs] (250 ms) before it: that is the second copy of the same press, swallowed (still consumed);
 *  - a held key's auto-repeat (repeatCount > 0) steps only where [repeats] is on (the find field) and only if no accepted
 *    arrival came in the last [repeatMinMs] (30 ms; system repeat is ~50 ms apart), so a keyboard copy of one repeat
 *    can't double it. Where [repeats] is off (replace = a data change, forms = submit / connect) a held key acts once,
 *    and its swallowed repeats keep the 250 ms window open (a keyboard copy of a repeat can't act either);
 *  - anything else (another action id, no key event) passes through untouched (the listener returns false).
 * Two deliberate presses >= 250 ms apart both act; a faster double press counts once (the trade-off, stated in fix18.md).
 */
internal class EnterGate(
    private val repeats: Boolean = false,
    private val windowMs: Long = WINDOW_MS,
    private val repeatMinMs: Long = REPEAT_MIN_MS,
) {
    enum class Verdict {
        /** Run the action and consume the event. */
        ACT,
        /** Consume the event without acting (a duplicate, a key UP, an unwanted auto-repeat). */
        SWALLOW,
        /** Not ours: the listener returns false (TextView's default handling). */
        PASS,
    }

    private var lastAt = 0L
    private var any = false

    /**
     * @param nowMs        a monotonic clock (SystemClock.uptimeMillis on the device)
     * @param imeAction    the listener got one of the field's keyboard actions (the action id matches, no Enter key event)
     * @param enterKey     the listener got an Enter key event ([keyDown] = ACTION_DOWN, [repeatCount] = its repeat count)
     */
    fun verdict(nowMs: Long, imeAction: Boolean, enterKey: Boolean, keyDown: Boolean = true, repeatCount: Int = 0): Verdict = when {
        enterKey && !keyDown -> Verdict.SWALLOW
        enterKey && repeatCount > 0 -> when {
            !repeats -> { hold(nowMs); Verdict.SWALLOW }
            accept(nowMs, repeatMinMs) -> Verdict.ACT
            else -> Verdict.SWALLOW
        }
        enterKey || imeAction -> if (accept(nowMs, windowMs)) Verdict.ACT else Verdict.SWALLOW
        else -> Verdict.PASS
    }

    /** A dropped copy does not move the window: the next press is measured from the press that acted. */
    private fun accept(nowMs: Long, window: Long): Boolean {
        val gap = nowMs - lastAt
        if (any && gap >= 0 && gap < window) return false
        any = true
        lastAt = nowMs
        return true
    }

    /** A held key that may not repeat is still the same press: its repeats keep the window open (IME copies stay out). */
    private fun hold(nowMs: Long) {
        if (!any || nowMs > lastAt) lastAt = nowMs
        any = true
    }

    companion object {
        const val WINDOW_MS = 250L
        const val REPEAT_MIN_MS = 30L
    }
}

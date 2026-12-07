package com.lulabs.consolu.ui.kit

/*
 * fix19 (RC18-E03): what Enter does in a FieldRow that has no onAction of its own. Pure Kotlin, no android.*
 * (test/jvm/editux03/Fix19Test.kt).
 *
 * Seen on the vc18 emulator (New host form, Gboard up): a hardware Enter on Name or Address left NO field focused
 * (2/2); keys typed next landed nowhere, and one Back hid the keyboard and asked "Discard changes?" at once. Gboard's
 * on-screen Next advanced exactly once. Cause (TextView's contract): those rows set IME_ACTION_NEXT with no editor-action
 * listener, so a hardware Enter falls through to TextView.onKeyUp, which on a single-line field runs
 * focusSearch(FOCUS_DOWN). A hardware key takes the window out of touch mode, and every clickable view is focusable
 * since API 26 (FOCUSABLE_AUTO), so the search lands on a clickable row / chip (FieldRow's own container, the group chip,
 * a picker row) instead of the next text box.
 *
 * Every FieldRow now gets a default listener (Fields.kt) that asks [decide]:
 *  - multi-line fields PASS (the listener returns false): Enter types a newline, as before;
 *  - otherwise one [EnterGate] (repeats off, shared by every default-listener field, so a copy of the same press that
 *    reaches the NEXT field after focus moved is still the same press) decides ACT / SWALLOW / PASS;
 *  - ACT on a NEXT field = [Outcome.NEXT_FIELD]: focus moves to the next shown, enabled text box in forward order
 *    ([nextField]); none → the keyboard hides. ACT on any other action (DONE, GO, …) = [Outcome.HIDE_KEYBOARD].
 *  - Enter key UPs and duplicate copies are SWALLOWED (consumed), so TextView's own focusSearch never runs.
 * `FieldRow.ime(action, onAction)` still replaces this listener with its own gated one (fix18, unchanged).
 *
 * One more path the listener can't see: once Enter's DOWN moved focus, the same press's UP (and a held key's repeats) go
 * to the NEW field, whose TextView never got the DOWN, so it doesn't call its listener for that UP and runs
 * focusSearch(FOCUS_DOWN) itself (the double advance fix18.md R-2 predicted). [orphan] spots such events by their down
 * time: an Enter UP or auto-repeat whose press didn't start on this field. FieldRow's text box consumes them.
 */
internal object FieldEnter {
    /**
     * keys04 (fix19 R-1): the ONE Enter gate for every field — default-listener fields ([decide]), fields with their own
     * `FieldRow.ime(action, onAction)` and the hosts SearchBar (Fields.kt). Until 0.4 the last two kept a gate each, so if a
     * keyboard ever delivered both an IME action and a key event for one press, the copy that reached an ime() field right
     * after a default field advanced met a fresh gate and fired that field's onAction: two actions for one press. With one
     * gate that copy comes < 250 ms after the press that acted and is swallowed, in either order (test/jvm/keys04/R1Test.kt).
     * fix19's trade-off is unchanged: two deliberate presses on different fields < 250 ms apart count once. Main thread only.
     */
    val shared = EnterGate(repeats = false)

    enum class Outcome {
        /** Move focus to the next field (the keyboard stays up); no next field → hide the keyboard. */
        NEXT_FIELD,
        /** Hide the keyboard (an action other than Next, with no onAction of its own). */
        HIDE_KEYBOARD,
        /** Consume without acting (an Enter UP, a duplicate copy, a held key's repeat). */
        SWALLOW,
        /** Not ours: the listener returns false (multi-line: Enter types a newline; another action id: TextView's default). */
        PASS,
    }

    /**
     * @param multiLine  the field's input type has TYPE_TEXT_FLAG_MULTI_LINE (FieldRow.multiline())
     * @param nextAction the field's IME action is IME_ACTION_NEXT
     * @param imeAction  the listener got the field's own keyboard action (action id = the field's action, no key event)
     * @param enterKey   the listener got an Enter / numpad Enter key event ([keyDown] = ACTION_DOWN, [repeatCount])
     */
    fun decide(gate: EnterGate, nowMs: Long, multiLine: Boolean, nextAction: Boolean, imeAction: Boolean, enterKey: Boolean,
               keyDown: Boolean = true, repeatCount: Int = 0): Outcome {
        if (multiLine) return Outcome.PASS
        return when (gate.verdict(nowMs, imeAction, enterKey, keyDown, repeatCount)) {
            EnterGate.Verdict.ACT -> if (nextAction) Outcome.NEXT_FIELD else Outcome.HIDE_KEYBOARD
            EnterGate.Verdict.SWALLOW -> Outcome.SWALLOW
            EnterGate.Verdict.PASS -> Outcome.PASS
        }
    }

    /** No Enter press started on the field yet (or its UP already came). */
    const val NO_PRESS = Long.MIN_VALUE

    /**
     * An Enter key event that belongs to a press which did not start on this field: an UP or an auto-repeat whose down
     * time isn't the down time of the last first-DOWN (repeatCount 0) this field saw ([pressDownTime]). A first DOWN is
     * never an orphan (it starts a press here).
     */
    fun orphan(pressDownTime: Long, eventDownTime: Long, keyDown: Boolean, repeatCount: Int): Boolean =
        (!keyDown || repeatCount > 0) && (pressDownTime == NO_PRESS || pressDownTime != eventDownTime)

    /**
     * The next field after [start] in forward focus order, or null. [next] = one forward step (View.focusSearch(
     * FOCUS_FORWARD), which honours nextFocusForwardId); views that aren't fields ([isField] false: rows, chips, buttons)
     * are stepped over. Stops with null at the end of the order, when the walk comes back to a view it already passed
     * (a loop), when it reaches [first] (FocusFinder wraps from the last focusable to the first one, which would jump
     * back to the top of the form), or after [limit] steps.
     */
    fun <T : Any> nextField(start: T, first: T?, next: (T) -> T?, isField: (T) -> Boolean, limit: Int = 64): T? {
        val seen = ArrayList<T>()
        seen.add(start)
        var v: T = start
        var steps = 0
        while (steps < limit) {
            steps++
            val n = next(v) ?: return null
            if (seen.any { it === n }) return null
            if (first != null && n === first) return null
            if (isField(n)) return n
            seen.add(n)
            v = n
        }
        return null
    }
}

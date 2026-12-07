package com.lulabs.consolu.ui.edit

/**
 * RC14-E05 (lane editux03): what one SYSTEM Back does on the editor screen. Pure (no android.*), JVM-tested by
 * tools/editux03_test.sh.
 *
 * The bug (vc15, emulator lane, 3 of 4 tries): "Back hides the keyboard, then the first Review & save tap does nothing".
 * Android hands Back to the newest callback of the same priority. The editor's BackHandle registers when the document
 * turns dirty — after the keyboard opened, since typing is what makes it dirty — so it sat ABOVE the keyboard's own
 * callback and got the Back that was meant to close the keyboard. That ran leave(): LeaveGate WAIT_IME hid the keyboard
 * and, as soon as it was gone (≤ 450 ms), put up 「Discard changes?」. The next tap, aimed at Review & save, landed on
 * that dialog's scrim and only closed it. vc15 logcat shows exactly that pair each time: at Back the editor's own
 * hideIme() (HIDE_SOFT_INPUT + HIDE_SOFT_INPUT_BY_INSETS_API, 16:52:16.572 / 16:58:55.350), at the "ignored" tap
 * Overlay.dismiss() (BackHandle callback unregistered + HIDE_SOFT_INPUT, 16:52:21.479 / 16:59:01.894). With the
 * dialog's primary button being the destructive Discard, the same Back was one tap away from losing the edits.
 *
 * The rule now: with the keyboard up, Back's first step is the platform's own — hide the keyboard and nothing else
 * (the same as Esc's first step, Stage.escape / OverlayKeys.ESC_HIDE_IME). The next Back closes find, then leaves.
 * If a Back already asked the keyboard to hide and the insets still say it is up (a lost hide, stale insets), the next
 * Back goes on to the normal step, so two Backs in a row can never both do nothing.
 * The app bar's ← is an explicit "leave" and is not routed through here (it keeps LeaveGate's hide-then-ask).
 */
internal object EditorBack {
    enum class Step {
        /** An overlay is up: its own callback has Back (nothing for the screen to do). */
        NONE,
        /** Hide the soft keyboard; focus, find bar and buffer stay as they are. */
        HIDE_IME,
        /** Close the find bar. */
        CLOSE_FIND,
        /** Leave the editor (LeaveGate: finish, or 「Discard changes?」 when dirty). */
        LEAVE,
    }

    /**
     * [imeUp] = the window insets say the soft keyboard is visible now; [imeHideAsked] = an earlier Back hid it and the
     * insets have not reported it gone (or back) since.
     */
    fun step(overlay: Boolean, imeUp: Boolean, imeHideAsked: Boolean, findOpen: Boolean): Step = when {
        overlay -> Step.NONE
        imeUp && !imeHideAsked -> Step.HIDE_IME
        findOpen -> Step.CLOSE_FIND
        else -> Step.LEAVE
    }

    /**
     * The [imeHideAsked] flag after an insets change: any change of keyboard visibility (it went, or it came back for
     * new typing) clears it; no change keeps it.
     */
    fun afterInsets(imeHideAsked: Boolean, wasUp: Boolean, nowUp: Boolean): Boolean = if (wasUp != nowUp) false else imeHideAsked

    /**
     * RC16-E02: closing the find bar hands focus back to the page (`focus` cmd), and the page's `focus` event used to
     * open the keyboard every time — so Back #2 (close find, keyboard already down) popped the editor keyboard and a
     * 4th Back was needed for 「Discard changes?」. Now the keyboard follows what it was at close time: down (system
     * Back, or ✕ with the keyboard hidden) → the page gets focus quietly, a tap in the text opens the keyboard (the
     * WebView does that itself); up (✕ while typing in find) → it stays up for the editor.
     * Returns whether this close may show the keyboard.
     */
    fun imeAfterFindClose(imeWasUp: Boolean): Boolean = imeWasUp

    /** A quiet focus (see [imeAfterFindClose]) covers the page's `focus` event that answers it, for this long at most. */
    const val QUIET_FOCUS_MS = 1_500L

    /**
     * The page reported focus: show the keyboard? Only while editing, and not for the event that answers a quiet
     * focus requested at [quietAt] (uptime ms, null = none) within [QUIET_FOCUS_MS].
     */
    fun showImeOnFocus(focused: Boolean, editing: Boolean, quietAt: Long?, now: Long): Boolean =
        focused && editing && (quietAt == null || now - quietAt !in 0..QUIET_FOCUS_MS)

    /**
     * RC19-P02, second fix (C08, vc24; the vc21 test phone round, D5 FAIL 6/6): after Go to
     * line while editing, does the keyboard close? Only with the soft keyboard up (it is still bound to the dialog's
     * number field). fix20-host's "hide, then show it fresh for the editor" left Sogou's Enter dead: the fresh start made
     * the word at the caret Sogou's composing text, and its Enter did nothing until a tap, which cured it every time.
     * So Go to line now ends like closing find with the keyboard down (RC16-E02, [imeAfterFindClose]): the keyboard
     * closes from the number field, the page gets focus quietly ([QUIET_FOCUS_MS]) with the caret on line N, and a tap in
     * the text opens the keyboard through the WebView's own tap path. Keyboard down or a hardware keyboard: nothing to
     * close, and the focus is quiet as well (the keyboard stays as the user left it).
     */
    fun gotoClosesIme(editing: Boolean, imeUp: Boolean): Boolean = editing && imeUp

    /** RC19-P02 (vc24): Go to line while editing always focuses the page quietly — no keyboard re-open. */
    fun gotoQuietFocus(editing: Boolean): Boolean = editing

    /**
     * fix20-host RC19-P03: the upper bound Go to line offers. [pageLines] = the page has reported the buffer's line count
     * in `changed` (then [lineCount] follows the buffer). Without it a dirty buffer has no known bound (0 = none; the
     * page clamps to its last line), a clean one uses the opened file's count. Never negative.
     */
    fun gotoMax(lineCount: Int, dirty: Boolean, pageLines: Boolean): Int = when {
        pageLines -> lineCount.coerceAtLeast(0)
        dirty -> 0
        else -> lineCount.coerceAtLeast(0)
    }

    /**
     * fix20-host RC18-E02: the ⋮ sheet opened while the soft keyboard is up sat under it (the sheet doesn't lift for
     * the IME). Opening ⋮ hides the keyboard first and shows the sheet once it is down (or after [MENU_IME_WAIT_MS]).
     */
    fun menuHidesIme(imeUp: Boolean): Boolean = imeUp

    /** Longest wait for the keyboard to go before the ⋮ sheet opens anyway. */
    const val MENU_IME_WAIT_MS = 350L

    /** fix20-host RC17-E01: what the read-only Copy did with the page's answer. */
    enum class Copy { FAILED, EMPTY, COPIED, COPIED_CUT }

    /**
     * [text] = the page's `selection.text` (null = no answer: page gone, timed out, an older bundle); "" = nothing
     * selected. [truncated] = the page cut a long selection at its cap (still copied, and said).
     */
    fun copyResult(text: String?, truncated: Boolean): Copy = when {
        text == null -> Copy.FAILED
        text.isEmpty() -> Copy.EMPTY
        truncated -> Copy.COPIED_CUT
        else -> Copy.COPIED
    }

    /** Characters as people count them in the snackbar: code points (an emoji or a CJK character = 1). */
    fun charCount(s: String): Int = s.codePointCount(0, s.length)

    /**
     * fix20-host RC19-P05: the ended-session banner says 「Your changes are still here…」 only when there are changes
     * ([dirty], or a native mirror of unsaved text exists); a clean / read-only file gets the no-changes wording.
     */
    fun endedWithChanges(dirty: Boolean, hasMirror: Boolean): Boolean = dirty || hasMirror

    /** fix20-host (bridge rev 3 §8b): what the find bar's count says. */
    enum class FindCount { EMPTY, NONE, COUNT, PARTIAL, SLOW, COMPLEX }

    /**
     * [complex] (regex refused, nothing found or highlighted) → 「規則運算式太複雜」; [timedOut] with matches → "N+ matches"
     * (the count stopped at the page's 1 s budget); timedOut with none found yet → "Search took too long" (never "No
     * matches", which would be a claim the page couldn't check); otherwise "No matches" / "i of N".
     */
    fun findCount(empty: Boolean, matches: Int, timedOut: Boolean, complex: Boolean): FindCount = when {
        empty -> FindCount.EMPTY
        complex -> FindCount.COMPLEX
        timedOut && matches > 0 -> FindCount.PARTIAL
        timedOut -> FindCount.SLOW
        matches <= 0 -> FindCount.NONE
        else -> FindCount.COUNT
    }

    /** §8b: Replace all is off while the count is incomplete or the pattern was refused (the page would replace 0). */
    fun replaceAllEnabled(timedOut: Boolean, complex: Boolean): Boolean = !timedOut && !complex

    /** A refused pattern has no match to replace either (§8b: find/next/replace do nothing). */
    fun replaceOneEnabled(complex: Boolean): Boolean = !complex

    /**
     * 1.2.15 fix72 (C48-B): the "Replaced N" snackbar's Undo. The page applies Replace all as ONE CodeMirror transaction, so
     * one `undo` takes every replacement back — but only while that transaction is still the newest change on the same tab:
     *  - [sameTab]: the tab Replace all ran on is still the shown one (Undo goes to the shown tab's page);
     *  - [changesSince] == 1: exactly the replace's own `changed` report has arrived (0 = the page replaced nothing yet /
     *    nothing to undo; ≥ 2 = the user changed the text again, so `undo` would take back THEIR edit instead);
     *  - [editing]: the editor is still in edit mode.
     * Otherwise the Undo does nothing and the snackbar is taken down as soon as it can't apply.
     */
    fun replaceUndoOk(sameTab: Boolean, changesSince: Int, editing: Boolean): Boolean = sameTab && changesSince == 1 && editing

    /**
     * 1.2.15 (C48-B2, rev-vc62 NIT-2): is an offered Undo ([armTab] = the tab Replace all ran on, null = none offered) stale
     * for the shown tab [shownTab]? Stale = another tab is shown, or the shown tab is no longer in edit mode — the snackbar
     * then goes away at once (same as a tab switch) instead of offering an Undo that would do nothing.
     */
    fun replaceUndoStale(armTab: Int?, shownTab: Int, editing: Boolean): Boolean = armTab != null && (armTab != shownTab || !editing)

    /**
     * 1.2.16 fix74 (rev-vc62 NIT-1 / rev-vc62b NIT-4): which snackbar a stale Undo takes down — only the one it showed
     * ([mine], by identity), never whatever is up now ([current]): a newer, unrelated snackbar shown in the ~120 ms before
     * the old one's onGone stays. Null = hide nothing.
     */
    fun <T : Any> undoSnackToHide(mine: T?, current: T?): T? = if (mine != null && mine === current) mine else null
}

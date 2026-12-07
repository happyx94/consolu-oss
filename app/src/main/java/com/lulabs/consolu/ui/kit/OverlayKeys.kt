package com.lulabs.consolu.ui.kit

/**
 * fix4-rf (R1 item 3): where a key goes while a Stage overlay (sheet, dialog, full-screen stop) is open. Pure JVM (no
 * android.*), so tools/core_test.sh runs [OverlayKeysTest] on it; Stage.dispatchKeyEvent feeds it the event.
 *
 * The rules:
 *  - No overlay open: normal dispatch ([PASS]). Esc included: with nothing open it is the terminal's (vim) or the
 *    screen's, never taken here; fix6: if nothing on the screen used it, [screenEscape] decides whether it acts as
 *    Back (every screen but the workspace).
 *  - fix7-flow: Stage now decides every Esc with [escape] first (one Esc = one Back: soft keyboard, then overlay, then
 *    screen), before the input method and the focused view; [route] only sees the Esc presses [escape] passes (a key
 *    pressed before the overlay opened) and keeps its rules for every other key.
 *  - NIT-Esc (fix5): Esc pressed while the top overlay is open closes it ([CLOSE]: Stage closes it like Back, honouring
 *    `cancelable`), wherever focus is — a text field inside it too. Explicit, because the system's Esc → Back fallback
 *    doesn't happen for every keyboard (keys injected by test tools never got it, RC4 device QA). Its first press only:
 *    the caller claims the key, so its repeats and release are swallowed and a second overlay below never closes on
 *    the same press ("close once").
 *  - Focus inside the top overlay: normal dispatch ([PASS]).
 *  - System keys (Back, volume, media...): normal dispatch if focus is inside the top overlay, else [UNHANDLED] (the
 *    system handles them; they never reach the screen behind).
 *  - A key pressed before the overlay opened (held across the open, or still in flight) never acts inside it: its
 *    first press moves focus in ([CLAIM]), its repeats and release are swallowed ([SWALLOW]). Same for the rest of a
 *    key that was claimed.
 *  - Focus outside the top overlay (e.g. still on the shell behind a sheet with no text field): any first press other
 *    than Esc is [CLAIM]: it only moves focus into the overlay. A release or repeat whose press we never saw is
 *    swallowed (an Esc one too).
 */
object OverlayKeys {
    /** Normal dispatch to the focused view. */
    const val PASS = 0
    /** Not delivered to any view, reported unhandled (system keys with focus outside the top overlay). */
    const val UNHANDLED = 1
    /** Swallowed; focus moves into the top overlay, and this key's repeats and release are swallowed too. */
    const val CLAIM = 2
    /** Swallowed. */
    const val SWALLOW = 3
    /** NIT-Esc (fix5): close the top overlay (as Back would); the key is claimed: its repeats and release are swallowed. */
    const val CLOSE = 4

    /**
     * @param overlayOpen  an overlay is open and not closing
     * @param focusInTop   the focused view is inside the top overlay
     * @param systemKey    KeyEvent.isSystem()
     * @param escape       KEYCODE_ESCAPE
     * @param down         ACTION_DOWN (false = ACTION_UP)
     * @param repeat       KeyEvent.getRepeatCount()
     * @param downTime     KeyEvent.getDownTime() (uptime ms of the first press)
     * @param openedAt     uptime ms when the top overlay opened
     * @param claimed      this key code was [CLAIM]ed and its release hasn't come yet (the caller clears it on a fresh
     *                     press of that key)
     */
    @JvmStatic
    fun route(overlayOpen: Boolean, focusInTop: Boolean, systemKey: Boolean, escape: Boolean, down: Boolean, repeat: Int,
              downTime: Long, openedAt: Long, claimed: Boolean): Int {
        val first = down && repeat == 0
        if (claimed && !first) return SWALLOW
        if (!overlayOpen) return PASS
        if (systemKey) return if (focusInTop) PASS else UNHANDLED
        if (downTime < openedAt) return if (first && !focusInTop) CLAIM else SWALLOW
        if (escape) return if (first) CLOSE else SWALLOW
        if (focusInTop) return PASS
        return if (first) CLAIM else SWALLOW
    }

    /**
     * fix6 (NIT-Esc on screens without an overlay): does this Esc act as Back on the screen? Stage asks after normal
     * dispatch found no taker (no view used it, [route] passed it). Explicit, like the overlay close, because the
     * system's Esc → Back fallback doesn't happen for every keyboard (injected keys, RC4 device QA).
     *  - Only where the screen opted in ([enabled]: every screen but the workspace, where Esc is the shell's).
     *  - Never with an overlay present, closing ones included ([overlayOpen]): Esc is the overlay's ([route] → CLOSE), and
     *    a key bounce during a sheet's exit animation must not also leave the screen ("close once").
     *  - A bare Esc (no Ctrl / Alt / Meta / Shift), not a system key.
     *  - Its first press only (a held Esc never chain-closes screens: the caller claims the key, so its repeats and
     *    release are swallowed), and only if pressed after this window got focus ([windowFocusAt], uptime ms): a key
     *    held across a screen change, or still in flight when the screen appeared, never acts on it.
     */
    @JvmStatic
    fun screenEscape(enabled: Boolean, overlayOpen: Boolean, systemKey: Boolean, bareEscape: Boolean, down: Boolean,
                     repeat: Int, downTime: Long, windowFocusAt: Long): Boolean =
        enabled && !overlayOpen && !systemKey && bareEscape && down && repeat == 0 && downTime >= windowFocusAt

    // ------------------------------------------------------------------------------------- fix7-flow: Esc = one Back

    /** [escape]: not decided here — normal dispatch (the shell / vim in the workspace; the [route] guard). */
    const val ESC_PASS = 10
    /** [escape]: hide the soft keyboard (focus stays), as Back's first press does; the key is claimed. */
    const val ESC_HIDE_IME = 11
    /** [escape]: close the top overlay (as Back: `cancelable` honoured); the key is claimed. */
    const val ESC_CLOSE = 12
    /** [escape]: the screen's Back (BaseActivity.onBackPressed: the app's Back stack, else the system default); claimed. */
    const val ESC_BACK = 13
    /** [escape]: swallowed (the rest of a claimed press; a repeat or release on an open overlay). */
    const val ESC_SWALLOW = 14

    /**
     * After Consolu asked the keyboard to hide, it still reports itself visible until its exit animation ends; an Esc
     * pressed this soon after counts the keyboard as hidden, so a quick second Esc is the next Back, never a no-op.
     */
    const val IME_SETTLE_MS = 400L

    /**
     * fix7-flow (RC5-01 + fix6's open item): **one Esc = exactly one Back press**, app-wide, for a hardware keyboard.
     * Stage asks first, in dispatchKeyEventPreIme — before the input method and before the focused view — so neither a
     * bound keyboard nor a focused text field can eat the first Esc (RC5-01: in the host editor the first Esc only
     * dropped the field's focus, the second acted). With nothing focused (touch mode: no pre-IME pass) Stage asks from
     * the activity's dispatch instead. Back's own order, step by step:
     *  - The rest of a claimed press (repeats, release) → [ESC_SWALLOW]: one press acts once, a held Esc never
     *    chain-closes sheets or screens.
     *  - An overlay open (not closing): a key pressed before it opened → [ESC_PASS] (the [route] guard: claim/swallow,
     *    it never acts inside it); a repeat or release → [ESC_SWALLOW]; the soft keyboard up → [ESC_HIDE_IME] (Back 1:
     *    keyboard down, sheet stays; RC5 16:20); else → [ESC_CLOSE] (fix5's NIT-Esc). Any Esc, modifiers too (fix5).
     *  - An overlay only closing (exit animation) → [ESC_PASS]: its Esc already acted ("close once").
     *  - No overlay: only screens that opted in ([screenOptIn]: every screen but the workspace, whose Esc is the
     *    shell's / vim's), a bare first Esc pressed after the window got focus ([screenEscape]'s rules) — the soft keyboard
     *    up → [ESC_HIDE_IME] (fix6's open item: Hosts search with the keyboard up hid nothing and left the app), else →
     *    [ESC_BACK]. Anything else → [ESC_PASS].
     * With the keyboard hidden this is exactly fix6's [screenEscape] (OverlayKeysTest proves the equivalence).
     *
     * @param screenOptIn   Stage.escapeIsBack (false in the workspace)
     * @param overlayOpen   the top overlay is open (not closing)
     * @param overlayPresent any overlay is in the stage, closing ones included
     * @param imeVisible    the window's insets say the soft keyboard is visible
     * @param imeHiddenAt   uptime ms when Stage last asked the keyboard to hide (see [IME_SETTLE_MS])
     * @param bare          Esc with no Ctrl / Alt / Meta / Shift, not a system key
     * @param down          ACTION_DOWN (false = ACTION_UP)
     * @param repeat        KeyEvent.getRepeatCount()
     * @param downTime      KeyEvent.getDownTime() (uptime ms of the first press)
     * @param windowFocusAt uptime ms when the window last got focus
     * @param openedAt      uptime ms when the top overlay opened
     * @param claimed       this press was claimed and its release hasn't come yet (cleared by the caller on a new press)
     */
    @JvmStatic
    fun escape(screenOptIn: Boolean, overlayOpen: Boolean, overlayPresent: Boolean, imeVisible: Boolean, imeHiddenAt: Long,
               bare: Boolean, down: Boolean, repeat: Int, downTime: Long, windowFocusAt: Long, openedAt: Long,
               claimed: Boolean): Int {
        val first = down && repeat == 0
        if (claimed && !first) return ESC_SWALLOW
        val ime = imeVisible && downTime - imeHiddenAt >= IME_SETTLE_MS
        if (overlayOpen) {
            if (downTime < openedAt) return ESC_PASS
            if (!first) return ESC_SWALLOW
            return if (ime) ESC_HIDE_IME else ESC_CLOSE
        }
        if (overlayPresent) return ESC_PASS
        if (!screenOptIn || !bare || !first || downTime < windowFocusAt) return ESC_PASS
        return if (ime) ESC_HIDE_IME else ESC_BACK
    }

    /**
     * term-polish UI-1 (0.2, applied by C02): a bare first Esc on a focused text field with a non-empty selection only
     * collapses that selection (Back's first step in such a field), so "one Esc = one Back" still holds: the keyboard /
     * overlay / screen step comes on the NEXT Esc. The workspace terminal is not a TextView, so the shell's Esc is untouched.
     */
    @JvmStatic
    fun escapeCollapses(down: Boolean, repeat: Int, bare: Boolean, selStart: Int, selEnd: Int): Boolean =
        down && repeat == 0 && bare && selStart >= 0 && selEnd >= 0 && selStart != selEnd

    /**
     * fix7-flow: which of Stage's two passes asks [escape] about an Esc — exactly one per event, so a press is never
     * decided twice nor skipped. The pre-IME pass ([preImePass] = true) only runs along the focused chain, i.e. with
     * focus inside the stage; with nothing focused (touch mode) only the activity's dispatch sees the key. Focus itself
     * is not an input of [escape]: a focused text field gets the same answer as no focus (RC5-01).
     */
    @JvmStatic
    fun escapeDecidedIn(preImePass: Boolean, focusInStage: Boolean): Boolean = preImePass == focusInStage
}

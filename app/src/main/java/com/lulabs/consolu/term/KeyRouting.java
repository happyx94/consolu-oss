package com.lulabs.consolu.term;

/**
 * Lu Labs (Consolu) RC3-02 / RC3-16 / F4-NIT-7: where a key goes in the host workspace (ui/workspace/WorkspaceActivity.kt),
 * and which views may hold keyboard focus there.
 *
 * <p>Pure Java with no Android types so the JVM suite (tools/term_test.sh compiles term/**) covers every combination;
 * the workspace passes {@code KeyEvent.isSystem()}, the key's {@link #kind} and its own view state in. Rules:
 * <ul>
 *   <li>While the selected session's terminal is ready (connected, on screen, no cover or ended/failed card over it) and
 *       no sheet or dialog is open, every non-system key belongs to the shell: if focus sits anywhere but the terminal or
 *       a text field (the app bar's Back, a session chip, nothing at all), the key is handed to the terminal. Space /
 *       Enter / D-pad centre must never press Back and close the workspace (RC3-02, RC3-16).</li>
 *   <li>System keys (Back, volume, media, ...), open sheets / dialogs, text fields, and every state where the terminal
 *       isn't ready keep Android's normal path.</li>
 *   <li>While the terminal is ready it is the window's default focus, and the app bar buttons and session chips take no
 *       keyboard focus (they stay clickable, and TalkBack / Switch Access use accessibility focus, which this doesn't
 *       touch). A key that ends touch mode with nothing focused then lands on the terminal: Android consumes such a
 *       navigation key to place focus BEFORE the activity sees it, so this can't be fixed by routing alone.</li>
 *   <li>Once the terminal isn't ready (connecting cover, ended / failed card), the chrome is focusable again, so a
 *       keyboard can reach the card's buttons and Back. RC4-02: the terminal under the card stays focusable (touch
 *       selection) but leaves keyboard navigation, a navigation key that still lands on it moves focus to the card
 *       ({@link #cardRoute}), and an ended / failed / cancelled card focuses its primary when it appears without touch
 *       ({@link #cardTakesFocus}). Tab / Shift+Tab then cycle the card's buttons and the app bar.</li>
 * </ul>
 *
 * <h3>Keyboard shortcut: leave the terminal (F4-NIT-7, WCAG 2.1.2 "no keyboard trap")</h3>
 * Because the shell owns every key, a keyboard-only user needs one reserved chord to reach the app bar while connected.
 * It is <b>Ctrl+Tab</b> (forward) / <b>Ctrl+Shift+Tab</b> (backward): a terminal can't encode Ctrl+Tab (it would send a
 * plain Tab), so no shell program loses a key.
 * <ul>
 *   <li>Ctrl+Tab in the terminal moves focus to the first chrome control (the app bar's Back); Ctrl+Shift+Tab to the last
 *       one (the end of the key bar). Order: app bar, then session chips, then the suggestion row, then the key bar.
 *       While focus is out there ("chrome mode") the terminal takes no focus, so Tab / Shift+Tab / the arrow keys move
 *       only between those controls, and Enter / Space press the focused one as anywhere in Android. A 2 dp ring shows
 *       where focus is.</li>
 *   <li><b>Esc</b>, Ctrl+Tab or Ctrl+Shift+Tab in chrome mode returns focus to the terminal. So does using a key-bar key
 *       or a suggestion (it types into the shell), touching the screen, any sheet / dialog / other screen opening, or the
 *       terminal stopping being ready. 1.2.8 fix61: when chrome mode was entered from the find bar (Ctrl+Tab on ✕, ↑ / ↓
 *       or Aa), the key exit returns focus to that same bar control instead ({@link #chromeReturnToOrigin}), so the DC-10
 *       rule "focus stays in the bar, nothing reaches the shell" holds across a chrome round trip.</li>
 *   <li>Outside chrome mode nothing changes: Space and Enter can't reach Back from the terminal.</li>
 *   <li>fix7-ws (RC5-03) / fix8-keys (RC6-01): the chord works on the first press after a touch, too. Android leaves
 *       touch mode only for a navigation key without modifiers or a typing key, so after a tap the window is still in
 *       touch mode, where {@code addFocusables(list, dir)} lists only focusable-in-touch-mode views and
 *       {@code requestFocus()} fails on any other: the chrome's target list was empty and chrome mode ended at once
 *       (fix7-ws's {@code requestFocusFromTouch()} was never reached). Now ({@link KeyFocus}) the workspace collects every
 *       focusable control, makes the chrome controls focusable in touch mode for the length of chrome mode (restored when
 *       it ends), focuses with a plain {@code requestFocus()} without leaving touch mode, and ends chrome mode on any
 *       touch DOWN before the touched view handles it (one tap still presses). The chords are routed already before the
 *       IME ({@link #preImeClaims}).</li>
 *   <li>fix8b-ime (OBS-B): entering chrome mode by key hides a visible soft keyboard (left up across the focus move it lost
 *       its Back: the next system Back closed the workspace); Esc / the chord back to the terminal shows it again, only if
 *       it was up ({@link ChromeIme}).</li>
 * </ul>
 * (The About / help text can quote this paragraph; no UI string carries it yet.)
 *
 * <h3>Keyboard shortcut: next / previous session (fix6)</h3>
 * <b>Ctrl+PageDown</b> = next session, <b>Ctrl+PageUp</b> = previous one, in the order of the workspace's session chips
 * (wrapping), the GNOME Terminal / browser tab convention. Ctrl+Tab is chrome mode's (above), so it no longer switches
 * sessions. {@link #sessionRoute} decides, before {@link #route} / {@link #cardRoute}:
 * <ul>
 *   <li>It works from the terminal, from a state card (the selected session failed or ended) and in chrome mode, where it
 *       is the same as pressing another session's chip there: chrome mode stays while the new session's terminal is ready
 *       and ends by itself otherwise ({@link #chromeModeHolds}).</li>
 *   <li>One press, one switch: auto-repeat and the release are swallowed. With fewer than 2 sessions the chord does
 *       nothing visible and is swallowed too.</li>
 *   <li>Never while a sheet / dialog is open (Stage's guard owns the key), never for a system key, and a real text field
 *       keeps it.</li>
 *   <li>The shell never gets Ctrl+PageUp / Ctrl+PageDown ({@code ESC [5;5~} / {@code ESC [6;5~}): in vim use {@code gt}
 *       / {@code gT} for tab pages. Plain PageUp / PageDown (and Alt+ / Ctrl+Alt+ ones) stay shell keys
 *       ({@code ESC [5~} / {@code ESC [6~}: less, vim, shell history).</li>
 *   <li>fix7-ws (RC5-04): <b>Shift+PageUp / Shift+PageDown</b>, and Ctrl+Shift+ / Alt+Shift+ ones, are not shell keys
 *       either: termux {@code TerminalView.handleKeyCodeAction} turns any PageUp / PageDown with Shift held into a scroll
 *       of one screen, before the shell's key encoder. In the normal screen that scrolls Consolu's own scrollback (the
 *       usual terminal convention, kept on purpose); while a full-screen program runs (alternate screen: less, vim, tmux)
 *       the scroll reaches it the way a mouse wheel does (wheel events with mouse tracking on, else one Up / Down arrow
 *       per row). A program that wants the raw sequence (e.g. tmux copy-mode bound to {@code S-PPage}) doesn't get it;
 *       tmux's own prefix + [ still works.</li>
 * </ul>
 * WorkspaceActivity lists these chords (and the chrome-mode, font-size, copy and paste ones) in the system keyboard
 * shortcuts helper (Meta+/).
 */
public final class KeyRouting {

    /** Normal path: the focused view, an open sheet / dialog, or the system. */
    public static final int DEFAULT = 0;

    /** Hand the key to the terminal (focusing it first). */
    public static final int TO_TERMINAL = 1;

    /** Ctrl+Tab from the terminal: enter chrome mode, focus the FIRST chrome control. */
    public static final int ENTER_CHROME = 2;

    /** Ctrl+Shift+Tab from the terminal: enter chrome mode, focus the LAST chrome control. */
    public static final int ENTER_CHROME_BACK = 3;

    /** Esc / Ctrl+Tab / Ctrl+Shift+Tab in chrome mode: back to the terminal. */
    public static final int EXIT_CHROME = 4;

    /** Swallow the key (auto-repeat or release of a handled chord): neither the shell nor a focused button sees it. */
    public static final int CONSUME = 5;

    /**
     * RC4-02 ({@link #cardRoute}): a navigation key pressed on the terminal (or with nothing focused) while a state card
     * is up: move keyboard focus to the card's main control; the key itself (and its repeats / release) is swallowed.
     */
    public static final int TO_CARD = 6;

    /** fix6 ({@link #sessionRoute}): Ctrl+PageDown: select the next session (chip order, wrapping). */
    public static final int SESSION_NEXT = 7;

    /** fix6 ({@link #sessionRoute}): Ctrl+PageUp: select the previous session. */
    public static final int SESSION_PREV = 8;

    /** Any key that isn't one of the kinds below. */
    public static final int KIND_OTHER = 0;
    /** Ctrl+Tab (no Alt / Meta). */
    public static final int KIND_CHROME_FORWARD = 1;
    /** Ctrl+Shift+Tab (no Alt / Meta). */
    public static final int KIND_CHROME_BACK = 2;
    /** Esc with no modifier. */
    public static final int KIND_ESCAPE = 3;
    /** fix6: Ctrl+PageDown (no Shift / Alt / Meta): next session. */
    public static final int KIND_SESSION_NEXT = 4;
    /** fix6: Ctrl+PageUp (no Shift / Alt / Meta): previous session. */
    public static final int KIND_SESSION_PREV = 5;

    /** {@code android.view.KeyEvent.KEYCODE_TAB} (KeyRoutingTest checks the value against android.jar). */
    public static final int KEYCODE_TAB = 61;
    /** {@code android.view.KeyEvent.KEYCODE_ESCAPE}. */
    public static final int KEYCODE_ESCAPE = 111;
    /** {@code android.view.KeyEvent.KEYCODE_DPAD_UP} / DOWN / LEFT / RIGHT (checked against android.jar too). */
    public static final int KEYCODE_DPAD_UP = 19;
    public static final int KEYCODE_DPAD_DOWN = 20;
    public static final int KEYCODE_DPAD_LEFT = 21;
    public static final int KEYCODE_DPAD_RIGHT = 22;
    /** {@code android.view.KeyEvent.KEYCODE_PAGE_UP} / {@code KEYCODE_PAGE_DOWN} (checked against android.jar too). */
    public static final int KEYCODE_PAGE_UP = 92;
    public static final int KEYCODE_PAGE_DOWN = 93;

    private KeyRouting() {
    }

    /** The routing kind of a key from its code and modifier state. */
    public static int kind(int keyCode, boolean ctrl, boolean shift, boolean alt, boolean meta) {
        if (keyCode == KEYCODE_TAB && ctrl && !alt && !meta) return shift ? KIND_CHROME_BACK : KIND_CHROME_FORWARD;
        if (keyCode == KEYCODE_ESCAPE && !ctrl && !shift && !alt && !meta) return KIND_ESCAPE;
        if ((keyCode == KEYCODE_PAGE_DOWN || keyCode == KEYCODE_PAGE_UP) && ctrl && !shift && !alt && !meta) {
            return keyCode == KEYCODE_PAGE_DOWN ? KIND_SESSION_NEXT : KIND_SESSION_PREV;
        }
        return KIND_OTHER;
    }

    /** fix6: Ctrl+PageDown / Ctrl+PageUp ({@link #sessionRoute}). */
    public static boolean isSessionKind(int kind) {
        return kind == KIND_SESSION_NEXT || kind == KIND_SESSION_PREV;
    }

    /**
     * fix6: the app's own chords, which the shell must never receive (as a Tab or an escape sequence): Ctrl+Tab /
     * Ctrl+Shift+Tab (chrome mode) and Ctrl+PageDown / Ctrl+PageUp (session switch). The workspace routes them before the
     * terminal sees them; TerminalScreen swallows any that still reach the terminal view (a host that doesn't route them).
     */
    public static boolean isReservedChord(int keyCode, boolean ctrl, boolean shift, boolean alt, boolean meta) {
        int k = kind(keyCode, ctrl, shift, alt, meta);
        return k == KIND_CHROME_FORWARD || k == KIND_CHROME_BACK || isSessionKind(k);
    }

    /**
     * fix7-ws (RC5-03): the keys the workspace routes already in {@code dispatchKeyEventPreIme} (its terminal area), i.e.
     * before the IME and before the window's touch-mode exit: a press (or auto-repeat) of a reserved chord
     * ({@link #isReservedChord}: Ctrl+[Shift+]Tab, Ctrl+PageDown / Ctrl+PageUp), and the release of a key claimed there.
     * The workspace then runs its normal routing for that key and consumes it only when the routing claims it, so the
     * chord can never reach the IME or the shell, and a key the routing passes on (a sheet / dialog open, a text field)
     * keeps the normal path. Plain Tab, Esc, arrows, Enter, Space and typing keys are never claimed here: they keep the
     * IME / touch-mode path unchanged.
     *
     * @param kind           {@link #kind} of the key
     * @param down           {@code ACTION_DOWN} (false = {@code ACTION_UP})
     * @param releaseClaimed this key's press was consumed by the pre-IME routing and its release hasn't come yet
     */
    public static boolean preImeClaims(boolean systemKey, int kind, boolean down, boolean releaseClaimed) {
        if (!down) return releaseClaimed;
        if (systemKey) return false;
        return kind == KIND_CHROME_FORWARD || kind == KIND_CHROME_BACK || isSessionKind(kind);
    }

    /**
     * fix6: next / previous session by keyboard (see the class doc). Asked before {@link #route} and {@link #cardRoute},
     * so it applies whether or not the selected session's terminal is ready, and in chrome mode.
     *
     * @param kind              {@link #kind} of the key
     * @param overlayUp         a sheet, dialog or menu is open over the workspace (Stage's guard owns every key then)
     * @param sessionCount      sessions in the workspace (= session chips)
     * @param focusOnTerminal   the terminal view holds focus
     * @param focusOnTextEditor the focused view reports {@code onCheckIsTextEditor()} (the terminal does too, RC4-01)
     * @return {@link #SESSION_NEXT} / {@link #SESSION_PREV} (the first press with 2+ sessions), {@link #CONSUME} (its
     *         auto-repeat or release, or any press with fewer than 2 sessions: never typed) or {@link #DEFAULT} (not a
     *         session chord, a system key, an overlay up, or a real text field focused)
     */
    public static int sessionRoute(boolean systemKey, int kind, boolean down, int repeat, boolean overlayUp,
                                   int sessionCount, boolean focusOnTerminal, boolean focusOnTextEditor) {
        if (!isSessionKind(kind) || systemKey || overlayUp) return DEFAULT;
        if (focusOnTextEditor && !focusOnTerminal) return DEFAULT;
        if (!down || repeat > 0 || sessionCount < 2) return CONSUME;
        return kind == KIND_SESSION_NEXT ? SESSION_NEXT : SESSION_PREV;
    }

    /**
     * RC3-02 / RC3-16 routing without the chrome shortcut (kept for its truth-table test): the same as the full
     * {@code route} for a {@link #KIND_OTHER} key press outside chrome mode.
     *
     * @param systemKey         {@code KeyEvent.isSystem()} (Back, Home, volume, media, ...)
     * @param terminalReady     the selected session is connected, its terminal is shown and nothing covers it
     * @param overlayUp         a sheet, dialog or menu is open over the workspace
     * @param hasTerminalView   the terminal view exists
     * @param focusOnTerminal   the terminal view itself holds focus (the normal path already reaches it)
     * @param focusOnTextEditor the focused view reports {@code onCheckIsTextEditor()} (a text field keeps its typing).
     *                          The terminal view reports true as well (termux TerminalView); with
     *                          {@code focusOnTerminal} set it still counts as the terminal, not as a text field (RC4-01)
     * @return {@link #TO_TERMINAL} or {@link #DEFAULT}
     */
    public static int route(boolean systemKey, boolean terminalReady, boolean overlayUp, boolean hasTerminalView,
                            boolean focusOnTerminal, boolean focusOnTextEditor) {
        return route(systemKey, KIND_OTHER, true, 0, terminalReady, overlayUp, hasTerminalView, focusOnTerminal,
            focusOnTextEditor, false);
    }

    /**
     * The full decision for one key event. A session chord ({@link #KIND_SESSION_NEXT} / {@link #KIND_SESSION_PREV}) is
     * decided by {@link #sessionRoute} first; here it is only {@link #CONSUME}d while the terminal is ready (fix6).
     *
     * @param kind       {@link #kind} of the key
     * @param down       {@code ACTION_DOWN} (false = {@code ACTION_UP})
     * @param repeat     {@code KeyEvent.getRepeatCount()} (0 = the first press)
     * @param chromeMode focus is out of the terminal by Ctrl+Tab (see the class doc)
     * @return one of {@link #DEFAULT}, {@link #TO_TERMINAL}, {@link #ENTER_CHROME}, {@link #ENTER_CHROME_BACK},
     *         {@link #EXIT_CHROME}, {@link #CONSUME}
     */
    public static int route(boolean systemKey, int kind, boolean down, int repeat, boolean terminalReady,
                            boolean overlayUp, boolean hasTerminalView, boolean focusOnTerminal,
                            boolean focusOnTextEditor, boolean chromeMode) {
        if (systemKey || !terminalReady || overlayUp || !hasTerminalView) return DEFAULT;
        if (isSessionKind(kind)) {
            // fix6: the switch itself is sessionRoute's (the workspace asks it first); here the chord only never reaches
            // the shell. A real text field keeps it, like the chrome chord below.
            return focusOnTextEditor && !focusOnTerminal ? DEFAULT : CONSUME;
        }
        if (chromeMode) {
            // Tab, arrows, Enter, Space: Android's focus navigation / press between the chrome controls.
            if (kind == KIND_OTHER) return DEFAULT;
            if (!down || repeat > 0) return CONSUME;
            return EXIT_CHROME;
        }
        // RC4-01 (fix5): the termux TerminalView reports itself as a text editor (onCheckIsTextEditor() == true), so the
        // terminal must not count as "a text field" here, or the chord below never fires on a device and Ctrl+Tab
        // typed a Tab into the shell (`echo ` + Ctrl+Tab completed `echo .bash_history`). Real text fields keep it.
        if (focusOnTextEditor && !focusOnTerminal) return DEFAULT;
        if (kind == KIND_CHROME_FORWARD || kind == KIND_CHROME_BACK) {
            // Never to the shell: it can't encode Ctrl+Tab, and a stray release mustn't type a Tab.
            if (!down || repeat > 0) return CONSUME;
            return kind == KIND_CHROME_FORWARD ? ENTER_CHROME : ENTER_CHROME_BACK;
        }
        if (focusOnTerminal) return DEFAULT;
        return TO_TERMINAL;
    }

    /** {@code KeyEvent.KEYCODE_DPAD_CENTER}. */
    public static final int KEYCODE_DPAD_CENTER = 23;
    /** {@code KeyEvent.KEYCODE_ENTER}. */
    public static final int KEYCODE_ENTER = 66;
    /** {@code KeyEvent.KEYCODE_SPACE}. */
    public static final int KEYCODE_SPACE = 62;
    /** {@code KeyEvent.KEYCODE_NUMPAD_ENTER}. */
    public static final int KEYCODE_NUMPAD_ENTER = 160;

    /**
     * 1.2 int12 (term12 N8): the find bar's buttons (case, previous / next, ✕ — not its text field) work from a hardware
     * keyboard. While focus sits on one of them, Enter, keypad Enter, Space and D-pad centre press it
     * ({@code performClick()}, on the first press; repeats and the release are swallowed) instead of being typed into the
     * shell by {@link #route}'s TO_TERMINAL branch. Everything else (Tab, arrows, letters, chords, system keys, a sheet /
     * dialog on top, the field itself) is decided exactly as before. Ctrl / Alt / Meta held: not a press (unchanged).
     *
     * @param inFindBar   the focused view is the find bar or inside it
     * @param focusOnTextEditor the focused view is a text field (the bar's query field keeps its own Enter)
     */
    public static boolean findBarPress(boolean systemKey, int keyCode, boolean ctrl, boolean alt, boolean meta,
                                       boolean overlayUp, boolean inFindBar, boolean focusOnTextEditor) {
        if (systemKey || overlayUp || !inFindBar || focusOnTextEditor || ctrl || alt || meta) return false;
        return keyCode == KEYCODE_ENTER || keyCode == KEYCODE_NUMPAD_ENTER || keyCode == KEYCODE_SPACE
            || keyCode == KEYCODE_DPAD_CENTER;
    }

    /**
     * 1.2.5 fix58 (C38 DC-10, emulator vc51): with focus on a find-bar button (case, previous / next, ✕ — not its field),
     * Tab / Shift+Tab and the arrows move focus between the bar's controls (Android focus navigation) instead of being
     * routed to the terminal, which handed them back to the field: ↑ / ↓ / ✕ were unreachable from a hardware keyboard.
     */
    public static boolean findBarNav(boolean systemKey, int keyCode, boolean ctrl, boolean alt, boolean meta,
                                     boolean overlayUp, boolean inFindBar, boolean focusOnTextEditor) {
        if (systemKey || overlayUp || !inFindBar || focusOnTextEditor || ctrl) return false;
        return isNavKey(keyCode, false, alt, meta);
    }

    /**
     * {@code KeyEvent.KEYCODE_ALT_LEFT} .. {@code KEYCODE_SHIFT_RIGHT} (57..60), CTRL_LEFT/RIGHT 113/114, META_LEFT/RIGHT
     * 117/118; 1.2.8 fix61 (rev-vc54b NIT-5): also SYM 63, NUM 78, FUNCTION 119, CAPS_LOCK 115, SCROLL_LOCK 116 and
     * NUM_LOCK 143 — the same set as the chord layer's {@code KC.isModifier} (ui/kit/Chords.kt). A bare Fn / lock key on a
     * find-bar button no longer takes the TO_TERMINAL branch either (it pulled focus to the terminal or, via the stray
     * route, to the field).
     */
    public static boolean isModifierKey(int keyCode) {
        return (keyCode >= 57 && keyCode <= 60) || keyCode == 113 || keyCode == 114 || keyCode == 117 || keyCode == 118
            || keyCode == 63 || keyCode == 78 || keyCode == 119 || keyCode == 115 || keyCode == 116 || keyCode == 143;
    }

    /**
     * 1.2.7 fix60 (rev-vc54 MUST-1): a bare modifier key (Shift / Ctrl / Alt / Meta press or release; since fix61 also Fn,
     * Sym, Num and the lock keys, {@link #isModifierKey}) while focus is on a find-bar button (or the bar itself — it isn't
     * focusable, so in practice a button; the field is excluded by {@code focusOnTextEditor}) is never routed to the terminal. Shift+Tab from the query field moved focus to ✕ and the Shift
     * release then arrived on ✕; {@link #route}'s TO_TERMINAL branch pulled focus to the terminal, so Shift+Tab looked
     * like it left the bar. true = let Android have it (a no-op for a modifier).
     */
    public static boolean findBarModifier(boolean systemKey, int keyCode, boolean overlayUp, boolean inFindBar,
                                          boolean focusOnTextEditor) {
        return !systemKey && !overlayUp && inFindBar && !focusOnTextEditor && isModifierKey(keyCode);
    }

    /**
     * 1.2.8 fix61 (C40 emu54 row 3): chrome mode entered from the find bar (Ctrl+Tab with focus on ✕, ↑ / ↓ or Aa) and
     * left by key (Esc / Ctrl+Tab / Ctrl+Shift+Tab): focus goes back to that bar control, not to the terminal. On vc54 it
     * landed on Aa (neither where the user was nor the terminal). Any other origin (the terminal, a state card), any
     * non-key exit (touch, a sheet, pause, the terminal stopping being ready), a closed bar or an origin that is gone /
     * hidden / not focusable: the old rule, the terminal.
     *
     * @param keyExit         the exit is Esc / the chord (EXIT_CHROME); since fix62 (rev-vc55 NIT-3) also a chord that
     *                        focused nothing (ChromeIme.EXIT_FAILED)
     * @param originInFindBar the view focused when chrome mode started is inside the (still open) find bar
     * @param originUsable    that view is still attached, shown and focusable
     */
    public static boolean chromeReturnToOrigin(boolean keyExit, boolean originInFindBar, boolean originUsable) {
        return keyExit && originInFindBar && originUsable;
    }

    /**
     * 1.2.9 fix64 (C42-B; emulator vc55 note: Ctrl+Shift+Tab from ✕ "entered chrome mode on ✕ itself, no visible move"):
     * which chrome control chrome mode starts on. Ctrl+Tab ({@code forward}) takes the first in order, Ctrl+Shift+Tab the
     * last — except when that control is the one the chord was pressed on ({@code originIndex}; ✕ is the last chrome
     * control while the find bar is open and the key bar hidden): then focus takes one more step in the same direction
     * (the second / second-to-last control), so the ring visibly moves, as it does for Ctrl+Tab. With one control there is
     * nowhere else to go, so it stays on it.
     *
     * @param size        number of chrome controls (in focus order)
     * @param forward     Ctrl+Tab (true) or Ctrl+Shift+Tab (false)
     * @param originIndex index of the control focused when the chord was pressed, or -1 (terminal / outside the chrome)
     * @return the index to focus, or -1 when there are no controls
     */
    public static int chromeEnterIndex(int size, boolean forward, int originIndex) {
        if (size <= 0) return -1;
        int i = forward ? 0 : size - 1;
        if (i == originIndex && size > 1) i = forward ? 1 : size - 2;
        return i;
    }

    /**
     * 1.2.8 fix62 (rev-vc55 SHOULD-4): the one-frame re-check after chrome mode returned to a find-bar control puts focus
     * back on it only when nothing anyone chose moved it: chrome mode still off, no sheet / dialog, the terminal ready,
     * <b>no key DOWN after the exit</b> (Esc then Tab within a frame is the user's move), focus not already on the origin,
     * the origin still attached and shown, and focus either dropped (nothing focused) or on another control of the bar.
     */
    public static boolean chromeReturnRecheck(boolean chromeModeOn, boolean overlayUp, boolean terminalReady,
            boolean keySinceExit, boolean focusOnOrigin, boolean originShown, boolean nothingFocused, boolean focusInBar) {
        if (chromeModeOn || overlayUp || !terminalReady || keySinceExit) return false;
        if (focusOnOrigin || !originShown) return false;
        return nothingFocused || focusInBar;
    }

    /**
     * 1.2.8 fix62 (rev-vc55 SHOULD-3 / NIT-1): the log line for each key exit of chrome mode (Esc / the chord / a chord
     * that focused nothing): "chrome/return reason=… origin=… toOrigin=… ok=… touch=… focus=… focused=…".
     * origin = the bar control chrome mode was entered from (none = the terminal / not the bar); toOrigin = the rule
     * chose the bar; ok = focus is back on it; focus / focused = where focus actually is after the exit.
     */
    public static String chromeReturnLine(String reason, String origin, boolean toOrigin, boolean ok, boolean touch,
            String focus, boolean focused) {
        return "chrome/return reason=" + reason + " origin=" + (origin == null ? "none" : origin) + " toOrigin=" + toOrigin
            + " ok=" + ok + " touch=" + touch + " focus=" + (focus == null ? "none" : focus) + " focused=" + focused;
    }

    /** 1.2.8 fix62 (rev-vc55 SHOULD-4): an identity for a key DOWN event, so pre-IME + normal dispatch count it once. */
    public static long keyDownSig(long downTime, long eventTime, int keyCode, int repeatCount) {
        return ((downTime * 31L + eventTime) * 1000003L) + keyCode * 131L + repeatCount;
    }

    /** App bar buttons and session chips may take keyboard focus only while the terminal isn't ready. */
    public static boolean chromeFocusable(boolean terminalReady) {
        return chromeFocusable(terminalReady, false);
    }

    /** ... or while the user moved focus out of the terminal with Ctrl+Tab (chrome mode). */
    public static boolean chromeFocusable(boolean terminalReady, boolean chromeMode) {
        return !terminalReady || chromeMode;
    }

    /** The key bar and suggestion row (inside the terminal screen) take keyboard focus only in chrome mode. */
    public static boolean termChromeFocusable(boolean terminalReady, boolean chromeMode) {
        return terminalReady && chromeMode;
    }

    /** The terminal is the window's default focus while it is ready. */
    public static boolean terminalFocusedByDefault(boolean terminalReady) {
        return terminalFocusedByDefault(terminalReady, false);
    }

    /** ... except in chrome mode, where it takes no focus at all (Tab / arrows can't fall back into it). */
    public static boolean terminalFocusedByDefault(boolean terminalReady, boolean chromeMode) {
        return terminalReady && !chromeMode;
    }

    /** Chrome mode only lasts while the terminal is ready and nothing is open over it. */
    public static boolean chromeModeHolds(boolean chromeMode, boolean terminalReady, boolean overlayUp) {
        return chromeMode && terminalReady && !overlayUp;
    }

    // ------------------------------------------------------------------ RC4-02: the keyboard reaches the state card

    /**
     * A focus-navigation key: Tab / Shift+Tab, the four arrows, or the Ctrl+Tab chord (no Alt / Meta). These move
     * keyboard focus from the terminal to a state card ({@link #cardRoute}); typing keys never do.
     */
    public static boolean isNavKey(int keyCode, boolean ctrl, boolean alt, boolean meta) {
        if (alt || meta) return false;
        if (keyCode == KEYCODE_TAB) return true; // with or without Shift / Ctrl
        if (ctrl) return false;
        return keyCode == KEYCODE_DPAD_UP || keyCode == KEYCODE_DPAD_DOWN || keyCode == KEYCODE_DPAD_LEFT
            || keyCode == KEYCODE_DPAD_RIGHT;
    }

    /**
     * RC4-02 (fix5): where a key goes while the terminal is NOT ready and a state card is over it (connecting cover,
     * ended / failed / cancelled card). The termux TerminalView eats every key (its onKeyDown returns true), so with focus
     * left on it Tab, arrows and Enter never reached the card's buttons or the app bar. The terminal stays focusable there
     * (long-press word selection needs {@code requestFocus()} to succeed, F4-NIT-8) but takes no part in keyboard
     * navigation; this decides the keys that still land on it.
     * <ul>
     *   <li>The rest of a key this routing already claimed (its auto-repeat and release): {@link #CONSUME}.</li>
     *   <li>System keys, no card, or a sheet / dialog open: {@link #DEFAULT} (Stage's own guard applies).</li>
     *   <li>Focus on the terminal or nowhere: a navigation key ({@link #isNavKey}) moves focus to the card's main
     *       control ({@link #TO_CARD}, the key is swallowed); every other key keeps the normal path, where the dead
     *       terminal swallows it, so typing never presses a card button or Back by accident (RC3-02).</li>
     *   <li>Focus on a card button or the app bar: a key pressed before the card appeared, or within
     *       {@link #CARD_KEY_GRACE_MS} of it (typed ahead: nobody reacts to a new card that fast), is {@link #CONSUME}d
     *       with its repeats and release, e.g. the Enter that ran {@code exit}, so it can't press the button focus just
     *       moved to; anything pressed later is normal navigation / press ({@link #DEFAULT}).</li>
     * </ul>
     *
     * @param navKey          {@link #isNavKey}
     * @param cardUp          a state card is shown (the terminal isn't ready)
     * @param focusOnTerminal the terminal view holds focus
     * @param focusNowhere    nothing in the window holds focus
     * @param downTime        {@code KeyEvent.getDownTime()} (uptime ms of the first press)
     * @param cardShownAt     uptime ms when the current card (this kind, this session) first appeared
     * @param claimed         this key code was claimed by {@link #TO_CARD} and its release hasn't come yet
     * @return {@link #DEFAULT}, {@link #TO_CARD} or {@link #CONSUME}
     */
    public static int cardRoute(boolean systemKey, boolean navKey, boolean cardUp, boolean overlayUp,
                                boolean focusOnTerminal, boolean focusNowhere, boolean down, int repeat, long downTime,
                                long cardShownAt, boolean claimed) {
        boolean first = down && repeat == 0;
        if (claimed && !first) return CONSUME;
        if (systemKey || !cardUp || overlayUp) return DEFAULT;
        if (focusOnTerminal || focusNowhere) {
            if (!navKey) return DEFAULT;
            return first ? TO_CARD : CONSUME;
        }
        if (downTime < cardShownAt + CARD_KEY_GRACE_MS) return CONSUME;
        return DEFAULT;
    }

    /** Keys pressed within this many ms after a state card appeared count as typed ahead ({@link #cardRoute}). */
    public static final long CARD_KEY_GRACE_MS = 150L;

    /**
     * RC4-02: an "act" card (ended / failed / cancelled: its primary is Reconnect / Try again / Edit host / Sign in)
     * takes keyboard focus on its primary when it first appears, unless the window is in touch mode (then nothing
     * moves; a later navigation key does it) or a sheet / dialog is open. "Park" cards (connecting, no session, host
     * key changed) never take focus by themselves: their first control is Cancel / Go to Hosts / the host-key stop,
     * which a key typed ahead must not press.
     */
    public static boolean cardTakesFocus(boolean actCard, boolean newCard, boolean touchMode, boolean overlayUp) {
        return actCard && newCard && !touchMode && !overlayUp;
    }

    /**
     * Default focus with a state card up: an act card's primary is the default (see {@link #cardTakesFocus}); under a
     * park card the terminal stays the default, so a key that ends touch mode lands on the (dead, key-swallowing)
     * terminal instead of the app bar's Back or the card's Cancel.
     */
    public static boolean terminalFocusedByDefault(boolean terminalReady, boolean chromeMode, boolean parkCard) {
        return terminalFocusedByDefault(terminalReady, chromeMode) || (!terminalReady && parkCard);
    }
}

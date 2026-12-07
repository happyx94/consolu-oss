package com.lulabs.consolu.term;

/**
 * Lu Labs (Consolu) fix8b-ime (OBS-B): the soft keyboard across a keyboard trip into the workspace chrome (chrome mode,
 * {@link KeyRouting} / {@link KeyFocus}), and a safety net for a system Back that reaches the workspace Activity while the
 * keyboard is still up. Pure Java, no Android types: ui/workspace/WorkspaceActivity.kt applies the decisions;
 * ChromeImeTest replays them against a model of the platform behaviour the emulator logged.
 *
 * <h3>Why (emu-rc6-01 OBS-B, emulator, RC6 vc6, logcat L6)</h3>
 * With the keyboard up, Back normally goes to the input method's own back callback and only hides the keyboard. After a
 * chrome-mode round trip with the keyboard left on screen (Ctrl+Tab: focus to the app bar's Back, a view that isn't a text
 * editor; Ctrl+Tab again: focus back on the terminal) the next Back went to the Activity's default callback and closed the
 * workspace. The log shows the input method's back callback unregistered at the moment focus left the terminal, nothing
 * registering it again when focus came back (the keyboard window never hid, so it never ran a fresh show), and a later hide
 * request failing with no served view. Once the soft keyboard and the terminal's input connection disagree, Back is lost.
 *
 * <h3>Rules</h3>
 * <ul>
 *   <li>Entering chrome mode by key hides a visible soft keyboard ({@link #hideOnEnter}) while the terminal still has focus
 *       (so the hide request is served by the terminal's own connection), and remembers that it was up
 *       ({@link #rememberOnEnter}). Chrome mode is driven by a keyboard; the soft keyboard isn't needed there, and with it
 *       gone no focus move can leave it bound to a stale connection.</li>
 *   <li>Leaving chrome mode back to the terminal by key ({@link #EXIT_KEY}: Esc / Ctrl+Tab / Ctrl+Shift+Tab) re-shows it,
 *       only if it was up before, through the terminal's own show path (focus + showSoftInput: a fresh show, so the input
 *       method serves the terminal again and registers its back callback anew). A chord that found nothing to focus
 *       ({@link #EXIT_FAILED}) from the terminal puts it back too: nothing visible happened. 1.2.8 fix63 (rev-vc55b
 *       NIT-3): pressed on a find-bar control (focus stays there, fix61 / fix62), the workspace reports it as
 *       {@link #EXIT_FOCUS} instead, so a keyboard hidden on entry stays hidden (the keyboard toggle / a tap brings it
 *       back); the same holds for every key exit that returns to a bar control. Every other end of chrome mode forgets it
 *       ({@link #reshowOnExit}): a touch (the tap decides; a tap on the terminal opens the keyboard itself), a sheet or
 *       dialog, the screen pausing, focus reaching the terminal another way (a key-bar key, a suggestion, the keyboard
 *       toggle, which opens it itself), the terminal no longer being ready.</li>
 *   <li>The re-show is posted one turn so the input start that follows focus reaching the terminal runs first, and is
 *       dropped if the state changed meanwhile ({@link #reshowStillWanted}).</li>
 *   <li>Safety net ({@link #backAtActivity}): every Back that neither the input method nor the workspace's own handlers take
 *       ends in the Activity's default handling (the workspace's {@code finishAfterTransition}; its own exits call
 *       {@code finish()}). If the window insets still say the keyboard is visible there, the input method lost its back
 *       callback: hide the keyboard and stay. If a second Back comes while it is still visible after that hide
 *       ({@link #hidePendingAfterLayout}), the hide didn't take: leave, never trap the user on the screen.</li>
 * </ul>
 * Diagnostics: {@link #imeLine} builds the one-line {@code ConsoluKeys} record per hide / re-show / Back decision (no text,
 * no characters, no host or user names).
 */
public final class ChromeIme {

    private ChromeIme() {
    }

    /** Esc / Ctrl+Tab / Ctrl+Shift+Tab in chrome mode ({@link KeyRouting#EXIT_CHROME}): focus back on the terminal by key. */
    public static final int EXIT_KEY = 1;
    /** The chord found no chrome control to focus: chrome mode ended at once. */
    public static final int EXIT_FAILED = 2;
    /** A touch DOWN in the workspace window, or the window entering touch mode (a touch elsewhere). */
    public static final int EXIT_TOUCH = 3;
    /** A sheet / dialog opened over the workspace. */
    public static final int EXIT_OVERLAY = 4;
    /** The workspace paused (another screen, recents, screen off). */
    public static final int EXIT_PAUSE = 5;
    /** Focus reached the terminal by another route: a key-bar key, a suggestion, the keyboard toggle. */
    public static final int EXIT_FOCUS = 6;
    /** The terminal stopped being ready (the session ended, or Ctrl+PgDn selected one that isn't connected). */
    public static final int EXIT_NOT_READY = 7;

    /** Entering chrome mode by key: hide the soft keyboard? Exactly when it is on screen. */
    public static boolean hideOnEnter(boolean imeVisible) {
        return imeVisible;
    }

    /**
     * What the workspace remembers after a chrome entry: the keyboard was up and hidden for chrome mode. An entry while
     * chrome mode is already on (not a KeyRouting path today; defensive) keeps an earlier memory, since the keyboard it
     * hid is still hidden.
     */
    public static boolean rememberOnEnter(boolean alreadyChrome, boolean remembered, boolean imeVisible) {
        return (alreadyChrome && remembered) || imeVisible;
    }

    /**
     * Chrome mode ended for {@code reason}: re-show the soft keyboard? Only when it was hidden for this chrome mode, the
     * terminal is ready to type into, and the exit was the keyboard's own way back ({@link #EXIT_KEY}) or the chord did
     * nothing ({@link #EXIT_FAILED}). (A key exit that lands back on a find-bar control is passed in as
     * {@link #EXIT_FOCUS} by the workspace, so it never re-shows there.)
     */
    public static boolean reshowOnExit(int reason, boolean hidOnEnter, boolean terminalReady) {
        if (!hidOnEnter || !terminalReady) return false;
        return reason == EXIT_KEY || reason == EXIT_FAILED;
    }

    /**
     * The posted re-show, when it runs: still on screen and resumed, chrome mode not re-entered, the terminal still ready,
     * no sheet / dialog opened meanwhile. (Not gated on the keyboard's visibility: a hide still animating reads as visible,
     * and showing a shown keyboard is harmless.)
     */
    public static boolean reshowStillWanted(boolean resumed, boolean chromeMode, boolean terminalReady, boolean overlayOpen) {
        return resumed && !chromeMode && terminalReady && !overlayOpen;
    }

    /** {@link #backAtActivity}: the Activity's default Back handling goes ahead (the workspace closes). */
    public static final int BACK_LEAVE = 0;
    /** {@link #backAtActivity}: hide the keyboard and stay. */
    public static final int BACK_HIDE_IME = 1;

    /**
     * A system Back reached the Activity's default handling (nothing above took it). {@code imeVisible} = the window insets
     * say the soft keyboard is on screen; {@code hidePending} = this safety net already hid it and the keyboard hasn't been
     * seen gone since.
     */
    public static int backAtActivity(boolean imeVisible, boolean hidePending) {
        return imeVisible && !hidePending ? BACK_HIDE_IME : BACK_LEAVE;
    }

    /** After a layout pass: the net's hide is still pending only while the keyboard is still visible. */
    public static boolean hidePendingAfterLayout(boolean pending, boolean imeVisible) {
        return pending && imeVisible;
    }

    // ------------------------------------------------------------------------------------------ diagnostics (ConsoluKeys)

    /** An exit reason's name for the log. */
    public static String reasonName(int reason) {
        switch (reason) {
            case EXIT_KEY:
                return "key";
            case EXIT_FAILED:
                return "failed";
            case EXIT_TOUCH:
                return "touch";
            case EXIT_OVERLAY:
                return "sheet";
            case EXIT_PAUSE:
                return "pause";
            case EXIT_FOCUS:
                return "focus";
            case EXIT_NOT_READY:
                return "not-ready";
            default:
                return "r" + reason;
        }
    }

    /** Enter decision: HIDE (keyboard up) / KEEP (keyboard down). */
    public static String enterDecision(boolean imeVisible) {
        return hideOnEnter(imeVisible) ? "HIDE" : "KEEP";
    }

    /** Exit decision: RESHOW, FORGET (it was hidden, this exit doesn't bring it back) or NONE (nothing was hidden). */
    public static String exitDecision(int reason, boolean hidOnEnter, boolean terminalReady) {
        if (!hidOnEnter) return "NONE";
        return reshowOnExit(reason, true, terminalReady) ? "RESHOW" : "FORGET";
    }

    /** Back-net decision: HIDE_STAY / LEAVE. */
    public static String backDecision(int decision) {
        return decision == BACK_HIDE_IME ? "HIDE_STAY" : "LEAVE";
    }

    /**
     * One log line: {@code ime <phase> <cause> ime=<up|down> hid=<y|n> -> <DECISION> res=<ok|FAIL|->}. {@code phase} is
     * enter / exit / reshow / back; {@code cause} a chord name ({@link KeyFocus#chordName}), an exit {@link #reasonName} or
     * "Back"; {@code remembered} = the keyboard was hidden for chrome mode (for back: the net's hide is pending);
     * {@code result} the platform call's boolean (hideSoftInputFromWindow / showSoftInput), null when nothing was called.
     */
    public static String imeLine(String phase, String cause, boolean imeVisible, boolean remembered, String decision,
                                 Boolean result) {
        StringBuilder b = new StringBuilder(64);
        b.append("ime ").append(phase).append(' ').append(cause);
        b.append(" ime=").append(imeVisible ? "up" : "down");
        b.append(" hid=").append(remembered ? 'y' : 'n');
        b.append(" -> ").append(decision);
        b.append(" res=").append(result == null ? "-" : (result ? "ok" : "FAIL"));
        return b.toString();
    }
}

package com.lulabs.consolu.term;

/**
 * Lu Labs (Consolu) fix9-bind (RC7-E02): terminal input reaches only the session the host selected. Pure Java, no Android
 * types: {@link TerminalScreen} (and through it termux's {@code TerminalView}) applies the decisions; InputGateTest replays
 * them against a model of the workspace's session binding.
 *
 * <h3>Why (emu-rc7 RC7-E02, emulator, RC7 vc7, 2/2)</h3>
 * The workspace (ui/workspace/WorkspaceActivity.kt) has ONE terminal screen and selects a session in it only when that
 * session has a terminal ({@code sync()}: {@code selectSession(currentId)} if it is shown). A session without one (failed
 * before a shell, connecting, connected before the shell opened, reconnecting without a terminal) shows a state card, and
 * the screen's current session and its TerminalView stayed on the session shown before. The card design assumed the terminal
 * behind it was dead and swallowed keys (KeyRouting.cardRoute), but it was the previous session's live terminal: a hardware
 * key typed on a failed session's card ran into that other session's shell ({@code x}, {@code y} on A's prompt), and the
 * focused view's accessibility text was the other session's transcript. The same door was open to the soft keyboard, the key
 * bar, the suggestion / snippet chips, paste, Back-as-Esc, mouse wheel reports and a fling still running from before.
 *
 * <h3>Rules</h3>
 * <ul>
 *   <li>The host names its selected session with {@code TerminalScreen.setInputTarget(id)} (the workspace does it on every
 *       {@code sync()}, null = no session). The gate is {@link #open} only while the screen's current session IS that one.
 *       While it is closed every input path drops its bytes: hardware keys, IME commit / composing text, key bar keys,
 *       suggestion and snippet chips, paste (also one confirmed later, {@link #deliverDeferred}), text sent by the host,
 *       mouse and wheel reports, a fling's scroll reports, two-finger scrollback keys. Nothing is queued for later.</li>
 *   <li>A host that never sets a target (term/UiBinding) keeps the old behaviour: input goes to the screen's current
 *       session. With no current session the gate is closed in both modes (a removed session the view still showed can't
 *       receive keys either).</li>
 *   <li>Keys that aren't the terminal's keep their way: the workspace decides its chords (Ctrl+Tab / Ctrl+Shift+Tab,
 *       Ctrl+PgDn / Ctrl+PgUp, Esc in chrome mode) and card navigation before the terminal sees a key, so the gate never sees
 *       them. A key that does reach the closed terminal is swallowed, except system keys (Back, volume, media), which go on
 *       to the platform ({@link #consumeKeyWhileClosed}); Back is never mapped to Esc while closed ({@link #backIsEscape}).
 *       The terminal view keeps focus and focusability (RC4-02 parks focus on it under park cards).</li>
 *   <li>While closed the view shows no transcript to accessibility ({@link #exposesTranscript}): a neutral "Terminal"
 *       description, not refreshed by the other session's output; the composing-text bubble is hidden.</li>
 *   <li>Opening (the host selects a session that has its terminal on screen) restores input at once: the first key goes to
 *       the selected session. Closing aborts a running fling and a half-typed dead-key accent, and a touch gesture that was
 *       going to the terminal gets one CANCEL ({@link #touch}).</li>
 * </ul>
 * Diagnostics: {@link #transitionLine} / {@link #dropLine} build the {@code ConsoluKeys} records (no characters, no key
 * codes, no session ids, no host or user names).
 */
public final class InputGate {

    private InputGate() {
    }

    /**
     * Whether input may reach the screen's current session.
     *
     * @param targetSet the host called setInputTarget at least once (false = follow mode: the current session takes input)
     * @param targetId  the host's selected session id (may be null: nothing selected)
     * @param currentId the screen's current session id (null = no session in the screen)
     */
    public static boolean open(boolean targetSet, String targetId, String currentId) {
        if (currentId == null) return false;
        return !targetSet || currentId.equals(targetId);
    }

    /** No change. */
    public static final int STAY = 0;
    /** Open → closed: block the view, neutral accessibility text, hide the composing bubble, cancel a live touch. */
    public static final int CLOSE = 1;
    /** Closed → open: unblock the view and refresh it (its accessibility text follows the session again). */
    public static final int OPEN = 2;

    public static int transition(boolean wasOpen, boolean nowOpen) {
        if (wasOpen == nowOpen) return STAY;
        return nowOpen ? OPEN : CLOSE;
    }

    /**
     * termux {@code TerminalViewClient.onKeyDown} while closed: true = consumed (nothing written, no shortcut run). System
     * keys return false so termux hands them to the platform (Back leaves / hides the keyboard, volume works).
     */
    public static boolean consumeKeyWhileClosed(boolean systemKey) {
        return !systemKey;
    }

    /** Back mapped to Esc (the "Back key sends Esc" setting) only while open: closed, there is no shell to send it to. */
    public static boolean backIsEscape(boolean setting, boolean open) {
        return setting && open;
    }

    /** The terminal view's accessibility text is the visible transcript only while open; closed it is neutral. */
    public static boolean exposesTranscript(boolean open) {
        return open;
    }

    /** The IME's composing text is drawn at the cursor only while open. */
    public static boolean showsComposing(boolean open, boolean hasText) {
        return open && hasText;
    }

    /**
     * A paste the host confirms later (multi-line paste sheet): delivered only to the session it was started on, and only if
     * that session is still the screen's current one and the gate is open at confirm time.
     */
    public static boolean deliverDeferred(String startedOnId, String currentId, boolean open) {
        return open && startedOnId != null && startedOnId.equals(currentId);
    }

    /** {@code android.view.MotionEvent.ACTION_DOWN} / UP / CANCEL (InputGateTest pins them to android.jar). */
    public static final int ACTION_DOWN = 0;
    public static final int ACTION_UP = 1;
    public static final int ACTION_CANCEL = 3;

    /** Dispatch the touch event to the terminal view as usual. */
    public static final int TOUCH_DISPATCH = 0;
    /** Don't dispatch it (closed, no gesture under way). */
    public static final int TOUCH_DROP = 1;
    /** Closed while a gesture was going to the terminal: dispatch one ACTION_CANCEL instead, then drop the rest. */
    public static final int TOUCH_CANCEL = 2;

    /**
     * The terminal frame's touch dispatch. (The workspace's opaque card already takes every touch while closed; this keeps
     * a touch that started before the gate closed, or a host without such a cover, away from the other session.)
     *
     * @param gestureLive a gesture's DOWN was dispatched to the terminal and its UP / CANCEL hasn't been
     */
    public static int touch(boolean open, boolean gestureLive) {
        if (open) return TOUCH_DISPATCH;
        return gestureLive ? TOUCH_CANCEL : TOUCH_DROP;
    }

    /** Whether a gesture is going to the terminal after this event and decision. */
    public static boolean gestureLiveAfter(int decision, int actionMasked, boolean wasLive) {
        if (decision != TOUCH_DISPATCH) return false;
        if (actionMasked == ACTION_DOWN) return true;
        if (actionMasked == ACTION_UP || actionMasked == ACTION_CANCEL) return false;
        return wasLive;
    }

    /** Generic motion (mouse wheel) reaches the terminal view only while open. */
    public static boolean dispatchGenericMotion(boolean open) {
        return open;
    }

    /** Input kinds for {@link #dropLine}. */
    public static final String KIND_KEY = "key";
    public static final String KIND_IME = "ime";
    public static final String KIND_KEYBAR = "keybar";
    public static final String KIND_CHIP = "chip";
    public static final String KIND_PASTE = "paste";
    public static final String KIND_TEXT = "text";
    public static final String KIND_SCROLL = "scroll";

    /** Count a drop for the log: a key's auto-repeat isn't logged (one line per press). */
    public static boolean logsDrop(String kind, int repeat) {
        return !(KIND_KEY.equals(kind) && repeat > 0);
    }

    /**
     * {@code gate close cur=other|none} / {@code gate open dropped=N} (N = inputs dropped while it was closed).
     *
     * @param hasCurrent the screen has a current session (it is just not the selected one)
     */
    public static String transitionLine(int transition, boolean hasCurrent, int dropped) {
        if (transition == CLOSE) return "gate close cur=" + (hasCurrent ? "other" : "none");
        if (transition == OPEN) return "gate open dropped=" + dropped;
        return "gate stay";
    }

    /** {@code gate drop <kind> n=<count since it closed>}. */
    public static String dropLine(String kind, int count) {
        return "gate drop " + kind + " n=" + count;
    }
}

package com.lulabs.consolu.term;

import java.util.ArrayList;
import java.util.List;

/**
 * Lu Labs (Consolu) fix8-keys (RC6-01): keyboard focus moves the workspace makes by a chord (Ctrl+Tab / Ctrl+Shift+Tab into
 * the chrome, a navigation key onto a state card) must work <b>without leaving touch mode</b>, and a touch must end them
 * before the touched view sees the tap. Pure Java, no Android types: the workspace (ui/workspace/WorkspaceActivity.kt)
 * applies the decisions to its views; KeyFocusTest covers them against a model of Android's focus rules.
 *
 * <h3>Why (RC6-01 device record, Xiaomi 14)</h3>
 * After a tap on the terminal every Ctrl+Tab was eaten until a plain Tab or a typing key left touch mode. A modifier chord
 * never leaves touch mode (ViewRootImpl leaves it only for a modifier-free navigation key or a key that types a character),
 * and in touch mode Android's {@code View.addFocusables(list, direction)} lists only views that are focusable in touch mode,
 * and {@code requestFocus()} fails on any other view. No chrome control was, so the workspace's target list was empty and
 * chrome mode ended at once. fix7-ws's {@code requestFocusFromTouch()} was never reached on that path, and it would have
 * depended on the window manager agreeing to leave touch mode (Android 13+ routes that through the input dispatcher).
 *
 * <h3>Rules</h3>
 * <ul>
 *   <li>Targets are collected from every focusable control ({@link #collectAllFocusables}: {@code FOCUSABLES_ALL}), never
 *       from the touch-mode filtered list.</li>
 *   <li>While chrome mode is on, the chrome controls (app bar, session chips, suggestion row, key bar) are focusable in touch
 *       mode as well as focusable, so a plain {@code requestFocus()} works whether or not the window is in touch mode. The
 *       workspace grants that with a {@link Grant} and restores exactly the views it changed when chrome mode ends, by any
 *       route: a chrome control left focusable in touch mode outside chrome mode would take a tap as focus (two taps to
 *       press it).</li>
 *   <li>The same for a state card the keyboard reaches ({@code TO_CARD}): its controls are focusable in touch mode only while
 *       the keyboard drives the card; a touch, the card closing, or chrome mode starting restore them.</li>
 *   <li>A touch DOWN anywhere in the workspace window ends chrome mode and releases the card grant <b>before</b> the touched
 *       view handles it ({@link #onTouch}), so one tap still clicks.</li>
 *   <li>The touch-mode listener still ends chrome mode when the window enters touch mode (a touch elsewhere, e.g. on the
 *       IME), but not for a touch-mode-entered callback right after the chord that started chrome mode with no touch in
 *       between ({@link #touchModeEndsChrome}): that can only be a stale echo of the platform's own touch-mode state.</li>
 *   <li>A plain Tab / arrow in chrome mode may leave touch mode (Android's own rule); that never ends chrome mode (only
 *       entering touch mode can) and never moves focus by itself (a view already has focus, so ViewRootImpl keeps it).</li>
 * </ul>
 * Diagnostics: {@link #diagLine} / {@link #diagFocusLine} build the one-line {@code ConsoluKeys} log records the workspace
 * writes for chord decisions only (never a key that goes to the shell, never a character, no host or user names).
 */
public final class KeyFocus {

    private KeyFocus() {
    }

    /** {@code android.view.MotionEvent.ACTION_DOWN} (KeyFocusTest checks the value against android.jar). */
    public static final int ACTION_DOWN = 0;

    /** {@code android.view.View.FOCUSABLES_ALL} / {@code FOCUSABLES_TOUCH_MODE} (checked against android.jar too). */
    public static final int FOCUSABLES_ALL = 0;
    public static final int FOCUSABLES_TOUCH_MODE = 1;

    /**
     * The {@code focusableMode} the workspace passes to {@code addFocusables(list, direction, mode)} for chord targets:
     * always {@link #FOCUSABLES_ALL}, whatever the window's touch mode (the 2-argument overload filters to
     * focusable-in-touch-mode views in touch mode: RC6-01).
     */
    public static int collectAllFocusables(boolean touchMode) {
        return FOCUSABLES_ALL;
    }

    /** {@link #onTouch} result bits. */
    public static final int TOUCH_NONE = 0;
    /** End chrome mode (focus is not moved to the terminal first: the touch decides where it goes). */
    public static final int TOUCH_EXIT_CHROME = 1;
    /** Release the card controls' focusable-in-touch-mode grant. */
    public static final int TOUCH_RELEASE_CARD = 2;

    /**
     * What a touch event does to keyboard-driven focus, decided in the Activity's {@code dispatchTouchEvent} before the
     * view tree sees the event. Only ACTION_DOWN acts (the start of every gesture); later events of the gesture never do.
     *
     * @param actionMasked {@code MotionEvent.getActionMasked()}
     * @param chromeMode   chrome mode is on
     * @param cardGranted  the card's controls hold a focusable-in-touch-mode grant ({@link Grant#isEmpty} false)
     */
    public static int onTouch(int actionMasked, boolean chromeMode, boolean cardGranted) {
        if (actionMasked != ACTION_DOWN) return TOUCH_NONE;
        return (chromeMode ? TOUCH_EXIT_CHROME : 0) | (cardGranted ? TOUCH_RELEASE_CARD : 0);
    }

    /** A touch-mode-entered callback this soon after the chord that started chrome mode (no touch between) is an echo. */
    public static final long TOUCH_MODE_ECHO_MS = 400L;

    /**
     * The workspace's {@code OnTouchModeChangeListener}: does this change end chrome mode?
     *
     * @param inTouch           the window entered touch mode (false = left it, e.g. a plain Tab in chrome mode: never ends it)
     * @param chromeMode        chrome mode is on
     * @param touchSinceChrome  a touch DOWN reached the workspace window since chrome mode started (its own exit ran)
     * @param nowMs             uptime ms now
     * @param chromeStartedAtMs uptime ms of the chord that started chrome mode
     */
    public static boolean touchModeEndsChrome(boolean inTouch, boolean chromeMode, boolean touchSinceChrome, long nowMs,
                                              long chromeStartedAtMs) {
        if (!inTouch || !chromeMode) return false;
        if (touchSinceChrome) return true;
        return nowMs - chromeStartedAtMs >= TOUCH_MODE_ECHO_MS;
    }

    /** View access for {@link Grant}: the workspace adapts {@code android.view.View}; tests use a model. */
    public interface Access<V> {
        boolean isFocusableInTouchMode(V v);

        void setFocusableInTouchMode(V v, boolean on);
    }

    /**
     * The set of views this workspace made focusable in touch mode (chrome mode, or a keyboard-driven card). Only views that
     * weren't already are changed and recorded, so a view the app made focusable in touch mode on purpose (the terminal)
     * keeps it, and {@link #release} restores exactly the recorded ones. Identity-based; idempotent.
     */
    public static final class Grant<V> {
        private final ArrayList<V> mine = new ArrayList<>();

        /** Grants every candidate that isn't focusable in touch mode yet; returns how many changed. */
        public int grant(Iterable<? extends V> candidates, Access<V> a) {
            int n = 0;
            for (V v : candidates) {
                if (v == null || holds(v) || a.isFocusableInTouchMode(v)) continue;
                a.setFocusableInTouchMode(v, true);
                mine.add(v);
                n++;
            }
            return n;
        }

        /** Restores every recorded view (not focusable in touch mode) and forgets them; returns how many. */
        public int release(Access<V> a) {
            int n = mine.size();
            for (V v : mine) a.setFocusableInTouchMode(v, false);
            mine.clear();
            return n;
        }

        public boolean holds(V v) {
            for (V m : mine) if (m == v) return true;
            return false;
        }

        public boolean isEmpty() {
            return mine.isEmpty();
        }

        public int size() {
            return mine.size();
        }

        public List<V> views() {
            return new ArrayList<>(mine);
        }
    }

    /**
     * The release of a key press the workspace handled (Ctrl+Tab, Esc in chrome mode, Ctrl+PageUp/Down, a navigation key
     * moved to a card): it is swallowed, never typed, and when the press was claimed before the IME
     * ({@link KeyRouting#preImeClaims}) its release is claimed there too. Replaces the workspace's
     * {@code swallowUpKey} / {@code swallowUpPreIme} pair (same behaviour, now JVM-tested).
     */
    public static final class UpLatch {
        /** {@code KeyEvent.KEYCODE_UNKNOWN}: nothing armed. */
        public static final int NONE = 0;
        private int key = NONE;
        private boolean preIme;

        /** A handled press of {@code keyCode}: its release belongs to the workspace. */
        public void arm(int keyCode) {
            key = keyCode;
        }

        /** After a press the routing consumed: was it consumed in the pre-IME pass (and armed for this key)? */
        public void afterHandledDown(int keyCode, boolean preImePass) {
            preIme = preImePass && key != NONE && key == keyCode;
        }

        /** The pre-IME pass claims this release ({@link KeyRouting#preImeClaims}'s {@code releaseClaimed}). */
        public boolean claimedPreIme(int keyCode) {
            return preIme && key != NONE && keyCode == key;
        }

        /** This key code is armed (its repeats / release still belong to a handled press: cardRoute's {@code claimed}). */
        public boolean holds(int keyCode) {
            return key != NONE && keyCode == key;
        }

        /**
         * 1.2.8 fix63 (rev-vc55b SHOULD-1): a DOWN of {@code keyCode} reaching the workspace routing. An auto-repeat
         * ({@code repeat > 0}) of the armed key still belongs to the handled press: swallow it (true), so a held Esc after
         * chrome mode returned to a find-bar control never types ESC into the shell nor pulls focus to the terminal (the
         * same rule as {@link KeyRouting#cardRoute}'s {@code claimed}). A fresh press ({@code repeat == 0}) of the armed key
         * means the earlier release never reached the workspace (the window lost focus, the screen paused): the stale arm
         * is dropped (false), so this press's own repeats and release go where the press goes.
         */
        public boolean swallowDown(int keyCode, int repeat) {
            if (key == NONE || keyCode != key) return false;
            if (repeat > 0) return true;
            key = NONE;
            preIme = false;
            return false;
        }

        /** A release: swallow it (true) if armed for this key, and disarm. */
        public boolean takeUp(int keyCode) {
            if (key == NONE || keyCode != key) return false;
            key = NONE;
            preIme = false;
            return true;
        }

        public int armed() {
            return key;
        }
    }

    // ------------------------------------------------------------------------------------------ diagnostics (ConsoluKeys)

    /** Log tag of the workspace's chord diagnostics. */
    public static final String LOG_TAG = "ConsoluKeys";

    /** The chord's name for the log: only the app's own chords and Esc; anything else is never logged. */
    public static String chordName(int kind) {
        switch (kind) {
            case KeyRouting.KIND_CHROME_FORWARD:
                return "Ctrl+Tab";
            case KeyRouting.KIND_CHROME_BACK:
                return "Ctrl+Shift+Tab";
            case KeyRouting.KIND_ESCAPE:
                return "Esc";
            case KeyRouting.KIND_SESSION_NEXT:
                return "Ctrl+PgDn";
            case KeyRouting.KIND_SESSION_PREV:
                return "Ctrl+PgUp";
            default:
                return null;
        }
    }

    /** A {@link KeyRouting} decision's name for the log. */
    public static String decisionName(int decision) {
        switch (decision) {
            case KeyRouting.DEFAULT:
                return "DEFAULT";
            case KeyRouting.TO_TERMINAL:
                return "TO_TERMINAL";
            case KeyRouting.ENTER_CHROME:
                return "ENTER_CHROME";
            case KeyRouting.ENTER_CHROME_BACK:
                return "ENTER_CHROME_BACK";
            case KeyRouting.EXIT_CHROME:
                return "EXIT_CHROME";
            case KeyRouting.CONSUME:
                return "CONSUME";
            case KeyRouting.TO_CARD:
                return "TO_CARD";
            case KeyRouting.SESSION_NEXT:
                return "SESSION_NEXT";
            case KeyRouting.SESSION_PREV:
                return "SESSION_PREV";
            default:
                return "D" + decision;
        }
    }

    /**
     * Whether a key decision is logged: the first press of a chord whose decision is the workspace's own (enter / exit
     * chrome, session switch or its swallow, to card). Never a repeat or release, never a key that goes to the shell
     * (DEFAULT / TO_TERMINAL), never a key without a {@link #chordName} (plain Tab / arrows to a card are logged by
     * {@link #logsCardKey} instead, without the key).
     */
    public static boolean logsKey(int kind, int decision, boolean down, int repeat) {
        if (!down || repeat > 0 || chordName(kind) == null) return false;
        return decision != KeyRouting.DEFAULT && decision != KeyRouting.TO_TERMINAL;
    }

    /** A navigation key moved to a state card (TO_CARD, first press): logged as "nav" (the dead terminal never gets it). */
    public static boolean logsCardKey(int decision, boolean down, int repeat) {
        return decision == KeyRouting.TO_CARD && down && repeat == 0;
    }

    /**
     * One log line: {@code <path> <chord> -> <decision> touch=<before>><after> target=<role>/<class>#<id> focus=<ok>}.
     * {@code path} is chrome / card / session / touch / tmode; {@code chord} a {@link #chordName} or "nav" / "down";
     * {@code target} the view's role in the workspace (bar, chip, sugg, keybar, card, term, other) plus its class and id;
     * {@code focusOk} the {@code requestFocus()} result, null when nothing was focused.
     */
    public static String diagLine(String path, String chord, String decision, boolean touchBefore, boolean touchAfter,
                                  String target, Boolean focusOk, int granted) {
        StringBuilder b = new StringBuilder(96);
        b.append(path).append(' ').append(chord).append(" -> ").append(decision);
        b.append(" touch=").append(touchBefore ? 'T' : 'K').append('>').append(touchAfter ? 'T' : 'K');
        b.append(" target=").append(target == null ? "none" : target);
        b.append(" focus=").append(focusOk == null ? "-" : (focusOk ? "ok" : "FAIL"));
        if (granted >= 0) b.append(" fitm=").append(granted);
        return b.toString();
    }

    /** The follow-up line one frame later: where focus really is, touch mode and chrome mode then. */
    public static String diagFocusLine(String path, String chord, String focused, boolean touchMode, boolean chromeMode) {
        return path + ' ' + chord + " +1f focused=" + (focused == null ? "none" : focused) + " touch="
            + (touchMode ? 'T' : 'K') + " chrome=" + (chromeMode ? "on" : "off");
    }
}

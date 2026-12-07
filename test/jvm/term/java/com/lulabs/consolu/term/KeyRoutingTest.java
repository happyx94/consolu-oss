package com.lulabs.consolu.term;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * Lu Labs (Consolu) RC3-02 / RC3-16: key routing and focus policy of the host workspace (see {@link KeyRouting}).
 * Device evidence for RC3-16: with the soft keyboard up, typed text + Enter left the workspace and opened the Hosts
 * sort sheet, i.e. keys reached a focused app-bar Back, then the Hosts sort button.
 */
public class KeyRoutingTest {

    private static int route(boolean sys, boolean ready, boolean overlay, boolean tv, boolean focusTerm, boolean editor) {
        return KeyRouting.route(sys, ready, overlay, tv, focusTerm, editor);
    }

    /** Every combination: only "ready, nothing over it, focus off the terminal and not in a text field" re-routes. */
    @Test
    public void truthTableIsExactlyOneRow() {
        int toTerminal = 0;
        for (int bits = 0; bits < 64; bits++) {
            boolean sys = (bits & 1) != 0, ready = (bits & 2) != 0, overlay = (bits & 4) != 0;
            boolean tv = (bits & 8) != 0, focusTerm = (bits & 16) != 0, editor = (bits & 32) != 0;
            int r = route(sys, ready, overlay, tv, focusTerm, editor);
            boolean expect = !sys && ready && !overlay && tv && !focusTerm && !editor;
            assertEquals("bits=" + bits, expect ? KeyRouting.TO_TERMINAL : KeyRouting.DEFAULT, r);
            if (r == KeyRouting.TO_TERMINAL) toTerminal++;
        }
        assertEquals(1, toTerminal);
    }

    /**
     * RC3-16 (c): Enter / Space / D-pad centre with Back (or a chip) focused while the terminal is ready go to the shell,
     * and RC3-02: so does typing with nothing focused after connect. Both are "focus is neither the terminal nor a text
     * field"; the key code doesn't matter as long as it isn't a system key.
     */
    @Test
    public void keyWithFocusOffTerminalWhileReadyGoesToTerminal() {
        assertEquals(KeyRouting.TO_TERMINAL, route(false, true, false, true, false, false));
    }

    /** The terminal already focused: the normal path delivers it; no double dispatch. */
    @Test
    public void terminalFocusedKeepsNormalPath() {
        assertEquals(KeyRouting.DEFAULT, route(false, true, false, true, true, false));
    }

    /** Back / volume / media stay system keys (Back still leaves the workspace or maps to Esc per Settings). */
    @Test
    public void systemKeysKeepNormalPath() {
        assertEquals(KeyRouting.DEFAULT, route(true, true, false, true, false, false));
    }

    /** A host-key / password sheet or a dialog owns the keys while it is open. */
    @Test
    public void openSheetKeepsItsKeys() {
        assertEquals(KeyRouting.DEFAULT, route(false, true, true, true, false, false));
    }

    /** A focused text field (e.g. in a sheet that just closed, or a search box) keeps its typing. */
    @Test
    public void textFieldKeepsItsKeys() {
        assertEquals(KeyRouting.DEFAULT, route(false, true, false, true, false, true));
    }

    /** Connecting cover / ended or failed card: the keyboard works the card's buttons as usual. */
    @Test
    public void notReadyKeepsNormalPath() {
        assertEquals(KeyRouting.DEFAULT, route(false, false, false, true, false, false));
        assertEquals(KeyRouting.DEFAULT, route(false, true, false, false, false, false));
    }

    /** RC3-16: while ready, Back and the chips take no keyboard focus and the terminal is the default focus. */
    @Test
    public void focusPolicyFollowsReadiness() {
        assertFalse(KeyRouting.chromeFocusable(true));
        assertTrue(KeyRouting.terminalFocusedByDefault(true));
        assertTrue(KeyRouting.chromeFocusable(false));
        assertFalse(KeyRouting.terminalFocusedByDefault(false));
        // Exactly one of the two holds in every state: never "chrome focusable AND terminal default", never neither.
        for (boolean ready : new boolean[]{true, false}) {
            assertTrue(KeyRouting.chromeFocusable(ready) != KeyRouting.terminalFocusedByDefault(ready));
        }
    }

    // ------------------------------------------------------------------ F4-NIT-7: Ctrl+Tab chrome mode

    private static final int OTHER = KeyRouting.KIND_OTHER, FWD = KeyRouting.KIND_CHROME_FORWARD,
        BACK = KeyRouting.KIND_CHROME_BACK, ESC = KeyRouting.KIND_ESCAPE;

    /** Full route: a key in the ready workspace, no overlay, with the given focus and mode. */
    private static int key(int kind, boolean down, int repeat, boolean focusTerm, boolean chrome) {
        return KeyRouting.route(false, kind, down, repeat, true, false, true, focusTerm, false, chrome);
    }

    /** The two key-code constants match android.view.KeyEvent (compile-time constants, inlined from android.jar). */
    @Test
    public void keyCodesMatchAndroid() {
        assertEquals(android.view.KeyEvent.KEYCODE_TAB, KeyRouting.KEYCODE_TAB);
        assertEquals(android.view.KeyEvent.KEYCODE_ESCAPE, KeyRouting.KEYCODE_ESCAPE);
        // 1.2.7 fix60 (rev-vc54 MUST-1): findBarModifier's modifier key codes
        for (int k : new int[]{android.view.KeyEvent.KEYCODE_SHIFT_LEFT, android.view.KeyEvent.KEYCODE_SHIFT_RIGHT,
                android.view.KeyEvent.KEYCODE_CTRL_LEFT, android.view.KeyEvent.KEYCODE_CTRL_RIGHT,
                android.view.KeyEvent.KEYCODE_ALT_LEFT, android.view.KeyEvent.KEYCODE_ALT_RIGHT,
                android.view.KeyEvent.KEYCODE_META_LEFT, android.view.KeyEvent.KEYCODE_META_RIGHT}) {
            assertTrue(KeyRouting.isModifierKey(k));
        }
        // 1.2.8 fix61 (rev-vc54b NIT-5): the same set as the chord layer's KC.isModifier
        for (int k : new int[]{android.view.KeyEvent.KEYCODE_SYM, android.view.KeyEvent.KEYCODE_NUM,
                android.view.KeyEvent.KEYCODE_FUNCTION, android.view.KeyEvent.KEYCODE_CAPS_LOCK,
                android.view.KeyEvent.KEYCODE_SCROLL_LOCK, android.view.KeyEvent.KEYCODE_NUM_LOCK}) {
            assertTrue(KeyRouting.isModifierKey(k));
        }
        assertFalse(KeyRouting.isModifierKey(android.view.KeyEvent.KEYCODE_TAB));
        assertFalse(KeyRouting.isModifierKey(android.view.KeyEvent.KEYCODE_ESCAPE));
    }

    /** Only Ctrl+Tab / Ctrl+Shift+Tab (no Alt / Meta) are the chord; only a bare Esc is Esc. */
    @Test
    public void kindOfKeys() {
        int tab = KeyRouting.KEYCODE_TAB, esc = KeyRouting.KEYCODE_ESCAPE;
        assertEquals(FWD, KeyRouting.kind(tab, true, false, false, false));
        assertEquals(BACK, KeyRouting.kind(tab, true, true, false, false));
        assertEquals(OTHER, KeyRouting.kind(tab, false, false, false, false)); // plain Tab = shell completion
        assertEquals(OTHER, KeyRouting.kind(tab, false, true, false, false));  // Shift+Tab = shell key too
        assertEquals(OTHER, KeyRouting.kind(tab, true, false, true, false));   // Ctrl+Alt+Tab
        assertEquals(OTHER, KeyRouting.kind(tab, true, false, false, true));   // Meta: the system's
        assertEquals(ESC, KeyRouting.kind(esc, false, false, false, false));
        assertEquals(OTHER, KeyRouting.kind(esc, true, false, false, false));
        assertEquals(OTHER, KeyRouting.kind(esc, false, true, false, false));
        assertEquals(OTHER, KeyRouting.kind(66 /* ENTER */, true, false, false, false));
        assertEquals(OTHER, KeyRouting.kind(62 /* SPACE */, false, false, false, false));
    }

    /** Ctrl+Tab from the terminal enters chrome mode (forward / back); its release and auto-repeat never reach the shell. */
    @Test
    public void chordFromTerminalEntersChrome() {
        assertEquals(KeyRouting.ENTER_CHROME, key(FWD, true, 0, true, false));
        assertEquals(KeyRouting.ENTER_CHROME_BACK, key(BACK, true, 0, true, false));
        assertEquals(KeyRouting.CONSUME, key(FWD, true, 1, true, false));
        assertEquals(KeyRouting.CONSUME, key(FWD, false, 0, true, false));
        assertEquals(KeyRouting.CONSUME, key(BACK, false, 0, false, false));
        // With focus adrift (nothing / Back) the chord still enters chrome mode, never the shell.
        assertEquals(KeyRouting.ENTER_CHROME, key(FWD, true, 0, false, false));
    }

    /** Esc in the terminal stays the shell's Esc (vim etc.); only chrome mode gives it the "back to terminal" meaning. */
    @Test
    public void escapeOutsideChromeIsAShellKey() {
        assertEquals(KeyRouting.DEFAULT, key(ESC, true, 0, true, false));
        assertEquals(KeyRouting.TO_TERMINAL, key(ESC, true, 0, false, false));
    }

    /** In chrome mode Esc and either chord return to the terminal; repeats / releases are swallowed. */
    @Test
    public void chromeModeExits() {
        for (int k : new int[]{ESC, FWD, BACK}) {
            assertEquals(KeyRouting.EXIT_CHROME, key(k, true, 0, false, true));
            assertEquals(KeyRouting.CONSUME, key(k, true, 3, false, true));
            assertEquals(KeyRouting.CONSUME, key(k, false, 0, false, true));
        }
    }

    /**
     * In chrome mode every other key (Tab, arrows, Enter, Space, letters) takes Android's normal path: focus navigation
     * among the chrome controls, Enter / Space press the focused one. That is the point of the mode (WCAG 2.1.2).
     */
    @Test
    public void chromeModeKeysAreNormalNavigation() {
        assertEquals(KeyRouting.DEFAULT, key(OTHER, true, 0, false, true));
        assertEquals(KeyRouting.DEFAULT, key(OTHER, false, 0, false, true));
    }

    /**
     * RC3-02 / RC3-16 still hold outside chrome mode: Space / Enter with focus off the terminal go to the shell, never to
     * Back, for every kind except the chord.
     */
    @Test
    public void outsideChromeSpaceEnterNeverReachBack() {
        assertEquals(KeyRouting.TO_TERMINAL, key(OTHER, true, 0, false, false));
        assertEquals(KeyRouting.TO_TERMINAL, key(OTHER, false, 0, false, false));
        assertEquals(KeyRouting.DEFAULT, key(OTHER, true, 0, true, false));
    }

    /** System keys, sheets, text fields and a not-ready terminal are untouched by the chord too. */
    @Test
    public void chordLeavesOtherStatesAlone() {
        for (boolean chrome : new boolean[]{false, true}) {
            assertEquals(KeyRouting.DEFAULT, KeyRouting.route(true, FWD, true, 0, true, false, true, true, false, chrome));
            assertEquals(KeyRouting.DEFAULT, KeyRouting.route(false, FWD, true, 0, true, true, true, true, false, chrome));
            assertEquals(KeyRouting.DEFAULT, KeyRouting.route(false, FWD, true, 0, false, false, true, true, false, chrome));
            assertEquals(KeyRouting.DEFAULT, KeyRouting.route(false, FWD, true, 0, true, false, false, true, false, chrome));
        }
        // A focused text field (not in chrome mode) keeps Ctrl+Tab for itself.
        assertEquals(KeyRouting.DEFAULT, KeyRouting.route(false, FWD, true, 0, true, false, true, false, true, false));
    }

    /** The old 6-argument route is exactly the full route for a plain key press outside chrome mode (all 64 states). */
    @Test
    public void legacyRouteMatchesFullRoute() {
        for (int bits = 0; bits < 64; bits++) {
            boolean sys = (bits & 1) != 0, ready = (bits & 2) != 0, overlay = (bits & 4) != 0;
            boolean tv = (bits & 8) != 0, focusTerm = (bits & 16) != 0, editor = (bits & 32) != 0;
            assertEquals("bits=" + bits, KeyRouting.route(sys, ready, overlay, tv, focusTerm, editor),
                KeyRouting.route(sys, OTHER, true, 0, ready, overlay, tv, focusTerm, editor, false));
        }
    }

    /**
     * Focus policy with chrome mode: ready + chrome = app bar, chips, key bar and suggestions focusable, terminal not
     * the default (and not focusable); ready without it = the RC3-16 policy; not ready = chrome focusable, key bar not.
     */
    @Test
    public void focusPolicyWithChromeMode() {
        assertTrue(KeyRouting.chromeFocusable(true, true));
        assertTrue(KeyRouting.termChromeFocusable(true, true));
        assertFalse(KeyRouting.terminalFocusedByDefault(true, true));
        assertFalse(KeyRouting.chromeFocusable(true, false));
        assertFalse(KeyRouting.termChromeFocusable(true, false));
        assertTrue(KeyRouting.terminalFocusedByDefault(true, false));
        for (boolean chrome : new boolean[]{false, true}) {
            assertTrue(KeyRouting.chromeFocusable(false, chrome));
            assertFalse(KeyRouting.termChromeFocusable(false, chrome));
            assertFalse(KeyRouting.terminalFocusedByDefault(false, chrome));
        }
        // Never "key bar focusable while the terminal is the default focus".
        for (int bits = 0; bits < 4; bits++) {
            boolean ready = (bits & 1) != 0, chrome = (bits & 2) != 0;
            assertFalse(KeyRouting.termChromeFocusable(ready, chrome) && KeyRouting.terminalFocusedByDefault(ready, chrome));
        }
    }

    /** Chrome mode ends once the terminal isn't ready or a sheet / dialog opens. */
    @Test
    public void chromeModeHolds() {
        assertTrue(KeyRouting.chromeModeHolds(true, true, false));
        assertFalse(KeyRouting.chromeModeHolds(true, false, false));
        assertFalse(KeyRouting.chromeModeHolds(true, true, true));
        assertFalse(KeyRouting.chromeModeHolds(false, true, false));
    }

    // ------------------------------------------------------------------ RC4-01 (fix5): the device's real focus state

    /**
     * The termux TerminalView answers {@code onCheckIsTextEditor() == true}, so on a device the workspace always passes
     * focusTerm = true AND editor = true for the terminal (the old tests only used editor = false, a state no device has).
     */
    private static int dev(int kind, boolean down, int repeat) {
        return KeyRouting.route(false, kind, down, repeat, true, false, true, true, true, false);
    }

    /** RC4-01: Ctrl+Tab / Ctrl+Shift+Tab with the terminal focused (device state) enter chrome mode, never type a Tab. */
    @Test
    public void chordOnTheRealTerminalEntersChrome() {
        assertEquals(KeyRouting.ENTER_CHROME, dev(FWD, true, 0));
        assertEquals(KeyRouting.ENTER_CHROME_BACK, dev(BACK, true, 0));
        assertEquals(KeyRouting.CONSUME, dev(FWD, true, 1));   // auto-repeat
        assertEquals(KeyRouting.CONSUME, dev(FWD, false, 0));  // release
        assertEquals(KeyRouting.CONSUME, dev(BACK, true, 2));
        assertEquals(KeyRouting.CONSUME, dev(BACK, false, 0));
    }

    /** Plain keys (incl. plain Tab, Shift+Tab, Esc) on the real terminal keep the normal path: they are shell keys. */
    @Test
    public void plainKeysOnTheRealTerminalStayShellKeys() {
        assertEquals(KeyRouting.DEFAULT, dev(OTHER, true, 0));
        assertEquals(KeyRouting.DEFAULT, dev(OTHER, false, 0));
        assertEquals(KeyRouting.DEFAULT, dev(OTHER, true, 5));
        assertEquals(KeyRouting.DEFAULT, dev(ESC, true, 0)); // vim's Esc
        assertEquals(KeyRouting.DEFAULT, dev(ESC, false, 0));
    }

    /** A real text field (not the terminal) still keeps every key, the chord included. */
    @Test
    public void realTextFieldStillKeepsTheChord() {
        for (int k : new int[]{OTHER, FWD, BACK, ESC}) {
            assertEquals(KeyRouting.DEFAULT, KeyRouting.route(false, k, true, 0, true, false, true, false, true, false));
            assertEquals(KeyRouting.DEFAULT, KeyRouting.route(false, k, false, 0, true, false, true, false, true, false));
        }
    }

    /** Chrome mode from the device state: Esc / the chord return; other keys navigate (editor flag is irrelevant there). */
    @Test
    public void chromeModeIsTheSameWithTheEditorFlag() {
        for (int k : new int[]{ESC, FWD, BACK}) {
            assertEquals(KeyRouting.EXIT_CHROME, KeyRouting.route(false, k, true, 0, true, false, true, false, false, true));
            assertEquals(KeyRouting.EXIT_CHROME, KeyRouting.route(false, k, true, 0, true, false, true, true, true, true));
        }
        assertEquals(KeyRouting.DEFAULT, KeyRouting.route(false, OTHER, true, 0, true, false, true, false, false, true));
    }

    /**
     * Every state of the full route with the device's terminal (focusTerm = editor = true): the chord is the only thing
     * that differs from a plain key, and only while ready, nothing open, not a system key.
     */
    @Test
    public void deviceStateTruthTable() {
        for (int bits = 0; bits < 16; bits++) {
            boolean sys = (bits & 1) != 0, ready = (bits & 2) != 0, overlay = (bits & 4) != 0, tv = (bits & 8) != 0;
            int r = KeyRouting.route(sys, FWD, true, 0, ready, overlay, tv, true, true, false);
            boolean expect = !sys && ready && !overlay && tv;
            assertEquals("bits=" + bits, expect ? KeyRouting.ENTER_CHROME : KeyRouting.DEFAULT, r);
            assertEquals("bits=" + bits, KeyRouting.DEFAULT, KeyRouting.route(sys, OTHER, true, 0, ready, overlay, tv, true, true, false));
        }
    }

    // ------------------------------------------------------------------ RC4-02 (fix5): keys reach the state card

    private static final long SHOWN = 5_000L, BEFORE = 4_900L, AFTER = 5_200L;

    /** cardRoute with a card up, no overlay, not a system key. */
    private static int card(boolean nav, boolean focusTerm, boolean nowhere, boolean down, int repeat, long downTime, boolean claimed) {
        return KeyRouting.cardRoute(false, nav, true, false, focusTerm, nowhere, down, repeat, downTime, SHOWN, claimed);
    }

    @Test
    public void navKeysAndDpadConstantsMatchAndroid() {
        assertEquals(android.view.KeyEvent.KEYCODE_DPAD_UP, KeyRouting.KEYCODE_DPAD_UP);
        assertEquals(android.view.KeyEvent.KEYCODE_DPAD_DOWN, KeyRouting.KEYCODE_DPAD_DOWN);
        assertEquals(android.view.KeyEvent.KEYCODE_DPAD_LEFT, KeyRouting.KEYCODE_DPAD_LEFT);
        assertEquals(android.view.KeyEvent.KEYCODE_DPAD_RIGHT, KeyRouting.KEYCODE_DPAD_RIGHT);
        int tab = KeyRouting.KEYCODE_TAB;
        assertTrue(KeyRouting.isNavKey(tab, false, false, false));   // Tab
        assertTrue(KeyRouting.isNavKey(tab, true, false, false));    // Ctrl+Tab (Shift is not a parameter: Shift+Tab too)
        assertFalse(KeyRouting.isNavKey(tab, false, true, false));   // Alt+Tab: the system's
        assertFalse(KeyRouting.isNavKey(tab, false, false, true));   // Meta+Tab
        for (int k : new int[]{19, 20, 21, 22}) {
            assertTrue(KeyRouting.isNavKey(k, false, false, false));
            assertFalse(KeyRouting.isNavKey(k, true, false, false)); // Ctrl+arrow: not navigation
        }
        for (int k : new int[]{66 /* ENTER */, 62 /* SPACE */, 23 /* DPAD_CENTER */, 111 /* ESC */, 29 /* A */, 160 /* NUMPAD_ENTER */}) {
            assertFalse(KeyRouting.isNavKey(k, false, false, false));
        }
    }

    /** RC4-02: Tab / arrows / Shift+Tab on the (dead) terminal move focus to the card; the key's rest is swallowed. */
    @Test
    public void navKeyOnTerminalUnderACardGoesToTheCard() {
        assertEquals(KeyRouting.TO_CARD, card(true, true, false, true, 0, AFTER, false));
        assertEquals(KeyRouting.CONSUME, card(true, true, false, true, 3, AFTER, true));  // auto-repeat after the claim
        assertEquals(KeyRouting.CONSUME, card(true, false, false, false, 0, AFTER, true)); // release, focus now on the card
        assertEquals(KeyRouting.CONSUME, card(true, false, false, true, 2, AFTER, true));  // repeat must not walk past it
        // A repeat / release whose press we never saw, still on the terminal: swallowed, not a second TO_CARD.
        assertEquals(KeyRouting.CONSUME, card(true, true, false, true, 1, AFTER, false));
        assertEquals(KeyRouting.CONSUME, card(true, true, false, false, 0, AFTER, false));
    }

    /** Nothing focused (focus dropped while the card changed): a navigation key lands on the card too. */
    @Test
    public void navKeyWithNothingFocusedGoesToTheCard() {
        assertEquals(KeyRouting.TO_CARD, card(true, false, true, true, 0, AFTER, false));
        assertEquals(KeyRouting.DEFAULT, card(false, false, true, true, 0, AFTER, false)); // a letter: nowhere to go
    }

    /** RC3-02 under a card: typing (Enter, Space, letters) on the terminal never presses a card button or Back. */
    @Test
    public void typingOnTerminalUnderACardStaysWithTheTerminal() {
        assertEquals(KeyRouting.DEFAULT, card(false, true, false, true, 0, AFTER, false));
        assertEquals(KeyRouting.DEFAULT, card(false, true, false, false, 0, AFTER, false));
        assertEquals(KeyRouting.DEFAULT, card(false, true, false, true, 4, AFTER, false));
    }

    /**
     * Focus on a card button / the app bar: keys pressed after the card appeared are normal navigation and press; a key
     * pressed before it (the Enter that ran `exit`, held or still in flight) can't press the button focus moved to.
     */
    @Test
    public void focusOnTheCardIsNormalExceptForKeysFromBefore() {
        assertEquals(KeyRouting.DEFAULT, card(true, false, false, true, 0, AFTER, false));  // Tab: next control
        assertEquals(KeyRouting.DEFAULT, card(false, false, false, true, 0, AFTER, false)); // Enter: press it
        assertEquals(KeyRouting.DEFAULT, card(false, false, false, false, 0, AFTER, false));
        assertEquals(KeyRouting.CONSUME, card(false, false, false, false, 0, BEFORE, false)); // release of the old Enter
        assertEquals(KeyRouting.CONSUME, card(false, false, false, true, 6, BEFORE, false));  // its auto-repeat
        assertEquals(KeyRouting.CONSUME, card(false, false, false, true, 0, BEFORE, false));  // its press still in flight
        assertEquals(KeyRouting.CONSUME, card(true, false, false, true, 0, BEFORE, false));
    }

    /** System keys, no card, an open sheet / dialog: untouched (Back still leaves; Stage guards the sheet). */
    @Test
    public void keysTypedRightAfterTheCardAppearedCountAsTypedAhead() {
        long g = KeyRouting.CARD_KEY_GRACE_MS;
        assertTrue(g > 0 && g < 300); // shorter than a human reaction to the new card
        // Focus already on the card (an act card took it): Enter / Space within the grace never press its button.
        assertEquals(KeyRouting.CONSUME, card(false, false, false, true, 0, SHOWN, false));
        assertEquals(KeyRouting.CONSUME, card(false, false, false, true, 0, SHOWN + g - 1, false));
        assertEquals(KeyRouting.CONSUME, card(false, false, false, false, 0, SHOWN + g - 1, false));
        assertEquals(KeyRouting.DEFAULT, card(false, false, false, true, 0, SHOWN + g, false));
        assertEquals(KeyRouting.DEFAULT, card(true, false, false, true, 0, SHOWN + g, false));
        // On the terminal the grace changes nothing: a nav key still moves focus, typing still stays put.
        assertEquals(KeyRouting.TO_CARD, card(true, true, false, true, 0, SHOWN + 1, false));
        assertEquals(KeyRouting.DEFAULT, card(false, true, false, true, 0, SHOWN + 1, false));
    }

    @Test
    public void cardRouteLeavesOtherStatesAlone() {
        for (boolean nav : new boolean[]{false, true}) {
            for (boolean term : new boolean[]{false, true}) {
                assertEquals(KeyRouting.DEFAULT, KeyRouting.cardRoute(true, nav, true, false, term, false, true, 0, AFTER, SHOWN, false));
                assertEquals(KeyRouting.DEFAULT, KeyRouting.cardRoute(false, nav, false, false, term, false, true, 0, AFTER, SHOWN, false));
                assertEquals(KeyRouting.DEFAULT, KeyRouting.cardRoute(false, nav, true, true, term, false, true, 0, AFTER, SHOWN, false));
                assertEquals(KeyRouting.DEFAULT, KeyRouting.cardRoute(true, nav, true, false, term, false, true, 0, BEFORE, SHOWN, false));
            }
        }
        // A fresh press of a claimed key code is a new key (the caller clears the claim; here: first press passes).
        assertEquals(KeyRouting.TO_CARD, card(true, true, false, true, 0, AFTER, true));
    }

    /** Only TO_CARD / CONSUME / DEFAULT come out, over every input combination. */
    @Test
    public void cardRouteOutputsAreBounded() {
        for (int bits = 0; bits < 512; bits++) {
            boolean sys = (bits & 1) != 0, nav = (bits & 2) != 0, up = (bits & 4) != 0, ov = (bits & 8) != 0;
            boolean term = (bits & 16) != 0, nowhere = (bits & 32) != 0, down = (bits & 64) != 0, claimed = (bits & 128) != 0;
            long dt = (bits & 256) != 0 ? BEFORE : AFTER;
            for (int repeat : new int[]{0, 1}) {
                int r = KeyRouting.cardRoute(sys, nav, up, ov, term, nowhere, down, repeat, dt, SHOWN, claimed);
                assertTrue("bits=" + bits, r == KeyRouting.DEFAULT || r == KeyRouting.TO_CARD || r == KeyRouting.CONSUME);
                if (r == KeyRouting.TO_CARD) {
                    assertTrue(nav && up && !ov && !sys && down && repeat == 0 && (term || nowhere));
                }
                if (!up && !(claimed && !(down && repeat == 0))) assertEquals(KeyRouting.DEFAULT, r);
            }
        }
    }

    /** Act cards take focus only when new and without touch / overlay; park cards never do. */
    @Test
    public void onlyNewActCardsTakeFocus() {
        assertTrue(KeyRouting.cardTakesFocus(true, true, false, false));
        assertFalse(KeyRouting.cardTakesFocus(true, false, false, false)); // a rebuild of the same card: focus kept, not moved
        assertFalse(KeyRouting.cardTakesFocus(true, true, true, false));   // touch mode: never moves focus by itself
        assertFalse(KeyRouting.cardTakesFocus(true, true, false, true));   // a sheet owns focus
        for (int bits = 0; bits < 8; bits++) {
            assertFalse(KeyRouting.cardTakesFocus(false, (bits & 1) != 0, (bits & 2) != 0, (bits & 4) != 0));
        }
    }

    /** Under a park card the terminal stays the default focus; under an act card (or none) the 2-arg rule holds. */
    @Test
    public void parkCardKeepsTheTerminalAsDefault() {
        assertTrue(KeyRouting.terminalFocusedByDefault(false, false, true));
        assertFalse(KeyRouting.terminalFocusedByDefault(false, false, false));
        assertTrue(KeyRouting.terminalFocusedByDefault(true, false, false));
        assertFalse(KeyRouting.terminalFocusedByDefault(true, true, false));
        assertFalse(KeyRouting.terminalFocusedByDefault(true, true, true)); // chrome mode: never (park can't hold then)
        for (int bits = 0; bits < 4; bits++) {
            boolean ready = (bits & 1) != 0, chrome = (bits & 2) != 0;
            assertEquals(KeyRouting.terminalFocusedByDefault(ready, chrome),
                KeyRouting.terminalFocusedByDefault(ready, chrome, false));
        }
    }

    @Test
    public void routeConstantsAreDistinct() {
        java.util.Set<Integer> s = new java.util.HashSet<>(java.util.Arrays.asList(KeyRouting.DEFAULT, KeyRouting.TO_TERMINAL,
            KeyRouting.ENTER_CHROME, KeyRouting.ENTER_CHROME_BACK, KeyRouting.EXIT_CHROME, KeyRouting.CONSUME, KeyRouting.TO_CARD,
            KeyRouting.SESSION_NEXT, KeyRouting.SESSION_PREV));
        assertEquals(9, s.size());
        java.util.Set<Integer> k = new java.util.HashSet<>(java.util.Arrays.asList(KeyRouting.KIND_OTHER,
            KeyRouting.KIND_CHROME_FORWARD, KeyRouting.KIND_CHROME_BACK, KeyRouting.KIND_ESCAPE, KeyRouting.KIND_SESSION_NEXT,
            KeyRouting.KIND_SESSION_PREV));
        assertEquals(6, k.size());
    }

    // ------------------------------------------------------------------ fix6: Ctrl+PageDown / Ctrl+PageUp session switch

    private static final int NEXT = KeyRouting.KIND_SESSION_NEXT, PREV = KeyRouting.KIND_SESSION_PREV;
    private static final int PGUP = KeyRouting.KEYCODE_PAGE_UP, PGDN = KeyRouting.KEYCODE_PAGE_DOWN;

    /** sessionRoute for a first press with the terminal focused, no overlay, no system key. */
    private static int sess(int kind, int sessions) {
        return KeyRouting.sessionRoute(false, kind, true, 0, false, sessions, true, true);
    }

    @Test
    public void pageKeyCodesMatchAndroid() {
        assertEquals(android.view.KeyEvent.KEYCODE_PAGE_UP, KeyRouting.KEYCODE_PAGE_UP);
        assertEquals(android.view.KeyEvent.KEYCODE_PAGE_DOWN, KeyRouting.KEYCODE_PAGE_DOWN);
    }

    /**
     * Only Ctrl+PageDown / Ctrl+PageUp with no Shift / Alt / Meta are the session chords; KeyRouting leaves the rest alone
     * (plain / Alt PageUp / PageDown reach the shell; with Shift held termux TerminalView scrolls the scrollback, RC5-04).
     */
    @Test
    public void kindOfSessionKeys() {
        assertEquals(NEXT, KeyRouting.kind(PGDN, true, false, false, false));
        assertEquals(PREV, KeyRouting.kind(PGUP, true, false, false, false));
        for (int code : new int[]{PGUP, PGDN}) {
            assertEquals(OTHER, KeyRouting.kind(code, false, false, false, false)); // plain PageUp / PageDown: less, vim
            assertEquals(OTHER, KeyRouting.kind(code, false, true, false, false));  // Shift+PgUp/PgDn: scrollback (termux)
            assertEquals(OTHER, KeyRouting.kind(code, true, true, false, false));   // Ctrl+Shift+PgUp/PgDn: scrollback too
            assertEquals(OTHER, KeyRouting.kind(code, true, false, true, false));   // Ctrl+Alt
            assertEquals(OTHER, KeyRouting.kind(code, true, false, false, true));   // Meta: the system's
            assertFalse(KeyRouting.isSessionKind(KeyRouting.kind(code, false, false, false, false)));
        }
        assertTrue(KeyRouting.isSessionKind(NEXT));
        assertTrue(KeyRouting.isSessionKind(PREV));
        for (int kind : new int[]{OTHER, FWD, BACK, ESC}) assertFalse(KeyRouting.isSessionKind(kind));
    }

    /** 2+ sessions: the first press switches (next / previous); its auto-repeat and release are swallowed. */
    @Test
    public void sessionChordSwitchesWithTwoOrMoreSessions() {
        for (int n = 2; n <= 5; n++) {
            assertEquals(KeyRouting.SESSION_NEXT, sess(NEXT, n));
            assertEquals(KeyRouting.SESSION_PREV, sess(PREV, n));
        }
        for (int kind : new int[]{NEXT, PREV}) {
            assertEquals(KeyRouting.CONSUME, KeyRouting.sessionRoute(false, kind, true, 1, false, 3, true, true)); // held
            assertEquals(KeyRouting.CONSUME, KeyRouting.sessionRoute(false, kind, true, 7, false, 3, true, true));
            assertEquals(KeyRouting.CONSUME, KeyRouting.sessionRoute(false, kind, false, 0, false, 3, true, true)); // release
        }
    }

    /** 0 or 1 session: nothing visible happens, but the chord is swallowed (never typed as ESC [6;5~). */
    @Test
    public void sessionChordWithOneSessionIsConsumed() {
        for (int kind : new int[]{NEXT, PREV}) {
            assertEquals(KeyRouting.CONSUME, sess(kind, 1));
            assertEquals(KeyRouting.CONSUME, sess(kind, 0));
            assertEquals(KeyRouting.CONSUME, KeyRouting.sessionRoute(false, kind, false, 0, false, 1, true, true));
        }
    }

    /** A sheet / dialog / menu up: never a switch (Stage's guard owns the key); system keys keep their path. */
    @Test
    public void sessionChordNeverWhileAnOverlayIsUp() {
        for (int kind : new int[]{NEXT, PREV}) {
            for (int n = 0; n <= 4; n++) {
                for (int rep = 0; rep <= 1; rep++) {
                    for (boolean down : new boolean[]{true, false}) {
                        assertEquals(KeyRouting.DEFAULT, KeyRouting.sessionRoute(false, kind, down, rep, true, n, true, true));
                        assertEquals(KeyRouting.DEFAULT, KeyRouting.sessionRoute(true, kind, down, rep, false, n, true, true));
                    }
                }
            }
        }
    }

    /**
     * Focus: the terminal (which reports onCheckIsTextEditor, RC4-01), nothing, a chip / key-bar key (chrome mode or a
     * state card's button) all switch; only a real text field keeps the chord.
     */
    @Test
    public void sessionChordFocusCases() {
        assertEquals(KeyRouting.SESSION_NEXT, KeyRouting.sessionRoute(false, NEXT, true, 0, false, 2, true, true));  // terminal
        assertEquals(KeyRouting.SESSION_NEXT, KeyRouting.sessionRoute(false, NEXT, true, 0, false, 2, true, false));
        assertEquals(KeyRouting.SESSION_NEXT, KeyRouting.sessionRoute(false, NEXT, true, 0, false, 2, false, false)); // chip / card / none
        assertEquals(KeyRouting.DEFAULT, KeyRouting.sessionRoute(false, NEXT, true, 0, false, 2, false, true));       // text field
        assertEquals(KeyRouting.DEFAULT, KeyRouting.sessionRoute(false, PREV, true, 0, false, 2, false, true));
    }

    /** Not a session chord: sessionRoute never decides it, whatever the state (route / cardRoute keep it). */
    @Test
    public void otherKeysAreNotSessionRouted() {
        for (int kind : new int[]{OTHER, FWD, BACK, ESC}) {
            for (int bits = 0; bits < 64; bits++) {
                assertEquals(KeyRouting.DEFAULT, KeyRouting.sessionRoute((bits & 1) != 0, kind, (bits & 2) != 0,
                    (bits & 4) != 0 ? 1 : 0, (bits & 8) != 0, 3, (bits & 16) != 0, (bits & 32) != 0));
            }
        }
    }

    /**
     * Defence in depth: route() itself never hands a session chord to the shell, in or out of chrome mode, from any
     * focus; a real text field (not the terminal) keeps it.
     */
    @Test
    public void routeNeverSendsASessionChordToTheShell() {
        for (int kind : new int[]{NEXT, PREV}) {
            for (int bits = 0; bits < 16; bits++) {
                boolean down = (bits & 1) != 0, focusTerm = (bits & 2) != 0, chrome = (bits & 4) != 0;
                int rep = (bits & 8) != 0 ? 1 : 0;
                assertEquals(KeyRouting.CONSUME, key(kind, down, rep, focusTerm, chrome));
                // The terminal reports onCheckIsTextEditor (RC4-01): still consumed.
                assertEquals(KeyRouting.CONSUME,
                    KeyRouting.route(false, kind, down, rep, true, false, true, true, true, chrome));
                assertEquals(KeyRouting.DEFAULT,
                    KeyRouting.route(false, kind, down, rep, true, false, true, false, true, chrome));
            }
        }
    }

    /**
     * Chrome mode (documented choice): Ctrl+PageDown there is the same as pressing the next session's chip: the switch
     * happens (sessionRoute doesn't look at the mode), and chrome mode then holds only while the new terminal is ready.
     */
    @Test
    public void sessionChordInChromeModeSwitchesAndChromeRuleDecidesTheRest() {
        assertEquals(KeyRouting.SESSION_NEXT, KeyRouting.sessionRoute(false, NEXT, true, 0, false, 2, false, false));
        assertTrue(KeyRouting.chromeModeHolds(true, true, false));   // new session's terminal ready: mode stays
        assertFalse(KeyRouting.chromeModeHolds(true, false, false)); // failed / connecting session: mode ends
    }

    /** The app's chords that never reach the shell: Ctrl+[Shift+]Tab and Ctrl+PageUp/PageDown, nothing else. */
    @Test
    public void reservedChords() {
        int tab = KeyRouting.KEYCODE_TAB;
        assertTrue(KeyRouting.isReservedChord(tab, true, false, false, false));
        assertTrue(KeyRouting.isReservedChord(tab, true, true, false, false));
        assertTrue(KeyRouting.isReservedChord(PGDN, true, false, false, false));
        assertTrue(KeyRouting.isReservedChord(PGUP, true, false, false, false));
        assertFalse(KeyRouting.isReservedChord(tab, false, false, false, false));
        assertFalse(KeyRouting.isReservedChord(tab, false, true, false, false));
        assertFalse(KeyRouting.isReservedChord(PGDN, false, false, false, false));
        assertFalse(KeyRouting.isReservedChord(PGUP, true, true, false, false));
        assertFalse(KeyRouting.isReservedChord(PGDN, true, false, true, false));
        assertFalse(KeyRouting.isReservedChord(KeyRouting.KEYCODE_ESCAPE, false, false, false, false)); // Esc is the shell's
        assertFalse(KeyRouting.isReservedChord(66 /* ENTER */, true, false, false, false));
        assertFalse(KeyRouting.isReservedChord(31 /* C */, true, true, false, false)); // Ctrl+Shift+C: TerminalScreen's copy
    }
    /**
     * fix7-ws RC5-03: before the IME the workspace claims exactly the reserved chords (press and auto-repeat), never a
     * system key, and a release only when its press was claimed there. Plain Tab, Esc, arrows, Enter, Space and typing
     * keys keep the IME / touch-mode path, with any modifier mix that isn't a reserved chord.
     */
    @Test
    public void preImeClaimsOnlyReservedChordsAndTheirClaimedRelease() {
        int[] codes = {KeyRouting.KEYCODE_TAB, KeyRouting.KEYCODE_ESCAPE, KeyRouting.KEYCODE_DPAD_UP,
            KeyRouting.KEYCODE_DPAD_DOWN, KeyRouting.KEYCODE_DPAD_LEFT, KeyRouting.KEYCODE_DPAD_RIGHT, PGUP, PGDN,
            66 /* ENTER */, 62 /* SPACE */, 29 /* A */, 31 /* C */};
        int claimed = 0;
        for (int code : codes) {
            for (int m = 0; m < 16; m++) {
                boolean ctrl = (m & 1) != 0, shift = (m & 2) != 0, alt = (m & 4) != 0, meta = (m & 8) != 0;
                int kind = KeyRouting.kind(code, ctrl, shift, alt, meta);
                boolean reserved = KeyRouting.isReservedChord(code, ctrl, shift, alt, meta);
                String at = "code=" + code + " m=" + m;
                assertEquals(at, reserved, KeyRouting.preImeClaims(false, kind, true, false));
                assertEquals(at, reserved, KeyRouting.preImeClaims(false, kind, true, true));
                assertFalse(at, KeyRouting.preImeClaims(true, kind, true, false));   // system key: never
                assertFalse(at, KeyRouting.preImeClaims(false, kind, false, false)); // release not claimed: normal path
                assertTrue(at, KeyRouting.preImeClaims(false, kind, false, true));   // release of a claimed press
                if (reserved) claimed++;
            }
        }
        assertEquals(4, claimed); // Ctrl+Tab, Ctrl+Shift+Tab, Ctrl+PageUp, Ctrl+PageDown
        assertFalse(KeyRouting.preImeClaims(false, KeyRouting.kind(KeyRouting.KEYCODE_TAB, false, false, false, false), true, false));
        assertFalse(KeyRouting.preImeClaims(false, KeyRouting.kind(KeyRouting.KEYCODE_ESCAPE, false, false, false, false), true, false));
    }

    /**
     * fix7-ws RC5-03: the pre-IME routing may only consume what the full routing claims, and a reserved chord never
     * takes the TO_TERMINAL branch in any state, so a press the routing passes on had no side effect and the normal
     * path (IME, then dispatchKeyEvent) sees it exactly once.
     */
    @Test
    public void reservedChordsNeverGoToTheTerminal() {
        int[] kinds = {KeyRouting.KIND_CHROME_FORWARD, KeyRouting.KIND_CHROME_BACK, NEXT, PREV};
        for (int kind : kinds) {
            for (int bits = 0; bits < 256; bits++) {
                boolean sys = (bits & 1) != 0, down = (bits & 2) != 0, ready = (bits & 4) != 0, overlay = (bits & 8) != 0;
                boolean tv = (bits & 16) != 0, focusTerm = (bits & 32) != 0, editor = (bits & 64) != 0, chrome = (bits & 128) != 0;
                for (int repeat = 0; repeat < 2; repeat++) {
                    int r = KeyRouting.route(sys, kind, down, repeat, ready, overlay, tv, focusTerm, editor, chrome);
                    assertTrue("kind=" + kind + " bits=" + bits + " r=" + r, r != KeyRouting.TO_TERMINAL && r != KeyRouting.TO_CARD);
                }
            }
        }
        // Ctrl+Tab under a state card (terminal not ready) is a navigation key: TO_CARD, which now leaves touch mode.
        assertTrue(KeyRouting.isNavKey(KeyRouting.KEYCODE_TAB, true, false, false));
        assertEquals(KeyRouting.TO_CARD, KeyRouting.cardRoute(false, true, true, false, true, false, true, 0, 1000L, 0L, false));
    }
}

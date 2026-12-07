package com.lulabs.consolu.term;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.junit.Test;

/**
 * Lu Labs (Consolu) fix8-keys (RC6-01): Ctrl+Tab after a touch. Device record: after a
 * tap on the terminal every Ctrl+Tab was eaten until a plain Tab or a typed key left touch mode.
 *
 * <p>{@link Win} models the Android rules that decide it (AOSP View / ViewRootImpl): in touch mode
 * {@code addFocusables(list, dir)} lists only focusable-in-touch-mode views and {@code requestFocus()} fails on any other;
 * ViewRootImpl leaves touch mode only for a modifier-free navigation key or a typing key (Ctrl+Tab is neither); a tap on a
 * focusable-in-touch-mode view that isn't focused takes focus instead of clicking. The tests replay the old and the new
 * workspace sequences against that model, then pin the pure decisions in {@link KeyFocus} and {@link KeyRouting}.
 */
public class KeyFocusTest {

    // ------------------------------------------------------------------------------------------------ the model

    static final class V {
        final String name;
        boolean focusable;
        boolean fitm;
        int clicks;

        V(String name) {
            this.name = name;
        }

        @Override
        public String toString() {
            return name;
        }
    }

    static final KeyFocus.Access<V> ACCESS = new KeyFocus.Access<V>() {
        @Override
        public boolean isFocusableInTouchMode(V v) {
            return v.fitm;
        }

        @Override
        public void setFocusableInTouchMode(V v, boolean on) {
            v.fitm = on;
        }
    };

    /** One window: touch mode, focus, the chrome controls in tree order, the terminal. */
    static final class Win {
        boolean touch;
        V focused;
        final V term = new V("term");
        final List<V> chrome = new ArrayList<>();

        Win(boolean touch) {
            this.touch = touch;
            term.focusable = true;
            term.fitm = true; // TerminalScreen: focusable + focusable in touch mode
            for (String n : new String[]{"bar.back", "bar.files", "bar.more", "chip.1", "chip.2", "sugg.toggle",
                "keybar.esc", "keybar.tab", "keybar.ctrl"}) {
                chrome.add(new V(n));
            }
            focused = term; // after the tap on the terminal
        }

        /** {@code View.addFocusables(list, dir, mode)}. */
        List<V> collect(int mode) {
            List<V> out = new ArrayList<>();
            for (V v : chrome) {
                if (!v.focusable) continue;
                if (mode == KeyFocus.FOCUSABLES_TOUCH_MODE && !v.fitm) continue;
                out.add(v);
            }
            return out;
        }

        /** The 2-argument {@code addFocusables(list, dir)} the old workspace used. */
        List<V> collectDefault() {
            return collect(touch ? KeyFocus.FOCUSABLES_TOUCH_MODE : KeyFocus.FOCUSABLES_ALL);
        }

        boolean requestFocus(V v) {
            if (!v.focusable) return false;
            if (touch && !v.fitm) return false;
            focused = v;
            return true;
        }

        /** updateFocusPolicy with chrome mode on: chrome focusable (not in touch mode), terminal not focusable. */
        void chromeFocusable(boolean on) {
            for (V v : chrome) v.focusable = on;
            term.focusable = !on;
            term.fitm = !on;
            if (on && focused == term) focused = null; // a focused view that stops being focusable loses focus
            if (!on && focused != null && focused != term) focused = null;
        }

        /** ViewRootImpl.checkForLeavingTouchModeAndConsume: a modifier-free navigation key or a typing key. */
        void keyPressed(boolean modifierFreeNavKey, boolean typingKey) {
            if (touch && (modifierFreeNavKey || typingKey)) touch = false; // focus is kept: a view has it
        }

        /** A tap (DOWN + UP) on v, with the workspace's DOWN hook first. */
        void tap(V v, Runnable onDown) {
            onDown.run();
            touch = true;
            // View.onTouchEvent ACTION_UP: a focusable-in-touch-mode view that isn't focused takes focus, no click.
            if (v.focusable && v.fitm && focused != v) {
                focused = v;
                return;
            }
            v.clicks++;
        }
    }

    /** The old enterChrome (orig WorkspaceActivity l.261–271): default collect, then focus the first / last control. */
    private static boolean oldEnterChrome(Win w, boolean forward) {
        w.chromeFocusable(true);
        List<V> order = w.collectDefault();
        V target = order.isEmpty() ? null : (forward ? order.get(0) : order.get(order.size() - 1));
        // fix7-ws's requestFocusFromTouch was never reached with an empty list; with one it depended on the window
        // manager agreeing to leave touch mode (not modelled: the new sequence doesn't need it).
        if (target == null || !w.requestFocus(target)) {
            w.chromeFocusable(false);
            w.requestFocus(w.term);
            return false;
        }
        return true;
    }

    /** The new enterChrome: collect all, grant focusable-in-touch-mode, plain requestFocus. */
    private static boolean newEnterChrome(Win w, boolean forward, KeyFocus.Grant<V> grant) {
        w.chromeFocusable(true);
        List<V> order = w.collect(KeyFocus.collectAllFocusables(w.touch));
        grant.grant(order, ACCESS);
        V target = order.isEmpty() ? null : (forward ? order.get(0) : order.get(order.size() - 1));
        if (target == null || !w.requestFocus(target)) {
            grant.release(ACCESS);
            w.chromeFocusable(false);
            w.requestFocus(w.term);
            return false;
        }
        return true;
    }

    private static void exitChrome(Win w, KeyFocus.Grant<V> grant, boolean focusTerminal) {
        grant.release(ACCESS);
        w.chromeFocusable(false);
        if (focusTerminal) w.requestFocus(w.term);
    }

    private static int fitmCount(Win w) {
        int n = 0;
        for (V v : w.chrome) if (v.fitm) n++;
        return n;
    }

    // ------------------------------------------------------------------------------------------------ the bug

    /** RC6-01 reproduced in the model: after a tap, the old sequence finds no target, every time; out of touch mode it works. */
    @Test
    public void oldChromeEntryIsDeadInTouchModeOnly() {
        Win w = new Win(true);
        for (int press = 0; press < 3; press++) {
            assertFalse("press " + press, oldEnterChrome(w, true));
            assertSame(w.term, w.focused); // focus stays on the terminal, as on the Xiaomi
            assertTrue(w.touch);           // and a Ctrl chord never leaves touch mode
            w.keyPressed(false, false);
        }
        w.keyPressed(false, true); // a typed `o` leaves touch mode (the device's workaround)
        assertTrue(oldEnterChrome(w, true));
        assertEquals("bar.back", w.focused.name);
        Win k = new Win(false);
        assertTrue(oldEnterChrome(k, false));
        assertEquals("keybar.ctrl", k.focused.name);
    }

    /** The new sequence: the first press works in touch mode and in key mode, forward and back, without leaving touch mode. */
    @Test
    public void newChromeEntryWorksOnTheFirstPressInBothModes() {
        for (int mode = 0; mode < 2; mode++) {
            for (int dir = 0; dir < 2; dir++) {
                Win w = new Win(mode == 0);
                boolean touchBefore = w.touch;
                KeyFocus.Grant<V> g = new KeyFocus.Grant<>();
                assertTrue("mode=" + mode + " dir=" + dir, newEnterChrome(w, dir == 0, g));
                assertEquals(dir == 0 ? "bar.back" : "keybar.ctrl", w.focused.name);
                assertEquals(touchBefore, w.touch); // touch mode untouched by the chord
                assertEquals(w.chrome.size(), g.size());
                assertEquals(w.chrome.size(), fitmCount(w));
                assertFalse(w.term.focusable); // Tab / arrows stay in the chrome
                exitChrome(w, g, true);
                assertSame(w.term, w.focused);
                assertEquals(0, fitmCount(w));
                assertTrue(w.term.fitm);
            }
        }
        assertEquals(KeyFocus.FOCUSABLES_ALL, KeyFocus.collectAllFocusables(true));
        assertEquals(KeyFocus.FOCUSABLES_ALL, KeyFocus.collectAllFocusables(false));
    }

    /** The helper's constants match android.jar (compile-time constants, inlined). */
    @Test
    public void constantsMatchAndroid() {
        assertEquals(android.view.MotionEvent.ACTION_DOWN, KeyFocus.ACTION_DOWN);
        assertEquals(android.view.View.FOCUSABLES_ALL, KeyFocus.FOCUSABLES_ALL);
        assertEquals(android.view.View.FOCUSABLES_TOUCH_MODE, KeyFocus.FOCUSABLES_TOUCH_MODE);
        assertEquals(android.view.KeyEvent.KEYCODE_UNKNOWN, KeyFocus.UpLatch.NONE);
    }

    // ------------------------------------------------------------------------------------------------ grant / restore

    /** Only views that weren't focusable in touch mode are changed and recorded; release restores exactly those. */
    @Test
    public void grantChangesAndRestoresExactlyItsOwnViews() {
        V a = new V("a"), b = new V("b"), own = new V("own");
        own.fitm = true; // e.g. the terminal: focusable in touch mode on purpose
        KeyFocus.Grant<V> g = new KeyFocus.Grant<>();
        assertEquals(2, g.grant(Arrays.asList(a, own, b, null), ACCESS));
        assertTrue(a.fitm && b.fitm && own.fitm);
        assertEquals(0, g.grant(Arrays.asList(a, b), ACCESS)); // idempotent
        assertEquals(2, g.size());
        assertTrue(g.holds(a));
        assertFalse(g.holds(own));
        assertEquals(2, g.release(ACCESS));
        assertFalse(a.fitm);
        assertFalse(b.fitm);
        assertTrue(own.fitm); // never taken away
        assertTrue(g.isEmpty());
        assertEquals(0, g.release(ACCESS));
    }

    /**
     * No chrome control stays focusable in touch mode after chrome mode, whichever way it ends (chord / Esc, a touch, a
     * sheet, pause, the terminal stopping being ready: every route releases the grant), so a later tap is one press.
     */
    @Test
    public void everyExitRestoresTouchTapsToOnePress() {
        for (int route = 0; route < 5; route++) {
            Win w = new Win(true);
            KeyFocus.Grant<V> g = new KeyFocus.Grant<>();
            assertTrue(newEnterChrome(w, true, g));
            exitChrome(w, g, route == 0);
            assertEquals("route " + route, 0, fitmCount(w));
            // Worst case after it: a state card comes up and the app bar is focusable again (KeyRouting.chromeFocusable
            // with the terminal not ready). A leaked grant would make a tap on 更多選項 take focus instead of pressing it.
            for (V v : w.chrome) v.focusable = true;
            V more = w.chrome.get(2);
            w.tap(more, () -> { });
            assertEquals("route " + route, 1, more.clicks);
        }
    }

    /** A tap in chrome mode: the DOWN hook ends chrome mode first, so one tap presses an unfocused control. */
    @Test
    public void touchDownInChromeModeExitsBeforeTheTap() {
        Win w = new Win(true);
        KeyFocus.Grant<V> g = new KeyFocus.Grant<>();
        assertTrue(newEnterChrome(w, true, g));
        V more = w.chrome.get(2); // focus is on Back; 更多選項 is focusable in touch mode now
        final boolean[] chrome = {true};
        w.tap(more, () -> {
            int t = KeyFocus.onTouch(KeyFocus.ACTION_DOWN, chrome[0], false);
            if ((t & KeyFocus.TOUCH_EXIT_CHROME) != 0) { exitChrome(w, g, false); chrome[0] = false; }
        });
        assertEquals(1, more.clicks);
        assertFalse(chrome[0]);
        // Without the hook the same tap only takes focus (the two-tap bug the brief forbids).
        Win w2 = new Win(true);
        KeyFocus.Grant<V> g2 = new KeyFocus.Grant<>();
        assertTrue(newEnterChrome(w2, true, g2));
        V more2 = w2.chrome.get(2);
        w2.tap(more2, () -> { });
        assertEquals(0, more2.clicks);
        assertSame(more2, w2.focused);
    }

    /** onTouch: only ACTION_DOWN acts; it ends chrome mode and releases a card grant independently. */
    @Test
    public void touchTable() {
        for (int action = 0; action <= 12; action++) {
            for (int bits = 0; bits < 4; bits++) {
                boolean chrome = (bits & 1) != 0, card = (bits & 2) != 0;
                int t = KeyFocus.onTouch(action, chrome, card);
                int expect = action != KeyFocus.ACTION_DOWN ? 0
                    : (chrome ? KeyFocus.TOUCH_EXIT_CHROME : 0) | (card ? KeyFocus.TOUCH_RELEASE_CARD : 0);
                assertEquals("action=" + action + " bits=" + bits, expect, t);
            }
        }
        assertEquals(KeyFocus.TOUCH_NONE, KeyFocus.onTouch(KeyFocus.ACTION_DOWN, false, false));
    }

    /** The card path: in touch mode a plain requestFocus on its primary fails; granted, it works; a touch releases it. */
    @Test
    public void cardFocusByKeyWorksInTouchModeAndATouchReleasesIt() {
        Win w = new Win(true);
        V primary = new V("card.retry"), close = new V("card.close");
        primary.focusable = close.focusable = true;
        w.focused = null;
        assertFalse(w.requestFocus(primary)); // fix7-ws relied on requestFocusFromTouch leaving touch mode first
        KeyFocus.Grant<V> card = new KeyFocus.Grant<>();
        card.grant(Arrays.asList(primary, close), ACCESS);
        assertTrue(w.requestFocus(primary));
        assertTrue(w.touch);
        int t = KeyFocus.onTouch(KeyFocus.ACTION_DOWN, false, !card.isEmpty());
        assertEquals(KeyFocus.TOUCH_RELEASE_CARD, t);
        card.release(ACCESS);
        assertFalse(primary.fitm || close.fitm);
        w.tap(close, () -> { });
        assertEquals(1, close.clicks); // one tap
    }

    // ------------------------------------------------------------------------------------------------ touch mode listener

    @Test
    public void touchModeListenerIgnoresTheEchoRightAfterTheChord() {
        long t0 = 10_000L;
        assertFalse(KeyFocus.touchModeEndsChrome(true, true, false, t0, t0));
        assertFalse(KeyFocus.touchModeEndsChrome(true, true, false, t0 + KeyFocus.TOUCH_MODE_ECHO_MS - 1, t0));
        assertTrue(KeyFocus.touchModeEndsChrome(true, true, false, t0 + KeyFocus.TOUCH_MODE_ECHO_MS, t0));
        assertTrue(KeyFocus.touchModeEndsChrome(true, true, true, t0 + 1, t0)); // a real touch since: always
        for (int bits = 0; bits < 8; bits++) {
            boolean touchSince = (bits & 1) != 0, late = (bits & 2) != 0, chrome = (bits & 4) != 0;
            long now = late ? t0 + 5_000L : t0 + 10L;
            // Leaving touch mode (a plain Tab / arrow in chrome mode) never ends chrome mode.
            assertFalse(KeyFocus.touchModeEndsChrome(false, chrome, touchSince, now, t0));
            if (!chrome) assertFalse(KeyFocus.touchModeEndsChrome(true, false, touchSince, now, t0));
        }
    }

    /** A plain Tab in chrome mode leaves touch mode (Android's rule) but keeps chrome mode and the focused control. */
    @Test
    public void plainTabInChromeModeLeavesTouchModeWithoutEndingIt() {
        Win w = new Win(true);
        KeyFocus.Grant<V> g = new KeyFocus.Grant<>();
        assertTrue(newEnterChrome(w, true, g));
        V before = w.focused;
        w.keyPressed(true, true); // plain Tab: modifier-free navigation key
        assertFalse(w.touch);
        assertSame(before, w.focused); // ViewRootImpl keeps a focused (non-group) view
        assertFalse(KeyFocus.touchModeEndsChrome(false, true, false, 1_000_000L, 0L));
        int tab = KeyRouting.kind(KeyRouting.KEYCODE_TAB, false, false, false, false);
        assertEquals(KeyRouting.DEFAULT, KeyRouting.route(false, tab, true, 0, true, false, true, false, false, true));
        assertEquals(w.chrome.size(), g.size()); // still granted while chrome mode lasts
    }

    // ------------------------------------------------------------------------------------------------ chord table

    /**
     * The chord → action table is the same in touch mode and in key mode (the routing never asks, and the focus step no
     * longer depends on it): Ctrl+Tab / Ctrl+Shift+Tab enter chrome mode from the terminal; in chrome mode they and Esc
     * leave it; plain Tab moves inside the chrome; Ctrl+PgDn / Ctrl+PgUp switch sessions on the first press from the
     * terminal, from a chrome control and with nothing focused; repeats and releases are swallowed.
     */
    @Test
    public void chordTableIsTheSameInTouchAndKeyMode() {
        int fwd = KeyRouting.kind(KeyRouting.KEYCODE_TAB, true, false, false, false);
        int back = KeyRouting.kind(KeyRouting.KEYCODE_TAB, true, true, false, false);
        int esc = KeyRouting.kind(KeyRouting.KEYCODE_ESCAPE, false, false, false, false);
        int tab = KeyRouting.kind(KeyRouting.KEYCODE_TAB, false, false, false, false);
        int next = KeyRouting.kind(KeyRouting.KEYCODE_PAGE_DOWN, true, false, false, false);
        int prev = KeyRouting.kind(KeyRouting.KEYCODE_PAGE_UP, true, false, false, false);
        for (int mode = 0; mode < 2; mode++) {
            Win w = new Win(mode == 0);
            String at = "touch=" + w.touch;
            // From the terminal (focus on it after the tap).
            assertEquals(at, KeyRouting.ENTER_CHROME, KeyRouting.route(false, fwd, true, 0, true, false, true, true, true, false));
            assertEquals(at, KeyRouting.ENTER_CHROME_BACK, KeyRouting.route(false, back, true, 0, true, false, true, true, true, false));
            assertEquals(at, KeyRouting.CONSUME, KeyRouting.route(false, fwd, true, 1, true, false, true, true, true, false));
            assertEquals(at, KeyRouting.CONSUME, KeyRouting.route(false, fwd, false, 0, true, false, true, true, true, false));
            assertEquals(at, KeyRouting.DEFAULT, KeyRouting.route(false, esc, true, 0, true, false, true, true, true, false)); // vim's
            // In chrome mode (focus on a control, not a text editor).
            for (int k : new int[]{fwd, back, esc}) {
                assertEquals(at, KeyRouting.EXIT_CHROME, KeyRouting.route(false, k, true, 0, true, false, true, false, false, true));
                assertEquals(at, KeyRouting.CONSUME, KeyRouting.route(false, k, true, 2, true, false, true, false, false, true));
                assertEquals(at, KeyRouting.CONSUME, KeyRouting.route(false, k, false, 0, true, false, true, false, false, true));
            }
            assertEquals(at, KeyRouting.DEFAULT, KeyRouting.route(false, tab, true, 0, true, false, true, false, false, true));
            // Sessions: terminal focused / chrome control focused / nothing focused, two sessions.
            for (int f = 0; f < 3; f++) {
                boolean onTerm = f == 0, editor = f == 0;
                assertEquals(at + " f=" + f, KeyRouting.SESSION_NEXT,
                    KeyRouting.sessionRoute(false, next, true, 0, false, 2, onTerm, editor));
                assertEquals(at + " f=" + f, KeyRouting.SESSION_PREV,
                    KeyRouting.sessionRoute(false, prev, true, 0, false, 2, onTerm, editor));
                assertEquals(at, KeyRouting.CONSUME, KeyRouting.sessionRoute(false, next, true, 1, false, 2, onTerm, editor));
                assertEquals(at, KeyRouting.CONSUME, KeyRouting.sessionRoute(false, next, false, 0, false, 2, onTerm, editor));
            }
            // The whole Ctrl+Tab round trip in this mode: in on the first press, out again, focus back on the terminal.
            KeyFocus.Grant<V> g = new KeyFocus.Grant<>();
            assertTrue(at, newEnterChrome(w, true, g));
            exitChrome(w, g, true);
            assertSame(at, w.term, w.focused);
            assertEquals(at, 0, fitmCount(w));
            // And the pre-IME pass claims every one of these chords before the IME, never Esc / Tab.
            for (int k : new int[]{fwd, back, next, prev}) assertTrue(KeyRouting.preImeClaims(false, k, true, false));
            assertFalse(KeyRouting.preImeClaims(false, esc, true, false));
            assertFalse(KeyRouting.preImeClaims(false, tab, true, false));
        }
    }

    // ------------------------------------------------------------------------------------------------ release latch

    /** Ctrl+Tab claimed before the IME: its auto-repeat is swallowed by the routing, its release by the latch, pre-IME. */
    @Test
    public void upLatchPreImePressRepeatRelease() {
        int tabCode = KeyRouting.KEYCODE_TAB;
        KeyFocus.UpLatch l = new KeyFocus.UpLatch();
        assertFalse(l.holds(tabCode));
        assertFalse(l.takeUp(tabCode));
        l.arm(tabCode);                     // ENTER_CHROME on the press
        l.afterHandledDown(tabCode, true);  // consumed in dispatchKeyEventPreIme
        assertTrue(l.claimedPreIme(tabCode));
        assertTrue(l.holds(tabCode));
        l.afterHandledDown(tabCode, true);  // the auto-repeat (route CONSUME, nothing armed anew)
        assertTrue(l.claimedPreIme(tabCode));
        assertFalse(l.claimedPreIme(KeyRouting.KEYCODE_ESCAPE));
        assertFalse(l.takeUp(KeyRouting.KEYCODE_ESCAPE)); // another key's release doesn't disarm it
        assertTrue(KeyRouting.preImeClaims(false, KeyRouting.KIND_OTHER, false, l.claimedPreIme(tabCode)));
        assertTrue(l.takeUp(tabCode));      // the release: swallowed once
        assertFalse(l.claimedPreIme(tabCode));
        assertFalse(l.takeUp(tabCode));
        assertEquals(KeyFocus.UpLatch.NONE, l.armed());
    }

    /** A press handled on the normal path (Esc in chrome mode): the release is swallowed there, not claimed pre-IME. */
    @Test
    public void upLatchNormalPathAndRearm() {
        int escCode = KeyRouting.KEYCODE_ESCAPE;
        KeyFocus.UpLatch l = new KeyFocus.UpLatch();
        l.arm(escCode);
        l.afterHandledDown(escCode, false);
        assertFalse(l.claimedPreIme(escCode));
        assertTrue(l.holds(escCode));
        // A different chord before the release (Ctrl+PgDn pressed while Esc is held): the latch follows the newest press.
        l.arm(KeyRouting.KEYCODE_PAGE_DOWN);
        l.afterHandledDown(KeyRouting.KEYCODE_PAGE_DOWN, true);
        assertFalse(l.holds(escCode));
        assertTrue(l.claimedPreIme(KeyRouting.KEYCODE_PAGE_DOWN));
        assertFalse(l.takeUp(escCode));
        assertTrue(l.takeUp(KeyRouting.KEYCODE_PAGE_DOWN));
        // A consumed press that armed nothing (a repeat after the release) never claims anything.
        l.afterHandledDown(KeyRouting.KEYCODE_PAGE_DOWN, true);
        assertFalse(l.claimedPreIme(KeyRouting.KEYCODE_PAGE_DOWN));
        assertFalse(l.takeUp(KeyFocus.UpLatch.NONE));
    }

    // ------------------------------------------------------------------------------------------------ diagnostics

    /** Only the first press of the app's own chords with the workspace's own decision is logged; never a shell key. */
    @Test
    public void diagnosticsLogOnlyChordDecisions() {
        int[] decisions = {KeyRouting.DEFAULT, KeyRouting.TO_TERMINAL, KeyRouting.ENTER_CHROME, KeyRouting.ENTER_CHROME_BACK,
            KeyRouting.EXIT_CHROME, KeyRouting.CONSUME, KeyRouting.TO_CARD, KeyRouting.SESSION_NEXT, KeyRouting.SESSION_PREV};
        int logged = 0;
        for (int kind = 0; kind <= 5; kind++) {
            for (int d : decisions) {
                for (int r = 0; r < 2; r++) {
                    boolean on = KeyFocus.logsKey(kind, d, true, r);
                    if (kind == KeyRouting.KIND_OTHER || d == KeyRouting.DEFAULT || d == KeyRouting.TO_TERMINAL || r > 0) {
                        assertFalse("kind=" + kind + " d=" + d + " r=" + r, on);
                    } else {
                        assertTrue(on);
                        logged++;
                    }
                    assertFalse(KeyFocus.logsKey(kind, d, false, r)); // releases never
                }
            }
        }
        assertEquals(5 * 7, logged);
        assertNull(KeyFocus.chordName(KeyRouting.KIND_OTHER));
        assertNotNull(KeyFocus.chordName(KeyRouting.KIND_SESSION_NEXT));
        assertTrue(KeyFocus.logsCardKey(KeyRouting.TO_CARD, true, 0));
        assertFalse(KeyFocus.logsCardKey(KeyRouting.TO_CARD, true, 1));
        assertFalse(KeyFocus.logsCardKey(KeyRouting.CONSUME, true, 0));
        assertEquals("chrome Ctrl+Tab -> ENTER_CHROME touch=T>T target=bar/ImageView#- focus=ok fitm=9",
            KeyFocus.diagLine("chrome", KeyFocus.chordName(KeyRouting.KIND_CHROME_FORWARD),
                KeyFocus.decisionName(KeyRouting.ENTER_CHROME), true, true, "bar/ImageView#-", true, 9));
        assertEquals("session Ctrl+PgDn -> SESSION_NEXT touch=T>T target=none focus=-",
            KeyFocus.diagLine("session", "Ctrl+PgDn", "SESSION_NEXT", true, true, null, null, -1));
        assertEquals("chrome Ctrl+Tab +1f focused=bar/ImageView#- touch=T chrome=on",
            KeyFocus.diagFocusLine("chrome", "Ctrl+Tab", "bar/ImageView#-", true, true));
        assertEquals("ConsoluKeys", KeyFocus.LOG_TAG);
    }
}

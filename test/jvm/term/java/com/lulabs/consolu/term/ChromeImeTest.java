package com.lulabs.consolu.term;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * Lu Labs (Consolu) fix8b-ime (OBS-B): system Back with the soft keyboard up after a chrome-mode round trip left the
 * workspace (the design notes OBS-B, emulator logcat L6).
 *
 * <p>{@link Platform} models what L6 shows: with the keyboard on screen, a focus move from the terminal to a view that isn't
 * a text editor unregisters the input method's back callback from the window, and focus coming back to the terminal
 * registers nothing; only a fresh show registers it. A system Back goes to that callback when it is registered, else to the
 * Activity's default handling (the workspace's {@code finishAfterTransition}). {@link Workspace} replays the old and the new
 * WorkspaceActivity sequences (chrome mode by Ctrl+Tab, KeyRouting) against it using the pure decisions in {@link ChromeIme}.
 */
public class ChromeImeTest {

    // ------------------------------------------------------------------------------------------------ the model

    static final String TERM = "term";
    static final String BAR = "bar/ImageView";
    static final String CHIP = "chip";

    static final class Platform {
        /** The soft keyboard is on screen (window insets: ime visible). */
        boolean imeShown;
        /** The input method's back callback is registered on the workspace window. */
        boolean imeBackCb;
        String focus = TERM;
        /** The view the input method serves (the last input start). */
        String served = TERM;
        /** The insets-controller hide works (false = a broken platform where nothing hides it). */
        boolean hideWorks = true;
        int hideCalls;
        int showCalls;

        /** A focus move inside the window, and the input start that follows it. */
        void focusTo(String v) {
            if (v.equals(focus)) return;
            focus = v;
            // L6 19:04:55.519: `sendCancelIfRunning … ImeCallback=ImeOnBackInvokedCallback` when focus left the terminal
            // with the keyboard up; 19:05:15 (focus back on the terminal): nothing registered it again.
            if (imeShown && !v.equals(served)) imeBackCb = false;
            served = v;
        }

        /** IMM.hideSoftInputFromWindow (TerminalScreen.hideKeyboard): served by the window's served view. */
        boolean hideFromServed() {
            hideCalls++;
            if (served == null || !hideWorks) return false;
            imeShown = false;
            imeBackCb = false;
            return true;
        }

        /** The safety net's hide: WindowInsetsController + IMM (needs no served view). */
        void hideAnyRoute() {
            hideCalls++;
            if (!hideWorks) return;
            imeShown = false;
            imeBackCb = false;
        }

        /** TerminalScreen.showKeyboard: focus on the terminal, then (posted) showSoftInput = a fresh show. */
        boolean showFor(String v) {
            showCalls++;
            focusTo(v);
            if (!TERM.equals(served)) return false;
            imeShown = true;
            imeBackCb = true; // a fresh show registers the input method's back callback
            return true;
        }

        /** System Back: the input method's callback when registered, else the Activity's default handling. */
        String back(Workspace ws) {
            if (imeShown && imeBackCb) {
                imeShown = false;
                imeBackCb = false;
                return "ime";
            }
            return ws.finishAfterTransition();
        }
    }

    static final class Workspace {
        final Platform p;
        final boolean fixA;
        final boolean net;
        boolean chrome;
        boolean hid;
        boolean netPending;
        boolean resumed = true;
        boolean ready = true;
        boolean overlay;
        boolean finished;
        int activityBacks;
        String target = BAR;

        Workspace(Platform p, boolean fixA, boolean net) {
            this.p = p;
            this.fixA = fixA;
            this.net = net;
        }

        /** Ctrl+Tab: enter chrome mode from the terminal, or (in chrome mode) EXIT_CHROME. */
        void ctrlTab() {
            if (chrome) exit(ChromeIme.EXIT_KEY);
            else enter();
        }

        void enter() {
            if (fixA) {
                boolean ime = p.imeShown;
                if (ChromeIme.hideOnEnter(ime)) p.hideFromServed(); // before focus moves: the terminal is still served
                hid = ChromeIme.rememberOnEnter(chrome, hid, ime);
            }
            chrome = true;
            if (target == null) { // nothing to focus: chrome mode ends at once
                exit(ChromeIme.EXIT_FAILED);
                return;
            }
            p.focusTo(target);
        }

        void exit(int reason) {
            if (!chrome) return;
            chrome = false;
            boolean h = hid;
            hid = false;
            if (reason == ChromeIme.EXIT_KEY || reason == ChromeIme.EXIT_FAILED) p.focusTo(TERM);
            if (fixA && ChromeIme.reshowOnExit(reason, h, ready)
                && ChromeIme.reshowStillWanted(resumed, chrome, ready, overlay)) {
                p.showFor(TERM);
            }
        }

        /** A tap on the terminal: touch exit first (KeyFocus.onTouch), then TerminalScreen.onSingleTapUp shows the keyboard. */
        void tapTerminal() {
            exit(ChromeIme.EXIT_TOUCH);
            p.focusTo(TERM);
            if (!p.imeShown) p.showFor(TERM);
        }

        /** A tap on a session chip (selects it; no keyboard). */
        void tapChip() {
            exit(ChromeIme.EXIT_TOUCH);
        }

        /** Activity default Back → finishAfterTransition (the workspace override when [net]). */
        String finishAfterTransition() {
            activityBacks++;
            if (net) {
                int d = ChromeIme.backAtActivity(p.imeShown, netPending);
                if (d == ChromeIme.BACK_HIDE_IME) {
                    netPending = true;
                    p.hideAnyRoute();
                    return "net";
                }
            }
            finished = true;
            return "left";
        }

        /** The global layout listener after the keyboard moved. */
        void layout() {
            netPending = ChromeIme.hidePendingAfterLayout(netPending, p.imeShown);
        }
    }

    static Platform withImeUp() {
        Platform p = new Platform();
        p.showFor(TERM); // the tap that opened it
        p.showCalls = 0;
        return p;
    }

    // ------------------------------------------------------------------------------------------------ OBS-B

    @Test
    public void oldRoundTripWithImeUpLeavesOnBack_modelMatchesL6() {
        // 19:01:01 / 19:02:55: Back with the keyboard up only hid it.
        Platform p = withImeUp();
        Workspace old = new Workspace(p, false, false);
        assertEquals("ime", p.back(old));
        assertFalse(old.finished);
        // R3 19:04:54 / 19:05:15: Ctrl+Tab → Back ImageView, Ctrl+Tab → terminal, keyboard left up. 19:06:09: Back left.
        p.showFor(TERM);
        old.ctrlTab();
        assertEquals(BAR, p.focus);
        assertTrue(p.imeShown);
        assertFalse("callback unregistered at the switch", p.imeBackCb);
        old.ctrlTab();
        assertEquals(TERM, p.focus);
        assertTrue(p.imeShown);
        assertFalse("nothing re-registered it", p.imeBackCb);
        assertEquals("left", p.back(old));
        assertTrue(old.finished);
    }

    @Test
    public void roundTripWithImeUpBackOnlyHidesTheKeyboard() {
        Platform p = withImeUp();
        Workspace ws = new Workspace(p, true, false);
        ws.ctrlTab(); // enter: keyboard hidden while the terminal is still focused
        assertTrue(ws.chrome);
        assertEquals(BAR, p.focus);
        assertFalse(p.imeShown);
        assertTrue(ws.hid);
        assertEquals(1, p.hideCalls);
        ws.ctrlTab(); // exit by key: re-shown through the terminal's show path
        assertFalse(ws.chrome);
        assertEquals(TERM, p.focus);
        assertTrue(p.imeShown);
        assertTrue("a fresh show registered the callback", p.imeBackCb);
        assertEquals(1, p.showCalls);
        assertFalse(ws.hid);
        assertEquals("ime", p.back(ws));
        assertFalse(ws.finished);
        assertFalse(p.imeShown);
        assertEquals(0, ws.activityBacks);
        // The next Back (keyboard down) leaves as always.
        assertEquals("left", p.back(ws));
        assertTrue(ws.finished);
    }

    @Test
    public void escAndCtrlShiftTabExitsBehaveTheSame() {
        for (int i = 0; i < 2; i++) {
            Platform p = withImeUp();
            Workspace ws = new Workspace(p, true, false);
            ws.target = i == 0 ? BAR : "keybar/last"; // Ctrl+Tab → first control; Ctrl+Shift+Tab → last
            ws.enter();
            assertFalse(p.imeShown);
            ws.exit(ChromeIme.EXIT_KEY); // Esc / Ctrl+Tab / Ctrl+Shift+Tab in chrome mode = KeyRouting.EXIT_CHROME
            assertTrue(p.imeShown);
            assertEquals("ime", p.back(ws));
            assertFalse(ws.finished);
        }
    }

    @Test
    public void roundTripWithImeDownStaysDown() {
        Platform p = new Platform();
        Workspace ws = new Workspace(p, true, true);
        ws.ctrlTab();
        assertFalse(ws.hid);
        assertEquals(0, p.hideCalls);
        ws.ctrlTab();
        assertFalse(p.imeShown);
        assertEquals(0, p.showCalls);
        // Back with the keyboard down closes the workspace, as it always did.
        assertEquals("left", p.back(ws));
        assertTrue(ws.finished);
    }

    @Test
    public void touchExitNeverReshows_theTapDecides() {
        Platform p = withImeUp();
        Workspace ws = new Workspace(p, true, true);
        ws.ctrlTab();
        ws.tapChip(); // a touch in chrome mode on a chip: chrome ends, no keyboard
        assertFalse(ws.chrome);
        assertFalse(ws.hid);
        assertFalse(p.imeShown);
        assertEquals(0, p.showCalls);
        // A tap on the terminal opens it itself (TerminalScreen.onSingleTapUp), a fresh show: Back only hides it.
        ws.ctrlTab();
        ws.tapTerminal();
        assertTrue(p.imeShown);
        assertEquals(1, p.showCalls);
        assertEquals("ime", p.back(ws));
        assertFalse(ws.finished);
    }

    @Test
    public void sheetPauseFocusAndNotReadyExitsForgetIt() {
        int[] reasons = {ChromeIme.EXIT_OVERLAY, ChromeIme.EXIT_PAUSE, ChromeIme.EXIT_FOCUS, ChromeIme.EXIT_NOT_READY,
            ChromeIme.EXIT_TOUCH};
        for (int r : reasons) {
            Platform p = withImeUp();
            Workspace ws = new Workspace(p, true, false);
            ws.enter();
            assertTrue(ws.hid);
            ws.exit(r);
            assertFalse(ChromeIme.reasonName(r), ws.hid);
            assertFalse(ChromeIme.reasonName(r), p.imeShown);
            assertEquals(ChromeIme.reasonName(r), 0, p.showCalls);
            assertFalse(ChromeIme.reshowOnExit(r, true, true));
            assertEquals("FORGET", ChromeIme.exitDecision(r, true, true));
        }
    }

    @Test
    public void failedEntryPutsTheKeyboardBack() {
        Platform p = withImeUp();
        Workspace ws = new Workspace(p, true, false);
        ws.target = null; // no chrome control to focus
        ws.ctrlTab();
        assertFalse(ws.chrome);
        assertEquals(TERM, p.focus);
        assertTrue(p.imeShown);
        assertTrue(p.imeBackCb);
        assertEquals("ime", p.back(ws));
        assertFalse(ws.finished);
    }

    @Test
    public void reshowTable() {
        assertTrue(ChromeIme.reshowOnExit(ChromeIme.EXIT_KEY, true, true));
        assertTrue(ChromeIme.reshowOnExit(ChromeIme.EXIT_FAILED, true, true));
        assertFalse("keyboard was down", ChromeIme.reshowOnExit(ChromeIme.EXIT_KEY, false, true));
        assertFalse("terminal not ready", ChromeIme.reshowOnExit(ChromeIme.EXIT_KEY, true, false));
        for (int r = ChromeIme.EXIT_TOUCH; r <= ChromeIme.EXIT_NOT_READY; r++) assertFalse(ChromeIme.reshowOnExit(r, true, true));
        assertEquals("RESHOW", ChromeIme.exitDecision(ChromeIme.EXIT_KEY, true, true));
        assertEquals("FORGET", ChromeIme.exitDecision(ChromeIme.EXIT_KEY, true, false));
        assertEquals("NONE", ChromeIme.exitDecision(ChromeIme.EXIT_KEY, false, true));
        // The posted re-show is dropped if anything changed before it ran.
        assertTrue(ChromeIme.reshowStillWanted(true, false, true, false));
        assertFalse(ChromeIme.reshowStillWanted(false, false, true, false));
        assertFalse(ChromeIme.reshowStillWanted(true, true, true, false));
        assertFalse(ChromeIme.reshowStillWanted(true, false, false, false));
        assertFalse(ChromeIme.reshowStillWanted(true, false, true, true));
    }

    @Test
    public void enterTable() {
        assertTrue(ChromeIme.hideOnEnter(true));
        assertFalse(ChromeIme.hideOnEnter(false));
        assertEquals("HIDE", ChromeIme.enterDecision(true));
        assertEquals("KEEP", ChromeIme.enterDecision(false));
        assertTrue(ChromeIme.rememberOnEnter(false, false, true));
        assertFalse(ChromeIme.rememberOnEnter(false, false, false));
        assertFalse("a new chrome mode starts fresh", ChromeIme.rememberOnEnter(false, true, false));
        assertTrue("already in chrome mode: the hidden keyboard stays remembered", ChromeIme.rememberOnEnter(true, true, false));
        assertTrue(ChromeIme.rememberOnEnter(true, false, true));
    }

    // ------------------------------------------------------------------------------------------------ (B) the safety net

    @Test
    public void backNetCatchesALostCallbackAndStays() {
        // Fix A bypassed (e.g. some other focus trip with the keyboard up): the old sequence, net on.
        Platform p = withImeUp();
        Workspace ws = new Workspace(p, false, true);
        ws.ctrlTab();
        ws.ctrlTab();
        assertTrue(p.imeShown);
        assertFalse(p.imeBackCb);
        assertEquals("net", p.back(ws));
        assertFalse(ws.finished);
        assertFalse(p.imeShown);
        assertTrue(ws.netPending);
        ws.layout(); // the keyboard is seen gone
        assertFalse(ws.netPending);
        assertEquals("left", p.back(ws)); // keyboard down: Back closes the workspace as usual
        assertTrue(ws.finished);
    }

    @Test
    public void backNetNeverTrapsWhenTheHideDoesNotTake() {
        Platform p = withImeUp();
        p.hideWorks = false;
        Workspace ws = new Workspace(p, false, true);
        ws.ctrlTab();
        ws.ctrlTab();
        assertEquals("net", p.back(ws));
        ws.layout(); // still visible: the hide stays pending
        assertTrue(ws.netPending);
        assertEquals("left", p.back(ws)); // second Back leaves
        assertTrue(ws.finished);
    }

    @Test
    public void backNetIsIdleWhileTheInputMethodTakesBack() {
        Platform p = withImeUp();
        Workspace ws = new Workspace(p, true, true);
        assertEquals("ime", p.back(ws));
        p.showFor(TERM);
        ws.ctrlTab();
        ws.ctrlTab();
        assertEquals("ime", p.back(ws));
        assertEquals("the Activity never saw a Back", 0, ws.activityBacks);
    }

    @Test
    public void backTable() {
        assertEquals(ChromeIme.BACK_HIDE_IME, ChromeIme.backAtActivity(true, false));
        assertEquals(ChromeIme.BACK_LEAVE, ChromeIme.backAtActivity(true, true));
        assertEquals(ChromeIme.BACK_LEAVE, ChromeIme.backAtActivity(false, false));
        assertEquals(ChromeIme.BACK_LEAVE, ChromeIme.backAtActivity(false, true));
        assertTrue(ChromeIme.hidePendingAfterLayout(true, true));
        assertFalse(ChromeIme.hidePendingAfterLayout(true, false));
        assertFalse(ChromeIme.hidePendingAfterLayout(false, true));
        assertEquals("HIDE_STAY", ChromeIme.backDecision(ChromeIme.BACK_HIDE_IME));
        assertEquals("LEAVE", ChromeIme.backDecision(ChromeIme.BACK_LEAVE));
    }

    // ------------------------------------------------------------------------------------------------ diagnostics

    @Test
    public void diagnosticsLines() {
        assertEquals("ime enter Ctrl+Tab ime=up hid=n -> HIDE res=ok",
            ChromeIme.imeLine("enter", "Ctrl+Tab", true, false, ChromeIme.enterDecision(true), Boolean.TRUE));
        assertEquals("ime enter Ctrl+Shift+Tab ime=down hid=n -> KEEP res=-",
            ChromeIme.imeLine("enter", "Ctrl+Shift+Tab", false, false, ChromeIme.enterDecision(false), null));
        assertEquals("ime exit key ime=down hid=y -> RESHOW res=-",
            ChromeIme.imeLine("exit", ChromeIme.reasonName(ChromeIme.EXIT_KEY), false, true,
                ChromeIme.exitDecision(ChromeIme.EXIT_KEY, true, true), null));
        assertEquals("ime reshow Esc ime=down hid=y -> SHOW res=FAIL",
            ChromeIme.imeLine("reshow", "Esc", false, true, "SHOW", Boolean.FALSE));
        assertEquals("ime back Back ime=up hid=n -> HIDE_STAY res=ok",
            ChromeIme.imeLine("back", "Back", true, false, ChromeIme.backDecision(ChromeIme.BACK_HIDE_IME), Boolean.TRUE));
        String[] names = {"key", "failed", "touch", "sheet", "pause", "focus", "not-ready"};
        for (int r = ChromeIme.EXIT_KEY; r <= ChromeIme.EXIT_NOT_READY; r++) assertEquals(names[r - 1], ChromeIme.reasonName(r));
        assertEquals("r99", ChromeIme.reasonName(99));
        // The chord names come from KeyFocus (the shell's keys are never named there).
        assertEquals("Esc", KeyFocus.chordName(KeyRouting.KIND_ESCAPE));
        assertNull(KeyFocus.chordName(KeyRouting.KIND_OTHER));
    }
}

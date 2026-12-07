package com.lulabs.consolu.term;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.Test;

/**
 * Lu Labs (Consolu) fix9-bind (RC7-E02): a key typed on a failed session's card ran into another session's shell
 * (the design notes RC7-E02, emulator, RC7 vc7, 2/2: {@code x}, {@code y} on A's prompt).
 *
 * <p>{@link Screen} mirrors term/TerminalScreen's session list (its auto-select rules in addSession / removeSession, the
 * single TerminalView that stays attached to the last selected session) and every input funnel with the guards fix9-bind
 * put on it (TerminalScreen + termux TerminalView). {@link Workspace} mirrors ui/workspace/WorkspaceActivity's
 * {@code sync()} and its key routing order (KeyRouting.sessionRoute → route → cardRoute → the focused view). Each test
 * replays a sequence and reads the bytes each session received. {@code legacy} replays the code before the fix (no gate,
 * no setInputTarget) to show the model reproduces the bug.
 */
public class InputGateTest {

    // ------------------------------------------------------------------------------------------------ the model

    static final String TERM = "term", CARD = "card", BAR = "bar";
    static final String DROPPED = "DROPPED", PLATFORM = "PLATFORM";

    /** term/TerminalScreen: entries, mCurrent, the view's attached session, the input gate. */
    static final class Screen {
        final boolean legacy;
        final List<String> entries = new ArrayList<>();
        final Map<String, Boolean> running = new HashMap<>();
        String current;
        /** The TerminalView's mTermSession: never cleared by removeSession (upstream attachSession(null) isn't used). */
        String attached;
        boolean targetSet;
        String target;
        boolean open = true;
        /** TerminalView.setInputBlocked. */
        boolean blocked;
        boolean gestureLive;
        boolean flingRunning;
        String a11y = "Terminal";
        int closes, opens;
        final Map<String, StringBuilder> wire = new LinkedHashMap<>();
        final List<String> log = new ArrayList<>();

        Screen(boolean legacy) {
            this.legacy = legacy;
            apply(); // the constructor: no session yet
        }

        String wire(String id) {
            StringBuilder b = wire.get(id);
            return b == null ? "" : b.toString();
        }

        void add(String id) {
            entries.add(id);
            running.put(id, true);
            if (current == null) select(id);
            apply();
        }

        void remove(String id) {
            int idx = entries.indexOf(id);
            if (idx < 0) return;
            entries.remove(id);
            if (id.equals(current)) {
                current = null;
                if (!entries.isEmpty()) {
                    select(entries.get(Math.max(0, Math.min(idx, entries.size()) - 1)));
                    return;
                }
            }
            apply();
        }

        void select(String id) {
            if (!entries.contains(id) || id.equals(current)) return;
            current = id;
            attached = id;
            apply();
        }

        void setInputTarget(String id) {
            if (legacy) return; // the old screen had no such call
            targetSet = true;
            target = id;
            if (id != null && entries.contains(id) && !id.equals(current)) {
                select(id);
                return;
            }
            apply();
        }

        boolean inputOpen() {
            return legacy ? current != null || attached != null : InputGate.open(targetSet, target, current);
        }

        void apply() {
            if (legacy) return;
            boolean now = inputOpen();
            int t = InputGate.transition(open, now);
            if (t == InputGate.STAY) return;
            open = now;
            if (t == InputGate.CLOSE) {
                closes++;
                blocked = true;
                flingRunning = false; // setInputBlocked: mScroller.abortAnimation()
                a11y = "Terminal";
                if (gestureLive) gestureLive = false; // TermFrame.cancelGesture
            } else {
                opens++;
                blocked = false;
                a11y = transcript(current);
            }
            log.add(InputGate.transitionLine(t, current != null, 0));
        }

        /** What a running session's TerminalView would read out (a11y enabled): only the open view refreshes it. */
        static String transcript(String id) {
            return "transcript of " + id;
        }

        /** termux TerminalView.onScreenUpdated() for output of the current session. */
        void output() {
            if (legacy || !blocked) a11y = transcript(attached);
        }

        private void write(String id, String bytes) {
            if (id == null) return;
            if (!Boolean.TRUE.equals(running.get(id))) return; // the session's own isRunning() guards
            StringBuilder b = wire.get(id);
            if (b == null) wire.put(id, b = new StringBuilder());
            b.append(bytes);
        }

        /** A hardware key that reached the focused TerminalView (onKeyDown → client.onKeyDown → the view's writes). */
        String hwKey(String ch, boolean system) {
            if (attached == null) return DROPPED; // mEmulator == null: the view swallows it
            if (!legacy && !inputOpen()) {
                if (InputGate.consumeKeyWhileClosed(system)) return DROPPED;
                return PLATFORM;
            }
            if (system) return PLATFORM;
            if (current == null) {
                // client.onKeyDown returned false: the view kept writing to its attached session (the old leak)
                if (!legacy && blocked) return DROPPED;
            }
            if (!legacy && blocked) return DROPPED; // the view's own guard
            write(attached, ch);
            return "WROTE:" + attached;
        }

        /** IME commitText → sendTextToTerminal → inputCodePoint (view guard) → client.onCodePoint (client guard). */
        void imeCommit(String text) {
            if (attached == null) return;
            if (!legacy && blocked) return;
            if (!legacy && !inputOpen()) return;
            write(attached, text);
        }

        boolean composingShown(String text) {
            return legacy ? current != null && !text.isEmpty() : InputGate.showsComposing(inputOpen(), !text.isEmpty());
        }

        /** Key bar: onText / sendKeyCode (TerminalScreen guards) → inputCodePoint / handleKeyCode (view guards). */
        void keyBar(String bytes) {
            if (!legacy && !inputOpen()) return;
            if (current == null) return;
            if (!legacy && blocked) return;
            write(attached, bytes);
        }

        /** Suggestion / snippet chip: applySuggestion writes the current entry's session. */
        void chip(String bytes) {
            if (!legacy && !inputOpen()) return;
            if (current == null) return;
            write(current, bytes);
        }

        /** pasteText: returns the runnable the host may run later (multi-line confirm). */
        Runnable paste(final String text) {
            final String e = current;
            if (!legacy && !inputOpen()) return null;
            if (e == null) return null;
            return new Runnable() {
                @Override
                public void run() {
                    if (!legacy && !InputGate.deliverDeferred(e, current, inputOpen())) return;
                    write(e, text);
                }
            };
        }

        /** Mouse wheel over the terminal: TermFrame.dispatchGenericMotionEvent → doScroll → sendMouseEventCode. */
        void wheel() {
            if (!legacy && !InputGate.dispatchGenericMotion(inputOpen())) return;
            if (attached == null) return;
            if (!legacy && blocked) return;
            write(attached, "<wheel>");
        }

        /** A touch event through TermFrame.dispatchTouchEvent; a DOWN with mouse tracking writes a click report. */
        void touch(int action) {
            int d = legacy ? InputGate.TOUCH_DISPATCH : InputGate.touch(inputOpen(), gestureLive);
            if (d == InputGate.TOUCH_CANCEL) gestureLive = false;
            if (d != InputGate.TOUCH_DISPATCH) return;
            gestureLive = InputGate.gestureLiveAfter(d, action, gestureLive);
            if (action == InputGate.ACTION_DOWN && attached != null && (legacy || !blocked)) write(attached, "<click>");
        }

        /** A fling started earlier keeps posting doScroll until it finishes or is aborted. */
        void flingTick() {
            if (!flingRunning || attached == null) return;
            if (!legacy && blocked) return;
            write(attached, "<fling>");
        }

        boolean backIsEscape(boolean setting) {
            return legacy ? setting : InputGate.backIsEscape(setting, inputOpen());
        }
    }

    /** ui/workspace/WorkspaceActivity: sessions, which have a terminal, sync(), key routing. */
    static final class Workspace {
        final Screen term;
        /** Session id → connected (CONNECTED) or not (connecting / failed / reconnecting / ended). */
        final LinkedHashMap<String, Boolean> sessions = new LinkedHashMap<>();
        /** Sessions TermSessions has a terminal for. */
        final List<String> terminals = new ArrayList<>();
        final List<String> shown = new ArrayList<>();
        String currentId;
        String focus = TERM;

        Workspace(boolean legacy) {
            term = new Screen(legacy);
        }

        void connect(String id) { // a session that reached its shell
            sessions.put(id, true);
            if (!terminals.contains(id)) terminals.add(id);
            sync();
        }

        void connecting(String id) { // CONNECTING / FAILED before a shell / CONNECTED before the shell opened
            sessions.put(id, false);
            sync();
        }

        void loseTerminal(String id) { // RECONNECTING without a terminal: TermSessions dropped it
            sessions.put(id, false);
            terminals.remove(id);
            sync();
        }

        void close(String id) {
            sessions.remove(id);
            terminals.remove(id);
            sync();
        }

        void sync() {
            if (currentId == null || !sessions.containsKey(currentId)) {
                String live = null, last = null;
                for (Map.Entry<String, Boolean> e : sessions.entrySet()) {
                    last = e.getKey();
                    if (e.getValue()) live = e.getKey();
                }
                currentId = live != null ? live : last;
            }
            for (String id : new ArrayList<>(shown)) {
                if (!sessions.containsKey(id) || !terminals.contains(id)) {
                    term.remove(id);
                    shown.remove(id);
                }
            }
            for (String id : sessions.keySet()) {
                if (terminals.contains(id) && !shown.contains(id)) {
                    term.add(id);
                    shown.add(id);
                }
            }
            term.setInputTarget(currentId);
            if (currentId != null && shown.contains(currentId) && !currentId.equals(term.current)) term.select(currentId);
            if (!ready() && focus.equals(BAR)) focus = TERM; // RC4-02 park: focus stays on / goes to the terminal
        }

        void select(String id) {
            if (id.equals(currentId)) return;
            currentId = id;
            sync();
        }

        void step(int dir) {
            List<String> ids = new ArrayList<>(sessions.keySet());
            int i = ids.indexOf(currentId);
            select(ids.get(((i + dir) % ids.size() + ids.size()) % ids.size()));
        }

        boolean ready() {
            return currentId != null && Boolean.TRUE.equals(sessions.get(currentId)) && shown.contains(currentId);
        }

        /** routeKeyInner, then the focused view (a typing key: {@code ch}). Returns what happened. */
        String key(int keyCode, boolean ctrl, boolean shift, boolean system, String ch) {
            int kind = KeyRouting.kind(keyCode, ctrl, shift, false, false);
            boolean onTerm = focus.equals(TERM);
            int sr = KeyRouting.sessionRoute(system, kind, true, 0, false, sessions.size(), onTerm, onTerm);
            if (sr == KeyRouting.SESSION_NEXT) { step(+1); return "SESSION_NEXT"; }
            if (sr == KeyRouting.SESSION_PREV) { step(-1); return "SESSION_PREV"; }
            if (sr == KeyRouting.CONSUME) return "CONSUME";
            int r = KeyRouting.route(system, kind, true, 0, ready(), false, true, onTerm, onTerm, false);
            if (r == KeyRouting.ENTER_CHROME || r == KeyRouting.ENTER_CHROME_BACK) { focus = BAR; return "ENTER_CHROME"; }
            if (r == KeyRouting.CONSUME) return "CONSUME";
            if (r == KeyRouting.TO_TERMINAL) focus = TERM;
            if (!ready()) {
                int c = KeyRouting.cardRoute(system, KeyRouting.isNavKey(keyCode, ctrl, false, false), true, false, onTerm,
                    false, true, 0, 10_000L, 0L, false);
                if (c == KeyRouting.TO_CARD) { focus = CARD; return "TO_CARD"; }
                if (c == KeyRouting.CONSUME) return "CONSUME";
            }
            if (!focus.equals(TERM)) return system ? PLATFORM : "PRESS:" + focus; // a focused button takes Enter / Space
            return term.hwKey(ch, system);
        }

        String type(String ch) {
            return key(29 /* KEYCODE_A, any typing key */, false, false, false, ch);
        }
    }

    static final int ENTER = 66, BACK = 4, VOLUME_UP = 24;

    /** The RC7-E02 setup: A connected (terminal on screen), B quick-connected and failed before a shell. */
    static Workspace rc7(boolean legacy) {
        Workspace w = new Workspace(legacy);
        w.connect("A");
        w.connecting("B"); // NXDOMAIN: FAILED, never a terminal
        w.select("A");
        w.term.closes = 0; // the constructor's close and the first open aren't part of a replay
        w.term.opens = 0;
        return w;
    }

    // ------------------------------------------------------------------------------------------------ the pure rules

    @Test
    public void openOnlyForTheSelectedSession() {
        assertTrue(InputGate.open(true, "A", "A"));
        assertFalse(InputGate.open(true, "B", "A"));
        assertFalse(InputGate.open(true, null, "A"));
        assertFalse(InputGate.open(true, "A", null));
        assertFalse(InputGate.open(true, null, null));
        // follow mode (term/UiBinding never sets a target): the current session takes input, none = closed
        assertTrue(InputGate.open(false, null, "A"));
        assertTrue(InputGate.open(false, "B", "A"));
        assertFalse(InputGate.open(false, null, null));
    }

    @Test
    public void transitions() {
        assertEquals(InputGate.STAY, InputGate.transition(true, true));
        assertEquals(InputGate.STAY, InputGate.transition(false, false));
        assertEquals(InputGate.CLOSE, InputGate.transition(true, false));
        assertEquals(InputGate.OPEN, InputGate.transition(false, true));
    }

    @Test
    public void systemKeysAndBackWhileClosed() {
        assertTrue("typing is consumed", InputGate.consumeKeyWhileClosed(false));
        assertFalse("Back / volume go on to the platform", InputGate.consumeKeyWhileClosed(true));
        assertTrue(InputGate.backIsEscape(true, true));
        assertFalse("closed: Back stays Back", InputGate.backIsEscape(true, false));
        assertFalse(InputGate.backIsEscape(false, true));
        assertFalse(InputGate.backIsEscape(false, false));
    }

    @Test
    public void accessibilityAndComposing() {
        assertTrue(InputGate.exposesTranscript(true));
        assertFalse(InputGate.exposesTranscript(false));
        assertTrue(InputGate.showsComposing(true, true));
        assertFalse(InputGate.showsComposing(false, true));
        assertFalse(InputGate.showsComposing(true, false));
    }

    @Test
    public void deferredPaste() {
        assertTrue(InputGate.deliverDeferred("A", "A", true));
        assertFalse("switched away before the confirm", InputGate.deliverDeferred("A", "B", true));
        assertFalse("gate closed at confirm time", InputGate.deliverDeferred("A", "A", false));
        assertFalse(InputGate.deliverDeferred("A", null, false));
        assertFalse(InputGate.deliverDeferred(null, "A", true));
    }

    @Test
    public void touchDecisions() {
        assertEquals(InputGate.TOUCH_DISPATCH, InputGate.touch(true, false));
        assertEquals(InputGate.TOUCH_DISPATCH, InputGate.touch(true, true));
        assertEquals(InputGate.TOUCH_DROP, InputGate.touch(false, false));
        assertEquals(InputGate.TOUCH_CANCEL, InputGate.touch(false, true));
        int move = 2; // MotionEvent.ACTION_MOVE
        assertTrue(InputGate.gestureLiveAfter(InputGate.TOUCH_DISPATCH, InputGate.ACTION_DOWN, false));
        assertTrue(InputGate.gestureLiveAfter(InputGate.TOUCH_DISPATCH, move, true));
        assertFalse(InputGate.gestureLiveAfter(InputGate.TOUCH_DISPATCH, move, false));
        assertFalse(InputGate.gestureLiveAfter(InputGate.TOUCH_DISPATCH, InputGate.ACTION_UP, true));
        assertFalse(InputGate.gestureLiveAfter(InputGate.TOUCH_DISPATCH, InputGate.ACTION_CANCEL, true));
        assertFalse(InputGate.gestureLiveAfter(InputGate.TOUCH_CANCEL, move, true));
        assertFalse(InputGate.gestureLiveAfter(InputGate.TOUCH_DROP, InputGate.ACTION_DOWN, false));
        assertTrue(InputGate.dispatchGenericMotion(true));
        assertFalse(InputGate.dispatchGenericMotion(false));
    }

    /** The MotionEvent constants match android.view.MotionEvent (compile-time constants, inlined from android.jar). */
    @Test
    public void motionConstantsMatchAndroid() {
        assertEquals(android.view.MotionEvent.ACTION_DOWN, InputGate.ACTION_DOWN);
        assertEquals(android.view.MotionEvent.ACTION_UP, InputGate.ACTION_UP);
        assertEquals(android.view.MotionEvent.ACTION_CANCEL, InputGate.ACTION_CANCEL);
        assertEquals(android.view.MotionEvent.ACTION_MOVE, 2);
        assertEquals(android.view.KeyEvent.KEYCODE_ENTER, ENTER);
        assertEquals(android.view.KeyEvent.KEYCODE_BACK, BACK);
        assertEquals(android.view.KeyEvent.KEYCODE_VOLUME_UP, VOLUME_UP);
        assertEquals(android.view.KeyEvent.KEYCODE_A, 29);
    }

    @Test
    public void logLinesCarryNoIdsOrCharacters() {
        assertEquals("gate close cur=other", InputGate.transitionLine(InputGate.CLOSE, true, 0));
        assertEquals("gate close cur=none", InputGate.transitionLine(InputGate.CLOSE, false, 0));
        assertEquals("gate open dropped=2", InputGate.transitionLine(InputGate.OPEN, true, 2));
        assertEquals("gate drop key n=1", InputGate.dropLine(InputGate.KIND_KEY, 1));
        assertTrue(InputGate.logsDrop(InputGate.KIND_KEY, 0));
        assertFalse("auto-repeat isn't logged", InputGate.logsDrop(InputGate.KIND_KEY, 3));
        assertTrue(InputGate.logsDrop(InputGate.KIND_PASTE, 0));
    }

    // ------------------------------------------------------------------------------------------------ RC7-E02 replays

    /** The model reproduces the emulator's finding on the old code: x and y land in A's shell. */
    @Test
    public void legacyReproducesRc7E02() {
        Workspace w = rc7(true);
        w.select("B");
        assertEquals("A", w.term.current);
        assertEquals("WROTE:A", w.type("x"));
        w.select("A");
        w.step(+1); // Ctrl+PgDn from A to B
        assertEquals("B", w.currentId);
        assertEquals("WROTE:A", w.type("y"));
        assertEquals("xy", w.term.wire("A"));
        w.term.output();
        assertEquals("the focused view behind B's card reads A", Screen.transcript("A"), w.term.a11y);
    }

    /** A → failed B (chip tap) → A: nothing reaches A from B's card; the first key back on A goes to A. */
    @Test
    public void aToFailedBToA() {
        Workspace w = rc7(false);
        assertTrue(w.term.inputOpen());
        w.select("B"); // chip tap
        assertEquals("the screen still shows A behind the card", "A", w.term.current);
        assertFalse(w.term.inputOpen());
        assertTrue(w.term.blocked);
        assertEquals(DROPPED, w.type("x"));
        w.term.imeCommit("z");
        w.term.keyBar("\u001b");
        w.term.chip("ls");
        assertNull("paste is dropped at once", w.term.paste("p"));
        w.term.wheel();
        w.term.touch(InputGate.ACTION_DOWN);
        assertFalse(w.term.composingShown("zh"));
        w.term.output(); // A keeps printing behind the card
        assertEquals("Terminal", w.term.a11y);
        assertEquals("", w.term.wire("A"));
        assertEquals("", w.term.wire("B"));

        w.select("A");
        assertTrue(w.term.inputOpen());
        assertFalse(w.term.blocked);
        assertEquals(Screen.transcript("A"), w.term.a11y);
        assertEquals("first key back on A", "WROTE:A", w.type("q"));
        assertEquals("q", w.term.wire("A"));
    }

    /** The same by keyboard: Ctrl+PgDn to B, typing dropped, Ctrl+PgUp back to A, the first key goes to A. */
    @Test
    public void ctrlPageDownToFailedBAndBack() {
        Workspace w = rc7(false);
        assertEquals("SESSION_NEXT", w.key(KeyRouting.KEYCODE_PAGE_DOWN, true, false, false, null));
        assertEquals("B", w.currentId);
        assertEquals(DROPPED, w.type("y"));
        assertEquals("SESSION_PREV", w.key(KeyRouting.KEYCODE_PAGE_UP, true, false, false, null));
        assertEquals("A", w.currentId);
        assertEquals("WROTE:A", w.type("y"));
        assertEquals("y", w.term.wire("A"));
        assertEquals("one close, one open", 1, w.term.closes);
        assertEquals(1, w.term.opens);
    }

    /** CONNECTING without a terminal (or CONNECTED before the shell opened): same gate; the shell's arrival opens it. */
    @Test
    public void connectingWithoutTerminal() {
        Workspace w = new Workspace(false);
        w.connect("A");
        w.connecting("C");
        w.select("C");
        assertFalse(w.term.inputOpen());
        assertEquals(DROPPED, w.type("w"));
        w.term.keyBar("\t");
        assertEquals("", w.term.wire("A"));
        w.connect("C"); // its shell opened: the terminal arrives, sync selects it
        assertEquals("C", w.term.current);
        assertTrue(w.term.inputOpen());
        assertEquals("WROTE:C", w.type("w"));
        assertEquals("w", w.term.wire("C"));
        assertEquals("", w.term.wire("A"));
    }

    /** The first session still connecting: no terminal in the screen at all (dead view, as before). */
    @Test
    public void firstSessionConnecting() {
        Workspace w = new Workspace(false);
        w.connecting("A");
        assertNull(w.term.current);
        assertFalse(w.term.inputOpen());
        assertEquals(DROPPED, w.type("x"));
        w.connect("A");
        assertTrue(w.term.inputOpen());
        assertEquals("WROTE:A", w.type("x"));
    }

    /**
     * RECONNECTING without a terminal: A's terminal goes away while A is selected; the screen auto-selects its neighbour C,
     * which the user never selected. Nothing typed on A's card reaches C; A's new terminal opens the gate for A.
     */
    @Test
    public void reconnectingWithoutTerminal() {
        Workspace w = new Workspace(false);
        w.connect("C");
        w.connect("A");
        w.select("A");
        assertEquals("A", w.term.current);
        w.loseTerminal("A");
        assertEquals("A", w.currentId);
        assertEquals("removeSession picked the neighbour", "C", w.term.current);
        assertFalse(w.term.inputOpen());
        assertEquals(DROPPED, w.type("x"));
        w.term.imeCommit("x");
        w.term.chip("x");
        w.term.wheel();
        assertEquals("", w.term.wire("C"));
        w.connect("A"); // reconnected, new terminal
        assertEquals("A", w.term.current);
        assertTrue(w.term.inputOpen());
        assertEquals("WROTE:A", w.type("k"));
        assertEquals("", w.term.wire("C"));
    }

    /** The selected session removed: the workspace selects another (live) one; its terminal takes input, no other. */
    @Test
    public void selectedSessionRemoved() {
        Workspace w = new Workspace(false);
        w.connect("A");
        w.connect("C");
        w.connecting("B");
        w.select("C");
        w.close("C");
        assertEquals("the last live session", "A", w.currentId);
        assertEquals("A", w.term.current);
        assertTrue(w.term.inputOpen());
        assertEquals("WROTE:A", w.type("a"));
        // the screen auto-selecting a neighbour on its own (host target still the removed id) stays closed
        Screen s = new Screen(false);
        s.add("A");
        s.add("C");
        s.setInputTarget("C");
        assertTrue(s.inputOpen());
        s.remove("C");
        assertEquals("A", s.current);
        assertFalse("A was never selected by the host", s.inputOpen());
        assertEquals(DROPPED, s.hwKey("x", false));
        assertEquals("", s.wire("A"));
    }

    /** Every session removed: the view still shows the last one; nothing reaches it (follow mode too). */
    @Test
    public void allRemoved() {
        for (boolean follow : new boolean[]{false, true}) {
            Screen s = new Screen(false);
            s.add("A");
            if (!follow) s.setInputTarget("A");
            assertTrue(s.inputOpen());
            s.remove("A");
            assertNull(s.current);
            assertEquals("A", s.attached);
            assertFalse(s.inputOpen());
            assertEquals(DROPPED, s.hwKey("x", false));
            s.imeCommit("x");
            s.wheel();
            assertEquals("", s.wire("A"));
        }
    }

    /** term/UiBinding never sets a target: the current session takes input exactly as before. */
    @Test
    public void followModeUnchanged() {
        Screen s = new Screen(false);
        s.add("A");
        s.add("B");
        assertEquals("A", s.current);
        assertTrue(s.inputOpen());
        assertEquals("WROTE:A", s.hwKey("x", false));
        s.select("B");
        assertTrue(s.inputOpen());
        assertEquals("WROTE:B", s.hwKey("y", false));
    }

    /** A paste confirmed after a switch goes nowhere; confirmed on its own session it pastes once. */
    @Test
    public void deferredPasteAfterSwitch() {
        Workspace w = rc7(false);
        Runnable later = w.term.paste("multi\nline");
        w.select("B");
        later.run();
        assertEquals("", w.term.wire("A"));
        w.select("A");
        Runnable now = w.term.paste("p");
        now.run();
        assertEquals("p", w.term.wire("A"));
    }

    /** Closing aborts a fling and cancels a gesture under way; nothing more reaches A from them. */
    @Test
    public void flingAndGestureEndAtClose() {
        Workspace w = rc7(false);
        w.term.touch(InputGate.ACTION_DOWN);
        assertTrue(w.term.gestureLive);
        assertEquals("<click>", w.term.wire("A"));
        w.term.flingRunning = true;
        w.term.flingTick();
        assertEquals("<click><fling>", w.term.wire("A"));
        w.key(KeyRouting.KEYCODE_PAGE_DOWN, true, false, false, null); // to B while the finger is down
        assertFalse(w.term.gestureLive);
        assertFalse(w.term.flingRunning);
        w.term.flingTick();
        w.term.touch(2); // MOVE of the old gesture
        w.term.touch(InputGate.ACTION_UP);
        assertEquals("<click><fling>", w.term.wire("A"));
    }

    // ------------------------------------------------------------------------------------------------ what still works

    /** System keys while closed: Back and volume reach the platform; Back is never turned into Esc for A. */
    @Test
    public void backAndVolumeWhileClosed() {
        Workspace w = rc7(false);
        assertTrue(w.term.backIsEscape(true));
        w.select("B");
        assertEquals(PLATFORM, w.key(BACK, false, false, true, null));
        assertEquals(PLATFORM, w.key(VOLUME_UP, false, false, true, null));
        assertFalse(w.term.backIsEscape(true));
        assertEquals("", w.term.wire("A"));
        w.select("A");
        assertTrue("back on A the setting applies again", w.term.backIsEscape(true));
    }

    /** Card navigation from B's card is the workspace's, as before: Tab / arrows to the card, Enter on its button. */
    @Test
    public void cardNavigationUnchanged() {
        Workspace w = rc7(false);
        w.select("B");
        assertEquals(TERM, w.focus); // RC4-02: parked on the terminal
        assertEquals("TO_CARD", w.key(KeyRouting.KEYCODE_TAB, false, false, false, null));
        assertEquals(CARD, w.focus);
        assertEquals("PRESS:card", w.key(ENTER, false, false, false, null));
        w.focus = TERM;
        assertEquals("TO_CARD", w.key(KeyRouting.KEYCODE_DPAD_DOWN, false, false, false, null));
        w.focus = TERM;
        assertEquals("Enter on the parked terminal is swallowed", DROPPED, w.key(ENTER, false, false, false, "\r"));
        assertEquals("", w.term.wire("A"));
    }

    /** The app chords never reach the gate: decided by KeyRouting first, on a card and on a ready terminal alike. */
    @Test
    public void chordsStillPass() {
        Workspace w = rc7(false);
        // on A (ready): Ctrl+Tab = chrome mode, Ctrl+PgDn = next session
        assertEquals("ENTER_CHROME", w.key(KeyRouting.KEYCODE_TAB, true, false, false, null));
        w.focus = TERM;
        assertEquals("ENTER_CHROME", w.key(KeyRouting.KEYCODE_TAB, true, true, false, null));
        w.focus = TERM;
        assertEquals("SESSION_NEXT", w.key(KeyRouting.KEYCODE_PAGE_DOWN, true, false, false, null));
        // on B's card (closed): the session chords still switch, typing is dropped
        assertEquals("B", w.currentId);
        assertEquals("SESSION_PREV", w.key(KeyRouting.KEYCODE_PAGE_UP, true, false, false, null));
        assertEquals("A", w.currentId);
        assertEquals("SESSION_NEXT", w.key(KeyRouting.KEYCODE_PAGE_DOWN, true, false, false, null));
        assertEquals(DROPPED, w.type("x"));
        assertEquals("", w.term.wire("A"));
        // still reserved for the shell side: never typed if one reaches the terminal
        assertTrue(KeyRouting.isReservedChord(KeyRouting.KEYCODE_TAB, true, false, false, false));
        assertTrue(KeyRouting.isReservedChord(KeyRouting.KEYCODE_PAGE_DOWN, true, false, false, false));
    }

    /** Whenever the workspace's terminal is ready the gate is open, so the ready-path keys (TO_TERMINAL) are unchanged. */
    @Test
    public void readyImpliesOpen() {
        Workspace w = new Workspace(false);
        w.connect("A");
        w.connecting("B");
        w.connect("C");
        w.connecting("D");
        String[] walk = {"A", "B", "C", "D", "A", "C", "B", "D", "C"};
        for (String id : walk) {
            w.select(id);
            assertEquals(id, w.ready(), w.term.inputOpen());
            if (w.ready()) assertEquals("WROTE:" + id, w.type("."));
            else assertEquals(DROPPED, w.type("."));
        }
        assertEquals("", w.term.wire("B"));
        assertEquals("", w.term.wire("D"));
    }

    /** The invariant over a long mixed walk: every byte a session got was typed while it was the selected one. */
    @Test
    public void noByteReachesAnotherSession() {
        Workspace w = new Workspace(false);
        w.connect("A");
        w.connect("C");
        w.connecting("B");
        String[] steps = {"A", "B", "C", "B", "lose A", "A", "C", "connect A", "A", "B", "close C", "B", "A"};
        Map<String, StringBuilder> expected = new HashMap<>();
        int n = 0;
        for (String step : steps) {
            if (step.startsWith("lose ")) w.loseTerminal(step.substring(5));
            else if (step.startsWith("connect ")) w.connect(step.substring(8));
            else if (step.startsWith("close ")) w.close(step.substring(6));
            else w.select(step);
            String ch = String.valueOf((char) ('a' + (n++ % 26)));
            String sel = w.currentId;
            w.type(ch);
            w.term.imeCommit(ch);
            w.term.keyBar(ch);
            w.term.chip(ch);
            Runnable p = w.term.paste(ch);
            if (p != null) p.run();
            w.term.wheel();
            boolean open = w.term.inputOpen();
            assertEquals(step, w.ready(), open);
            if (open) {
                StringBuilder b = expected.get(sel);
                if (b == null) expected.put(sel, b = new StringBuilder());
                b.append(ch).append(ch).append(ch).append(ch).append(ch).append("<wheel>");
            }
        }
        for (String id : new String[]{"A", "B", "C"}) {
            StringBuilder b = expected.get(id);
            assertEquals(id, b == null ? "" : b.toString(), w.term.wire(id));
        }
    }
}

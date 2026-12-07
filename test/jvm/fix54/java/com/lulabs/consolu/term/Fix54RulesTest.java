package com.lulabs.consolu.term;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * Lu Labs (Consolu 1.2.1, fix54): the find bar's new pure rules — E47-1 / DC-2 type-ahead until the keyboard has
 * settled, DC-2 close + refocus, E47-2 select the old query, E46-1 / DC-5 + E47-3 room plan — modelled with the vc47
 * emulator numbers (dev-emu-vc47: 720×1280, DPR 2.0, 360 dp, Largest).
 */
public class Fix54RulesTest {

    // ------------------------------------------------------------------ E47-1 / DC-2

    @Test
    public void imeBoundNeedsAnEditOrASettledWindow() {
        assertTrue("an edit (commit / composing / key) is proof", TermSearchRules.imeBound(true, false, -1));
        assertTrue("edit beats everything", TermSearchRules.imeBound(true, true, 0));
        assertFalse("a question while the window is down is not", TermSearchRules.imeBound(false, true, -1));
        assertFalse("a question 5 ms into the show is not", TermSearchRules.imeBound(false, true, 5));
        assertFalse("just under the settle time", TermSearchRules.imeBound(false, true, TermSearchRules.IME_SETTLE_MS - 1));
        assertTrue("at the settle time", TermSearchRules.imeBound(false, true, TermSearchRules.IME_SETTLE_MS));
        assertFalse("settled window but no call yet", TermSearchRules.imeBound(false, false, 10_000));
        assertTrue("settle well inside the type-ahead grace", TermSearchRules.IME_SETTLE_MS * 3 <= TermSearchRules.IME_BIND_GRACE_MS);
    }

    /**
     * A model of the field: keys reach onKeyPreIme at {@code keyAt}; the keyboard asks at {@code queryAt}, its window
     * shows at {@code shownAt} (-1 = it was already up when the bar armed, Long.MAX = never). A key the keyboard handles
     * in [shownAt, shownAt + lossWindow) is lost (the vc47 symptom: the key meeting the show); a key taken before the
     * keyboard lands in the query; any other key the keyboard commits.
     */
    private static String run(boolean vc47, long[] keyAt, char[] keys, long queryAt, long shownAt, long lossWindow) {
        StringBuilder q = new StringBuilder();
        for (int i = 0; i < keyAt.length; i++) {
            long t = keyAt[i];
            boolean queried = t >= queryAt;
            long shownFor = shownAt < 0 ? Long.MAX_VALUE / 2 : (t >= shownAt ? t - shownAt : -1);
            boolean bound = vc47 ? queried : TermSearchRules.imeBound(false, queried, shownFor);
            if (TermSearchRules.preImeTakes(bound, t, keys[i], false, false, false, false)) { q.append(keys[i]); continue; }
            boolean lost = shownAt >= 0 && t >= shownAt && t < shownAt + lossWindow;
            if (!lost) q.append(keys[i]);
        }
        return q.toString();
    }

    @Test
    public void e47_1_imeHiddenThenTypeKeepsEveryCharacter() {
        long[] at = {40, 70, 100};
        char[] xyz = {'x', 'y', 'z'};
        // vc47 rule: the keyboard asked at 8 ms (startInput), so x, y, z went to it; z met the show at 95 ms → lost
        assertEquals("vc47 model reproduces the device result 「xy」", "xy", run(true, at, xyz, 8, 95, 120));
        assertEquals("fix54: all three, in order", "xyz", run(false, at, xyz, 8, 95, 120));
        // the show landing anywhere in the typing burst
        for (long shown = 0; shown <= 400; shown += 5) {
            assertEquals("show at " + shown + " ms", "xyz", run(false, at, xyz, 8, shown, 120));
        }
    }

    @Test
    public void dc2_reopenAfterBackKeepsEveryCharacter() {
        long[] at = {30, 55, 80};
        char[] abc = {'a', 'b', 'c'};
        assertEquals("vc47 model: trailing chars lost when the show meets them", "a", run(true, at, abc, 5, 50, 120));
        for (long query = 0; query <= 60; query += 10) {
            for (long shown = 20; shown <= 300; shown += 10) {
                assertEquals("query " + query + " show " + shown, "abc", run(false, at, abc, query, shown, 120));
            }
        }
    }

    @Test
    public void imeUpPathUnchanged() {
        // keyboard already on screen at arm → settled at once: after its first call keys are the keyboard's, as in vc47
        long[] at = {20, 40, 60};
        char[] xyz = {'x', 'y', 'z'};
        assertEquals("vc47", "xyz", run(true, at, xyz, 10, -1, 0));
        assertEquals("fix54", "xyz", run(false, at, xyz, 10, -1, 0));
        long shownFor = Long.MAX_VALUE / 2;
        assertTrue("bound right after its first call", TermSearchRules.imeBound(false, true, shownFor));
        assertFalse("so the key is not taken", TermSearchRules.preImeTakes(TermSearchRules.imeBound(false, true, shownFor), 20, 'x',
            false, false, false, false));
    }

    @Test
    public void keyboardThatNeverShowsStopsBeingSpecialAfterTheGrace() {
        boolean bound = TermSearchRules.imeBound(false, true, -1);
        assertTrue("inside the grace: taken", TermSearchRules.preImeTakes(bound, 200, 'q', false, false, false, false));
        assertFalse("after the grace: normal path", TermSearchRules.preImeTakes(bound, TermSearchRules.IME_BIND_GRACE_MS + 1, 'q',
            false, false, false, false));
        assertFalse("Enter never taken", TermSearchRules.preImeTakes(bound, 200, '\n', false, false, false, false));
        assertFalse("Ctrl chord never taken", TermSearchRules.preImeTakes(bound, 200, 'c', false, true, false, false));
    }

    @Test
    public void dc2_closeKeepsTheShellsKeyboard() {
        assertTrue("✕ from the field hides the keyboard (as before)", TermSearchRules.closeHidesIme(true));
        assertFalse("✕ with the terminal chosen keeps it for the shell", TermSearchRules.closeHidesIme(false));
    }

    @Test
    public void dc2_refocusOnlyAnUnchosenMoveToTheTerminal() {
        assertTrue(TermSearchRules.refocusField(true, true, false, true, true, false, false));
        assertFalse("bar closed", TermSearchRules.refocusField(false, true, false, true, true, false, false));
        assertFalse("bar stepped aside", TermSearchRules.refocusField(true, false, false, true, true, false, false));
        assertFalse("terminal chosen (tap / key bar / keyboard button)", TermSearchRules.refocusField(true, true, true, true, true, false, false));
        assertFalse("focus went to a sheet / dialog", TermSearchRules.refocusField(true, true, false, false, true, false, false));
        assertFalse("keyboard navigation (not touch mode)", TermSearchRules.refocusField(true, true, false, true, false, false, false));
        assertFalse("field already has it back", TermSearchRules.refocusField(true, true, false, true, true, true, false));
        assertFalse("long-press selection in the terminal", TermSearchRules.refocusField(true, true, false, true, true, false, true));
    }

    // ------------------------------------------------------------------ E47-2

    @Test
    public void e47_2_reopenSelectsTheOldQuery() {
        assertTrue("reopen with an old query", TermSearchRules.selectOldQuery(false, 3));
        assertFalse("nothing to select", TermSearchRules.selectOldQuery(false, 0));
        assertFalse("selection toolbar's Search gives new text (cursor at its end)", TermSearchRules.selectOldQuery(true, 5));
    }

    // ------------------------------------------------------------------ E46-1 / DC-5, E47-3

    private static final int KEYBAR_EN = 176; // two key rows at Largest (y494–670, 47-21)

    @Test
    public void e46_1_enLargest360GetsTwoRowsOrMore() {
        // 47-21 (EN, field focused, IME up): terminal y344 h142 (tabs + suggestions already aside), bar to y452 → cover 108
        // 47-19: IME up, no bar, h84 = 1 row → the Largest cell is 43..84 px
        for (int cell = 43; cell <= 84; cell++) {
            int plan = TermSearchRules.roomPlan(142, 108, 0, KEYBAR_EN, false, cell);
            assertEquals("cell " + cell + ": key bar steps aside", TermSearchRules.ROOM_HIDE_CHROME | TermSearchRules.ROOM_HIDE_KEYS, plan);
            int rows = TermSearchRules.rowsUnder(142, 108, 0, KEYBAR_EN, plan, cell);
            assertTrue("cell " + cell + ": rows " + rows, rows >= 2);
            assertEquals("vc47 left " + (142 - 108) / cell + " rows", 0, (142 - 108) / cell);
        }
        assertEquals("at 52 px cells: 4 rows", 4, TermSearchRules.rowsUnder(142, 108, 0, KEYBAR_EN,
            TermSearchRules.ROOM_HIDE_CHROME | TermSearchRules.ROOM_HIDE_KEYS, 52));
    }

    @Test
    public void e46_1_zhLargest360GetsTwoRowsOrMore() {
        // 47-31 (zh): bar y385–478 squeezed to 93 px controls (natural ≥ 96) → natural cover ≈ 478 + 3 − 344 = 137
        for (int cell = 43; cell <= 84; cell++) {
            int plan = TermSearchRules.roomPlan(142, 137, 0, KEYBAR_EN, false, cell);
            int rows = TermSearchRules.rowsUnder(142, 137, 0, KEYBAR_EN, plan, cell);
            assertTrue("cell " + cell + ": rows " + rows, rows >= 2);
            assertEquals(0, plan & TermSearchRules.ROOM_PARK_BAR);
        }
    }

    @Test
    public void e47_3_terminalChosenParksInsteadOfSqueezing() {
        // 47-26: terminal focused + IME up, frame y344–428 (84 px) under a 108 px bar → vc47 squeezed controls to 64 px
        for (int cell = 43; cell <= 84; cell++) {
            int plan = TermSearchRules.roomPlan(84, 108, 0, KEYBAR_EN, true, cell);
            assertEquals("cell " + cell, TermSearchRules.ROOM_PARK_BAR, plan);
            assertEquals("the shell keeps its key bar", 0, plan & TermSearchRules.ROOM_HIDE_KEYS);
        }
        assertEquals("room enough → the bar stays", 0, TermSearchRules.roomPlan(600, 108, 96, KEYBAR_EN, true, 52));
        assertEquals("tabs + suggestions first", TermSearchRules.ROOM_HIDE_CHROME, TermSearchRules.roomPlan(250, 108, 96, KEYBAR_EN, true, 52));
    }

    @Test
    public void barNeverSqueezedWhenItCanFit() {
        // every state: when the rule leaves the bar on screen and the room it frees can hold the bar, it does
        for (int term = 40; term <= 900; term += 7) {
            for (int cover = 60; cover <= 260; cover += 20) {
                for (int chrome : new int[]{0, 96, 192}) {
                    for (boolean chosen : new boolean[]{false, true}) {
                        for (int cell = 30; cell <= 90; cell += 15) {
                            int plan = TermSearchRules.roomPlan(term, cover, chrome, KEYBAR_EN, chosen, cell);
                            if ((plan & TermSearchRules.ROOM_PARK_BAR) != 0) continue;
                            int room = term + ((plan & TermSearchRules.ROOM_HIDE_CHROME) != 0 ? chrome : 0)
                                + ((plan & TermSearchRules.ROOM_HIDE_KEYS) != 0 ? KEYBAR_EN : 0);
                            if (chosen || term + chrome + KEYBAR_EN >= cover) {
                                assertTrue("squeezed: term " + term + " cover " + cover + " chrome " + chrome + " chosen " + chosen + " cell " + cell,
                                    room >= cover);
                            }
                            if (chosen) assertTrue("chosen + shown → ≥ 3 rows", (room - cover) / cell >= TermSearchRules.MIN_TERMINAL_ROWS);
                        }
                    }
                }
            }
        }
    }

    @Test
    public void roomPlanIsStableFromItsBaseline() {
        // the screen re-derives the baseline by taking back what it hid: the decision can't flip because it hid things
        for (int term = 60; term <= 700; term += 11) {
            for (boolean chosen : new boolean[]{false, true}) {
                int plan = TermSearchRules.roomPlan(term, 108, 96, KEYBAR_EN, chosen, 52);
                int shown = term + ((plan & TermSearchRules.ROOM_HIDE_CHROME) != 0 ? 96 : 0) + ((plan & TermSearchRules.ROOM_HIDE_KEYS) != 0 ? KEYBAR_EN : 0);
                int base = shown - ((plan & TermSearchRules.ROOM_HIDE_CHROME) != 0 ? 96 : 0) - ((plan & TermSearchRules.ROOM_HIDE_KEYS) != 0 ? KEYBAR_EN : 0);
                assertEquals("term " + term, plan, TermSearchRules.roomPlan(base, 108, 96, KEYBAR_EN, chosen, 52));
            }
        }
    }

    @Test
    public void defaultTextAndNotMeasuredHideNothing() {
        // Default text, 360 dp, IME up: plenty of rows → nothing steps aside
        assertEquals(0, TermSearchRules.roomPlan(560, 120, 96, 112, false, 34));
        assertEquals("cell not measured", 0, TermSearchRules.roomPlan(100, 108, 0, KEYBAR_EN, false, 0));
        assertEquals("terminal not laid out", 0, TermSearchRules.roomPlan(0, 108, 0, KEYBAR_EN, false, 52));
        assertEquals("bar not measurable", 0, TermSearchRules.roomPlan(100, 0, 0, KEYBAR_EN, false, 52));
        assertTrue("term12 crowded() unchanged", TermSearchRules.crowded(55, 40) && !TermSearchRules.crowded(120, 40));
    }
}

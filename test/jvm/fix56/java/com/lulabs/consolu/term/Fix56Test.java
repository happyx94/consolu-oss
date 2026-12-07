package com.lulabs.consolu.term;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import org.junit.Test;

/**
 * Lu Labs (Consolu 1.2.3, fix56): the frame guard (a focused query field never sits in a 0-size terminal frame, which
 * Android answers by clearing its focus: dev-emu-vc49 E47-1 10/20 with "View.sizeChange → clearFocus" in the find log),
 * and its wiring in TerminalScreen (read by path, -Dconsolu.root=the tree).
 */
public class Fix56Test {

    private static final int C = TermSearchRules.ROOM_HIDE_CHROME, K = TermSearchRules.ROOM_HIDE_KEYS, P = TermSearchRules.ROOM_PARK_BAR;
    private static final Path ROOT = Paths.get(System.getProperty("consolu.root", "."));
    private static final String T = "app/src/main/java/com/lulabs/consolu/term/";

    @Test
    public void guardHidesChromeAndKeysWhenTheFrameWouldCollapse() {
        assertEquals("0 px frame, nothing hidden yet", C | K, TermSearchRules.frameGuard(true, true, true, 0, 0, 112));
        assertEquals("short frame", C | K, TermSearchRules.frameGuard(true, true, true, 0, 111, 112));
        assertEquals("chrome already hidden → keys", K, TermSearchRules.frameGuard(true, true, true, C, 40, 112));
        assertEquals("both hidden → nothing more (no loop)", 0, TermSearchRules.frameGuard(true, true, true, C | K, 0, 112));
        assertEquals("park bit kept apart (exact: never returns P)", C | K, TermSearchRules.frameGuard(true, true, true, P, 0, 112));
    }

    @Test
    public void guardLeavesEverythingElseAlone() {
        assertEquals("room enough", 0, TermSearchRules.frameGuard(true, true, true, 0, 112, 112));
        assertEquals("bar closed", 0, TermSearchRules.frameGuard(false, true, true, 0, 0, 112));
        assertEquals("terminal is the input (field unfocused)", 0, TermSearchRules.frameGuard(true, false, true, 0, 0, 112));
        assertEquals("bar parked / hidden", 0, TermSearchRules.frameGuard(true, true, false, 0, 0, 112));
        assertEquals("no minimum", 0, TermSearchRules.frameGuard(true, true, true, 0, 0, 0));
    }

    @Test
    public void baselineOfACollapsedFrameIsNoRoom() {
        // checkSearchRoom clamps a ≤ 0 baseline to 1 once something is hidden, so the posted plan keeps it hidden
        int keys = 184, chrome = 96, cover = 112, cell = 52;
        int plan = TermSearchRules.roomPlan(1, cover, chrome, keys, false, cell);
        assertEquals(C | K, plan);
        assertEquals("roomPlan pin kept: a 0 terminal is 'not laid out'", 0, TermSearchRules.roomPlan(0, cover, chrome, keys, false, cell));
    }

    @Test
    public void minimumAndHandBack() {
        assertEquals("floor when cover unknown", 112, TermSearchRules.guardMinPx(112, 0));
        assertEquals("Largest-text cover wins", 300, TermSearchRules.guardMinPx(112, 300));
        assertEquals("negative cover ignored", 112, TermSearchRules.guardMinPx(112, -5));
        int cover = 300, cell = 52, keys = 184, chrome = 96;
        // keyboard down: the frame is tall again → the posted plan shows everything (hide bits clear)
        assertEquals("hand back with room", 0, TermSearchRules.roomPlan(cover + 3 * cell, cover, chrome, keys, false, cell));
        // the plan only shows again above cover + 3 rows, which is above the guard's minimum: no guard/check fight
        assertTrue(cover + 3 * cell > TermSearchRules.guardMinPx(112, cover));
        // chosen + collapsed baseline (1 px) → park only from roomPlan; checkSearchRoom adds HIDE_CHROME (S3)
        assertEquals(P, TermSearchRules.roomPlan(1, cover, chrome, keys, true, cell));
    }

    @Test
    public void fix57CursorAfterTypedKey() {
        // the reopened bar's old query "abc" is selected whole; 'x' replaces it → cursor after x, nothing selected
        assertEquals(1, TermSearchRules.cursorAfterInsert(0, 3, 3, 1));
        // then 'y' at the cursor (a == b == 1) → 2; 'z' → 3: "xyz", never "z"
        assertEquals(2, TermSearchRules.cursorAfterInsert(1, 1, 1, 2));
        assertEquals(3, TermSearchRules.cursorAfterInsert(2, 2, 2, 3));
        // a surrogate pair (2 chars) in the middle
        assertEquals(4, TermSearchRules.cursorAfterInsert(2, 2, 5, 7));
        // length cap dropped the key: cursor stays where it was
        assertEquals(5, TermSearchRules.cursorAfterInsert(5, 5, 200, 200));
        // reversed selection / out of range are clamped
        assertEquals(1, TermSearchRules.cursorAfterInsert(3, 0, 3, 1));
        assertEquals(0, TermSearchRules.cursorAfterInsert(-4, -1, 0, 0));
        // rev-vc51 N2: a key dropped over a selection (the selected char went), reversed partial selection
        assertEquals(0, TermSearchRules.cursorAfterInsert(0, 1, 200, 199));
        assertEquals(3, TermSearchRules.cursorAfterInsert(4, 2, 6, 5));
        // rev-vc51 N3: bounds past the text are clamped inside
        assertEquals(3, TermSearchRules.cursorAfterInsert(9, 9, 2, 3));
    }

    @Test
    public void fix57Wiring() throws IOException {
        String ti = body(read(T + "TermSearchBar.java"), "void typeIntoField(int codePoint)");
        int rep = ti.indexOf("ed.replace(a, b, s);"), sel = ti.indexOf("Selection.setSelection(ed, TermSearchRules.cursorAfterInsert(a, b, before, ed.length()));");
        int bf = ti.indexOf("int before = ed.length();");
        assertTrue("replace then move the cursor: " + bf + " " + rep + " " + sel, bf >= 0 && rep > bf && sel > rep);
        assertTrue("rev-vc51 S2: invalid code points never reach toChars",
            ti.indexOf("if (codePoint <= 0 || !Character.isValidCodePoint(codePoint)) return;") >= 0
            && ti.indexOf("if (codePoint <= 0 || !Character.isValidCodePoint(codePoint)) return;") < ti.indexOf("Character.toChars(codePoint)"));
    }

    private static String read(String rel) throws IOException {
        return new String(Files.readAllBytes(ROOT.resolve(rel)), StandardCharsets.UTF_8);
    }

    private static String body(String text, String header) {
        int i = text.indexOf(header);
        if (i < 0) return "";
        int j = text.indexOf('{', i), depth = 0, start = j;
        for (; j < text.length(); j++) {
            char ch = text.charAt(j);
            if (ch == '{') depth++;
            else if (ch == '}' && --depth == 0) break;
        }
        return text.substring(start, Math.min(text.length(), j + 1));
    }

    @Test
    public void wiring() throws IOException {
        String ts = read(T + "TerminalScreen.java");
        String m = body(ts, "protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec)");
        int first = m.indexOf("super.onMeasure(widthMeasureSpec, heightMeasureSpec);");
        int guard = m.indexOf("TermSearchRules.frameGuard(mSearchOpen, mSearchBar.fieldHasFocus(), mSearchBar.getVisibility() == VISIBLE,");
        int vis = m.indexOf("updateChromeVisibility();");
        int again = m.lastIndexOf("super.onMeasure(widthMeasureSpec, heightMeasureSpec);");
        assertTrue("measure → guard → hide → measure again: " + first + " " + guard + " " + vis + " " + again,
            first >= 0 && guard > first && vis > guard && again > vis);
        assertTrue("frame's measured height vs max(56 dp, last cover)", m.contains("mSearchRoom, mFrame.getMeasuredHeight(), TermSearchRules.guardMinPx(mGuardMinPx, mSearchCoverPx));"));
        assertTrue("baselines recorded before hiding", m.indexOf("mSearchChromePx =") < vis && m.indexOf("mSearchKeysPx =") < vis);
        String cr = body(ts, "private void checkSearchRoom()");
        assertTrue("collapsed terminal decides nothing", cr.contains("if (mSearchOpen && mAttached && mTerminalView.getHeight() <= 0 && was != 0) return;"));
        assertTrue("≤ 0 baseline = no room", cr.contains("boolean collapsed = was != 0 && base <= 0;")
            && cr.contains("if (collapsed) base = 1;")
            && cr.indexOf("if (collapsed) base = 1;") < cr.indexOf("TermSearchRules.roomPlan(base,"));
        assertTrue("frame is the bar's parent", ts.contains("mFrame.addView(mSearchBar, sfl);"));
        // rev-vc50 S1: nothing measurable decides nothing (no show-all/collapse/hide cycle)
        assertTrue("S1", cr.contains("if (was != 0 && (cover <= 0 || mTerminalView.getCellHeight() <= 0)) return;"));
        assertTrue("S1 order", cr.indexOf("if (was != 0 && (cover <= 0") < cr.indexOf("TermSearchRules.roomPlan(base,"));
        assertTrue("S2 cover cached", cr.contains("if (cover > 0) mSearchCoverPx = cover;"));
        // rev-vc50 S3: chosen after a collapse → park + chrome aside
        assertTrue("S3", cr.contains("if (collapsed && (now & TermSearchRules.ROOM_PARK_BAR) != 0) now |= TermSearchRules.ROOM_HIDE_CHROME;"));
        // rev-vc50 S4: what was hidden comes back: closeSearch resets the room + re-applies visibility
        assertTrue("S4 close resets", ts.contains("if (mSearchRoom != 0) { mSearchRoom = 0; updateChromeVisibility(); }"));
        assertTrue("S4 frame resize re-checks", ts.contains("if (mSearchOpen && (b - t != ob - ot || r - l != or - ol)) post(mSearchRoomCheck);"));
    }
}

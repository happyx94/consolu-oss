package com.lulabs.consolu.term;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.junit.Test;

/**
 * Lu Labs (Consolu 1.2.1, fix54): the wiring of the fix54 rules in TermSearchBar / TerminalScreen, read by path
 * (-Dconsolu.root=the tree), plus the E46-3 premise (Menus / Stage keep the keyboard for ⋮ › Search) and the ship-report
 * wording fix.
 */
public class Fix54ShapeTest {

    private static final Path ROOT = Paths.get(System.getProperty("consolu.root", "."));
    private static final String T = "app/src/main/java/com/lulabs/consolu/term/";

    private static String read(String rel) throws IOException {
        return new String(Files.readAllBytes(ROOT.resolve(rel)), StandardCharsets.UTF_8);
    }

    /** The block whose header contains {@code header} (balanced braces), code only (comment lines / tails dropped). */
    private static String body(String text, String header) {
        int i = text.indexOf(header);
        if (i < 0) return "";
        int j = text.indexOf('{', i), depth = 0, start = j;
        for (; j < text.length(); j++) {
            char ch = text.charAt(j);
            if (ch == '{') depth++;
            else if (ch == '}' && --depth == 0) break;
        }
        StringBuilder out = new StringBuilder();
        for (String l : text.substring(start, Math.min(text.length(), j + 1)).split("\n")) {
            String s = l.trim();
            if (s.startsWith("//") || s.startsWith("*") || s.startsWith("/*")) continue;
            int c = l.indexOf(" // ");
            out.append(c >= 0 ? l.substring(0, c) : l).append('\n');
        }
        return out.toString();
    }

    @Test
    public void e47_1_boundOnlyAfterAnEditOrASettledKeyboard() throws IOException {
        String bar = read(T + "TermSearchBar.java");
        String bw = body(bar, "private final class BoundWatch extends InputConnectionWrapper");
        for (String m : new String[]{"getTextBeforeCursor", "getTextAfterCursor", "getCursorCapsMode", "getExtractedText",
            "finishComposingText", "requestCursorUpdates"}) {
            String f = body(bw, " " + m + "(");
            assertTrue(m + " is a question", f.contains("queried();") && !f.contains("used();"));
        }
        for (String m : new String[]{"commitText", "setComposingText", "sendKeyEvent"}) {
            String f = body(bw, " " + m + "(");
            assertTrue(m + " is an edit", f.contains("used();") && !f.contains("queried();"));
        }
        assertTrue("a question binds only once settled", body(bw, "private void queried()")
            .contains("if (!mImeBound && TermSearchRules.imeBound(false, true, imeShownForMs())) mImeBound = true;"));
        String take = body(bar, "private boolean takeBeforeIme(int keyCode, KeyEvent e)");
        assertTrue("settle checked before the rules", take.indexOf("settleBound();") >= 0
            && take.indexOf("settleBound();") < take.indexOf("TermSearchRules.preImeTakes(mImeBound, since,")
            && take.indexOf("settleBound();") < take.indexOf("TermSearchRules.strayText(e.getCharacters())"));
        assertTrue("term12 pin kept: UP of a taken DOWN swallowed first", take.indexOf("mTakenDown.delete(keyCode);") < take.indexOf("settleBound();"));
        String ic = body(bar, "public InputConnection onCreateInputConnection(EditorInfo out)");
        assertTrue("new connection: not bound, not asked", ic.contains("mImeBound = false;") && ic.contains("mImeQueried = false;"));
        String arm = body(bar, "void armTypeAhead()");
        assertTrue("arm: an IME already up counts as settled", arm.contains("mImeShownAt = imeShownForMs() >= 0 ? mArmedAt - TermSearchRules.IME_SETTLE_MS : -1;")
            && arm.contains("mImeQueried = false;") && arm.contains("mImeBound = false;"));
        String shown = body(bar, "private long imeShownForMs()");
        assertTrue("shown time from the root insets", shown.contains("root.isVisible(android.view.WindowInsets.Type.ime())")
            && shown.contains("if (!vis) { mImeShownAt = -1; return -1; }"));
        String ts = read(T + "TerminalScreen.java");
        assertEquals("both IME-visibility paths tell the bar", 2, count(ts, "if (mSearchBar != null) mSearchBar.noteImeVisible(vis);"));
        assertFalse("still no onMeasure in the bar (fix48 / fix49 pins)", bar.contains("onMeasure("));
    }

    @Test
    public void dc2_closeAndRefocusWiring() throws IOException {
        String ts = read(T + "TerminalScreen.java");
        String cs = body(ts, "public void closeSearch()");
        assertTrue("✕ hides the keyboard only if it was the query's", cs.contains("if (TermSearchRules.closeHidesIme(hadFocus)) mSearchBar.hideIme();"));
        assertTrue("open flag cleared before the field loses focus", cs.indexOf("mSearchOpen = false;") < cs.indexOf("mSearchBar.hideIme()"));
        assertTrue("pending refocus dropped on close", cs.contains("removeCallbacks(mSearchRefocus);"));
        String lost = body(ts, "public void onFieldFocusLost()");
        assertTrue("loss nobody chose → posted refocus, no log here (R48-1)", lost.contains("if (!mSearchOpen || mSearchTerminalChosen) return;")
            && !lost.contains("new Throwable(") && !lost.contains("Log.") && lost.contains("post(mSearchRefocus);"));
        // R48-1 / privacy: the find tag never logs a stack or the query
        assertFalse("no stack trace logged", ts.contains("new Throwable(\"focus-loss caller\")"));
        for (String line : ts.split("\n")) if (line.contains("Log.i(FIND_TAG")) assertFalse("FIND_TAG logs no query: " + line, line.contains("query"));
        // R48-2: a stray key arms the type-ahead before it is typed / the keyboard is asked for
        String st = body(ts, "private void strayToSearch(int codePoint, boolean ctrlOrAlt)");
        assertTrue("stray: arm before type + focus", st.indexOf("mSearchBar.armTypeAhead();") >= 0
            && st.indexOf("mSearchBar.armTypeAhead();") < st.indexOf("mSearchBar.typeIntoField(codePoint)")
            && st.indexOf("mSearchBar.armTypeAhead();") < st.indexOf("mSearchBar.focusField(true)"));
        String rf = body(ts, "private final Runnable mSearchRefocus = new Runnable()");
        assertTrue("refocus via the pure rule", rf.contains("TermSearchRules.refocusField(mSearchOpen, mSearchBar.getVisibility() == VISIBLE, mSearchTerminalChosen,")
            && rf.contains("mTerminalView.isFocused(), isInTouchMode(), mSearchBar.fieldHasFocus(), mTerminalView.isSelectingText())"));
        assertTrue("refocus re-arms type-ahead, then focuses", rf.indexOf("mSearchBar.armTypeAhead();") >= 0
            && rf.indexOf("mSearchBar.armTypeAhead();") < rf.indexOf("mSearchBar.focusField(mImeVisible);"));
        String bar = read(T + "TermSearchBar.java");
        assertTrue("field focus loss reported", bar.contains("if (!has && mListener != null) mListener.onFieldFocusLost();"));
        // the tap path still marks the terminal chosen before the posted refocus can run (TerminalView focuses, then calls the client)
        assertTrue("tap = chosen", body(ts, "public void onSingleTapUp(MotionEvent e)").contains("mSearchTerminalChosen = true;"));
        String tv = read("third_party/termux/terminal-view/src/main/java/com/termux/view/TerminalView.java");
        assertTrue("TerminalView: requestFocus then client.onSingleTapUp (same message)", tv.contains("requestFocus();\n                mClient.onSingleTapUp(event);"));
    }

    @Test
    public void e47_2_selectOldQueryWiring() throws IOException {
        String os = body(read(T + "TerminalScreen.java"), "public void openSearch(String initial)");
        int ff = os.indexOf("mSearchBar.focusField(typing);");
        int sel = os.indexOf("if (TermSearchRules.selectOldQuery(initial != null, mSearchBar.query().length())) mSearchBar.selectQuery();");
        assertTrue("select after focus: " + ff + " " + sel, ff >= 0 && sel > ff);
        assertTrue("term12 pin kept: arm before focus", os.indexOf("mSearchBar.armTypeAhead()") < ff);
        assertTrue("fix49 pin kept: prepare before VISIBLE", os.indexOf("mSearchBar.prepare(bw)") < os.indexOf("mSearchBar.setVisibility(VISIBLE)"));
        assertTrue("E47-3: reopen brings a parked bar back", os.indexOf("mSearchRoom &= ~TermSearchRules.ROOM_PARK_BAR;") < os.indexOf("mSearchBar.setVisibility(VISIBLE)"));
        String bar = read(T + "TermSearchBar.java");
        assertTrue("selectQuery = selectAll", body(bar, "void selectQuery()").contains("if (mField.length() > 0) mField.selectAll();"));
        String ti = body(bar, "void typeIntoField(int codePoint)");
        assertTrue("type-ahead replaces the selection", ti.contains("ed.replace(a, b, s);"));
    }

    @Test
    public void e46_1_e47_3_roomWiring() throws IOException {
        String ts = read(T + "TerminalScreen.java");
        String cr = body(ts, "private void checkSearchRoom()");
        assertTrue("room via the pure plan", cr.contains("now = TermSearchRules.roomPlan(base, searchCoverPx(), chrome, keys, chosen, mTerminalView.getCellHeight());"));
        assertTrue("chosen = terminal chosen, field without focus, soft keyboard up (R48-3)", cr.contains("boolean chosen = mSearchTerminalChosen && !mSearchBar.fieldHasFocus() && mImeVisible;"));
        assertTrue("baseline adds back what it hid", cr.contains("int keys = (was & TermSearchRules.ROOM_HIDE_KEYS) != 0 ? mSearchKeysPx : shownHeight(mKeyBar);"));
        String cv = body(ts, "private int searchCoverPx()");
        assertTrue("natural height: measured unconstrained", cv.contains("MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)"));
        String uc = body(ts, "void updateChromeVisibility()");
        assertTrue("key bar steps aside", uc.contains("int keys = mSearchOpen && (mSearchRoom & TermSearchRules.ROOM_HIDE_KEYS) != 0 ? GONE : VISIBLE;"));
        assertTrue("bar steps aside only while open", uc.contains("if (mSearchOpen) {") && uc.contains("(mSearchRoom & TermSearchRules.ROOM_PARK_BAR) != 0 ? GONE : VISIBLE"));
        assertFalse("term12 boolean replaced", ts.contains("mSearchCrowded"));
        assertTrue("re-checked when the input changes, one queued check (R48-4)", body(ts, "private void settleTerminalChoice()").contains("removeCallbacks(mSearchRoomCheck);\n            post(mSearchRoomCheck);")
            && body(ts, "public void onFieldFocused()").contains("post(mSearchRoomCheck);"));
        assertTrue("parking is announced (R48-3)", uc.contains("if (bar == GONE) announceForAccessibility(TermRes.string(getContext(), \"p11t_search_parked\","));
        assertTrue("re-checked on frame size changes (term12)", ts.contains("if (mSearchOpen && (b - t != ob - ot || r - l != or - ol)) post(mSearchRoomCheck);"));
        assertTrue("close restores everything", body(ts, "public void closeSearch()").contains("if (mSearchRoom != 0) { mSearchRoom = 0; updateChromeVisibility(); }"));
    }

    @Test
    public void e46_3_premiseInVc47() throws IOException {
        // term12's step 1 (the menu's dismiss hides the keyboard) no longer holds: int12 keeps it for ⋮ › Search
        String m = read("app/src/main/java/com/lulabs/consolu/ui/common/Menus.kt");
        assertTrue("Menus: opensTextField → keepImeOnDismiss before dismiss",
            m.contains("if (it.enabled) { if (it.opensTextField) sh.keepImeOnDismiss(); sh.dismiss(); it.onTap() }"));
        String s = read("app/src/main/java/com/lulabs/consolu/ui/kit/Stage.kt");
        assertTrue("Stage: one-shot skip", s.contains("if (keepImeOnce) keepImeOnce = false else hideIme()"));
        String bar = read(T + "TermSearchBar.java");
        assertTrue("term12 step 2 fixed: synchronous showSoftInput with a posted retry", bar.contains("if (!imm.showSoftInput(mField, 0)) mField.post("));
    }

    @Test
    public void shipReportWordingAndNoPersonalNames() throws IOException {
        // (the internal ship-report wording half was removed for the open-source copy)
        Pattern nm = Pattern.compile("(?i)\\b(example-" + "owner|example-" + "assistant)\\b");
        List<String> hits = new ArrayList<>();
        try (Stream<Path> st = Files.walk(ROOT.resolve("test/jvm/fix54"))) {
            for (Path f : (Iterable<Path>) st.filter(Files::isRegularFile)::iterator) {
                List<String> lines = Files.readAllLines(f, StandardCharsets.UTF_8);
                for (int i = 0; i < lines.size(); i++) if (nm.matcher(lines.get(i)).find()) hits.add(f.getFileName() + ":" + (i + 1));
            }
        }
        for (String src : new String[]{"TermSearchBar.java", "TerminalScreen.java", "TermSearchRules.java"}) {
            List<String> lines = Files.readAllLines(ROOT.resolve(T + src), StandardCharsets.UTF_8);
            for (int i = 0; i < lines.size(); i++) if (nm.matcher(lines.get(i)).find()) hits.add(src + ":" + (i + 1));
        }
        assertEquals("no personal / agent name in fix54 tests or the touched sources", new ArrayList<String>(), hits);
    }

    private static int count(String hay, String needle) {
        int n = 0;
        for (int i = hay.indexOf(needle); i >= 0; i = hay.indexOf(needle, i + needle.length())) n++;
        return n;
    }
}

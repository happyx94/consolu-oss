package com.lulabs.consolu.term;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import org.junit.Test;

/**
 * Lu Labs (Consolu 1.2.2, fix55): the wiring of the fix55 rules in TermSearchBar / TerminalScreen, read by path
 * (-Dconsolu.root=the tree). Pins earlier lanes' wiring that fix55 sits next to.
 */
public class Fix55ShapeTest {

    private static final Path ROOT = Paths.get(System.getProperty("consolu.root", "."));
    private static final String T = "app/src/main/java/com/lulabs/consolu/term/";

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
        StringBuilder out = new StringBuilder();
        for (String l : text.substring(start, Math.min(text.length(), j + 1)).split("\n")) {
            String s = l.trim();
            if (s.startsWith("//") || s.startsWith("*") || s.startsWith("/*")) continue;
            int c = l.indexOf(" // ");
            out.append(c >= 0 ? l.substring(0, c) : l).append('\n');
        }
        return out.toString();
    }

    private static int count(String s, String needle) {
        int n = 0;
        for (int i = s.indexOf(needle); i >= 0; i = s.indexOf(needle, i + needle.length())) n++;
        return n;
    }

    @Test
    public void fieldTakesVirtualKeysBeforeTheIme() throws IOException {
        String bar = read(T + "TermSearchBar.java");
        String v = body(bar, "static boolean isVirtualKey(KeyEvent e)");
        assertTrue("virtual = the virtual keyboard device or a device reported virtual",
            v.contains("e.getDeviceId() == android.view.KeyCharacterMap.VIRTUAL_KEYBOARD") && v.contains("d != null && d.isVirtual()"));
        String take = body(bar, "private boolean takeBeforeIme(int keyCode, KeyEvent e)");
        assertTrue("UP of a taken DOWN first", take.indexOf("mTakenDown.delete(keyCode);") < take.indexOf("boolean virt = isVirtualKey(e);"));
        assertTrue("virtual → the fix55 rule", take.contains("TermSearchRules.preImeTakes(true, mImeBound, since, uc,"));
        assertTrue("physical → the 1.2.1 rule", take.contains("TermSearchRules.preImeTakes(mImeBound, since, uc,"));
        assertTrue("ACTION_MULTIPLE: virtual taken at any time", take.contains("if (!virt && (mImeBound || since < 0 || since > TermSearchRules.IME_BIND_GRACE_MS)) return false;"));
        assertTrue("taken DOWN recorded", take.contains("mTakenDown.put(keyCode, true);"));
    }

    @Test
    public void terminalStraysVirtualKeysBeforeTheIme() throws IOException {
        String ts = read(T + "TerminalScreen.java");
        String d = body(ts, "public boolean dispatchKeyEventPreIme(KeyEvent e)");
        assertTrue("override → strayBeforeIme first", d.indexOf("if (strayBeforeIme(e)) return true;") >= 0
            && d.indexOf("if (strayBeforeIme(e)) return true;") < d.indexOf("super.dispatchKeyEventPreIme(e)"));
        String s = body(ts, "private boolean strayBeforeIme(KeyEvent e)");
        assertTrue("UP of a strayed DOWN swallowed", s.indexOf("mStrayPreImeDown.delete(k);") >= 0
            && s.indexOf("mStrayPreImeDown.delete(k);") < s.indexOf("TermSearchBar.isVirtualKey(e)"));
        assertTrue("pure rule with the terminal's focus + chosen state",
            s.contains("TermSearchRules.strayBeforeIme(mSearchOpen, mSearchTerminalChosen, tf, virt, cp, e.isSystem(),"));
        assertTrue("tf = the terminal itself is focused", s.contains("boolean tf = mTerminalView.isFocused();"));
        assertTrue("goes through strayToSearch (arm, type, focus), never the session", s.contains("strayToSearch(cp, false);")
            && !s.contains("session") && !s.contains("sendText") && !s.contains("mTerminalView.dispatch"));
        assertTrue("multi-char virtual text typed + focus", s.contains("TermSearchRules.strayText(e.getCharacters())") && s.contains("strayToSearch(0, false);"));
        assertTrue("not a physical key", s.contains("mStrayPreImeDown.put(k, true);") || s.contains("mStrayHw = false;"));
        // rev-vc49 N1 / N5: nothing outlives the bar
        String cs = body(ts, "public void closeSearch()");
        assertTrue("close clears strayed DOWNs + the kept trace", cs.contains("mStrayPreImeDown.clear();") && cs.contains("mSearchLossStack = null;"));
        assertTrue("detach clears strayed DOWNs", body(ts, "protected void onDetachedFromWindow()").contains("mStrayPreImeDown.clear();"));
        assertTrue("rev-vc49 N2: open/chosen checked before the device lookup", s.indexOf("if (!mSearchOpen || mSearchTerminalChosen) return false;") >= 0
            && s.indexOf("if (!mSearchOpen || mSearchTerminalChosen) return false;") < s.indexOf("TermSearchBar.isVirtualKey(e)"));
        String bar = read(T + "TermSearchBar.java");
        String v = body(bar, "static boolean isVirtualKey(KeyEvent e)");
        assertTrue("rev-vc49 N3: soft-keyboard flag excluded first", v.indexOf("KeyEvent.FLAG_SOFT_KEYBOARD") >= 0
            && v.indexOf("KeyEvent.FLAG_SOFT_KEYBOARD") < v.indexOf("VIRTUAL_KEYBOARD"));
        // strayToSearch's R48-2 order is kept
        String st = body(ts, "private void strayToSearch(int codePoint, boolean ctrlOrAlt)");
        assertTrue("stray: arm before type + focus", st.indexOf("mSearchBar.armTypeAhead();") >= 0
            && st.indexOf("mSearchBar.armTypeAhead();") < st.indexOf("mSearchBar.typeIntoField(codePoint)"));
        assertTrue("code point 0 is never typed", !TermTextScale.searchFieldTakes(0, false));
    }

    @Test
    public void unchosenLossIsLoggedOncePerOpenWithoutTypedText() throws IOException {
        String ts = read(T + "TerminalScreen.java");
        String lost = body(ts, "public void onFieldFocusLost()");
        assertTrue("caller kept, not logged here (R48-1)", lost.contains("mSearchLossStack = lossCaller();")
            && !lost.contains("Log.") && !lost.contains("new Throwable("));
        assertTrue("…only for a loss that may be unchosen", lost.indexOf("if (!mSearchOpen || mSearchTerminalChosen) return;")
            < lost.indexOf("mSearchLossStack = lossCaller();"));
        String rf = body(ts, "private final Runnable mSearchRefocus = new Runnable()");
        assertTrue("logged once per open, after the tap path could mark itself chosen",
            rf.contains("if (loss != null && mSearchOpen && !mSearchTerminalChosen && !mSearchLossLogged) {") && rf.contains("mSearchLossLogged = true;"));
        assertTrue("class/method names only", rf.contains("TermSearchRules.callerLine(loss.getStackTrace(), 40)"));
        assertTrue("fix54 pin kept: the refocus rule call", rf.contains("TermSearchRules.refocusField(mSearchOpen, mSearchBar.getVisibility() == VISIBLE, mSearchTerminalChosen,"));
        String os = body(ts, "public void openSearch(String initial)");
        assertTrue("reset on a fresh open only", os.contains("if (!was) mSearchLossLogged = false;"));
        // privacy (rev-vc48 R48-8 d): no FIND_TAG statement concatenates the query or field text
        int i = 0;
        while ((i = ts.indexOf("Log.i(FIND_TAG", i)) >= 0) {
            int end = ts.indexOf(");", i);
            String stmt = ts.substring(i, end);
            assertFalse("FIND_TAG no query: " + stmt, stmt.contains("query") || stmt.contains("getText") || stmt.contains("mSearch.")
                || stmt.contains("codePoint"));
            i = end;
        }
        assertEquals("two FIND_TAG statements in the refocus path", 2, count(rf, "Log.i(FIND_TAG"));
    }
}

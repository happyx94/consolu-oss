package com.lulabs.consolu.term;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import org.junit.Test;

/**
 * 1.2.5 fix58 (C38): (1) TalkBack hears once per search when the key bar steps aside (TerminalScreen.updateChromeVisibility);
 * (2) a query cut at TermSearch.MAX_QUERY shows a throttled toast (TermSearchBar filter, rev-vc51 N4). Shape checks read the
 * sources by path (-Dconsolu.root=the tree); strings must exist in EN and zh-TW with the same format argument.
 */
public class Fix58Test {
    private static final Path ROOT = Paths.get(System.getProperty("consolu.root", "."));

    private static String read(String rel) throws Exception {
        return new String(Files.readAllBytes(ROOT.resolve(rel)), StandardCharsets.UTF_8);
    }

    private static final String TS = "app/src/main/java/com/lulabs/consolu/term/TerminalScreen.java";
    private static final String BAR = "app/src/main/java/com/lulabs/consolu/term/TermSearchBar.java";

    @Test public void gapConstant() {
        assertEquals(3_000L, TermSearchRules.LIMIT_TOAST_GAP_MS);
        assertEquals(256, TermSearch.MAX_QUERY);
    }

    @Test public void keyBarAnnouncedOncePerSearch() throws Exception {
        String s = read(TS);
        int vis = s.indexOf("mKeyBar.setVisibility(keys);");
        assertTrue("key bar visibility change", vis > 0);
        String after = s.substring(vis, Math.min(s.length(), vis + 700));
        assertTrue("announces only on GONE and only once", after.contains("if (keys == GONE && !mSearchKeysSaid)"));
        assertTrue(after.contains("mSearchKeysSaid = true;"));
        assertTrue(after.contains("announceForAccessibility(TermRes.string(getContext(), \"p11t_search_keys_hidden\""));
        assertTrue("reset when a new search opens", s.contains("if (!was) mSearchKeysSaid = false;"));
    }

    @Test public void limitToastWiredAndThrottled() throws Exception {
        String s = read(BAR);
        assertTrue(s.contains("new InputFilter.LengthFilter(TermSearch.MAX_QUERY) {"));
        assertTrue("only when the filter actually cut text", s.contains("if (r != null && end > start && r.length() < end - start) onQueryLimit();"));
        assertTrue(s.contains("now - mLimitToastAt < TermSearchRules.LIMIT_TOAST_GAP_MS && mLimitToastAt != 0"));
        assertTrue(s.contains("\"p11t_search_limit\""));
        assertTrue(s.contains("TermSearch.MAX_QUERY), android.widget.Toast.LENGTH_SHORT).show();"));
    }

    @Test public void stringsBothLocales() throws Exception {
        String en = read("app/src/main/res/values/p11t_strings.xml");
        String zh = read("app/src/main/res/values-zh-rTW/p11t_strings.xml");
        for (String x : new String[]{en, zh}) {
            assertTrue(x.contains("name=\"p11t_search_keys_hidden\""));
            assertTrue(x.contains("name=\"p11t_search_limit\""));
        }
        assertTrue(en.contains("Search is limited to %1$d characters."));
        assertTrue(zh.contains("搜尋最多 %1$d 個字元。"));
    }

    @Test public void findBarNavKeys() {
        // Tab, Shift+Tab (shift isn't a parameter) and the four arrows on a focused bar button: Android focus navigation
        for (int k : new int[]{KeyRouting.KEYCODE_TAB, KeyRouting.KEYCODE_DPAD_UP, KeyRouting.KEYCODE_DPAD_DOWN,
                KeyRouting.KEYCODE_DPAD_LEFT, KeyRouting.KEYCODE_DPAD_RIGHT}) {
            assertTrue(KeyRouting.findBarNav(false, k, false, false, false, false, true, false));
        }
    }

    @Test public void findBarNavNotElsewhere() {
        int tab = KeyRouting.KEYCODE_TAB;
        assertFalse("the field keeps its own keys", KeyRouting.findBarNav(false, tab, false, false, false, false, true, true));
        assertFalse("outside the bar", KeyRouting.findBarNav(false, tab, false, false, false, false, false, false));
        assertFalse("Ctrl+Tab stays the chrome chord", KeyRouting.findBarNav(false, tab, true, false, false, false, true, false));
        assertFalse("Alt", KeyRouting.findBarNav(false, tab, false, true, false, false, true, false));
        assertFalse("Meta", KeyRouting.findBarNav(false, tab, false, false, true, false, true, false));
        assertFalse("overlay up", KeyRouting.findBarNav(false, tab, false, false, false, true, true, false));
        assertFalse("system key", KeyRouting.findBarNav(true, tab, false, false, false, false, true, false));
        assertFalse("typing key", KeyRouting.findBarNav(false, 29 /* A */, false, false, false, false, true, false));
        assertFalse("Enter is findBarPress's", KeyRouting.findBarNav(false, KeyRouting.KEYCODE_ENTER, false, false, false, false, true, false));
    }

    @Test public void findBarNavWiredBeforeShellRoute() throws Exception {
        String w = read("app/src/main/java/com/lulabs/consolu/ui/workspace/WorkspaceActivity.kt");
        int nav = w.indexOf("KeyRouting.findBarNav(");
        int route = w.indexOf("when (KeyRouting.route(event.isSystem, kind");
        assertTrue(nav > 0 && route > nav);
        assertTrue(w.substring(nav, route).contains("f?.onCheckIsTextEditor() == true)) return false"));
    }

    @Test public void tabRingWraps() {
        assertEquals(1, TermSearchRules.ringStep(0, 5, true));
        assertEquals(0, TermSearchRules.ringStep(4, 5, true));
        assertEquals(4, TermSearchRules.ringStep(0, 5, false));
        assertEquals(2, TermSearchRules.ringStep(3, 5, false));
        assertEquals(0, TermSearchRules.ringStep(0, 1, true));
        assertEquals(-1, TermSearchRules.ringStep(-1, 5, true));
        assertEquals(-1, TermSearchRules.ringStep(5, 5, true));
        assertEquals(-1, TermSearchRules.ringStep(0, 0, false));
    }

    @Test public void barOverridesFocusSearchForTabOnly() throws Exception {
        String s = read(BAR);
        assertTrue(s.contains("public View focusSearch(View focused, int direction)"));
        assertTrue(s.contains("direction == View.FOCUS_FORWARD || direction == View.FOCUS_BACKWARD"));
        assertTrue(s.contains("{mField, mCase, mOlder, mNewer, mClose}")); // 1.2.6 fix59: View[] all = {…}
        assertTrue(s.contains("return super.focusSearch(focused, direction);"));
    }
}

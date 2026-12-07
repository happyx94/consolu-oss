package com.lulabs.consolu.term;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.junit.Test;

/**
 * Lu Labs (Consolu 1.2, term12): the code shapes of the wiring the pure rules can't see (read by path,
 * -Dconsolu.root=the tree): E46-3 type-ahead, SEC45C-3 ACTION_MULTIPLE, N2/N3/N5, UX45-9 theme colours, E46-2 hint locales,
 * UX45-10 notice, SEC45B-3 rebalance, and the p12t_ strings in EN + zh-TW.
 */
public class Term12ShapeTest {

    private static final Path ROOT = Paths.get(System.getProperty("consolu.root", "."));
    private static final String T = "app/src/main/java/com/lulabs/consolu/term/";

    private static String read(String rel) throws IOException {
        return new String(Files.readAllBytes(ROOT.resolve(rel)), StandardCharsets.UTF_8);
    }

    /** The block whose header contains {@code header} (balanced braces), code lines only (comment lines dropped). */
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
    public void typeAheadWiring() throws IOException {
        String bar = read(T + "TermSearchBar.java");
        assertTrue("field is the QueryField", bar.contains("mField = new QueryField(c);"));
        String pre = body(bar, "public boolean onKeyPreIme(int keyCode, KeyEvent event)");
        assertTrue("onKeyPreIme → takeBeforeIme first", pre.contains("if (takeBeforeIme(keyCode, event)) return true;"));
        String ic = body(bar, "public InputConnection onCreateInputConnection(EditorInfo out)");
        assertTrue("new connection = not bound yet + watched", ic.contains("mImeBound = false;") && ic.contains("new BoundWatch(ic)"));
        String take = body(bar, "private boolean takeBeforeIme(int keyCode, KeyEvent e)");
        assertTrue("uses the pure rule", take.contains("TermSearchRules.preImeTakes(mImeBound, since,"));
        assertTrue("ACTION_MULTIPLE before bind → strayText", take.contains("TermSearchRules.strayText(e.getCharacters())"));
        assertTrue("taken DOWN's UP swallowed", take.contains("mTakenDown.get(keyCode)") && take.contains("mTakenDown.put(keyCode, true);"));
        String ff = body(bar, "void focusField(boolean showIme)");
        assertTrue("synchronous showSoftInput, posted retry", ff.contains("if (!imm.showSoftInput(mField, 0)) mField.post("));
        String ts = read(T + "TerminalScreen.java");
        String os = body(ts, "public void openSearch(String initial)");
        assertTrue("openSearch arms before focusField", os.indexOf("mSearchBar.armTypeAhead()") >= 0
            && os.indexOf("mSearchBar.armTypeAhead()") < os.indexOf("mSearchBar.focusField("));
        assertTrue("fix49 pin kept: prepare before focusField", os.indexOf("mSearchBar.prepare(bw)") < os.indexOf("mSearchBar.focusField("));
    }

    @Test
    public void guardWiring() throws IOException {
        String ts = read(T + "TerminalScreen.java");
        String kd = body(ts, "public boolean onKeyDown(int keyCode, KeyEvent e, TerminalSession session)");
        int g = kd.indexOf("TermTextScale.searchKeyRoute(mSearchOpen, mSearchTerminalChosen, e.isSystem())");
        int m = kd.indexOf("e.getAction() == KeyEvent.ACTION_MULTIPLE && keyCode == KeyEvent.KEYCODE_UNKNOWN && e.getCharacters() != null");
        int s = kd.indexOf("strayToSearch(e.getUnicodeChar(e.getMetaState())");
        assertTrue("SEC45C-3 inside the guard, before strayToSearch: " + g + " " + m + " " + s, g >= 0 && g < m && m < s);
        assertTrue("SEC45C-3 types the characters", kd.contains("for (int cp : TermSearchRules.strayText(e.getCharacters())) mSearchBar.typeIntoField(cp);"));
        assertTrue("N5: physical keyboard noted", kd.contains("mStrayHw = e.getDeviceId() != android.view.KeyCharacterMap.VIRTUAL_KEYBOARD;"));
        String cp = body(ts, "public boolean onCodePoint(int codePoint, boolean ctrlDown, TerminalSession session)");
        assertTrue("N3: key-bar text bypass", cp.contains("if (!mKeyBarText && TermTextScale.searchKeyRoute(mSearchOpen, mSearchTerminalChosen, false)"));
        assertTrue("key-bar text sets / clears the bypass", ts.contains("mKeyBarText = true;") && ts.contains("mKeyBarText = false;"));
        for (String h : new String[]{"public void onSingleTapUp(MotionEvent e)", "private void reclaimFocus()", "public void toggleKeyboard()",
            "public void sendText(String text)", "public void pasteText(final String text)", "public boolean pasteHeldLine(String id)"}) {
            assertTrue("SEC45C-2 settle in " + h, body(ts, h).contains("settleTerminalChoice();"));
        }
        assertTrue("settle uses the pure rule", body(ts, "private void settleTerminalChoice()")
            .contains("TermSearchRules.terminalChosen(mSearchTerminalChosen, mSearchBar.fieldHasFocus())"));
        assertTrue("N2: Back over an open bar is Back", body(ts, "public boolean shouldBackButtonBeMappedToEscape()").contains("return !mSearchOpen && InputGate.backIsEscape("));
        String st = body(ts, "private void strayToSearch(int codePoint, boolean ctrlOrAlt)");
        assertTrue("N5: no soft keyboard for a hardware stray", st.contains("if (hw) mSearchBar.focusField(false);"));
    }

    @Test
    public void themeHintNoticeBudgetWiring() throws IOException {
        String ts = read(T + "TerminalScreen.java");
        assertEquals("UX45-9: highlight colours from the theme at build + theme change", 2, count(ts, "mSearch.setColors(mTheme.searchColors());"));
        String th = read(T + "TermTheme.java");
        assertTrue("UX45-9: loaded from resources with defaults", th.contains("search[i] = TermRes.color(c, sn[i], search[i]);"));
        String bar = read(T + "TermSearchBar.java");
        assertTrue("E46-2: ASCII-first hint locales in a zh UI", bar.contains("mField.setImeHintLocales(new LocaleList(Locale.US, ui.get(0)))")
            && bar.contains("\"zh\".equals(ui.get(0).getLanguage())"));
        String tr = body(ts, "public void onScrollbackTrimmed()");
        assertTrue("UX45-10: burst rule → notice", tr.contains("if (mTrimBurst.onTrim(SystemClock.uptimeMillis(), 1)) showTrimNotice();"));
        String sn = body(ts, "private void showTrimNotice()");
        assertTrue("UX45-10: TalkBack announce", sn.contains("announceForAccessibility(text);"));
        assertTrue("UX45-10: never written to a session", !sn.contains("write(") && !sn.contains("session"));
        String se = read(T + "TermSessions.java");
        assertTrue("SEC45B-3: rebalance uses viewedCap", body(se, "static int rebalance()").contains("caps[i] = ScrollbackBudget.viewedCap(caps[i], back, screen);"));
        String pr = body(bar, "void prepare(int widthPx)");
        assertTrue("E46-1: compact row decided in prepare", pr.contains("TermSearchRules.barLayout(true, inner, compactFixedPx(dp)"));
        assertTrue("fix49 pin kept", pr.contains("TermTextScale.searchBarRearrange(mArranged, mStacked, st)"));
    }

    @Test
    public void stringsInBothLanguagesAndNoPersonalNames() throws IOException {
        String en = read("app/src/main/res/values/strings.xml"), zh = read("app/src/main/res/values-zh-rTW/strings.xml");
        Pattern p = Pattern.compile("<string name=\"(p12t_[a-z_]+)\">([^<]*)</string>");
        List<String> enKeys = keys(p, en), zhKeys = keys(p, zh);
        assertEquals("p12t keys EN = zh-TW", enKeys, zhKeys);
        assertTrue("two p12t keys", enKeys.size() == 2 && enKeys.contains("p12t_search_hint_short") && enKeys.contains("p12t_trim_notice"));
        assertTrue("zh trim notice", zh.contains("為節省記憶體，已清除較早的輸出"));
        Pattern nm = Pattern.compile("(?i)\\b(example-" + "owner|example-" + "assistant)\\b");
        List<String> hits = new ArrayList<>();
        try (Stream<Path> s = Files.walk(ROOT.resolve("test/jvm/term12"))) {
            for (Path f : (Iterable<Path>) s.filter(Files::isRegularFile)::iterator) {
                List<String> lines = Files.readAllLines(f, StandardCharsets.UTF_8);
                for (int i = 0; i < lines.size(); i++) if (nm.matcher(lines.get(i)).find()) hits.add(f.getFileName() + ":" + (i + 1));
            }
        }
        assertEquals("no personal / agent name in test/jvm/term12", new ArrayList<String>(), hits);
    }

    private static List<String> keys(Pattern p, String xml) {
        List<String> out = new ArrayList<>();
        Matcher m = p.matcher(xml);
        while (m.find()) out.add(m.group(1));
        java.util.Collections.sort(out);
        return out;
    }

    private static int count(String hay, String needle) {
        int n = 0;
        for (int i = hay.indexOf(needle); i >= 0; i = hay.indexOf(needle, i + needle.length())) n++;
        return n;
    }
}

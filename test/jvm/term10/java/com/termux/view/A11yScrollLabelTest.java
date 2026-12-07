package com.termux.view;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.Test;

/**
 * Lu Labs 1.0 (Consolu, term10b): ux-1.0a UX10-2 — the terminal's a11y text while scrolled back is the rows on screen,
 * led by "Scrolled back N lines"; every local scroll path rebuilds it. Pure JVM: {@link A11yScrollLabel} plus source
 * and resource checks (TerminalView itself needs a device).
 */
public class A11yScrollLabelTest {

    static final String ONE_EN = "Scrolled back 1 line", MANY_EN = "Scrolled back %1$d lines";

    static File root() {
        return new File(System.getProperty("consolu.root", "."));
    }

    static String read(String rel) throws Exception {
        return new String(Files.readAllBytes(new File(root(), rel).toPath()), StandardCharsets.UTF_8);
    }

    static String str(String xml, String name) {
        Matcher m = Pattern.compile("<string name=\"" + name + "\">([^<]*)</string>").matcher(xml);
        assertTrue("missing string " + name, m.find());
        return m.group(1);
    }

    @Test
    public void atBottomTheRowsAreUnchanged() {
        assertEquals("$ ls\nfoo", A11yScrollLabel.compose("$ ls\nfoo", 0, ONE_EN, MANY_EN, ", ").toString());
        // above-the-bottom offsets never go negative in practice, but a negative value must not add a label
        assertEquals("rows", A11yScrollLabel.compose("rows", -3, ONE_EN, MANY_EN, ", ").toString());
    }

    @Test
    public void scrolledBackLeadsWithTheState() {
        assertEquals("Scrolled back 1 line, 999941", A11yScrollLabel.compose("999941", 1, ONE_EN, MANY_EN, ", ").toString());
        assertEquals("Scrolled back 60 lines, 999920\n999921",
            A11yScrollLabel.compose("999920\n999921", 60, ONE_EN, MANY_EN, ", ").toString());
        // 10,000-row cap: the full scrollback back
        assertEquals("Scrolled back 10000 lines, x", A11yScrollLabel.compose("x", 10000, ONE_EN, MANY_EN, ", ").toString());
    }

    @Test
    public void unsetLabelsKeepTheRowsAndBlankRowsKeepTheState() {
        assertEquals("rows", A11yScrollLabel.compose("rows", 5, null, null, ", ").toString());
        assertEquals("Scrolled back 5 lines", A11yScrollLabel.compose("", 5, ONE_EN, MANY_EN, ", ").toString());
        assertEquals("Scrolled back 1 line", A11yScrollLabel.compose(null, 1, ONE_EN, MANY_EN, ", ").toString());
        // no one-line variant: the format covers 1 too; a broken format falls back to its raw text, never throws
        assertEquals("Scrolled back 1 lines, r", A11yScrollLabel.compose("r", 1, null, MANY_EN, ", ").toString());
        assertEquals("Back %1$s %2$d, r", A11yScrollLabel.compose("r", 4, null, "Back %1$s %2$d", ", ").toString());
    }

    @Test
    public void resourcesEnAndZhHaveTheSameKeysAndCompose() throws Exception {
        String en = read("app/src/main/res/values/p10m_strings.xml");
        String zh = read("app/src/main/res/values-zh-rTW/p10m_strings.xml");
        String joinEn = str(read("app/src/main/res/values/strings.xml"), "cl_a11y_join").replace("\"", "");
        String joinZh = str(read("app/src/main/res/values-zh-rTW/strings.xml"), "cl_a11y_join");
        assertEquals(", ", joinEn);
        assertEquals("，", joinZh);
        for (String k : new String[]{"p10m_term_a11y_scrolled_one", "p10m_term_a11y_scrolled"}) {
            str(en, k);
            str(zh, k);
        }
        Matcher keys = Pattern.compile("<string name=\"([^\"]+)\"").matcher(en);
        int n = 0;
        while (keys.find()) {
            n++;
            str(zh, keys.group(1));
        }
        Matcher keysZh = Pattern.compile("<string name=\"([^\"]+)\"").matcher(zh);
        int nz = 0;
        while (keysZh.find()) nz++;
        assertEquals("same key count EN/zh", n, nz);
        assertEquals(ONE_EN, str(en, "p10m_term_a11y_scrolled_one"));
        assertEquals(MANY_EN, str(en, "p10m_term_a11y_scrolled"));
        assertEquals("已向上捲動 60 行，999920", A11yScrollLabel.compose("999920", 60,
            str(zh, "p10m_term_a11y_scrolled_one"), str(zh, "p10m_term_a11y_scrolled"), joinZh).toString());
        assertEquals("已向上捲動 1 行，x", A11yScrollLabel.compose("x", 1,
            str(zh, "p10m_term_a11y_scrolled_one"), str(zh, "p10m_term_a11y_scrolled"), joinZh).toString());
        System.out.println("A11yScrollLabelTest: " + n + " p10m keys in EN and zh-TW");
    }

    /** Every local scroll path rebuilds the a11y text; the text composes the rows back from the live bottom. */
    @Test
    public void terminalViewWiring() throws Exception {
        String tv = read("third_party/termux/terminal-view/src/main/java/com/termux/view/TerminalView.java");
        assertTrue(tv.contains("A11yScrollLabel.compose(getText(), mExtraBottomRows - mTopRow,"));
        assertTrue(body(tv, "void doScroll(MotionEvent event, int rowsDown)").contains("if (movedLocally) scheduleAccessibilityText();"));
        assertTrue(body(tv, "public void scrollToBottom()").contains("scheduleAccessibilityText();"));
        assertTrue(body(tv, "private void updateExtraBottomRows()").contains("scheduleAccessibilityText();"));
        assertTrue(body(tv, "public void onScreenUpdated()").contains("scheduleAccessibilityText();"));
        // the text itself follows mTopRow (the rows on screen, not the tail)
        assertTrue(tv.contains("getSelectedText(0, mTopRow, mEmulator.mColumns, mTopRow + mEmulator.mRows)"));
        String ts = read("app/src/main/java/com/lulabs/consolu/term/TerminalScreen.java");
        assertTrue(ts.contains("setScrolledBackA11yText(TermRes.string(c, \"p10m_term_a11y_scrolled_one\""));
        assertTrue(ts.contains("TermRes.string(c, \"p10m_term_a11y_scrolled\", \"Scrolled back %1$d lines\")"));
    }

    /** The source of the method whose signature line is {@code sig}, up to its matching closing brace. */
    static String body(String src, String sig) {
        int i = src.indexOf(sig);
        assertTrue("missing " + sig, i >= 0);
        int open = src.indexOf('{', i), depth = 0;
        for (int j = open; j < src.length(); j++) {
            char ch = src.charAt(j);
            if (ch == '{') depth++;
            else if (ch == '}' && --depth == 0) return src.substring(open, j + 1);
        }
        throw new AssertionError("unbalanced " + sig);
    }
}

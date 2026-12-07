package com.lulabs.consolu.term10;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.Test;

/**
 * Lu Labs (Consolu 1.0, lane term10, P-2 / emu36-O3 item 2): every string the key bar, the suggestion row, the session
 * chips and the terminal view look up by name exists in EN and zh-TW, the key names are words (not the 2–4 letter
 * labels drawn on the keys), and the chrome joins accessibility parts with cl_a11y_join, not an ASCII ", ".
 */
public class TermA11yLabelsTest {

    static File root() {
        return new File(System.getProperty("consolu.root", "."));
    }

    static String read(String rel) throws IOException {
        return new String(Files.readAllBytes(new File(root(), rel).toPath()), StandardCharsets.UTF_8);
    }

    static final Pattern STRING = Pattern.compile("<string name=\"([a-z0-9_]+)\"[^>]*>(.*?)</string>", Pattern.DOTALL);

    static Map<String, String> strings(String dir) throws IOException {
        Map<String, String> m = new TreeMap<>();
        File[] fs = new File(root(), "app/src/main/res/" + dir).listFiles();
        assertTrue(dir, fs != null);
        for (File f : fs) {
            if (!f.getName().endsWith(".xml")) continue;
            Matcher x = STRING.matcher(new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8));
            while (x.find()) m.put(x.group(1), x.group(2));
        }
        return m;
    }

    static final String[] CHROME = {
        "app/src/main/java/com/lulabs/consolu/term/TermKeyBar.java",
        "app/src/main/java/com/lulabs/consolu/term/TermSuggestionRow.java",
        "app/src/main/java/com/lulabs/consolu/term/TermSessionTabs.java",
        "app/src/main/java/com/lulabs/consolu/term/TerminalScreen.java",
    };

    @Test
    public void everyLookedUpChromeStringExistsInBothLanguages() throws IOException {
        Map<String, String> en = strings("values"), zh = strings("values-zh-rTW");
        Pattern ref = Pattern.compile("TermRes\\.string\\(\\s*[a-zA-Z()]+\\s*,\\s*\"([a-z0-9_]+)\"");
        Set<String> names = new TreeSet<>();
        for (String f : CHROME) {
            Matcher m = ref.matcher(read(f));
            while (m.find()) names.add(m.group(1));
        }
        assertTrue("found " + names.size(), names.size() >= 30);
        Set<String> missing = new TreeSet<>();
        for (String n : names) {
            if (!en.containsKey(n)) missing.add("EN " + n);
            if (!zh.containsKey(n)) missing.add("zh-TW " + n);
        }
        assertEquals("missing strings", "[]", missing.toString());
        System.out.println("TermA11yLabelsTest: " + names.size() + " chrome strings looked up by name, all in EN + zh-TW");
    }

    @Test
    public void keyNamesAreWordsInBothLanguages() throws IOException {
        Map<String, String> en = strings("values"), zh = strings("values-zh-rTW");
        String[][] expect = {
            {"term_key_esc", "Escape"}, {"term_key_tab", "Tab"}, {"term_key_ctrl", "Control"}, {"term_key_alt", "Alt"},
            {"term_key_left", "Left arrow"}, {"term_key_up", "Up arrow"}, {"term_key_down", "Down arrow"},
            {"term_key_right", "Right arrow"}, {"term_key_pgup", "Page up"}, {"term_key_pgdn", "Page down"},
            {"term_kb_toggle", "Show or hide keyboard"}, {"term_key_dpad", "Arrow pad"},
        };
        for (String[] e : expect) {
            assertEquals(e[0], e[1], en.get(e[0]));
            String z = zh.get(e[0]);
            assertTrue(e[0] + " zh", z != null && !z.isEmpty() && !z.equals(e[1]));
        }
        // zh arrows are words (向左鍵 …), not glyphs
        for (String k : new String[]{"term_key_left", "term_key_up", "term_key_down", "term_key_right"}) {
            assertFalse(k, zh.get(k).matches(".*[←↑↓→].*"));
        }
        // the long-press format joins with the language's own comma
        assertTrue(en.get("term_key_alt_a11y").contains(", "));
        assertTrue(zh.get("term_key_alt_a11y").contains("，") && !zh.get("term_key_alt_a11y").contains(", "));
        assertEquals("\", \"", en.get("cl_a11y_join"));
        assertEquals("，", zh.get("cl_a11y_join"));
    }

    @Test
    public void chromeA11yTextNeverJoinsWithAnAsciiComma() throws IOException {
        // An ASCII join is a ", " literal concatenated with + (an argument separator between two literals, such as
        // TermRes.string(c, "name", "fallback"), is not a join; the fallback text itself is never shown when the resource exists).
        Pattern ascii = Pattern.compile("setContentDescription\\([^;]*(\\+\\s*\", \"|\", \"\\s*\\+)");
        for (String f : CHROME) {
            Matcher m = ascii.matcher(read(f));
            assertFalse(f + ": " + (m.find() ? m.group() : ""), ascii.matcher(read(f)).find());
        }
        assertTrue(read(CHROME[1]).contains("TermRes.a11yJoin(c, s.label, kindName, s.hint)"));
        assertTrue(read(CHROME[2]).contains("TermRes.a11yJoin(c, t.label, status,"));
    }
}

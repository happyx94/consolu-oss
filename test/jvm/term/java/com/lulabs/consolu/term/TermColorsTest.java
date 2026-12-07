package com.lulabs.consolu.term;

import junit.framework.TestCase;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Lu Labs (Consolu): WCAG contrast of every text/background pair the terminal screen RENDERS (enumerated from
 * TermKeyBar / TermSuggestionRow / TermSessionTabs / TerminalScreen draw code), for the built-in defaults AND for the
 * colours the app will actually load from res/ (lane ui's cl_ws_* + term_colors.xml; needs -Dconsolu.root, set by
 * tools/term_test.sh). Text pairs >= 4.5:1, non-text UI (status dots, icons, handles, lit key edge) >= 3:1.
 * Every measured ratio is printed ("CONTRAST ...") into build-term/test-report.txt.
 */
public class TermColorsTest extends TestCase {

    static final class Pair {
        final String what;
        final int fgIdx, bgIdx;
        final double min;

        Pair(String what, int fgIdx, int bgIdx, double min) {
            this.what = what;
            this.fgIdx = fgIdx;
            this.bgIdx = bgIdx;
            this.min = min;
        }
    }

    static final int PAL_BG = -1;

    static final Pair[] PAIRS = {
        // text (4.5:1)
        new Pair("key label (keyText on keyBg)", TermTheme.KEY_TEXT, TermTheme.KEY_BG, 4.5),
        new Pair("lit key label / banner primary (onAccent on accent)", TermTheme.ON_ACCENT, TermTheme.ACCENT, 4.5),
        new Pair("key long-press hint (muted on keyBg)", TermTheme.MUTED, TermTheme.KEY_BG, 4.5),
        new Pair("suggestion chip text (suggestionText on chip)", TermTheme.SUGG_TEXT, TermTheme.CHIP, 4.5),
        new Pair("active tab label (chipTextOn on chipOn)", TermTheme.CHIP_TEXT_ON, TermTheme.CHIP_ON, 4.5),
        new Pair("tab label / banner Close (chipText on chip)", TermTheme.CHIP_TEXT, TermTheme.CHIP, 4.5),
        new Pair("exit banner + IME composing text (suggestionText on card)", TermTheme.SUGG_TEXT, TermTheme.CARD, 4.5),
        // non-text UI (3:1)
        new Pair("chip icons / connecting dot (accent on chip)", TermTheme.ACCENT, TermTheme.CHIP, 3.0),
        new Pair("connecting dot on active tab (accent on chipOn)", TermTheme.ACCENT, TermTheme.CHIP_ON, 3.0),
        new Pair("live dot (ok on chip)", TermTheme.OK, TermTheme.CHIP, 3.0),
        new Pair("live dot on active tab (ok on chipOn)", TermTheme.OK, TermTheme.CHIP_ON, 3.0),
        new Pair("disconnected dot (err on chip)", TermTheme.ERR, TermTheme.CHIP, 3.0),
        new Pair("disconnected dot on active tab (err on chipOn)", TermTheme.ERR, TermTheme.CHIP_ON, 3.0),
        new Pair("ended dot (muted on chip)", TermTheme.MUTED, TermTheme.CHIP, 3.0),
        new Pair("lit key face vs bar (accent on chromeBg)", TermTheme.ACCENT, TermTheme.BG, 3.0),
        new Pair("selection handles (accent on terminal bg)", TermTheme.ACCENT, PAL_BG, 3.0),
    };

    private static int bgOf(TermTheme t, int[] c, int idx) {
        return idx == PAL_BG ? t.palette.background : c[idx];
    }

    private static List<String> check(String label, TermTheme t, int[] c) {
        List<String> fails = new ArrayList<>();
        double worstText = 99, worstUi = 99;
        for (Pair p : PAIRS) {
            double r = TermPalette.contrast(c[p.fgIdx], bgOf(t, c, p.bgIdx));
            System.out.println(String.format(Locale.US, "CONTRAST %-22s %5.2f:1 (min %.1f) %s #%06X on #%06X", label, r, p.min, p.what,
                c[p.fgIdx] & 0xFFFFFF, bgOf(t, c, p.bgIdx) & 0xFFFFFF));
            if (p.min >= 4.5) worstText = Math.min(worstText, r);
            else worstUi = Math.min(worstUi, r);
            if (r < p.min) fails.add(String.format(Locale.US, "%s: %s %.2f < %.1f", label, p.what, r, p.min));
        }
        System.out.println(String.format(Locale.US, "CONTRAST %-22s worst text %.2f:1, worst non-text %.2f:1 (%d pairs)", label,
            worstText, worstUi, PAIRS.length));
        return fails;
    }

    private static int[] chrome(TermTheme t) {
        int[] c = new int[TermTheme.COUNT];
        c[TermTheme.BG] = t.chromeBg;
        c[TermTheme.CHIP] = t.chip;
        c[TermTheme.CHIP_ON] = t.chipOn;
        c[TermTheme.CHIP_LINE] = t.chipLine;
        c[TermTheme.CHIP_LINE_ON] = t.chipLineOn;
        c[TermTheme.CHIP_TEXT] = t.chipText;
        c[TermTheme.CHIP_TEXT_ON] = t.chipTextOn;
        c[TermTheme.SUGG_TEXT] = t.suggestionText;
        c[TermTheme.LINE] = t.line;
        c[TermTheme.OK] = t.ok;
        c[TermTheme.ERR] = t.err;
        c[TermTheme.MUTED] = t.muted;
        c[TermTheme.ACCENT] = t.accent;
        c[TermTheme.ON_ACCENT] = t.onAccent;
        c[TermTheme.KEY_BG] = t.keyBg;
        c[TermTheme.KEY_TEXT] = t.keyText;
        c[TermTheme.KEY_EDGE] = t.keyEdge;
        c[TermTheme.KEY_EDGE_ON] = t.keyEdgeOn;
        c[TermTheme.RIPPLE] = t.ripple;
        c[TermTheme.CARD] = t.card;
        c[TermTheme.SELECTION] = t.selection;
        return c;
    }

    public void testPaletteTextColoursMeetAA() {
        for (TermPalette p : new TermPalette[]{TermPalette.DARK, TermPalette.LIGHT}) {
            double worst = 99;
            for (int i = 0; i < 16; i++) {
                if (!TermPalette.isTextColorIndex(i)) continue;
                double r = TermPalette.contrast(p.ansi[i], p.background);
                worst = Math.min(worst, r);
                assertTrue(p.name + " ansi " + i + " " + r, r >= 4.5);
            }
            double fg = TermPalette.contrast(p.foreground, p.background);
            double cursor = TermPalette.contrast(p.cursor, p.background);
            System.out.println(String.format(Locale.US, "CONTRAST palette %-5s ansi text colours worst %.2f:1, fg %.2f:1, cursor %.2f:1",
                p.name, worst, fg, cursor));
            assertTrue(fg >= 4.5);
            assertTrue(cursor >= 3.0);
        }
    }

    public void testPaletteMatchesMockTokens() {
        // the design mocks: --term-bg #0a0d11, --term-fg #d8dee6, accent #f4b544 (cursor).
        assertEquals(0xFF0A0D11, TermPalette.DARK.background);
        assertEquals(0xFFD8DEE6, TermPalette.DARK.foreground);
        assertEquals(0xFFF4B544, TermPalette.DARK.cursor);
        assertSame(TermPalette.LIGHT, TermPalette.byName("light"));
        assertSame(TermPalette.DARK, TermPalette.byName("anything"));
    }

    public void testDefaultChromeContrast() {
        List<String> fails = new ArrayList<>();
        for (TermPalette p : new TermPalette[]{TermPalette.DARK, TermPalette.LIGHT}) {
            TermTheme t = TermTheme.defaults(p);
            fails.addAll(check("defaults/" + p.name, t, chrome(t)));
        }
        assertTrue(fails.toString(), fails.isEmpty());
    }

    public void testNameTablesCoverEveryIndex() {
        assertEquals(TermTheme.COUNT, TermTheme.DARK_NAMES.length);
        assertEquals(TermTheme.COUNT, TermTheme.LIGHT_NAMES.length);
        assertEquals(TermTheme.COUNT, TermTheme.chromeDefaults(true).length);
        assertEquals(TermTheme.COUNT, TermTheme.chromeDefaults(false).length);
    }

    /** The colours the app really loads: resolve every name in res/values/*.xml (as TermTheme.load does). */
    public void testResourceChromeContrast() throws Exception {
        String root = System.getProperty("consolu.root");
        if (root == null) {
            System.out.println("CONTRAST resources: skipped (no -Dconsolu.root)");
            return;
        }
        Map<String, Integer> colors = new HashMap<>();
        File values = new File(root, "app/src/main/res/values");
        File[] files = values.listFiles();
        assertNotNull(files);
        Pattern p = Pattern.compile("<color name=\"([a-z0-9_]+)\">#([0-9A-Fa-f]{6,8})</color>");
        for (File f : files) {
            if (!f.getName().endsWith(".xml")) continue;
            Matcher m = p.matcher(new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8));
            while (m.find()) {
                String hex = m.group(2);
                long v = Long.parseLong(hex, 16);
                if (hex.length() == 6) v |= 0xFF000000L;
                colors.put(m.group(1), (int) v);
            }
        }
        List<String> fails = new ArrayList<>();
        for (TermPalette pal : new TermPalette[]{TermPalette.DARK, TermPalette.LIGHT}) {
            String[] names = pal.dark ? TermTheme.DARK_NAMES : TermTheme.LIGHT_NAMES;
            int[] defaults = TermTheme.chromeDefaults(pal.dark);
            int[] c = defaults.clone();
            int drift = 0;
            for (int i = 0; i < TermTheme.COUNT; i++) {
                Integer v = colors.get(names[i]);
                assertNotNull("missing colour resource " + names[i], v);
                c[i] = v;
                if (v != defaults[i]) {
                    drift++;
                    System.out.println(String.format(Locale.US, "CONTRAST note: %s = #%08X in res, built-in default #%08X", names[i], v, defaults[i]));
                }
            }
            System.out.println("CONTRAST resources/" + pal.name + ": " + drift + " of " + TermTheme.COUNT + " colours differ from the built-in defaults");
            TermTheme t = new TermTheme(pal, c);
            fails.addAll(check("res/" + pal.name, t, c));
        }
        assertTrue(fails.toString(), fails.isEmpty());
    }
}

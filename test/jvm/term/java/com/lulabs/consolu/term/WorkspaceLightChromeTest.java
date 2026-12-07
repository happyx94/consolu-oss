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
 * Lu Labs (Consolu 0.2, lane term-polish): WCAG contrast of every pair the LIGHT workspace chrome renders
 * (WorkspaceActivity with Settings → Terminal → Colors = Light, enumerated from its wc() mapping, chip(), chipBg(),
 * the banner, the cover / dock cards and the app bar; plus the Settings text-size preview), resolved from res/values
 * (day values: a light workspace resolves cl_* in day, forced when the app theme is dark), next to the same pair in the
 * dark workspace (cl_ws_*). Text >= 4.5:1; non-text (selected-chip outline, focus ring, spinner, status dots) >= 3:1.
 * Decorative edges (unselected chip outline, banner edge) are printed, not gated, as in dark (ws chip_line 1.3:1).
 * Needs -Dconsolu.root (tools/term_test.sh sets it). Every ratio is printed ("WSLIGHT ...") into the test report.
 */
public class WorkspaceLightChromeTest extends TestCase {

    private static final class P {
        final String what, fg, bg, darkFg, darkBg; final double min;
        P(String what, String fg, String bg, String darkFg, String darkBg, double min) {
            this.what = what; this.fg = fg; this.bg = bg; this.darkFg = darkFg; this.darkBg = darkBg; this.min = min;
        }
    }

    private static final double TEXT = 4.5, UI = 3.0, DECOR = 0;

    private static final P[] PAIRS = {
        // app bar (AppBar(dark = wsDark): day cl_text / cl_muted; nav / Files / overflow icons = wc(cl_ws_text))
        new P("app bar title", "cl_text", "term_light_ws_bg", "cl_ws_text", "cl_ws_bg", TEXT),
        new P("app bar sub-line", "cl_muted", "term_light_ws_bg", "cl_ws_muted", "cl_ws_bg", TEXT),
        new P("app bar icons (Back, Files, More)", "term_light_fg", "term_light_ws_bg", "cl_ws_text", "cl_ws_bg", UI),
        new P("route shield icon in the sub-line", "term_light_muted", "term_light_ws_bg", "cl_ws_muted", "cl_ws_bg", UI),
        // session chips
        new P("chip label", "term_light_chip_text", "term_light_chip", "cl_ws_chip_text", "cl_ws_chip", TEXT),
        new P("selected chip label", "term_light_chip_text_on", "term_light_chip_on", "cl_ws_chip_text_on", "cl_ws_chip_on", TEXT),
        new P("+ icon", "term_light_chip_text", "term_light_chip", "cl_ws_chip_text", "cl_ws_chip", UI),
        new P("selected chip outline vs row bg", "term_light_accent", "term_light_ws_bg", "cl_ws_accent", "cl_ws_bg", UI),
        new P("selected chip outline vs chip fill", "term_light_accent", "term_light_chip_on", "cl_ws_accent", "cl_ws_chip_on", UI),
        new P("chip outline (decorative)", "term_light_chip_line", "term_light_ws_bg", "cl_ws_chip_line", "cl_ws_bg", DECOR),
        new P("chip status dot OK", "cl_ok", "term_light_chip", "cl_ws_ok", "cl_ws_chip", UI),
        new P("chip status dot ERR", "cl_err", "term_light_chip", "cl_ws_err", "cl_ws_chip", UI),
        new P("chip status dot BUSY", "cl_accent_text", "term_light_chip", "cl_ws_warn", "cl_ws_chip", UI),
        new P("chip status dot OFF", "cl_faint", "term_light_chip", "cl_ws_muted", "cl_ws_chip", UI),
        new P("selected chip dot OK", "cl_ok", "term_light_chip_on", "cl_ws_ok", "cl_ws_chip_on", UI),
        // focus ring on the chrome (ringColor)
        new P("focus ring vs row bg", "term_light_accent", "term_light_ws_bg", "cl_ws_accent", "cl_ws_bg", UI),
        new P("focus ring vs card", "term_light_accent", "term_light_card", "cl_ws_accent", "cl_ws_card", UI),
        // reconnecting banner
        new P("banner text", "term_light_fg", "term_light_card", "cl_ws_text", "cl_ws_card", TEXT),
        new P("banner Retry now", "cl_accent_text", "term_light_card", "cl_ws_accent", "cl_ws_card", TEXT),
        new P("banner spinner", "term_light_accent", "term_light_card", "cl_ws_warn", "cl_ws_card", UI),
        new P("banner edge (decorative, + elevation)", "term_light_chip_line_on", "term_light_ws_bg", "cl_ws_chip_line_on", "cl_ws_bg", DECOR),
        // cover / dock cards
        new P("card title", "term_light_fg", "term_light_card", "cl_ws_text", "cl_ws_card", TEXT),
        new P("card body / mono address", "term_light_muted", "term_light_card", "cl_ws_muted", "cl_ws_card", TEXT),
        new P("card Details button", "cl_accent_text", "term_light_card", "cl_ws_accent", "cl_ws_card", TEXT),
        new P("card spinner", "term_light_accent", "term_light_card", "cl_ws_accent", "cl_ws_card", UI),
        new P("card edge vs cover (decorative)", "term_light_chip_line", "term_light_ws_bg", "cl_ws_chip_line", "cl_ws_bg", DECOR),
        // Settings → Terminal text-size preview
        new P("settings preview command", "term_light_fg", "term_light_ws_bg", "cl_ws_fg", "cl_ws_bg", TEXT),
        new P("settings preview output", "term_light_muted", "term_light_ws_bg", "cl_ws_muted", "cl_ws_bg", TEXT),
    };

    private static Map<String, Integer> colours(File dir) throws Exception {
        Map<String, Integer> out = new HashMap<>();
        File[] files = dir.listFiles();
        assertNotNull(dir.toString(), files);
        Pattern p = Pattern.compile("<color name=\"([a-z0-9_]+)\">#([0-9A-Fa-f]{6,8})</color>");
        for (File f : files) {
            if (!f.getName().endsWith(".xml")) continue;
            Matcher m = p.matcher(new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8));
            while (m.find()) {
                String hex = m.group(2);
                long v = Long.parseLong(hex, 16);
                if (hex.length() == 6) v |= 0xFF000000L;
                out.put(m.group(1), (int) v);
            }
        }
        return out;
    }

    private static int get(Map<String, Integer> c, String name) {
        Integer v = c.get(name);
        assertNotNull("missing colour resource " + name, v);
        assertEquals(name + " must be opaque (contrast is measured without blending)", 0xFF, (v >>> 24));
        return v;
    }

    public void testLightWorkspaceChromeContrast() throws Exception {
        String root = System.getProperty("consolu.root");
        if (root == null) { System.out.println("WSLIGHT skipped (no -Dconsolu.root)"); return; }
        Map<String, Integer> day = colours(new File(root, "app/src/main/res/values"));
        // the light workspace background is the light terminal's own background: one surface, as in dark
        assertEquals(String.format(Locale.US, "term_light_ws_bg #%08X != TermPalette.LIGHT.background #%08X",
                get(day, "term_light_ws_bg"), TermPalette.LIGHT.background), TermPalette.LIGHT.background, get(day, "term_light_ws_bg"));
        assertEquals(TermPalette.DARK.background, get(day, "cl_ws_bg"));
        List<String> fails = new ArrayList<>();
        double worstText = 99, worstUi = 99;
        int gated = 0;
        for (P p : PAIRS) {
            double light = TermPalette.contrast(get(day, p.fg), get(day, p.bg));
            double dark = TermPalette.contrast(get(day, p.darkFg), get(day, p.darkBg));
            String kind = p.min == TEXT ? "text" : p.min == UI ? "non-text" : "decorative";
            System.out.println(String.format(Locale.US, "WSLIGHT %-40s light %-24s on %-24s %5.2f | dark %5.2f  [%s]",
                    p.what, p.fg, p.bg, light, dark, kind));
            if (p.min == DECOR) continue;
            gated++;
            if (p.min == TEXT) worstText = Math.min(worstText, light); else worstUi = Math.min(worstUi, light);
            if (light < p.min) fails.add(String.format(Locale.US, "%s: %.2f < %.1f", p.what, light, p.min));
        }
        System.out.println(String.format(Locale.US, "WSLIGHT %d gated pairs, worst text %.2f:1, worst non-text %.2f:1, %d failing",
                gated, worstText, worstUi, fails.size()));
        assertTrue(fails.toString(), fails.isEmpty());
    }
}

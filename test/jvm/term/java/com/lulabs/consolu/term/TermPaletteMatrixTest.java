package com.lulabs.consolu.term;

import junit.framework.TestCase;

import java.util.Locale;

/**
 * Lu Labs (Consolu, lane ux-fix S17): terminal palette ratio matrix. Prints "PALETTE ..." lines into the report:
 * the 16 ANSI colours as text on the default background, ANSI 7 / 15 / default fg on every ANSI background (with the
 * background role the patched renderer paints, and with the single-colour palette the stock renderer paints), and
 * default fg on ANSI 8 / 4.
 * Rules: every text colour (ANSI 1-6, 8-14, default fg) >= 4.5:1 on the default bg; ANSI 0 is exempt (black: it is the
 * background of tmux/htop panes and the dark text on light cells; 1.52:1 on #0A0D11 by design, as in every dark
 * theme); white text (ANSI 7, 15, default fg) >= 4.5:1 on the darkened background roles 1 / 4 / 8 (dark) and ANSI 7 / 15 on
 * the light palette's darkened blue (4).
 */
public class TermPaletteMatrixTest extends TestCase {

    private static final String[] NAMES = {"0 black", "1 red", "2 green", "3 yellow", "4 blue", "5 magenta", "6 cyan", "7 white",
        "8 br.black", "9 br.red", "10 br.green", "11 br.yellow", "12 br.blue", "13 br.magenta", "14 br.cyan", "15 br.white"};

    private static double cr(int a, int b) {
        return TermPalette.contrast(a, b);
    }

    public void testFullMatrix() {
        for (TermPalette p : new TermPalette[]{TermPalette.DARK, TermPalette.LIGHT}) {
            System.out.println(String.format(Locale.US, "PALETTE %s bg #%06X fg #%06X: fg on bg %.2f", p.name, p.background & 0xFFFFFF,
                p.foreground & 0xFFFFFF, cr(p.foreground, p.background)));
            for (int i = 0; i < 16; i++) {
                double r = cr(p.ansi[i], p.background);
                String rule = i == 0 ? "exempt (black)" : (i == 7 || i == 15) ? "exempt (white)" : ">= 4.5";
                System.out.println(String.format(Locale.US, "PALETTE %s fg-on-bg ANSI %-13s #%06X %5.2f  %s", p.name, NAMES[i],
                    p.ansi[i] & 0xFFFFFF, r, rule));
                if (TermPalette.isTextColorIndex(i)) assertTrue(p.name + " ansi " + i + " " + r, r >= 4.5);
            }
            for (int b = 0; b < 16; b++) {
                int role = p.backgroundRole(b), flat = p.ansi[b];
                System.out.println(String.format(Locale.US,
                    "PALETTE %s on-bg ANSI %-13s role #%06X: 7 %5.2f  15 %5.2f  fg %5.2f  0 %5.2f | stock #%06X: 7 %5.2f  15 %5.2f  fg %5.2f",
                    p.name, NAMES[b], role & 0xFFFFFF, cr(p.ansi[7], role), cr(p.ansi[15], role), cr(p.foreground, role), cr(p.ansi[0], role),
                    flat & 0xFFFFFF, cr(p.ansi[7], flat), cr(p.ansi[15], flat), cr(p.foreground, flat)));
            }
            System.out.println(String.format(Locale.US, "PALETTE %s default fg on ANSI 8 bg %.2f (stock %.2f), on ANSI 4 bg %.2f (stock %.2f)",
                p.name, cr(p.foreground, p.backgroundRole(8)), cr(p.foreground, p.ansi[8]), cr(p.foreground, p.backgroundRole(4)),
                cr(p.foreground, p.ansi[4])));
        }
    }

    public void testDarkBackgroundRolesCarryWhiteText() {
        TermPalette p = TermPalette.DARK;
        for (int b : new int[]{1, 4, 8}) {
            int role = p.backgroundRole(b);
            assertTrue("bg role " + b + " differs from the text role", role != p.ansi[b]);
            for (int fg : new int[]{p.ansi[7], p.ansi[15], p.foreground}) {
                double r = cr(fg, role);
                assertTrue(String.format(Locale.US, "#%06X on bg role %d = %.2f", fg & 0xFFFFFF, b, r), r >= 4.5);
            }
        }
        // mc's highlights on its blue panels (bright yellow / cyan) and blue text inside a vim Visual selection.
        assertTrue(cr(p.ansi[11], p.backgroundRole(4)) >= 4.5);
        assertTrue(cr(p.ansi[14], p.backgroundRole(4)) >= 4.5);
        assertTrue(cr(p.ansi[4], p.backgroundRole(8)) >= 4.5);
        // Text roles stay the mock's colours.
        assertEquals(0xFF7CB3FF, p.ansi[4]);
        assertEquals(0xFF8A95A5, p.ansi[8]);
        assertEquals(0xFFFF6B6B, p.ansi[1]);
        // Every other index paints the same colour in both roles.
        for (int i = 0; i < 16; i++) if (i != 1 && i != 4 && i != 8) assertEquals(p.ansi[i], p.backgroundRole(i));
    }

    public void testRoleTables() {
        for (TermPalette p : new TermPalette[]{TermPalette.DARK, TermPalette.LIGHT}) {
            int[][] t = p.backgroundRoleTable();
            assertEquals(2, t.length);
            for (int i = 0; i < 16; i++) {
                assertEquals(p.ansi[i], t[0][i]);
                assertEquals(p.backgroundRole(i), t[1][i]);
            }
            t[1][4] = 0; // a copy: callers can't corrupt the palette
            assertTrue(p.backgroundRole(4) != 0);
        }
        TermPalette l = TermPalette.LIGHT;
        // 0.2 (term-polish): 0 / 7 / 15 paint their text colour; every other index has its own background role.
        for (int i : new int[]{0, 7, 15}) assertEquals(l.ansi[i], l.backgroundRole(i));
        assertEquals(0xFF1D5FC4, l.ansi[4]);
        assertTrue("light: ANSI 7 on blue bg " + cr(l.ansi[7], l.backgroundRole(4)), cr(l.ansi[7], l.backgroundRole(4)) >= 4.5);
        assertTrue("light: ANSI 15 on blue bg", cr(l.ansi[15], l.backgroundRole(4)) >= 4.5);
        assertTrue("light: blue panel visible on bg", cr(l.backgroundRole(4), l.background) >= 3.0);
        double best = 0;
        // Why a second role is needed: no single blue reaches 4.5:1 both as text on #0A0D11 and under white text.
        for (int v = 0; v <= 0xFFFFFF; v += 0x010101 * 1) {
            int c = 0xFF000000 | (v & 0xFFFFFF);
            best = Math.max(best, Math.min(cr(c, TermPalette.DARK.background), cr(0xFFFFFFFF, c)));
            if (v >= 0xFFFFFF) break;
        }
        System.out.println(String.format(Locale.US, "PALETTE best single colour for both roles (grey ramp): %.2f", best));
        assertTrue(best < 4.5);
    }

    /**
     * 0.2 (term-polish): the light palette's background roles mirror the dark palette's legibility. For every ANSI
     * background b and both text classes (light text = ANSI 7 and 15; dark text = ANSI 0), whenever the class reaches
     * 4.5:1 on DARK's role b it reaches 4.5:1 on LIGHT's role b too. On LIGHT, the default fg (= ANSI 0) counts as dark
     * text. Prints "PALETTE mirror ..." lines.
     */
    public void testLightRolesMirrorDarkLegibility() {
        TermPalette d = TermPalette.DARK, l = TermPalette.LIGHT;
        int checked = 0;
        double worstLight = 99, worstDark = 99;
        for (int b = 0; b < 16; b++) {
            boolean darkLightText = cr(d.ansi[7], d.backgroundRole(b)) >= 4.5 && cr(d.ansi[15], d.backgroundRole(b)) >= 4.5;
            boolean darkDarkText = cr(d.ansi[0], d.backgroundRole(b)) >= 4.5;
            int role = l.backgroundRole(b);
            double l7 = cr(l.ansi[7], role), l15 = cr(l.ansi[15], role), l0 = cr(l.ansi[0], role), lfg = cr(l.foreground, role);
            System.out.println(String.format(Locale.US,
                "PALETTE mirror bg %-13s dark: light text %s, black %s | light role #%06X: 7 %5.2f 15 %5.2f 0 %5.2f fg %5.2f | panel vs bg %5.2f",
                NAMES[b], darkLightText ? "ok" : "--", darkDarkText ? "ok" : "--", role & 0xFFFFFF, l7, l15, l0, lfg, cr(role, l.background)));
            if (darkLightText) {
                assertTrue(String.format(Locale.US, "light role %d: ANSI 7 %.2f", b, l7), l7 >= 4.5);
                assertTrue(String.format(Locale.US, "light role %d: ANSI 15 %.2f", b, l15), l15 >= 4.5);
                worstLight = Math.min(worstLight, Math.min(l7, l15));
                checked += 2;
            }
            if (darkDarkText) {
                assertTrue(String.format(Locale.US, "light role %d: ANSI 0 %.2f", b, l0), l0 >= 4.5);
                assertTrue(String.format(Locale.US, "light role %d: fg %.2f", b, lfg), lfg >= 4.5);
                worstDark = Math.min(worstDark, Math.min(l0, lfg));
                checked += 2;
            }
            assertTrue("every background carries one text class on DARK: " + b, darkLightText || darkDarkText);
        }
        System.out.println(String.format(Locale.US, "PALETTE mirror light: %d pairs, worst light-text %.2f, worst dark-text %.2f",
            checked, worstLight, worstDark));
        // Dark panels stay visible as panels on the light background (non-text 3:1).
        for (int b : new int[]{0, 1, 4, 8}) assertTrue("panel " + b, cr(l.backgroundRole(b), l.background) >= 3.0);
        // The text roles are unchanged by the background roles.
        assertEquals(0xFFC0262D, l.ansi[1]);
        assertEquals(0xFF13784A, l.ansi[2]);
        assertEquals(0xFF5B6676, l.ansi[8]);
    }
}

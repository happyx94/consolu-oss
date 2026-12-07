package com.lulabs.consolu.term;

import static org.junit.Assert.assertTrue;

import com.lulabs.consolu.term10.FloodBench;

import java.util.Locale;

import org.junit.Test;

/**
 * Lu Labs (Consolu 1.1, term11): the search highlight's text / background pairs on every terminal palette (DARK,
 * LIGHT) are WCAG AA (>= 4.5:1), and the highlight vs. the terminal background is listed (non-text, informational).
 */
public class TermSearchColorsTest {

    @Test
    public void highlightPairsAreAaOnEveryPalette() {
        StringBuilder t = new StringBuilder("## Search highlight contrast (TermSearchColorsTest)\n\n");
        t.append("| palette | pair | ratio |\n|---|---|---|\n");
        for (TermPalette p : new TermPalette[]{TermPalette.DARK, TermPalette.LIGHT}) {
            int[] c = p.dark ? TermSearch.darkColors() : TermSearch.lightColors();
            double match = TermPalette.contrast(c[1], c[0]);
            double cur = TermPalette.contrast(c[3], c[2]);
            double matchBg = TermPalette.contrast(c[0], p.background);
            double curBg = TermPalette.contrast(c[2], p.background);
            double curVsMatch = TermPalette.contrast(c[2], c[0]);
            t.append(String.format(Locale.ROOT, "| %s | match text #%06X on #%06X | %.2f |%n", p.name, c[1] & 0xFFFFFF, c[0] & 0xFFFFFF, match));
            t.append(String.format(Locale.ROOT, "| %s | current text #%06X on #%06X | %.2f |%n", p.name, c[3] & 0xFFFFFF, c[2] & 0xFFFFFF, cur));
            t.append(String.format(Locale.ROOT, "| %s | match bg vs terminal bg (non-text) | %.2f |%n", p.name, matchBg));
            t.append(String.format(Locale.ROOT, "| %s | current bg vs terminal bg (non-text) | %.2f |%n", p.name, curBg));
            t.append(String.format(Locale.ROOT, "| %s | current vs match bg (non-text) | %.2f |%n", p.name, curVsMatch));
            assertTrue(p.name + " match text " + match, match >= 4.5);
            assertTrue(p.name + " current text " + cur, cur >= 4.5);
            if (p.dark) {
                assertTrue("dark: highlights stand out from the background " + matchBg + " / " + curBg, matchBg >= 3 && curBg >= 3);
            } else {
                assertTrue("light: the current match stands out from the background " + curBg, curBg >= 3);
            }
        }
        System.out.print(t);
        FloodBench.appendOut(t.toString());
    }
}

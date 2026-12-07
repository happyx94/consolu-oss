package com.lulabs.consolu.term;

import static org.junit.Assert.assertTrue;

import com.lulabs.consolu.term10.FloodBench;

import java.util.Locale;

import org.junit.Test;

/**
 * Lu Labs (Consolu 1.1, term11): every text / icon pair the search bar renders (TermSearchBar.applyTheme) on the dark
 * and light terminal chrome: field text + hint, the count, the Aa toggle off / on, the arrow + close icons. Text >= 4.5:1,
 * icons >= 3:1. Full mode (TermTheme references android.content.Context).
 */
public class TermSearchBarColorsTest {

    /** {@code top} (ARGB, any alpha) painted over the opaque {@code under}: the opaque colour seen. */
    static int over(int top, int under) {
        int a = (top >>> 24) & 0xff;
        int r = (((top >> 16) & 0xff) * a + ((under >> 16) & 0xff) * (255 - a)) / 255;
        int g = (((top >> 8) & 0xff) * a + ((under >> 8) & 0xff) * (255 - a)) / 255;
        int b = ((top & 0xff) * a + (under & 0xff) * (255 - a)) / 255;
        return 0xff000000 | (r << 16) | (g << 8) | b;
    }

    @Test
    public void searchBarPairs() {
        StringBuilder t = new StringBuilder("## Search bar contrast (TermSearchBarColorsTest)\n\n| theme | pair | ratio |\n|---|---|---|\n");
        for (boolean dark : new boolean[]{true, false}) {
            int[] c = TermTheme.chromeDefaults(dark);
            String th = dark ? "dark" : "light";
            int card = c[TermTheme.CARD];
            Object[][] pairs = {
                {"field text (fg on card)", c[TermTheme.SUGG_TEXT], card, 4.5},
                // 1.2.2 fix55 (rev-vc48 R48-10): E47-2 shows the old query selected on reopen: field text on the
                // selection highlight, composited over the card (the highlight may be translucent)
                {"selected query (fg on selection over card)", c[TermTheme.SUGG_TEXT], over(c[TermTheme.SELECTION], card), 4.5},
                {"hint (muted on card)", c[TermTheme.MUTED], card, 4.5},
                {"count (muted on card)", c[TermTheme.MUTED], card, 4.5},
                {"Aa off (fg on card)", c[TermTheme.SUGG_TEXT], card, 4.5},
                {"Aa on (on-accent on accent)", c[TermTheme.ON_ACCENT], c[TermTheme.ACCENT], 4.5},
                {"icons ↑ ↓ ✕ (fg on card)", c[TermTheme.SUGG_TEXT], card, 3.0},
                {"bar edge (line-on vs terminal bg)", c[TermTheme.CHIP_LINE_ON],
                    dark ? TermPalette.DARK.background : TermPalette.LIGHT.background, 1.0},
            };
            for (Object[] p : pairs) {
                double r = TermPalette.contrast((Integer) p[1], (Integer) p[2]);
                t.append(String.format(Locale.ROOT, "| %s | %s | %.2f |%n", th, p[0], r));
                assertTrue(th + " " + p[0] + " " + r, r >= (Double) p[3]);
            }
        }
        System.out.print(t);
        FloodBench.appendOut(t.toString());
    }
}

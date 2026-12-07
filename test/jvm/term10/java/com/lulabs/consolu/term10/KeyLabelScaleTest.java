package com.lulabs.consolu.term10;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import com.lulabs.consolu.term.KeyBarModel;
import com.lulabs.consolu.term.TermTextScale;

import java.awt.Font;
import java.awt.font.FontRenderContext;
import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

import org.junit.Test;

/**
 * Lu Labs (Consolu 1.0, lane term10, P-1 "font scale 200%"): the key bar's labels at Text size Largest (2.0x) on 360 and
 * 393 dp. Widths are measured with real fonts on the JVM (java.awt, 1 px = 1 dp): JetBrains Mono (the app's own
 * res/font file) for the mono keys, Noto Sans SemiBold as a stand-in for Android's sans 600 (Noto is wider than Roboto,
 * so this errs on the safe side; a 0.62 em model if the font is missing). Cells come from KeyBarModel.plan, the same
 * layout the bar draws. Also the cap / fit / join rules of TermTextScale.
 */
public class KeyLabelScaleTest {

    static final float EDGE_DP = 2f; // TermKeyBar mEdge; label room = cell width - 4 * edge
    static final float FACE_DP = KeyBarModel.KEY_H_DP - EDGE_DP;

    static final FontRenderContext FRC = new FontRenderContext(null, true, true);
    static Font sans, mono;
    static String sansName;

    static void fonts() throws Exception {
        if (mono != null) return;
        String root = System.getProperty("consolu.root", ".");
        mono = Font.createFont(Font.TRUETYPE_FONT, new File(root, "app/src/main/res/font/jetbrains_mono_regular.ttf"));
        File noto = new File("/usr/share/fonts/truetype/noto/NotoSans-SemiBold.ttf");
        if (noto.isFile()) {
            sans = Font.createFont(Font.TRUETYPE_FONT, noto);
            sansName = "Noto Sans SemiBold";
        } else {
            sans = null;
            sansName = "0.62 em model";
        }
    }

    static float width(String s, boolean isMono, float sizeDp) {
        if (!isMono && sans == null) return s.length() * 0.62f * sizeDp;
        Font f = (isMono ? mono : sans).deriveFont(sizeDp);
        return (float) f.getStringBounds(s, FRC).getWidth();
    }

    static float lineHeight(boolean isMono, float sizeDp) {
        if (!isMono && sans == null) return 1.2f * sizeDp;
        Font f = (isMono ? mono : sans).deriveFont(sizeDp);
        java.awt.font.LineMetrics lm = f.getLineMetrics("Hg", FRC);
        return lm.getAscent() + lm.getDescent();
    }

    /** TermKeyBar.keyFor: the drawn label of a key id (named keys are lower-case words; others are their own text). */
    static String label(String id) {
        return id;
    }

    static String md(String s) {
        return s.replace("|", "\\|");
    }

    static boolean isMono(String id) {
        return !Arrays.asList("esc", "tab", "ctrl", "alt", "home", "end", "pgup", "pgdn", "del", "ins").contains(id);
    }

    static final List<String> NAMED = Arrays.asList("esc", "tab", "ctrl", "alt", "home", "end", "pgup", "pgdn", "del", "ins");

    @Test
    public void capAndFitRules() {
        assertEquals(1f, TermTextScale.capped(1f, 1.3f), 0f);
        assertEquals(0.85f, TermTextScale.capped(0.85f, 1.3f), 0f); // a smaller system scale is kept
        assertEquals(1.3f, TermTextScale.capped(2f, 1.3f), 0f);
        assertEquals(1f, TermTextScale.capped(Float.NaN, 1.3f), 0f);
        assertEquals(16.9f, TermTextScale.cappedDp(13f, 2f, TermTextScale.KEY_LABEL_MAX), 1e-4f);
        assertEquals(20f, TermTextScale.fit(20f, 30f, 40f, 14f), 0f); // fits: unchanged
        assertEquals(14.55f, TermTextScale.fit(20f, 40f, 30f, 14f), 1e-4f); // shrinks linearly to 97 % of the room
        assertEquals(14f, TermTextScale.fit(20f, 80f, 30f, 14f), 0f); // never below the floor
        assertTrue(TermTextScale.stackBanner(1.3f) && TermTextScale.stackBanner(2f) && !TermTextScale.stackBanner(1f));
        assertEquals("ls, From history, ~/src", TermTextScale.join(", ", "ls", "From history", "~/src"));
        assertEquals("ls，來自記錄", TermTextScale.join("，", "ls", "來自記錄", null));
        assertEquals("a", TermTextScale.join("，", null, "", "a"));
    }

    @Test
    public void keyLabelsFitAtLargestOn360And393() throws Exception {
        fonts();
        StringBuilder table = new StringBuilder();
        table.append(String.format(Locale.ROOT, "%n| width | compact | font scale | key | cell dp | room dp | label dp | fitted dp | vc38 drew |%n"));
        table.append("|---|---|---|---|---|---|---|---|---|\n");
        int checked = 0, vc38Cut = 0, shrunk = 0;
        float minFraction = 1f;
        for (float w : new float[]{360f, 393f}) {
            for (boolean compact : new boolean[]{false, true}) {
                // the automatic portrait layout + a crowded custom bar with every named key
                List<String> specs = new ArrayList<>();
                specs.add(KeyBarModel.autoSpec(w, false, compact));
                specs.add("esc tab ctrl alt home end pgup pgdn del ins arrows");
                for (String spec : specs) {
                    KeyBarModel.Plan plan = KeyBarModel.plan(KeyBarModel.tokens(spec), w, compact);
                    for (float fs : new float[]{1f, 1.3f, 2f}) {
                        for (KeyBarModel.Cell cell : plan.cells) {
                            if (cell.kind != KeyBarModel.K_KEY) continue;
                            String id = cell.id;
                            boolean m = isMono(id);
                            if (!m && !NAMED.contains(id)) continue; // icon keys (kbd, snip) draw no text
                            String lab = label(id);
                            float room = cell.w - 4 * EDGE_DP;
                            float size = TermTextScale.cappedDp(m ? 15f : 13f, fs, TermTextScale.KEY_LABEL_MAX);
                            float measured = width(lab, m, size);
                            float fitted = TermTextScale.fit(size, measured, room, size * TermTextScale.FIT_MIN_FRACTION);
                            float after = width(lab, m, fitted);
                            assertTrue(String.format(Locale.ROOT, "%s at %.0f dp / %.1fx: %.1f dp label in %.1f dp", lab, w, fs, after, room),
                                after <= room + 0.01f);
                            assertTrue("line fits the 40 dp face", lineHeight(m, fitted) <= FACE_DP - 8f);
                            // vc38: size = sp x font scale, uncapped, then cut to 2 letters when too wide
                            float vSize = (m ? 15f : 13f) * fs;
                            boolean cut = width(lab, m, vSize) > room && lab.length() > 2;
                            if (cut) vc38Cut++;
                            if (fitted < size) shrunk++;
                            minFraction = Math.min(minFraction, fitted / size);
                            checked++;
                            if (fs == 2f && spec.equals(specs.get(0))) {
                                table.append(String.format(Locale.ROOT, "| %.0f | %s | %.1f | %s | %.1f | %.1f | %.1f | %.1f | %s |%n",
                                    w, compact, fs, md(lab), cell.w, room, size, fitted, cut ? "\"" + md(lab.substring(0, 2)) + "\"" : md(lab)));
                            }
                        }
                    }
                }
            }
        }
        table.append(String.format(Locale.ROOT, "%nkey labels checked %d (360/393 dp x normal/compact x auto/crowded x 1.0/1.3/2.0): "
            + "all fit, %d shrunk (min %.0f %% of capped size); vc38 would have cut %d to 2 letters; sans = %s%n",
            checked, shrunk, minFraction * 100, vc38Cut, sansName));
        System.out.print(table);
        FloodBench.appendOut("## P-1 key labels (KeyLabelScaleTest)\n" + table);
        assertTrue(checked > 100);
        assertTrue("vc38 cut labels at 2.0x (the bug this fixes)", vc38Cut > 0);
    }

    @Test
    public void hintAndChipLinesFitTheirPills() throws Exception {
        fonts();
        // long-press hint (11 sp, capped 1.15x) sits in the top 45 % of the 40 dp face
        assertTrue(lineHeight(true, TermTextScale.cappedDp(11f, 2f, TermTextScale.KEY_HINT_MAX)) <= FACE_DP * 0.45f);
        // suggestion chip text (12.5 sp mono, capped 1.3x) inside its 32 dp pill; session chip (13.5 sp) in 34 dp
        assertTrue(lineHeight(true, TermTextScale.cappedDp(12.5f, 2f, TermTextScale.CHIP_MAX)) <= 32f - 8f);
        assertTrue(lineHeight(false, TermTextScale.cappedDp(13.5f, 2f, TermTextScale.CHIP_MAX)) <= 34f - 8f);
        // banner button (13.5 sp, capped) in its 36 dp pill
        assertTrue(lineHeight(false, TermTextScale.cappedDp(13.5f, 2f, TermTextScale.CHIP_MAX)) <= 36f - 8f);
    }
}

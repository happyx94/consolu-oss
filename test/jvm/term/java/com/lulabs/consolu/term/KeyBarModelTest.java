package com.lulabs.consolu.term;

import junit.framework.TestCase;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Lu Labs (Consolu, lane ux-fix M2): key bar layout engine. Every portrait-phone key must be >= 44 dp wide (visual)
 * and >= 48 dp (touch) at 360 and 393 dp; the compact D-pad >= 56 dp; landscape/tablet one-row layouts only when every
 * key keeps a >= 48 dp touch width. Prints "KEYBAR ..." lines (per-key dp, bar height, terminal rows) into the report.
 */
public class KeyBarModelTest extends TestCase {

    private static KeyBarModel.Plan auto(float w, boolean landscape, boolean compact) {
        return KeyBarModel.plan(KeyBarModel.tokens(KeyBarModel.autoSpec(w, landscape, compact)), w, compact);
    }

    private static void print(String label, KeyBarModel.Plan p) {
        StringBuilder sb = new StringBuilder();
        for (KeyBarModel.Cell c : p.cells) {
            sb.append(String.format(Locale.US, " %s=%.1f/%.1f", c.kind == KeyBarModel.K_KEY ? c.id : KeyBarModel.KIND_NAMES[c.kind], c.w, p.touchWidth(c)));
        }
        System.out.println(String.format(Locale.US, "KEYBAR %-22s w=%.0f rows=%d h=%.0fdp minVisual=%.1f minTouch=%.1f [%s] (visual/touch dp:%s)",
            label, p.widthDp, p.rows, p.heightDp(), p.minVisualDp(), p.minTouchDp(), ascii(p.describe()), ascii(sb.toString())));
    }

    /** The report is written in the JVM's default charset (often ASCII on the boxes): spell the arrows out. */
    private static String ascii(String s) {
        return s.replace("\u2190", "left").replace("\u2191", "up").replace("\u2193", "down").replace("\u2192", "right");
    }

    private static void assertMinimums(String label, KeyBarModel.Plan p, float touchMin) {
        assertTrue(label + " fits", p.fits);
        assertTrue(label + " visual " + p.minVisualDp(), p.minVisualDp() >= KeyBarModel.MIN_VISUAL_DP - 0.01f);
        assertTrue(label + " touch " + p.minTouchDp(), p.minTouchDp() >= touchMin - 0.01f);
        for (KeyBarModel.Cell c : p.cells) {
            if (c.kind == KeyBarModel.K_DPAD) assertTrue(label + " dpad " + c.w, c.w >= KeyBarModel.DPAD_MIN_DP - 0.01f);
            assertTrue(label + " inside bar", c.x >= KeyBarModel.PAD_SIDE_DP - 0.01f && c.x + c.w <= p.widthDp - KeyBarModel.PAD_SIDE_DP + 0.01f);
        }
    }

    public void testPhonePortraitTwoRowsAt360And393() {
        for (float w : new float[]{360f, 393f, 411f}) {
            KeyBarModel.Plan p = auto(w, false, false);
            print("phone two-row", p);
            assertEquals(2, p.rows);
            assertEquals("esc / - | ↑ ~ / tab ctrl alt ← ↓ →", p.describe());
            assertMinimums("phone " + w, p, KeyBarModel.MIN_TOUCH_DP);
            assertEquals(98f, p.heightDp(), 0.01f);
            // Inverted T: up sits right above down.
            KeyBarModel.Cell up = null, down = null;
            for (KeyBarModel.Cell c : p.cells) {
                if (c.kind == KeyBarModel.K_UP) up = c;
                if (c.kind == KeyBarModel.K_DOWN) down = c;
            }
            assertNotNull(up);
            assertNotNull(down);
            assertEquals(0, up.row);
            assertEquals(1, down.row);
            assertEquals(down.x, up.x, 0.01f);
        }
    }

    public void testCompactOneRowDpadAt360And393() {
        for (float w : new float[]{360f, 393f}) {
            KeyBarModel.Plan p = auto(w, false, true);
            print("compact", p);
            assertEquals(1, p.rows);
            assertMinimums("compact " + w, p, KeyBarModel.MIN_TOUCH_DP);
            int dpads = 0;
            for (KeyBarModel.Cell c : p.cells) if (c.kind == KeyBarModel.K_DPAD) dpads++;
            assertEquals(1, dpads);
            assertEquals(52f, p.heightDp(), 0.01f);
        }
    }

    public void testTabletAndLandscape600() {
        KeyBarModel.Plan portrait = auto(600f, false, false);
        print("600 portrait", portrait);
        assertTrue(portrait.rows <= 2);
        assertMinimums("600 portrait", portrait, KeyBarModel.MIN_TOUCH_DP);
        KeyBarModel.Plan compact = auto(600f, false, true);
        print("600 compact", compact);
        assertEquals(1, compact.rows);
        assertMinimums("600 compact", compact, KeyBarModel.MIN_TOUCH_DP);
        for (float w : new float[]{600f, 640f, 731f, 800f, 870f}) {
            KeyBarModel.Plan land = auto(w, true, false);
            print("landscape", land);
            assertEquals("landscape " + w + " one row", 1, land.rows);
            assertMinimums("landscape " + w, land, KeyBarModel.MIN_TOUCH_DP);
        }
    }

    public void testCustomLayoutsWrapInsteadOfShrinking() {
        List<String> universe = KeyBarModel.tokens(KeyBarModel.LAYOUT_WIDE + " del ins");
        for (float w : new float[]{360f, 393f}) {
            KeyBarModel.Plan p = KeyBarModel.plan(universe, w, false);
            print("editor universe", p);
            assertTrue(p.rows >= 2 && p.rows <= KeyBarModel.MAX_ROWS);
            assertMinimums("universe " + w, p, KeyBarModel.MIN_TOUCH_DP);
            KeyBarModel.Plan pc = KeyBarModel.plan(universe, w, true);
            print("editor universe compact", pc);
            assertMinimums("universe compact " + w, pc, KeyBarModel.MIN_TOUCH_DP);
        }
        // The old one-row default (9 units) can't fit one row at 393 dp any more: it wraps.
        KeyBarModel.Plan old = KeyBarModel.plan(KeyBarModel.OLD_DEFAULT_V1, 393f, false);
        print("old v1 list", old);
        assertEquals(2, old.rows);
        assertMinimums("old v1", old, KeyBarModel.MIN_TOUCH_DP);
        // A short custom list stays on one row.
        KeyBarModel.Plan few = KeyBarModel.plan(Arrays.asList("esc", "tab", "ctrl", "alt"), 393f, false);
        assertEquals(1, few.rows);
        assertEquals(1, KeyBarModel.plan(Collections.singletonList("esc"), 360f, false).rows);
    }

    /** Every key id of {@code ids} (arrows aside) appears exactly once as a key cell; the arrows as 1 D-pad or 4 keys. */
    private static void assertEveryKey(String label, List<String> ids, KeyBarModel.Plan p, boolean compact) {
        java.util.Map<String, Integer> seen = new java.util.HashMap<>();
        int dpads = 0, arrowKeys = 0;
        for (KeyBarModel.Cell c : p.cells) {
            if (c.kind == KeyBarModel.K_KEY) seen.merge(c.id, 1, Integer::sum);
            else if (c.kind == KeyBarModel.K_DPAD) dpads++;
            else arrowKeys++;
        }
        for (String id : ids) {
            if (KeyBarModel.ARROWS.equals(id)) continue;
            assertEquals(label + " key " + id + " in " + ascii(p.describe()), Integer.valueOf(1), seen.get(id));
        }
        assertEquals(label + " key cells", ids.size() - (ids.contains(KeyBarModel.ARROWS) ? 1 : 0), seen.size());
        if (ids.contains(KeyBarModel.ARROWS)) {
            assertEquals(label + " dpads", compact ? 1 : 0, dpads);
            assertEquals(label + " arrow keys", compact ? 0 : 4, arrowKeys);
        }
    }

    /**
     * NIT-D12 (security delta review, lane sec-fix): in compact mode a custom order with the arrows mid-list put the
     * 2-wide D-pad past a row end; the skipped cell made the last key (f2) vanish while the plan said fits=true
     * (reproduced at 360, 393 and 412 dp: rows=2 fits=true keyCells=11/12). A plan must hold every key, and fits=true
     * must mean every minimum holds.
     */
    public void testDpadMidListNeverDropsAKey() {
        List<String> base = Arrays.asList("esc", "tab", "ctrl", "alt", "home", "end", "pgup", "pgdn", "del", "ins", "f1", "f2");
        for (float w : new float[]{360f, 393f, 412f}) {
            for (int at : new int[]{6, 7, 12}) {
                List<String> ids = new java.util.ArrayList<>(base);
                ids.add(at, KeyBarModel.ARROWS);
                for (boolean compact : new boolean[]{true, false}) {
                    String label = "D12 w=" + w + " arrowsAt=" + at + (compact ? " compact" : "");
                    KeyBarModel.Plan p = KeyBarModel.plan(ids, w, compact);
                    print(label, p);
                    assertEveryKey(label, ids, p, compact);
                    assertMinimums(label, p, KeyBarModel.MIN_TOUCH_DP);
                    assertTrue(label + " rows " + p.rows, p.rows >= 2 && p.rows <= KeyBarModel.MAX_ROWS);
                }
            }
        }
        // The reviewer's exact case: arrows at index 6, compact. 393/412 keep two rows (one more column); 360 can't keep
        // 44 dp keys in 8 columns, so it takes a third row instead of losing f2.
        List<String> d12 = new java.util.ArrayList<>(base);
        d12.add(6, KeyBarModel.ARROWS);
        assertEquals(3, KeyBarModel.plan(d12, 360f, true).rows);
        assertEquals(2, KeyBarModel.plan(d12, 393f, true).rows);
        assertEquals(2, KeyBarModel.plan(d12, 412f, true).rows);
        // Sweep: every arrows position, 320..480 dp, both modes — no plan ever loses a key, and fits=true always means
        // the minimums hold (row counts are tried in order, so the first fitting plan is the one used).
        int plans = 0;
        for (int at = 0; at <= base.size(); at++) {
            List<String> ids = new java.util.ArrayList<>(base);
            ids.add(at, KeyBarModel.ARROWS);
            for (int w = 320; w <= 480; w++) {
                for (boolean compact : new boolean[]{true, false}) {
                    String label = "sweep w=" + w + " arrowsAt=" + at + (compact ? " compact" : "");
                    for (int rows = 1; rows <= KeyBarModel.MAX_ROWS; rows++) {
                        KeyBarModel.Plan p = KeyBarModel.plan(ids, w, compact, rows);
                        assertEveryKey(label + " rows=" + rows, ids, p, compact);
                        if (p.fits) assertTrue(label + " rows=" + rows + " visual " + p.minVisualDp(), p.minVisualDp() >= KeyBarModel.MIN_VISUAL_DP - 0.01f);
                        plans++;
                    }
                    assertMinimums(label, KeyBarModel.plan(ids, w, compact), KeyBarModel.MIN_TOUCH_DP);
                }
            }
        }
        System.out.println("KEYBAR D12 sweep: " + plans + " plans, every key present in each");
    }

    public void testDpadDirection() {
        assertEquals(KeyBarModel.DIR_RIGHT, KeyBarModel.dpadDirection(10, 0));
        assertEquals(KeyBarModel.DIR_LEFT, KeyBarModel.dpadDirection(-10, 3));
        assertEquals(KeyBarModel.DIR_UP, KeyBarModel.dpadDirection(2, -10));
        assertEquals(KeyBarModel.DIR_DOWN, KeyBarModel.dpadDirection(-2, 10));
        assertEquals("ties go vertical", KeyBarModel.DIR_DOWN, KeyBarModel.dpadDirection(5, 5));
        assertEquals("ties go vertical", KeyBarModel.DIR_UP, KeyBarModel.dpadDirection(-5, -5));
        assertEquals("dead centre = up", KeyBarModel.DIR_UP, KeyBarModel.dpadDirection(0, 0));
    }

    public void testMigration() {
        assertNull(KeyBarModel.migrate(null));
        assertNull(KeyBarModel.migrate(Collections.<String>emptyList()));
        assertNull("0.1 seeded default = Automatic", KeyBarModel.migrate(KeyBarModel.OLD_DEFAULT_V1));
        assertNull(KeyBarModel.migrate(Arrays.asList(" ", "", "compact")));
        assertEquals(Arrays.asList("esc", "|", "f12", "arrows"),
            KeyBarModel.migrate(Arrays.asList(" esc", "esc", "", "compact", "|", "f13", "f12", "arrows")));
        List<String> mine = Arrays.asList("arrows", "ctrl", "-", "kbd");
        assertEquals("custom order kept", mine, KeyBarModel.migrate(mine));
        assertNull(KeyBarModel.migrateSpec("  "));
        assertEquals(Arrays.asList("esc", "tab"), KeyBarModel.migrateSpec("esc  tab esc"));
        assertTrue(KeyBarModel.isKnown("f1") && KeyBarModel.isKnown("~") && KeyBarModel.isKnown("<>"));
        assertFalse(KeyBarModel.isKnown("f0") || KeyBarModel.isKnown("abc") || KeyBarModel.isKnown("\t"));
    }

    public void testHeightsAndTerminalRows() {
        assertEquals(52f, KeyBarModel.heightForRows(1), 0.01f);
        assertEquals(98f, KeyBarModel.heightForRows(2), 0.01f);
        // 393 x 870 dp phone, IME 300 dp; assumptions: status bar 32, workspace app bar 56, session tabs 42 (34 + 8),
        // suggestion row 48 (was 46), JetBrains Mono 13 sp: font spacing 1.32 x 13 = 17.16 dp x line height 1.14.
        float line = 13f * 1.32f * 1.14f;
        int oldRows = KeyBarModel.terminalRows(870, 300, 32, 56 + 42, 46, 1, line);
        int twoRows = KeyBarModel.terminalRows(870, 300, 32, 56 + 42, 48, 2, line);
        int compact = KeyBarModel.terminalRows(870, 300, 32, 56 + 42, 48, 1, line);
        System.out.println(String.format(Locale.US, "KEYBAR terminal rows at 393x870, IME 300 (line %.2f dp): old one-row bar %d, two-row %d, compact %d",
            line, oldRows, twoRows, compact));
        assertEquals(oldRows - 2, twoRows);
        assertTrue(twoRows >= 14);
    }

    /** RC3-03: every alternate is a character the bar doesn't already have as its own key, in any layout. */
    public void testAlternatesAreNotOnTheBar() {
        assertEquals("&", KeyBarModel.alternateFor("|"));
        assertEquals("\\", KeyBarModel.alternateFor("/"));
        assertEquals("`", KeyBarModel.alternateFor("~"));
        assertEquals("_", KeyBarModel.alternateFor("-"));
        assertNull(KeyBarModel.alternateFor("esc"));
        assertNull(KeyBarModel.alternateFor(null));
        for (String layout : new String[]{KeyBarModel.LAYOUT_PHONE, KeyBarModel.LAYOUT_COMPACT, KeyBarModel.LAYOUT_WIDE,
            KeyBarModel.LAYOUT_LAND, KeyBarModel.LAYOUT_LAND_SMALL}) {
            List<String> keys = Arrays.asList(layout.split(" "));
            for (String k : keys) {
                String alt = KeyBarModel.alternateFor(k);
                if (alt != null) assertFalse(layout + ": alternate of " + k + " = " + alt + " is already a key", keys.contains(alt));
            }
        }
        System.out.println("RC3-03 key alternates: | -> &, / -> \\, ~ -> `, - -> _ (none duplicates a bar key)");
    }
}

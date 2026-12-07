package com.termux.terminal;

import com.lulabs.consolu.term.TermPalette;
import com.termux.view.RunColors;
import com.termux.view.TerminalRenderer;

import junit.framework.TestCase;

import java.io.File;
import java.nio.file.Files;
import java.util.Locale;

/**
 * Lu Labs (Consolu) RC3-04: syntax words inside vim's Visual selection were #8A95A5 on #A8A8A8 (1.27:1 on the Xiaomi 14).
 * Replays a real vim 9.2 capture (test bed, 49 x 31, TERM=xterm-256color, background=dark, keys {@code ggjjv5j$};
 * test/jvm/term/fixtures/vim92-visual-dark-49x31.bin) through the emulator with the app's DARK palette, resolves every
 * cell's colours with the renderer's {@link RunColors} and with the pre-RC3-04 renderer logic, and prints
 * "RC3-04 ..." lines. Also: the 16 x 16 ANSI matrix (plain / bold / reversed) in both palettes is never worse than before
 * and every text pair reaches 4.5:1, box-drawing runs keep their colour, and a resolve() microbenchmark.
 */
public class RunColorsTest extends TestCase {

    private int[] savedDefaults;
    private int[][] savedRoles;

    @Override
    protected void setUp() {
        savedDefaults = TerminalColors.COLOR_SCHEME.mDefaultColors.clone();
        savedRoles = TerminalRenderer.sBackgroundRole;
    }

    @Override
    protected void tearDown() {
        System.arraycopy(savedDefaults, 0, TerminalColors.COLOR_SCHEME.mDefaultColors, 0, savedDefaults.length);
        TerminalRenderer.sBackgroundRole = savedRoles;
    }

    /** TermTheme.applyTo without the Android-facing class. */
    private static void apply(TermPalette p) {
        int[] d = TerminalColors.COLOR_SCHEME.mDefaultColors;
        System.arraycopy(p.ansi, 0, d, 0, 16);
        d[TextStyle.COLOR_INDEX_FOREGROUND] = p.foreground;
        d[TextStyle.COLOR_INDEX_BACKGROUND] = p.background;
        d[TextStyle.COLOR_INDEX_CURSOR] = p.cursor;
        TerminalRenderer.sBackgroundRole = p.backgroundRoleTable();
    }

    private static final class NullOutput extends TerminalOutput {
        @Override public void write(byte[] data, int offset, int count) { }
        @Override public void titleChanged(String oldTitle, String newTitle) { }
        @Override public void onCopyTextToClipboard(String text) { }
        @Override public void onPasteTextFromClipboard() { }
        @Override public void onBell() { }
        @Override public void onColorsChanged() { }
    }

    /** The renderer's colour logic before RC3-04 (bold always brightens ANSI 0-7, no guard). {fg, bg}. */
    static int[] legacy(int[] palette, int[][] roles, long style, boolean reverseVideo) {
        int foreColor = TextStyle.decodeForeColor(style);
        int effect = TextStyle.decodeEffect(style);
        int backColor = TextStyle.decodeBackColor(style);
        boolean bold = (effect & (TextStyle.CHARACTER_ATTRIBUTE_BOLD | TextStyle.CHARACTER_ATTRIBUTE_BLINK)) != 0;
        boolean dim = (effect & TextStyle.CHARACTER_ATTRIBUTE_DIM) != 0;
        boolean rev = reverseVideo ^ (effect & TextStyle.CHARACTER_ATTRIBUTE_INVERSE) != 0;
        if ((foreColor & 0xff000000) != 0xff000000) {
            if (bold && foreColor >= 0 && foreColor < 8) foreColor += 8;
            foreColor = rev ? RunColors.backgroundColor(palette, roles, foreColor) : palette[foreColor];
        }
        if ((backColor & 0xff000000) != 0xff000000) {
            backColor = rev ? palette[backColor] : RunColors.backgroundColor(palette, roles, backColor);
        }
        if (rev) { int t = foreColor; foreColor = backColor; backColor = t; }
        if (dim) {
            int r = (0xFF & (foreColor >> 16)) * 2 / 3, g = (0xFF & (foreColor >> 8)) * 2 / 3, b = (0xFF & foreColor) * 2 / 3;
            foreColor = 0xFF000000 + (r << 16) + (g << 8) + b;
        }
        return new int[]{foreColor, backColor};
    }

    private static byte[] fixture() throws Exception {
        String root = System.getProperty("consolu.root");
        File f = new File(root == null ? "." : root, "test/jvm/term/fixtures/vim92-visual-dark-49x31.bin");
        return Files.readAllBytes(f.toPath());
    }

    private static int indexOf(byte[] hay, byte[] needle, int from) {
        outer:
        for (int i = Math.max(0, from); i <= hay.length - needle.length; i++) {
            for (int j = 0; j < needle.length; j++) if (hay[i + j] != needle[j]) continue outer;
            return i;
        }
        return -1;
    }

    public void testVimVisualSelectionReplay() throws Exception {
        apply(TermPalette.DARK);
        byte[] data = fixture();
        int visual = indexOf(data, "-- VISUAL --".getBytes("UTF-8"), 0);
        assertTrue("capture has the Visual mode", visual > 0);
        // vim redraws the lines without the selection after Esc: stop right before that redraw.
        int end = indexOf(data, "\u001b[3;1H\u001b[1m\u001b[96merror_log".getBytes("UTF-8"), visual);
        assertTrue("capture has the post-Esc redraw", end > visual);
        TerminalEmulator emu = new TerminalEmulator(new NullOutput(), 49, 31, 10, 20, 62, null);
        emu.mColors.reset();
        emu.append(data, end);
        TerminalBuffer screen = emu.getScreen();
        int[] palette = emu.mColors.mCurrentColors;
        int[][] roles = TerminalRenderer.sBackgroundRole;
        assertEquals(0xFFA8A8A8, palette[248]);

        RunColors rc = new RunColors();
        int cells = 0, before = 0, after = 0, selected = 0;
        double worstBefore = 99, worstAfter = 99;
        String worstText = "";
        for (int row = 0; row < 30; row++) { // row 31 = vim's status line
            TerminalRow line = screen.allocateFullLineIfNecessary(screen.externalToInternalRow(row));
            for (int col = 0; col < 49; col++) {
                int idx = line.findStartOfColumn(col);
                char ch = line.mText[idx];
                if (ch == ' ' || ch == 0) continue;
                long style = line.getStyle(col);
                int[] old = legacy(palette, roles, style, false);
                rc.resolve(palette, roles, style, false, 0, line.mText, idx, 1);
                if (old[0] == old[1]) continue;
                cells++;
                if (rc.bg == 0xFFA8A8A8) selected++;
                double cb = RunColors.contrast(old[0], old[1]), ca = RunColors.contrast(rc.fg, rc.bg);
                if (cb < 4.5) before++;
                if (ca < 4.5) after++;
                if (cb < worstBefore) { worstBefore = cb; worstText = String.format(Locale.US, "row %d col %d '%c' #%06X on #%06X",
                    row + 1, col + 1, ch, old[0] & 0xFFFFFF, old[1] & 0xFFFFFF); }
                worstAfter = Math.min(worstAfter, ca);
                assertTrue(String.format(Locale.US, "row %d col %d '%c' #%06X on #%06X = %.2f", row + 1, col + 1, ch,
                    rc.fg & 0xFFFFFF, rc.bg & 0xFFFFFF, ca), ca >= 4.5);
            }
        }
        System.out.println(String.format(Locale.US,
            "RC3-04 vim92 Visual replay (dark, 49x31): %d text cells (%d in the selection); below 4.5:1 before %d (worst %.2f: %s), after %d (worst %.2f)",
            cells, selected, before, worstBefore, worstText, after, worstAfter));
        assertTrue("selection present", selected > 50);
        assertTrue("the bug reproduces with the old logic", before > 0 && worstBefore < 1.5);

        // The device's exact words: error_log (row 3), pid (row 4), worker_connections (row 7), bold ANSI 0 on 248.
        TerminalRow r3 = screen.allocateFullLineIfNecessary(screen.externalToInternalRow(2));
        long st = r3.getStyle(1); // 0-based column 1 = the 'r' of error_log, inside the selection
        int[] old = legacy(palette, roles, st, false);
        rc.resolve(palette, roles, st, false, 0, r3.mText, r3.findStartOfColumn(1), 1);
        double cb = RunColors.contrast(old[0], old[1]), ca = RunColors.contrast(rc.fg, rc.bg);
        System.out.println(String.format(Locale.US, "RC3-04 'error_log' in Visual: before #%06X on #%06X %.2f:1 -> after #%06X on #%06X %.2f:1 (guard %s)",
            old[0] & 0xFFFFFF, old[1] & 0xFFFFFF, cb, rc.fg & 0xFFFFFF, rc.bg & 0xFFFFFF, ca, rc.guarded ? "used" : "not needed: bold keeps ANSI 0"));
        assertEquals(0xFF8A95A5, old[0]);
        assertEquals(TermPalette.DARK.ansi[0], rc.fg); // same as the selection's plain text (#2B323C), like xterm
        assertTrue(ca >= 4.5);
    }

    /** Every fg x bg x {plain, bold, dim} x {normal, reversed} pair of ANSI 0-15 + default, both palettes. */
    public void testMatrixNeverWorseAndReadable() {
        RunColors rc = new RunColors();
        char[] text = {'a'};
        for (TermPalette p : new TermPalette[]{TermPalette.DARK, TermPalette.LIGHT}) {
            apply(p);
            int[] palette = TerminalColors.COLOR_SCHEME.mDefaultColors.clone();
            int[][] roles = TerminalRenderer.sBackgroundRole;
            int pairs = 0, lowBefore = 0, changed = 0, boldKept = 0;
            double worstBefore = 99, worstAfter = 99;
            int[] idx = new int[18];
            for (int i = 0; i < 16; i++) idx[i] = i;
            idx[16] = TextStyle.COLOR_INDEX_FOREGROUND;
            idx[17] = TextStyle.COLOR_INDEX_BACKGROUND;
            int[] effects = {0, TextStyle.CHARACTER_ATTRIBUTE_BOLD, TextStyle.CHARACTER_ATTRIBUTE_DIM};
            for (int f : idx) for (int b : idx) for (int e : effects) for (int rev = 0; rev < 2; rev++) {
                long style = TextStyle.encode(f, b, e);
                int[] old = legacy(palette, roles, style, rev == 1);
                rc.resolve(palette, roles, style, rev == 1, 0, text, 0, 1);
                if ((old[0] | 0xFF000000) == (old[1] | 0xFF000000)) continue;
                if ((rc.fgUnguarded | 0xFF000000) == (rc.bg | 0xFF000000)) continue;
                pairs++;
                double cb = RunColors.contrast(old[0], old[1]), ca = RunColors.contrast(rc.fg, rc.bg);
                if (cb < 4.5) lowBefore++;
                if (rc.fg != old[0]) changed++;
                if (rc.fg != old[0] && !rc.guarded) boldKept++;
                worstBefore = Math.min(worstBefore, cb);
                worstAfter = Math.min(worstAfter, ca);
                String what = String.format(Locale.US, "%s fg %d bg %d eff %d rev %d: #%06X on #%06X %.2f (was %.2f)", p.name, f, b, e, rev,
                    rc.fg & 0xFFFFFF, rc.bg & 0xFFFFFF, ca, cb);
                assertEquals(what, old[1], rc.bg); // backgrounds never change
                assertTrue(what, ca >= 4.5);
                assertTrue(what, ca + 1e-9 >= Math.min(cb, 4.5));
                if (cb >= 4.5 && rc.guarded) fail("guard touched a readable pair: " + what);
            }
            System.out.println(String.format(Locale.US,
                "RC3-04 matrix %s: %d pairs, %d below 4.5 before (worst %.2f), %d recoloured (%d by the bold rule), worst after %.2f",
                p.name, pairs, lowBefore, worstBefore, changed, boldKept, worstAfter));
        }
    }

    public void testShapesAndHiddenTextKeepTheirColour() {
        apply(TermPalette.DARK);
        int[] palette = TerminalColors.COLOR_SCHEME.mDefaultColors.clone();
        int[][] roles = TerminalRenderer.sBackgroundRole;
        RunColors rc = new RunColors();
        // Powerline separator (U+E0B0) in ANSI 8 on ANSI 7: a shape, kept exactly.
        long style = TextStyle.encode(8, 7, 0);
        rc.resolve(palette, roles, style, false, 0, new char[]{'\uE0B0'}, 0, 1);
        assertEquals(palette[8], rc.fg);
        rc.resolve(palette, roles, style, false, 0, "\u2588\u2580\u2502\u28FF".toCharArray(), 0, 4); // blocks, box, braille
        assertEquals(palette[8], rc.fg);
        rc.resolve(palette, roles, style, false, 0, "ab".toCharArray(), 0, 2); // text: guarded
        assertTrue(RunColors.contrast(rc.fg, rc.bg) >= 4.5);
        assertTrue(rc.guarded);
        // SGR 8 (invisible) and fg == bg stay as they are.
        rc.resolve(palette, roles, TextStyle.encode(8, 7, TextStyle.CHARACTER_ATTRIBUTE_INVISIBLE), false, 0, "x".toCharArray(), 0, 1);
        assertFalse(rc.guarded);
        rc.resolve(palette, roles, TextStyle.encode(2, 2, 0), false, 0, "x".toCharArray(), 0, 1);
        assertEquals(palette[2], rc.fg);
        // 24-bit colours go through the guard too (e.g. a theme's #777 comment on #666).
        rc.resolve(palette, roles, TextStyle.encode(0xFF777777, 0xFF666666, 0), false, 0, "x".toCharArray(), 0, 1);
        assertTrue(RunColors.contrast(rc.fg, rc.bg) >= 4.5);
        // Text under the block cursor is checked against the cursor colour (text drawn reversed on it).
        rc.resolve(palette, roles, TextStyle.encode(TextStyle.COLOR_INDEX_FOREGROUND, TextStyle.COLOR_INDEX_BACKGROUND, 0), true,
            palette[TextStyle.COLOR_INDEX_CURSOR], "x".toCharArray(), 0, 1);
        assertTrue(RunColors.contrast(rc.fg, palette[TextStyle.COLOR_INDEX_CURSOR]) >= 4.5);
        assertTrue(RunColors.hasTextGlyph("\u2500a".toCharArray(), 0, 2));
        assertFalse(RunColors.hasTextGlyph("  \u2500".toCharArray(), 0, 3));
    }

    public void testResolveCost() {
        apply(TermPalette.DARK);
        int[] palette = TerminalColors.COLOR_SCHEME.mDefaultColors.clone();
        int[][] roles = TerminalRenderer.sBackgroundRole;
        RunColors rc = new RunColors();
        long[] styles = new long[64];
        for (int i = 0; i < styles.length; i++) {
            styles[i] = TextStyle.encode(i % 16, i % 5 == 0 ? 248 : TextStyle.COLOR_INDEX_BACKGROUND,
                i % 3 == 0 ? TextStyle.CHARACTER_ATTRIBUTE_BOLD : 0);
        }
        char[] text = "worker_connections".toCharArray();
        long sink = 0;
        for (int i = 0; i < 200_000; i++) { rc.resolve(palette, roles, styles[i & 63], false, 0, text, 0, text.length); sink += rc.fg; }
        int n = 1_000_000;
        long t0 = System.nanoTime();
        for (int i = 0; i < n; i++) { rc.resolve(palette, roles, styles[i & 63], (i & 128) != 0, 0, text, 0, text.length); sink += rc.fg; }
        long t1 = System.nanoTime();
        int legacyRuns = 0;
        long t2 = System.nanoTime();
        for (int i = 0; i < n; i++) { sink += legacy(palette, roles, styles[i & 63], (i & 128) != 0)[0]; legacyRuns++; }
        long t3 = System.nanoTime();
        double nsNew = (t1 - t0) / (double) n, nsOld = (t3 - t2) / (double) legacyRuns;
        System.out.println(String.format(Locale.US,
            "RC3-04 resolve() cost: %.1f ns/run (old logic %.1f ns/run); a full 49 x 31 screen of 1-cell runs = %.3f ms (sink %d)",
            nsNew, nsOld, nsNew * 49 * 31 / 1e6, sink & 1));
        assertTrue("resolve() stays cheap: " + nsNew, nsNew < 2000);
    }

    public void testAdjustMovesTowardTheNearerEnd() {
        // Grey on mid grey: darker text wins when black is reachable with a smaller change.
        int a = RunColors.adjust(0xFF8A95A5, 0xFFA8A8A8, 4.5);
        assertTrue(RunColors.contrast(a, 0xFFA8A8A8) >= 4.5);
        assertTrue(RunColors.luminance(a) < RunColors.luminance(0xFF8A95A5));
        // Light text on a dark blue: lightened, never darkened.
        int b = RunColors.adjust(0xFF5A6A90, 0xFF1A2A50, 4.5);
        assertTrue(RunColors.contrast(b, 0xFF1A2A50) >= 4.5);
        assertTrue(RunColors.luminance(b) > RunColors.luminance(0xFF5A6A90));
    }
}

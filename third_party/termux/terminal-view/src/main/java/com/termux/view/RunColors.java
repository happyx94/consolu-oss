package com.termux.view;

import com.termux.terminal.TextStyle;

/**
 * Lu Labs (Consolu) RC3-04: the colours one text run is drawn with, resolved exactly as {@link TerminalRenderer} paints
 * them (palette, 24-bit colours, bold-as-bright, background roles, inverse / reverse video, dim, block cursor), plus a
 * minimum-contrast guard. Pure Java (no Android types) so the JVM suite measures the real pairs.
 *
 * <p>Why: vim 9.2's Visual highlight on a dark terminal is {@code fg 0 + bg 248 (#A8A8A8)} and keeps the syntax group's
 * BOLD, and bold-as-bright turned ANSI 0 into ANSI 8 (#8A95A5): 1.27:1 for every syntax word in a selection. Two rules:
 * <ol>
 *   <li>Bold brightens ANSI 0-7 text only when that doesn't push the pair under {@link #MIN_TEXT_CONTRAST} while the
 *       plain colour does better (xterm's bright black is dark; ours is a light grey made for dark backgrounds). Cell
 *       backgrounds (a reversed cell's foreground index) are never changed.</li>
 *   <li>Any text run still under {@link #MIN_TEXT_CONTRAST} gets its foreground moved toward black or white (whichever
 *       gets there with the smaller change) until it reaches it, like the "minimum contrast" option of other terminals.
 *       Skipped for runs made only of box-drawing / block / braille / private-use (Powerline) glyphs, whose colours are
 *       shapes that must match their neighbours exactly, for invisible (SGR 8) text and for text drawn in exactly
 *       its background colour (hidden on purpose).</li>
 * </ol>
 * Results are cached per (fg, bg) pair, so the guard costs a table lookup per run once warm.
 */
public final class RunColors {

    /** WCAG AA for text. */
    public static final double MIN_TEXT_CONTRAST = 4.5;

    private static final int CACHE_SIZE = 512; // power of two
    private final long[] mCacheKey = new long[CACHE_SIZE];
    private final int[] mCacheFg = new int[CACHE_SIZE];
    private final boolean[] mCacheUsed = new boolean[CACHE_SIZE];

    /** Drawn foreground (after the guard) of the last {@link #resolve} call. */
    public int fg;
    /** Cell background of the last {@link #resolve} call (the rect TerminalRenderer paints when it isn't the default). */
    public int bg;
    /** Foreground before the guard (for tests / diagnostics). */
    public int fgUnguarded;
    /** True when the guard changed the foreground. */
    public boolean guarded;

    /**
     * @param palette      the emulator's current 259-entry palette (ARGB)
     * @param bgRoles      {@link TerminalRenderer#sBackgroundRole} or null
     * @param textStyle    the run's encoded style
     * @param reverseVideo screen-wide reverse video, a block cursor or the app's own selection over this run
     * @param cursorBg     the block cursor's colour when this run is under a block cursor (text is drawn on it), else 0
     * @param text         the line's chars, or null to skip the glyph check (treated as text)
     */
    public void resolve(int[] palette, int[][] bgRoles, long textStyle, boolean reverseVideo, int cursorBg,
                        char[] text, int start, int count) {
        int foreColor = TextStyle.decodeForeColor(textStyle);
        final int effect = TextStyle.decodeEffect(textStyle);
        int backColor = TextStyle.decodeBackColor(textStyle);
        final boolean bold = (effect & (TextStyle.CHARACTER_ATTRIBUTE_BOLD | TextStyle.CHARACTER_ATTRIBUTE_BLINK)) != 0;
        final boolean dim = (effect & TextStyle.CHARACTER_ATTRIBUTE_DIM) != 0;
        final boolean invisible = (effect & TextStyle.CHARACTER_ATTRIBUTE_INVISIBLE) != 0;
        // Reverse video here if _one and only one_ of the reverse flags are set:
        final boolean reverseHere = reverseVideo ^ (effect & TextStyle.CHARACTER_ATTRIBUTE_INVERSE) != 0;

        final boolean foreIsIndex = (foreColor & 0xff000000) != 0xff000000;
        final boolean backIsIndex = (backColor & 0xff000000) != 0xff000000;
        // The colour the BACKGROUND index paints in its own role (bg role unless reversed, when it becomes the text).
        final int fromBack = !backIsIndex ? backColor : (reverseHere ? palette[backColor] : backgroundColor(palette, bgRoles, backColor));

        int fromFore;
        if (foreIsIndex) {
            fromFore = foreRole(palette, bgRoles, foreColor, reverseHere);
            if (bold && foreColor >= 0 && foreColor < 8) {
                int bright = foreRole(palette, bgRoles, foreColor + 8, reverseHere);
                // Rule 1: keep the plain colour when brightening would make the pair unreadable and plain is better.
                // Only for text: when reversed, this colour is the cell background, which stays as upstream paints it.
                double cBright = contrast(bright, fromBack), cPlain = contrast(fromFore, fromBack);
                if (reverseHere || cBright >= MIN_TEXT_CONTRAST || cBright >= cPlain) fromFore = bright;
            }
        } else {
            fromFore = foreColor;
        }

        int f, b;
        if (reverseHere) {
            f = fromBack;
            b = fromFore;
        } else {
            f = fromFore;
            b = fromBack;
        }
        if (dim) {
            int red = (0xFF & (f >> 16)) * 2 / 3, green = (0xFF & (f >> 8)) * 2 / 3, blue = (0xFF & f) * 2 / 3;
            f = 0xFF000000 + (red << 16) + (green << 8) + blue;
        }
        fgUnguarded = f;
        bg = b;
        guarded = false;
        if (invisible) {
            fg = f;
            return;
        }
        int under = cursorBg != 0 ? cursorBg : b;
        fg = guard(f, under, text, start, count);
        guarded = fg != f;
    }

    private static int foreRole(int[] palette, int[][] bgRoles, int index, boolean reverseHere) {
        // Lu Labs: a reversed cell paints its foreground index as the background.
        return reverseHere ? backgroundColor(palette, bgRoles, index) : palette[index];
    }

    public static int backgroundColor(int[] palette, int[][] role, int index) {
        int c = palette[index];
        if (role != null && index >= 0 && index < 16 && role[0][index] == c) return role[1][index];
        return c;
    }

    /** Rule 2 with the per-pair cache. */
    int guard(int fg, int bg, char[] text, int start, int count) {
        fg |= 0xFF000000;
        bg |= 0xFF000000;
        if (fg == bg) return fg; // text painted in its own background colour is hidden on purpose
        long key = ((long) fg << 32) | (bg & 0xFFFFFFFFL);
        int slot = (int) ((key ^ (key >>> 29) ^ (key >>> 47)) & (CACHE_SIZE - 1));
        int adjusted;
        if (mCacheUsed[slot] && mCacheKey[slot] == key) {
            adjusted = mCacheFg[slot];
        } else {
            adjusted = contrast(fg, bg) >= MIN_TEXT_CONTRAST ? fg : adjust(fg, bg, MIN_TEXT_CONTRAST);
            mCacheUsed[slot] = true;
            mCacheKey[slot] = key;
            mCacheFg[slot] = adjusted;
        }
        if (adjusted == fg) return fg;
        // Only now (a failing pair, rare) look at the glyphs: shapes keep their exact colour.
        if (text != null && !hasTextGlyph(text, start, count)) return fg;
        return adjusted;
    }

    /** True if the run has at least one glyph that is text (not space, box drawing, blocks, braille or private use). */
    public static boolean hasTextGlyph(char[] text, int start, int count) {
        int end = Math.min(text.length, start + count);
        for (int i = Math.max(0, start); i < end; i++) {
            char ch = text[i];
            if (ch == ' ' || ch == 0) continue;
            if (ch >= 0x2500 && ch <= 0x259F) continue; // box drawing + block elements
            if (ch >= 0x2800 && ch <= 0x28FF) continue; // braille (graphs)
            if (ch >= 0xE000 && ch <= 0xF8FF) continue; // private use (Powerline / Nerd Font separators)
            if (Character.isSurrogate(ch)) {
                // Supplementary private use planes (Nerd Font icons live at U+F0000+): high surrogate DB80-DBFF.
                if (ch >= 0xDB80 && ch <= 0xDBFF) { i++; continue; }
                return true;
            }
            return true;
        }
        return false;
    }

    /**
     * Moves [fg] toward black or white, whichever reaches [min] against [bg] with the smaller mix; if neither can (a mid
     * grey background never can reach some ratios), the end with the higher contrast. Hue is kept as far as the mix allows.
     */
    public static int adjust(int fg, int bg, double min) {
        int toBlack = mixUntil(fg, 0xFF000000, bg, min);
        int toWhite = mixUntil(fg, 0xFFFFFFFF, bg, min);
        boolean okB = contrast(toBlack, bg) >= min, okW = contrast(toWhite, bg) >= min;
        if (okB && okW) return distance(fg, toBlack) <= distance(fg, toWhite) ? toBlack : toWhite;
        if (okB) return toBlack;
        if (okW) return toWhite;
        return contrast(0xFF000000, bg) >= contrast(0xFFFFFFFF, bg) ? 0xFF000000 : 0xFFFFFFFF;
    }

    /** Smallest mix t (binary search, 1/256 steps) of [fg] toward [target] whose contrast with [bg] is >= [min]. */
    private static int mixUntil(int fg, int target, int bg, double min) {
        if (contrast(target, bg) < min) return target;
        int lo = 0, hi = 256;
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            if (contrast(mix(fg, target, mid), bg) >= min) hi = mid; else lo = mid + 1;
        }
        return mix(fg, target, lo);
    }

    private static int mix(int a, int b, int t256) {
        int r = ((a >> 16 & 0xFF) * (256 - t256) + (b >> 16 & 0xFF) * t256 + 128) >> 8;
        int g = ((a >> 8 & 0xFF) * (256 - t256) + (b >> 8 & 0xFF) * t256 + 128) >> 8;
        int bl = ((a & 0xFF) * (256 - t256) + (b & 0xFF) * t256 + 128) >> 8;
        return 0xFF000000 | (Math.min(255, r) << 16) | (Math.min(255, g) << 8) | Math.min(255, bl);
    }

    private static int distance(int a, int b) {
        int dr = (a >> 16 & 0xFF) - (b >> 16 & 0xFF), dg = (a >> 8 & 0xFF) - (b >> 8 & 0xFF), db = (a & 0xFF) - (b & 0xFF);
        return dr * dr + dg * dg + db * db;
    }

    /** WCAG 2.x contrast ratio of two opaque colours. */
    public static double contrast(int a, int b) {
        double la = luminance(a), lb = luminance(b);
        return (Math.max(la, lb) + 0.05) / (Math.min(la, lb) + 0.05);
    }

    private static final double[] LINEAR = new double[256];

    static {
        for (int i = 0; i < 256; i++) {
            double c = i / 255.0;
            LINEAR[i] = c <= 0.04045 ? c / 12.92 : Math.pow((c + 0.055) / 1.055, 2.4);
        }
    }

    public static double luminance(int c) {
        return 0.2126 * LINEAR[(c >> 16) & 0xFF] + 0.7152 * LINEAR[(c >> 8) & 0xFF] + 0.0722 * LINEAR[c & 0xFF];
    }
}

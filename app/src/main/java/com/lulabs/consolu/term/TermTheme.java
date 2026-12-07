package com.lulabs.consolu.term;

import android.content.Context;

import com.termux.terminal.TerminalColors;
import com.termux.terminal.TerminalEmulator;
import com.termux.terminal.TextStyle;
import com.termux.view.TerminalRenderer;

/**
 * Lu Labs (Consolu): colours for the terminal screen. The terminal surface uses a {@link TermPalette} (dark default,
 * light option). The chrome around it (session chips, suggestion row, key bar):
 * <ul>
 *   <li>dark (default, mock 03): lane ui's always-dark workspace tokens {@code cl_ws_*} (res/values/colors_ws.xml)
 *       plus the key-bar colours {@code term_key_*} (res/values/term_colors.xml);</li>
 *   <li>light: {@code term_light_*} colours (term_colors.xml), so a light terminal doesn't sit under dark chrome.</li>
 * </ul>
 * Every colour has a built-in fallback ({@link #chromeDefaults}); the JVM tests check their contrast.
 */
public final class TermTheme {

    // Indexes into a chrome array.
    static final int BG = 0, CHIP = 1, CHIP_ON = 2, CHIP_LINE = 3, CHIP_LINE_ON = 4, CHIP_TEXT = 5, CHIP_TEXT_ON = 6,
        SUGG_TEXT = 7, LINE = 8, OK = 9, ERR = 10, MUTED = 11, ACCENT = 12, ON_ACCENT = 13, KEY_BG = 14, KEY_TEXT = 15,
        KEY_EDGE = 16, KEY_EDGE_ON = 17, RIPPLE = 18, CARD = 19, SELECTION = 20, COUNT = 21;

    /** Resource names per index for the dark chrome (lane ui tokens first). */
    static final String[] DARK_NAMES = {"cl_ws_bg", "cl_ws_chip", "cl_ws_chip_on", "cl_ws_chip_line", "cl_ws_chip_line_on",
        "cl_ws_chip_text", "cl_ws_chip_text_on", "cl_ws_fg", "cl_ws_line", "cl_ws_ok", "cl_ws_err", "cl_ws_muted",
        "cl_ws_accent", "cl_ws_on_accent", "term_key_bg", "term_key_text", "term_key_edge", "term_key_edge_on",
        "cl_ws_ripple", "cl_ws_card", "term_selection"};

    /** Light chrome: the brand amber darkened to #B07A12 so the lit key, status dot, chip icons and selection handles
     *  stay >= 3:1 on the white chips / #F1F3F6 bar (dark text on it 4.94:1); numbers in TermColorsTest. */
    static final String[] LIGHT_NAMES = {"term_light_bg", "term_light_chip", "term_light_chip_on", "term_light_chip_line",
        "term_light_chip_line_on", "term_light_chip_text", "term_light_chip_text_on", "term_light_fg", "term_light_line",
        "term_light_ok", "term_light_err", "term_light_muted", "term_light_accent", "term_light_on_accent",
        "term_light_key_bg", "term_light_key_text", "term_light_key_edge", "term_light_key_edge_on", "term_light_ripple",
        "term_light_card", "term_light_selection"};

    private static final int[] DARK_DEFAULTS = {
        0xFF0A0D11, 0xFF151A21, 0xFF1F2630, 0xFF232A34, 0xFF3A4350, 0xFFC3CAD4, 0xFFFFFFFF,
        0xFFD8DEE6, 0xFF1B2129, 0xFF3FD49A, 0xFFFF7070, 0xFF9AA4B2, 0xFFF4B544, 0xFF1B1305,
        0xFF1A2028, 0xFFE3E8EE, 0xFF11161C, 0xFFB98320, 0x26FFFFFF, 0xFF151A21, 0x66F4B544};

    private static final int[] LIGHT_DEFAULTS = {
        0xFFF1F3F6, 0xFFFFFFFF, 0xFFFFFFFF, 0xFFD5DBE2, 0xFF8A95A5, 0xFF3A4350, 0xFF0A0D11,
        0xFF1F2630, 0xFFDDE2E8, 0xFF13784A, 0xFFC0262D, 0xFF5B6676, 0xFFB07A12, 0xFF1B1305,
        0xFFFFFFFF, 0xFF1F2630, 0xFFC9D0D8, 0xFF8A5E0C, 0x1A000000, 0xFFFFFFFF, 0x66F4B544};

    /** Built-in chrome colours (a copy). */
    public static int[] chromeDefaults(boolean dark) {
        return (dark ? DARK_DEFAULTS : LIGHT_DEFAULTS).clone();
    }

    public final TermPalette palette;

    public final int chromeBg;      // behind chips / suggestion row / key bar
    public final int chip;          // session tab + suggestion chip background
    public final int chipOn;
    public final int chipLine;
    public final int chipLineOn;
    public final int chipText;
    public final int chipTextOn;
    public final int suggestionText;
    public final int line;          // divider above the suggestion row
    public final int ok;            // live-session dot
    public final int err;
    public final int muted;
    public final int accent;        // lit modifier, selection handles, suggestion icons
    public final int onAccent;
    public final int keyBg;
    public final int keyText;
    public final int keyEdge;       // 2 dp bottom edge of a key
    public final int keyEdgeOn;
    public final int ripple;
    public final int card;
    public final int selection;     // reserved: selected-text highlight
    /**
     * 1.2 term12 (UX45-9): find-in-terminal highlight colours for this theme, {match bg, match fg, current bg, current
     * fg} (resources {@code term_search_*} / {@code term_light_search_*}, built-in fallback = TermSearch's defaults).
     */
    private final int[] mSearchColors;

    /** Resource names of {@link #searchColors()} on the dark / light terminal (lane term12 REQUEST: add them to term_colors.xml). */
    static final String[] SEARCH_DARK_NAMES = {"term_search_match_bg", "term_search_match_fg", "term_search_current_bg",
        "term_search_current_fg"};
    static final String[] SEARCH_LIGHT_NAMES = {"term_light_search_match_bg", "term_light_search_match_fg",
        "term_light_search_current_bg", "term_light_search_current_fg"};

    /** Built-in highlight colours for a dark / light terminal (a copy). */
    public static int[] searchDefaults(boolean dark) {
        return dark ? TermSearch.darkColors() : TermSearch.lightColors();
    }

    /** Pure constructor (tests): a palette plus a {@link #COUNT}-long chrome array; built-in highlight colours. */
    TermTheme(TermPalette palette, int[] c) {
        this(palette, c, searchDefaults(palette == null || palette.dark));
    }

    /** Pure constructor (tests): palette, chrome array and the 4 highlight colours (null = built-in). */
    TermTheme(TermPalette palette, int[] c, int[] search) {
        this.palette = palette;
        mSearchColors = search != null && search.length >= 4 ? search.clone() : searchDefaults(palette == null || palette.dark);
        chromeBg = c[BG];
        chip = c[CHIP];
        chipOn = c[CHIP_ON];
        chipLine = c[CHIP_LINE];
        chipLineOn = c[CHIP_LINE_ON];
        chipText = c[CHIP_TEXT];
        chipTextOn = c[CHIP_TEXT_ON];
        suggestionText = c[SUGG_TEXT];
        line = c[LINE];
        ok = c[OK];
        err = c[ERR];
        muted = c[MUTED];
        accent = c[ACCENT];
        onAccent = c[ON_ACCENT];
        keyBg = c[KEY_BG];
        keyText = c[KEY_TEXT];
        keyEdge = c[KEY_EDGE];
        keyEdgeOn = c[KEY_EDGE_ON];
        ripple = c[RIPPLE];
        card = c[CARD];
        selection = c[SELECTION];
    }

    public static TermTheme load(Context c, TermPalette palette) {
        TermPalette p = palette == null ? TermPalette.DARK : palette;
        int[] colors = chromeDefaults(p.dark);
        String[] names = p.dark ? DARK_NAMES : LIGHT_NAMES;
        if (c != null) {
            for (int i = 0; i < COUNT; i++) colors[i] = TermRes.color(c, names[i], colors[i]);
        }
        int[] search = searchDefaults(p.dark);
        if (c != null) {
            String[] sn = p.dark ? SEARCH_DARK_NAMES : SEARCH_LIGHT_NAMES;
            for (int i = 0; i < 4; i++) search[i] = TermRes.color(c, sn[i], search[i]);
        }
        return new TermTheme(p, colors, search);
    }

    /** 1.2 term12 (UX45-9): {match bg, match fg, current bg, current fg} for TermSearch (a copy). */
    public int[] searchColors() {
        return mSearchColors.clone();
    }

    /** Built-in colours only (no resources). */
    public static TermTheme defaults(TermPalette palette) {
        TermPalette p = palette == null ? TermPalette.DARK : palette;
        return new TermTheme(p, chromeDefaults(p.dark));
    }

    /** Make {@code palette} the default scheme for every emulator (global in Termux) and reset this emulator to it. */
    public void applyTo(TerminalEmulator emulator) {
        int[] d = TerminalColors.COLOR_SCHEME.mDefaultColors;
        fill(d, palette);
        TerminalRenderer.sBackgroundRole = palette.backgroundRoleTable(); // ux-fix S17 (global, like the scheme)
        if (emulator != null) emulator.mColors.reset();
    }

    private static void fill(int[] d, TermPalette p) {
        System.arraycopy(p.ansi, 0, d, 0, 16);
        d[TextStyle.COLOR_INDEX_FOREGROUND] = p.foreground;
        d[TextStyle.COLOR_INDEX_BACKGROUND] = p.background;
        d[TextStyle.COLOR_INDEX_CURSOR] = p.cursor;
    }

    /** Every default an emulator's colours may still carry: Termux's built-in scheme, DARK, LIGHT (lazy, immutable). */
    private static volatile int[][] sKnownDefaults;

    private static int[][] knownDefaults() {
        int[][] k = sKnownDefaults;
        if (k == null) {
            int[] termux = new com.termux.terminal.TerminalColorScheme().mDefaultColors.clone();
            int[] dark = termux.clone(), light = termux.clone();
            fill(dark, TermPalette.DARK);
            fill(light, TermPalette.LIGHT);
            sKnownDefaults = k = new int[][] { termux, dark, light };
        }
        return k;
    }

    /**
     * RC9-E12 (lane fix10b-core): move a RUNNING emulator onto this theme's palette. Termux copies the global scheme
     * into each emulator's own {@code mColors} only when the emulator is created or reset, so a session started under
     * DARK kept DARK's fg #D8DEE6 / cursor #F4B544 on a LIGHT screen (1.31:1 / 1.76:1 on #FAFBFC). Every colour slot
     * that still holds a known palette default (Termux built-in, DARK or LIGHT) for that slot takes this palette's
     * value; a slot the shell changed with OSC 4 / 10 / 11 / 12 (any other value) is kept, as a real terminal would.
     * (An OSC colour that happens to equal a built-in default for that very slot is indistinguishable and is moved.)
     * Call {@link #applyTo applyTo(null)} first or after; this touches only {@code emulator}. Returns the slots changed.
     */
    public int rebase(TerminalEmulator emulator) {
        if (emulator == null) return 0;
        int[] want = knownDefaults()[0].clone();
        fill(want, palette);
        int[][] known = knownDefaults();
        int[] cur = emulator.mColors.mCurrentColors;
        int changed = 0;
        for (int i = 0; i < cur.length; i++) {
            if (cur[i] == want[i]) continue;
            for (int[] k : known) {
                if (cur[i] == k[i]) { cur[i] = want[i]; changed++; break; }
            }
        }
        return changed;
    }

    /**
     * F4-NIT-7: the keyboard focus ring over the terminal screen's chrome (suggestion row, key bar). Dark: accent
     * #F4B544 = 10.70:1 on chromeBg #0A0D11, 9.01:1 on keyBg #1A2028, 9.60:1 on chip #151A21. Light: keyEdgeOn #8A5E0C =
     * 5.12:1 on chromeBg #F1F3F6, 5.70:1 on keyBg / chip #FFFFFF (the light accent #B07A12 is only 3.35:1 there).
     * WCAG 1.4.11 needs 3:1.
     */
    public int focusRing() {
        return palette.dark ? accent : keyEdgeOn;
    }
}

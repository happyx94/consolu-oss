package com.lulabs.consolu.term;

/**
 * Lu Labs (Consolu): terminal colour palettes. Pure Java (JVM-tested for WCAG contrast in TermPaletteTest).
 * Dark = mock 03 (bg #0A0D11, fg #D8DEE6, cursor = accent #F4B544, prompt green #5FD68F, path blue #7CB3FF,
 * dim #8A95A5); light = same hues darkened until every text colour (ANSI 1-6, 8-14 and fg) is >= 4.5:1 on its bg.
 * ANSI 0 / 7 / 15 are background-ish by convention and exempt. Indices 16-255 stay xterm's standard cube/ramp.
 * <p>
 * ux-fix S17, background role: one colour per index cannot serve both roles on a near-black terminal. ANSI 4 as text
 * needs luminance >= 0.193 on #0A0D11, while white text on ANSI 4 needs <= 0.183 (and ANSI 7 on it <= 0.101), so the
 * best single blue reaches only 4.41:1 both ways. Each palette therefore carries {@link #ansiBg}: the colour an index
 * paints when it is a cell BACKGROUND. DARK darkens three indices whose backgrounds carry light text in common TUIs:
 * 1 red (vim ErrorMsg, ls setuid), 4 blue (mc panels, whiptail/raspi-config, dialog, vim DiffAdd), 8 bright black
 * (vim Visual / selection, popups). The other indices keep one colour because their backgrounds usually carry BLACK
 * text (tmux status bar on green, htop F-keys and mc's cursor bar on cyan, vim Search on yellow, whiptail windows on
 * white). ANSI 0 stays dark (1.52:1 as text on the default bg) by design: it is the background of tmux/htop panes and
 * the dark text on those light backgrounds. The renderer uses {@link #ansiBg} once the vendored TerminalRenderer reads
 * the table (see {@link #backgroundRoleTable()}); until then backgrounds use {@link #ansi}.
 * <p>
 * LIGHT (0.2, lane term-polish): its background roles mirror DARK's legibility, so a TUI readable on the dark palette
 * is readable on the light one. Light text (ANSI 7 / 15) on the dark panels 0 / 1 / 4 / 8 (1 #B7242B, 4 #1B58B6,
 * 8 #545F6D: ANSI 7 >= 4.66:1, 15 >= 6.36:1); black text (ANSI 0 = the default fg) on every other index, which paints a
 * mid tint for 2 / 3 / 5 / 6 (>= 6.0:1: tmux's black-on-green status bar, htop's and mc's black-on-cyan bars, vim
 * Search on yellow) and a pale tint for the bright 9-14 (>= 8.0:1). Before, the light roles were the text colours
 * themselves: tmux's status bar was 2.77:1 and htop's F-key labels 2.77:1. Ratios: TermPaletteMatrixTest.
 */
public final class TermPalette {

    public final String name;
    public final boolean dark;
    public final int background;
    public final int foreground;
    public final int cursor;
    /** ANSI 0-15 (text role; also the background role unless {@link #ansiBg} differs). */
    public final int[] ansi;
    /** ANSI 0-15 when used as a cell background (ux-fix S17). Equal to {@link #ansi} except the darkened indices. */
    public final int[] ansiBg;

    public TermPalette(String name, boolean dark, int background, int foreground, int cursor, int[] ansi) {
        this(name, dark, background, foreground, cursor, ansi, ansi);
    }

    public TermPalette(String name, boolean dark, int background, int foreground, int cursor, int[] ansi, int[] ansiBg) {
        if (ansi.length != 16 || ansiBg.length != 16) throw new IllegalArgumentException("16 ANSI colours");
        this.name = name;
        this.dark = dark;
        this.background = background;
        this.foreground = foreground;
        this.cursor = cursor;
        this.ansi = ansi.clone();
        this.ansiBg = ansiBg.clone();
    }

    /** Colour of ANSI {@code index} (0-15) painted as a cell background. */
    public int backgroundRole(int index) {
        return ansiBg[index];
    }

    /**
     * {@code {textRole[16], backgroundRole[16]}} for the renderer: a cell background whose palette entry still equals
     * textRole[i] (not redefined by OSC 4) paints backgroundRole[i]. Copies, safe to hand out.
     */
    public int[][] backgroundRoleTable() {
        return new int[][]{ansi.clone(), ansiBg.clone()};
    }

    private static int[] withBg(int[] ansi, int... indexColourPairs) {
        int[] r = ansi.clone();
        for (int i = 0; i + 1 < indexColourPairs.length; i += 2) r[indexColourPairs[i]] = indexColourPairs[i + 1];
        return r;
    }

    private static final int[] DARK_ANSI = {
        0xFF2B323C, // 0 black (used as a background by tmux/htop)
        0xFFFF6B6B, // 1 red
        0xFF5FD68F, // 2 green  (mock prompt)
        0xFFF2C46D, // 3 yellow
        0xFF7CB3FF, // 4 blue   (mock path)
        0xFFD59CFF, // 5 magenta
        0xFF5FD4D8, // 6 cyan
        0xFFC9D1DB, // 7 white
        0xFF8A95A5, // 8 bright black (mock dim)
        0xFFFF8F8F, // 9
        0xFF86E7AA, // 10
        0xFFFFD88A, // 11
        0xFFA3C9FF, // 12
        0xFFE6BCFF, // 13
        0xFF8CE8EB, // 14
        0xFFFFFFFF, // 15 (mock bright text)
    };

    /** Background role (S17): 1 = #9E2A2A, 4 = #214E96, 8 = #3C4453; ratios in TermPaletteMatrixTest / ux-fix.md. */
    static final int DARK_BG_1 = 0xFF9E2A2A, DARK_BG_4 = 0xFF214E96, DARK_BG_8 = 0xFF3C4453;

    public static final TermPalette DARK = new TermPalette("dark", true, 0xFF0A0D11, 0xFFD8DEE6, 0xFFF4B544, DARK_ANSI,
        withBg(DARK_ANSI, 1, DARK_BG_1, 4, DARK_BG_4, 8, DARK_BG_8));

    private static final int[] LIGHT_ANSI = {
        0xFF1F2630, // 0
        0xFFC0262D, // 1
        0xFF13784A, // 2
        0xFF8A5A00, // 3
        0xFF1D5FC4, // 4
        0xFF8B3BB5, // 5
        0xFF0B7480, // 6
        0xFFD8DDE4, // 7 (background-ish in light themes)
        0xFF5B6676, // 8
        0xFFA81F25, // 9
        0xFF0F6640, // 10
        0xFF734B00, // 11
        0xFF174FA6, // 12
        0xFF74309A, // 13
        0xFF08606A, // 14
        0xFFFFFFFF, // 15
    };

    /** Light background role (S17): 4 = #1B58B6 so mc / whiptail white-on-blue reaches 4.93:1 (ANSI 7) / 6.74:1 (15). */
    static final int LIGHT_BG_4 = 0xFF1B58B6;
    /** 0.2 light dark-panel roles: 1 red (ANSI 7 on it 4.33 -> 4.66:1), 8 bright black (4.26 -> 4.76:1). */
    static final int LIGHT_BG_1 = 0xFFB7242B, LIGHT_BG_8 = 0xFF545F6D;
    /** 0.2 light tint roles (black text on them, see the class doc): 2 3 5 6 mid, 9-14 pale. */
    static final int LIGHT_BG_2 = 0xFF1EBD75, LIGHT_BG_3 = 0xFFE09200, LIGHT_BG_5 = 0xFFC393DC, LIGHT_BG_6 = 0xFF11B3C5;
    static final int LIGHT_BG_9 = 0xFFEAAEB1, LIGHT_BG_10 = 0xFF40D493, LIGHT_BG_11 = 0xFFEFB13E, LIGHT_BG_12 = 0xFFA3BFEB,
        LIGHT_BG_13 = 0xFFD0B2E1, LIGHT_BG_14 = 0xFF34CEDF;

    public static final TermPalette LIGHT = new TermPalette("light", false, 0xFFFAFBFC, 0xFF1F2630, 0xFF1F2630, LIGHT_ANSI,
        withBg(LIGHT_ANSI, 1, LIGHT_BG_1, 2, LIGHT_BG_2, 3, LIGHT_BG_3, 4, LIGHT_BG_4, 5, LIGHT_BG_5, 6, LIGHT_BG_6,
            8, LIGHT_BG_8, 9, LIGHT_BG_9, 10, LIGHT_BG_10, 11, LIGHT_BG_11, 12, LIGHT_BG_12, 13, LIGHT_BG_13, 14, LIGHT_BG_14));

    public static TermPalette byName(String name) {
        return "light".equals(name) ? LIGHT : DARK;
    }

    /** ANSI indices that are used as text colours and must meet 4.5:1 on the background. */
    public static boolean isTextColorIndex(int i) {
        return i != 0 && i != 7 && i != 15;
    }

    /** WCAG 2.x relative luminance of an ARGB colour (alpha ignored). */
    public static double luminance(int argb) {
        double r = channel((argb >> 16) & 0xff), g = channel((argb >> 8) & 0xff), b = channel(argb & 0xff);
        return 0.2126 * r + 0.7152 * g + 0.0722 * b;
    }

    private static double channel(int c8) {
        double c = c8 / 255.0;
        return c <= 0.03928 ? c / 12.92 : Math.pow((c + 0.055) / 1.055, 2.4);
    }

    public static double contrast(int a, int b) {
        double la = luminance(a), lb = luminance(b);
        double hi = Math.max(la, lb), lo = Math.min(la, lb);
        return (hi + 0.05) / (lo + 0.05);
    }
}

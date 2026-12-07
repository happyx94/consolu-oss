package com.lulabs.consolu.term;

/**
 * Lu Labs (Consolu 0.2, lane term-polish): Settings → Terminal → Colours. {@link #FOLLOW} (the default) uses the dark
 * terminal when the app's theme resolves to dark and the light one when it resolves to light; {@link #DARK} /
 * {@link #LIGHT} pin it. The workspace (terminal, key bar, suggestion chips, session chips, app bar, state cards and the
 * sheets over it) follows the resolved choice. Stored as a short string (ui/settings/TermColoursPrefs). Pure Java
 * (JVM-tested: TermColourModeTest).
 */
public final class TermColourMode {

    private TermColourMode() {
    }

    public static final String FOLLOW = "follow";
    public static final String DARK = "dark";
    public static final String LIGHT = "light";

    /** Order of the Settings segments: Match app, Dark, Light. */
    public static final String[] ORDER = {FOLLOW, DARK, LIGHT};

    /** A stored value, or {@link #FOLLOW} for null / anything unknown (a value from a newer version). */
    public static String parse(String stored) {
        if (DARK.equals(stored)) return DARK;
        if (LIGHT.equals(stored)) return LIGHT;
        return FOLLOW;
    }

    /** Whether the terminal is dark for {@code mode} when the app's resolved theme is night = {@code appNight}. */
    public static boolean isDark(String mode, boolean appNight) {
        String m = parse(mode);
        if (DARK.equals(m)) return true;
        if (LIGHT.equals(m)) return false;
        return appNight;
    }

    /** The palette for {@code mode} / {@code appNight}. */
    public static TermPalette palette(String mode, boolean appNight) {
        return isDark(mode, appNight) ? TermPalette.DARK : TermPalette.LIGHT;
    }

    /** Index of {@code mode} in {@link #ORDER}. */
    public static int index(String mode) {
        String m = parse(mode);
        for (int i = 0; i < ORDER.length; i++) if (ORDER[i].equals(m)) return i;
        return 0;
    }
}

package com.lulabs.consolu.term;

/**
 * Lu Labs 1.0 (Consolu, lane term10, P-1 "font scale 200%"): text sizes of the terminal chrome (key bar, suggestion
 * chips, session chips, the ended-session banner) under the system font scale and the app's Text size setting (which
 * raises Configuration.fontScale to 1.3 / 2.0). These sit in fixed-height rows over the terminal (42 dp keys, 32 dp
 * pills), so their labels follow the scale up to a cap and then shrink to fit their cell; the full label is always the
 * accessibility text. The terminal text itself is not scaled at all ({@link TermRes#terminalTextPx}). Pure Java.
 */
public final class TermTextScale {

    private TermTextScale() {
    }

    /** Key bar key labels (13 sp sans / 15 sp mono) and the press bubble (22 sp). */
    public static final float KEY_LABEL_MAX = 1.3f;
    /** The long-press hint in a key's top-right corner (11 sp). */
    public static final float KEY_HINT_MAX = 1.15f;
    /** Suggestion chips (12.5 sp in a 32 dp pill), session chips (13.5 sp in a 34 dp chip) and banner buttons. */
    public static final float CHIP_MAX = 1.3f;
    /** Shrink-to-fit floor: a key label never gets smaller than this fraction of its capped size. */
    public static final float FIT_MIN_FRACTION = 0.7f;
    /** Shrink-to-fit target: this fraction of the room. */
    public static final float FIT_SLACK = 0.97f;
    /** Above this font scale the ended-session banner stacks its buttons under the message (360 dp at 2.0×). */
    public static final float BANNER_STACK_FROM = 1.15f;

    /** The scale a chrome label uses: the font scale, capped at {@code max} (a smaller system scale is kept). */
    public static float capped(float fontScale, float max) {
        if (!(fontScale > 0f) || Float.isInfinite(fontScale)) return 1f;
        return Math.min(fontScale, max);
    }

    /** Size in dp of a label specified as {@code sp} under {@code fontScale}, capped at {@code max}. */
    public static float cappedDp(float sp, float fontScale, float max) {
        return sp * capped(fontScale, max);
    }

    /**
     * Shrink-to-fit: the text size at which a label that measures {@code measured} wide at {@code size} fits
     * {@code maxWidth} (width scales linearly with the size), never below {@code minSize}; {@code size} if it fits.
     */
    public static float fit(float size, float measured, float maxWidth, float minSize) {
        if (!(measured > maxWidth) || !(maxWidth > 0f)) return size;
        // aim 3 % under the room: measured widths aren't exactly linear in the size (hinting), and a label that came
        // out a hair too wide would fall back to truncation
        float s = size * maxWidth * FIT_SLACK / measured;
        return Math.max(Math.min(s, size), Math.min(minSize, size));
    }

    /**
     * 1.1 fix48b (review-ux-vc45 UX45-1): whether the find bar takes two rows: one row can't give the field {@code fieldMin}
     * (its hint, at least 120 dp) next to the widest count and the fixed controls (Aa ↑ ↓ ✕) in {@code inner} px. Measured
     * room, not the font scale. Not measured yet ({@code inner} ≤ 0) → one row (re-decided on the first real measure).
     */
    public static boolean stackSearchBar(float inner, float fixed, float widestCount, float fieldMin) {
        if (!(inner > 0f)) return false;
        return inner - fixed - widestCount < fieldMin;
    }

    /**
     * 1.1 fix48b (UX45-1): a query without hits shows the compact 「0 / 0」 on the one-row bar (the tight case), the words
     * "No matches" on the two-row bar; TalkBack hears "No matches" either way.
     */
    public static boolean compactNoMatches(boolean stacked) {
        return !stacked;
    }

    /**
     * 1.1 fix49 (review-ux-vc45b UX45B-1): whether the find bar moves its controls: not arranged yet, or the row decision
     * flipped. Same decision → no hierarchy change at all (so nothing loses focus on a re-measure).
     */
    public static boolean searchBarRearrange(boolean arranged, boolean stacked, boolean want) {
        return !arranged || stacked != want;
    }

    /** fix49 (UX45B-1): {@link #searchKeyRoute}: the key goes on to the terminal as before. */
    public static final int SEARCH_KEY_PASS = 0;
    /** fix49 (UX45B-1): the key never reaches the session; the find field takes focus (and the keyboard) instead. */
    public static final int SEARCH_KEY_TO_FIELD = 1;

    /**
     * 1.1 fix49 (UX45B-1) key guard: a key or IME character that reaches the terminal while the find bar is open and the
     * user hasn't chosen the terminal since (a tap on it, a key-bar key or chip, the keyboard button: {@code terminalChosen})
     * is a stray — focus fell off the field — so it goes to the field, never to the shell. System keys (Back, volume) always
     * pass, so Back still closes the bar / leaves.
     */
    public static int searchKeyRoute(boolean searchOpen, boolean terminalChosen, boolean systemKey) {
        if (!searchOpen || terminalChosen || systemKey) return SEARCH_KEY_PASS;
        return SEARCH_KEY_TO_FIELD;
    }

    /** fix49 (UX45B-1): whether a redirected code point is typed into the find field (printable, single line), else dropped. */
    public static boolean searchFieldTakes(int codePoint, boolean ctrlOrAlt) {
        if (ctrlOrAlt) return false;
        return codePoint >= 0x20 && codePoint != 0x7F && Character.isValidCodePoint(codePoint)
            && Character.getType(codePoint) != Character.CONTROL;
    }

    /** Whether the banner stacks its buttons under the message at this font scale. */
    public static boolean stackBanner(float fontScale) {
        return fontScale > BANNER_STACK_FROM;
    }

    /**
     * Accessibility join (P-2): non-empty parts joined with the app's cl_a11y_join (EN ", ", zh-TW 「，」), so a zh
     * description never mixes in an ASCII comma.
     */
    public static String join(String sep, String... parts) {
        StringBuilder sb = new StringBuilder();
        for (String p : parts) {
            if (p == null || p.isEmpty()) continue;
            if (sb.length() > 0) sb.append(sep);
            sb.append(p);
        }
        return sb.toString();
    }
}

package com.lulabs.consolu.term;

import android.content.Context;
import android.content.res.Resources;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.util.TypedValue;

/**
 * Lu Labs (Consolu): resource lookups by NAME with built-in fallbacks, so the terminal package needs no R class and
 * keeps working (with the mock's look) even if a resource is renamed. Names used here are checked against res/ by
 * tools/term_res_check.sh.
 */
public final class TermRes {

    private TermRes() {
    }

    private static int id(Context c, String name, String type) {
        try {
            return c.getResources().getIdentifier(name, type, c.getPackageName());
        } catch (RuntimeException e) {
            return 0;
        }
    }

    public static int color(Context c, String name, int fallback) {
        int id = id(c, name, "color");
        if (id == 0) return fallback;
        try {
            return c.getColor(id);
        } catch (Resources.NotFoundException e) {
            return fallback;
        }
    }

    public static String string(Context c, String name, String fallback) {
        int id = id(c, name, "string");
        if (id == 0) return fallback;
        try {
            return c.getString(id);
        } catch (Resources.NotFoundException e) {
            return fallback;
        }
    }

    /** String with format args (String.format semantics of Context.getString). */
    public static String string(Context c, String name, String fallbackFormat, Object... args) {
        int id = id(c, name, "string");
        if (id != 0) {
            try {
                return c.getString(id, args);
            } catch (RuntimeException ignored) {
            }
        }
        return String.format(java.util.Locale.getDefault(), fallbackFormat, args);
    }

    /** A mutable copy of a drawable, or null if it doesn't exist. */
    public static Drawable drawable(Context c, String name) {
        int id = id(c, name, "drawable");
        if (id == 0) return null;
        try {
            Drawable d = c.getDrawable(id);
            return d == null ? null : d.mutate();
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** A font from res/font, or null if missing / unreadable. */
    public static Typeface font(Context c, String name) {
        int id = id(c, name, "font");
        if (id == 0) return null;
        try {
            return c.getResources().getFont(id);
        } catch (RuntimeException e) {
            return null;
        }
    }

    public static float dp(Context c, float v) {
        return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, c.getResources().getDisplayMetrics());
    }

    public static int dpi(Context c, float v) {
        return Math.round(dp(c, v));
    }

    public static float sp(Context c, float v) {
        return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, v, c.getResources().getDisplayMetrics());
    }

    /**
     * Lu Labs 1.0 (term10, P-1): pixel size of the terminal font for the user's terminal font setting (pinch / Settings,
     * stored as "sp"). Density only: neither the system font scale nor the app's Text size multiply it, so the column
     * count stays what the user chose (at font scale 1.0 this is exactly the old sp size).
     */
    public static int terminalTextPx(Context c, float size) {
        return Math.max(1, Math.round(dp(c, size)));
    }

    /** 1.0 term10: the effective font scale of this context (system scale, raised by the app's Text size). */
    public static float fontScale(Context c) {
        float fs = c.getResources().getConfiguration().fontScale;
        return fs > 0f ? fs : 1f;
    }

    /** 1.0 term10 (P-1): pixel size of a chrome label of {@code sp}, following the font scale up to {@code max}. */
    public static float cappedSpPx(Context c, float sp, float max) {
        return dp(c, TermTextScale.cappedDp(sp, fontScale(c), max));
    }

    /** 1.0 term10 (P-2): accessibility text parts joined with cl_a11y_join (EN ", ", zh-TW 「，」). */
    public static String a11yJoin(Context c, String... parts) {
        return TermTextScale.join(string(c, "cl_a11y_join", ", "), parts);
    }
}

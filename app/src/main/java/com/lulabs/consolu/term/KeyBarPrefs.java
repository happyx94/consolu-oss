package com.lulabs.consolu.term;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * Lu Labs (Consolu, ux-fix M2): key bar preferences owned by the terminal (the app's Settings model keeps the key
 * list; this file keeps how the bar is drawn). {@code compact} = arrows as one D-pad key so the bar fits one row.
 * Default off (two rows on portrait phones). Open key bars follow changes live (TermKeyBar listens).
 */
public final class KeyBarPrefs {
    static final String FILE = "consolu_term_keybar";
    public static final String KEY_COMPACT = "compact";

    private KeyBarPrefs() {
    }

    static SharedPreferences prefs(Context c) {
        return c.getApplicationContext().getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }

    public static boolean isCompact(Context c) {
        return prefs(c).getBoolean(KEY_COMPACT, false);
    }

    public static void setCompact(Context c, boolean compact) {
        prefs(c).edit().putBoolean(KEY_COMPACT, compact).apply();
    }
}

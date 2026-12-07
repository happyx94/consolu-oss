package com.lulabs.consolu.term;

import android.content.ComponentCallbacks2;
import android.content.Context;
import android.content.res.Configuration;
import android.util.Log;

/**
 * Lu Labs (Consolu 1.1, term11, SEC39-1): forwards the system's memory-pressure callbacks to {@link TermSessions#trim}.
 * <p>
 * Registered once per process on the APPLICATION context ({@link Context#registerComponentCallbacks}), the first time a
 * {@link TerminalScreen} is created: the app has no Application subclass (and the manifest isn't the terminal lane's), and
 * an application-context registration receives onTrimMemory for the whole process, including while no activity exists
 * (sessions live on in the foreground service). Main thread. Logs counts only, never terminal text.
 */
final class TermMemory implements ComponentCallbacks2 {

    static final String LOG_TAG = "ConsoluTerm";
    private static boolean sInstalled;

    private TermMemory() {
    }

    static void install(Context c) {
        if (sInstalled || c == null) return;
        Context app = c.getApplicationContext();
        if (app == null) return;
        app.registerComponentCallbacks(new TermMemory());
        sInstalled = true;
    }

    @Override
    public void onTrimMemory(int level) {
        int dropped = TermSessions.trim(level);
        Log.i(LOG_TAG, "trim_memory level=" + level + " dropped_rows=" + dropped + " sessions=" + TermSessions.size());
    }

    @Override
    public void onLowMemory() {
        onTrimMemory(TRIM_MEMORY_COMPLETE);
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
    }
}

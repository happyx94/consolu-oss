package com.lulabs.consolu.term;

import android.app.Activity;
import android.content.Context;
import android.view.View;

import com.lulabs.consolu.ui.port.Backend;
import com.lulabs.consolu.ui.port.TerminalScreens;
import com.termux.terminal.TerminalSession;

/**
 * Lu Labs (Consolu): installs lane term's Terminal screen into lane ui's port ({@code ui/port/Ports.kt}
 * {@code TerminalScreens} / {@code TerminalScreen}). Found by name from {@code Backend.init} (kept by tools/ui_keep.pro:
 * {@code public static INSTANCE} + {@code public void bind(Context)}). Java (term/** stays Java); compiled by the app
 * build with ui's Kotlin classes; tools/term_build.sh compile-checks it against test/jvm/term/stub-ui.
 *
 * <p>One port screen per app session, as ui's port asks. {@link #view} of each is a {@link TerminalScreen}, so the
 * workspace may cast it for the full API ({@code setHost} for font-size / URL / paste callbacks, {@code setKeyBarLayout},
 * {@code setPalette}, {@code setImePolicy}, {@code setTabsVisible}). The terminal session itself lives in
 * {@link TermSessions} so it survives the activity, and a second screen never adds a second reader.
 */
public final class UiBinding {

    public static final UiBinding INSTANCE = new UiBinding();

    private UiBinding() {
    }

    public void bind(Context ctx) {
        Backend.INSTANCE.setTerminals(new Screens());
    }

    static final class Screens implements TerminalScreens {
        @Override
        public boolean getAvailable() {
            return true;
        }

        @Override
        public com.lulabs.consolu.ui.port.TerminalScreen create(Activity act, String sessionId) {
            return new PortScreen(act, sessionId);
        }
    }

    /** ui's per-session TerminalScreen port backed by term's TerminalScreen view. */
    static final class PortScreen implements com.lulabs.consolu.ui.port.TerminalScreen {
        private final TerminalScreen mScreen;
        private final String mId;
        private boolean mRetained;
        private boolean mDestroyed;

        PortScreen(Activity act, String sessionId) {
            mId = sessionId;
            mScreen = new TerminalScreen(act);
            mScreen.setTabsVisible(false);        // the workspace owns session switching (one port screen per session)
            mScreen.setExitBannerEnabled(false);  // ...and draws the reconnect / ended state around the screen
            TerminalSession live = TermSessions.peek(sessionId);
            if (live != null && live.getExit() == null) show(live); // back to a live session: same screen + scrollback
        }

        private void show(TerminalSession session) {
            if (!mRetained) {
                TermSessions.retain(mId);
                mRetained = true;
            }
            mScreen.addSession(mId, "", session, TermSessions.history(mId));
            mScreen.setSessionStatus(mId, null);
        }

        @Override
        public View getView() {
            return mScreen;
        }

        @Override
        public void attach(TerminalTransport transport) {
            if (mDestroyed || transport == null) return;
            TerminalSession s = TermSessions.obtain(mId, transport);
            if (mScreen.getSession(mId) != s) show(s);
        }

        @Override
        public void detach() {
            // Keep the session on screen (scrollback stays readable); the workspace shows reconnecting / ended.
            if (mScreen.getSession(mId) != null) mScreen.setSessionStatus(mId, TermSessionTabs.Status.DISCONNECTED);
        }

        @Override
        public void requestFocus() {
            mScreen.getTerminalView().requestFocus();
        }

        @Override
        public void setFontSizeSp(float sp) {
            mScreen.setFontSizeSp(sp);
        }

        @Override
        public void destroy() {
            if (mDestroyed) return;
            mDestroyed = true;
            mScreen.removeSession(mId); // the session keeps running in TermSessions; its own client is restored
            if (mRetained) TermSessions.release(mId);
            mRetained = false;
        }
    }
}

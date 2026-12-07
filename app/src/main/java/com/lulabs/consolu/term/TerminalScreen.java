package com.lulabs.consolu.term;

import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipDescription;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.res.Configuration;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.PersistableBundle;
import android.os.SystemClock;
import android.text.InputType;
import android.text.TextUtils;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.WindowInsets;
import android.view.inputmethod.InputMethodManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.termux.terminal.KeyHandler;
import com.termux.terminal.TerminalBuffer;
import com.termux.terminal.TerminalEmulator;
import com.termux.terminal.TerminalSession;
import com.termux.terminal.TerminalSessionClient;
import com.termux.view.TerminalView;
import com.termux.view.TerminalViewClient;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;

/**
 * Lu Labs (Consolu): the Terminal screen body (DESIGN.md §3 item 2, mock 03) as one reusable view, framework only:
 * <pre>
 *   [ session chips  ● web-1 · bash   ● home-server    (+) ]   TermSessionTabs
 *   [ terminal (JetBrains Mono, dark/light palette)        ]   TerminalView + composing overlay + exit banner
 *   [ suggestion chips  ⟲ htop  ⌘ restart nginx …      ⌨ ]   TermSuggestionRow
 *   [ esc   /    -    |    ↑    ~                         ]   TermKeyBar: two rows on a portrait phone (every key
 *   [ tab  ctrl  alt  ←    ↓    →                         ]   >= 48 dp); one row in landscape / on tablets / in
 * </pre>                                                         the Settings "compact" mode (arrows = one D-pad key)
 * The app bar (back, host name, latency, Files, overflow) belongs to the host (lane ui). Sessions are owned by the host
 * (the background service): create them with {@link #createSession}, then {@link #addSession}. The key bar must ride on
 * top of the keyboard: in an edge-to-edge window (Consolu's, targetSdk 36) adjustResize does nothing, so the host pads
 * a parent for {@code WindowInsets.Type.ime()} (WorkspaceActivity does, ux-fix BUG-04); this view then shrinks and the
 * TerminalView's size change resizes the emulator and the remote PTY.
 * <p>
 * 1.1 (term11): find in scrollback ({@link #openSearch}: {@link TermSearchBar} over the terminal, {@link TermSearch}
 * on the device only, highlights via the view's CellMarks) and the app-wide scrollback budget / memory trims
 * ({@link TermSessions}, {@link ScrollbackBudget}, {@link TermMemory}).
 */
public final class TerminalScreen extends LinearLayout {

    /** Callbacks to the hosting activity / fragment. {@link SimpleHost} has no-op defaults. */
    public interface Host {
        void onSessionSelected(String id);

        /** "+" chip: open the host picker / new-session sheet. */
        void onNewSessionRequested(View anchor);

        /** Long-press on a session chip: rename / duplicate / close menu. */
        void onSessionMenuRequested(String id, View anchor);

        /** Reconnect / Restart on the exit banner. */
        void onReconnectRequested(String id);

        /** Close on the exit banner. The host decides and then calls {@link #removeSession}. */
        void onCloseSessionRequested(String id);

        void onSessionFinished(String id, TerminalExit exit);

        void onTitleChanged(String id, String title);

        /** OSC 7: the remote shell's working directory changed ("Show in Files"). host may be null. */
        void onWorkingDirectoryChanged(String id, String path, String host);

        /** Pinch-zoom or Ctrl+Shift+=/- changed the font size: persist it. */
        void onFontSizeChanged(float sp);

        /** Return true if handled; false = the screen opens it with ACTION_VIEW. */
        boolean onOpenUrl(String url);

        /**
         * Not called: since 1.1 (term11) the selection toolbar's Search opens the screen's own find bar
         * ({@link #openSearch}); hosts open it from their menus with {@link #openSearch} and follow it with
         * {@link #setSearchListener}. Kept so existing hosts compile.
         */
        void onSearchRequested(String selectedText);

        /**
         * About to paste {@code text}. Return true to take over (e.g. confirm a multi-line paste) and call
         * {@code paste.run()} later; false = paste now.
         */
        boolean onConfirmPaste(String text, Runnable paste);

        void onBell(String id);

        /** 0.4 (net04, ui04-power R1): the key bar's Snippets key ({@code snip}) was tapped. Default: nothing. */
        default void onSnippetsRequested() {
        }

        /**
         * ux04fix (sec-0.4 SN-5): a user snippet's suggestion chip was long-pressed — open that snippet's sheet with its
         * preview. Nothing has been typed. Default: nothing.
         */
        default void onSnippetChipHeld(String snippetId) {
        }
    }

    /** No-op {@link Host}. */
    public static class SimpleHost implements Host {
        @Override public void onSessionSelected(String id) { }
        @Override public void onNewSessionRequested(View anchor) { }
        @Override public void onSessionMenuRequested(String id, View anchor) { }
        @Override public void onReconnectRequested(String id) { }
        @Override public void onCloseSessionRequested(String id) { }
        @Override public void onSessionFinished(String id, TerminalExit exit) { }
        @Override public void onTitleChanged(String id, String title) { }
        @Override public void onWorkingDirectoryChanged(String id, String path, String host) { }
        @Override public void onFontSizeChanged(float sp) { }
        @Override public boolean onOpenUrl(String url) { return false; }
        @Override public void onSearchRequested(String selectedText) { }
        @Override public boolean onConfirmPaste(String text, Runnable paste) { return false; }
        @Override public void onBell(String id) { }
    }

    /** IME policies ({@link #setImePolicy}). */
    public static final int IME_RAW = 0;              // TYPE_NULL like Termux: no autocorrect, no suggestions (default)
    public static final int IME_TEXT = 1;             // text field without suggestions: for IMEs that won't compose CJK under TYPE_NULL
    public static final int IME_VISIBLE_PASSWORD = 2; // Termux's Samsung-keyboard workaround (Latin keyboards only)

    public static final float DEFAULT_FONT_SP = 12.6f;   // mock 03
    public static final float MIN_FONT_SP = 7f, MAX_FONT_SP = 32f;
    /** Mock line-height 1.5 em over JetBrains Mono's natural 1.32 em line. */
    public static final float DEFAULT_LINE_HEIGHT = 1.14f;
    /**
     * Rows a session keeps (screen + scrollback, Termux semantics). 1.0 term10 (P-3): 10,000 (was 5,000) so a 10,000-row
     * scrollback fling exists at all. Rows are allocated only as output reaches them (resize no longer allocates them
     * eagerly); a full buffer is ~940 B/row at 80 columns (9.1 MB) and ~2,260 B/row at 200 (21.7 MB), measured by
     * test/jvm/term10 FloodBenchTest.
     */
    public static final int DEFAULT_TRANSCRIPT_ROWS = 10000;

    /** Create a stream-backed session for {@link #addSession}; {@code backgroundClient} may be null. */
    public static TerminalSession createSession(TerminalTransport transport, int transcriptRows, TerminalSessionClient backgroundClient) {
        return new TerminalSession(transport, transcriptRows > 0 ? transcriptRows : DEFAULT_TRANSCRIPT_ROWS,
            backgroundClient != null ? backgroundClient : new BaseSessionClient());
    }

    // ------------------------------------------------------------------ per-session state

    static final class Entry {
        final String id;
        String label;
        final TerminalSession session;
        CommandHistory history;
        TerminalSessionClient ownerClient;
        final SuggestionEngine.State state = new SuggestionEngine.State();
        TermSessionTabs.Status statusOverride;
        boolean attention;

        Entry(String id, String label, TerminalSession session, CommandHistory history) {
            this.id = id;
            this.label = label;
            this.session = session;
            this.history = history;
        }
    }

    private final List<Entry> mEntries = new ArrayList<>();
    private Entry mCurrent;

    /**
     * 0.3 (lane conn03, RC12-X03 / RC11-R03): sessions whose typing is held ({@link #setHoldInput}: the host's session is
     * RECONNECTING) and their {@link HeldKeys}, by session id. The held keys outlive the session's TerminalSession swap on
     * reconnect (removeSession + addSession of the same id); {@link #discardHeld} drops them.
     */
    private final HashSet<String> mHoldIds = new HashSet<>();
    private final HashMap<String, HeldKeys> mHeld = new HashMap<>();
    private HeldKeysListener mHeldListener;

    /** 0.3 (conn03): told whenever a session's held keys change (count 0 = nothing held). UI thread. */
    public interface HeldKeysListener {
        void onHeldKeysChanged(String sessionId, int count);
    }
    private Host mHost = new SimpleHost();

    // ------------------------------------------------------------------ views

    private TermTheme mTheme;
    private final TermSessionTabs mTabs;
    private final TermFrame mFrame;
    private final TerminalView mTerminalView;
    private final TextView mComposing;
    private boolean mBannerEnabled = true;
    private final LinearLayout mBanner;
    private final TextView mBannerText;
    private final TextView mBannerPrimary;
    private final TextView mBannerClose;
    private final TermSuggestionRow mSuggestions;
    private final TermKeyBar mKeyBar;
    /** F4-NIT-7: see {@link #setChromeFocusable}. */
    private boolean mChromeFocusable;
    /** 1.1 (term11): find in scrollback. The bar sits at the top of {@link #mFrame}; null search = closed. */
    private final TermSearchBar mSearchBar;
    private final TermSearch mSearch = new TermSearch();
    private boolean mSearchOpen;
    /**
     * fix49 (review-ux-vc45b UX45B-1): since the find bar opened (or its field last took focus), the user chose the terminal
     * (a tap on it, a key-bar key / chip, the keyboard button), so keys reaching it are meant for the shell. False = a key
     * reaching the terminal while the bar is open is a stray and goes to the field ({@link TermTextScale#searchKeyRoute}).
     */
    private boolean mSearchTerminalChosen;
    /** 1.2 term12 (ux-vc45c N3): key-bar text is the terminal's labelled keys: it reaches the shell even with the field focused. */
    private boolean mKeyBarText;
    /** 1.2 term12 (ux-vc45c N5): the stray key came from a physical keyboard (no soft keyboard pops up for it). */
    private boolean mStrayHw;
    /** 1.2.2 fix55 (DC-2 diagnosis): where the field's last focus loss came from (logged once per open if nobody chose it). */
    private Throwable mSearchLossStack;
    /** 1.2.2 fix55: the unchosen-loss line was logged for this bar opening. */
    private boolean mSearchLossLogged;
    /** 1.2.5 fix58 (C37 gap): the key bar's step-aside was said once (TalkBack) for this search. */
    private boolean mSearchKeysSaid;
    /** 1.2.2 fix55 (DC-2): key codes whose DOWN strayed to the query before the IME (their UP is swallowed too). */
    private final android.util.SparseBooleanArray mStrayPreImeDown = new android.util.SparseBooleanArray();
    /**
     * 1.2 term12 (E46-1); 1.2.1 fix54 (E46-1 / DC-5, E47-3): what steps aside while the bar is open
     * ({@link TermSearchRules#roomPlan}: tabs + suggestions, the key bar, or the bar itself) and the heights it hid.
     */
    private int mSearchRoom;
    /** 1.2.3 fix56: the bar's last non-zero cover (px) and the guard's 56 dp floor (px, cached). */
    private int mSearchCoverPx, mGuardMinPx;
    private int mSearchChromePx, mSearchKeysPx;
    private static final String FIND_TAG = "ConsoluFind";
    /** 1.2 term12 (UX45-10): the "older output trimmed" notice (outside the terminal buffer) and its burst rule. */
    private final TextView mTrimNotice;
    private final TermSearchRules.TrimNotice mTrimBurst = new TermSearchRules.TrimNotice();
    private final Runnable mTrimNoticeHide = new Runnable() {
        @Override
        public void run() {
            mTrimNotice.animate().alpha(0f).setDuration(200).withEndAction(new Runnable() {
                @Override
                public void run() {
                    mTrimNotice.setVisibility(GONE);
                }
            }).start();
        }
    };
    /** 1.2 term12 (UX45-10): how long the trim notice stays (ms). */
    static final long TRIM_NOTICE_MS = 4000;
    private SearchListener mSearchListener;
    /** Live output while searching: first unrefreshed change (uptime ms; 0 = none). */
    private long mSearchDirtySince;
    /** Debounce of a typed query (ms) and of live-output refreshes (trailing / at least every MAX ms). */
    static final long SEARCH_TYPE_DEBOUNCE_MS = 150, SEARCH_LIVE_DEBOUNCE_MS = 350, SEARCH_LIVE_MAX_MS = 1500;
    /**
     * fix48b (review-ux-vc45 UX45-7): a typed query's result is announced only after typing has paused this long (ms), not
     * after every 150 ms pause between keys; ↑ / ↓ / Enter and the Aa toggle still announce at once.
     */
    static final long SEARCH_ANNOUNCE_IDLE_MS = 700;
    /** sec-0.4 SN-8 (vc29): which held keys' repeats may reach the shell. */
    private final HeldKeyGuard mHeldKeys = new HeldKeyGuard();

    private final Typeface mMono, mMonoBold;
    private float mFontSp = DEFAULT_FONT_SP;
    private float mLineHeight = DEFAULT_LINE_HEIGHT;
    private int mImePolicy = IME_RAW;
    private boolean mBackIsEscape;
    private boolean mSuggestionsEnabled = true;

    /** Lu Labs RC3-05: the host lays a banner over the suggestion row (reconnecting); the row keeps its height, hidden. */
    private boolean mSuggestionsCovered;
    private boolean mTabsWanted = true;
    private boolean mImeVisible;
    private boolean mAttached;
    private List<SuggestionEngine.Suggestion> mSnippets = new ArrayList<>();
    private long mLastBellAt;
    private boolean mBellHaptic = true;

    /**
     * fix9-bind (RC7-E02): the host's selected session ({@link #setInputTarget}); input reaches {@link #mCurrent} only
     * while it is that one ({@link InputGate}). Never set = follow mode (term/UiBinding): the current session takes input.
     */
    private boolean mTargetSet;
    private String mTargetId;
    /** The gate state last applied to the views ({@link #applyInputGate}); the constructor closes it (no session yet). */
    private boolean mInputOpen = true;
    /** Inputs dropped since the gate last closed (diagnostics only). */
    private int mDropped;

    public TerminalScreen(Context c) {
        this(c, TermPalette.DARK);
    }

    public TerminalScreen(Context c, TermPalette palette) {
        super(c);
        setOrientation(VERTICAL);
        mTheme = TermTheme.load(c, palette);
        mTheme.applyTo(null);
        Typeface mono = TermRes.font(c, "jetbrains_mono_regular");
        Typeface monoBold = TermRes.font(c, "jetbrains_mono_bold");
        mMono = mono != null ? mono : Typeface.MONOSPACE;
        mMonoBold = monoBold != null ? monoBold : (mono != null ? null : Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));

        mTabs = new TermSessionTabs(c, mTheme);
        mTabs.setListener(new TermSessionTabs.Listener() {
            @Override
            public void onTabSelected(String id) {
                selectSession(id);
                mHost.onSessionSelected(id);
            }

            @Override
            public void onTabLongPress(String id, View anchor) {
                mHost.onSessionMenuRequested(id, anchor);
            }

            @Override
            public void onAddTab(View anchor) {
                mHost.onNewSessionRequested(anchor);
            }
        });
        addView(mTabs, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        mFrame = new TermFrame(c);
        mTerminalView = new TerminalView(c, null);
        // fix48b (review-ux-vc45 UX45-11): rotation / split screen change the columns (the buffer reflows, the old results
        // stop matching it): with the bar open, search again so the highlights come back without waiting for output.
        mTerminalView.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if (mSearchOpen && (r - l != or - ol || b - t != ob - ot)) scheduleSearchRefresh();
        });
        mTerminalView.setFocusable(true);
        mTerminalView.setFocusableInTouchMode(true);
        mTerminalView.setTerminalViewClient(mViewClient);
        mTerminalView.setTypefaces(mMono, mMonoBold, null);
        mTerminalView.setLineHeightMultiplier(mLineHeight);
        mTerminalView.setTextSize(TermRes.terminalTextPx(c, mFontSp)); // 1.0 term10: not scaled by Text size
        mTerminalView.setTerminalCursorBlinkerRate(0);
        mTerminalView.setSelectionHandleColor(mTheme.accent);
        // Lu Labs (ux-fix M1): Copy / Paste only. The old third "Search" action led nowhere in 0.1; with no extra
        // listener the vendored controller still adds a "More…" overflow item (a dead context menu), which
        // TermFrame.startActionModeForChild strips (SelectionMenu.strip).
        // 1.1 term11 (UX10-18): the third action is Search again, now real: it opens the find bar with the selection.
        mTerminalView.setTextSelectionActions(TermRes.string(c, "term_copy", "Copy"), TermRes.string(c, "term_paste", "Paste"),
            TermRes.string(c, "p11t_select_search", "Search"), new TerminalView.SelectionActionListener() {
                @Override
                public void onSelectionAction(String selectedText) {
                    openSearchFromSelection(selectedText);
                }
            });
        mTerminalView.setComposingTextListener(new TerminalView.ComposingTextListener() {
            @Override
            public void onComposingTextChanged(CharSequence composing) {
                showComposing(composing);
            }
        });
        mTerminalView.setContentDescription(TermRes.string(c, "term_a11y_terminal", "Terminal"));
        // 1.0 term10b (ux-1.0a UX10-2): while scrolled back the a11y text is the rows on screen, led by this state.
        mTerminalView.setScrolledBackA11yText(TermRes.string(c, "p10m_term_a11y_scrolled_one", "Scrolled back 1 line"),
            TermRes.string(c, "p10m_term_a11y_scrolled", "Scrolled back %1$d lines"), TermRes.string(c, "cl_a11y_join", ", "));
        applyImePolicy();
        FrameLayout.LayoutParams tvl = new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT);
        tvl.leftMargin = TermRes.dpi(c, 12);
        tvl.rightMargin = TermRes.dpi(c, 12);
        tvl.topMargin = TermRes.dpi(c, 6);
        mFrame.addView(mTerminalView, tvl);

        mComposing = new TextView(c);
        mComposing.setTypeface(mMono);
        mComposing.setSingleLine(true);
        mComposing.setIncludeFontPadding(false);
        mComposing.setVisibility(GONE);
        mComposing.setPaintFlags(mComposing.getPaintFlags() | Paint.UNDERLINE_TEXT_FLAG);
        mComposing.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        mFrame.addView(mComposing, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT));

        mBanner = new LinearLayout(c);
        mBanner.setOrientation(HORIZONTAL);
        mBanner.setGravity(Gravity.CENTER_VERTICAL);
        mBanner.setPadding(TermRes.dpi(c, 14), TermRes.dpi(c, 10), TermRes.dpi(c, 10), TermRes.dpi(c, 10));
        mBannerText = new TextView(c);
        mBannerText.setTextSize(13.5f);
        mBannerText.setEllipsize(TextUtils.TruncateAt.END);
        mBannerClose = bannerButton(c, false);
        mBannerPrimary = bannerButton(c, true);
        // 1.0 term10 (P-1): buttons are 48 dp targets (the 36 dp pill is an inset background, applyTheme); above
        // 1.15x font scale the buttons go on their own row under the message, so neither squeezes the other at 360 dp.
        LayoutParams bl = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        bl.leftMargin = TermRes.dpi(c, 8);
        LayoutParams bl2 = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        bl2.leftMargin = TermRes.dpi(c, 8);
        if (TermTextScale.stackBanner(TermRes.fontScale(c))) {
            mBanner.setOrientation(VERTICAL);
            mBanner.setGravity(Gravity.NO_GRAVITY);
            mBannerText.setMaxLines(4);
            mBanner.addView(mBannerText, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
            LinearLayout row = new LinearLayout(c);
            row.setOrientation(HORIZONTAL);
            row.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
            row.addView(mBannerClose, bl);
            row.addView(mBannerPrimary, bl2);
            LayoutParams rl = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
            rl.topMargin = TermRes.dpi(c, 4);
            mBanner.addView(row, rl);
        } else {
            mBannerText.setMaxLines(2);
            mBanner.addView(mBannerText, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));
            mBanner.addView(mBannerClose, bl);
            mBanner.addView(mBannerPrimary, bl2);
        }
        mBanner.setVisibility(GONE);
        mBannerPrimary.setOnClickListener(new OnClickListener() {
            @Override
            public void onClick(View v) {
                if (mCurrent != null) mHost.onReconnectRequested(mCurrent.id);
            }
        });
        mBannerClose.setOnClickListener(new OnClickListener() {
            @Override
            public void onClick(View v) {
                if (mCurrent != null) mHost.onCloseSessionRequested(mCurrent.id);
            }
        });
        FrameLayout.LayoutParams bfl = new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM);
        int m = TermRes.dpi(c, 12);
        bfl.setMargins(m, m, m, m);
        mFrame.addView(mBanner, bfl);

        mSearchBar = new TermSearchBar(c, mTheme);
        mSearch.setDarkPalette(mTheme.palette.dark);
        mSearch.setColors(mTheme.searchColors()); // 1.2 term12 (UX45-9)
        mSearchBar.setListener(new TermSearchBar.Listener() {
            @Override
            public void onQueryChanged(String query) {
                removeCallbacks(mSearchTyped);
                removeCallbacks(mSearchAnnounce);
                postDelayed(mSearchTyped, SEARCH_TYPE_DEBOUNCE_MS);
            }

            @Override
            public void onStep(int dir) {
                removeCallbacks(mSearchAnnounce);
                stepSearch(dir);
            }

            @Override
            public void onCaseToggled(boolean caseSensitive) {
                removeCallbacks(mSearchAnnounce);
                if (mSearch.setCaseSensitive(caseSensitive)) runSearch(true);
            }

            @Override
            public void onCloseRequested() {
                closeSearch();
            }

            @Override
            public void onFieldFocused() {
                mSearchTerminalChosen = false; // fix49 (UX45B-1): typing belongs to the bar again
                if (mSearchOpen) post(mSearchRoomCheck); // 1.2.1 fix54: the field is the input again (key bar may step aside)
            }

            @Override
            public void onFieldFocusLost() {
                // 1.2.1 fix54 (DC-2): vc47 dumps showed the terminal focused while typed text still went to the query; a
                // focus move nobody chose is logged with its caller (device diagnosis) and undone after this message.
                // 1.2.1 C34 (rev-vc48 R48-1): no log here (every terminal tap passes through before it is marked chosen);
                // the refocus runnable logs once, and only when it really takes focus back.
                if (!mSearchOpen || mSearchTerminalChosen) return;
                // 1.2.2 fix55 (DC-2 diagnosis): the caller of this focus move, kept (not logged) until the refocus
                // runnable knows whether nobody chose it (a terminal tap marks itself chosen before that runs)
                mSearchLossStack = lossCaller();
                removeCallbacks(mSearchRefocus);
                post(mSearchRefocus);
            }
        });
        mSearchBar.setVisibility(GONE);
        FrameLayout.LayoutParams sfl = new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP);
        int sm = TermRes.dpi(c, 8);
        sfl.setMargins(sm, sm, sm, 0);
        mFrame.addView(mSearchBar, sfl);
        // 1.2 term12 (UX45-10): a scrollback trim says so once per burst: one muted line over the top of the terminal (never
        // written into its buffer), plus a TalkBack announcement; gone after TRIM_NOTICE_MS.
        mTrimNotice = new TextView(c);
        mTrimNotice.setText(TermRes.string(c, "p12t_trim_notice", "Older output trimmed to save memory"));
        mTrimNotice.setTextSize(TypedValue.COMPLEX_UNIT_PX, TermRes.cappedSpPx(c, 13f, TermTextScale.CHIP_MAX));
        mTrimNotice.setGravity(Gravity.CENTER);
        mTrimNotice.setMaxLines(3);
        mTrimNotice.setBreakStrategy(android.text.Layout.BREAK_STRATEGY_HIGH_QUALITY);
        int tp = TermRes.dpi(c, 12), tpv = TermRes.dpi(c, 8);
        mTrimNotice.setPadding(tp, tpv, tp, tpv);
        mTrimNotice.setMinHeight(TermRes.dpi(c, 36));
        mTrimNotice.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO); // announced, not a focus stop
        mTrimNotice.setVisibility(GONE);
        FrameLayout.LayoutParams nfl = new FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        int nm = TermRes.dpi(c, 12);
        nfl.setMargins(nm, nm, nm, 0);
        mFrame.addView(mTrimNotice, nfl);
        styleTrimNotice();
        // 1.2 term12 (E46-1): the room under the open bar is re-checked whenever the terminal's frame changes size
        mFrame.addOnLayoutChangeListener(new OnLayoutChangeListener() {
            @Override
            public void onLayoutChange(View v, int l, int t, int r, int b, int ol, int ot, int or, int ob) {
                if (mSearchOpen && (b - t != ob - ot || r - l != or - ol)) post(mSearchRoomCheck);
            }
        });
        addView(mFrame, new LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f));
        TermMemory.install(c); // term11: onTrimMemory → TermSessions.trim (app context, registered once)

        mSuggestions = new TermSuggestionRow(c, mTheme);
        mSuggestions.setListener(new TermSuggestionRow.Listener() {
            @Override
            public void onSuggestion(SuggestionEngine.Suggestion s, boolean run) {
                // sec-0.4 SN-5: a long-press (run) on a user snippet's chip opens its preview sheet; nothing is typed.
                if (run && SuggestionEngine.holdAction(s) == SuggestionEngine.Hold.PREVIEW) {
                    if (inputOpen() && mCurrent != null && mCurrent.session.isRunning()) mHost.onSnippetChipHeld(s.id);
                    return;
                }
                // sec-0.4 SN-6 (vc27): a built-in chip whose label doesn't show the whole command only types it on a long-press.
                if (run && SuggestionEngine.holdAction(s) == SuggestionEngine.Hold.TYPE) run = false;
                applySuggestion(s, run);
            }

            @Override
            public void onSnippetsChip() {
                mHost.onSnippetsRequested(); // ux-0.4 S1: same picker as the key bar's snip key / ⋮ → Snippets
            }

            @Override
            public void onToggleKeyboard() {
                toggleKeyboard();
            }
        });
        addView(mSuggestions, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        mKeyBar = new TermKeyBar(c, mTheme);
        mKeyBar.setListener(new TermKeyBar.Listener() {
            @Override
            public void onKeyCode(int keyCode, boolean ctrl, boolean alt) {
                sendKeyCode(keyCode, ctrl, alt);
            }

            @Override
            public void onText(String text) {
                if (!inputOpen()) { dropped(InputGate.KIND_KEYBAR, 0); return; } // fix9-bind (RC7-E02)
                // 0.3 conn03: while held the text still goes through inputCodePoint (sticky Ctrl/Alt apply) → onCodePoint holds it
                if (mCurrent == null || (!mCurrent.session.isRunning() && !isHolding(mCurrent))) return;
                reclaimFocus();
                scrollToBottomOnInput();
                mKeyBarText = true; // 1.2 term12 (N3): reclaimFocus may leave the find field focused; these keys are the shell's
                try {
                    for (int i = 0; i < text.length(); ) {
                        int cp = text.codePointAt(i);
                        i += Character.charCount(cp);
                        mTerminalView.inputCodePoint(cp, false, false); // applies (and consumes) sticky Ctrl/Alt
                    }
                } finally {
                    mKeyBarText = false;
                }
            }

            @Override
            public void onToggleKeyboard() {
                toggleKeyboard();
            }

            @Override
            public void onAppAction(String id) {
                // 0.4 (net04, ui04-power R1): the "snip" key opens the host's Snippets picker; nothing is typed.
                if (KeyBarModel.SNIP.equals(id)) mHost.onSnippetsRequested();
            }
        });
        mKeyBar.setOnLayoutSpecChanged(new Runnable() {
            @Override
            public void run() {
                syncKeyboardToggle();
            }
        });
        addView(mKeyBar, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        syncKeyboardToggle();
        applyTheme();
        applyInputGate();
    }

    private TextView bannerButton(Context c, boolean primary) {
        TextView b = new TextView(c);
        b.setGravity(Gravity.CENTER);
        b.setTextSize(TypedValue.COMPLEX_UNIT_PX, TermRes.cappedSpPx(c, 13.5f, TermTextScale.CHIP_MAX)); // 1.0 term10
        b.setTypeface(Typeface.create(Typeface.DEFAULT, 600, false));
        b.setSingleLine(true);
        b.setEllipsize(TextUtils.TruncateAt.END);
        int p = TermRes.dpi(c, 14);
        b.setPadding(p, 0, p, 0);
        b.setMinWidth(TermRes.dpi(c, 48));
        b.setMinimumWidth(TermRes.dpi(c, 48));
        b.setMinHeight(TermRes.dpi(c, 48)); // 1.0 term10: 48 dp target (was 36 dp tall)
        b.setMinimumHeight(TermRes.dpi(c, 48));
        return b;
    }

    // ------------------------------------------------------------------ public API: host & sessions

    public void setHost(Host host) {
        mHost = host != null ? host : new SimpleHost();
    }

    /**
     * Show {@code session} as a chip (selected if it is the first). {@code history} is the host's history for that
     * server (shared between its sessions; may be null = none). The screen installs its own session client and keeps
     * forwarding onSessionFinished / onTitleChanged / onBell / onWorkingDirectoryChanged to the session's current client.
     */
    public void addSession(String id, String label, TerminalSession session, CommandHistory history) {
        if (id == null || session == null) throw new IllegalArgumentException("id/session");
        Entry existing = find(id);
        if (existing != null) removeSession(id);
        Entry e = new Entry(id, label, session, history);
        e.ownerClient = session.getClient();
        mEntries.add(e);
        applyPaletteToSessions(); // RC9-E12: a session that was already running keeps no other screen's palette
        if (mAttached) session.updateTerminalSessionClient(mSessionClient);
        // Start the emulator (and the transport's reader) right away at the current size so background tabs keep up.
        TerminalEmulator cur = mCurrent != null ? mCurrent.session.getEmulator() : null;
        if (session.getEmulator() == null && cur != null && mTerminalView.getCellHeight() > 0) {
            session.updateSize(cur.mColumns, cur.mRows, Math.round(mTerminalView.getCellWidth()), mTerminalView.getCellHeight());
        }
        if (mCurrent == null) selectSession(id);
        else refreshTabs();
        applyInputGate(); // fix9-bind: an auto-selected first session may not be the host's target
    }

    /** Stop showing a session (it keeps running; its own client is restored). */
    public void removeSession(String id) {
        Entry e = find(id);
        if (e == null) return;
        if (e.session.getClient() == mSessionClient) e.session.updateTerminalSessionClient(e.ownerClient);
        int idx = mEntries.indexOf(e);
        mEntries.remove(e);
        if (mCurrent == e) {
            mCurrent = null;
            if (!mEntries.isEmpty()) {
                selectSession(mEntries.get(Math.max(0, Math.min(idx, mEntries.size()) - 1)).id);
                return;
            }
            mBanner.setVisibility(GONE);
            mSuggestions.setSuggestions(null, false);
        }
        refreshTabs();
        applyInputGate(); // fix9-bind: no session left = closed (the view still shows the removed one)
    }

    public void selectSession(String id) {
        Entry e = find(id);
        if (e == null || e == mCurrent) return;
        mCurrent = e;
        e.attention = false;
        hideTrimNoticeNow(); // 1.2 fix52 (ux-vc47 N2)
        mTerminalView.attachSession(e.session);
        applyPaletteToSessions(); // RC9-E12 (was applyTo(null): the global scheme only, not the running emulator)
        applyInputGate(); // fix9-bind: removeSession's auto-selected neighbour may not be the host's target
        mTerminalView.onScreenUpdated();
        mComposing.setVisibility(GONE);
        refreshTabs();
        updateBanner();
        scheduleSuggestions();
        TermSessions.onShown(e.session); // term11: the budget's foreground = the session on screen
        if (mSearchOpen) runSearch(true); // the same query on the newly shown session
    }

    // ------------------------------------------------------------------ fix9-bind (RC7-E02): input gate

    /**
     * The host's selected session ({@code null} = none). Terminal input (hardware keys, IME text, key bar, suggestion /
     * snippet chips, paste, {@link #sendText}, mouse / wheel reports, scroll gestures) reaches only that session: while
     * the screen's current session is another one (the selected session has no terminal here yet: connecting, failed
     * before a shell, reconnecting without one) or none, every input is dropped, the terminal view's accessibility text is
     * the neutral "Terminal", and switching back opens it again at once. If the screen has {@code id}, it is selected
     * too. See {@link InputGate}. A host that never calls this keeps the old behaviour (the current session takes input).
     */
    public void setInputTarget(String id) {
        mTargetSet = true;
        mTargetId = id;
        Entry t = id == null ? null : find(id);
        if (t != null && t != mCurrent) {
            selectSession(id); // applies the gate
            return;
        }
        applyInputGate();
    }

    // ------------------------------------------------------------------ 0.3 conn03: held keys (RECONNECTING)

    /** See {@link HeldKeysListener}. */
    public void setHeldKeysListener(HeldKeysListener l) {
        mHeldListener = l;
    }

    /**
     * 0.3 (conn03, RC12-X03): [hold] = session [id] is RECONNECTING: what the user types for it is held ({@link HeldKeys})
     * instead of going to its (dead) shell. Turning it off keeps what was held for {@link #pasteHeldLine} / {@link #discardHeld}.
     */
    public void setHoldInput(String id, boolean hold) {
        if (id == null) return;
        boolean was = mHoldIds.contains(id);
        if (hold == was) return;
        if (hold) mHoldIds.add(id); else mHoldIds.remove(id);
        HeldKeys h = mHeld.get(id);
        Log.i(KeyFocus.LOG_TAG, (h == null ? new HeldKeys() : h).logLine(hold ? "start" : "end"));
    }

    private boolean isHolding(Entry e) {
        return e != null && mHoldIds.contains(e.id);
    }

    private HeldKeys heldFor(String id) {
        HeldKeys h = mHeld.get(id);
        if (h == null) { h = new HeldKeys(); mHeld.put(id, h); }
        return h;
    }

    private void heldChanged(String id) {
        HeldKeys h = mHeld.get(id);
        if (mHeldListener != null) mHeldListener.onHeldKeysChanged(id, h == null ? 0 : h.count());
    }

    /** Keys held for [id] ("N keys held"), 0 = none. */
    public int heldCount(String id) {
        HeldKeys h = mHeld.get(id);
        return h == null ? 0 : h.count();
    }

    /** The held lines of [id] (oldest first; empty = none). The user's own typing: show it, never log it. */
    public List<String> heldLines(String id) {
        HeldKeys h = mHeld.get(id);
        return h == null ? new ArrayList<String>() : h.lines();
    }

    /**
     * "Paste": the next held line of [id] into its (new) shell as a paste — bracketed when the remote enabled it, controls
     * stripped by the emulator, and NO Enter: the user reads it in the new shell and runs it (or not) themselves. Only
     * when [id] is the current, running session with input open. Returns whether it was pasted.
     */
    public boolean pasteHeldLine(String id) {
        chooseTerminalForInput(); // 1.1 C30 (ux-vc45c UX45C-1)
        settleTerminalChoice(); // 1.2 term12 (SEC45C-2)
        Entry e = mCurrent;
        HeldKeys h = mHeld.get(id);
        if (h == null || e == null || !id.equals(e.id) || isHolding(e) || !inputOpen() || !e.session.isRunning()) return false;
        TerminalEmulator emu = e.session.getEmulator();
        if (emu == null) return false;
        String line = h.takeNextLine();
        if (line == null) return false;
        scrollToBottomOnInput();
        emu.paste(line);
        Log.i(KeyFocus.LOG_TAG, h.logLine("pasted"));
        if (h.isEmpty()) mHeld.remove(id);
        heldChanged(id);
        return true;
    }

    /** "Discard" (or the session went away): forget what was held for [id]. */
    public void discardHeld(String id) {
        HeldKeys h = mHeld.remove(id);
        if (h == null) return;
        Log.i(KeyFocus.LOG_TAG, h.logLine("discarded"));
        heldChanged(id);
    }

    /**
     * The client's onKeyDown while [mCurrent] is held: Back / system keys go on; Enter, Backspace and printable keys edit
     * the held lines (Ctrl+Shift+V pastes into them); any other key or chord is dropped. Always consumes the rest.
     */
    private boolean holdKey(int keyCode, KeyEvent e) {
        if (keyCode == KeyEvent.KEYCODE_BACK || e.isSystem()) return false;
        HeldKeys h = heldFor(mCurrent.id);
        boolean sticky = mKeyBar.consumeCtrl() | mKeyBar.consumeAlt();
        boolean changed;
        if (e.isCtrlPressed() && e.isShiftPressed() && keyCode == KeyEvent.KEYCODE_V) { paste(); return true; }
        if (e.getAction() == KeyEvent.ACTION_MULTIPLE && keyCode == KeyEvent.KEYCODE_UNKNOWN) changed = h.text(e.getCharacters());
        else if (sticky || e.isCtrlPressed() || e.isAltPressed() || e.isMetaPressed()) { h.drop(); changed = false; }
        else if (keyCode == KeyEvent.KEYCODE_ENTER || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER) changed = h.enter();
        else if (keyCode == KeyEvent.KEYCODE_DEL) changed = h.backspace();
        else {
            int u = e.getUnicodeChar(e.getMetaState());
            if (u > 0 && (u & android.view.KeyCharacterMap.COMBINING_ACCENT) == 0) changed = h.codePoint(u, false);
            else { h.drop(); changed = false; }
        }
        if (changed) heldChanged(mCurrent.id);
        return true;
    }

    /** Whether terminal input may reach {@link #mCurrent} now ({@link InputGate#open}). */
    public boolean isInputOpen() {
        return inputOpen();
    }

    private boolean inputOpen() {
        return InputGate.open(mTargetSet, mTargetId, mCurrent == null ? null : mCurrent.id);
    }

    private void applyInputGate() {
        boolean now = inputOpen();
        int t = InputGate.transition(mInputOpen, now);
        if (t == InputGate.STAY) return;
        mInputOpen = now;
        if (t == InputGate.CLOSE) {
            mDropped = 0;
            mTerminalView.setInputBlocked(true); // fling, dead-key accent and selection end there
            mTerminalView.setContentDescription(TermRes.string(getContext(), "term_a11y_terminal", "Terminal"));
            mComposing.setVisibility(GONE);
            mFrame.cancelGesture();
        } else {
            mTerminalView.setInputBlocked(false);
            mTerminalView.onScreenUpdated(); // its accessibility text follows the session again
            mTerminalView.applyAccessibilityText(); // 1.0 term10: at once, not paced (no-op until the emulator is known)
        }
        Log.i(KeyFocus.LOG_TAG, InputGate.transitionLine(t, mCurrent != null, mDropped));
    }

    /** One dropped input (no characters, no key codes, no session ids in the log). */
    private void dropped(String kind, int repeat) {
        mDropped++;
        if (InputGate.logsDrop(kind, repeat)) Log.i(KeyFocus.LOG_TAG, InputGate.dropLine(kind, mDropped));
    }

    public String getCurrentSessionId() {
        return mCurrent == null ? null : mCurrent.id;
    }

    public TerminalSession getSession(String id) {
        Entry e = find(id);
        return e == null ? null : e.session;
    }

    public List<String> getSessionIds() {
        List<String> ids = new ArrayList<>();
        for (Entry e : mEntries) ids.add(e.id);
        return ids;
    }

    public void setSessionLabel(String id, String label) {
        Entry e = find(id);
        if (e == null) return;
        e.label = label;
        refreshTabs();
    }

    /** Force a chip status (e.g. CONNECTING while the host reconnects); null = derive from the session. */
    public void setSessionStatus(String id, TermSessionTabs.Status status) {
        Entry e = find(id);
        if (e == null) return;
        e.statusOverride = status;
        refreshTabs();
        if (e == mCurrent) updateBanner();
    }

    public void setHistory(String id, CommandHistory history) {
        Entry e = find(id);
        if (e != null) e.history = history;
        scheduleSuggestions();
    }

    /** User snippets shown as SNIPPET chips at the prompt. */
    public void setSnippets(List<SuggestionEngine.Suggestion> snippets) {
        mSnippets = snippets == null ? new ArrayList<SuggestionEngine.Suggestion>() : new ArrayList<>(snippets);
        scheduleSuggestions();
    }

    /** ux-0.4 S1: whether the current host has any snippet (chipable or not) — shows the pinned "Snippets" chip. */
    public void setHasSnippets(boolean has) {
        if (mHasSnippets == has) return;
        mHasSnippets = has;
        scheduleSuggestions();
    }

    private boolean mHasSnippets;

    // ------------------------------------------------------------------ public API: appearance & input

    /**
     * RC9-E12 (lane fix10b-core): make this screen's palette Termux's global default scheme AND move every attached
     * session's running emulator onto it ({@link TermTheme#rebase}: palette-default slots change, OSC-set ones stay).
     * The global scheme alone reaches only emulators created or reset later, so a session started under DARK kept the
     * dark fg / cursor on a LIGHT workspace. Runs on session add / select, palette change and emulator creation.
     */
    private void applyPaletteToSessions() {
        mTheme.applyTo(null);
        for (Entry e : mEntries) {
            TerminalEmulator emu = e.session.getEmulator();
            if (emu != null) mTheme.rebase(emu);
        }
    }

    public void setPalette(TermPalette palette) {
        mTheme = TermTheme.load(getContext(), palette);
        applyPaletteToSessions(); // RC9-E12: rebase (keeps OSC 4/10/11/12 colours) instead of mColors.reset()
        mTabs.setTheme(mTheme);
        mSuggestions.setTheme(mTheme);
        mKeyBar.setTheme(mTheme);
        mTerminalView.setSelectionHandleColor(mTheme.accent);
        applyTheme();
        mSearchBar.applyTheme(mTheme); // term11
        mSearch.setDarkPalette(mTheme.palette.dark);
        mSearch.setColors(mTheme.searchColors()); // 1.2 term12 (UX45-9): highlight colours from the theme
        styleTrimNotice();
        mTerminalView.invalidate();
    }

    public TermPalette getPalette() {
        return mTheme.palette;
    }

    public void setFontSizeSp(float sp) {
        float v = Math.max(MIN_FONT_SP, Math.min(MAX_FONT_SP, sp));
        if (Math.abs(v - mFontSp) < 0.01f && mTerminalView.getTextSize() > 0) return;
        mFontSp = v;
        mTerminalView.setTextSize(TermRes.terminalTextPx(getContext(), v)); // 1.0 term10: density only
        if (mSearchOpen) scheduleSearchRefresh(); // fix48b (UX45-11): a new column count reflows: highlights come back
        mComposing.setTextSize(TypedValue.COMPLEX_UNIT_DIP, v);
    }

    public float getFontSizeSp() {
        return mFontSp;
    }

    /** Row height as a multiple of the font's natural line (1.0 = Termux, default {@link #DEFAULT_LINE_HEIGHT}). */
    public void setLineHeight(float multiplier) {
        mLineHeight = Math.max(1f, Math.min(2f, multiplier));
        mTerminalView.setLineHeightMultiplier(mLineHeight);
    }

    public void setImePolicy(int policy) {
        mImePolicy = policy;
        applyImePolicy();
        mTerminalView.restartInput();
    }

    public int getImePolicy() {
        return mImePolicy;
    }

    private void applyImePolicy() {
        switch (mImePolicy) {
            case IME_TEXT:
                mTerminalView.setImeInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_NORMAL
                    | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
                break;
            case IME_VISIBLE_PASSWORD:
                mTerminalView.setImeInputType(InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
                break;
            default:
                mTerminalView.setImeInputType(InputType.TYPE_NULL);
        }
    }

    /** Key bar layout spec (see {@link TermKeyBar#setLayoutSpec}); null = automatic phone / wide layout. */
    public void setKeyBarLayout(String spec) {
        mKeyBar.setLayoutSpec(spec);
        syncKeyboardToggle();
    }

    public void setBackKeyIsEscape(boolean on) {
        mBackIsEscape = on;
    }

    public void setSuggestionsEnabled(boolean on) {
        mSuggestionsEnabled = on;
        updateChromeVisibility();
        scheduleSuggestions();
    }

    /**
     * Lu Labs RC3-05: the suggestion row (48 dp, right above the key bar), for a host overlay such as the reconnecting
     * banner, which then covers no terminal row. {@link View#GONE} when the row is off or the screen is very short.
     */
    public View getSuggestionRow() {
        return mSuggestions;
    }

    /** Lu Labs RC3-05: while covered the row stays laid out (INVISIBLE, same height: no terminal resize) and takes no touches. */
    public void setSuggestionRowCovered(boolean covered) {
        if (mSuggestionsCovered == covered) return;
        mSuggestionsCovered = covered;
        updateChromeVisibility();
    }

    public void setTabsVisible(boolean visible) {
        mTabsWanted = visible;
        updateChromeVisibility();
    }

    /** Settings → Bell: true = short haptic on BEL (default), false = silent. Never a sound either way. */
    public void setBellHaptic(boolean on) {
        mBellHaptic = on;
    }

    /**
     * Show the built-in "session ended / disconnected" banner with Reconnect and Close (default on). Turn it off when
     * the host draws its own reconnect state around the screen (UiBinding does: lane ui's workspace owns it).
     */
    public void setExitBannerEnabled(boolean enabled) {
        mBannerEnabled = enabled;
        updateBanner();
    }

    public TerminalView getTerminalView() {
        return mTerminalView;
    }

    public TermKeyBar getKeyBar() {
        return mKeyBar;
    }

    /**
     * F4-NIT-7 ({@link KeyRouting} chrome mode, entered with Ctrl+Tab): the suggestion row and key-bar keys take keyboard
     * focus and the terminal takes none (so Tab / arrows move between the chrome controls only). Off = the normal state:
     * keys and chips never take focus, the terminal does. The workspace drives this; using a key or a suggestion, or
     * {@link #showKeyboard}, turns it off again here (focus returns to the terminal, which ends chrome mode there).
     */
    public void setChromeFocusable(boolean on) {
        if (mChromeFocusable == on) return;
        mChromeFocusable = on;
        if (on) {
            mSuggestions.setChromeFocusable(true);
            mKeyBar.setChromeFocusable(true);
            mTerminalView.setFocusable(false);
            mTerminalView.setFocusableInTouchMode(false);
        } else {
            // The terminal first, so focus leaving a no-longer-focusable key can land on it.
            mTerminalView.setFocusable(true);
            mTerminalView.setFocusableInTouchMode(true);
            mSuggestions.setChromeFocusable(false);
            mKeyBar.setChromeFocusable(false);
        }
    }

    public boolean isChromeFocusable() {
        return mChromeFocusable;
    }

    /** F4-NIT-7: the keyboard focus ring colour over this screen's chrome (>= 5:1 on its backgrounds, see KeyRouting). */
    public int focusRingColor() {
        return mTheme.focusRing();
    }

    // ------------------------------------------------------------------ keyboard

    /**
     * Focus on the terminal, then ask for the soft keyboard. fix8b-ime: returns {@code showSoftInput}'s result (false = the
     * input method didn't take the request, e.g. the terminal wasn't served yet) for the workspace's ConsoluKeys line.
     */
    public boolean showKeyboard() {
        if (mChromeFocusable) setChromeFocusable(false); // F4-NIT-7: the keyboard types into the terminal: leave chrome mode
        mTerminalView.requestFocus();
        InputMethodManager imm = (InputMethodManager) getContext().getSystemService(Context.INPUT_METHOD_SERVICE);
        return imm != null && imm.showSoftInput(mTerminalView, 0);
    }

    /** fix8b-ime: returns {@code hideSoftInputFromWindow}'s result (diagnostics only). */
    public boolean hideKeyboard() {
        InputMethodManager imm = (InputMethodManager) getContext().getSystemService(Context.INPUT_METHOD_SERVICE);
        return imm != null && imm.hideSoftInputFromWindow(mTerminalView.getWindowToken(), 0);
    }

    public void toggleKeyboard() {
        checkIme();
        if (mImeVisible) hideKeyboard();
        else {
            mSearchTerminalChosen = true; // fix49 (UX45B-1): the keyboard button types into the shell
            showKeyboard();
            settleTerminalChoice(); // 1.2 term12 (SEC45C-2): only if the terminal really took focus
        }
    }

    /** Read IME visibility from the root insets (reliable whether or not a parent consumed the insets). */
    private void checkIme() {
        WindowInsets root = getRootWindowInsets();
        if (root == null) return;
        boolean vis = root.isVisible(WindowInsets.Type.ime());
        if (vis != mImeVisible) {
            mImeVisible = vis;
            if (mSearchBar != null) mSearchBar.noteImeVisible(vis); // 1.2.1 fix54 (E47-1)
            post(new Runnable() {
                @Override
                public void run() {
                    updateChromeVisibility();
                }
            });
        }
    }

    @Override
    protected void onLayout(boolean changed, int l, int t, int r, int b) {
        super.onLayout(changed, l, t, r, b);
        checkIme();
    }

    public boolean isKeyboardVisible() {
        return mImeVisible;
    }

    @Override
    public WindowInsets onApplyWindowInsets(WindowInsets insets) {
        boolean vis = insets.isVisible(WindowInsets.Type.ime());
        if (vis != mImeVisible) {
            mImeVisible = vis;
            if (mSearchBar != null) mSearchBar.noteImeVisible(vis); // 1.2.1 fix54 (E47-1)
            post(new Runnable() {
                @Override
                public void run() {
                    updateChromeVisibility();
                }
            });
        }
        return super.onApplyWindowInsets(insets);
    }

    private void syncKeyboardToggle() {
        String spec = mKeyBar.getLayoutSpec();
        mSuggestions.setKeyboardToggleVisible(spec == null || !(" " + spec + " ").contains(" kbd "));
    }

    // ------------------------------------------------------------------ paste / send

    /**
     * sec-0.4 L-7 (ux04fix): end text selection (its handles are PopupWindows that sit above the app-lock veil and survive
     * a stop) and close the key bar's preview bubble. WorkspaceActivity calls it in onPause and when the veil goes on.
     */
    public void closeTransientWindows() {
        if (mTerminalView.isSelectingText()) mTerminalView.stopTextSelectionMode();
        mKeyBar.dismissPopups();
    }

    /** Paste the clipboard into the current session (bracketed when the remote enabled it). */
    public void paste() {
        if (!inputOpen()) { dropped(InputGate.KIND_PASTE, 0); return; } // fix9-bind (RC7-E02)
        ClipboardManager cm = (ClipboardManager) getContext().getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm == null) return;
        ClipData clip = cm.getPrimaryClip();
        if (clip == null || clip.getItemCount() == 0) return;
        CharSequence text = clip.getItemAt(0).coerceToText(getContext());
        if (!TextUtils.isEmpty(text)) pasteText(text.toString());
    }

    /** Paste {@code text} as if from the clipboard (bracketed paste when enabled; control chars stripped). */
    public void pasteText(final String text) {
        chooseTerminalForInput(); // 1.1 C30 (ux-vc45c UX45C-1)
        settleTerminalChoice(); // 1.2 term12 (SEC45C-2)
        final Entry e = mCurrent;
        if (!inputOpen()) { dropped(InputGate.KIND_PASTE, 0); return; } // fix9-bind (RC7-E02)
        if (e != null && isHolding(e) && text != null) { // 0.3 conn03: held as lines, never executed — no confirm needed
            if (heldFor(e.id).text(text)) heldChanged(e.id);
            return;
        }
        if (e == null || !e.session.isRunning() || text == null || text.isEmpty()) return;
        Runnable doPaste = new Runnable() {
            @Override
            public void run() {
                // fix9-bind: a paste confirmed later goes only to the session it was started on, if input reaches it now.
                if (!InputGate.deliverDeferred(e.id, mCurrent == null ? null : mCurrent.id, inputOpen())) {
                    dropped(InputGate.KIND_PASTE, 0);
                    return;
                }
                TerminalEmulator emu = e.session.getEmulator();
                if (emu != null && e.session.isRunning()) {
                    scrollToBottomOnInput();
                    emu.paste(text);
                }
            }
        };
        if (!mHost.onConfirmPaste(text, doPaste)) doPaste.run();
    }

    /**
     * 0.2 (lane term-polish, WorkspaceEntry.openTerminalAt): whether a command may be typed into the current session now:
     * input is open for it (RC7-E02 gate), it is running, the main screen shows a SHELL prompt with nothing typed and
     * nothing after the cursor, and the line isn't a password prompt ({@link CdCommand#canTypeAt}).
     */
    public boolean canTypeCommandNow() {
        Entry e = mCurrent;
        if (!inputOpen() || e == null || !e.session.isRunning()) return false;
        TerminalEmulator emu = e.session.getEmulator();
        if (emu == null || emu.isAlternateBufferActive()) return false;
        return ScreenText.mayTypeCommand(emu); // vc31 V31-2: never after a stale join; same start row (W-1)
    }

    /**
     * 0.2 ("Show in Files"): the working directory the current session's prompt shows on the cursor line
     * ({@link WorkingDirectory#fromPrompt}: absolute, "~" or "~/..."), or null (not at a shell prompt / no path shown).
     */
    public String promptDirectory() {
        Entry e = mCurrent;
        if (e == null) return null;
        TerminalEmulator emu = e.session.getEmulator();
        if (emu == null || emu.isAlternateBufferActive()) return null;
        return WorkingDirectory.fromPrompt(ScreenText.textBeforeCursor(emu));
    }

    /**
     * fix10-core (RC9-E04): {@link #promptDirectory()} for the Files button: a {@code ~} / {@code ~/...} path only
     * when it is {@code loginUser}'s home ({@link WorkingDirectory#fromPromptFor}); the Files screen expands it.
     */
    public String promptDirectory(String loginUser) {
        Entry e = mCurrent;
        if (e == null) return null;
        TerminalEmulator emu = e.session.getEmulator();
        if (emu == null || emu.isAlternateBufferActive()) return null;
        return WorkingDirectory.fromPromptFor(ScreenText.textBeforeCursor(emu), loginUser);
    }

    /** Type text into the current session (not as a paste). */
    /**
     * 1.1 C30 (review ux-vc45c UX45C-1): an explicit app action that writes to the shell (snippet Insert/Run, the cd
     * command, a held line, a paste) is the user choosing the terminal: the find bar's stray-key guard stands down, so the
     * Enter that follows a snippet Insert reaches the shell. Typed keys / keyboard text never call this.
     */
    private void chooseTerminalForInput() {
        mSearchTerminalChosen = true;
    }

    /**
     * 1.2 term12 (sec-vc45c SEC45C-2 / ux-vc45c N3): after a "terminal chosen" source, the choice stands only if the find
     * field really lost focus ({@link TermSearchRules#terminalChosen}); a field that kept focus keeps the stray-key guard.
     */
    private void settleTerminalChoice() {
        if (!mSearchOpen) return;
        boolean before = mSearchTerminalChosen;
        mSearchTerminalChosen = TermSearchRules.terminalChosen(mSearchTerminalChosen, mSearchBar.fieldHasFocus());
        // 1.2.1 fix54 (E47-3): the input changed: what steps aside may too. C34 (rev-vc48 R48-4): only on a real change,
        // one queued check at a time (this runs on every shell keystroke and key-bar key).
        if (before != mSearchTerminalChosen || mSearchRoom != 0) {
            removeCallbacks(mSearchRoomCheck);
            post(mSearchRoomCheck);
        }
    }

    public void sendText(String text) {
        chooseTerminalForInput(); // 1.1 C30 (ux-vc45c UX45C-1)
        settleTerminalChoice(); // 1.2 term12 (SEC45C-2)
        if (!inputOpen()) { dropped(InputGate.KIND_TEXT, 0); return; } // fix9-bind (RC7-E02)
        if (mCurrent != null && isHolding(mCurrent) && text != null) { // 0.3 conn03
            if (heldFor(mCurrent.id).text(text)) heldChanged(mCurrent.id);
            return;
        }
        if (mCurrent == null || !mCurrent.session.isRunning() || text == null) return;
        scrollToBottomOnInput();
        mCurrent.session.write(text);
    }

    private void sendKeyCode(int keyCode, boolean ctrl, boolean alt) {
        if (!inputOpen()) { dropped(InputGate.KIND_KEYBAR, 0); return; } // fix9-bind (RC7-E02)
        if (mCurrent != null && isHolding(mCurrent)) { // 0.3 conn03: key bar Enter / Backspace edit the held line
            HeldKeys h = heldFor(mCurrent.id);
            boolean changed;
            if (ctrl || alt) { h.drop(); changed = false; }
            else if (keyCode == KeyEvent.KEYCODE_ENTER || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER) changed = h.enter();
            else if (keyCode == KeyEvent.KEYCODE_DEL) changed = h.backspace();
            else if (keyCode == KeyEvent.KEYCODE_SPACE) changed = h.codePoint(' ', false);
            else { h.drop(); changed = false; }
            if (changed) heldChanged(mCurrent.id);
            return;
        }
        if (mCurrent == null || !mCurrent.session.isRunning()) return;
        if (keyCode == KeyEvent.KEYCODE_ENTER) beforeEnter(mCurrent);
        reclaimFocus();
        scrollToBottomOnInput();
        int mod = (ctrl ? KeyHandler.KEYMOD_CTRL : 0) | (alt ? KeyHandler.KEYMOD_ALT : 0);
        mTerminalView.handleKeyCode(keyCode, mod);
    }

    /**
     * RC3-16 (fix4-polish): key-bar keys and suggestion chips are never focusable, so a tap on them leaves focus where it
     * was. If focus had drifted off the terminal (nothing focused after a sheet, or a non-text view), bring it back on a
     * tap, so the soft keyboard and hardware keys type into the shell again. A focused text field keeps its focus.
     */
    private void reclaimFocus() {
        mSearchTerminalChosen = true; // fix49 (UX45B-1): a key-bar key / chip is an explicit choice of the shell
        // F4-NIT-7: a key-bar key / suggestion used from chrome mode (Ctrl+Tab) types into the shell, so focus goes back too.
        if (mChromeFocusable) setChromeFocusable(false);
        if (mTerminalView.isFocused()) return;
        View root = getRootView();
        View f = root == null ? null : root.findFocus();
        if (f != null && f.onCheckIsTextEditor()) { settleTerminalChoice(); return; } // 1.2 term12 (N3): the field kept focus
        mTerminalView.requestFocus();
        settleTerminalChoice();
    }

    private void scrollToBottomOnInput() {
        if (mTerminalView.getTopRow() != mTerminalView.getMaxTopRow()) mTerminalView.scrollToBottom(); // RC3-07: bottom may be > 0
    }

    private void applySuggestion(SuggestionEngine.Suggestion s, boolean run) {
        Entry e = mCurrent;
        if (!inputOpen()) { dropped(InputGate.KIND_CHIP, 0); return; } // fix9-bind (RC7-E02)
        if (e == null || !e.session.isRunning()) return;
        reclaimFocus();
        scrollToBottomOnInput();
        if (s.kind == SuggestionEngine.Kind.KEY) {
            e.session.write(s.text);
            return;
        }
        // ux-fix NIT-09: read the line fresh at tap time (the cached suggestion state can lag a keystroke) and clear
        // leftover text first; see SuggestionEngine.chipInput.
        TerminalEmulator emu0 = e.session.getEmulator();
        String before = "", lineText = "";
        boolean startCut = false, secret = false;
        if (emu0 != null && !emu0.isAlternateBufferActive()) {
            before = ScreenText.textBeforeCursor(emu0);
            lineText = ScreenText.shellLineText(emu0); // vc31: starts where before does (W-1)
            startCut = ScreenText.shellStartIsCut(emu0);
            secret = ScreenText.secretPromptAtCursor(emu0); // 0.5 W-7: the guard also reads the whole joined line
        }
        if (secret || !SuggestionEngine.mayType(s.kind, before)) { // 0.2 NIT-D11: never type a chip into a password prompt
            scheduleSuggestions();
            return;
        }
        String[] in = SuggestionEngine.chipInput(lineText, before, s.text, startCut); // vc31 V31-2: a cut start clears
        if (!in[0].isEmpty()) e.session.write(in[0]);
        String text = in[1];
        if (text.indexOf('\n') >= 0) {
            TerminalEmulator emu = e.session.getEmulator();
            if (emu != null) emu.paste(text);
        } else {
            e.session.write(text);
        }
        if (run) {
            recordCommand(e, s.text, ScreenText.promptOf(before)); // 0.5: the prompt the chip ran at (V31R2-1)
            e.session.write("\r");
        }
    }

    // ------------------------------------------------------------------ command tracking & suggestions

    /** The user pressed Enter: remember the command typed at a shell prompt. */
    void beforeEnter(Entry e) {
        TerminalEmulator emu = e.session.getEmulator();
        if (emu == null || emu.isAlternateBufferActive()) return;
        // vc31: whole shell line (W-1/EMU-F-2). 0.5 (term05): a zsh PROMPT_SP cut counts only below the prompt recorded
        // last (V31R2-1); an Enter that records nothing forgets it (V31R2-2), so the next such cut records nothing.
        String read = ScreenText.recordAtEnter(emu, e.state.lastPrompt);
        String raw = PromptParser.enteredCommand(read);
        if (raw == null) {
            e.state.lastPrompt = null; // == ScreenText.lastPromptAfter(read) (JVM-tested)
            return;
        }
        recordCommand(e, raw, ScreenText.lastPromptAfter(read));
    }

    private void recordCommand(Entry e, String raw, String prompt) {
        String cmd = raw.trim();
        e.state.lastCommand = cmd;
        e.state.lastPrompt = prompt; // 0.5 (term05) V31R2-1: the prompt this command was entered at (null if unknown)
        e.state.foreground = PromptParser.programOf(cmd);
        e.state.promptKnown = true;
        e.state.atPrompt = false;
        if (e.history != null) e.history.add(raw); // CommandHistory drops " leading-space" + secret-looking lines
        scheduleSuggestions();
    }

    private final Runnable mSuggestionUpdate = new Runnable() {
        @Override
        public void run() {
            updateSuggestions();
        }
    };

    private void scheduleSuggestions() {
        removeCallbacks(mSuggestionUpdate);
        postDelayed(mSuggestionUpdate, 120);
    }

    void updateSuggestions() {
        Entry e = mCurrent;
        if (e == null || !mSuggestionsEnabled) {
            mSuggestions.setSnippetsChip(false);
            mSuggestions.setSuggestions(null, false);
            return;
        }
        TerminalEmulator emu = e.session.getEmulator();
        SuggestionEngine.State st = e.state;
        if (emu != null) {
            st.altScreen = emu.isAlternateBufferActive();
            st.title = emu.getTitle();
            String before = st.altScreen ? "" : ScreenText.textBeforeCursor(emu);
            st.atPrompt = !st.altScreen && PromptParser.isShellPrompt(before);
            st.secretPrompt = !st.altScreen && ScreenText.secretPromptAtCursor(emu); // 0.2 NIT-D11; 0.5 W-7: whole line too
            if (st.atPrompt) {
                st.promptKnown = true;
                int s = PromptParser.inputStart(before);
                st.currentInput = s >= 0 && s <= before.length() ? before.substring(s) : "";
            } else {
                st.currentInput = null;
            }
        }
        if (!e.session.isRunning()) {
            mSuggestions.setSnippetsChip(false);
            mSuggestions.setSuggestions(null, false);
            return;
        }
        mSuggestions.setSnippetsChip(SuggestionEngine.showSnippetsChip(mHasSnippets, true, st.secretPrompt)); // ux-0.4 S1
        mSuggestions.setSuggestions(SuggestionEngine.suggest(st, e.history, mSnippets, 12), false);
    }

    // ------------------------------------------------------------------ chrome

    private void applyTheme() {
        Context c = getContext();
        setBackgroundColor(mTheme.chromeBg);
        mFrame.setBackgroundColor(mTheme.palette.background);
        GradientDrawable comp = new GradientDrawable();
        comp.setColor(mTheme.card);
        comp.setCornerRadius(TermRes.dp(c, 4));
        comp.setStroke(Math.max(1, TermRes.dpi(c, 1)), mTheme.accent);
        mComposing.setBackground(comp);
        mComposing.setTextColor(mTheme.suggestionText);
        mComposing.setTextSize(TypedValue.COMPLEX_UNIT_DIP, mFontSp); // 1.0 term10: same size as the terminal text
        int p = TermRes.dpi(c, 3);
        mComposing.setPadding(p, p / 2, p, p / 2);

        GradientDrawable banner = new GradientDrawable();
        banner.setColor(mTheme.card);
        banner.setCornerRadius(TermRes.dp(c, 14));
        banner.setStroke(Math.max(1, TermRes.dpi(c, 1)), mTheme.chipLineOn);
        mBanner.setBackground(banner);
        mBannerText.setTextColor(mTheme.suggestionText);
        GradientDrawable prim = new GradientDrawable();
        prim.setColor(mTheme.accent);
        prim.setCornerRadius(TermRes.dp(c, 10));
        int bi = TermRes.dpi(c, 6); // 1.0 term10: 36 dp pill inside the 48 dp button
        mBannerPrimary.setBackground(new InsetDrawable(prim, 0, bi, 0, bi));
        mBannerPrimary.setPadding(TermRes.dpi(c, 14), 0, TermRes.dpi(c, 14), 0);
        mBannerPrimary.setTextColor(mTheme.onAccent);
        GradientDrawable sec = new GradientDrawable();
        sec.setColor(mTheme.chip);
        sec.setCornerRadius(TermRes.dp(c, 10));
        sec.setStroke(Math.max(1, TermRes.dpi(c, 1)), mTheme.chipLine);
        mBannerClose.setBackground(new InsetDrawable(sec, 0, bi, 0, bi));
        mBannerClose.setPadding(TermRes.dpi(c, 14), 0, TermRes.dpi(c, 14), 0);
        mBannerClose.setTextColor(mTheme.chipText);
        updateBanner();
    }

    private void refreshTabs() {
        List<TermSessionTabs.Tab> tabs = new ArrayList<>();
        for (Entry e : mEntries) {
            tabs.add(new TermSessionTabs.Tab(e.id, e.label, statusOf(e), e == mCurrent, e.attention));
        }
        mTabs.setTabs(tabs);
    }

    static TermSessionTabs.Status statusOf(TerminalSession s, TermSessionTabs.Status override) {
        if (override != null) return override;
        if (s.isRunning()) return s.isStarted() ? TermSessionTabs.Status.LIVE : TermSessionTabs.Status.CONNECTING;
        TerminalExit x = s.getExit();
        if (x != null && x.canReconnect()) return TermSessionTabs.Status.DISCONNECTED;
        return TermSessionTabs.Status.ENDED;
    }

    private TermSessionTabs.Status statusOf(Entry e) {
        return statusOf(e.session, e.statusOverride);
    }

    private void updateBanner() {
        Entry e = mCurrent;
        Context c = getContext();
        TerminalExit x = e == null || e.session.isRunning() ? null : e.session.getExit();
        if (x == null || !mBannerEnabled || e.statusOverride == TermSessionTabs.Status.CONNECTING) {
            mBanner.setVisibility(GONE);
            return;
        }
        String msg;
        switch (x.kind) {
            case EXITED:
                msg = x.signal != null ? TermRes.string(c, "term_exit_signal", "Shell ended (%1$s)", x.signal)
                    : TermRes.string(c, "term_exit_status", "Shell ended (exit %1$d)", x.exitStatus);
                break;
            case DISCONNECTED:
                msg = TextUtils.isEmpty(x.reason) ? TermRes.string(c, "term_exit_disconnected", "Disconnected")
                    : TermRes.string(c, "term_exit_disconnected_reason", "Disconnected: %1$s", x.reason);
                break;
            case ERROR:
                msg = TextUtils.isEmpty(x.reason) ? TermRes.string(c, "term_exit_error", "Connection error")
                    : TermRes.string(c, "term_exit_error_reason", "Connection error: %1$s", x.reason);
                break;
            default:
                msg = TermRes.string(c, "term_exit_closed", "Session closed");
        }
        mBannerText.setText(msg);
        mBannerPrimary.setText(x.canReconnect() ? TermRes.string(c, "term_reconnect", "Reconnect") : TermRes.string(c, "term_restart", "Restart"));
        mBannerClose.setText(TermRes.string(c, "term_close", "Close"));
        mBanner.setVisibility(VISIBLE);
        mComposing.setVisibility(GONE);
    }

    private void showComposing(CharSequence text) {
        Entry e = mCurrent;
        TerminalEmulator emu = e == null ? null : e.session.getEmulator();
        if (emu == null || !InputGate.showsComposing(inputOpen(), !TextUtils.isEmpty(text))) { // fix9-bind
            mComposing.setVisibility(GONE);
            return;
        }
        mComposing.setText(text);
        mComposing.setVisibility(VISIBLE);
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) mComposing.getLayoutParams();
        FrameLayout.LayoutParams tvl = (FrameLayout.LayoutParams) mTerminalView.getLayoutParams();
        int x = tvl.leftMargin + mTerminalView.getPointX(emu.getCursorCol());
        int y = tvl.topMargin + mTerminalView.getPointY(emu.getCursorRow());
        mComposing.measure(MeasureSpec.makeMeasureSpec(mFrame.getWidth(), MeasureSpec.AT_MOST), MeasureSpec.UNSPECIFIED);
        int w = mComposing.getMeasuredWidth();
        int maxX = Math.max(0, mFrame.getWidth() - w - TermRes.dpi(getContext(), 4));
        lp.leftMargin = Math.max(0, Math.min(x, maxX));
        lp.topMargin = Math.max(0, y - TermRes.dpi(getContext(), 2));
        mComposing.setLayoutParams(lp);
    }

    /** Compact chrome when height is short (landscape with keyboard): hide chips first, then suggestions. */
    void updateChromeVisibility() {
        float hDp = getHeight() / getResources().getDisplayMetrics().density;
        boolean landscape = getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE;
        boolean tight = hDp > 0 && hDp < 420;
        boolean veryTight = hDp > 0 && hDp < 300;
        int tabs = mTabsWanted && !(tight && (landscape || mImeVisible)) && !(mSearchOpen && (mSearchRoom & TermSearchRules.ROOM_HIDE_CHROME) != 0) ? VISIBLE : GONE;
        int sugg = mSuggestionsEnabled && !veryTight && !(mSearchOpen && (mSearchRoom & TermSearchRules.ROOM_HIDE_CHROME) != 0) ? (mSuggestionsCovered ? INVISIBLE : VISIBLE) : GONE;
        if (mTabs.getVisibility() != tabs) mTabs.setVisibility(tabs);
        if (mSuggestions.getVisibility() != sugg) mSuggestions.setVisibility(sugg);
        // 1.2.1 fix54 (E46-1 / DC-5): the key bar steps aside while the query is the input and room is short
        int keys = mSearchOpen && (mSearchRoom & TermSearchRules.ROOM_HIDE_KEYS) != 0 ? GONE : VISIBLE;
        if (mKeyBar.getVisibility() != keys) {
            mKeyBar.setVisibility(keys);
            // 1.2.5 fix58 (C37 gap): TalkBack hears once per search that the terminal keys stepped aside
            if (keys == GONE && !mSearchKeysSaid) {
                mSearchKeysSaid = true;
                announceForAccessibility(TermRes.string(getContext(), "p11t_search_keys_hidden",
                    "Terminal keys hidden while you search. They come back when you hide the keyboard or close search."));
            }
        }
        // 1.2.1 fix54 (E47-3): with the terminal as the input and no room, the bar steps aside instead of squeezing
        if (mSearchOpen) {
            int bar = (mSearchRoom & TermSearchRules.ROOM_PARK_BAR) != 0 ? GONE : VISIBLE;
            if (mSearchBar.getVisibility() != bar) {
                mSearchBar.setVisibility(bar);
                // 1.2.1 C34 (rev-vc48 R48-3): say where the bar went (TalkBack), and how to get it back or close search
                if (bar == GONE) announceForAccessibility(TermRes.string(getContext(), "p11t_search_parked",
                    "Search bar hidden to make room. Hide the keyboard to see it again, or press Back to close search."));
            }
        }
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        post(new Runnable() {
            @Override
            public void run() {
                updateChromeVisibility();
            }
        });
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        mAttached = true;
        for (Entry e : mEntries) {
            if (e.session.getClient() != mSessionClient) {
                e.ownerClient = e.session.getClient();
                e.session.updateTerminalSessionClient(mSessionClient);
            }
        }
        if (mCurrent != null) {
            mTerminalView.onScreenUpdated();
            updateBanner();
            refreshTabs();
            TermSessions.onShown(mCurrent.session);
        }
        TermSessions.setViewState(mBudgetView); // term11
        scheduleSuggestions();
    }

    /**
     * fix48 (SEC45-1): this screen's window came back in front (Back from a second workspace, the app resumed): it is the
     * screen the user sees again, so it re-registers as the latest and its session becomes the budget's foreground; the
     * view is kept inside the rows its session still holds (a trim may have run while it was hidden).
     */
    @Override
    protected void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(visibility);
        if (visibility != VISIBLE || !mAttached) return;
        TermSessions.setViewState(mBudgetView);
        if (mCurrent != null) TermSessions.onShown(mCurrent.session);
        mTerminalView.clampTopRow();
    }

    @Override
    protected void onDetachedFromWindow() {
        // Give sessions back to their owner so a destroyed screen is never their client.
        for (Entry e : mEntries) {
            if (e.session.getClient() == mSessionClient) e.session.updateTerminalSessionClient(e.ownerClient);
        }
        mAttached = false;
        removeCallbacks(mSuggestionUpdate);
        removeCallbacks(mSearchTyped);
        removeCallbacks(mSearchLive);
        removeCallbacks(mSearchAnnounce); // 1.1 C30 (sec-vc45b SEC45B-2)
        removeCallbacks(mSearchRefocus); // 1.2.2 fix55
        mStrayPreImeDown.clear(); // 1.2.2 fix55 (rev-vc49 N1)
        mSearchLossStack = null;
        TermSessions.clearViewState(mBudgetView); // term11
        mTerminalView.setTerminalCursorBlinkerState(false, false);
        super.onDetachedFromWindow();
    }

    private Entry find(String id) {
        for (Entry e : mEntries) if (e.id.equals(id)) return e;
        return null;
    }

    private Entry find(TerminalSession s) {
        for (Entry e : mEntries) if (e.session == s) return e;
        return null;
    }

    // ------------------------------------------------------------------ session client (main thread)

    private final TerminalSessionClient mSessionClient = new BaseSessionClient() {
        @Override
        public void onTextChanged(TerminalSession s) {
            Entry e = find(s);
            if (e == null) return;
            if (e == mCurrent) {
                mTerminalView.onScreenUpdated();
                scheduleSuggestions();
                if (mSearchOpen) scheduleSearchRefresh(); // term11: results follow live output (debounced)
            } else if (!e.attention) {
                e.attention = true;
                refreshTabs();
            }
        }

        @Override
        public void onTitleChanged(TerminalSession s) {
            Entry e = find(s);
            if (e == null) return;
            if (e.ownerClient != null) e.ownerClient.onTitleChanged(s);
            mHost.onTitleChanged(e.id, s.getTitle());
            if (e == mCurrent) scheduleSuggestions();
        }

        @Override
        public void onSessionFinished(TerminalSession s) {
            Entry e = find(s);
            if (e == null) return;
            if (e.ownerClient != null) e.ownerClient.onSessionFinished(s);
            e.statusOverride = null;
            refreshTabs();
            if (e == mCurrent) {
                updateBanner();
                mSuggestions.setSuggestions(null, false);
                mTerminalView.invalidate();
            }
            TerminalExit x = s.getExit();
            mHost.onSessionFinished(e.id, x != null ? x : TerminalExit.closedByUser());
        }

        @Override
        public void onCopyTextToClipboard(TerminalSession s, String text) {
            if (TextUtils.isEmpty(text)) return;
            ClipboardManager cm = (ClipboardManager) getContext().getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm == null) return;
            ClipData clip = ClipData.newPlainText(TermRes.string(getContext(), "term_clip_label", "Terminal"), text);
            // Terminal selections can hold secrets (tokens, passwords echoed by tools): hide them from the Android 13+
            // clipboard preview / keyboard suggestions. minSdk is 31, so set the flag only on API 33+.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                PersistableBundle extras = new PersistableBundle();
                extras.putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true);
                clip.getDescription().setExtras(extras);
            }
            cm.setPrimaryClip(clip);
        }

        @Override
        public void onPasteTextFromClipboard(TerminalSession s) {
            if (find(s) == mCurrent) paste();
        }

        @Override
        public void onBell(TerminalSession s) {
            Entry e = find(s);
            if (e == null) return;
            if (e.ownerClient != null) e.ownerClient.onBell(s);
            long now = SystemClock.uptimeMillis();
            if (now - mLastBellAt < 300) return; // a burst of BELs = one buzz
            mLastBellAt = now;
            if (e == mCurrent) {
                if (mBellHaptic) mTerminalView.performHapticFeedback(HapticFeedbackConstants.CONFIRM); // no sound, ever
            } else {
                e.attention = true;
                refreshTabs();
            }
            mHost.onBell(e.id);
        }

        @Override
        public void onColorsChanged(TerminalSession s) {
            if (find(s) == mCurrent) mTerminalView.invalidate();
        }

        @Override
        public void onWorkingDirectoryChanged(TerminalSession s, String uri) {
            Entry e = find(s);
            if (e == null) return;
            if (e.ownerClient != null) e.ownerClient.onWorkingDirectoryChanged(s, uri);
            String path = WorkingDirectory.pathFromUri(uri);
            if (path != null) mHost.onWorkingDirectoryChanged(e.id, path, WorkingDirectory.hostFromUri(uri));
        }

        @Override
        public void onTerminalCursorStateChange(boolean state) {
            if (mCurrent != null) mTerminalView.setTerminalCursorBlinkerState(state, false);
        }
    };

    // ------------------------------------------------------------------ view client

    private final TerminalViewClient mViewClient = new TerminalViewClient() {
        @Override
        public float onScale(float scale) {
            if (scale < 0.92f || scale > 1.08f) {
                float next = mFontSp + (scale > 1f ? 1f : -1f);
                next = Math.max(MIN_FONT_SP, Math.min(MAX_FONT_SP, next));
                if (next != mFontSp) {
                    setFontSizeSp(next);
                    mHost.onFontSizeChanged(mFontSp);
                }
                return 1.0f;
            }
            return scale;
        }

        @Override
        public void onSingleTapUp(MotionEvent e) {
            mSearchTerminalChosen = true; // fix49 (UX45B-1): a tap on the terminal = typing goes to the shell
            settleTerminalChoice(); // 1.2 term12 (SEC45C-2): TerminalView focused itself first; a field that kept focus wins
            if (!inputOpen()) return; // fix9-bind: no keyboard / link of another session's screen
            if (openUrlAt(e)) return;
            if (!mImeVisible) showKeyboard();
        }

        @Override
        public boolean shouldBackButtonBeMappedToEscape() {
            // 1.2 term12 (ux-vc45c N2): Back over an open find bar closes the bar (never ESC to the shell)
            return !mSearchOpen && InputGate.backIsEscape(mBackIsEscape, inputOpen()); // fix9-bind: closed = Back stays Back
        }

        @Override
        public boolean shouldEnforceCharBasedInput() {
            return mImePolicy == IME_VISIBLE_PASSWORD;
        }

        @Override
        public boolean shouldUseCtrlSpaceWorkaround() {
            return false;
        }

        @Override
        public boolean isTerminalViewSelected() {
            return true;
        }

        @Override
        public void copyModeChanged(boolean copyMode) {
        }

        @Override
        public boolean onKeyDown(int keyCode, KeyEvent e, TerminalSession session) {
            // sec-0.4 SN-8 (vc29): a held key's repeats are typed only if the terminal saw that press start (a hardware
            // Enter held on a chip's long-press must not run what the chip only typed).
            if (mHeldKeys.dropDown(keyCode, e.getRepeatCount(), e.getDownTime(), e.isSystem(), e.getAction() == KeyEvent.ACTION_DOWN)) {
                return true;
            }
            if (KeyEvent.isModifierKey(keyCode)) return true; // don't let a bare Shift/Ctrl eat a sticky key-bar modifier
            if (!inputOpen()) {
                // fix9-bind (RC7-E02): the host selected a session that isn't this one (or none): typing is swallowed
                // (the view's own guard backs this), system keys go on to the platform. The workspace's chords and card
                // navigation were decided before the terminal saw the key.
                boolean sys = e.isSystem();
                if (!sys) dropped(InputGate.KIND_KEY, e.getRepeatCount());
                return InputGate.consumeKeyWhileClosed(sys);
            }
            // fix49 (review-ux-vc45b UX45B-1): find bar open, the user didn't choose the terminal → this key strayed here
            // (focus fell off the query field): it goes to the field, never to the shell.
            if (TermTextScale.searchKeyRoute(mSearchOpen, mSearchTerminalChosen, e.isSystem()) == TermTextScale.SEARCH_KEY_TO_FIELD) {
                // 1.2 term12 (ux-vc45c N5): a physical keyboard's key; (SEC45C-3) a multi-character event's text goes in too
                mStrayHw = e.getDeviceId() != android.view.KeyCharacterMap.VIRTUAL_KEYBOARD;
                if (e.getAction() == KeyEvent.ACTION_MULTIPLE && keyCode == KeyEvent.KEYCODE_UNKNOWN && e.getCharacters() != null) {
                    for (int cp : TermSearchRules.strayText(e.getCharacters())) mSearchBar.typeIntoField(cp);
                }
                strayToSearch(e.getUnicodeChar(e.getMetaState()), e.isCtrlPressed() || e.isAltPressed() || e.isMetaPressed());
                return true;
            }
            if (mCurrent == null) return false;
            if (isHolding(mCurrent)) return holdKey(keyCode, e); // 0.3 conn03: RECONNECTING: typing is held, not lost
            if (!mCurrent.session.isRunning()) {
                return keyCode != KeyEvent.KEYCODE_BACK; // ended session: swallow typing, let Back through
            }
            if (e.isCtrlPressed() && e.isShiftPressed()) {
                switch (keyCode) {
                    case KeyEvent.KEYCODE_V:
                        paste();
                        return true;
                    case KeyEvent.KEYCODE_C:
                        if (mTerminalView.isSelectingText()) {
                            String sel = mTerminalView.getSelectedText();
                            mSessionClient.onCopyTextToClipboard(session, sel);
                            mTerminalView.stopTextSelectionMode();
                        }
                        return true;
                    case KeyEvent.KEYCODE_EQUALS:
                    case KeyEvent.KEYCODE_PLUS:
                    case KeyEvent.KEYCODE_NUMPAD_ADD:
                        setFontSizeSp(mFontSp + 1);
                        mHost.onFontSizeChanged(mFontSp);
                        return true;
                    case KeyEvent.KEYCODE_MINUS:
                    case KeyEvent.KEYCODE_NUMPAD_SUBTRACT:
                        setFontSizeSp(mFontSp - 1);
                        mHost.onFontSizeChanged(mFontSp);
                        return true;
                    default:
                        break;
                }
            }
            // fix6: Ctrl+Tab no longer switches sessions here (it is the workspace's chrome-mode chord, F4-NIT-7, and
            // since RC4-01 it never reached this). Next / previous session is Ctrl+PageDown / Ctrl+PageUp, decided by the
            // host before the terminal sees the key (WorkspaceActivity + KeyRouting.sessionRoute, chip order). Should one
            // of these app chords still reach the terminal, it is swallowed: never typed as a Tab or ESC [6;5~ / [5;5~.
            if (KeyRouting.isReservedChord(keyCode, e.isCtrlPressed(), e.isShiftPressed(), e.isAltPressed(), e.isMetaPressed())) {
                return true;
            }
            if (keyCode == KeyEvent.KEYCODE_ENTER || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER) beforeEnter(mCurrent);
            scrollToBottomOnInput();
            return false;
        }

        @Override
        public boolean onKeyUp(int keyCode, KeyEvent e) {
            mHeldKeys.up(keyCode); // SN-8
            return false;
        }

        @Override
        public boolean onLongPress(MotionEvent event) {
            return false; // the view starts text selection
        }

        @Override
        public boolean readControlKey() {
            return mKeyBar.consumeCtrl();
        }

        @Override
        public boolean readAltKey() {
            return mKeyBar.consumeAlt();
        }

        @Override
        public boolean readShiftKey() {
            return false;
        }

        @Override
        public boolean readFnKey() {
            return false;
        }

        @Override
        public boolean onCodePoint(int codePoint, boolean ctrlDown, TerminalSession session) {
            if (!inputOpen()) return true; // fix9-bind (the view blocks before this; kept as the client's own guard)
            // fix49 (UX45B-1): soft-keyboard text that strayed to the terminal while the find bar is open → the field
            // 1.2 term12 (ux-vc45c N3): key-bar text (the terminal's labelled keys) still reaches the shell
            if (!mKeyBarText && TermTextScale.searchKeyRoute(mSearchOpen, mSearchTerminalChosen, false) == TermTextScale.SEARCH_KEY_TO_FIELD) {
                strayToSearch(codePoint, ctrlDown);
                return true;
            }
            if (isHolding(mCurrent)) { // 0.3 conn03: soft keyboard / key-bar text while RECONNECTING
                HeldKeys h = heldFor(mCurrent.id);
                if (h.codePoint(codePoint, ctrlDown)) heldChanged(mCurrent.id); else h.drop();
                return true;
            }
            if (mCurrent == null || !mCurrent.session.isRunning()) return true;
            if (codePoint == '\r' && !ctrlDown) beforeEnter(mCurrent);
            scrollToBottomOnInput();
            return false;
        }

        @Override
        public void onEmulatorSet() {
            applyPaletteToSessions(); // RC9-E12: the new emulator may have copied another screen's global scheme
            mTerminalView.setTerminalCursorBlinkerState(false, false);
        }

        @Override public void logError(String tag, String message) { }
        @Override public void logWarn(String tag, String message) { }
        @Override public void logInfo(String tag, String message) { }
        @Override public void logDebug(String tag, String message) { }
        @Override public void logVerbose(String tag, String message) { }
        @Override public void logStackTraceWithMessage(String tag, String message, Exception e) { }
        @Override public void logStackTrace(String tag, Exception e) { }
    };

    boolean openUrlAt(MotionEvent ev) {
        Entry cur = mCurrent;
        TerminalEmulator emu = cur == null ? null : cur.session.getEmulator();
        if (emu == null || emu.isMouseTrackingActive()) return false;
        int[] cr = mTerminalView.getColumnAndRow(ev, true);
        ScreenText.Line line = ScreenText.logicalLine(emu, cr[1]);
        int idx = line.charIndexAt(cr[0], cr[1]);
        if (idx < 0) return false;
        String url = UrlFinder.urlAt(line.fullText, idx);
        if (url == null) return false;
        mTerminalView.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
        if (mHost.onOpenUrl(url)) return true;
        String target = url.regionMatches(true, 0, "www.", 0, 4) ? "https://" + url : url;
        try {
            Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(target));
            i.addCategory(Intent.CATEGORY_BROWSABLE);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            getContext().startActivity(i);
        } catch (ActivityNotFoundException | SecurityException ignored) {
            return false;
        }
        return true;
    }

    // ------------------------------------------------------------------ 1.1 term11: find in scrollback

    /** Told when the search bar opens or closes (the host enables its Back handler while it is open). */
    public interface SearchListener {
        void onSearchOpenChanged(boolean open);
    }

    public void setSearchListener(SearchListener l) {
        mSearchListener = l;
    }

    public boolean isSearchOpen() {
        return mSearchOpen;
    }

    /**
     * 1.2.8 fix63 (rev-vc55b NIT-4): the open find bar's fixed name for {@code v} (field / count / case / older / newer /
     * close, {@link TermSearchBar#controlName}) for the workspace's ConsoluKeys diagnostics, else null. Never user text.
     */
    public String searchControlName(android.view.View v) {
        return isInSearchBar(v) ? mSearchBar.controlName(v) : null;
    }

    /**
     * 1.2 int12 (term12 N8): {@code v} is the open find bar or one of its controls (the workspace presses a focused bar
     * button with Enter / Space / D-pad centre, {@link KeyRouting#findBarPress}).
     */
    public boolean isInSearchBar(android.view.View v) {
        if (!mSearchOpen || v == null) return false;
        for (android.view.View p = v; p != null; ) {
            if (p == mSearchBar) return true;
            android.view.ViewParent pp = p.getParent();
            p = pp instanceof android.view.View ? (android.view.View) pp : null;
        }
        return false;
    }

    /** 1.2.6 fix59: the selection toolbar's Search; a selection cut at the query limit says so (same toast + throttle). */
    void openSearchFromSelection(String selectedText) {
        openSearch(searchSeed(selectedText));
        if (TermSearch.seedTruncated(selectedText) && mSearchBar != null) mSearchBar.notifyQueryLimit();
    }

    /** See {@link TermSearch#seed}. */
    static String searchSeed(String selected) {
        return TermSearch.seed(selected);
    }

    /**
     * Opens the find bar over the terminal (or refocuses it). {@code initial} non-null replaces the query (the selection
     * toolbar's Search); null keeps the last one. Text is searched on this device only: nothing leaves the phone.
     */
    public void openSearch(String initial) {
        if (mTerminalView.isSelectingText()) mTerminalView.stopTextSelectionMode();
        boolean was = mSearchOpen;
        mSearchOpen = true;
        if (!was) mSearchLossLogged = false; // 1.2.2 fix55
        if (!was) mSearchKeysSaid = false; // 1.2.5 fix58: the key-bar line is said once per search
        mSearchTerminalChosen = false; // fix49 (UX45B-1): typing goes to the bar until the user picks the terminal
        // fix49 (UX45B-1): decide one row or two before the first visible frame (and before the field takes focus), so no
        // re-arrange happens under the focused field; a width change later re-decides from onSizeChanged.
        // 1.2 term12 (ux-vc45c N6): a GONE bar keeps its last width (stale after a rotation while closed): the frame decides.
        int fw = mFrame.getWidth() - 2 * TermRes.dpi(getContext(), 8);
        int bw = mFrame.getWidth() > 0 ? fw : mSearchBar.getWidth();
        mSearchBar.prepare(bw);
        mSearchRoom &= ~TermSearchRules.ROOM_PARK_BAR; // 1.2.1 fix54 (E47-3): ⋮ › Search brings a bar that stepped aside back
        mSearchBar.setVisibility(VISIBLE);
        mTerminalView.setScrollPinned(true);
        mTerminalView.setCellMarks(mSearch);
        if (initial != null) mSearchBar.setQuery(initial);
        mSearchBar.setCaseSensitive(mSearch.isCaseSensitive());
        boolean typing = initial == null || initial.isEmpty();
        if (typing) mSearchBar.armTypeAhead(); // 1.2 term12 (E46-3): keys before the keyboard binds go to the query
        mSearchBar.focusField(typing);
        // 1.2.1 fix54 (E47-2): reopened with the old query: it is selected whole, so typing replaces it
        if (TermSearchRules.selectOldQuery(initial != null, mSearchBar.query().length())) mSearchBar.selectQuery();
        mSearch.setQuery(mSearchBar.query());
        runSearch(true);
        post(mSearchRoomCheck); // 1.2 term12 (E46-1)
        if (!was && mSearchListener != null) mSearchListener.onSearchOpenChanged(true);
    }

    /**
     * 1.2.2 fix55 (DC-2): a virtual key (adb input, a test driver, a remote-control app; never the soft keyboard) that
     * reaches the terminal before the IME while the find bar is open and the terminal wasn't chosen goes to the query
     * here ({@link TermSearchRules#strayBeforeIme}), not through an input method still bound to the terminal, which could
     * drop it on an inactive connection. The post-IME stray route ({@link #strayToSearch}) stays for everything else.
     */
    @Override
    public boolean dispatchKeyEventPreIme(KeyEvent e) {
        if (strayBeforeIme(e)) return true;
        return super.dispatchKeyEventPreIme(e);
    }

    private boolean strayBeforeIme(KeyEvent e) {
        int k = e.getKeyCode(), a = e.getAction();
        if (a == KeyEvent.ACTION_UP) {
            if (!mStrayPreImeDown.get(k)) return false;
            mStrayPreImeDown.delete(k);
            return true;
        }
        if (mSearchBar == null || mTerminalView == null) return false;
        if (!mSearchOpen || mSearchTerminalChosen) return false; // rev-vc49 N2: cheap checks first
        boolean virt = TermSearchBar.isVirtualKey(e);
        boolean tf = mTerminalView.isFocused();
        boolean mods = e.isCtrlPressed() || e.isAltPressed() || e.isMetaPressed();
        if (a == KeyEvent.ACTION_MULTIPLE && k == KeyEvent.KEYCODE_UNKNOWN && e.getCharacters() != null) {
            if (!mSearchOpen || mSearchTerminalChosen || !tf || !virt || e.isSystem() || mods) return false;
            for (int cp : TermSearchRules.strayText(e.getCharacters())) mSearchBar.typeIntoField(cp);
            mStrayHw = false;
            strayToSearch(0, false); // focus only (0 is never typed)
            return true;
        }
        if (a != KeyEvent.ACTION_DOWN) return false;
        int cp = e.getUnicodeChar(e.getMetaState());
        if (!TermSearchRules.strayBeforeIme(mSearchOpen, mSearchTerminalChosen, tf, virt, cp, e.isSystem(),
            e.isCtrlPressed(), e.isAltPressed(), e.isMetaPressed())) return false;
        mStrayHw = false;
        strayToSearch(cp, false);
        mStrayPreImeDown.put(k, true);
        return true;
    }

    /**
     * fix49 (review-ux-vc45b UX45B-1): a key / character reached the terminal while the find bar was open and the user hadn't
     * chosen the terminal: nothing goes to the session; the field takes focus (+ keyboard) and a printable character is
     * typed into it ({@link TermTextScale#searchFieldTakes}), so neither the query nor the shell gets a surprise.
     */
    private void strayToSearch(int codePoint, boolean ctrlOrAlt) {
        boolean hw = mStrayHw;
        mStrayHw = false;
        // 1.2.1 C34 (rev-vc48 R48-2): arm the type-ahead first (before this key is typed), so keys typed while the
        // keyboard comes up still land in order
        if (!mSearchBar.fieldHasFocus()) mSearchBar.armTypeAhead();
        if (TermTextScale.searchFieldTakes(codePoint, ctrlOrAlt)) mSearchBar.typeIntoField(codePoint);
        // 1.2 term12 (ux-vc45c N5): a key from a physical keyboard refocuses the field without popping the soft keyboard
        if (!mSearchBar.fieldHasFocus()) {
            if (hw) mSearchBar.focusField(false);
            else mSearchBar.focusField(true);
        }
    }

    /** Closes the find bar: highlights go, the view stays where it is (new output brings it back to the bottom). */
    public void closeSearch() {
        if (!mSearchOpen) return;
        mSearchOpen = false;
        removeCallbacks(mSearchTyped);
        removeCallbacks(mSearchLive);
        removeCallbacks(mSearchAnnounce);
        mSearchDirtySince = 0;
        boolean hadFocus = mSearchBar.fieldHasFocus();
        // 1.2.1 fix54 (DC-2): the keyboard goes only if it was the query's; with the terminal chosen it serves the shell
        if (TermSearchRules.closeHidesIme(hadFocus)) mSearchBar.hideIme();
        removeCallbacks(mSearchRefocus);
        mSearchLossStack = null; // 1.2.2 fix55 (rev-vc49 N5)
        mStrayPreImeDown.clear(); // 1.2.2 fix55 (rev-vc49 N1): no strayed DOWN outlives the bar
        mSearchBar.setVisibility(GONE);
        mSearch.clear();
        mTerminalView.setCellMarks(null);
        mTerminalView.setScrollPinned(false);
        if (hadFocus) mTerminalView.requestFocus();
        if (mSearchRoom != 0) { mSearchRoom = 0; updateChromeVisibility(); } // 1.2 term12 / 1.2.1 fix54: chrome back
        if (mSearchListener != null) mSearchListener.onSearchOpenChanged(false);
    }

    private final Runnable mSearchTyped = new Runnable() {
        @Override
        public void run() {
            if (!mSearchOpen) return;
            // fix48b (UX45-7): the count shows now; TalkBack hears it once typing has paused (mSearchAnnounce)
            if (mSearch.setQuery(mSearchBar.query())) runSearch(false);
            removeCallbacks(mSearchAnnounce);
            postDelayed(mSearchAnnounce, searchAnnounceDelay());
        }
    };

    /** fix48b (UX45-7): delay after the typed search ran until its announcement (idle time counted from the last key). */
    static long searchAnnounceDelay() {
        return Math.max(0, SEARCH_ANNOUNCE_IDLE_MS - SEARCH_TYPE_DEBOUNCE_MS);
    }

    private final Runnable mSearchAnnounce = new Runnable() {
        @Override
        public void run() {
            if (mSearchOpen) mSearchBar.announceCount();
        }
    };

    private final Runnable mSearchLive = new Runnable() {
        @Override
        public void run() {
            mSearchDirtySince = 0;
            if (!mSearchOpen) return;
            refreshSearch();
        }
    };

    /** New output while searching: refresh 350 ms after it pauses, and at least every 1.5 s while it keeps coming. */
    private void scheduleSearchRefresh() {
        long now = SystemClock.uptimeMillis();
        if (mSearchDirtySince == 0) mSearchDirtySince = now;
        removeCallbacks(mSearchLive);
        postDelayed(mSearchLive, searchRefreshDelay(now, mSearchDirtySince, mSearch.lastSearchNanos));
    }

    static long searchRefreshDelay(long now, long dirtySince) {
        return TermSearch.refreshDelay(now, dirtySince, SEARCH_LIVE_DEBOUNCE_MS, SEARCH_LIVE_MAX_MS);
    }

    /** fix48 (SEC45-3): after a slow scan, live refreshes come less often (≤ ~5% of the main thread, see liveMaxMs). */
    static long searchRefreshDelay(long now, long dirtySince, long lastScanNanos) {
        return TermSearch.refreshDelay(now, dirtySince, SEARCH_LIVE_DEBOUNCE_MS,
            TermSearch.liveMaxMs(SEARCH_LIVE_MAX_MS, lastScanNanos));
    }

    private TerminalBuffer searchBuffer() {
        Entry cur = mCurrent;
        TerminalEmulator emu = cur == null ? null : cur.session.getEmulator();
        return emu == null ? null : emu.getScreen();
    }

    /** A new query / case / session: search everything, current = the newest match at or above the view's bottom. */
    private void runSearch(boolean announce) {
        TerminalBuffer buf = searchBuffer();
        if (buf == null || mSearch.query().isEmpty()) {
            mSearch.clear();
            mSearchBar.setCount(0, 0, false, false);
            mTerminalView.invalidate();
            return;
        }
        int bottom = mTerminalView.getTopRow() + buf.getScreenRows() - 1;
        mSearch.search(buf, bottom);
        showCurrent(announce);
    }

    /** Live output / a trim: same query again; the current match stays on the same text; the view doesn't move. */
    private void refreshSearch() {
        TerminalBuffer buf = searchBuffer();
        if (buf == null || mSearch.query().isEmpty()) return;
        mSearch.refresh(buf);
        mSearchBar.setCount(mSearch.currentNumber(), mSearch.count(), mSearch.isCapped(), false);
        mTerminalView.invalidate();
    }

    private void stepSearch(int dir) {
        if (!mSearchOpen) return;
        TerminalBuffer buf = searchBuffer();
        if (buf == null) return;
        if (!mSearch.isCurrentFor(buf)) mSearch.refresh(buf);
        if (mSearch.count() == 0) {
            mSearchBar.setCount(0, 0, false, true);
            return;
        }
        mSearch.step(dir);
        showCurrent(true);
    }

    /** Scrolls the current match into the rows the bar doesn't cover, updates the count, redraws. */
    private void showCurrent(boolean announce) {
        TerminalBuffer buf = searchBuffer();
        mSearchBar.setCount(mSearch.currentNumber(), mSearch.count(), mSearch.isCapped(), announce);
        if (buf != null) {
            int first = mSearch.currentExternalRow(buf);
            int last = mSearch.currentEndExternalRow(buf);
            if (first != Integer.MIN_VALUE) mTerminalView.revealRows(first, last == Integer.MIN_VALUE ? first : last, coveredRows());
        }
        mTerminalView.invalidate();
    }

    /** Terminal rows hidden under the search bar (it floats over the top of the terminal). */
    private int coveredRows() {
        int cell = mTerminalView.getCellHeight();
        if (!mSearchOpen || cell <= 0 || mSearchBar.getHeight() == 0) return mSearchOpen ? 2 : 0;
        int px = mSearchBar.getBottom() - mTerminalView.getTop();
        return px <= 0 ? 0 : (px + cell - 1) / cell;
    }

    /** term11: what the scrollback budget reads from this screen during a memory trim. */
    private final TermSessions.ViewState mBudgetView = new TermSessions.ViewState() {
        @Override
        public TerminalSession shownSession() {
            Entry cur = mCurrent;
            return cur == null || !mAttached ? null : cur.session;
        }

        @Override
        public int scrolledBackRows() {
            return Math.max(0, -mTerminalView.getTopRow());
        }

        @Override
        public boolean isSelectingText() {
            return mTerminalView.isSelectingText();
        }

        @Override
        public void onScrollbackTrimmed() {
            // Rows dropped from this screen's session, at the oldest end. fix48 (SEC45-5): the view stays where it is,
            // only clamped to the rows still held (onScreenUpdated() jumped to the live bottom); then the search is re-run.
            mTerminalView.clampTopRow();
            if (mSearchOpen) refreshSearch();
            mTerminalView.invalidate();
            // 1.2 term12 (UX45-10): not silent: one notice per burst (TermSessions calls this only when rows were dropped)
            if (mTrimBurst.onTrim(SystemClock.uptimeMillis(), 1)) showTrimNotice();
        }
    };

    /** 1.2 term12 (UX45-10): the trim notice's look: the card + muted text of the bar / banner (theme-aware). */
    private void styleTrimNotice() {
        TextView n = mTrimNotice;
        if (n == null || mTheme == null) return;
        Context c = getContext();
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(mTheme.card);
        bg.setCornerRadius(TermRes.dp(c, 18));
        bg.setStroke(Math.max(1, TermRes.dpi(c, 1)), mTheme.chipLine);
        n.setBackground(bg);
        n.setTextColor(mTheme.muted);
        n.setElevation(TermRes.dp(c, 2));
    }

    /** 1.2 term12 (UX45-10): shows the notice (under the find bar when it is open) and tells TalkBack. */
    private void showTrimNotice() {
        if (!mAttached) return;
        String text = TermRes.string(getContext(), "p12t_trim_notice", "Older output trimmed to save memory");
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) mTrimNotice.getLayoutParams();
        int top = TermRes.dpi(getContext(), 12) + (mSearchOpen && mSearchBar.getHeight() > 0 ? mSearchBar.getBottom() : 0);
        if (lp.topMargin != top) {
            lp.topMargin = top;
            mTrimNotice.setLayoutParams(lp);
        }
        removeCallbacks(mTrimNoticeHide);
        mTrimNotice.animate().cancel();
        mTrimNotice.setAlpha(1f);
        mTrimNotice.setVisibility(VISIBLE);
        announceForAccessibility(text);
        // 1.2 fix52 (ux-vc47 N1): as long as the accessibility settings ask for (Stage.Snack does the same).
        android.view.accessibility.AccessibilityManager am = (android.view.accessibility.AccessibilityManager)
            getContext().getSystemService(Context.ACCESSIBILITY_SERVICE);
        long ms = am == null ? TRIM_NOTICE_MS
            : am.getRecommendedTimeoutMillis((int) TRIM_NOTICE_MS, android.view.accessibility.AccessibilityManager.FLAG_CONTENT_TEXT);
        postDelayed(mTrimNoticeHide, Math.max(TRIM_NOTICE_MS, ms));
    }

    /** 1.2 fix52 (ux-vc47 N2): the notice belongs to the session that trimmed: gone at once on a switch, burst reset. */
    private void hideTrimNoticeNow() {
        removeCallbacks(mTrimNoticeHide);
        mTrimNotice.animate().cancel();
        mTrimNotice.setVisibility(GONE);
        mTrimBurst.reset();
    }

    /** Tests / diagnostics: the trim notice is showing. */
    boolean trimNoticeShowing() {
        return mTrimNotice.getVisibility() == VISIBLE;
    }

    private final Runnable mSearchRoomCheck = new Runnable() {
        @Override
        public void run() {
            checkSearchRoom();
        }
    };

    /**
     * 1.2.3 fix56 (E47-1 / DC-2): with the query focused, a measure pass that would leave the terminal frame (the bar's
     * parent) shorter than the bar's top row hides the tabs, suggestion row and key bar right here and measures again,
     * so the field never sits in a 0-size frame (Android would clear its focus: {@link TermSearchRules#frameGuard}).
     * The posted room check ({@link #checkSearchRoom}) keeps them hidden from this baseline and brings them back later.
     */
    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec);
        if (mSearchBar == null || mFrame == null) return;
        // rev-vc50 S2/N4: at least the bar's last measured cover (top margin + its rows at Largest text), never < 56 dp
        if (mGuardMinPx == 0) mGuardMinPx = TermRes.dpi(getContext(), 56);
        int add = TermSearchRules.frameGuard(mSearchOpen, mSearchBar.fieldHasFocus(), mSearchBar.getVisibility() == VISIBLE,
            mSearchRoom, mFrame.getMeasuredHeight(), TermSearchRules.guardMinPx(mGuardMinPx, mSearchCoverPx));
        if (add == 0) return;
        // rev-vc50 N1: the tabs may be counted when the "tight" rule would hide them anyway: errs toward staying aside
        if ((add & TermSearchRules.ROOM_HIDE_CHROME) != 0) mSearchChromePx = measuredShown(mTabs) + measuredShown(mSuggestions);
        if ((add & TermSearchRules.ROOM_HIDE_KEYS) != 0) mSearchKeysPx = measuredShown(mKeyBar);
        mSearchRoom |= add;
        updateChromeVisibility();
        super.onMeasure(widthMeasureSpec, heightMeasureSpec);
    }

    private static int measuredShown(View v) {
        return v == null || v.getVisibility() == GONE ? 0 : v.getMeasuredHeight();
    }

    /**
     * 1.2 term12 (E46-1): with the bar open, the terminal keeps at least {@link TermSearchRules#MIN_TERMINAL_ROWS} rows
     * visible under it: if it wouldn't (Largest text, keyboard up, a short screen), the tabs and the suggestion row step
     * aside while the bar is open (hysteresis: the rows they'd take back are counted before they return).
     */
    private void checkSearchRoom() {
        int was = mSearchRoom;
        int now = 0;
        // 1.2.3 fix56: a terminal at 0 height (collapsed frame) decides nothing: what stepped aside stays aside (rev-vc50
        // N3: every way out re-runs this check: keyboard down / rotation resize the frame, closeSearch resets the room,
        // a terminal tap or field focus change posts it)
        if (mSearchOpen && mAttached && mTerminalView.getHeight() <= 0 && was != 0) return;
        if (mSearchOpen && mAttached && mTerminalView.getHeight() > 0) {
            // 1.2.1 fix54: decided from the baseline (what this rule hid counted back), so hiding never flips it back
            int chrome = (was & TermSearchRules.ROOM_HIDE_CHROME) != 0 ? mSearchChromePx : shownHeight(mTabs) + shownHeight(mSuggestions);
            int keys = (was & TermSearchRules.ROOM_HIDE_KEYS) != 0 ? mSearchKeysPx : shownHeight(mKeyBar);
            int base = mTerminalView.getHeight() - ((was & TermSearchRules.ROOM_HIDE_CHROME) != 0 ? chrome : 0)
                - ((was & TermSearchRules.ROOM_HIDE_KEYS) != 0 ? keys : 0);
            // 1.2.3 fix56: with everything shown the frame was 0 high: "no room" (roomPlan treats ≤ 0 as not laid out)
            boolean collapsed = was != 0 && base <= 0;
            if (collapsed) base = 1;
            // 1.2.3 fix56 (rev-vc50 S1): nothing measurable (bar cover / cell 0) decides nothing either, else show-all →
            // collapse → frame guard hides → show-all again would repeat every frame
            int cover = searchCoverPx();
            if (cover > 0) mSearchCoverPx = cover;
            if (was != 0 && (cover <= 0 || mTerminalView.getCellHeight() <= 0)) return;
            // 1.2.1 C34 (rev-vc48 R48-3): the bar parks only while the soft keyboard is up (it's what takes the room);
            // with a hardware keyboard / no IME it stays on screen, so it never vanishes for good.
            boolean chosen = mSearchTerminalChosen && !mSearchBar.fieldHasFocus() && mImeVisible;
            now = TermSearchRules.roomPlan(base, searchCoverPx(), chrome, keys, chosen, mTerminalView.getCellHeight());
            // 1.2.3 fix56 (rev-vc50 S3): the terminal chosen after a collapse: the tabs + suggestion row stay aside with
            // the parked bar, so the terminal the keys type into isn't left ~0 rows high (its key bar stays)
            if (collapsed && (now & TermSearchRules.ROOM_PARK_BAR) != 0) now |= TermSearchRules.ROOM_HIDE_CHROME;
            if ((now & TermSearchRules.ROOM_HIDE_CHROME) != 0) mSearchChromePx = chrome;
            if ((now & TermSearchRules.ROOM_HIDE_KEYS) != 0) mSearchKeysPx = keys;
        }
        if (now == was) return;
        mSearchRoom = now;
        updateChromeVisibility();
    }

    /**
     * 1.2.1 fix54 (E47-3): how far the bar at its natural height (never squeezed by a short frame) reaches into the
     * terminal: its top margin + its height measured unconstrained at the frame's width. 0 = not measurable yet.
     */
    private int searchCoverPx() {
        android.view.ViewGroup.LayoutParams lp = mSearchBar.getLayoutParams();
        int top = lp instanceof MarginLayoutParams ? ((MarginLayoutParams) lp).topMargin : 0;
        int side = lp instanceof MarginLayoutParams ? ((MarginLayoutParams) lp).leftMargin + ((MarginLayoutParams) lp).rightMargin : 0;
        int w = mFrame.getWidth() - side;
        if (w <= 0) return 0;
        mSearchBar.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
        int h = mSearchBar.getMeasuredHeight();
        return h <= 0 ? 0 : Math.max(0, top - mTerminalView.getTop()) + h;
    }

    /** 1.2.2 fix55 (DC-2 diagnosis): the current call chain, for {@link TermSearchRules#callerLine} (never logged as is). */
    private static Throwable lossCaller() {
        return new Throwable("find field focus lost");
    }

    /** 1.2.1 fix54 (DC-2): gives the field its focus back after a focus move nobody chose ({@link TermSearchRules#refocusField}). */
    private final Runnable mSearchRefocus = new Runnable() {
        @Override
        public void run() {
            Throwable loss = mSearchLossStack;
            mSearchLossStack = null;
            boolean refocus = TermSearchRules.refocusField(mSearchOpen, mSearchBar.getVisibility() == VISIBLE, mSearchTerminalChosen,
                mTerminalView.isFocused(), isInTouchMode(), mSearchBar.fieldHasFocus(), mTerminalView.isSelectingText());
            // 1.2.2 fix55 (DC-2 diagnosis, rev-vc48 R48-1 kept): one line per bar open, only for a loss nobody chose
            // (fixed text, flags and class/method names; never the typed text)
            if (loss != null && mSearchOpen && !mSearchTerminalChosen && !mSearchLossLogged) {
                mSearchLossLogged = true;
                Log.i(FIND_TAG, "find field focus lost, unchosen: refocus=" + refocus
                    + " barShown=" + (mSearchBar.getVisibility() == VISIBLE) + " termFocused=" + mTerminalView.isFocused()
                    + " touch=" + isInTouchMode() + " selecting=" + mTerminalView.isSelectingText() + " via "
                    + TermSearchRules.callerLine(loss.getStackTrace(), 40));
            }
            if (!refocus) return;
            Log.i(FIND_TAG, "find field focus restored");
            mSearchBar.armTypeAhead();
            mSearchBar.focusField(mImeVisible);
        }
    };

    private static int shownHeight(View v) {
        return v.getVisibility() == GONE ? 0 : v.getHeight();
    }

    // ------------------------------------------------------------------ two-finger scrollback

    /**
     * Holds the terminal. A two-finger vertical swipe (fingers moving together, span roughly constant) is taken over
     * here as fast scrollback: 3 rows per row of finger travel in the normal buffer, PageUp/PageDown in full-screen
     * apps without mouse reporting (less, man, vim), wheel events when the app asked for the mouse (tmux, htop).
     * Pinches (span changing) stay with the terminal view, which zooms the font. One-finger drag keeps Termux's scroll.
     */
    final class TermFrame extends FrameLayout {
        private static final int UNDECIDED = 0, SCROLL = 1, PINCH = 2;
        private int mMode = UNDECIDED;
        private float mFocusY0, mSpan0, mLastFocusY, mAccum;
        private final int mSlop;

        TermFrame(Context c) {
            super(c);
            mSlop = ViewConfiguration.get(c).getScaledTouchSlop();
        }

        /** fix9-bind (RC7-E02): a gesture whose DOWN went to the terminal and hasn't ended yet. */
        private boolean mGestureLive;

        /**
         * fix9-bind (RC7-E02): while the input gate is closed no touch reaches the terminal (taps, drags, flings, mouse
         * clicks / middle-click paste, long-press selection, pinch): a gesture already under way gets one ACTION_CANCEL,
         * the rest is swallowed here. (The workspace's opaque card already takes every new touch then.)
         */
        @Override
        public boolean dispatchTouchEvent(MotionEvent ev) {
            int d = InputGate.touch(inputOpen(), mGestureLive);
            if (d == InputGate.TOUCH_CANCEL) cancelGesture();
            if (d != InputGate.TOUCH_DISPATCH) return true;
            boolean r = super.dispatchTouchEvent(ev);
            mGestureLive = InputGate.gestureLiveAfter(d, ev.getActionMasked(), mGestureLive);
            return r;
        }

        /** Ends a gesture under way in the terminal (ACTION_CANCEL to its touch target); no-op without one. */
        void cancelGesture() {
            if (!mGestureLive) return;
            mGestureLive = false;
            long now = SystemClock.uptimeMillis();
            MotionEvent c = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, 0f, 0f, 0);
            super.dispatchTouchEvent(c);
            c.recycle();
            mMode = UNDECIDED;
        }

        /** fix9-bind (RC7-E02): no mouse wheel (or other pointer motion) reaches the terminal while the gate is closed. */
        @Override
        public boolean dispatchGenericMotionEvent(MotionEvent ev) {
            if (!InputGate.dispatchGenericMotion(inputOpen())) {
                if (ev.getActionMasked() == MotionEvent.ACTION_SCROLL) dropped(InputGate.KIND_SCROLL, 0);
                return false;
            }
            return super.dispatchGenericMotionEvent(ev);
        }

        /** ux-fix M1: the terminal's floating selection toolbar keeps Copy / Paste only (see SelectionMenu). */
        @Override
        public android.view.ActionMode startActionModeForChild(View originalView, android.view.ActionMode.Callback callback, int type) {
            if (originalView == mTerminalView && callback != null) {
                return super.startActionModeForChild(originalView, SelectionMenu.wrap(callback, true), type); // term11: + Search
            }
            return super.startActionModeForChild(originalView, callback, type);
        }

        private float focusY(MotionEvent ev) {
            float sum = 0;
            int n = Math.min(2, ev.getPointerCount());
            for (int i = 0; i < n; i++) sum += ev.getY(i);
            return sum / n;
        }

        private float span(MotionEvent ev) {
            if (ev.getPointerCount() < 2) return 0;
            float dx = ev.getX(0) - ev.getX(1), dy = ev.getY(0) - ev.getY(1);
            return (float) Math.sqrt(dx * dx + dy * dy);
        }

        @Override
        public boolean onInterceptTouchEvent(MotionEvent ev) {
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    mMode = UNDECIDED;
                    return false;
                case MotionEvent.ACTION_POINTER_DOWN:
                    if (ev.getPointerCount() == 2 && !mTerminalView.isSelectingText()) {
                        mMode = UNDECIDED;
                        mFocusY0 = mLastFocusY = focusY(ev);
                        mSpan0 = span(ev);
                        mAccum = 0;
                    } else {
                        mMode = PINCH; // 3+ fingers or selecting: leave it alone
                    }
                    return false;
                case MotionEvent.ACTION_MOVE:
                    if (ev.getPointerCount() != 2 || mMode != UNDECIDED) return false;
                    float dy = focusY(ev) - mFocusY0;
                    float dspan = Math.abs(span(ev) - mSpan0);
                    if (dspan > mSlop * 2) {
                        mMode = PINCH;
                        return false;
                    }
                    if (Math.abs(dy) > mSlop * 2 && dspan < Math.abs(dy) * 0.5f) {
                        mMode = SCROLL;
                        mLastFocusY = focusY(ev);
                        return true; // the terminal view gets ACTION_CANCEL
                    }
                    return false;
                default:
                    return false;
            }
        }

        @Override
        public boolean onTouchEvent(MotionEvent ev) {
            if (mMode != SCROLL) return false;
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_MOVE: {
                    if (ev.getPointerCount() < 2) return true;
                    float fy = focusY(ev);
                    mAccum += fy - mLastFocusY;
                    mLastFocusY = fy;
                    scrollRows(mAccum);
                    return true;
                }
                case MotionEvent.ACTION_POINTER_UP:
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    if (ev.getActionMasked() != MotionEvent.ACTION_POINTER_UP) mMode = UNDECIDED;
                    return true;
                default:
                    return true;
            }
        }

        private void scrollRows(float accum) {
            if (!inputOpen()) return; // fix9-bind (RC7-E02)
            Entry cur = mCurrent;
            TerminalEmulator emu = cur == null ? null : cur.session.getEmulator();
            int cell = mTerminalView.getCellHeight();
            if (emu == null || cell <= 0) return;
            boolean fullScreenKeys = emu.isAlternateBufferActive() && !emu.isMouseTrackingActive();
            float step = fullScreenKeys ? cell * 3f : cell;
            int steps = (int) (accum / step);
            if (steps == 0) return;
            mAccum -= steps * step;
            // Fingers moving down = look at older output = scroll up.
            if (fullScreenKeys) {
                int key = steps > 0 ? KeyEvent.KEYCODE_PAGE_UP : KeyEvent.KEYCODE_PAGE_DOWN;
                for (int i = 0; i < Math.abs(steps); i++) mTerminalView.handleKeyCode(key, 0);
            } else {
                mTerminalView.scrollByRows(-steps * 3);
            }
        }
    }
}

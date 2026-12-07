package com.lulabs.consolu.term;

import android.content.Context;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.graphics.drawable.RippleDrawable;
import android.content.res.ColorStateList;
import android.text.Editable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.Selection;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.view.inputmethod.InputConnectionWrapper;
import android.view.inputmethod.InputMethodManager;
import android.os.LocaleList;
import android.os.SystemClock;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Locale;

/**
 * Lu Labs (Consolu 1.1, term11, UX10-18): the compact find-in-scrollback bar laid over the top of the terminal.
 * <p>
 * Field · 「3 / 17」 · Aa · ↑ (older) · ↓ (newer) · ✕. Every control is a 48 dp target with a spoken label; labels follow
 * the font scale up to {@link TermTextScale#CHIP_MAX} (the term10 chrome cap). fix48b (UX45-1): one row or two is
 * decided from the measured room ({@link TermTextScale#stackSearchBar}: the field keeps at least its hint / 120 dp next to
 * the widest count and the fixed controls, else the controls move to a second row under the field), re-decided on every
 * width change (rotation, split screen), so nothing is squeezed or clipped at 360 dp / Largest; on one row a query
 * without hits shows the compact 「0 / 0」 (TalkBack still hears "No matches"). 1.2 term12 (E46-2): in a Chinese UI the
 * field asks the keyboard for an ASCII layout first (imeHintLocales en-US, then the system locale; same as EditorFind) —
 * commands, paths and log words are the common query; 注音 is one switch away. 1.2 term12 (E46-1 / UX45B-3): when the
 * full row doesn't fit, a compact ONE row (count drawn inside the field's end, 48/44/40 dp controls) comes before the
 * two-row fallback ({@link TermSearchRules#barLayout}). 1.2 term12 (E46-3): keys that arrive before the keyboard has bound
 * to the field go straight into the query ({@link QueryField}). Enter = older match, Shift+Enter = newer, Esc = close. The bar only
 * reports intents; {@link TerminalScreen} runs the (on-device) search.
 */
final class TermSearchBar extends LinearLayout {

    interface Listener {
        void onQueryChanged(String query);

        /** +1 = older match, -1 = newer. */
        void onStep(int dir);

        void onCaseToggled(boolean caseSensitive);

        void onCloseRequested();

        /** fix49 (UX45B-1): the query field took focus (typing goes to the bar again). */
        void onFieldFocused();

        /** 1.2.1 fix54 (DC-2): the query field lost focus (the screen decides whether it takes it back). */
        void onFieldFocusLost();
    }

    private final QueryField mField;
    private final TextView mCount;
    private final TextView mCase;
    private final ImageView mOlder, mNewer, mClose;
    private final LinearLayout mControls;
    private Listener mListener;
    private boolean mCaseOn;
    private boolean mSilent;
    private TermTheme mTheme;
    /** fix48b (UX45-1): two rows; decided from the measured room in {@link #prepare} (fix49: never inside onMeasure). */
    private boolean mStacked;
    private boolean mArranged;
    private final LinearLayout mTop;
    /** fix48b (UX45-7): the last count text TalkBack would hear (announced after typing pauses). */
    private String mSpoken;
    private int mNumber, mTotal;
    private boolean mCapped;
    /** 1.2 term12 (E46-1 / UX45B-3): one compact row (count inside the field's end) and its control size in dp. */
    private boolean mCompact;
    private int mCompactDp = 48;
    /** 1.2 fix52 (UX47-1): the bar's inner width on the compact row (px); 0 = not compact / not measured. */
    private float mCompactInner;
    /** 1.2 fix52 (UX47-1): the inner width (px) at which even the short count forced two rows; kept until the width changes (no flip-flop). */
    private float mCountStackInner = -1f;
    private boolean mShortHint;
    private String mLongHint;
    /** 1.2 term12 (E46-3): the keyboard has used the field's current input connection (see {@link QueryField}). */
    private boolean mImeBound;
    /** 1.2.1 fix54 (E47-1): the keyboard asked about the field's current connection (not yet proof it can type). */
    private boolean mImeQueried;
    /** 1.2.1 fix54 (E47-1): uptime when the soft keyboard was first seen on screen (-1 = not on screen). */
    private long mImeShownAt = -1;
    /** 1.2 term12 (E46-3): uptime when the bar last asked for the field + keyboard (-1 = not armed). */
    private long mArmedAt = -1;
    /** 1.2 term12 (E46-3): key codes whose DOWN the bar took before the keyboard bound (their UP is swallowed too). */
    private final android.util.SparseBooleanArray mTakenDown = new android.util.SparseBooleanArray();

    /**
     * 1.2 term12 (E46-3): the query field. Until the keyboard has made its first call on this field's input connection
     * (it is still restarting from the terminal's connection: Stage's menu dismiss hid it, openSearch moved focus), a
     * key it would handle commits into the terminal's dead connection and is lost. In that window (at most
     * {@link TermSearchRules#IME_BIND_GRACE_MS} after the bar opened) printable unmodified keys are taken here, before
     * the keyboard (onKeyPreIme), and typed into the query in order.
     */
    private final class QueryField extends EditText {
        QueryField(Context c) {
            super(c);
        }

        @Override
        public InputConnection onCreateInputConnection(EditorInfo out) {
            InputConnection ic = super.onCreateInputConnection(out);
            mImeBound = false; // a new connection: the keyboard hasn't used it yet
            mImeQueried = false; // 1.2.1 fix54 (E47-1)
            return ic == null ? null : new BoundWatch(ic);
        }

        @Override
        public boolean onKeyPreIme(int keyCode, KeyEvent event) {
            if (takeBeforeIme(keyCode, event)) return true;
            return super.onKeyPreIme(keyCode, event);
        }
    }

    /**
     * 1.2 term12 (E46-3): marks the field's connection as used by the keyboard. 1.2.1 fix54 (E47-1): an edit (commit,
     * composing text, a key from the keyboard) marks it at once; a question (text around the cursor, caps mode, extracted
     * text, cursor updates, finishComposingText at startInput) only once the keyboard's window has settled on screen
     * ({@link TermSearchRules#imeBound}).
     */
    private final class BoundWatch extends InputConnectionWrapper {
        BoundWatch(InputConnection target) {
            super(target, false);
        }

        private void used() {
            mImeBound = true;
        }

        private void queried() {
            mImeQueried = true;
            if (!mImeBound && TermSearchRules.imeBound(false, true, imeShownForMs())) mImeBound = true;
        }

        @Override
        public CharSequence getTextBeforeCursor(int n, int flags) {
            queried();
            return super.getTextBeforeCursor(n, flags);
        }

        @Override
        public CharSequence getTextAfterCursor(int n, int flags) {
            queried();
            return super.getTextAfterCursor(n, flags);
        }

        @Override
        public int getCursorCapsMode(int reqModes) {
            queried();
            return super.getCursorCapsMode(reqModes);
        }

        @Override
        public android.view.inputmethod.ExtractedText getExtractedText(android.view.inputmethod.ExtractedTextRequest r, int flags) {
            queried();
            return super.getExtractedText(r, flags);
        }

        @Override
        public boolean commitText(CharSequence text, int newCursorPosition) {
            used();
            return super.commitText(text, newCursorPosition);
        }

        @Override
        public boolean setComposingText(CharSequence text, int newCursorPosition) {
            used();
            return super.setComposingText(text, newCursorPosition);
        }

        @Override
        public boolean finishComposingText() {
            queried();
            return super.finishComposingText();
        }

        @Override
        public boolean sendKeyEvent(KeyEvent event) {
            used();
            return super.sendKeyEvent(event);
        }

        @Override
        public boolean requestCursorUpdates(int cursorUpdateMode) {
            queried();
            return super.requestCursorUpdates(cursorUpdateMode);
        }
    }

    /**
     * 1.2.1 fix54 (E47-1): ms the soft keyboard has been on screen (-1 = not on screen). Read from the root insets, so a
     * keyboard that came up between two notes is seen at the first key / call after it.
     */
    private long imeShownForMs() {
        boolean vis = false;
        android.view.WindowInsets root = mField.getRootWindowInsets();
        if (root != null) vis = root.isVisible(android.view.WindowInsets.Type.ime());
        long now = SystemClock.uptimeMillis();
        if (!vis) { mImeShownAt = -1; return -1; }
        if (mImeShownAt < 0) mImeShownAt = now;
        return now - mImeShownAt;
    }

    /** 1.2.1 fix54 (E47-1): the screen saw the soft keyboard come or go (earlier than the next key would). */
    void noteImeVisible(boolean visible) {
        if (!visible) mImeShownAt = -1;
        else if (mImeShownAt < 0) mImeShownAt = SystemClock.uptimeMillis();
    }

    /** 1.2.1 fix54 (E47-1): a question the keyboard asked before its window settled counts once it has. */
    private void settleBound() {
        if (!mImeBound && TermSearchRules.imeBound(false, mImeQueried, imeShownForMs())) mImeBound = true;
    }

    /**
     * 1.2.2 fix55 (E47-1 / DC-2): a key from no physical keyboard: the virtual keyboard device (adb input, test drivers,
     * remote-control apps) or a device the system reports as virtual. Never a soft-keyboard key (those skip pre-IME;
     * excluded by flag as well, rev-vc49 N3). Known gap (rev-vc49 S2): remote-control CJK users type raw letters in the find field.
     */
    static boolean isVirtualKey(KeyEvent e) {
        if ((e.getFlags() & KeyEvent.FLAG_SOFT_KEYBOARD) != 0) return false;
        if (e.getDeviceId() == android.view.KeyCharacterMap.VIRTUAL_KEYBOARD) return true;
        android.view.InputDevice d = e.getDevice();
        return d != null && d.isVirtual();
    }

    /** 1.2 term12 (E46-3): onKeyPreIme of the field: true = the key went into the query here (see {@link QueryField}). */
    private boolean takeBeforeIme(int keyCode, KeyEvent e) {
        int a = e.getAction();
        if (a == KeyEvent.ACTION_UP) {
            if (!mTakenDown.get(keyCode)) return false;
            mTakenDown.delete(keyCode);
            return true;
        }
        settleBound(); // 1.2.1 fix54 (E47-1)
        long since = mArmedAt < 0 ? -1 : SystemClock.uptimeMillis() - mArmedAt;
        boolean virt = isVirtualKey(e); // 1.2.2 fix55 (E47-1 / DC-2)
        if (a == KeyEvent.ACTION_MULTIPLE && keyCode == KeyEvent.KEYCODE_UNKNOWN && e.getCharacters() != null) {
            if (!virt && (mImeBound || since < 0 || since > TermSearchRules.IME_BIND_GRACE_MS)) return false;
            for (int cp : TermSearchRules.strayText(e.getCharacters())) typeIntoField(cp);
            return true;
        }
        if (a != KeyEvent.ACTION_DOWN) return false;
        int uc = e.getUnicodeChar(e.getMetaState());
        boolean takes = virt
            ? TermSearchRules.preImeTakes(true, mImeBound, since, uc, e.isSystem(), e.isCtrlPressed(), e.isAltPressed(), e.isMetaPressed())
            : TermSearchRules.preImeTakes(mImeBound, since, uc, e.isSystem(), e.isCtrlPressed(), e.isAltPressed(), e.isMetaPressed());
        if (!takes) return false;
        typeIntoField(e.getUnicodeChar(e.getMetaState()));
        mTakenDown.put(keyCode, true);
        return true;
    }
    TermSearchBar(Context c, TermTheme theme) {
        super(c);
        mTheme = theme;
        setOrientation(VERTICAL);
        // fix48b (UX45-8): touches on the bar never fall through to the terminal (onTouchEvent), but the bar itself isn't
        // a clickable TalkBack node; its appearing / going is announced as a pane.
        setAccessibilityPaneTitle(TermRes.string(c, "p11t_search_a11y_field", "Search in terminal"));
        int pad = TermRes.dpi(c, 4);
        setPadding(TermRes.dpi(c, 12), pad, pad, pad);

        mField = new QueryField(c);
        mField.setSingleLine(true);
        mField.setBackground(null);
        mField.setPadding(0, 0, TermRes.dpi(c, 4), 0);
        mField.setMinHeight(TermRes.dpi(c, 48));
        mField.setMinimumHeight(TermRes.dpi(c, 48));
        mField.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        mField.setTextSize(TypedValue.COMPLEX_UNIT_PX, TermRes.cappedSpPx(c, 15f, TermTextScale.CHIP_MAX));
        mField.setHint(TermRes.string(c, "p11t_search_hint", "Search in terminal"));
        mField.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        // fix48 (SEC45-2): the query can be seeded from terminal output (tokens, keys an app echoed): no IME learning, no
        // autofill, no content capture — as every other find field in the app (EditorFind, FindActivity, Fields).
        mField.setImeOptions(EditorInfo.IME_ACTION_SEARCH | EditorInfo.IME_FLAG_NO_EXTRACT_UI | EditorInfo.IME_FLAG_NO_FULLSCREEN
            | EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        mField.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        mField.setImportantForContentCapture(View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS);
        // 1.2.5 fix58 (rev-vc51 N4): at MAX_QUERY the extra text was dropped silently; now a short toast says why (TalkBack reads it)
        mField.setFilters(new InputFilter[]{new InputFilter.LengthFilter(TermSearch.MAX_QUERY) {
            @Override
            public CharSequence filter(CharSequence source, int start, int end, android.text.Spanned dest, int dstart, int dend) {
                CharSequence r = super.filter(source, start, end, dest, dstart, dend);
                if (r != null && end > start && r.length() < end - start) onQueryLimit();
                return r;
            }
        }});
        // 1.2 term12 (E46-2): a Chinese UI opened Gboard in 注音 here; ASCII first (as EditorFind), the UI language second.
        LocaleList ui = c.getResources().getConfiguration().getLocales();
        if (ui.size() > 0 && "zh".equals(ui.get(0).getLanguage())) mField.setImeHintLocales(new LocaleList(Locale.US, ui.get(0)));
        mLongHint = TermRes.string(c, "p11t_search_hint", "Search in terminal");
        // 1.2 fix52 (ux-vc47 N3): the compact row may show the short hint (「Search」); TalkBack keeps the full name.
        mField.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override
            public void onInitializeAccessibilityNodeInfo(View host, AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                if (mLongHint != null) info.setHintText(mLongHint);
            }
        });
        // fix48b (UX45-6): no contentDescription on the EditText (TalkBack would speak it instead of the typed query): the
        // hint is its label.
        mField.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                if (!mSilent && mListener != null) mListener.onQueryChanged(s.toString());
            }
        });
        mField.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_SEARCH || actionId == EditorInfo.IME_ACTION_DONE
                || actionId == EditorInfo.IME_NULL && event != null && event.getAction() == KeyEvent.ACTION_DOWN) {
                if (mListener != null) mListener.onStep(event != null && event.isShiftPressed() ? -1 : 1);
                return true;
            }
            return false;
        });
        mField.setOnKeyListener((v, keyCode, event) -> handleKey(keyCode, event));

        mCount = new TextView(c);
        mCount.setSingleLine(true);
        mCount.setGravity(Gravity.CENTER);
        mCount.setTextSize(TypedValue.COMPLEX_UNIT_PX, TermRes.cappedSpPx(c, 13f, TermTextScale.CHIP_MAX));
        mCount.setFontFeatureSettings("tnum");
        mCount.setPadding(TermRes.dpi(c, 6), 0, TermRes.dpi(c, 6), 0);
        mCount.setMinHeight(TermRes.dpi(c, 48));

        mCase = new TextView(c);
        mCase.setText("Aa");
        mCase.setGravity(Gravity.CENTER);
        mCase.setTypeface(Typeface.create(Typeface.DEFAULT, 600, false));
        mCase.setTextSize(TypedValue.COMPLEX_UNIT_PX, TermRes.cappedSpPx(c, 14f, TermTextScale.CHIP_MAX));
        mCase.setMinWidth(TermRes.dpi(c, 48));
        mCase.setMinHeight(TermRes.dpi(c, 48));
        mCase.setContentDescription(TermRes.string(c, "p11t_search_a11y_case", "Match case"));
        // fix48b (UX45-7): a switch for TalkBack ("Match case, switch, off"), the state as stateDescription.
        mCase.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override
            public void onInitializeAccessibilityNodeInfo(View host, AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                info.setClassName(android.widget.Switch.class.getName());
                info.setCheckable(true);
                info.setChecked(mCaseOn);
            }
        });
        mCase.setOnClickListener(v -> {
            setCaseSensitive(!mCaseOn);
            if (mListener != null) mListener.onCaseToggled(mCaseOn);
        });

        mOlder = iconButton(c, "ic_cl_chevu", TermRes.string(c, "p11t_search_a11y_older", "Previous match (older)"));
        mOlder.setOnClickListener(v -> { if (mListener != null) mListener.onStep(1); });
        mNewer = iconButton(c, "ic_cl_chevd", TermRes.string(c, "p11t_search_a11y_newer", "Next match (newer)"));
        mNewer.setOnClickListener(v -> { if (mListener != null) mListener.onStep(-1); });
        mClose = iconButton(c, "ic_cl_x", TermRes.string(c, "p11t_search_a11y_close", "Close search"));
        mClose.setOnClickListener(v -> { if (mListener != null) mListener.onCloseRequested(); });

        mTop = new LinearLayout(c);
        mTop.setOrientation(HORIZONTAL);
        mTop.setGravity(Gravity.CENTER_VERTICAL);
        mControls = new LinearLayout(c);
        mControls.setOrientation(HORIZONTAL);
        mControls.setGravity(Gravity.CENTER_VERTICAL | Gravity.END);
        // fix49 (review-ux-vc45b UX45B-1): the field and its row are added once and never detached (detaching the focused
        // field dropped focus — and the IME — to the terminal); only the controls move between the rows.
        mTop.addView(mField, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));
        addView(mTop, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        mField.setOnFocusChangeListener((v, has) -> {
            // 1.2 fix52 (sec-vc47 NIT-2): a DOWN taken before the keyboard bound is forgotten once the field loses focus,
            // so its UP can't be swallowed later (the record only lives while the field is being typed into).
            if (!has) mTakenDown.clear();
            if (has && mListener != null) mListener.onFieldFocused();
            if (!has && mListener != null) mListener.onFieldFocusLost(); // 1.2.1 fix54 (DC-2)
        });
        arrange(false);
        setCount(0, 0, false, false);
        applyTheme(theme);
    }

    /**
     * fix48b (UX45-1): (re)builds the rows. One row: field · count · Aa · ↑ · ↓ · ✕. Two rows: field + ✕ on the first;
     * count, Aa, ↑, ↓ on the second (right-aligned). The same views move; their listeners and state stay.
     */
    private void arrange(boolean stacked) {
        Context c = getContext();
        mStacked = stacked;
        mArranged = true;
        int s48 = TermRes.dpi(c, 48);
        // fix49 (UX45B-1): belt and braces — whatever had focus (the field, or a control under TalkBack / a keyboard) gets it
        // back after the move, and the keyboard comes back if it was serving the field.
        View focused = findFocus();
        InputMethodManager imm = (InputMethodManager) c.getSystemService(Context.INPUT_METHOD_SERVICE);
        boolean ime = focused == mField && imm != null && imm.isActive(mField);
        for (View v : new View[]{mCount, mCase, mOlder, mNewer, mClose}) detach(v);
        mCase.setMinWidth(s48);
        overlayCount(0); // 1.2 term12: only the compact row draws the count over the field's end
        if (stacked) {
            mTop.addView(mClose, new LayoutParams(s48, s48));
            if (mControls.getParent() == null) addView(mControls, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
            mControls.addView(mCount, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));
            mCount.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
            mCount.setPadding(0, 0, TermRes.dpi(c, 6), 0);
            mCount.setMinWidth(0);
            mControls.addView(mCase, new LayoutParams(LayoutParams.WRAP_CONTENT, s48));
            mControls.addView(mOlder, new LayoutParams(s48, s48));
            mControls.addView(mNewer, new LayoutParams(s48, s48));
        } else if (mCompact) {
            // 1.2 term12 (E46-1 / UX45B-3): one compact row: field (count drawn over its end, see showCount) · Aa · ↑ · ↓ · ✕
            // at mCompactDp (48 when the width allows, never under 40).
            if (mControls.getParent() != null) removeView(mControls);
            int sc = TermRes.dpi(c, mCompactDp);
            mCount.setGravity(Gravity.CENTER_VERTICAL | Gravity.END);
            mCount.setPadding(TermRes.dpi(c, 4), 0, TermRes.dpi(c, 4), 0);
            mCount.setMinWidth(0);
            mTop.addView(mCount, new LayoutParams(LayoutParams.WRAP_CONTENT, s48));
            mCase.setMinWidth(sc);
            mTop.addView(mCase, new LayoutParams(LayoutParams.WRAP_CONTENT, sc));
            mTop.addView(mOlder, new LayoutParams(sc, sc));
            mTop.addView(mNewer, new LayoutParams(sc, sc));
            mTop.addView(mClose, new LayoutParams(sc, sc));
        } else {
            if (mControls.getParent() != null) removeView(mControls);
            mCount.setGravity(Gravity.CENTER);
            mCount.setPadding(TermRes.dpi(c, 6), 0, TermRes.dpi(c, 6), 0);
            // the count's width doesn't jump between 「1 / 9」 and 「10 / 17」: it starts at its widest numeric form
            mCount.setMinWidth(Math.round(widestCountPx()));
            mTop.addView(mCount, new LayoutParams(LayoutParams.WRAP_CONTENT, s48));
            mTop.addView(mCase, new LayoutParams(LayoutParams.WRAP_CONTENT, s48));
            mTop.addView(mOlder, new LayoutParams(s48, s48));
            mTop.addView(mNewer, new LayoutParams(s48, s48));
            mTop.addView(mClose, new LayoutParams(s48, s48));
        }
        if (mTheme != null) showCount();
        if (focused != null && !focused.hasFocus() && focused.isAttachedToWindow()) {
            focused.requestFocus();
            if (ime) imm.showSoftInput(mField, 0);
        }
        requestLayout();
    }

    /** fix49 (UX45B-1): takes a control out of whichever row holds it (never the field: it stays in {@link #mTop}). */
    private static void detach(View v) {
        android.view.ViewParent p = v.getParent();
        if (p instanceof android.view.ViewGroup) ((android.view.ViewGroup) p).removeView(v);
    }

    /**
     * fix49 (UX45B-1): decides one row or two for an outer width of {@code widthPx} (the bar's own width, padding in) and
     * re-arranges only when that flips. Called by {@link TerminalScreen#openSearch} before the field takes focus (so the
     * first visible frame already has the right rows) and from {@link #onSizeChanged} (rotation, split screen) — never from
     * onMeasure. Width ≤ 0 (not laid out yet) keeps the current rows.
     */
    void prepare(int widthPx) {
        if (widthPx <= 0) return;
        float inner = widthPx - getPaddingLeft() - getPaddingRight();
        boolean st = TermTextScale.stackSearchBar(inner, fixedControlsPx(), widestCountPx(), fieldMinPx());
        // 1.2 term12 (E46-1 / UX45B-3): the full row doesn't fit → the compact one row at 48, 44, then 40 dp controls;
        // two rows only when even that doesn't fit.
        int layout = st ? TermSearchRules.STACKED : TermSearchRules.ROW_FULL;
        int size = 48;
        if (st) {
            for (int dp : COMPACT_SIZES_DP) {
                if (TermSearchRules.barLayout(true, inner, compactFixedPx(dp), typicalCountPx(),
                    TermRes.dp(getContext(), TermSearchRules.COMPACT_TYPE_MIN_DP), shortHintPx()) == TermSearchRules.ROW_COMPACT) {
                    layout = TermSearchRules.ROW_COMPACT;
                    size = dp;
                    break;
                }
            }
            st = layout == TermSearchRules.STACKED;
        }
        // 1.2 fix52 (UX47-1): a count too wide even shortened sent the bar to two rows at this width: stay there.
        if (inner != mCountStackInner) mCountStackInner = -1f;
        else if (layout == TermSearchRules.ROW_COMPACT) { layout = TermSearchRules.STACKED; st = true; }
        boolean compact = layout == TermSearchRules.ROW_COMPACT;
        boolean changed = compact != mCompact || (compact && size != mCompactDp);
        mCompact = compact;
        mCompactDp = size;
        mCompactInner = compact ? inner : 0f; // 1.2 fix52 (UX47-1)
        applyHint(TermSearchRules.shortHint(layout, inner, compactFixedPx(size), longHintPx()));
        if (TermTextScale.searchBarRearrange(mArranged, mStacked, st) || changed) arrange(st);
    }

    /** 1.2 term12: compact-row control sizes, largest first (48 dp where the width allows, 40 dp floor). */
    private static final int[] COMPACT_SIZES_DP = {48, TermSearchRules.COMPACT_CONTROL_DP, 40};

    /** 1.2 term12 (E46-1): Aa + ↑ ↓ ✕ at {@code dp} (Aa at least {@code dp}, wider if its text needs it). */
    private float compactFixedPx(int dp) {
        Context c = getContext();
        float aa = mCase.getPaint().measureText("Aa") + TermRes.dp(c, 20);
        return Math.max(TermRes.dp(c, dp), aa) + 3 * TermRes.dp(c, dp);
    }

    /** 1.2 term12 (E46-1): a typical compact count (「99 / 999」) with its padding; wider counts shrink the typing room. */
    private float typicalCountPx() {
        Context c = getContext();
        return mCount.getPaint().measureText(TermRes.string(c, "p11t_search_count", "%1$d / %2$d", 99, 999)) + TermRes.dp(c, 8);
    }

    /** 1.2 fix52 (UX47-1): a compact count text's width with the compact padding (4 dp each side). */
    private float countPx(String s) {
        return mCount.getPaint().measureText(s) + TermRes.dp(getContext(), 8);
    }

    /**
     * 1.2 fix52 (UX47-1): 「number / short total」 (「523 / 10K+」, zh 「523 / 1萬+」), or null when the total is under 1,000
     * (nothing to shorten). Units: {@link TermSearchRules#shortTotalUnit}.
     */
    private String shortCountText(int number, int total) {
        Context c = getContext();
        // 1.2.12 fix68 (C45-B): the unit follows the language the strings below resolve to (the fx67_text_lang marker,
        // "zh-TW" only when values-zh-rTW is used), not locales[0] == "zh": a zh-CN phone shows this bar in English, and
        // English with the 萬 unit read 「10K+」 for 12,345 results.
        boolean zh = "zh-TW".equals(TermRes.string(c, "fx67_text_lang", "en").trim());
        int unit = TermSearchRules.shortTotalUnit(total, zh);
        if (unit == 0) return null;
        String t = unit == 10000
            ? TermRes.string(c, "fx55_search_total_ten_thousand", "%1$d0K+", total / unit)
            : TermRes.string(c, "fx55_search_total_thousand", "%1$dK+", total / unit);
        return TermRes.string(c, "fx55_search_count_short", "%1$d / %2$s", number, t);
    }

    private float longHintPx() {
        return mField.getPaint().measureText(mLongHint) + mField.getPaddingStart() + TermRes.dp(getContext(), 4);
    }

    private float shortHintPx() {
        String s = TermRes.string(getContext(), "p12t_search_hint_short", "Search");
        return mField.getPaint().measureText(s) + mField.getPaddingStart() + TermRes.dp(getContext(), 4);
    }

    /** 1.2 term12 (E46-1): the compact row's short hint (「Search」/「搜尋」) when the full one would be cut. */
    private void applyHint(boolean shortOne) {
        if (shortOne == mShortHint && mField.getHint() != null) return;
        mShortHint = shortOne;
        mField.setHint(shortOne ? TermRes.string(getContext(), "p12t_search_hint_short", "Search") : mLongHint);
    }

    /**
     * 1.2 term12 (E46-1): on the compact row the count sits over the field's end: the field keeps that much end padding
     * (typed text scrolls under it, never behind it) and the count pulls itself back over the field by its own width.
     * {@code widthPx} 0 = no overlay.
     */
    private void overlayCount(int widthPx) {
        Context c = getContext();
        mField.setPadding(mField.getPaddingLeft(), 0, TermRes.dpi(c, 4) + widthPx, 0);
        android.view.ViewGroup.LayoutParams lp = mCount.getLayoutParams();
        if (!(lp instanceof LayoutParams) || mCount.getParent() != mTop) return;
        LayoutParams l = (LayoutParams) lp;
        int w = widthPx > 0 ? widthPx : LayoutParams.WRAP_CONTENT;
        int m = widthPx > 0 ? -widthPx : 0;
        if (l.width != w || l.getMarginStart() != m) {
            l.width = w;
            l.setMarginStart(m);
            mCount.setLayoutParams(l);
        }
    }

    /** Tests / diagnostics: the compact one-row layout is in use. */
    boolean isCompact() {
        return mCompact;
    }

    /** fix48b (UX45-1): the widest the one-row count gets (the capped 「10000 / 10000+」, the compact 「0 / 0」), padding in. */
    private float widestCountPx() {
        Context c = getContext();
        float w = Math.max(
            mCount.getPaint().measureText(TermRes.string(c, "p11t_search_count_capped", "%1$d / %2$d+", TermSearch.MAX_MATCHES, TermSearch.MAX_MATCHES)),
            mCount.getPaint().measureText(TermRes.string(c, "p11t_search_count", "%1$d / %2$d", 0, 0)));
        return w + TermRes.dp(c, 12);
    }

    /** fix48b (UX45-1): the field's least width on one row: its hint (so it is never cut mid-word) or 120 dp. */
    private float fieldMinPx() {
        Context c = getContext();
        CharSequence hint = mLongHint != null ? mLongHint : mField.getHint();
        float h = hint == null ? 0f : mField.getPaint().measureText(hint.toString()) + mField.getPaddingStart() + mField.getPaddingEnd();
        return Math.max(TermRes.dp(c, 120), h);
    }

    /** fix48b (UX45-1): Aa + ↑ ↓ ✕ (48 dp each, Aa at least 48 dp). */
    private float fixedControlsPx() {
        Context c = getContext();
        float aa = mCase.getPaint().measureText("Aa") + mCase.getPaddingStart() + mCase.getPaddingEnd();
        return Math.max(TermRes.dp(c, 48), aa) + 3 * TermRes.dp(c, 48);
    }

    /**
     * fix49 (UX45B-1): a width change (rotation, split screen) re-decides the rows after this layout pass (posted: the
     * hierarchy isn't changed mid-layout). The bar is MATCH_PARENT wide, so its rows never change its own width (no loop).
     */
    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (w != oldw) {
            removeCallbacks(mResize);
            post(mResize);
        }
    }

    private final Runnable mResize = () -> prepare(getWidth());

    /** 1.1 C30 (sec-vc45c SEC45C-1): a posted re-decide never runs on a detached bar. */
    @Override
    protected void onDetachedFromWindow() {
        removeCallbacks(mResize);
        super.onDetachedFromWindow();
    }

    @Override
    @SuppressWarnings("ClickableViewAccessibility")
    public boolean onTouchEvent(MotionEvent e) {
        return true; // fix48b (UX45-8): swallowed here, so a touch between the controls never reaches the terminal
    }

    /**
     * 1.2.8 fix63 (rev-vc55b NIT-4): a fixed diagnostic name for one of this bar's own views ({@code field}, {@code count},
     * {@code case} = Aa, {@code older} = ↑, {@code newer} = ↓, {@code close} = ✕), else null. The ↑ / ↓ / ✕ buttons have
     * no view id, so the workspace's ConsoluKeys lines could not tell them apart. Never user text.
     */
    String controlName(View v) {
        if (v == null) return null;
        if (v == mField) return "field";
        if (v == mCount) return "count";
        if (v == mCase) return "case";
        if (v == mOlder) return "older";
        if (v == mNewer) return "newer";
        if (v == mClose) return "close";
        return null;
    }

    private ImageView iconButton(Context c, String icon, String label) {
        ImageView b = new ImageView(c);
        Drawable d = TermRes.drawable(c, icon);
        if (d != null) b.setImageDrawable(d.mutate());
        b.setScaleType(ImageView.ScaleType.CENTER);
        b.setContentDescription(label);
        b.setFocusable(true);
        b.setClickable(true);
        int p = TermRes.dpi(c, 12);
        b.setPadding(p, p, p, p);
        return b;
    }

    private boolean handleKey(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_ESCAPE) {
            if (event.getAction() == KeyEvent.ACTION_UP && mListener != null) mListener.onCloseRequested();
            return true;
        }
        if (keyCode == KeyEvent.KEYCODE_ENTER || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER) {
            if (event.getAction() == KeyEvent.ACTION_DOWN && mListener != null) mListener.onStep(event.isShiftPressed() ? -1 : 1);
            return true;
        }
        // 1.2.7 fix60 (C39 DC-10): Tab / Shift+Tab from the query field step inside the bar here, before Android's own
        // navigation; never typed into the query. The release lands on the new focus owner (a bar button), where the
        // workspace's findBarNav / findBarModifier keep it and the Shift release away from the terminal (rev-vc54 MUST-1).
        // Ctrl / Alt / Meta + Tab are left as before.
        int step = TermSearchRules.fieldTabStep(keyCode, event.isShiftPressed(), event.isCtrlPressed(), event.isAltPressed(),
            event.isMetaPressed());
        if (step != 0) {
            if (event.getAction() == KeyEvent.ACTION_DOWN) {
                int dir = step > 0 ? View.FOCUS_FORWARD : View.FOCUS_BACKWARD;
                View next = focusSearch(mField, dir);
                if (next != null && next != mField) next.requestFocus(dir);
            }
            return true;
        }
        return false;
    }

    void setListener(Listener l) {
        mListener = l;
    }

    boolean isStacked() {
        return mStacked;
    }

    void setQuery(String q) {
        mSilent = true;
        mField.setText(q == null ? "" : q);
        mField.setSelection(mField.length());
        mSilent = false;
    }

    String query() {
        return mField.getText().toString();
    }

    void setCaseSensitive(boolean on) {
        mCaseOn = on;
        mCase.setSelected(on);
        Context c = getContext();
        String state = TermRes.string(c, on ? "p11t_search_a11y_on" : "p11t_search_a11y_off", on ? "On" : "Off");
        // fix48b (UX45-7): label = "Match case" only; the On / Off state is the switch's stateDescription
        mCase.setContentDescription(TermRes.string(c, "p11t_search_a11y_case", "Match case"));
        mCase.setStateDescription(state);
        if (mTheme != null) styleCase();
    }

    boolean isCaseSensitive() {
        return mCaseOn;
    }

    /**
     * Shows 「number / count」 (count followed by "+" when capped), "No matches" for a query without hits (on one row the
     * compact 「0 / 0」, fix48b UX45-1; TalkBack hears "No matches" either way), nothing for an empty query.
     * {@code announce} = tell TalkBack now (↑ / ↓ / Enter, a new case setting); typed queries are announced by
     * {@link #announceCount} once typing pauses (fix48b UX45-7).
     */
    void setCount(int number, int count, boolean capped, boolean announce) {
        mNumber = number;
        mTotal = count;
        mCapped = capped;
        showCount();
        if (announce && mSpoken != null) announceForAccessibility(mSpoken);
    }

    /** fix48b (UX45-7): announces the current count text (after a typing pause), if any. */
    void announceCount() {
        if (mSpoken != null) announceForAccessibility(mSpoken);
    }

    private void showCount() {
        Context c = getContext();
        int number = mNumber, count = mTotal;
        boolean empty = mField.length() == 0;
        String text, spoken;
        boolean none = false;
        if (empty) {
            text = "";
            spoken = null;
        } else if (count == 0) {
            spoken = TermRes.string(c, "p11t_search_none", "No matches");
            text = TermTextScale.compactNoMatches(mStacked) ? TermRes.string(c, "p11t_search_count", "%1$d / %2$d", 0, 0) : spoken;
            none = true;
        } else if (mCapped) {
            text = TermRes.string(c, "p11t_search_count_capped", "%1$d / %2$d+", number, count);
            spoken = TermRes.string(c, "p11t_search_a11y_count_capped", "Match %1$d of more than %2$d", number, count);
        } else {
            text = TermRes.string(c, "p11t_search_count", "%1$d / %2$d", number, count);
            spoken = TermRes.string(c, "p11t_search_a11y_count", "Match %1$d of %2$d", number, count);
        }
        mSpoken = spoken;
        // 1.2 fix52 (ux-vc47 UX47-1): on the compact row a wide count would leave the query under 48 dp: shorten the total
        // (「523 / 10K+」 / 「523 / 1萬+」), then smaller controls (44, 40 dp), else two rows. TalkBack keeps the full count.
        if (mCompact && !mStacked && !empty && count > 0) {
            float typeMin = TermRes.dp(c, TermSearchRules.COMPACT_TYPE_MIN_DP);
            String shortText = shortCountText(number, count);
            float[] fixed = new float[COMPACT_SIZES_DP.length];
            int from = 0;
            for (int i = 0; i < fixed.length; i++) {
                fixed[i] = compactFixedPx(COMPACT_SIZES_DP[i]);
                if (COMPACT_SIZES_DP[i] == mCompactDp) from = i;
            }
            int plan = TermSearchRules.compactCountPlan(mCompactInner, fixed, from, countPx(text),
                shortText == null ? Float.MAX_VALUE : countPx(shortText), typeMin);
            if (plan < 0) {
                mCountStackInner = getWidth() - getPaddingLeft() - getPaddingRight();
                mCompact = false;
                mCompactInner = 0f;
                arrange(true); // two rows: the full count on the second row (set just below too)
            } else {
                if (plan % TermSearchRules.PLAN_SIZE == TermSearchRules.COUNT_SHORT && shortText != null) text = shortText;
                int dp = COMPACT_SIZES_DP[plan / TermSearchRules.PLAN_SIZE];
                if (dp != mCompactDp) { mCompactDp = dp; arrange(false); }
            }
        }
        mCount.setText(text);
        mCount.setContentDescription(spoken);
        if (mTheme != null) mCount.setTextColor(none ? mTheme.err : mTheme.muted);
        mCount.setVisibility(empty && !mStacked ? GONE : VISIBLE);
        if (mCompact && !mStacked) {
            overlayCount(empty ? 0 : (int) Math.ceil(mCount.getPaint().measureText(text) + mCount.getPaddingLeft() + mCount.getPaddingRight()));
        }
        mCount.setImportantForAccessibility(empty ? IMPORTANT_FOR_ACCESSIBILITY_NO : IMPORTANT_FOR_ACCESSIBILITY_YES);
        boolean any = count > 0;
        mOlder.setEnabled(any);
        mNewer.setEnabled(any);
        mOlder.setAlpha(any ? 1f : 0.38f);
        mNewer.setAlpha(any ? 1f : 0.38f);
    }

    void focusField(boolean showIme) {
        mField.requestFocus();
        if (!showIme) return;
        InputMethodManager imm = (InputMethodManager) getContext().getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm == null) return;
        // 1.2 term12 (E46-3): ask for the keyboard on the field in this same message (showSoftInput first re-checks the
        // focused view, so the keyboard moves off the terminal's connection now, not a frame later), and keep the old
        // posted ask as the retry for a window that isn't focused yet.
        if (!imm.showSoftInput(mField, 0)) mField.post(() -> imm.showSoftInput(mField, 0));
    }

    /**
     * 1.2 term12 (E46-3): the bar is opening for typing: until the keyboard makes its first call on the field (at most
     * {@link TermSearchRules#IME_BIND_GRACE_MS}), keys reaching the field go straight into the query.
     */
    void armTypeAhead() {
        mArmedAt = SystemClock.uptimeMillis();
        mImeBound = false;
        mImeQueried = false; // 1.2.1 fix54 (E47-1)
        // 1.2.1 fix54 (E47-1): a keyboard already on screen counts as settled now (the IME-up path is unchanged)
        mImeShownAt = imeShownForMs() >= 0 ? mArmedAt - TermSearchRules.IME_SETTLE_MS : -1;
        mTakenDown.clear();
    }

    /**
     * 1.2.1 fix54 (E47-2): the old query, selected whole (typing replaces it; a tap or an arrow keeps it). Call after
     * {@link #focusField}.
     */
    void selectQuery() {
        if (mField.length() > 0) mField.selectAll();
    }

    /** 1.2.1 fix54 (E47-2, tests / diagnostics): the whole query is selected. */
    boolean querySelected() {
        int a = mField.getSelectionStart(), b = mField.getSelectionEnd();
        return mField.length() > 0 && Math.min(a, b) == 0 && Math.max(a, b) == mField.length();
    }

    /** 1.2 term12 (E46-3, tests / diagnostics): the keyboard has used the field's connection. */
    boolean imeBound() {
        return mImeBound;
    }

    boolean fieldHasFocus() {
        return mField.hasFocus();
    }

    /**
     * fix49 (UX45B-1): a character that strayed to the terminal while the bar was open goes into the query at the cursor
     * (through the field's filters, so the length cap holds) — typed text is never lost or sent to the shell.
     */
    void typeIntoField(int codePoint) {
        if (codePoint <= 0 || !Character.isValidCodePoint(codePoint)) return; // 1.2.4 rev-vc51 S2 (dead keys: < 0)
        String s = new String(Character.toChars(codePoint));
        Editable ed = mField.getText();
        int a = Math.max(0, Math.min(mField.getSelectionStart(), mField.getSelectionEnd()));
        int b = Math.max(0, Math.max(mField.getSelectionStart(), mField.getSelectionEnd()));
        if (a > ed.length()) a = ed.length();
        if (b > ed.length()) b = ed.length();
        int before = ed.length();
        ed.replace(a, b, s);
        // 1.2.4 fix57 (dev-emu-vc50): the cursor goes after what went in. Editable.replace leaves a whole-query selection
        // (the reopened bar's old query, E47-2) spanning the new text, so each next key replaced the last: "xyz" → "z".
        Selection.setSelection(ed, TermSearchRules.cursorAfterInsert(a, b, before, ed.length()));
    }

    void hideIme() {
        InputMethodManager imm = (InputMethodManager) getContext().getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) imm.hideSoftInputFromWindow(mField.getWindowToken(), 0);
        mField.clearFocus();
    }

    void applyTheme(TermTheme t) {
        mTheme = t;
        Context c = getContext();
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(t.card);
        bg.setCornerRadius(TermRes.dp(c, 14));
        bg.setStroke(Math.max(1, TermRes.dpi(c, 1)), t.chipLineOn);
        setBackground(bg);
        setElevation(TermRes.dp(c, 3));
        mField.setTextColor(t.suggestionText);
        mField.setHintTextColor(t.muted);
        mField.setHighlightColor(t.selection);
        mCount.setTextColor(mTotal == 0 && mField.length() > 0 ? t.err : t.muted);
        ColorStateList tint = ColorStateList.valueOf(t.suggestionText);
        for (ImageView b : new ImageView[]{mOlder, mNewer, mClose}) {
            b.setImageTintList(tint);
            b.setBackground(ripple(t, false));
        }
        styleCase();
    }

    private void styleCase() {
        Context c = getContext();
        if (mCaseOn) {
            GradientDrawable on = new GradientDrawable();
            on.setColor(mTheme.accent);
            on.setCornerRadius(TermRes.dp(c, 10));
            int i = TermRes.dpi(c, 8);
            mCase.setBackground(new RippleDrawable(ColorStateList.valueOf(mTheme.ripple), new InsetDrawable(on, 2, i, 2, i), null));
            mCase.setTextColor(mTheme.onAccent);
        } else {
            mCase.setBackground(ripple(mTheme, true));
            mCase.setTextColor(mTheme.suggestionText);
        }
        int p = TermRes.dpi(c, 10);
        mCase.setPadding(p, 0, p, 0);
    }

    private Drawable ripple(TermTheme t, boolean rounded) {
        GradientDrawable mask = new GradientDrawable();
        mask.setColor(0xFFFFFFFF);
        if (rounded) mask.setCornerRadius(TermRes.dp(getContext(), 10));
        else mask.setShape(GradientDrawable.OVAL);
        return new RippleDrawable(ColorStateList.valueOf(t.ripple), null, mask);
    }

    /** Visible text of the count (tests / diagnostics). */
    CharSequence countText() {
        return mCount.getText();
    }

    static boolean emptyQuery(String q) {
        return TextUtils.isEmpty(q);
    }

    private long mLimitToastAt;

    /** 1.2.6 fix59 (rev-vc52 NIT): a selection longer than {@link TermSearch#MAX_QUERY} was cut silently; same toast. */
    void notifyQueryLimit() {
        onQueryLimit();
    }

    /** 1.2.5 fix58: one toast at most every 3 s when the query reaches {@link TermSearch#MAX_QUERY}. */
    private void onQueryLimit() {
        long now = SystemClock.uptimeMillis();
        if (now - mLimitToastAt < TermSearchRules.LIMIT_TOAST_GAP_MS && mLimitToastAt != 0) return;
        mLimitToastAt = now;
        android.widget.Toast.makeText(getContext(), TermRes.string(getContext(), "p11t_search_limit",
            "Search is limited to %1$d characters.", TermSearch.MAX_QUERY), android.widget.Toast.LENGTH_SHORT).show();
    }

    /**
     * 1.2.5 fix58 (rev-vc52 S1): Tab / Shift+Tab cycle inside the open bar (field · Aa · ↑ · ↓ · ✕ in logical order, shown
     * and enabled ones only) and wrap, instead of leaving it for the terminal (no focus ring there; Shift+Tab couldn't step
     * back). Arrows keep Android's geometric search.
     */
    @Override
    public View focusSearch(View focused, int direction) {
        if ((direction == View.FOCUS_FORWARD || direction == View.FOCUS_BACKWARD) && getVisibility() == VISIBLE
                && focused != null) {
            // 1.2.6 fix59 (rev-vc52 NIT): walk the full order, so a focused ↑ / ↓ that has just become disabled (the
            // first / last match reached) still steps to its neighbour instead of slipping out to the terminal.
            View[] all = {mField, mCase, mOlder, mNewer, mClose};
            boolean[] usable = new boolean[all.length];
            int at = -1;
            for (int i = 0; i < all.length; i++) {
                View v = all[i];
                usable[i] = v != null && v.isShown() && v.isEnabled() && v.isFocusable();
                if (v != null && v == focused) at = i;
            }
            int next = TermSearchRules.ringNext(at, usable, direction == View.FOCUS_FORWARD);
            if (next >= 0) return all[next];
        }
        return super.focusSearch(focused, direction);
    }
}

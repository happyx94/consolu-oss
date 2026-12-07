package com.lulabs.consolu.term;

import android.content.Context;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.graphics.drawable.RippleDrawable;
import android.content.res.ColorStateList;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/**
 * Lu Labs (Consolu): the suggestion row above the key bar (mock 03): a horizontally scrolling row of chips (history
 * icon / snippet icon / key chips) and, pinned at the right, the keyboard show/hide toggle. Tap a KEY chip = send now;
 * tap a HISTORY/SNIPPET chip = type it (no Enter); long-press a HISTORY / built-in chip = type it and press Enter;
 * long-press a user snippet's chip = open its sheet with the preview (sec-0.4 SN-5, ux04fix: it shows only the name).
 * ux-0.4 S1 (ux04fix): when the host has snippets, a "Snippets" chip leads the row and opens the picker (types nothing).
 * <p>
 * ux-fix S11: chips and the toggle keep their 32 dp look but are 48 dp tall views (the pill is an inset background), so
 * every touch target is at least 48 x 48 dp; the row is 48 dp tall with no extra padding (was 8 + 32 + 6 = 46 dp).
 */
public final class TermSuggestionRow extends LinearLayout {

    public interface Listener {
        void onSuggestion(SuggestionEngine.Suggestion s, boolean run);

        void onToggleKeyboard();

        /** ux-0.4 S1: the leading "Snippets" chip was tapped. Default: nothing. */
        default void onSnippetsChip() {
        }
    }

    private TermTheme mTheme;
    private Listener mListener;
    private final HorizontalScrollView mScroll;
    private final LinearLayout mChips;
    private final ImageView mKeyboardToggle;
    private final Typeface mMono;
    private List<SuggestionEngine.Suggestion> mShown = new ArrayList<>();
    /** F4-NIT-7: chips + keyboard toggle take keyboard focus (chrome mode, see {@link #setChromeFocusable}). */
    private boolean mChromeFocusable;

    public TermSuggestionRow(Context c, TermTheme theme) {
        super(c);
        mTheme = theme;
        setOrientation(HORIZONTAL);
        setGravity(Gravity.CENTER_VERTICAL);
        Typeface mono = TermRes.font(c, "jetbrains_mono_regular");
        mMono = mono != null ? mono : Typeface.MONOSPACE;

        mScroll = new HorizontalScrollView(c);
        mScroll.setHorizontalScrollBarEnabled(false);
        mScroll.setOverScrollMode(OVER_SCROLL_NEVER);
        mScroll.setFillViewport(false);
        mScroll.setHorizontalFadingEdgeEnabled(true);
        mScroll.setFadingEdgeLength(TermRes.dpi(c, 16));
        // fix7-ws RC5-02: a HorizontalScrollView is focusable by default, and ViewGroup.addFocusables adds it ITSELF
        // when none of its children can take focus (no suggestions, or chips not focusable outside chrome mode / under a
        // state card): Tab then stopped on an empty, often hidden row (the ring peeked out behind the card). Only the
        // chips and the keyboard toggle are keyboard stops; the row still scrolls to a focused chip.
        mScroll.setFocusable(false);
        mChips = new LinearLayout(c);
        mChips.setOrientation(HORIZONTAL);
        mChips.setGravity(Gravity.CENTER_VERTICAL);
        mChips.setPaddingRelative(TermRes.dpi(c, 10), 0, TermRes.dpi(c, 4), 0); // SN-10: start / end (same in LTR)
        mScroll.addView(mChips, new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT));
        addView(mScroll, new LayoutParams(0, TermRes.dpi(c, TOUCH_DP), 1f));

        mKeyboardToggle = new ImageView(c);
        mKeyboardToggle.setScaleType(ImageView.ScaleType.CENTER);
        mKeyboardToggle.setContentDescription(TermRes.string(c, "term_kb_toggle", "Show or hide keyboard"));
        mKeyboardToggle.setFocusable(false);
        mKeyboardToggle.setOnClickListener(new OnClickListener() {
            @Override
            public void onClick(View v) {
                v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                if (mListener != null) mListener.onToggleKeyboard();
            }
        });
        // 44 x 32 dp pill inside a 52 x 48 dp target; the pill's right edge stays 6 dp from the screen edge.
        LayoutParams kl = new LayoutParams(TermRes.dpi(c, TOGGLE_W_DP + 2 * TOGGLE_INSET_X_DP), TermRes.dpi(c, TOUCH_DP));
        kl.setMarginEnd(TermRes.dpi(c, 6 - TOGGLE_INSET_X_DP)); // SN-10: the screen edge side in RTL too
        addView(mKeyboardToggle, kl);

        setPadding(0, 0, 0, 0);
        applyTheme();
    }

    /** Touch height of the row, the chips and the toggle; the visible pills are {@link #PILL_DP} tall. */
    static final int TOUCH_DP = 48, PILL_DP = 32, TOGGLE_W_DP = 44, TOGGLE_INSET_X_DP = 4, CHIP_MIN_W_DP = 48;

    /** Vertical inset that centres a {@link #PILL_DP} pill in a {@link #TOUCH_DP} view. */
    static int pillInsetDp() {
        return (TOUCH_DP - PILL_DP) / 2;
    }

    public void setListener(Listener l) {
        mListener = l;
    }

    public void setTheme(TermTheme theme) {
        mTheme = theme;
        applyTheme();
        setSuggestions(mShown, true);
    }

    public void setKeyboardToggleVisible(boolean visible) {
        mKeyboardToggle.setVisibility(visible ? VISIBLE : GONE);
    }

    private void applyTheme() {
        Context c = getContext();
        GradientDrawable kb = new GradientDrawable();
        kb.setColor(mTheme.chip);
        kb.setCornerRadius(TermRes.dp(c, 10));
        kb.setStroke(Math.max(1, TermRes.dpi(c, 1)), mTheme.chipLine);
        int iy = TermRes.dpi(c, pillInsetDp()), ix = TermRes.dpi(c, TOGGLE_INSET_X_DP);
        mKeyboardToggle.setBackground(new RippleDrawable(ColorStateList.valueOf(mTheme.ripple), new InsetDrawable(kb, ix, iy, ix, iy), null));
        Drawable icon = TermRes.drawable(c, "ic_cl_keyboard");
        if (icon != null) {
            icon.setTint(mTheme.suggestionText);
            mKeyboardToggle.setImageDrawable(icon);
        }
        invalidate();
    }

    /**
     * F4-NIT-7 (KeyRouting chrome mode, entered with Ctrl+Tab from the terminal): the chips and the keyboard toggle take
     * keyboard focus, so Tab / arrows reach them and Enter / Space press them. Off (the normal state) = they never take
     * focus, so a tap leaves focus and the IME on the terminal.
     */
    public void setChromeFocusable(boolean on) {
        if (mChromeFocusable == on) return;
        mChromeFocusable = on;
        mKeyboardToggle.setFocusable(on);
        for (int i = 0; i < mChips.getChildCount(); i++) mChips.getChildAt(i).setFocusable(on);
    }

    /** Replace the chips (no-op if unchanged, so it can be called on every screen update). */
    public void setSuggestions(List<SuggestionEngine.Suggestion> list, boolean force) {
        if (list == null) list = new ArrayList<>();
        if (!force && !mChipDirty && sameAs(list)) return;
        mChipDirty = false;
        mShown = new ArrayList<>(list);
        mChips.removeAllViews();
        Context c = getContext();
        int gap = TermRes.dpi(c, 8);
        if (mSnippetsChip) mChips.addView(makeSnippetsChip(), new LayoutParams(LayoutParams.WRAP_CONTENT, TermRes.dpi(c, TOUCH_DP)));
        for (int i = 0; i < mShown.size(); i++) {
            View chip = makeChip(mShown.get(i));
            LayoutParams lp = new LayoutParams(LayoutParams.WRAP_CONTENT, TermRes.dpi(c, TOUCH_DP));
            if (i > 0 || mSnippetsChip) lp.setMarginStart(gap); // SN-10: start side (was left: off by one chip in RTL)
            mChips.addView(chip, lp);
        }
        // SN-10 (review-sec-vc29): show the START of the list; in RTL that is the far right, so onLayout scrolls there
        // once the new chips have their width (scrollTo(0, 0) alone showed the end of the list)
        mScroll.scrollTo(0, 0);
        mStartPending = true;
    }

    private boolean mSnippetsChip, mChipDirty;

    /** ux-0.4 S1: show / hide the leading "Snippets" chip (applied on the next {@link #setSuggestions}). */
    public void setSnippetsChip(boolean show) {
        if (mSnippetsChip == show) return;
        mSnippetsChip = show;
        mChipDirty = true;
    }

    /** ux-0.4 S1: the leading chip — same pill as the others, the snippet icon + "Snippets"; opens the picker. */
    private View makeSnippetsChip() {
        Context c = getContext();
        SuggestionEngine.Suggestion s = new SuggestionEngine.Suggestion(SuggestionEngine.Kind.SNIPPET,
            TermRes.string(c, "p4p_ws_snippets", "Snippets"), "", null);
        TextView tv = (TextView) makeChip(s);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setContentDescription(TermRes.string(c, "cn_key_snip_name", "Open snippets"));
        tv.setOnClickListener(new OnClickListener() {
            @Override
            public void onClick(View v) {
                v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                if (mListener != null) mListener.onSnippetsChip();
            }
        });
        tv.setOnLongClickListener(null);
        tv.setLongClickable(false);
        return tv;
    }

    public List<SuggestionEngine.Suggestion> getSuggestions() {
        return new ArrayList<>(mShown);
    }

    private boolean sameAs(List<SuggestionEngine.Suggestion> list) {
        if (list.size() != mShown.size()) return false;
        for (int i = 0; i < list.size(); i++) {
            SuggestionEngine.Suggestion a = list.get(i), b = mShown.get(i);
            if (a.kind != b.kind || !TextUtils.equals(a.label, b.label) || !TextUtils.equals(a.text, b.text)) return false;
        }
        return true;
    }

    private View makeChip(final SuggestionEngine.Suggestion s) {
        Context c = getContext();
        TextView tv = new TextView(c);
        tv.setSingleLine(true);
        tv.setEllipsize(TextUtils.TruncateAt.END);
        tv.setMaxWidth(TermRes.dpi(c, 220));
        tv.setMinWidth(TermRes.dpi(c, CHIP_MIN_W_DP));
        tv.setMinimumWidth(TermRes.dpi(c, CHIP_MIN_W_DP));
        tv.setTypeface(mMono);
        // 1.0 term10 (P-1): follows Text size up to 1.3x (32 dp pill); longer labels ellipsize, the a11y text is whole.
        tv.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, TermRes.cappedSpPx(c, 12.5f, TermTextScale.CHIP_MAX));
        tv.setTextColor(mTheme.suggestionText);
        tv.setIncludeFontPadding(false);
        tv.setGravity(Gravity.CENTER);
        tv.setText(s.label);
        int padH = TermRes.dpi(c, 11);
        tv.setFocusable(mChromeFocusable); // false outside chrome mode: a tap never pulls focus off the terminal
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(mTheme.chip);
        bg.setCornerRadius(TermRes.dp(c, 10));
        bg.setStroke(Math.max(1, TermRes.dpi(c, 1)), mTheme.chipLine);
        int iy = TermRes.dpi(c, pillInsetDp());
        tv.setBackground(new RippleDrawable(ColorStateList.valueOf(mTheme.ripple), new InsetDrawable(bg, 0, iy, 0, iy), null));
        // After setBackground: it replaces the view's padding with the InsetDrawable's (0, iy, 0, iy) (ux-fix NIT-03).
        tv.setPadding(padH, 0, padH, 0);
        String iconName = s.kind == SuggestionEngine.Kind.HISTORY ? "ic_cl_history"
            : s.kind == SuggestionEngine.Kind.SNIPPET ? "ic_cl_snippet" : null;
        if (iconName != null) {
            Drawable d = TermRes.drawable(c, iconName);
            if (d != null) {
                int sz = TermRes.dpi(c, 14);
                d.setBounds(0, 0, sz, sz);
                d.setTint(mTheme.accent);
                tv.setCompoundDrawables(d, null, null, null);
                tv.setCompoundDrawablePadding(TermRes.dpi(c, 6));
            }
        }
        String kindName = s.kind == SuggestionEngine.Kind.HISTORY ? TermRes.string(c, "term_sugg_history", "From history")
            : s.kind == SuggestionEngine.Kind.SNIPPET ? TermRes.string(c, "term_sugg_snippet", "Snippet")
            : TermRes.string(c, "term_sugg_key", "Key");
        tv.setContentDescription(TermRes.a11yJoin(c, s.label, kindName, s.hint)); // 1.0 term10: cl_a11y_join (zh 「，」)
        tv.setOnClickListener(new OnClickListener() {
            @Override
            public void onClick(View v) {
                v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                if (mListener != null) mListener.onSuggestion(s, s.kind == SuggestionEngine.Kind.KEY);
            }
        });
        if (s.kind != SuggestionEngine.Kind.KEY) {
            tv.setOnLongClickListener(new OnLongClickListener() {
                @Override
                public boolean onLongClick(View v) {
                    v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                    // sec-0.4 SN-7 (vc28): a chip whose label is cut off on screen only types its command (no Enter).
                    SuggestionEngine.Hold hold = SuggestionEngine.holdAction(s, labelCut(v));
                    boolean run = hold != SuggestionEngine.Hold.TYPE;
                    if (mListener != null) mListener.onSuggestion(s, run);
                    if (!run) typedHintOnce(v.getContext());
                    return true;
                }
            });
        }
        return tv;
    }

    /**
     * 0.5 (term05; SN-6 follow-up in NEXT_0.5): the first long-press in this app run that only TYPES its chip (the label
     * is cut, so it doesn't run: SN-7) shows a one-line hint, so the gesture doesn't feel dead. Once per process; a toast
     * (TalkBack reads it). Text: term_strings.xml {@code term_hold_typed_hint} (EN fallback here).
     */
    private static boolean sTypedHintShown;

    private static void typedHintOnce(Context c) {
        if (sTypedHintShown) return;
        sTypedHintShown = true;
        android.widget.Toast.makeText(c, TermRes.string(c, "term_hold_typed_hint", "Typed \u2014 press Enter to run"),
            android.widget.Toast.LENGTH_SHORT).show();
    }

    /** SN-7: true when chip [v] shows less than its whole label (ellipsized, wrapped, or not laid out yet = assume cut). */
    static boolean labelCut(View v) {
        if (!(v instanceof TextView)) return true;
        android.text.Layout l = ((TextView) v).getLayout();
        if (l == null || l.getLineCount() == 0) return true;
        if (l.getLineCount() > 1 || l.getEllipsisCount(0) > 0) return true;
        return !fullyShown(v); // sec-0.4 SN-9 (vc29)
    }

    /**
     * sec-0.4 SN-9 (review-sec-sn7, vc29): the whole chip is on screen AND clear of the row's 16 dp fading edge on any
     * side that can still scroll. A chip half past the row's edge ("git pus…" under the fade) counts as cut.
     * 0.5 (term05): the rule itself is {@link SuggestionRowGeometry#fullyShown} (JVM-tested); this reads the views.
     */
    private static boolean fullyShown(View v) {
        android.graphics.Rect r = new android.graphics.Rect();
        boolean chipVisible = v.getGlobalVisibleRect(r);
        for (android.view.ViewParent p = v.getParent(); p instanceof View; p = p.getParent()) {
            if (p instanceof HorizontalScrollView) {
                HorizontalScrollView sv = (HorizontalScrollView) p;
                android.graphics.Rect s = new android.graphics.Rect();
                boolean rowVisible = sv.getGlobalVisibleRect(s);
                int fade = sv.isHorizontalFadingEdgeEnabled() ? sv.getHorizontalFadingEdgeLength() : 0;
                return SuggestionRowGeometry.fullyShown(chipVisible, r.left, r.right, v.getWidth(), true, rowVisible,
                    s.left, s.right, fade, sv.canScrollHorizontally(1), sv.canScrollHorizontally(-1));
            }
        }
        return SuggestionRowGeometry.fullyShown(chipVisible, r.left, r.right, v.getWidth(), false, false, 0, 0, 0, false, false);
    }

    /** SN-10: set by {@link #setSuggestions}; {@link #onLayout} then scrolls the new chips to their start. */
    private boolean mStartPending;

    @Override
    protected void onLayout(boolean changed, int l, int t, int r, int b) {
        super.onLayout(changed, l, t, r, b);
        if (!mStartPending) return;
        mStartPending = false;
        View content = mScroll.getChildAt(0);
        int viewport = mScroll.getWidth() - mScroll.getPaddingLeft() - mScroll.getPaddingRight();
        mScroll.scrollTo(SuggestionRowGeometry.startScrollX(mScroll.getLayoutDirection() == LAYOUT_DIRECTION_RTL,
            content == null ? 0 : content.getWidth(), viewport), 0);
    }

    @Override
    protected void dispatchDraw(android.graphics.Canvas canvas) {
        // 1 px divider on top (mock: border-top #1b2129).
        android.graphics.Paint p = mLinePaint;
        p.setColor(mTheme.line);
        canvas.drawRect(0, 0, getWidth(), Math.max(1, TermRes.dp(getContext(), 1)), p);
        super.dispatchDraw(canvas);
    }

    private final android.graphics.Paint mLinePaint = new android.graphics.Paint();
}

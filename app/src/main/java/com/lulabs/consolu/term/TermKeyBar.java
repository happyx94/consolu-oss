package com.lulabs.consolu.term;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.PopupWindow;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/**
 * Lu Labs (Consolu): the smart key bar above the keyboard.
 * <ul>
 *   <li>Layout maths live in {@link KeyBarModel} (JVM-tested): every key is at least 44 dp wide (48 dp touch), so a
 *       portrait phone gets two rows — {@code esc / - | ↑ ~} over {@code tab ctrl alt ← ↓ →} — and wider screens one
 *       row when it fits. Compact mode (Settings → Key bar) turns the arrows into one D-pad key so it fits one row.</li>
 *   <li>Ctrl / Alt are sticky: tap = next key only (lit amber), double-tap = locked (lit + bar), tap again = off.</li>
 *   <li>Arrows fire on press and repeat while held (400 ms, then every 45 ms → 30 ms). The D-pad sends the arrow of the
 *       edge you tap (on release), repeats while held, and swiping on it sends arrows right away.</li>
 *   <li>Swiping anywhere on the bar sends arrow keys (one per ~20 dp), so the cursor can be "dragged".</li>
 *   <li>Symbol keys have an alternate (| → &amp;, / → \, ~ → `, - → _; RC3-03: ~ gave -, a key already on the bar), hinted top-right at 11 sp: long-press or
 *       swipe up on the key sends it, with a bubble above the key showing what was typed.</li>
 *   <li>Layout is a spec string (see {@link #setLayoutSpec}) so Settings can offer other key sets.</li>
 * </ul>
 * Framework views only. Every key is a real child view with a content description, so TalkBack can focus and
 * activate keys (double-tap = click, double-tap-and-hold = the alternate) even though touches go to the bar.
 */
public final class TermKeyBar extends ViewGroup {

    public interface Listener {
        /** A special key (KeyEvent.KEYCODE_*) with the modifiers that apply to it. */
        void onKeyCode(int keyCode, boolean ctrl, boolean alt);

        /** A printable key; the receiver applies (and consumes) sticky modifiers itself via {@link #consumeCtrl()}. */
        void onText(String text);

        void onToggleKeyboard();

        /** 0.4 (net04): an app-action key ({@link KeyBarModel#SNIP}) was tapped. Default: nothing. */
        default void onAppAction(String id) {
        }
    }

    public static final int MOD_OFF = StickyModifier.OFF, MOD_ONCE = StickyModifier.ONCE, MOD_LOCKED = StickyModifier.LOCKED;

    /** Portrait phone layout (two rows). */
    public static final String LAYOUT_PHONE = KeyBarModel.LAYOUT_PHONE;
    /** Wider screens (landscape, tablets, foldables). */
    public static final String LAYOUT_WIDE = KeyBarModel.LAYOUT_WIDE;

    static final int T_MOD_CTRL = 1, T_MOD_ALT = 2, T_KEYCODE = 3, T_TEXT = 4, T_ARROW = 5, T_KEYBOARD = 6, T_DPAD = 7, T_APP = 8;

    static final int[] DIR_CODES = {KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT};

    static final class Key {
        final int type;
        final String label;
        final String text;
        final String alt;
        final int keyCode;
        final boolean mono;
        final String icon;
        final String a11yName;

        Key(int type, String label, String text, String alt, int keyCode, boolean mono, String icon, String a11yName) {
            this.type = type;
            this.label = label;
            this.text = text;
            this.alt = alt;
            this.keyCode = keyCode;
            this.mono = mono;
            this.icon = icon;
            this.a11yName = a11yName;
        }
    }

    /** One key cell (drawn by itself; touch handled by the bar). */
    final class KeyView extends View {
        final Key key;
        final RectF rect = new RectF();
        final Path path = new Path();
        Drawable iconDrawable;
        /** D-pad: the edge being pressed (KeyBarModel.DIR_*), -1 = none. */
        int pressedDir = -1;
        private final int[] mActionIds;

        KeyView(Context c, Key key) {
            super(c);
            this.key = key;
            setClickable(true);
            setFocusable(false); // never steal focus (and the IME) from the terminal
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
            setContentDescription(key.alt != null
                ? TermRes.string(c, "term_key_alt_a11y", "%1$s, long-press for %2$s", key.a11yName, key.alt) : key.a11yName);
            setOnClickListener(new OnClickListener() {
                @Override
                public void onClick(View v) {
                    // Reached only through accessibility (the bar intercepts real touches).
                    fireTap(KeyView.this);
                }
            });
            if (key.alt != null) {
                setOnLongClickListener(new OnLongClickListener() {
                    @Override
                    public boolean onLongClick(View v) {
                        if (mListener != null) mListener.onText(KeyView.this.key.alt);
                        return true;
                    }
                });
            }
            if (key.icon != null) {
                iconDrawable = TermRes.drawable(c, key.icon);
            }
            if (key.type == T_DPAD) {
                mActionIds = new int[4];
                for (int i = 0; i < 4; i++) mActionIds[i] = View.generateViewId();
            } else {
                mActionIds = null;
            }
        }

        boolean lit() {
            return (key.type == T_MOD_CTRL && mCtrl.isOn()) || (key.type == T_MOD_ALT && mAlt.isOn());
        }

        boolean locked() {
            return (key.type == T_MOD_CTRL && mCtrl.isLocked()) || (key.type == T_MOD_ALT && mAlt.isLocked());
        }

        @Override
        public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
            super.onInitializeAccessibilityNodeInfo(info);
            if (mActionIds != null) {
                Context c = getContext();
                String[] names = {TermRes.string(c, "term_key_left", "Left arrow"), TermRes.string(c, "term_key_up", "Up arrow"),
                    TermRes.string(c, "term_key_down", "Down arrow"), TermRes.string(c, "term_key_right", "Right arrow")};
                for (int i = 0; i < 4; i++) info.addAction(new AccessibilityNodeInfo.AccessibilityAction(mActionIds[i], names[i]));
            }
        }

        @Override
        public boolean performAccessibilityAction(int action, Bundle args) {
            if (mActionIds != null) {
                for (int i = 0; i < 4; i++) {
                    if (action == mActionIds[i]) {
                        sendKeyCode(DIR_CODES[i], consumeCtrl(), consumeAlt());
                        return true;
                    }
                }
            }
            return super.performAccessibilityAction(action, args);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float w = getWidth(), h = getHeight();
            float r = mRadius;
            boolean lit = lit();
            mPaint.setStyle(Paint.Style.FILL);
            mPaint.setColor(lit ? mTheme.keyEdgeOn : mTheme.keyEdge);
            rect.set(0, 0, w, h);
            canvas.drawRoundRect(rect, r, r, mPaint);
            mPaint.setColor(lit ? mTheme.accent : mTheme.keyBg);
            rect.set(0, 0, w, h - mEdge);
            canvas.drawRoundRect(rect, r, r, mPaint);
            float cy = (h - mEdge) / 2f;
            int fg = lit ? mTheme.onAccent : mTheme.keyText;
            if (key.type == T_DPAD) {
                drawDpad(canvas, w, h - mEdge, fg);
            } else {
                if (isPressed()) {
                    mPaint.setColor(mTheme.ripple);
                    rect.set(0, 0, w, h - mEdge);
                    canvas.drawRoundRect(rect, r, r, mPaint);
                }
                if (key.type == T_ARROW || key.type == T_KEYBOARD || (key.type == T_APP && iconDrawable != null)) {
                    drawIcon(canvas, w / 2f, cy, fg, key.keyCode, iconDrawable);
                } else {
                    Paint p = key.mono ? mMonoPaint : mLabelPaint;
                    p.setColor(fg);
                    String label = key.label;
                    float maxW = w - mEdge * 4;
                    // 1.0 term10 (P-1): the size follows Text size up to 1.3x (paint setup); a label still wider than
                    // its key shrinks to fit (>= 70 %) instead of being cut to 2 letters ("ctrl" -> "ct" at 2.0x on
                    // 360 dp). Truncation stays only as the last resort of a very crowded custom bar; the key's
                    // accessibility text is always the full name.
                    float size = p.getTextSize();
                    float measured = p.measureText(label);
                    if (measured > maxW) {
                        p.setTextSize(TermTextScale.fit(size, measured, maxW, size * TermTextScale.FIT_MIN_FRACTION));
                        if (p.measureText(label) > maxW && label.length() > 2) label = label.substring(0, 2);
                    }
                    Paint.FontMetrics fm = p.getFontMetrics();
                    float baseline = cy - (fm.ascent + fm.descent) / 2f;
                    canvas.drawText(label, w / 2f, baseline, p);
                    p.setTextSize(size);
                    if (key.alt != null) {
                        // ux-fix S9: 11 sp hint in the top-right corner.
                        mHintPaint.setColor(lit ? mTheme.onAccent : mTheme.muted);
                        canvas.drawText(key.alt, w - mHintInsetX, mHintInsetY - mHintPaint.ascent(), mHintPaint);
                    }
                }
            }
            if (locked()) {
                mPaint.setColor(mTheme.onAccent);
                float bw = mEdge * 6, bh = mEdge;
                rect.set(w / 2f - bw / 2f, h - mEdge * 4.5f, w / 2f + bw / 2f, h - mEdge * 4.5f + bh);
                canvas.drawRoundRect(rect, bh, bh, mPaint);
            }
        }

        /** Four chevrons at the edges of the face; the pressed edge gets a soft disc. */
        private void drawDpad(Canvas canvas, float w, float h, int fg) {
            float cx = w / 2f, cy = h / 2f;
            float ox = Math.min(w * 0.30f, mIconSize * 1.25f), oy = h * 0.27f;
            float[][] at = {{cx - ox, cy}, {cx, cy - oy}, {cx, cy + oy}, {cx + ox, cy}};
            if (pressedDir >= 0) {
                mPaint.setColor(mTheme.ripple);
                canvas.drawCircle(at[pressedDir][0], at[pressedDir][1], Math.min(h * 0.36f, mIconSize * 1.05f), mPaint);
            }
            float small = mIconSize * 0.8f;
            for (int i = 0; i < 4; i++) drawIcon(canvas, at[i][0], at[i][1], fg, DIR_CODES[i], null, small);
            mPaint.setColor(mTheme.muted);
            canvas.drawCircle(cx, cy, mEdge * 0.9f, mPaint);
        }

        private void drawIcon(Canvas canvas, float cx, float cy, int color, int keyCode, Drawable d) {
            drawIcon(canvas, cx, cy, color, keyCode, d, mIconSize);
        }

        private void drawIcon(Canvas canvas, float cx, float cy, int color, int keyCode, Drawable d, float size) {
            int s = Math.round(size);
            if (d != null) {
                d.setTint(color);
                d.setBounds(Math.round(cx - s / 2f), Math.round(cy - s / 2f), Math.round(cx + s / 2f), Math.round(cy + s / 2f));
                d.draw(canvas);
                return;
            }
            // Chevrons / keyboard glyph drawn in code.
            mStrokePaint.setColor(color);
            path.reset();
            float a = s * 0.22f;
            switch (keyCode) {
                case KeyEvent.KEYCODE_DPAD_LEFT:
                    path.moveTo(cx + a * 0.6f, cy - a * 1.2f);
                    path.lineTo(cx - a * 0.6f, cy);
                    path.lineTo(cx + a * 0.6f, cy + a * 1.2f);
                    break;
                case KeyEvent.KEYCODE_DPAD_RIGHT:
                    path.moveTo(cx - a * 0.6f, cy - a * 1.2f);
                    path.lineTo(cx + a * 0.6f, cy);
                    path.lineTo(cx - a * 0.6f, cy + a * 1.2f);
                    break;
                case KeyEvent.KEYCODE_DPAD_UP:
                    path.moveTo(cx - a * 1.2f, cy + a * 0.6f);
                    path.lineTo(cx, cy - a * 0.6f);
                    path.lineTo(cx + a * 1.2f, cy + a * 0.6f);
                    break;
                case KeyEvent.KEYCODE_DPAD_DOWN:
                    path.moveTo(cx - a * 1.2f, cy - a * 0.6f);
                    path.lineTo(cx, cy + a * 0.6f);
                    path.lineTo(cx + a * 1.2f, cy - a * 0.6f);
                    break;
                default: // keyboard: a rounded rect with a space bar
                    rect.set(cx - s * 0.45f, cy - s * 0.3f, cx + s * 0.45f, cy + s * 0.3f);
                    path.addRoundRect(rect, s * 0.08f, s * 0.08f, Path.Direction.CW);
                    path.moveTo(cx - s * 0.2f, cy + s * 0.12f);
                    path.lineTo(cx + s * 0.2f, cy + s * 0.12f);
            }
            canvas.drawPath(path, mStrokePaint);
        }
    }

    // ------------------------------------------------------------------ state

    private TermTheme mTheme;
    private Listener mListener;
    private final List<KeyView> mKeys = new ArrayList<>();
    /** F4-NIT-7: keys take keyboard focus (chrome mode, see {@link #setChromeFocusable}). */
    private boolean mChromeFocusable;
    private final List<KeyBarModel.Cell> mCells = new ArrayList<>();
    private final StickyModifier mCtrl = new StickyModifier(), mAlt = new StickyModifier();
    /** Custom ids (migrated), or null = automatic. */
    private List<String> mCustom;
    private boolean mCompact;
    /** The ids in use (custom, or the automatic choice for the current width). */
    private List<String> mIds = new ArrayList<>();
    private KeyBarModel.Plan mPlan;
    private String mPlanSig = "";

    private final Paint mPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mLabelPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mMonoPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mHintPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mStrokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Typeface mMono;

    private final float mRadius, mEdge, mIconSize, mSwipeStep, mHintInsetX, mHintInsetY, mDensity;
    private final int mTouchSlop;
    private final Handler mHandler = new Handler(Looper.getMainLooper());

    public TermKeyBar(Context c, TermTheme theme) {
        super(c);
        mTheme = theme;
        mDensity = c.getResources().getDisplayMetrics().density;
        mRadius = TermRes.dp(c, 10);
        mEdge = TermRes.dp(c, 2);
        mIconSize = TermRes.dp(c, 16);
        mSwipeStep = TermRes.dp(c, 20);
        mHintInsetX = TermRes.dp(c, 8);
        mHintInsetY = TermRes.dp(c, 3);
        mTouchSlop = ViewConfiguration.get(c).getScaledTouchSlop();
        setWillNotDraw(false);
        setClipChildren(false);
        setMotionEventSplittingEnabled(false);

        Typeface sans600 = Typeface.create(Typeface.DEFAULT, 600, false);
        mLabelPaint.setTypeface(sans600);
        // 1.0 term10 (P-1): chrome labels follow the font scale up to a cap (fixed 42 dp keys).
        mLabelPaint.setTextSize(TermRes.cappedSpPx(c, 13, TermTextScale.KEY_LABEL_MAX));
        mLabelPaint.setTextAlign(Paint.Align.CENTER);
        Typeface mono = TermRes.font(c, "jetbrains_mono_regular");
        mMono = mono != null ? mono : Typeface.MONOSPACE;
        mMonoPaint.setTypeface(mMono);
        mMonoPaint.setTextSize(TermRes.cappedSpPx(c, 15, TermTextScale.KEY_LABEL_MAX));
        mMonoPaint.setTextAlign(Paint.Align.CENTER);
        mHintPaint.setTypeface(mMono);
        mHintPaint.setTextSize(TermRes.cappedSpPx(c, HINT_SP, TermTextScale.KEY_HINT_MAX));
        mHintPaint.setTextAlign(Paint.Align.CENTER);
        mStrokePaint.setStyle(Paint.Style.STROKE);
        mStrokePaint.setStrokeWidth(TermRes.dp(c, 2.2f));
        mStrokePaint.setStrokeCap(Paint.Cap.ROUND);
        mStrokePaint.setStrokeJoin(Paint.Join.ROUND);
        mCompact = KeyBarPrefs.isCompact(c);
        // Before the first measure: plan for the screen width so getLayoutSpec() is meaningful right away.
        ensurePlan(c.getResources().getDisplayMetrics().widthPixels, false);
    }

    /** Long-press hint size (ux-fix S9: was 9 sp). */
    static final float HINT_SP = 11f;

    public void setListener(Listener l) {
        mListener = l;
    }

    public void setTheme(TermTheme theme) {
        mTheme = theme;
        if (mBubble != null && mBubble.isShowing()) mBubble.dismiss(); // ux04fix: never leave an old bubble window behind
        mBubble = null; // rebuilt in the new colours
        invalidateKeys();
    }

    /**
     * sec-0.4 L-7 (ux04fix): close the alternate-preview bubble now (it is its own PopupWindow, so the app-lock veil on the
     * decor can't cover it). Called when the screen pauses or the veil goes on.
     */
    public void dismissPopups() {
        removeCallbacks(mHideBubble);
        if (mBubble != null && mBubble.isShowing()) mBubble.dismiss();
    }

    /**
     * Key set as space-separated tokens: esc tab ctrl alt arrows kbd home end pgup pgdn del ins f1..f12, or any
     * short literal ("|", "/", "-"). {@code null} = automatic (phone layout, wide layouts from 560 dp). Saved layouts
     * go through {@link KeyBarModel#migrate} (the 0.1 default means automatic).
     */
    public void setLayoutSpec(String spec) {
        mCustom = KeyBarModel.migrateSpec(spec);
        replan();
    }

    /** Compact mode: arrows as one D-pad key (Settings → Key bar; also followed live from {@link KeyBarPrefs}). */
    public void setCompact(boolean compact) {
        if (compact == mCompact) return;
        mCompact = compact;
        replan();
    }

    public boolean isCompact() {
        return mCompact;
    }

    public String getLayoutSpec() {
        return KeyBarModel.join(mIds);
    }

    /** Rows currently shown (1 or 2 on phones). */
    public int getRowCount() {
        return mPlan != null ? mPlan.rows : 1;
    }

    private void replan() {
        int w = getWidth() > 0 ? getWidth() : getResources().getDisplayMetrics().widthPixels;
        ensurePlan(w, true);
        requestLayout();
        invalidate();
    }

    // ------------------------------------------------------------------ prefs (compact) follow-up

    private final SharedPreferences.OnSharedPreferenceChangeListener mPrefsListener = new SharedPreferences.OnSharedPreferenceChangeListener() {
        @Override
        public void onSharedPreferenceChanged(SharedPreferences sp, String key) {
            if (key == null || KeyBarPrefs.KEY_COMPACT.equals(key)) setCompact(KeyBarPrefs.isCompact(getContext()));
        }
    };

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        KeyBarPrefs.prefs(getContext()).registerOnSharedPreferenceChangeListener(mPrefsListener);
        setCompact(KeyBarPrefs.isCompact(getContext()));
    }

    // ------------------------------------------------------------------ modifiers

    public int getCtrlState() {
        return mCtrl.getState();
    }

    public int getAltState() {
        return mAlt.getState();
    }

    /** Read Ctrl for one key: true if on; a one-shot Ctrl turns off. */
    public boolean consumeCtrl() {
        boolean once = mCtrl.getState() == MOD_ONCE;
        boolean on = mCtrl.consume();
        if (once) invalidateKeys();
        return on;
    }

    public boolean consumeAlt() {
        boolean once = mAlt.getState() == MOD_ONCE;
        boolean on = mAlt.consume();
        if (once) invalidateKeys();
        return on;
    }

    public void clearModifiers() {
        mCtrl.clear();
        mAlt.clear();
        invalidateKeys();
    }

    private void tapModifier(int type) {
        (type == T_MOD_CTRL ? mCtrl : mAlt).tap(SystemClock.uptimeMillis());
        invalidateKeys();
    }

    private void invalidateKeys() {
        Context c = getContext();
        for (KeyView k : mKeys) {
            if (k.key.type == T_MOD_CTRL || k.key.type == T_MOD_ALT) {
                int st = (k.key.type == T_MOD_CTRL ? mCtrl : mAlt).getState();
                k.setStateDescription(st == MOD_LOCKED ? TermRes.string(c, "term_state_locked", "Locked on")
                    : st == MOD_ONCE ? TermRes.string(c, "term_state_on", "On, next key only") : TermRes.string(c, "term_state_off", "Off"));
            }
            k.invalidate();
        }
        invalidate();
    }

    // ------------------------------------------------------------------ keys

    /** Long-press / swipe-up alternate of a literal key, or null. */
    static String alternateFor(String t) {
        return KeyBarModel.alternateFor(t);
    }

    private Key parseToken(String t) {
        Context c = getContext();
        switch (t) {
            case "esc":
                return new Key(T_KEYCODE, "esc", null, null, KeyEvent.KEYCODE_ESCAPE, false, null, TermRes.string(c, "term_key_esc", "Escape"));
            case "tab":
                return new Key(T_KEYCODE, "tab", null, null, KeyEvent.KEYCODE_TAB, false, null, TermRes.string(c, "term_key_tab", "Tab"));
            case "ctrl":
                return new Key(T_MOD_CTRL, "ctrl", null, null, 0, false, null, TermRes.string(c, "term_key_ctrl", "Control"));
            case "alt":
                return new Key(T_MOD_ALT, "alt", null, null, 0, false, null, TermRes.string(c, "term_key_alt", "Alt"));
            case "home":
                return new Key(T_KEYCODE, "home", null, null, KeyEvent.KEYCODE_MOVE_HOME, false, null, TermRes.string(c, "term_key_home", "Home"));
            case "end":
                return new Key(T_KEYCODE, "end", null, null, KeyEvent.KEYCODE_MOVE_END, false, null, TermRes.string(c, "term_key_end", "End"));
            case "pgup":
                return new Key(T_KEYCODE, "pgup", null, null, KeyEvent.KEYCODE_PAGE_UP, false, null, TermRes.string(c, "term_key_pgup", "Page up"));
            case "pgdn":
                return new Key(T_KEYCODE, "pgdn", null, null, KeyEvent.KEYCODE_PAGE_DOWN, false, null, TermRes.string(c, "term_key_pgdn", "Page down"));
            case "del":
                return new Key(T_KEYCODE, "del", null, null, KeyEvent.KEYCODE_FORWARD_DEL, false, null, TermRes.string(c, "term_key_del", "Delete"));
            case "ins":
                return new Key(T_KEYCODE, "ins", null, null, KeyEvent.KEYCODE_INSERT, false, null, TermRes.string(c, "term_key_ins", "Insert"));
            case "kbd":
                return new Key(T_KEYBOARD, "", null, null, 0, false, "ic_cl_keyboard", TermRes.string(c, "term_kb_toggle", "Show or hide keyboard"));
            case KeyBarModel.SNIP:
                // 0.4 (net04, ui04-power R1): opens the Snippets picker (TerminalScreen.Host.onSnippetsRequested).
                return new Key(T_APP, KeyBarModel.SNIP, null, null, 0, false, "ic_cl_snippet_b", TermRes.string(c, "cn_key_snip_name", "Open snippets"));
            default:
                break;
        }
        if (t.length() >= 2 && t.length() <= 3 && t.charAt(0) == 'f' && Character.isDigit(t.charAt(1))) {
            int n = Integer.parseInt(t.substring(1));
            if (n >= 1 && n <= 12) {
                return new Key(T_KEYCODE, "F" + n, null, null, KeyEvent.KEYCODE_F1 + n - 1, false, null, "F" + n);
            }
        }
        return new Key(T_TEXT, t, t, alternateFor(t), 0, true, null, TermRes.string(c, "term_key_char", "%1$s key", t));
    }

    private Key cellKey(KeyBarModel.Cell cell) {
        Context c = getContext();
        switch (cell.kind) {
            case KeyBarModel.K_LEFT:
                return new Key(T_ARROW, "", null, null, KeyEvent.KEYCODE_DPAD_LEFT, false, "ic_cl_chevl_b", TermRes.string(c, "term_key_left", "Left arrow"));
            case KeyBarModel.K_UP:
                return new Key(T_ARROW, "", null, null, KeyEvent.KEYCODE_DPAD_UP, false, "ic_cl_chevu_b", TermRes.string(c, "term_key_up", "Up arrow"));
            case KeyBarModel.K_DOWN:
                return new Key(T_ARROW, "", null, null, KeyEvent.KEYCODE_DPAD_DOWN, false, "ic_cl_chevd_b", TermRes.string(c, "term_key_down", "Down arrow"));
            case KeyBarModel.K_RIGHT:
                return new Key(T_ARROW, "", null, null, KeyEvent.KEYCODE_DPAD_RIGHT, false, "ic_cl_chevr_b", TermRes.string(c, "term_key_right", "Right arrow"));
            case KeyBarModel.K_DPAD:
                return new Key(T_DPAD, "", null, null, 0, false, null, TermRes.string(c, "term_key_dpad", "Arrow pad"));
            default:
                return parseToken(cell.id);
        }
    }

    /**
     * Picks the ids (custom or automatic) and the plan for a bar {@code widthPx} wide and rebuilds the key views when
     * the arrangement changed. Safe inside measure: children are swapped without requesting another layout.
     */
    private void ensurePlan(int widthPx, boolean inLayoutPass) {
        float wDp = Math.max(1, widthPx) / mDensity;
        boolean land = getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE;
        List<String> ids = mCustom != null ? mCustom : KeyBarModel.tokens(KeyBarModel.autoSpec(wDp, land, mCompact));
        String oldSpec = KeyBarModel.join(mIds);
        mIds = new ArrayList<>(ids);
        KeyBarModel.Plan plan = KeyBarModel.plan(mIds, wDp, mCompact);
        mPlan = plan;
        String sig = plan.describe() + "|" + plan.rows + "|" + mCompact;
        if (!sig.equals(mPlanSig)) {
            mPlanSig = sig;
            rebuildKeys(plan, inLayoutPass);
        } else {
            for (int i = 0; i < mCells.size() && i < plan.cells.size(); i++) mCells.set(i, plan.cells.get(i));
        }
        if (!oldSpec.equals(KeyBarModel.join(mIds)) && mSpecListener != null) {
            post(new Runnable() {
                @Override
                public void run() {
                    if (mSpecListener != null) mSpecListener.run();
                }
            });
        }
    }

    /**
     * F4-NIT-7 (KeyRouting chrome mode, entered with Ctrl+Tab from the terminal): keys take keyboard focus, so Tab /
     * arrows reach them and Enter / Space press them (View's own key handling performs the click: {@link #fireTap}).
     * The D-pad key stays out: its four directions are touch / TalkBack actions, and a keyboard has arrow keys.
     * Off (the normal state) = no key ever takes focus, so a tap never pulls focus or the IME off the terminal.
     */
    public void setChromeFocusable(boolean on) {
        if (mChromeFocusable == on) return;
        mChromeFocusable = on;
        for (KeyView k : mKeys) k.setFocusable(chromeFocusable(k));
    }

    private boolean chromeFocusable(KeyView k) {
        return mChromeFocusable && k.key.type != T_DPAD;
    }

    private void rebuildKeys(KeyBarModel.Plan plan, boolean inLayoutPass) {
        cancelPress();
        if (inLayoutPass) removeAllViewsInLayout();
        else removeAllViews();
        mKeys.clear();
        mCells.clear();
        Context c = getContext();
        // Children in reading order (row by row), so TalkBack walks the bar the way it looks.
        for (KeyBarModel.Cell cell : plan.cells) {
            KeyView kv = new KeyView(c, cellKey(cell));
            kv.setFocusable(chromeFocusable(kv));
            mKeys.add(kv);
            mCells.add(cell);
            if (inLayoutPass) addViewInLayout(kv, -1, generateDefaultLayoutParams(), true);
            else addView(kv);
        }
        invalidateKeys();
    }

    @Override
    protected LayoutParams generateDefaultLayoutParams() {
        return new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
    }

    // ------------------------------------------------------------------ layout

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int w = MeasureSpec.getSize(widthMeasureSpec);
        if (w > 0 && (mPlan == null || Math.abs(mPlan.widthDp - w / mDensity) > 0.01f)) ensurePlan(w, true);
        int h = Math.round(mPlan.heightDp() * mDensity);
        int keyH = Math.round(KeyBarModel.KEY_H_DP * mDensity);
        for (int i = 0; i < mKeys.size(); i++) {
            KeyBarModel.Cell cell = mCells.get(i);
            mKeys.get(i).measure(MeasureSpec.makeMeasureSpec(Math.max(1, Math.round(cell.w * mDensity)), MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(keyH, MeasureSpec.EXACTLY));
        }
        setMeasuredDimension(w, h);
    }

    /** Layout spec the automatic mode picks for a bar {@code widthDp} wide (portrait, two-row mode). */
    static String autoSpecFor(float widthDp) {
        return KeyBarModel.autoSpec(widthDp, false, false);
    }

    private Runnable mSpecListener;

    /** Called after the automatic mode switched layouts (the screen re-checks where the keyboard toggle lives). */
    public void setOnLayoutSpecChanged(Runnable r) {
        mSpecListener = r;
    }

    @Override
    protected void onLayout(boolean changed, int l, int t, int r, int b) {
        int keyH = Math.round(KeyBarModel.KEY_H_DP * mDensity);
        for (int i = 0; i < mKeys.size(); i++) {
            KeyBarModel.Cell cell = mCells.get(i);
            int left = Math.round(cell.x * mDensity);
            int right = Math.round((cell.x + cell.w) * mDensity);
            int top = Math.round(cell.top() * mDensity);
            mKeys.get(i).layout(left, top, right, top + keyH);
        }
    }

    // ------------------------------------------------------------------ touch

    private KeyView mDownKey;
    private float mDownX, mDownY, mStepX, mStepY;
    private boolean mSwiping, mConsumed, mAltSwipe;
    private boolean mRepCtrl, mRepAlt;
    private int mRepeatCount;
    private int mRepeatCode;

    private final Runnable mRepeat = new Runnable() {
        @Override
        public void run() {
            if (mDownKey == null || mSwiping) return;
            sendKeyCode(mRepeatCode, mRepCtrl, mRepAlt);
            mConsumed = true;
            mRepeatCount++;
            mHandler.postDelayed(this, mRepeatCount > 20 ? 30 : 45);
        }
    };

    private final Runnable mLongPress = new Runnable() {
        @Override
        public void run() {
            if (mDownKey == null || mSwiping || mAltSwipe || mDownKey.key.alt == null) return;
            mConsumed = true;
            mDownKey.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            showBubble(mDownKey, mDownKey.key.alt);
            if (mListener != null) mListener.onText(mDownKey.key.alt);
        }
    };

    /** Nearest key: first the nearest row, then the nearest key in it, so gaps never swallow taps. */
    private KeyView keyAt(float x, float y) {
        KeyView best = null;
        float bestDy = Float.MAX_VALUE, bestDx = Float.MAX_VALUE;
        for (KeyView k : mKeys) {
            float cx = (k.getLeft() + k.getRight()) / 2f, cy = (k.getTop() + k.getBottom()) / 2f;
            float dx = Math.max(0, Math.abs(x - cx) - (k.getRight() - k.getLeft()) / 2f);
            float dy = Math.max(0, Math.abs(y - cy) - (k.getBottom() - k.getTop()) / 2f);
            if (dy < bestDy - 0.5f || (Math.abs(dy - bestDy) <= 0.5f && dx < bestDx)) {
                bestDy = dy;
                bestDx = dx;
                best = k;
            }
        }
        return best;
    }

    private int dpadDir(KeyView k, float x, float y) {
        float cx = (k.getLeft() + k.getRight()) / 2f, cy = (k.getTop() + k.getBottom() - mEdge) / 2f;
        return KeyBarModel.dpadDirection(x - cx, y - cy);
    }

    @Override
    public boolean onInterceptTouchEvent(MotionEvent ev) {
        return true;
    }

    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        switch (ev.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: {
                mDownX = mStepX = ev.getX();
                mDownY = mStepY = ev.getY();
                mSwiping = false;
                mConsumed = false;
                mAltSwipe = false;
                mRepeatCount = 0;
                mDownKey = keyAt(ev.getX(), ev.getY());
                if (mDownKey != null) {
                    mDownKey.setPressed(true);
                    mDownKey.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                    if (mDownKey.key.type == T_ARROW) {
                        mRepCtrl = consumeCtrl();
                        mRepAlt = consumeAlt();
                        mRepeatCode = mDownKey.key.keyCode;
                        sendKeyCode(mRepeatCode, mRepCtrl, mRepAlt);
                        mConsumed = true;
                        mHandler.postDelayed(mRepeat, 400);
                    } else if (mDownKey.key.type == T_DPAD) {
                        // Fires on release (a swipe that starts here shouldn't also send the touched edge first);
                        // holding repeats the touched edge.
                        mDownKey.pressedDir = dpadDir(mDownKey, ev.getX(), ev.getY());
                        mRepeatCode = DIR_CODES[mDownKey.pressedDir];
                        mDownKey.invalidate();
                        mHandler.postDelayed(mDpadHold, 400);
                    } else if (mDownKey.key.alt != null) {
                        mHandler.postDelayed(mLongPress, ViewConfiguration.getLongPressTimeout());
                    }
                }
                return true;
            }
            case MotionEvent.ACTION_MOVE: {
                float x = ev.getX(), y = ev.getY();
                float dx = x - mDownX, dy = y - mDownY;
                float slop = mTouchSlop * 1.5f;
                if (mAltSwipe) return true;
                if (!mSwiping && mDownKey != null && mDownKey.key.alt != null && !mConsumed
                    && dy < -slop && Math.abs(dy) > Math.abs(dx) * 1.5f) {
                    // Swipe up on a key with an alternate: the alternate, typed on release (S9).
                    mAltSwipe = true;
                    mConsumed = true;
                    mHandler.removeCallbacks(mLongPress);
                    mDownKey.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                    showBubble(mDownKey, mDownKey.key.alt);
                    return true;
                }
                if (!mSwiping && (Math.abs(dx) > slop || Math.abs(dy) > slop)) {
                    mSwiping = true;
                    boolean fromDpad = mDownKey != null && mDownKey.key.type == T_DPAD && !mConsumed;
                    cancelPress();
                    mStepX = mDownX;
                    mStepY = mDownY;
                    mRepCtrl = consumeCtrl();
                    mRepAlt = consumeAlt();
                    if (fromDpad) {
                        // A flick on the D-pad sends its direction at once, then one arrow per step as usual.
                        int dir = KeyBarModel.dpadDirection(dx, dy);
                        sendKeyCode(DIR_CODES[dir], mRepCtrl, mRepAlt);
                        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                        if (dir == KeyBarModel.DIR_LEFT || dir == KeyBarModel.DIR_RIGHT) mStepX = x;
                        else mStepY = y;
                    }
                }
                if (mSwiping) {
                    while (Math.abs(x - mStepX) >= mSwipeStep) {
                        boolean right = x > mStepX;
                        sendKeyCode(right ? KeyEvent.KEYCODE_DPAD_RIGHT : KeyEvent.KEYCODE_DPAD_LEFT, mRepCtrl, mRepAlt);
                        mStepX += right ? mSwipeStep : -mSwipeStep;
                        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                    }
                    while (Math.abs(y - mStepY) >= mSwipeStep * 1.2f) {
                        boolean down = y > mStepY;
                        sendKeyCode(down ? KeyEvent.KEYCODE_DPAD_DOWN : KeyEvent.KEYCODE_DPAD_UP, mRepCtrl, mRepAlt);
                        mStepY += down ? mSwipeStep * 1.2f : -mSwipeStep * 1.2f;
                        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                    }
                }
                return true;
            }
            case MotionEvent.ACTION_UP: {
                KeyView k = mDownKey;
                boolean altSwipe = mAltSwipe;
                boolean fire = k != null && !mSwiping && !mConsumed;
                cancelPress();
                if (altSwipe && k != null && k.key.alt != null) {
                    if (mListener != null) mListener.onText(k.key.alt);
                } else if (fire) {
                    if (k.key.type == T_DPAD) sendKeyCode(mRepeatCode, consumeCtrl(), consumeAlt());
                    else fireTap(k);
                }
                hideBubbleSoon();
                mDownKey = null;
                return true;
            }
            case MotionEvent.ACTION_CANCEL:
                cancelPress();
                hideBubbleSoon();
                mDownKey = null;
                return true;
            default:
                return true;
        }
    }

    private final Runnable mDpadHold = new Runnable() {
        @Override
        public void run() {
            if (mDownKey == null || mSwiping || mDownKey.key.type != T_DPAD) return;
            mRepCtrl = consumeCtrl();
            mRepAlt = consumeAlt();
            mRepeat.run();
        }
    };

    private void cancelPress() {
        mHandler.removeCallbacks(mRepeat);
        mHandler.removeCallbacks(mLongPress);
        mHandler.removeCallbacks(mDpadHold);
        if (mDownKey != null) {
            mDownKey.setPressed(false);
            if (mDownKey.pressedDir >= 0) {
                mDownKey.pressedDir = -1;
                mDownKey.invalidate();
            }
        }
    }

    private void sendKeyCode(int keyCode, boolean ctrl, boolean alt) {
        if (mListener != null) mListener.onKeyCode(keyCode, ctrl, alt);
    }

    void fireTap(KeyView k) {
        Key key = k.key;
        switch (key.type) {
            case T_MOD_CTRL:
            case T_MOD_ALT:
                tapModifier(key.type);
                break;
            case T_KEYCODE:
            case T_ARROW:
                sendKeyCode(key.keyCode, consumeCtrl(), consumeAlt());
                break;
            case T_TEXT:
                if (mListener != null) mListener.onText(key.text);
                break;
            case T_KEYBOARD:
                if (mListener != null) mListener.onToggleKeyboard();
                break;
            case T_APP: // 0.4 (net04): "snip" — the host opens its Snippets picker
                if (mListener != null) mListener.onAppAction(key.label);
                break;
            default: // T_DPAD: TalkBack uses its four custom actions
                break;
        }
    }

    // ------------------------------------------------------------------ alternate preview bubble (S9)

    private PopupWindow mBubble;
    private TextView mBubbleText;

    private final Runnable mHideBubble = new Runnable() {
        @Override
        public void run() {
            if (mBubble != null && mBubble.isShowing()) mBubble.dismiss();
        }
    };

    private void showBubble(KeyView k, String text) {
        if (getWindowToken() == null) return;
        Context c = getContext();
        if (mBubble == null) {
            mBubbleText = new TextView(c);
            mBubbleText.setTypeface(mMono);
            mBubbleText.setTextSize(TypedValue.COMPLEX_UNIT_PX, TermRes.cappedSpPx(c, 22, TermTextScale.KEY_LABEL_MAX)); // 1.0 term10
            mBubbleText.setGravity(Gravity.CENTER);
            mBubbleText.setIncludeFontPadding(false);
            mBubble = new PopupWindow(mBubbleText);
            mBubble.setTouchable(false);
            mBubble.setFocusable(false);
            mBubble.setClippingEnabled(false);
            mBubble.setAnimationStyle(0);
            mBubble.setElevation(TermRes.dp(c, 6));
        }
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(mTheme.accent);
        bg.setCornerRadius(mRadius);
        mBubbleText.setBackground(bg);
        mBubbleText.setTextColor(mTheme.onAccent);
        mBubbleText.setText(text);
        int bw = Math.max(k.getWidth(), TermRes.dpi(c, 52));
        int bh = TermRes.dpi(c, 52);
        mBubble.setWidth(bw);
        mBubble.setHeight(bh);
        int[] loc = new int[2];
        k.getLocationInWindow(loc);
        int x = loc[0] + (k.getWidth() - bw) / 2;
        int y = loc[1] - bh - TermRes.dpi(c, 6);
        mHandler.removeCallbacks(mHideBubble);
        if (mBubble.isShowing()) mBubble.update(x, y, bw, bh);
        else mBubble.showAtLocation(this, Gravity.NO_GRAVITY, x, y);
        announceForAccessibility(text);
    }

    private void hideBubbleSoon() {
        if (mBubble != null && mBubble.isShowing()) {
            mHandler.removeCallbacks(mHideBubble);
            mHandler.postDelayed(mHideBubble, 260);
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        cancelPress();
        mHandler.removeCallbacks(mHideBubble);
        if (mBubble != null && mBubble.isShowing()) mBubble.dismiss();
        KeyBarPrefs.prefs(getContext()).unregisterOnSharedPreferenceChangeListener(mPrefsListener);
    }
}

package com.lulabs.consolu.term;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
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
 * Lu Labs (Consolu): the session chips row under the app bar (mock 03): pill per session (status dot + label), the
 * active one raised, and a round "+" at the end. Tap = select, long-press = host menu (rename / duplicate / close),
 * "+" = new session.
 */
public final class TermSessionTabs extends HorizontalScrollView {

    public enum Status { CONNECTING, LIVE, DISCONNECTED, ENDED }

    public interface Listener {
        void onTabSelected(String id);

        void onTabLongPress(String id, View anchor);

        void onAddTab(View anchor);
    }

    public static final class Tab {
        public final String id;
        public final String label;
        public final Status status;
        public final boolean active;
        /** Unseen output / bell in a background tab. */
        public final boolean attention;

        public Tab(String id, String label, Status status, boolean active, boolean attention) {
            this.id = id;
            this.label = label == null ? "" : label;
            this.status = status;
            this.active = active;
            this.attention = attention;
        }
    }

    private TermTheme mTheme;
    private Listener mListener;
    private final LinearLayout mRow;
    private List<Tab> mTabs = new ArrayList<>();
    private final Typeface mLabelFace = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL);

    public TermSessionTabs(Context c, TermTheme theme) {
        super(c);
        mTheme = theme;
        setHorizontalScrollBarEnabled(false);
        setOverScrollMode(OVER_SCROLL_NEVER);
        setHorizontalFadingEdgeEnabled(true);
        setFadingEdgeLength(TermRes.dpi(c, 16));
        mRow = new LinearLayout(c);
        mRow.setOrientation(LinearLayout.HORIZONTAL);
        mRow.setGravity(Gravity.CENTER_VERTICAL);
        mRow.setPadding(TermRes.dpi(c, 12), 0, TermRes.dpi(c, 12), TermRes.dpi(c, 8));
        addView(mRow, new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));
    }

    public void setListener(Listener l) {
        mListener = l;
    }

    public void setTheme(TermTheme theme) {
        mTheme = theme;
        setTabs(mTabs);
    }

    public void setTabs(List<Tab> tabs) {
        mTabs = new ArrayList<>(tabs);
        mRow.removeAllViews();
        Context c = getContext();
        int gap = TermRes.dpi(c, 8);
        View activeView = null;
        for (int i = 0; i < mTabs.size(); i++) {
            Tab t = mTabs.get(i);
            View v = makeTab(t);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, TermRes.dpi(c, 34));
            if (i > 0) lp.leftMargin = gap;
            mRow.addView(v, lp);
            if (t.active) activeView = v;
        }
        ImageView add = new ImageView(c);
        add.setScaleType(ImageView.ScaleType.CENTER);
        Drawable plus = TermRes.drawable(c, "ic_cl_plus");
        if (plus != null) {
            int s = TermRes.dpi(c, 16);
            plus.setTint(mTheme.chipText);
            add.setImageDrawable(plus);
            add.setMaxWidth(s);
        }
        add.setBackground(pill(false));
        add.setContentDescription(TermRes.string(c, "term_tab_new", "New session"));
        add.setOnClickListener(new OnClickListener() {
            @Override
            public void onClick(View v) {
                if (mListener != null) mListener.onAddTab(v);
            }
        });
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(TermRes.dpi(c, 34), TermRes.dpi(c, 34));
        if (!mTabs.isEmpty()) alp.leftMargin = gap;
        mRow.addView(add, alp);
        if (activeView != null) {
            final View av = activeView;
            post(new Runnable() {
                @Override
                public void run() {
                    int l = av.getLeft() - TermRes.dpi(getContext(), 12), r = av.getRight() + TermRes.dpi(getContext(), 12);
                    if (l < getScrollX()) smoothScrollTo(Math.max(0, l), 0);
                    else if (r > getScrollX() + getWidth()) smoothScrollTo(r - getWidth(), 0);
                }
            });
        }
    }

    private Drawable pill(boolean on) {
        Context c = getContext();
        GradientDrawable g = new GradientDrawable();
        g.setColor(on ? mTheme.chipOn : mTheme.chip);
        g.setCornerRadius(TermRes.dp(c, 17));
        g.setStroke(Math.max(1, TermRes.dpi(c, 1)), on ? mTheme.chipLineOn : mTheme.chipLine);
        return new RippleDrawable(ColorStateList.valueOf(mTheme.ripple), g, null);
    }

    int dotColor(Status s) {
        switch (s) {
            case LIVE:
                return mTheme.ok;
            case CONNECTING:
                return mTheme.accent;
            case DISCONNECTED:
                return mTheme.err;
            default:
                return mTheme.muted;
        }
    }

    private View makeTab(final Tab t) {
        Context c = getContext();
        TextView tv = new TextView(c) {
            private final Paint mDot = new Paint(Paint.ANTI_ALIAS_FLAG);

            @Override
            protected void onDraw(Canvas canvas) {
                super.onDraw(canvas);
                float r = TermRes.dp(getContext(), 3.5f);
                float cx = TermRes.dp(getContext(), 12) + r;
                float cy = getHeight() / 2f;
                mDot.setColor(dotColor(t.status));
                canvas.drawCircle(cx, cy, r, mDot);
                if (t.attention && !t.active) {
                    mDot.setColor(mTheme.accent);
                    canvas.drawCircle(getWidth() - TermRes.dp(getContext(), 8), TermRes.dp(getContext(), 8), TermRes.dp(getContext(), 3), mDot);
                }
            }
        };
        tv.setSingleLine(true);
        tv.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        tv.setMaxWidth(TermRes.dpi(c, 200));
        tv.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, TermRes.cappedSpPx(c, 13.5f, TermTextScale.CHIP_MAX)); // 1.0 term10 (P-1)
        tv.setTypeface(mLabelFace);
        tv.setTextColor(t.active ? mTheme.chipTextOn : mTheme.chipText);
        tv.setGravity(Gravity.CENTER_VERTICAL);
        tv.setIncludeFontPadding(false);
        // 12 dp padding + 7 dp dot + 7 dp gap before the label.
        tv.setPadding(TermRes.dpi(c, 26), 0, TermRes.dpi(c, 12), 0);
        tv.setText(t.label);
        tv.setBackground(pill(t.active));
        tv.setSelected(t.active);
        String status;
        switch (t.status) {
            case LIVE:
                status = TermRes.string(c, "term_status_live", "connected");
                break;
            case CONNECTING:
                status = TermRes.string(c, "term_status_connecting", "connecting");
                break;
            case DISCONNECTED:
                status = TermRes.string(c, "term_status_disconnected", "disconnected");
                break;
            default:
                status = TermRes.string(c, "term_status_ended", "ended");
        }
        tv.setContentDescription(TermRes.a11yJoin(c, t.label, status, t.active ? TermRes.string(c, "term_tab_current", "current") : null)); // 1.0 term10
        tv.setOnClickListener(new OnClickListener() {
            @Override
            public void onClick(View v) {
                if (mListener != null && !t.active) mListener.onTabSelected(t.id);
            }
        });
        tv.setOnLongClickListener(new OnLongClickListener() {
            @Override
            public boolean onLongClick(View v) {
                v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                if (mListener != null) mListener.onTabLongPress(t.id, v);
                return true;
            }
        });
        return tv;
    }
}

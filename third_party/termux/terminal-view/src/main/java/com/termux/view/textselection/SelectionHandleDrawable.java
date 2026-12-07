/*
 * Copyright 2026 Lu Labs. Licensed under the Apache License, Version 2.0 (see third_party/termux/LICENSE).
 * ADDED BY LU LABS (Consolu): draws the text-selection handles in code, replacing Termux's res/drawable handles.
 */
package com.termux.view.textselection;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.drawable.Drawable;

/**
 * Text selection handle drawn in code: a 24dp disc with one square top corner pointing at the selection edge, inside
 * a 48x24dp box (same geometry as the upstream {@code text_select_handle_*_material} vectors, so the hotspots in
 * {@link TextSelectionHandleView} stay valid: left handle hotspot at 3/4 width, right handle at 1/4 width, top edge).
 * Added by Lu Labs (Consolu) to replace the library's drawable resources.
 */
final class SelectionHandleDrawable extends Drawable {

    private final boolean mLeft;
    private final Paint mPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path mPath = new Path();
    private final int mWidth;
    private final int mHeight;

    SelectionHandleDrawable(boolean left, int color, float density) {
        mLeft = left;
        mPaint.setColor(color);
        mPaint.setStyle(Paint.Style.FILL);
        mWidth = Math.round(48 * density);
        mHeight = Math.round(24 * density);
    }

    @Override
    public void draw(Canvas canvas) {
        android.graphics.Rect b = getBounds();
        float w = b.width(), h = b.height();
        float r = Math.min(w / 4f, h / 2f);
        float cx = b.left + w / 2f, cy = b.top + r;
        mPath.reset();
        mPath.addCircle(cx, cy, r, Path.Direction.CW);
        if (mLeft) {
            mPath.addRect(cx, b.top, cx + r, cy, Path.Direction.CW);
        } else {
            mPath.addRect(cx - r, b.top, cx, cy, Path.Direction.CW);
        }
        canvas.drawPath(mPath, mPaint);
    }

    @Override
    public int getIntrinsicWidth() {
        return mWidth;
    }

    @Override
    public int getIntrinsicHeight() {
        return mHeight;
    }

    @Override
    public void setAlpha(int alpha) {
        mPaint.setAlpha(alpha);
        invalidateSelf();
    }

    @Override
    public void setColorFilter(ColorFilter colorFilter) {
        mPaint.setColorFilter(colorFilter);
        invalidateSelf();
    }

    @Override
    @SuppressWarnings("deprecation")
    public int getOpacity() {
        return PixelFormat.TRANSLUCENT;
    }
}

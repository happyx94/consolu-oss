package com.lulabs.consolu.ui.glance

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import com.lulabs.consolu.R
import com.lulabs.consolu.ui.kit.Controls
import com.lulabs.consolu.ui.kit.Fit
import com.lulabs.consolu.ui.kit.FitText
import com.lulabs.consolu.ui.kit.Type
import com.lulabs.consolu.ui.kit.Ui
import com.lulabs.consolu.ui.kit.Ui.MATCH
import com.lulabs.consolu.ui.kit.Ui.WRAP
import com.lulabs.consolu.ui.kit.Ui.dp
import com.lulabs.consolu.ui.kit.Ui.lp
import com.lulabs.consolu.ui.kit.Ui.m

/**
 * Consolu 0.5 lane glance05: a use bar (memory, disks). 8 dp, rounded; track cl_surface2, fill cl_accent_text, warn fill
 * cl_err. Never the only signal: the percentage and (warn) a word sit next to it, and it's hidden from TalkBack (the row
 * reads the numbers). Fill vs track (non-text, WCAG 1.4.11 ≥ 3:1) is listed in the lane file.
 */
class UseBar(ctx: Context) : View(ctx) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val r = RectF()
    var fraction = 0f
        set(v) { field = v.coerceIn(0f, 1f); invalidate() }
    var warn = false
        set(v) { field = v; invalidate() }
    /** No value (W-13): an empty track, never a guessed fill. */
    var known = true
        set(v) { field = v; invalidate() }

    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }

    override fun onMeasure(w: Int, h: Int) {
        setMeasuredDimension(MeasureSpec.getSize(w), dp(context, 8))
    }

    override fun onDraw(c: Canvas) {
        val h = height.toFloat(); val w = width.toFloat(); val rad = h / 2f
        p.color = Ui.color(context, R.color.cl_surface2)
        r.set(0f, 0f, w, h); c.drawRoundRect(r, rad, rad, p)
        if (!known) return
        p.color = Ui.color(context, if (warn) R.color.cl_err else R.color.cl_accent_text)
        r.set(0f, 0f, (w * fraction).coerceAtLeast(if (fraction > 0f) h else 0f), h)
        if (r.right > 0f) c.drawRoundRect(r, rad, rad, p)
    }
}

/** One Glance card: a heading (TalkBack heading) with an optional trailing text, then [body]. */
class GlanceCard(ctx: Context, title: CharSequence) : LinearLayout(ctx) {
    // 1.0 fix41 (dev-emu-vc39b 「Contain|ers」 at 2.0× EN): a fitted heading (ui/kit/Fit.kt) — up to 2 lines breaking only between
    // words, shrinking no further than the phone's own font size; when it can't fit beside the trailing text, [HeadRow] puts the
    // trailing text under it instead.
    val head: FitText = Fit.label(ctx, title, Type.CARD_TITLE, R.color.cl_text, 2).apply { isAccessibilityHeading = true }
    // 1.2.40 C75-B (NEXT_POST A-N2 remainder, ux-vc42: "the trail has no maxLines when stacked (the comment says ≤ 2)"): the
    // trailing text is capped at the 2 lines the head row promises, ending in an ellipsis; TalkBack still reads the full text.
    val trail: TextView = Ui.text(ctx, null, Type.Style(13f, 600), R.color.cl_muted).apply { maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END }
    val body: LinearLayout = Ui.vbox(ctx)

    /** 1.0 fix41: heading + trailing text side by side when the heading fits whole, else stacked (trailing text below). */
    private inner class HeadRow(c: Context) : LinearLayout(c) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val side = trail.visibility == GONE || MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED || run {
                val unspec = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
                trail.measure(unspec, unspec)
                val gap = dp(context, 8)
                head.fitsWithin(MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight - trail.measuredWidth - gap)
            }
            val o = if (side) HORIZONTAL else VERTICAL
            if (orientation != o) {
                orientation = o
                (head.layoutParams as LayoutParams).apply { width = if (side) 0 else MATCH; weight = if (side) 1f else 0f }
                (trail.layoutParams as LayoutParams).apply { leftMargin = if (side) dp(context, 8) else 0; topMargin = if (side) 0 else dp(context, 2) }
            }
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        }
    }

    init {
        orientation = VERTICAL
        background = Ui.round(ctx, Ui.color(ctx, R.color.cl_surface), Ui.R_CARD, Ui.color(ctx, R.color.cl_line))
        clipToOutline = true
        val top = HeadRow(ctx)
        top.addView(head, lp(0, WRAP, 1f))
        top.addView(trail, lp(WRAP, WRAP).m(ctx, 8, 0, 0, 0))
        Ui.pad(top, 16, 14, 16, 6)
        addView(top, lp(MATCH, WRAP))
        Ui.pad(body, 0, 0, 0, 8)
        addView(body, lp(MATCH, WRAP))
    }

    fun setTrail(s: CharSequence?, colorId: Int = R.color.cl_muted) {
        trail.text = s; trail.visibility = if (s.isNullOrEmpty()) GONE else VISIBLE
        trail.setTextColor(Ui.color(context, colorId))
    }

    /** A plain line in the card (state text, empty text, an error). */
    fun note(s: CharSequence, colorId: Int = R.color.cl_muted, dot: Controls.Dot? = null): View {
        val row = Ui.hbox(context)
        Ui.pad(row, 16, 6, 16, 8)
        if (dot != null) {
            row.addView(Controls.StatusDot(context).apply { set(dot); importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO },
                lp(WRAP, WRAP).m(context, 0, 0, 10, 0))
        }
        row.addView(Ui.text(context, s, Type.BODY_SM, colorId), lp(0, WRAP, 1f))
        body.addView(row, lp(MATCH, WRAP))
        return row
    }
}

/** Two-up value tile inside the Health card: label (caption), value (mono 20 sp), optional sub (caption). */
class ValueTile(ctx: Context, label: CharSequence) : LinearLayout(ctx) {
    val value: TextView = Ui.monoText(ctx, null, 20f, R.color.cl_text)
    val sub: TextView = Ui.text(ctx, null, Type.CAPTION, R.color.cl_muted)

    init {
        orientation = VERTICAL
        Ui.pad(this, 16, 4, 12, 8)
        addView(Ui.text(ctx, label, Type.CAPTION, R.color.cl_muted), lp(MATCH, WRAP))
        // 1.0 fix41 (NIT-16: the Load tile's 3rd value ellipsized at 2.0×): 2 lines at Text size ≥ 1.5×
        addView(Ui.oneLine(value).apply { if (Ui.hugeText(ctx)) maxLines = 2 }, lp(MATCH, WRAP).m(ctx, 0, 4, 0, 0))
        addView(sub, lp(MATCH, WRAP).m(ctx, 0, 2, 0, 0))
        sub.visibility = GONE
        isFocusable = true // one TalkBack stop per tile (its contentDescription is set by the screen)
        for (i in 0 until childCount) getChildAt(i).importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun set(v: CharSequence, s: CharSequence?, a11y: CharSequence) {
        value.text = v
        sub.text = s; sub.visibility = if (s.isNullOrEmpty()) GONE else VISIBLE
        contentDescription = a11y
    }
}

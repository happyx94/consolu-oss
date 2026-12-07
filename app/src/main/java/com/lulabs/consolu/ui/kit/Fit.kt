package com.lulabs.consolu.ui.kit

import android.content.Context
import android.content.res.Resources
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Lu Labs (Consolu 1.0, lane fix41; rules in [FitRules]): a label that never breaks inside a word and is never cut at a large
 * text size. In onMeasure it takes the largest size, from its style size down to the floor ([FitRules.floor]: never below the
 * phone's own font size, never below 60 % of the style size), at which the text fits its width in [fitLines] lines breaking only
 * between words. If even the floor doesn't fit, it shows one line at the floor with an end ellipsis ([fitted] = false); the
 * full text stays the node text for TalkBack, and callers keep a tooltip where they had one.
 *
 * [measureFace]: the typeface to measure with (a tab's or segment's SELECTED weight), so the size doesn't jump when the
 * selection moves. [group]: labels of one bar share the smallest fitted size (see [FitGroup]).
 * Line breaking is greedy with hyphenation off, the same as the check, so what's measured is what's drawn.
 */
class FitText(ctx: Context) : TextView(ctx) {
    /** Lines at most (named so it can't clash with TextView.setLines). */
    var fitLines = 1
        set(v) { field = maxOf(1, v); key = null; requestLayout() }
    var oneLineRatio = FitRules.ONE_LINE_RATIO
    var minRatio = FitRules.MIN_RATIO
        set(v) { field = v; floorPx = FitRules.floor(basePx, systemPx, v); key = null; requestLayout() }
    var measureFace: Typeface? = null
        set(v) { field = v; key = null; requestLayout() }
    var group: FitGroup? = null
        set(v) { field?.remove(this); field = v; v?.add(this); key = null }
    /** false = nothing fit at the floor: one line + end ellipsis (last resort). */
    var fitted = true; private set

    private var basePx = 0f
    private var systemPx = 0f
    private var floorPx = 0f
    private var applying = false
    private var key: String? = null
    internal var own = 0f; private set
    private var ownLines = 1

    init {
        breakStrategy = Layout.BREAK_STRATEGY_SIMPLE
        hyphenationFrequency = Layout.HYPHENATION_FREQUENCY_NONE
        ellipsize = TextUtils.TruncateAt.END
        includeFontPadding = false
    }

    override fun setTextSize(unit: Int, size: Float) {
        super.setTextSize(unit, size)
        if (applying) return
        basePx = textSize
        // The size this label would have at the phone's own font scale (Resources.getSystem() = the system configuration,
        // including Android 14's non-linear font scaling): the floor never goes under it.
        systemPx = if (unit == TypedValue.COMPLEX_UNIT_SP) TypedValue.applyDimension(unit, size, Resources.getSystem().displayMetrics) else basePx
        floorPx = FitRules.floor(basePx, systemPx, minRatio)
        key = null
    }

    /** Pure query (no state change): would the text fit [availPx] at or above the floor? Used by rows that decide to stack. */
    fun fitsWithin(availPx: Int): Boolean {
        val t = shown() ?: return true
        if (availPx <= 0) return false
        ensureBase()
        return FitRules.pick(basePx, floorPx, step(), fitLines, oneLineRatio) { s, n -> fits(t, availPx, s, n) }.ok
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val mode = MeasureSpec.getMode(widthMeasureSpec)
        val avail = MeasureSpec.getSize(widthMeasureSpec) - compoundPaddingLeft - compoundPaddingRight
        val t = shown()
        if (mode != MeasureSpec.UNSPECIFIED && avail > 0 && t != null) {
            ensureBase()
            val k = "$avail|${t.length}|${t.hashCode()}|$basePx|$floorPx|${(measureFace ?: typeface)?.hashCode()}|$fitLines|$oneLineRatio"
            if (k != key) {
                key = k
                val p = FitRules.pick(basePx, floorPx, step(), fitLines, oneLineRatio) { s, n -> fits(t, avail, s, n) }
                own = p.sizePx; ownLines = if (p.ok) p.lines else 1; fitted = p.ok
            }
            val size = group?.sizeFor(this) ?: own
            apply(size, ownLines)
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    private fun ensureBase() {
        if (basePx <= 0f) { basePx = textSize; systemPx = basePx; floorPx = FitRules.floor(basePx, systemPx, minRatio) }
    }

    private fun step(): Float = maxOf(1f, basePx * 0.025f)

    private fun shown(): CharSequence? {
        val t = text
        if (t.isNullOrEmpty()) return null
        return transformationMethod?.getTransformation(t, this) ?: t
    }

    private fun apply(sizePx: Float, n: Int) {
        applying = true
        if (Math.abs(textSize - sizePx) > 0.25f) super.setTextSize(TypedValue.COMPLEX_UNIT_PX, sizePx)
        if (maxLines != n) maxLines = n
        applying = false
    }

    private fun fits(t: CharSequence, avail: Int, sizePx: Float, n: Int): Boolean {
        val p = TextPaint(paint)
        p.textSize = sizePx
        measureFace?.let { p.typeface = it }
        val sl = StaticLayout.Builder.obtain(t, 0, t.length, p, avail)
            .setIncludePad(includeFontPadding)
            .setLineSpacing(lineSpacingExtra, lineSpacingMultiplier)
            .setBreakStrategy(Layout.BREAK_STRATEGY_SIMPLE)
            .setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE)
            .build()
        val count = sl.lineCount
        if (count > n) return false
        // getLineMax: the line's extent WITHOUT its trailing space (StaticLayout lets a line's end space hang past the width)
        for (i in 0 until count) if (sl.getLineMax(i) > avail + 0.5f) return false
        return FitRules.wordBreaksOnly(t, IntArray(count) { sl.getLineEnd(it) })
    }
}

/**
 * Labels of one bar (bottom tabs, the Files selection bar, a segmented control) share the smallest size any of them needs,
 * so a bar never mixes sizes. The bar measures twice when a later label needed less than an earlier one ([settle]).
 */
class FitGroup {
    private val members = ArrayList<FitText>()

    internal fun add(t: FitText) { if (!members.contains(t)) members.add(t) }
    internal fun remove(t: FitText) { members.remove(t) }
    fun clear() { members.clear() }

    /** The size [t] shows: the smallest fitted size among the members measured so far. */
    internal fun sizeFor(t: FitText): Float {
        var m = t.own
        for (o in members) if (o.visibility != View.GONE && o.own > 0f && o.own < m) m = o.own
        return m
    }

    /**
     * After the bar's first measure pass: true (and every stale member + its parents up to [bar] marked for re-measure) when a
     * member shows a larger size than the group's minimum — the bar then measures once more.
     */
    fun settle(bar: View): Boolean {
        var min = Float.MAX_VALUE
        for (o in members) if (o.visibility != View.GONE && o.own > 0f && o.own < min) min = o.own
        if (min == Float.MAX_VALUE) return false
        var again = false
        for (o in members) {
            if (o.visibility == View.GONE || Math.abs(o.textSize - min) <= 0.25f) continue
            again = true
            var v: View? = o
            while (v != null && v !== bar) { v.forceLayout(); v = v.parent as? View }
        }
        return again
    }
}

/** A horizontal bar whose [FitText] labels share one size ([FitGroup]); drops members when its children go. */
open class FitRow(ctx: Context) : LinearLayout(ctx) {
    val fitGroup = FitGroup()

    // 1.1 fix47 (fix43 REQUEST R3): baseline alignment off kit-wide (fix44 did Segmented only) — a bar's cells are centred
    // boxes, and baseline alignment measured each cell an extra time and could shift a 2-line label's cell down.
    init { orientation = HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL; isBaselineAligned = false }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        if (fitGroup.settle(this)) super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    override fun onViewRemoved(child: View?) {
        super.onViewRemoved(child)
        if (child != null) forget(child)
    }

    private fun forget(v: View) {
        if (v is FitText) fitGroup.remove(v)
        if (v is ViewGroup) for (i in 0 until v.childCount) forget(v.getChildAt(i))
    }
}

object Fit {
    /** A fitted label in a kit style ([Type.Style]) and colour, [lines] lines at most (wrapping between words only). */
    fun label(ctx: Context, s: CharSequence?, style: Type.Style, colorId: Int = com.lulabs.consolu.R.color.cl_text, lines: Int = 1,
              group: FitGroup? = null): FitText = FitText(ctx).apply {
        text = s
        Type.apply(this, style)
        setTextColor(Ui.color(ctx, colorId))
        fitLines = lines
        maxLines = lines
        this.group = group
    }
}

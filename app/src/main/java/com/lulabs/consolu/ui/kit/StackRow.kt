package com.lulabs.consolu.ui.kit

import android.content.Context
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import com.lulabs.consolu.ui.kit.Ui.WRAP
import com.lulabs.consolu.ui.kit.Ui.lp
import com.lulabs.consolu.ui.kit.Ui.m

/**
 * Lu Labs (Consolu 1.0, lane fix46 — review-ux-vc43 UX43-1, UX43-3): a row (optional lead, a text column, ONE trailing
 * action) whose action moves onto its own line under the text when, beside it, a word of the text wouldn't fit the column
 * whole ([HeaderRules.stackWords]): the Transfers sheet's 「Trans / fers」 next to 「Clear finished」 and the quick-connect
 * row's 「Conne…」 / 「con / nect」 next to 「Save as host」 at Text size Largest.
 *
 * - The same view moves (label, colour, ≥ 48 dp target, click, TalkBack label kept). Stacked, its start padding is 0 so the
 *   label lines up with the text above (restored side by side).
 * - Decided from measured widths once per (width, texts, action shown) and re-parented ONLY when the decision flips
 *   ([HeaderRules.sideRoom], UX43-6): a re-parented view loses keyboard / TalkBack focus.
 * - Until [stackable] is called it is a plain horizontal, vertically centred LinearLayout (as Ui.hbox): Sheet.header
 *   returns one for every sheet, and the ~40 headers without an action measure exactly as before.
 */
class StackRow(ctx: Context) : LinearLayout(ctx) {
    private var col: LinearLayout? = null
    /** Wrapping texts: each of their words must fit whole beside the action. */
    private val wrapTexts = ArrayList<TextView>()
    /** One-line texts: only their fixed part (e.g. 「Connect to」 of 「Connect to %s」) must show whole. */
    private var wholeParts: List<Pair<TextView, CharSequence>> = emptyList()
    private var action: View? = null
    private var actionAt = 0
    private var rowLp: ViewGroup.LayoutParams? = null
    private var padStart = 0
    private var below: LinearLayout? = null
    /** True while the action sits on its own line under the text. */
    var stacked = false
        private set
    private var key: String? = null
    /**
     * 1.1 fix47 (review-ux-vc44 UX44-2): the owner's choice to stack at Text size ≥ 1.5× even when every word fits beside
     * the action ([StackRules]) — the Files root banner, whose 3-line warning beside 「Leave root」 became a 5–7-line sliver.
     */
    var stackAtHuge = false
        set(v) { field = v; key = null; requestLayout() }

    init { orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }

    /** The text column [c] (the action goes under it) and its wrapping texts [ts]. */
    fun texts(c: LinearLayout, vararg ts: TextView): StackRow {
        col = c; wrapTexts.clear(); wrapTexts.addAll(ts); if (action != null) ensureBelow(); key = null; requestLayout(); return this
    }

    /** One-line texts whose fixed part must show whole beside the action. */
    fun whole(vararg parts: Pair<TextView, CharSequence>): StackRow { wholeParts = parts.toList(); key = null; requestLayout(); return this }

    /** Adds [v] as the row's trailing action (or takes it if already a child); it stacks under the text when needed. */
    fun stackable(v: View): StackRow {
        if (v.parent == null) addView(v, lp(WRAP, WRAP))
        action = v
        actionAt = indexOfChild(v).coerceAtLeast(0)
        rowLp = v.layoutParams
        padStart = v.paddingStart
        ensureBelow()
        key = null; requestLayout()
        return this
    }

    /** The line under the text column's texts that the action moves to (made once, GONE until used). */
    private fun ensureBelow() {
        val c = col ?: return
        if (below != null) return
        below = Ui.hbox(context).also { b ->
            b.visibility = View.GONE
            c.addView(b, lp(WRAP, WRAP).m(context, 0, 2, 0, 0))
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val a = action; val c = col
        if (a != null && c != null && below != null && MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.UNSPECIFIED) {
            val on = a.visibility != View.GONE
            val k = buildString {
                append(MeasureSpec.getSize(widthMeasureSpec)).append('|').append(on)
                for (t in wrapTexts) append('|').append(if (t.visibility == View.GONE) "" else t.text).append('@').append(t.textSize)
                for ((t, s) in wholeParts) append('|').append(s).append('@').append(t.textSize)
            }
            if (k != key) {
                key = k
                super.onMeasure(widthMeasureSpec, heightMeasureSpec)
                val inner = (c.measuredWidth - c.paddingLeft - c.paddingRight).toFloat()
                val room = HeaderRules.sideRoom(inner, stacked, if (stacked && on) sideWidth(a).toFloat() else 0f)
                val px = ArrayList<Float>()
                for (t in wrapTexts) {
                    if (t.visibility == View.GONE) continue
                    val extra = edges(t)
                    for (w in HeaderRules.words(t.text ?: "")) px.add(t.paint.measureText(w) + extra)
                }
                for ((t, s) in wholeParts) if (t.visibility != View.GONE) px.add(t.paint.measureText(s, 0, s.length) + edges(t))
                val want = StackRules.stack(HeaderRules.stackWords(on, room, px), on, stackAtHuge, Ui.hugeText(context))
                if (want != stacked) arrange(want)
            }
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    /** A text's own horizontal padding + margins inside the column. */
    private fun edges(t: TextView): Float {
        val m = t.layoutParams as? MarginLayoutParams
        return (t.compoundPaddingLeft + t.compoundPaddingRight + (m?.leftMargin ?: 0) + (m?.rightMargin ?: 0)).toFloat()
    }

    /** The action's width side by side (its own start padding back), measured without its parent's limit. */
    private fun sideWidth(v: View): Int {
        val u = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        v.measure(u, u)
        val m = rowLp as? MarginLayoutParams
        return maxOf(v.minimumWidth, v.measuredWidth + padStart - v.paddingStart) + (m?.marginStart ?: 0) + (m?.marginEnd ?: 0)
    }

    private fun arrange(stack: Boolean) {
        val a = action ?: return
        val b = below ?: return
        if (stack == stacked) return
        stacked = stack
        (a.parent as? ViewGroup)?.removeView(a)
        if (stack) {
            a.setPaddingRelative(0, a.paddingTop, a.paddingEnd, a.paddingBottom)
            b.addView(a, lp(WRAP, WRAP))
        } else {
            a.setPaddingRelative(padStart, a.paddingTop, a.paddingEnd, a.paddingBottom)
            addView(a, minOf(actionAt, childCount), rowLp ?: lp(WRAP, WRAP))
        }
        b.visibility = if (stack) View.VISIBLE else View.GONE
    }
}

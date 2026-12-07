package com.lulabs.consolu.ui.kit

import android.content.Context
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Lu Labs (Consolu 1.0, lane fix46b — item 10 tile / button audit): a row of pills side by side (their own weights and
 * margins, as added) that stack — each the full row, in the same order, the primary last in thumb reach as the host
 * editor's BarRow (fix43) — when, side by side, a label would break inside a word or be cut: [FitRules.wordBreaksOnly] on
 * the measured layout (a CJK run counts as one word, as in BarRow / HeaderRules) and no ellipsis. At Text size Largest the
 * Snippet output footer (「Copy out|put」), the self-test footer (「Copy re|port」), the Files pick bar (「Can|cel」) and the
 * import paste footer (「clip|board」) broke words. Default text: side by side as before.
 * 1.1 fix47 (N44-1): a pill that needs more than one line side by side stacks the row too ([PairRules]). At Default size this
 * newly stacks (the QA captures line counts): Snippet output EN 360 (「Copy / output」), Self-test EN 360 conservative
 * metrics (「Copy / report」) and Import paste EN 360 + 393 (「Paste from / clipboard」) — each pill then one line, full width.
 *
 * Decided once per (width, labels, text sizes, visibility); the children are never re-parented (only orientation and their
 * layout params change, restored exactly when side by side again), so focus and TalkBack order stay.
 */
class PairRow(ctx: Context) : LinearLayout(ctx) {
    private var key: String? = null
    /** True while the pills are stacked. */
    var stacked = false
        private set
    /** Each child's side-by-side layout params (width, weight, margins), recorded the first time it is stacked. */
    private val side = HashMap<android.view.View, IntArray>()
    private val sideWeight = HashMap<android.view.View, Float>()

    init { orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        if (childCount > 1 && MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.UNSPECIFIED) {
            val k = buildString {
                append(MeasureSpec.getSize(widthMeasureSpec))
                for (i in 0 until childCount) {
                    val c = getChildAt(i)
                    append('|').append(c.visibility)
                    if (c is TextView) append(':').append(c.text).append('@').append(c.textSize)
                }
            }
            if (k != key) {
                key = k
                arrange(false)
                super.onMeasure(widthMeasureSpec, heightMeasureSpec)
                // 1.1 fix47 (N44-1): also stack when a pill needs > 1 line side by side (PairRules) — 「Test / again」 +
                // 「Copy / report」 at EN Largest 360 broke only at the space, so the word rule kept them side by side.
                val shown = (0 until childCount).map { getChildAt(it) }.filter { it.visibility != GONE }
                if (PairRules.stack(shown.map { whole(it) }, shown.map { lines(it) })) arrange(true)
            }
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    /** A child's label, as measured side by side, breaks only between words and isn't cut (non-text / GONE children pass). */
    private fun whole(v: android.view.View): Boolean {
        if (v.visibility == GONE || v !is TextView) return true
        val l = v.layout ?: return true
        val t: CharSequence = v.text ?: ""
        val n = l.lineCount
        if (n == 0) return true
        return l.getEllipsisCount(n - 1) == 0 && FitRules.wordBreaksOnly(t, IntArray(n) { l.getLineEnd(it) })
    }

    /** 1.1 fix47 (N44-1): a text child's side-by-side line count (non-text children: 1). */
    private fun lines(v: android.view.View): Int = (v as? TextView)?.layout?.lineCount ?: 1

    private fun arrange(stack: Boolean) {
        if (stack == stacked) return
        stacked = stack
        val gap = Ui.dp(context, 8)
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            val lp = c.layoutParams as? LayoutParams ?: continue
            if (stack) {
                side[c] = intArrayOf(lp.width, lp.leftMargin, lp.topMargin, lp.rightMargin, lp.bottomMargin)
                sideWeight[c] = lp.weight
                lp.width = LayoutParams.MATCH_PARENT; lp.weight = 0f
                lp.setMargins(0, 0, 0, if (i < childCount - 1) gap else 0)
            } else {
                val s = side[c] ?: continue
                lp.width = s[0]; lp.weight = sideWeight[c] ?: lp.weight
                lp.setMargins(s[1], s[2], s[3], s[4])
            }
        }
        orientation = if (stack) VERTICAL else HORIZONTAL
    }
}

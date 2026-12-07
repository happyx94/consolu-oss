package com.lulabs.consolu.ui.kit

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.Space
import android.widget.TextView

/**
 * Lu Labs (Consolu 1.0, lane fix46b — dev-emu N43-1): a grid of icon tiles with labels under them (the Files file sheet's
 * Edit · View · Terminal here · Download). All tiles share one row while every label fits whole; otherwise half per row,
 * then one per row ([TileRules.pick] / [TileRules.whole] on [TextLines.ends] at the cell's label width), so a label never
 * breaks inside a word or loses its last word (「Term|inal」, 「Downl|oad」 at Text size Largest). Tiles in a row are equally
 * tall: each is MATCH_PARENT high in a WRAP row (LinearLayout's uniform-height pass), a short last row is padded with
 * equally wide empty cells (MATCH_PARENT too, or the uniform pass would collapse the row).
 *
 * Decided once per (width, labels, text sizes); the tiles are re-parented only when the column count changes (the same
 * views move: click, state, TalkBack label kept; the order stays reading order).
 */
class TileGrid(ctx: Context) : LinearLayout(ctx) {
    private val cells = ArrayList<Pair<View, TextView>>()
    /** Columns in use (0 until the first tile). */
    var cols = 0
        private set
    private var key: String? = null

    init { orientation = VERTICAL }

    /** Adds a tile and its label (a descendant of the tile). */
    fun add(cell: Pair<View, TextView>): TileGrid {
        cells.add(cell); key = null
        arrange(cells.size)
        return this
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        if (cells.isNotEmpty() && MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.UNSPECIFIED) {
            val inner = MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight
            val k = buildString {
                append(inner)
                for ((_, l) in cells) append('|').append(l.text).append('@').append(l.textSize)
            }
            if (inner > 0 && k != key) {
                key = k
                val n = TileRules.pick(cells.size) { c -> cells.all { (t, l) -> fits(t, l, inner / c) } }
                if (n != cols) arrange(n)
            }
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    /** The label laid out at a [cellPx]-wide cell (the tile's own padding and the label's margins / padding off) is whole. */
    private fun fits(tile: View, label: TextView, cellPx: Int): Boolean {
        val m = label.layoutParams as? MarginLayoutParams
        val w = cellPx - tile.paddingLeft - tile.paddingRight - (m?.leftMargin ?: 0) - (m?.rightMargin ?: 0) -
            label.compoundPaddingLeft - label.compoundPaddingRight
        if (w <= 0) return false
        val t: CharSequence = label.text ?: ""
        return TileRules.whole(t, TextLines.ends(label, t, w))
    }

    private fun arrange(n: Int) {
        cols = n
        for ((t, _) in cells) (t.parent as? ViewGroup)?.removeView(t)
        removeAllViews()
        for (r in TileRules.rows(cells.size, n)) {
            val row = LinearLayout(context).apply { orientation = HORIZONTAL }
            for (i in r) row.addView(cells[i].first, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
            repeat(n - (r.last - r.first + 1)) { row.addView(Space(context), LayoutParams(0, LayoutParams.MATCH_PARENT, 1f)) }
            addView(row, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }
    }
}

package com.lulabs.consolu.ui.kit

import android.text.StaticLayout
import android.widget.TextView

/**
 * Lu Labs (Consolu 1.0, lane fix46b — N43-1, F43b-1): how a TextView WOULD break a text at a given width, without laying
 * the view out: the exclusive end offset of each line, from a StaticLayout built with the view's own paint, break strategy,
 * hyphenation and line spacing (no line limit). The pure rules ([TileRules.whole], [NameLine.ok], [FitRules.wordBreaksOnly])
 * judge the result. Same build as GlanceActivity.lineEnds (fix46, UX43-8).
 */
object TextLines {
    fun ends(tv: TextView, t: CharSequence, w: Int): IntArray {
        if (t.isEmpty() || w <= 0) return IntArray(0)
        val sl = StaticLayout.Builder.obtain(t, 0, t.length, tv.paint, w).setIncludePad(tv.includeFontPadding)
            .setBreakStrategy(tv.breakStrategy).setHyphenationFrequency(tv.hyphenationFrequency)
            .setLineSpacing(tv.lineSpacingExtra, tv.lineSpacingMultiplier).build()
        return IntArray(sl.lineCount) { sl.getLineEnd(it) }
    }
}

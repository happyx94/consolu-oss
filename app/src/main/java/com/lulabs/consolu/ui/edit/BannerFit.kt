package com.lulabs.consolu.ui.edit

/**
 * 1.2.18 C52-B: where the editor banner's buttons go so none clips or squeezes the text into broken words — 360 dp
 * phones at the Largest text size (2.0×), English and 繁體中文. Pure JVM (no android.*); EditorActivity.showBanner
 * measures with the TextViews' own paints and calls [place]; Fix80Test `fit` pins the rule with the widths
 * tools/fix80_bannerfit.py measured from font metrics.
 *
 * Layout (EditorActivity, unchanged in 1.2.18 except the moves below): row 1 = [icon 18 dp + 10 dp][text, weight 1]
 * [one button, wrap]; row 2 (end-aligned) = [alt][primary]. On vc64 a wide row-1 button (Terminal here, Keep mine,
 * Reconnect at 2.0×) left the text ~70–130 dp, so words broke mid-word; three buttons never shared a row.
 *  - The row-1 button stays only while the text keeps at least max(its widest word, [MIN_TEXT_SHARE] of the row);
 *    otherwise it moves down to row 2, first (before alt / primary).
 *  - Row 2 stacks its buttons vertically (each end-aligned) when they don't fit side by side.
 * At the default text size every banner keeps the vc64 layout (fix80_bannerfit.py: least spare 17.6 dp, Terminal here, EN,
 * 360 dp). At 2.0× on 360 dp, vc64 broke words in 4 of 176 measured rows (no-sudo EN); 1.2.18: 0.
 */
object BannerFit {
    /** The text keeps at least half the row beside a row-1 button (or its widest word, if wider). */
    const val MIN_TEXT_SHARE = 0.5f

    class Place(val topOnRow1: Boolean, val row2Stacked: Boolean) {
        override fun toString() = "Place(topOnRow1=$topOnRow1, row2Stacked=$row2Stacked)"
    }

    private fun cjk(c: Char): Boolean = c in '\u2E80'..'\u9FFF' || c in '\u3000'..'\u303F' || c in '\uFF00'..'\uFFEF' || c in '\uF900'..'\uFAFF'

    /** The pieces a line may break between: words at whitespace; each CJK character (and CJK punctuation) on its own. */
    fun pieces(text: String): List<String> {
        val out = ArrayList<String>()
        for (w in text.split(Regex("\\s+"))) {
            if (w.isEmpty()) continue
            val sb = StringBuilder()
            for (ch in w) {
                if (cjk(ch)) { if (sb.isNotEmpty()) { out += sb.toString(); sb.setLength(0) }; out += ch.toString() } else sb.append(ch)
            }
            if (sb.isNotEmpty()) out += sb.toString()
        }
        return out
    }

    /**
     * [avail] = the banner's content width; [lead] = icon/spinner + its gap (0 = none); [widest] = the widest piece of
     * the text; [top] = the row-1 button's width (0 = no row-1 button); [row2] = the row-2 buttons' widths (alt, primary).
     * All in px.
     */
    fun place(avail: Float, lead: Float, widest: Float, top: Float, row2: List<Float>): Place {
        val textMin = maxOf(widest, avail * MIN_TEXT_SHARE)
        val topOnRow1 = top <= 0f || lead + textMin + top <= avail
        val row = if (topOnRow1) row2 else listOf(top) + row2
        return Place(topOnRow1, row.size > 1 && row.sum() > avail)
    }
}

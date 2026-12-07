package com.lulabs.consolu.ui.kit

/**
 * Lu Labs (Consolu 1.0, lane fix41): the pure rules behind the kit's fitted labels ([FitText], ui/kit/Fit.kt) and the Sheet's
 * keep-the-focused-row-whole scroll, kept free of android.* so test/jvm/fix41 (tools/fix41_test.sh) runs them on any JVM.
 *
 * The problem they fix (dev-phone-vc39b FAIL-1..3, dev-emu-vc39b R5): at Text size Largest (2.0×) labels broke INSIDE a word
 * (「Cloudflar / e」, 「跟隨系 / 統」, 「Modifie|d」, 「Contain|ers」), were cut (「Sessio…」, 「Dele…」) or touched their neighbour. The rule:
 * a label wraps only between words and is never cut; when it can't fit at its own size it shrinks — never below the size the
 * phone's own font setting gives (the app's Text size promise: 「不會小於手機本身的字型大小」) and never below [MIN_RATIO] of its
 * style size. Ellipsis stays the last resort when even that floor doesn't fit (TalkBack and the tooltip keep the full text).
 */
object FitRules {
    /** A fitted label never shrinks below this share of its style size (on top of the system-size floor). */
    const val MIN_RATIO = 0.6f

    /** With more than one line allowed, a single line is preferred while the size stays at or above this share. */
    const val ONE_LINE_RATIO = 0.85f

    /**
     * The smallest size a fitted label may take: max([systemPx] = the style size at the phone's own font scale,
     * [minRatio] × [basePx]), never above [basePx] (a label is never enlarged).
     */
    fun floor(basePx: Float, systemPx: Float, minRatio: Float = MIN_RATIO): Float {
        if (!(basePx > 0f)) return 0f
        val sys = if (systemPx.isFinite() && systemPx > 0f) systemPx else 0f
        return minOf(basePx, maxOf(sys, basePx * minRatio.coerceIn(0f, 1f)))
    }

    /** Candidate sizes from [basePx] down to [floorPx] in [stepPx] steps; [floorPx] is always the last one. */
    fun steps(basePx: Float, floorPx: Float, stepPx: Float): List<Float> {
        if (!(basePx > 0f)) return emptyList()
        val f = floorPx.coerceIn(0f, basePx)
        val step = if (stepPx > 0f) stepPx else 1f
        val out = ArrayList<Float>()
        var s = basePx
        while (s > f + 0.01f && out.size < 200) { out.add(s); s -= step }
        out.add(f)
        return out
    }

    /** The chosen size, line limit, and whether it really fits ([ok] = false: the floor didn't fit either → one line + ellipsis). */
    data class Pick(val sizePx: Float, val lines: Int, val ok: Boolean)

    /**
     * The largest size that fits. [fits] (size, lines) = the text, laid out at that size in the label's width, takes at most
     * `lines` lines, breaks only between words ([wordBreaksOnly]) and no line is wider than the label. With [maxLines] > 1 a
     * single line is tried first while the size stays ≥ [oneLineRatio] × base; then the largest size that fits in [maxLines].
     */
    fun pick(basePx: Float, floorPx: Float, stepPx: Float, maxLines: Int, oneLineRatio: Float = ONE_LINE_RATIO,
             fits: (Float, Int) -> Boolean): Pick {
        val sizes = steps(basePx, floorPx, stepPx)
        if (sizes.isEmpty()) return Pick(basePx, 1, true)
        val n = maxOf(1, maxLines)
        if (n > 1) for (s in sizes) {
            if (s < basePx * oneLineRatio - 0.01f) break
            if (fits(s, 1)) return Pick(s, 1, true)
        }
        for (s in sizes) if (fits(s, n)) return Pick(s, n, true)
        return Pick(sizes.last(), 1, false)
    }

    /** A line may end after one of these (or before a space): whitespace, slashes, hyphens/dashes, CJK commas and middle dots. */
    fun breakAfter(c: Char): Boolean = c.isWhitespace() || c in BREAK_AFTER

    private const val BREAK_AFTER = "/-\u2010\u2013\u2014\u3001\uFF0C\u30FB\u00B7|\uFF5C"

    /**
     * True when the line ends [ends] (exclusive end offsets of each laid-out line of [text], in order) fall only between words
     * and the last line ends at the end of the text (nothing dropped). A run of CJK characters counts as ONE word — 「跟隨系統」
     * never splits into 「跟隨系 / 統」.
     */
    fun wordBreaksOnly(text: CharSequence, ends: IntArray): Boolean {
        if (ends.isEmpty()) return text.isEmpty()
        if (ends.last() != text.length) return false
        for (i in 0 until ends.size - 1) {
            val e = ends[i]
            if (e <= 0 || e >= text.length) return false
            if (!breakAfter(text[e - 1]) && !text[e].isWhitespace()) return false
        }
        return true
    }

    /**
     * Sheet (item 10 + P1-7): the scroll [dy] that brings a focused row [rowTop, rowBottom) fully into the visible part
     * [visTop, visBottom) of a scroll view (all in content px). 0 when it's already whole, or when the row is taller than the
     * visible part (then the scroll view's own "keep the field visible" choice stands).
     */
    fun keepWholeDy(rowTop: Int, rowBottom: Int, visTop: Int, visBottom: Int): Int {
        if (rowBottom - rowTop > visBottom - visTop) return 0
        return when {
            rowBottom > visBottom -> rowBottom - visBottom
            rowTop < visTop -> rowTop - visTop
            else -> 0
        }
    }

    /**
     * Fact label column (PropsSheet, P1-7): wide enough for the longest WORD of any label plus [gapPx], at least [minPx],
     * at most [maxPx]. null = the longest word doesn't fit even at [maxPx] → the label goes above its value.
     */
    fun labelColumn(longestWordPx: Int, gapPx: Int, minPx: Int, maxPx: Int): Int? {
        val want = maxOf(minPx, longestWordPx + gapPx)
        return if (want > maxPx) null else want
    }

    /** The words of a label (split at whitespace), for [labelColumn]. */
    fun words(s: CharSequence): List<String> = s.toString().split(Regex("\\s+")).filter { it.isNotEmpty() }

    /**
     * fix42b (A-M1, dev-emu-vc40 row 7 side finding, shots 40-a120-e1-postbk / 40-a120-ii2t1-pre): a dialog's buttons sit
     * side by side only while every label is WHOLE there — one line, not ellipsized, not squeezed under the button's minimum
     * width. At Text size Largest (2.0×) EN, 360 dp, 「Keep editing」 took most of the row and the destructive 「Discard」 got
     * what was left: it wrapped INSIDE the word (「Disc / ard」, 2 lines, no ellipsis, above its 64 dp minimum), so the old
     * "cut = ellipsized or under the minimum" test kept the row side by side. Any wrap side by side now counts as cut and the
     * row stacks ([com.lulabs.consolu.ui.kit.ActionRow], every CDialog), where each label gets the full row width. [lines] =
     * the label's laid-out line count at the width the side-by-side pass gave it; [ellipsized] = its last line was cut.
     */
    fun actionWholeSideBySide(lines: Int, ellipsized: Boolean, widthPx: Int, minWidthPx: Int): Boolean =
        lines <= 1 && !ellipsized && widthPx >= minWidthPx
}

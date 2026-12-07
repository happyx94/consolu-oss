package com.lulabs.consolu.ui.kit

/**
 * Lu Labs (Consolu 1.0, lane fix46b — dev-emu N43-1): how many columns a row of icon tiles with labels under them gets
 * (the Files file sheet's Edit · View · Terminal here · Download). Pure (no android.*), JVM-tested in test/jvm/fix46.
 *
 * At Text size Largest (EN, 360 and 393 dp) four tiles leave ≈ 80–88 dp per label and 「Terminal」 / 「Download」 are
 * ≈ 100–125 dp wide at 2.0×: they broke inside the word (「Term|inal」, 「Downl|oad」) and the 2-line cap dropped 「here」.
 * The rule:
 * - a label is [whole] when its layout has at most [MAX_LINES] lines, ends at the end of the text, and every line ends
 *   between words: after whitespace or a kit break character ([FitRules.breakAfter]), or next to a CJK character —
 *   in Chinese a line may break between any two characters (「在此開 / 終端機」 is normal);
 * - the tiles take the FIRST column count of [choices] (all in one row → half → one per row) at which every label is
 *   whole; 1 when none is;
 * - tiles in a row are as tall as the tallest (TileGrid: MATCH_PARENT height in a WRAP row), so a 2-line label doesn't
 *   make its tile taller than its neighbours.
 */
object TileRules {
    /** A tile label may use up to this many lines. */
    const val MAX_LINES = 3

    /** CJK ideographs, kana, CJK punctuation and full-width forms: a line may break before or after one. */
    fun cjk(c: Char): Boolean {
        val o = c.code
        return o in 0x2E80..0x9FFF || o in 0xF900..0xFAFF || o in 0xFF00..0xFFEF || o in 0x3000..0x303F
    }

    /** A line ending at [end] (exclusive) of [text] ends between words. */
    fun breakOk(text: CharSequence, end: Int): Boolean {
        if (end <= 0 || end >= text.length) return false
        val before = text[end - 1]; val after = text[end]
        return FitRules.breakAfter(before) || after.isWhitespace() || cjk(before) || cjk(after)
    }

    /** True when the label laid out as [ends] (exclusive line ends, in order) is whole: ≤ [maxLines], nothing dropped, word breaks only. */
    fun whole(text: CharSequence, ends: IntArray, maxLines: Int = MAX_LINES): Boolean {
        if (ends.isEmpty()) return text.isEmpty()
        if (ends.size > maxLines || ends.last() != text.length) return false
        for (i in 0 until ends.size - 1) if (!breakOk(text, ends[i])) return false
        return true
    }

    /** The column counts tried, widest first: all tiles in one row, then half (rounded up), then one per row. */
    fun choices(count: Int): List<Int> = if (count <= 1) listOf(1) else listOf(count, (count + 1) / 2, 1).distinct()

    /** The first of [choices] at which [fits] says every label is whole; 1 when none is. */
    fun pick(count: Int, fits: (Int) -> Boolean): Int = choices(count).firstOrNull(fits) ?: 1

    /** The tile index range of each row for [count] tiles in [cols] columns (the last row may be short). */
    fun rows(count: Int, cols: Int): List<IntRange> {
        val c = cols.coerceAtLeast(1)
        return (0 until count step c).map { it until minOf(count, it + c) }
    }
}

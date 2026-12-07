package com.lulabs.consolu.ui.glance

/**
 * Lu Labs (Consolu 1.0, lane fix46 — review-ux-vc43 UX43-8, = dev-emu-vc42b N-b2): how a Glance service / container / image
 * name is shown at Text size ≥ 1.5×. Pure (no android.*), JVM-tested in test/jvm/fix46.
 *
 * At Largest the names wrapped inside a token (「demo-api.ser|vice」, 「nginx:1.30-a|lpine」, 「worker_queue.|1」). The rule:
 * two lines only when the two-line layout breaks right after an identifier separator (`. - _ : @ / \`) or at whitespace
 * and nothing is left over; otherwise ONE line with a middle ellipsis (「demo-ap…service」 keeps both ends). The full name stays
 * in the row's TalkBack label. No zero-width spaces are inserted to make break points: SEC41-3's Names.visible turns hidden
 * characters into U+FFFD on purpose, and a copied name would carry them.
 */
object GlanceCaption {
    /** A Glance name may wrap after one of these. */
    const val SEPARATORS = ".-_:@/\\"

    /** A line ending at [end] (exclusive) of [text] is between tokens: after a separator, or at whitespace. */
    fun breakOk(text: CharSequence, end: Int): Boolean {
        if (end <= 0 || end >= text.length) return false
        val before = text[end - 1]
        return before in SEPARATORS || before.isWhitespace() || text[end].isWhitespace()
    }

    /**
     * True when [text] laid out in the row's width ([ends] = exclusive end offset of each line, in order) may show on two
     * lines: at most 2 lines, the last ends at the end of the text, and every other line ends between tokens ([breakOk]).
     * False → one line, middle-ellipsized.
     */
    fun twoLines(text: CharSequence, ends: IntArray): Boolean {
        if (ends.isEmpty() || ends.size > 2) return false
        if (ends.last() != text.length) return false
        for (i in 0 until ends.size - 1) if (!breakOk(text, ends[i])) return false
        return true
    }
}

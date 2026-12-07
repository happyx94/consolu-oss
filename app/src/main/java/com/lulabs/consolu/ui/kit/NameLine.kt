package com.lulabs.consolu.ui.kit

/**
 * Lu Labs (Consolu 1.0, lane fix46b — F43b-1): where a line may break inside a FILE / HOST NAME that sits in running text
 * (the editor's Backups sheet sub-line 「consolu-very-long-config-name-sample.cnf · newest first」). Pure (no android.*),
 * JVM-tested in test/jvm/fix46. The same rule as GlanceCaption (fix46, UX43-8) for a name inside a longer text:
 *
 * - inside the name a line may end only right after an identifier separator `. - _ : @ / \` or at whitespace
 *   (「consolu-very-long- / config-name…」 ok, 「consolu-very-long-confi / g-name…」 not);
 * - outside the name the text breaks as it normally does (between words; between CJK characters);
 * - when the full text can't break that way, the NAME is middle-ellipsized (「consolu-very-l…sample.cnf」, both ends kept)
 *   to the first of [BUDGETS] × the line width at which the layout passes ([NameFit]); the full text stays in the view's
 *   TalkBack label. No zero-width spaces are inserted (SEC41-3: Names.visible turns hidden characters into U+FFFD).
 */
object NameLine {
    /** A name may wrap after one of these. */
    const val SEPARATORS = ".-_:@/\\"

    /** Fractions of the line width tried, in order, for the middle-ellipsized name. */
    val BUDGETS = floatArrayOf(1f, 0.8f, 0.6f, 0.45f)

    /** A line ending at [end] (exclusive) of [text] is between name tokens: after a separator, or at whitespace. */
    fun breakOk(text: CharSequence, end: Int): Boolean {
        if (end <= 0 || end >= text.length) return false
        val before = text[end - 1]
        return before in SEPARATORS || before.isWhitespace() || text[end].isWhitespace()
    }

    /**
     * True when [text] laid out as [ends] (exclusive line ends, in order) shows the name at [[start], [end]) properly: the
     * last line ends at the end of the text (nothing dropped), and every line end strictly inside the name is a [breakOk].
     */
    fun ok(text: CharSequence, start: Int, end: Int, ends: IntArray): Boolean {
        if (ends.isEmpty() || ends.last() != text.length) return false
        for (i in 0 until ends.size - 1) {
            val e = ends[i]
            if (e > start && e < end && !breakOk(text, e)) return false
        }
        return true
    }

    /** [full] with the name at [start] (length [nameLen]) replaced by [shown]. */
    fun replaceName(full: String, start: Int, nameLen: Int, shown: String): String =
        full.substring(0, start) + shown + full.substring(start + nameLen)
}

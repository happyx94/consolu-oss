package com.lulabs.consolu.ui.hosts

/**
 * 1.2 host12 (rev-vc46b SHOULD-1): display-only line-break opportunities for hostname-style labels.
 *
 * A token named after a bare hostname (`db01.prod.example.com`) has no break opportunity for Android's line breaker
 * (Minikin, UAX#14: `.` before a letter doesn't allow a break; its URL rules only fire on `://` and `@`), so at Text size
 * Largest on 360 dp a wrapping chip / row title had to break inside a word ("db01.prod.examp|le.com").
 *
 * Choice: U+200B ZERO WIDTH SPACE after `.` `-` `_` `/` `@` `:` — UAX#14 class ZW, an explicit break opportunity that is
 * never drawn and has no width, so a line that fits looks exactly as before. Not U+00AD (soft hyphen: draws a "-" that looks
 * like part of a hostname), not U+2060 (word joiner: forbids breaks, the opposite), not hyphenation (dictionary words only).
 *
 * Rules:
 *  - [shown] only touches whitespace-free runs of at least [MIN_RUN] chars (a short run fits on a line anyway, and a
 *    sentence-like label such as "Token v1.2" keeps its usual breaks); never after the run's last char; one break after a
 *    group of separators ("a--b" → "a--\u200Bb"); idempotent (an existing ZWSP isn't doubled).
 *  - 1.2.8 fix61 (DC-17): no mark inside an IDNA A-label ("xn--fsqu00a"): the punycode form breaks only after its dots
 *    (vc53 at Largest 360 broke after "xn--", splitting the first label across lines).
 *  - Display text ONLY. Stored values, contentDescription / announcements, menus, snacks and anything copied use the
 *    clean text ([clean] strips the marks again where a view's text is read back).
 * Pure Kotlin (no android.*): test/jvm/host12.
 */
object BreakText {
    const val ZWSP = '\u200B'
    const val SEPARATORS = ".-_/@:"
    const val MIN_RUN = 12

    fun shown(s: CharSequence?): String {
        if (s.isNullOrEmpty()) return s?.toString() ?: ""
        val src = s.toString()
        val out = StringBuilder(src.length + 8)
        var i = 0
        while (i < src.length) {
            if (src[i].isWhitespace()) { out.append(src[i]); i++; continue }
            var j = i
            while (j < src.length && !src[j].isWhitespace()) j++
            appendRun(src, i, j, out)
            i = j
        }
        return out.toString()
    }

    private fun appendRun(src: String, from: Int, to: Int, out: StringBuilder) {
        val visible = (from until to).count { src[it] != ZWSP }
        if (visible < MIN_RUN) { out.append(src, from, to); return }
        var labelStart = from
        for (k in from until to) {
            val c = src[k]
            out.append(c)
            if (c !in SEPARATORS) continue
            val inAce = isAceLabel(src, labelStart, to)
            if (c == '.' || c == '/' || c == '@' || c == ':') labelStart = k + 1
            // 1.2.8 fix61 (DC-17): never inside a punycode label ("xn--fsqu00a"): only after the dot that ends it
            if (inAce && c != '.' && c != '/' && c != '@' && c != ':') continue
            val next = k + 1
            if (next >= to) continue                      // never after the run's last char
            val n = src[next]
            if (n in SEPARATORS || n == ZWSP) continue    // break after the whole separator group; no doubled mark
            out.append(ZWSP)
        }
    }

    /** 1.2.8 fix61 (DC-17): the label starting at [at] is an IDNA A-label ("xn--…", any case). */
    private fun isAceLabel(src: String, at: Int, to: Int): Boolean {
        var a = at
        while (a < to && src[a] == ZWSP) a++ // already-marked text (idempotence): the mark after the dot isn't the label
        return a + 4 <= to && src.regionMatches(a, "xn--", 0, 4, ignoreCase = true)
    }

    /** The text without the display-only marks (for TalkBack, copies, comparisons). */
    fun clean(s: CharSequence?): String = s?.toString()?.replace(ZWSP.toString(), "") ?: ""
}

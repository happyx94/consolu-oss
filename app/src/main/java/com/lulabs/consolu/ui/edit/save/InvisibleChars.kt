package com.lulabs.consolu.ui.edit.save

/**
 * Consolu 0.3 "Edit" (lane bidi03, sec-0.3 SHOULD-3 "Trojan Source"): characters in a diff row that are invisible,
 * zero-width or change the visual order are replaced by visible `⟨U+202B⟩` tokens before the row is drawn, so a line
 * like `allow 10.0.0.0/8; #<RLE> deny all <PDF>` can't pass for a harmless comment edit in Review. Replacing them
 * (rather than wrapping the row in an isolate) also neutralises explicit embeddings, overrides and isolates: they no
 * longer exist in the drawn text, so nothing reorders.
 *
 * Pure Kotlin, no android.* (JVM-tested by test/jvm/bidi03 via tools/bidi03_test.sh). The same set as the editor's
 * placeholders (editor-src/src/invisible.js = CodeMirror's default special chars + INVISIBLE), minus the space-like
 * characters (NBSP, U+2000–200A, U+202F, U+205F, U+3000: they draw as a space, so they don't hide or reorder) and
 * U+FFFC (draws a box). tools/editor_test.py (section "invis") parses [RANGES] below and compares it with the bundle.
 * Variation selectors (U+FE00–FE0F, U+E0100–E01EF) are left alone: VS16 follows most emoji and can't reorder text.
 * ZWJ is tokenised even inside emoji sequences (👨⟨U+200D⟩👩): for config files, safety beats looks.
 */
internal object InvisibleChars {
    /** Inclusive [first, last] code-point pairs. TAB (U+0009) is not here: rows draw it at tab stops. */
    private val RANGES = intArrayOf( // RANGES-BEGIN
        0x0000, 0x0008,   // C0 controls before TAB
        0x000A, 0x001F,   // C0 controls after TAB (LF/CR never reach a row; VT, FF, ESC … do)
        0x007F, 0x009F,   // DEL + C1 controls (NEL U+0085 is a line break for some renderers)
        0x00AD, 0x00AD,   // SHY soft hyphen
        0x034F, 0x034F,   // CGJ combining grapheme joiner
        0x061C, 0x061C,   // ALM Arabic letter mark
        0x115F, 0x1160,   // Hangul choseong / jungseong fillers
        0x17B4, 0x17B5,   // Khmer inherent vowels (invisible)
        0x180B, 0x180F,   // Mongolian free variation selectors + vowel separator
        0x200B, 0x200F,   // ZWSP, ZWNJ, ZWJ, LRM, RLM
        0x2028, 0x2029,   // LS, PS
        0x202A, 0x202E,   // LRE, RLE, PDF, LRO, RLO
        0x2060, 0x206F,   // WJ, invisible operators, LRI, RLI, FSI, PDI, deprecated format chars
        0x3164, 0x3164,   // HANGUL FILLER
        0xFEFF, 0xFEFF,   // BOM / ZWNBSP mid-text
        0xFFA0, 0xFFA0,   // halfwidth Hangul filler
        0xFFF0, 0xFFFB,   // unassigned specials + interlinear annotation controls
        0x1BCA0, 0x1BCA3, // shorthand format controls
        0x1D173, 0x1D17A, // musical symbol format controls
        0xE0000, 0xE00FF, // TAG block (ASCII smuggling) + unassigned default-ignorables
        0xE01F0, 0xE0FFF, // unassigned default-ignorables after the variation selectors supplement
    ) // RANGES-END

    /** True for a code point drawn as a token. Unpaired surrogates (a cut row) count too: they'd draw as tofu. */
    fun isInvisible(cp: Int): Boolean {
        if (cp in 0xD800..0xDFFF) return true
        var i = 0
        while (i < RANGES.size) {
            if (cp < RANGES[i]) return false // sorted: no later range can hold it
            if (cp <= RANGES[i + 1]) return true
            i += 2
        }
        return false
    }

    /** "U+202B" (4–6 upper-case hex digits). */
    fun codeLabel(cp: Int): String = "U+" + Integer.toHexString(cp).uppercase().padStart(4, '0')

    /** The visible token for one character: ⟨U+202B⟩ (JetBrains Mono has U+27E8/27E9, so it stays on the grid). */
    fun token(cp: Int): String = "⟨" + codeLabel(cp) + "⟩"

    /** Cut point for a row shown up to [max] UTF-16 units: never between the halves of a surrogate pair. */
    fun cutIndex(s: CharSequence, max: Int): Int = when {
        s.length <= max -> s.length
        max > 0 && Character.isHighSurrogate(s[max - 1]) && Character.isLowSurrogate(s[max]) -> max - 1
        else -> max
    }

    /** The first invisible code point in [s], or -1. */
    fun firstIn(s: CharSequence): Int {
        var i = 0
        while (i < s.length) {
            val cp = Character.codePointAt(s, i)
            if (isInvisible(cp)) return cp
            i += Character.charCount(cp)
        }
        return -1
    }

    fun contains(s: CharSequence): Boolean = firstIn(s) >= 0

    /**
     * [raw] with every invisible character replaced by `tokenOf(cp)`.
     * - [text]: the drawn string.
     * - [tokens]: start/end pairs (end exclusive) of each token in [text], in order.
     * - [count]: tokens made; [first]: the first token's code point, or -1.
     * - [at]: raw UTF-16 index → index in [text] (size raw.length + 1). A unit inside a replaced surrogate pair maps to
     *   its token's END, so a range [s, e) maps to [at(s), at(e)) and covers whole tokens.
     */
    class Mapped(val text: String, val tokens: IntArray, val count: Int, val first: Int, private val index: IntArray?) {
        fun at(rawIndex: Int): Int = if (index == null) rawIndex.coerceIn(0, text.length) else index[rawIndex.coerceIn(0, index.size - 1)]
    }

    fun map(raw: String, tokenOf: (Int) -> String = ::token): Mapped {
        if (!contains(raw)) return Mapped(raw, IntArray(0), 0, -1, null) // the usual row: no copy, identity index
        val sb = StringBuilder(raw.length + 16)
        val index = IntArray(raw.length + 1)
        var toks = IntArray(8)
        var n = 0
        var first = -1
        var i = 0
        while (i < raw.length) {
            val cp = Character.codePointAt(raw, i)
            val units = Character.charCount(cp)
            index[i] = sb.length
            if (isInvisible(cp)) {
                val start = sb.length
                sb.append(tokenOf(cp))
                if (2 * n + 2 > toks.size) toks = toks.copyOf(toks.size * 2)
                toks[2 * n] = start; toks[2 * n + 1] = sb.length
                n++
                if (first < 0) first = cp
                for (k in 1 until units) index[i + k] = sb.length
            } else {
                sb.appendCodePoint(cp)
                for (k in 1 until units) index[i + k] = sb.length - units + k
            }
            i += units
        }
        index[raw.length] = sb.length
        return Mapped(sb.toString(), toks.copyOf(2 * n), n, first, index)
    }
}

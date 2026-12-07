package com.lulabs.consolu.core.edit

/**
 * Consolu 1.2.17 fix79 (C50-B; NEXT_POST / SHIP_REPORT_1.2.16 "YAML tab-indent warning"): YAML indents with spaces only,
 * and a tab pasted from another editor is the most common reason a compose / CI file fails Review's YAML check. The
 * page's parser (js-yaml) already blocks such a save, but its reason is English parser text ("tab characters must not
 * be used in indentation"). When the check failed ON a line whose indentation holds a tab, Review says so plainly in
 * the app's language instead. Pure Kotlin; never changes the text, never blocks or unblocks a save by itself.
 */
object YamlTabs {
    /** Line [line] (1-based) of [text]: does the whitespace before its first other character hold a tab? */
    fun tabIndented(text: String, line: Int): Boolean {
        if (line < 1) return false
        var start = 0
        for (i in 1 until line) {
            val nl = text.indexOf('\n', start)
            if (nl < 0) return false
            start = nl + 1
        }
        var i = start
        while (i < text.length) {
            when (text[i]) {
                '\t' -> return true
                ' ' -> i++
                else -> return false
            }
        }
        return false
    }

    /**
     * The plain message applies: a failed YAML check (not JSON / TOML) at a known line that is tab-indented. Anything else
     * keeps the parser's own text.
     */
    fun explains(format: LocalFormat?, ok: Boolean, line: Int, text: String): Boolean =
        format == LocalFormat.YAML && !ok && tabIndented(text, line)
}

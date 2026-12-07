package com.lulabs.consolu.ui.edit

/**
 * 1.2.18 C52-B (config editing on a phone): a failed JSON / YAML / TOML parse points at a line — take the user there.
 * Used by the editor's new "Check syntax" (menu; the bundle's own parser on the text as it is now, nothing saved or sent)
 * and by Review & save's failed local check ("Go to line N" on the review page and on the blocked result). Pure JVM,
 * pinned by Fix80Test `jump`.
 */
object ErrorJump {
    class At(val line: Int, val col: Int) {
        override fun equals(other: Any?) = other is At && other.line == line && other.col == col
        override fun hashCode() = line * 31 + col
        override fun toString() = "At($line:$col)"
    }

    /**
     * The place of a failed check, or null (it passed, it didn't run, or the parser gave no line). [line] / [col] are the
     * parser's 1-based numbers (col ≤ 0 = unknown → 1). [max] = the highest line Go to line may ask for
     * (EditorBack.gotoMax; ≤ 0 = unknown: the page clamps): a line past it goes to the last line.
     */
    fun at(ok: Boolean?, line: Int, col: Int, max: Int): At? {
        if (ok != false || line <= 0) return null
        val l = if (max > 0) minOf(line, max) else line
        return At(l, if (col > 0 && l == line) col else 1)
    }

    /** "Check syntax" outcome → which message the snack shows. */
    enum class Outcome { NOT_RUN, OK, FAILED_AT, FAILED }

    fun outcome(ok: Boolean?, line: Int): Outcome = when {
        ok == null -> Outcome.NOT_RUN
        ok -> Outcome.OK
        line > 0 -> Outcome.FAILED_AT
        else -> Outcome.FAILED
    }
}

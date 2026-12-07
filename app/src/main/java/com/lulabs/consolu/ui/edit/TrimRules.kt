package com.lulabs.consolu.ui.edit

/**
 * 1.2.22 C56-B (scope f): Trim trailing spaces — the native side's rules (pure, JVM-tested by tools/fix85_test.sh). The
 * page does the edit (editor-src/src/trim.js: spaces / tabs at line ends, the lines the selection touches or the whole
 * file, ONE undo step) and answers `trimmed{lines, cont, scope}`; this decides when the ⋮ item shows and what the snackbar
 * says. Markdown is left out: two trailing spaces are a Markdown line break there, not noise.
 */
object TrimRules {
    /** = EditLang.MARKDOWN.id (kept literal so this file compiles alone in the JVM test; fix85 pins the two equal). */
    const val MARKDOWN_ID = "markdown"

    /** The ⋮ item: an opened, editable TEXT file in edit mode, not Markdown. */
    fun offer(opened: Boolean, editable: Boolean, editing: Boolean, isText: Boolean, langId: String?): Boolean =
        opened && editable && editing && isText && langId != MARKDOWN_ID

    /**
     * 1.2.23 C57-B (fix86, rev-vc69 NIT-3): diffs and patches are left out too — a context line of a unified diff is
     * " " + the line, so a blank context line is a single space, and trailing spaces in +/- lines are part of what the
     * patch changes (trimming them breaks `git apply` / `patch`). EditLang has no diff language (they read Plain text),
     * so this goes by the file name.
     */
    val DIFF_EXT = setOf("diff", "patch", "rej", "debdiff")

    fun isDiff(path: String?): Boolean {
        val name = path?.substringAfterLast('/')?.lowercase() ?: return false
        return name.substringAfterLast('.', "") in DIFF_EXT && name.contains('.')
    }

    /** [offer] + not a diff / patch file ([path] = the file's real path). */
    fun offer(opened: Boolean, editable: Boolean, editing: Boolean, isText: Boolean, langId: String?, path: String?): Boolean =
        offer(opened, editable, editing, isText, langId) && !isDiff(path)

    /**
     * 1.2.23 C57-B (fix86, rev-vc69 NIT-3): the languages where a line-end `\` continues the line, so the page counts
     * "now ends in \" only there (= editor-src/src/trim.js CONT_LANGS; fix86 pins the two equal). YAML, JSON, nginx,
     * Caddyfile, TOML, XML, JS, Markdown and .env files don't continue lines that way.
     */
    val CONT_LANGS = listOf("shell", "dockerfile", "ini", "python", "plain")

    enum class Say { NONE_FILE, NONE_SEL, TRIMMED, NONE_HELD }

    /** What the snackbar says for the page's answer ([scope] "sel" = only the selected lines were looked at). */
    fun say(lines: Int, scope: String?): Say = say(lines, scope, 0)

    /**
     * 1.2.34 C69-F (rev-vc81 SHOULD-2): [held] = lines (in scope) that end in blanks but were kept as content — a heredoc
     * body, a string, the command around a bad `$((`. Nothing trimmed but some held is never "No trailing spaces".
     */
    fun say(lines: Int, scope: String?, held: Int): Say = when {
        lines > 0 -> Say.TRIMMED
        held > 0 -> Say.NONE_HELD
        scope == "sel" -> Say.NONE_SEL
        else -> Say.NONE_FILE
    }

    /** 1.2.34 C69-F: the held lines mentioned after the trimmed counts only when there are some (a bad page value = 0). */
    fun heldShown(lines: Int, held: Int): Int = if (lines <= 0 || held <= 0) 0 else held

    /** Undo on the snackbar only when something changed (the page made no transaction for 0). */
    fun offerUndo(lines: Int): Boolean = lines > 0

    /** The `\` continuations mentioned only when there are some, and never more than the trimmed lines (a bad page value). */
    fun contShown(lines: Int, cont: Int): Int = if (lines <= 0 || cont <= 0) 0 else minOf(cont, lines)

    /**
     * 1.2.24 C59-B (fix87, rev-vc70 NIT-2 i): shell lines trimmed down to a kept `\␠` (an escaped space is part of the
     * word, so it stays) — mentioned only when there are some, capped at the trimmed lines like [contShown].
     */
    fun escShown(lines: Int, esc: Int): Int = if (lines <= 0 || esc <= 0) 0 else minOf(esc, lines)
}

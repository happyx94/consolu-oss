package com.lulabs.consolu.ui.snippets

import com.lulabs.consolu.core.edit.Validators
import com.lulabs.consolu.core.model.Snippet
import com.lulabs.consolu.core.power.SnippetTemplate

/**
 * Lane ui04-power (0.4): pure helpers for the Snippets UI (no android.*, JVM-tested in test/jvm/p4p). The template
 * grammar is data04's [SnippetTemplate]; this file only decides lists, previews, what Insert / Run type, and the exec
 * output cap.
 */
object SnippetText {
    /** POWER_CONTRACT §3 / lane task: one-off exec output kept + shown at most (stdout + stderr together). */
    const val OUTPUT_CAP = 256 * 1024
    const val EXEC_TIMEOUT_MS = 30_000L

    enum class Scope { ALL, HOST, GLOBAL }

    /** \r\n and lone \r → \n. */
    fun normalize(s: String): String = s.replace("\r\n", "\n").replace('\r', '\n')

    fun stripTrailingNewlines(s: String): String = normalize(s).trimEnd('\n')

    /**
     * sec-0.4 SN-1 (C08 RC21 fix; review 16:46): what any send path types — line ends normalised, controls dropped, THEN
     * trailing newlines stripped. The old order (strip, then sanitize) let `cmd\n` + BEL / ESC / DEL / U+0085 end as
     * `cmd\n`, so Insert pressed Enter.
     */
    fun clean(s: String): String = stripTrailingNewlines(sanitize(normalize(s)))

    /** Lines the text would type (trailing newlines don't count); "" → 0. */
    fun lineCount(text: String): Int = SnippetTemplate.lineCount(stripTrailingNewlines(text))

    /** The first non-blank line (tabs shown as one space), for a one-line row preview. */
    fun firstLine(body: String): String {
        for (l in normalize(body).split('\n')) {
            val t = l.trimEnd()
            if (t.isNotBlank()) return t.replace('\t', ' ')
        }
        return ""
    }

    /** The Snippets tab list: [scope] (HOST = snippets made for [hostId]), then [query] in name or body; by name. */
    fun filter(list: List<Snippet>, query: String, scope: Scope, hostId: String?): List<Snippet> {
        val q = query.trim()
        return list.filter { s ->
            when (scope) {
                Scope.ALL -> true
                Scope.HOST -> hostId != null && hostId in s.hostIds
                Scope.GLOBAL -> s.isGlobal
            } && matches(s, q)
        }.sortedWith(compareBy<Snippet> { it.name.lowercase() }.thenBy { it.id })
    }

    fun matches(s: Snippet, q: String): Boolean =
        q.isEmpty() || s.name.contains(q, ignoreCase = true) || s.body.contains(q, ignoreCase = true)

    /**
     * The workspace picker for [hostId]: this host's own snippets, then the global ones, each most recently used first
     * (never used last, then by name) — the order of SnippetStore.forHost — filtered by [query].
     */
    fun forPicker(ordered: List<Snippet>, hostId: String?, query: String): Pair<List<Snippet>, List<Snippet>> {
        val q = query.trim()
        val shown = ordered.filter { it.appliesTo(hostId) && matches(it, q) }
        return shown.filter { !it.isGlobal } to shown.filter { it.isGlobal }
    }

    /** Whether a picker tap can type [s] at once: no variables to ask for (builtins are filled in). */
    fun needsSheet(s: Snippet, bracketedPaste: Boolean): Boolean =
        SnippetTemplate.variables(s.body).isNotEmpty() || (lineCount(s.body) > 1 && !bracketedPaste)

    /**
     * A snippet the suggestion row can carry as a chip: one line, no `{{…}}` token at all, no escape. sec-0.4 SN-1: the
     * chip types [chipText], never the raw body, and nothing with a `\r` / `\n` left after the trailing newlines are cut
     * (a chip only types, P-6) can be a chip.
     */
    fun chipable(s: Snippet): Boolean {
        val t = clean(s.body)
        return t.isNotEmpty() && t.indexOf('\n') < 0 && t.indexOf('\r') < 0 && SnippetTemplate.lineCount(t) == 1 &&
            SnippetTemplate.spans(s.body).isEmpty() && !s.body.contains("\\{{")
    }

    /** sec-0.4 SN-1 / SN-4: what a chip tap types — the body without trailing newlines (\r\n, \r, \n) and controls. */
    fun chipText(body: String): String = clean(body)

    /** sec-0.4 SN-1: the body the editor saves — line ends as \n and no trailing newline (pressing Enter at the end of the
     *  multi-line field is natural; it must never become a hidden Enter). */
    fun bodyForSave(body: String): String = stripTrailingNewlines(body)

    /**
     * sec-0.4 SN-4: drop C0 controls except tab (and \n, the line break the paste path turns into \r), DEL, and C1 —
     * ESC included, so a body or value can't smuggle an escape sequence (e.g. `ESC[201~`, end of bracketed paste) or a
     * Ctrl key (^C, ^D, a bare \r) to the remote. Same set as the paste path removes, plus C0/DEL.
     */
    fun sanitize(s: String): String {
        var clean = true
        for (ch in s) if (isDropped(ch)) { clean = false; break }
        if (clean) return s
        val sb = StringBuilder(s.length)
        for (ch in s) if (!isDropped(ch)) sb.append(ch)
        return sb.toString()
    }

    private fun isDropped(ch: Char): Boolean =
        (ch < ' ' && ch != '\t' && ch != '\n') || ch == '\u007F' || (ch in '\u0080'..'\u009F')

    /** sec-0.4 SN-2: a builtin value that is typed as it is (no quoting needed in POSIX sh / fish / csh). */
    private val SAFE_BUILTIN = Regex("[A-Za-z0-9._@:/+-]+")

    /**
     * sec-0.4 SN-2 (C08 decision): builtins (host.name / host.address / host.user / host.port) come from host settings or
     * an imported config, not from the user at the prompt, so each goes in as ONE shell word: as it is when it fully matches
     * `[A-Za-z0-9._@:/+-]+`, else POSIX-single-quoted with [Validators.quote] (`Home's NAS` → `'Home'\''s NAS'`,
     * `nas;reboot` → `'nas;reboot'`, "" → `''`). User-typed variable values stay exactly as typed (P-6).
     */
    fun shellBuiltin(value: String): String = if (SAFE_BUILTIN.matches(value)) value else Validators.quote(value)

    fun quoteBuiltins(builtins: Map<String, String>): Map<String, String> =
        builtins.mapValuesTo(LinkedHashMap<String, String>()) { e -> shellBuiltin(e.value) }

    /** How Insert / Run types [rendered]: the text without trailing newlines, its line count, and how it goes in. */
    class Plan(val text: String, val lines: Int, val paste: Boolean, val runsEachLine: Boolean)

    /**
     * P-6: Insert never presses Enter (trailing newlines are dropped); Run adds one Enter after. More than one line is
     * pasted (bracketed when the terminal has it on); without bracketed paste each line runs as it is typed.
     * sec-0.4 SN-4: the text is [sanitize]d, so the one-line send path is as clean as the paste path.
     */
    fun plan(rendered: String, bracketedPaste: Boolean): Plan {
        val t = clean(rendered)
        val n = SnippetTemplate.lineCount(t)
        return Plan(t, n, paste = n > 1, runsEachLine = n > 1 && !bracketedPaste)
    }

    /**
     * sec-0.4 SN-3: the user tapped Insert / Run after being told [promisedRunsEachLine] (the sheet's "Runs N lines" note
     * or "pastes as one block"); ask again when the plan made NOW runs each line and they were not told so (the shell
     * turned bracketed paste off while the sheet was open).
     */
    fun needsReask(now: Plan, promisedRunsEachLine: Boolean): Boolean = now.runsEachLine && !promisedRunsEachLine

    /** First [cap] bytes of [b] (never splitting a UTF-8 sequence) + whether anything was cut. */
    fun cap(b: ByteArray, cap: Int): Pair<ByteArray, Boolean> {
        if (b.size <= cap) return b to false
        var end = cap.coerceAtLeast(0)
        // Back off continuation bytes (10xxxxxx) so the cut lands on a character boundary.
        while (end > 0 && (b[end].toInt() and 0xC0) == 0x80) end--
        return b.copyOf(end) to true
    }

    /** stdout + stderr within [total] bytes together (stdout first), and whether anything was cut. */
    fun capBoth(out: ByteArray, err: ByteArray, total: Int = OUTPUT_CAP): Triple<ByteArray, ByteArray, Boolean> {
        val (o, oCut) = cap(out, total)
        val (e, eCut) = cap(err, (total - o.size).coerceAtLeast(0))
        return Triple(o, e, oCut || eCut)
    }

    private val ANSI = Regex("\u001B\\[[0-?]*[ -/]*[@-~]|\u001B\\][^\u0007\u001B]*(\u0007|\u001B\\\\)?|\u001B[@-Z\\\\-_]")

    /** Exec output for a plain text view: ANSI CSI / OSC / 2-byte escapes dropped, \r\n → \n, other C0/C1 controls (but tab) dropped. */
    fun plainOutput(s: String): String {
        val t = ANSI.replace(s, "").replace("\r\n", "\n")
        val sb = StringBuilder(t.length)
        for (ch in t) {
            if (ch == '\n' || ch == '\t' || (ch >= ' ' && ch != '\u007F' && (ch < '\u0080' || ch > '\u009F'))) sb.append(ch)
        }
        return sb.toString()
    }

    /** A rendered command for a snackbar: its first line, at most [max] chars. */
    fun shortCommand(s: String, max: Int = 40): String {
        val l = firstLine(s)
        return if (l.length <= max) l else l.take(max - 1) + "…"
    }

    /** "1.2 KB" style size of [body] in UTF-8 bytes, for the editor's "x of 16 KB" helper (the caller formats). */
    fun bodyBytes(body: String): Int = body.toByteArray(Charsets.UTF_8).size
}

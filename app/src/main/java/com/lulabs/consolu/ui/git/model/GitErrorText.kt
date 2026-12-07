package com.lulabs.consolu.ui.git.model

import com.lulabs.consolu.core.ws.GitOwn
import com.lulabs.consolu.core.ws.GitParser
import com.lulabs.consolu.core.ws.GitProbe

/*
 * Consolu 1.2.42 (vc89) lane C77-B — NEXT_POST "emu39 forced History error not in the N11 title box" (dev-emu-vc39 Row 21
 * NIT): a git failure on the Status / History page showed git's stderr as the centred grey body text of the state card.
 * It now shows the N11 shape the diff page uses: the fixed title 「Git couldn't answer」, then "What git said:" and git's own
 * words in a selectable mono box that scrolls sideways. Pure Kotlin (no android.*): this object only picks the text; the
 * screen cleans it with GitLink.shownMultiline (hidden bidi / control characters → U+FFFD) and draws it.
 *
 * 1.2.43 (vc90) lane C78-B: this is now the ONLY place git's message is cut for display (GitParser keeps ≤ 8 KB as a memory
 * bound only, so the 16-line / 1,200-char rule and its 「…」 are reached); ANSI CSI sequences (ESC [ … final byte) are
 * dropped before the cut (rev-vc89 NIT-5); Consolu's own fallback words ("No answer from git", …) are recognised by [own]
 * so the screens show them as a localized body, not under "What git said:" (rev-vc89 NIT-2). The diff page's N11 card uses
 * [stateDetail] too.
 *
 * 1.2.44 (vc91) lane C79-B (rev-vc90 NIT-1..NIT-4): the escape strip covers every ECMA-48 CSI (parameter bytes 0x30–0x3F,
 * so colon SGR and `ESC[>4;2m` too), OSC strings (ESC ] … BEL or ESC \) and the C1 CSI U+009B; it runs BEFORE the 8 KB
 * memory cut, so a sequence straddling 8,192 never stays half there; a 1,200-char cut ends at a line break within the last
 * [CUT_BACK] characters when there is one (then "\n…"); [own] reads the parser's typed fallback (GitProbe.Error.own), never
 * the text, so git printing exactly "git failed" is shown as git's words. git's own `?[31m` (git prints ESC as '?') is plain
 * text and stays.
 *
 * 1.2.44 (vc91) lane C79-C (rev-vc91 SHOULD-1): the strip moved to GitParser.stripEscapes and GitParser.errorOf now keeps
 * git's words through GitParser.gitText (strip, then the 8 KB cut), so the Status / History / diff cards get the whole
 * strip too — before, errorOf cut the raw text at 8,192 first and a sequence straddling it left "ESC[31" on the card.
 */
object GitErrorText {
    /** At most this many lines of git's message go into the box (the rest becomes one "…" line). */
    const val MAX_LINES = 16

    /** At most this many characters (UTF-16 units) in the box, "…" included. */
    const val MAX_CHARS = 1200

    /** 1.2.44 C79-B (rev-vc90 NIT-3): a char cut moves back to a line break at most this many characters before it. */
    const val CUT_BACK = 200

    // 1.2.44 C79-C (rev-vc91 SHOULD-1): the escape regex lives in GitParser now (one strip for the parser and the card).

    /**
     * Git's message for the state card's mono box: ANSI escape sequences dropped (GitParser.stripEscapes, then the 8 KB
     * memory bound — the same [GitParser.gitText] errorOf applies, so a card's text is never cut before its strip), CRLF → LF,
     * blank lines at both ends trimmed, the first [MAX_LINES] lines (then a "…" line), at most [MAX_CHARS] characters
     * (cut at a line break within the last [CUT_BACK] characters, then "\n…"; else before a surrogate pair would split,
     * ending in "…"). Null when nothing is left (null / blank input): the card then shows only the title and Try again.
     */
    fun stateDetail(raw: String?): String? {
        if (raw == null) return null
        val t = GitParser.gitText(raw).replace("\r\n", "\n").replace('\r', '\n').trim()
        if (t.isEmpty()) return null
        val lines = t.split('\n')
        var s = if (lines.size > MAX_LINES) lines.subList(0, MAX_LINES).joinToString("\n").trimEnd() + "\n…" else t
        if (s.length > MAX_CHARS) {
            var cut = MAX_CHARS - 1
            if (cut > 0 && Character.isHighSurrogate(s[cut - 1])) cut--
            val nl = s.lastIndexOf('\n', cut - 1)
            s = if (nl > 0 && nl >= cut - CUT_BACK && s.substring(0, nl).isNotBlank()) s.substring(0, nl).trimEnd() + "\n…"
                else s.substring(0, cut).trimEnd() + "…"
        }
        return s
    }

    /** Which of Consolu's own fallback texts a message is (never git's words). */
    enum class Own { NO_ANSWER, FAILED, TIMEOUT }

    /** One of Consolu's own fallbacks, with git's exit code when there is one ("git failed (exit 3)"). */
    data class OwnText(val kind: Own, val exit: Int?)

    /**
     * 1.2.44 C79-B (rev-vc90 NIT-4): [e] is one of GitParser's own fallbacks (its typed [GitProbe.Error.own]) → which one,
     * with the exit code it carries; git's words (own == null), whatever they say, → null. A timeout never has a code.
     */
    fun own(e: GitProbe.Error?): OwnText? {
        val k = e?.own ?: return null
        val kind = when (k) { GitOwn.NO_ANSWER -> Own.NO_ANSWER; GitOwn.FAILED -> Own.FAILED; GitOwn.TIMEOUT -> Own.TIMEOUT }
        return OwnText(kind, if (kind == Own.TIMEOUT) null else e.exit)
    }
}

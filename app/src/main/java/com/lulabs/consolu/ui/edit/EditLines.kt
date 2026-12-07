package com.lulabs.consolu.ui.edit

/**
 * 1.2.23 C57-B (fix86): small pure rules for the editor bar and the ⋮ Delete lines item (JVM-tested by tools/fix86_test.sh).
 */
object EditLines {
    /**
     * Scope c (phone report 1.2.22 finding 3): Review / the bar count separate places changed (`changes`, ed10: one
     * block of touched lines = 1), while Trim's snack counts lines — after trimming lines 2, 3 and 5 the bar said
     * "2 changes · lines 2–5" next to "Trimmed trailing spaces on 3 lines". Now, when the blocks hold more lines than
     * there are blocks, the bar adds the line count: "2 changes (3 lines) · lines 2–5" / 「2 處變更（3 行）· 第 2–5 行」.
     * Returns the line count to show, 0 = none (one line per change, or nothing changed / an older page without it).
     */
    fun linesShown(changes: Int, changedLines: Int): Int = if (changes > 0 && changedLines > changes) changedLines else 0

    /** Scope i: the ⋮ Delete lines item — an opened, editable TEXT file in edit mode (any language). */
    fun deleteOffer(opened: Boolean, editable: Boolean, editing: Boolean, isText: Boolean): Boolean = opened && editable && editing && isText

    /** Scope i: the snack after the page's `deleted{lines}` — Undo only when something went (0 = nothing, no transaction). */
    fun deleteUndo(lines: Int): Boolean = lines > 0

    /**
     * 1.2.23 C57-B2 (rev-vc70 SHOULD-1): the editor's reading of a FilesHub.probeRoot answer, as in Files since 1.2.23.
     * [ok] = the callback's value, [probeNow] = Conn.rootProbe right then (the hub stores only a REAL answer: an exit code).
     * YES = root can write; NO = a real non-zero exit (the passwordless-sudo block); NO_ANSWER = a hang / timeout / signal /
     * failed exec / an answer from an older connection — nothing was stored, so the editor says the server didn't answer
     * and offers Try again instead of claiming "needs passwordless sudo".
     */
    enum class SudoCheck { YES, NO, NO_ANSWER }

    fun sudoCheck(ok: Boolean, probeNow: Boolean?): SudoCheck = when {
        ok -> SudoCheck.YES
        probeNow == false -> SudoCheck.NO
        else -> SudoCheck.NO_ANSWER
    }

    // ------------------------------------------------------------------------------------------------ 1.2.24 C59-B (fix87)

    /**
     * Item 2 (test phone 1.2.23 NIT 2): after Try again on the no-answer block, Edit was visible for the ~5–12 s the check took
     * (disabled, but it looked tappable and did nothing). Now the re-check shows a busy banner 「Checking sudo again…」 and
     * no Edit button until the answer is in. HIDDEN = no button (a write block or a check running); DISABLED = shown but
     * off (access not known yet / not connected); ENABLED.
     */
    enum class EditButton { HIDDEN, DISABLED, ENABLED }

    fun editButton(blocked: Boolean, sudoChecking: Boolean, accessKnown: Boolean, live: Boolean): EditButton = when {
        blocked || sudoChecking -> EditButton.HIDDEN
        accessKnown && live -> EditButton.ENABLED
        else -> EditButton.DISABLED
    }

    /**
     * Item 8 (test phone 1.2.23 NIT 8): a login-user open refused with permission denied, then the sudo check. YES → the root
     * offer (unchanged); NO (a real "no": no passwordless sudo) → a plain note under the error, so the page doesn't end at
     * a bare 「permission denied」; NO_ANSWER → Files' 「The server didn't answer the sudo check…」 note (1.2.23).
     */
    enum class DeniedNote { NONE, NO_SUDO, NO_ANSWER }

    fun deniedNote(check: SudoCheck): DeniedNote = when (check) {
        SudoCheck.YES -> DeniedNote.NONE
        SudoCheck.NO -> DeniedNote.NO_SUDO
        SudoCheck.NO_ANSWER -> DeniedNote.NO_ANSWER
    }

    /** Item 8: [note] goes under [error] once (a Try again that fails the same way doesn't stack it). */
    fun withNote(error: String, note: String): String = if (note.isEmpty() || error.contains(note)) error else error + "\n\n" + note

    /**
     * Item 3 (test phone 1.2.23 NIT 3, 6f): the editor's "session ended" panel for a tab that isn't open (no text yet, e.g. right
     * after Reconnect moved it to the new session). After a Reconnect tap whose session failed it now names why —
     * 「Couldn't reconnect to test phone bed 2: Sign-in refused.」 — as the unsaved-change banner already did; otherwise the plain
     * 「The session to … ended」. REASON needs [asked] and a reason.
     */
    enum class EndedBody { PLAIN, REASON }

    // ------------------------------------------------------------------------------------------------ 1.2.25 C60-B (fix88)

    /**
     * Item 4 (phone report 1.2.24 NIT 3): the banner after a Reconnect tap whose session failed ended in 「Your changes
     * are still here.」 even on a tab with nothing unsaved. [changes] = EditorBack.endedWithChanges (unsaved text or a
     * kept mirror); [reason] = a reason is known. CHANGES_* keep the 1.2.24 strings; CLEAN_* drop the changes sentence.
     */
    enum class ReconnectFailed { CHANGES_REASON, CHANGES_PLAIN, CLEAN_REASON, CLEAN_PLAIN }

    fun reconnectFailed(changes: Boolean, reason: Boolean): ReconnectFailed = when {
        changes && reason -> ReconnectFailed.CHANGES_REASON
        changes -> ReconnectFailed.CHANGES_PLAIN
        reason -> ReconnectFailed.CLEAN_REASON
        else -> ReconnectFailed.CLEAN_PLAIN
    }

    /**
     * Item 3 (phone report 1.2.24 NIT 3): the first sudo check after an open hides Edit from the start (editButton with
     * sudoChecking = true); its busy banner 「Checking sudo…」 shows only once the check has run [SUDO_FIRST_BANNER_MS]
     * ([slow]), so a quick answer adds no flash of its own. Try again's re-check ([first] = false) keeps its
     * 「Checking sudo again…」 at once (1.2.24). NONE while editing or before the text is open.
     */
    const val SUDO_FIRST_BANNER_MS = 1_000L

    enum class SudoBanner { NONE, FIRST, AGAIN }

    fun sudoBanner(checking: Boolean, first: Boolean, slow: Boolean, opened: Boolean, editing: Boolean): SudoBanner = when {
        !checking || !opened || editing -> SudoBanner.NONE
        !first -> SudoBanner.AGAIN
        slow -> SudoBanner.FIRST
        else -> SudoBanner.NONE
    }

    fun endedBody(asked: Boolean, reason: String?): EndedBody = if (asked && !reason.isNullOrBlank()) EndedBody.REASON else EndedBody.PLAIN

    /**
     * Item 9g (config editing): Go to line also takes a column and the place a config check printed, so an error can be
     * pasted as is — `42`, `42:7`, `42,7`, `nginx.conf:42`, `/etc/x.yaml:12:5`, yamllint's `  12:5  error …`, `line 12`, `line 12, column 3`,
     * `sshd_config line 9:`, 「第 12 行」. Returns (line, column) with column 1 when none; null = no line in it. Values are
     * only parsed here; the page clamps a line past the end / a column past the line end (gotoRange), and the dialog keeps
     * its 1…max check for the line.
     */
    data class GotoTarget(val line: Int, val col: Int)

    private val GOTO_PLAIN = Regex("""^\s*(\d{1,9})\s*(?:[:,.]\s*(\d{1,9}))?\s*$""")
    private val GOTO_WORD = Regex("""(?i)\bline\s*(\d{1,9})(?:\D{0,12}?\b(?:col(?:umn)?)\s*(\d{1,9}))?""")
    private val GOTO_ZH = Regex("""第\s*(\d{1,9})\s*行(?:\D{0,6}?第\s*(\d{1,9})\s*欄)?""")
    // 1.2.24 C59-B2 (rev-vc71 SHOULD-1): yamllint's standard row `  12:5   error   wrong indentation` starts with
    // line:column — GOTO_LEAD takes it (anything may follow; not `21:31:57`, a time). GOTO_PATH's place is the FIRST
    // `token:N[:M]` whose token (back to a space or colon) looks like a path (has `/` or `.`), else the first whose token
    // isn't all digits — so `main.c:12:5: error … at a:3` → 12:5 and `12:5` can't match as `2:5`.
    // C59-B3 (rev-vc71b SHOULD-1): a token with `/` ranks first, then one with `.`, then any other — so nginx's quoted
    // `"app.internal:8080"` / `"10.0.0.5:80x"` lose to the real `/etc/nginx/….conf:12`. (rev-vc71b NIT-1): LEAD refuses only
    // h:m:s (`21:31:57`), so `12:5:` and `  12:5: error` are a place; and a path-like place (`/` or `.`) beats a leading
    // `10:00` time, so `10:00 foo.conf:7` → 7.
    private val GOTO_LEAD = Regex("""^\s*(\d{1,9})[:,](\d{1,9})(?!\d)(?!:\d)""")
    private val GOTO_PATH = Regex("""(?<=[^\s:]):(\d{1,9})(?::(\d{1,9}))?(?!\d)""")

    // 1.2.25 C60-B (fix88 item 6, rev-vc71c NIT-1..3; phone report 1.2.24 C10 caret NITs):
    //  - NIT-3: a token that starts with `//` is a URL's host (`http://h:8080/x` → `//h`), never a place;
    //  - NIT-1: the error's own place comes first — when the FIRST place's token starts the text, looks like a path (`/` or
    //    `.`) and is `:N:M` or `:N:` (a compiler / linter row: `main.c:12:5: … see /usr/include/stdio.h:356`), it wins over
    //    any later path or URL;
    //  - NIT-2: a later path beats a leading `N:M` only when that lead is a clock (`10:00`, `05:12 [error] …`), never a
    //    yamllint row's `12:5  error …` (`  12:5  error  see foo.conf:7` → 12:5).
    private val GOTO_CLOCK = Regex("""^\s*([01]?\d|2[0-3]):[0-5]\d(?!\d)(?!\s+(?:error|warning|info)\b)""", RegexOption.IGNORE_CASE)

    private class GotoHit(val tok: String, val start: Int, val m: MatchResult)

    private fun gotoHitsAt(t: String): List<GotoHit> = GOTO_PATH.findAll(t).mapNotNull { m ->
        var i = m.range.first
        while (i > 0 && !t[i - 1].isWhitespace() && t[i - 1] != ':') i--
        val tok = t.substring(i, m.range.first)
        if (tok.all { it.isDigit() } || tok.startsWith("//")) null else GotoHit(tok, i, m)
    }.toList()

    private fun gotoHits(t: String): List<Pair<String, MatchResult>> = gotoHitsAt(t).map { it.tok to it.m }

    /** NIT-1: the first place, when it is the row's own `path:N:M` / `path:N:` at the very start of [t]. */
    private fun gotoOwn(t: String): MatchResult? {
        val h = gotoHitsAt(t).firstOrNull() ?: return null
        if (h.start != 0 || !('/' in h.tok || '.' in h.tok)) return null
        val colon = h.m.range.last + 1 < t.length && t[h.m.range.last + 1] == ':'
        return if (h.m.groupValues[2].isNotEmpty() || colon) h.m else null
    }

    /** The path-like place: first token with `/`, else first with `.`; null when none. */
    private fun gotoPathLike(hits: List<Pair<String, MatchResult>>): MatchResult? =
        (hits.firstOrNull { (tok, _) -> '/' in tok } ?: hits.firstOrNull { (tok, _) -> '.' in tok })?.second

    private fun gotoPath(t: String): MatchResult? {
        val hits = gotoHits(t)
        return gotoPathLike(hits) ?: hits.firstOrNull()?.second
    }

    fun gotoTarget(text: String?): GotoTarget? {
        val t = text?.trim() ?: return null
        if (t.isEmpty() || t.length > 400) return null
        // fix88 (NIT-2): a path overrides the leading N:M only when that lead is a clock
        val lead = GOTO_LEAD.find(t)?.let { if (GOTO_CLOCK.containsMatchIn(t)) gotoPathLike(gotoHits(t)) ?: it else it }
        val m = GOTO_PLAIN.find(t) ?: lead ?: gotoOwn(t) ?: GOTO_WORD.find(t) ?: GOTO_ZH.find(t) ?: gotoPath(t) ?: return null
        val line = m.groupValues[1].toIntOrNull() ?: return null
        if (line < 1) return null
        val col = m.groupValues.getOrNull(2)?.toIntOrNull()?.takeIf { it >= 1 } ?: 1
        return GotoTarget(line, col)
    }
}

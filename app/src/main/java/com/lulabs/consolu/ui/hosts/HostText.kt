package com.lulabs.consolu.ui.hosts

/**
 * 1.2.8 fix61: small pure rules for the host editor's text (no android.*; test/jvm/fix61).
 *
 * - [stripInvisible] (DC-13 / DC-17; narrowed in fix62, rev-vc55 MUST-1 / SHOULD-1): an address, user name or Access
 *   hostname pasted from a chat, a web page or a PDF can carry characters that draw nothing. Only the set every IDNA
 *   version deletes or refuses (never keeps; rev-vc55b NIT-5) is removed ([HostIdn.isInvisible]: ZWSP U+200B,
 *   U+2060..U+2064, BOM U+FEFF, soft hyphen
 *   U+00AD, U+180E). The editor writes the cleaned text back into the field on Save / Test, so the field always shows
 *   exactly what is saved and dialled ([invisibleAt]). ZWNJ / ZWJ stay refused as IDN_AMBIGUOUS (fix52), and bidi
 *   controls ([hasBidiControl]) stay refused — a bidi override can make the shown name differ from the dialled one.
 *   The display-only break marks [BreakText] adds are never stored, so stripping them here changes nothing they do.
 * - [clientIdHint] (C40 DC-14 side finding): the Client ID field's placeholder shows the picked token's own saved ID
 *   prefix only while that token is the one the fields belong to; a New token (or none) shows the generic placeholder.
 *   Before, the previous pick's prefix ("1017d554…") stayed as the hint of a New token's empty field.
 * - [TYPED_UNDO_MS] (DC-14): the "Cleared what you typed…" snack with Undo stays 8 s (was the 6 s default, gone by
 *   ~6.5 s after the tap on the emulator, so the ≥ 6 s target wasn't shown reliably).
 */
object HostText {
    /** The "Cleared what you typed…" Undo snack's own time (before the accessibility timeout stretch). */
    const val TYPED_UNDO_MS = 8000L

    /** The rule lives in [HostIdn] (its caption strips too, and the older suites compile HostIdn without this file). */
    fun isInvisible(c: Char): Boolean = HostIdn.isInvisible(c)

    fun stripInvisible(s: String?): String = HostIdn.stripInvisible(s)

    /** fix62 (rev-vc55 SHOULD-1): indexes of [isInvisible] characters in [s], highest first (delete in this order). */
    fun invisibleAt(s: CharSequence): List<Int> = (s.length - 1 downTo 0).filter { HostIdn.isInvisible(s[it]) }

    /**
     * 1.2.9 fix64 (rev-vc55c NIT-1): the contiguous runs of characters matching [pred] in [s], as [start, end) index
     * pairs, highest first, so each run is deleted with ONE delete(start, end) (one TalkBack text change per run, not
     * one per character) and earlier indexes stay valid.
     */
    fun runsOf(s: CharSequence, pred: (Char) -> Boolean): List<IntArray> {
        val out = ArrayList<IntArray>()
        var i = s.length - 1
        while (i >= 0) {
            if (!pred(s[i])) { i--; continue }
            val end = i + 1
            while (i >= 0 && pred(s[i])) i--
            out.add(intArrayOf(i + 1, end))
        }
        return out
    }

    /** fix64: [runsOf] the harmless invisibles ([HostIdn.isInvisible]) — what Save / Test delete from the name fields. */
    fun invisibleRuns(s: CharSequence): List<IntArray> = runsOf(s) { HostIdn.isInvisible(it) }

    /** fix64: [runsOf] the bidi controls ([HostIdn.isBidiControl]) — what the editor's 「Remove hidden marks」 deletes. */
    fun bidiRuns(s: CharSequence): List<IntArray> = runsOf(s) { HostIdn.isBidiControl(it) }

    /** fix62 (rev-vc55 SHOULD-1): [s] holds a bidi control ([HostIdn.isBidiControl]); a user name with one is refused. */
    fun hasBidiControl(s: String?): Boolean = s != null && s.any { HostIdn.isBidiControl(it) }

    /**
     * The Client ID field's placeholder.
     * @param pickedHint   the saved ID prefix of the token the fields belong to (null for a New token / none)
     * @param tokenPicked  a saved token is the current pick
     * @param generic      the generic placeholder ("xxxx.access")
     */
    fun clientIdHint(pickedHint: String?, tokenPicked: Boolean, generic: String): String =
        if (tokenPicked && !pickedHint.isNullOrBlank()) pickedHint else generic
}

package com.lulabs.consolu.ui.kit

/**
 * Lu Labs (Consolu 1.0, lane fix45): the pure rules behind the screen headers at large text sizes ([BigHeader], [AppBar] in
 * ui/kit/Nav.kt), free of android.* so test/jvm/fix45 (tools/fix45_test.sh) runs them on any JVM.
 *
 * dev-emu-vc42 N-3 (shot 42-n3-sessions-header.png): at Text size Largest (2.0×), 360 dp, EN, with two sessions open, the Sessions
 * header put 「Disconnect all」 and the Settings button beside the title, so the title got ≈ 97 dp and showed 「Ses…」 and the sub-line
 * broke inside a word (「2 ses / sions / open」). The rule: a header's "stackable" action (Disconnect all) moves onto its own line under
 * the sub-line when, beside the actions, the title would be cut or a word of the sub-line wouldn't fit the text column whole.
 * 1.0 fix46: [sideRoom] (decide without re-parenting, UX43-6) and [stackWords] (sheet headers / rows with one trailing
 * action, [StackRow]; UX43-1, UX43-3) — math in the design notes.
 */
object HeaderRules {
    /**
     * True when the header's stackable actions should sit on their own line under the sub-line: only when one of them is
     * showing ([anyStackable]) and, side by side, the text column of [roomPx] can't hold the title ([titlePx], one line, never
     * ellipsized) or one of the sub-line's words ([subWordsPx], [words]) whole.
     */
    fun stackActions(anyStackable: Boolean, roomPx: Float, titlePx: Float, subWordsPx: List<Float>): Boolean =
        anyStackable && (cut(titlePx, roomPx) || subWordsPx.any { cut(it, roomPx) })

    /** A one-line text of [textPx] is cut (ellipsized) in [roomPx]; no room at all counts as cut. */
    fun cut(textPx: Float, roomPx: Float): Boolean = roomPx <= 0f || textPx > roomPx

    /**
     * The words a line may break between, in order: split at whitespace (dropped) and after the kit's break characters
     * ([FitRules.breakAfter]: / - – — 、 ， ・ · |, kept with the word before). A run of CJK characters stays ONE word (as in
     * [FitRules.wordBreaksOnly]), so 「個工作階段開啟中」 must fit whole too.
     */
    fun words(s: CharSequence): List<String> {
        val out = ArrayList<String>()
        val b = StringBuilder()
        for (c in s) {
            if (c.isWhitespace()) { if (b.isNotEmpty()) { out.add(b.toString()); b.setLength(0) }; continue }
            b.append(c)
            if (FitRules.breakAfter(c)) { out.add(b.toString()); b.setLength(0) }
        }
        if (b.isNotEmpty()) out.add(b.toString())
        return out
    }

    /**
     * An app bar title's line count: 2 only when one line would be cut ([oneLineCut]) and the two-line layout breaks only
     * between words ([twoLinesWordBreaks], checked with [FitRules.wordBreaksOnly] on a ≤ 2-line layout); else 1 (+ ellipsis,
     * the last resort as before).
     */
    fun titleLines(oneLineCut: Boolean, twoLinesWordBreaks: Boolean): Int = if (oneLineCut && twoLinesWordBreaks) 2 else 1

    /**
     * 1.0 fix46 (review-ux-vc43 UX43-6): the text column's room SIDE BY SIDE, worked out without moving a view. Not stacked:
     * the column as measured ([colRoomPx], the actions already beside it). Stacked: the column minus the stacked actions'
     * side-by-side widths ([stackablesPx]) — so a header re-parents its action only when this decision flips, and keyboard /
     * TalkBack focus on 「Disconnect all」 survives a session-count change.
     */
    fun sideRoom(colRoomPx: Float, stacked: Boolean, stackablesPx: Float): Float =
        if (stacked) colRoomPx - stackablesPx else colRoomPx

    /**
     * 1.0 fix46 (UX43-1 / UX43-3, [StackRow]): a row's one trailing action goes onto its own line under the text when it
     * shows ([anyStackable]) and, side by side, one of [wordsPx] — the words of its wrapping texts ([words]) and the fixed
     * parts of its one-line texts — wouldn't fit the text column of [roomPx] whole (「Trans / fers」, 「Conne…」).
     */
    fun stackWords(anyStackable: Boolean, roomPx: Float, wordsPx: List<Float>): Boolean =
        anyStackable && (roomPx <= 0f || wordsPx.any { cut(it, roomPx) })
}

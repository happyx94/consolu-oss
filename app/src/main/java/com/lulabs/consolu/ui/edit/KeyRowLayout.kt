package com.lulabs.consolu.ui.edit

/*
 * editux03 (UX S2 + N1): the coding-key row's geometry, pure Kotlin (no android.*) so the JVM test can pin it down.
 * [EditorKeys] = [scrolling strip: Tab + glyphs] | hairline | [fixed cluster: (⇤) ⇥ ← →].
 */
internal object KeyRowLayout {
    /** Every key's touch target (the face inside is 42 × 40 dp). */
    const val KEY_DP = 48
    /** "Tab" keycap: a bit wider than a glyph key (mock 06 `.w` = flex 1.4), ≥ 48 dp. */
    const val TAB_DP = 56
    /** Row edge padding at each end (strip start, cluster end). */
    const val EDGE_DP = 5
    /** Strip end padding + hairline (1 dp) with 2 dp margins on each side. */
    const val DIVIDER_DP = 3 + 1 + 2 + 2
    /** ⇤ joins the fixed cluster from this row width up (landscape, foldables, tablets); below it, ⇤ is the strip's 9th key. */
    const val PIN_OUTDENT_DP = 440

    fun pinOutdent(rowDp: Float): Boolean = rowDp >= PIN_OUTDENT_DP

    /** Fixed keys, left to right. */
    fun pinnedKeys(rowDp: Float): List<String> =
        if (pinOutdent(rowDp)) listOf("outdent", "indent", "left", "right") else listOf("indent", "left", "right")

    fun pinnedDp(rowDp: Float): Int = pinnedKeys(rowDp).size * KEY_DP + EDGE_DP

    /** Width the scrolling strip gets. */
    fun stripDp(rowDp: Float): Float = rowDp - pinnedDp(rowDp) - DIVIDER_DP

    /** Strip keys fully or partly visible before any scrolling, Tab counted as one. */
    fun visibleStripKeys(rowDp: Float): Float {
        val room = stripDp(rowDp) - EDGE_DP - TAB_DP
        return 1f + room / KEY_DP
    }
}

/*
 * fix18 (RC17-E02): room for the text while the find bar is open with the keyboard up. Pure (dp in, decisions out) so
 * the JVM test pins the 360 × 640 / 393 × 870 numbers down (test/jvm/editux03/Fix18Test.kt; arithmetic in fix18.md).
 * The vc17 emulator (360 × 640 dp) measured a 38 px text band with find + keyboard up, and 0 px with the replace row
 * open (the key row clipped under the keyboard). Order of what gives way, each only while still short:
 *   1. the coding-key row while focus is in the find / replace field (always: it types into the document, not the field);
 *   2. the chips row (status only: Editing · language · sudo);
 *   3. the find bar's toggle row (Aa · .* · ab · ⇄ Replace).
 * Everything comes back when the keyboard goes down; the key row comes back as soon as focus returns to the text.
 * While the caret is in the text the key row stays (it's how you type there); 2 and 3 still give way if needed.
 */
internal object EditorSpace {
    /** Mirrors editor-src/src/theme.js `.cm-scroller { lineHeight: 1.62 }` (rows are font px × 1.62 tall). */
    const val LINE_HEIGHT = 1.62f
    /** Whole text rows that must stay visible. */
    const val MIN_ROWS = 3
    /** The code card's 1 dp padding on each side. */
    const val CARD_PAD_DP = 2f

    /**
     * Card height (dp) that shows [MIN_ROWS] whole rows at ANY scroll offset: a window of H shows at least
     * floor(H / row) - 1 whole rows, so 3 whole rows need 4 rows of height (+ the card's padding).
     */
    fun minCardDp(fontPx: Float): Float = (MIN_ROWS + 1) * fontPx * LINE_HEIGHT + CARD_PAD_DP

    class Plan(val keys: Boolean, val chips: Boolean, val toggles: Boolean, val cardDp: Float) {
        override fun toString() = "Plan(keys=$keys, chips=$chips, toggles=$toggles, card=${"%.1f".format(cardDp)})"
    }

    /**
     * @param columnDp    the editor column's height inside its insets (keyboard included)
     * @param fixedDp     everything that always stays: app bar, find bar without its toggle row, banner, bottom bar,
     *                    the card's margins
     * @param keysDp      the key row incl. its margin (only counted while [keysWanted])
     * @param chipsDp     the chips row (0 when it has no chips)
     * @param togglesDp   the find bar's toggle row incl. its margin
     * @param keysWanted  the key row would show (editing, page ready, keyboard up)
     */
    fun plan(columnDp: Float, fixedDp: Float, keysDp: Float, chipsDp: Float, togglesDp: Float, minCardDp: Float,
             findOpen: Boolean, imeUp: Boolean, findFocused: Boolean, keysWanted: Boolean): Plan {
        if (!findOpen || !imeUp) {
            val card = columnDp - fixedDp - (if (keysWanted) keysDp else 0f) - chipsDp - (if (findOpen) togglesDp else 0f)
            return Plan(keysWanted, chips = true, toggles = true, cardDp = card)
        }
        val keys = keysWanted && !findFocused
        var card = columnDp - fixedDp - (if (keys) keysDp else 0f) - chipsDp - togglesDp
        var chips = true
        var toggles = true
        if (card < minCardDp && chipsDp > 0f) { chips = false; card += chipsDp }
        if (card < minCardDp) { toggles = false; card += togglesDp }
        return Plan(keys, chips, toggles, card)
    }
}

/*
 * fix18 (RC17-E04): the editor app bar keeps a readable file name. At 360 dp with Undo + Redo + ✓ + Search + ⋮ the
 * title had 54 dp and showed 「ap…f」. Rule: while the title would get less than [MIN_TITLE_DP], Search moves into the
 * ⋮ menu (same action, same label), then Redo (Undo's long-press still redoes; Redo is also in ⋮). The name itself
 * middle-ellipsizes (「docker…e.yml」), the folder line start-ellipsizes. 96 dp = 「api.conf ●」 (77 dp measured on the
 * vc17 emulator shot: 62 dp of text + the 15 dp dirty dot) with room for ~2 more characters.
 */
internal object EditorBar {
    const val ICON_DP = 48
    /** Bar padding 4 + 4, the ← button (48), the title's margins 6 + 4. */
    const val FIXED_DP = 4 + 4 + 48 + 6 + 4
    const val MIN_TITLE_DP = 96

    fun titleDp(barDp: Float, icons: Int): Float = barDp - FIXED_DP - icons * ICON_DP

    /**
     * @param shown the action icons the bar would show right of the title, ⋮ included ("undo", "redo", "save",
     *              "search", "more")
     * @return the ones that go into ⋮ instead, in the order they moved
     */
    fun overflow(barDp: Float, shown: Set<String>, fontScale: Float = 1f): List<String> {
        val moved = ArrayList<String>()
        var n = shown.size
        val min = minTitleDp(fontScale)
        for (k in MOVABLE) {
            if (titleDp(barDp, n) >= min) break
            if (k in shown) { moved += k; n-- }
        }
        return moved
    }

    /**
     * ed10 (1.0, P-1): the title's minimum grows with the font scale (the name's text does): 96 dp at 1.0×, 192 dp at 2.0×
     * (= 「api.conf ●」 at 2.0×). Only Search and Redo can move, so at 360 dp / 2.0× both go into ⋮ and the name keeps
     * 150 dp (best effort); the full name is in the title's TalkBack text either way.
     */
    fun minTitleDp(fontScale: Float): Float = MIN_TITLE_DP * fontScale.coerceIn(1f, 2f)

    val MOVABLE = listOf("search", "redo")

    /**
     * ed10 (1.0, P-1): the save bar ("2 changes · lines 12–13" + [Review & save]) stacks — status line on top, the button
     * full width under it — when side by side would leave the status less than 110 dp × font scale next to a button of
     * ~150 dp × font scale (padding 20 + 14, gap 10). 360 dp: side by side at 1.0×, stacked at 1.3× and 2.0×;
     * 393 dp: side by side at 1.0× and 1.3×, stacked at 2.0×.
     */
    fun stackSaveBar(widthDp: Float, fontScale: Float): Boolean =
        widthDp - SAVE_BAR_FIXED_DP < fontScale.coerceAtLeast(1f) * (SAVE_BTN_DP + SAVE_TEXT_MIN_DP)

    const val SAVE_BAR_FIXED_DP = 20 + 14 + 10
    const val SAVE_BTN_DP = 150
    const val SAVE_TEXT_MIN_DP = 110
}

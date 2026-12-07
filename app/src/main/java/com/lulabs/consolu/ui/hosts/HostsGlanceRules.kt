package com.lulabs.consolu.ui.hosts

import com.lulabs.consolu.core.model.ParseError
import com.lulabs.consolu.core.model.ParseErrorCode
import com.lulabs.consolu.core.model.QuickConnect

/*
 * Consolu 0.5 lane glance05: pure (no android.*) rules for the Hosts tab's carried items, JVM-tested by tools/glance05_test.sh.
 */

/**
 * NEXT_0.5 "quick-connect parse error": when a query that looks like a destination fails [QuickConnect.parse], its message
 * shows under the search field (before: a haptic only, HostsTab.kt:97). A plain search word never shows an error.
 */
object QuickHint {
    /** Shown after typing pauses: a definite mistake (port 99999, a space in a host) sooner, an unfinished one later. */
    const val SOON_MS = 600L
    const val LATER_MS = 2_000L

    /** Unfinished input ("user@", "host:", "[::1", "-p") — give the user time to finish typing. */
    private val INCOMPLETE = setOf(ParseErrorCode.MISSING_HOST, ParseErrorCode.MISSING_USER, ParseErrorCode.MISSING_PORT,
        ParseErrorCode.UNCLOSED_BRACKET, ParseErrorCode.MISSING_OPTION_VALUE)

    class Hint(val error: ParseError, val delayMs: Long)

    /**
     * [q] = the trimmed query; [savedMatch] = some saved host matches it as a search (then a bare word or a dotted name
     * is a search, not a destination). null = no error text (valid, empty, or a search).
     */
    fun of(q: String, savedMatch: Boolean): Hint? {
        if (q.isBlank()) return null
        val explicit = q.contains('@') || q.startsWith("ssh ") || q.startsWith("ssh://") || q.contains("://")
        val looks = explicit || ((q.contains(':') || q.contains('.') || q.contains('[')) && !savedMatch)
        if (!looks) return null
        val r = QuickConnect.parse(q)
        if (r !is QuickConnect.Result.Err) return null
        if (r.error.code == ParseErrorCode.EMPTY) return null
        return Hint(r.error, if (r.error.code in INCOMPLETE) LATER_MS else SOON_MS)
    }
}

/**
 * D-1 (review-ux-0.4-r deferral): the "New host" FAB covered the last card's ⋮ by 12 px at 360 dp (vc23 emulator, list
 * top: ⋮ [592,1048–688,1092] vs FAB [421,944–684,1060]). The band above the FAB was scroll PADDING (clipToPadding), so a
 * row clipped in the band was invisible but kept its view box — and its ⋮ node — under the FAB. 0.5: the band is a
 * bottom MARGIN on the ScrollView (HostsTab.reserveFabBand), so every child box is clipped to a viewport that ends
 * [GAP_DP] above the FAB. Distances are measured up from the window's bottom edge.
 */
object FabBand {
    const val FAB_HEIGHT_DP = 58
    const val FAB_MARGIN_DP = 16
    const val GAP_DP = 8
    /** Reserved under the list: FAB + its margin + a gap (the value reserveFabBand has used since NIT-06). */
    const val BAND_DP = FAB_HEIGHT_DP + FAB_MARGIN_DP + GAP_DP

    /**
     * The most a view box inside the scroll viewport can overlap the FAB, in dp, when the viewport's bottom edge sits
     * [viewportBottomDp] above the window bottom. 0.4 (padding band): 0 → up to 58 dp. 0.5 (margin band): 82 → 0.
     */
    fun maxOverlapDp(viewportBottomDp: Int): Int {
        val fabTop = FAB_MARGIN_DP + FAB_HEIGHT_DP
        return (fabTop - maxOf(viewportBottomDp, FAB_MARGIN_DP)).coerceIn(0, FAB_HEIGHT_DP)
    }

    /** Gap in dp between the viewport's bottom edge and the FAB's top edge (negative = they overlap). */
    fun gapDp(viewportBottomDp: Int): Int = viewportBottomDp - (FAB_MARGIN_DP + FAB_HEIGHT_DP)

    /** Vertical overlap in px of two boxes (top..bottom), e.g. a node's bounds vs the FAB's. */
    fun overlap(aTop: Int, aBottom: Int, bTop: Int, bBottom: Int): Int = (minOf(aBottom, bBottom) - maxOf(aTop, bTop)).coerceAtLeast(0)

    /** A node box after clipping to a viewport whose bottom edge is at [viewportBottomPx] (same px space). */
    fun clipBottom(bottom: Int, viewportBottomPx: Int): Int = minOf(bottom, viewportBottomPx)
}

package com.lulabs.consolu.ui.edit.web

/*
 * Consolu 0.5 (lane tabs05, bridge v1 rev 4, WORKSPACE_CONTRACT §4): the bridge's tab rules, pure Kotlin (no android.*,
 * JVM-tested by tools/tabs05_test.sh). EditorBridge applies them to its JSON:
 *  - outgoing: every message names the screen's tab in context, except the page-wide ones ([PAGE_WIDE]) and the tab
 *    commands that name their tab themselves; with no tab in context (a rev-3 screen) nothing is added — the page then
 *    applies it to the shown tab, as rev 3 did;
 *  - incoming: an event's `tab` (non-negative int) or none (a rev-3 page, a page-wide event) = the shown tab;
 *  - replies: a reply fits its request when the request named no tab, the reply names none (rev-3 page), or both name
 *    the same tab. Anything else is refused, so one file's text can never be taken for another's.
 */
internal object BridgeTabs {
    /** Page-wide settings: never carry `tab` (a tab still opening isn't known to the page yet). */
    val PAGE_WIDE = setOf("setTheme", "setWrap", "setFont")
    /** Carry their own `tab`. */
    val TAB_COMMANDS = setOf("tabSwitch", "tabClose")

    /** Does outgoing message [t] get the screen's tab ([current]) added? */
    fun stamp(t: String, alreadyHasTab: Boolean, current: Int?): Int? =
        if (current == null || alreadyHasTab || t in PAGE_WIDE || t in TAB_COMMANDS) null else current

    /** An incoming message's `tab`: [has] = the key is there and not null; [raw] = its int value (-1 = not an int). */
    fun eventTab(has: Boolean, raw: Int): Int? = if (has && raw >= 0) raw else null

    /** Does a reply naming [got] (null = none) answer a request that asked about [asked] (null = none)? */
    fun replyFits(asked: Int?, got: Int?): Boolean = asked == null || got == null || asked == got

    /** The page's tab cap from `ready` (rev ≤ 3: one document). */
    fun maxTabs(rev: Int, maxTabs: Int?): Int = if (rev < 4) 1 else (maxTabs ?: 1).coerceIn(1, 64)
}

package com.lulabs.consolu.ui.hosts

import com.lulabs.consolu.core.model.Host
import com.lulabs.consolu.core.model.Route
import java.text.Normalizer

/**
 * 1.0 (home10, NEXT_1.0 "S1 1.0 part"): the Hosts search (pure JVM: test/jvm/home10/Home10Test.kt) and the rule that pins the
 * Hosts header + search bar above the scrolling list (Termius pattern).
 *
 * Matching: the query is trimmed (ASCII and ideographic U+3000 spaces), split on spaces into words, and every word must be found
 * in one of the host's fields — label, address (user@host:port), host name, user, `user@host`, group, tags, the Cloudflare
 * Access host name. Both sides are folded the same way: Unicode NFKC (full-width ＡＢＣ／１２ → ABC/12, half-width kana →
 * full-width; CJK ideographs stay as they are) then lowercase in the ROOT locale (no Turkish dotless-i surprise), so a zh-TW
 * keyboard's full-width input finds the same hosts as ASCII input.
 */
object HostSearch {
    /** The folded form both the query and every field go through. */
    fun fold(s: String): String = Normalizer.normalize(s, Normalizer.Form.NFKC).lowercase()

    /** The query's words (folded; empty = no filter). */
    fun terms(query: String): List<String> =
        fold(query).split(SPACES).filter { it.isNotEmpty() }

    /** What a host is searched by (folded). */
    fun fields(h: Host): List<String> {
        val l = ArrayList<String>(8 + h.tags.size)
        l.add(h.displayName); l.add(h.name); l.add(h.address); l.add(h.hostname); l.add(h.username)
        if (h.username.isNotBlank()) l.add(h.username + "@" + h.hostname)
        h.group?.let { l.add(it) }
        l.addAll(h.tags)
        (h.route as? Route.CloudflareAccess)?.accessHostname?.let { l.add(it) }
        return l.filter { it.isNotBlank() }.map { fold(it) }
    }

    /** [h] matches [query] (an empty / blank query matches everything). */
    fun matches(h: Host, query: String): Boolean = matchesTerms(fields(h), terms(query))

    fun matchesTerms(fields: List<String>, terms: List<String>): Boolean =
        terms.all { t -> fields.any { it.contains(t) } }

    /**
     * 1.0 fix46 (review-ux-vc43 UX43-2): the keyboard's Search / Enter key connects a typed destination only when the list
     * shows NO saved host for [query] — [shown] = the list's own chip filter (HostsTab: HostFilters.matches) on top of
     * [matches] — so 「192.168」, 「10.0.」, 「example.com」 or 「root@」 just filter and the key hides the keyboard. Quick connect
     * stays one tap away (the Connect pill, the 「Connect to …」 row), through ConnectFlow.quickConnect as before.
     */
    fun keyConnects(hosts: List<Host>, query: String, shown: (Host) -> Boolean = { true }): Boolean =
        hosts.none { shown(it) && matches(it, query) }

    /**
     * Pin the header + search bar only when the window has room for them at this text size: [heightDp] = the window's height
     * (Configuration.screenHeightDp), [fontScale] = the effective font scale (in-app Text size × system). A phone in portrait
     * pins even at Largest (2.0×: 870 / 2.0 = 435 ≥ [MIN_TEXT_ROWS_DP]); landscape (≈ 393 dp tall) keeps the old scroll-away
     * header so the list isn't squeezed into a sliver.
     */
    fun pinHeader(heightDp: Int, fontScale: Float): Boolean {
        if (heightDp < MIN_HEIGHT_DP) return false
        val scale = if (fontScale.isNaN() || fontScale < 1f) 1f else fontScale
        return heightDp / scale >= MIN_TEXT_ROWS_DP
    }

    const val MIN_HEIGHT_DP = 480
    const val MIN_TEXT_ROWS_DP = 300f

    /**
     * 1.0 (home10b, ux-1.0a UX10-17): the OPEN NOW strip repeated the list (1 host + 1 session = the same server twice, both
     * "Connected"). It is left out when it adds nothing: every live session is CONNECTED (the row already says "Connected"
     * with its status dot; a Connecting / Reconnecting state keeps the strip, which spells it out), every live session's host
     * is a row in the list (a quick-connect session isn't), and the list is short enough that those rows sit near the top
     * ([OPEN_NOW_MAX_ROWS] hosts or fewer). [liveHostIds] = host ids of the live sessions, [listedHostIds] = the list's hosts.
     */
    fun openNowCard(liveHostIds: Collection<String>, allConnected: Boolean, listedHostIds: Collection<String>): Boolean {
        if (liveHostIds.isEmpty()) return false
        if (!allConnected) return true
        if (listedHostIds.size > OPEN_NOW_MAX_ROWS) return true
        val listed = listedHostIds.toHashSet()
        return !liveHostIds.all { it in listed }
    }

    const val OPEN_NOW_MAX_ROWS = 3

    private val SPACES = Regex("[\\s\\u3000\\u00A0]+")
}

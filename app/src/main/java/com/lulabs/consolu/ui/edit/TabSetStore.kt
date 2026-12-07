package com.lulabs.consolu.ui.edit

import android.content.Context
import com.lulabs.consolu.core.edit.TabSet
import com.lulabs.consolu.core.model.Host
import com.lulabs.consolu.core.model.Route

/**
 * Consolu 1.0 (lane ed10, dev-emu-vc36 O1): where [TabSet] lives — the editor's own prefs file "consolu_edit_tabs", one
 * key per host ("set.v1.<hostId>"). Saved when Back to Hosts closes an editor (WorkspaceNav.afterEditorCheck →
 * EditorActivity.rememberTabsForNav), taken (read + removed) by that host's next editor, forgotten with the host
 * (Drafts.forgetHost). Paths, root mode and caret only, never text.
 *
 * fix40 (1.0, review-sec-vc39 SEC39-2): the value is bound to the server it was kept on ([TabSet.encodeFor]: user, hostname,
 * port and route of the host, see [endpoint]). [peek] / [take] offer it back only for that same endpoint; another one (the
 * entry was edited or imported over, or the set is an old vc39 one without an endpoint), a damaged or a too-old value is
 * forgotten and nothing is offered. The key is unchanged, so [forget] / Drafts.forgetHost work as before.
 */
object TabSetStore {
    private const val FILE = "consolu_edit_tabs"
    private const val PREFIX = "set.v1."
    /** fix43 (N-3): the same set's paths, most recently used first (beside the set, forgotten with it). */
    private const val RECENT = "recent.v1."

    private fun sp(ctx: Context) = ctx.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    /** [sessionId] = the editor's session: its host snapshot is the server these tabs were really open on. */
    fun save(ctx: Context, hostId: String, set: List<TabSet.Entry>, sessionId: String? = null) =
        put(ctx, hostId, set, emptyList(), sessionId, check = false, expect = null)

    /**
     * 1.0 fix43 (review-sec-vc41 SEC41-2): [save] for tabs whose text was opened on endpoint [expect] — kept only when the
     * endpoint [save] binds to (the [sessionId]'s host snapshot, else the saved entry) is still [expect]; otherwise (null,
     * or the entry was re-pointed meanwhile) nothing is kept. [recent] = the set's paths, most recently used first.
     */
    fun saveOn(ctx: Context, hostId: String, expect: String?, recent: List<String>, set: List<TabSet.Entry>, sessionId: String?) =
        put(ctx, hostId, set, recent, sessionId, check = true, expect = expect)

    /**
     * Returns how many entries were stored (0 = nothing kept: an empty set, or the binding moved). 1.2.31 C66-B2 (fix94,
     * rev-vc78 SHOULD-1): the editor's close log prints this — the tabs that really come back, not the tabs it was handed.
     */
    private fun put(ctx: Context, hostId: String, set: List<TabSet.Entry>, recent: List<String>, sessionId: String?,
                    check: Boolean, expect: String?): Int {
        val n = TabSet.normalize(set)
        val ep = if (n.isEmpty()) null else endpoint(ctx, hostId, sessionId)?.takeIf { !check || it == expect }
        val e = sp(ctx).edit()
        if (n.isEmpty() || ep == null) e.remove(PREFIX + hostId) else e.putString(PREFIX + hostId, TabSet.encodeFor(ep, n, System.currentTimeMillis()))
        val kept = n.map { it.path }.toSet()
        val r = recent.filter { it in kept }.distinct()
        if (n.isEmpty() || ep == null || r.isEmpty()) e.remove(RECENT + hostId)
        else e.putString(RECENT + hostId, org.json.JSONArray(r).toString())
        e.apply()
        return if (n.isEmpty() || ep == null) 0 else n.size
    }

    /**
     * fix43 (N-3): the kept set's paths, most recently used first (empty when none). Read it before [take] (which forgets
     * it with the set); it means nothing without the set [take] returns.
     */
    fun recentFor(ctx: Context, hostId: String): List<String> {
        val s = sp(ctx).getString(RECENT + hostId, null) ?: return emptyList()
        return try {
            val a = org.json.JSONArray(s)
            (0 until minOf(a.length(), TabSet.MAX)).mapNotNull { a.optString(it, "").takeIf { p -> p.startsWith("/") } }
        } catch (_: Exception) { emptyList() }
    }

    /**
     * The host's kept set (empty when none, damaged, older than [TabSet.MAX_AGE_MS] or kept for another endpoint — those
     * are forgotten here); a matching set stays kept. [sessionId] = the session the editor will open on, when known.
     */
    fun peek(ctx: Context, hostId: String, sessionId: String? = null): List<TabSet.Entry> {
        val p = sp(ctx)
        val s = p.getString(PREFIX + hostId, null) ?: return emptyList()
        val set = TabSet.decodeFor(s, System.currentTimeMillis(), endpoint(ctx, hostId, sessionId))
        if (set.isEmpty()) p.edit().remove(PREFIX + hostId).apply()
        if (set.isEmpty()) p.edit().remove(RECENT + hostId).apply() // fix43: its recency order goes with it
        return set
    }

    /** [peek] and forget: the set is offered back once. */
    fun take(ctx: Context, hostId: String, sessionId: String? = null): List<TabSet.Entry> {
        val s = peek(ctx, hostId, sessionId)
        forget(ctx, hostId)
        return s
    }

    fun forget(ctx: Context, hostId: String) {
        val p = sp(ctx)
        if (p.contains(PREFIX + hostId)) p.edit().remove(PREFIX + hostId).apply()
        if (p.contains(RECENT + hostId)) p.edit().remove(RECENT + hostId).apply() // fix43 (N-3)
    }

    /**
     * 1.0 fix43 (review-sec-vc41 SEC41-2): [endpoint] from the LIVE session [sessionId] only — the server a tab's text is
     * being opened on right now. Null when that session isn't in the registry (never the saved entry: a re-pointed entry
     * is not where the text came from). Jump hops are still looked up in the store (they have no session of their own).
     */
    internal fun liveEndpoint(ctx: Context, hostId: String, sessionId: String?): String? {
        if (sessionId == null) return null
        val live = (try {
            com.lulabs.consolu.ui.port.Backend.sessions(ctx).session(sessionId)?.host?.takeIf { it.id == hostId }
        } catch (_: Exception) { null }) ?: return null
        val hosts = try { com.lulabs.consolu.data.AppStores.get(ctx).hosts } catch (_: Exception) { null }
        val hop: (String) -> Host? = { id -> try { hosts?.get(id) } catch (_: Exception) { null } }
        return TabSet.endpoint(live.username, live.hostname, live.port, routeWords(live.route, hop))
    }

    /**
     * fix40 (SEC39-2): [TabSet.endpoint] of host [hostId] — the live session's Host snapshot when [sessionId] is that
     * host's session, else the saved entry; null (= nothing kept, nothing offered) when there is neither. The route adds
     * the Cloudflare Access hostname (never its credentials) or each jump hop's id and own endpoint.
     */
    internal fun endpoint(ctx: Context, hostId: String, sessionId: String?): String? {
        val hosts = try { com.lulabs.consolu.data.AppStores.get(ctx).hosts } catch (_: Exception) { null }
        val live = if (sessionId == null) null else try {
            com.lulabs.consolu.ui.port.Backend.sessions(ctx).session(sessionId)?.host?.takeIf { it.id == hostId }
        } catch (_: Exception) { null }
        val h = live ?: (try { hosts?.get(hostId) } catch (_: Exception) { null }) ?: return null
        val hop: (String) -> Host? = { id -> try { hosts?.get(id) } catch (_: Exception) { null } }
        return TabSet.endpoint(h.username, h.hostname, h.port, routeWords(h.route, hop))
    }

    private fun routeWords(r: Route, hop: (String) -> Host?): List<String> = when (r) {
        is Route.CloudflareAccess -> listOf("cf", r.accessHostname)
        is Route.Jump -> listOf("via") + r.via.flatMap { id ->
            val x = hop(id)
            if (x == null) listOf(id, "?")
            else listOf(id, x.username, x.hostname, x.port.toString()) +
                (x.route as? Route.CloudflareAccess)?.let { listOf("cf", it.accessHostname) }.orEmpty()
        }
        else -> emptyList() // Route.Direct: user, hostname and port say it all
    }
}

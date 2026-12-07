package com.lulabs.consolu.ui.common

import android.content.Context
import com.lulabs.consolu.service.SessionInfo
import com.lulabs.consolu.ui.hosts.HostStatus
import com.lulabs.consolu.ui.kit.Controls

/**
 * Last connect result per host (UI status dot on host cards: green = last connect worked, red = it failed, hollow =
 * the user's own stop or a sign-in nobody answered in time — fix5, see [HostStatus]).
 * Lane ui keeps it in its own prefs; only host ids + the result kind ("ok" / "err" / "cancelled" / "timeout" /
 * "stopped") are stored.
 */
object LastResults {
    private const val PREFS = "consolu_ui_last"

    fun record(ctx: Context, list: List<SessionInfo>) {
        val p = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val e = p.edit()
        var changed = false
        val hosts = com.lulabs.consolu.ui.port.Backend.stores(ctx).hosts
        for (s in list) {
            // 1.1 fix47 (fix43 R2): HostGoneGuard.isQuick (a real quick connect), not the "quick-" prefix alone.
            val id = s.host.id
            if (!com.lulabs.consolu.ui.sessions.SessionCardRules.recordsResult(id,
                    quick = com.lulabs.consolu.service.HostGoneGuard.isQuick(id),
                    saved = !id.startsWith(com.lulabs.consolu.ui.sessions.SessionCardRules.QUICK_PREFIX) || hosts.get(id) != null)) continue
            val v = HostStatus.outcome(s.state, s.failure, s.netCode, Fmt.usesServiceToken(s.host))?.let { HostStatus.stored(it) }
                ?: continue
            if (p.getString(s.host.id, null) != v) { e.putString(s.host.id, v); changed = true }
        }
        if (changed) e.apply()
    }

    fun forget(ctx: Context, hostId: String) {
        ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(hostId).apply()
    }

    /** Row status for [hostId]: live session state wins, else the last result, else null (never connected). */
    fun status(ctx: Context, hostId: String, live: SessionInfo?): HostStatus.Row? =
        HostStatus.row(live?.state, live?.failure, live?.netCode, live?.let { Fmt.usesServiceToken(it.host) } == true,
            ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(hostId, null))

    /** Dot for [hostId] (see [status]). */
    fun dot(ctx: Context, hostId: String, live: SessionInfo?): Controls.Dot? = status(ctx, hostId, live)?.let { dotOf(it) }

    fun dotOf(r: HostStatus.Row): Controls.Dot = when (r) {
        HostStatus.Row.OK -> Controls.Dot.OK
        HostStatus.Row.BUSY -> Controls.Dot.BUSY
        HostStatus.Row.FAILED -> Controls.Dot.ERR
        HostStatus.Row.CANCELLED, HostStatus.Row.TIMED_OUT, HostStatus.Row.STOPPED -> Controls.Dot.OFF
    }
}

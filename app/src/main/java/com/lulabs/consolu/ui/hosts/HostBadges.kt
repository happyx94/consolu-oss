package com.lulabs.consolu.ui.hosts

import android.content.Context
import android.widget.TextView
import com.lulabs.consolu.R
import com.lulabs.consolu.core.model.Host
import com.lulabs.consolu.core.model.Route
import com.lulabs.consolu.ui.kit.Controls

/**
 * Lane ui04-hosts (0.4): one route badge for the Hosts list, the hop picker and the Import preview, so the three routes
 * always differ by label + icon + colour (lane decision D3): Direct = info blue, Cloudflare = Access orange, Jump = accent.
 */
object HostBadges {
    fun route(ctx: Context, h: Host): TextView = when (h.route) {
        is Route.CloudflareAccess -> Controls.badge(ctx, ctx.getString(R.string.cl_route_cf), Controls.Tone.ACCESS, R.drawable.ic_cl_shield)
        is Route.Jump -> Controls.badge(ctx, ctx.getString(R.string.cl_route_jump), Controls.Tone.ACCENT, R.drawable.ic_cl_hop)
        else -> Controls.badge(ctx, ctx.getString(R.string.cl_route_direct), Controls.Tone.DIRECT)
    }

    /** Spoken route ("Cloudflare", "Jump via bastion", "Direct"); [hopName] resolves a hop id (null = skip it). */
    fun routeA11y(ctx: Context, h: Host, hopName: (String) -> String?): String = when (val r = h.route) {
        is Route.CloudflareAccess -> ctx.getString(R.string.cl_route_cf)
        is Route.Jump -> {
            val names = r.via.mapNotNull(hopName)
            if (names.isEmpty()) ctx.getString(R.string.cl_route_jump)
            else ctx.getString(R.string.p4h_route_jump_via_a11y, names.joinToString(ctx.getString(R.string.p4h_list_sep)))
        }
        else -> ctx.getString(R.string.cl_route_direct)
    }
}

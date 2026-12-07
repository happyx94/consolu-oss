package com.lulabs.consolu.ui.hosts

import android.content.Context
import android.widget.FrameLayout
import com.lulabs.consolu.R
import com.lulabs.consolu.core.model.Host
import com.lulabs.consolu.core.model.Route
import com.lulabs.consolu.ui.kit.Controls

/**
 * rc3-fix (UX review S13b): the host tile of mock 01 (the design mocks .t-home / .t-cloud), one place for
 * every screen. Cloudflare Access (the home-server route) = home icon on accent_soft (accent_text); Direct = server
 * icon on info_soft (info). Was swapped (Access = cloud on info_soft, Direct = server on accent_soft).
 */
object HostTiles {
    fun isAccess(h: Host): Boolean = h.route is Route.CloudflareAccess

    fun icon(h: Host): Int = if (isAccess(h)) R.drawable.ic_cl_home else R.drawable.ic_cl_server

    fun tile(ctx: Context, h: Host, sizeDp: Int = 44, radiusDp: Float = 14f, iconDp: Int = 22): FrameLayout =
        if (isAccess(h)) Controls.tile(ctx, R.drawable.ic_cl_home, R.color.cl_accent_text, R.color.cl_accent_soft, sizeDp, radiusDp, iconDp)
        else Controls.tile(ctx, R.drawable.ic_cl_server, R.color.cl_info, R.color.cl_info_soft, sizeDp, radiusDp, iconDp)
}

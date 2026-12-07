package com.lulabs.consolu.ui.glance

import android.app.Activity
import android.content.Context
import android.content.Intent

/*
 * Consolu 0.5 seam (C10, WORKSPACE_CONTRACT §8/W-12). Owner: lane glance05. Signature fixed (REQUEST to change).
 */
object GlanceLauncher {
    /**
     * The Glance tab for live session [sessionId] on host [hostId]: an open Glance screen comes to the front with its state
     * (REORDER_TO_FRONT + SINGLE_TOP, like FilesEntry.open), else a new one starts on top. Main thread; never blocks.
     */
    fun open(ctx: Context, sessionId: String, hostId: String) {
        val i = GlanceActivity.intent(ctx, sessionId, hostId)
        i.addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        if (ctx !is Activity) i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ctx.startActivity(i)
    }
}

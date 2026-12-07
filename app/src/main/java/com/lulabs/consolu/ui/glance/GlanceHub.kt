package com.lulabs.consolu.ui.glance

import android.content.Context
import com.lulabs.consolu.R
import com.lulabs.consolu.core.ws.LogSource
import com.lulabs.consolu.service.FailureCause
import com.lulabs.consolu.service.SessionState
import com.lulabs.consolu.ui.port.Backend

/**
 * Consolu 0.5 lane glance05: the process-wide Glance values (WORKSPACE_CONTRACT W-6). One [GlanceStore] for every
 * screen, so the Glance tab and the host cards share the one-exec-in-flight-per-session rule and each other's answers.
 * The exec goes through SessionManager.exec on the session's existing connection; on a session that isn't CONNECTED it
 * returns at once (the manager never dials, prompts or starts a reconnect for an exec). Main thread only.
 */
object GlanceHub {
    private var store: GlanceStore? = null
    /** Recent log sources per host (Logs card), memory only. */
    val recentLogs = RecentLogs()

    fun store(ctx: Context): GlanceStore {
        store?.let { return it }
        val sm = Backend.sessions(ctx.applicationContext)
        val s = GlanceStore({ System.currentTimeMillis() }, GlanceRunner { sid, cmd, done ->
            val info = sm.session(sid)
            if (info == null || info.state != SessionState.CONNECTED) {
                done(ExecResult.NotConnected(null)) // never asks the manager to do anything for a session that isn't up
                return@GlanceRunner
            }
            sm.exec(sid, cmd.command, cmd.timeoutMs, cmd.maxOutputBytes) { out, fail ->
                done(when {
                    out != null -> ExecResult.Output(out.stdoutText(), out.exitCode, out.timedOut, out.truncated)
                    fail != null && fail.reason == FailureCause.CONNECTION_DROPPED -> ExecResult.NotConnected(fail.message)
                    else -> ExecResult.Failed(fail?.message)
                })
            }
        })
        store = s
        return s
    }

    /** Drops values of sessions that no longer exist (called from the screens' session listeners). */
    fun prune(ctx: Context) {
        val s = store ?: return
        s.prune(Backend.sessions(ctx.applicationContext).sessions().map { it.id }.toSet())
    }

    /** The localised words for [HostLine] / [GlanceFmt] (raw templates, formatted with Locale.ROOT). */
    fun words(ctx: Context) = GlanceWords(
        load = ctx.getString(R.string.p5g_line_load), mem = ctx.getString(R.string.p5g_line_mem),
        disk = ctx.getString(R.string.p5g_line_disk), up = ctx.getString(R.string.p5g_line_up),
        sep = ctx.getString(R.string.p5g_line_sep), failed = ctx.getString(R.string.p5g_line_failed),
        diskFull = ctx.getString(R.string.p5g_line_disk_full), pct = ctx.getString(R.string.p5g_line_pct),
        days = ctx.getString(R.string.p5g_line_days), hours = ctx.getString(R.string.p5g_line_hours),
        mins = ctx.getString(R.string.p5g_line_mins), secs = ctx.getString(R.string.p5g_line_secs),
        dash = ctx.getString(R.string.p5g_dash),
    )

    fun why(ctx: Context, m: Missing?): String = ctx.getString(when (m) {
        Missing.FIRST_SAMPLE -> R.string.p5g_why_first
        Missing.CUT_OFF -> R.string.p5g_why_cut
        Missing.LOADING -> R.string.p5g_why_loading
        Missing.NOT_REPORTED, null -> R.string.p5g_why_not_reported
    })

    fun logLabel(ctx: Context, s: LogSource): String = when (s) {
        is LogSource.File -> if (s.sudo) ctx.getString(R.string.p5g_log_sudo, s.path) else s.path
        is LogSource.Journal -> s.unit?.let { ctx.getString(R.string.p5g_log_journal, it) } ?: ctx.getString(R.string.p5g_log_journal_all)
        is LogSource.Docker -> ctx.getString(R.string.p5g_log_docker, s.container)
    }
}

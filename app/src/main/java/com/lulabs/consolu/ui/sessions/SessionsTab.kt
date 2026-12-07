package com.lulabs.consolu.ui.sessions

import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ScrollView
import com.lulabs.consolu.R
import com.lulabs.consolu.core.model.Route
import com.lulabs.consolu.service.SessionInfo
import com.lulabs.consolu.service.SessionState
import com.lulabs.consolu.ui.MainActivity
import com.lulabs.consolu.ui.Tab
import com.lulabs.consolu.ui.common.Fmt
import com.lulabs.consolu.ui.common.LastResults
import com.lulabs.consolu.ui.hosts.HostColors
import com.lulabs.consolu.ui.hosts.HostStatus
import com.lulabs.consolu.ui.kit.BigHeader
import com.lulabs.consolu.ui.kit.CDialog
import com.lulabs.consolu.ui.kit.Controls
import com.lulabs.consolu.ui.kit.EmptyState
import com.lulabs.consolu.ui.kit.Haptics
import com.lulabs.consolu.ui.kit.LeadRow
import com.lulabs.consolu.ui.kit.SwipeRow
import com.lulabs.consolu.ui.kit.Type
import com.lulabs.consolu.ui.kit.Ui
import com.lulabs.consolu.ui.kit.Ui.MATCH
import com.lulabs.consolu.ui.kit.Ui.WRAP
import com.lulabs.consolu.ui.kit.Ui.dp
import com.lulabs.consolu.ui.kit.Ui.lp
import com.lulabs.consolu.ui.kit.Ui.m
import com.lulabs.consolu.ui.port.Backend
import com.lulabs.consolu.ui.workspace.ForwardCounts
/**
 * Sessions tab: every live session across hosts with its state (connecting / connected / reconnecting with the
 * next try / failed), tap = open the workspace, swipe either way = close (undo-free: closing is confirmed by the
 * gesture threshold + a snackbar; tmux keeps the server side alive), "Disconnect all" behind a confirm.
 */
class SessionsTab(main: MainActivity) : Tab(main) {
    private val act = main
    private val root = FrameLayout(act)
    private val scroll = ScrollView(act)
    private val col = Ui.vbox(act)
    private val header = BigHeader(act, act.getString(R.string.cl_sessions_title))
    private val listBox = Ui.vbox(act)
    private val allBtn = Controls.textButton(act, act.getString(R.string.cl_disconnect_all), R.color.cl_err, Type.BUTTON_SM) { disconnectAll() }
    private var ticker: Runnable? = null
    override val view: View get() = root

    init {
        // 1.0 fix45 (dev-emu-vc42 N-3): Disconnect all moves under the sub-line when beside the title it would cut it (「Ses…」).
        header.stackable(allBtn)
        header.actions.addView(Controls.iconButton(act, R.drawable.ic_cl_gear, act.getString(R.string.cl_settings), R.color.cl_text) { main.openSettings() })
        col.addView(header, lp(MATCH, WRAP))
        col.addView(listBox, lp(MATCH, WRAP))
        scroll.addView(col, Ui.flp(MATCH, WRAP))
        scroll.isFillViewport = true
        Ui.padForInsets(scroll, top = true, bottom = false) // S1 (review-ux-0.5): scrolled rows stop under the status bar
        root.addView(scroll, Ui.flp(MATCH, MATCH))
    }

    override fun onShown() { render(main.sessions()) }
    override fun onHidden() { stopTicker() }
    override fun onSessions(list: List<SessionInfo>) { if (root.visibility == View.VISIBLE) render(list) }
    override fun onResumeTab() { if (root.visibility == View.VISIBLE) render(main.sessions()) }
    override fun onReselect() { scroll.smoothScrollTo(0, 0) }
    override fun destroy() {
        stopTicker()
        try { Backend.sessions(act).forwards.removeListener(fwdWatch) } catch (_: RuntimeException) {}
    }

    /**
     * 1.0 fix44 (UX42-2 / SEC42-2): a forward that starts or stops listening changes a card (its badge; an ended shell's dot
     * and tile, EndedShell) without a session change — re-render on the forwards' own events too.
     */
    private val fwdWatch: (String) -> Unit = { _ -> root.post { if (root.visibility == View.VISIBLE) render(main.sessions()) } }

    init { try { Backend.sessions(act).forwards.addListener(fwdWatch) } catch (_: RuntimeException) {} }

    private fun shown(list: List<SessionInfo>) = list.filter { it.isLive || it.state == SessionState.FAILED }
        .sortedWith(compareBy<SessionInfo>({ it.state == SessionState.FAILED }, { -(it.connectedAtMs ?: it.startedAtMs) }))

    private fun render(all: List<SessionInfo>) {
        val list = shown(all)
        val live = list.count { it.isLive }
        // 1.1 fix47 (UX43-4): an ended shell isn't counted as an open session; it gets its own "· M shells ended" part.
        val (open, ended) = EndedShell.headerCounts(live, list.count { it.isLive && it.state == SessionState.CONNECTED && it.shellEnded })
        val parts = ArrayList<String>(2)
        if (open > 0) parts.add(Fmt.plural(act, R.plurals.cl_sessions_open, open, open))
        if (ended > 0) parts.add(Fmt.plural(act, R.plurals.p10x_notif_title_some_ended, ended, ended))
        header.sub(if (parts.isEmpty()) null else parts.joinToString(act.getString(R.string.cl_sep)))
        allBtn.visibility = if (live > 1) View.VISIBLE else View.GONE
        listBox.removeAllViews()
        if (list.isEmpty()) {
            val es = EmptyState(act).set(R.drawable.ic_cl_sessions, act.getString(R.string.cl_sessions_empty_title),
                act.getString(R.string.cl_sessions_empty_body), R.color.cl_muted, R.color.cl_surface2)
            es.action(Controls.ghost(act, act.getString(R.string.cl_sessions_go_hosts), R.drawable.ic_cl_server) { main.goTo(0) })
            val wrap = FrameLayout(act); wrap.addView(es, Ui.flp(MATCH, WRAP, Gravity.CENTER_HORIZONTAL)) // BUG-01: MATCH (see HostsTab.firstRun)
            listBox.addView(wrap, lp(MATCH, WRAP).m(act, 0, 24, 0, 0))
            stopTicker(); return
        }
        listBox.addView(Ui.space(act, 0, 6))
        for (s in list) listBox.addView(row(s), Controls.cardLp(act))
        listBox.addView(Ui.text(act, act.getString(R.string.cl_ws_kept_alive), Type.CAPTION, R.color.cl_muted).apply {
            gravity = Gravity.CENTER
            // fix41 A1-22 (NIT): balanced lines, so zh 「…仍會繼續執|行」 no longer leaves 「行」 alone on the last line
            breakStrategy = android.text.Layout.BREAK_STRATEGY_BALANCED
        }, lp(MATCH, WRAP).m(act, 24, 6, 24, 28))
        // "next try in 12 s" / "for 3 min" stay current while the tab is visible.
        if (ticker == null) {
            ticker = object : Runnable { override fun run() { render(main.sessions()) } }
            root.postDelayed(ticker, TICK_MS)
        } else { root.removeCallbacks(ticker); root.postDelayed(ticker, TICK_MS) }
    }

    private fun stopTicker() { ticker?.let { root.removeCallbacks(it) }; ticker = null }

    private fun row(s: SessionInfo): View {
        val card = Controls.card(act)
        val r = Ui.hbox(act).apply { gravity = Gravity.CENTER_VERTICAL }
        Ui.pad(r, 14, 12, 6, 12)
        // fix6: the same status as the host's Hosts row (HostStatus, fix5): the user's own stop or an unanswered sign-in
        // is neutral (hollow dot, muted tile + caption, live wording), only a real failure is red.
        val status = HostStatus.session(s.state, s.failure, s.netCode, Fmt.usesServiceToken(s.host))
        val neutral = status != null && HostStatus.neutral(status)
        // 0.4 (ui04-power): "2 forwards on" while any of this session's port forwards is listening.
        val fwdOn = if (s.state == SessionState.CONNECTED) ForwardCounts.listening(Backend.sessions(act), s.id) else 0
        // 1.0 fix44 (UX42-2 / SEC42-2): an ended shell (connection kept by Files / a forward) — muted tile + caption, OFF dot
        // only when no forward listens; a listening one keeps its badge and a lit dot (EndedShell).
        val look = EndedShell.look(s.state == SessionState.CONNECTED, s.shellEnded, fwdOn)
        val (fg, bg) = when {
            look == EndedShell.Look.ENDED -> R.color.cl_muted to R.color.cl_surface2 // as a neutral card: nothing runs
            look == EndedShell.Look.FORWARDING -> R.color.cl_tile_accent to R.color.cl_tile_term
            s.state == SessionState.CONNECTED -> R.color.cl_tile_ok to R.color.cl_tile_term
            neutral -> R.color.cl_muted to R.color.cl_surface2 // the workspace's cancelled card tile (coverCancelled)
            s.state == SessionState.FAILED -> R.color.cl_err to R.color.cl_err_soft
            else -> R.color.cl_tile_accent to R.color.cl_tile_term
        }
        r.addView(Controls.tile(act, R.drawable.ic_cl_terminal, fg, bg), lp(dp(act, 44), dp(act, 44)))
        val t = Ui.vbox(act)
        val nameRow = LeadRow(act)
        // ux-0.4 S5 (ux04fix): host colour pill before the name as the name's start drawable (LeadRow needs the name
        // TextView first so it can ellipsize); app theme tokens; TalkBack hears the colour name (content description).
        val nameV = Ui.oneLine(Ui.text(act, s.host.displayName, Type.CARD_TITLE))
        s.host.color?.let { hc ->
            nameV.setCompoundDrawablesRelative(HostColors.pillDrawable(act, HostColors.res(hc)), null, null, null)
            nameV.compoundDrawablePadding = dp(act, 8)
        }
        nameRow.addView(nameV, lp(WRAP, WRAP))
        nameRow.addView(Controls.StatusDot(act).apply {
            set(if (EndedShell.dotOff(look)) Controls.Dot.OFF else status?.let { LastResults.dotOf(it) } ?: Controls.Dot.BUSY)
        }, lp(WRAP, WRAP).m(act, 6, 0, 0, 0))
        t.addView(nameRow, lp(MATCH, WRAP))
        val line = stateLine(s)
        // 1.0 fix42 (UX40-2): at the huge text sizes a failed card's reason gets two lines (↻ / ✕ leave it ~160 dp at 360 dp
        // / 2.0×), as GlanceActivity / WorkspaceActivity do; the full reason stays in the card's label.
        t.addView(Ui.oneLine(Ui.text(act, line, Type.CAPTION, when {
            EndedShell.muted(look) -> R.color.cl_muted // fix44: an ended shell isn't "ok" green
            s.state == SessionState.CONNECTED -> R.color.cl_ok; neutral -> R.color.cl_muted
            s.state == SessionState.FAILED -> R.color.cl_err; else -> R.color.cl_muted })).apply { if (Ui.hugeText(act)) maxLines = 2 },
            lp(MATCH, WRAP).m(act, 0, 2, 0, 0))
        val badges = com.lulabs.consolu.ui.kit.FlowRow(act, 6, 6) // 1.0 home10 (P-1): wraps (route · tmux · forwards) at 2.0× / 360 dp, was an hbox that clipped
        val cf = s.host.route is Route.CloudflareAccess
        // 0.4 (ui04-power): a Jump route reads "Jump" (Fmt.routeLabel), not "Direct".
        val routeText = if (s.host.route is Route.Jump) Fmt.routeLabel(act, s.host.route, short = true)
            else act.getString(if (cf) R.string.cl_route_cf else R.string.cl_route_direct)
        badges.addView(Controls.badge(act, routeText,
            if (cf) Controls.Tone.ACCESS else Controls.Tone.DIRECT, if (cf) R.drawable.ic_cl_shield else 0)) // mock 01 shield (S13c)
        if (s.tmux) badges.addView(Controls.badge(act, act.getString(R.string.cl_badge_tmux), Controls.Tone.OK))
        val fwdText = if (EndedShell.showForwards(look, fwdOn)) Fmt.plural(act, R.plurals.p4p_fwd_on_badge, fwdOn, fwdOn) else null
        if (fwdText != null) badges.addView(Controls.badge(act, fwdText, Controls.Tone.INFO, R.drawable.ic_p4p_forward))
        t.addView(badges, lp(MATCH, WRAP).m(act, 0, 7, 0, 0))
        r.addView(t, lp(0, WRAP, 1f).m(act, 12, 0, 4, 0))
        val failed = s.state == SessionState.FAILED
        // 1.0 fix41 (A1-18, MUST): a card whose host was deleted never connects; failed cards get a visible, labelled ✕
        // next to ↻ (removal was swipe-only). [goneNow] re-reads the store at the tap (a render can be up to 5 s old).
        val gone = goneNow(s)
        for (b in SessionCardRules.buttons(failed, gone)) r.addView(when (b) {
            SessionCardRules.Btn.RETRY -> Controls.iconButton(act, R.drawable.ic_cl_refresh, act.getString(R.string.cl_reconnect), R.color.cl_muted) {
                Haptics.tap(it); if (goneNow(s)) removeGone(s) else main.flow.retry(s)
            }
            SessionCardRules.Btn.REMOVE -> Controls.iconButton(act, R.drawable.ic_cl_x,
                act.getString(R.string.p10x_session_remove_a11y, s.host.displayName), R.color.cl_muted) { removeOrClose(s, failed) }
            SessionCardRules.Btn.CLOSE -> Controls.iconButton(act, R.drawable.ic_cl_x, act.getString(R.string.cl_ws_close_session), R.color.cl_muted) { close(s) }
        }, lp(dp(act, 48), dp(act, 48)))
        card.addView(r, lp(MATCH, WRAP))
        card.background = Ui.ripple(act, card.background, Ui.R_CARD, neutral = true)
        card.isClickable = true; card.isFocusable = true
        card.setOnClickListener {
            Haptics.tap(it)
            when (SessionCardRules.tap(failed, goneNow(s))) {
                SessionCardRules.Tap.REMOVE_GONE -> removeGone(s)
                SessionCardRules.Tap.RETRY -> main.flow.retry(s)
                SessionCardRules.Tap.OPEN -> main.flow.openWorkspace(s.id)
            }
        }
        card.contentDescription = listOfNotNull(s.host.displayName, HostColors.a11yName(act, s.host.color), line,
            routeText, if (s.tmux) act.getString(R.string.cl_badge_tmux) else null,
            if (fwdOn > 0) Fmt.plural(act, R.plurals.p4p_fwd_on_a11y, fwdOn, fwdOn) else null)
            .joinToString(com.lulabs.consolu.ui.common.A11y.sep(act)) // 1.0 home10: zh 「，」 (cl_a11y_join), not an ASCII ", "
        Ui.quiet(t)
        // fix42 (UX40-3): a failed card whose host is gone has one verb — remove it (its ✕ and click say so); no "Close session".
        Ui.a11yActions(card, click = if (failed && gone) act.getString(R.string.p10x_session_remove_a11y, s.host.displayName)
            else act.getString(if (failed) R.string.cl_reconnect else R.string.cl_open_session),
            custom = if (failed && gone) emptyList() else listOf(act.getString(R.string.cl_ws_close_session) to { close(s) }))
        val sw = SwipeRow(act, card)
        sw.radiusDp = Ui.R_CARD
        val a = SwipeRow.Action(R.drawable.ic_cl_x, act.getString(R.string.cl_session_swipe_close), R.color.cl_err, R.color.cl_err_soft) { removeOrClose(s, failed) }
        sw.right = a; sw.left = a
        return sw
    }

    private fun stateLine(s: SessionInfo): String {
        val now = System.currentTimeMillis()
        return when (s.state) {
            SessionState.CONNECTED -> if (s.shellEnded) act.getString(R.string.cl_ws_ended) else { // fix43 (N-4): ended, not "Connected"
                val since = s.connectedAtMs
                val base = if (s.tmux) act.getString(R.string.cl_join_dot, act.getString(R.string.cl_state_connected), act.getString(R.string.cl_badge_tmux))
                    else act.getString(R.string.cl_state_connected)
                if (since != null) act.getString(R.string.cl_join_dot, base, act.getString(R.string.cl_session_for, Fmt.span(act, now - since))) else base
            }
            SessionState.RECONNECTING -> {
                val next = s.nextRetryAtMs
                if (next == null) act.getString(R.string.cl_reconnect_wait_net)
                else act.getString(R.string.cl_reconnect_in, Fmt.span(act, (next - now).coerceAtLeast(0)))
            }
            SessionState.FAILED -> when (HostStatus.session(s.state, s.failure, s.netCode, Fmt.usesServiceToken(s.host))) {
                // fix6: the Hosts row's neutral words, live (not 「上次…」): what just happened to this listed session.
                HostStatus.Row.CANCELLED -> act.getString(R.string.term_cancelled_title)       // 已取消登入
                HostStatus.Row.TIMED_OUT -> act.getString(R.string.term_prompt_timeout_title)  // 登入逾時
                HostStatus.Row.STOPPED -> act.getString(R.string.cl_session_stopped)           // 已取消連線
                else -> Fmt.error(act, s.failure, s.host, s.netCode, s.hop).title // 0.4: names the failing jump hop
            }
            else -> Fmt.stateLabel(act, s)
        }
    }

    /** fix41 A1-18: [s]'s host was deleted (not a quick connect, no longer in the hosts store). */
    private fun goneNow(s: SessionInfo): Boolean =
        SessionCardRules.hostGone(s.host.id, Backend.stores(act).hosts.get(s.host.id) != null,
            quick = com.lulabs.consolu.service.HostGoneGuard.isQuick(s.host.id)) // fix43 SEC41-1: a real quick connect only

    /**
     * fix43 (review-ux-vc41 UX41-1): the ✕ / a swipe on a failed card whose host is gone removes it as its tap does (the
     * "…was deleted" snack, [removeGone]); any other card closes as before (no question: a swipe / ✕ is the choice).
     */
    private fun removeOrClose(s: SessionInfo, failed: Boolean) {
        when (SessionCardRules.remove(failed, goneNow(s))) {
            SessionCardRules.Remove.REMOVE_GONE -> removeGone(s)
            SessionCardRules.Remove.CLOSE -> close(s, confirm = false)
        }
    }

    /** fix41 A1-18: a tap on a failed card whose host is gone removes it and says why — it never reconnects. */
    private fun removeGone(s: SessionInfo) {
        com.lulabs.consolu.service.HostGoneGuard.firstNotice(s.id) // fix43 UX41-2: this snack is the session's one notice
        main.sessionManager().close(s.id)
        Haptics.confirm(root)
        act.stage.snack(act.getString(R.string.p10x_session_host_gone, s.host.displayName))
    }

    private fun close(s: SessionInfo, confirm: Boolean = true) {
        val sm = main.sessionManager()
        val doIt = {
            com.lulabs.consolu.service.HostGoneGuard.firstNotice(s.id) // fix43 UX41-2: the user's own close, never "…was deleted"
            sm.close(s.id)
            Haptics.confirm(root)
            act.stage.snack(act.getString(R.string.cl_session_closed, s.host.displayName))
        }
        if (!confirm || s.state == SessionState.FAILED || !main.confirmOnExit()) { doIt(); return }
        CDialog.confirm(act.stage, act.getString(R.string.cl_ws_close_title, s.host.displayName), act.getString(R.string.cl_ws_close_body),
            act.getString(R.string.cl_ws_close_yes), destructive = true) { doIt() }
    }

    private fun disconnectAll() {
        val n = main.sessions().count { it.isLive }
        CDialog.confirm(act.stage, act.getString(R.string.cl_disconnect_all_title),
            Fmt.plural(act, R.plurals.cl_disconnect_all_body, n, n), act.getString(R.string.cl_disconnect_all), destructive = true) {
            main.sessionManager().closeAll()
            Haptics.confirm(root)
        }
    }

    companion object { private const val TICK_MS = 5_000L }
}

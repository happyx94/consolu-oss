package com.lulabs.consolu.ui.forwards

import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.ScrollView
import android.widget.TextView
import com.lulabs.consolu.R
import com.lulabs.consolu.core.fwd.ForwardState
import com.lulabs.consolu.core.fwd.ForwardStatus
import com.lulabs.consolu.core.model.ForwardKind
import com.lulabs.consolu.core.model.ForwardSpec
import com.lulabs.consolu.core.model.Host
import com.lulabs.consolu.data.StoreListener
import com.lulabs.consolu.service.HostGoneGuard
import com.lulabs.consolu.service.SessionInfo
import com.lulabs.consolu.service.SessionListener
import com.lulabs.consolu.ui.MainActivity
import com.lulabs.consolu.ui.common.BaseActivity
import com.lulabs.consolu.ui.common.Fmt
import com.lulabs.consolu.ui.common.ThemeApply
import com.lulabs.consolu.ui.files.FilesActivity
import com.lulabs.consolu.ui.files.model.Names
import com.lulabs.consolu.ui.forwards.ForwardListRules.Control
import com.lulabs.consolu.ui.forwards.ForwardListRules.Err
import com.lulabs.consolu.ui.forwards.ForwardListRules.Group
import com.lulabs.consolu.ui.forwards.ForwardListRules.Kind
import com.lulabs.consolu.ui.forwards.ForwardListRules.Link
import com.lulabs.consolu.ui.forwards.ForwardListRules.Row
import com.lulabs.consolu.ui.forwards.ForwardListRules.State
import com.lulabs.consolu.ui.hosts.HostColors
import com.lulabs.consolu.ui.hosts.HostEditActivity
import com.lulabs.consolu.ui.hosts.OpenGuard
import com.lulabs.consolu.ui.kit.AppBar
import com.lulabs.consolu.ui.kit.CSwitch
import com.lulabs.consolu.ui.kit.Controls
import com.lulabs.consolu.ui.kit.EmptyState
import com.lulabs.consolu.ui.kit.FlowRow
import com.lulabs.consolu.ui.kit.Haptics
import com.lulabs.consolu.ui.kit.StackRow
import com.lulabs.consolu.ui.kit.Type
import com.lulabs.consolu.ui.kit.Ui
import com.lulabs.consolu.ui.kit.Ui.MATCH
import com.lulabs.consolu.ui.kit.Ui.WRAP
import com.lulabs.consolu.ui.kit.Ui.dp
import com.lulabs.consolu.ui.kit.Ui.lp
import com.lulabs.consolu.ui.kit.Ui.m
import com.lulabs.consolu.ui.port.Backend
import com.lulabs.consolu.ui.workspace.WorkspaceActivity

/**
 * Lu Labs (Consolu 1.1, lane fwd11 — UX10-12 remainder, Termius-style global list): Settings › Port forwards. Every saved
 * forward of every host, one card per host: colour pill + name (Names.visible), the session's state and 「Connect」 when it
 * isn't connected; per forward a Local / SOCKS badge, "127.0.0.1:8080 → db:5432", its label, live state (On + connections,
 * Off, Didn't start + why) and a switch while the host is connected. Tap a forward → that host's editor at Port forwards.
 *
 * Rules: [ForwardListRules] (pure, JVM-tested). Server safety (W-2..W-5): nothing here starts a forward or connects by
 * itself; the switch calls ForwardControl.start / stop with the SAVED spec (ForwardsSheet's paths) after re-checking, at tap
 * time, that the session is CONNECTED and the host saved and not held (HostGoneGuard); 「Connect」 is BaseActivity.flow.connect
 * (the normal connect flow, prompts and all). Live: ForwardControl / session / host-store listeners re-render only when
 * [ForwardListRules.signature] changes; a 1 s tick updates connection counts in place (TalkBack focus stays).
 * No live regions: the per-second stats would chatter, and rows are rebuilt on a state change (a rebuilt view never
 * announces); the switch's own checked state + the row's joined description carry the result.
 * 1.1 fix48b (review-ux-vc45 UX45-2): a rebuild puts TalkBack focus back on the view that had it (same host / forward /
 * switch, [ForwardListRules.refocus]), and the switch carries its state (On / Starting… / Didn't start) as stateDescription,
 * so flipping a switch no longer drops the user at the top of the screen.
 */
class ForwardListActivity : BaseActivity() {
    private val col by lazy { com.lulabs.consolu.ui.vault.MaxWidthColumn(this) }
    private val list by lazy { Ui.vbox(this) }
    private val ui = Handler(Looper.getMainLooper())
    private var sig: String? = null
    private var started = false
    private var renderPosted = false
    /** "sessionId/specId" → the state line's stats text of an ON forward (tick-updated). */
    private val statsViews = HashMap<String, TextView>()
    /** fix48b (SEC45-9): each live session's forward statuses, read once per render in [snapshot] (rows reuse it). */
    private var statusCache: Map<String, List<ForwardStatus>> = emptyMap()
    /** fix48b (UX45-2): tag of the view TalkBack focus is on (set by [trackFocus]'s delegate), tags of the current views. */
    private var a11yTag: String? = null
    private var rebuilding = false
    private val tags = HashSet<String>()

    private val stores by lazy { Backend.stores(this) }
    private val sm by lazy { Backend.sessions(this) }

    private val fwdListener: (String) -> Unit = { _ -> scheduleRender() }
    private val sessListener = object : SessionListener {
        override fun onSessionsChanged(sessions: List<SessionInfo>) = scheduleRender()
    }
    private val hostListener = StoreListener { scheduleRender() }

    private val tick = object : Runnable {
        override fun run() {
            if (!started) return
            updateStats()
            ui.postDelayed(this, TICK_MS)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        ThemeApply.apply(this)
        super.onCreate(savedInstanceState)
        val root = Ui.vbox(this)
        val bar = AppBar(this).nav(R.drawable.ic_cl_back, getString(R.string.cl_back)) { finish() }
            .title(getString(R.string.p4p_fwd_title))
        Ui.padForInsets(bar, top = true, bottom = false)
        root.addView(bar, lp(MATCH, WRAP))
        val scroll = ScrollView(this)
        scroll.isFillViewport = true
        scroll.overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
        col.addView(list, lp(MATCH, WRAP))
        col.addView(Ui.space(this, 0, 20))
        scroll.addView(col, com.lulabs.consolu.ui.vault.MaxWidthColumn.lpInScroll())
        Ui.padForInsets(col, top = false, bottom = true)
        root.addView(scroll, lp(MATCH, 0, 1f))
        stage.setContent(root)
    }

    override fun onStart() {
        super.onStart()
        started = true
        try { sm.forwards.addListener(fwdListener) } catch (_: RuntimeException) {}
        try { sm.addListener(sessListener) } catch (_: RuntimeException) {}
        try { stores.hosts.addListener(hostListener) } catch (_: RuntimeException) {}
        render(force = true)
        ui.removeCallbacks(tick)
        ui.postDelayed(tick, TICK_MS)
    }

    override fun onStop() {
        started = false
        ui.removeCallbacks(tick)
        try { sm.forwards.removeListener(fwdListener) } catch (_: RuntimeException) {}
        try { sm.removeListener(sessListener) } catch (_: RuntimeException) {}
        try { stores.hosts.removeListener(hostListener) } catch (_: RuntimeException) {}
        super.onStop()
    }

    // --------------------------------------------------------------------------------------------- state

    private fun scheduleRender() {
        if (renderPosted) return
        renderPosted = true
        ui.post { renderPosted = false; if (started && !isDestroyed) render(force = false) }
    }

    private fun liveSessions(): List<SessionInfo> = try { sm.sessions().filter { it.isLive } } catch (_: RuntimeException) { emptyList() }

    private fun statuses(sessionId: String): List<ForwardStatus> = try { sm.forwards.list(sessionId) } catch (_: RuntimeException) { emptyList() }

    private fun snapshot(): Triple<List<Host>, List<Group>, ForwardListRules.Empty?> {
        val hosts = try { stores.hosts.sorted() } catch (_: RuntimeException) { emptyList() }
        val sessions = liveSessions().map { ForwardListRules.Sess(it.id, it.host, ForwardListRules.linkOf(it.state.name)) }
        val cache = sessions.associate { s -> s.id to statuses(s.id) }
        statusCache = cache
        val lives = sessions.associate { s ->
            s.id to cache.getValue(s.id).map { st ->
                ForwardListRules.Live(st.spec.id, st.spec, ForwardListRules.stateOf(st.state.name), st.errorCode, st.lastError)
            }
        }
        val groups = ForwardListRules.groups(hosts, sessions, lives) { HostGoneGuard.isHeld(it) }
        return Triple(hosts, groups, ForwardListRules.empty(hosts.size, groups))
    }

    /** The host's live link now (fresh, for tap-time checks). */
    private fun linkNow(hostId: String): Pair<Link, String?> {
        val s = ForwardListRules.pickSessions(liveSessions().map { ForwardListRules.Sess(it.id, it.host, ForwardListRules.linkOf(it.state.name)) })[hostId]
        return (s?.link ?: Link.NONE) to s?.id
    }

    private fun render(force: Boolean) {
        val (_, groups, empty) = snapshot()
        val s = ForwardListRules.signature(groups, empty)
        if (!force && s == sig) { updateStats(); return }
        sig = s
        val focusWas = a11yTag // fix48b (UX45-2): read before the views go (their focus-cleared event must not wipe it)
        rebuilding = true
        try { list.removeAllViews() } finally { rebuilding = false }
        statsViews.clear(); tags.clear()
        if (empty != null) { list.addView(emptyView(empty), lp(MATCH, WRAP).m(this, 0, 12, 0, 0)); return }
        list.addView(Ui.text(this, getString(R.string.p11f_intro), Type.BODY_SM, R.color.cl_muted).apply { setLineSpacing(0f, 1.25f) },
            lp(MATCH, WRAP).m(this, 22, 4, 22, 10))
        for (g in groups) list.addView(groupCard(g), Controls.cardLp(this, 0, 12))
        // P-3: any app on the phone can use an open forward.
        val note = Ui.hbox(this).apply { gravity = Gravity.TOP }
        note.addView(Ui.image(this, R.drawable.ic_cl_info, R.color.cl_muted, 16), lp(dp(this, 16), dp(this, 16)).m(this, 0, 2, 8, 0))
        note.addView(Ui.text(this, getString(R.string.p4p_fwd_note), Type.CAPTION, R.color.cl_muted).apply { setLineSpacing(0f, 1.2f) }, lp(0, WRAP, 1f))
        list.addView(note, lp(MATCH, WRAP).m(this, 24, 4, 24, 8))
        updateStats()
        if (focusWas != null) list.post {
            if (isDestroyed) return@post
            ForwardListRules.refocus(focusWas, tags)?.let { t ->
                list.findViewWithTag<View>(t)?.performAccessibilityAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null)
            }
        }
    }

    /**
     * fix48b (UX45-2): tags [v] and follows TalkBack focus on it; [editLabel] = the row's spoken click action ("Edit …"),
     * which the same delegate adds.
     */
    private fun trackFocus(v: View, tag: String, editLabel: String? = null) {
        v.tag = tag
        tags.add(tag)
        v.accessibilityDelegate = object : View.AccessibilityDelegate() {
            override fun sendAccessibilityEvent(host: View, eventType: Int) {
                when (eventType) {
                    android.view.accessibility.AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED -> a11yTag = tag
                    android.view.accessibility.AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUS_CLEARED ->
                        if (!rebuilding && a11yTag == tag) a11yTag = null
                }
                super.sendAccessibilityEvent(host, eventType)
            }

            override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                if (editLabel != null) info.addAction(AccessibilityNodeInfo.AccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, editLabel))
            }
        }
    }

    private fun updateStats() {
        if (statsViews.isEmpty()) return
        val bySession = HashMap<String, Map<String, ForwardStatus>>()
        for ((key, v) in statsViews) {
            val sid = key.substringBefore('/'); val id = key.substringAfter('/')
            val st = bySession.getOrPut(sid) { statuses(sid).associateBy { it.spec.id } }[id] ?: continue
            if (st.state == ForwardState.LISTENING) { val t = statsText(st); if (v.text.toString() != t) v.text = t }
        }
    }

    // --------------------------------------------------------------------------------------------- views

    private fun emptyView(e: ForwardListRules.Empty): View {
        val es = EmptyState(this)
        if (e == ForwardListRules.Empty.NO_HOSTS) es.set(R.drawable.ic_p4p_forward, getString(R.string.p11f_empty_hosts_title), getString(R.string.p11f_empty_hosts_body))
        else es.set(R.drawable.ic_p4p_forward, getString(R.string.p4p_fwd_empty_title), getString(R.string.p11f_empty_body))
        // fix48b (UX45-12c): no forwards and exactly one saved host → straight to its editor's Port forwards section
        // (ForwardsSheet's 「Edit port forwards for …」), else Hosts. fix49 (review-ux-vc45b UX45B-6): the pill says only
        // 「Edit port forwards」 (a long host name broke mid-token in a 3-line pill at Largest); the name stays in its spoken label.
        val only = try { stores.hosts.sorted().singleOrNull() } catch (_: RuntimeException) { null }
        if (ForwardListRules.emptyAction(e, if (only != null) 1 else 2) == ForwardListRules.EmptyAction.EDIT_HOST && only != null) {
            es.action(Controls.primary(this, getString(R.string.p11f_fwd_edit)) { v ->
                Haptics.tap(v)
                if (OpenGuard.idle(stage) && OpenGuard.launch(HostEditActivity::class.java)) {
                    startActivity(HostEditActivity.intent(this, only.id, focus = HostEditActivity.FOCUS_FORWARDS))
                }
            }.apply { contentDescription = getString(R.string.p10s_fwd_edit_host, hostName(only)) })
        } else es.action(Controls.primary(this, getString(R.string.p11f_go_hosts)) { v -> Haptics.tap(v); goHosts() })
        val wrap = FrameLayout(this)
        wrap.addView(es, Ui.flp(MATCH, WRAP, Gravity.CENTER_HORIZONTAL))
        return wrap
    }

    private fun goHosts() {
        startActivity(Intent(this, MainActivity::class.java).putExtra(FilesActivity.EXTRA_SHOW_HOSTS, true)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        finish()
    }

    private fun hostName(h: Host): String = Names.visible(h.displayName)

    private fun linkText(g: Group): String = when {
        (g.kind == Kind.HELD || g.held) -> getString(R.string.p11f_link_held)
        g.kind == Kind.UNSAVED -> getString(R.string.p11f_link_unsaved)
        g.link == Link.LIVE -> if (g.onCount > 0) getString(R.string.p11f_link_live_on, g.onCount) else getString(R.string.p11f_link_live)
        g.link == Link.CONNECTING -> getString(R.string.p11f_link_connecting)
        g.link == Link.RECONNECTING -> getString(R.string.p11f_link_reconnecting)
        else -> getString(R.string.p11f_link_none)
    }

    private fun groupCard(g: Group): View {
        val card = Controls.card(this)
        val head = StackRow(this)
        Ui.pad(head, 16, 12, 8, 10)
        g.host.color?.let { c -> head.addView(HostColors.pill(this, HostColors.res(c), 4, 18), lp(dp(this, 4), dp(this, 18)).m(this, 0, 0, 12, 0)) }
        val texts = Ui.vbox(this)
        val title = Ui.text(this, hostName(g.host), Type.CARD_TITLE).apply {
            maxLines = 2; ellipsize = TextUtils.TruncateAt.END; isAccessibilityHeading = true
        }
        // fix49 (UX45B-4): the header tag sits on the title (the heading TalkBack focuses), not the StackRow around it
        trackFocus(title, ForwardListRules.headTag(g.hostId))
        texts.addView(title, lp(MATCH, WRAP))
        val statusRow = Ui.hbox(this).apply { gravity = Gravity.CENTER_VERTICAL }
        val dot = Controls.StatusDot(this)
        dot.set(when {
            (g.kind == Kind.HELD || g.held) -> Controls.Dot.ERR
            g.link == Link.LIVE -> Controls.Dot.OK
            g.link == Link.CONNECTING || g.link == Link.RECONNECTING -> Controls.Dot.BUSY
            else -> Controls.Dot.OFF
        })
        statusRow.addView(dot, lp(WRAP, WRAP).m(this, 0, 0, 6, 0))
        val linkV = Ui.text(this, linkText(g), Type.BODY_SM, if ((g.kind == Kind.HELD || g.held)) R.color.cl_err else R.color.cl_muted)
        statusRow.addView(linkV, lp(0, WRAP, 1f))
        texts.addView(statusRow, lp(MATCH, WRAP).m(this, 0, 3, 0, 0))
        head.addView(texts, lp(0, WRAP, 1f).m(this, 0, 0, 4, 0))
        head.texts(texts, title, linkV)
        if (g.canConnect) {
            val btn = Controls.textButton(this, getString(R.string.p11f_connect), R.color.cl_accent_text, Type.BUTTON_SM) { v -> connect(g.hostId, v) }
            btn.contentDescription = getString(R.string.p11f_connect_a11y, hostName(g.host))
            trackFocus(btn, ForwardListRules.headTag(g.hostId) + "/connect")
            head.stackable(btn)
        }
        card.addView(head, lp(MATCH, WRAP))
        for (r in g.rows) {
            card.addView(Ui.divider(this, 16, 0))
            card.addView(rowView(g, r), lp(MATCH, WRAP))
        }
        return card
    }

    private fun kindLabel(s: ForwardSpec): String = getString(if (s.kind == ForwardKind.LOCAL) R.string.p11f_kind_local else R.string.p11f_kind_socks)

    /**
     * fix48b (UX45-4): the host editor's spoken form ("Local forward, phone port 8080 to db port 5432" / "Dynamic SOCKS
     * forward, phone port 1080"; server text through Names.visible) — the row, its switch and its edit action say this.
     */
    private fun spokenLine(s: ForwardSpec): String {
        val sp = ForwardListRules.spoken(s, Names::visible)
        return if (sp.local) getString(R.string.p4h_fwd_a11y_local, *sp.args.toTypedArray())
        else getString(R.string.p4h_fwd_a11y_socks, *sp.args.toTypedArray())
    }

    private fun stateLabel(st: State): String = getString(when (st) {
        State.ON -> R.string.p4p_fwd_state_on
        State.STARTING -> R.string.p4p_fwd_state_starting
        State.FAILED -> R.string.p4p_fwd_state_failed
        State.OFF -> R.string.p4p_fwd_state_off
    })

    private fun errText(r: Row): String {
        val p = r.spec.bindPort
        return when (r.err) {
            Err.IN_USE -> getString(R.string.p4p_fwd_err_in_use, p)
            Err.DENIED -> getString(R.string.p4p_fwd_err_denied, p)
            Err.ENDED -> getString(R.string.p4p_fwd_err_ended)
            Err.OPEN -> getString(R.string.p4p_fwd_err_open, ForwardListRules.dest(r.spec, Names::visible))
            Err.BAD_SPEC -> getString(R.string.p4p_fwd_err_bad_spec)
            Err.STOPPED -> getString(R.string.p4p_fwd_err_stopped)
            Err.OTHER, null -> r.lastError?.let { getString(R.string.p4p_fwd_err_other, it) } ?: getString(R.string.p4p_fwd_err_unknown)
        }
    }

    private fun errTextOf(st: ForwardStatus): String =
        errText(Row(st.spec, State.FAILED, Control.NONE, ForwardListRules.errOf(st.errorCode) ?: Err.OTHER, st.lastError, true))

    private fun statsText(st: ForwardStatus): String =
        getString(R.string.p4p_fwd_stats, st.openConnections, Fmt.size(this, st.bytesUp), Fmt.size(this, st.bytesDown))

    private fun hintText(g: Group, r: Row): String? = when {
        !r.saved && g.kind == Kind.SAVED -> getString(R.string.p11f_row_not_saved)
        r.control == Control.STOP_ONLY -> getString(R.string.p11f_row_stop_only)
        r.control == Control.CONNECT -> getString(R.string.p11f_row_connect)
        r.control == Control.WAIT -> getString(R.string.p11f_row_wait)
        else -> null
    }

    private fun rowView(g: Group, r: Row): View {
        val row = Controls.Row(this)
        Ui.pad(row, 16, 12, 8, 12)
        row.title.visibility = View.GONE
        // Line: badge · 127.0.0.1:8080 · → db:5432 — separate items so a narrow / Largest screen wraps between them, never
        // inside an address; a destination too long for a line keeps its start and end (middle 「…」), TalkBack reads it whole.
        val flow = FlowRow(this, 8, 4)
        val badge = Controls.badge(this, kindLabel(r.spec), if (r.spec.kind == ForwardKind.LOCAL) Controls.Tone.ACCENT else Controls.Tone.INFO)
        flow.addView(badge, android.view.ViewGroup.MarginLayoutParams(WRAP, WRAP).apply { topMargin = dp(this@ForwardListActivity, 1) })
        // fix48b (UX45-4): 127.0.0.1:port for both kinds — the SOCKS badge in front already says SOCKS
        val bindText = ForwardListRules.bindItem(r.spec)
        flow.addView(Ui.monoText(this, bindText, 14f, R.color.cl_text).apply { setSingleLine(true); ellipsize = TextUtils.TruncateAt.MIDDLE },
            android.view.ViewGroup.MarginLayoutParams(WRAP, WRAP))
        ForwardListRules.target(r.spec, Names::visible)?.let { t ->
            flow.addView(Ui.monoText(this, t, 14f, R.color.cl_text).apply { setSingleLine(true); ellipsize = TextUtils.TruncateAt.MIDDLE },
                android.view.ViewGroup.MarginLayoutParams(WRAP, WRAP))
        }
        row.texts.addView(flow, 0, lp(MATCH, WRAP))
        val a11y = ArrayList<CharSequence>()
        a11y.add(spokenLine(r.spec)) // fix48b (UX45-4): no "SOCKS, SOCKS …" / "right arrow"
        if (r.spec.label.isNotBlank()) {
            val label = Names.visible(r.spec.label)
            row.texts.addView(Ui.text(this, label, Type.BODY_SM, R.color.cl_muted).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END },
                lp(MATCH, WRAP).m(this, 0, 3, 0, 0))
            a11y.add(label)
        }
        if (r.spec.autoStart) a11y.add(getString(R.string.p4p_fwd_auto))
        // State line: dot + state (+ connections and bytes while on).
        val stateRow = Ui.hbox(this).apply { gravity = Gravity.CENTER_VERTICAL }
        val dot = Controls.StatusDot(this)
        dot.set(when (r.state) {
            State.ON -> Controls.Dot.OK
            State.STARTING -> Controls.Dot.BUSY
            State.FAILED -> Controls.Dot.ERR
            State.OFF -> Controls.Dot.OFF
        })
        stateRow.addView(dot, lp(WRAP, WRAP).m(this, 0, 0, 6, 0))
        val stateTexts = Ui.vbox(this)
        val stateV = Ui.text(this, stateLabel(r.state), Type.BODY_SM, if (r.state == State.FAILED) R.color.cl_err else R.color.cl_text)
        stateTexts.addView(stateV, lp(MATCH, WRAP))
        a11y.add(stateLabel(r.state))
        if (r.state == State.ON && g.sessionId != null) {
            val st = statusCache[g.sessionId]?.firstOrNull { it.spec.id == r.spec.id } // fix48b (SEC45-9): read once per render
            val stats = Ui.text(this, st?.let { statsText(it) } ?: "", Type.CAPTION, R.color.cl_muted)
            stateTexts.addView(stats, lp(MATCH, WRAP).m(this, 0, 1, 0, 0))
            statsViews[g.sessionId + "/" + r.spec.id] = stats
        }
        stateRow.addView(stateTexts, lp(0, WRAP, 1f))
        row.texts.addView(stateRow, lp(MATCH, WRAP).m(this, 0, 5, 0, 0))
        if (r.state == State.FAILED) {
            val e = errText(r)
            row.texts.addView(Ui.text(this, e, Type.BODY_SM, R.color.cl_err).apply { setLineSpacing(0f, 1.15f) }, lp(MATCH, WRAP).m(this, 0, 3, 0, 0))
            a11y.add(e)
        }
        hintText(g, r)?.let { h ->
            row.texts.addView(Ui.text(this, h, Type.CAPTION, R.color.cl_muted).apply { setLineSpacing(0f, 1.15f) }, lp(MATCH, WRAP).m(this, 0, 3, 0, 0))
            a11y.add(h)
        }
        if (r.control == Control.SWITCH || r.control == Control.STOP_ONLY) row.trail(switchFor(g, r))
        val editable = g.kind == Kind.SAVED && r.saved && !g.held
        // fix48b (UX45-12b): a row that can't be edited (held / unsaved host, forward no longer saved) isn't clickable, so
        // TalkBack doesn't offer "double-tap to activate" for a reject snack; its hint line already says why.
        if (editable) row.onClick { v -> openEditor(g, r, v) } else row.isScreenReaderFocusable = true
        row.contentDescription = TextUtils.join(getString(R.string.cl_a11y_join), a11y)
        Ui.quiet(row.texts)
        trackFocus(row, ForwardListRules.rowTag(g.hostId, r.spec.id),
            if (editable) getString(R.string.p11f_row_edit_a11y, spokenLine(r.spec)) else null)
        return row
    }

    private fun switchFor(g: Group, r: Row): CSwitch {
        val sw = CSwitch(this)
        sw.isChecked = r.state == State.ON || r.state == State.STARTING
        // fix49 (UX45B-5): the spoken line only — the Switch role + stateDescription carry the rest (the old
        // p4p_fwd_switch_a11y suffix said "forward" twice; ForwardsSheet keeps it for its short line)
        sw.contentDescription = spokenLine(r.spec)
        sw.stateDescription = stateLabel(r.state) // fix48b (UX45-2): On / Starting… / Didn't start / Off, read on refocus
        val hostId = g.hostId
        val specId = r.spec.id
        trackFocus(sw, ForwardListRules.switchTag(hostId, specId))
        sw.onUserToggle = { s, on ->
            val (link, sid) = linkNow(hostId)
            if (on) {
                val saved = try { stores.hosts.get(hostId) } catch (_: RuntimeException) { null }
                val held = HostGoneGuard.isHeld(hostId)
                val spec = saved?.forwards?.firstOrNull { it.id == specId }
                if (!ForwardListRules.mayStart(saved, held, link, specId) || spec == null || sid == null) {
                    s.isChecked = false
                    Haptics.reject(s)
                    stage.snack(getString(when {
                        held || saved == null -> R.string.p11f_held_snack
                        spec == null -> R.string.p11f_gone_snack
                        else -> R.string.p4p_fwd_not_connected
                    }))
                    render(force = true)
                } else {
                    try {
                        sm.forwards.start(sid, spec) { st ->
                            if (st.state == ForwardState.FAILED && started) { Haptics.reject(list); stage.snack(errTextOf(st)) }
                            scheduleRender()
                        }
                    } catch (_: RuntimeException) { s.isChecked = false }
                    scheduleRender()
                }
            } else {
                if (sid != null) try { sm.forwards.stop(sid, specId) } catch (_: RuntimeException) {}
                scheduleRender()
            }
        }
        return sw
    }

    private fun openEditor(g: Group, r: Row, v: View) {
        if (g.kind != Kind.SAVED || HostGoneGuard.isHeld(g.hostId)) { Haptics.reject(v); stage.snack(getString(R.string.p11f_held_snack)); return }
        if (!r.saved) { Haptics.reject(v); stage.snack(getString(R.string.p11f_gone_snack)); return }
        val saved = try { stores.hosts.get(g.hostId) } catch (_: RuntimeException) { null }
        if (saved == null) { Haptics.reject(v); stage.snack(getString(R.string.p11f_held_snack)); render(force = true); return }
        Haptics.tap(v)
        if (OpenGuard.idle(stage) && OpenGuard.launch(HostEditActivity::class.java)) {
            startActivity(HostEditActivity.intent(this, saved.id, focus = HostEditActivity.FOCUS_FORWARDS))
        }
    }

    private fun connect(hostId: String, v: View) {
        val saved = try { stores.hosts.get(hostId) } catch (_: RuntimeException) { null }
        val held = HostGoneGuard.isHeld(hostId)
        val (link, _) = linkNow(hostId)
        if (!ForwardListRules.mayConnect(saved, held, link) || saved == null) {
            Haptics.reject(v)
            if (held || saved == null) stage.snack(getString(R.string.p11f_held_snack))
            render(force = true)
            return
        }
        Haptics.tap(v)
        // fix48b (SEC45-4 / UX45-3): an open Workspace comes to the front (onNewIntent selects the session) instead of a second
        // one stacking above this list; Back from it returns here.
        if (OpenGuard.idle(stage) && OpenGuard.launch(WorkspaceActivity::class.java)) flow.connect(saved, bringToFront = true)
    }

    companion object {
        private const val TICK_MS = 1000L

        fun intent(ctx: android.content.Context): Intent = Intent(ctx, ForwardListActivity::class.java)
    }
}

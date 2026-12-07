package com.lulabs.consolu.ui.glance

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.AbsListView
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import com.lulabs.consolu.R
import com.lulabs.consolu.core.ws.Container
import com.lulabs.consolu.core.ws.ContainersState
import com.lulabs.consolu.core.ws.GitCommands
import com.lulabs.consolu.core.ws.GitParser
import com.lulabs.consolu.core.ws.GitProbe
import com.lulabs.consolu.core.ws.GlanceSnapshot
import com.lulabs.consolu.core.ws.LogSource
import com.lulabs.consolu.core.ws.UnitsState
import com.lulabs.consolu.core.ws.WsTyped
import com.lulabs.consolu.service.SessionInfo
import com.lulabs.consolu.service.SessionListener
import com.lulabs.consolu.service.SessionState
import com.lulabs.consolu.ui.common.BaseActivity
import com.lulabs.consolu.ui.common.MenuItem
import com.lulabs.consolu.ui.common.Menus
import com.lulabs.consolu.ui.common.ThemeApply
import com.lulabs.consolu.ui.files.FilesActivity
import com.lulabs.consolu.ui.files.FilesEntry
import com.lulabs.consolu.ui.files.FilesHub
import com.lulabs.consolu.ui.files.Projects
import com.lulabs.consolu.ui.files.PullRefresh
import com.lulabs.consolu.ui.files.model.Project
import com.lulabs.consolu.ui.files.model.Names
import com.lulabs.consolu.ui.git.model.GitLink
import com.lulabs.consolu.ui.find.FindLauncher
import com.lulabs.consolu.ui.git.GitLauncher
import com.lulabs.consolu.ui.kit.Controls
import com.lulabs.consolu.ui.kit.EmptyState
import com.lulabs.consolu.ui.kit.FlowRow
import com.lulabs.consolu.ui.kit.Haptics
import com.lulabs.consolu.ui.kit.RadioRow
import com.lulabs.consolu.ui.kit.Sheet
import com.lulabs.consolu.ui.kit.Type
import com.lulabs.consolu.ui.kit.Ui
import com.lulabs.consolu.ui.kit.Ui.MATCH
import com.lulabs.consolu.ui.kit.Ui.WRAP
import com.lulabs.consolu.ui.kit.Ui.dp
import com.lulabs.consolu.ui.kit.Ui.lp
import com.lulabs.consolu.ui.kit.Ui.m
import com.lulabs.consolu.ui.logs.LogLauncher
import com.lulabs.consolu.ui.port.Backend
import com.lulabs.consolu.ui.workspace.WorkspaceBar
import com.lulabs.consolu.ui.workspace.WorkspaceEntry
import com.lulabs.consolu.ui.workspace.WorkspaceNav
import com.lulabs.consolu.ui.common.Fmt

/**
 * Consolu 0.5 lane glance05: the Glance tab (WORKSPACE_CONTRACT §5, W-6, W-11, W-12, W-13). A bar screen like Files:
 * REORDER_TO_FRONT + SINGLE_TOP (GlanceLauncher), its state kept while the other tabs show; Back = Hosts
 * (WorkspaceNav.leaveToHome).
 *
 * Read-only on the server. It runs only:
 *  - the one Glance command (GlanceCommands.snapshot) through [GlanceHub]'s store: on open, then every 10 s (⋮ Refresh
 *    interval 10 s / 30 s / Off) ONLY while this screen is started, at most one in flight per session (shared with the
 *    host cards), 8 s timeout, 256 KiB cap, values in memory only;
 *  - ONE combined Git probe (GitCommands.probeMany) for the Projects card per open / pull / Refresh — never on the timer.
 * "Type restart in terminal" only TYPES the command (no Enter) through WorkspaceEntry.typeInTerminal (W-5).
 */
class GlanceActivity : BaseActivity() {
    val navSessionId: String? get() = intent?.getStringExtra(EXTRA_SESSION)
    val navHostId: String? get() = intent?.getStringExtra(EXTRA_HOST)

    private lateinit var sessionId: String
    private var hostId: String? = null
    private lateinit var store: GlanceStore
    private lateinit var words: GlanceWords
    private val handler = Handler(Looper.getMainLooper())
    private var started = false
    private var lastState: SessionState? = null

    // Projects: one combined Git probe per open / pull / Refresh (W-11), never on the 10 s timer
    private var git: Map<String, GitProbe>? = null
    private var gitFor: List<String> = emptyList()
    private var gitBusy = false
    private var gitGen = 0
    private var gitWanted = true
    private var unobserveProjects: (() -> Unit)? = null

    // views
    private lateinit var root: FrameLayout
    private lateinit var col: LinearLayout
    private lateinit var hostChip: LinearLayout
    private lateinit var hostDot: Controls.StatusDot
    private lateinit var hostLabel: TextView
    private lateinit var refreshBtn: View
    private lateinit var list: ListView
    private lateinit var pull: PullRefresh
    private lateinit var wbar: WorkspaceBar
    private lateinit var endedBox: FrameLayout

    private lateinit var metaDot: Controls.StatusDot
    private lateinit var metaText: TextView
    private lateinit var metaErr: TextView
    private lateinit var metaCut: TextView
    private lateinit var health: GlanceCard
    private lateinit var upTile: ValueTile
    private lateinit var cpuTile: ValueTile
    private lateinit var loadTile: ValueTile
    private lateinit var memory: GlanceCard
    private lateinit var memBar: UseBar
    private lateinit var memBox: LinearLayout
    private lateinit var memLine: TextView
    private lateinit var swapLine: TextView
    private lateinit var disks: GlanceCard
    private lateinit var services: GlanceCard
    private lateinit var containers: GlanceCard
    private lateinit var projects: GlanceCard
    private lateinit var logs: GlanceCard
    private val cards = ArrayList<View>()

    private val tick = Runnable { onTick() }
    private val ageTick = Runnable { renderMeta(); scheduleAge() }
    private val storeWatch: (String, GlanceState) -> Unit = { sid, _ -> if (::sessionId.isInitialized && sid == sessionId) { render(); schedule() } }
    private val sessionsWatch = object : SessionListener {
        override fun onSessionsChanged(sessions: List<SessionInfo>) = onSessions()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        ThemeApply.apply(this)
        super.onCreate(savedInstanceState)
        WorkspaceNav.install(this)
        setTitle(R.string.p5g_title)
        val sid = savedInstanceState?.getString(SI_SESSION) ?: navSessionId
        if (sid == null) { finish(); return }
        sessionId = sid
        hostId = savedInstanceState?.getString(SI_HOST) ?: navHostId ?: Backend.sessions(this).session(sid)?.host?.id
        store = GlanceHub.store(this)
        words = GlanceHub.words(this)
        build()
        store.addListener(storeWatch)
        Backend.sessions(this).addListener(sessionsWatch)
        // Files pinned / unpinned / labelled a folder: the list changes now; the ONE git probe runs on the next open (onStart),
        // or now if Glance is on screen
        unobserveProjects = Projects.observe { h -> if (h == hostId) { gitWanted = true; if (started) probeGit(); render() } }
        lastState = info()?.state
        render()
    }

    override fun onSaveInstanceState(out: Bundle) {
        super.onSaveInstanceState(out)
        if (::sessionId.isInitialized) { out.putString(SI_SESSION, sessionId); hostId?.let { out.putString(SI_HOST, it) } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val sid = intent.getStringExtra(EXTRA_SESSION) ?: return
        if (::sessionId.isInitialized && sid != sessionId) switchSession(sid, intent.getStringExtra(EXTRA_HOST))
    }

    /** W-6: refresh on open / when it shows again (if the newest answer is a period old), then on the timer. */
    override fun onStart() {
        super.onStart()
        if (!::sessionId.isInitialized) return
        started = true
        wbar.select(WorkspaceBar.Tab.GLANCE)
        val st = store.state(sessionId)
        if (live() && RefreshRules.onVisible(interval.ms, st?.inFlight == true, st?.lastAnswerAtMs, now())) store.refresh(sessionId)
        if (st == null || gitWanted) probeGit()
        schedule()
        scheduleAge()
        render()
    }

    /** W-6: nothing runs while stopped (timers off; an exec already in flight finishes and its answer is kept). */
    override fun onStop() {
        started = false
        handler.removeCallbacks(tick)
        handler.removeCallbacks(ageTick)
        super.onStop()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        unobserveProjects?.invoke(); unobserveProjects = null
        if (::store.isInitialized) store.removeListener(storeWatch)
        Backend.sessions(this).removeListener(sessionsWatch)
        super.onDestroy()
    }

    /** Like Files: system Back = Hosts (the bar screens are peers, not a stack). */
    override fun finishAfterTransition() {
        if (!isFinishing && !isDestroyed && ::sessionId.isInitialized) { WorkspaceNav.leaveToHome(this); return }
        super.finishAfterTransition()
    }

    private fun now() = System.currentTimeMillis()
    private fun info(): SessionInfo? = Backend.sessions(this).session(sessionId)
    private fun live(): Boolean = info()?.state == SessionState.CONNECTED
    private fun dead(): Boolean = info().let { it == null || it.state == SessionState.DISCONNECTED || it.state == SessionState.FAILED }

    // ------------------------------------------------------------------------------------------------ timers
    private fun schedule() {
        handler.removeCallbacks(tick)
        if (!::sessionId.isInitialized) return
        val st = store.state(sessionId)
        val d = RefreshRules.delayMs(started && live(), interval.ms, st?.inFlight == true, st?.lastAnswerAtMs, now()) ?: return
        handler.postDelayed(tick, d.coerceAtLeast(250L))
    }

    private fun onTick() {
        if (!started) return
        val st = store.state(sessionId)
        if (RefreshRules.due(live(), interval.ms, st?.inFlight == true, st?.lastAnswerAtMs, now())) store.refresh(sessionId)
        schedule()
    }

    private fun scheduleAge() {
        handler.removeCallbacks(ageTick)
        if (started) handler.postDelayed(ageTick, 1000L)
    }

    /** Pull to refresh / the Refresh button: one Glance read (joins one already in flight) + one Git probe for Projects. */
    private fun manualRefresh() {
        if (!live()) { pull.setRefreshing(false); stage.snack(getString(R.string.p5g_err_not_connected)); return }
        pull.setRefreshing(true)
        store.refresh(sessionId) { pull.setRefreshing(false) }
        probeGit(force = true)
        schedule()
        render()
    }

    // ------------------------------------------------------------------------------------------------ sessions
    private fun onSessions() {
        if (!::sessionId.isInitialized || isDestroyed) return
        GlanceHub.prune(this)
        val s = info()?.state
        val was = lastState
        lastState = s
        // Back from a reconnect while showing: read again. Keyed on a state CHANGE, never on every publish (each exec
        // bumps a lease and publishes, so refreshing per publish would loop).
        if (started && s == SessionState.CONNECTED && was != null && was != SessionState.CONNECTED) {
            if (!store.inFlight(sessionId)) store.refresh(sessionId)
            if (gitWanted || git == null) probeGit()
            schedule()
        }
        if (s != was) render() else renderChrome()
    }

    private fun switchSession(sid: String, host: String?) {
        sessionId = sid
        hostId = host ?: Backend.sessions(this).session(sid)?.host?.id
        git = null; gitFor = emptyList(); gitBusy = false; gitGen++; gitWanted = true
        lastState = info()?.state
        if (list.count > 0) list.setSelection(0) // 1.0 home10b (L2): rows > 0 guard (vc34 M1 lesson)
        if (started && live()) {
            val st = store.state(sessionId)
            if (RefreshRules.onVisible(interval.ms, st?.inFlight == true, st?.lastAnswerAtMs, now())) store.refresh(sessionId)
            probeGit()
        }
        schedule()
        render()
    }

    private fun pickHost() {
        val live = FilesHub.liveSessions(this)
        val sh = Sheet(stage)
        sh.header(getString(R.string.fl_switch_host_title), getString(R.string.fl_switch_host_sub))
        if (live.none { it.id != sessionId }) {
            sh.body.addView(Ui.text(this, getString(R.string.fl_switch_host_none), Type.BODY_SM, R.color.cl_muted),
                lp(MATCH, WRAP).m(this, 20, 4, 20, 12))
        }
        for (s in live) {
            val dot = Controls.StatusDot(this).apply { set(if (s.state == SessionState.CONNECTED) Controls.Dot.OK else Controls.Dot.BUSY) }
            val r = Controls.row(this, s.host.displayName, s.host.address).lead(dot, 15, 16)
            if (s.id == sessionId) r.trail(Controls.badge(this, getString(R.string.fl_current), Controls.Tone.ACCENT))
            r.onClick { sh.dismiss(); if (s.id != sessionId) switchSession(s.id, s.host.id) }
            sh.body.addView(r, lp(MATCH, WRAP))
        }
        sh.show()
    }

    // ------------------------------------------------------------------------------------------------ git (Projects)
    private fun projectList(): List<Project> {
        val h = hostId ?: return emptyList()
        return Projects.forHost(this, h).take(MAX_PROJECTS)
    }

    /** W-11: ONE exec for all pinned folders, per open / pull / Refresh; never on the timer. */
    private fun probeGit(force: Boolean = false) {
        val dirs = projectList().map { it.path }
        if (dirs.isEmpty()) { git = emptyMap(); gitFor = dirs; gitWanted = false; return }
        if (gitBusy) return
        if (!force && git != null && gitFor == dirs && !gitWanted) return
        if (!live()) { gitWanted = true; return }
        val cmd = try { GitCommands.probeMany(dirs) } catch (t: Throwable) { null } // skeleton → no probe, no Git action
        if (cmd == null) { git = null; gitFor = dirs; gitWanted = false; render(); return }
        gitBusy = true; gitWanted = false
        val gen = ++gitGen
        val h = hostId
        Backend.sessions(this).exec(sessionId, cmd.command, cmd.timeoutMs, cmd.maxOutputBytes) { out, _ ->
            if (gen != gitGen || isDestroyed) return@exec
            gitBusy = false
            git = if (out == null) null else try { GitParser.probeMany(out.stdoutText(), dirs) } catch (t: Throwable) { null }
            gitFor = dirs
            if (h != null) git?.forEach { (d, p) ->
                if (p is GitProbe.Repo) Projects.noteRepo(h, d, true) else if (p is GitProbe.NotARepo) Projects.noteRepo(h, d, false)
            }
            render()
        }
        render()
    }

    // ------------------------------------------------------------------------------------------------ build
    private fun build() {
        root = FrameLayout(this)
        root.setBackgroundColor(Ui.color(this, R.color.cl_bg))
        col = Ui.vbox(this)
        root.addView(col, Ui.flp(MATCH, MATCH))

        // top bar: back · host chip · refresh · more (Files pattern)
        val topBar = Ui.hbox(this).apply { gravity = Gravity.CENTER_VERTICAL; minimumHeight = dp(this@GlanceActivity, 56) }
        Ui.pad(topBar, 4, 4, 4, 4)
        topBar.addView(Controls.iconButton(this, R.drawable.ic_cl_back, getString(R.string.fl_back)) { WorkspaceNav.leaveToHome(this) })
        hostChip = Ui.hbox(this).apply { gravity = Gravity.CENTER_VERTICAL }
        hostDot = Controls.StatusDot(this)
        hostChip.addView(hostDot, lp(dp(this, 12), dp(this, 12)).m(this, 0, 0, 7, 0))
        hostLabel = Ui.oneLine(Ui.text(this, "", Type.Style(14f, 650)))
        hostChip.addView(hostLabel, lp(WRAP, WRAP, 1f))
        hostChip.addView(Ui.image(this, R.drawable.ic_cl_chevd, R.color.cl_muted, 16), lp(dp(this, 16), dp(this, 16)).m(this, 5, 0, 0, 0))
        Ui.pad(hostChip, 12, 0, 10, 0)
        hostChip.background = Ui.ripple(this, Ui.inset(this, Ui.round(this, Ui.color(this, R.color.cl_surface2), 18f), 0f, 6f), 18f, true)
        hostChip.minimumHeight = dp(this, 48)
        hostChip.isClickable = true; hostChip.isFocusable = true
        hostChip.setOnClickListener { pickHost() }
        for (i in 0 until hostChip.childCount) hostChip.getChildAt(i).importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        val chipSlot = FrameLayout(this)
        chipSlot.addView(hostChip, Ui.flp(WRAP, dp(this, 48), Gravity.START or Gravity.CENTER_VERTICAL))
        topBar.addView(chipSlot, lp(0, dp(this, 48), 1f).m(this, 4, 0, 4, 0))
        refreshBtn = Controls.iconButton(this, R.drawable.ic_cl_refresh, getString(R.string.p5g_refresh)) { Haptics.tick(it); manualRefresh() }
        topBar.addView(refreshBtn)
        topBar.addView(Controls.iconButton(this, R.drawable.ic_cl_more, getString(R.string.cl_more)) { moreMenu() })
        col.addView(topBar, lp(MATCH, WRAP))

        buildCards()
        list = ListView(this)
        list.divider = null; list.dividerHeight = 0
        list.selector = android.graphics.drawable.ColorDrawable(0)
        list.itemsCanFocus = true
        list.clipToPadding = false
        list.setPadding(0, dp(this, 2), 0, dp(this, 24))
        list.isVerticalScrollBarEnabled = false
        list.adapter = adapter
        pull = PullRefresh(this, list)
        pull.onRefresh = { manualRefresh() }
        val body = FrameLayout(this)
        body.addView(pull, Ui.flp(MATCH, MATCH))
        endedBox = FrameLayout(this).apply { visibility = View.GONE }
        body.addView(endedBox, Ui.flp(MATCH, MATCH))
        col.addView(body, lp(MATCH, 0, 1f))

        wbar = WorkspaceBar(this, WorkspaceBar.appPalette(this))
        wbar.select(WorkspaceBar.Tab.GLANCE)
        wbar.onTab = { tab, again -> onWbarTab(tab, again) }
        col.addView(wbar, lp(MATCH, WRAP))

        root.setOnApplyWindowInsetsListener { _, insets ->
            val i = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            col.setPadding(i.left, i.top, i.right, 0)
            wbar.setBottomInset(i.bottom)
            stage.snackLiftPx = dp(this, WorkspaceBar.HEIGHT_DP + 8) + i.bottom
            insets
        }
        stage.setContent(root)
        stage.snackLiftPx = dp(this, WorkspaceBar.HEIGHT_DP + 8)
    }

    private fun onWbarTab(tab: WorkspaceBar.Tab, again: Boolean) {
        when (tab) {
            WorkspaceBar.Tab.GLANCE -> if (again && list.count > 0) list.smoothScrollToPosition(0) // 1.0 home10b (L2): rows > 0 guard
            WorkspaceBar.Tab.TERMINAL -> WorkspaceNav.terminalTab(this, sessionId)
            WorkspaceBar.Tab.FILES -> FilesEntry.open(this, sessionId, null)
            WorkspaceBar.Tab.EDITOR -> {
                val h = hostId ?: info()?.host?.id
                if (h == null || dead()) { stage.snack(getString(R.string.ed_tab_reconnect)); return }
                WorkspaceNav.editorTab(this, sessionId, h, false) { FilesEntry.open(this, sessionId, null) }
            }
        }
    }

    /** The cards are fixed views (one view type each) in a ListView so Files' PullRefresh can sit on top of it. */
    private val adapter = object : BaseAdapter() {
        override fun getCount() = cards.size
        override fun getItem(p: Int): Any = cards[p]
        override fun getItemId(p: Int) = p.toLong()
        override fun getViewTypeCount() = CARD_SLOTS
        override fun getItemViewType(p: Int) = p
        override fun areAllItemsEnabled() = false
        override fun isEnabled(p: Int) = false
        override fun getView(p: Int, convertView: View?, parent: ViewGroup?): View = cards[p]
    }

    private fun wrap(v: View, top: Int = 0): View = FrameLayout(this).apply {
        setPadding(dp(this@GlanceActivity, 12), dp(this@GlanceActivity, top), dp(this@GlanceActivity, 12), dp(this@GlanceActivity, 10))
        addView(v, Ui.flp(MATCH, WRAP))
        layoutParams = AbsListView.LayoutParams(MATCH, WRAP)
    }

    private fun buildCards() {
        // freshness line ("Updated 3 s ago"), error line, cut-off note — on the screen background
        val meta = Ui.vbox(this)
        val mrow = Ui.hbox(this).apply { gravity = Gravity.CENTER_VERTICAL }
        metaDot = Controls.StatusDot(this).apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }
        mrow.addView(metaDot, lp(WRAP, WRAP).m(this, 4, 0, 8, 0))
        metaText = Ui.text(this, null, Type.CAPTION, R.color.cl_muted)
        mrow.addView(metaText, lp(0, WRAP, 1f))
        meta.addView(mrow, lp(MATCH, WRAP))
        metaErr = Ui.text(this, null, Type.BODY_SM, R.color.cl_err).apply { visibility = View.GONE }
        metaErr.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        meta.addView(metaErr, lp(MATCH, WRAP).m(this, 4, 6, 4, 0))
        metaCut = Ui.text(this, getString(R.string.p5g_cut), Type.CAPTION, R.color.cl_muted).apply { visibility = View.GONE }
        meta.addView(metaCut, lp(MATCH, WRAP).m(this, 4, 4, 4, 0))
        Ui.pad(meta, 4, 6, 4, 2)
        cards.add(wrap(meta, 4))

        health = GlanceCard(this, getString(R.string.p5g_health))
        val two = Ui.hbox(this).apply { gravity = Gravity.TOP }
        upTile = ValueTile(this, getString(R.string.p5g_uptime))
        cpuTile = ValueTile(this, getString(R.string.p5g_cpu))
        two.addView(upTile, lp(0, WRAP, 1f)); two.addView(cpuTile, lp(0, WRAP, 1f))
        health.body.addView(two, lp(MATCH, WRAP))
        loadTile = ValueTile(this, getString(R.string.p5g_load))
        health.body.addView(loadTile, lp(MATCH, WRAP))
        cards.add(wrap(health))

        memory = GlanceCard(this, getString(R.string.p5g_memory))
        memBox = Ui.vbox(this).apply { isFocusable = true }
        memBar = UseBar(this)
        memBox.addView(memBar, lp(MATCH, WRAP).m(this, 16, 4, 16, 8))
        memLine = Ui.text(this, null, Type.BODY_SM, R.color.cl_text)
        memBox.addView(memLine, lp(MATCH, WRAP).m(this, 16, 0, 16, 2))
        swapLine = Ui.text(this, null, Type.CAPTION, R.color.cl_muted)
        memBox.addView(swapLine, lp(MATCH, WRAP).m(this, 16, 2, 16, 6))
        Ui.quiet(memLine, swapLine)
        memory.body.addView(memBox, lp(MATCH, WRAP))
        cards.add(wrap(memory))

        disks = GlanceCard(this, getString(R.string.p5g_disks)); cards.add(wrap(disks))
        services = GlanceCard(this, getString(R.string.p5g_services)); cards.add(wrap(services))
        containers = GlanceCard(this, getString(R.string.p5g_containers)); cards.add(wrap(containers))
        projects = GlanceCard(this, getString(R.string.p5g_projects)); cards.add(wrap(projects))
        logs = GlanceCard(this, getString(R.string.p5g_logs)); cards.add(wrap(logs))
        for (card in listOf(health, memory, disks, services, containers, projects, logs)) headAtLeastTrail(card)
    }

    /**
     * 1.0 fix43 (dev-emu-vc40 A-N2, 40-46-glance-cont-rects.txt: 「Containers」 shrunk to h47 beside its h58 trailing text
     * 「2 running · 3 in all」 at Largest): a card heading never shrinks below its own trailing text's size — when it can't
     * fit beside it at that size, GlanceCard's head row puts the trailing text under the heading (full size, up to 2 lines).
     * Measured in px at the current text size (Android 14's non-linear scaling: 13 sp vs 15.5 sp is not 13 / 15.5 at 2.0×).
     */
    private fun headAtLeastTrail(card: GlanceCard) {
        val base = card.head.textSize
        if (base <= 0f) return
        card.head.minRatio = maxOf(com.lulabs.consolu.ui.kit.FitRules.MIN_RATIO, minOf(1f, card.trail.textSize / base))
    }

    // ------------------------------------------------------------------------------------------------ render
    private fun render() {
        if (!::list.isInitialized) return
        renderChrome()
        if (dead()) return
        val st = store.state(sessionId)
        val s = st?.snapshot
        renderMeta()
        renderHealth(st, s)
        renderMemory(st, s)
        renderDisks(st, s)
        renderServices(st, s)
        renderContainers(st, s)
        renderProjects()
        renderLogs()
    }

    private fun renderChrome() {
        if (!::hostLabel.isInitialized) return
        val i = info()
        val name = i?.host?.displayName ?: hostId?.let { Backend.stores(this).hosts.get(it)?.displayName } ?: ""
        hostLabel.text = name
        hostChip.contentDescription = getString(R.string.fl_host_chip_a11y, name)
        hostDot.set(when (i?.state) {
            SessionState.CONNECTED -> Controls.Dot.OK
            SessionState.CONNECTING, SessionState.RECONNECTING -> Controls.Dot.BUSY
            SessionState.FAILED -> Controls.Dot.ERR
            else -> Controls.Dot.OFF
        })
        val d = dead()
        refreshBtn.visibility = if (d) View.GONE else View.VISIBLE
        pull.enabledPull = !d
        if (d) showEnded(name) else if (endedBox.visibility != View.GONE) { endedBox.visibility = View.GONE; pull.visibility = View.VISIBLE }
    }

    private fun showEnded(name: String) {
        handler.removeCallbacks(tick)
        if (endedBox.visibility == View.VISIBLE) return
        endedBox.removeAllViews()
        val es = EmptyState(this)
        es.set(R.drawable.ic_cl_plug, getString(R.string.p5g_ended_title, name), getString(R.string.p5g_ended_body),
            R.color.cl_muted, R.color.cl_surface2)
        es.action(Controls.primary(this, getString(R.string.fl_back_to_hosts)) { backToHosts() })
        endedBox.addView(es, Ui.flp(MATCH, WRAP, Gravity.CENTER))
        endedBox.visibility = View.VISIBLE
        pull.visibility = View.GONE
    }

    /** Files' pattern: Hosts, not whatever is below. */
    private fun backToHosts() {
        WorkspaceNav.afterEditorCheck(this) {
            startActivity(Intent(this, com.lulabs.consolu.ui.MainActivity::class.java)
                .putExtra(FilesActivity.EXTRA_SHOW_HOSTS, true)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
            finish()
        }
    }

    private fun renderMeta() {
        if (!::metaText.isInitialized || !::sessionId.isInitialized) return
        val st = store.state(sessionId)
        val i = info()
        val now = now()
        val at = st?.snapshot?.takenAtMs
        when {
            i != null && (i.state == SessionState.RECONNECTING || i.state == SessionState.CONNECTING) -> {
                metaDot.set(Controls.Dot.BUSY); metaText.text = getString(R.string.p5g_reconnecting, i.host.displayName)
            }
            at != null && st != null -> {
                metaDot.set(if (st.error != null) Controls.Dot.ERR else Controls.Dot.OK)
                val age = getString(R.string.p5g_updated, GlanceFmt.age(words, now - at))
                metaText.text = if (st.inFlight) getString(R.string.cl_join_dot, age, getString(R.string.p5g_updating)) else age
            }
            st?.inFlight == true -> { metaDot.set(Controls.Dot.BUSY); metaText.text = getString(R.string.p5g_loading) }
            else -> { metaDot.set(Controls.Dot.OFF); metaText.text = getString(R.string.p5g_loading) }
        }
        val err = st?.error
        if (err != null) {
            val e = getString(when (err) {
                GlanceError.TIMED_OUT -> R.string.p5g_err_timeout
                GlanceError.NOT_CONNECTED -> R.string.p5g_err_not_connected
                GlanceError.FAILED -> R.string.p5g_err_failed
            })
            metaErr.text = if (at != null) getString(R.string.p5g_err_stale, e, GlanceFmt.age(words, now - at)) else getString(R.string.p5g_err_first, e)
            metaErr.visibility = View.VISIBLE
        } else metaErr.visibility = View.GONE
        metaCut.visibility = if (st?.truncated == true && st.snapshot != null) View.VISIBLE else View.GONE
    }

    /** A value, or "—" (W-13) with TalkBack text that says why it's missing. */
    private fun value(label: String, v: String?, why: Missing?): Pair<String, String> =
        if (v != null) Pair(v, getString(R.string.cl_join_dot, label, v))
        else Pair(words.dash, getString(R.string.p5g_missing_a11y, label, GlanceHub.why(this, why)))

    private fun missingOf(st: GlanceState?): Missing =
        if (st?.snapshot == null) Missing.LOADING else if (st.truncated) Missing.CUT_OFF else Missing.NOT_REPORTED

    private fun renderHealth(st: GlanceState?, s: GlanceSnapshot?) {
        val miss = missingOf(st)
        val (upV, upA) = value(getString(R.string.p5g_uptime), s?.uptimeSec?.let { GlanceFmt.duration(words, it) }, miss)
        upTile.set(upV, null, upA)
        val cpuMiss = if (s == null) Missing.LOADING else st?.cpuMissing
        val (cpuV, cpuA) = value(getString(R.string.p5g_cpu), st?.cpuPct?.let { GlanceFmt.pct(words, it) }, cpuMiss)
        // 1.0 (home10b, ux-1.0a UX10-14): the first reading has no CPU % yet (it's a delta of two) — the tile said only "—".
        // The caption line says "Measuring…" until the next answer (it wraps; the 20 sp mono value line would cut it at
        // 2.0×). TalkBack already hears why (p5g_why_first in cpuA).
        cpuTile.set(cpuV, if (cpuMiss == Missing.FIRST_SAMPLE) getString(R.string.p10h_glance_cpu_measuring) else null, cpuA)
        val loadL = getString(R.string.p5g_load)
        val l1 = GlanceFmt.load(s?.load1); val l5 = GlanceFmt.load(s?.load5); val l15 = GlanceFmt.load(s?.load15)
        val cores = s?.cores
        val coresText = cores?.let { Fmt.plural(this@GlanceActivity, R.plurals.p5g_cores, it, it) }
        val sub = if (coresText != null) getString(R.string.cl_join_dot, getString(R.string.p5g_load_sub), coresText) else getString(R.string.p5g_load_sub)
        if (l1 != null && l5 != null && l15 != null) {
            val a = getString(R.string.p5g_load_a11y, l1, l5, l15) + (coresText?.let { getString(R.string.cl_a11y_join) + it } ?: "")
            loadTile.set(getString(R.string.p5g_load_value, l1, l5, l15), sub, a)
        } else {
            loadTile.set(getString(R.string.p5g_load_value, l1 ?: words.dash, l5 ?: words.dash, l15 ?: words.dash), sub,
                getString(R.string.p5g_missing_a11y, loadL, GlanceHub.why(this, miss)))
        }
    }

    private fun renderMemory(st: GlanceState?, s: GlanceSnapshot?) {
        val miss = missingOf(st)
        val pct = s?.let { GlanceRules.memPct(it) }
        val used = s?.let { GlanceRules.memUsedKiB(it) }
        val total = s?.memTotalKiB
        memory.setTrail(if (s == null) null else GlanceFmt.pct(words, pct))
        memBar.known = pct != null
        memBar.fraction = (pct ?: 0) / 100f
        val j = getString(R.string.cl_a11y_join)
        var a: String
        if (pct != null && used != null && total != null) {
            val u = GlanceFmt.size(used) ?: words.dash; val t = GlanceFmt.size(total) ?: words.dash
            memLine.text = getString(R.string.p5g_mem_used, u, t)
            a = getString(R.string.p5g_mem_a11y, GlanceFmt.pct(words, pct), u, t)
        } else {
            memLine.text = words.dash
            a = getString(R.string.p5g_missing_a11y, getString(R.string.p5g_memory), GlanceHub.why(this, miss))
        }
        val swapT = s?.swapTotalKiB
        val swapU = s?.let { GlanceRules.swapUsedKiB(it) }
        val swap = when {
            s == null -> null
            swapT == 0L -> getString(R.string.p5g_swap_none)
            swapT != null && swapU != null -> getString(R.string.p5g_swap_used, GlanceFmt.size(swapU) ?: words.dash, GlanceFmt.size(swapT) ?: words.dash)
            else -> getString(R.string.p5g_swap_used, words.dash, words.dash)
        }
        swapLine.text = swap
        swapLine.visibility = if (swap == null) View.GONE else View.VISIBLE
        if (swap != null) a += j + swap
        memBox.contentDescription = a
    }

    private fun renderDisks(st: GlanceState?, s: GlanceSnapshot?) {
        disks.body.removeAllViews()
        if (s == null) { disks.setTrail(null); disks.note(GlanceHub.why(this, missingOf(st))); return }
        if (s.disks.isEmpty()) {
            disks.setTrail(words.dash)
            disks.note(getString(if (st?.truncated == true) R.string.p5g_why_cut else R.string.p5g_disks_none)); return
        }
        val worst = s.disks.maxOf { it.usePct }
        disks.setTrail(GlanceFmt.pct(words, worst), if (GlanceRules.diskWarn(worst)) R.color.cl_err else R.color.cl_muted)
        val j = getString(R.string.cl_a11y_join)
        for (d in s.disks) {
            val warn = GlanceRules.diskWarn(d.usePct)
            val box = Ui.vbox(this).apply { isFocusable = true }
            Ui.pad(box, 16, 6, 16, 8)
            val top = Ui.hbox(this).apply { gravity = Gravity.CENTER_VERTICAL }
            top.addView(Ui.oneLine(Ui.monoText(this, shown(d.mount), 13.5f, R.color.cl_text)).apply { ellipsize = TextUtils.TruncateAt.MIDDLE },
                lp(0, WRAP, 1f))
            if (warn) top.addView(Ui.text(this, getString(R.string.p5g_disk_warn), Type.Style(12.5f, 650), R.color.cl_err),
                lp(WRAP, WRAP).m(this, 8, 0, 0, 0))
            top.addView(Ui.text(this, GlanceFmt.pct(words, d.usePct), Type.Style(13.5f, 650), if (warn) R.color.cl_err else R.color.cl_text),
                lp(WRAP, WRAP).m(this, 8, 0, 0, 0))
            box.addView(top, lp(MATCH, WRAP))
            box.addView(UseBar(this).apply { fraction = d.usePct / 100f; this.warn = warn }, lp(MATCH, WRAP).m(this, 0, 6, 0, 6))
            val u = GlanceFmt.size(d.usedKiB) ?: words.dash; val t = GlanceFmt.size(d.sizeKiB) ?: words.dash
            box.addView(Ui.oneLine(Ui.text(this, getString(R.string.cl_join_dot, getString(R.string.p5g_disk_used, u, t), shown(d.fs)),
                Type.CAPTION, R.color.cl_muted)), lp(MATCH, WRAP))
            for (k in 0 until box.childCount) box.getChildAt(k).importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            var a = getString(R.string.p5g_disk_a11y, shown(d.mount), GlanceFmt.pct(words, d.usePct), u, t)
            if (warn) a += j + getString(R.string.p5g_disk_warn)
            box.contentDescription = a
            disks.body.addView(box, lp(MATCH, WRAP))
        }
    }

    private fun renderServices(st: GlanceState?, s: GlanceSnapshot?) {
        services.body.removeAllViews()
        services.setTrail(null)
        if (s == null) { services.note(GlanceHub.why(this, missingOf(st))); return }
        when (val u = s.failedUnits) {
            UnitsState.NotSystemd -> services.note(getString(R.string.p5g_no_systemd), R.color.cl_muted, Controls.Dot.OFF)
            is UnitsState.Error -> services.note(getString(R.string.p5g_units_error, shownBlock(u.text)), R.color.cl_err, Controls.Dot.ERR)
            is UnitsState.Failed -> {
                val n = u.units.size + u.more
                if (n == 0) { services.note(getString(R.string.p5g_all_running), R.color.cl_text, Controls.Dot.OK); return }
                services.setTrail(Fmt.plural(this@GlanceActivity, R.plurals.p5g_failed_title, n, n), R.color.cl_err)
                for (unit in u.units) {
                    val r = Controls.row(this, shown(unit), null)
                    r.title.typeface = Ui.mono(this)
                    glanceName(r.title)
                    r.lead(Controls.StatusDot(this).apply { set(Controls.Dot.ERR) }, 15, 14)
                    r.trail(Ui.text(this, getString(R.string.p5g_unit_failed), Type.Style(12.5f, 650), R.color.cl_err))
                    r.onClick { unitSheet(unit) }
                    r.contentDescription = getString(R.string.p5g_unit_a11y, shown(unit))
                    services.body.addView(r, lp(MATCH, WRAP))
                }
                if (u.more > 0) services.note(getString(R.string.p5g_more_items, u.more))
            }
        }
    }

    private fun renderContainers(st: GlanceState?, s: GlanceSnapshot?) {
        containers.body.removeAllViews()
        containers.setTrail(null)
        if (s == null) { containers.note(GlanceHub.why(this, missingOf(st))); return }
        when (val c = s.containers) {
            ContainersState.NotInstalled -> containers.note(getString(R.string.p5g_docker_none), R.color.cl_muted, Controls.Dot.OFF)
            ContainersState.NoPermission -> containers.note(getString(R.string.p5g_docker_no_permission), R.color.cl_text, Controls.Dot.ERR)
            ContainersState.DaemonDown -> containers.note(getString(R.string.p5g_docker_down), R.color.cl_text, Controls.Dot.ERR)
            is ContainersState.Error -> containers.note(getString(R.string.p5g_docker_error, shownBlock(c.text)), R.color.cl_err, Controls.Dot.ERR)
            is ContainersState.Listed -> {
                val total = c.items.size + c.more
                if (total == 0) { containers.note(getString(R.string.p5g_containers_none)); return }
                containers.setTrail(getString(R.string.p5g_containers_count, GlanceRules.runningCount(c) ?: 0, total))
                for (it in c.items) containers.body.addView(containerRow(it), lp(MATCH, WRAP))
                if (c.more > 0) containers.note(getString(R.string.p5g_more_items, c.more))
            }
        }
    }

    private fun stateWord(state: String): String = getString(when (state.lowercase(java.util.Locale.ROOT)) {
        "running" -> R.string.p5g_state_running
        "exited" -> R.string.p5g_state_exited
        "created" -> R.string.p5g_state_created
        "paused" -> R.string.p5g_state_paused
        "restarting" -> R.string.p5g_state_restarting
        "removing" -> R.string.p5g_state_removing
        "dead" -> R.string.p5g_state_dead
        else -> R.string.p5g_state_unknown
    })

    /**
     * 1.0 fix41 (NIT-16, dev-emu-vc39b: service / container / image names ellipsized at 2.0× in rows that aren't tappable):
     * one line, END-ellipsized, as before — 2 lines at Text size ≥ 1.5×.
     * 1.0 fix46 (review-ux-vc43 UX43-8): at ≥ 1.5× the 2 lines only when they break right after `. - _ : @ / \` (or at a
     * space) — [GlanceCaption.twoLines] on a StaticLayout at the row's width with the TextView's own break settings —
     * otherwise 1 line with a MIDDLE ellipsis (「demo-ap…service」, never 「demo-api.ser / vice」). Re-decided only when the
     * width or the text changes; the full name stays in the row's TalkBack label; no hidden break characters (SEC41-3).
     */
    private fun glanceName(tv: TextView): TextView = Ui.oneLine(tv).apply {
        if (!Ui.hugeText(this@GlanceActivity)) return@apply
        maxLines = 2
        var seen: String? = null
        addOnLayoutChangeListener { _, l, _, r, _, _, _, _, _ ->
            val w = r - l - compoundPaddingLeft - compoundPaddingRight
            val t: CharSequence = text ?: ""
            val key = "$w|$t"
            if (w > 0 && key != seen) {
                seen = key
                val two = GlanceCaption.twoLines(t, lineEnds(this, t, w))
                val lines = if (two) 2 else 1
                val ell = if (two) android.text.TextUtils.TruncateAt.END else android.text.TextUtils.TruncateAt.MIDDLE
                if (maxLines != lines || ellipsize != ell) post { maxLines = lines; ellipsize = ell }
            }
        }
    }

    /** The exclusive end offset of each line of [t] laid out in [w] px the way [tv] breaks it (no line limit). */
    private fun lineEnds(tv: TextView, t: CharSequence, w: Int): IntArray {
        val sl = android.text.StaticLayout.Builder.obtain(t, 0, t.length, tv.paint, w).setIncludePad(tv.includeFontPadding)
            .setBreakStrategy(tv.breakStrategy).setHyphenationFrequency(tv.hyphenationFrequency)
            .setLineSpacing(tv.lineSpacingExtra, tv.lineSpacingMultiplier).build()
        return IntArray(sl.lineCount) { sl.getLineEnd(it) }
    }

    /**
     * 1.0 fix43 (review-sec-vc41 SEC41-3): server text as it is SHOWN or SPOKEN (unit, container and image names, mounts,
     * file systems, Git branch / subject, log labels, project names and paths): a hidden or bidi character becomes U+FFFD
     * (Names.visible), so a name can't pass for another. The raw value still drives every command (WsTyped, LogSource,
     * FilesEntry). [shownBlock]: the same for a multi-line error text (newlines and tabs kept).
     */
    private fun shown(s: String): String = Names.visible(s)
    private fun shownBlock(s: String): String = GitLink.shownMultiline(s)

    private fun containerRow(c: Container): View {
        val tone = GlanceRules.containerTone(c.state)
        val r = Controls.row(this, shown(c.name), null).sub(shown(c.image), mono = true)
        glanceName(r.title); glanceName(r.sub)
        r.lead(Controls.StatusDot(this).apply {
            set(when (tone) {
                GlanceRules.Tone.OK -> Controls.Dot.OK
                GlanceRules.Tone.BUSY -> Controls.Dot.BUSY
                GlanceRules.Tone.BAD -> Controls.Dot.ERR
                GlanceRules.Tone.IDLE -> Controls.Dot.OFF
            })
        }, 15, 14)
        val word = stateWord(c.state)
        r.trail(Ui.text(this, word, Type.Style(12.5f, 600), if (tone == GlanceRules.Tone.BAD) R.color.cl_err else R.color.cl_muted))
        r.onClick { containerSheet(c) }
        r.contentDescription = getString(R.string.p5g_container_a11y, shown(c.name), word, shown(c.image))
        return r
    }

    private fun renderProjects() {
        projects.body.removeAllViews()
        val list = projectList()
        if (list.isEmpty()) { projects.note(getString(R.string.p5g_projects_empty)); return }
        val dirs = list.map { it.path }
        val g = if (gitFor == dirs) git else null
        for (p in list) {
            val d = p.path
            val name = shown(p.title(null)) // fix43 SEC41-3: shown / spoken; [d] stays raw for the actions below
            val dShown = shown(d)
            val box = Ui.vbox(this)
            Ui.pad(box, 16, 8, 12, 4)
            val top = Ui.vbox(this)
            val titleRow = Ui.hbox(this).apply { gravity = Gravity.CENTER_VERTICAL }
            titleRow.addView(Ui.image(this, R.drawable.ic_cl_star, R.color.cl_accent_text, 16), lp(dp(this, 16), dp(this, 16)).m(this, 0, 0, 8, 0))
            titleRow.addView(Ui.oneLine(Ui.text(this, name, Type.ROW_TITLE)), lp(0, WRAP, 1f))
            top.addView(titleRow, lp(MATCH, WRAP))
            top.addView(Ui.oneLine(Ui.monoText(this, dShown, 12.5f, R.color.cl_muted)).apply { ellipsize = TextUtils.TruncateAt.MIDDLE },
                lp(MATCH, WRAP).m(this, 24, 2, 0, 0))
            val probe = g?.get(d)
            val gitText: String? = when {
                gitBusy && g == null -> getString(R.string.p5g_git_checking)
                probe is GitProbe.Repo -> {
                    val r = probe.repo
                    val head = r.branch?.let { getString(R.string.p5g_git_branch, shown(it)) } ?: r.detachedAt?.let { getString(R.string.p5g_git_detached, shown(it)) }
                    val ab = if (r.ahead != null && r.behind != null) getString(R.string.p5g_git_ahead_behind, r.ahead, r.behind) else null
                    listOfNotNull(head, ab, r.lastSubject?.let { shown(it) }).joinToString(words.sep)
                }
                probe is GitProbe.NoGit -> getString(R.string.p5g_git_none)
                probe is GitProbe.DubiousOwnership -> getString(R.string.p5g_git_dubious)
                else -> null
            }
            if (!gitText.isNullOrEmpty()) top.addView(Ui.oneLine(Ui.text(this, gitText, Type.CAPTION, R.color.cl_muted)),
                lp(MATCH, WRAP).m(this, 24, 3, 0, 0))
            Ui.quiet(*Array(top.childCount) { top.getChildAt(it) })
            top.isFocusable = true
            top.contentDescription = Projects.a11y(this, name, dShown) + (gitText?.let { getString(R.string.cl_a11y_join) + it } ?: "")
            box.addView(top, lp(MATCH, WRAP))
            val acts = FlowRow(this, 2, 0)
            fun act(label: String, f: () -> Unit) {
                val b = Controls.textButton(this, label, R.color.cl_accent_text, Type.Style(13.5f, 600)) { Haptics.tap(it); f() }
                Ui.pad(b, 10, 0, 10, 0)
                b.contentDescription = getString(R.string.p5g_project_actions_a11y, label, name)
                acts.addView(b)
            }
            act(getString(R.string.p5g_act_files)) { FilesEntry.open(this, sessionId, d) }
            act(getString(R.string.p5g_act_terminal)) { WorkspaceEntry.openTerminalAt(this, sessionId, d) }
            val h = hostId
            if (h != null) act(getString(R.string.p5g_act_find)) { FindLauncher.open(this, sessionId, h, d) }
            if (h != null && probe is GitProbe.Repo) act(getString(R.string.p5g_act_git)) { GitLauncher.open(this, sessionId, h, probe.repo.top) }
            box.addView(acts, lp(MATCH, WRAP).m(this, 14, 2, 0, 0))
            projects.body.addView(box, lp(MATCH, WRAP))
        }
    }

    private fun renderLogs() {
        logs.body.removeAllViews()
        val h = hostId
        val recent = if (h != null) GlanceHub.recentLogs.list(h) else emptyList()
        if (recent.isEmpty()) logs.note(getString(R.string.p5g_logs_empty))
        for (src in recent) {
            val label = shown(GlanceHub.logLabel(this, src)) // fix43 SEC41-3 (the source itself stays raw for openLog)
            val icon = when (src) {
                is LogSource.Docker -> R.drawable.ic_fl_containers
                is LogSource.Journal -> R.drawable.ic_cl_server
                else -> R.drawable.ic_cl_filetext
            }
            val r = Controls.row(this, label, null, icon)
            Ui.oneLine(r.title)
            if (src is LogSource.File) { r.title.typeface = Ui.mono(this); r.title.ellipsize = TextUtils.TruncateAt.MIDDLE }
            r.trail(Controls.chevron(this))
            r.onClick { openLog(src) }
            r.contentDescription = label
            logs.body.addView(r, lp(MATCH, WRAP))
        }
        val open = Controls.row(this, getString(R.string.p5g_open_log_file), null, R.drawable.ic_cl_folder)
        open.trail(Controls.chevron(this))
        open.onClick { FilesEntry.open(this, sessionId, LOG_DIR) }
        open.contentDescription = getString(R.string.p5g_open_log_file)
        logs.body.addView(open, lp(MATCH, WRAP))
    }

    // ------------------------------------------------------------------------------------------------ actions
    private fun openLog(src: LogSource) {
        val h = hostId ?: return
        GlanceHub.recentLogs.note(h, src)
        LogLauncher.open(this, sessionId, h, src)
        renderLogs()
    }

    /** W-5: View log · Type restart in terminal (typed, never run: the user presses Enter in the terminal). */
    private fun unitSheet(unit: String) {
        val cmd = WsTyped.restartUnit(unit)
        Menus.show(stage, shown(unit), getString(R.string.p5g_unit_sheet_sub), listOf(
            MenuItem(R.drawable.ic_cl_filetext, getString(R.string.p5g_view_log)) { openLog(LogSource.Journal(unit)) },
            MenuItem(R.drawable.ic_cl_terminal, getString(R.string.p5g_type_restart), enabled = cmd != null,
                note = cmd?.let { getString(R.string.p5g_type_restart_note, GlanceFmt.captionCommand(it)) }) { if (cmd != null) WorkspaceEntry.typeInTerminal(this, sessionId, cmd) },
        ))
    }

    private fun containerSheet(c: Container) {
        val cmd = WsTyped.restartContainer(c.name)
        Menus.show(stage, shown(c.name), getString(R.string.cl_join_dot, stateWord(c.state), shown(c.image)), listOf(
            MenuItem(R.drawable.ic_cl_filetext, getString(R.string.p5g_view_logs)) { openLog(LogSource.Docker(c.name)) },
            MenuItem(R.drawable.ic_cl_terminal, getString(R.string.p5g_type_restart), enabled = cmd != null,
                note = cmd?.let { getString(R.string.p5g_type_restart_note, GlanceFmt.captionCommand(it)) }) { if (cmd != null) WorkspaceEntry.typeInTerminal(this, sessionId, cmd) },
        ))
    }

    private fun intervalLabel(i: GlanceInterval): String = getString(when (i) {
        GlanceInterval.S10 -> R.string.p5g_interval_10
        GlanceInterval.S30 -> R.string.p5g_interval_30
        GlanceInterval.OFF -> R.string.p5g_interval_off
    })

    private fun moreMenu() {
        Menus.show(stage, getString(R.string.p5g_title), null, listOf(
            MenuItem(R.drawable.ic_cl_history, getString(R.string.p5g_interval_menu, intervalLabel(interval))) { intervalSheet() },
            MenuItem(R.drawable.ic_cl_info, getString(R.string.p5g_about)) { aboutSheet() },
        ))
    }

    private fun intervalSheet() {
        val sh = Sheet(stage)
        sh.header(getString(R.string.p5g_interval_title), getString(R.string.p5g_interval_sub))
        for (i in GlanceInterval.values()) {
            val r = RadioRow(this, intervalLabel(i), if (i == GlanceInterval.OFF) getString(R.string.p5g_interval_off_desc) else null)
            r.checked = i == interval
            r.setOnClickListener { Haptics.tick(it); interval = i; sh.dismiss(); schedule() }
            sh.body.addView(r, lp(MATCH, WRAP))
        }
        sh.show()
    }

    /** W-13: what is read, when, and why a value can be "—" (with this server's current reasons). */
    private fun aboutSheet() {
        val sh = Sheet(stage)
        sh.header(getString(R.string.p5g_about), getString(R.string.p5g_about_sub))
        for (id in intArrayOf(R.string.p5g_about_what, R.string.p5g_about_when, R.string.p5g_about_cpu, R.string.p5g_about_dash)) {
            sh.body.addView(Ui.text(this, getString(id), Type.BODY_SM, R.color.cl_text), lp(MATCH, WRAP).m(this, 20, 4, 20, 8))
        }
        val st = store.state(sessionId)
        val s = st?.snapshot
        val reasons = ArrayList<String>()
        fun miss(labelId: Int, m: Missing?) { reasons.add(getString(R.string.p5g_missing_a11y, getString(labelId), GlanceHub.why(this, m))) }
        if (s == null) miss(R.string.p5g_health, Missing.LOADING)
        else {
            val m = missingOf(st)
            if (st.cpuPct == null) miss(R.string.p5g_cpu, st.cpuMissing)
            if (s.uptimeSec == null) miss(R.string.p5g_uptime, m)
            if (s.load1 == null) miss(R.string.p5g_load, m)
            if (GlanceRules.memPct(s) == null) miss(R.string.p5g_memory, m)
            if (s.disks.isEmpty()) miss(R.string.p5g_disks, m)
        }
        if (reasons.isNotEmpty()) {
            sh.body.addView(Ui.text(this, getString(R.string.p5g_about_now), Type.SECTION, R.color.cl_muted).apply { isAccessibilityHeading = true },
                lp(MATCH, WRAP).m(this, 20, 8, 20, 4))
            for (r in reasons) sh.body.addView(Ui.text(this, r, Type.BODY_SM, R.color.cl_text), lp(MATCH, WRAP).m(this, 20, 2, 20, 6))
        }
        sh.show()
    }

    companion object {
        const val EXTRA_SESSION = "com.lulabs.consolu.extra.GLANCE_SESSION_ID"
        const val EXTRA_HOST = "com.lulabs.consolu.extra.GLANCE_HOST_ID"
        private const val SI_SESSION = "glance.session"
        private const val SI_HOST = "glance.host"
        private const val CARD_SLOTS = 8
        private const val LOG_DIR = "/var/log"
        /** GitCommands.probeMany takes ≤ 12 dirs (WORKSPACE_CONTRACT §2). */
        private const val MAX_PROJECTS = 12

        /** ⋮ Refresh interval, process-wide, memory only (like the values, W-6). */
        var interval: GlanceInterval = GlanceInterval.DEFAULT

        fun intent(ctx: Context, sessionId: String, hostId: String): Intent =
            Intent(ctx, GlanceActivity::class.java).putExtra(EXTRA_SESSION, sessionId).putExtra(EXTRA_HOST, hostId)
    }
}

package com.lulabs.consolu.ui.files

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.AbsListView
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import com.lulabs.consolu.R
import com.lulabs.consolu.core.sftp.ConflictPolicy
import com.lulabs.consolu.core.sftp.EntryType
import com.lulabs.consolu.core.sftp.FsCancel
import com.lulabs.consolu.core.sftp.FsError
import com.lulabs.consolu.core.sftp.FsException
import com.lulabs.consolu.core.sftp.RemoteEntry
import com.lulabs.consolu.core.sftp.RemoteFs
import com.lulabs.consolu.core.sftp.TransferJob
import com.lulabs.consolu.core.sftp.TransferKind
import com.lulabs.consolu.core.sftp.TransferState
import com.lulabs.consolu.core.sftp.TransferStatus
import com.lulabs.consolu.service.SessionInfo
import com.lulabs.consolu.service.SessionState
import com.lulabs.consolu.ui.common.BaseActivity
import com.lulabs.consolu.ui.common.Bg
import com.lulabs.consolu.ui.common.MenuItem
import com.lulabs.consolu.ui.common.Menus
import com.lulabs.consolu.ui.common.ThemeApply
import com.lulabs.consolu.ui.files.model.Crumb
import com.lulabs.consolu.ui.files.model.Crumbs
import com.lulabs.consolu.ui.files.model.DockerPick
import com.lulabs.consolu.ui.files.model.FileKinds
import com.lulabs.consolu.ui.files.model.FilesFollow
import com.lulabs.consolu.ui.files.model.FsPath
import com.lulabs.consolu.ui.files.model.HostLabel
import com.lulabs.consolu.ui.files.model.HostPrefs
import com.lulabs.consolu.ui.files.model.Listing
import com.lulabs.consolu.ui.files.model.ListingBuffer
import com.lulabs.consolu.ui.files.model.Names
import com.lulabs.consolu.ui.files.model.NavStack
import com.lulabs.consolu.ui.files.model.Project
import com.lulabs.consolu.ui.files.model.ProjectLabel
import com.lulabs.consolu.ui.files.model.QuickChips
import com.lulabs.consolu.ui.files.model.RepoHints
import com.lulabs.consolu.ui.files.model.SavedOpen
import com.lulabs.consolu.ui.files.model.ScreenChrome
import com.lulabs.consolu.ui.files.model.Selection
import com.lulabs.consolu.ui.files.model.SortKey
import com.lulabs.consolu.ui.files.model.TransferPlan
import com.lulabs.consolu.ui.files.model.WsEntryRules
import com.lulabs.consolu.ui.kit.BackHandle
import com.lulabs.consolu.ui.kit.CDialog
import com.lulabs.consolu.ui.kit.ChordSets
import com.lulabs.consolu.ui.kit.CSwitch
import com.lulabs.consolu.ui.kit.Controls
import com.lulabs.consolu.ui.kit.EmptyState
import com.lulabs.consolu.ui.kit.FieldRow
import com.lulabs.consolu.ui.kit.Haptics
import com.lulabs.consolu.ui.kit.Motion
import com.lulabs.consolu.ui.kit.NoAutofillEditText
import com.lulabs.consolu.ui.kit.Sheet
import com.lulabs.consolu.ui.kit.StackRow
import com.lulabs.consolu.ui.kit.Type
import com.lulabs.consolu.ui.kit.Ui
import com.lulabs.consolu.ui.kit.Ui.MATCH
import com.lulabs.consolu.ui.kit.Ui.WRAP
import com.lulabs.consolu.ui.kit.Ui.dp
import com.lulabs.consolu.ui.kit.Ui.lp
import com.lulabs.consolu.ui.kit.Ui.m
import com.lulabs.consolu.ui.kit.spinner
import com.lulabs.consolu.ui.workspace.WorkspaceBar
import com.lulabs.consolu.ui.workspace.WorkspaceEntry
import com.lulabs.consolu.ui.workspace.WorkspaceNav
import java.time.ZoneId
import com.lulabs.consolu.ui.common.Fmt

/*
 * Consolu 0.2 Files (lane files-ui; mocks 04 / 05; CX File Explorer as the UX bar). One screen per session:
 * host chip · breadcrumb · quick paths · sorted, filterable, virtualised list (framework ListView; grid = rows of
 * cells) · FAB (new file / folder / upload) · file sheet · multi-select with a bottom bar · folder-picker mode for
 * Copy / Move · root mode with a persistent banner · Transfers sheet. The SFTP client and the queue live in [FilesHub].
 */
class FilesActivity : BaseActivity(), FilesHub.ConnListener {

    data class Pick(val move: Boolean, val items: List<RemoteEntry>, val fromDir: String, val asRoot: Boolean)

    private enum class Load { IDLE, LOADING, OK, ERROR }

    internal lateinit var sessionId: String
    internal var conn: FilesHub.Conn? = null
    internal var asRoot = false
    internal var path: String = ""
    internal var all: List<RemoteEntry> = emptyList()
    internal var prefs = HostPrefs()
    private var hostId: String? = null
    private var hostName: String = ""
    /** files10 (emu34 N1): the server this screen showed, kept across a process restart (the session isn't). */
    private var savedHostId: String? = null
    private var savedHostName: String? = null
    private var hostLabelKnown = false
    private val nav = NavStack()
    private var shown: List<RemoteEntry> = emptyList()
    private var load = Load.IDLE
    private var loadError: Throwable? = null
    private var loadGen = 0
    private var loadCancel: FsCancel? = null
    private val buffer = ListingBuffer()
    private var query = ""
    /** 1.2.39 C74-B (fix101 item 1): the last card pull gate line logged (renderContent logs only a change). */
    private var cardGateLogged: String? = null
    internal val selection = Selection()
    internal var pick: Pick? = null
    private var pendingAnchor: NavStack.Frame? = null
    private var highlightPath: String? = null
    internal var focusPath: String? = null
    private var initialPath: String? = null
    private var restoredNav: String? = null
    private var lastPhase: FilesHub.Phase? = null
    private val main = Handler(Looper.getMainLooper())
    private val zone: ZoneId = ZoneId.systemDefault()
    private var unobserve: (() -> Unit)? = null
    private var unobserveSaved: (() -> Unit)? = null
    /** 0.5 backup05 REQUEST (C12): a Backup restore (or another Files screen) changed this host's pins/labels. */
    private var unobserveProjects: (() -> Unit)? = null
    /** fix20-host (RC19-P01): an editor save touched this folder while the screen was in the background. */
    private var reloadOnResume = false
    private val jobStatus = HashMap<String, TransferStatus>()
    /** Share groups: job ids → cache files, launched together when all are done. */
    private class ShareGroup(val ids: MutableSet<String>, val files: MutableMap<String, java.io.File>,
                             val sinks: List<CacheSink> = emptyList())
    private val shares = ArrayList<ShareGroup>()
    /** fix10 S2: single-item DELETE jobs whose outcome gets its own snack (a multi delete reports through Transfers). */
    private val singleDeletes = HashSet<String>()
    private var reloadQueued: Runnable? = null
    private var gridCols = 2

    // views
    private lateinit var root: FrameLayout
    private lateinit var col: LinearLayout
    private lateinit var topBar: LinearLayout
    private lateinit var hostChip: LinearLayout
    private lateinit var hostDot: Controls.StatusDot
    private lateinit var hostLabel: TextView
    private lateinit var viewToggle: ImageView
    private lateinit var transfersBtn: FrameLayout
    private lateinit var transfersBadge: TextView
    private lateinit var selBar: LinearLayout
    private lateinit var selCount: TextView
    private lateinit var selAllBtn: ImageView
    private lateinit var pickBar: LinearLayout
    private lateinit var pickTitle: TextView
    private lateinit var pickSub: TextView
    private lateinit var filterRow: LinearLayout
    private lateinit var filterEdit: NoAutofillEditText
    private lateinit var rootBanner: LinearLayout
    private lateinit var crumbBar: LinearLayout
    private lateinit var chipsRow: LinearLayout
    private lateinit var chipsScroll: HorizontalScrollView
    private lateinit var metaRow: LinearLayout
    private lateinit var searchBtn: View
    private lateinit var moreBtn: View
    private lateinit var statusBanner: LinearLayout
    private lateinit var statusText: TextView
    private lateinit var metaLeft: TextView
    private lateinit var sortBtn: TextView
    private lateinit var list: ListView
    private lateinit var pull: PullRefresh
    /** 1.2.32 C67-B: the pull around [stateBox] (shown with it). */
    private lateinit var statePull: PullRefresh
    /** 1.2.32 C67-B: the folder a state-card pull re-lists (its card is kept only for that folder). */
    private var statePullPath: String? = null
    private lateinit var stateBox: FrameLayout
    private lateinit var bottomBar: com.lulabs.consolu.ui.kit.FitRow // 1.0 fix41: its labels share one fitted size
    private lateinit var pickActions: LinearLayout
    private lateinit var pickGo: TextView
    private lateinit var fab: FrameLayout
    private val adapter = Adapter()
    private var navInset = 0
    private var fabShown = true
    private lateinit var backHandle: BackHandle
    /** 0.3 nav03: the workspace bar (Terminal · Files · Editor), hidden while selecting / picking a folder. */
    private lateinit var wbar: WorkspaceBar
    /** nav03 (WorkspaceNav): this screen's session, null before onCreate set it. */
    internal val navSessionId: String? get() = if (::sessionId.isInitialized) sessionId else null

    /**
     * nav03 (E05): a system Back that no handler of this screen took (top folder, nothing selected / picked / filtered)
     * ends here through the Activity's default callback: Hosts, like the bar's ←, not the screen below.
     */
    override fun finishAfterTransition() {
        if (!isFinishing && !isDestroyed && ::sessionId.isInitialized) { WorkspaceNav.leaveToHome(this); return }
        super.finishAfterTransition()
    }

    // ------------------------------------------------------------------------------------------------ lifecycle
    override fun onCreate(savedInstanceState: Bundle?) {
        ThemeApply.apply(this)
        super.onCreate(savedInstanceState)
        com.lulabs.consolu.ui.workspace.WorkspaceNav.install(this) // nav03: workspace bar tabs + Back to Hosts
        setTitle(R.string.fl_title) // fix10 N13: TalkBack announces "Files", not the app name (no manifest label)
        FilesHub.init(this)
        val sid = savedInstanceState?.getString(SI_SESSION) ?: intent.getStringExtra(EXTRA_SESSION)
        if (sid == null) { finish(); return }
        sessionId = sid
        initialPath = savedInstanceState?.getString(SI_PATH) ?: intent.getStringExtra(EXTRA_PATH)
        restoredNav = savedInstanceState?.getString(SI_NAV)
        asRoot = savedInstanceState?.getBoolean(SI_ROOT) ?: false
        query = savedInstanceState?.getString(SI_QUERY) ?: ""
        savedHostId = savedInstanceState?.getString(SI_HOST_ID)
        savedHostName = savedInstanceState?.getString(SI_HOST_NAME)
        build()
        backHandle = BackHandle(this, { onBackStep() })
        bindSession()
        unobserve = FilesHub.observeTransfers { onTransfers(it) }
        unobserveSaved = FilesHub.observeSaved { h, paths -> onEditorSaved(h, paths) } // fix20-host (RC19-P01)
        unobserveProjects = Projects.observe { h -> onProjectsChanged(h) } // 0.5 backup05 REQUEST
        com.lulabs.consolu.ui.port.Backend.sessions(this).addListener(sessionsWatch) // fix19 (RC18-E04)
        bindChords()
    }

    /**
     * keys04 (0.4 P-10): Files shortcuts (ui/kit/ChordSets.FILES), the same calls as the touch path. A row is usable only
     * while its button is: the filter (top bar) and the workspace-bar tabs hide during a selection or a move / copy pick.
     */
    private fun bindChords() {
        stage.keys.bind(ChordSets.FILES, available = { id ->
            val plain = !selection.active && pick == null
            when (id) {
                ChordSets.FILES_PARENT -> path.isNotEmpty() && path != "/"
                ChordSets.FILES_FILTER -> path.isNotEmpty() && plain
                ChordSets.FILES_TERMINAL, ChordSets.FILES_EDITOR -> plain
                else -> path.isNotEmpty()
            }
        }) { id ->
            when (id) {
                ChordSets.FILES_FILTER -> toggleFilter(true)
                ChordSets.FILES_PARENT -> go(FsPath.parent(path), highlight = path)
                ChordSets.FILES_REFRESH, ChordSets.FILES_REFRESH_F5 -> refresh()
                ChordSets.FILES_TERMINAL -> onWbarTab(WorkspaceBar.Tab.TERMINAL)
                ChordSets.FILES_EDITOR -> onWbarTab(WorkspaceBar.Tab.EDITOR)
            }
        }
    }

    // ------------------------------------------------------------------------------------------------ follow (fix19)
    /**
     * fix19 (RC18-E04): while this screen's connection is ENDED, a CONNECTED session of the same host (the editor's
     * Reconnect opens a new one; a Retry on the terminal's card revives the same id) takes over in the same folder: the
     * signal the terminal follows (SessionListener.onSessionsChanged, main thread). Files attaches to that live session
     * (a lease + its SFTP channel), never connects by itself. Rule + loop guard: model/FilesFollow (JVM-tested).
     */
    private val sessionsWatch = object : com.lulabs.consolu.service.SessionListener {
        override fun onSessionsChanged(sessions: List<SessionInfo>) = followSession(sessions)
    }
    private val followGuard = FilesFollow.Guard()

    private fun followSession(sessions: List<SessionInfo>) {
        if (isFinishing || isDestroyed || !::sessionId.isInitialized) return
        val ph = when (conn?.phase) {
            FilesHub.Phase.ENDED -> FilesFollow.Phase.ENDED
            FilesHub.Phase.FAILED -> FilesFollow.Phase.FAILED // fix20-host (fix19 R-2)
            else -> FilesFollow.Phase.LIVE
        }
        val next = FilesFollow.target(ph, hostId, sessionId,
            sessions.map { FilesFollow.S(it.id, it.host.id, it.state == SessionState.CONNECTED) }, noSftp = conn?.noSftp == true) ?: return
        if (!followGuard.allow(next, SystemClock.uptimeMillis())) return
        Log.i(TAG, "follow: ${if (next == sessionId) "same session" else "new session"} of this host")
        // Folder, back stack, list and root mode stay: on OPEN the same folder reloads (onConn: keepList); a root view
        // that has no root channel on the new connection says so and leaves root mode there (fl_root_leave).
        saveAnchor()
        conn?.let { FilesHub.detach(it, this) }
        loadCancel?.cancel()
        sessionId = next
        selection.clear(); pick = null
        bindSession()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val sid = intent.getStringExtra(EXTRA_SESSION) ?: return
        val p = intent.getStringExtra(EXTRA_PATH)
        if (sid != sessionId) { switchSession(sid, p); return }
        // fix10 RC9-E04: "~" / "~/sub" from the terminal prompt; unresolvable (home unknown) = stay where we are.
        // fix10b RC9-E22: with CLEAR_TOP this screen is now reused far more often; a path that arrives while the channel
        // is still opening (or reopening) is kept and opened once it is (onConn OPEN), instead of being dropped.
        val c = conn
        if (p == null) return
        if (c?.isOpen == true) { FsPath.expandTilde(p, c.home)?.let { go(it, jump = true) }; return }
        if (path.isEmpty()) initialPath = p else pendingPath = p
    }

    /** fix10b RC9-E22: a path handed over (onNewIntent) while the channel wasn't open; opened on the next OPEN. */
    private var pendingPath: String? = null
    /** 1.2.21 C55-B (rev-vc67 NIT-2): Browse as root was asked for while the connection wasn't OPEN (or got superseded). */
    // 1.2.22 C56-B (rev-vc68 NIT-2): the request expires after FilesOpenGen.ROOT_PENDING_MS (or when the screen is left,
    // onStop) instead of switching to root by itself minutes later; setting it stamps the time, arms the expiry and
    // re-renders an open ⋮ sheet's root row (NIT-C)
    private var pendingRoot = false
        set(v) {
            field = v
            rootCappedOpen = false // C59-B2: only the capped re-ask branch sets it, right after this setter
            main.removeCallbacks(rootExpiry)
            if (v) { pendingRootAt = SystemClock.elapsedRealtime(); main.postDelayed(rootExpiry, FilesOpenGen.ROOT_PENDING_MS) }
            else pendingRootAt = -1L
            refreshRootRow()
            renderLostLine() // 1.2.23 C57-B (scope a): the reconnect banner says a request waits
        }
    private var pendingRootAt = -1L
    /**
     * 1.2.24 C59-B2 (rev-vc71 NIT-8): the request was parked by the re-ask cap while the Conn still read OPEN — no OPEN
     * transition may follow, so its expiry must say so too (before, rootExpiry saw OPEN and dropped it silently).
     */
    private var rootCappedOpen = false
    /** 1.2.24 C59-B (fix87 item 7): the queued Browse as root was cancelled — 8 s snack + one ConsoluConn line. */
    private fun rootExpiredSnack(why: String) {
        try { Log.i(com.lulabs.consolu.service.SessionManager.CONN_LOG_TAG, "files root request expired s=$sessionId via=$why") } catch (_: Throwable) { }
        stage.snack(getString(R.string.fl_root_expired), durationMs = FilesOpenGen.ROOT_EXPIRED_SNACK_MS)
    }
    private val rootExpiry = Runnable {
        if (!pendingRoot || isDestroyed) return@Runnable
        val capped = rootCappedOpen
        pendingRoot = false
        // 1.2.24 C59-B (fix87 item 7): 8 s (was the 3.2 s default — gone between the test phone harness's samples) + a log line
        // 1.2.24 C59-B2 (rev-vc71 NIT-8): also when the cap parked it with the Conn OPEN (FilesOpenGen.expirySnack)
        if (FilesOpenGen.expirySnack(lifecycleResumed, conn?.phase == FilesHub.Phase.OPEN, capped)) rootExpiredSnack("timer")
    }
    /** 1.2.22 C56-B (NIT-C): the ⋮ sheet that is up (null = none) and where its root row sits, so it re-renders live. */
    private var moreSheet: Sheet? = null
    private var rootRowAt = -1
    private var rootRowShown: FilesOpenGen.RootRow? = null

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (!::sessionId.isInitialized) return
        outState.putString(SI_SESSION, sessionId)
        if (path.isNotEmpty()) outState.putString(SI_PATH, path)
        saveAnchor()
        outState.putString(SI_NAV, nav.encode())
        outState.putBoolean(SI_ROOT, asRoot)
        outState.putString(SI_QUERY, query)
        (hostId ?: savedHostId)?.let { outState.putString(SI_HOST_ID, it) }
        (if (hostLabelKnown) hostName else savedHostName)?.takeIf { it.isNotBlank() }?.let { outState.putString(SI_HOST_NAME, it) }
    }

    override fun onDestroy() {
        // fix10 NIT-2-06: Share copies the receiving app has had for an hour go now, not at the next cold start.
        if (isFinishing) { val app = applicationContext; Bg.run({ ShareCache.sweep(app, maxAgeMs = 3600_000L) }) { } }
        unobserve?.invoke(); unobserve = null
        unobserveSaved?.invoke(); unobserveSaved = null
        unobserveProjects?.invoke(); unobserveProjects = null
        com.lulabs.consolu.ui.port.Backend.sessions(this).removeListener(sessionsWatch) // fix19
        loadCancel?.cancel()
        conn?.let { FilesHub.detach(it, this) }
        main.removeCallbacksAndMessages(null)
        if (::backHandle.isInitialized) backHandle.disable()
        super.onDestroy()
    }

    override fun onLayoutConfigChanged(c: Configuration) {
        val cols = computeCols()
        if (cols != gridCols) { gridCols = cols; adapter.notifyDataSetChanged() }
        crumbBar.post { renderCrumbs() }
        if (::backHandle.isInitialized) renderChrome() // fix10b RC9-E23: the list/grid toggle moves between the bar and ⋮ with the width
    }

    private fun bindSession() {
        val s = FilesHub.session(this, sessionId)
        hostId = s?.host?.id
        // files10 (emu34 N1): after a crash restart the session is gone; never show a blank server name
        val stored = if (s?.host == null) (hostId ?: savedHostId)?.let { id ->
            try { com.lulabs.consolu.data.AppStores.get(this).hosts.get(id)?.displayName } catch (_: Exception) { null }
        } else null
        val picked = HostLabel.pick(s?.host?.displayName, stored, savedHostName)
        hostLabelKnown = picked != null
        hostName = picked ?: getString(R.string.p10f_this_server)
        if (picked != null) savedHostName = picked
        if (hostId != null) savedHostId = hostId
        prefs = hostId?.let { FilesHub.prefs(this, it) } ?: HostPrefs()
        hostLabel.text = hostName
        hostChip.contentDescription = getString(R.string.fl_host_chip_a11y, hostName)
        if (restoredNav != null) { nav.restore(restoredNav); restoredNav = null }
        renderChrome()
        conn = FilesHub.attach(this, sessionId, this)
        onConn(conn!!)
    }

    private fun switchSession(sid: String, p: String?) {
        saveAnchor(); persistLast()
        conn?.let { FilesHub.detach(it, this) }
        loadCancel?.cancel()
        sessionId = sid
        asRoot = false; path = ""; all = emptyList(); shown = emptyList(); load = Load.IDLE
        selection.clear(); pick = null; query = ""; filterEdit.setText("")
        filterRow.visibility = View.GONE
        nav.restore(null)
        savedHostId = null; savedHostName = null // files10: a different server now
        initialPath = p
        pendingPath = null
        pendingRoot = false
        rootEnteringAt = -1L // 1.2.23 C57-B (NIT-1): an entry in flight belonged to the other session
        bindSession()
    }

    // ------------------------------------------------------------------------------------------------ connection
    override fun onConn(c: FilesHub.Conn) {
        if (c !== conn) return
        val prev = lastPhase
        lastPhase = c.phase
        // 1.2.32 C67-B2 (rev-vc79 SHOULD-1): leaving OPEN mid re-list stops both spinners at once, so the lost / ended card
        // below shows with no disc spinning over it (renderContent's keepCard also needs OPEN now)
        if (PullRules.stopOnPhase(pull.refreshing || statePull.refreshing, c.phase == FilesHub.Phase.OPEN)) pullDone()
        if (asRoot && !c.rootOpen && c.phase == FilesHub.Phase.OPEN && !c.rootWanted) {
            asRoot = false
            stage.snack(getString(R.string.fl_root_leave))
        }
        renderChrome()
        refreshRootRow() // 1.2.22 C56-B (NIT-C): an open ⋮ sheet follows the connection
        when (c.phase) {
            FilesHub.Phase.OPEN -> {
                // 1.2.23 C57-B (scope b): after a probe that got no answer (hung sudo) Files doesn't re-probe on every
                // change by itself — the row says so (NO_ANSWER) and a tap asks again
                if (c.rootProbe == null && !c.rootNoAnswer) FilesHub.probeRoot(c) { renderChrome(); refreshRootRow() }
                // 1.2.21 C55-B (rev-vc67 NIT-2): a root request remembered while not OPEN goes now (enterRoot probes first)
                // 1.2.22 C56-B (rev-vc68 NIT-2): only while it is still live (the handler's timer doesn't run in deep sleep)
                if (pendingRoot && !asRoot) {
                    val live = FilesOpenGen.pendingLive(pendingRootAt, SystemClock.elapsedRealtime())
                    // 1.2.23 C57-B (scope f, rev-vc69 NIT-2 ii): an expired request (deep sleep: the expiry timer didn't
                    // run) says it was cancelled instead of disappearing silently
                    val what = FilesOpenGen.pendingOnOpen(pendingRoot, asRoot, pendingRootAt, SystemClock.elapsedRealtime())
                    pendingRoot = false
                    if (live) main.post { if (!isDestroyed) enterRoot() }
                    else if (what == FilesOpenGen.PendingOnOpen.EXPIRED && lifecycleResumed) rootExpiredSnack("open")
                }
                // fix10b RC9-E22: a folder asked for (onNewIntent) while the channel was reopening.
                val pp = pendingPath
                if (pp != null && path.isNotEmpty()) {
                    pendingPath = null
                    FsPath.expandTilde(pp, c.home)?.let { go(it, jump = true); renderContent(); return }
                }
                if (path.isEmpty()) {
                    // fix10 RC9-E04: expand a leading "~" with the SFTP home; unresolvable = the old fallback order.
                    val start = FsPath.expandTilde(initialPath, c.home) ?: prefs.lastPath ?: c.home ?: "/"
                    initialPath = null
                    val frame = nav.current()
                    if (frame != null && frame.path == start) path = start else { nav.push(start); path = start }
                    pendingAnchor = nav.current()
                    reload(keepList = false)
                } else if (prev != FilesHub.Phase.OPEN || load == Load.IDLE) {
                    // Back after a drop / re-open: same folder, same scroll position.
                    saveAnchor(); pendingAnchor = nav.current()
                    reload(keepList = true)
                } else if (asRoot && c.rootOpen && load == Load.ERROR) reload(keepList = true)
            }
            // fix19 (RC18-E04): the host may already have a live session again (it reconnected before this one ended).
            FilesHub.Phase.ENDED -> main.post { followSession(com.lulabs.consolu.ui.port.Backend.sessions(this).sessions()) }
            // fix20-host (fix19 R-2): a FAILED channel follows a different live session of this host (never its own id).
            FilesHub.Phase.FAILED -> main.post { followSession(com.lulabs.consolu.ui.port.Backend.sessions(this).sessions()) }
            else -> {}
        }
        renderContent()
    }

    internal fun client(): RemoteFs? = conn?.client(asRoot)
    internal val queueSession: String get() = FilesHub.queueId(sessionId, asRoot)

    // ------------------------------------------------------------------------------------------------ build
    private fun build() {
        gridCols = computeCols()
        root = FrameLayout(this)
        root.setBackgroundColor(Ui.color(this, R.color.cl_bg))
        col = Ui.vbox(this)
        root.addView(col, Ui.flp(MATCH, MATCH))

        // top bar: back · host chip · search · list/grid · transfers · more
        topBar = Ui.hbox(this).apply { gravity = Gravity.CENTER_VERTICAL; minimumHeight = dp(this@FilesActivity, 56) }
        Ui.pad(topBar, 4, 4, 4, 4)
        // nav03 (E05): Back = Hosts (every workspace screen closes, sessions keep running; an editor with changes asks)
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
        // The chip keeps its pill size for short names and ellipsizes long ones. At 393 dp the slot is 185 dp (label
        // ~123 dp), 137 dp (label ~75 dp) while the transfers button shows: the frame takes the free width, the chip
        // wraps inside it, its label is the weighted child that shrinks.
        val chipSlot = FrameLayout(this)
        chipSlot.addView(hostChip, Ui.flp(WRAP, dp(this, 48), Gravity.START or Gravity.CENTER_VERTICAL))
        topBar.addView(chipSlot, lp(0, dp(this, 48), 1f).m(this, 4, 0, 4, 0))
        searchBtn = Controls.iconButton(this, R.drawable.ic_cl_search, getString(R.string.fl_filter)) { toggleFilter(true) }
        topBar.addView(searchBtn)
        viewToggle = Controls.iconButton(this, R.drawable.ic_fl_grid, getString(R.string.fl_view_grid)) { toggleGrid() }
        topBar.addView(viewToggle)
        transfersBtn = FrameLayout(this)
        transfersBtn.addView(Controls.iconButton(this, R.drawable.ic_fl_transfer, getString(R.string.fl_transfers)) { openTransfers() })
        transfersBadge = FilesUi.countBadge(this)
        transfersBtn.addView(transfersBadge, Ui.flp(WRAP, WRAP, Gravity.TOP or Gravity.END).m(this, 0, 6, 4, 0))
        transfersBtn.visibility = View.GONE
        topBar.addView(transfersBtn, lp(dp(this, 48), dp(this, 48)))
        moreBtn = Controls.iconButton(this, R.drawable.ic_cl_more, getString(R.string.fl_more)) { moreMenu() }
        topBar.addView(moreBtn)
        col.addView(topBar, lp(MATCH, WRAP))

        // selection bar (replaces the top bar)
        selBar = Ui.hbox(this).apply { gravity = Gravity.CENTER_VERTICAL; minimumHeight = dp(this@FilesActivity, 56); visibility = View.GONE }
        Ui.pad(selBar, 4, 4, 4, 4)
        selBar.addView(Controls.iconButton(this, R.drawable.ic_cl_x, getString(R.string.fl_end_selection)) { endSelection() })
        selCount = Ui.oneLine(Ui.text(this, "", Type.TITLE))
        selCount.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        selBar.addView(selCount, lp(0, WRAP, 1f).m(this, 8, 0, 8, 0))
        selAllBtn = Controls.iconButton(this, R.drawable.ic_fl_selectall, getString(R.string.fl_select_all)) { toggleSelectAll() }
        selBar.addView(selAllBtn)
        col.addView(selBar, lp(MATCH, WRAP))

        // picker bar (Copy / Move target)
        pickBar = Ui.hbox(this).apply { gravity = Gravity.CENTER_VERTICAL; minimumHeight = dp(this@FilesActivity, 56); visibility = View.GONE }
        Ui.pad(pickBar, 4, 4, 12, 4)
        pickBar.addView(Controls.iconButton(this, R.drawable.ic_cl_x, getString(R.string.cl_cancel)) { endPick() })
        val pcol = Ui.vbox(this)
        pickTitle = Ui.oneLine(Ui.text(this, "", Type.TITLE))
        pickSub = Ui.oneLine(Ui.text(this, "", Type.CAPTION, R.color.cl_muted))
        pcol.addView(pickTitle); pcol.addView(pickSub, lp(MATCH, WRAP).m(this, 0, 2, 0, 0))
        pickBar.addView(pcol, lp(0, WRAP, 1f).m(this, 8, 0, 0, 0))
        col.addView(pickBar, lp(MATCH, WRAP))

        // filter field
        filterRow = Ui.hbox(this).apply { gravity = Gravity.CENTER_VERTICAL; visibility = View.GONE }
        filterRow.background = Ui.round(this, Ui.color(this, R.color.cl_surface), 18f, Ui.color(this, R.color.cl_line))
        filterRow.addView(Ui.image(this, R.drawable.ic_cl_search, R.color.cl_muted, 20), lp(dp(this, 20), dp(this, 20)).m(this, 14, 0, 8, 0))
        filterEdit = NoAutofillEditText(this).apply {
            background = null
            hint = getString(R.string.fl_filter_hint)
            setHintTextColor(Ui.color(this@FilesActivity, R.color.cl_faint))
            setTextColor(Ui.color(this@FilesActivity, R.color.cl_text))
            textSize = 15f
            isSingleLine = true
            imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or
                android.text.InputType.TYPE_TEXT_VARIATION_URI
            contentDescription = getString(R.string.fl_filter)
            setPadding(0, dp(this@FilesActivity, 8), 0, dp(this@FilesActivity, 8))
            setOnEditorActionListener { _, _, _ -> hideIme(); true }
        }
        filterEdit.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) {
                val q = s?.toString() ?: ""
                if (q == query) return
                query = q
                main.removeCallbacks(filterRun); main.postDelayed(filterRun, 70)
            }
        })
        filterRow.addView(filterEdit, lp(0, WRAP, 1f))
        filterRow.addView(Controls.iconButton(this, R.drawable.ic_cl_x, getString(R.string.fl_clear_filter), R.color.cl_muted) { toggleFilter(false) })
        filterRow.minimumHeight = dp(this, 48)
        col.addView(filterRow, lp(MATCH, WRAP).m(this, 12, 2, 12, 6))

        // root banner
        // 1.0 fix46 (header audit H): the root warning is never cut — it had maxLines = 2, so from about 1.15× text size
        // (and at Largest: ≈ 650 dp of text in a 122 dp column) 「…The server won't stop any change.」 lost its end. No line
        // cap now, and at large text 「Leave root」 goes under the text (StackRow) when a word wouldn't fit beside it.
        val banner = StackRow(this).apply { visibility = View.GONE }
        rootBanner = banner
        rootBanner.background = Ui.round(this, FilesUi.tileBg(this, R.color.cl_access_soft), 14f, Ui.color(this, R.color.cl_access))
        Ui.pad(rootBanner, 12, 0, 4, 0)
        rootBanner.addView(Ui.image(this, R.drawable.ic_fl_root_b, R.color.cl_access, 20), lp(dp(this, 20), dp(this, 20)).m(this, 0, 0, 10, 0))
        val bannerCol = Ui.vbox(this)
        val bannerText = Ui.text(this, getString(R.string.fl_root_banner), Type.Style(13.5f, 600), R.color.cl_access)
        bannerCol.addView(bannerText, lp(MATCH, WRAP))
        rootBanner.addView(bannerCol, lp(0, WRAP, 1f).m(this, 0, 8, 6, 8))
        banner.texts(bannerCol, bannerText)
        banner.stackable(Controls.textButton(this, getString(R.string.fl_root_leave), R.color.cl_access, Type.BUTTON_SM) { leaveRoot() })
        // 1.1 fix47 (review-ux-vc44 UX44-2, option a): at Text size ≥ 1.5× 「Leave root」 always goes under the warning — beside
        // it, EN Largest kept every word whole but made a 5–7-line sliver; stacked it reads in 3 lines + the 48 dp button.
        banner.stackAtHuge = true
        rootBanner.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        col.addView(rootBanner, lp(MATCH, WRAP).m(this, 12, 0, 12, 4))

        // breadcrumb
        crumbBar = Ui.hbox(this).apply { gravity = Gravity.CENTER_VERTICAL }
        Ui.pad(crumbBar, 12, 0, 12, 0)
        crumbBar.minimumHeight = dp(this, 48) // fix10 S4
        crumbBar.addOnLayoutChangeListener { _, l, _, r, _, oldL, _, oldR, _ -> if (r - l != oldR - oldL) crumbBar.post { renderCrumbs() } }
        col.addView(crumbBar, lp(MATCH, WRAP))

        // quick chips
        chipsScroll = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; overScrollMode = View.OVER_SCROLL_NEVER }
        chipsRow = Ui.hbox(this).apply { gravity = Gravity.CENTER_VERTICAL }
        Ui.pad(chipsRow, 14, 0, 14, 0)
        chipsScroll.addView(chipsRow)
        col.addView(chipsScroll, lp(MATCH, WRAP))

        // status banner (reconnecting)
        statusBanner = Ui.hbox(this).apply { gravity = Gravity.CENTER_VERTICAL; visibility = View.GONE }
        statusBanner.background = Ui.round(this, Ui.color(this, R.color.cl_surface2), 14f)
        Ui.pad(statusBanner, 12, 8, 12, 8)
        statusBanner.addView(spinner(this, 16), lp(dp(this, 16), dp(this, 16)).m(this, 0, 0, 10, 0))
        statusText = Ui.text(this, "", Type.BODY_SM, R.color.cl_text)
        statusBanner.addView(statusText, lp(0, WRAP, 1f))
        statusBanner.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        col.addView(statusBanner, lp(MATCH, WRAP).m(this, 12, 4, 12, 2))

        // meta row: "7 items · 2 hidden" … sort
        val meta = Ui.hbox(this).apply { gravity = Gravity.CENTER_VERTICAL }
        Ui.pad(meta, 20, 0, 8, 0)
        metaLeft = Ui.oneLine(Ui.text(this, "", Type.CAPTION, R.color.cl_muted))
        metaLeft.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        meta.addView(metaLeft, lp(0, WRAP, 1f))
        sortBtn = Ui.text(this, "", Type.Style(12.5f, 600)).apply {
            gravity = Gravity.CENTER_VERTICAL
            minHeight = dp(this@FilesActivity, 48) // fix10 S4
            Ui.pad(this, 12, 0, 12, 0)
            background = Ui.ripple(this@FilesActivity, null, 14f, true)
            isClickable = true; isFocusable = true
            setOnClickListener { sortSheet() }
        }
        meta.addView(sortBtn, lp(WRAP, WRAP))
        metaRow = meta
        col.addView(meta, lp(MATCH, WRAP))

        // list + states
        val content = FrameLayout(this)
        list = ListView(this).apply {
            divider = null; dividerHeight = 0
            selector = android.graphics.drawable.ColorDrawable(0)
            cacheColorHint = 0
            clipToPadding = false
            isVerticalScrollBarEnabled = true
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            itemsCanFocus = true
            // fix40 (UX39-2): bottom padding = the gesture-bar inset only (layoutBottom); the FAB band is the footer below
            setPadding(dp(this@FilesActivity, 8), dp(this@FilesActivity, 2), dp(this@FilesActivity, 8), 0)
            // 1.0 fix40 (ux-vc39 UX39-2 = ux-1.0a UX10-7): the FAB band is a non-selectable footer row, so a short list
            // that fits the screen still scrolls its last row clear of the + FAB (58 dp FAB + 18 dp margin = 76 dp <
            // FAB_BAND_DP). Row positions are unchanged: no header, the footer is the last item; nothing casts the
            // ListView's adapter back to our Adapter (ListView wraps it in a HeaderViewListAdapter now).
            addFooterView(android.widget.Space(this@FilesActivity).apply {
                minimumHeight = dp(this@FilesActivity, FAB_BAND_DP)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, null, false)
            adapter = this@FilesActivity.adapter
        }
        list.setOnScrollListener(object : AbsListView.OnScrollListener {
            private var lastFirst = 0
            override fun onScrollStateChanged(v: AbsListView, s: Int) {}
            override fun onScroll(v: AbsListView, first: Int, visible: Int, total: Int) {
                if (first > lastFirst) showFab(false) else if (first < lastFirst) showFab(true)
                lastFirst = first
            }
        })
        pull = PullRefresh(this, list)
        pull.onRefresh = { refresh() }
        content.addView(pull, Ui.flp(MATCH, MATCH))
        stateBox = FrameLayout(this).apply { visibility = View.GONE }
        // 1.2.32 C67-B (test phone 1.2.25 「doesn't refresh on pull-down」): the state card (empty folder / no match / error) can be
        // pulled too — before, an empty folder hid the list and with it the only pull (PullRules.statePullable).
        statePull = PullRefresh(this, stateBox).apply { visibility = View.GONE; enabledPull = false }
        statePull.onRefresh = { statePullPath = path; refresh() }
        content.addView(statePull, Ui.flp(MATCH, MATCH))
        col.addView(content, lp(MATCH, 0, 1f))

        // bottom selection bar
        bottomBar = com.lulabs.consolu.ui.kit.FitRow(this).apply { gravity = Gravity.CENTER_VERTICAL; visibility = View.GONE }
        // 1.0 fix43 (dev-emu-vc40c N-2: 複製/移動/下載/刪除 at the 0.6 floor, 更多 full size, at 最大 zh): with baseline alignment
        // on, LinearLayout first measures each weighted 0-width cell UNSPECIFIED, so every label was re-measured at its own
        // natural width at its current size — a FitText then fits that width a step smaller, pass after pass, down to the
        // floor; the weighted pass refits them in order, so only the LAST cell (More) caught up before the bar's one settle.
        // Off: each cell is measured once at its real share (labels are centred in fixed-height cells; no baseline needed).
        bottomBar.isBaselineAligned = false
        bottomBar.background = Ui.roundCorners(this, Ui.color(this, R.color.cl_surface), 22f, 22f, 0f, 0f)
        bottomBar.elevation = Ui.dpF(this, 8f)
        Ui.pad(bottomBar, 6, 6, 6, 6)
        col.addView(bottomBar, lp(MATCH, WRAP))

        // picker actions
        // 1.0 fix46b (item 10): a PairRow — Cancel / 「Copy N items here」 stack at large text when a label would break inside
        // a word (「Can|cel」 at Largest EN 360)
        pickActions = com.lulabs.consolu.ui.kit.PairRow(this).apply { visibility = View.GONE }
        pickActions.background = Ui.roundCorners(this, Ui.color(this, R.color.cl_surface), 22f, 22f, 0f, 0f)
        pickActions.elevation = Ui.dpF(this, 8f)
        Ui.pad(pickActions, 16, 12, 16, 12)
        pickActions.addView(Controls.ghost(this, getString(R.string.cl_cancel)) { endPick() }, lp(0, WRAP, 1f).m(this, 0, 0, 10, 0))
        pickGo = Controls.primary(this, "") { confirmPick() }
        pickActions.addView(pickGo, lp(0, WRAP, 1.6f))
        col.addView(pickActions, lp(MATCH, WRAP))

        // 0.3 nav03: the workspace bar (mock 04 .wbar), under the list; the selection / pick bars replace it.
        wbar = WorkspaceBar(this, WorkspaceBar.appPalette(this))
        wbar.select(WorkspaceBar.Tab.FILES)
        wbar.onTab = { tab, _ -> onWbarTab(tab) }
        wbar.addOnLayoutChangeListener { _, _, t, _, b, _, ot, _, ob -> if (b - t != ob - ot) wbar.post { layoutBottom() } }
        col.addView(wbar, lp(MATCH, WRAP))

        // FAB
        fab = FrameLayout(this).apply {
            background = Ui.ripple(this@FilesActivity, Ui.oval(Ui.color(this@FilesActivity, R.color.cl_accent)), -1f, true)
            elevation = Ui.dpF(this@FilesActivity, 6f)
            isClickable = true; isFocusable = true
            contentDescription = getString(R.string.fl_fab_a11y)
            tooltipText = getString(R.string.fl_fab)
            addView(ImageView(this@FilesActivity).apply { setImageDrawable(Ui.icon(this@FilesActivity, R.drawable.ic_cl_plus_b, R.color.cl_on_accent)) },
                Ui.flp(dp(this@FilesActivity, 26), dp(this@FilesActivity, 26), Gravity.CENTER))
            setOnClickListener { Haptics.tap(it); fabMenu() }
        }
        root.addView(fab, Ui.flp(dp(this, 58), dp(this, 58), Gravity.BOTTOM or Gravity.END).m(this, 0, 0, 18, 18))

        root.setOnApplyWindowInsetsListener { _, insets ->
            val i = insets.getInsets(android.view.WindowInsets.Type.systemBars() or android.view.WindowInsets.Type.displayCutout())
            col.setPadding(i.left, i.top, i.right, 0)
            navInset = i.bottom
            rightInset = i.right
            bottomBar.setPadding(bottomBar.paddingLeft, dp(this, 6), bottomBar.paddingRight, dp(this, 6) + i.bottom)
            pickActions.setPadding(pickActions.paddingLeft, dp(this, 12), pickActions.paddingRight, dp(this, 12) + i.bottom)
            layoutBottom() // nav03: list padding, FAB and snack lift follow the workspace bar
            insets
        }
        stage.setContent(root)
        stage.snackLiftPx = dp(this, 74)
        if (query.isNotEmpty()) { filterRow.visibility = View.VISIBLE; filterEdit.setText(query) }
    }

    private val filterRun = Runnable { renderList(); renderMeta() }

    // ------------------------------------------------------------------------------------------------ workspace bar
    private var rightInset = 0

    /**
     * nav03: with the workspace bar on, it covers the gesture / nav bar (its own bottom padding), the list ends above it
     * and the FAB + snackbars sit above it; without it (selecting, picking) the old insets apply.
     */
    private fun layoutBottom() {
        if (!::wbar.isInitialized) return
        val on = wbar.visibility == View.VISIBLE
        wbar.setBottomInset(navInset)
        val barH = if (!on) 0 else if (wbar.height > 0) wbar.height else dp(this, WorkspaceBar.HEIGHT_DP) + navInset
        // fix40 (UX39-2): the FAB band moved into the list's footer row; the padding keeps only the gesture-bar inset
        val listBottom = if (on) 0 else navInset
        if (list.paddingBottom != listBottom) list.setPadding(list.paddingLeft, list.paddingTop, list.paddingRight, listBottom)
        val lp = fab.layoutParams as FrameLayout.LayoutParams
        val fb = dp(this, 18) + (if (on) barH else navInset)
        val fr = dp(this, 18) + rightInset
        if (lp.bottomMargin != fb || lp.rightMargin != fr) { lp.bottomMargin = fb; lp.rightMargin = fr; fab.requestLayout() }
        val lift = dp(this, 74) + (if (on) barH - navInset else 0)
        if (stage.snackLiftPx != lift) stage.snackLiftPx = lift
    }

    /** nav03: a workspace-bar tab. Files = this screen; Terminal / Editor = WorkspaceNav switches (state kept). */
    private fun onWbarTab(tab: WorkspaceBar.Tab) {
        when (tab) {
            WorkspaceBar.Tab.FILES -> {}
            WorkspaceBar.Tab.TERMINAL -> WorkspaceNav.terminalTab(this, sessionId)
            WorkspaceBar.Tab.EDITOR -> {
                val h = FilesHub.session(this, sessionId)?.host?.id
                // fix20-host (RC19-E01): nothing is being saved here — say how to get the editor back.
                if (h == null) { stage.snack(getString(R.string.ed_tab_reconnect)); return }
                WorkspaceNav.editorTab(this, sessionId, h, asRoot) {} // "Browse files" = this screen: the sheet just closes
            }
            WorkspaceBar.Tab.GLANCE -> { // 0.5 seam (C10, WORKSPACE_CONTRACT W-12)
                val h = FilesHub.session(this, sessionId)?.host?.id
                if (h == null) { stage.snack(getString(R.string.ed_tab_reconnect)); return }
                com.lulabs.consolu.ui.glance.GlanceLauncher.open(this, sessionId, h)
            }
        }
    }

    /** fix66 audit: at least 1 column — screenWidthDp can be 0 (undefined) or < 128 in a tiny window, and grid rows divide
     *  by this (i / gridCols), which would throw for 0. */
    private fun computeCols(): Int = ((Ui.widthDp(this) - 16) / 112).coerceAtLeast(1)

    private fun showFab(on: Boolean) {
        val want = on && !selection.active && pick == null && !dead() // fix10b RC9-E19: no + in an ended/failed session
        if (want == fabShown && fab.visibility == View.VISIBLE == want) return
        fabShown = want
        val off = (fab.height + (fab.layoutParams as FrameLayout.LayoutParams).bottomMargin).toFloat() // nav03: incl. the bar
        if (want) { fab.visibility = View.VISIBLE; fab.animate().translationY(0f).setDuration(Motion.STD).setInterpolator(Motion.decel).start() }
        else fab.animate().translationY(off).setDuration(Motion.STD).withEndAction { if (!fabShown) fab.visibility = View.INVISIBLE }.start()
    }

    private fun hideIme() {
        (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(filterEdit.windowToken, 0)
    }

    // ------------------------------------------------------------------------------------------------ chrome
    /** fix10b RC9-E19: the hub phase in [ScreenChrome] terms (null = not attached yet). */
    private fun chromePhase(): ScreenChrome.Phase? = conn?.phase?.let { ScreenChrome.Phase.valueOf(it.name) }
    private fun dead(): Boolean = ScreenChrome.dead(chromePhase())
    private fun chromeVis(): ScreenChrome.Vis = ScreenChrome.vis(chromePhase(), all.isNotEmpty(), Ui.widthDp(this),
        transfersShown = ::transfersBtn.isInitialized && transfersBtn.visibility == View.VISIBLE)

    internal fun renderChrome() {
        val c = conn
        val s = FilesHub.session(this, sessionId)
        // 1.2.21 C55-B (NIT-B): Files FAILED on a CONNECTED session is the file service, not the server: no red x
        hostDot.set(when (FilesOpenGen.hostDot(c?.phase?.name, s?.state == SessionState.CONNECTED)) {
            FilesOpenGen.HostDot.OK -> Controls.Dot.OK
            FilesOpenGen.HostDot.ERR -> Controls.Dot.ERR
            FilesOpenGen.HostDot.BUSY -> Controls.Dot.BUSY
        })
        // fix10b RC9-E19: an ended / failed session has no folder: its state card stands alone (host chip + transfers
        // stay). Nothing is left to select, pick into or filter, so those modes end here.
        val dead = dead()
        if (dead) {
            if (selection.active) { selection.clear(); adapter.notifyDataSetChanged() }
            pick = null
            if (filterRow.visibility == View.VISIBLE || query.isNotEmpty()) {
                hideIme(); filterRow.visibility = View.GONE
                if (query.isNotEmpty()) { query = ""; filterEdit.setText("") }
            }
        }
        val vis = chromeVis()
        val pathShown = if (vis.pathBar) View.VISIBLE else View.GONE
        crumbBar.visibility = pathShown; chipsScroll.visibility = pathShown; metaRow.visibility = pathShown
        searchBtn.visibility = if (vis.search) View.VISIBLE else View.GONE
        viewToggle.visibility = if (vis.viewToggleInBar) View.VISIBLE else View.GONE // fix10b RC9-E23: narrow bar → in ⋮
        moreBtn.visibility = if (vis.more) View.VISIBLE else View.GONE
        val sel = selection.active
        val pk = pick
        topBar.visibility = if (!sel && pk == null) View.VISIBLE else View.GONE
        selBar.visibility = if (sel) View.VISIBLE else View.GONE
        pickBar.visibility = if (pk != null) View.VISIBLE else View.GONE
        bottomBar.visibility = if (sel) View.VISIBLE else View.GONE
        pickActions.visibility = if (pk != null) View.VISIBLE else View.GONE
        val wv = if (!sel && pk == null) View.VISIBLE else View.GONE // nav03: the selection / pick bars take its place
        if (::wbar.isInitialized && wbar.visibility != wv) { wbar.visibility = wv; layoutBottom() }
        rootBanner.visibility = if (asRoot && !dead) View.VISIBLE else View.GONE
        viewToggle.setImageDrawable(Ui.icon(this, if (prefs.grid) R.drawable.ic_cl_list else R.drawable.ic_fl_grid, R.color.cl_text))
        viewToggle.contentDescription = getString(if (prefs.grid) R.string.fl_view_list else R.string.fl_view_grid)
        viewToggle.tooltipText = viewToggle.contentDescription
        val lost = c?.phase == FilesHub.Phase.LOST || (c?.phase == FilesHub.Phase.OPENING && all.isNotEmpty())
        statusBanner.visibility = if (lost && all.isNotEmpty()) View.VISIBLE else View.GONE
        statusText.text = lostText()
        if (sel) renderSelection()
        if (pk != null) renderPick()
        showFab(!sel && pk == null)
        // fix10b RC9-E19: in an ended / failed session Back leaves the screen (no stale folders to step through).
        backHandle.set(!dead && (sel || pk != null || filterRow.visibility == View.VISIBLE || nav.depth > 1))
        renderChips()
        renderSort()
    }

    private fun renderSort() {
        val k = prefs.sort.key
        val label = getString(when (k) {
            SortKey.NAME -> R.string.fl_sort_name; SortKey.SIZE -> R.string.fl_sort_size
            SortKey.MODIFIED -> R.string.fl_sort_modified; SortKey.TYPE -> R.string.fl_sort_type
        })
        sortBtn.text = label
        val d = Ui.icon(this, R.drawable.ic_cl_sort, R.color.cl_text); val sz = dp(this, 16); d.setBounds(0, 0, sz, sz)
        if (prefs.sort.descending) { /* the arrow glyph shows direction */ }
        sortBtn.setCompoundDrawablesRelative(d, null, null, null)
        sortBtn.compoundDrawablePadding = dp(this, 5)
        sortBtn.contentDescription = getString(R.string.fl_sort_a11y, label,
            getString(if (prefs.sort.descending) R.string.fl_sort_desc_short else R.string.fl_sort_asc_short))
    }

    private fun renderChips() {
        chipsRow.removeAllViews()
        val h = conn?.home
        fun add(v: View) { chipsRow.addView(v, lp(WRAP, WRAP).m(this, 0, 0, 8, 0)) }
        // 0.5 files05 (W-11): a pin chip is a project chip: its label, else the folder name (same-name folders show their
        // ~-path, ProjectLabel.chipTexts, JVM-tested); TalkBack "Project nginx, /etc/nginx"; long-press = the pin sheet.
        val projects = prefs.projects()
        val chipTitle = projects.map { it.path }.zip(ProjectLabel.chipTexts(projects, h)).toMap()
        // fix10 S3 + RC9-E02: Home -> pins -> /etc, /var/log (left out when pinned) -> Docker (QuickChips, JVM-tested).
        for (chip in QuickChips.plan(prefs.pinned)) when (chip) {
            is QuickChips.Chip.Home -> add(FilesUi.quickChip(this, getString(R.string.fl_chip_home), R.drawable.ic_cl_home) { go(h ?: "/", jump = true) })
            is QuickChips.Chip.Pin -> {
                val p = chip.path
                val title = chipTitle[p] ?: Names.visible(FsPath.tilde(p, h))
                val v = FilesUi.quickChip(this, title, R.drawable.ic_cl_star) { go(p, jump = true) }
                v.ellipsize = TextUtils.TruncateAt.MIDDLE; v.maxWidth = dp(this, 220)
                v.contentDescription = Projects.a11y(this, title, p)
                v.setOnLongClickListener { Haptics.longPress(it); pinSheet(p); true }
                Ui.a11yActions(v, longClick = getString(R.string.p5f_project_options))
                add(v)
            }
            is QuickChips.Chip.Fixed -> add(FilesUi.quickChip(this, chip.path,
                if (chip.path == "/etc") R.drawable.ic_cl_filecode else R.drawable.ic_cl_filetext) { go(chip.path, jump = true) })
            is QuickChips.Chip.Docker -> add(FilesUi.quickChip(this, getString(R.string.fl_chip_docker), R.drawable.ic_fl_containers) { docker() })
        }
    }

    // ------------------------------------------------------------------------------------------------ breadcrumb
    private fun renderCrumbs() {
        crumbBar.removeAllViews()
        if (path.isEmpty()) return
        val crumbs = Crumbs.of(path)
        val views = crumbs.mapIndexed { i, c -> crumbView(c, i == crumbs.size - 1) }
        val avail = crumbBar.width - crumbBar.paddingLeft - crumbBar.paddingRight
        val sepW = dp(this, 16)
        val unspec = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        val widths = views.map { it.measure(unspec, unspec); it.measuredWidth + sepW }
        val ell = crumbView(Crumb("…", "/", hidden = listOf(Crumb("x", "/"))), false).also { it.measure(unspec, unspec) }
        val fitN = if (avail <= 0) crumbs.size else Crumbs.fit(widths, ell.measuredWidth + sepW, avail)
        val shownCrumbs = Crumbs.collapse(crumbs, fitN)
        var used = 0
        shownCrumbs.forEachIndexed { i, c ->
            if (i > 0) { crumbBar.addView(Ui.image(this, R.drawable.ic_cl_chevr, R.color.cl_faint, 14), lp(dp(this, 14), dp(this, 14)).m(this, 1, 0, 1, 0)); used += sepW }
            val last = i == shownCrumbs.size - 1
            val v = crumbView(c, last)
            if (!last) { v.measure(unspec, unspec); used += v.measuredWidth }
            // The current folder gets what is left and ellipsizes in the middle.
            else if (avail > 0) v.maxWidth = (avail - used).coerceAtLeast(dp(this, 72))
            crumbBar.addView(v, lp(WRAP, WRAP))
        }
        crumbBar.contentDescription = getString(R.string.fl_path_a11y, path)
    }

    private fun crumbView(c: Crumb, current: Boolean): TextView {
        val tv = Ui.text(this, Names.visible(c.label), if (current) Type.Style(14f, 650) else Type.Style(14f, 400),
            when { current -> R.color.cl_accent_text; c.isRoot -> R.color.cl_text; else -> R.color.cl_muted })
        tv.gravity = Gravity.CENTER_VERTICAL
        tv.minHeight = dp(this, 48) // fix10 S4: 48 dp target, the pill stays 32 dp (8 dp inset top and bottom)
        // files10 P-1: "/" and "…" were ~25 dp wide; one-glyph crumbs get a 48 dp wide target (glyph centred in the pill)
        if (c.isRoot || c.isEllipsis) { tv.minWidth = dp(this, 48); tv.gravity = Gravity.CENTER }
        tv.maxLines = 1; tv.ellipsize = TextUtils.TruncateAt.MIDDLE
        Ui.pad(tv, 8, 0, 8, 0)
        if (c.isRoot) tv.typeface = Ui.mono(this)
        val fill = when {
            current -> FilesUi.tileBg(this, R.color.cl_accent_soft)
            c.isRoot -> Ui.color(this, R.color.cl_surface2)
            else -> 0
        }
        val pill = Ui.round(this, fill, 10f)
        tv.background = Ui.ripple(this, Ui.inset(this, pill, 0f, 8f), 10f, true)
        tv.isClickable = true; tv.isFocusable = true
        if (c.isEllipsis) {
            tv.contentDescription = getString(R.string.fl_crumb_more_a11y)
            tv.setOnClickListener {
                Menus.show(stage, getString(R.string.fl_crumb_more_title), null, c.hidden.reversed().map { h ->
                    MenuItem(R.drawable.ic_cl_folder, Names.visible(com.lulabs.consolu.core.sftp.SftpPaths.display(h.path))) { go(h.path) }
                })
            }
        } else {
            // fix42 (SEC40-2): spoken path cleaned like the crumb's own text (display only; go / copy keep c.path)
            tv.contentDescription = getString(R.string.fl_crumb_a11y,
                Names.visible(com.lulabs.consolu.core.sftp.SftpPaths.display(c.path)))
            if (current) tv.stateDescription = getString(R.string.fl_current) // files10 P-2: the folder you're in says so
            tv.setOnClickListener { if (c.path != path) go(c.path) }
            tv.setOnLongClickListener { Haptics.longPress(it); copyPath(c.path); true }
            Ui.a11yActions(tv, longClick = getString(R.string.fl_crumb_copy_action))
        }
        return tv
    }

    // ------------------------------------------------------------------------------------------------ navigation
    /** Open [target] (absolute, or relative to the current folder). */
    internal fun go(target: String, highlight: String? = null, jump: Boolean = false) {
        val p = FsPath.normalize(target, path.ifEmpty { "/" })
        if (selection.active) endSelection()
        saveAnchor()
        if (p == path && load != Load.ERROR) { highlightPath = highlight; reload(keepList = true); return }
        // files10 (dev-emu-vc35 N8): a jump keeps one Back step (the folder left, with its scroll), folder steps push
        if (jump) nav.jump(p, nav.current()) else nav.push(p, nav.current())
        path = p
        highlightPath = highlight
        pendingAnchor = null
        if (query.isNotEmpty()) toggleFilter(false)
        reload(keepList = false)
        renderChrome()
    }

    private fun onBackStep() {
        when {
            selection.active -> endSelection()
            pick != null && nav.depth <= 1 -> endPick()
            filterRow.visibility == View.VISIBLE -> toggleFilter(false)
            else -> {
                val prev = nav.pop()
                if (prev == null) { if (pick != null) endPick() else WorkspaceNav.leaveToHome(this); return } // nav03
                path = prev.path
                pendingAnchor = prev
                reload(keepList = false)
                renderChrome()
            }
        }
    }

    private fun saveAnchor() {
        if (!::list.isInitialized || shown.isEmpty()) return
        val first = list.firstVisiblePosition
        val v = list.getChildAt(0)
        val idx = if (prefs.grid) first * gridCols else first
        val e = shown.getOrNull(idx) ?: return
        // dev-emu-vc36 N9 (same root as the log viewer's): setSelectionFromTop measures from inside the top padding.
        // files10 (review-sec-vc37 NIT 2): only a laid-out first child has a top to measure; none = offset 0, not -paddingTop.
        nav.updateAnchor(e.path, if (v != null) v.top - list.paddingTop else 0)
    }

    private fun persistLast() {
        val id = hostId ?: return
        if (path.isEmpty() || asRoot) return
        prefs = prefs.copy(lastPath = path)
        FilesHub.savePrefs(this, id, prefs)
    }

    override fun onPause() { super.onPause(); lifecycleResumed = false; persistLast() }

    /** 1.2.22 C56-B (rev-vc68 NIT-2): leaving the screen drops a remembered Browse-as-root request (no snack). */
    override fun onStop() { pendingRoot = false; stopped = true; super.onStop() }

    /** 1.2.23 C57-B (scope f, rev-vc69 NIT-2 i): between onStop and onStart a probe / root open answer doesn't switch to root. */
    private var stopped = false

    override fun onStart() { super.onStart(); stopped = false }

    /**
     * fix20-host (RC19-P01): an editor save of a file in this folder (same host): reload now when this screen is in front
     * (split screen), else once it comes back — the row and its sheet then show the new size and time.
     */
    private fun onEditorSaved(savedHost: String, paths: List<String>) {
        if (isFinishing || isDestroyed) return
        if (!FilesFollow.refreshAfterSave(hostId, path, savedHost, paths)) return
        if (lifecycleResumed) scheduleReload() else reloadOnResume = true
    }

    /**
     * 0.5 backup05 REQUEST (C12): a Backup restore wrote this host's pins + labels while this screen was alive. Take
     * them from disk (sort, hidden files, grid and the last folder stay as this screen has them; a restore never moves
     * those), so this screen's next save can't write the old pins back over the restored ones. Our own saves land
     * here too and change nothing.
     */
    private fun onProjectsChanged(changedHost: String) {
        if (isFinishing || isDestroyed || changedHost != hostId) return
        val fresh = FilesHub.prefs(this, changedHost)
        if (fresh.pinned == prefs.pinned && fresh.labels == prefs.labels) return
        prefs = prefs.copy(pinned = fresh.pinned, labels = fresh.labels)
        renderChips()
    }

    private var lifecycleResumed = false

    override fun onResume() {
        super.onResume()
        lifecycleResumed = true
        if (reloadOnResume) { reloadOnResume = false; scheduleReload() }
    }

    internal fun refresh() { saveAnchor(); pendingAnchor = nav.current(); reload(keepList = true) }

    /** 1.2.32 C67-B: a listing (or a reload that started none) ended: both pulls stop spinning. */
    private fun pullDone() {
        if (pull.refreshing) pull.setRefreshing(false)
        if (statePull.refreshing) statePull.setRefreshing(false)
    }

    internal fun scheduleReload() {
        reloadQueued?.let { main.removeCallbacks(it) }
        val r = Runnable { reloadQueued = null; refresh() }
        reloadQueued = r
        main.postDelayed(r, 350)
    }

    // ------------------------------------------------------------------------------------------------ loading
    internal fun reload(keepList: Boolean) {
        // 1.2.32 C67-B: a reload that starts no listing ends the pull that asked for it (PullRules.endsAtOnce); before,
        // its spinner stayed up and a spinning pull refuses every later pull
        val c = conn ?: run { pullDone(); return }
        if (path.isEmpty()) { pullDone(); return }
        renderCrumbs(); crumbBar.post { renderCrumbs() }
        val fs = c.client(asRoot)
        if (fs == null) {
            if (c.phase == FilesHub.Phase.OPEN && asRoot) { FilesHub.openRoot(c) { err ->
                // 1.2.20 C54-B (rev-vc66 NIT-2): superseded by a reconnect → no error; the next OPEN reloads (onConn)
                when (FilesOpenGen.rootAnswer(err)) {
                    FilesOpenGen.RootAnswer.OK -> reload(keepList)
                    FilesOpenGen.RootAnswer.SUPERSEDED -> {}
                    FilesOpenGen.RootAnswer.FAILED -> rootFailed(err.orEmpty())
                }
            } }
            if (!keepList) { all = emptyList(); shown = emptyList(); adapter.notifyDataSetChanged() }
            load = Load.IDLE
            pullDone()
            renderContent()
            return
        }
        loadCancel?.cancel()
        val cancel = FsCancel(); loadCancel = cancel
        val gen = ++loadGen
        val dir = path
        buffer.reset()
        load = Load.LOADING
        loadError = null
        if (!keepList) { all = emptyList(); shown = emptyList(); adapter.notifyDataSetChanged() }
        renderContent()
        main.postDelayed({ if (gen == loadGen && load == Load.LOADING && all.isEmpty()) renderContent() }, 160)
        val t0 = SystemClock.uptimeMillis()
        Bg.run({
            fs.list(dir, cancel) { batch ->
                main.post {
                    if (gen != loadGen) return@post
                    if (buffer.add(batch, SystemClock.uptimeMillis()) && !keepList) { all = buffer.snapshot(); renderList(); renderMeta() }
                }
            }
        }) { r ->
            if (gen != loadGen) return@run
            pullDone()
            val v = r.getOrNull()
            if (v != null) {
                buffer.finish(v)
                all = v
                load = Load.OK
                noteRepo(dir, v) // 0.5 files05: a pinned folder's own listing with .git = a known repo (RepoHints)
                val t1 = SystemClock.uptimeMillis()
                renderList()
                Log.d(TAG, "listing n=${v.size} load=${t1 - t0}ms render=${SystemClock.uptimeMillis() - t1}ms")
                restoreAnchor()
                selection.retain(v.map { it.path })
                if (selection.active) renderSelection()
            } else {
                val e = r.exceptionOrNull()
                if (e is FsException && e.error == FsError.CANCELLED) return@run
                if (e is FsException && e.error == FsError.NOT_A_DIRECTORY && dir != "/") {
                    // A file path: show its folder with the file highlighted (FilesEntry.open with a file).
                    if (nav.pop() == null) nav.restore(null)
                    go(FsPath.parent(dir), highlight = dir); return@run
                }
                if (e is FsException && e.error == FsError.CONNECTION_LOST) { load = Load.IDLE; renderContent(); if (pick != null) renderPick(); return@run }
                load = Load.ERROR
                loadError = e
                if (!keepList || (e as? FsException)?.error != FsError.CONNECTION_LOST) { all = emptyList(); shown = emptyList() }
                adapter.notifyDataSetChanged()
            }
            renderMeta()
            renderContent()
            if (pick != null) renderPick() // fix10 RC9-E05: the "Copy/Move N items here" button follows the finished load
        }
    }

    private fun restoreAnchor() {
        val hl = highlightPath
        if (hl != null) {
            val i = Listing.indexOf(shown, hl)
            if (i >= 0) {
                focusPath = hl
                val row = if (prefs.grid) i / gridCols else i
                // fix17r (RC16-P01): notify BEFORE the scroll. Likely cause (read from the AdapterView source, not
                // device-verified): a notifyDataSetChanged() after setSelectionFromTop() can re-sync the ListView to
                // its OLD first row (AdapterView.rememberSyncState while children are still attached, e.g. Files
                // coming back to the front for "Show in Files"), so the list stayed at the top with the file under the
                // workspace bar (test phone vc16: 13 px of the row showed). revealRow() below corrects it either way.
                adapter.notifyDataSetChanged()
                list.setSelectionFromTop(row, dp(this, 72))
                revealRow(hl, i, row)
            }
            highlightPath = null
            pendingAnchor = null
            return
        }
        val a = pendingAnchor ?: run { list.setSelection(0); return }
        pendingAnchor = null
        val ap = a.anchorPath ?: run { list.setSelection(0); return }
        val i = Listing.indexOf(shown, ap)
        if (i < 0) { list.setSelection(0); return }
        val row = if (prefs.grid) i / gridCols else i
        list.setSelectionFromTop(row, a.anchorOffset)
    }

    /**
     * fix17r (RC16-P01): "Show in Files" (and every other highlight: a search hit's folder, a new file). Once the list
     * has laid out at its real size (this screen may still be coming back to the front), the row of [hl] is made fully
     * visible between the list's top and its bottom padding (= above the FAB; the workspace bar and the gesture bar sit
     * under the list), keeps its accent highlight for [revealMs] from then on, and gets keyboard focus (not in touch
     * mode) or TalkBack focus (touch exploration on). [i] = index in [shown], [row] = list row (grid: i / cols).
     */
    private fun revealRow(hl: String, i: Int, row: Int) {
        var tries = 0
        val l = object : android.view.ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                if (focusPath != hl || !list.isAttachedToWindow || shown.getOrNull(i)?.path != hl) {
                    // another folder / filter / sort meanwhile: no scroll there; drop the highlight without a re-bind
                    list.viewTreeObserver.removeOnPreDrawListener(this)
                    if (focusPath == hl) focusPath = null
                    return true
                }
                val v = list.getChildAt(row - list.firstVisiblePosition)
                if (v == null || list.height == 0) {
                    if (++tries > 3) { list.viewTreeObserver.removeOnPreDrawListener(this); endReveal(hl); return true }
                    // files10 (lint L2, kit10 gate 15:34): never ask the ListView for a row it doesn't have
                    // fix40 (UX39-2): our Adapter's rows — the ListView's count now includes the FAB-band footer
                    val rows = this@FilesActivity.adapter.count
                    if (rows <= 0 || row !in 0 until rows) { list.viewTreeObserver.removeOnPreDrawListener(this); endReveal(hl); return true }
                    list.setSelectionFromTop(row, dp(this@FilesActivity, 72))
                    return false // lay out again, check on the next pass
                }
                val top = list.paddingTop
                // fix40 (UX39-2): above the FAB band, as before (it was part of paddingBottom until the footer took it)
                val bottom = list.height - list.paddingBottom - dp(this@FilesActivity, FAB_BAND_DP)
                val dy = when {
                    v.height >= bottom - top -> v.top - top
                    v.bottom > bottom -> v.bottom - bottom
                    v.top < top -> v.top - top
                    else -> 0
                }
                if (dy != 0 && ++tries <= 3) { list.scrollListBy(dy); return false }
                list.viewTreeObserver.removeOnPreDrawListener(this)
                val target = if (prefs.grid) (v as? ViewGroup)?.getChildAt(i % gridCols) ?: v else v
                main.post { focusRevealed(target) }
                main.postDelayed({ endReveal(hl) }, revealMs)
                return true
            }
        }
        list.viewTreeObserver.addOnPreDrawListener(l)
    }

    /** fix17r: how long a revealed row keeps its accent highlight once it is on screen (was 1.6 s from the load). */
    private val revealMs = 2_400L

    /** Highlight off. Not while a layout is pending: a re-bind then would undo a scroll still waiting for it. */
    private fun endReveal(hl: String, wait: Int = 0) {
        if (focusPath != hl) return
        if (list.isLayoutRequested && wait < 10) { main.postDelayed({ endReveal(hl, wait + 1) }, 100); return }
        focusPath = null
        adapter.notifyDataSetChanged()
    }

    private fun focusRevealed(v: View) {
        if (!v.isAttachedToWindow) return
        if (!list.isInTouchMode) v.requestFocus()
        val am = getSystemService(android.view.accessibility.AccessibilityManager::class.java)
        if (am != null && am.isEnabled && am.isTouchExplorationEnabled)
            v.performAccessibilityAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null)
    }

    private fun renderList() {
        val t0 = SystemClock.uptimeMillis()
        shown = Listing.view(all, prefs.sort, query, prefs.showHidden)
        val dt = SystemClock.uptimeMillis() - t0
        if (all.size > 1000) Log.d(TAG, "view n=${all.size} shown=${shown.size} sort+filter=${dt}ms")
        list.isFastScrollEnabled = shown.size > 300
        adapter.notifyDataSetChanged()
        renderContent()
    }

    private fun renderMeta() {
        val counts = Listing.counts(all, shown)
        val s = FilesUi.sep(this)
        val sb = StringBuilder(Fmt.plural(this@FilesActivity, R.plurals.fl_items, counts.shown, counts.shown))
        if (counts.hidden > 0) sb.append(s).append(Fmt.plural(this@FilesActivity, R.plurals.fl_hidden_count, counts.hidden, counts.hidden))
        if (load == Load.LOADING && all.isNotEmpty()) sb.append(s).append(getString(R.string.fl_loading_more))
        metaLeft.text = if (path.isEmpty() || (load != Load.OK && all.isEmpty())) "" else sb
    }

    // ------------------------------------------------------------------------------------------------ states
    private fun renderContent() {
        val c = conn
        val showList = all.isNotEmpty() && shown.isNotEmpty()
        // fix10b RC9-E19: an ended / failed session's card is never drawn over the stale list.
        val dead = dead()
        pull.visibility = if (!dead && (showList || (all.isNotEmpty() && query.isEmpty()))) View.VISIBLE else View.INVISIBLE
        pull.enabledPull = c?.phase == FilesHub.Phase.OPEN
        val pl = when (load) { Load.IDLE -> PullRules.Load.IDLE; Load.LOADING -> PullRules.Load.LOADING; Load.OK -> PullRules.Load.OK; Load.ERROR -> PullRules.Load.ERROR }
        // 1.2.32 C67-B: a pull on the empty-folder card keeps the card while it re-lists (no second spinner, no jump)
        // 1.2.32 C67-B2 (rev-vc79 SHOULD-1): only while the connection is OPEN and the session alive
        if (stateBox.visibility == View.VISIBLE && statePullPath == path && PullRules.keepCard(statePull.refreshing, pl, all.isEmpty(), c?.phase == FilesHub.Phase.OPEN && !dead)) { renderChrome0(); return }
        stateBox.removeAllViews()
        val st: View? = when {
            c == null -> null
            c.phase == FilesHub.Phase.ENDED -> state(R.drawable.ic_cl_plug, getString(R.string.fl_ended_title, hostName),
                getString(R.string.fl_ended_body), R.color.cl_muted, R.color.cl_surface2,
                Controls.primary(this, getString(R.string.fl_back_to_hosts)) { backToHosts() })
            c.phase == FilesHub.Phase.FAILED && c.noSftp -> state(R.drawable.ic_cl_alert, getString(R.string.fl_nosftp_title),
                getString(R.string.fl_nosftp_body), R.color.cl_err, R.color.cl_err_soft,
                Controls.ghost(this, getString(R.string.cl_retry)) { FilesHub.retry(c) })
            c.phase == FilesHub.Phase.FAILED -> state(R.drawable.ic_cl_alert, getString(R.string.fl_open_failed_title),
                c.failure ?: getString(R.string.fl_err_failure), R.color.cl_err, R.color.cl_err_soft,
                Controls.primary(this, getString(R.string.cl_retry)) { FilesHub.retry(c) })
            all.isEmpty() && (c.phase == FilesHub.Phase.LOST) -> busy(getString(R.string.fl_lost_title, hostName), getString(R.string.fl_lost_body))
            all.isEmpty() && (c.phase == FilesHub.Phase.OPENING || path.isEmpty()) -> busy(getString(R.string.fl_opening), null)
            load == Load.ERROR -> errorState(loadError)
            all.isEmpty() && (load == Load.LOADING || load == Load.IDLE) -> busy(null, null)
            load == Load.OK && all.isEmpty() -> state(R.drawable.ic_cl_folder, getString(R.string.fl_empty_title),
                if (pick != null) null else getString(R.string.fl_empty_body), R.color.cl_accent_text, R.color.cl_accent_soft,
                if (pick != null) null else Controls.ghost(this, getString(R.string.fl_upload), R.drawable.ic_cl_upload) { upload() })
            shown.isEmpty() && all.isNotEmpty() -> {
                val counts = Listing.counts(all, shown)
                val body = StringBuilder(getString(R.string.fl_nomatch_body))
                if (counts.hidden > 0 && !prefs.showHidden && query.isNotEmpty())
                    body.append("\n").append(Fmt.plural(this@FilesActivity, R.plurals.fl_nomatch_hidden, counts.hidden, counts.hidden))
                if (query.isEmpty()) state(R.drawable.ic_cl_eyeoff, getString(R.string.fl_only_hidden_title), // fix10 N12
                    Fmt.plural(this@FilesActivity, R.plurals.fl_nomatch_hidden, counts.hidden, counts.hidden), R.color.cl_muted, R.color.cl_surface2,
                    Controls.ghost(this, getString(R.string.fl_show_hidden)) { setHidden(true) })
                else state(R.drawable.ic_cl_search, getString(R.string.fl_nomatch_title, query.trim()), body, R.color.cl_muted, R.color.cl_surface2,
                    Controls.ghost(this, getString(R.string.fl_clear_filter)) { toggleFilter(false) })
            }
            else -> null
        }
        if (st != null) { stateBox.addView(st, Ui.flp(MATCH, MATCH)); stateBox.visibility = View.VISIBLE } else stateBox.visibility = View.GONE
        // 1.2.32 C67-B: the card's pull follows the card; it pulls only for a finished listing on an open connection
        statePull.visibility = stateBox.visibility
        statePull.enabledPull = st != null && !dead && (PullRules.statePullable(c?.phase == FilesHub.Phase.OPEN, pl) ||
            // 1.2.39 C74-B (fix101 item 1): a no-match card pulls on any open connection (rows are listed, the filter hides them)
            PullRules.filterPullable(c?.phase == FilesHub.Phase.OPEN, all.isEmpty(), shown.isEmpty()))
        // fix101: the card's pull gate, logged when it changes (the test phone P2k round had no way to see it)
        if (st != null) {
            val gate = "pull: card gate on=${statePull.enabledPull} load=$load phase=${c?.phase} listed=${all.size} shown=${shown.size}"
            if (gate != cardGateLogged) { cardGateLogged = gate; Log.d(TAG, gate) }
        }
        renderChrome0()
    }

    /** The small part of [renderChrome] that depends on the content (banner). */
    private fun renderChrome0() {
        val c = conn
        val lost = c != null && (c.phase == FilesHub.Phase.LOST || c.phase == FilesHub.Phase.OPENING) && all.isNotEmpty()
        statusBanner.visibility = if (lost) View.VISIBLE else View.GONE
    }

    /**
     * fix10b RC9-E20: 「Back to Hosts」 goes to Hosts, not to whatever is below (an empty workspace, another Files).
     * MainActivity is singleTop at the task root: CLEAR_TOP|SINGLE_TOP closes everything above it (sessions keep running
     * in their services) and hands it the intent; [EXTRA_SHOW_HOSTS] asks it to show the Hosts tab (see the C03 request
     * in the design notes; ignored until MainActivity reads it — then it keeps its current tab).
     */
    private fun backToHosts() {
        // nav03: CLEAR_TOP would also close an editor above with unsaved changes — WorkspaceNav asks about it first.
        WorkspaceNav.afterEditorCheck(this) {
            startActivity(Intent(this, com.lulabs.consolu.ui.MainActivity::class.java)
                .putExtra(EXTRA_SHOW_HOSTS, true)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
            finish()
        }
    }

    private fun errorState(e: Throwable?): View {
        val fe = e as? FsException
        val up = if (path != "/") Controls.ghost(this, getString(R.string.fl_go_up), R.drawable.ic_cl_up) { go(FsPath.parent(path)) } else null
        return when (fe?.error) {
            FsError.PERMISSION_DENIED -> {
                val c = conn
                val v = state(R.drawable.ic_cl_lock, getString(R.string.fl_denied_title), getString(R.string.fl_denied_body, path),
                    R.color.cl_access, R.color.cl_access_soft, null)
                if (!asRoot && c?.rootProbe == true) v.action(Controls.primary(this, getString(R.string.fl_root_browse), R.drawable.ic_fl_root) { enterRoot() })
                if (up != null) v.action(up)
                v
            }
            FsError.NO_SUCH_FILE -> state(R.drawable.ic_cl_folder, getString(R.string.fl_missing_title), getString(R.string.fl_missing_body, path),
                R.color.cl_muted, R.color.cl_surface2, up).also { st ->
                conn?.home?.let { h -> if (h != path) st.action(Controls.ghost(this, getString(R.string.fl_go_home), R.drawable.ic_cl_home) { go(h, jump = true) }) }
            }
            else -> state(R.drawable.ic_cl_alert, getString(R.string.fl_error_title), FilesUi.errText(this, e), R.color.cl_err, R.color.cl_err_soft,
                Controls.primary(this, getString(R.string.cl_retry)) { refresh() }).also { st -> if (up != null) st.action(up) }
        }
    }

    private fun state(icon: Int, title: CharSequence, body: CharSequence?, fg: Int, bg: Int, action: View?): EmptyState {
        val es = EmptyState(this).set(icon, title, body, fg, bg)
        if (action != null) es.action(action)
        return es
    }

    private fun busy(title: CharSequence?, body: CharSequence?): View {
        val box = Ui.vbox(this).apply { gravity = Gravity.CENTER_HORIZONTAL }
        box.addView(spinner(this, 30), lp(dp(this, 30), dp(this, 30)).m(this, 0, 0, 0, 14))
        if (title != null) box.addView(Ui.text(this, title, Type.CARD_TITLE).apply { gravity = Gravity.CENTER }, lp(MATCH, WRAP).m(this, 32, 0, 32, 6))
        if (body != null) box.addView(Ui.text(this, body, Type.BODY_SM, R.color.cl_muted).apply { gravity = Gravity.CENTER }, lp(MATCH, WRAP).m(this, 32, 0, 32, 0))
        box.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        val f = FrameLayout(this)
        f.addView(box, Ui.flp(MATCH, WRAP, Gravity.TOP).m(this, 0, 64, 0, 0))
        return f
    }

    // ------------------------------------------------------------------------------------------------ list adapter
    private inner class Adapter : BaseAdapter() {
        var now = System.currentTimeMillis()
        override fun getCount(): Int = if (prefs.grid) (shown.size + gridCols - 1) / gridCols else shown.size
        override fun getItem(position: Int): Any = position
        override fun getItemId(position: Int): Long = position.toLong()
        override fun getViewTypeCount(): Int = 2
        override fun getItemViewType(position: Int): Int = if (prefs.grid) 1 else 0
        override fun notifyDataSetChanged() { now = System.currentTimeMillis(); super.notifyDataSetChanged() }
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            if (!prefs.grid) {
                val v = convertView as? FileRowView ?: FileRowView(this@FilesActivity)
                shown.getOrNull(position)?.let { v.bind(it, now) }
                return v
            }
            val v = (convertView as? GridRowView)?.takeIf { it.cols == gridCols } ?: GridRowView(this@FilesActivity, gridCols)
            v.bind(position * gridCols, now)
            return v
        }
    }

    /**
     * Row a11y: "name, folder/file kind, size · modified · mode owner" ([sub]) joined with cl_a11y_join (files10, P-2 join
     * family; was an ASCII ", "), selected state in selection mode. files10 (P-3): the click / long-click action labels
     * only change with the mode, so the delegate is rebuilt only when [key] (returned, kept by the row) changes.
     */
    private fun rowA11y(v: View, e: RemoteEntry, sub: String, selected: Boolean, key: Int): Int {
        v.contentDescription = FilesUi.join(this, Names.visible(e.name), FilesUi.kindLabel(this, e), sub)
        // fix10 S5: in selection mode every row says whether it's selected (state, not a re-read of the label).
        v.isSelected = selection.active && selected
        v.stateDescription = if (selection.active) getString(if (selected) R.string.fl_row_selected else R.string.fl_row_not_selected) else null
        val k = (if (selection.active) 1 else 0) or (if (pick == null) 2 else 0) or (if (e.isDirectoryLike) 4 else 0)
        if (k == key) return key
        Ui.a11yActions(v,
            click = if (selection.active) getString(R.string.fl_row_select_action)
                else getString(if (e.isDirectoryLike) R.string.fl_act_open else R.string.fl_row_details_action),
            longClick = if (pick == null && !selection.active) getString(R.string.fl_row_select_action) else null)
        return k
    }

    /** files10 (P-3): one background per (selected, focused) state per row, made once and reused on every bind. */
    private class RowBgs { val d = arrayOfNulls<android.graphics.drawable.Drawable>(4); var shown = -1 }

    private fun applyRowBg(v: View, cache: RowBgs, selected: Boolean, focused: Boolean, radius: Float) {
        val k = (if (selected) 1 else 0) or (if (focused) 2 else 0)
        if (k == cache.shown) return
        v.background = cache.d[k] ?: rowBg(selected, focused, radius).also { cache.d[k] = it }
        cache.shown = k
    }

    private fun rowBg(selected: Boolean, focused: Boolean, radius: Float): android.graphics.drawable.Drawable {
        val fill = when {
            selected -> Ui.color(this, R.color.cl_surface)
            focused -> FilesUi.tileBg(this, R.color.cl_accent_soft)
            else -> 0
        }
        val stroke = if (selected) Ui.color(this, R.color.cl_line) else null
        return Ui.ripple(this, Ui.round(this, fill, radius, stroke), radius, true)
    }

    /** List row (mock 04 .row): 42dp kind tile · name 15/600 · mono sub 12 muted · chevron on folders. */
    inner class FileRowView(ctx: Context) : LinearLayout(ctx) {
        private var e: RemoteEntry? = null
        private val tile = FilesUi.KindTile(ctx, 42, 13f, R.color.cl_bg)
        private val name = Ui.oneLine(Ui.text(ctx, "", Type.Style(15f, 600))).apply { ellipsize = TextUtils.TruncateAt.MIDDLE }
        private val sub = Ui.oneLine(Ui.monoText(ctx, "", 12f, R.color.cl_muted)).apply {
            // files10 (P-1): at a large Text size the mono sub line ("2.1 KB · Nov 9 · rw-r--r-- root") gets a second line
            // instead of losing its mode / owner to the ellipsis at 360 dp (the row grows; ListView rows aren't fixed-height)
            if (ctx.resources.configuration.fontScale >= 1.3f) maxLines = 2
        }
        private val chev = Ui.image(ctx, R.drawable.ic_cl_chevr, R.color.cl_faint, 18)
        private val bgs = RowBgs()
        private var a11yKey = -1
        private var nameMuted: Boolean? = null
        init {
            orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(ctx, 64)
            Ui.pad(this, 10, 10, 10, 10)
            addView(tile, lp(dp(ctx, 42), dp(ctx, 42)).m(ctx, 0, 0, 13, 0))
            val c = Ui.vbox(ctx)
            c.addView(name, lp(MATCH, WRAP))
            c.addView(sub, lp(MATCH, WRAP).m(ctx, 0, 3, 0, 0))
            addView(c, lp(0, WRAP, 1f))
            addView(chev, lp(dp(ctx, 18), dp(ctx, 18)).m(ctx, 8, 0, 2, 0))
            isClickable = true; isFocusable = true; isLongClickable = true
            setOnClickListener { v -> e?.let { onTap(it, v) } }
            setOnLongClickListener { v -> e?.let { onLong(it, v) } ?: false }
            layoutParams = AbsListView.LayoutParams(MATCH, WRAP)
        }
        fun bind(x: RemoteEntry, now: Long) {
            e = x
            val selected = selection.contains(x.path)
            tile.bind(x); tile.setChecked(selected)
            name.text = Names.visible(x.name)
            // files10 (P-3): the tile's kind (one classify per bind, was two); colour set only when it changes
            val muted = tile.boundKind == com.lulabs.consolu.ui.files.model.FileKind.BACKUP
            if (nameMuted != muted) { name.setTextColor(Ui.color(context, if (muted) R.color.cl_muted else R.color.cl_text)); nameMuted = muted }
            val s = FilesUi.subLine(context, x, now, zone)
            sub.text = s
            chev.visibility = if (x.isDirectoryLike && !selection.active) View.VISIBLE else View.GONE
            applyRowBg(this, bgs, selected, focusPath == x.path, 16f)
            alpha = if (pick != null && !x.isDirectoryLike) 0.45f else 1f
            a11yKey = rowA11y(this, x, s, selected, a11yKey)
        }
    }

    /** Grid row: [cols] cells (tile 52 · name 2 lines · caption). */
    inner class GridRowView(ctx: Context, val cols: Int) : LinearLayout(ctx) {
        private val cells = List(cols) { Cell(ctx) }
        init {
            orientation = HORIZONTAL
            for (c in cells) addView(c, lp(0, WRAP, 1f).m(ctx, 2, 2, 2, 2))
            layoutParams = AbsListView.LayoutParams(MATCH, WRAP)
        }
        fun bind(start: Int, now: Long) {
            for (i in 0 until cols) {
                val x = shown.getOrNull(start + i)
                if (x == null) cells[i].visibility = View.INVISIBLE else { cells[i].visibility = View.VISIBLE; cells[i].bind(x, now) }
            }
        }
    }

    inner class Cell(ctx: Context) : LinearLayout(ctx) {
        private var e: RemoteEntry? = null
        private val tile = FilesUi.KindTile(ctx, 52, 16f, R.color.cl_bg)
        private val name = Ui.text(ctx, "", Type.Style(13f, 600)).apply {
            maxLines = 2; ellipsize = TextUtils.TruncateAt.MIDDLE; gravity = Gravity.CENTER_HORIZONTAL
        }
        private val sub = Ui.oneLine(Ui.text(ctx, "", Type.Style(11.5f, 400), R.color.cl_muted)).apply { gravity = Gravity.CENTER_HORIZONTAL }
        private val bgs = RowBgs()
        private var a11yKey = -1
        init {
            orientation = VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            Ui.pad(this, 6, 12, 6, 10)
            minimumHeight = dp(ctx, 128)
            addView(tile, lp(dp(ctx, 52), dp(ctx, 52)).m(ctx, 0, 0, 0, 8))
            addView(name, lp(MATCH, WRAP))
            addView(sub, lp(MATCH, WRAP).m(ctx, 0, 3, 0, 0))
            isClickable = true; isFocusable = true; isLongClickable = true
            setOnClickListener { v -> e?.let { onTap(it, v) } }
            setOnLongClickListener { v -> e?.let { onLong(it, v) } ?: false }
        }
        fun bind(x: RemoteEntry, now: Long) {
            e = x
            val selected = selection.contains(x.path)
            tile.bind(x); tile.setChecked(selected)
            name.text = Names.visible(x.name)
            val s = if (x.isDirectoryLike || x.type == EntryType.SYMLINK)
                com.lulabs.consolu.ui.files.model.Fmt.shortDate(x.mtimeSec, now, zone, FilesUi.lang(context))
            else com.lulabs.consolu.ui.files.model.Fmt.size(x.size)
            sub.text = s
            applyRowBg(this, bgs, selected, focusPath == x.path, 18f)
            alpha = if (pick != null && !x.isDirectoryLike) 0.45f else 1f
            a11yKey = rowA11y(this, x, FilesUi.subLine(context, x, now, zone), selected, a11yKey)
        }
    }

    // ------------------------------------------------------------------------------------------------ taps
    internal fun onTap(e: RemoteEntry, v: View) {
        if (pick != null) { if (e.isDirectoryLike) go(e.path); return }
        if (selection.active) { selection.toggle(e.path); Haptics.tick(v); afterSelChange(); return }
        if (e.isDirectoryLike) { go(e.path); return }
        FileSheet(this, e).show()
    }

    internal fun onLong(e: RemoteEntry, v: View): Boolean {
        if (pick != null) return false
        Haptics.longPress(v)
        if (!selection.active) selection.start(e.path) else selection.toggle(e.path)
        afterSelChange()
        return true
    }

    private fun afterSelChange() { adapter.notifyDataSetChanged(); renderChrome() }

    internal fun endSelection() { selection.clear(); adapter.notifyDataSetChanged(); renderChrome() }

    private fun toggleSelectAll() {
        selection.toggleAll(shown.map { it.path })
        Haptics.tick(selAllBtn)
        afterSelChange()
    }

    internal fun selected(): List<RemoteEntry> = selection.pick(shown).ifEmpty { selection.pick(all) }

    private fun renderSelection() {
        val n = selection.count
        selCount.text = Fmt.plural(this@FilesActivity, R.plurals.fl_selected, n, n)
        // files10 (P-2): TalkBack hears "3 of 40 selected" (the bar's text stays short for 2.0× / 360 dp)
        selCount.contentDescription = getString(R.string.p10f_selected_of, n, maxOf(n, shown.size))
        val allOn = selection.allSelected(shown.map { it.path })
        selAllBtn.contentDescription = getString(if (allOn) R.string.fl_select_none else R.string.fl_select_all)
        selAllBtn.tooltipText = selAllBtn.contentDescription
        selAllBtn.setImageDrawable(Ui.icon(this, R.drawable.ic_fl_selectall, if (allOn) R.color.cl_accent_text else R.color.cl_text))
        val items = selected()
        val files = items.isNotEmpty() && items.all { FileKinds.canView(it) || it.type == EntryType.FILE }
        bottomBar.removeAllViews()
        fun add(icon: Int, label: Int, color: Int = R.color.cl_text, enabled: Boolean = n > 0, f: () -> Unit) {
            bottomBar.addView(barButton(icon, getString(label), color, enabled, f), lp(0, WRAP, 1f))
        }
        add(R.drawable.ic_cl_copy, R.string.fl_act_copy) { startPick(false) }
        add(R.drawable.ic_fl_move, R.string.fl_act_move) { startPick(true) }
        add(R.drawable.ic_cl_download, R.string.fl_act_download, enabled = files) { downloadMany(selected()) }
        add(R.drawable.ic_cl_trash, R.string.fl_act_delete, R.color.cl_err) { confirmDelete(selected()) }
        add(R.drawable.ic_cl_more, R.string.fl_more) { selectionMore() }
    }

    private fun barButton(icon: Int, label: String, color: Int, enabled: Boolean, f: () -> Unit): View {
        val b = Ui.vbox(this).apply { gravity = Gravity.CENTER }
        b.minimumHeight = dp(this, 58)
        b.addView(Ui.image(this, icon, color, 22), lp(dp(this, 22), dp(this, 22)))
        // files10 P-1: "Download" at 2.0× / 360 dp shrinks, not "Dow…". 1.0 fix41 (dev-emu-vc39b 「Dele…」 at 2.0× EN: the old
        // post-layout proportional shrink could land a pixel over and ellipsize): a fitted label (ui/kit/Fit.kt) measured against
        // the real layout, all five at one size, never below the phone's own font size.
        b.addView(com.lulabs.consolu.ui.kit.Fit.label(this, label, Type.Style(11.5f, 600), color, 1, bottomBar.fitGroup).apply {
            gravity = Gravity.CENTER }, lp(MATCH, WRAP).m(this, 2, 4, 2, 0))
        b.background = Ui.ripple(this, null, 16f, true)
        b.isClickable = true; b.isFocusable = true
        b.contentDescription = label
        b.tooltipText = label // 1.0 fix42 (UX40-5): full word on long-press, as BottomNav / WorkspaceBar (a fit label can end in …)
        b.isEnabled = enabled
        b.alpha = if (enabled) 1f else 0.38f
        b.setOnClickListener { Haptics.tap(it); f() }
        return b
    }

    private fun selectionMore() {
        val items = selected()
        if (items.isEmpty()) return
        val one = items.singleOrNull()
        val m = ArrayList<MenuItem>()
        if (one != null) {
            m += MenuItem(R.drawable.ic_cl_rename, getString(R.string.fl_act_rename)) { endSelection(); renameDialog(one) }
            if (one.type == EntryType.FILE || FileKinds.canView(one))
                m += MenuItem(R.drawable.ic_cl_share, getString(R.string.fl_act_share)) { endSelection(); share(one) }
        }
        m += MenuItem(R.drawable.ic_fl_copypath, getString(R.string.fl_act_copy_path)) {
            copyPath(items.joinToString("\n") { it.path }); endSelection()
        }
        m += MenuItem(R.drawable.ic_fl_perms, getString(R.string.fl_act_props)) { PropsSheet(this, items).show() }
        // fix10 N6: Select all / none here too (the top-right button is the hardest reach one-handed).
        val allOn = selection.allSelected(shown.map { it.path })
        m += MenuItem(R.drawable.ic_fl_selectall, getString(if (allOn) R.string.fl_select_none else R.string.fl_select_all)) { toggleSelectAll() }
        Menus.show(stage, Fmt.plural(this@FilesActivity, R.plurals.fl_selected, items.size, items.size), null, m)
    }

    // ------------------------------------------------------------------------------------------------ copy / move picker
    internal fun startPick(move: Boolean, items: List<RemoteEntry> = selected()) {
        if (items.isEmpty()) return
        pick = Pick(move, items, path, asRoot)
        selection.clear()
        adapter.notifyDataSetChanged()
        renderChrome()
        renderContent()
    }

    private fun renderPick() {
        val pk = pick ?: return
        pickTitle.text = getString(if (pk.move) R.string.fl_act_move_to else R.string.fl_act_copy_to)
        val n = pk.items.size
        pickGo.text = Fmt.plural(this@FilesActivity, if (pk.move) R.plurals.fl_pick_move else R.plurals.fl_pick_copy, n, n)
        val problem = TransferPlan.pickProblem(pk.items.map { it.path }, path, pk.move, listed = load == Load.OK)
        pickSub.text = when (problem) {
            TransferPlan.Problem.INTO_ITSELF -> getString(R.string.fl_pick_into_itself)
            TransferPlan.Problem.SAME_FOLDER -> getString(R.string.fl_pick_same)
            else -> getString(R.string.fl_pick_hint)
        }
        pickSub.setTextColor(Ui.color(this, if (problem == TransferPlan.Problem.INTO_ITSELF || problem == TransferPlan.Problem.SAME_FOLDER) R.color.cl_err else R.color.cl_muted))
        pickGo.isEnabled = problem == null
        pickGo.alpha = if (problem == null) 1f else 0.45f
    }

    internal fun endPick() { pick = null; adapter.notifyDataSetChanged(); renderChrome(); renderContent() }

    private fun confirmPick() {
        val pk = pick ?: return
        if (TransferPlan.check(pk.items.map { it.path }, path, pk.move) != null) { Haptics.reject(pickGo); return }
        val existing = all.map { it.name }.toSet()
        val copyHere = !pk.move && pk.items.all { FsPath.parent(it.path) == path }
        val clashes = if (copyHere) emptyList() else pk.items.filter { FsPath.name(it.path) in existing }
        val start = { policy: ConflictPolicy ->
            val target = path
            val taken = HashSet(existing)
            val jobs = pk.items.map { e ->
                val dest = TransferPlan.destination(e.path, target, taken, copyHere && FsPath.parent(e.path) == target)
                taken += FsPath.name(dest)
                TransferJob(if (pk.move) TransferKind.MOVE else TransferKind.COPY, FilesHub.queueId(sessionId, pk.asRoot || asRoot),
                    Names.visible(e.name), dest, remoteFrom = e.path, policy = policy) // fix42 SEC40-2: label stored cleaned
            }
            FilesHub.enqueue(jobs)
            val n = jobs.size
            stage.snack(Fmt.plural(this@FilesActivity, if (pk.move) R.plurals.fl_tr_started_move else R.plurals.fl_tr_started_copy, n, n),
                getString(R.string.fl_tr_show), onAction = { openTransfers() })
            endPick()
        }
        // fix10 SHOULD-2-05: Move onto an existing real folder never offers Replace (it could delete that folder tree).
        val clashNames = clashes.map { FsPath.name(it.path) }.toSet()
        val refuseReplace = TransferPlan.replaceRefused(pk.move, all.filter { it.name in clashNames })
        if (clashes.isEmpty()) start(ConflictPolicy.FAIL)
        else FilesDialogs.conflict(this, clashes.map { it.name }, replaceAllowed = !refuseReplace) { start(it) }
    }

    // ------------------------------------------------------------------------------------------------ menus
    private fun fabMenu() {
        val items = listOf(
            MenuItem(R.drawable.ic_fl_newfile, getString(R.string.fl_new_file)) { FilesDialogs.newItem(this, folder = false) },
            MenuItem(R.drawable.ic_fl_newfolder, getString(R.string.fl_new_folder)) { FilesDialogs.newItem(this, folder = true) },
            MenuItem(R.drawable.ic_cl_upload, getString(R.string.fl_upload), note = getString(R.string.fl_upload_desc)) { upload() },
        )
        // fix10b RC9-E10: the long note renders as a subtitle (FilesUi.menu), not in the badge slot.
        FilesUi.menu(stage, getString(R.string.fl_fab), getString(R.string.fl_new_in, FsPath.tilde(path, conn?.home)), items)
    }

    private fun moreMenu() {
        val c = conn
        val m = ArrayList<MenuItem>()
        val pinned = prefs.isPinned(path)
        if (path.isNotEmpty()) m += MenuItem(R.drawable.ic_cl_star, getString(if (pinned) R.string.fl_unpin else R.string.fl_pin)) { togglePin(path) }
        m += MenuItem(R.drawable.ic_cl_refresh, getString(R.string.fl_refresh)) { refresh() }
        // fix10b RC9-E13b: 「已開啟 / 未開啟」 state words (cl_off 「關閉」 reads as the verb "close" in zh-TW).
        m += MenuItem(R.drawable.ic_cl_eye, getString(R.string.fl_show_hidden), note = getString(if (prefs.showHidden) R.string.fl_state_on else R.string.fl_state_off)) {
            setHidden(!prefs.showHidden)
        }
        // fix10b RC9-E23: on a narrow bar the list/grid toggle lives here, so the host chip keeps its name.
        if (chromeVis().viewToggleInMenu)
            m += MenuItem(if (prefs.grid) R.drawable.ic_cl_list else R.drawable.ic_fl_grid,
                getString(if (prefs.grid) R.string.fl_view_list else R.string.fl_view_grid)) { toggleGrid() }
        if (path.isNotEmpty()) {
            m += MenuItem(R.drawable.ic_cl_terminal, getString(R.string.fl_act_terminal)) { terminalHere(path) }
            // 0.5 files05 (WORKSPACE_CONTRACT §5 Files): Find in folder, and Git status when this listing has .git or the
            // folder is (inside) a pinned project already known to be a repo (WsEntryRules, JVM-tested).
            if (hostId != null && WsEntryRules.canFind(path)) m += MenuItem(R.drawable.ic_cl_search, getString(R.string.p5f_find_in_folder)) { findIn(path) }
            if (gitShown(path)) m += MenuItem(R.drawable.ic_cl_git, getString(R.string.p5f_git_status)) { gitStatus(path) }
            m += MenuItem(R.drawable.ic_fl_copypath, getString(R.string.fl_act_copy_path)) { copyPath(path) }
        }
        if (asRoot) m += MenuItem(R.drawable.ic_fl_root, getString(R.string.fl_root_leave)) { leaveRoot() }
        else { rootRowAt = m.size; m += rootItem(c) }
        // 0.3 editor-save: Recent files of this host; a pick opens the editor on this session (fix20-host: in the entry's own root mode).
        hostId?.let { h -> m += MenuItem(R.drawable.ic_cl_history, getString(R.string.ed_rc_title)) {
            // fix20-host (RC18-E05): each entry in the root mode it was opened in (a 600 root file opens as root again).
            com.lulabs.consolu.ui.edit.recent.RecentSheet.pick(stage, this, h) { p, root ->
                com.lulabs.consolu.ui.edit.EditorLauncher.open(this, sessionId, h, p, com.lulabs.consolu.ui.edit.recent.RecentRules.openAsRoot(root))
            }
        } }
        m += MenuItem(R.drawable.ic_fl_transfer, getString(R.string.fl_transfers)) { openTransfers() }
        if (asRoot) rootRowAt = -1
        rootRowShown = if (asRoot) null else rootRowOf(c)
        moreSheet = FilesUi.menu(stage, getString(R.string.fl_folder_menu_title), path.ifEmpty { null }, m) // fix10b RC9-E10
    }

    /** 1.2.22 C56-B (NIT-C): the root row's state for [c] right now (FilesOpenGen.rootRow, JVM-tested by fix85). */
    private fun rootRowOf(c: FilesHub.Conn?): FilesOpenGen.RootRow =
        FilesOpenGen.rootRow(c?.phase == FilesHub.Phase.OPEN, c?.rootProbe, pendingRoot, c?.rootNoAnswer == true)

    /**
     * 1.2.22 C56-B (NIT-C, test phone row 6i): "Browse as root" in the ⋮ sheet. While reconnecting it is no longer a greyed
     * "Checking sudo…": a tap remembers the request ("Will open as root when reconnected", goes on the next OPEN within
     * FilesOpenGen.ROOT_PENDING_MS); only a real "no sudo -n" on this connection disables it.
     */
    private fun rootItem(c: FilesHub.Conn?): MenuItem {
        val r = rootRowOf(c)
        val note = when (r) {
            FilesOpenGen.RootRow.READY -> getString(R.string.fl_root_browse_desc)
            FilesOpenGen.RootRow.CHECKING -> getString(R.string.fl_root_checking)
            FilesOpenGen.RootRow.QUEUE -> getString(R.string.fl_root_queue_note)
            FilesOpenGen.RootRow.QUEUED -> getString(R.string.fl_root_queued)
            FilesOpenGen.RootRow.UNAVAILABLE -> null
            FilesOpenGen.RootRow.NO_ANSWER -> getString(R.string.fl_root_no_answer) // 1.2.23 C57-B (scope b)
        }
        return MenuItem(R.drawable.ic_fl_root, getString(R.string.fl_root_browse), enabled = FilesOpenGen.rootRowEnabled(r), note = note,
            onDisabled = { stage.snack(getString(R.string.fl_root_unavailable)) }) { enterRoot() }
    }

    /** 1.2.22 C56-B (NIT-C): an open ⋮ sheet's root row is rebuilt in place when its state changed (Conn / probe / request). */
    private fun refreshRootRow() {
        val sh = moreSheet ?: return
        if (!sh.isShowing) { moreSheet = null; return }
        if (asRoot || rootRowAt < 0) return
        val c = conn
        val r = rootRowOf(c)
        if (r == rootRowShown) return
        if (FilesUi.replaceRow(sh, rootRowAt, rootItem(c))) rootRowShown = r
    }

    private fun sortSheet() {
        val sh = Sheet(stage)
        sh.header(getString(R.string.fl_sort_title), getString(R.string.fl_sort_flip_hint))
        for (k in SortKey.values()) {
            val label = getString(when (k) {
                SortKey.NAME -> R.string.fl_sort_name; SortKey.SIZE -> R.string.fl_sort_size
                SortKey.MODIFIED -> R.string.fl_sort_modified; SortKey.TYPE -> R.string.fl_sort_type
            })
            val on = prefs.sort.key == k
            val sub = if (on) getString(if (prefs.sort.descending) R.string.fl_sort_desc else R.string.fl_sort_asc) else null
            val r = Controls.row(this, label, sub, if (on) R.drawable.ic_cl_sort else 0, R.color.cl_accent_text)
            if (on) r.trail(Ui.image(this, R.drawable.ic_cl_check_b, R.color.cl_accent_text, 20))
            r.onClick { setSort(prefs.sort.tap(k)); sh.dismiss() }
            sh.body.addView(r, lp(MATCH, WRAP))
        }
        sh.body.addView(Ui.divider(this, 16, 16), lp(MATCH, dp(this, 1)).m(this, 0, 6, 0, 6))
        fun toggleRow(label: Int, desc: Int?, value: Boolean, set: (Boolean) -> Unit) {
            val sw = CSwitch(this).apply { isChecked = value }
            val r = Controls.row(this, getString(label), desc?.let { getString(it) }).trail(sw)
            sw.onUserToggle = { _, on -> set(on) }
            r.onClick { sw.toggle(); set(sw.isChecked) }
            sh.body.addView(r, lp(MATCH, WRAP))
        }
        toggleRow(R.string.fl_folders_first, null, prefs.sort.foldersFirst) { setSort(prefs.sort.copy(foldersFirst = it)) }
        toggleRow(R.string.fl_show_hidden, R.string.fl_show_hidden_desc, prefs.showHidden) { setHidden(it) }
        sh.show()
    }

    private fun setSort(s: com.lulabs.consolu.ui.files.model.SortSpec) {
        savePrefs(prefs.copy(sort = s)); renderSort(); renderList(); renderMeta()
        list.setSelection(0)
    }

    internal fun setHidden(on: Boolean) { savePrefs(prefs.copy(showHidden = on)); renderList(); renderMeta() }

    private fun toggleGrid() {
        saveAnchor()
        val a = nav.current()
        savePrefs(prefs.copy(grid = !prefs.grid))
        Haptics.tick(viewToggle)
        adapter.notifyDataSetChanged()
        list.adapter = adapter
        pendingAnchor = a; restoreAnchor()
        renderChrome()
    }

    private fun savePrefs(p: HostPrefs) { val old = prefs; prefs = p; hostId?.let { Projects.save(this, it, old, p) } }

    internal fun togglePin(p: String) {
        val was = prefs.isPinned(p)
        savePrefs(prefs.togglePin(p))
        renderChips()
        // 0.5 files05 (W-11): a new pin offers its label right away.
        if (was) stage.snack(getString(R.string.fl_unpinned, FsPath.tilde(p, conn?.home)))
        else stage.snack(getString(R.string.fl_pinned), getString(R.string.p5f_add_label), onAction = { labelDialog(p) })
    }

    // ------------------------------------------------------------------------------------------------ 0.5 files05: workspace entry points + projects

    /** RepoHints: a pinned folder's own finished listing that holds `.git` marks that project as a known repo (memory only). */
    private fun noteRepo(dir: String, listing: List<RemoteEntry>) {
        val h = hostId ?: return
        if (prefs.isPinned(dir) && WsEntryRules.hasGitEntry(listing)) RepoHints.note(h, dir, true)
    }

    /** Folder ⋮ / pin sheet "Git status" for [dir] (WsEntryRules.showGitStatus; the listing counts only for the open folder). */
    private fun gitShown(dir: String): Boolean {
        val h = hostId ?: return false
        val hasGit = dir == path && load == Load.OK && WsEntryRules.hasGitEntry(all)
        return WsEntryRules.showGitStatus(dir, hasGit, prefs.pinned) { RepoHints.known(h, it) }
    }

    /** The tools need a live session (they run over its exec channel); else the same words as the other entries. */
    private fun wsHost(): String? {
        val h = hostId
        if (h == null || conn?.isOpen != true) { stage.snack(getString(R.string.p5f_needs_connection)); return null }
        return h
    }

    private fun findIn(dir: String) { val h = wsHost() ?: return; com.lulabs.consolu.ui.find.FindLauncher.open(this, sessionId, h, dir) }

    private fun gitStatus(dir: String) { val h = wsHost() ?: return; com.lulabs.consolu.ui.git.GitLauncher.open(this, sessionId, h, dir) }

    /**
     * File sheet "Follow log" (WsEntryRules.followable). First a cheap readability check as the login user (SFTP open +
     * close; no data read), then W-3 (WsEntryRules.followStep): readable = follow; permission denied and `sudo -n` works =
     * offer "Follow log with sudo"; permission denied otherwise = plain words + Terminal here; other errors = their text.
     */
    internal fun followLog(e: RemoteEntry) {
        val h = wsHost() ?: return
        val c = conn ?: return
        val fs = c.client(false) ?: run { stage.snack(getString(R.string.p5f_needs_connection)); return }
        val p = e.path
        stage.snack(getString(R.string.p5f_follow_checking), durationMs = 1500)
        val checking = stage.currentSnack // 1.2.17 fix78c (fix74 pattern): the answer takes down only this "Checking…" snack
        Bg.run({ fs.openRead(p).close() }) { r ->
            if (isFinishing || isDestroyed) return@run
            stage.hideSnack(checking)
            val err = r.exceptionOrNull()
            val denied = (err as? FsException)?.error == FsError.PERMISSION_DENIED
            followStep(h, c, e, WsEntryRules.followStep(err == null, denied, c.rootProbe), err)
        }
    }

    private fun followStep(h: String, c: FilesHub.Conn, e: RemoteEntry, step: WsEntryRules.FollowStep, err: Throwable?) {
        val shown = Names.visible(FsPath.tilde(e.path, c.home))
        when (step) {
            WsEntryRules.FollowStep.FOLLOW ->
                com.lulabs.consolu.ui.logs.LogLauncher.open(this, sessionId, h, com.lulabs.consolu.core.ws.LogSource.File(e.path, sudo = false))
            WsEntryRules.FollowStep.PROBE_ROOT -> FilesHub.probeRoot(c) { ok ->
                main.post {
                    if (isFinishing || isDestroyed) return@post
                    // 1.2.24 C59-B (fix87 item 9a): tri-state like the editor — a check that didn't answer isn't "no sudo"
                    followStep(h, c, e, WsEntryRules.followAfterProbe(ok, c.rootProbe), err)
                }
            }
            WsEntryRules.FollowStep.NO_ANSWER -> {
                val d = CDialog(stage).title(getString(R.string.p5f_denied_title))
                    .message(getString(R.string.p5f_denied_msg, shown) + "\n\n" + getString(R.string.fx88_root_no_answer_btn)) // fix88 item 8
                d.action(getString(R.string.cl_close))
                d.action(getString(R.string.cl_retry), primary = true) { followLog(e) }
                d.show()
            }
            WsEntryRules.FollowStep.OFFER_SUDO -> {
                val d = CDialog(stage).title(getString(R.string.p5f_denied_title)).message(getString(R.string.p5f_sudo_msg, shown))
                d.action(getString(R.string.cl_cancel))
                d.action(getString(R.string.p5f_follow_log_sudo), primary = true) {
                    // W-3: sudo -n, read-only (tail), only after the login user's own open was refused.
                    com.lulabs.consolu.ui.logs.LogLauncher.open(this, sessionId, h, com.lulabs.consolu.core.ws.LogSource.File(e.path, sudo = true))
                }
                d.show()
            }
            WsEntryRules.FollowStep.EXPLAIN_DENIED -> {
                val d = CDialog(stage).title(getString(R.string.p5f_denied_title)).message(getString(R.string.p5f_denied_msg, shown))
                d.action(getString(R.string.fl_act_terminal)) { terminalHere(FsPath.parent(e.path)) }
                d.action(getString(R.string.cl_close), primary = true)
                d.show()
            }
            WsEntryRules.FollowStep.FAILED -> stage.snack(getString(R.string.p5f_follow_failed, FilesUi.errText(this, err)))
        }
    }

    /**
     * The pin sheet (long-press on a ★ chip): Open · Label… · Find in folder · Git status (when known) · Terminal here ·
     * Unpin. Before 0.5 the long-press unpinned at once; Unpin is now one row away, with the same snack.
     */
    private fun pinSheet(p: String) {
        val h = conn?.home
        val title = prefs.labelOf(p) ?: Project(p, null).title(h)
        val m = ArrayList<MenuItem>()
        m += MenuItem(R.drawable.ic_cl_folder, getString(R.string.p5f_open_folder)) { go(p, jump = true) }
        m += MenuItem(R.drawable.ic_p4h_tag, getString(R.string.p5f_label_action), note = prefs.labelOf(p)) { labelDialog(p) }
        if (hostId != null && WsEntryRules.canFind(p)) m += MenuItem(R.drawable.ic_cl_search, getString(R.string.p5f_find_in_folder)) { findIn(p) }
        if (gitShown(p)) m += MenuItem(R.drawable.ic_cl_git, getString(R.string.p5f_git_status)) { gitStatus(p) }
        m += MenuItem(R.drawable.ic_cl_terminal, getString(R.string.fl_act_terminal)) { terminalHere(p) }
        m += MenuItem(R.drawable.ic_cl_star, getString(R.string.fl_unpin_long_press)) { togglePin(p) }
        FilesUi.menu(stage, title, Names.visible(FsPath.tilde(p, h)), m)
    }

    /** Label dialog (W-11): ≤ 32 characters, trimmed, no control / text-direction characters (ProjectLabel, JVM-tested). */
    private fun labelDialog(p: String) {
        if (!prefs.isPinned(p)) { stage.snack(getString(R.string.p5f_label_gone)); return }
        val current = prefs.labelOf(p)
        val d = CDialog(stage).title(getString(R.string.p5f_label_title)).message(getString(R.string.p5f_label_msg))
        val field = FieldRow(this, getString(R.string.p5f_label_field))
        field.hint(Names.visible(Project(p, null).folderName(conn?.home)))
        field.edit.setText(current ?: "")
        field.edit.setSelection(field.edit.text?.length ?: 0)
        d.custom.addView(field, lp(MATCH, WRAP).m(this, 0, 4, 0, 0))
        var go: TextView? = null
        fun validate(show: Boolean): ProjectLabel.Check {
            val c = ProjectLabel.check(field.value)
            when (c) {
                is ProjectLabel.Check.Ok -> { field.error(null); field.helper(getString(R.string.p5f_label_count, ProjectLabel.length(field.value), ProjectLabel.MAX)) }
                is ProjectLabel.Check.TooLong -> { field.helper(null); field.error(getString(R.string.p5f_label_too_long, ProjectLabel.MAX, c.count)) }
                ProjectLabel.Check.Hidden -> { field.helper(null); field.error(getString(R.string.p5f_label_hidden)) }
            }
            go?.alpha = if (c is ProjectLabel.Check.Ok) 1f else 0.45f
            if (show && c !is ProjectLabel.Check.Ok) Haptics.reject(field)
            return c
        }
        val save = save@{
            val c = validate(true) as? ProjectLabel.Check.Ok ?: return@save
            if (!prefs.isPinned(p)) { d.dismiss(); stage.snack(getString(R.string.p5f_label_gone)); return@save }
            savePrefs(prefs.withLabel(p, c.label))
            d.dismiss()
            renderChips()
            if (c.label != current) stage.snack(getString(if (c.label == null) R.string.p5f_label_removed else R.string.p5f_label_saved))
        }
        field.ime(EditorInfo.IME_ACTION_DONE) { save() }
        d.action(getString(R.string.cl_cancel))
        go = d.action(getString(R.string.cl_save), primary = true, dismissOnTap = false) { save() }
        field.edit.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, x: Int, y: Int, z: Int) {}
            override fun onTextChanged(s: CharSequence?, x: Int, y: Int, z: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) { validate(false) }
        })
        validate(false)
        d.show()
        field.focus()
    }

    private fun toggleFilter(on: Boolean) {
        if (on) {
            filterRow.visibility = View.VISIBLE
            filterEdit.requestFocus()
            (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).showSoftInput(filterEdit, 0)
        } else {
            hideIme()
            filterEdit.setText("")
            query = ""
            filterRow.visibility = View.GONE
            renderList(); renderMeta()
        }
        renderChrome()
    }

    private fun pickHost() {
        val live = FilesHub.liveSessions(this)
        val sh = Sheet(stage)
        sh.header(getString(R.string.fl_switch_host_title), getString(R.string.fl_switch_host_sub))
        if (live.none { it.id != sessionId }) {
            sh.body.addView(Ui.text(this, getString(R.string.fl_switch_host_none), Type.BODY_SM, R.color.cl_muted), lp(MATCH, WRAP).m(this, 20, 4, 20, 12))
        }
        for (s in live) {
            val dot = Controls.StatusDot(this).apply { set(if (s.state == SessionState.CONNECTED) Controls.Dot.OK else Controls.Dot.BUSY) }
            val r = Controls.row(this, s.host.displayName, s.host.address).lead(dot, 15, 16)
            if (s.id == sessionId) r.trail(Controls.badge(this, getString(R.string.fl_current), Controls.Tone.ACCENT))
            r.onClick { sh.dismiss(); if (s.id != sessionId) switchSession(s.id, null) }
            sh.body.addView(r, lp(MATCH, WRAP))
        }
        sh.show()
    }

    // ------------------------------------------------------------------------------------------------ docker / root
    private fun docker() {
        val c = conn ?: return
        val fs = client() ?: return
        stage.snack(getString(R.string.fl_docker_searching))
        Bg.run({
            val volumes = try { fs.list(DockerPick.VOLUMES); true } catch (e: FsException) { false }
            volumes
        }) { r ->
            val volumes = r.getOrNull() == true
            if (volumes) { go(DockerPick.VOLUMES, jump = true); return@run }
            FilesHub.exec(c, DockerPick.COMPOSE_FIND) { out ->
                val dirs = if (out != null) DockerPick.composeDirs(out) else emptyList()
                when (val p = DockerPick.pick(false, dirs)) {
                    is DockerPick.Pick.Volumes -> go(p.path, jump = true)
                    is DockerPick.Pick.One -> go(p.path, jump = true)
                    is DockerPick.Pick.Many -> Menus.show(stage, getString(R.string.fl_docker_pick_title), getString(R.string.fl_docker_pick_sub),
                        p.paths.map { d -> MenuItem(R.drawable.ic_fl_containers, FsPath.tilde(d, c.home)) { go(d, jump = true) } })
                    DockerPick.Pick.None -> {
                        val d = CDialog(stage).title(getString(R.string.fl_docker_none_title)).message(getString(R.string.fl_docker_none_body))
                        d.action(getString(R.string.cl_ok), primary = true)
                        d.show()
                    }
                }
            }
        }
    }

    /** 1.2.23 C57-B (rev-vc69 NIT-1): when this screen's Browse-as-root entry (probe or open) started (-1 = none in flight). */
    private var rootEnteringAt = -1L

    /** "Checking sudo…" in the status banner (the probe / root open is running). */
    private fun showRootChecking() {
        statusBanner.visibility = View.VISIBLE
        statusText.text = getString(R.string.fl_root_checking)
    }

    /** 1.2.23 C57-B (scope a): the reconnect banner's line (FilesOpenGen.lostLine: says so while a root request waits). */
    private fun lostText(): String = when (FilesOpenGen.lostLine(pendingRoot)) {
        FilesOpenGen.LostLine.ROOT_QUEUED -> getString(R.string.fl_lost_title_root, hostName)
        FilesOpenGen.LostLine.PLAIN -> getString(R.string.fl_lost_title, hostName)
    }

    /** 1.2.23 C57-B (scope a): refresh only the banner's line while it shows the reconnect state (pendingRoot changed). */
    private fun renderLostLine() {
        if (!::statusText.isInitialized || rootEnteringAt >= 0) return
        val c = conn
        val lost = c?.phase == FilesHub.Phase.LOST || (c?.phase == FilesHub.Phase.OPENING && all.isNotEmpty())
        if (lost) statusText.text = lostText()
    }

    /**
     * 1.2.23 C57-B (scope a, phone report 1.2.22 finding 1): "Will open as root when reconnected." — posted onto the
     * settled stage (the ⋮ sheet is closing when the row's tap runs) and kept FilesOpenGen.ROOT_QUEUED_SNACK_MS (8 s, as
     * fix41's View reason); the 3.2 s snack shown during the sheet's exit was never caught on the test phone in 6 taps. The
     * reconnect banner keeps saying it for as long as the request waits (lostText).
     */
    private fun rootQueuedSnack() {
        stage.post {
            if (isFinishing || isDestroyed || !pendingRoot) return@post
            stage.snack(getString(R.string.fl_root_queued), durationMs = FilesOpenGen.ROOT_QUEUED_SNACK_MS)
        }
    }

    /** 1.2.24 C59-B (fix87 item 9c): immediate re-asks in a row after an unanswered probe (reset by any real outcome). */
    private var rootReasks = 0

    internal fun enterRoot() {
        val c = conn ?: return
        // 1.2.23 C57-B (rev-vc69 NIT-1): an entry from this screen is already in flight (a tap on Checking sudo… while the
        // probe runs, a double tap) → only the banner again, never a second probe + root open
        if (FilesOpenGen.rootTap(rootEnteringAt, SystemClock.elapsedRealtime()) == FilesOpenGen.RootTap.SHOW_CHECKING) { showRootChecking(); return }
        // 1.2.21 C55-B (rev-vc67 NIT-2): not OPEN yet → remembered until the next OPEN (onConn); probe still running → ask
        // it and go from its callback; "needs passwordless sudo" only for a real "no" on this connection
        when (FilesOpenGen.rootEnter(c.phase == FilesHub.Phase.OPEN, c.rootProbe)) {
            // 1.2.22 C56-B (NIT-C): the snack says the request is kept ("Will open as root when reconnected")
            // 1.2.23 C57-B (scope a): posted after the sheet is off, 8 s, and the reconnect banner says it too
            FilesOpenGen.RootEnter.WAIT_OPEN -> { pendingRoot = true; rootQueuedSnack(); return }
            FilesOpenGen.RootEnter.PROBE -> {
                rootEnteringAt = SystemClock.elapsedRealtime()
                showRootChecking()
                val gen = c.openGen
                FilesHub.probeRoot(c) { ok ->
                    rootEnteringAt = -1L
                    statusBanner.visibility = View.GONE
                    if (isDestroyed || conn !== c) return@probeRoot
                    refreshRootRow()
                    renderChrome()
                    // 1.2.23 C57-B (scope f, rev-vc69 NIT-2 i): answered after the screen was left → no root, no new request
                    if (!FilesOpenGen.rootAnswerApplies(stopped, isDestroyed, conn === c)) return@probeRoot
                    // 1.2.22 C56-B (rev-vc68 NIT-2): the probe's exec itself failed (no answer) while the Conn stayed OPEN on
                    // the same generation → the existing root-failed text, not a silent park until a later reconnect
                    // 1.2.23 C57-B (scope b + f): a timed-out probe (hung sudo) is such a failure; and only while the SSH
                    // session is CONNECTED (a failure caused by a drop keeps the request instead)
                    val fresh = !FilesOpenGen.stale(gen, c.openGen)
                    val execFailedOpen = FilesOpenGen.execFailedOpen(ok, c.rootProbe, c.phase == FilesHub.Phase.OPEN, !fresh, FilesHub.sessionConnected(c))
                    val step = FilesOpenGen.afterProbe(ok, c.rootProbe, execFailedOpen)
                    if (step != FilesOpenGen.RootEnter.PROBE && step != FilesOpenGen.RootEnter.WAIT_OPEN) rootReasks = 0
                    when (step) {
                        FilesOpenGen.RootEnter.GO -> enterRoot()
                        FilesOpenGen.RootEnter.UNAVAILABLE -> { renderChrome(); stage.snack(getString(R.string.fl_root_unavailable)) }
                        FilesOpenGen.RootEnter.FAILED -> rootFailed(getString(R.string.fl_root_probe_failed))
                        // C56-B: an answer from a dropped connection that arrives after the next OPEN asks again now
                        // (before, it was parked until a later OPEN that might never come)
                        // 1.2.24 C59-B (fix87 item 9c, rev-vc70 NIT-1): an immediate re-ask is capped (ROOT_REASK_MAX in a row);
                        // past the cap the request waits for the next OPEN instead of re-probing every ~400 ms
                        else -> when (FilesOpenGen.reask(c.phase == FilesHub.Phase.OPEN, rootReasks)) {
                            FilesOpenGen.Reask.NOW -> { rootReasks++; enterRoot() }
                            FilesOpenGen.Reask.WAIT_OPEN -> { val open = c.phase == FilesHub.Phase.OPEN; rootReasks = 0; pendingRoot = true; rootCappedOpen = open }
                        }
                    }
                }
                return
            }
            FilesOpenGen.RootEnter.UNAVAILABLE -> { stage.snack(getString(R.string.fl_root_unavailable)); return }
            FilesOpenGen.RootEnter.FAILED -> return // rootEnter never answers FAILED (only afterProbe does)
            FilesOpenGen.RootEnter.GO -> {}
        }
        rootEnteringAt = SystemClock.elapsedRealtime()
        showRootChecking()
        FilesHub.openRoot(c) { err ->
            rootEnteringAt = -1L
            statusBanner.visibility = View.GONE
            if (isDestroyed) return@openRoot
            // 1.2.23 C57-B (scope f, rev-vc69 NIT-2 i): the root client opened after the screen was left (or for another
            // session) → no switch and no new request; the hub keeps the client for the editor / the next Browse as root
            if (!FilesOpenGen.rootAnswerApplies(stopped, isDestroyed, conn === c)) { renderChrome(); return@openRoot }
            // 1.2.20 C54-B (rev-vc66 NIT-2): the root open raced a reconnect — try once more when the connection is OPEN
            if (FilesOpenGen.rootAnswer(err) == FilesOpenGen.RootAnswer.SUPERSEDED) {
                // 1.2.21 C55-B (rev-vc67 NIT-2): not OPEN yet → remembered for the next OPEN instead of dropped
                if (!isDestroyed) { if (conn?.phase == FilesHub.Phase.OPEN) enterRoot() else pendingRoot = true }
                return@openRoot
            }
            if (err != null) { rootFailed(err); return@openRoot }
            asRoot = true
            selection.clear()
            Haptics.confirm(root)
            stage.snack(getString(R.string.fl_root_on))
            renderChrome()
            refresh()
        }
    }

    private fun rootFailed(err: String) {
        asRoot = false
        renderChrome()
        stage.snack(getString(R.string.fl_root_failed, err))
    }

    internal fun leaveRoot() {
        val c = conn ?: return
        asRoot = false
        selection.clear()
        FilesHub.leaveRoot(c)
        renderChrome()
        refresh()
    }

    // ------------------------------------------------------------------------------------------------ small actions
    internal fun copyPath(p: String) {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText(getString(R.string.fl_props_path), p))
        // Android 13+ shows its own clipboard confirmation; ours only below that.
        if (android.os.Build.VERSION.SDK_INT < 33) stage.snack(getString(R.string.fl_path_copied))
    }

    internal fun terminalHere(dir: String) { WorkspaceEntry.openTerminalAt(this, sessionId, dir) }

    internal fun existingNames(): Set<String> = all.map { it.name }.toHashSet()

    // ------------------------------------------------------------------------------------------------ transfers
    private fun mine(t: TransferState) = FilesHub.baseId(t.sessionId) == sessionId

    private fun onTransfers(states: List<TransferState>) {
        if (!::transfersBtn.isInitialized) return
        val first = jobStatus.isEmpty()
        val mineList = states.filter { mine(it) }
        val active = mineList.count { it.isActive }
        val trWas = transfersBtn.visibility
        transfersBtn.visibility = if (mineList.isNotEmpty()) View.VISIBLE else View.GONE
        // fix10b RC9-E23: the transfers button takes 48 dp from the host chip; the list/grid toggle may move to ⋮.
        if (trWas != transfersBtn.visibility && ::viewToggle.isInitialized)
            viewToggle.visibility = if (chromeVis().viewToggleInBar) View.VISIBLE else View.GONE
        transfersBadge.visibility = if (active > 0) View.VISIBLE else View.GONE
        transfersBadge.text = active.toString()
        transfersBtn.contentDescription = if (active > 0) Fmt.plural(this@FilesActivity, R.plurals.fl_transfers_badge_a11y, active, active)
            else getString(R.string.fl_transfers)
        var touchesHere = false
        for (t in states) {
            val prev = jobStatus.put(t.id, t.status)
            if (first || prev == t.status || prev == null && !t.isActive && t.status != TransferStatus.DONE) continue
            if (t.isActive) continue
            if (!mine(t)) continue
            if (t.kind != TransferKind.DOWNLOAD) {
                val dirs = listOfNotNull(t.finalPath ?: t.remotePath).map { FsPath.parent(it) } +
                    (if (t.kind == TransferKind.MOVE || t.kind == TransferKind.DELETE) listOf(FsPath.parent(t.remotePath)) else emptyList())
                if (dirs.any { it == path }) touchesHere = true
                if (t.kind == TransferKind.DELETE || t.kind == TransferKind.MOVE) touchesHere = touchesHere || all.any { it.path == t.remotePath }
            }
            val share = shares.firstOrNull { t.id in it.ids }
            if (share != null) { onShareJob(share, t); continue }
            when (t.status) {
                TransferStatus.DONE -> if (t.kind == TransferKind.DOWNLOAD) {
                        // fix11 N11: a single-file download offers Open (folder downloads aren't registered).
                        if (SavedOpen.canOpen(t, SavedDocs.of(t.id) != null)) stage.snack(getString(R.string.fl_tr_saved, Names.visible(t.label)),
                            getString(R.string.fl_act_open), onAction = { openSaved(t.id) })
                        else stage.snack(getString(R.string.fl_tr_saved, Names.visible(t.label)))
                    }
                    else if (singleDeletes.remove(t.id)) stage.snack(getString(R.string.fl_deleted, Names.visible(t.label)))
                TransferStatus.FAILED -> if (singleDeletes.remove(t.id)) stage.snack(getString(R.string.fl_delete_failed,
                    Names.visible(t.label), FilesUi.errText(this, t.error, t.message)), getString(R.string.fl_tr_show), onAction = { openTransfers() })
                    else stage.snack(getString(R.string.fl_tr_finished_failed, Names.visible(t.label), FilesUi.errText(this, t.error, t.message)),
                    getString(R.string.fl_tr_show), onAction = { openTransfers() })
                else -> {}
            }
        }
        jobStatus.keys.retainAll(states.map { it.id }.toSet())
        if (singleDeletes.isNotEmpty()) { val live = FilesHub.transfers.jobs().mapTo(HashSet()) { it.id }; singleDeletes.retainAll(live) }
        if (touchesHere) scheduleReload()
        // Pickers' document grants: keep while a job can still run or be retried — and (fix11 N11) while a finished
        // single-file download still sits in the queue with its Open action.
        val liveIds = states.mapTo(HashSet()) { it.id }
        SavedDocs.retain(liveIds)
        val openable = SavedDocs.ids()
        SafGrants.releaseExcept(this, states.filter { it.status != TransferStatus.DONE && it.status != TransferStatus.CANCELLED &&
            it.status != TransferStatus.SKIPPED || it.id in openable }.map { it.id }.toSet())
    }

    internal fun openTransfers() { TransfersSheet(this, sessionId).show() }

    /** fix11 N11: opens a finished single-file download in the phone's app for its type (plain snack when none). */
    internal fun openSaved(jobId: String) {
        val d = SavedDocs.of(jobId) ?: return
        val name = Names.visible(d.name)
        try { startActivity(SavedDocs.viewIntent(d)) }
        catch (_: android.content.ActivityNotFoundException) { stage.snack(getString(R.string.fl_open_no_app, name)) }
        catch (_: SecurityException) { stage.snack(getString(R.string.fl_open_lost, name)) }
    }

    // ------------------------------------------------------------------------------------------------ SAF: upload / download / share
    internal fun requireClient(): RemoteFs? {
        val fs = client()
        if (fs == null) stage.snack(getString(R.string.fl_err_not_connected).replaceFirstChar { it.uppercase() })
        return fs
    }

    internal fun upload() {
        if (requireClient() == null || path.isEmpty()) return
        val target = path
        val rootJob = asRoot
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
            .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        val ok = launchForResult(i) { rc, data ->
            if (rc != RESULT_OK || data == null) return@launchForResult
            val uris = ArrayList<Uri>()
            data.clipData?.let { cd -> for (k in 0 until cd.itemCount) cd.getItemAt(k).uri?.let { uris += it } }
            if (uris.isEmpty()) data.data?.let { uris += it }
            if (uris.isNotEmpty()) startUploads(target, rootJob, uris)
        }
        if (!ok) stage.snack(getString(R.string.fl_saf_missing))
    }

    private fun startUploads(target: String, rootJob: Boolean, uris: List<Uri>) {
        val app = applicationContext
        Bg.run({ uris.map { SafSource(app, it) } }) { r ->
            val sources = r.getOrNull()
            if (sources == null || sources.isEmpty()) { stage.snack(getString(R.string.fl_read_failed, uris.firstOrNull()?.lastPathSegment?.substringAfterLast('/') ?: "")); return@run }
            val existing = if (target == path) existingNames() else emptySet()
            val clashes = sources.filter { it.displayName in existing }
            val begin = { policy: ConflictPolicy ->
                val jobs = sources.map { s ->
                    TransferJob(TransferKind.UPLOAD, FilesHub.queueId(sessionId, rootJob), Names.visible(s.displayName), FsPath.join(target, s.displayName),
                        source = s, policy = policy)
                }
                val ids = FilesHub.enqueue(jobs)
                ids.forEachIndexed { k, id -> SafGrants.hold(this, id, sources[k].uri, write = false) }
                val n = ids.size
                stage.snack(Fmt.plural(this@FilesActivity, R.plurals.fl_tr_started_upload, n, n), getString(R.string.fl_tr_show),
                    onAction = { openTransfers() })
            }
            if (clashes.isEmpty()) begin(ConflictPolicy.FAIL)
            else FilesDialogs.conflict(this, clashes.map { it.displayName }) { begin(it) }
        }
    }

    internal fun downloadOne(e: RemoteEntry) {
        if (e.isDirectoryLike) { stage.snack(getString(R.string.fl_download_folder)); return }
        if (requireClient() == null) return
        val rootJob = asRoot
        val i = Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
            .setType(SafNames.mime(e.name)).putExtra(Intent.EXTRA_TITLE, SafNames.clean(e.name))
        val ok = launchForResult(i) { rc, data ->
            val uri = data?.data
            if (rc != RESULT_OK || uri == null) return@launchForResult
            val job = TransferJob(TransferKind.DOWNLOAD, FilesHub.queueId(sessionId, rootJob), Names.visible(e.name), e.path,
                sink = SafSink(this, uri, SafNames.clean(e.name)))
            val id = FilesHub.enqueue(listOf(job)).first()
            SafGrants.hold(this, id, uri, write = true)
            SavedDocs.remember(id, uri, SafNames.clean(e.name)) // fix11 N11: Open once it's done
            stage.snack(Fmt.plural(this@FilesActivity, R.plurals.fl_tr_started_download, 1, 1), getString(R.string.fl_tr_show),
                onAction = { openTransfers() })
        }
        if (!ok) stage.snack(getString(R.string.fl_saf_missing))
    }

    /** Several files: pick a phone folder once (OPEN_DOCUMENT_TREE), one document per file in it. */
    internal fun downloadMany(items: List<RemoteEntry>) {
        val files = items.filter { !it.isDirectoryLike }
        if (files.isEmpty()) { stage.snack(getString(R.string.fl_download_folder)); return }
        if (files.size == 1) { endSelection(); downloadOne(files[0]); return }
        if (requireClient() == null) return
        val rootJob = asRoot
        val ok = launchForResult(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)) { rc, data ->
            val tree = data?.data
            if (rc != RESULT_OK || tree == null) return@launchForResult
            val app = applicationContext
            Bg.run({ files.map { e -> e to SafTree.create(app, tree, SafNames.clean(e.name)) } }) { r ->
                val made = r.getOrNull().orEmpty().filter { it.second != null }
                if (made.isEmpty()) { stage.snack(getString(R.string.fl_saf_missing)); return@run }
                val jobs = made.map { (e, uri) ->
                    TransferJob(TransferKind.DOWNLOAD, FilesHub.queueId(sessionId, rootJob), Names.visible(e.name), e.path,
                        sink = SafSink(this, uri!!, SafNames.clean(e.name)))
                }
                val ids = FilesHub.enqueue(jobs)
                ids.forEachIndexed { k, id -> SafGrants.hold(this, id, made[k].second!!, write = true) }
                val n = ids.size
                stage.snack(Fmt.plural(this@FilesActivity, R.plurals.fl_tr_started_download, n, n), getString(R.string.fl_tr_show),
                    onAction = { openTransfers() })
                endSelection()
            }
        }
        if (!ok) stage.snack(getString(R.string.fl_saf_missing))
    }

    /** Share: copy to the app cache (≤ 50 MB) through the queue, then a chooser with a read grant on our provider. */
    internal fun share(e: RemoteEntry) {
        // fix10 SHOULD-2-04: regular files only (a link to a regular file is fine): no folders, devices, FIFOs or
        // broken links. The 50 MB cap itself lives in CacheSink's stream, so a link's own tiny size can't bypass it.
        val regular = e.type == EntryType.FILE || (e.type == EntryType.SYMLINK && e.linkTargetType == EntryType.FILE)
        if (!regular) { stage.snack(getString(R.string.fl_share_folder)); return }
        if (e.type == EntryType.FILE && e.size > ShareCache.MAX_BYTES) { stage.snack(getString(R.string.fl_share_too_big)); return }
        if (requireClient() == null) return
        val f = ShareCache.newFile(this, SafNames.clean(e.name))
        val sink = CacheSink(f, f.name)
        val job = TransferJob(TransferKind.DOWNLOAD, queueSession, Names.visible(e.name), e.path, sink = sink)
        val id = FilesHub.enqueue(listOf(job)).first()
        shares += ShareGroup(mutableSetOf(id), mutableMapOf(id to f), listOf(sink))
        stage.snack(getString(R.string.fl_share_preparing, Names.visible(e.name))) // fix42 SEC40-2: display only
    }

    private fun onShareJob(g: ShareGroup, t: TransferState) {
        when (t.status) {
            TransferStatus.DONE -> {
                g.ids.remove(t.id)
                if (g.ids.isNotEmpty()) return
                shares.remove(g)
                val files = g.files.values.filter { it.isFile }
                if (files.isEmpty()) return
                val f = files.first()
                val uri = ShareCache.uriFor(f)
                val send = Intent(Intent.ACTION_SEND).setType(SafNames.mime(f.name)).putExtra(Intent.EXTRA_STREAM, uri)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                send.clipData = ClipData.newRawUri(f.name, uri)
                try { startActivity(Intent.createChooser(send, getString(R.string.fl_share_chooser, Names.visible(f.name)))) }
                catch (x: android.content.ActivityNotFoundException) { stage.snack(getString(R.string.fl_saf_missing)) }
            }
            TransferStatus.FAILED, TransferStatus.CANCELLED -> {
                shares.remove(g)
                g.files.values.forEach { ShareCache.discard(it) }
                if (t.status == TransferStatus.FAILED && g.sinks.any { it.capHit }) stage.snack(getString(R.string.fl_share_too_big))
                else if (t.status == TransferStatus.FAILED)
                    stage.snack(getString(R.string.fl_share_failed, Names.visible(t.label), FilesUi.errText(this, t.error, t.message)))
            }
            else -> {}
        }
    }

    // ------------------------------------------------------------------------------------------------ rename / delete / view
    internal fun renameDialog(e: RemoteEntry) = FilesDialogs.rename(this, e)

    internal fun confirmDelete(items: List<RemoteEntry>) = FilesDialogs.delete(this, items)

    /** Runs the deletes: one queued DELETE job per item (recursive for folders), list refreshes as they land. */
    internal fun runDelete(items: List<RemoteEntry>) {
        // fix42 (SEC40-2): every TransferJob label is stored through Names.visible (the label is display-only: rows,
        // snacks, TalkBack); the path args stay raw.
        val jobs = items.map { TransferJob(TransferKind.DELETE, queueSession, Names.visible(it.name), it.path) }
        val ids = FilesHub.enqueue(jobs)
        if (items.size == 1) singleDeletes += ids
        endSelection()
        // fix10 S2: a queued delete isn't done yet: "Deleting X…" now, "Deleted X" / "Couldn't delete X" when it lands.
        if (items.size == 1) stage.snack(getString(R.string.fl_deleting_one, Names.visible(items[0].name)), getString(R.string.fl_tr_show),
            onAction = { openTransfers() })
        else stage.snack(Fmt.plural(this@FilesActivity, R.plurals.fl_deleted_many, items.size, items.size), getString(R.string.fl_tr_show),
            onAction = { openTransfers() })
    }

    internal fun view(e: RemoteEntry) {
        if (!FileKinds.canView(e)) {
            val tooBig = e.type == EntryType.FILE && e.size > FileViewer.MAX_BYTES
            // 1.0 fix41 (dev-phone-vc39b SHOULD-11: the test phone saw the sheet close and no message, twice — observed ~4–5 s and 20 s
            // after the tap, while the 3.2 s snack had most likely come and gone; the code path itself runs after the sheet is
            // off the stage, FileSheet.choose). The reason now stays 8 s, posted onto the settled stage, and over 1 MiB it
            // carries the way out the message names: Download (the sheet's own Download action, downloadOne).
            stage.post {
                if (isFinishing || isDestroyed) return@post
                if (tooBig) stage.snack(getString(R.string.fl_view_too_big), getString(R.string.fl_act_download), VIEW_REFUSED_SNACK_MS,
                    onAction = { downloadOne(e) })
                else stage.snack(getString(R.string.fl_view_not_text), durationMs = VIEW_REFUSED_SNACK_MS)
            }
            return
        }
        val fs = requireClient() ?: return
        FileViewer(this, fs, e).show()
    }

    companion object {
        private const val TAG = "ConsoluFiles"
        /** fix40 (UX39-2): the list's footer row under the last entry = the + FAB's band (58 dp + 18 dp margin + a gap). */
        internal const val FAB_BAND_DP = 96
        /** 1.0 fix41 (SHOULD-11): how long View's "can't open this here" reason stays (the default 3.2 s was missed twice). */
        internal const val VIEW_REFUSED_SNACK_MS = 8000L
        const val EXTRA_SESSION = "com.lulabs.consolu.extra.SESSION_ID"
        const val EXTRA_PATH = "com.lulabs.consolu.extra.FILES_PATH"
        private const val SI_SESSION = "fl.session"
        private const val SI_PATH = "fl.path"
        private const val SI_NAV = "fl.nav"
        private const val SI_ROOT = "fl.root"
        private const val SI_QUERY = "fl.query"
        private const val SI_HOST_ID = "fl.hostId"     // files10 (emu34 N1)
        private const val SI_HOST_NAME = "fl.hostName" // files10 (emu34 N1)
        /** fix10b RC9-E20: asks MainActivity to show its Hosts tab (requested from C03; same value both sides). */
        const val EXTRA_SHOW_HOSTS = "com.lulabs.consolu.extra.SHOW_HOSTS"

        fun intent(ctx: Context, sessionId: String, path: String?): Intent =
            Intent(ctx, FilesActivity::class.java).putExtra(EXTRA_SESSION, sessionId).apply {
                if (path != null) putExtra(EXTRA_PATH, path)
                addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
    }
}

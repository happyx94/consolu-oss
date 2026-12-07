package com.lulabs.consolu.ui.edit

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.MutableContextWrapper
import android.content.res.Configuration
import android.graphics.Outline
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.TextUtils
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.WindowInsets
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.lulabs.consolu.R
import com.lulabs.consolu.core.edit.Decoded
import com.lulabs.consolu.core.edit.LocalFormat
import com.lulabs.consolu.core.edit.Opened
import com.lulabs.consolu.core.edit.Refusal
import com.lulabs.consolu.core.edit.ServerDrift
import com.lulabs.consolu.core.edit.Step
import com.lulabs.consolu.core.edit.StepId
import com.lulabs.consolu.core.edit.StepStatus
import com.lulabs.consolu.core.edit.TabSet
import com.lulabs.consolu.core.edit.TextCodec
import com.lulabs.consolu.core.edit.Validators
import com.lulabs.consolu.core.edit.YamlTabs
import com.lulabs.consolu.core.edit.CheckMode
import com.lulabs.consolu.ui.common.BaseActivity
import com.lulabs.consolu.ui.common.Bg
import com.lulabs.consolu.ui.common.Fmt
import com.lulabs.consolu.ui.common.MenuItem
import com.lulabs.consolu.ui.common.Menus
import com.lulabs.consolu.ui.common.ThemeApply
import com.lulabs.consolu.ui.edit.drafts.DraftBanner
import com.lulabs.consolu.ui.edit.drafts.DraftFlow
import com.lulabs.consolu.ui.edit.drafts.DraftLoad
import com.lulabs.consolu.ui.edit.drafts.DraftNote
import com.lulabs.consolu.ui.edit.drafts.DraftRules
import com.lulabs.consolu.ui.edit.drafts.Drafts
import com.lulabs.consolu.ui.edit.drafts.EditorChecks
import com.lulabs.consolu.ui.edit.drafts.RootUpgrade
import com.lulabs.consolu.ui.edit.recent.RecentRules
import com.lulabs.consolu.ui.edit.recent.RecentSheet
import com.lulabs.consolu.ui.edit.recent.RecentStore
import com.lulabs.consolu.ui.edit.save.BackupsSheet
import com.lulabs.consolu.ui.edit.save.SaveFlow
import com.lulabs.consolu.ui.edit.web.BundleCheck
import com.lulabs.consolu.ui.edit.web.EditorBridge
import com.lulabs.consolu.ui.edit.web.SealedWebView
import com.lulabs.consolu.ui.files.FilesEntry
import com.lulabs.consolu.ui.files.FilesHub
import com.lulabs.consolu.ui.files.FilesOpenGen
import com.lulabs.consolu.ui.files.model.FileKinds
import com.lulabs.consolu.ui.files.model.LeaveGate
import com.lulabs.consolu.ui.kit.BackHandle
import com.lulabs.consolu.ui.kit.CDialog
import com.lulabs.consolu.ui.kit.ChordSets
import com.lulabs.consolu.ui.kit.Controls
import com.lulabs.consolu.ui.kit.EmptyState
import com.lulabs.consolu.ui.kit.FieldRow
import com.lulabs.consolu.ui.kit.Sheet
import com.lulabs.consolu.ui.kit.Type
import com.lulabs.consolu.ui.kit.Ui
import com.lulabs.consolu.ui.kit.Ui.MATCH
import com.lulabs.consolu.ui.kit.Ui.WRAP
import com.lulabs.consolu.ui.kit.Ui.dp
import com.lulabs.consolu.ui.kit.Ui.lp
import com.lulabs.consolu.ui.kit.Ui.m
import com.lulabs.consolu.ui.kit.spinner
import com.lulabs.consolu.ui.workspace.WorkspaceEntry

/*
 * Consolu 0.3 "Edit" (lane editor-host): the editor screen (mock 06, EDITOR_CONTRACT §4). Not exported.
 *
 *   app bar  ← · name ● · /dir (mono, start-ellipsis) · undo · search · ⋮
 *   [find bar]                                  (native, drives the page's search)
 *   chips    Read-only | ✎ Editing · nginx · 🔒 saves with sudo
 *   [banner] Reconnecting… / session ended / read-only reason
 *   code card (surface, 18 dp radius, line border) = the sealed CodeMirror page (SealedWebView + EditorBridge)
 *   coding keys (editing only)                  (rides above the keyboard)
 *   bottom   read-only: one big Edit button  |  editing: "2 changes · lines 13–14" + Review & save
 *
 * Opens READ-ONLY first; Edit decides the write channel (D-11: login user if it can write, else root through
 * `sudo -n` if that works, else a plain reason and no editing). The user's text lives in the page; a native mirror
 * (refreshed ~1.5 s after the last change) brings it back if the page's process dies. A theme / language recreate keeps
 * the very same WebView, bridge and session state ([Retained]); only a real finish closes them.
 * Nothing here logs file content: logcat (tag ConsoluEditor) gets counters and states only.
 *
 * tabs05 (0.5 "Workspace", WORKSPACE_CONTRACT W-10 / §4 / §5): up to 8 open files = tabs, each its own EditSession /
 * EditState / UiState ([Tab]); ONE sealed page holds one CodeMirror state per tab (bridge rev 4). The code below works on
 * `session` / `st` / `ui` = the tab in context ([cur]): the shown tab ([active]), or — inside [inTab] — the tab an async
 * answer (open, save, draft, root probe, page event) belongs to; screen chrome renders only for the shown tab. A tab's
 * page state exists once it was shown ([UiState.inited]); a stored tab's text is mirrored when it is switched away from,
 * so a renderer loss re-opens every tab from its own text (undo / selection / find are what a loss costs, as in 0.4).
 * Tab rules (room, LRU, labels, leave text): [TabRules] (JVM-tested). Strip: [EditorTabStrip], hidden with one tab.
 */
internal class EditorActivity : BaseActivity(), EditorBridge.Listener, SealedWebView.Events, EditorFind.Listener,
    EditorTabStrip.Listener, TabsSheet.Host {

    /** Screen state that survives a recreate (with the WebView). */
    internal class UiState {
        var editing = false
        var dirty = false
        var changedLines = 0
        /** ed10 (1.0, dev-phone-vc38): separate places changed (page `changes`) — what the status and save button count. */
        var changes = 0
        var firstLine = 0
        var lastLine = 0
        var canUndo = false
        var canRedo = false
        var pageReady = false
        var inited = false
        /** Last known page text while dirty (null = same as the baseline / unknown). */
        var mirror: String? = null
        var mirrorAt = 0L
        var findOpen = false
        var renderLosses = 0
        var opening = false
        var openError: String? = null
        /** fix20-host (RC18-E05): the failed open was a login-user "permission denied" and `sudo -n` works here. */
        var rootOffer = false
        /** D-11: root must write (login user can't) and `sudo -n` works; switch at Edit. */
        var rootNeeded = false
        /** D-11: no way to write; the reason shown instead of Edit. */
        var writeBlock: String? = null
        /** 1.2.23 C57-B2 (rev-vc70 SHOULD-1): [writeBlock] is the "server didn't answer the sudo check" one (Try again). */
        var sudoNoAnswer = false
        /** 1.2.24 C59-B (fix87 item 2): Try again's sudo re-check is running — busy banner, no Edit button (EditLines.editButton). */
        var sudoChecking = false
        /** 1.2.25 C60-B (fix88 item 3): [sudoChecking] is the FIRST check after the open (Edit hidden from the start). */
        var sudoFirst = false
        /** 1.2.25 C60-B (fix88 item 3): the first check has run past EditLines.SUDO_FIRST_BANNER_MS → 「Checking sudo…」 shows. */
        var sudoSlow = false
        var accessKnown = false
        var gotoDone = false
        var lineCount = 0
        /** 1.2.19 C53-B (scope e): Reconnect was tapped and its new session is this tab's (ReconnectFeedback). */
        var reconnectAsked = false
        /** fix20-host RC19-P03: the page's `changed` carries `lines` (then [lineCount] follows the buffer). */
        var linesLive = false
        var indent = EditIndent.Indent(4, true)
        var lossy = false
        // UX S12 (drafts): checked once per open; an offer waits for Restore / Discard and blocks writes meanwhile.
        // drafts03 (review-r3 SHOULD-1/2): the kept draft's lifetime is DraftFlow's (offer survives clean / discard paths).
        val drafts = DraftFlow()
        var draftPending: String? = null
        var draftLastWrite: Long? = null
        /** An init was sent; its first `changed` may be dirty on purpose (mirror / restored draft), not an edit. */
        var initPending = false
        /** 1.2.16 fix75: the file changed on the server since the baseline (banner); [driftKept] = the state Keep mine answered. */
        var drift: ServerDrift.Stamp? = null
        var driftKept: ServerDrift.Stamp? = null
        /** drafts03 (review-r3 NIT-6): the server this screen's text came from (recorded at open), for Reconnect. */
        var origin: EditorChecks.Target? = null
        /**
         * 1.0 fix43 (review-sec-vc41 SEC41-2): the TabSet endpoint this tab's text was opened on — the live session's host
         * when the tab was made, then when its text arrived ([TabSetStore.liveEndpoint]); null = unknown. Back keeps a tab
         * in the host's set only when this equals the endpoint the set is bound to ([TabRules.fromOrigin]).
         */
        var originEp: String? = null
        /** fix20-host (drops04 F1): a CONNECTION_LOST open waits once for the reconnect instead of failing. */
        val openRetry = OpenRetry()
        /** The CONNECTION_LOST that started the wait (shown if no reconnect comes). */
        var openLostErr: Throwable? = null
        /** fix20-host-r: the hub's SFTP client the failed open ran on (identity only: a different open one = reconnected). */
        var openFs0: Any? = null
        /** tabs05: the caret's last line (a re-init after a renderer loss puts it back there). */
        var cursorLine = 0
        /** ed10 (O1): the caret's last column with [cursorLine] (Back to Hosts keeps both in the host's tab set). */
        var cursorCol = 1
        /** tabs05: this tab's find bar (query + flags) while another tab is shown; null = closed / empty. */
        var findQuery: EditorFind.Query? = null
        /** The root channel is being reopened after a reconnect (was per screen; per tab since 0.5). */
        var rootReopening = false
        /** 1.0 fix44 (review-sec-vc42 SEC42-3): this tab's moved-host refusal was said (once per tab, at a reconnect). */
        var movedNoted = false
    }

    /** tabs05: a tab as kept across a recreate (no views, no activity). */
    private class SavedTab(val id: Int, val state: EditState, val ui: UiState, val hostId: String, val path: String, val startLine: Int?,
                           val hostLabel: String, val lastUsed: Long, val startCol: Int = 1, val startLen: Int = 0)

    private class Retained(val tabs: List<SavedTab>, val activeId: Int, val web: SealedWebView?, val bridge: EditorBridge, val at: Long,
                           val pageReady: Boolean, val losses: Int, val lastTabId: Int, val closing: Boolean = false)

    /**
     * tabs05 (W-10): one open file. While it is [cur], its objects are this screen's `session` / `st` / `ui`. Its own
     * runnables (open retry, mirror, draft) and listeners ([Hooks]) re-enter it through [inTab], so an answer for one file
     * never lands in another.
     */
    private inner class Tab(val id: Int, var session: EditSession, var st: EditState, val ui: UiState, var startLine: Int?,
                            var hostLabel: String) {
        /** 1.2.26 C61-B (fix89 BUG-B): the returned session id this tab last tried to move onto (once per id). */
        var adoptTriedFor: String? = null
        var lastUsed = SystemClock.uptimeMillis()
        /** ed10 (ux05-N13): with [startLine], the 1-based column (UTF-16 units) and the length to select (Find's match; 0 = caret). */
        var startCol = 1
        var startLen = 0
        /** 1.2.37 C72-B (vc42 N-2): made by a tab-set / process-death restore, not by the user's open — its first open
         *  keeps the file's Recent time (RecentRules.noteOpen) instead of re-stamping it "now". */
        var restored = false
        val hooks = Hooks(this)
        val retryTick = Runnable { inTab(this) { onOpenRetryTick() } }
        val mirrorTick = Runnable { inTab(this) { refreshMirror() } }
        val draftTick = Runnable { inTab(this) { writeDraft() } }
        init { wire() }
        /** Answers of this file's background thread run with this tab in context. */
        fun wire() { session.around = { b -> inTab(this) { b() } } }
    }

    private inner class Hooks(val tab: Tab) : FilesHub.ConnListener, EditListener {
        override fun onConn(c: FilesHub.Conn) { inTab(tab) { onTabConn(c) } }
        override fun onBaseline(o: Opened) { inTab(tab) { onTabBaseline(o) } }
    }

    private val tabs = ArrayList<Tab>()
    /** The tab the code works on (see the class comment); [active] = the shown one. */
    private lateinit var cur: Tab
    private lateinit var active: Tab
    private var inTabDepth = 0
    private var lastTabId = 0
    /** 1.2.37 C72-B: set by a retained recreate; attachWeb re-sends every opened tab's page words once. */
    private var resendWords = false
    private val selLog = SelLog() // 1.2.37 C72-B: `sel:` lines, rate-capped
    private var pageReady = false
    /** Renderer losses of this screen's page (all tabs; MAX_RENDER_LOSSES as in 0.4). */
    private var pageLosses = 0
    private val hasTab: Boolean get() = ::cur.isInitialized
    private val session: EditSession get() = cur.session
    private val st: EditState get() = cur.st
    private val ui: UiState get() = cur.ui
    private val hostLabel: String get() = cur.hostLabel
    private val startLine: Int? get() = cur.startLine

    /** Runs [block] with [t] in context (no-op once [t] closed). Back at the top level the shown tab is in context again. */
    private fun inTab(t: Tab, block: () -> Unit) {
        if (t !in tabs) return
        if (isDestroyed) { if (handedOver) handOver(t, block); return }
        if (t === cur) { block(); return }
        val prev = cur
        cur = t; inTabDepth++
        try { block() } finally {
            inTabDepth--
            cur = if (inTabDepth > 0 && prev in tabs) prev else active
        }
    }

    /**
     * tabs05: an answer that reaches this instance after a recreate (an open / save / probe started before the theme or
     * language switch) still lands in its own file's state — this tab's EditState / UiState are the next instance's too
     * (Retained) — as 0.4's single file did; page and screen work is left to the next instance ([resync]). Page-touching
     * calls ([sendInit], [newWeb], [refreshMirror], tab closes / switches) are no-ops on a destroyed instance.
     */
    private fun handOver(t: Tab, block: () -> Unit) {
        val prev = cur
        cur = t
        try { block() } finally { cur = prev }
        successor()?.resync(t.id)
    }

    /** The instance that took this one's tabs over after a recreate (same token), if any. */
    private fun successor(): EditorActivity? = LIVE[token]?.get()?.takeIf { it !== this && !it.isDestroyed }

    /** tabs05: the previous instance just updated tab [id]'s state (see [handOver]): page + screen catch up here. */
    private fun resync(id: Int) {
        val t = tabOf(id) ?: return
        if (isDestroyed || !::back.isInitialized) return
        inTab(t) {
            if (session.isOpened && t === active) ensurePage()
            if (ui.editing && ui.inited && pageReady && t === active) bridge.setReadOnly(false)
        }
        back.set(backWanted())
        renderStrip()
        render()
    }

    /** tabs05: set when this instance handed its tabs to the next one (a recreate), see [handOver]. */
    private var handedOver = false

    private val tabSupplier: () -> Int? = { if (hasTab) cur.id else null }

    /** tabs05: page events and replies run with the tab they name in context (a closed tab's are dropped). */
    private val bridgeAround: (Int?, () -> Unit) -> Unit = { id, b ->
        if (hasTab && !isDestroyed) {
            if (id == null) inTab(active, b)
            else tabs.firstOrNull { it.id == id }?.let { inTab(it, b) }
        }
    }

    private fun freshBridge(): EditorBridge = EditorBridge().also { it.listener = this; it.currentTab = tabSupplier; it.around = bridgeAround }

    private var bridge = freshBridge()
    private var web: SealedWebView? = null
    private var token: String = ""
    private val main = Handler(Looper.getMainLooper())
    private lateinit var prefs: android.content.SharedPreferences

    // views
    private lateinit var col: LinearLayout
    private lateinit var nameV: TextView
    private var dot: android.graphics.drawable.Drawable? = null
    private lateinit var pathV: TextView
    private lateinit var undoBtn: ImageView
    private lateinit var redoBtn: ImageView
    /** UX S1: Review & save in the app bar while the save bar is hidden (cramped + keyboard up + changes). */
    private lateinit var saveBtn: ImageView
    private lateinit var searchBtn: ImageView
    /** fix18 (RC17-E04): the app bar row (its width decides which actions move into ⋮). */
    private lateinit var appBar: LinearLayout
    /** fix18 (RC17-E04): app bar actions moved into ⋮ so the file name stays readable ("search", "redo"; EditorBar). */
    private var barMoved: List<String> = emptyList()
    private lateinit var find: EditorFind
    private lateinit var strip: EditorTabStrip
    /** ed10 N12: the strip + its fixed "all tabs" count button (the row the space plan measures and hides). */
    private lateinit var stripRow: LinearLayout
    private lateinit var tabsBtn: TextView
    private lateinit var chips: com.lulabs.consolu.ui.kit.FlowRow
    private lateinit var banner: LinearLayout
    private lateinit var bannerSpin: View
    private lateinit var bannerIcon: ImageView
    private lateinit var bannerText: TextView
    private lateinit var bannerAction: TextView
    private lateinit var bannerRow2: LinearLayout
    private lateinit var bannerAlt: TextView
    private lateinit var bannerMain: TextView
    /** 1.2.18 C52-B (BannerFit): the row-1 button when it moved down to row 2 (first). */
    private lateinit var bannerTop2: TextView
    private lateinit var card: FrameLayout
    private lateinit var stateBox: FrameLayout
    private lateinit var keys: EditorKeys
    private lateinit var bottom: FrameLayout
    private lateinit var back: BackHandle
    private var imeUp = false
    private var imeBottom = 0
    /** RC14-E05: a system Back hid the keyboard and the insets haven't reported it gone (or back) since. */
    private var imeHideAsked = false

    // ------------------------------------------------------------------------------------------------ lifecycle
    override fun onCreate(savedInstanceState: Bundle?) {
        ThemeApply.apply(this)
        super.onCreate(savedInstanceState)
        com.lulabs.consolu.ui.workspace.WorkspaceNav.install(this) // nav03: one editor per task, Back to Hosts asks first
        setTitle(R.string.ed_title)
        FilesHub.init(this)
        prefs = getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val sid = intent.getStringExtra(EditorLauncher.EXTRA_SESSION)
        val hostId = intent.getStringExtra(EditorLauncher.EXTRA_HOST)
        val path = intent.getStringExtra(EditorLauncher.EXTRA_PATH)
        if (sid == null || hostId == null || path == null || !path.startsWith("/")) { finish(); return }
        val line0 = intent.getIntExtra(EditorLauncher.EXTRA_LINE, 0).takeIf { it > 0 }
        val col0 = intent.getIntExtra(EditorLauncher.EXTRA_COL, 1)
        val len0 = intent.getIntExtra(EditorLauncher.EXTRA_LEN, 0)
        val asRoot = intent.getBooleanExtra(EditorLauncher.EXTRA_ROOT, false)
        sweepRetained()
        token = savedInstanceState?.getString(SI_TOKEN) ?: java.util.UUID.randomUUID().toString()
        LIVE[token] = java.lang.ref.WeakReference(this) // tabs05: a previous instance's late answers find this one (handOver)
        val r = RETAINED.remove(token)
        val kept = r?.tabs?.filter { !it.state.closed }.orEmpty()
        if (r != null && kept.isNotEmpty()) {
            // tabs05: a theme / language recreate keeps every tab (state, page, bridge); EditSessions are rebuilt for this screen
            bridge = r.bridge
            bridge.listener = this; bridge.currentTab = tabSupplier; bridge.around = bridgeAround
            web = r.web?.takeIf { !it.dead }
            web?.wrapper?.setBaseContext(this)
            pageReady = r.pageReady; pageLosses = r.losses; lastTabId = r.lastTabId
            resendWords = true // 1.2.37 C72-B (rev-vc83 SHOULD-1): the language may have changed — attachWeb re-sends the words
            for (k in kept) {
                // 1.2.26 C61-B (fix89 BUG-B): a kept label that is an id gets the real name (or the fallback word)
                val lbl = if (HostLabels.looksLikeId(k.hostLabel, k.hostId)) labelFor(FilesHub.session(this, k.state.sessionId)?.host?.displayName, k.hostId) else k.hostLabel
                val s = EditSession(this, stage, k.state.sessionId, k.hostId, lbl, k.path, k.state.asRoot == true, k.state)
                val t = Tab(k.id, s, k.state, k.ui, k.startLine, lbl)
                t.lastUsed = k.lastUsed; t.startCol = k.startCol; t.startLen = k.startLen
                tabs.add(t)
            }
            active = tabs.firstOrNull { it.id == r.activeId } ?: tabs.maxByOrNull { it.lastUsed }!!
            cur = active
            if (web == null) {
                // the page died while the screen was being recreate: a fresh page re-inits from the mirrors below
                r.web?.destroySealed("dead-on-recreate")
                bridge.close(); bridge = freshBridge()
                pageReady = false
                for (t in tabs) t.ui.inited = false
            }
        } else {
            r?.web?.destroySealed("stale")
            r?.tabs?.forEach { k -> if (!k.state.closed) { k.state.closed = true; k.state.executor.shutdown() } }
            val t = newTab(sid, hostId, path, asRoot, line0, col0, len0)
                // 1.2.37 C72-F (rev-vc84 NIT-1): after a process death the launch tab is a restore too, not the user's open;
                // 1.2.45 C80-B (phone report 1.2.44 F2): so is the Editor tab's kept tab set (EditorLauncher.EXTRA_RESTORE)
                .also { it.restored = RecentRules.launchRestored(savedInstanceState != null, intent.getBooleanExtra(EditorLauncher.EXTRA_RESTORE, false)) }
            tabs.add(t); active = t; cur = t
            // tabs05: after a process death the other tabs come back too (their files reopen; drafts offer unsaved text)
            savedInstanceState?.let { restoreTabList(it) }
            if (savedInstanceState == null) restoreTabSet(t, attach = false) // ed10 (O1): the host's tabs from Back to Hosts
        }
        for (t in tabs) { t.ui.pageReady = pageReady; FilesHub.session(this, t.st.sessionId)?.let { t.st.loginUser = it.host.username } }
        build()
        back = BackHandle(this, { onSystemBack() }) // RC14-E05: keyboard first (EditorBack); the app bar ← = onBackStep
        syncBack() // RC14-E06: a recreate with unsaved changes keeps its Back question
        // connection: (re)attach each tab's hooks as its listener; the old instance's (if any) let go
        for (t in tabs) {
            val s = t.st
            val old = s.connListener
            s.listener = t.hooks
            s.connListener = t.hooks
            s.conn = FilesHub.attach(this, s.sessionId, t.hooks)
            if (old != null && old !== t.hooks) s.conn?.let { FilesHub.detach(it, old) }
        }
        attachWeb()
        if (web == null && ui.openError == null) newWeb() // the page loads while the file opens
        render()
        for (t in ArrayList(tabs)) t.st.conn?.let { c -> inTab(t) { onTabConn(c) } }
        for (t in ArrayList(tabs)) inTab(t) { armOpenRetryTick() } // fix20-host F1: a recreate during the reconnect wait keeps its deadline
        bindChords()
        // 1.2.28 C63-B (rev-vc74b NIT-1b): the previous instance was closing with the host's last session when a
        // configuration recreate cut its CloseWait short — finish that close here (drafts are written again by
        // closeForLastSession's own reads; the old instance's onStop already wrote its last mirror). Posted, so it runs
        // after this screen is up and its page bridge is attached.
        if (CloseWait.resume(r?.closing == true, savedInstanceState?.getBoolean(SI_CLOSING) == true)) {
            Log.i(SealedWebView.LOG_TAG, "editor close carried over a recreate")
            main.post { if (!isFinishing && !isDestroyed) closeForLastSession() }
        }
    }

    /** tabs05: a new tab for [path] (not added yet). */
    private fun newTab(sid: String, hostId: String, path: String, asRoot: Boolean, line: Int?, col: Int = 1, len: Int = 0): Tab {
        val info = FilesHub.session(this, sid)
        val label = labelFor(info?.host?.displayName, hostId) // 1.2.26 C61-B (fix89 BUG-B): never the raw host id
        val s = EditState(sid)
        if (info != null) s.loginUser = info.host.username
        val u = UiState().also { it.pageReady = pageReady }
        u.originEp = TabSetStore.liveEndpoint(this, hostId, sid) // fix43 SEC41-2: the server this tab is opened on
        val id = TabRules.nextId(tabs.map { it.id }, lastTabId)
        lastTabId = id
        return Tab(id, EditSession(this, stage, sid, hostId, label, path, asRoot, s), s, u, line, label).also { t ->
            if (line != null) { t.startCol = col.coerceAtLeast(1); t.startLen = len.coerceIn(0, MAX_SEL_LEN) }
        }
    }

    /** tabs05: the tab list saved for a process death ([onSaveInstanceState]): hosts / paths / root modes, no text. */
    private fun restoreTabList(b: Bundle) {
        val sids = b.getStringArrayList(SI_TAB_SIDS) ?: return
        val hosts = b.getStringArrayList(SI_TAB_HOSTS) ?: return
        val paths = b.getStringArrayList(SI_TAB_PATHS) ?: return
        val roots = b.getBooleanArray(SI_TAB_ROOTS) ?: return
        if (sids.size != hosts.size || hosts.size != paths.size || paths.size != roots.size) return
        for (i in sids.indices) {
            if (tabs.size >= TabRules.MAX_TABS) break
            val p = paths[i]
            if (!p.startsWith("/") || TabRules.find(infos(), hosts[i], p) != null) continue
            tabs.add(newTab(sids[i], hosts[i], p, roots[i], null).also { it.lastUsed = 0L; it.restored = true })
        }
    }

    /**
     * keys04 (0.4 P-10): editor shortcuts (ui/kit/ChordSets.EDITOR), the same calls as the touch path; the page keeps its own
     * keymap (Ctrl+Z / Y, indent, move line...). Ctrl+S = Review & save (the review sheet first, never a silent save) and is
     * usable only while the save bar / ✓ would be; Ctrl+` = the Terminal tab (not ⋮ → Terminal here, which cd's in the shell);
     * Ctrl+Shift+E = ⋮ → Show in Files.
     */
    private fun bindChords() {
        stage.keys.bind(ChordSets.EDITOR, available = { id ->
            when (id) {
                ChordSets.ED_SAVE -> session.isOpened && session.opened.editable && !ui.lossy && ui.editing
                ChordSets.ED_FIND, ChordSets.ED_GOTO -> ui.pageReady
                else -> true
            }
        }) { id ->
            when (id) {
                ChordSets.ED_SAVE -> review()
                ChordSets.ED_FIND -> openFind()
                ChordSets.ED_GOTO -> gotoLine()
                ChordSets.ED_TERMINAL -> com.lulabs.consolu.ui.workspace.WorkspaceNav.terminalTab(this, session.sessionId)
                ChordSets.ED_FILES -> FilesEntry.open(this, session.sessionId, session.path)
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(SI_TOKEN, token)
        // 1.2.28 C63-B (rev-vc74b NIT-1b): a close cut short by this recreate is finished by the next instance
        outState.putBoolean(SI_CLOSING, CloseWait.carry(closingWithLastSession, lastCloseWait?.fired == true))
        if (hasTab) {
            // tabs05: which files were open (no text: drafts keep unsaved text encrypted), for a process-death restore
            outState.putStringArrayList(SI_TAB_SIDS, ArrayList(tabs.map { it.st.sessionId }))
            outState.putStringArrayList(SI_TAB_HOSTS, ArrayList(tabs.map { it.session.hostId }))
            outState.putStringArrayList(SI_TAB_PATHS, ArrayList(tabs.map { it.session.path }))
            outState.putBooleanArray(SI_TAB_ROOTS, tabs.map { it.session.asRoot }.toBooleanArray())
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (!hasTab || isFinishing) return
        // tabs05: WorkspaceNav brings this editor back — to a host's tab (the bar's Editor tab), or with a file to open
        val front = intent.getStringExtra(EXTRA_FRONT_HOST)
        if (front != null) {
            if (active.session.hostId != front) tabs.filter { it.session.hostId == front }.maxByOrNull { it.lastUsed }?.let { activate(it) }
            return
        }
        val sid = intent.getStringExtra(EditorLauncher.EXTRA_SESSION) ?: return
        val hostId = intent.getStringExtra(EditorLauncher.EXTRA_HOST) ?: return
        val path = intent.getStringExtra(EditorLauncher.EXTRA_PATH) ?: return
        if (!path.startsWith("/")) return
        openFile(sid, hostId, path, intent.getBooleanExtra(EditorLauncher.EXTRA_ROOT, false),
            intent.getIntExtra(EditorLauncher.EXTRA_LINE, 0).takeIf { it > 0 },
            intent.getIntExtra(EditorLauncher.EXTRA_COL, 1), intent.getIntExtra(EditorLauncher.EXTRA_LEN, 0),
            userOpen = !intent.getBooleanExtra(EditorLauncher.EXTRA_RESTORE, false)) // 1.2.45 C80-B (F2)
    }

    override fun onDestroy() {
        main.removeCallbacksAndMessages(null)
        if (::find.isInitialized) find.stop()
        if (hasTab) {
            if (!isFinishing) {
                // theme / language / memory recreate: keep the page, the bridge and every tab's state for the next instance
                web?.let { w -> (w.parent as? ViewGroup)?.removeView(w); w.wrapper.setBaseContext(applicationContext); w.events = null }
                bridge.listener = null
                bridge.currentTab = { null }
                bridge.around = { _, _ -> } // nothing reaches the old screen; the next instance installs its own
                for (t in tabs) t.st.listener = null
                handedOver = true
                RETAINED[token] = Retained(tabs.map { SavedTab(it.id, it.st, it.ui, it.session.hostId, it.session.path, it.startLine,
                    it.hostLabel, it.lastUsed, it.startCol, it.startLen) }, active.id, web, bridge, SystemClock.uptimeMillis(), pageReady, pageLosses, lastTabId,
                    CloseWait.carry(closingWithLastSession, lastCloseWait?.fired == true)) // 1.2.28 NIT-1b: the next instance finishes the close
                // tabs05: late answers on this instance (handOver) must never reach the shared page stamped with the next
                // instance's tab — this screen keeps an unconnected bridge (sends queue nowhere, waits answer null) and no page
                bridge = EditorBridge()
                web = null
            } else {
                // 1.2.30 C65-B (fix93): the last chance to keep the set while finishing (the sessions close next)
                if (TabCloseRules.onDestroy(hasTab, isFinishing, closeTabsDecided) == TabCloseRules.Keep.FOR_CLOSE)
                    rememberTabsForBack(TabCloseRules.dropDirtyOnDefault(), via = "destroy")
                web?.destroySealed("closed")
                web = null
                bridge.close()
                for (t in tabs) t.session.close()
                if (LIVE[token]?.get() === this) LIVE.remove(token)
                Log.i(SealedWebView.LOG_TAG, "editor closed: tabs=${tabs.size} renderLosses=$pageLosses")
            }
        }
        super.onDestroy()
    }

    override fun onLayoutConfigChanged(c: Configuration) {
        // rotation / size / keyboard: views relayout themselves; the save bar rule depends on the height
        if (::col.isInitialized) render()
    }

    /** 1.2.16 fix75: one stat per tab per return (ServerDrift.Gate); [stoppedOnce] = the screen was in the background. */
    private val driftGate = ServerDrift.Gate()
    private var stoppedOnce = false

    override fun onStart() {
        super.onStart()
        if (stoppedOnce) checkServerDrift() // 1.2.16 fix75: back from another app / the terminal
        // 1.2.25 C60-B (fix88 item 1): the screen came back in the same process — the onStop tab set isn't needed
        if (stopKeptHosts.isNotEmpty()) { for (h in stopKeptHosts) TabSetStore.forget(this, h); stopKeptHosts = emptySet() }
        driftStarted = true
        main.removeCallbacks(driftPoll); main.postDelayed(driftPoll, ServerDrift.POLL_MS) // 1.2.24 C59-B (fix87 item 4)
        // 1.2.26 C61-B (fix89 BUG-B): an ended tab follows its host's returned session (exit note Reconnect, Hosts)
        try { com.lulabs.consolu.ui.port.Backend.sessions(this).addListener(sessionsBack) } catch (_: Throwable) { }
        adoptReturnedSessions()
    }

    /** 1.2.24 C59-B (fix87 item 4): Read-only re-checks the server copy every ServerDrift.POLL_MS while started. */
    private var driftStarted = false
    private val driftPoll = object : Runnable {
        override fun run() {
            if (isDestroyed || !driftStarted) return
            adoptReturnedSessions() // 1.2.26 C61-B (fix89 BUG-B)
            if (hasTab) inTab(active) {
                if (ServerDrift.pollWanted(driftStarted, session.isOpened, ui.editing, ui.drift != null)) checkServerDrift()
            }
            main.postDelayed(this, ServerDrift.POLL_MS)
        }
    }

    override fun onStop() {
        super.onStop()
        driftStarted = false; main.removeCallbacks(driftPoll) // 1.2.24 C59-B (fix87 item 4)
        try { com.lulabs.consolu.ui.port.Backend.sessions(this).removeListener(sessionsBack) } catch (_: Throwable) { } // fix89 BUG-B
        stoppedOnce = true
        // UX S12: the draft is written now, not 5 s later (the process may go) — every tab with unsaved text
        if (hasTab) for (t in ArrayList(tabs)) inTab(t) { if (ui.dirty) refreshMirror(force = true) }
        // 1.2.25 C60-B (fix88 item 1): Android may end the process while this screen is stopped (notifications turned Off
        // in Settings revokes a runtime permission = the process is killed). Keep the tab set now, as Back to Hosts does,
        // so the host's next editor offers the same tabs; onStart forgets it again when this screen simply comes back.
        // 1.2.30 C65-B (fix93): while finishing, keep the set here if no close path did (finishAndRemoveTask and other
        // finishes that skip the overridable finish()).
        when (TabCloseRules.onStop(hasTab, isFinishing, closeTabsDecided)) {
            TabCloseRules.Keep.FOR_RETURN -> {
                val decided = closeTabsDecided // a keep for a kill is no close: the flag stays as it was
                try {
                    rememberTabsForNav(); stopKeptHosts = tabs.map { it.session.hostId }.toSet()
                } catch (_: Exception) { }
                closeTabsDecided = decided
            }
            TabCloseRules.Keep.FOR_CLOSE -> rememberTabsForBack(TabCloseRules.dropDirtyOnDefault(), via = "stop")
            TabCloseRules.Keep.NONE -> { }
        }
    }

    /** 1.2.25 C60-B (fix88 item 1): hosts whose tab set onStop kept (forgotten in onStart when this screen comes back). */
    private var stopKeptHosts: Set<String> = emptySet()

    // ------------------------------------------------------------------------------------------------ build
    private fun build() {
        col = Ui.vbox(this)
        col.setBackgroundColor(Ui.color(this, R.color.cl_bg))

        // app bar
        val bar = Ui.hbox(this).apply { gravity = Gravity.CENTER_VERTICAL }
        appBar = bar
        Ui.pad(bar, 4, 4, 4, 4)
        bar.addView(Controls.iconButton(this, R.drawable.ic_cl_back, getString(R.string.ed_back)) { onBackStep() })
        val titleBox = Ui.vbox(this)
        val nameRow = Ui.hbox(this).apply { gravity = Gravity.CENTER_VERTICAL }
        nameV = Ui.text(this, shown(baseName(session.path)), Type.TITLE).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.MIDDLE }
        nameV.compoundDrawablePadding = dp(this, 7)
        // accent_text, not accent: plain accent measured 1.65:1 on the light bg (tools/ui_contrast.py)
        dot = Ui.oval(Ui.color(this, R.color.cl_accent_text)).apply { val d8 = dp(this@EditorActivity, 8); setBounds(0, 0, d8, d8) }
        nameRow.addView(nameV, lp(WRAP, WRAP)) // WRAP (AT_MOST) still middle-ellipsizes; the dot then sits right after the name
        titleBox.addView(nameRow, lp(MATCH, WRAP))
        pathV = Ui.monoText(this, shown(dirName(session.path)), 12f, R.color.cl_muted).apply {
            maxLines = 1; ellipsize = TextUtils.TruncateAt.START
        }
        titleBox.addView(pathV, lp(MATCH, WRAP).m(this, 0, 1, 0, 0))
        bar.addView(titleBox, lp(0, WRAP, 1f).m(this, 6, 0, 4, 0))
        undoBtn = Controls.iconButton(this, R.drawable.ic_cl_undo, getString(R.string.ed_undo)) { bridge.cmd("undo") }
        undoBtn.setOnLongClickListener { if (ui.canRedo) { bridge.cmd("redo"); true } else false }
        Ui.a11yActions(undoBtn, custom = listOf(getString(R.string.ed_redo) to { bridge.cmd("redo") }))
        bar.addView(undoBtn)
        // UX S3: a visible Redo while there is something to redo (the long-press on Undo stays as a shortcut)
        redoBtn = Controls.iconButton(this, R.drawable.ic_cl_redo, getString(R.string.ed_redo)) { bridge.cmd("redo") }
        redoBtn.visibility = View.GONE
        bar.addView(redoBtn)
        saveBtn = Controls.iconButton(this, R.drawable.ic_cl_check, getString(R.string.ed_review_save), R.color.cl_accent_text) { review() }
        saveBtn.visibility = View.GONE
        bar.addView(saveBtn)
        searchBtn = Controls.iconButton(this, R.drawable.ic_cl_search, getString(R.string.ed_search)) { openFind() }
        bar.addView(searchBtn)
        bar.addView(Controls.iconButton(this, R.drawable.ic_cl_more, getString(R.string.ed_more)) { menu() })
        col.addView(bar, lp(MATCH, WRAP))

        // tabs05 (§5): the open files under the app bar (hidden with one tab)
        strip = EditorTabStrip(this, this)
        // ed10 N12 (review-ux-0.5): ~1.5 chips fit at 360 dp, so a fixed count button at the strip's end opens the
        // "Open tabs (n)" sheet (also in ⋮). 48 × 48 dp target; the count sits in a 26 dp rounded square (cl_text stroke
        // + text on cl_bg: 16.32 / 16.21 : 1 light / dark, measured — the QA captures).
        // The count is drawn like an icon (dp, not sp — it must stay inside its square at 2.0× Text size, as icons do);
        // its words live in the TalkBack label + tooltip ("All tabs, 8 open"), which follow the system text size.
        tabsBtn = TextView(this).apply {
            gravity = Gravity.CENTER
            Type.apply(this, Type.Style(12.5f, 700))
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 12.5f)
            setTextColor(Ui.color(this@EditorActivity, R.color.cl_text))
            includeFontPadding = false
            maxLines = 1
            val sq = Ui.round(this@EditorActivity, android.graphics.Color.TRANSPARENT, 7f, Ui.color(this@EditorActivity, R.color.cl_text), 1.8f)
            background = Ui.ripple(this@EditorActivity, Ui.inset(this@EditorActivity, sq, 11f, 11f), -1f)
            isClickable = true; isFocusable = true
            minWidth = Ui.dp(this@EditorActivity, 48); minHeight = Ui.dp(this@EditorActivity, 48)
            setOnClickListener { if (!stage.hasOverlay()) showTabsSheet() }
        }
        Ui.a11yActions(tabsBtn, click = getString(R.string.p10e_tabs_show_all))
        stripRow = Ui.hbox(this).apply { gravity = Gravity.CENTER_VERTICAL; setBackgroundColor(Ui.color(this@EditorActivity, R.color.cl_bg)) }
        stripRow.addView(strip, lp(0, WRAP, 1f))
        stripRow.addView(tabsBtn, lp(Ui.dp(this, 48), Ui.dp(this, 48)).m(this, 0, 0, 4, 0))
        stripRow.visibility = View.GONE
        col.addView(stripRow, lp(MATCH, WRAP).m(this, 0, 0, 0, 4))

        find = EditorFind(this, this)
        find.visibility = View.GONE
        // fix18 (RC17-E02): caret into / out of the find fields → the key row and the space plan follow (applySpace)
        find.onFieldFocus = { col.post { renderChrome() } }
        col.addView(find, lp(MATCH, WRAP))

        // Wraps instead of scrolling: measured 374.5 dp for "Editing · Dockerfile · saves with sudo" (EN, scale 1.0) on a
        // 360 dp phone — the D-11 sudo chip must never sit off-screen. Chips carry their own 8 dp end margin.
        chips = com.lulabs.consolu.ui.kit.FlowRow(this, hGapDp = 0, vGapDp = 6)
        Ui.pad(chips, 16, 0, 8, 10)
        col.addView(chips, lp(MATCH, WRAP))

        banner = Ui.vbox(this).apply { visibility = View.GONE }
        banner.background = Ui.round(this, Ui.color(this, R.color.cl_surface2), 14f)
        Ui.pad(banner, 12, 6, 6, 6)
        banner.minimumHeight = dp(this, 44)
        val bannerTop = Ui.hbox(this).apply { gravity = Gravity.CENTER_VERTICAL }
        bannerTop.minimumHeight = dp(this, 32)
        bannerSpin = spinner(this, 16)
        bannerTop.addView(bannerSpin, lp(dp(this, 16), dp(this, 16)).m(this, 0, 0, 10, 0))
        bannerIcon = Ui.image(this, R.drawable.ic_cl_lock, R.color.cl_muted, 18)
        bannerTop.addView(bannerIcon, lp(dp(this, 18), dp(this, 18)).m(this, 0, 0, 10, 0))
        bannerText = Ui.text(this, "", Type.BODY_SM, R.color.cl_text)
        bannerTop.addView(bannerText, lp(0, WRAP, 1f))
        bannerAction = Controls.textButton(this, "", style = Type.BUTTON_SM) { }
        bannerTop.addView(bannerAction, lp(WRAP, WRAP))
        banner.addView(bannerTop, lp(MATCH, WRAP))
        // UX S11: two actions (Reconnect + Copy all) sit on their own row under the text, end-aligned, primary last
        bannerRow2 = Ui.hbox(this).apply { gravity = Gravity.END or Gravity.CENTER_VERTICAL; visibility = View.GONE }
        bannerTop2 = Controls.textButton(this, "", style = Type.BUTTON_SM) { }.apply { visibility = View.GONE }
        bannerRow2.addView(bannerTop2, lp(WRAP, WRAP))
        bannerAlt = Controls.textButton(this, "", R.color.cl_text, style = Type.BUTTON_SM) { }
        bannerRow2.addView(bannerAlt, lp(WRAP, WRAP))
        bannerMain = Controls.textButton(this, "", style = Type.BUTTON_SM) { }
        bannerRow2.addView(bannerMain, lp(WRAP, WRAP))
        banner.addView(bannerRow2, lp(MATCH, WRAP))
        banner.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        col.addView(banner, lp(MATCH, WRAP).m(this, 10, 0, 10, 8))

        // code card
        card = FrameLayout(this)
        card.background = Ui.round(this, Ui.color(this, R.color.cl_surface), 18f, Ui.color(this, R.color.cl_line), 1f)
        card.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(v: View, o: Outline) { o.setRoundRect(0, 0, v.width, v.height, Ui.dpF(v.context, 18f)) }
        }
        card.clipToOutline = true
        val px = dp(this, 1); card.setPadding(px, px, px, px)
        stateBox = FrameLayout(this)
        card.addView(stateBox, Ui.flp(MATCH, MATCH))
        col.addView(card, lp(MATCH, 0, 1f).m(this, 10, 0, 10, 6))

        keys = EditorKeys(this) { k -> onKey(k) }
        keys.visibility = View.GONE
        col.addView(keys, lp(MATCH, dp(this, 48)).m(this, 0, 0, 0, 2))

        bottom = FrameLayout(this)
        col.addView(bottom, lp(MATCH, WRAP))
        // 1.2.31 C66-B (fix94): snackbars follow the bottom bar / key row (Files and the workspace lift theirs the same way)
        col.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> updateSnackLift() }

        Ui.padForInsets(col, ime = true) { ins -> onInsets(ins) }
        stage.setContent(col)
    }

    private fun onInsets(ins: WindowInsets) {
        val up = ins.isVisible(WindowInsets.Type.ime())
        val b = ins.getInsets(WindowInsets.Type.ime()).bottom
        if (up != imeUp || b != imeBottom) {
            val opened = up && !imeUp
            imeHideAsked = EditorBack.afterInsets(imeHideAsked, imeUp, up)
            imeUp = up; imeBottom = b
            col.post { renderChrome() }
            // fix20-host (RC18-E02): the ⋮ sheet waits for the keyboard to go (see menu()).
            if (!up && menuPending) { main.removeCallbacks(menuAfterIme); col.post(menuAfterIme) }
            // The keyboard shrank the page: bring the caret back into view once the new size has settled.
            // (`reveal` = REQUEST to editor-web; sent only once `ready.cmds` lists it — see EditorBridge.pageCmds.)
            if (opened && ui.editing && ui.pageReady) { main.removeCallbacks(reveal); main.postDelayed(reveal, 160) }
        }
    }

    private fun attachWeb() {
        val w = web
        if (w != null) {
            (w.parent as? ViewGroup)?.removeView(w)
            card.addView(w, 0, Ui.flp(MATCH, MATCH))
            w.events = this
            w.setBackgroundColor(Ui.color(this, R.color.cl_surface))
            if (ui.pageReady) bridge.setTheme(Ui.isNight(this))
            if (resendWords) {
                resendWords = false
                // 1.2.37 C72-B (rev-vc83 SHOULD-1): a retained recreate (theme or app language) keeps the page, which still had
                // the old language's words: <html lang>, the text box's name and its line words. Every opened tab gets this
                // screen's words now, so a language switch with a file open needs no reopen. Words only; no text, no reload.
                var n = 0
                if (pageReady) for (t in tabs) if (t.ui.inited && t.st.opened != null) { bridge.setStrings(t.id, pageStrings(t.session)); n++ }
                Log.i(SealedWebView.LOG_TAG, "page words resent: tabs=$n")
            }
        }
    }

    /** A fresh sealed page (first open, or after the renderer died). */
    private fun newWeb() {
        if (isDestroyed) return
        main.removeCallbacks(readyWatch)
        val html = SealedWebView.readAsset(this)
        if (html == null) { ui.openError = getString(R.string.ed_missing_bundle); render(); return }
        val w = SealedWebView(MutableContextWrapper(this), Ui.color(this, R.color.cl_surface))
        w.events = this
        web = w
        setPageReady(false)
        card.addView(w, 0, Ui.flp(MATCH, MATCH))
        w.loadEditor(html)
    }

    // ------------------------------------------------------------------------------------------------ tabs (tabs05, W-10)
    private fun tabOf(id: Int): Tab? = tabs.firstOrNull { it.id == id }

    /** The text a tab holds now, in UTF-8 bytes (its file as opened, or its unsaved text when that is longer). */
    private fun bytesOf(t: Tab): Long {
        val o = t.st.opened ?: return 0L
        val m = t.ui.mirror ?: return o.bytes.size.toLong()
        return maxOf(o.bytes.size.toLong(), TabRules.utf8Bytes(m))
    }

    private fun infos(withBytes: Boolean = false): List<TabRules.Info> = tabs.map {
        TabRules.Info(it.id, it.session.hostId, it.session.path, it.ui.dirty, if (withBytes) bytesOf(it) else 0L, it.lastUsed, it.hostLabel)
    }

    private fun labelOf(t: Tab): String = tabs.indexOf(t).let { i -> if (i < 0) shown(baseName(t.session.path)) else tabLabels()[i] }

    /**
     * 1.0 fix42 (review-sec-vc40 SEC40-2): a server file / folder name for DISPLAY and speech only — hidden bidi / control
     * characters shown as U+FFFD (Names.visible, as the Files rows), so "invoice\u202Efdp.exe" can't pass as a PDF in a tab
     * label, title, snack or TalkBack label. Paths, compares and commands keep the raw value.
     */
    private fun shown(s: String): String = com.lulabs.consolu.ui.files.model.Names.visible(s)

    /** fix42 (SEC40-2): the strip's labels (TabRules.labels: dedup on the raw paths), cleaned for display. */
    private fun tabLabels(): List<String> = TabRules.labels(infos()).map { shown(it) }

    /**
     * W-10: [path] opens in a tab of this editor, or its tab shows when it is open already ([line] then moves the caret).
     * A 9th file closes the least recently used tab without unsaved changes (a snack names it); all 8 with unsaved
     * changes → the user is asked before one is dropped. The 8 MiB text total is checked once the file's size is known
     * ([checkTextRoom]).
     */
    private fun openFile(sid: String, hostId: String, path: String, asRoot: Boolean, line: Int?, col: Int = 1, len: Int = 0,
                         userOpen: Boolean = true) {
        if (!hasTab || isFinishing || isDestroyed) return
        TabRules.find(infos(), hostId, path)?.let { info ->
            val t = tabOf(info.id) ?: return
            activate(t)
            // 1.2.45 C80-B (phone report 1.2.44 F2): only a USER's open re-stamps Recent; a tab-set restore that finds the file
            // in a tab already just shows it
            if (!userOpen) return
            // 1.2.38 C73-B (fix100 item 5, rev-vc84 SHOULD-3): a user's open of a file already in a tab moves it to the top of
            // Recent (RecentRules.noteSwitch); a tab still opening is stamped by its own onOpened
            val ts = t.session
            val tsOpened = ts.isOpened
            try { RecentStore(this).touch(ts.hostId, ts.path, tsOpened, tsOpened && ts.opened.viaRoot) } catch (_: Throwable) { }
            // 1.2.44 C79-B (phone report 1.2.43 R5): a restored tab still opening is now the user's open — it stamps Recent
            // "now" when it lands (RecentRules.restoredAfterUserOpen), instead of keeping the file's old time
            t.restored = RecentRules.restoredAfterUserOpen(t.restored, tsOpened)
            // 1.2.39 C74-B (fix101 item 4, rev-vc85 NIT-3): Open as root on a tab whose own open failed with the root offer
            // up goes on through the root channel (no second tap on the same failure screen)
            inTab(t) { if (TabRules.rootUpgrade(asRoot, ui.rootOffer, session.isOpened)) openAsRootNow() }
            if (line != null) inTab(t) {
                val c = col.coerceAtLeast(1); val n = len.coerceIn(0, MAX_SEL_LEN)
                if (ui.inited && pageReady) bridge.gotoLine(line, c, n)
                else { cur.startLine = line; cur.startCol = c; cur.startLen = n; ui.gotoDone = false }
            }
            return
        }
        when (val room = TabRules.room(infos(withBytes = true), 0L)) {
            is TabRules.Room.Fits -> addTab(sid, hostId, path, asRoot, line, col, len, userOpen)
            is TabRules.Room.Close -> { closeForRoom(room.tabs); addTab(sid, hostId, path, asRoot, line, col, len, userOpen) }
            is TabRules.Room.Ask -> askFull(room.lru, baseName(path)) { addTab(sid, hostId, path, asRoot, line, col, len, userOpen) }
            else -> stage.snack(getString(R.string.p5e_tabs_text_full, baseName(path)))
        }
    }

    private fun addTab(sid: String, hostId: String, path: String, asRoot: Boolean, line: Int?, col: Int = 1, len: Int = 0,
                       userOpen: Boolean = true) {
        val firstOfHost = tabs.none { it.session.hostId == hostId }
        val t = newTab(sid, hostId, path, asRoot, line, col, len)
        // 1.2.45 C80-B (phone report 1.2.44 F2): a tab-set restore (the Editor tab's kept set) is not the user's open — its
        // file keeps its Recent time when it lands (RecentRules.launchRestored)
        t.restored = RecentRules.launchRestored(processRestore = false, tabSetRestore = !userOpen)
        tabs.add(t)
        val s = t.st
        s.listener = t.hooks
        s.connListener = t.hooks
        Log.i(SealedWebView.LOG_TAG, "tab opened: tabs=${tabs.size}")
        // 1.2.44 C79-C (rev-vc91 NIT-1): the kept set (and the launched tab's root mode, TabRules.launchAsRoot) is decided
        // BEFORE this tab's connection is wired — FilesHub.attach can notify at once and start a login-user open
        val kept = if (firstOfHost) restoreTabSet(t, attach = true) else emptyList() // ed10 (O1): this host's kept tabs come back around it
        s.conn = FilesHub.attach(this, sid, t.hooks)
        activate(t)
        s.conn?.let { c -> inTab(t) { onTabConn(c) } }
        // 1.2.45 C80-B (rev-vc91b NIT-2): the kept sibling tabs are wired (and start opening) only AFTER the tapped file's
        // own open was issued, so the file the user asked for goes first again
        wireRestored(kept)
    }

    /** 1.2.45 C80-B (rev-vc91b NIT-2): wire each tab restoreTabSet(attach = true) added; called after the launched tab's open. */
    private fun wireRestored(kept: List<Tab>) {
        for (t in kept) {
            if (t !in tabs) continue // closed meanwhile
            val s = t.st
            s.listener = t.hooks
            s.connListener = t.hooks
            s.conn = FilesHub.attach(this, s.sessionId, t.hooks)
            s.conn?.let { c -> inTab(t) { onTabConn(c) } }
        }
    }

    /**
     * ed10 (1.0, dev-emu-vc36 O1): [launched] is its host's first tab in this editor — the tab set Back to Hosts kept for
     * that host (TabSetStore, taken once) comes back around it in its saved order: each file re-opens from the server in
     * the default read-only mode on its last line + column (a file with unsaved text offers its draft, as any open does).
     * Only while there is room ([TabRules.MAX_TABS], the text total): a kept tab never closes or asks about another.
     * [attach] = the new tabs still need their connections (an open into a running editor): they are returned, unwired, for
     * the caller to wire after the launched tab's own open (1.2.45 C80-B, rev-vc91b NIT-2); onCreate wires every tab itself.
     */
    private fun restoreTabSet(launched: Tab, attach: Boolean): List<Tab> {
        val hostId = launched.session.hostId
        val recent = TabSetStore.recentFor(this, hostId) // fix43 (N-3): read before take (take forgets it with the set)
        // fix40 (SEC39-2): only a set kept for the server this tab's session is on (TabSetStore.endpoint); another is dropped
        val set = TabSetStore.take(this, hostId, launched.st.sessionId)
        if (set.isEmpty()) return emptyList()
        val (before, own, after) = TabSet.around(set, launched.session.path, launched.session.asRoot)
        // 1.2.44 C79-B (phone report 1.2.43 R5): the opened file was a ROOT tab of this kept set — it opens as root again
        // (TabRules.launchAsRoot), as a switch to its open tab would; a login-user ask from Files failed with "permission
        // denied" and never reached Recent. Before any open starts: onCreate runs this before its onTabConn loop, and addTab
        // runs it before the launched tab's FilesHub.attach (1.2.44 C79-C, rev-vc91 NIT-1; attach can start an open at once).
        if (!launched.session.asRoot && TabRules.launchAsRoot(launched.session.asRoot, own?.asRoot)) {
            launched.session.asRoot = true
            if (!attach) intent.putExtra(EditorLauncher.EXTRA_ROOT, true) // this screen's own launch: a recreate keeps it
            Log.i(SealedWebView.LOG_TAG, "open: as root (kept root tab)")
        }
        val sid = launched.st.sessionId
        // 1.0 fix43 (dev-emu-vc40c N-3): when the kept tabs don't all fit beside the tabs already open (a 9th file opened
        // from Files after the editor's ← Back), the LEAST recently used kept ones stay closed — as a 9th open in a running
        // editor closes its least recently used clean tab — named in the same snack; before, the last ones in the strip (the
        // newest) were dropped silently. The opened file always keeps its tab (it is already in [tabs]); restored tabs are
        // clean (no text is kept), and an open tab is never closed for a kept one.
        val wanted = (before.map { it to true } + after.map { it to false }).filter { TabRules.find(infos(), hostId, it.first.path) == null }
        val room = TabRules.MAX_TABS - tabs.size
        val back = TabRules.keepForRestore(wanted.map { it.first.path }, room, recent, set.firstOrNull { it.active }?.path).toHashSet()
        val dropped = wanted.indices.filter { it !in back }.map { shown(TabRules.baseName(wanted[it].first.path)) }.toMutableList()
        var added = 0
        val pending = ArrayList<Tab>()
        fun add(e: TabSet.Entry, index: Int): Boolean {
            if (tabs.size >= TabRules.MAX_TABS || TabRules.find(infos(), hostId, e.path) != null) return false
            if (TabRules.room(infos(withBytes = true), 0L) !is TabRules.Room.Fits) return false
            val t = newTab(sid, hostId, e.path, e.asRoot, e.line, e.col, 0).also { it.lastUsed = 0L; it.restored = true }
            tabs.add(index.coerceIn(0, tabs.size), t)
            if (attach) pending.add(t)
            added++
            return true
        }
        var at = tabs.indexOf(launched)
        var next = at + 1
        for ((i, w) in wanted.withIndex()) {
            if (i !in back) continue
            val ok = if (w.second) add(w.first, at).also { if (it) { at++; next++ } } else add(w.first, next).also { if (it) next++ }
            if (!ok) dropped.add(shown(TabRules.baseName(w.first.path))) // fix43 (N-3): the text limit — named too, never silent
        }
        Log.i(SealedWebView.LOG_TAG, "tab set restored: $added of ${before.size + after.size} tabs=${tabs.size} left=${dropped.size}")
        if (dropped.isNotEmpty()) window.decorView.post { if (!isFinishing && !isDestroyed) roomSnack(dropped) }
        return pending
    }

    /**
     * ed10 (1.0, dev-emu-vc36 O1): Back to Hosts is closing this editor (WorkspaceNav.afterEditorCheck) — keep each host's
     * tab set (strip order, root mode, caret line + column, its most recent tab) for that host's next editor. Files that
     * failed to open are left out. No text: unsaved text stays with the drafts' own rules.
     * 1.2.27 C62-B (fix90 item 2): [dropDirty] = the caller is about to discard every unsaved change (a Discard answer):
     * the dirty tabs are left out of the set (DiscardRules), so a discarded file's tab never comes back.
     */
    internal fun rememberTabsForNav(dropDirty: Boolean = false): Int {
        closeTabsDecided = true // 1.2.30 C65-B (fix93): this close kept (or dropped) the set itself; onStop's kill keep restores the flag
        if (!hasTab) return 0
        // 1.2.31 C66-B (fix94, rev-vc77 NIT-1 + test phone T4 nit): the tabs left once a Discard's dirty tabs are dropped. Same rule as
        // the filter below (keptOnClose = DiscardRules.kept). Logged beside [saved].
        val keptCount = TabCloseRules.keptOnClose(tabs, dropDirty) { it.ui.dirty }.size
        // 1.2.31 C66-B2 (fix94, rev-vc78 SHOULD-1): the count returned (and printed as tabs= by the close log) is the entries
        // really stored — after the endpoint/origin rules and without the tabs on an error screen (openError), which saveOn
        // never keeps. keptCount counted those, so an error tab + a Discard printed tabs=1 and 0 came back.
        var saved = 0
        for ((hostId, all0) in tabs.groupBy { it.session.hostId }) {
            val all = DiscardRules.kept(all0, dropDirty) { it.ui.dirty }
            if (all.isEmpty()) { TabSetStore.forget(this, hostId); continue } // every tab of this host was discarded
            // 1.0 fix42 (review-sec-vc40 SEC40-3): one host's tabs can sit on different servers (sessions opened before and
            // after the entry was edited). Only the tabs on the most recently used tab's endpoint are kept, bound to it —
            // never the whole set under one session's endpoint.
            val list = TabRules.onEndpointOfLatest(all, { it.lastUsed }, { TabSetStore.endpoint(this, hostId, it.st.sessionId) })
            if (list.isEmpty()) continue
            // 1.0 fix43 (review-sec-vc41 SEC41-2): a session's endpoint is its CURRENT snapshot (or the saved entry once the
            // session is gone), so a tab opened on the old server reported the re-pointed one. The set is bound to [bound];
            // only the tabs whose text was opened there are kept (TabRules.fromOrigin), and saveOn keeps nothing if the
            // binding changed meanwhile.
            val bound = TabSetStore.endpoint(this, hostId, list.first().st.sessionId)
            val kept = TabRules.fromOrigin(list, bound) { it.ui.originEp }
            val act = kept.maxByOrNull { it.lastUsed }
            val recent = TabRules.recentFirst(kept.map { TabRules.Info(it.id, hostId, it.session.path, false, 0L, it.lastUsed) })
            saved += TabSetStore.saveOn(this, hostId, bound, recent, kept.filter { it.ui.openError == null }.map { t ->
                val seen = t.ui.cursorLine > 0
                TabSet.Entry(t.session.path, t.session.asRoot, if (seen) t.ui.cursorLine else (t.startLine ?: 1),
                    if (seen) t.ui.cursorCol else t.startCol, t === act)
            }, list.first().st.sessionId) // fix40 (SEC39-2): bound to the server this session is on
        }
        Log.i(SealedWebView.LOG_TAG, "tab set kept for Back to Hosts: tabs=${tabs.size} afterDiscard=$keptCount saved=$saved")
        return saved
    }

    /**
     * 1.0 fix41 (dev-emu-vc39b A1-21 = emu36-O1 / ed10 #4, 2/2 on vc39): the editor's own Back (← / gesture) closed it
     * WITHOUT keeping the tab set, so "9 tabs → ← Back → Files → ← Back → Hosts → the same host → Editor" found nothing
     * kept (Back to Hosts from Files had no editor left to ask) and showed Recent files. Leaving by Back now keeps the set
     * exactly as Back to Hosts does ([rememberTabsForNav]: bound to this session's server, offered back once).
     */
    private fun rememberTabsForBack(dropDirty: Boolean = false, via: String = "leave") {
        // 1.2.31 C66-B (fix94): tabs= is the set this close keeps — after a Discard's dirty tabs are dropped (test phone 1.2.30 T4:
        // Discard printed tabs=3 and 2 came back). C66-B2 (rev-vc78 SHOULD-1): the entries really saved (error-screen tabs
        // and other-endpoint tabs are never saved), i.e. the tabs that come back.
        var kept = if (hasTab) tabs.size else 0
        try { kept = rememberTabsForNav(dropDirty) } catch (e: Exception) { Log.w(SealedWebView.LOG_TAG, "tab set not kept on Back: ${e.javaClass.simpleName}") }
        Log.i(SealedWebView.LOG_TAG, "editor close keeps the tab set: via=$via dropDirty=$dropDirty tabs=$kept")
    }

    /**
     * 1.2.30 C65-B (fix93, test phone 1.2.29: system Back on a clean editor reopened 2 of 3 tabs): true once a close path decided
     * the tab set itself (kept it, kept it without the discarded tabs, or — closing the last tab with ✕ — kept nothing).
     * Any other finish keeps it here ([TabCloseRules]); onStop / onDestroy while finishing are the fallback.
     */
    private var closeTabsDecided = false

    override fun finish() {
        if (TabCloseRules.onFinish(hasTab, closeTabsDecided) == TabCloseRules.Keep.FOR_CLOSE)
            rememberTabsForBack(TabCloseRules.dropDirtyOnDefault(), via = "finish")
        // 1.2.31 C66-B (fix94): a leave that goes somewhere (「Back to Files」) opens it now, after the leave question (if any)
        // was answered and the set was kept — once
        leaveTo?.let { go -> leaveTo = null; try { go() } catch (e: Exception) { Log.w(SealedWebView.LOG_TAG, "leave target failed: ${e.javaClass.simpleName}") } }
        super.finish()
    }

    /**
     * 1.2.27 C62-B (fix90 item 1a): the host's last session was closed from the workspace (WorkspaceNav.leaveAfterLastSession)
     * — this editor closes with the rest, keeping its tab set and its unsaved text as drafts (written now, as onStop
     * does; Restore is offered when the file is opened again). Nothing is discarded: the Disconnect confirm named the files.
     */
    /** fix90 1a: set by [closeForLastSession] — the closing editor still writes its last mirror as the draft. */
    private var closingWithLastSession = false

    internal fun closeForLastSession() {
        if (closingWithLastSession) return // already closing (one Disconnect, one close)
        cancelDiscardWait()
        closingWithLastSession = true
        leaveTo = null // 1.2.31 C66-B (fix94): a Disconnect close goes where the workspace sends it, never to a leave's target
        try { rememberTabsForNav() } catch (e: Exception) { Log.w(SealedWebView.LOG_TAG, "tab set not kept on last close: ${e.javaClass.simpleName}") }
        if (::back.isInitialized) back.disable()
        // 1.2.27 C62-B2 (rev-vc74 NIT-1): the page's text arrives ASYNC (bridge.getText). An editor still on screen (split
        // screen, freeform) could have typed in the last ≤5 s that no mirror holds yet, so finish only after every dirty
        // tab's last text was read and queued as its draft (force = written at once) — or after LAST_CLOSE_WAIT_MS, if the
        // page doesn't answer. CloseWait fires the finish exactly once.
        val dirty = if (hasTab) tabs.filter { it.ui.dirty } else emptyList()
        val wait = CloseWait(dirty.size) {
            main.removeCallbacks(lastCloseTimeout)
            Log.i(SealedWebView.LOG_TAG, "editor closed with the last session: tabs=${tabs.size}")
            finish()
        }
        lastCloseWait = wait
        main.postDelayed(lastCloseTimeout, LAST_CLOSE_WAIT_MS)
        for (t in dirty) inTab(t) { refreshMirror(force = true) { wait.one() } }
        wait.start()
    }

    /** fix90 1a / NIT-1: the pending last close; its fallback finishes after [LAST_CLOSE_WAIT_MS] whatever the page did. */
    private var lastCloseWait: CloseWait? = null
    private val lastCloseTimeout = Runnable { lastCloseWait?.timeout() }

    /** Clean tabs closed to make room: one snack names them ("Closed app.yml (saved)"). */
    private fun closeForRoom(list: List<TabRules.Info>) {
        if (list.isEmpty()) return
        val labels = tabLabels()
        val names = list.mapNotNull { i -> tabs.indexOfFirst { it.id == i.id }.takeIf { it >= 0 }?.let { labels[it] } }
        for (i in list) tabOf(i.id)?.let { closeTabNow(it) }
        roomSnack(names)
    }

    /**
     * Names the tabs closed (or, fix43 N-3, kept tabs not reopened) to make room: one snack ("Closed app.yml (saved)").
     * ed10 N7 (dev-emu-vc35): the snack stays ≥ 5 s (the 3.2 s default was gone before TalkBack / a lane could read it)
     * and is announced, since a snack that appears with no focus change isn't reliably read from its live region alone.
     */
    private fun roomSnack(names: List<String>) {
        if (names.isNotEmpty()) {
            val msg = getString(R.string.p5e_tab_closed_lru, names.joinToString(getString(R.string.p5e_names_sep)))
            stage.snack(msg, durationMs = LRU_SNACK_MS)
            stage.announceForAccessibility(msg)
        }
    }

    /** All 8 tabs have unsaved changes: Keep editing, or discard [lru]'s changes (it closes) and open the new file. */
    private fun askFull(lru: TabRules.Info, newName: String, then: () -> Unit) {
        val t = tabOf(lru.id) ?: return
        hideIme()
        CDialog(stage).title(getString(R.string.p5e_tabs_full_title, tabs.size))
            .message(getString(R.string.p5e_tabs_full_body, labelOf(t), newName)).apply {
                action(getString(R.string.cl_keep_editing))
                action(getString(R.string.cl_discard), primary = true, destructive = true) { if (t in tabs) { closeTabNow(t); then() } }
                show()
            }
    }

    /**
     * W-10 (8 MiB in all): once a tab's file has opened, its size counts. Over the total → the least recently used clean
     * tabs close (snack); if that isn't enough this new tab closes again and says why (never another tab's unsaved text).
     */
    private fun checkTextRoom(): Boolean {
        if (isDestroyed) return true // a handed-over instance: the next one shows the file (it checks on its next open)
        val t = cur
        val others = infos(withBytes = true).filter { it.id != t.id }
        when (val room = TabRules.room(others, bytesOf(t), keep = setOf(t.id))) {
            is TabRules.Room.Fits -> return true
            is TabRules.Room.Close -> { closeForRoom(room.tabs); return true }
            else -> {
                Log.i(SealedWebView.LOG_TAG, "tab refused: text total over ${TabRules.MAX_TEXT_BYTES shr 20} MiB")
                val name = shown(baseName(t.session.path))
                closeTabNow(t)
                stage.snack(getString(R.string.p5e_tabs_text_full, name))
                return false
            }
        }
    }

    /** Shows tab [t] (the old one keeps its page state; its unsaved text is mirrored now and its find bar is kept). */
    private fun activate(t: Tab) {
        if (t !in tabs || isDestroyed) return
        val now = SystemClock.uptimeMillis()
        t.lastUsed = now
        if (t === active) { renderStrip(); return }
        val old = active
        inTab(old) {
            ui.findQuery = if (ui.findOpen) find.current() else null
            main.removeCallbacks(old.mirrorTick)
            refreshMirror(force = true)
        }
        active = t; cur = t
        showActive()
    }

    /** The shown tab changed (switch, close): page, find bar, keyboard, chrome follow it. */
    private fun showActive() {
        val t = active
        if (replaceArm != null && replaceArm?.tab != t.id) dropReplaceUndo() // 1.2.15 fix72: Undo belongs to the other tab
        find.stop()
        find.restore(t.ui.findQuery)
        find.visibility = if (t.ui.findOpen) View.VISIBLE else View.GONE
        val w = web
        if (w == null || w.dead) { if (t.session.isOpened && t.ui.openError == null) newWeb() }
        else if (pageReady && t.session.isOpened) {
            // rev 4: the page shows its saved state (undo, selection, scroll, search); a tab it doesn't hold yet (opened
            // while another was shown, or after a page loss) inits from the file / its mirror. A rev-3 page holds one.
            if (t.ui.inited && bridge.pageRev >= 4) { bridge.tabSwitch(t.id); bridge.setReadOnly(!t.ui.editing) }
            else {
                t.ui.inited = false; sendInit()
                if (t.ui.findOpen) t.ui.findQuery?.let { q -> if (q.query.isNotEmpty()) onFind("searchOpen", q) }
            }
        }
        // RC19-P02: never hide→show. A switch with the keyboard up closes it; the text takes focus quietly (a tap types).
        if (imeVisible()) hideIme()
        if (t.ui.editing && t.ui.inited) { quietFocusAt = SystemClock.uptimeMillis(); bridge.cmd("focus") }
        back.set(backWanted())
        renderStrip()
        render()
        checkServerDrift() // 1.2.16 fix75: the tab is shown again
    }

    /** ✕ on a chip: a tab with unsaved changes asks first (0.3's question for that one file). */
    private fun askClose(t: Tab) {
        if (!t.ui.dirty) { closeTabNow(t); return }
        hideIme()
        CDialog(stage).title(getString(R.string.cl_discard_title)).message(getString(R.string.ed_discard_body, labelOf(t))).apply {
            action(getString(R.string.cl_keep_editing))
            action(getString(R.string.cl_discard), primary = true, destructive = true) { closeTabNow(t) }
            show()
        }
    }

    /** Closes [t] now (its unsaved text and this visit's draft go). The last tab closes the editor. */
    private fun closeTabNow(t: Tab) {
        if (t !in tabs || isDestroyed) return
        if (tabs.size == 1) leaveTo = null // 1.2.31 C66-B2 (fix94, rev-vc78 NIT-1b): ✕ closes the editor; a leave's target (Files) doesn't run
        if (tabs.size == 1) { closeTabsDecided = true; inTab(t) { cleanDraft() }; cancelDiscardWait(); back.disable(); finish(); return } // fix93: the user closed the last tab: nothing kept, as before
        val wasActive = t === active
        main.removeCallbacks(t.retryTick); main.removeCallbacks(t.mirrorTick); main.removeCallbacks(t.draftTick)
        inTab(t) { cleanDraft() }
        if (t.ui.inited && pageReady && bridge.pageRev >= 4) bridge.tabClose(t.id)
        tabs.remove(t)
        t.st.listener = null
        t.session.close()
        driftGate.forget(t.id) // rev-vc63 NIT-1: a drift stat dropped with the closed session never ends its gate entry
        Log.i(SealedWebView.LOG_TAG, "tab closed: tabs=${tabs.size} shown=$wasActive")
        val ctx = cur // the tab in context (an answer for another tab may be closing this one): kept unless it is [t]
        if (wasActive) {
            val next = TabRules.nextAfterClose(infos(), t.id)?.let { tabOf(it.id) } ?: tabs.last()
            next.lastUsed = SystemClock.uptimeMillis()
            active = next; cur = next
            showActive()
        } else { cur = active; back.set(backWanted()); renderStrip() }
        cur = if (ctx !== t && ctx in tabs) ctx else active
    }

    /** The strip: one chip per tab (open order), hidden with one tab and while a cramped screen has the keyboard up. */
    private fun renderStrip() {
        if (!::strip.isInitialized || !hasTab || isDestroyed) return
        val show = tabs.size > 1 && !(imeUp && cramped())
        if (show) {
            val labels = tabLabels()
            strip.set(tabs.mapIndexed { i, x -> EditorTabStrip.Item(x.id, labels[i], x.ui.dirty, x === active) })
            val n = tabs.size.toString()
            if (tabsBtn.text?.toString() != n) tabsBtn.text = n
            tabsBtn.contentDescription = getString(R.string.p10e_tabs_btn_cd, tabs.size)
            tabsBtn.tooltipText = getString(R.string.p10e_tabs_title, tabs.size)
        }
        stripRow.visibility = if (show) View.VISIBLE else View.GONE
    }

    override fun onTabTap(id: Int) { if (!stage.hasOverlay()) tabOf(id)?.let { activate(it) } }

    // ed10 N12: the Open tabs sheet (TabsSheet) — strip order, labels as on the strip
    private fun showTabsSheet() { if (tabs.size > 1) TabsSheet.show(stage, this, this) }

    override fun tabItems(): List<TabsSheet.Item> {
        val labels = tabLabels()
        return tabs.mapIndexed { i, x -> TabsSheet.Item(x.id, labels[i], shown(dirName(x.session.path)), x.ui.dirty, x.ui.editing, x === active) }
    }

    override fun showTab(id: Int) { tabOf(id)?.let { activate(it) } }

    override fun closeTabFromSheet(id: Int): Boolean {
        val t = tabOf(id) ?: return true
        if (t.ui.dirty) { askClose(t); return false }
        closeTabNow(t)
        return tabOf(id) == null
    }

    override fun onTabClose(id: Int) { if (!stage.hasOverlay()) tabOf(id)?.let { askClose(it) } }

    override fun onTabMenu(id: Int, anchor: View) {
        val t = tabOf(id) ?: return
        if (stage.hasOverlay()) return
        val inf = infos()
        val others = TabRules.closeOthers(inf, id)
        val saved = closeSavedIds()
        Menus.show(stage, labelOf(t), shown(dirName(t.session.path)), listOf(
            MenuItem(R.drawable.ic_cl_x, getString(R.string.p5e_tab_close_others), enabled = others.isNotEmpty()) { onTabCloseOthers(id) },
            MenuItem(R.drawable.ic_cl_check, getString(R.string.p5e_tab_close_saved), enabled = saved.isNotEmpty()) { onTabCloseSaved() },
            MenuItem(R.drawable.ic_cl_folder, getString(R.string.ed_show_in_files)) { onTabShowInFiles(id) },
        ))
    }

    override fun onTabCloseOthers(id: Int) {
        val t = tabOf(id) ?: return
        activate(t)
        for (x in TabRules.closeOthers(infos(), id)) tabOf(x)?.let { closeTabNow(it) }
    }

    /** Close saved: every tab without unsaved changes — but the shown one stays when all are saved (the editor stays open). */
    private fun closeSavedIds(): List<Int> {
        val ids = TabRules.closeSaved(infos())
        return if (ids.size == tabs.size) ids.filter { it != active.id } else ids
    }

    override fun onTabCloseSaved() { for (x in closeSavedIds()) tabOf(x)?.let { closeTabNow(it) } }

    override fun onTabShowInFiles(id: Int) { tabOf(id)?.let { FilesEntry.open(this, it.session.sessionId, it.session.path) } }

    /** rev 4: the page's answer to a switch / close / a stored tab's markSaved: that tab's state (changed's fields; the
     *  bridge runs this with the tab it names in context), or a closed tab's count. */
    override fun onTabState(s: EditorBridge.TabState) {
        if (s.closed) return
        s.changed?.let { onChanged(it) } // a stored tab saved in the background turns clean too (its chip's dot goes)
    }

    // ------------------------------------------------------------------------------------------------ connection
    /** A connection change for the tab in context (each tab's [Hooks] is its file's connection listener). */
    private fun onTabConn(c: FilesHub.Conn) {
        if (isDestroyed || st.closed) return
        val t = cur
        val hubOpen = c.phase == FilesHub.Phase.OPEN
        // 1.0 fix44 (review-sec-vc42 SEC42-3): the registry's reconnect re-reads the saved host, so an open tab's session can
        // now run on another server than the one its text came from (the host was re-pointed meanwhile). Then nothing is
        // re-attached here (no root channel) and Save refuses (review): the text stays, as a draft too; Copy all still works.
        if (hubOpen && movedFromOrigin()) {
            if (!ui.movedNoted) { ui.movedNoted = true; stage.snack(getString(R.string.ed_reconnect_moved)) }
            render(); return
        }
        if (ui.openRetry.waiting) {
            // fix20-host (drops04 F1): the open that failed on a dropped connection goes again once the hub is back
            // (fix20-host-r: "back" = it went down first, or it is OPEN on a new client — a fast reconnect may never say LOST)
            if (ui.openRetry.onHub(hubOpen, reconnected = c.isOpen && c.fs !== ui.openFs0) && !session.isOpened && !ui.opening) {
                main.removeCallbacks(t.retryTick)
                Log.i(SealedWebView.LOG_TAG, "open: retry after reconnect")
                connLog("editor reopen s=${session.sessionId} n=${ui.openRetry.lostCount} why=reconnect")
                startOpen()
            }
        } else if (hubOpen && !session.isOpened && !ui.opening && ui.openError == null) startOpen()
        // After a reconnect the root channel is gone with the old connection: bring it back for a root-channel file.
        if (c.phase == FilesHub.Phase.OPEN && session.isOpened && session.asRoot && !c.rootOpen && !ui.rootReopening) {
            ui.rootReopening = true
            FilesHub.openRoot(c) { err ->
                t.ui.rootReopening = false
                if (err != null && !isDestroyed) Log.i(SealedWebView.LOG_TAG,
                    if (err == FilesOpenGen.ROOT_SUPERSEDED) "root channel reopen superseded, next open retries" else "root channel not reopened after reconnect")
                if (!isDestroyed) inTab(t) { renderChrome() }
            }
        }
        render()
        // rev-vc63 NIT-5: the connection came back (often after a long screen-off, when onStart's check found it down):
        // the shown tab checks the server copy once (driftGate keeps it to one stat in flight, ≤ 1 per 15 s)
        if (hubOpen && t === active && session.isOpened && (!session.opened.viaRoot || c.rootOpen)) checkServerDrift()
    }

    private fun startOpen() {
        val c = st.conn ?: return
        val tab = cur
        if (session.asRoot && !c.rootOpen) {
            ui.opening = true; render()
            FilesHub.openRoot(c) { err ->
                inTab(tab) {
                    ui.opening = false
                    when (FilesOpenGen.rootAnswer(err)) {
                        FilesOpenGen.RootAnswer.OK -> startOpen()
                        // 1.2.20 C54-B (rev-vc66 NIT-2): the root open raced a reconnect — no error; the hub's next OPEN
                        // (onTabConn: open && !opening && openError == null) starts this open again
                        FilesOpenGen.RootAnswer.SUPERSEDED -> {
                            Log.i(SealedWebView.LOG_TAG, "open: root open superseded by a reconnect, retrying when open")
                            render()
                        }
                        FilesOpenGen.RootAnswer.FAILED -> { ui.openError = getString(R.string.ed_root_failed, err.orEmpty().ifEmpty { "sudo -n" }); render() }
                    }
                }
            }
            return
        }
        ui.opening = true
        render()
        val path = session.path
        val viaRoot = session.asRoot
        val fs0 = c.fs // fix20-host-r (F1): the client this open starts on (a reconnect replaces it)
        val s = session // 1.2.17 fix78b: captured on the main thread (the `session` getter follows `cur`, which can change)
        // rev-vc64 SHOULD-1: this tab's own state (= tab.st, the state its engine reads home from), also captured here —
        // the `st` getter follows `cur` too, so on the background thread the home could land in another tab
        val es = s.state
        s.io({
            // 1.2.21 C55-B (BUG-1): the client the hub announced may have ended before this ran (a connection that lived
            // 0.1 s): that is a dropped connection (CONNECTION_LOST → wait + open again), not "Not connected yet"
            if (c.client(viaRoot) == null) throw com.lulabs.consolu.core.sftp.FsException(com.lulabs.consolu.core.sftp.FsError.CONNECTION_LOST, path, "Connection lost")
            if (es.home == null) es.home = c.home ?: try { c.client(false)?.home() } catch (_: Exception) { null }
            val e = s.engine
            val o = e.open(path, viaRoot)
            // Unknown (no exec channel) counts as writable: the save itself then reports the server's real answer.
            val canWrite = if (o.editable && !o.viaRoot) try { e.userCanWrite(o.realPath) } catch (_: Exception) { true } else true
            Pair(o, canWrite)
        }) { r ->
            ui.opening = false
            val v = r.getOrNull()
            if (v == null) {
                val t = r.exceptionOrNull()
                // fix20-host (drops04 F1): a dropped connection (route move ≈ 2.5 s) isn't a failed open — the first time,
                // keep the reconnecting state and open again when the hub is back (onConn); 15 s without it = the error.
                // 1.2.21 C55-B (BUG-1): any I/O failure with no usable client (EditSession.engine's "Not connected") or with
                // the hub moved off this open's client is a dropped connection too — never the test phone's "Not connected yet"
                val fe = t as? com.lulabs.consolu.core.sftp.FsException
                val lost = OpenRetry.connectionFailure(fsLost = fe?.error == com.lulabs.consolu.core.sftp.FsError.CONNECTION_LOST,
                    isFsError = fe != null, isIo = t is java.io.IOException, noClient = c.client(viaRoot) == null,
                    hubMoved = c.fs !== fs0 || c.phase != FilesHub.Phase.OPEN)
                // fix20-host-r: the hub may have reconnected (new client, OPEN) before this answer came back — then no
                // phase change follows, so go again at once instead of waiting out the 15 s.
                val fresh = lost && c.isOpen && c.fs !== fs0
                val step = ui.openRetry.onFailure(lost, st.conn?.phase == FilesHub.Phase.OPEN, SystemClock.uptimeMillis(), reconnected = fresh)
                if (step == OpenRetry.Step.RETRY_NOW) {
                    Log.i(SealedWebView.LOG_TAG, "open: connection lost, already reconnected: retry now")
                    connLog("editor reopen s=${session.sessionId} n=${ui.openRetry.lostCount} why=fresh-client")
                    main.post { inTab(tab) { if (!isDestroyed && !st.closed && !session.isOpened && !ui.opening && ui.openError == null) startOpen() } }
                    render(); return@io
                }
                if (step == OpenRetry.Step.WAIT) {
                    ui.openFs0 = fs0
                    Log.i(SealedWebView.LOG_TAG, "open: connection lost, waiting for the reconnect (n=${ui.openRetry.lostCount})")
                    connLog("editor open-wait s=${session.sessionId} n=${ui.openRetry.lostCount}")
                    ui.openLostErr = t
                    armOpenRetryTick()
                    render(); return@io
                }
                ui.openError = openErrText(t)
                ui.rootOffer = false
                // fix20-host (RC18-E05): a login-user open refused with permission denied (a 600 root file reopened from
                // Recent, a link from the terminal) can go through the root channel when `sudo -n` works here.
                val denied = (t as? com.lulabs.consolu.core.sftp.FsException)?.error == com.lulabs.consolu.core.sftp.FsError.PERMISSION_DENIED
                if (!viaRoot && denied) FilesHub.probeRoot(c) { ok -> inTab(tab) {
                    if (isDestroyed || st.closed || session.isOpened || ui.openError == null) return@inTab
                    ui.rootOffer = RecentRules.offerRoot(viaRoot, denied, ok)
                    Log.i(SealedWebView.LOG_TAG, "open denied: root offer=${ui.rootOffer}")
                    // 1.2.23 C57-B2 (rev-vc70 SHOULD-1): a hung / timed-out / signalled probe isn't "no sudo" — say the
                    // server didn't answer; the page's Try again opens again (denied again → asks sudo again)
                    if (EditLines.sudoCheck(ok, c.rootProbe) == EditLines.SudoCheck.NO_ANSWER) {
                        val note = getString(R.string.fx88_root_no_answer_btn) // fix88 item 8: Try again is right below
                        ui.openError = EditLines.withNote(ui.openError ?: "", note)
                        render(); return@inTab
                    }
                    // 1.2.24 C59-B (fix87 item 8): a real "no" (no passwordless sudo) says so too, instead of a bare
                    // 「permission denied」 after Try again (EditLines.deniedNote)
                    if (EditLines.deniedNote(EditLines.sudoCheck(ok, c.rootProbe)) == EditLines.DeniedNote.NO_SUDO) {
                        ui.openError = EditLines.withNote(ui.openError ?: "", getString(R.string.ed_open_denied_no_sudo))
                        render(); return@inTab
                    }
                    if (ui.rootOffer) render()
                } }
                render(); return@io
            }
            ui.openRetry.reset(); main.removeCallbacks(tab.retryTick); ui.openFs0 = null // fix20-host F1: opened — the next drop gets its wait again
            onOpened(v.first, v.second)
        }
    }

    /** fix20-host (drops04 F1): the wait's deadline (re-armed with the time left after a screen recreate); per tab ([Tab.retryTick]). */
    private fun onOpenRetryTick() {
        if (isDestroyed || st.closed || session.isOpened || ui.opening) return
        val c = st.conn
        // 1.2.21 C55-B (BUG-1): the hub is OPEN on a new client without a phase change reaching this tab: open now
        if (c != null && c.isOpen && c.fs !== ui.openFs0 && ui.openRetry.onHub(true, reconnected = true)) {
            connLog("editor reopen s=${session.sessionId} n=${ui.openRetry.lostCount} why=tick")
            startOpen(); return
        }
        // 1.2.21 C55-B (BUG-1): while the hub is down / reopening / FAILED the wait goes on (the open must still go once
        // the session is back); only a hub OPEN on the very client the open failed on ends it with the error
        val down = c == null || !c.isOpen
        if (!ui.openRetry.expired(SystemClock.uptimeMillis(), down)) { armOpenRetryTick(); return }
        val ph = c?.phase
        Log.i(SealedWebView.LOG_TAG, "open: no reconnect in ${OpenRetry.WINDOW_MS / 1000} s, phase=$ph")
        // ENDED / FAILED already show their own panel (Reconnect / Try again): the error would only hide it
        if (ph != FilesHub.Phase.ENDED && ph != FilesHub.Phase.FAILED) ui.openError = openErrText(ui.openLostErr)
        ui.openLostErr = null; ui.openFs0 = null
        render()
    }

    private fun armOpenRetryTick() {
        main.removeCallbacks(cur.retryTick)
        if (ui.openRetry.waiting) main.postDelayed(cur.retryTick, ui.openRetry.remainingMs(SystemClock.uptimeMillis()))
    }

    private fun onOpened(o: Opened, userCanWrite: Boolean) {
        session.opened = o
        if (!checkTextRoom()) return // tabs05: over the 8 MiB total even after closing clean tabs → this tab closes again
        if (ui.origin == null) ui.origin = FilesHub.session(this, session.sessionId)?.host?.let { targetOf(it) }
        // fix43 (SEC41-2): the text just came from this session's server — the tab is bound there (an unknown one keeps the
        // endpoint recorded when the tab was made)
        TabSetStore.liveEndpoint(this, session.hostId, session.sessionId)?.let { ui.originEp = it }
        val text = o.text
        val head = text?.take(4096) ?: ""
        st.lang = EditLang.of(o.path, head)
        // fix20-host RC18-E05: + root mode; 1.2.37 C72-B (vc42 N-2): a restored tab keeps the file's Recent time
        val keepTime = cur.restored
        cur.restored = false
        try { RecentStore(this).add(session.hostId, session.path, o.viaRoot, keepTime) } catch (_: Throwable) { }
        when (val d = o.decoded) {
            is Decoded.Text -> {
                ui.lineCount = d.lineCount
                ui.indent = EditIndent.detect(d.text, st.lang, baseName(o.path))
                ui.accessKnown = o.viaRoot || userCanWrite
                ui.rootNeeded = false; ui.writeBlock = null; ui.sudoNoAnswer = false; ui.sudoChecking = false
                ui.sudoFirst = false; ui.sudoSlow = false
                if (!o.viaRoot && !userCanWrite) checkRoot(o, first = true)
                ensurePage()
                if (o.editable) checkDraft()
            }
            is Decoded.Refused -> {
                if (d.reason == Refusal.NOT_UTF8 && o.bytes.isNotEmpty() && !FileKinds.looksBinary(o.bytes)) {
                    // D-6: never a lossy edit; shown read-only (U+FFFD for the bad bytes) with the one-line reason.
                    ui.lossy = true
                    ui.lineCount = 0
                    ensurePage()
                }
            }
        }
        render()
    }

    /** D-11: the login user can't write this file — can root, through `sudo -n`? */
    private fun checkRoot(o: Opened, first: Boolean = false) {
        val c = st.conn ?: return
        val t = cur
        // 1.2.34 C69-B (scope 3): ms-precise sudo-check timing for the test phone hung-sudo row (logcat stamps); no user data
        val sudoT0 = SystemClock.elapsedRealtime()
        try { Log.i(SealedWebView.LOG_TAG, "sudo check start first=$first") } catch (_: Throwable) { }
        if (first) {
            // 1.2.25 C60-B (fix88 item 3, phone report 1.2.24 NIT 3): on a hung-sudo server Edit showed (off) on the first
            // open until the check settled. Now no Edit button until the first answer; after EditLines.SUDO_FIRST_BANNER_MS a
            // busy 「Checking sudo…」 banner says why (a quick answer shows nothing extra).
            ui.sudoChecking = true; ui.sudoFirst = true; ui.sudoSlow = false
            main.postDelayed({ inTab(t) {
                if (!isDestroyed && ui.sudoChecking && ui.sudoFirst && !ui.sudoSlow) {
                    ui.sudoSlow = true; render()
                    try { Log.i(SealedWebView.LOG_TAG, "sudo check banner shown after=${SystemClock.elapsedRealtime() - sudoT0}ms") } catch (_: Throwable) { }
                }
            } }, EditLines.SUDO_FIRST_BANNER_MS)
        }
        FilesHub.probeRoot(c) { ok -> inTab(t) {
            if (isDestroyed) return@inTab
            ui.accessKnown = true
            ui.sudoNoAnswer = false
            ui.sudoChecking = false // 1.2.24 C59-B (fix87 item 2): the re-check settled
            ui.sudoFirst = false; ui.sudoSlow = false // 1.2.25 C60-B (fix88 item 3)
            // 1.2.23 C57-B2 (rev-vc70 SHOULD-1): only a real exit code is an answer (as Files' row since 1.2.23) — a hang /
            // timeout / signal shows "the server didn't answer the sudo check" with Try again, never the no-sudo block
            try { Log.i(SealedWebView.LOG_TAG, "sudo check settled answer=${EditLines.sudoCheck(ok, c.rootProbe)} after=${SystemClock.elapsedRealtime() - sudoT0}ms first=$first") } catch (_: Throwable) { }
            when (EditLines.sudoCheck(ok, c.rootProbe)) {
                EditLines.SudoCheck.YES -> { ui.rootNeeded = true; ui.writeBlock = null }
                EditLines.SudoCheck.NO -> ui.writeBlock = getString(if (o.entry.uid == 0) R.string.ed_no_sudo_root else R.string.ed_no_sudo_other)
                EditLines.SudoCheck.NO_ANSWER -> { ui.writeBlock = getString(R.string.ed_sudo_no_answer); ui.sudoNoAnswer = true }
            }
            render()
        } }
    }

    /** 1.2.23 C57-B2 (rev-vc70 SHOULD-1): Try again on the no-answer block — asks sudo again (Edit stays off meanwhile). */
    private fun retrySudoCheck() {
        if (isDestroyed || !session.isOpened || !ui.sudoNoAnswer) return
        if (st.conn == null) return // checkRoot needs the hub's connection; the block (and its Try again) stays
        // 1.2.24 C59-B (fix87 item 2): until the answer is in, a busy 「Checking sudo again…」 banner and no Edit button
        // (Edit used to show — off, but looking tappable — for the ~5–12 s the check took)
        ui.writeBlock = null; ui.sudoNoAnswer = false; ui.accessKnown = false; ui.sudoChecking = true
        ui.sudoFirst = false; ui.sudoSlow = false // 1.2.25 C60-B (fix88 item 3): Try again's own banner, at once
        render()
        checkRoot(session.opened)
    }

    private fun ensurePage() {
        if (web == null || web?.dead == true) { if (cur === active) newWeb() } // a stored tab waits until it is shown
        else if (pageReady && !ui.inited && cur === active) sendInit()
    }

    /** tabs05: the page's readiness is the screen's (one page for all tabs); false = every tab's page state is gone. */
    private fun setPageReady(v: Boolean) {
        pageReady = v
        for (t in tabs) { t.ui.pageReady = v; if (!v) { t.ui.inited = false; t.ui.initPending = false } }
    }

    // ------------------------------------------------------------------------------------------------ page + bridge
    override fun onPageFinished(view: SealedWebView) {
        if (view !== web) return
        if (!bridge.connect(view)) { ui.openError = getString(R.string.ed_missing_bundle); render(); return }
        // RC14-E01: never spin forever — no `ready` within READY_TIMEOUT_MS means the page didn't come up.
        main.removeCallbacks(readyWatch); main.postDelayed(readyWatch, READY_TIMEOUT_MS)
    }

    private val readyWatch = Runnable { val w = web; if (w != null && !ui.pageReady && !isDestroyed) onLoadFailed(w) }

    /** RC14-E01: the page failed to load (main-frame error, or no `ready` in time) → failure state with Retry. */
    override fun onLoadFailed(view: SealedWebView) {
        if (view !== web) return
        main.removeCallbacks(readyWatch)
        Log.i(SealedWebView.LOG_TAG, "page failed: blocked=${view.blocked.get()} mainDoc=${view.mainDocPassed.get()}")
        bridge.close()
        bridge = freshBridge()
        view.destroySealed("failed")
        web = null
        setPageReady(false)
        ui.openError = getString(R.string.ed_page_failed)
        render()
    }

    override fun onRenderGone(view: SealedWebView, crashed: Boolean) {
        if (view !== web) return
        ui.renderLosses++
        pageLosses++
        bridge.close()
        bridge = freshBridge()
        view.destroySealed(if (crashed) "crashed" else "killed")
        web = null
        setPageReady(false)
        // tabs05: every tab's page state went with the page. The shown tab re-inits from its mirror (≤ MIRROR_DELAY_MS of
        // typing may be lost, as in 0.4); stored tabs were mirrored when switched away from and re-init when shown again.
        Log.i(SealedWebView.LOG_TAG, "page lost: tabs=${tabs.size} dirty=${tabs.count { it.ui.dirty }} mirrored=${tabs.count { it.ui.dirty && it.ui.mirror != null }}")
        if (pageLosses > MAX_RENDER_LOSSES) {
            for (t in tabs) t.ui.openError = getString(R.string.ed_page_restart_lost)
            render(); return
        }
        val dirty = tabs.filter { it.ui.dirty }
        if (dirty.isNotEmpty()) stage.snack(getString(if (dirty.all { it.ui.mirror != null }) R.string.ed_page_restarted else R.string.ed_page_restart_lost))
        if (tabs.any { it.session.isOpened }) newWeb()
        render()
    }

    override fun onReady(v: Int, bundle: String, cm: String) {
        main.removeCallbacks(readyWatch)
        setPageReady(true)
        Log.i(SealedWebView.LOG_TAG, "page ready: v=$v rev=${bridge.pageRev} tabs=${bridge.pageMaxTabs} input=${bridge.pageInput} origin=${bridge.origin} blocked=${web?.blocked?.get() ?: -1}")
        checkBundle(bundle)
        if (session.isOpened) sendInit()
    }

    private var bundleChecked = false

    /** fix20-host (review-sec NIT-2): integrity flag, once per screen, off the main thread; booleans only in the log. */
    private fun checkBundle(readyBundle: String) {
        if (bundleChecked) return
        bundleChecked = true
        val app = applicationContext
        Bg.run({
            val html = try { app.assets.open(SealedWebView.ASSET).use { it.readBytes() } } catch (_: java.io.IOException) { null }
            val sha = try { app.assets.open(SealedWebView.ASSET + ".sha256").use { String(it.readBytes(), Charsets.UTF_8) } } catch (_: java.io.IOException) { null }
            BundleCheck.check(readyBundle, html, sha)
        }) { r ->
            r.onSuccess { res ->
                if (res.anyMismatch) Log.w(SealedWebView.LOG_TAG, "FLAG " + res.log()) else Log.i(SealedWebView.LOG_TAG, res.log())
            }.onFailure { Log.w(SealedWebView.LOG_TAG, "bundle check failed: ${it.javaClass.simpleName}") }
        }
    }

    private fun pageText(): String? = session.opened.text ?: if (ui.lossy) lossyText() else null

    private fun lossyText(): String = TextCodec.normalizeEol(FileKinds.decode(session.opened.bytes))

    private fun sendInit() {
        if (isDestroyed) return // tabs05: a handed-over instance (see handOver) leaves the page to the next one
        val base = pageText() ?: return
        val text = ui.mirror ?: base
        // tabs05: the first init goes to Find's line (once); a re-init (renderer loss) puts the caret back on its last line
        // ed10 (ux05-N13): Find's match (column + length) is selected on that first init only
        val first = !ui.gotoDone && startLine != null
        val caret = if (!ui.gotoDone) startLine else ui.cursorLine.takeIf { it > 1 }
        ui.gotoDone = true
        bridge.init(text = text, lang = st.lang.id, readOnly = !ui.editing, dark = Ui.isNight(this), fontPx = fontPx(),
            wrap = wrapOn(), tabSize = ui.indent.tabSize, insertSpaces = ui.indent.insertSpaces, original = base,
            strings = pageStrings(), caretLine = caret, caretCol = if (first) cur.startCol else 1,
            caretLen = if (first) cur.startLen else 0)
        ui.inited = true
        ui.initPending = true
        if (ui.editing) { bridge.cmd("focus") }
        render()
    }

    /** The page's own words (editor-web reads `editorLabel`, the content's TalkBack label). 1.2.37 C72-B: for tab [s]. */
    private fun pageStrings(s: EditSession = session): Map<String, String> = mapOf(
        "editorLabel" to getString(R.string.ed_editor_label, shown(baseName(s.path))),
        // ed10 (1.0): the text box's name also carries the line count, so an Enter past a line's end refreshes TalkBack's
        // copy of the text at once (main.js attrsExt). The page fills %1$d; the join is cl_a11y_join (「，」 in zh-TW).
        "linesOne" to getString(R.string.p10e_lines_one),
        "linesOther" to getString(R.string.p10e_lines_other),
        "a11yJoin" to getString(R.string.cl_a11y_join),
        // 1.2.36 C71-B (editor a11y): the page's <html lang>, so TalkBack speaks zh-TW words with a zh voice (main.js applyLang)
        "pageLang" to getString(R.string.ed_page_lang),
    )

    override fun onChanged(c: EditorBridge.Changed) {
        val was = ui.dirty
        // RC14-E06 detector: the page reports changes while this screen thinks it's read-only. Code-only log (no content);
        // the changes still count — dirty drives the Back question and the dot whatever ui.editing says.
        val fromInit = ui.initPending
        ui.initPending = false
        if (c.dirty && !was && !ui.editing && !fromInit) Log.w(SealedWebView.LOG_TAG, "page changed while read-only (kept, Back will ask)")
        ui.dirty = c.dirty; ui.changedLines = c.changedLines; ui.changes = c.changes; ui.firstLine = c.firstLine; ui.lastLine = c.lastLine
        ui.canUndo = c.canUndo; ui.canRedo = c.canRedo
        replaceArm?.let { a -> if (cur === active && active.id == a.tab) { a.changes++; if (a.changes > 1) dropReplaceUndo() } } // 1.2.15 fix72
        // fix20-host (RC19-P03): Go to line's range follows the buffer once the page reports its line count.
        if (c.lines > 0) { ui.lineCount = c.lines; ui.linesLive = true }
        if (!c.dirty) { ui.mirror = null; main.removeCallbacks(cur.mirrorTick) }
        else { main.removeCallbacks(cur.mirrorTick); main.postDelayed(cur.mirrorTick, MIRROR_DELAY_MS) }
        if (was && !c.dirty) cleanDraft() // undone back to the file's text, or saved: this visit's draft goes (an earlier one stays offered)
        if (was != c.dirty) { back.set(backWanted()); renderStrip() }
        renderChrome()
    }

    private val reveal = Runnable { if (ui.editing && ui.pageReady && bridge.supports("reveal")) bridge.cmd("reveal") }

    private fun refreshMirror(force: Boolean = false, done: (() -> Unit)? = null) {
        if (isDestroyed || !ui.pageReady || !ui.dirty || !ui.inited) { done?.invoke(); return }
        bridge.getText { t -> if (t != null && ui.dirty) { ui.mirror = t; ui.mirrorAt = SystemClock.uptimeMillis(); queueDraft(t, force) }; done?.invoke() }
    }

    // ------------------------------------------------------------------------------------------------ drafts (UX S12)
    /**
     * UX S12: unsaved changes are kept encrypted on the phone (ui/edit/drafts: AES-256-GCM, Keystore key, app-private
     * filesDir, 7 days) so a killed app or a swiped-away task doesn't lose them. Written from the native mirror at most
     * every 5 s while typing and at once in onStop; removed on save, on Discard and when the text is back to the file's.
     * Never logged. Reopening the file offers 「Unsaved changes from <time>」 Restore / Discard.
     */
    private fun draftable(): Boolean = hasTab && session.isOpened && session.opened.editable && !ui.lossy &&
        ui.dirty && ui.drafts.canWrite && // drafts03: never over an earlier draft that is unanswered, unread or being read
        (!isFinishing || closingWithLastSession) // after Discard → finish(), onStop's last mirror must not write the draft back
    // (1.2.27 C62-B fix90 1a: closeForLastSession finishes WITHOUT a Discard — its last mirror is written as the draft)

    private fun queueDraft(text: String, force: Boolean) {
        if (!draftable()) return
        ui.draftPending = text
        main.removeCallbacks(cur.draftTick)
        val wait = if (force) 0L else DraftRules.writeDelay(ui.draftLastWrite, SystemClock.uptimeMillis())
        if (wait <= 0L) writeDraft() else main.postDelayed(cur.draftTick, wait)
    }

    private fun writeDraft() {
        val t = ui.draftPending ?: return
        ui.draftPending = null
        if (!draftable() || t == pageText()) return
        ui.draftLastWrite = SystemClock.uptimeMillis()
        ui.drafts.wrote()
        Drafts.save(this, session.hostId, session.path, session.opened.sha256, t)
    }

    /**
     * The text is the file's again, or this visit's edits are thrown away (undo back, save, backup restore, reload,
     * Discard): pending writes stop and this visit's draft goes. drafts03 (review-r3 SHOULD-2): an earlier visit's draft
     * that wasn't answered (or couldn't be read yet) stays and is still offered; only its banner's Discard removes it.
     */
    private fun cleanDraft() {
        if (!hasTab) return
        main.removeCallbacks(cur.draftTick)
        ui.draftPending = null; ui.draftLastWrite = null
        if (ui.drafts.clean()) Drafts.delete(this, session.hostId, session.path)
    }

    /** Unsaved text on screen (Restore is never offered over it). */
    private fun unsaved(): Boolean = ui.dirty || ui.mirror != null

    private fun checkDraft() {
        if (!ui.drafts.startLoad()) return
        val u = ui
        val t = cur
        val opened = session.opened
        Drafts.load(this, session.hostId, session.path) { r -> inTab(t) {
            val here = !isDestroyed && u === ui
            when (u.drafts.loaded(r)) {
                DraftNote.FOUND -> if (r is DraftLoad.Found) Log.i(SealedWebView.LOG_TAG, "draft found: sameBase=${r.draft.baseSha == opened.sha256}")
                DraftNote.REMOVED -> if (here) stage.snack(getString(R.string.ed_draft_bad))
                DraftNote.UNAVAILABLE -> Log.i(SealedWebView.LOG_TAG, "draft not readable right now (kept)")
                DraftNote.NONE -> { }
            }
            if (here) {
                renderChrome()
                if (u.drafts.canWrite && u.dirty) refreshMirror() // edits typed while it was read can be kept now
            }
        } }
    }

    /** drafts03 (review-r3 NIT-1): Try again on a draft that couldn't be read right now. */
    private fun retryDraft() {
        checkDraft()
        renderChrome()
    }

    /** 1.2.13 fix69 (C46-B): the text language (Fmt.dayTime), not DateUtils.formatDateTime (Locale.getDefault()). */
    private fun draftTime(at: Long): String = com.lulabs.consolu.ui.common.Fmt.dayTime(this, at)

    /** Restore: the draft becomes this screen's unsaved text over the file as opened (the page counts the changes). */
    private fun restoreDraft() {
        // drafts03 (review-r3 SHOULD-1): only over clean text — never replaces unsaved edits (the banner offers Copy all then)
        val d = ui.drafts.restore(unsaved(), session.opened.sha256) ?: run { renderChrome(); return }
        ui.mirror = d.text
        ui.inited = false
        if (ui.pageReady && cur === active) sendInit()
        // 1.2.26 C61-B (fix89 item 5): the snack offers Undo — the file's text again and the draft offered again
        val t = cur
        stage.snack(getString(R.string.ed_draft_restored), action = getString(R.string.cl_undo), onAction = { inTab(t) { undoRestoreDraft(d) } })
        Log.i(SealedWebView.LOG_TAG, "draft restored")
        render()
    }

    /** 1.2.26 C61-B (fix89 item 5): Undo of Restore, only while the text is still exactly the restored text. */
    private fun undoRestoreDraft(d: com.lulabs.consolu.ui.edit.drafts.Draft) {
        val u = ui
        val t = cur
        val apply = { same: Boolean ->
            inTab(t) {
                if (isDestroyed || u !== ui) return@inTab
                if (!ui.drafts.undoRestore(d, same)) { stage.snack(getString(R.string.fx89_draft_undo_edited)); return@inTab }
                main.removeCallbacks(cur.draftTick); ui.draftPending = null
                ui.mirror = null
                ui.inited = false
                if (ui.pageReady && cur === active) sendInit()
                Log.i(SealedWebView.LOG_TAG, "draft restore undone")
                render()
            }
        }
        if (ui.pageReady && ui.inited) bridge.getText { s -> apply(s != null && s == d.text) } else apply(ui.mirror == d.text)
    }

    /** The file changed on the server since the draft: no silent restore over someone else's change — copy it out. */
    private fun copyDraft() {
        val d = ui.drafts.offer ?: return
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val clip = ClipData.newPlainText(baseName(session.path), d.text)
        clip.description.extras = android.os.PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
        cm.setPrimaryClip(clip)
        stage.snack(getString(R.string.ed_draft_copied))
    }

    /** The banner's Discard: the earlier visit's draft (or the unreadable one) goes; this visit's edits are kept from now on. */
    private fun discardDraft() {
        if (ui.drafts.discardOffer()) Drafts.delete(this, session.hostId, session.path)
        Log.i(SealedWebView.LOG_TAG, "draft discarded")
        renderChrome()
        if (ui.dirty) refreshMirror()
    }

    override fun onCursor(line: Int, col: Int, sel: Int) { if (line > 0) { ui.cursorLine = line; ui.cursorCol = col.coerceAtLeast(1) } }

    override fun onSearch(matches: Int, current: Int) { if (cur === active) find.setCount(matches, current) }

    override fun onSearchState(matches: Int, current: Int, timedOut: Boolean, complex: Boolean) {
        if (cur === active) find.setCount(matches, current, timedOut = timedOut, complex = complex)
    }

    override fun onFocus(focused: Boolean) {
        if (cur !== active) return
        val show = EditorBack.showImeOnFocus(focused, ui.editing, quietFocusAt, SystemClock.uptimeMillis())
        if (focused) quietFocusAt = null // one quiet focus covers one focus event
        if (show) showIme()
    }

    /** RC16-E02: uptime of a focus handed to the page without the keyboard (find closed with the keyboard down). */
    private var quietFocusAt: Long? = null

    override fun onError(code: String, message: String) {
        // The page's own error (no content by contract): counted in logcat by code only. `read_only` (roguard03's
        // read-only transaction guard) also logs its message: page-generated, count-only (how many edits it dropped).
        // drafts03 (review-r3 NIT-5): the message only when it is exactly one of those page messages, else code only.
        val msg = EditorChecks.roLogMessage(code, message)
        if (msg != null) Log.i(SealedWebView.LOG_TAG, "page error: code=$code msg=$msg")
        else Log.i(SealedWebView.LOG_TAG, "page error: code=$code")
    }

    /**
     * 1.2.22 C56-B (scope f): the page trimmed trailing spaces (one transaction). The snackbar says how many lines (and how
     * many `\` continuations work again); its Undo takes the trim back while it is still the newest change on this tab —
     * the same arm as Replace all (fix72: EditorBack.replaceUndoOk). Counts only, never text.
     */
    override fun onTrimmed(lines: Int, cont: Int, scope: String, esc: Int, held: Int) {
        if (isDestroyed || cur !== active) return
        val say = when (TrimRules.say(lines, scope, held)) {
            TrimRules.Say.NONE_FILE -> getString(R.string.ed_trim_none)
            TrimRules.Say.NONE_SEL -> getString(R.string.ed_trim_none_sel)
            // 1.2.34 C69-F (rev-vc81 SHOULD-2): blanks are on screen but kept — never "No trailing spaces" then
            TrimRules.Say.NONE_HELD -> Fmt.plural(this, R.plurals.ed_trim_held_none, held, held)
            TrimRules.Say.TRIMMED -> {
                val n = Fmt.plural(this, R.plurals.ed_trimmed, lines, lines)
                val k = TrimRules.contShown(lines, cont)
                val withCont = if (k > 0) getString(R.string.ed_trimmed_join, n, Fmt.plural(this, R.plurals.ed_trimmed_cont, k, k)) else n
                // 1.2.24 C59-B (fix87, rev-vc70 NIT-2 i): shell `cmd \␠␠` keeps `\␠` (an escaped space) — say so
                val e = TrimRules.escShown(lines, esc)
                val withEsc = if (e > 0) getString(R.string.ed_trimmed_join, withCont, Fmt.plural(this, R.plurals.ed_trimmed_esc, e, e)) else withCont
                val h = TrimRules.heldShown(lines, held)
                if (h > 0) getString(R.string.ed_trimmed_join, withEsc, Fmt.plural(this, R.plurals.ed_trimmed_held, h, h)) else withEsc
            }
        }
        if (!TrimRules.offerUndo(lines)) { stage.snack(say); return }
        dropReplaceUndo()
        val arm = ReplaceArm(active.id)
        replaceArm = arm
        // 1.2.31 C66-B (fix94, test phone 1.2.30 row 3): the snack sits above the save bar (updateSnackLift), and its Undo ignores a
        // tap for EditorSnack.UNDO_GUARD_MS after it appeared — a quick tap meant for 「Review & save」 undid the trim
        updateSnackLift()
        val shownAt = SystemClock.uptimeMillis()
        stage.snack(say, getString(R.string.ed_undo),
            onAction = { if (replaceArm === arm && EditorBack.replaceUndoOk(active.id == arm.tab, arm.changes, ui.editing)) bridge.cmd("undo") },
            actionArmed = { EditorSnack.undoArmed(shownAt, SystemClock.uptimeMillis()) },
            onGone = { if (replaceArm === arm) replaceArm = null })
        arm.snack = stage.currentSnack
    }

    /**
     * 1.2.35 C70-B (rev-vc81b NIT-1): an older 4-arg onTrimmed message (a page that posts no `held`) reaches the same snack
     * with held = 0. Kept AFTER the 5-arg form on purpose (the fix85 / fix87 / fix94 shape pins read the first onTrimmed
     * override).
     */
    override fun onTrimmed(lines: Int, cont: Int, scope: String, esc: Int) { onTrimmed(lines, cont, scope, esc, 0) }

    /**
     * 1.2.23 C57-B (scope i): the page deleted [lines] whole lines (one transaction). The snack says how many; its Undo
     * takes them back while it is still the newest change on this tab (the Trim / Replace-all arm). Counts only, never text.
     */
    /**
     * 1.2.37 C72-B (phone report 1.2.36 row 12): the page's selection events as `sel:` lines (offsets + gesture only, never
     * text), at most SelLog.PER_SEC a second (the next line says how many were skipped).
     */
    override fun onSelLog(from: Int, to: Int, via: String, ro: Boolean, none: Boolean, n: Int) {
        if (isDestroyed) return
        selLog.line(from, to, via, ro, none, n, cur.id, SystemClock.uptimeMillis())?.let { Log.i(SealedWebView.LOG_TAG, it) }
    }

    override fun onDeleted(lines: Int) {
        if (isDestroyed || cur !== active) return
        if (!EditLines.deleteUndo(lines)) return
        val say = Fmt.plural(this, R.plurals.ed_deleted_lines, lines, lines)
        dropReplaceUndo()
        val arm = ReplaceArm(active.id)
        replaceArm = arm
        stage.snack(say, getString(R.string.ed_undo),
            onAction = { if (replaceArm === arm && EditorBack.replaceUndoOk(active.id == arm.tab, arm.changes, ui.editing)) bridge.cmd("undo") },
            onGone = { if (replaceArm === arm) replaceArm = null })
        arm.snack = stage.currentSnack
    }

    // ------------------------------------------------------------------------------------------------ baseline
    /** A new baseline for the tab in context (its session's [Hooks]). */
    private fun onTabBaseline(o: Opened) {
        if (isDestroyed) return
        ui.drift = null; ui.driftKept = null // 1.2.16 fix75: a new baseline (save / restore / reload) is the server's state
        val newText = o.text ?: return
        ui.lineCount = (o.decoded as? Decoded.Text)?.lineCount ?: ui.lineCount
        if (!ui.inited) {
            // tabs05: no page state for this tab right now (stored after a page loss): the next show inits from the baseline
            ui.mirror = null; ui.dirty = false
            cleanDraft(); back.set(backWanted()); renderStrip(); renderChrome()
            return
        }
        bridge.getText { now ->
            if (now == newText) bridge.markSaved(newText)
            else { ui.mirror = null; ui.dirty = false; ui.inited = false; if (ui.pageReady && cur === active) sendInit() } // restore: new document
            ui.mirror = null
            cleanDraft() // UX S12: saved (or restored from a backup) — this visit's draft is done (drafts03: an earlier one stays offered)
            back.set(backWanted())
            renderStrip()
            renderChrome()
        }
        renderChrome()
    }

    // ------------------------------------------------------------------------------------------------ actions
    private fun beginEdit() {
        if (!session.isOpened || !session.opened.editable) return
        if (ui.sudoChecking) return // 1.2.24 C59-B (fix87 item 2): the sudo re-check is still running
        ui.writeBlock?.let { stage.snack(it); return }
        val c = st.conn
        if (c == null || !c.isOpen) { stage.snack(getString(R.string.ed_not_connected)); return }
        if (ui.rootNeeded && !session.asRoot) {
            showBanner(getString(R.string.ed_checking_access), busy = true)
            val t = cur
            FilesHub.openRoot(c) { err -> inTab(t) {
                if (isDestroyed) return@inTab
                // 1.2.20 C54-B (rev-vc66 NIT-2): superseded by a reconnect = not a sudo failure; the banner shows the reconnect
                if (FilesOpenGen.rootAnswer(err) == FilesOpenGen.RootAnswer.SUPERSEDED) { render(); return@inTab }
                if (err != null) { stage.snack(getString(R.string.ed_root_failed, err.ifEmpty { "sudo -n" })); render(); return@inTab }
                val before = session.opened
                val s = session // 1.2.17 fix78b: captured on the main thread for the background reopen (not via `cur`)
                val path = s.path
                s.io({ s.engine.open(path, true) }) { r ->
                    val o2 = r.getOrNull()
                    if (o2 == null || !o2.editable) { stage.snack(errText(r.exceptionOrNull())); render(); return@io }
                    session.asRoot = true
                    when (DraftFlow.rootUpgrade(before.sha256, o2.sha256, unsaved())) {
                        RootUpgrade.SAME -> session.opened = o2
                        RootUpgrade.RELOAD -> { session.opened = o2; ui.inited = false; ui.mirror = null; stage.snack(getString(R.string.ed_reloaded)) }
                        RootUpgrade.KEEP_TEXT -> {
                            // drafts03 (review-r3 SHOULD-3): unsaved (e.g. restored) text is kept over the file as first
                            // opened, now through the root channel; the save's D-10 conflict check re-reads the file and
                            // asks (View changes / Overwrite / Reload) instead of this screen dropping the text.
                            session.opened = Opened(o2.path, o2.realPath, o2.entry, before.bytes, before.sha256, before.decoded,
                                o2.viaRoot, o2.ownerIsLoginUser)
                            Log.i(SealedWebView.LOG_TAG, "root edit: file changed on the server, unsaved text kept")
                            stage.snack(getString(R.string.ed_changed_kept))
                        }
                    }
                    // rev-vc63 NIT-2: the root reopen is a fresh look at the server, so a drift banner from before Edit goes
                    ui.drift = null; ui.driftKept = null
                    enterEditing()
                }
            } }
            return
        }
        enterEditing()
    }

    private fun enterEditing() {
        ui.editing = true
        if (isDestroyed) return // handed over: the next instance's resync opens the page for editing
        if (cur !== active) { back.set(backWanted()); return } // tabs05: switched away meanwhile — the next show opens it for editing
        if (ui.pageReady && !ui.inited) sendInit() else bridge.setReadOnly(false)
        bridge.cmd("focus")
        web?.requestFocus()
        showIme()
        back.set(backWanted())
        render()
    }

    /**
     * fix44 (SEC42-3): this tab's text came from another server than the one its session runs on now — [UiState.originEp]
     * vs [TabSetStore.liveEndpoint] ([EditorChecks.endpointMoved]: both known and different). Only for a tab with text.
     */
    private fun movedFromOrigin(): Boolean = session.isOpened &&
        EditorChecks.endpointMoved(ui.originEp, TabSetStore.liveEndpoint(this, session.hostId, session.sessionId))

    private fun review() {
        val c = st.conn
        if (c == null || !c.isOpen) { stage.snack(getString(R.string.ed_not_connected)); return }
        if (!ui.dirty) return
        // fix44 (SEC42-3): never saved onto another server than the text's own (the text and its draft stay)
        if (movedFromOrigin()) { ui.movedNoted = true; stage.snack(getString(R.string.ed_reconnect_moved)); return }
        bridge.getText { text ->
            if (text == null || isDestroyed) { stage.snack(getString(R.string.ed_page_restart_lost)); return@getText }
            ui.mirror = text
            hideIme()
            val fmt = localFormat(text)
            if (fmt == null) { openReview(text, null); return@getText }
            val t0 = SystemClock.uptimeMillis()
            bridge.check(fmt.name.lowercase()) { r ->
                val ms = SystemClock.uptimeMillis() - t0
                // 1.2.18 C52-B: where a failed parse points (Review's "Go to line N")
                val at = ErrorJump.at(r?.ok, r?.line ?: 0, r?.col ?: 0, EditorBack.gotoMax(ui.lineCount, ui.dirty, ui.linesLive))
                val step = when {
                    r == null -> Step(StepId.LOCAL_CHECK, StepStatus.NOT_AVAILABLE, ms, null, null, null)
                    r.ok -> Step(StepId.LOCAL_CHECK, StepStatus.OK, ms, null, null, null)
                    // 1.2.17 fix79: a YAML failure on a tab-indented line says so plainly (in the app's language)
                    YamlTabs.explains(fmt, r.ok, r.line, text) -> Step(StepId.LOCAL_CHECK, StepStatus.FAILED, ms, null, r.message,
                        getString(R.string.ed_check_yaml_tab, r.line))
                    else -> Step(StepId.LOCAL_CHECK, StepStatus.FAILED, ms, null, r.message,
                        if (r.line > 0) getString(R.string.ed_check_at, r.line, maxOf(1, r.col), checkMsg(r.message)) else checkMsg(r.message))
                }
                openReview(text, step, at)
            }
        }
    }

    /**
     * 1.2.18 C52-B: "Check syntax" (menu, JSON / YAML / TOML files): the editor bundle's own parser on the text as it is
     * now — nothing is saved and nothing goes to the server. The answer is a snack; a failure that names a line offers
     * Go to line (the line and column, as from Review & save).
     */
    private fun checkSyntax() {
        val fmt = localFormat("") ?: return
        val t = cur
        bridge.getText { text ->
            if (isDestroyed || t !== active) return@getText
            if (text == null) { stage.snack(getString(R.string.ed_page_restart_lost)); return@getText }
            bridge.check(fmt.name.lowercase()) { r ->
                if (isDestroyed || t !== active) return@check
                val at = ErrorJump.at(r?.ok, r?.line ?: 0, r?.col ?: 0, EditorBack.gotoMax(ui.lineCount, ui.dirty, ui.linesLive))
                val msg = when (ErrorJump.outcome(r?.ok, r?.line ?: 0)) {
                    ErrorJump.Outcome.NOT_RUN -> getString(R.string.ed_check_not_run, fmt.name)
                    ErrorJump.Outcome.OK -> getString(R.string.ed_check_ok, fmt.name)
                    ErrorJump.Outcome.FAILED_AT -> if (r != null && YamlTabs.explains(fmt, r.ok, r.line, text)) getString(R.string.ed_check_yaml_tab, r.line)
                        else getString(R.string.ed_check_at, r?.line ?: 0, maxOf(1, r?.col ?: 1), checkMsg(r?.message))
                    ErrorJump.Outcome.FAILED -> getString(R.string.ed_check_failed, fmt.name, checkMsg(r?.message))
                }
                if (at != null) stage.snack(msg, getString(R.string.ed_goto), durationMs = CHECK_SNACK_MS, onAction = { inTab(t) { goToError(at) } })
                else stage.snack(msg)
            }
        }
    }

    /**
     * 1.2.19 C53-B (scope d): a local check's parser detail in the app's language — zh-TW gets [CheckText]'s line when the
     * message is a known one (JSON scanner / js-yaml / smol-toml); an unknown message stays as the parser wrote it.
     */
    private fun checkMsg(m: String?): String = CheckText.show(m ?: "", com.lulabs.consolu.ui.common.Fmt.isZh(this))

    /** 1.2.18 C52-B: to a check's error (Check syntax, Review & save): the line and column; edit mode keeps the quiet focus. */
    private fun goToError(at: ErrorJump.At) {
        if (isDestroyed || cur !== active || !ui.inited || !pageReady) return
        bridge.gotoLine(at.line, at.col)
        if (ui.editing) {
            // as Go to line (RC19-P02): the page takes focus quietly; a tap in the text opens the keyboard
            if (EditorBack.gotoQuietFocus(ui.editing)) quietFocusAt = SystemClock.uptimeMillis()
            bridge.cmd("focus")
        }
    }

    private fun localFormat(text: String): LocalFormat? = try {
        Validators.pick(session.opened.realPath, text.take(4096)).firstOrNull { it.mode == CheckMode.LOCAL }?.local
    } catch (_: Throwable) { null }

    private fun openReview(text: String, localCheck: Step?, errorAt: ErrorJump.At? = null) {
        if (isDestroyed) return
        if (movedFromOrigin()) { stage.snack(getString(R.string.ed_reconnect_moved)); return } // fix44 (SEC42-3): moved during the check
        val t = cur
        SaveFlow.review(session, text, localCheck, errorAt = errorAt, onGoTo = { at -> inTab(t) { goToError(at) } }, onKeepEditing = { inTab(t) { if (ui.editing && cur === active) { bridge.cmd("focus"); showIme() } } },
            onSaved = { inTab(t) { renderStrip(); renderChrome() } })
    }

    private fun onKey(k: EditorKeys.Key) {
        if (!ui.editing) return
        when (k) {
            is EditorKeys.Key.Insert -> bridge.insert(k.text)
            // "\t" = the page's Tab: its own indent unit (init tabSize / insertSpaces), multi-line selections indent.
            EditorKeys.Key.Tab -> bridge.insert("\t")
            is EditorKeys.Key.Cmd -> bridge.cmd(k.name)
        }
    }

    /**
     * fix20-host (RC18-E02): ⋮ opened while the soft keyboard is up put its sheet under the keyboard. The keyboard goes
     * first (hideIme), the sheet opens once the insets say it's down, or after EditorBack.MENU_IME_WAIT_MS at most.
     */
    private var menuPending = false
    private val menuAfterIme = Runnable {
        if (!menuPending) return@Runnable
        menuPending = false
        if (!isDestroyed && !isFinishing && !stage.hasOverlay()) showMenu()
    }

    private fun menu() {
        if (menuPending) return
        if (EditorBack.menuHidesIme(imeVisible())) {
            menuPending = true
            hideIme()
            main.postDelayed(menuAfterIme, EditorBack.MENU_IME_WAIT_MS)
            return
        }
        showMenu()
    }

    private fun showMenu() {
        val opened = session.isOpened
        val editable = opened && session.opened.editable
        val items = ArrayList<MenuItem>()
        // fix18 (RC17-E04): app bar actions moved here for the file name's sake — same action, same label as the icon
        if ("search" in barMoved) items.add(MenuItem(R.drawable.ic_cl_search, getString(R.string.ed_search), enabled = ui.pageReady) { openFind() })
        if ("redo" in barMoved) items.add(MenuItem(R.drawable.ic_cl_redo, getString(R.string.ed_redo), enabled = ui.editing && ui.canRedo) { bridge.cmd("redo") })
        // fix20-host (RC17-E01): read-only text has no system selection toolbar Copy on some WebViews: a native Copy of the
        // page's selection (the editing view keeps the WebView's own toolbar).
        if (!ui.editing && opened && (session.opened.decoded is Decoded.Text || ui.lossy))
            items.add(MenuItem(R.drawable.ic_cl_copy, getString(R.string.ed_copy), enabled = ui.pageReady) { copySelection() })
        items.add(MenuItem(R.drawable.ic_ed_goto, getString(R.string.ed_goto), enabled = ui.pageReady) { gotoLine() })
        // 1.2.18 C52-B: JSON / YAML / TOML only — the same parser as Review & save, on the text as it is now
        if (opened && session.opened.decoded is Decoded.Text && localFormat("") != null)
            items.add(MenuItem(R.drawable.ic_cl_check, getString(R.string.ed_check_syntax), enabled = ui.pageReady) { checkSyntax() })
        // 1.2.19 C53-B (scope h): comment / uncomment the lines the selection touches (# or ;, CommentRules), edit mode only
        // 1.2.20 C54-B (rev-vc66c NIT-2): the file's text as opened helps when the folder guess can be wrong (ConfSniff)
        val commentTok = if (opened && editable && ui.editing) (session.opened.decoded as? Decoded.Text)
            ?.let { CommentRules.token(session.opened.realPath, it.text) } else null
        if (commentTok != null) items.add(MenuItem(R.drawable.ic_ed_indent, getString(R.string.ed_comment_toggle), enabled = ui.pageReady) {
            bridge.cmd("toggleComment", org.json.JSONObject().put("token", commentTok)); bridge.cmd("focus")
        })
        // 1.2.20 C54-B (scope i): Duplicate lines (copy the touched lines right below, carets move into the copy), edit mode
        if (opened && editable && ui.editing && session.opened.decoded is Decoded.Text)
            items.add(MenuItem(R.drawable.ic_cl_copy, getString(R.string.ed_dup_lines), enabled = ui.pageReady) {
                bridge.cmd("duplicateLines"); bridge.cmd("focus")
            })
        // 1.2.22 C56-B (scope f): Trim trailing spaces (selected lines, or the whole file), edit mode, not Markdown
        // 1.2.23 C57-B (fix86, rev-vc69 NIT-3): not diffs / patches either; the page gets the language (YAML block scalars,
        // shell heredocs and `\ ` stay; "now ends in \" counted only where `\` continues a line)
        if (TrimRules.offer(opened, editable, ui.editing, opened && session.opened.decoded is Decoded.Text, st.lang.id, if (opened) session.opened.realPath else null))
            items.add(MenuItem(R.drawable.ic_cl_spark, getString(R.string.ed_trim_ws), enabled = ui.pageReady) {
                bridge.cmd("trimTrailing", org.json.JSONObject().put("lang", st.lang.id)); bridge.cmd("focus")
            })
        // 1.2.23 C57-B (scope i): Delete lines (the lines the carets / selections touch), edit mode, one undo step + Undo snack
        if (EditLines.deleteOffer(opened, editable, ui.editing, opened && session.opened.decoded is Decoded.Text))
            items.add(MenuItem(R.drawable.ic_cl_trash, getString(R.string.ed_del_lines), enabled = ui.pageReady) {
                bridge.cmd("deleteLines"); bridge.cmd("focus")
            })
        items.add(MenuItem(R.drawable.ic_ed_wrap, getString(R.string.ed_wrap), note = getString(if (wrapOn()) R.string.ed_on else R.string.ed_off),
            enabled = ui.pageReady) { setWrap(!wrapOn()) })
        items.add(MenuItem(R.drawable.ic_cl_textsize, getString(R.string.p10e_code_textsize), enabled = ui.pageReady) { textSize() })
        if (tabs.size > 1) items.add(MenuItem(R.drawable.ic_cl_layers, getString(R.string.p10e_tabs_menu, tabs.size)) { showTabsSheet() })
        items.add(MenuItem(R.drawable.ic_cl_history, getString(R.string.ed_recent)) { recent() })
        items.add(MenuItem(R.drawable.ic_ed_backup, getString(R.string.ed_backups), enabled = editable && st.conn?.isOpen == true) {
            val t = cur
            BackupsSheet.show(session) { inTab(t) { renderChrome() } }
        })
        // nav03 (E05): a tab switch plus a folder change — this editor stays open behind with its buffer (Files / the
        // terminal come to the front with REORDER_TO_FRONT; the workspace bar's Editor tab brings it back), so no question.
        items.add(MenuItem(R.drawable.ic_cl_folder, getString(R.string.ed_show_in_files)) {
            FilesEntry.open(this, session.sessionId, session.path)
        })
        items.add(MenuItem(R.drawable.ic_cl_terminal, getString(R.string.ed_terminal_here)) {
            WorkspaceEntry.openTerminalAt(this, session.sessionId, dirName(session.path))
        })
        items.add(MenuItem(R.drawable.ic_fl_copypath, getString(R.string.ed_copy_path)) { copy(session.path, getString(R.string.ed_path_copied)) })
        Menus.show(stage, null, null, items)
    }

    private fun recent() {
        RecentSheet.pick(stage, this, session.hostId, asTab = true) { p, root -> // ed10: the sheet says "opens in a new tab"
            if (p == session.path) return@pick
            // UX N11: Recent opens as the login user; the D-11 probe upgrades to root at Edit when the file needs it
            // (before: this file's root mode leaked into the next one — sudo chip + sudo writes for a user-owned file).
            // fix20-host (RC18-E05): except an entry opened through the root channel (a 600 root file): that one
            // reopens as root (its own mode, never this file's).
            // tabs05 (W-10): it opens in a tab (or shows its tab) — this file stays open, nothing to discard.
            openFile(session.sessionId, session.hostId, p, RecentRules.openAsRoot(root), null)
        }
    }

    private fun copy(s: String, done: String) {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText(baseName(session.path), s))
        if (android.os.Build.VERSION.SDK_INT < 33) stage.snack(done)
    }

    private fun copyAll() {
        bridge.getText { t ->
            val text = t ?: ui.mirror ?: return@getText
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val clip = ClipData.newPlainText(baseName(session.path), text)
            clip.description.extras = android.os.PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
            cm.setPrimaryClip(clip)
            stage.snack(getString(R.string.ed_copied_all))
        }
    }

    /**
     * fix20-host (RC17-E01): the read-only view's native Copy: the page's selection (`getSelection` → `selection`) to the
     * clipboard, marked sensitive like Copy all (config text can hold secrets: no clipboard preview). Says how many
     * characters, and when the page cut a long selection; nothing selected → how to select. Logs the outcome only.
     */
    private fun copySelection() {
        bridge.getSelection { s ->
            if (isDestroyed) return@getSelection
            val r = EditorBack.copyResult(s?.text, s?.truncated == true)
            Log.i(SealedWebView.LOG_TAG, "copy selection: $r")
            when (r) {
                EditorBack.Copy.FAILED -> stage.snack(getString(R.string.ed_copy_failed))
                EditorBack.Copy.EMPTY -> stage.snack(getString(R.string.ed_select_first))
                EditorBack.Copy.COPIED, EditorBack.Copy.COPIED_CUT -> {
                    val text = s?.text ?: return@getSelection
                    val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    val clip = ClipData.newPlainText(baseName(session.path), text)
                    clip.description.extras = android.os.PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
                    cm.setPrimaryClip(clip)
                    val n = EditorBack.charCount(text)
                    stage.snack(Fmt.plural(this@EditorActivity, if (r == EditorBack.Copy.COPIED_CUT) R.plurals.ed_copied_chars_cut else R.plurals.ed_copied_chars, n, n))
                }
            }
        }
    }

    // ------------------------------------------------------------------------------------------------ reconnect (UX S11)
    /**
     * 1.2.26 C61-B (fix89 BUG-B): the tab's host label — the live session's host name, else the saved host's name, else
     * 「the server」/「伺服器」 (HostLabels.pick: never a raw host id, which a process-death restore used to show).
     */
    private fun labelFor(sessionName: String?, hostId: String): String {
        val saved = try { com.lulabs.consolu.ui.port.Backend.stores(this).hosts.get(hostId)?.displayName } catch (_: Throwable) { null }
        return HostLabels.pick(sessionName, saved, hostId, getString(R.string.fx89_host_fallback))
    }

    /**
     * 1.2.26 C61-B (fix89 BUG-B): an ended tab whose host has a CONNECTED session again (e.g. the exit note's Reconnect)
     * moves onto it through [reconnect] — the same checks as the card's own Reconnect (saved host, never onto another
     * server, deleted host); SessionManager.open returns that live session, so no new connection is made. Once per
     * returned session id per tab. Runs at onStart, on session changes and on the 30 s drift tick.
     */
    private fun adoptReturnedSessions() {
        if (isDestroyed || !hasTab) return
        val live = try { FilesHub.liveSessions(this) } catch (_: Throwable) { return }
        for (t in ArrayList(tabs)) {
            val c = t.st.conn
            val l = live.firstOrNull { it.host.id == t.session.hostId }
            val connected = l?.state == com.lulabs.consolu.service.SessionState.CONNECTED
            if (!HostLabels.adoptWanted(c == null || c.phase == FilesHub.Phase.ENDED, t.st.closed, t.st.sessionId, l?.id, connected, t.adoptTriedFor)) continue
            t.adoptTriedFor = l!!.id
            Log.i(SealedWebView.LOG_TAG, "editor: host session back, moving the ended tab onto it")
            // 1.2.26 C61-B2 (rev-vc73 NIT-4): nobody tapped anything here, so a refused automatic move only logs (no snack)
            inTab(t) { quietReconnect = true; try { reconnect() } finally { quietReconnect = false } }
        }
    }

    /** 1.2.26 C61-B2 (rev-vc73 NIT-4): true while [adoptReturnedSessions] runs [reconnect] — its refusals log, no snack. */
    private var quietReconnect = false
    private fun quietLog(why: String) { if (quietReconnect) Log.i(SealedWebView.LOG_TAG, "editor adopt: automatic move refused ($why), no snack") }

    private val sessionsBack = object : com.lulabs.consolu.service.SessionListener {
        override fun onSessionsChanged(sessions: List<com.lulabs.consolu.service.SessionInfo>) {
            main.post { if (!isDestroyed) adoptReturnedSessions() }
        }
    }
    /**
     * UX S11: the session behind this editor ended. Reconnect = a new session to the same host (what Hosts does:
     * SessionManager.open returns the host's live session if there already is one), then this editor moves onto it
     * keeping its page, text and baseline. The later save still runs the D-10 conflict check against the opened sha.
     * Prompts (password, host key) show on this screen through BaseActivity's ConnectFlow. Logs no host or path.
     */
    private fun reconnect() {
        if (isDestroyed || st.closed) return
        val c = st.conn
        if (c != null && c.phase != FilesHub.Phase.ENDED) { render(); return } // it came back meanwhile
        val stored = try { com.lulabs.consolu.ui.port.Backend.stores(this).hosts.get(session.hostId) } catch (_: Throwable) { null }
        // the saved host (its latest settings) unless it has no user name (asked at connect time): then the session's copy.
        // drafts03 (review-r3 NIT-6): never onto another server than the one this text came from (EditorChecks).
        val copy = FilesHub.session(this, session.sessionId)?.host
        val host = when (EditorChecks.reconnectChoice(session.isOpened, stored?.let { targetOf(it) }, copy?.let { targetOf(it) }, ui.origin)) {
            EditorChecks.Reconnect.STORED -> stored
            EditorChecks.Reconnect.SESSION_COPY -> copy
            EditorChecks.Reconnect.REFUSE -> null
            EditorChecks.Reconnect.MOVED -> {
                Log.i(SealedWebView.LOG_TAG, "editor reconnect: refused, the host now points to another server")
                if (!quietReconnect) stage.snack(getString(R.string.ed_reconnect_moved)); return
            }
        }
        if (host == null || host.username.isBlank()) { quietLog("no saved host"); if (!quietReconnect) stage.snack(getString(R.string.ed_reconnect_hosts)); return }
        // 1.0 fix42 (SEC40-1): the session's copy of a host deleted from Hosts (its Undo over) is never dialled — the registry
        // would refuse the attempt anyway; say why here instead of opening a session that closes at once.
        if (!com.lulabs.consolu.service.HostGoneGuard.mayConnect(host.id, saved = stored != null)) {
            quietLog("host deleted")
            if (!quietReconnect) stage.snack(getString(R.string.p10x_host_gone_connect, host.displayName)); return // fix43 UX41-3: nothing removed here
        }
        val s = try { com.lulabs.consolu.ui.port.Backend.sessions(this).open(host) } catch (_: Throwable) { null }
        if (s == null) { quietLog("open failed"); if (!quietReconnect) stage.snack(getString(R.string.ed_reconnect_hosts)); return }
        Log.i(SealedWebView.LOG_TAG, "editor reconnect: reused=${s.id == session.sessionId}")
        // tabs05: every tab on the ended session moves onto the new one (one Reconnect, not one per tab)
        val oldSid = st.sessionId
        // 1.2.19 C53-B (scope e): feedback from the tap on — "Reconnecting…" now, the reason if the new session ends
        // (a reused live session = the same id: rebind just retries its files channel, as before — no feedback state then)
        if (s.id != oldSid) for (x in ArrayList(tabs)) if (x.st.sessionId == oldSid) x.ui.reconnectAsked = true
        for (x in ArrayList(tabs)) if (x.st.sessionId == oldSid && x !== cur) inTab(x) { rebind(s.id) }
        rebind(s.id)
        render()
    }

    /**
     * 1.2.24 C59-B (fix87 item 3, test phone 6f zh): the not-open tab's "session ended" panel names why after a Reconnect tap
     * failed (「Couldn't reconnect to test phone bed 2: Sign-in refused.」), as the unsaved-change banner already did.
     */
    private fun endedBodyText(): String {
        val why = if (ui.reconnectAsked) reconnectReason() else null
        return when (EditLines.endedBody(ui.reconnectAsked, why)) {
            EditLines.EndedBody.REASON -> getString(R.string.ed_reconnect_failed_clean, hostLabel, why)
            EditLines.EndedBody.PLAIN -> getString(R.string.fl_ended_title, hostLabel)
        }
    }

    /** 1.2.19 C53-B (scope e): why the session Reconnect opened ended (its sign-in / network reason), null when unknown. */
    private fun reconnectReason(): String? {
        // 1.2.20 C54-B (scope g): the registry may have dropped the failed session already — FilesHub kept its last info
        val info = FilesOpenGen.reasonSource(FilesHub.session(this, st.sessionId), st.conn?.endedInfo?.takeIf { it.id == st.sessionId }) {
            it.state == com.lulabs.consolu.service.SessionState.FAILED
        } ?: return null
        return try {
            com.lulabs.consolu.ui.common.Fmt.error(this, info.failure, info.host, info.netCode).title.trim().trimEnd('.', '。').ifEmpty { null }
        } catch (_: Throwable) { null }
    }

    /** drafts03 (NIT-6): where [h] connects (Access: the tunnel's hostname decides; Direct: hostname + port). */
    private fun targetOf(h: com.lulabs.consolu.core.model.Host): EditorChecks.Target = when (val r = h.route) {
        is com.lulabs.consolu.core.model.Route.CloudflareAccess -> EditorChecks.access(r.accessHostname, h.username)
        else -> EditorChecks.direct(h.hostname, h.port, h.username)
    }

    /** UX S11: move this editor (page, text, baseline, root mode) from the ended session onto [newSid]. */
    private fun rebind(newSid: String) {
        if (newSid == st.sessionId) { st.conn?.let { FilesHub.retry(it) }; render(); return }
        val old = st
        val hostId = session.hostId
        val path = session.path
        val asRoot = session.asRoot
        val ns = EditState(newSid).apply {
            opened = old.opened; home = old.home; loginUser = old.loginUser; lang = old.lang; this.asRoot = old.asRoot
        }
        session.close() // the old one: its thread stops and the ended connection lets go of this screen
        driftGate.forget(cur.id) // rev-vc63 NIT-1: a drift stat in flight on the old session is dropped, so its gate entry goes too
        val t = cur
        t.st = ns
        // 1.2.26 C61-B (fix89 BUG-B): the new session knows the host's name (a restored tab may have had the fallback word)
        t.hostLabel = labelFor(FilesHub.session(this, newSid)?.host?.displayName, hostId)
        t.session = EditSession(this, stage, newSid, hostId, hostLabel, path, asRoot, ns)
        t.wire()
        FilesHub.session(this, newSid)?.let { ns.loginUser = it.host.username }
        ns.listener = t.hooks
        ns.connListener = t.hooks
        ns.conn = FilesHub.attach(this, newSid, t.hooks)
        // a process-death restore of the first file goes to the new session (the other tabs are in the saved state)
        if (intent.getStringExtra(EditorLauncher.EXTRA_PATH) == path && intent.getStringExtra(EditorLauncher.EXTRA_HOST) == hostId)
            intent.putExtra(EditorLauncher.EXTRA_SESSION, newSid)
        render()
        ns.conn?.let { onTabConn(it) }
    }

    private fun gotoLine() {
        // 1.2.24 C59-B (fix87 item 9g): line, line:column or a pasted error place (EditLines.gotoTarget) — a text field
        // 1.2.25 C60-B (fix88 item 9): the field's label mentions line:column
        val f = FieldRow(this, getString(R.string.fx88_goto_hint)).input(android.text.InputType.TYPE_CLASS_TEXT or
            android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or android.text.InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD)
        // fix20-host (RC19-P03): the page reports the buffer's line count in `changed` (ui.linesLive); until it does, a
        // dirty buffer has no known upper bound (the open-time count may be stale), so the page clamps instead.
        val max = EditorBack.gotoMax(ui.lineCount, ui.dirty, ui.linesLive)
        // fix88 item 9: the label now says "Line or line:column", so the helper keeps the range and an example only
        f.helper(if (max > 0) getString(R.string.ed_goto_range, max) + getString(R.string.cl_sep) + getString(R.string.fx88_goto_eg)
            else getString(R.string.fx88_goto_eg))
        val d = CDialog(stage).title(getString(R.string.ed_goto))
        d.custom.addView(f, lp(MATCH, WRAP))
        fun go(): Boolean {
            val at = EditLines.gotoTarget(f.value)
            val n = at?.line
            if (n == null || n < 1 || (max > 0 && n > max)) {
                f.error(if (max > 0) getString(R.string.ed_goto_bad, max) else getString(R.string.ed_goto_bad_nomax)); return false
            }
            bridge.gotoLine(n, at.col)
            if (ui.editing) {
                // RC19-P02 (vc24; EditorBack.gotoClosesIme): fix20-host's hide-then-show still left Sogou's Enter dead on
                // the test phone (the fresh start made the caret's word its composing text; a tap cured it 2/2). So the
                // keyboard closes from the number field while it is still the served editor, the page takes focus
                // quietly (its focus event must not re-open it), and a tap in the text opens the keyboard.
                val close = EditorBack.gotoClosesIme(ui.editing, imeVisible())
                if (close) (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
                    .hideSoftInputFromWindow(f.edit.windowToken, 0)
                if (EditorBack.gotoQuietFocus(ui.editing)) quietFocusAt = SystemClock.uptimeMillis()
                bridge.cmd("focus")
                Log.i(SealedWebView.LOG_TAG, "goto: ime closed=$close quiet=true")
                // tabs05 R4: the page centres line N and marks it (~600 ms band); the first time, say how to type there
                if (!prefs.getBoolean(PREF_GOTO_HINT, false)) {
                    prefs.edit().putBoolean(PREF_GOTO_HINT, true).apply()
                    main.postDelayed({ if (!isDestroyed && !imeVisible()) stage.snack(getString(R.string.p5e_goto_hint)) }, GOTO_HINT_DELAY_MS)
                }
            }
            return true
        }
        d.action(getString(R.string.cl_cancel))
        d.action(getString(R.string.ed_goto_go), primary = true, dismissOnTap = false) { if (go()) d.dismiss() }
        f.ime(android.view.inputmethod.EditorInfo.IME_ACTION_GO) { if (go()) d.dismiss() }
        d.show()
        // 1.0 fix42 (A1-22a, dev-emu-vc39b): the number field opens focused with the keyboard up (CDialog itself focuses
        // nothing), after the dialog's enter animation — as SnippetEditor's new-snippet Name does.
        f.edit.postDelayed({ if (f.isAttachedToWindow && d.isShowing) f.focus() }, com.lulabs.consolu.ui.kit.Motion.STD + 80L)
    }

    private fun textSize() {
        val sh = Sheet(stage)
        // ed10 (1.0, P-1): "Code text size" — Settings › Appearance › Text size is the app's; this one sizes the page's code
        // only (SealedWebView pins textZoom = 100, so the page never follows the app's Text size). The sample is set in dp,
        // = the page's CSS px, so it previews exactly what the page will show at any Text size; its box grows (min 64 dp)
        // instead of clipping a 2.0× sample.
        sh.header(getString(R.string.p10e_code_textsize), getString(R.string.p10e_code_textsize_sub), null)
        val labels = listOf(R.string.ed_size_s, R.string.ed_size_m, R.string.ed_size_l, R.string.ed_size_xl, R.string.ed_size_xxl)
        val sample = Ui.monoText(this, getString(R.string.ed_size_sample), fontPx(), R.color.cl_text).apply {
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, fontPx()); maxLines = 1; ellipsize = TextUtils.TruncateAt.END
        }
        val box = FrameLayout(this).apply {
            background = Ui.round(this@EditorActivity, Ui.color(this@EditorActivity, R.color.cl_surface2), 14f)
            minimumHeight = dp(this@EditorActivity, 64)
        }
        box.addView(sample, Ui.flp(MATCH, WRAP, Gravity.CENTER_VERTICAL).m(this, 14, 12, 14, 12))
        sh.body.addView(box, lp(MATCH, WRAP).m(this, 20, 4, 20, 8))
        for ((i, px) in SIZES.withIndex()) {
            // UX N8: no "13.5 px" developer units — the names (Small … Larger) and the live sample say it
            val row = Controls.row(this, getString(labels[i]))
            val sel = Math.abs(px - fontPx()) < 0.01f
            if (sel) { row.trail(Ui.image(this, R.drawable.ic_cl_check, R.color.cl_accent_text, 22)); row.isSelected = true }
            row.onClick {
                setFont(px); sh.dismiss()
            }
            sh.body.addView(row, lp(MATCH, WRAP))
        }
        sh.body.addView(Ui.space(this, 0, 8))
        sh.show()
    }


    private fun wrapOn() = prefs.getBoolean(PREF_WRAP, true)
    private fun setWrap(on: Boolean) { prefs.edit().putBoolean(PREF_WRAP, on).apply(); bridge.setWrap(on) }
    private fun fontPx() = prefs.getFloat(PREF_FONT, DEFAULT_FONT).let { v -> SIZES.minByOrNull { Math.abs(it - v) } ?: DEFAULT_FONT }
    private fun setFont(px: Float) { prefs.edit().putFloat(PREF_FONT, px).apply(); bridge.setFont(px) }

    // ------------------------------------------------------------------------------------------------ find
    private fun openFind() {
        if (!ui.pageReady) return
        ui.findOpen = true
        find.visibility = View.VISIBLE
        find.focusQuery()
        back.set(backWanted())
        if (find.current().query.isNotEmpty()) onFind("searchOpen", find.current())
    }

    override fun onFind(op: String, q: EditorFind.Query) {
        if (q.query.isEmpty() && op != "searchClose") { find.setCount(0, 0, empty = true); if (op == "searchOpen") bridge.cmd("searchClose"); return }
        if ((op == "replaceNext" || op == "replaceAll") && !ui.editing) { stage.snack(getString(R.string.ed_readonly_replace)); return }
        // fix20-host (§8b): an incomplete count / refused pattern never runs Replace all (the page would replace 0)
        if (op == "replaceAll" && !find.replaceAllOk) return
        if (op == "replaceNext" && !find.replaceOneOk) return
        val before = find.matches
        bridge.search(op, q.query, q.replace, q.caseSensitive, q.regexp, q.wholeWord)
        if (op == "replaceAll" && before > 0) {
            // 1.2.15 fix72: Undo on the "Replaced N" snackbar takes the whole replace back (one page transaction) while it is
            // still the newest change on this tab (EditorBack.replaceUndoOk); otherwise the snackbar goes away.
            val arm = ReplaceArm(active.id)
            replaceArm = arm
            stage.snack(Fmt.plural(this@EditorActivity, R.plurals.ed_replaced, before, before), getString(R.string.ed_undo),
                onAction = { if (replaceArm === arm && EditorBack.replaceUndoOk(active.id == arm.tab, arm.changes, ui.editing)) bridge.cmd("undo") },
                onGone = { if (replaceArm === arm) replaceArm = null })
            arm.snack = stage.currentSnack // 1.2.16 fix74: the snackbar this Undo may take down later (only this one)
        }
    }

    /** 1.2.15 fix72: the Replace all whose Undo is still offered; [changes] = `changed` reports from that tab since. */
    private class ReplaceArm(val tab: Int) { var changes = 0; var snack: com.lulabs.consolu.ui.kit.Snack? = null }
    private var replaceArm: ReplaceArm? = null

    /** The offered Undo can no longer apply (text changed again, other tab shown): take the snackbar down now. */
    private fun dropReplaceUndo() {
        val arm = replaceArm ?: return
        replaceArm = null
        // 1.2.16 fix74 (rev-vc62 NIT-1): only the snackbar this Undo showed — a newer, unrelated one stays up
        EditorBack.undoSnackToHide(arm.snack, stage.currentSnack)?.let { stage.hideSnack(it) }
    }

    override fun onClose() { closeFind() }

    private fun closeFind() {
        val imeWasUp = imeVisible()
        ui.findOpen = false
        find.stop()
        find.visibility = View.GONE
        bridge.cmd("searchClose")
        if (ui.editing) {
            // RC16-E02: keyboard down at close (system Back's 2nd step, or ✕ with it hidden) → focus without the keyboard
            quietFocusAt = if (EditorBack.imeAfterFindClose(imeWasUp)) null else SystemClock.uptimeMillis()
            bridge.cmd("focus"); web?.requestFocus()
        } else hideIme()
        back.set(backWanted())
    }

    // ------------------------------------------------------------------------------------------------ back
    /** nav03 (WorkspaceNav): which file this editor shows, null before onCreate got that far. */
    internal val navHostId: String? get() = if (hasTab) active.session.hostId else null
    internal val navPath: String? get() = if (hasTab) active.session.path else null
    internal val navAsRoot: Boolean get() = hasTab && active.session.asRoot
    internal val navSessionId: String? get() = if (hasTab) active.session.sessionId else null

    /** tabs05: the hosts this editor has tabs for (WorkspaceNav's Editor tab finds the host's editor). */
    internal fun navHasHost(hostId: String): Boolean = hasTab && tabs.any { it.session.hostId == hostId }

    /** nav03: unsaved changes in any tab (Back to Hosts asks first). */
    internal fun hasUnsavedChanges(): Boolean = hasTab && tabs.any { it.ui.dirty }

    /** tabs05: the files with unsaved changes ([hostId] = that host's only), most recently used first. */
    internal fun navDirtyPaths(hostId: String? = null): List<String> = if (!hasTab) emptyList() else
        tabs.filter { it.ui.dirty && (hostId == null || it.session.hostId == hostId) }.sortedByDescending { it.lastUsed }.map { it.session.path }

    /** nav03: the user chose Discard on another screen's question (WorkspaceNav): close without asking again. */
    internal fun discardForNav() {
        closeTabsDecided = true // 1.2.30 C65-B (fix93): the caller kept the set without the discarded tabs; finish() must not re-keep them
        leaveTo = null // 1.2.31 C66-B (fix94): Back to Hosts goes to Hosts, never to a leave's target
        cancelDiscardWait()
        if (hasTab) for (t in ArrayList(tabs)) inTab(t) { cleanDraft() }
        if (::back.isInitialized) back.disable()
        finish()
    }

    /**
     * 1.2.31 C66-B2 (fix94, rev-vc78 NIT-1b): Back to Hosts with every editor clean (WorkspaceNav.afterEditorCheck, after
     * rememberTabsForNav) — this close goes to Hosts, so a leave's target still pending (a 「Back to Files」 waiting for the
     * keyboard save) is dropped, and so is that wait; then finish() as before.
     */
    internal fun finishForNav() {
        leaveTo = null
        cancelDiscardWait()
        finish()
    }

    private fun anyDirty(): Boolean = tabs.any { it.ui.dirty }

    private fun backWanted(): Boolean = hasTab && (active.ui.findOpen || anyDirty())

    /**
     * RC14-E06: the Back guard follows the state, not only its edges. onChanged flips it on a dirty *edge*; a recreate
     * (theme / language / uiMode) hands the new instance a dirty `ui` but a fresh, disabled BackHandle — before this,
     * the system Back then had no callback, finished the screen and dropped the changes without the question.
     * Idempotent (BackHandle.set is a no-op when unchanged); called from onCreate and every renderChrome.
     */
    private fun syncBack() {
        if (!::back.isInitialized || !hasTab || isFinishing) return
        back.set(backWanted())
    }

    /** The app bar's ←: an explicit leave (find closes first; LeaveGate hides the keyboard, then asks when dirty). */
    private fun onBackStep() {
        // 1.2.29 C64-B: say why ← did nothing (1.2.28 test phone: ← "ignored" with nothing logged — an open ⋮ sheet)
        if (stage.hasOverlay()) { Log.i(SealedWebView.LOG_TAG, "app-bar back ignored because an overlay is up: ${stage.overlayNote()}"); return }
        if (ui.findOpen) { closeFind(); return }
        leave()
    }

    /**
     * RC14-E05: the system Back (gesture / key / Esc → Back). This screen's BackHandle registers when the text turns
     * dirty — after the keyboard opened — so Android gives it the Back meant for the keyboard. Its first step is
     * therefore the keyboard's own: hide it, nothing else (before: hide + 「Discard changes?」 ≤ 450 ms later, whose
     * scrim then ate the next Review & save tap). Then find closes, then the editor leaves ([EditorBack], JVM-tested).
     */
    private fun onSystemBack() {
        when (EditorBack.step(stage.hasOverlay(), imeVisible(), imeHideAsked, ui.findOpen)) {
            // An overlay's own callback normally sits above this one; if this one got the Back anyway (registered later,
            // e.g. a guard re-armed while a sheet was up), it goes to the top overlay as its Back/Esc would.
            EditorBack.Step.NONE -> stage.topShowing()?.escape()
                ?: Log.i(SealedWebView.LOG_TAG, "back ignored because overlays are closing: ${stage.overlayNote()}") // 1.2.29 C64-B
            EditorBack.Step.HIDE_IME -> { imeHideAsked = true; hideIme() }
            EditorBack.Step.CLOSE_FIND -> closeFind()
            EditorBack.Step.LEAVE -> leave()
        }
    }

    private fun leave(to: (() -> Unit)? = null) {
        // 1.2.31 C66-B2 (fix94, rev-vc78 NIT-1a): a second tap while this screen already finishes (a double tap on 「Back to
        // Files」 / ←) does nothing — the set is kept once and Files opens once
        if (isFinishing) return
        val now = SystemClock.uptimeMillis()
        val dlg = dialogState()
        leaveTo = to // 1.2.31 C66-B (fix94): where this leave goes once it finishes (null = the screen below)
        val pendingAge = discardWaitAt?.let { now - it }
        when (LeaveGate.onLeave(false, anyDirty(), imeVisible(), dlg, pendingAge, discardReasserted)) {
            LeaveGate.Action.SNACK_SAVING -> { leaveTo = null; stage.snack(getString(R.string.cl_saving)) } // fix94: no leave
            LeaveGate.Action.FINISH -> { cancelDiscardWait(); rememberTabsForBack(); finish() }
            LeaveGate.Action.REASSERT_DIALOG -> { discardReasserted = true; discardDlg?.reassert() }
            LeaveGate.Action.SHOW_DIALOG -> { cancelDiscardWait(); hideIme(); showDiscard() }
            LeaveGate.Action.WAIT_IME -> {
                hideIme()
                discardWaitAt = now
                main.removeCallbacks(discardWait)
                main.postDelayed(discardWait, LeaveGate.TICK_MS)
            }
        }
    }

    private var discardDlg: CDialog? = null
    private var discardReasserted = false
    private var discardWaitAt: Long? = null
    /**
     * 1.2.31 C66-B (fix94, rev-vc77 NIT-3; test phone 1.2.30 row 9): where a leave goes when it finishes — set by [leave] (null =
     * the screen below; the error screen's 「Back to Files」 passes Files), run by [finish] just before the screen closes,
     * dropped when the leave question is answered with Keep editing / Back (its dialog goes away without a finish).
     */
    private var leaveTo: (() -> Unit)? = null
    private val discardWait = object : Runnable {
        override fun run() {
            val at = discardWaitAt ?: return
            val age = SystemClock.uptimeMillis() - at
            when (LeaveGate.onTick(false, anyDirty(), imeVisible(), age, dialogState(), isFinishing || isDestroyed)) {
                LeaveGate.Tick.KEEP_WAITING -> main.postDelayed(this, LeaveGate.TICK_MS)
                LeaveGate.Tick.SHOW_DIALOG -> { cancelDiscardWait(); showDiscard() }
                LeaveGate.Tick.FINISH -> { cancelDiscardWait(); rememberTabsForBack(); finish() }
                LeaveGate.Tick.DROP -> cancelDiscardWait()
            }
        }
    }

    private fun cancelDiscardWait() { discardWaitAt = null; main.removeCallbacks(discardWait) }

    private fun imeVisible(): Boolean = window.decorView.rootWindowInsets?.isVisible(WindowInsets.Type.ime()) == true

    private fun dialogState(): LeaveGate.Dialog {
        val d = discardDlg ?: return LeaveGate.Dialog.NONE
        if (!d.isShowing && d.parent == null) { discardDlg = null; discardReasserted = false; leaveTo = null; return LeaveGate.Dialog.NONE } // fix94: the question went away unanswered
        if (!d.isShowing) return LeaveGate.Dialog.STALE
        val age = SystemClock.uptimeMillis() - d.openedAt
        val up = d.parent === stage && d.isAttachedToWindow && stage.topShowing() === d &&
            (age in 0 until LeaveGate.ENTER_MS || d.looksVisible())
        return if (up) LeaveGate.Dialog.VISIBLE else LeaveGate.Dialog.STALE
    }

    private fun showDiscard() {
        discardDlg?.let { old -> discardDlg = null; old.removeNow() }
        discardReasserted = false
        val d = CDialog(stage).title(getString(R.string.cl_discard_title)).message(leaveMessage(hosts = false))
            .apply {
                action(getString(R.string.cl_keep_editing)) { leaveTo = null } // 1.2.31 fix94: the leave (and its target) is called off
                action(getString(R.string.cl_discard), primary = true, destructive = true) {
                    cancelDiscardWait(); back.disable()
                    rememberTabsForBack(dropDirty = true) // fix41 A1-21 + fix90 item 2: the set without the discarded tabs
                    for (t in ArrayList(tabs)) inTab(t) { cleanDraft() } // every tab's unsaved text goes with the editor
                    finish()
                }
            }
        d.instant = true
        d.onDismiss = { if (discardDlg === d) { discardDlg = null; discardReasserted = false; if (!isFinishing) leaveTo = null } }
        discardDlg = d
        d.show()
    }

    /**
     * tabs05 (W-10): the leave question names what would be lost — one file: 0.3's 「你對 X 的變更尚未儲存。」; more: the
     * count + the first [TabRules.LEAVE_NAMES] names, most recently used first ("3 files have unsaved changes: a, b and 1 more.").
     */
    private fun leaveMessage(hosts: Boolean): String {
        // 1.2.27 C62-B (fix90 item 1c): the names via UnsavedNames — the same formatter as the workspace's Disconnect
        // confirm (path form 「opt/a.conf」, not the chip's 「a.conf · opt」); order and count as TabRules.leaveText
        val inf = infos()
        val dirty = inf.indices.filter { inf[it].dirty }.sortedWith(compareByDescending<Int> { inf[it].lastUsed }.thenBy { it })
        val labels = UnsavedNames.shown(UnsavedNames.distinct(dirty.map { UnsavedNames.File(inf[it].hostId, inf[it].path, inf[it].hostLabel) }))
        val one = if (labels.size == 1) labels.first() else if (labels.isEmpty()) shown(baseName(session.path)) else null
        if (one != null) return if (hosts) getString(R.string.nav_leave_body, one) else getString(R.string.ed_discard_body, one)
        val list = UnsavedNames.list(labels, getString(R.string.p5e_names_sep), { first, more -> getString(R.string.p5e_names_more, first, more) },
            { a, b -> getString(R.string.fx90_names_two, a, b) }) // 1.2.27 C62-B2 (rev-vc74 NIT-3): "a and b"; one stop
        return UnsavedNames.oneStop(Fmt.plural(this@EditorActivity, if (hosts) R.plurals.p5e_leave_tabs_hosts else R.plurals.p5e_leave_tabs, labels.size, labels.size, list), list)
    }

    /** tabs05: WorkspaceNav's Back-to-Hosts question for this editor (null = nothing unsaved). */
    internal fun navLeaveMessage(): String? = if (hasUnsavedChanges()) leaveMessage(hosts = true) else null

    // ------------------------------------------------------------------------------------------------ ime
    private fun showIme() {
        val w = web ?: return
        w.requestFocus()
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.showSoftInput(w, 0)
    }

    private fun hideIme() {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.hideSoftInputFromWindow(col.windowToken, 0)
        window.insetsController?.hide(WindowInsets.Type.ime())
    }

    // ------------------------------------------------------------------------------------------------ render
    private fun render() {
        if (!::col.isInitialized || isDestroyed || !hasTab || cur !== active) return // tabs05: only the shown tab draws
        // 1.2.15 (C48-B2, rev-vc62 NIT-2): leaving edit mode takes the Replace-all Undo down, as a tab switch does
        if (EditorBack.replaceUndoStale(replaceArm?.tab, active.id, ui.editing)) dropReplaceUndo()
        renderState()
        renderChrome()
    }

    /** The card's content: the page, or a loading / failure / refusal state over it. */
    private fun renderState() {
        stateBox.removeAllViews()
        val c = st.conn
        val opened = session.isOpened
        val name = shown(baseName(session.path))
        val v: View? = when {
            ui.openError != null -> failState(ui.openError ?: "")
            opened && session.opened.decoded is Decoded.Refused && !ui.lossy -> refusalState(session.opened.decoded as Decoded.Refused)
            !opened && c?.phase == FilesHub.Phase.ENDED -> emptyState(R.drawable.ic_cl_plug, getString(R.string.ed_failed_title, name),
                endedBodyText(), retry = { reconnect() }, backToFiles = true, retryLabel = R.string.cl_reconnect) // UX S11
            !opened && c != null && c.phase == FilesHub.Phase.FAILED -> emptyState(R.drawable.ic_cl_alert, getString(R.string.ed_failed_title, name),
                c.failure ?: "", retry = { FilesHub.retry(c) }, err = true)
            // fix20-host F1: an open waiting for the reconnect shows the reconnecting words even before the hub says LOST
            !opened || !ui.inited -> busyState(when {
                !opened && (c?.phase == FilesHub.Phase.LOST || ui.openRetry.waiting) -> getString(R.string.ed_lost_opening, hostLabel, name)
                c?.phase == FilesHub.Phase.LOST -> getString(R.string.ed_lost, hostLabel)
                else -> getString(R.string.ed_opening, name)
            })
            else -> null
        }
        if (v != null) {
            stateBox.setBackgroundColor(Ui.color(this, R.color.cl_surface))
            stateBox.addView(v, Ui.flp(MATCH, MATCH))
            stateBox.visibility = View.VISIBLE
            stateBox.bringToFront()
        } else stateBox.visibility = View.GONE
    }

    private fun busyState(msg: String): View {
        val box = Ui.vbox(this).apply { gravity = Gravity.CENTER }
        box.addView(spinner(this, 28), lp(dp(this, 28), dp(this, 28)))
        box.addView(Ui.text(this, msg, Type.BODY_SM, R.color.cl_muted).apply { gravity = Gravity.CENTER }, lp(MATCH, WRAP).m(this, 24, 14, 24, 0))
        box.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        return box
    }

    private fun emptyState(icon: Int, title: String, body: String?, retry: (() -> Unit)? = null, backToFiles: Boolean = false, err: Boolean = false,
                           retryLabel: Int = R.string.cl_retry, openAsRoot: (() -> Unit)? = null): View {
        val es = EmptyState(this).set(icon, title, body, if (err) R.color.cl_err else R.color.cl_muted, if (err) R.color.cl_err_soft else R.color.cl_surface2)
        // fix20-host (RC18-E05): "Open as root" leads (the likely way through); Try again becomes the neutral one.
        if (openAsRoot != null) es.action(Controls.primary(this, getString(R.string.ed_open_as_root), R.drawable.ic_fl_root) { ui.openError = null; openAsRoot() })
        if (retry != null) es.action((if (openAsRoot != null) Controls.ghost(this, getString(retryLabel)) { ui.openError = null; retry() }
            else Controls.primary(this, getString(retryLabel)) { ui.openError = null; retry() }))
        // nav03: Files itself (REORDER_TO_FRONT), not whatever screen is below — the editor may have come from the terminal.
        // 1.2.31 C66-B (fix94, rev-vc77 NIT-3): through leave() like ← — another tab's unsaved text gets the question (it
        // finished without one, so up to ~5 s of typing could be lost); clean tabs still go straight to Files.
        if (backToFiles) es.action(Controls.ghost(this, getString(R.string.ed_back_to_files)) {
            val sid = session.sessionId; val path = session.path
            leave(to = { FilesEntry.open(this, sid, path) })
        })
        val sc = ScrollView(this).apply { isFillViewport = true }
        val fr = FrameLayout(this)
        fr.addView(es, Ui.flp(MATCH, WRAP, Gravity.CENTER))
        sc.addView(fr)
        return sc
    }

    private fun failState(msg: String): View = emptyState(R.drawable.ic_cl_alert, getString(R.string.ed_failed_title, shown(baseName(session.path))), msg,
        retry = { ui.openError = null; ui.rootOffer = false; ui.renderLosses = 0; pageLosses = 0; ui.openRetry.reset()
            // 1.2.18 C52-B (rev-vc64 NIT-3): the banner shows no Try again of its own beside this page now
            // (EditorBannerRules.Pick.FAILED_NO_BUTTON), so this one also retries a FAILED connection
            if (session.isOpened) { st.conn?.let { c -> if (c.phase == FilesHub.Phase.FAILED) FilesHub.retry(c) }; newWeb(); render() }
            else st.conn?.let { c -> FilesHub.retry(c); startOpen() } },
        backToFiles = true, err = true,
        openAsRoot = if (ui.rootOffer && !session.isOpened) ({ openAsRootNow() }) else null)

    /**
     * fix20-host (RC18-E05): the failed login-user open goes again through the root channel (startOpen opens it first,
     * `sudo -n sftp-server`); the file's Recent entry then remembers root. A root channel that won't open says so
     * (ed_root_failed) with Try again / Back to Files, as for a Files "Browse as root" file.
     */
    private fun openAsRootNow() {
        if (isDestroyed || st.closed || session.isOpened) return
        Log.i(SealedWebView.LOG_TAG, "open: as root after permission denied")
        ui.openError = null; ui.rootOffer = false
        session.asRoot = true
        // 1.2.45 C80-B (F2): Open as root is the user's open (a tap on the failure screen, or openFile's root upgrade) —
        // its landing open stamps Recent "now" even on a restored tab
        cur.restored = RecentRules.restoredAfterUserOpen(cur.restored, opened = false)
        intent.putExtra(EditorLauncher.EXTRA_ROOT, true) // a recreate (theme / language) keeps the root mode
        startOpen()
    }

    private fun refusalState(d: Decoded.Refused): View {
        val body = when (d.reason) {
            Refusal.BINARY -> getString(R.string.ed_ref_binary)
            Refusal.NOT_UTF8 -> getString(R.string.ed_ref_utf8)
            Refusal.TOO_BIG -> getString(R.string.ed_ref_big, Fmt.size(this, session.opened.entry.size))
        }
        return emptyState(R.drawable.ic_cl_alert, getString(R.string.ed_ref_title), body, backToFiles = true)
    }

    /** App bar, chips, banner, keys, bottom bar. Cheap; runs on every change event. */
    private fun renderChrome() {
        if (!::col.isInitialized || isDestroyed || !hasTab || cur !== active) return // tabs05: only the shown tab draws
        val opened = session.isOpened
        val editable = opened && session.opened.editable && !ui.lossy
        val c = st.conn
        val live = c?.isOpen == true

        // tabs05: the title follows the shown tab
        val nm = shown(baseName(session.path))
        if (nameV.text?.toString() != nm) nameV.text = nm
        val dn = shown(dirName(session.path))
        if (pathV.text?.toString() != dn) pathV.text = dn
        renderStrip()
        nameV.setCompoundDrawablesRelative(null, null, if (ui.dirty) dot else null, null)
        // ed10 O2 / kit10 lint L3: kit10's A11y.join (cl_a11y_join: EN ", ", zh 「，」), not a hard-coded ", "
        // P-2 (ed10): the title says its state — "nginx.conf, Modified" / "nginx.conf, Read-only" (zh joins with 「，」); the
        // full name is always the label's first part, so the middle-ellipsized text never hides it from TalkBack
        val roState = opened && (editable || ui.lossy) && !ui.editing
        nameV.contentDescription = if (ui.dirty || roState) com.lulabs.consolu.ui.common.A11y.join(this, nameV.text,
            if (ui.dirty) getString(R.string.ed_modified) else null, if (roState) getString(R.string.ed_readonly) else null) else null
        undoBtn.isEnabled = ui.editing && ui.canUndo
        undoBtn.alpha = if (undoBtn.isEnabled) 1f else 0.38f
        undoBtn.visibility = if (editable && ui.editing) View.VISIBLE else View.GONE // read-only: more room for the name
        val redoWanted = editable && ui.editing && ui.canRedo // UX S3
        // UX S1: the save bar below hides when cramped with the keyboard up — keep Review & save reachable in the bar
        val compactSave = opened && editable && ui.editing && ui.dirty && imeUp && cramped()
        saveBtn.visibility = if (compactSave) View.VISIBLE else View.GONE
        // fix18 (RC17-E04): the file name keeps ≥ EditorBar.MIN_TITLE_DP (96 dp) — Search, then Redo, move into ⋮ when
        // the bar is short (360 dp with Undo + Redo + ✓ + Search + ⋮ left the name 54 dp: 「ap…f」).
        val shown = LinkedHashSet<String>()
        if (undoBtn.visibility == View.VISIBLE) shown += "undo"
        if (redoWanted) shown += "redo"
        if (compactSave) shown += "save"
        shown += "search"; shown += "more"
        barMoved = EditorBar.overflow(barDp(), shown, Ui.fontScale(this)) // ed10 P-1: min title grows with Text size
        redoBtn.visibility = if (redoWanted && "redo" !in barMoved) View.VISIBLE else View.GONE
        searchBtn.visibility = if ("search" in barMoved) View.GONE else View.VISIBLE
        if (compactSave) {
            saveBtn.isEnabled = live
            saveBtn.alpha = if (live) 1f else 0.38f
            val n = Fmt.plural(this@EditorActivity, R.plurals.ed_changes, ui.changes.coerceAtLeast(1), ui.changes.coerceAtLeast(1))
            saveBtn.contentDescription = getString(R.string.ed_review_save_cd, getString(R.string.ed_review_save), n)
            saveBtn.tooltipText = saveBtn.contentDescription
        }
        searchBtn.isEnabled = ui.pageReady
        searchBtn.alpha = if (ui.pageReady) 1f else 0.38f
        find.setEditable(editable && ui.editing) // UX N6 / RC14-E06: no Replace while read-only
        syncBack()

        // chips
        chips.removeAllViews()
        if (opened && (editable || ui.lossy)) {
            if (ui.editing) chips.addView(chip(getString(R.string.ed_editing), R.drawable.ic_cl_pencil, accent = true))
            else chips.addView(chip(getString(R.string.ed_readonly), R.drawable.ic_cl_eye, accent = false))
            chips.addView(chip(session.langLabel.ifEmpty { getString(R.string.ed_plain_text) }, 0, false))
            val sudo = editable && (session.asRoot || session.opened.viaRoot || ui.rootNeeded)
            if (sudo) chips.addView(chip(getString(R.string.ed_sudo_chip), R.drawable.ic_cl_lock, false))
        }
        chips.visibility = if (chips.childCount > 0) View.VISIBLE else View.GONE

        // banner: connection first, then the D-11 / lossy reason
        val draftBanner = if (editable) ui.drafts.banner(unsaved(), session.opened.sha256) else DraftBanner.HIDDEN
        // 1.2.18 C52-B: the choice is EditorBannerRules.pick (same order as before, pinned on the JVM by Fix80Test `banner`);
        // each pick maps to one showBanner call with a NAMED onAction (fix77). rev-vc64 NIT-3: FAILED while the failure page
        // (with its own Try again) is up keeps the reason without a second Try again.
        val conn = when {
            c == null -> EditorBannerRules.Conn.NONE
            c.phase == FilesHub.Phase.LOST -> EditorBannerRules.Conn.LOST
            c.phase == FilesHub.Phase.ENDED -> EditorBannerRules.Conn.ENDED
            c.phase == FilesHub.Phase.FAILED -> EditorBannerRules.Conn.FAILED
            else -> EditorBannerRules.Conn.OTHER
        }
        val pick = EditorBannerRules.pick(EditorBannerRules.In(opened = opened, conn = conn, inited = ui.inited, editable = editable,
            editing = ui.editing, drift = ui.drift != null, draft = draftBanner != DraftBanner.HIDDEN, lossy = ui.lossy,
            writeBlock = ui.writeBlock != null, openError = ui.openError != null))
        val endedText = getString(if (EditorBack.endedWithChanges(ui.dirty, ui.mirror != null)) R.string.ed_ended else R.string.ed_ended_clean, hostLabel)
        // 1.2.19 C53-B (scope e): after a Reconnect tap — busy until the new connection opens, else the reason it ended
        val connOpen = c != null && c.phase == FilesHub.Phase.OPEN
        ui.reconnectAsked = ReconnectFeedback.keepAsked(ui.reconnectAsked, connOpen)
        val fb = if (opened && ReconnectFeedback.replaces(pick)) ReconnectFeedback.show(ui.reconnectAsked, connOpen, conn) else ReconnectFeedback.Show.NONE
        if (fb == ReconnectFeedback.Show.BUSY) showBanner(getString(R.string.ed_lost, hostLabel), busy = true)
        else if (fb == ReconnectFeedback.Show.FAILED) {
            val why = reconnectReason()
            // 1.2.25 C60-B (fix88 item 4, phone report 1.2.24 NIT 3): 「Your changes are still here.」 only with real
            // unsaved changes (as the ended banner above); a clean tab gets the plain wording
            val text = when (EditLines.reconnectFailed(EditorBack.endedWithChanges(ui.dirty, ui.mirror != null), why != null)) {
                EditLines.ReconnectFailed.CHANGES_REASON -> getString(R.string.ed_reconnect_failed, hostLabel, why)
                EditLines.ReconnectFailed.CHANGES_PLAIN -> getString(R.string.ed_reconnect_failed_plain, hostLabel)
                EditLines.ReconnectFailed.CLEAN_REASON -> getString(R.string.ed_reconnect_failed_clean, hostLabel, why)
                EditLines.ReconnectFailed.CLEAN_PLAIN -> getString(R.string.fx88_reconnect_failed_plain_clean, hostLabel)
            }
            if (ui.inited) showBanner(text, icon = R.drawable.ic_cl_alert, action = getString(R.string.cl_reconnect), onAction = { reconnect() },
                alt = getString(R.string.ed_copy_all), onAlt = { copyAll() })
            else showBanner(text, icon = R.drawable.ic_cl_alert, action = getString(R.string.cl_reconnect), onAction = { reconnect() })
        } else when (pick) {
            EditorBannerRules.Pick.LOST -> showBanner(getString(R.string.ed_lost, hostLabel), busy = true)
            // UX S11: Reconnect (primary) opens a new session to this host and re-attaches this editor with its text;
            // Copy all stays as the secondary way out. fix20-host (RC19-P05): a clean file gets the no-changes wording.
            EditorBannerRules.Pick.ENDED -> showBanner(endedText, icon = R.drawable.ic_cl_plug,
                action = getString(R.string.cl_reconnect), onAction = { reconnect() },
                alt = getString(R.string.ed_copy_all), onAlt = { copyAll() })
            EditorBannerRules.Pick.ENDED_NOT_READY -> showBanner(endedText, icon = R.drawable.ic_cl_plug,
                action = getString(R.string.cl_reconnect), onAction = { reconnect() }) // 1.2.17 fix77 audit: was a trailing lambda (→ onTop; button hidden)
            // 1.2.17 fix77 audit: named onAction (a trailing lambda bound to onTop and hid Retry)
            EditorBannerRules.Pick.FAILED -> if (c != null) showBanner(c.failure ?: getString(R.string.ed_not_connected), icon = R.drawable.ic_cl_alert,
                action = getString(R.string.cl_retry), onAction = { FilesHub.retry(c) })
            EditorBannerRules.Pick.FAILED_NO_BUTTON -> showBanner(c?.failure ?: getString(R.string.ed_not_connected), icon = R.drawable.ic_cl_alert)
            // 1.2.16 fix75: changed on the server while this tab was away — inform only (Keep mine / Compare / Reload)
            EditorBannerRules.Pick.DRIFT -> showDriftBanner(ui.drift!!)
            // UX S12: changes kept from an earlier visit. Same file as then → Restore; changed on the server → Copy only.
            // drafts03: Restore only over clean text (unsaved edits → Copy all / Discard); unreadable now → Try again.
            EditorBannerRules.Pick.DRAFT -> {
                val at = ui.drafts.offer?.let { draftTime(it.savedAt) } ?: ""
                when (draftBanner) {
                    DraftBanner.RESTORE -> showBanner(getString(R.string.ed_draft_found, at), icon = R.drawable.ic_cl_history,
                        action = getString(R.string.ed_draft_restore), onAction = { restoreDraft() },
                        alt = getString(R.string.cl_discard), onAlt = { discardDraft() })
                    DraftBanner.STALE -> showBanner(getString(R.string.ed_draft_stale, at), icon = R.drawable.ic_cl_history,
                        action = getString(R.string.ed_copy_all), onAction = { copyDraft() },
                        alt = getString(R.string.cl_discard), onAlt = { discardDraft() })
                    DraftBanner.WAITING -> showBanner(getString(R.string.ed_draft_waiting, at), icon = R.drawable.ic_cl_history,
                        action = getString(R.string.ed_copy_all), onAction = { copyDraft() },
                        alt = getString(R.string.cl_discard), onAlt = { discardDraft() })
                    else -> showBanner(getString(R.string.ed_draft_unavailable), icon = R.drawable.ic_cl_history,
                        action = getString(R.string.cl_retry), onAction = { retryDraft() },
                        alt = getString(R.string.cl_discard), onAlt = { discardDraft() })
                }
            }
            EditorBannerRules.Pick.LOSSY -> showBanner(getString(R.string.ed_ref_utf8), icon = R.drawable.ic_cl_alert)
            // UX N10: the no-sudo reason gets a next step — a shell in this folder (sudo -e / fix permissions there)
            // 1.2.23 C57-B2 (rev-vc70 SHOULD-1): the sudo check got no answer → Try again asks again instead
            EditorBannerRules.Pick.WRITE_BLOCK -> if (ui.sudoNoAnswer) showBanner(ui.writeBlock ?: "", icon = R.drawable.ic_cl_lock,
                action = getString(R.string.cl_retry), onAction = { retrySudoCheck() })
            else showBanner(ui.writeBlock ?: "", icon = R.drawable.ic_cl_lock,
                // 1.2.17 fix77 audit: named onAction (a trailing lambda bound to onTop and hid Terminal here)
                action = getString(R.string.ed_terminal_here), onAction = { WorkspaceEntry.openTerminalAt(this, session.sessionId, dirName(session.path)) })
            // 1.2.24 C59-B (fix87 item 2): Try again's re-check is running
            // 1.2.25 C60-B (fix88 item 3): the first check's 「Checking sudo…」 only once it runs long (EditLines.sudoBanner)
            EditorBannerRules.Pick.NONE -> when (EditLines.sudoBanner(ui.sudoChecking, ui.sudoFirst, ui.sudoSlow, opened, ui.editing)) {
                EditLines.SudoBanner.AGAIN -> showBanner(getString(R.string.ed_sudo_checking), busy = true)
                EditLines.SudoBanner.FIRST -> showBanner(getString(R.string.fl_root_checking), busy = true)
                EditLines.SudoBanner.NONE -> banner.visibility = View.GONE
            }
        }

        // keys: editing + page up (fix18: applySpace below decides, the find field's caret hides them)
        val keysWanted = ui.editing && ui.inited && imeUp

        // bottom bar
        bottom.removeAllViews()
        val showBottom = opened && editable && ui.inited && !(ui.editing && imeUp && cramped())
        if (showBottom) {
            bottom.visibility = View.VISIBLE
            if (!ui.editing) {
                // 1.2.24 C59-B (fix87 item 2): hidden while a write block shows or the sudo re-check runs
                val eb = EditLines.editButton(ui.writeBlock != null, ui.sudoChecking, ui.accessKnown, live)
                if (eb != EditLines.EditButton.HIDDEN) {
                    val b = Controls.primary(this, getString(R.string.ed_edit), R.drawable.ic_cl_pencil) { beginEdit() }
                    b.isEnabled = eb == EditLines.EditButton.ENABLED
                    b.alpha = if (b.isEnabled) 1f else 0.5f
                    bottom.addView(b, Ui.flp(MATCH, WRAP).m(this, 14, 6, 14, 10))
                } else bottom.visibility = View.GONE
            } else bottom.addView(saveBar(live), Ui.flp(MATCH, WRAP))
        } else bottom.visibility = View.GONE
        bottom.background = if (bottom.visibility == View.VISIBLE && ui.editing) topLine() else null
        applySpace(keysWanted)
    }

    /** fix18 (RC17-E04): the app bar's width in dp (before its first layout: the screen's). */
    private fun barDp(): Float {
        val w = if (::appBar.isInitialized) appBar.width else 0
        return if (w > 0) w / resources.displayMetrics.density else resources.configuration.screenWidthDp.toFloat()
    }

    /**
     * fix18 (RC17-E02): find open with the keyboard up — the key row hides while the caret is in a find field (it types
     * into the document), then the chips row and the find toggle row give way while the code card would show fewer
     * than 3 whole rows ([EditorSpace], JVM-tested). Everything is back once the keyboard is down / the caret is in the
     * text. Heights are measured (font scale, wrapping chips, banner), so a roomy phone (393 × 870) only gains the key
     * row's 50 dp.
     */
    private fun applySpace(keysWanted: Boolean) {
        val d = resources.displayMetrics.density
        val colH = col.height - col.paddingTop - col.paddingBottom
        val w = col.width - col.paddingLeft - col.paddingRight
        val hasChips = chips.childCount > 0
        val plan = if (colH <= 0 || w <= 0 || !ui.findOpen || !imeUp || find.visibility != View.VISIBLE) null else {
            fun h(v: View): Int {
                val p = v.layoutParams as? ViewGroup.MarginLayoutParams
                val m = (p?.topMargin ?: 0) + (p?.bottomMargin ?: 0)
                val lh = p?.height ?: 0
                if (lh > 0) return lh + m
                val vw = (w - (p?.leftMargin ?: 0) - (p?.rightMargin ?: 0)).coerceAtLeast(0)
                v.measure(View.MeasureSpec.makeMeasureSpec(vw, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
                return v.measuredHeight + m
            }
            val parts = find.measureParts(w)
            val cardLp = card.layoutParams as? ViewGroup.MarginLayoutParams
            val fixed = h(appBar) + parts[0] +
                (if (stripRow.visibility == View.VISIBLE) h(stripRow) else 0) +
                (if (banner.visibility == View.VISIBLE) h(banner) else 0) +
                (if (bottom.visibility == View.VISIBLE) h(bottom) else 0) +
                (cardLp?.topMargin ?: 0) + (cardLp?.bottomMargin ?: 0)
            EditorSpace.plan(colH / d, fixed / d, h(keys) / d, (if (hasChips) h(chips) else 0) / d, parts[1] / d,
                EditorSpace.minCardDp(fontPx()), findOpen = true, imeUp = true, findFocused = find.fieldFocused(), keysWanted = keysWanted)
        }
        keys.visibility = if (plan?.keys ?: keysWanted) View.VISIBLE else View.GONE
        chips.visibility = if (hasChips && plan?.chips != false) View.VISIBLE else View.GONE
        find.setTogglesShown(plan?.toggles ?: true)
    }

    /** Height left for the code with the keyboard up is small (landscape, small phones): hide the save bar then. */
    private fun cramped(): Boolean {
        val h = col.height - col.paddingTop - col.paddingBottom
        return h in 1 until dp(this, 420)
    }

    /**
     * 1.2.31 C66-B (fix94, test phone 1.2.30 row 3): the stage's snackbars sit above the bottom bar (Edit / the save bar with
     * 「Review & save」) and the key row while those show — the Trim snack's Undo covered Review & save.
     */
    private fun updateSnackLift() {
        if (!::bottom.isInitialized || !::keys.isInitialized) return
        val lift = EditorSnack.lift(bottom.visibility == View.VISIBLE, bottom.height, keys.visibility == View.VISIBLE, keys.height + dp(this, 2))
        if (stage.snackLiftPx != lift) stage.snackLiftPx = lift
    }

    private fun saveBar(live: Boolean): View {
        // ed10 (1.0, P-1): large Text size on a narrow screen → status on top, the button full width under it
        val stack = EditorBar.stackSaveBar(barDp(), Ui.fontScale(this))
        val row = if (stack) Ui.vbox(this) else Ui.hbox(this).apply { gravity = Gravity.CENTER_VERTICAL }
        Ui.pad(row, 20, 8, 14, 8)
        row.minimumHeight = dp(this, 62)
        val t = TextView(this).apply {
            Type.apply(this, Type.Style(13.5f, 400))
            setTextColor(Ui.color(this@EditorActivity, R.color.cl_muted))
            maxLines = 2; ellipsize = TextUtils.TruncateAt.END
            text = changesText()
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        if (stack) { t.maxLines = 3; row.addView(t, lp(MATCH, WRAP).m(this, 0, 0, 0, 6)) }
        else row.addView(t, lp(0, WRAP, 1f).m(this, 0, 0, 10, 0))
        val b = Controls.primary(this, getString(R.string.ed_review_save), R.drawable.ic_cl_eye) { review() }
        b.minHeight = dp(this, 48); b.minWidth = 0 // mock 46 dp; 48 = the kit's touch minimum
        Ui.pad(b, 16, 0, 18, 0)
        b.maxLines = 1
        b.isEnabled = ui.dirty && live
        b.alpha = if (b.isEnabled) 1f else 0.5f
        if (stack) { b.ellipsize = TextUtils.TruncateAt.END; row.addView(b, lp(MATCH, WRAP)) } else row.addView(b, lp(WRAP, WRAP))
        return row
    }

    private fun changesText(): CharSequence {
        if (!ui.dirty || ui.changes <= 0) return getString(R.string.ed_no_changes)
        val n0 = Fmt.plural(this@EditorActivity, R.plurals.ed_changes, ui.changes, ui.changes)
        // 1.2.23 C57-B (scope c): "2 changes (3 lines)" when the change blocks hold more lines than there are blocks
        val k = EditLines.linesShown(ui.changes, ui.changedLines)
        val n = if (k > 0) getString(R.string.ed_changes_lines, n0, Fmt.plural(this@EditorActivity, R.plurals.ed_changed_lines, k, k)) else n0
        val lines = when {
            ui.firstLine <= 0 -> null
            ui.lastLine <= ui.firstLine -> getString(R.string.ed_line_one, ui.firstLine)
            else -> getString(R.string.ed_line_range, ui.firstLine, ui.lastLine)
        }
        val sb = android.text.SpannableStringBuilder()
        sb.append(n)
        sb.setSpan(android.text.style.StyleSpan(android.graphics.Typeface.BOLD), 0, n.length, 0)
        sb.setSpan(android.text.style.ForegroundColorSpan(Ui.color(this, R.color.cl_text)), 0, n.length, 0)
        if (lines != null) sb.append(getString(R.string.cl_sep)).append(lines)
        return sb
    }

    private fun topLine(): android.graphics.drawable.Drawable {
        val line = android.graphics.drawable.GradientDrawable().apply { setColor(Ui.color(this@EditorActivity, R.color.cl_line)) }
        val fill = android.graphics.drawable.GradientDrawable().apply { setColor(Ui.color(this@EditorActivity, R.color.cl_bg)) }
        return android.graphics.drawable.LayerDrawable(arrayOf(line, fill)).apply { setLayerInset(1, 0, dp(this@EditorActivity, 1), 0, 0) }
    }

    private fun chip(text: String, icon: Int, accent: Boolean): TextView = TextView(this).apply {
        this.text = text
        Type.apply(this, Type.Style(13f, if (accent) 600 else 500))
        setTextColor(Ui.color(this@EditorActivity, if (accent) R.color.cl_on_accent else R.color.cl_muted))
        gravity = Gravity.CENTER_VERTICAL
        maxLines = 1
        minHeight = dp(this@EditorActivity, 32)
        Ui.pad(this, 12, 0, 12, 0)
        background = Ui.round(this@EditorActivity, Ui.color(this@EditorActivity, if (accent) R.color.cl_accent else R.color.cl_surface2), 16f)
        if (icon != 0) {
            val d = Ui.icon(this@EditorActivity, icon, if (accent) R.color.cl_on_accent else R.color.cl_muted)
            val sz = dp(this@EditorActivity, 14); d.setBounds(0, 0, sz, sz)
            setCompoundDrawablesRelative(d, null, null, null); compoundDrawablePadding = dp(this@EditorActivity, 6)
        }
        layoutParams = lp(WRAP, WRAP).m(this@EditorActivity, 0, 0, 8, 0)
    }

    // ------------------------------------------------------------------------------------------------ 1.2.16 fix75
    /**
     * The shown tab came back (screen re-shown, tab shown again): one lstat of its file (ServerDrift.Gate: one in flight,
     * ≤ 1 per 15 s per tab). Changed since the baseline → the banner; errors say nothing (the connection banner covers
     * drops). Never reads or writes the file.
     */
    private fun checkServerDrift() {
        if (!hasTab || isDestroyed) return
        val t = active
        inTab(t) {
            val base = if (session.isOpened) session.opened else return@inTab
            val live = st.conn?.isOpen == true
            if (!ServerDrift.eligible(true, base.editable && !ui.lossy && ui.inited, live, ui.opening || stage.hasOverlay())) return@inTab
            if (!driftGate.begin(t.id, SystemClock.uptimeMillis())) return@inTab
            // rev-vc63 SHOULD-1: the background work uses this tab's session, captured here on the main thread (the
            // `session` getter follows `cur`, which another tab's answer may hold while the stat runs) — as SaveFlow does
            val s = session
            s.io({
                val now = s.engine.peek(base)
                // 1.2.17 fix78d (rev-vc63 NIT-6): an unknown baseline time (the save's VERIFY stat failed) is settled by the
                // bytes — the same bytes re-baseline silently on the stat they came with, never a false "Changed"
                val read = if (ServerDrift.needsBytes(base.entry, now)) s.engine.readNow(base) else null
                val same = read != null && TextCodec.sha256(read.second) == base.sha256
                Pair(if (same) read!!.first else now, same)
            }) { r ->
                driftGate.end(t.id)
                if (isDestroyed || !session.isOpened || session.opened !== base || r.isFailure) return@io // saved / reloaded meanwhile
                val (now, same) = r.getOrNull() ?: return@io
                val kind = ServerDrift.settle(base.entry, now, same)
                if (same && now != null) // fix78d: the baseline takes the new stat (bytes / sha unchanged — Save's check unaffected)
                    session.opened = Opened(base.path, base.realPath, now, base.bytes, base.sha256, base.decoded, base.viaRoot, base.ownerIsLoginUser)
                val stamp = ServerDrift.stamp(kind, now)
                val was = ui.drift
                ui.drift = if (ServerDrift.show(stamp, ui.driftKept)) stamp else null
                if (ui.drift != was && cur === active) renderChrome()
            }
        }
    }

    private fun showDriftBanner(d: ServerDrift.Stamp) {
        val acts = ServerDrift.actions(d.kind)
        // 1.2.25 C60-B (fix88 item 9): Read-only with nothing unsaved — 「Not now」 instead of 「Keep mine」, and a removed /
        // not-a-file path says the copy shown is the one opened (no 「Your text is still here.」: there is no text of yours)
        val notNow = ServerDrift.keepLabelIsNotNow(ui.editing, ui.dirty)
        val keepLabel = getString(if (notNow) R.string.cl_not_now else R.string.ed_drift_keep)
        val text = getString(when (d.kind) {
            ServerDrift.Kind.REMOVED -> if (notNow) R.string.fx88_view_removed else R.string.ed_drift_removed
            ServerDrift.Kind.NOT_A_FILE -> if (notNow) R.string.fx88_view_notfile else R.string.ed_drift_notfile
            else -> R.string.ed_drift_changed
        })
        // 1.2.24 C59-B (fix87 item 4): Read-only with no unsaved text → Reload first (nothing local to lose), Keep mine second
        if (ServerDrift.Action.RELOAD in acts && ServerDrift.reloadFirst(ui.editing, ui.dirty))
            showBanner(text, icon = R.drawable.ic_cl_alert,
                action = getString(R.string.ed_drift_reload), onAction = { reloadDrift() },
                alt = keepLabel, onAlt = { keepMineDrift() })
        else if (ServerDrift.Action.RELOAD in acts && ServerDrift.Action.COMPARE in acts)
            showBanner(text, icon = R.drawable.ic_cl_alert,
                action = getString(R.string.ed_drift_reload), onAction = { reloadDrift() },
                alt = getString(R.string.ed_drift_compare), onAlt = { compareDrift() },
                top = getString(R.string.ed_drift_keep), onTop = { keepMineDrift() })
        // 1.2.17 fix77: named — a trailing lambda binds to the LAST function parameter (onTop), which hid Keep mine
        else if (notNow) showBanner(text, icon = R.drawable.ic_cl_alert, action = keepLabel, onAction = { keepMineDrift() })
        else showBanner(text, icon = R.drawable.ic_cl_alert, action = getString(R.string.ed_drift_keep), onAction = { keepMineDrift() })
    }

    /** Keep mine: nothing is written; this server state isn't raised again (Save still checks and asks). */
    private fun keepMineDrift() {
        ui.driftKept = ui.drift; ui.drift = null
        renderChrome()
    }

    /** Compare: the save conflict's two-tab diff (opened → server, server → yours). Same text (only touched) → quiet. */
    private fun compareDrift() {
        val t = cur
        val s = session // rev-vc63 SHOULD-1: captured on the main thread for the background read
        val base = s.opened
        val mine = base.text ?: return
        s.io({ s.engine.readNow(base)?.let { (e, b) -> Triple(e, b, (TextCodec.decode(b) as? Decoded.Text)?.text) } }) { r ->
            if (isDestroyed || session.opened !== base) return@io
            // rev-vc63 NIT-3: a failed read (network, permission) says why, not "binary / not UTF-8 / over 1 MiB"
            if (r.isFailure) { stage.snack(errText(r.exceptionOrNull())); return@io }
            val v = r.getOrNull()
            val theirs = v?.third
            if (v == null || theirs == null) { stage.snack(getString(R.string.ed_sv_conflict_cant_show)); return@io }
            if (TextCodec.sha256(v.second) == base.sha256) {
                // only the time changed: the baseline takes the new stat, the banner goes
                session.opened = Opened(base.path, base.realPath, v.first, base.bytes, base.sha256, base.decoded, base.viaRoot, base.ownerIsLoginUser)
                ui.drift = null; ui.driftKept = null
                renderChrome()
                // 1.2.17 fix78a (rev-vc63b NIT-1): the snack only over its own tab (switched away during the read → quiet)
                if (t === active) stage.snack(getString(R.string.ed_drift_same))
                return@io
            }
            // rev-vc63 NIT-4: the page is shared — "yours" is read only while this tab is still the shown one
            if (cur !== active) return@io
            bridge.getText { now -> inTab(t) { if (!isDestroyed && t === active) SaveFlow.conflictView(session, mine, theirs, now ?: ui.mirror ?: mine) } }
        }
    }

    /** Reload: the server's version becomes the baseline; unsaved edits ask first (the conflict sheet's confirm). */
    private fun reloadDrift() {
        val t = cur
        val go = {
            inTab(t) {
                val path = session.path; val root = session.opened.viaRoot
                val s = session // rev-vc63 SHOULD-1: captured on the main thread for the background open
                s.io({ s.engine.open(path, root) }) { r ->
                    r.onSuccess { o -> session.onBaseline(o); stage.snack(getString(R.string.ed_sv_reloaded_file)) }
                        .onFailure { stage.snack(getString(R.string.ed_sv_reopen_failed)) }
                }
            }
        }
        if (ServerDrift.reloadNeedsConfirm(ui.dirty))
            CDialog.confirm(stage, getString(R.string.ed_sv_conflict_reload_confirm), getString(R.string.ed_sv_conflict_reload_confirm_body),
                getString(R.string.ed_sv_conflict_reload_yes), destructive = true) { go() }
        else go()
    }

    private fun showBanner(text: String, busy: Boolean = false, icon: Int = 0, action: String? = null, onAction: (() -> Unit)? = null,
                           alt: String? = null, onAlt: (() -> Unit)? = null, top: String? = null, onTop: (() -> Unit)? = null) {
        banner.visibility = View.VISIBLE
        bannerSpin.visibility = if (busy) View.VISIBLE else View.GONE
        bannerIcon.visibility = if (!busy && icon != 0) View.VISIBLE else View.GONE
        if (icon != 0) bannerIcon.setImageDrawable(Ui.icon(this, icon, R.color.cl_muted))
        bannerText.text = text
        val two = action != null && onAction != null && alt != null && onAlt != null
        // the row-1 button: Keep mine beside a two-button row (fix75), else the single action
        val topLabel: String? = if (two) top?.takeIf { onTop != null } else if (action != null && onAction != null) action else null
        val topClick: (() -> Unit)? = if (two) onTop else onAction
        // 1.2.18 C52-B (BannerFit): at a large text size on a narrow phone the row-1 button moves down to row 2 rather than
        // squeeze the text into broken words, and row 2 stacks when its buttons don't fit side by side
        val fit = bannerPlace(text, busy || icon != 0, topLabel, if (two) listOf(alt ?: "", action ?: "") else emptyList())
        bannerTop2.visibility = View.GONE
        if (topLabel != null && topClick != null && fit.topOnRow1) {
            bannerAction.visibility = View.VISIBLE
            bannerAction.text = topLabel
            bannerAction.setOnClickListener { topClick() }
        } else bannerAction.visibility = View.GONE
        if (topLabel != null && topClick != null && !fit.topOnRow1) {
            bannerTop2.visibility = View.VISIBLE
            bannerTop2.text = topLabel
            bannerTop2.setOnClickListener { topClick() }
        }
        if (two) {
            // UX S11: [alt] [primary] on a row of their own (the text keeps the full width on a 360 dp phone)
            // 1.2.16 fix75: [top] (Keep mine) stays beside the text when it fits (bannerAction.text = top above)
            bannerAlt.visibility = View.VISIBLE; bannerMain.visibility = View.VISIBLE
            bannerAlt.text = alt; bannerAlt.setOnClickListener { onAlt?.invoke() }
            bannerMain.text = action; bannerMain.setOnClickListener { onAction?.invoke() }
        } else {
            bannerAlt.visibility = View.GONE; bannerMain.visibility = View.GONE
        }
        bannerRow2.visibility = if (two || bannerTop2.visibility == View.VISIBLE) View.VISIBLE else View.GONE
        bannerRow2.orientation = if (fit.row2Stacked) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
    }

    /** 1.2.18 C52-B: [BannerFit.place] with this phone's widths (the TextViews' own paints, i.e. the user's text size). */
    private fun bannerPlace(text: String, lead: Boolean, top: String?, row2: List<String>): BannerFit.Place {
        val parentW = (banner.parent as? View)?.width ?: 0
        val outer = if (parentW > 0) parentW else resources.displayMetrics.widthPixels
        val avail = (outer - dp(this, 10 + 10) - banner.paddingLeft - banner.paddingRight).toFloat()
        fun btn(tv: TextView, s: String): Float =
            maxOf(tv.paint.measureText(s) + tv.paddingLeft + tv.paddingRight, tv.minWidth.toFloat())
        val widest = BannerFit.pieces(text).maxOfOrNull { bannerText.paint.measureText(it) } ?: 0f
        val leadPx = if (lead) dp(this, 18 + 10).toFloat() else 0f
        return BannerFit.place(avail, leadPx, widest, if (top != null) btn(bannerAction, top) else 0f, row2.map { btn(bannerMain, it) })
    }

    /** 1.2.21 C55-B (NIT-A): a failed OPEN's text — "Not connected" without "Save once it reconnects" (nothing to save yet). */
    private fun openErrText(t: Throwable?): String {
        val m = errText(t)
        return if (m == getString(R.string.ed_not_connected)) getString(R.string.ed_open_not_connected) else m
    }

    /** 1.2.21 C55-B (scope e): ConsoluConn line — session id + counters only (no host, user or path). */
    private fun connLog(msg: String) { try { Log.i(com.lulabs.consolu.service.SessionManager.CONN_LOG_TAG, msg) } catch (_: Throwable) { } }

    private fun errText(t: Throwable?): String =
        if (t == null || (t is java.io.IOException && t !is com.lulabs.consolu.core.sftp.FsException && st.conn?.isOpen != true))
            getString(R.string.ed_not_connected)
        else com.lulabs.consolu.ui.files.FilesUi.errText(this, t)

    companion object {
        private const val SI_TOKEN = "ed_token"
        private const val SI_TAB_SIDS = "ed_tab_sids"
        private const val SI_TAB_HOSTS = "ed_tab_hosts"
        private const val SI_TAB_PATHS = "ed_tab_paths"
        private const val SI_TAB_ROOTS = "ed_tab_roots"
        private const val SI_CLOSING = "ed_closing_last" // 1.2.28 NIT-1b
        /** tabs05: WorkspaceNav's Editor tab brings this editor back showing a tab of this host (no file to open). */
        internal const val EXTRA_FRONT_HOST = "frontHost"
        private const val PREFS = "consolu_editor"
        /** ed10 (N13): a selection from an editor-open extra never asks for more than this (the page clamps to the line). */
        private const val MAX_SEL_LEN = 1 shl 20
        /** ed10 N7: the LRU-close snack's minimum time on screen (Accessibility → Time to take action can only lengthen it). */
        private const val LRU_SNACK_MS = 5000L
        private const val PREF_WRAP = "wrap"
        private const val PREF_FONT = "font_px"
        /** tabs05 R4: the one-time "Tap the text to type" after Go to line was shown. */
        private const val PREF_GOTO_HINT = "goto_hint_shown"
        /** After the page's ~600 ms line band has started (the snack would otherwise cover the bottom rows first). */
        private const val GOTO_HINT_DELAY_MS = 450L
        /** 1.2.18 C52-B: a Check syntax error stays up long enough to read the parser's line (Accessibility can lengthen it). */
        private const val CHECK_SNACK_MS = 8000L
        const val DEFAULT_FONT = 13.5f
        val SIZES = floatArrayOf(12f, 13.5f, 15f, 17f, 19f).toList()
        private const val MIRROR_DELAY_MS = 1500L
        /** 1.2.27 C62-B2 (rev-vc74 NIT-1): closeForLastSession waits at most this long for the page's last text. */
        internal const val LAST_CLOSE_WAIT_MS = CloseWait.FALLBACK_MS
        private const val MAX_RENDER_LOSSES = 3
        /** RC14-E01: init→ready measured 126 ms for a 1 MiB file in the headless check; 10 s is generous on any phone. */
        private const val READY_TIMEOUT_MS = 10_000L
        private const val RETAIN_MAX_MS = 30 * 60_000L
        /** Retained page + session across a recreate, by instance token (main thread only). */
        private val RETAINED = HashMap<String, Retained>()
        /** tabs05: the live instance per token (main thread only; weak, so a destroyed one never stays reachable from here). */
        private val LIVE = HashMap<String, java.lang.ref.WeakReference<EditorActivity>>()

        private fun sweepRetained() {
            val now = SystemClock.uptimeMillis()
            val it = RETAINED.entries.iterator()
            while (it.hasNext()) {
                val e = it.next()
                if (now - e.value.at > RETAIN_MAX_MS) {
                    e.value.web?.destroySealed("unclaimed")
                    e.value.bridge.close()
                    for (k in e.value.tabs) k.state.let { s -> if (!s.closed) { s.closed = true; s.executor.shutdown(); s.conn?.let { c -> s.connListener?.let { l -> FilesHub.detach(c, l) } } } }
                    it.remove()
                }
            }
        }

        fun baseName(p: String): String = p.trimEnd('/').substringAfterLast('/').ifEmpty { "/" }
        fun dirName(p: String): String = p.trimEnd('/').substringBeforeLast('/', "").ifEmpty { "/" }
    }
}

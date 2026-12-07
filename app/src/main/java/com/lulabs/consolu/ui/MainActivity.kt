package com.lulabs.consolu.ui

import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import android.view.View
import android.widget.FrameLayout
import com.lulabs.consolu.R
import com.lulabs.consolu.data.StoreListener
import com.lulabs.consolu.service.SessionInfo
import com.lulabs.consolu.service.SessionListener
import com.lulabs.consolu.ui.common.BaseActivity
import com.lulabs.consolu.ui.common.LastResults
import com.lulabs.consolu.ui.common.ThemeApply
import com.lulabs.consolu.ui.hosts.HostsTab
import com.lulabs.consolu.ui.hosts.OpenGuard
import com.lulabs.consolu.ui.kit.BackHandle
import com.lulabs.consolu.ui.kit.BottomNav
import com.lulabs.consolu.ui.kit.ChordSets
import com.lulabs.consolu.ui.kit.Ui
import com.lulabs.consolu.ui.kit.Ui.MATCH
import com.lulabs.consolu.ui.kit.Ui.WRAP
import com.lulabs.consolu.ui.kit.Ui.lp
import com.lulabs.consolu.ui.port.Backend
import com.lulabs.consolu.ui.sessions.SessionsTab
import com.lulabs.consolu.ui.settings.SettingsActivity
import com.lulabs.consolu.ui.snippets.SnippetsTab
import com.lulabs.consolu.ui.vault.VaultTab

/** One bottom-nav destination. */
abstract class Tab(val main: MainActivity) {
    abstract val view: View
    open fun onShown() {}
    open fun onHidden() {}
    /** Nav item tapped again: scroll to top / focus search. */
    open fun onReselect() {}
    open fun onSessions(list: List<SessionInfo>) {}
    open fun onStoresChanged() {}
    open fun onResumeTab() {}
    open fun destroy() {}
}

/**
 * Launcher activity (lane ui, DESIGN §2): bottom nav Hosts · Sessions · Snippets · Vault (Snippets back in 0.4, lane
 * ui04-power, see [SHOW_SNIPPETS]), settings from each tab's
 * top-right gear. Back from another tab returns to Hosts first (predictive back), then leaves the app.
 *
 * fix6 / RC4-04: launchMode singleTop (was singleTask, which cleared an open workspace on every launcher relaunch). One
 * instance per task: the notification and ConnectFlow ask for it with CLEAR_TOP | SINGLE_TOP, and [duplicateOf] is the
 * safety net for any other path (a launcher intent that doesn't match the task's, a stale shortcut).
 */
class MainActivity : BaseActivity() {
    private lateinit var nav: BottomNav
    /**
     * 1.0 (home10, P-3 cold start): the tabs are built on demand — the start tab in onCreate, the others once the main thread
     * is idle after the first frame ([buildRestWhenIdle]) or when first shown, whichever comes first. Before 1.0 all four
     * (Hosts, Sessions, Snippets, Vault: four view trees + the snippets and Vault store reads) were built before the first frame.
     */
    private lateinit var slots: Array<Tab?>
    private lateinit var makers: List<() -> Tab>
    /** The tabs built so far (in nav order); never builds one. */
    private val tabs: List<Tab> get() = if (::slots.isInitialized) slots.filterNotNull() else emptyList()
    private var fullyDrawnReported = false
    private lateinit var frame: FrameLayout
    var current = 0
        private set
    private lateinit var backToHosts: BackHandle
    private var lastSessions: List<SessionInfo> = emptyList()

    private val sessionListener = object : SessionListener {
        override fun onSessionsChanged(sessions: List<SessionInfo>) = sessionsChanged(sessions)
    }
    private val storeListener = StoreListener { tabs.forEach { it.onStoresChanged() } }

    override fun onCreate(savedInstanceState: Bundle?) {
        ThemeApply.apply(this)
        super.onCreate(savedInstanceState)
        if (duplicateOf() != null) {
            // A second Hosts in this task (RC4-04 safety net): close this copy and show what was on top (the workspace,
            // Files or an editor stay). 0.3 C06 (nav03 REQUEST 1): a notification tap is no longer forwarded with
            // CLEAR_TOP, which finished every screen above Hosts, including an editor with unsaved changes.
            // finish() in onCreate → straight to onDestroy.
            finish()
            @Suppress("DEPRECATION") overridePendingTransition(0, 0)
            return
        }
        running = java.lang.ref.WeakReference(this)
        frame = FrameLayout(this)
        val root = Ui.vbox(this)
        root.addView(frame, lp(MATCH, 0, 1f))
        nav = BottomNav(this)
        // rc3-fix (UX review S18) kept Snippets out of the bottom nav until 0.4; 0.4 (ui04-power) brings it back by
        // SHOW_SNIPPETS. Tab indices: 0 Hosts, 1 Sessions (goTo(1) / nav.badge(1)), 2 Snippets, 3 Vault — every goTo()
        // call site uses only 0 or 1.
        nav.set(listOfNotNull(
            BottomNav.Item(R.drawable.ic_cl_server, getString(R.string.cl_tab_hosts)),
            BottomNav.Item(R.drawable.ic_cl_sessions, getString(R.string.cl_tab_sessions)),
            if (SHOW_SNIPPETS) BottomNav.Item(R.drawable.ic_cl_snippet, getString(R.string.cl_tab_snippets)) else null,
            BottomNav.Item(R.drawable.ic_cl_lock, getString(R.string.cl_tab_vault)),
        ), 0)
        nav.onSelect = { select(it) }
        nav.onReselect = { tab(it).onReselect() }
        Ui.padForInsets(nav, top = false)
        root.addView(nav, lp(MATCH, WRAP))
        stage.setContent(root)
        nav.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ -> stage.snackLiftPx = v.height - v.paddingBottom }

        makers = listOfNotNull<() -> Tab>({ HostsTab(this) }, { SessionsTab(this) }, if (SHOW_SNIPPETS) ({ SnippetsTab(this) }) else null,
            { VaultTab(this) })
        slots = arrayOfNulls(makers.size)
        backToHosts = BackHandle(this, { goTo(0) })

        val start = (savedInstanceState?.getInt("tab", 0) ?: 0).coerceIn(0, makers.size - 1)
        goTo(start)

        val stores = Backend.stores(this)
        stores.hosts.addListener(storeListener)
        stores.keys.addListener(storeListener)
        stores.knownHosts.addListener(storeListener)
        stores.cfIdentities.addListener(storeListener)
        stores.settings.addListener(storeListener)
        stores.vault.addListener(storeListener)
        stores.snippets.addListener(storeListener) // 0.4 ui04-power: the Snippets tab
        val sm = Backend.sessions(this)
        sm.addListener(sessionListener)
        sessionsChanged(sm.sessions())
        handleIntent(intent)
        bindChords()
        afterFirstFrame()
    }

    /** 1.0 (home10, P-3): tab [i], built (and added to the frame, hidden, with the current sessions) on first use. */
    private fun tab(i: Int): Tab {
        slots[i]?.let { return it }
        val t = makers[i]()
        slots[i] = t
        t.view.visibility = View.GONE
        frame.addView(t.view, Ui.flp(MATCH, MATCH))
        // 1.0 fix41 (FAIL-4, titles under the status bar after an in-app recreate): a tab built after the first frame missed
        // the window's insets dispatch; ask for one now that its views are attached (Ui.padForInsets also re-asks on attach).
        Ui.requestInsetsWhenAttached(t.view)
        t.onSessions(lastSessions)
        return t
    }

    /**
     * 1.0 (home10, P-3): after the first frame with the start tab's content (the Hosts list or its empty state — HostsTab renders
     * from the hosts store in its constructor, so that first frame is the full one) → `reportFullyDrawn()`, so logcat's
     * ActivityTaskManager line gives "Fully drawn" next to "Displayed". Then, off the critical path: the stores the other tabs
     * and the first connect read (keys, known hosts, Cloudflare identities, snippets, Vault index — JSON files; no Keystore
     * use) are loaded on a background thread, and the other tabs are built one per main-thread idle pass.
     */
    private fun afterFirstFrame() {
        val decor = window.decorView
        val l = object : android.view.ViewTreeObserver.OnDrawListener {
            var fired = false
            override fun onDraw() {
                if (fired) return
                fired = true
                // A draw listener can't remove itself during the draw pass; the frame is on screen once this runs.
                decor.post {
                    decor.viewTreeObserver.removeOnDrawListener(this)
                    if (isFinishing || isDestroyed) return@post
                    if (!fullyDrawnReported) { fullyDrawnReported = true; try { reportFullyDrawn() } catch (_: SecurityException) { } }
                    warmStores()
                    buildRestWhenIdle()
                }
            }
        }
        decor.viewTreeObserver.addOnDrawListener(l)
    }

    private fun warmStores() {
        val s = Backend.stores(this)
        Thread({
            // Each store loads lazily under its own lock (data/StoreBase, Vault), so a read on the main thread meanwhile just
            // waits for this one; a failure here is the same one the main thread would have met (and is surfaced there).
            try { s.keys.all(); s.knownHosts.all(); s.cfIdentities.all(); s.snippets.all(); s.vault.list() } catch (_: Throwable) { }
        }, "consolu-warm").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }.start()
    }

    private fun buildRestWhenIdle() {
        android.os.Looper.myQueue().addIdleHandler {
            if (isFinishing || isDestroyed) return@addIdleHandler false
            val next = slots.indexOfFirst { it == null }
            if (next < 0) return@addIdleHandler false
            tab(next)
            slots.any { it == null } // keep going (one tab per idle pass) until all are built
        }
    }

    /**
     * keys04 (0.4 P-10): hardware-keyboard shortcuts (ui/kit/ChordSets.MAIN), the same calls as the touch path. The Hosts rows
     * work only while the Hosts tab shows; Ctrl+1…4 and Ctrl+, work on every tab.
     */
    private fun bindChords() {
        stage.keys.bind(ChordSets.MAIN, available = { id ->
            when (id) {
                ChordSets.HOSTS_NEW, ChordSets.HOSTS_SEARCH, ChordSets.HOSTS_QUICK, ChordSets.HOSTS_IMPORT -> current == 0
                ChordSets.MAIN_TAB_SNIPPETS -> SHOW_SNIPPETS
                else -> true
            }
        }) { id ->
            val hosts = tab(0) as? HostsTab
            when (id) {
                ChordSets.HOSTS_NEW -> hosts?.keyNewHost()
                ChordSets.HOSTS_SEARCH, ChordSets.HOSTS_QUICK -> hosts?.keySearch()
                ChordSets.HOSTS_IMPORT -> hosts?.keyImport()
                ChordSets.MAIN_TAB_HOSTS -> goTo(0)
                ChordSets.MAIN_TAB_SESSIONS -> goTo(1)
                ChordSets.MAIN_TAB_SNIPPETS -> goTo(2)
                ChordSets.MAIN_TAB_VAULT -> goTo(makers.size - 1)
                // The gear's own guard (HostsTab): no launch while a sheet is up, no double launch.
                ChordSets.MAIN_SETTINGS -> if (OpenGuard.idle(stage) && OpenGuard.launch(SettingsActivity::class.java)) openSettings()
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(i: Intent?) {
        if (i?.getBooleanExtra(EXTRA_OPEN_SESSIONS, false) == true) {
            i.removeExtra(EXTRA_OPEN_SESSIONS)
            val live = lastSessions.filter { it.isLive }
            if (live.size == 1) flow.openWorkspace(live[0].id) else goTo(1)
        }
        // fix10b RC9-E20/E22 (C03): Files' 「Back to Hosts」 and the empty
        // workspace's 「Go to Hosts」 clear the stack down to here and ask for the Hosts tab.
        if (i?.getBooleanExtra(com.lulabs.consolu.ui.files.FilesActivity.EXTRA_SHOW_HOSTS, false) == true) {
            i.removeExtra(com.lulabs.consolu.ui.files.FilesActivity.EXTRA_SHOW_HOSTS)
            goTo(0) // Hosts tab (tabs = listOfNotNull(HostsTab, ...))
        }
    }

    private fun select(i: Int) {
        // 1.2.17 fix78c (fix74 pattern): the switch takes down the snack that was up when it began (the old tab's), never
        // one the new tab shows from its onShown()
        val before = stage.currentSnack
        val prev = current
        if (prev != i) slots[prev]?.let { it.view.visibility = View.GONE; it.onHidden() }
        current = i
        val t = tab(i)
        if (t.view.visibility != View.VISIBLE) {
            t.view.visibility = View.VISIBLE
            t.view.alpha = 0f
            t.view.animate().alpha(1f).setDuration(120).start()
            // fix41 A1-19 (= item 4, Largest + an in-app language / theme recreate): the tab being shown asks for the window's
            // insets again, so a tab that missed a dispatch never stays under the status bar (one dispatch per tab switch)
            Ui.requestInsetsWhenAttached(t.view)
        }
        t.onShown()
        backToHosts.set(i != 0)
        stage.hideSnack(before)
    }

    fun goTo(i: Int) { select(i); nav.select(i) }

    fun openSettings() { startActivity(Intent(this, SettingsActivity::class.java)) }

    private fun sessionsChanged(list: List<SessionInfo>) {
        lastSessions = list
        LastResults.record(this, list)
        val live = list.count { it.isLive }
        nav.badge(1, if (live > 0) live else null)
        tabs.forEach { it.onSessions(list) }
    }

    fun sessions(): List<SessionInfo> = lastSessions
    fun sessionManager() = Backend.sessions(this)
    fun confirmOnExit(): Boolean = Backend.stores(this).settings.get().confirmOnExit

    override fun onResume() {
        super.onResume()
        OpenGuard.reset() // F4-NIT-4 (fix4-rf): back on the main screen = no launch in flight; never drop the next one
        if (::slots.isInitialized) slots[current]?.onResumeTab()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt("tab", current)
    }

    override fun onLayoutConfigChanged(c: Configuration) {
        tabs.forEach { it.onStoresChanged() } // none built on a duplicate closed in onCreate
    }

    /** Another live MainActivity in this task (never two Hosts screens; fix6 / RC4-04), else null. */
    private fun duplicateOf(): MainActivity? {
        val first = running?.get() ?: return null
        return if (first !== this && !first.isFinishing && !first.isDestroyed && first.taskId == taskId) first else null
    }

    override fun onDestroy() {
        if (running?.get() === this) running = null
        val stores = Backend.stores(this)
        stores.hosts.removeListener(storeListener)
        stores.keys.removeListener(storeListener)
        stores.knownHosts.removeListener(storeListener)
        stores.cfIdentities.removeListener(storeListener)
        stores.settings.removeListener(storeListener)
        stores.vault.removeListener(storeListener)
        stores.snippets.removeListener(storeListener)
        Backend.sessions(this).removeListener(sessionListener)
        tabs.forEach { it.destroy() }
        super.onDestroy()
    }

    companion object {
        /** = app-core's SessionService.EXTRA_OPEN_SESSIONS (notification tap). */
        const val EXTRA_OPEN_SESSIONS = "com.lulabs.consolu.extra.OPEN_SESSIONS"
        /** 0.4 (ui04-power): the Snippets tab is a bottom-nav destination again (UX review S18 hid it until 0.4). */
        const val SHOW_SNIPPETS = true
        /** The running Hosts screen (fix6 / RC4-04 duplicate guard). Main thread only. */
        private var running: java.lang.ref.WeakReference<MainActivity>? = null
    }
}

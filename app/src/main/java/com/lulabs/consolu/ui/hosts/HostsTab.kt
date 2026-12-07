package com.lulabs.consolu.ui.hosts

import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ScrollView
import com.lulabs.consolu.R
import com.lulabs.consolu.core.model.Host
import com.lulabs.consolu.core.model.HostAuth
import com.lulabs.consolu.core.model.QuickConnect
import com.lulabs.consolu.data.newId
import com.lulabs.consolu.service.SessionInfo
import com.lulabs.consolu.service.SessionState
import com.lulabs.consolu.ui.MainActivity
import com.lulabs.consolu.ui.Tab
import com.lulabs.consolu.ui.common.Fmt
import com.lulabs.consolu.ui.common.LastResults
import com.lulabs.consolu.ui.common.MenuItem
import com.lulabs.consolu.ui.common.Menus
import com.lulabs.consolu.ui.common.UiPrefs
import com.lulabs.consolu.ui.importer.ImportFlow
import com.lulabs.consolu.ui.kit.BigHeader
import com.lulabs.consolu.ui.kit.Controls
import com.lulabs.consolu.ui.kit.EmptyState
import com.lulabs.consolu.ui.kit.Fab
import com.lulabs.consolu.ui.vault.SecretShield
import com.lulabs.consolu.ui.kit.FlowRow
import com.lulabs.consolu.ui.kit.Haptics
import com.lulabs.consolu.ui.kit.LeadRow
import com.lulabs.consolu.ui.kit.Motion
import com.lulabs.consolu.ui.kit.RadioRow
import com.lulabs.consolu.ui.kit.OverlayFocus
import com.lulabs.consolu.ui.kit.SearchBar
import com.lulabs.consolu.ui.kit.Sheet
import com.lulabs.consolu.ui.kit.StackRow
import com.lulabs.consolu.ui.kit.SwipeRow
import com.lulabs.consolu.ui.kit.Type
import com.lulabs.consolu.ui.kit.Ui
import com.lulabs.consolu.ui.kit.Ui.MATCH
import com.lulabs.consolu.ui.kit.Ui.WRAP
import com.lulabs.consolu.ui.kit.Ui.dp
import com.lulabs.consolu.ui.kit.Ui.lp
import com.lulabs.consolu.ui.kit.Ui.m
import com.lulabs.consolu.ui.port.Backend
import com.lulabs.consolu.ui.settings.SettingsActivity
import com.lulabs.consolu.core.ws.GlanceText
import com.lulabs.consolu.ui.glance.GlanceHub
import com.lulabs.consolu.ui.glance.GlanceState
import com.lulabs.consolu.ui.glance.RefreshRules
import android.widget.TextView

/**
 * Hosts tab (mock 01): big header with counts, search that doubles as quick connect, filter chips (All / Pinned /
 * groups), "Open now" strip, grouped host cards (tap = connect, long-press / ⋮ = actions, swipe right = connect,
 * swipe left = edit), extended "New host" FAB, first-run empty state.
 *
 * 0.5 (lane glance05): a CONNECTED host's card gets one muted mono glance line under its address ([HostGlanceLine]),
 * read through GlanceHub's shared store (one Glance exec in flight per session, shared with the Glance tab) every
 * 60 s ONLY while this tab is shown and the window visible; it never dials, prompts or wakes a reconnect (the store's
 * runner reads CONNECTED sessions only). Carried items: D-1 (the list viewport ends above the FAB band), the ⚡ pill's
 * TalkBack label follows every query change, and a quick-connect parse error shows its text under the search field.
 */
class HostsTab(main: MainActivity) : Tab(main) {
    private val act = main
    private val stores = Backend.stores(act)
    private val prefs = UiPrefs.get(act)
    /** 0.5 glance05: the window's visibility gates the host cards' 60 s glance loop (nothing runs while stopped). */
    private val root = object : FrameLayout(act) {
        override fun onWindowVisibilityChanged(visibility: Int) {
            super.onWindowVisibilityChanged(visibility)
            windowShown = visibility == View.VISIBLE
            syncGlanceLoop()
        }
    }
    private var windowShown = false
    private val glance = GlanceHub.store(act)
    private val glanceWords = GlanceHub.words(act)
    /** sessionId → (line, card, card description without the line) for the rows on screen; rebuilt by renderList. */
    private class GlanceSlot(val line: HostGlanceLine, val card: View, val baseA11y: String)
    private val glanceSlots = HashMap<String, GlanceSlot>()
    private val glanceTick = Runnable { onGlanceTick() }
    private val glanceWatch: (String, GlanceState) -> Unit = { sid, st -> updateGlanceLine(sid, st); syncGlanceLoop() }
    /**
     * 1.0 fix44 (UX42-2 / SEC42-2): an ended shell's strip chip + host row show whether a forward still listens
     * (EndedShell) — that changes on the forwards' own events, not a session change; re-render then (only while a session
     * with an ended shell is listed, the one case where a forward changes this tab). Declared before init (registered there).
     */
    private val fwdWatch: (String) -> Unit = { _ ->
        root.post { if (root.visibility == View.VISIBLE && main.sessions().any { it.state == SessionState.CONNECTED && it.shellEnded }) render() }
    }
    /** Quick-connect parse error under the search field (NEXT_0.5), debounced by QuickHint delays. */
    private val qcHint: TextView = Ui.text(act, null, Type.CAPTION, R.color.cl_err).apply {
        visibility = View.GONE
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }
    private var qcPending: String? = null
    private val qcShow = Runnable { qcPending?.let { showQcHint(it) } }
    /**
     * RC3-12: rows clipped by the FAB band (reserveFabBand) are invisible but used to take taps, so a tap on the empty
     * band — e.g. where a snack had just been — connected to a host nobody could see. A press that starts in the band
     * now goes to the ScrollView itself: drags and flings still scroll, taps reach no row.
     */
    private val scroll = object : ScrollView(act) {
        override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
            if (ev.actionMasked == MotionEvent.ACTION_DOWN && paddingBottom > 0 && ev.y >= height - paddingBottom) return true
            // review-sec-vc33 NIT 3: the same for the status-bar inset (top padding, S1) — rows scrolled under it are clipped,
            // so a press that starts there reaches no row.
            if (ev.actionMasked == MotionEvent.ACTION_DOWN && paddingTop > 0 && ev.y < paddingTop) return true
            return super.onInterceptTouchEvent(ev)
        }
    }
    private val col = Ui.vbox(act)
    /**
     * 1.0 (home10, NEXT_1.0 "S1 1.0 part"): the pinned top — title + search bar (+ the quick-connect hint) stay put while the
     * chips and the list scroll under them (Termius pattern). It also carries the status-bar inset (was the ScrollView's top
     * padding, review-ux-0.5 S1). In a short window (landscape, or Largest text on a small phone: [HostSearch.pinHeader]) the
     * three views move back to the top of the scrolled column, as in 0.5.
     */
    private val pinBox = Ui.vbox(act)
    /** Hairline under the pinned top, shown once the list has scrolled under it. */
    private val pinLine = View(act).apply { setBackgroundColor(Ui.color(act, R.color.cl_line)); Ui.quiet(this); visibility = View.GONE }
    private val page = Ui.vbox(act)
    private var pinned: Boolean? = null
    private val header = BigHeader(act, act.getString(R.string.cl_hosts_title))
    private val search = SearchBar(act)
    private val chipsScroll = HorizontalScrollView(act)
    private val chips = Ui.hbox(act)
    private val listBox = Ui.vbox(act)
    private val fab = Fab(act, act.getString(R.string.cl_new_host), R.drawable.ic_cl_plus)
    private var query = ""
    private var filter = F_ALL
    private var peeked = false
    /** fix66 (test phone vc56 NaN crash): the queued swipe-tip peek and its row, so a rebuilt list can remove it before the row
     *  detaches (it used to fire 600 ms later on a row that had left or had no width yet). */
    private var peekRun: Runnable? = null
    private var peekRow: SwipeRow? = null
    /** rev-vc57 NIT-1: the row whose nudge is running; its onInterrupted (detach / rebuild) lets the next render retry. */
    private var nudgeRow: SwipeRow? = null
    /** RC3-12: hosts exist (the FAB belongs on screen) / a Hosts snack is up or just went (the FAB stays away). */
    private var fabWanted = false
    private var fabBlocked = false
    private val fabUnblock = Runnable { fabBlocked = false; syncFab(animate = true) }
    override val view: View get() = root

    init {
        // BUG-05 (lane polish): nothing in Consolu's main window is an Autofill form (search, quick connect, every sheet
        // and dialog on the stage) — system Autofill misread the host form's port as a user name and offered to upload it.
        SecretShield.form(act.window.decorView)
        // RC3-02b: openers ignore Space / Enter on the (still focused) button while a sheet is up, and double launches.
        header.actions.addView(Controls.iconButton(act, R.drawable.ic_cl_sort, act.getString(R.string.cl_sort), R.color.cl_text) { sortSheet() })
        header.actions.addView(Controls.iconButton(act, R.drawable.ic_cl_gear, act.getString(R.string.cl_settings), R.color.cl_text) {
            if (OpenGuard.idle(act.stage) && OpenGuard.launch(SettingsActivity::class.java)) main.openSettings()
        })
        col.addView(header, lp(MATCH, WRAP))
        search.isConnectable = { q -> connectable(q) }
        // 1.0 fix46 (UX43-2): the keyboard key connects only when no host the list shows matches (else it just hides the IME)
        search.imeConnects = { q -> HostSearch.keyConnects(stores.hosts.all(), q) { h -> HostFilters.matches(h, filter) } }
        // fix48b (UX45-5): full-width ＠ ： ． (a zh-TW keyboard) count as @ : . for the quick-connect checks; the Hosts search
        // folds them the same way (HostSearch NFKC), so filtering is unchanged
        search.onQuery = { q -> query = com.lulabs.consolu.core.model.QuickConnect.foldFullWidth(q).trim(); syncPillA11y(); onQcQuery(); render() }
        search.onConnect = { q ->
            if (!act.flow.quickConnect(q)) { Haptics.reject(search); qcNow(q.trim()) } else { clearQcHint(); search.hideIme() }
        }
        col.addView(search, lp(MATCH, WRAP).m(act, 16, 6, 16, 4))
        col.addView(qcHint, lp(MATCH, WRAP).m(act, 30, 0, 24, 4))
        chipsScroll.isHorizontalScrollBarEnabled = false
        chipsScroll.overScrollMode = View.OVER_SCROLL_NEVER
        Ui.pad(chips, 12, 0, 12, 0)
        chipsScroll.addView(chips, Ui.flp(WRAP, WRAP))
        col.addView(chipsScroll, lp(MATCH, WRAP).m(act, 0, 2, 0, 2))
        col.addView(listBox, lp(MATCH, WRAP))
        scroll.addView(col, Ui.flp(MATCH, WRAP))
        scroll.isFillViewport = true
        scroll.overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
        scroll.clipToPadding = true // NIT-06: see reserveFabBand
        // review-ux-0.5 S1: a scrolled list stops under the status bar instead of drawing behind the clock and status icons.
        // 1.0 (home10): the inset is now padding on the pinned top (always above the ScrollView), so the same holds with the
        // header pinned or not.
        pinBox.setBackgroundColor(Ui.color(act, R.color.cl_bg))
        Ui.padForInsets(pinBox, top = true, bottom = false, sides = false)
        Ui.padForInsets(root, top = false, bottom = false, sides = true)
        page.addView(pinBox, lp(MATCH, WRAP))
        page.addView(pinLine, lp(MATCH, 1))
        page.addView(scroll, lp(MATCH, 0, 1f))
        root.addView(page, Ui.flp(MATCH, MATCH))
        applyPin()
        fab.setOnClickListener { if (OpenGuard.idle(act.stage)) { Haptics.tap(it); addMenu() } }
        root.addView(fab, Ui.flp(WRAP, dp(act, 58), Gravity.BOTTOM or Gravity.END).m(act, 0, 0, 18, 16))
        fab.visibility = View.GONE // render() → setFabWanted decides
        HostSnacks.watch(act) { up -> onSnack(up) }
        scroll.setOnScrollChangeListener { _, _, y, _, oy ->
            if (y > oy + 8) fab.setExtended(false) else if (y < oy - 8 || y == 0) fab.setExtended(true)
            syncPinLine()
        }
        glance.addListener(glanceWatch)
        try { Backend.sessions(act).forwards.addListener(fwdWatch) } catch (_: RuntimeException) {} // fix44 (UX42-2)
        render()
    }

    override fun destroy() {
        glance.removeListener(glanceWatch)
        try { Backend.sessions(act).forwards.removeListener(fwdWatch) } catch (_: RuntimeException) {}
        root.removeCallbacks(glanceTick); root.removeCallbacks(qcShow)
    }

    /** fix44 (UX42-2): listening forwards of [s] when its shell ended (else 0: the look doesn't need them). */
    private fun endedForwards(s: SessionInfo?): Int =
        if (s != null && s.state == SessionState.CONNECTED && s.shellEnded) com.lulabs.consolu.ui.workspace.ForwardCounts.listening(Backend.sessions(act), s.id) else 0

    /** fix44 (UX42-2): [s]'s ended-shell look, [n] = [endedForwards]. */
    private fun endedLook(s: SessionInfo?, n: Int): com.lulabs.consolu.ui.sessions.EndedShell.Look =
        com.lulabs.consolu.ui.sessions.EndedShell.look(s?.state == SessionState.CONNECTED, s?.shellEnded == true, n)

    /** fix44 (UX42-2): the "⇄ n" mark (forward icon in cl_ok + the count), as the Workspace bar shows it. */
    private fun forwardsMark(n: Int): CharSequence {
        val d = Ui.icon(act, R.drawable.ic_p4p_forward, R.color.cl_ok)
        val sz = dp(act, 12); d.setBounds(0, 0, sz, sz)
        return android.text.SpannableString("\u21C4\u2009$n").apply {
            setSpan(android.text.style.ImageSpan(d, android.text.style.DynamicDrawableSpan.ALIGN_CENTER), 0, 1,
                android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }

    /**
     * fix4-rf H-1: the search field is the Hosts tab's default keyboard focus (Android puts focus there when touch mode
     * ends, e.g. on a hardware key), not the sort icon that comes first in the header — a stray Enter there opened the
     * sort sheet. The search pill is always on this tab, so no fallback is needed. Only the shown tab claims it.
     */
    override fun onShown() { search.edit.isFocusedByDefault = true; render(); syncGlanceLoop(kick = true) }
    override fun onHidden() { search.edit.isFocusedByDefault = false; syncGlanceLoop() }
    override fun onResumeTab() { render() }
    override fun onStoresChanged() { applyPin(); if (view.visibility == View.VISIBLE) render() }
    override fun onSessions(list: List<SessionInfo>) {
        // 0.5 glance05: every exec (a Glance read included) bumps a lease and publishes; the cards don't show leases, so a
        // lease-only change doesn't rebuild the list (a rebuild every 60 s per connected host would cut a swipe short).
        val sig = list.map { it.copy(leaseCount = 0) }
        val leaseOnly = sig == lastSessionSig
        lastSessionSig = sig
        if (view.visibility == View.VISIBLE && !leaseOnly) render()
        syncGlanceLoop()
    }
    private var lastSessionSig: List<SessionInfo>? = null
    override fun onReselect() {
        if (scroll.scrollY > 0) scroll.smoothScrollTo(0, 0) else { search.edit.requestFocus(); search.showIme() }
    }

    // ------------------------------------------------------------------------------------------------ data
    private fun sortedHosts(): List<Host> {
        val all = stores.hosts.all()
        return when (prefs.sortOrder) {
            1 -> all.sortedWith(compareByDescending<Host> { it.pinned }.thenBy { it.displayName.lowercase() })
            2 -> all.sortedWith(compareByDescending<Host> { it.pinned }.thenByDescending { it.createdAt })
            else -> stores.hosts.sorted()
        }
    }

    private fun matches(h: Host, q: String): Boolean = HostSearch.matches(h, q) // 1.0 home10: words, NFKC + ROOT lowercase

    /**
     * 1.0 (home10): header + search (+ quick-connect hint) in the pinned top, or back at the top of the scrolled column when
     * the window is short at this text size ([HostSearch.pinHeader]). Re-checked on every layout config change.
     */
    private fun applyPin() {
        val c = act.resources.configuration
        val want = HostSearch.pinHeader(c.screenHeightDp, c.fontScale)
        if (pinned == want) return
        pinned = want
        val hadFocus = search.edit.hasFocus()
        for (v in listOf(header, search, qcHint)) (v.parent as? android.view.ViewGroup)?.removeView(v)
        val target = if (want) pinBox else col
        target.addView(header, 0, lp(MATCH, WRAP))
        target.addView(search, 1, lp(MATCH, WRAP).m(act, 16, 6, 16, 4))
        target.addView(qcHint, 2, lp(MATCH, WRAP).m(act, 30, 0, 24, 4))
        if (hadFocus) search.edit.requestFocus()
        syncPinLine()
    }

    private fun syncPinLine() {
        val show = pinned == true && scroll.scrollY > 0
        val v = if (show) View.VISIBLE else View.GONE
        if (pinLine.visibility != v) pinLine.visibility = v
    }

    /** Quick connect kicks in for things that look like a destination, not a plain search word. */
    private fun connectable(q: String): Boolean {
        // fix49 (UX45B-2): full-width folded before parse / looks / the saved-name check (QuickConnect.looksConnectable)
        return QuickConnect.looksConnectable(q) { f -> stores.hosts.all().any { it.displayName.equals(f, true) } }
    }

    private fun liveFor(hostId: String, list: List<SessionInfo>) = list.firstOrNull { it.host.id == hostId }

    // ---------------------------------------------------------------------------------------------- render
    /**
     * fix4-rf H-1: the list and chips are rebuilt on every session / store change. A rebuilt row loses keyboard focus,
     * and Android then gave it to the first focusable view (the sort icon), so a later Enter opened the sort sheet. With
     * a keyboard, focus now stays at the same place in the chips + list (the same index, or the last one if the list got
     * shorter; the search field if it's empty).
     */
    private fun render() {
        val keep = if (root.isInTouchMode) -1 else listFocusables().indexOfFirst { it.hasFocus() }
        renderList()
        if (keep < 0 || listFocusables().any { it.hasFocus() }) return
        val now = listFocusables()
        (now.getOrNull(keep) ?: now.lastOrNull() ?: search.edit).requestFocus()
    }

    private fun listFocusables(): List<View> = ArrayList<View>().also {
        OverlayFocus.collect(chipsScroll, it)
        OverlayFocus.collect(listBox, it)
    }

    private fun renderList() {
        glanceSlots.clear()
        val sessions = main.sessions()
        val all = sortedHosts()
        // 1.1 fix47 (UX43-4): "N sessions open" counts running shells only (an ended shell isn't an open session).
        val open = com.lulabs.consolu.ui.sessions.EndedShell.headerCounts(sessions.count { it.isLive },
            sessions.count { it.isLive && it.state == SessionState.CONNECTED && it.shellEnded }).first
        header.sub(when {
            all.isEmpty() -> null
            open == 0 -> Fmt.plural(act, R.plurals.cl_hosts_count, all.size, all.size)
            else -> act.getString(R.string.cl_join_dot, Fmt.plural(act, R.plurals.cl_hosts_count, all.size, all.size),
                Fmt.plural(act, R.plurals.cl_sessions_open, open, open))
        })
        cancelPendingPeek()
        listBox.removeAllViews()
        renderChips(all)
        if (all.isEmpty()) {
            setFabWanted(false)
            reserveFabBand(false)
            if (connectable(query)) listBox.addView(quickRow(query), Controls.cardLp(act, 6))
            listBox.addView(firstRun(), lp(MATCH, WRAP))
            return
        }
        setFabWanted(true)
        reserveFabBand(true)
        if (connectable(query)) listBox.addView(quickRow(query), Controls.cardLp(act, 6))
        val live = sessions.filter { it.isLive || it.state == SessionState.FAILED }
        val liveOnly = sessions.filter { it.isLive }
        // 1.0 (home10b, UX10-17): no OPEN NOW strip when it only repeats the short list's own "Connected" rows (HostSearch).
        if (query.isEmpty() && filter == F_ALL && liveOnly.isNotEmpty() && HostSearch.openNowCard(liveOnly.map { it.host.id },
                liveOnly.all { it.state == SessionState.CONNECTED }, all.map { it.id })) renderOpenNow(live)
        if (!prefs.swipeTipSeen && query.isEmpty()) listBox.addView(swipeTip(), Controls.cardLp(act, 4))

        // 0.4 (ui04-hosts): All · Pinned · groups · tags (HostFilters, pure + JVM-tested).
        val shown = all.filter { h -> HostFilters.matches(h, filter) && matches(h, query) }
        if (shown.isEmpty()) {
            val es = EmptyState(act)
            if (query.isNotEmpty()) es.set(R.drawable.ic_cl_search, act.getString(R.string.cl_empty_search_title, query),
                act.getString(R.string.cl_empty_search_body), R.color.cl_muted, R.color.cl_surface2)
            else es.set(R.drawable.ic_cl_pin, act.getString(R.string.cl_empty_pinned_title), act.getString(R.string.cl_empty_pinned_body),
                R.color.cl_muted, R.color.cl_surface2)
            listBox.addView(es, lp(MATCH, WRAP).apply { gravity = Gravity.CENTER_HORIZONTAL })
            return
        }
        val groupsInUse = shown.mapNotNull { it.group }.distinct()
        val sections = LinkedHashMap<String, MutableList<Host>>()
        val pinnedTitle = act.getString(R.string.cl_pinned_section)
        for (h in shown) {
            val key = when {
                filter == F_ALL && h.pinned -> pinnedTitle
                h.group != null -> h.group
                groupsInUse.isEmpty() -> ""
                else -> act.getString(R.string.cl_group_none_section)
            }
            sections.getOrPut(key) { ArrayList() }.add(h)
        }
        // Pinned first, named groups alphabetically, "Other" last.
        val other = act.getString(R.string.cl_group_none_section)
        val order = sections.keys.sortedWith(compareBy<String>({ it != pinnedTitle }, { it == other }, { it.lowercase() }))
        var first = true
        for (k in order) {
            val hs = sections[k] ?: continue
            // 1.0 fix42 (R1 = A1-22b): the header reads its count as words, like the filter chips — 「工作，1 台主機」 / "Work, 1 host"
            // (cl_a11y_join + p4h_group_hosts), not "Work" + a bare "1".
            if (k.isNotEmpty()) listBox.addView(Controls.section(act, k, Ui.text(act, hs.size.toString(), Type.CAPTION, R.color.cl_muted)
                .apply { Ui.pad(this, 0, 0, 12, 0); importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }).apply {
                    // one TalkBack stop, still a heading: the row speaks the joined label, its title child is quiet
                    getChildAt(0)?.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    isScreenReaderFocusable = true; isAccessibilityHeading = true
                    contentDescription = com.lulabs.consolu.ui.common.A11y.join(act, k,
                        Fmt.plural(act, R.plurals.p4h_group_hosts, hs.size, hs.size))
                }, lp(MATCH, WRAP))
            else listBox.addView(Ui.space(act, 0, 6))
            // rc3-fix (UX review S13a): mock 01 — one grouped card per section, hosts split by 1 px hairlines
            // (`.host + .host { border-top: 1px solid var(--line) }`), instead of a card per host.
            val group = Controls.card(act)
            hs.forEachIndexed { i, h ->
                if (i > 0) group.addView(View(act).apply { setBackgroundColor(Ui.color(act, R.color.cl_line)); Ui.quiet(this) },
                    lp(MATCH, 1))
                val row = hostRow(h, liveFor(h.id, sessions))
                group.addView(row, lp(MATCH, WRAP))
                if (first && !prefs.swipeTipSeen && !peeked) schedulePeek(row)
                first = false
            }
            listBox.addView(group, Controls.cardLp(act))
        }
        listBox.addView(Ui.space(act, 0, 16))
    }

    /** fix66: queue the one swipe-tip nudge on [row]; a skipped peek (row not laid out yet) lets the next render try again.
     *  rev-vc57 NIT-1: so does a nudge cut short by a list rebuild / detach after it started (the row's onInterrupted). */
    private fun schedulePeek(row: SwipeRow) {
        cancelPendingPeek()
        peeked = true
        val r = Runnable {
            peekRun = null; peekRow = null
            val started = row.peek { if (nudgeRow === row) { nudgeRow = null; peeked = false } }
            if (started) nudgeRow = row else peeked = false
        }
        peekRun = r; peekRow = row
        // rev-vc57b SHOULD-1: a swipe on this row before the 600 ms is up drops the pending nudge (it would otherwise
        // start on top of the swipe's fire animation and lose its action); the swipe counts as the tip learned.
        row.onSwipeStart = { if (peekRow === row) { cancelPendingPeek(); peeked = true } }
        row.postDelayed(r, 600)
    }

    /** fix66: remove a queued peek that hasn't run (called before the rows are removed, while removeCallbacks still reaches
     *  the window's handler); the next first row gets it instead. */
    private fun cancelPendingPeek() {
        val r = peekRun ?: return
        peekRow?.removeCallbacks(r)
        peekRun = null; peekRow = null
        peeked = false
    }

    /**
     * NIT-06 (lane polish): the list never scrolls under the "New host" FAB. A bottom spacer alone (the old 96 dp) only
     * helps once you scroll: at rest, with an OPEN NOW card + a swipe tip, the last host's ⋮ sat right under the FAB
     * (720×1280). The scroll viewport now stops above the FAB's band (FAB 58 dp + its 16 dp margin + 8 dp gap; content
     * is clipped at the band), so no row can be covered in any state; shrink-on-scroll stays for the label.
     *
     * 0.5 D-1 (glance05): the band was scroll PADDING, so a row clipped in the band still had its view box there — a ⋮
     * kept a TalkBack / keyboard / UI-automation node whose box overlapped the FAB by 12 px (vc23, 360 dp, list top). The
     * band is now a bottom MARGIN: the ScrollView itself ends 82 dp above the window bottom, every child box is clipped
     * to it, and the FAB (16..74 dp from the bottom) sits 8 dp below it — overlap 0 by construction ([FabBand]).
     * RC3-12's band intercept stays for the padding case but no longer triggers (paddingBottom = 0): the band is empty
     * root space, a tap there reaches no row.
     */
    private fun reserveFabBand(on: Boolean) {
        val band = if (on) dp(act, FabBand.BAND_DP) else 0
        if (scroll.paddingBottom != 0) scroll.setPadding(scroll.paddingLeft, scroll.paddingTop, scroll.paddingRight, 0)
        val lp = scroll.layoutParams as? android.view.ViewGroup.MarginLayoutParams ?: return // 1.0 home10: now in [page]
        if (lp.bottomMargin != band) { lp.bottomMargin = band; scroll.layoutParams = lp }
    }

    // ------------------------------------------------------------------------------- host-card glance (0.5)
    /** Running = this tab shown AND the window visible; anything else stops the loop (W-6: nothing while hidden). */
    private fun glanceActive(): Boolean = windowShown && root.isShown

    private fun connectedIds(): List<String> = main.sessions().filter { it.state == SessionState.CONNECTED }.map { it.id }

    /** (Re)schedules the 60 s loop; [kick] = coming into view: read the due ones now. Never starts an exec by itself. */
    private fun syncGlanceLoop(kick: Boolean = false) {
        root.removeCallbacks(glanceTick)
        if (!glanceActive()) return
        val ids = connectedIds()
        if (ids.isEmpty()) return
        if (kick) { root.post(glanceTick); return }
        val d = RefreshRules.hostCardsDelay(ids, true, { glance.state(it) }, System.currentTimeMillis()) ?: return
        root.postDelayed(glanceTick, d.coerceAtLeast(500L))
    }

    private fun onGlanceTick() {
        if (!glanceActive()) return
        val ids = connectedIds()
        // RefreshRules skips sessions in flight (one exec per session, shared with the Glance tab) and fresh ones (< 60 s)
        for (sid in RefreshRules.hostCardsDue(ids, true, { glance.state(it) }, System.currentTimeMillis())) glance.refresh(sid)
        GlanceHub.prune(act)
        syncGlanceLoop()
    }

    /** Store answer → only that card's line + description (no list rebuild). A failed read keeps the last line. */
    private fun updateGlanceLine(sid: String, st: GlanceState?) {
        val slot = glanceSlots[sid] ?: return
        val snap = st?.snapshot
        if (snap == null) { slot.line.set(null, glanceWords); slot.card.contentDescription = slot.baseA11y; return }
        val line = GlanceText.cardLine(snap)
        slot.line.set(line, glanceWords)
        slot.card.contentDescription = slot.baseA11y + act.getString(R.string.cl_a11y_join) + HostGlanceLine.a11y(act, line, glanceWords)
    }

    // ------------------------------------------------------------------------- quick connect (NEXT_0.5)
    /**
     * The ⚡ pill's TalkBack label follows every query change, Clear search included. SearchBar (ui/kit, C10's) sets it
     * only when the pill turns on; until its own fix lands this keeps it current:
     * on = "Connect to <query>", off = no label. Guarded: the pill is SearchBar's 4th child (icon, edit, clear, pill).
     */
    private fun syncPillA11y() {
        val pill = (if (search.childCount > 3) search.getChildAt(3) else null) as? TextView ?: return
        if (pill === search.edit) return
        pill.contentDescription = if (pill.importantForAccessibility == View.IMPORTANT_FOR_ACCESSIBILITY_YES)
            act.getString(R.string.cl_quick_connect_a11y, query) else null
    }

    private fun savedMatch(q: String): Boolean = stores.hosts.all().any { matches(it, q) }

    /** Typing: a valid / empty / search query clears the hint at once; an error shows after [QuickHint] delays. */
    private fun onQcQuery() {
        root.removeCallbacks(qcShow)
        val hint = QuickHint.of(query, savedMatch(query))
        if (hint == null) { clearQcHint(); return }
        if (qcHint.visibility == View.VISIBLE) { showQcHint(query); return } // already showing: update, no flicker
        qcPending = query
        root.postDelayed(qcShow, hint.delayMs)
    }

    /** Enter / ⚡ on a query that doesn't parse: the text now (any non-empty parse error, destination look or not). */
    private fun qcNow(raw: String) {
        root.removeCallbacks(qcShow)
        val q = QuickConnect.foldFullWidth(raw).trim() // fix49 (UX45B-2)
        val r = QuickConnect.parse(q)
        if (q.isNotEmpty() && r is QuickConnect.Result.Err && r.error.code != com.lulabs.consolu.core.model.ParseErrorCode.EMPTY) {
            setQcText(Fmt.parseError(act, r.error))
        }
    }

    private fun showQcHint(q: String) {
        if (q != query) return
        val hint = QuickHint.of(q, savedMatch(q)) ?: run { clearQcHint(); return }
        setQcText(Fmt.parseError(act, hint.error))
    }

    private fun setQcText(s: String) {
        if (qcHint.text?.toString() != s) {
            qcHint.text = s
            qcHint.contentDescription = act.getString(R.string.p5g_qc_error_a11y, s)
        }
        qcHint.visibility = View.VISIBLE
    }

    private fun clearQcHint() {
        root.removeCallbacks(qcShow)
        qcPending = null
        if (qcHint.visibility != View.GONE) { qcHint.visibility = View.GONE; qcHint.text = null; qcHint.contentDescription = null }
    }

    // ------------------------------------------------------------------------------- FAB vs snack (RC3-12)
    private fun setFabWanted(on: Boolean) {
        if (fabWanted == on) return
        fabWanted = on
        syncFab(animate = false)
    }

    /** A Hosts snack came up (FAB leaves at once) / the last one is gone (FAB returns after [FAB_GRACE_MS]). */
    private fun onSnack(up: Boolean) {
        root.removeCallbacks(fabUnblock)
        if (up) { fabBlocked = true; syncFab(animate = true) } else root.postDelayed(fabUnblock, FAB_GRACE_MS)
    }

    /** Shown = hosts exist and no snack holds it back. Hidden = GONE: not tappable, not focusable, not announced. */
    private fun syncFab(animate: Boolean) {
        val show = fabWanted && !fabBlocked
        fab.animate().cancel()
        fab.pivotX = fab.width.toFloat(); fab.pivotY = fab.height.toFloat()
        if (show) {
            fab.isClickable = true // a cancelled exit animation never ran its end action
            if (fab.visibility != View.VISIBLE) {
                fab.visibility = View.VISIBLE
                if (animate) { fab.alpha = 0f; fab.scaleX = 0.6f; fab.scaleY = 0.6f }
            }
            if (animate) fab.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(Motion.STD).setInterpolator(Motion.decel).start()
            else { fab.alpha = 1f; fab.scaleX = 1f; fab.scaleY = 1f }
            return
        }
        if (fab.visibility != View.VISIBLE) return
        fab.isClickable = false // no tap during the short exit animation
        if (!animate) { fab.visibility = View.GONE; fab.isClickable = true; return }
        fab.animate().alpha(0f).scaleX(0.6f).scaleY(0.6f).setDuration(Motion.FAST).withEndAction {
            fab.isClickable = true
            if (!(fabWanted && !fabBlocked)) fab.visibility = View.GONE
        }.start()
    }

    private fun renderChips(all: List<Host>) {
        chips.removeAllViews()
        if (all.isEmpty()) { chipsScroll.visibility = View.GONE; return }
        val groups = HostFilters.groups(all)
        val pinned = all.count { it.pinned }
        val tags = HostFilters.tagCounts(all)
        if (!HostFilters.chipsWanted(all)) { chipsScroll.visibility = View.GONE; filter = F_ALL; return }
        chipsScroll.visibility = View.VISIBLE
        filter = HostFilters.valid(filter, all)
        fun add(label: String, count: Int, key: String, icon: Int = 0, desc: String? = null): Controls.Chip {
            val c = Controls.Chip(act, label, count, icon)
            c.setSelectedChip(filter == key)
            c.setOnClickListener { Haptics.tick(it); filter = key; render() }
            // 1.0 (home10, "tag counts use plurals"): every chip reads its count as words — 「全部，12 台主機」 / "All, 12 hosts"
            // (cl_a11y_join + p4h_group_hosts), not a bare "All 12"; tag chips keep their own p4h_filter_tag_a11y.
            c.contentDescription = desc ?: com.lulabs.consolu.ui.common.A11y.join(act, label,
                Fmt.plural(act, R.plurals.p4h_group_hosts, count, count))
            chips.addView(c, lp(WRAP, WRAP).m(act, 4, 0, 4, 0))
            return c
        }
        add(act.getString(R.string.cl_filter_all), all.size, F_ALL)
        if (pinned > 0) add(act.getString(R.string.cl_filter_pinned), pinned, F_PINNED, R.drawable.ic_cl_pin)
        for (g in groups) {
            val chip = add(g, all.count { it.group == g }, F_GROUP + g, R.drawable.ic_cl_folder)
            // 0.4 (P-7): long-press a group chip → Rename… / Remove group (Undo); also a TalkBack action.
            chip.setOnLongClickListener { v -> Haptics.longPress(v); HostGroups.groupMenu(act, stores, g) { _, _ -> render() }; true }
            // Keep the chip's checkable semantics (kit delegate) and name the long-press for TalkBack.
            chip.accessibilityDelegate = object : View.AccessibilityDelegate() {
                override fun onInitializeAccessibilityNodeInfo(host: View, info: android.view.accessibility.AccessibilityNodeInfo) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    info.isCheckable = true; info.isChecked = chip.chipSelected
                    info.className = android.widget.CompoundButton::class.java.name
                    info.addAction(android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction(
                        android.view.accessibility.AccessibilityNodeInfo.ACTION_LONG_CLICK, act.getString(R.string.p4h_group_manage_a11y)))
                }
            }
        }
        for ((t, n) in tags) add(t, n, HostFilters.TAG + t, R.drawable.ic_p4h_tag,
            Fmt.plural(act, R.plurals.p4h_filter_tag_a11y, n, t, n)) // ux04fix: "1 host" (emu NIT 19:06)
    }

    // ------------------------------------------------------------------------------------------- host card
    private fun hostRow(h: Host, live: SessionInfo?): SwipeRow {
        // A row inside the section's grouped card (S13a): opaque surface so it covers the swipe layer; the group's
        // outline clips the corners.
        val card = Ui.hbox(act).apply { background = android.graphics.drawable.ColorDrawable(Ui.color(act, R.color.cl_surface)) }
        val row = Ui.hbox(act).apply { gravity = Gravity.TOP }
        // 0.4 (ui04-hosts): a host colour is a 4 dp leading stripe, full row height; text keeps its 14 dp column.
        val color = h.color
        if (color != null) card.addView(HostColors.stripe(act, color), lp(dp(act, 4), MATCH))
        Ui.pad(row, if (color != null) 10 else 14, 13, 4, 13)
        val tile = HostTiles.tile(act, h)
        row.addView(tile, lp(dp(act, 44), dp(act, 44)).m(act, 0, 1, 12, 0))
        val texts = Ui.vbox(act)
        val nameRow = LeadRow(act)
        nameRow.addView(Ui.oneLine(Ui.text(act, h.displayName, Type.CARD_TITLE)), lp(WRAP, WRAP))
        val status = LastResults.status(act, h.id, live)
        // 1.0 fix44 (UX42-2 / SEC42-2): the host's session with an ended shell (Files / a forward keeps the connection)
        val fwdN = endedForwards(live)
        val look = endedLook(live, fwdN)
        val dotState = if (com.lulabs.consolu.ui.sessions.EndedShell.dotOff(look)) Controls.Dot.OFF else status?.let { LastResults.dotOf(it) }
        if (dotState != null) nameRow.addView(Controls.StatusDot(act).apply { set(dotState) }, lp(WRAP, WRAP).m(act, 6, 0, 0, 0))
        if (h.pinned) nameRow.addView(Ui.image(act, R.drawable.ic_cl_pin, R.color.cl_muted, 14), lp(dp(act, 14), dp(act, 14)).m(act, 6, 0, 0, 0))
        texts.addView(nameRow, lp(MATCH, WRAP))
        texts.addView(Ui.oneLine(Ui.monoText(act, Fmt.address(h), 12.5f, R.color.cl_muted)), lp(MATCH, WRAP).m(act, 0, 2, 0, 0))
        // 0.5 glance05: connected hosts only — one muted mono line from the shared Glance store (GONE until a first answer)
        val glanceSid = live?.takeIf { it.state == SessionState.CONNECTED }?.id
        val glanceLine = if (glanceSid != null) HostGlanceLine(act).also {
            texts.addView(it, lp(MATCH, WRAP).m(act, 0, 3, 0, 0))
        } else null
        val badges = FlowRow(act, 6, 6) // wraps instead of clipping at font scale 1.3 on 393 dp
        badges.addView(HostBadges.route(act, h)) // Direct / Cloudflare (shield, mock 01 S13c) / Jump (hop icon, 0.4)
        val tmux = h.effectiveTmux(stores.settings.get())
        if (tmux) badges.addView(Controls.badge(act, act.getString(R.string.cl_badge_tmux), Controls.Tone.OK))
        val (tagsShown, tagsMore) = HostTags.line(h.tags)
        for (t in tagsShown) badges.addView(Controls.badge(act, t, Controls.Tone.TAG).apply { Ui.oneLine(this); maxWidth = dp(act, 132) })
        if (tagsMore > 0) badges.addView(Controls.badge(act, act.getString(R.string.p4h_tags_more, tagsMore), Controls.Tone.TAG))
        if (h.forwards.isNotEmpty()) badges.addView(Controls.badge(act, h.forwards.size.toString(), Controls.Tone.TAG, R.drawable.ic_p4h_forward))
        texts.addView(badges, lp(MATCH, WRAP).m(act, 0, 7, 0, 0))
        row.addView(texts, lp(0, WRAP, 1f))
        val side = Ui.vbox(act).apply { gravity = Gravity.END }
        val endedShell = com.lulabs.consolu.ui.sessions.EndedShell.muted(look)
        val ago = if (live?.isLive == true) act.getString(if (endedShell) R.string.cl_ws_ended else R.string.cl_state_connected) else Fmt.ago(act, h.lastConnectedAt)
        val more = Controls.iconButton(act, R.drawable.ic_cl_more, act.getString(R.string.cl_more), R.color.cl_muted) { actions(h, live) }
        if (ago != null) {
            val agoV = Ui.text(act, ago, Type.Style(12f, 400), if (live?.isLive == true && !endedShell) R.color.cl_ok else R.color.cl_muted)
                .apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }
            // 1.0 (home10b, P-1): at Text size ≥ 1.5× the "3 d" / "Connected" column next to ⋮ took ~110 dp of a 360 dp row and
            // cut the name + address to a few letters — it moves under the address there (the card's description has it).
            // fix44: so does the longer 「Shell ended」 (cl_ws_ended; 「Session ended」 before 1.1) (+ "⇄ n" while a forward listens) at any size.
            if (look == com.lulabs.consolu.ui.sessions.EndedShell.Look.FORWARDING)
                agoV.text = android.text.SpannableStringBuilder(ago).append(act.getString(R.string.cl_sep)).append(forwardsMark(fwdN))
            if (Ui.hugeText(act) || endedShell) texts.addView(agoV, 2, lp(MATCH, WRAP).m(act, 0, 2, 0, 0))
            else side.addView(agoV.apply { Ui.pad(this, 0, 2, 12, 0) }, lp(WRAP, WRAP))
        }
        side.addView(more, lp(dp(act, 48), dp(act, 48)))
        row.addView(side, lp(WRAP, WRAP))
        card.addView(row, lp(0, WRAP, 1f))
        card.background = Ui.ripple(act, card.background, 0f, neutral = true)
        card.isClickable = true; card.isFocusable = true
        // 1.2.39 C74-B (fix101 item 2, test phone 1.2.38 cleanup: a long-press sometimes connected): the press time from the
        // events' own clocks; a click that ends a hold (HoldRules.isHold) opens the menu instead of connecting.
        // 1.2.39 C74-F (rev-vc86 SHOULD-1): the UP's time too, so a later non-touch click (TalkBack / keyboard / switch
        // access) after a touch that ended without a click (long-press, slide-off) never reads a stale hold.
        var heldMs = 0L
        var upAt = 0L
        card.setOnTouchListener { _, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN, MotionEvent.ACTION_CANCEL -> heldMs = 0L
                MotionEvent.ACTION_UP -> { heldMs = ev.eventTime - ev.downTime; upAt = ev.eventTime }
            }
            false
        }
        card.setOnClickListener {
            // 1.2.40 C75-B (item 1): one ConsoluConn line per click with the device timeout and the hold judgement.
            val rawHeld = heldMs
            val held = com.lulabs.consolu.ui.kit.HoldRules.freshHold(heldMs, upAt, android.os.SystemClock.uptimeMillis()); heldMs = 0L
            val lpMs = android.view.ViewConfiguration.getLongPressTimeout().toLong()
            val asHold = com.lulabs.consolu.ui.kit.HoldRules.isHold(held, lpMs)
            try { android.util.Log.i(com.lulabs.consolu.service.SessionManager.CONN_LOG_TAG, com.lulabs.consolu.ui.kit.HoldRules.clickLine(lpMs, rawHeld, held, asHold)) } catch (_: Throwable) {}
            if (asHold) {
                if (OpenGuard.idle(act.stage)) { Haptics.longPress(it); actions(h, live) }
            } else if (OpenGuard.idle(act.stage)) { Haptics.tap(it); act.flow.connect(h) } // RC3-02b: keyboard Enter behind a sheet
        }
        card.setOnLongClickListener { if (OpenGuard.idle(act.stage)) { Haptics.longPress(it); actions(h, live) }; true }
        // TalkBack: one node, full summary, the menu's actions as custom actions.
        val a11y = ArrayList<String>()
        a11y.add(h.displayName); a11y.add(Fmt.address(h))
        a11y.add(HostBadges.routeA11y(act, h) { id -> stores.hosts.get(id)?.displayName })
        if (tmux) a11y.add(act.getString(R.string.cl_badge_tmux))
        if (h.tags.isNotEmpty()) a11y.add(act.getString(R.string.p4h_tags_a11y, h.tags.joinToString(act.getString(R.string.p4h_list_sep))))
        if (h.forwards.isNotEmpty()) a11y.add(Fmt.plural(act, R.plurals.p4h_fwd_count_a11y, h.forwards.size, h.forwards.size))
        if (color != null) a11y.add(act.getString(R.string.p4h_color_a11y, HostColors.name(act, color)))
        if (h.pinned) a11y.add(act.getString(R.string.cl_pinned_a11y))
        when (status) {
            // fix44 (UX42-2): an ended shell is said as such (and its listening forwards), never "connected now"
            HostStatus.Row.OK -> if (live?.isLive == true && endedShell) {
                a11y.add(act.getString(R.string.cl_ws_ended))
                if (look == com.lulabs.consolu.ui.sessions.EndedShell.Look.FORWARDING)
                    a11y.add(Fmt.plural(act, R.plurals.p4p_fwd_on_a11y, fwdN, fwdN))
            } else a11y.add(act.getString(if (live?.isLive == true) R.string.cl_status_live else R.string.cl_status_ok))
            HostStatus.Row.FAILED -> a11y.add(act.getString(R.string.cl_status_err))
            HostStatus.Row.BUSY -> a11y.add(act.getString(R.string.cl_status_busy))
            // fix5 (RC4 NIT): the user's own stop / an unanswered sign-in is not "last connect failed".
            HostStatus.Row.CANCELLED -> a11y.add(act.getString(R.string.cl_status_cancelled))
            HostStatus.Row.TIMED_OUT -> a11y.add(act.getString(R.string.cl_status_timeout))
            HostStatus.Row.STOPPED -> a11y.add(act.getString(R.string.cl_status_stopped))
            null -> {}
        }
        Fmt.agoA11y(act, h.lastConnectedAt)?.let { a11y.add(it) }
        card.contentDescription = a11y.joinToString(act.getString(R.string.cl_a11y_join))
        if (glanceSid != null && glanceLine != null) {
            glanceSlots[glanceSid] = GlanceSlot(glanceLine, card, card.contentDescription.toString())
            updateGlanceLine(glanceSid, glance.state(glanceSid))
        }
        Ui.quiet(texts, tile)
        // 1.0 (home10b, P-2 "swipe-only gestures have accessibility actions"): the card's actions carry both swipes — swipe
        // right = the click action (Connect, or "Open session" while one is live, as flow.connect does), swipe left = Edit
        // (custom action 1); then the ⋮ menu's own actions.
        Ui.a11yActions(card, click = act.getString(if (live?.isLive == true) R.string.cl_open_session else R.string.cl_connect),
            longClick = act.getString(R.string.cl_more), custom = listOf(
            act.getString(R.string.cl_edit) to { openEditor(h.id) },
            act.getString(R.string.cl_duplicate) to { duplicate(h) },
            act.getString(if (h.pinned) R.string.cl_action_unpin else R.string.cl_action_pin) to { pin(h) },
            act.getString(R.string.cl_delete) to { delete(h) },
        ))
        val sw = SwipeRow(act, card)
        sw.radiusDp = 0f
        sw.right = SwipeRow.Action(R.drawable.ic_cl_terminal, act.getString(R.string.cl_connect), R.color.cl_ok, R.color.cl_ok_soft) { act.flow.connect(h) }
        sw.left = SwipeRow.Action(R.drawable.ic_cl_pencil, act.getString(R.string.cl_edit), R.color.cl_accent_text, R.color.cl_accent_soft) { openEditor(h.id) }
        return sw
    }

    private fun actions(h: Host, live: SessionInfo?) {
        if (!OpenGuard.idle(act.stage)) return // RC3-02b
        val items = ArrayList<MenuItem>()
        items.add(MenuItem(R.drawable.ic_cl_terminal, act.getString(if (live?.isLive == true) R.string.cl_open_session else R.string.cl_connect)) { act.flow.connect(h) })
        items.add(MenuItem(R.drawable.ic_cl_pencil, act.getString(R.string.cl_edit)) { openEditor(h.id) })
        items.add(MenuItem(R.drawable.ic_cl_copy, act.getString(R.string.cl_duplicate)) { duplicate(h) })
        items.add(MenuItem(R.drawable.ic_cl_pin, act.getString(if (h.pinned) R.string.cl_action_unpin else R.string.cl_action_pin)) { pin(h) })
        // 0.4 (P-5): read this server's ~/.ssh/config (+ Include) over SFTP → Import preview. Never reads key files.
        items.add(MenuItem(R.drawable.ic_cl_download, act.getString(R.string.p4h_imp_from_server),
            note = act.getString(R.string.p4h_imp_from_server_note)) { ImportFlow.fromServer(act, h) })
        items.add(MenuItem(R.drawable.ic_cl_trash, act.getString(R.string.cl_delete), destructive = true) { delete(h) })
        Menus.show(act.stage, h.displayName, Fmt.address(h), items, HostTiles.tile(act, h))
    }

    /** 0.4 FAB "+": New host / Import SSH config… (paste). */
    private fun addMenu() {
        Menus.show(act.stage, act.getString(R.string.p4h_add_title), null, listOf(
            MenuItem(R.drawable.ic_cl_plus, act.getString(R.string.p4h_add_new), note = act.getString(R.string.p4h_add_new_note)) { openEditor(null) },
            MenuItem(R.drawable.ic_cl_file, act.getString(R.string.p4h_add_import), note = act.getString(R.string.p4h_add_import_note)) { ImportFlow.paste(act) },
        ))
    }

    // ---- keys04 (0.4 P-10): hardware-keyboard chords from MainActivity (ui/kit/ChordSets.MAIN); same calls as the touch path.
    /** Ctrl+N = Add ▸ New host. */
    internal fun keyNewHost() { if (OpenGuard.idle(act.stage)) openEditor(null) }
    /** Ctrl+F / Ctrl+K = the search box (it doubles as quick connect: type user@host). */
    internal fun keySearch() { search.edit.requestFocus(); search.edit.selectAll(); search.showIme() }
    /** Ctrl+I = Add ▸ Import SSH config. */
    internal fun keyImport() { if (OpenGuard.idle(act.stage)) ImportFlow.paste(act) }

    private fun pin(h: Host) {
        stores.hosts.setPinned(h.id, !h.pinned)
        HostSnacks.show(act, act.getString(if (h.pinned) R.string.cl_host_unpinned else R.string.cl_host_pinned, h.displayName))
    }

    private fun duplicate(h: Host) {
        val name = act.getString(R.string.cl_host_copy_name, h.displayName)
        // A saved password belongs to one host (deleting either would delete it): the copy asks instead.
        val auth = if (h.auth is HostAuth.Password) HostAuth.AskEveryTime else h.auth
        val copy = stores.hosts.save(h.copy(id = newId(), name = name, pinned = false, lastConnectedAt = null, auth = auth,
            createdAt = 0L, updatedAt = 0L))
        // RC3-12: HostSnacks = 10 s for 編輯 and no FAB under the snack (a late tap opened a blank 「新增主機」 form).
        HostSnacks.show(act, act.getString(R.string.cl_host_duplicated, copy.displayName), act.getString(R.string.cl_edit),
            onAction = { if (stores.hosts.get(copy.id) != null) openEditor(copy.id) })
    }

    /** Soft delete + Undo snack; the edit screen's delete uses the same [HostUndo] (UX review S8). */
    private fun delete(h: Host) {
        // 0.4: a host others jump through asks first (names them); Undo restores either way.
        HostUndo.confirmIfHop(act, h) { if (HostUndo.delete(act, h)) Haptics.confirm(root) }
    }

    private fun openEditor(id: String?) { if (OpenGuard.launch(HostEditActivity::class.java)) act.startActivity(HostEditActivity.intent(act, id)) }

    // ------------------------------------------------------------------------------------- strips + rows
    private fun renderOpenNow(list: List<SessionInfo>) {
        val see = Controls.textButton(act, act.getString(R.string.cl_see_sessions), R.color.cl_accent_text, Type.BUTTON_SM) { main.goTo(1) }
        see.contentDescription = act.getString(R.string.cl_see_sessions_a11y) // TalkBack: no "›" (fix4-rf H-2)
        listBox.addView(Controls.section(act, act.getString(R.string.cl_open_now), see), lp(MATCH, WRAP))
        val hs = HorizontalScrollView(act).apply { isHorizontalScrollBarEnabled = false; overScrollMode = View.OVER_SCROLL_NEVER }
        val strip = Ui.hbox(act)
        Ui.pad(strip, 12, 0, 4, 4)
        for (s in list.filter { it.isLive }) {
            val c = Ui.hbox(act).apply { gravity = Gravity.CENTER_VERTICAL }
            c.background = Ui.ripple(act, Ui.round(act, Ui.color(act, R.color.cl_surface), 18f, Ui.color(act, R.color.cl_line)), 18f, true)
            Ui.pad(c, 12, 11, 12, 11)
            val ok = s.state == SessionState.CONNECTED
            // 1.0 fix44 (UX42-2 / SEC42-2): an ended shell is muted, and keeps "⇄ n" while a forward still listens
            val fwdN = endedForwards(s)
            val look = endedLook(s, fwdN)
            val lit = ok && !com.lulabs.consolu.ui.sessions.EndedShell.muted(look)
            // 1.0 fix46 (review-ux-vc43 UX43-5): an ENDED shell gets the Sessions card's neutral tile (muted on surface2), not
            // the reconnecting accent one; FORWARDING keeps the accent tile, a lit session the ok one (SessionsTab.kt).
            val (tileFg, tileBg) = when {
                look == com.lulabs.consolu.ui.sessions.EndedShell.Look.ENDED -> R.color.cl_muted to R.color.cl_surface2
                lit -> R.color.cl_tile_ok to R.color.cl_tile_term
                else -> R.color.cl_tile_accent to R.color.cl_tile_term
            }
            c.addView(Controls.tile(act, R.drawable.ic_cl_terminal, tileFg, tileBg, 36, 12f, 20), lp(dp(act, 36), dp(act, 36)))
            val t = Ui.vbox(act)
            t.addView(Ui.oneLine(Ui.text(act, s.host.displayName, Type.ROW_TITLE)))
            val fwd = look == com.lulabs.consolu.ui.sessions.EndedShell.Look.FORWARDING
            val caption: CharSequence = if (fwd) android.text.SpannableStringBuilder(sessionLine(s)).append(act.getString(R.string.cl_sep)).append(forwardsMark(fwdN))
                else sessionLine(s)
            t.addView(Ui.oneLine(Ui.text(act, caption, Type.CAPTION, if (lit) R.color.cl_ok else R.color.cl_muted)), lp(MATCH, WRAP).m(act, 0, 1, 0, 0))
            c.addView(t, lp(0, WRAP, 1f).m(act, 10, 0, 0, 0))
            c.isClickable = true; c.isFocusable = true
            c.setOnClickListener { act.flow.openWorkspace(s.id) }
            val said = if (fwd) com.lulabs.consolu.ui.common.A11y.joinAll(act, listOf(sessionLine(s),
                Fmt.plural(act, R.plurals.p4p_fwd_on_a11y, fwdN, fwdN))) else sessionLine(s)
            c.contentDescription = act.getString(R.string.cl_open_session_a11y, s.host.displayName, said)
            Ui.quiet(t)
            // 1.0 home10 (P-1): the 176 dp chip grows with Text size (up to 1.4×) so the host name isn't cut to "…" at Largest
            val chipW = dp(act, (176 * act.resources.configuration.fontScale.coerceIn(1f, 1.4f)).toInt())
            strip.addView(c, lp(chipW, WRAP).m(act, 0, 0, 8, 0))
        }
        hs.addView(strip, Ui.flp(WRAP, WRAP))
        listBox.addView(hs, lp(MATCH, WRAP).m(act, 0, 0, 0, 4))
    }

    private fun sessionLine(s: SessionInfo): String {
        val st = Fmt.stateLabel(act, s)
        return if (s.state == SessionState.CONNECTED && s.tmux) act.getString(R.string.cl_join_dot, st, act.getString(R.string.cl_badge_tmux)) else st
    }

    private fun quickRow(q: String): View {
        val card = Controls.card(act)
        // 1.0 fix46 (review-ux-vc43 UX43-3): a StackRow — at large text 「Save as host」 goes under the text when 「Connect to」
        // (the template's own words; the typed address may still be ellipsized) or a word of the sub-line wouldn't fit
        // beside it whole (「Conne…」, 「con / nect」 at Largest 360). Default size: side by side as before.
        val r = StackRow(act)
        Ui.pad(r, 14, 10, 6, 10)
        r.addView(Controls.tile(act, R.drawable.ic_cl_zap, R.color.cl_accent_text, R.color.cl_accent_soft, 40, 13f, 20), lp(dp(act, 40), dp(act, 40)))
        val t = Ui.vbox(act)
        val target = (QuickConnect.parse(q) as? QuickConnect.Result.Ok)?.target
        val label = target?.toString() ?: q
        val titleV = Ui.oneLine(Ui.text(act, act.getString(R.string.cl_quick_connect_row, label), Type.ROW_TITLE))
        // 1.1 fix47 (review-ux-vc44 UX44-1): at Largest (where the row stacks) the title may take 2 lines, so the typed
        // address's end (last octet, host, port) shows; it breaks after 「Connect to」 / 「連線到」 and keeps END as the last resort.
        titleV.maxLines = if (Ui.hugeText(act)) 2 else 1
        t.addView(titleV)
        val subV = Ui.text(act, act.getString(R.string.cl_quick_connect_row_sub), Type.CAPTION, R.color.cl_muted)
        t.addView(subV, lp(MATCH, WRAP).m(act, 0, 2, 0, 0))
        r.addView(t, lp(0, WRAP, 1f).m(act, 12, 0, 4, 0))
        Ui.quiet(t)
        // 1.0 fix46b (F43b-2): the part that must fit beside the button is 「Connect to」 + the target's first characters + '…'
        // (QuickRowRules.peek) — with room for 「Connect to」 only, the END ellipsis left 「Connect …」 and no target
        r.texts(t, subV).whole(titleV to act.getString(R.string.cl_quick_connect_row, QuickRowRules.peek(label)))
        r.stackable(Controls.textButton(act, act.getString(R.string.cl_quick_connect_save), R.color.cl_accent_text, Type.BUTTON_SM) {
            if (OpenGuard.idle(act.stage) && OpenGuard.launch(HostEditActivity::class.java)) act.startActivity(HostEditActivity.prefill(act, target?.username, target?.hostname, target?.port))
        })
        card.addView(r, lp(MATCH, WRAP))
        card.background = Ui.ripple(act, card.background, Ui.R_CARD, neutral = true)
        card.isClickable = true; card.isFocusable = true
        card.contentDescription = act.getString(R.string.cl_quick_connect_a11y, label)
        card.setOnClickListener { act.flow.quickConnect(q); search.hideIme() }
        return card
    }

    private fun swipeTip(): View {
        val card = Controls.card(act)
        val r = Ui.hbox(act).apply { gravity = Gravity.CENTER_VERTICAL }
        Ui.pad(r, 14, 8, 6, 8)
        r.addView(Ui.image(act, R.drawable.ic_cl_swipe, R.color.cl_accent_text, 22), lp(dp(act, 22), dp(act, 22)))
        r.addView(Ui.text(act, act.getString(R.string.cl_swipe_tip), Type.BODY_SM, R.color.cl_text), lp(0, WRAP, 1f).m(act, 12, 0, 4, 0))
        r.addView(Controls.textButton(act, act.getString(R.string.cl_got_it), R.color.cl_accent_text, Type.BUTTON_SM) {
            prefs.swipeTipSeen = true; render()
        })
        card.addView(r, lp(MATCH, WRAP))
        return card
    }

    private fun firstRun(): View {
        val es = EmptyState(act)
        es.set(R.drawable.ic_cl_server, act.getString(R.string.cl_empty_hosts_title), act.getString(R.string.cl_empty_hosts_body))
        es.action(Controls.primary(act, act.getString(R.string.cl_empty_hosts_cta), R.drawable.ic_cl_plus) { if (OpenGuard.idle(act.stage)) openEditor(null) })
        es.action(Controls.ghost(act, act.getString(R.string.p4h_add_import)) { if (OpenGuard.idle(act.stage)) ImportFlow.paste(act) })
        val tip = Controls.card(act, 18f)
        val tc = Ui.vbox(act)
        Ui.pad(tc, 16, 14, 16, 14)
        val th = Ui.hbox(act).apply { gravity = Gravity.CENTER_VERTICAL }
        th.addView(Ui.image(act, R.drawable.ic_cl_zap, R.color.cl_accent_text, 18), lp(dp(act, 18), dp(act, 18)))
        th.addView(Ui.text(act, act.getString(R.string.cl_empty_hosts_tip_title), Type.ROW_TITLE), lp(0, WRAP, 1f).m(act, 8, 0, 0, 0))
        tc.addView(th, lp(MATCH, WRAP))
        tc.addView(Ui.text(act, act.getString(R.string.cl_empty_hosts_tip), Type.BODY_SM, R.color.cl_muted).apply { setLineSpacing(0f, 1.2f) },
            lp(MATCH, WRAP).m(act, 0, 6, 0, 0))
        val ex = act.getString(R.string.cl_empty_hosts_tip_example)
        val exChip = Ui.monoText(act, ex, 13f, R.color.cl_accent_text).apply {
            // 40 dp pill drawn inside a 48 dp touch target (inset background), grows with font scale.
            background = android.graphics.drawable.InsetDrawable(
                Ui.ripple(act, Ui.round(act, Ui.color(act, R.color.cl_surface2), 12f), 12f, true), 0, dp(act, 4), 0, dp(act, 4))
            Ui.pad(this, 12, 12, 12, 12)
            gravity = Gravity.CENTER_VERTICAL
            minHeight = dp(act, 48)
            isClickable = true; isFocusable = true
            setOnClickListener { search.edit.setText(ex); search.edit.setSelection(ex.length); search.edit.requestFocus(); search.showIme() }
        }
        val exWrap = FrameLayout(act).apply { minimumHeight = dp(act, 48) }
        exWrap.addView(exChip, Ui.flp(WRAP, WRAP, Gravity.CENTER_VERTICAL or Gravity.START))
        tc.addView(exWrap, lp(MATCH, WRAP).m(act, 0, 4, 0, 0))
        tip.addView(tc, lp(MATCH, WRAP))
        es.extra.addView(tip, lp(MATCH, WRAP))
        val cfLine = Ui.hbox(act).apply { gravity = Gravity.TOP }
        cfLine.addView(Ui.image(act, R.drawable.ic_cl_cloud, R.color.cl_access, 18), lp(dp(act, 18), dp(act, 18)).m(act, 0, 1, 0, 0))
        cfLine.addView(Ui.text(act, act.getString(R.string.cl_empty_hosts_cf), Type.CAPTION, R.color.cl_muted).apply { setLineSpacing(0f, 1.2f) },
            lp(0, WRAP, 1f).m(act, 8, 0, 0, 0))
        es.extra.addView(cfLine, lp(MATCH, WRAP).m(act, 4, 14, 4, 0))
        val wrap = FrameLayout(act)
        // BUG-01 (rc3-fix): MATCH, not WRAP. A WRAP-wide vertical LinearLayout with MATCH children sizes itself from its
        // non-MATCH children only (the 72 dp tile), then squeezes every MATCH child to that width. EmptyState caps itself
        // at 380 dp in onMeasure, and the gravity still centres it on wide screens.
        wrap.addView(es, Ui.flp(MATCH, WRAP, Gravity.CENTER_HORIZONTAL))
        return wrap
    }

    private fun sortSheet() {
        if (!OpenGuard.idle(act.stage)) return // RC3-02b: one sort sheet, however often Space / Enter hits the icon
        val sh = Sheet(act.stage)
        sh.header(act.getString(R.string.cl_sort_title))
        val opts = listOf(R.string.cl_sort_recent, R.string.cl_sort_name, R.string.cl_sort_added)
        val rows = ArrayList<RadioRow>()
        opts.forEachIndexed { i, id ->
            val r = RadioRow(act, act.getString(id), null)
            r.checked = prefs.sortOrder == i
            r.setOnClickListener { Haptics.tick(it); prefs.sortOrder = i; rows.forEachIndexed { j, rr -> rr.checked = j == i }; render(); sh.dismiss() }
            rows.add(r)
            sh.body.addView(r, lp(MATCH, WRAP))
        }
        sh.body.addView(Ui.space(act, 0, 10))
        sh.show()
    }

    companion object {
        private const val F_ALL = "all"
        private const val F_PINNED = "pinned"
        private const val F_GROUP = "g:"
        /** RC3-12: the FAB stays away this long after the last Hosts snack is gone (a tap aimed at its action lands on nothing). */
        const val FAB_GRACE_MS = 1_000L
    }
}

package com.lulabs.consolu.ui.snippets

import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ScrollView
import com.lulabs.consolu.R
import com.lulabs.consolu.core.model.Host
import com.lulabs.consolu.core.model.Snippet
import com.lulabs.consolu.core.power.SnippetTemplate
import com.lulabs.consolu.service.SessionInfo
import com.lulabs.consolu.ui.MainActivity
import com.lulabs.consolu.ui.Tab
import com.lulabs.consolu.ui.common.MenuItem
import com.lulabs.consolu.ui.common.Menus
import com.lulabs.consolu.ui.hosts.OpenGuard
import com.lulabs.consolu.ui.kit.BigHeader
import com.lulabs.consolu.ui.kit.Controls
import com.lulabs.consolu.ui.kit.EmptyState
import com.lulabs.consolu.ui.kit.Fab
import com.lulabs.consolu.ui.kit.Haptics
import com.lulabs.consolu.ui.kit.OverlayFocus
import com.lulabs.consolu.ui.kit.SwipeRow
import com.lulabs.consolu.ui.kit.Type
import com.lulabs.consolu.ui.kit.Ui
import com.lulabs.consolu.ui.kit.Ui.MATCH
import com.lulabs.consolu.ui.kit.Ui.WRAP
import com.lulabs.consolu.ui.kit.Ui.dp
import com.lulabs.consolu.ui.kit.Ui.lp
import com.lulabs.consolu.ui.kit.Ui.m
import com.lulabs.consolu.ui.port.Backend
import com.lulabs.consolu.ui.common.Fmt

/**
 * Snippets tab (0.4 "Power", lane ui04-power; POWER_CONTRACT §4, DESIGN §2): saved commands with search and scope chips
 * (All · Global · one chip per host that has snippets of its own — the tab has no single host context; the workspace
 * picker is the "this host" view). Rows: name, first line of the command in mono, scope badge. Tap = edit; swipe right
 * = Run separately on…, swipe left = Edit (ux-0.4 N11: same as Hosts); ⋮ / long-press / TalkBack actions = Edit ·
 * Run separately on… · Duplicate · Delete (Undo).
 * "New snippet" FAB; the empty state teaches `{{variables}}` with one example.
 */
class SnippetsTab(main: MainActivity) : Tab(main) {
    private val act = main
    private val stores = Backend.stores(act)
    private val root = FrameLayout(act)
    override val view: View get() = root
    /**
     * 1.0 S1 (settings10): the status-bar inset is the ScrollView's top padding (it was the column's, so rows scrolled up
     * under the status bar stayed visible). Rows scrolled into that padding are clipped (clipToPadding), so a press that
     * starts there reaches no row (as HostsTab, review-sec-vc33 NIT 3); the same for a bottom padding, should one appear.
     */
    private val scroll = object : ScrollView(act) {
        override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
            if (ev.actionMasked == MotionEvent.ACTION_DOWN && paddingTop > 0 && ev.y < paddingTop) return true
            if (ev.actionMasked == MotionEvent.ACTION_DOWN && paddingBottom > 0 && ev.y >= height - paddingBottom) return true
            return super.onInterceptTouchEvent(ev)
        }
    }
    private val header = BigHeader(act, act.getString(R.string.cl_snippets_title))
    private val search = SnipSearch(act)
    private val chipsScroll = HorizontalScrollView(act)
    private val chips = Ui.hbox(act)
    private val listBox = Ui.vbox(act)
    private val fab = Fab(act, act.getString(R.string.p4p_snip_new), R.drawable.ic_cl_plus)
    private var query = ""
    private var scope = SnippetText.Scope.ALL
    private var scopeHost: String? = null

    init {
        header.actions.addView(Controls.iconButton(act, R.drawable.ic_cl_gear, act.getString(R.string.cl_settings), R.color.cl_text) {
            if (OpenGuard.idle(act.stage)) main.openSettings()
        })
        val col = Ui.vbox(act)
        col.addView(header, lp(MATCH, WRAP))
        search.onQuery = { q -> query = q.trim(); render() }
        col.addView(search, lp(MATCH, WRAP).m(act, 16, 6, 16, 4))
        chipsScroll.isHorizontalScrollBarEnabled = false
        chipsScroll.overScrollMode = View.OVER_SCROLL_NEVER
        Ui.pad(chips, 12, 0, 12, 0)
        chipsScroll.addView(chips, Ui.flp(WRAP, WRAP))
        col.addView(chipsScroll, lp(MATCH, WRAP).m(act, 0, 2, 0, 2))
        col.addView(listBox, lp(MATCH, WRAP))
        scroll.addView(col, Ui.flp(MATCH, WRAP))
        scroll.isFillViewport = true
        scroll.overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
        scroll.clipToPadding = true // the list stops above the FAB band (as Hosts, NIT-06)
        // 1.0 S1 (settings10): the top inset moves to the ScrollView. padForInsets resets the padding on every insets
        // dispatch, so the FAB band is no longer bottom padding (it would be wiped) but the ScrollView's bottom margin
        // (reserveFabBand, as HostsTab's 0.5 D-1).
        Ui.padForInsets(scroll, top = true, bottom = false, sides = false)
        Ui.padForInsets(root, top = false, bottom = false, sides = true)
        root.addView(scroll, Ui.flp(MATCH, MATCH))
        fab.setOnClickListener { if (OpenGuard.idle(act.stage)) { Haptics.tap(it); SnippetEditor.open(act, null) } }
        fab.contentDescription = act.getString(R.string.p4p_snip_new)
        root.addView(fab, Ui.flp(WRAP, dp(act, 58), Gravity.BOTTOM or Gravity.END).m(act, 0, 0, 18, 16))
        scroll.setOnScrollChangeListener { _, _, y, _, oy ->
            if (y > oy + 8) fab.setExtended(false) else if (y < oy - 8 || y == 0) fab.setExtended(true)
        }
        render()
    }

    override fun onShown() { search.edit.isFocusedByDefault = true; render() }
    override fun onHidden() { search.edit.isFocusedByDefault = false }
    override fun onResumeTab() { render() }
    override fun onStoresChanged() { if (view.visibility == View.VISIBLE) render() }
    override fun onSessions(list: List<SessionInfo>) {}
    override fun onReselect() {
        if (scroll.scrollY > 0) scroll.smoothScrollTo(0, 0)
        else if (search.visibility == View.VISIBLE) { search.edit.requestFocus(); search.showIme() }
    }

    // ---------------------------------------------------------------------------------------------- render
    /** Rebuilds chips + list; with a keyboard, focus stays at the same index (as HostsTab, fix4-rf H-1). */
    private fun render() {
        val keep = if (root.isInTouchMode) -1 else focusables().indexOfFirst { it.hasFocus() }
        renderList()
        if (keep < 0 || focusables().any { it.hasFocus() }) return
        val now = focusables()
        (now.getOrNull(keep) ?: now.lastOrNull() ?: search.edit).requestFocus()
    }

    private fun focusables(): List<View> = ArrayList<View>().also {
        OverlayFocus.collect(chipsScroll, it)
        OverlayFocus.collect(listBox, it)
    }

    private fun renderList() {
        val all = stores.snippets.all()
        val hosts = stores.hosts.sorted()
        header.sub(if (all.isEmpty()) null else Fmt.plural(act, R.plurals.p4p_snip_count, all.size, all.size))
        listBox.removeAllViews()
        renderChips(all, hosts)
        if (all.isEmpty()) {
            fab.visibility = View.GONE
            reserveFabBand(false)
            search.visibility = View.GONE
            listBox.addView(firstRun(), lp(MATCH, WRAP).m(act, 0, 8, 0, 24))
            return
        }
        search.visibility = View.VISIBLE
        fab.visibility = View.VISIBLE
        reserveFabBand(true)
        val shown = SnippetText.filter(all, query, scope, scopeHost)
        if (shown.isEmpty()) {
            val es = EmptyState(act)
            if (query.isNotEmpty()) es.set(R.drawable.ic_cl_search, act.getString(R.string.p4p_snip_none_match, query),
                act.getString(R.string.p4p_snip_none_match_body), R.color.cl_muted, R.color.cl_surface2)
            else es.set(R.drawable.ic_cl_snippet, act.getString(R.string.p4p_snip_none_scope), null, R.color.cl_muted, R.color.cl_surface2)
            listBox.addView(es, lp(MATCH, WRAP).apply { gravity = Gravity.CENTER_HORIZONTAL })
            return
        }
        val byId = hosts.associateBy { it.id }
        listBox.addView(Ui.space(act, 0, 6))
        val group = Controls.card(act)
        shown.forEachIndexed { i, s ->
            if (i > 0) group.addView(View(act).apply { setBackgroundColor(Ui.color(act, R.color.cl_line)); Ui.quiet(this) }, lp(MATCH, 1))
            group.addView(row(s, byId), lp(MATCH, WRAP))
        }
        listBox.addView(group, Controls.cardLp(act))
        listBox.addView(Ui.space(act, 0, 16))
    }

    /**
     * The FAB band (58 dp FAB + 16 dp below + 8 dp gap = 82 dp, the same band as Hosts' FabBand.BAND_DP) is the
     * ScrollView's bottom MARGIN (1.0 S1, settings10): padding would be reset by the top-inset padForInsets, and a margin
     * clips every row box above the FAB (no overlapping ⋮ node, HostsTab 0.5 D-1). A tap in the empty band reaches no row.
     */
    private fun reserveFabBand(on: Boolean) {
        val band = if (on) dp(act, FAB_BAND_DP) else 0
        if (scroll.paddingBottom != 0) scroll.setPadding(scroll.paddingLeft, scroll.paddingTop, scroll.paddingRight, 0)
        val lp = scroll.layoutParams as? FrameLayout.LayoutParams ?: return
        if (lp.bottomMargin != band) { lp.bottomMargin = band; scroll.layoutParams = lp }
    }

    /** All · Global · a chip per saved host that has snippets of its own (shown only when there's something to split). */
    private fun renderChips(all: List<Snippet>, hosts: List<Host>) {
        chips.removeAllViews()
        val owners = hosts.filter { h -> all.any { h.id in it.hostIds } }
        if (all.isEmpty() || owners.isEmpty() || (all.none { it.isGlobal } && owners.size < 2)) {
            chipsScroll.visibility = View.GONE
            scope = SnippetText.Scope.ALL; scopeHost = null
            return
        }
        if (scope == SnippetText.Scope.HOST && owners.none { it.id == scopeHost }) { scope = SnippetText.Scope.ALL; scopeHost = null }
        chipsScroll.visibility = View.VISIBLE
        fun add(label: CharSequence, count: Int, icon: Int, on: Boolean, a11y: CharSequence?, pick: () -> Unit) {
            val chip = Controls.Chip(act, label, count, icon)
            chip.labelV.maxWidth = dp(act, 180); chip.labelV.maxLines = 1; chip.labelV.ellipsize = android.text.TextUtils.TruncateAt.END
            chip.setSelectedChip(on)
            if (a11y != null) chip.contentDescription = a11y.toString() + act.getString(R.string.cl_a11y_join) + count.toString()
            chip.setOnClickListener { Haptics.tick(it); pick(); render() }
            chips.addView(chip, lp(WRAP, WRAP).m(act, 0, 0, 6, 0))
        }
        add(act.getString(R.string.p4p_snip_scope_all), all.size, 0, scope == SnippetText.Scope.ALL, null) {
            scope = SnippetText.Scope.ALL; scopeHost = null
        }
        val globals = all.count { it.isGlobal }
        if (globals > 0) add(act.getString(R.string.p4p_snip_scope_global), globals, R.drawable.ic_cl_globe, scope == SnippetText.Scope.GLOBAL, null) {
            scope = SnippetText.Scope.GLOBAL; scopeHost = null
        }
        for (h in owners) {
            val n = all.count { h.id in it.hostIds }
            add(h.displayName, n, R.drawable.ic_cl_server, scope == SnippetText.Scope.HOST && scopeHost == h.id,
                act.getString(R.string.p4p_snip_scope_host_a11y, h.displayName)) {
                scope = SnippetText.Scope.HOST; scopeHost = h.id
            }
        }
    }

    // ---------------------------------------------------------------------------------------------- rows
    private fun scopeBadge(s: Snippet, byId: Map<String, Host>): View? {
        val mine = s.hostIds.mapNotNull { byId[it] }
        return when {
            s.isGlobal -> null // the common case stays quiet; the Global chip + the a11y text say it
            mine.size == 1 -> Controls.badge(act, mine[0].displayName, Controls.Tone.TAG, R.drawable.ic_cl_server).also { Ui.oneLine(it); it.maxWidth = dp(act, 200) }
            else -> Controls.badge(act, Fmt.plural(act, R.plurals.p4p_snip_badge_hosts, mine.size, mine.size), Controls.Tone.TAG,
                R.drawable.ic_cl_server)
        }
    }

    private fun scopeText(s: Snippet, byId: Map<String, Host>): String {
        val mine = s.hostIds.mapNotNull { byId[it] }
        return when {
            s.isGlobal -> act.getString(R.string.p4p_snip_badge_global)
            mine.size == 1 -> mine[0].displayName
            else -> Fmt.plural(act, R.plurals.p4p_snip_badge_hosts, mine.size, mine.size)
        }
    }

    private fun row(s: Snippet, byId: Map<String, Host>): SwipeRow {
        val card = Ui.vbox(act).apply { background = android.graphics.drawable.ColorDrawable(Ui.color(act, R.color.cl_surface)) }
        val r = Ui.hbox(act).apply { gravity = Gravity.CENTER_VERTICAL; minimumHeight = dp(act, 68) }
        Ui.pad(r, 14, 10, 4, 10)
        r.addView(Controls.tile(act, R.drawable.ic_cl_snippet, R.color.cl_accent_text, R.color.cl_accent_soft, 40, 13f, 20),
            lp(dp(act, 40), dp(act, 40)).m(act, 0, 0, 14, 0))
        val t = Ui.vbox(act)
        // 1.0 P-1 (settings10): at Text size Large/Largest the name gets 2 lines and the badges stack (one row of scope +
        // Runs + "3 lines" badges overflowed a 360 dp card at 2.0x).
        val big = act.resources.configuration.fontScale > 1.15f
        t.addView(Ui.oneLine(Ui.text(act, s.name, Type.ROW_TITLE)).apply { if (big) maxLines = 2 }, lp(MATCH, WRAP))
        val first = SnippetText.firstLine(s.body)
        val lines = SnippetText.lineCount(s.body)
        t.addView(Ui.oneLine(Ui.monoText(act, first, 12.5f, R.color.cl_muted)), lp(MATCH, WRAP).m(act, 0, 3, 0, 0))
        val badges = (if (big) Ui.vbox(act) else Ui.hbox(act)).apply { gravity = if (big) Gravity.START else Gravity.CENTER_VERTICAL }
        fun badgeLp(end: Int) = lp(WRAP, WRAP).m(act, 0, if (big && badges.childCount > 0) 4 else 0, end, 0)
        scopeBadge(s, byId)?.let { badges.addView(it, badgeLp(6)) }
        if (s.sendEnter) badges.addView(Controls.badge(act, act.getString(R.string.p4p_snip_badge_run), Controls.Tone.ACCENT, R.drawable.ic_p4p_play),
            badgeLp(6))
        if (lines > 1) badges.addView(Ui.text(act, Fmt.plural(act, R.plurals.p4p_snip_lines, lines, lines), Type.CAPTION, R.color.cl_muted),
            badgeLp(0))
        if (badges.childCount > 0) t.addView(badges, lp(MATCH, WRAP).m(act, 0, 6, 0, 0))
        r.addView(t, lp(0, WRAP, 1f))
        val more = Controls.iconButton(act, R.drawable.ic_cl_more, act.getString(R.string.cl_more), R.color.cl_muted) {
            if (OpenGuard.idle(act.stage)) actions(s)
        }
        r.addView(more, lp(dp(act, 48), dp(act, 48)).m(act, 4, 0, 0, 0))
        Ui.quiet(t)
        card.addView(r, lp(MATCH, WRAP))
        card.background = Ui.ripple(act, card.background, 0f, neutral = true)
        card.isClickable = true; card.isFocusable = true
        card.setOnClickListener { if (OpenGuard.idle(act.stage)) { Haptics.tap(it); SnippetEditor.open(act, s) } }
        card.setOnLongClickListener { if (OpenGuard.idle(act.stage)) { Haptics.longPress(it); actions(s) }; true }
        val a11y = arrayListOf(s.name, first, scopeText(s, byId))
        if (s.sendEnter) a11y.add(act.getString(R.string.p4p_snip_badge_run))
        if (lines > 1) a11y.add(Fmt.plural(act, R.plurals.p4p_snip_lines, lines, lines))
        card.contentDescription = a11y.joinToString(act.getString(R.string.cl_a11y_join))
        Ui.a11yActions(card, click = act.getString(R.string.cl_edit), longClick = act.getString(R.string.cl_more), custom = listOf(
            act.getString(R.string.p4p_snip_run_on) to { SnippetActions.runOn(act, s) },
            act.getString(R.string.cl_duplicate) to { SnippetActions.duplicate(act, s) },
            act.getString(R.string.cl_delete) to { SnippetActions.delete(act, s) },
        ))
        val sw = SwipeRow(act, card)
        sw.right = SwipeRow.Action(R.drawable.ic_p4p_play, act.getString(R.string.p4p_snip_run_on), R.color.cl_ok, R.color.cl_ok_soft) {
            SnippetActions.runOn(act, s)
        }
        // ux-0.4 N11 (ux04fix): swipe left = Edit, as on Hosts (it was Delete); Delete stays in ⋮ / long-press / TalkBack.
        sw.left = SwipeRow.Action(R.drawable.ic_cl_pencil, act.getString(R.string.cl_edit), R.color.cl_accent_text, R.color.cl_accent_soft) {
            SnippetEditor.open(act, s)
        }
        return sw
    }

    private fun actions(s: Snippet) {
        Menus.show(act.stage, s.name, SnippetText.firstLine(s.body), listOf(
            MenuItem(R.drawable.ic_cl_pencil, act.getString(R.string.cl_edit)) { SnippetEditor.open(act, s) },
            MenuItem(R.drawable.ic_p4p_play, act.getString(R.string.p4p_snip_run_on)) { SnippetActions.runOn(act, s) },
            MenuItem(R.drawable.ic_cl_copy, act.getString(R.string.cl_duplicate)) { SnippetActions.duplicate(act, s) },
            MenuItem(R.drawable.ic_cl_trash, act.getString(R.string.cl_delete), destructive = true) { SnippetActions.delete(act, s) },
        ), Controls.tile(act, R.drawable.ic_cl_snippet, R.color.cl_accent_text, R.color.cl_accent_soft, 40, 13f, 20))
    }

    // ---------------------------------------------------------------------------------------- first run
    /** Teaches `{{variables}}` with one example (highlighted as the editor shows it) and offers "New snippet". */
    private fun firstRun(): View {
        val es = EmptyState(act).set(R.drawable.ic_cl_snippet, act.getString(R.string.p4p_snip_empty_title), act.getString(R.string.p4p_snip_empty_body))
        val ex = Controls.card(act, 18f)
        Ui.pad(ex, 16, 12, 16, 14)
        ex.addView(Ui.text(act, act.getString(R.string.p4p_snip_empty_example_label), Type.LABEL, R.color.cl_muted), lp(MATCH, WRAP))
        val code = SnippetSheets.previewBox(act)
        val sample = act.getString(R.string.p4p_snip_empty_example)
        val sp = android.text.SpannableString(sample)
        val fg = Ui.color(act, R.color.cl_accent_text)
        val bg = Ui.over(Ui.color(act, R.color.cl_accent_soft), Ui.color(act, R.color.cl_surface2))
        for (v in SnippetTemplate.spans(sample)) {
            sp.setSpan(android.text.style.ForegroundColorSpan(fg), v.start, v.end, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            sp.setSpan(android.text.style.BackgroundColorSpan(bg), v.start, v.end, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        code.text = sp
        code.maxLines = 4
        ex.addView(code, lp(MATCH, WRAP).m(act, 0, 8, 0, 8))
        ex.addView(Ui.text(act, act.getString(R.string.p4p_snip_empty_example_note), Type.BODY_SM, R.color.cl_muted).apply { setLineSpacing(0f, 1.2f) },
            lp(MATCH, WRAP))
        es.extra.addView(ex, lp(MATCH, WRAP))
        es.action(Controls.primary(act, act.getString(R.string.p4p_snip_new), R.drawable.ic_cl_plus) {
            if (OpenGuard.idle(act.stage)) SnippetEditor.open(act, null)
        })
        val wrap = FrameLayout(act)
        wrap.addView(es, Ui.flp(MATCH, WRAP, Gravity.CENTER_HORIZONTAL)) // BUG-01: MATCH (see HostsTab.firstRun)
        return wrap
    }

    private companion object {
        /** FAB 58 dp + 16 dp bottom margin + 8 dp gap (= ui/hosts FabBand.BAND_DP; kept local: that file is home10's). */
        const val FAB_BAND_DP = 58 + 16 + 8
    }
}

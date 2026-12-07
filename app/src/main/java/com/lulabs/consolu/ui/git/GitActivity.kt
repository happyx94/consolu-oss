package com.lulabs.consolu.ui.git

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import android.widget.TextView
import com.lulabs.consolu.R
import com.lulabs.consolu.core.edit.DiffResult
import com.lulabs.consolu.core.sftp.SftpPaths
import com.lulabs.consolu.core.ws.GitArea
import com.lulabs.consolu.core.ws.GitCommands
import com.lulabs.consolu.core.ws.GitCommit
import com.lulabs.consolu.core.ws.GitEntry
import com.lulabs.consolu.core.ws.GitParser
import com.lulabs.consolu.core.ws.GitProbe
import com.lulabs.consolu.core.ws.GitRelTime
import com.lulabs.consolu.core.ws.GitStatus
import com.lulabs.consolu.core.ws.WsArgError
import com.lulabs.consolu.core.ws.WsCommand
import com.lulabs.consolu.service.ExecOutput
import com.lulabs.consolu.service.SessionInfo
import com.lulabs.consolu.service.SessionListener
import com.lulabs.consolu.service.SessionState
import com.lulabs.consolu.ui.common.A11y
import com.lulabs.consolu.ui.common.BaseActivity
import com.lulabs.consolu.ui.common.Bg
import com.lulabs.consolu.ui.common.Fmt
import com.lulabs.consolu.ui.common.KitRules
import com.lulabs.consolu.ui.common.ThemeApply
import com.lulabs.consolu.ui.edit.EditorLauncher
import com.lulabs.consolu.ui.edit.save.DiffView
import com.lulabs.consolu.ui.git.model.GitBadge
import com.lulabs.consolu.ui.git.model.GitBadges
import com.lulabs.consolu.ui.git.model.GitCap
import com.lulabs.consolu.ui.git.model.GitErrorText
import com.lulabs.consolu.ui.git.model.GitFilterGuard
import com.lulabs.consolu.ui.git.model.GitHeader
import com.lulabs.consolu.ui.git.model.GitHeaderModel
import com.lulabs.consolu.ui.git.model.GitHistory
import com.lulabs.consolu.ui.git.model.GitLink
import com.lulabs.consolu.ui.git.model.GitOpen
import com.lulabs.consolu.ui.git.model.GitSections
import com.lulabs.consolu.ui.git.model.GitShowModel
import com.lulabs.consolu.ui.git.model.ParsedDiff
import com.lulabs.consolu.ui.git.model.ShowPage
import com.lulabs.consolu.ui.git.model.UnifiedDiff
import com.lulabs.consolu.ui.git.model.ConflictKind
import com.lulabs.consolu.ui.kit.AppBar
import com.lulabs.consolu.ui.kit.CSwitch
import com.lulabs.consolu.ui.kit.Controls
import com.lulabs.consolu.ui.kit.EmptyState
import com.lulabs.consolu.ui.kit.FullScreen
import com.lulabs.consolu.ui.kit.Segmented
import com.lulabs.consolu.ui.kit.Sheet
import com.lulabs.consolu.ui.kit.Type
import com.lulabs.consolu.ui.kit.Ui
import com.lulabs.consolu.ui.kit.Ui.MATCH
import com.lulabs.consolu.ui.kit.Ui.WRAP
import com.lulabs.consolu.ui.kit.Ui.dp
import com.lulabs.consolu.ui.kit.Ui.lp
import com.lulabs.consolu.ui.kit.Ui.m
import com.lulabs.consolu.ui.kit.spinner
import com.lulabs.consolu.ui.port.Backend
import com.lulabs.consolu.ui.workspace.WorkspaceEntry
import com.lulabs.consolu.ui.workspace.WorkspaceNav
import java.text.NumberFormat

/*
 * Consolu 0.5 lane tools05 — read-only Git view (WORKSPACE_CONTRACT W-9). Every server command comes from ws-core05's
 * GitCommands builders (status / diff / untrackedFile / log / show), run with SessionManager.exec under the builder's own
 * timeout (15 s) and output cap (status 4 MiB, diff + show 1 MiB, untracked 256 KiB + 1). Nothing here writes to the repo;
 * git never runs with sudo (W-3). "Dubious ownership" only TYPES WsTyped.gitSafeDirectory (via the GitProbe's
 * fixCommand) into the terminal with no Enter, through C10's WorkspaceEntry.typeInTerminal seam (W-4 / W-5).
 * Pure logic (sections, badges, header, unified-diff parser, commit pages): ui/git/model, JVM-tested.
 */
class GitActivity : BaseActivity() {
    val navSessionId: String? get() = intent?.getStringExtra(EXTRA_SESSION)
    val navHostId: String? get() = intent?.getStringExtra(EXTRA_HOST)

    private val main = Handler(Looper.getMainLooper())
    private lateinit var sessionId: String
    private lateinit var hostId: String
    private lateinit var dir: String
    private var dead = false
    private var sessionEnded = false

    private lateinit var bar: AppBar
    private lateinit var list: ListView
    private lateinit var empty: EmptyState
    private lateinit var headerCard: LinearLayout
    private lateinit var nameV: TextView
    private lateinit var branchV: TextView
    private lateinit var upstreamV: TextView
    private lateinit var lastV: TextView
    private lateinit var filtersV: TextView // tools05 REQUEST 2: "filters such as LFS are off here" (GitStatus.filtersOff)
    private lateinit var seg: Segmented
    private lateinit var readonlyV: TextView // S5: the read-only caption in the header card
    private lateinit var hiddenV: TextView // S5: "Untracked files hidden" while ⋮ › Hide untracked is on
    private lateinit var loadingRow: LinearLayout
    private lateinit var loadingV: TextView
    private val adapter = Rows()

    private var status: GitStatus? = null
    private var history: List<GitCommit>? = null
    private var tab = 0 // 0 = status, 1 = history
    private var hideUntracked = false
    private var statusStale = false
    private var reconnecting = false // dev-emu-vc35 N5
    private var resumeOnConnect = false
    private val collapsedAreas = HashSet<GitArea>()
    private var rows: List<Any> = emptyList()
    private var loadGen = 0

    private val sessionListener = object : SessionListener {
        override fun onSessionsChanged(sessions: List<SessionInfo>) { main.post { onSessions() } }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        ThemeApply.apply(this)
        super.onCreate(savedInstanceState)
        WorkspaceNav.install(this)
        setTitle(R.string.p5t_git_title)
        val sid = navSessionId; val hid = navHostId; val d = intent?.getStringExtra(EXTRA_DIR)
        if (sid.isNullOrEmpty() || hid.isNullOrEmpty() || d.isNullOrEmpty()) {
            stage.setContent(Ui.vbox(this)); stage.snack(getString(R.string.p5t_bad_launch))
            main.postDelayed({ finish() }, 1500); return
        }
        sessionId = sid; hostId = hid; dir = d
        stage.setContent(build())
        Backend.sessions(this).addListener(sessionListener)
        onSessions()
        if (!sessionEnded) loadStatus()
    }

    override fun onDestroy() {
        dead = true
        if (::sessionId.isInitialized) Backend.sessions(this).removeListener(sessionListener)
        main.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    // ================================================================== layout
    private fun build(): View {
        val ctx = this
        val col = Ui.vbox(ctx)
        col.setBackgroundColor(Ui.color(ctx, R.color.cl_bg))
        Ui.padForInsets(col, top = true, bottom = true, sides = true)
        bar = AppBar(ctx).nav(R.drawable.ic_cl_back, getString(R.string.cl_back)) { finish() }
            .title(getString(R.string.p5t_git_title), SftpPaths.display(dir))
        bar.subV.ellipsize = TextUtils.TruncateAt.START
        bar.action(Controls.iconButton(ctx, R.drawable.ic_cl_refresh, getString(R.string.p5t_refresh)) { reload() })
        bar.action(Controls.iconButton(ctx, R.drawable.ic_cl_more, getString(R.string.cl_more)) { openMenu() })
        col.addView(bar, lp(MATCH, WRAP))

        val frame = FrameLayout(ctx)
        list = ListView(ctx).apply {
            divider = null; selector = android.graphics.drawable.ColorDrawable(0)
            clipToPadding = false; setPadding(0, 0, 0, dp(ctx, 24))
        }
        // list headers: repo card (with the read-only caption, S5), Status | History, loading row; Hide untracked = ⋮ More
        // 1.0 fix41 (dev-emu-vc39b SHOULD-12: header card + segments = 61 % / 73 % of the content height at 2.0×; the bar is
        // ≤ ⅓): at Text size ≥ 1.5× the card is compact ([compactHeader]) — tighter padding and gaps, branch and upstream on
        // one line, the last commit on one line (TalkBack keeps every word), and the short 「Read-only」 caption. It still
        // scrolls away with the list (it's a list header).
        val gap = if (compactHeader) 4 else 8
        headerCard = Controls.card(ctx).apply { if (compactHeader) Ui.pad(this, 14, 10, 14, 10) else Ui.pad(this, 16, 14, 16, 14) }
        nameV = Ui.text(ctx, null, Type.HEADLINE).apply { isAccessibilityHeading = true }
        branchV = Ui.text(ctx, null, Type.BODY, R.color.cl_text).apply {
            val d = Ui.icon(ctx, R.drawable.ic_cl_git, R.color.cl_muted); val sz = dp(ctx, 16); d.setBounds(0, 0, sz, sz)
            setCompoundDrawablesRelative(d, null, null, null); compoundDrawablePadding = dp(ctx, 6)
        }
        upstreamV = Ui.text(ctx, null, Type.BODY_SM, R.color.cl_muted)
        lastV = Ui.text(ctx, null, Type.BODY_SM, R.color.cl_text).apply { maxLines = if (compactHeader) 1 else 3; ellipsize = TextUtils.TruncateAt.END }
        if (compactHeader) { nameV.maxLines = 2; nameV.ellipsize = TextUtils.TruncateAt.END; upstreamV.visibility = View.GONE }
        headerCard.addView(nameV, lp(MATCH, WRAP))
        headerCard.addView(branchV, lp(MATCH, WRAP).m(ctx, 0, if (compactHeader) 4 else 6, 0, 0))
        headerCard.addView(upstreamV, lp(MATCH, WRAP).m(ctx, 0, 2, 0, 0))
        headerCard.addView(lastV, lp(MATCH, WRAP).m(ctx, 0, gap, 0, 0))
        // Same type + colour pair as upstreamV (cl_muted on the card), already in ui_contrast's measured set.
        filtersV = Ui.text(ctx, getString(R.string.p5t_git_filters_off), Type.BODY_SM, R.color.cl_muted).apply { visibility = View.GONE }
        headerCard.addView(filtersV, lp(MATCH, WRAP).m(ctx, 0, gap, 0, 0))
        // review-ux-0.5 S5 (1.0): the read-only banner is one caption in the header card (lock glyph + p5t_git_readonly, the
        // same cl_muted-on-card pair), and "Hide untracked" moved to ⋮ More — the header block was ≈ 60 % of a 360 dp screen.
        readonlyV = Ui.text(ctx, getString(R.string.p5t_git_readonly), Type.CAPTION, R.color.cl_muted).apply {
            val d = Ui.icon(ctx, R.drawable.ic_cl_lock, R.color.cl_muted); val sz = dp(ctx, 14); d.setBounds(0, 0, sz, sz)
            setCompoundDrawablesRelative(d, null, null, null); compoundDrawablePadding = dp(ctx, 6)
        }
        if (compactHeader) { readonlyV.text = getString(R.string.p10x_git_readonly_short); readonlyV.contentDescription = getString(R.string.p5t_git_readonly) }
        headerCard.addView(readonlyV, lp(MATCH, WRAP).m(ctx, 0, if (compactHeader) 6 else 10, 0, 0))
        hiddenV = Ui.text(ctx, getString(R.string.p10t_git_untracked_hidden), Type.CAPTION, R.color.cl_muted).apply { visibility = View.GONE }
        headerCard.addView(hiddenV, lp(MATCH, WRAP).m(ctx, 0, 4, 0, 0))
        headerCard.visibility = View.GONE
        list.addHeaderView(wrapLp(headerCard, 12, 4, 12, 8), null, false)

        seg = Segmented(ctx)
        seg.set(listOf(Segmented.Seg(getString(R.string.p5t_git_seg_status), R.drawable.ic_cl_list),
            Segmented.Seg(getString(R.string.p5t_git_seg_history), R.drawable.ic_cl_history)), 0)
        seg.onSelect = { i -> tab = i; when {
            i == 1 && history == null -> loadHistory()
            i == 0 && statusStale -> { statusStale = false; loadStatus() } // S5: Hide untracked changed while on History
            else -> refreshRows()
        } }
        list.addHeaderView(wrapLp(seg, 12, 0, 12, 4), null, false)

        loadingRow = Ui.hbox(ctx).apply { gravity = Gravity.CENTER_VERTICAL; Ui.pad(this, 16, 10, 16, 10); visibility = View.GONE }
        loadingRow.addView(spinner(ctx, 18), lp(dp(ctx, 18), dp(ctx, 18)).m(ctx, 0, 0, 10, 0))
        // P-2 (1.0): "Loading…" is not a final result, so no live region (the reconnect state below announces itself)
        loadingV = Ui.text(ctx, null, Type.BODY_SM, R.color.cl_text)
        loadingRow.addView(loadingV, lp(0, WRAP, 1f))
        list.addHeaderView(loadingRow, null, false)

        list.adapter = adapter
        // rows handle their own clicks (see headView / fileView / commitView), so TalkBack's ACTION_CLICK reaches them
        frame.addView(list, Ui.flp(MATCH, MATCH))
        empty = EmptyState(ctx).apply { visibility = View.GONE; setBackgroundColor(Ui.color(ctx, R.color.cl_bg)) }
        frame.addView(empty.scrollable(), Ui.flp(MATCH, MATCH)) // S2: the S-1 card's command box scrolls into view
        col.addView(frame, lp(MATCH, 0, 1f))
        return col
    }

    private fun wrapLp(v: View, l: Int, t: Int, r: Int, b: Int): View =
        FrameLayout(this).apply { addView(v, Ui.flp(MATCH, WRAP).m(this@GitActivity, l, t, r, b)) }

    // ================================================================== commands (all from GitCommands)
    private fun gitExec(cmd: WsCommand, my: Int, done: (ExecOutput) -> Unit) {
        // dev-emu-vc35 N5 (1.0): a command sent on a link that has just dropped can sit unanswered for minutes; past its own
        // timeout + a grace period the list stops waiting and shows the lost card (Retry; it reloads by itself on reconnect).
        val guard = Runnable { if (!dead && my == loadGen) { loading(null); resumeOnConnect = true; lostState() } }
        main.postDelayed(guard, cmd.timeoutMs + STUCK_GRACE_MS)
        Backend.sessions(this).exec(sessionId, cmd.command, cmd.timeoutMs, cmd.maxOutputBytes) { out, fail ->
            main.removeCallbacks(guard)
            if (dead || my != loadGen) return@exec
            if (out == null) {
                loading(null)
                if (fail?.netCode == "channel_refused") showState(R.drawable.ic_cl_alert, getString(R.string.p5t_git_error_t),
                    getString(R.string.cn_err_channel_refused), true)
                else { resumeOnConnect = true; lostState() }
            } else done(out)
        }
    }

    private fun top(): String = status?.repo?.top ?: dir

    private fun reload() { resumeOnConnect = false; if (tab == 1) { history = null; loadHistory() } else loadStatus() }

    private fun loadStatus() {
        if (sessionEnded) { lostState(); return }
        val cmd = try { GitCommands.status(dir, !hideUntracked) } catch (e: WsArgError) { showState(R.drawable.ic_cl_alert,
            getString(R.string.p5t_git_error_t), e.message, false); return }
        val my = ++loadGen
        loading(getString(R.string.p5t_git_loading))
        gitExec(cmd, my) { out ->
            if (out.timedOut) { loading(null); showState(R.drawable.ic_cl_alert, getString(R.string.p5t_git_error_t), timeoutWords(), true); return@gitExec }
            val f = GitParser.failure(out.stdout, out.stderrText(), out.exitCode, dir)
            if (f != null) { loading(null); probeState(f); return@gitExec }
            Bg.run({ GitParser.status(out.stdout, out.exitCode) }) { r ->
                if (dead || my != loadGen) return@run
                loading(null)
                val st = r.getOrNull()
                if (st == null) { showState(R.drawable.ic_cl_alert, getString(R.string.p5t_git_error_t), r.exceptionOrNull()?.message, true); return@run }
                status = st
                empty.visibility = View.GONE
                st.repo?.let { bindHeader(GitHeaderModel.of(it)) }
                filtersV.visibility = if (st.filtersOff) View.VISIBLE else View.GONE
                refreshRows()
            }
        }
    }

    private fun loadHistory() {
        if (sessionEnded) { lostState(); return }
        val cmd = try { GitCommands.log(top(), GitHistory.N) } catch (e: WsArgError) { showState(R.drawable.ic_cl_alert,
            getString(R.string.p5t_git_error_t), e.message, false); return }
        val my = ++loadGen
        loading(getString(R.string.p5t_git_loading))
        rows = emptyList(); adapter.notifyDataSetChanged()
        gitExec(cmd, my) { out ->
            loading(null)
            if (out.timedOut) { showState(R.drawable.ic_cl_alert, getString(R.string.p5t_git_error_t), timeoutWords(), true); return@gitExec }
            val f = GitParser.failure(out.stdout, out.stderrText(), out.exitCode, top())
            if (f != null) { probeState(f); return@gitExec }
            history = GitParser.log(out.stdoutText())
            // review-sec-vc34 SHOULD 1: a Retry/Refresh that now works hides the error card (as loadStatus does), so the
            // filled list and the Status/History switch come back instead of staying under the card.
            empty.visibility = View.GONE
            refreshRows()
        }
    }

    // ================================================================== header + rows
    private fun nf(n: Int): String = NumberFormat.getIntegerInstance(resources.configuration.locales[0]).format(n.toLong())

    /** 1.0 fix41 (SHOULD-12): the compact repo card at Text size ≥ 1.5×. */
    private val compactHeader: Boolean by lazy { Ui.hugeText(this) }

    private fun bindHeader(h: GitHeader) {
        headerCard.visibility = View.VISIBLE
        // 1.0 fix42 (review-sec-vc40 SEC40-2): the repo folder, branch, upstream and last subject are server text — shown
        // through GitLink.shown (hidden bidi / control characters → U+FFFD, one line), display and speech only.
        nameV.text = GitLink.shown(h.name)
        bar.title(getString(R.string.p5t_git_title), GitLink.shown(SftpPaths.display(h.top)))
        val branchText = h.branch?.let { GitLink.shown(it) }
            ?: getString(R.string.p5t_git_detached, h.detachedAt?.let { GitLink.shown(it) } ?: getString(R.string.p5t_unknown))
        branchV.text = branchText
        val up = h.upstream?.let { GitLink.shown(it) }
        when {
            up == null -> { upstreamV.text = getString(R.string.p5t_git_no_upstream); upstreamV.contentDescription = null }
            h.upstreamGone -> { upstreamV.text = getString(R.string.p5t_git_upstream_gone, up); upstreamV.contentDescription = null }
            GitHeaderModel.inSync(h) -> { upstreamV.text = getString(R.string.p5t_git_in_sync, up); upstreamV.contentDescription = null }
            else -> {
                upstreamV.text = getString(R.string.p5t_git_ab, h.ahead ?: 0, h.behind ?: 0, up)
                upstreamV.contentDescription = getString(R.string.p5t_git_ab_a11y, h.ahead ?: 0, h.behind ?: 0, up)
            }
        }
        if (compactHeader) { // 1.0 fix41: 「main・No upstream」 on one line; TalkBack hears both parts (cl_a11y_join)
            branchV.text = branchText + getString(R.string.cl_sep) + upstreamV.text
            branchV.contentDescription = A11y.join(this, branchText, upstreamV.contentDescription ?: upstreamV.text)
        }
        val subj = h.subject?.let { GitLink.shown(it) }
        if (subj == null) { lastV.text = getString(R.string.p5t_git_no_commits); lastV.contentDescription = null }
        else {
            val rel = h.rel?.let { relText(it) }
            lastV.text = getString(R.string.p5t_git_last, subj + getString(R.string.cl_sep) + (rel ?: h.relRaw ?: getString(R.string.p5t_unknown)))
            // review-ux-0.5 N3 (1.0, kit10's REQUEST): TalkBack hears "13 days ago", not the visible "13 d ago" spelled out
            val r0 = h.rel
            lastV.contentDescription = when {
                r0 != null -> getString(R.string.p5t_git_last, A11y.join(this, subj, relA11y(r0)))
                h.relRaw.isNullOrBlank() -> getString(R.string.p5t_git_last, subj) + A11y.sep(this) + getString(R.string.p5t_git_time_unknown_a11y)
                else -> null
            }
        }
    }

    /**
     * 1.0 fix41 (NIT 17 / A1-22, dev-emu-vc39b): a git call that timed out because the connection dropped meanwhile said
     * 「didn't answer in time」; when this session isn't connected any more it now says the connection dropped (p5t_lost_t).
     */
    private fun timeoutWords(): String =
        getString(if (Backend.sessions(this).session(sessionId)?.state == SessionState.CONNECTED) R.string.p5t_git_timeout else R.string.p5t_lost_t)

    /** review-ux-0.5 N3 (1.0): the full-word twin of [relText] for TalkBack (kit10's Fmt.relWords; same buckets). */
    private fun relA11y(r: GitRelTime): String = Fmt.relWords(this, r.amount, KitRules.RelUnit.valueOf(r.unit.name), r.amount2,
        r.unit2?.let { KitRules.RelUnit.valueOf(it.name) })

    private fun relText(r: GitRelTime): String = when (r.unit) {
        GitRelTime.Unit.SECOND -> getString(R.string.p5t_rel_s, r.amount)
        GitRelTime.Unit.MINUTE -> getString(R.string.p5t_rel_min, r.amount)
        GitRelTime.Unit.HOUR -> getString(R.string.p5t_rel_h, r.amount)
        GitRelTime.Unit.DAY -> getString(R.string.p5t_rel_d, r.amount)
        GitRelTime.Unit.WEEK -> getString(R.string.p5t_rel_wk, r.amount)
        GitRelTime.Unit.MONTH -> getString(R.string.p5t_rel_mo, r.amount)
        GitRelTime.Unit.YEAR -> if (r.unit2 == GitRelTime.Unit.MONTH && r.amount2 > 0) getString(R.string.p5t_rel_y_mo, r.amount, r.amount2)
            else getString(R.string.p5t_rel_y, r.amount)
        GitRelTime.Unit.FUTURE -> getString(R.string.p5t_rel_future)
    }

    private object Clean

    /** S5 (1.0): ⋮ More — "Hide untracked" (was a list row under Status | History). The switch carries the state. */
    private fun openMenu() {
        val ctx = this
        val sh = Sheet(stage)
        sh.header(getString(R.string.p5t_git_title), status?.repo?.top?.let { SftpPaths.display(it) } ?: SftpPaths.display(dir))
        sh.title(getString(R.string.cl_more))
        val sw = CSwitch(ctx).apply {
            isChecked = hideUntracked; contentDescription = getString(R.string.p5t_git_hide_untracked)
            onUserToggle = { _, on -> hideUntracked = on; refreshRows(); if (tab == 0) loadStatus() else statusStale = true }
        }
        sh.body.addView(Controls.row(ctx, getString(R.string.p5t_git_hide_untracked), null, R.drawable.ic_cl_eyeoff).trail(sw)
            .onClick { sw.toggle() }, lp(MATCH, WRAP))
        sh.show()
    }

    private fun refreshRows() {
        hiddenV.visibility = if (hideUntracked) View.VISIBLE else View.GONE
        rows = if (tab == 0) {
            val st = status
            when {
                st == null -> emptyList()
                GitSections.clean(st) -> listOf(Clean)
                else -> GitSections.rows(st, collapsedAreas)
            }
        } else history ?: emptyList()
        adapter.notifyDataSetChanged()
    }

    private fun areaLabel(a: GitArea): String = getString(when (a) {
        GitArea.CONFLICT -> R.string.p5t_git_sec_conflicts
        GitArea.STAGED -> R.string.p5t_git_sec_staged
        GitArea.CHANGED -> R.string.p5t_git_sec_changes
        GitArea.UNTRACKED -> R.string.p5t_git_sec_untracked
    })

    private fun badgeLabel(b: GitBadge): String = getString(when (b) {
        GitBadge.MODIFIED -> R.string.p5t_git_b_modified
        GitBadge.ADDED -> R.string.p5t_git_b_added
        GitBadge.DELETED -> R.string.p5t_git_b_deleted
        GitBadge.RENAMED -> R.string.p5t_git_b_renamed
        GitBadge.COPIED -> R.string.p5t_git_b_copied
        GitBadge.TYPE_CHANGED -> R.string.p5t_git_b_type
        GitBadge.CONFLICT -> R.string.p5t_git_b_conflict
        GitBadge.UNTRACKED -> R.string.p5t_git_b_untracked
        GitBadge.OTHER -> R.string.p5t_git_b_other
    })

    private fun badgeTone(b: GitBadge): Controls.Tone = when (b) {
        GitBadge.ADDED, GitBadge.UNTRACKED -> Controls.Tone.OK
        GitBadge.DELETED, GitBadge.CONFLICT -> Controls.Tone.ERR
        GitBadge.MODIFIED -> Controls.Tone.INFO
        else -> Controls.Tone.TAG
    }

    private fun conflictLabel(k: ConflictKind): String? = when (k) {
        ConflictKind.BOTH_MODIFIED -> getString(R.string.p5t_git_ck_both_modified)
        ConflictKind.BOTH_ADDED -> getString(R.string.p5t_git_ck_both_added)
        ConflictKind.BOTH_DELETED -> getString(R.string.p5t_git_ck_both_deleted)
        ConflictKind.ADDED_BY_US -> getString(R.string.p5t_git_ck_added_us)
        ConflictKind.ADDED_BY_THEM -> getString(R.string.p5t_git_ck_added_them)
        ConflictKind.DELETED_BY_US -> getString(R.string.p5t_git_ck_deleted_us)
        ConflictKind.DELETED_BY_THEM -> getString(R.string.p5t_git_ck_deleted_them)
        ConflictKind.OTHER -> null
    }

    private inner class Rows : BaseAdapter() {
        override fun getCount() = rows.size
        override fun getItem(p: Int): Any = rows[p]
        override fun getItemId(p: Int) = p.toLong()
        override fun getViewTypeCount() = 5
        override fun getItemViewType(p: Int) = when (rows[p]) {
            is GitSections.Row.Head -> 0; is GitSections.Row.File -> 1; is GitSections.Row.Capped -> 2; is GitCommit -> 3; else -> 4
        }
        override fun isEnabled(p: Int) = rows[p] is GitSections.Row.Head || rows[p] is GitSections.Row.File || rows[p] is GitCommit
        override fun getView(p: Int, convert: View?, parent: ViewGroup?): View = when (val r = rows[p]) {
            is GitSections.Row.Head -> headView(r)
            is GitSections.Row.File -> fileView(convert, r)
            is GitSections.Row.Capped -> Ui.text(this@GitActivity, getString(R.string.p5t_git_capped, nf(r.shown), nf(r.total)),
                Type.CAPTION, R.color.cl_muted).apply { Ui.pad(this, 16, 10, 16, 10) }
            is GitCommit -> commitView(convert, r)
            else -> cleanView()
        }
    }

    private fun headView(h: GitSections.Row.Head): View {
        val ctx = this
        val row = Ui.hbox(ctx).apply { gravity = Gravity.CENTER_VERTICAL; minimumHeight = dp(ctx, 48); Ui.pad(this, 16, 8, 12, 4) }
        val t = Ui.text(ctx, areaLabel(h.area), Type.SECTION, R.color.cl_muted).apply { isAccessibilityHeading = true }
        row.addView(t, lp(WRAP, WRAP))
        row.addView(Controls.badge(ctx, nf(h.count), if (h.area == GitArea.CONFLICT) Controls.Tone.ERR else Controls.Tone.TAG),
            lp(WRAP, WRAP).m(ctx, 8, 0, 0, 0))
        row.addView(Ui.space(ctx), lp(0, 1, 1f))
        val chev = Ui.image(ctx, if (h.collapsed) R.drawable.ic_cl_chevr else R.drawable.ic_cl_chevd, R.color.cl_muted, 18)
        row.addView(chev, lp(dp(ctx, 18), dp(ctx, 18)))
        Ui.quiet(chev)
        // P-2 (1.0): a section heading, its state in the label, zh joins with cl_a11y_join
        row.contentDescription = A11y.joinAll(this, listOf(areaLabel(h.area), Fmt.plural(this@GitActivity, R.plurals.p5t_git_files, h.count, nf(h.count)),
            getString(if (h.collapsed) R.string.p10t_state_collapsed else R.string.p10t_state_expanded)))
        row.isAccessibilityHeading = true
        row.background = Ui.ripple(ctx, null, 0f)
        row.setOnClickListener { if (!collapsedAreas.add(h.area)) collapsedAreas.remove(h.area); refreshRows() }
        Ui.a11yActions(row, click = getString(if (h.collapsed) R.string.p5t_expand else R.string.p5t_collapse))
        return row
    }

    private fun fileView(convert: View?, f: GitSections.Row.File): View {
        val ctx = this
        val row = (convert as? LinearLayout)?.takeIf { it.tag == TAG_FILE } ?: Ui.hbox(ctx).apply {
            tag = TAG_FILE
            gravity = Gravity.CENTER_VERTICAL; minimumHeight = dp(ctx, 56)
            Ui.pad(this, 16, 8, 8, 8)
            background = Ui.ripple(ctx, null, 0f)
            addView(FrameLayout(ctx), lp(dp(ctx, 96), WRAP).m(ctx, 0, 0, 10, 0))
            val texts = Ui.vbox(ctx)
            texts.addView(Ui.oneLine(Ui.text(ctx, null, Type.ROW_TITLE)), lp(MATCH, WRAP))
            texts.addView(Ui.oneLine(Ui.text(ctx, null, Type.CAPTION, R.color.cl_muted)).apply { ellipsize = TextUtils.TruncateAt.START }, lp(MATCH, WRAP))
            addView(texts, lp(0, WRAP, 1f))
            addView(Controls.chevron(ctx), lp(dp(ctx, 18), dp(ctx, 18)).m(ctx, 4, 0, 4, 0))
        }
        val badgeBox = row.getChildAt(0) as FrameLayout
        badgeBox.removeAllViews()
        val label = badgeLabel(f.badge)
        badgeBox.addView(Controls.badge(ctx, label, badgeTone(f.badge)), Ui.flp(WRAP, WRAP, Gravity.START or Gravity.CENTER_VERTICAL))
        val texts = row.getChildAt(1) as LinearLayout
        val fname = GitLink.shown(f.name) // fix42 (SEC40-2): display + speech only; openDiff keeps f.entry
        (texts.getChildAt(0) as TextView).text = fname
        val extra = when {
            f.entry.area == GitArea.CONFLICT -> conflictLabel(GitBadges.conflict(f.entry.code))
            f.entry.origPath != null -> getString(R.string.p5t_git_from, GitLink.shown(f.entry.origPath ?: ""))
            else -> null
        }
        val dirS = GitLink.shown(f.dir).ifEmpty { getString(R.string.p5t_git_root_dir) }
        (texts.getChildAt(1) as TextView).text = if (extra != null) extra + getString(R.string.cl_sep) + dirS else dirS
        Ui.quiet(row.getChildAt(2))
        row.contentDescription = getString(R.string.p5t_git_file_a11y, fname, A11y.join(this, label, extra), dirS) // kit10 L3 (1.0)
        row.setOnClickListener { openDiff(f.entry, f.badge) }
        Ui.a11yActions(row, click = getString(R.string.p5t_git_diff_open_a11y))
        return row
    }

    private fun commitView(convert: View?, c: GitCommit): View {
        val ctx = this
        val row = (convert as? LinearLayout)?.takeIf { it.tag == TAG_COMMIT } ?: Ui.vbox(ctx).apply {
            tag = TAG_COMMIT
            minimumHeight = dp(ctx, 56)
            Ui.pad(this, 16, 10, 16, 10)
            background = Ui.ripple(ctx, null, 0f)
            addView(Ui.text(ctx, null, Type.ROW_TITLE).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END }, lp(MATCH, WRAP))
            addView(Ui.oneLine(Ui.text(ctx, null, Type.CAPTION, R.color.cl_muted)), lp(MATCH, WRAP).m(ctx, 0, 2, 0, 0))
        }
        val rel = GitHistory.rel(c)?.let { relText(it) } ?: c.relTime.ifBlank { getString(R.string.p5t_unknown) }
        (row.getChildAt(0) as TextView).text = c.subject
        (row.getChildAt(1) as TextView).text = listOf(c.short, c.author, rel).joinToString(getString(R.string.cl_sep))
        val relSaid = GitHistory.rel(c)?.let { relA11y(it) } ?: rel // N3 (1.0): full words for TalkBack
        row.contentDescription = getString(R.string.p5t_git_commit_a11y, c.subject, c.short, c.author, relSaid)
        row.setOnClickListener { openShow(c) }
        return row
    }

    private fun cleanView(): View {
        val ctx = this
        return Ui.vbox(ctx).apply {
            gravity = Gravity.CENTER_HORIZONTAL; Ui.pad(this, 24, 32, 24, 32)
            addView(Ui.image(ctx, R.drawable.ic_cl_check, R.color.cl_ok, 28).also { Ui.quiet(it) }, lp(dp(ctx, 28), dp(ctx, 28)))
            addView(Ui.text(ctx, getString(R.string.p5t_git_clean_t), Type.TITLE).apply { gravity = Gravity.CENTER }, lp(MATCH, WRAP).m(ctx, 0, 10, 0, 0))
            addView(Ui.text(ctx, getString(R.string.p5t_git_clean_b), Type.BODY_SM, R.color.cl_muted).apply { gravity = Gravity.CENTER },
                lp(MATCH, WRAP).m(ctx, 0, 4, 0, 0))
        }
    }

    // ================================================================== states
    private fun loading(text: String?) {
        loadingV.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_NONE
        loadingRow.visibility = if (text == null) View.GONE else View.VISIBLE
        loadingV.text = text
    }

    /** dev-emu-vc35 N5: the reconnect state is news (the load in flight was cut), so it is read out once. */
    private fun reconnectingState() {
        loadingRow.visibility = View.VISIBLE
        loadingV.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        loadingV.text = getString(R.string.p10t_git_reconnecting)
    }

    private fun probeState(p: GitProbe) {
        when (p) {
            is GitProbe.NotARepo -> showState(R.drawable.ic_cl_git, getString(R.string.p5t_git_notrepo_t),
                getString(R.string.p5t_git_notrepo_b, SftpPaths.display(dir)), false)
            is GitProbe.NoGit -> showState(R.drawable.ic_cl_git, getString(R.string.p5t_git_nogit_t), getString(R.string.p5t_git_nogit_b), false)
            is GitProbe.DubiousOwnership -> {
                showState(R.drawable.ic_cl_lock, getString(R.string.p5t_git_dubious_t),
                    getString(R.string.p5t_git_dubious_b, SftpPaths.display(p.dir)), true)
                val fix = p.fixCommand
                empty.actionsBox.addView(Controls.primary(this, getString(R.string.p5t_git_type_in_terminal), R.drawable.ic_cl_terminal) {
                    if (WorkspaceEntry.typeable(fix)) WorkspaceEntry.typeInTerminal(this, sessionId, fix)
                    else stage.snack(getString(R.string.p5t_git_type_unsafe))
                }, 0, lp(MATCH, WRAP).m(this, 0, 0, 0, 10))
                // the exact text that would be typed, so nothing is hidden (W-5)
                empty.extra.removeAllViews()
                empty.extra.addView(Ui.monoText(this, fix, 12.5f, R.color.cl_text).apply {
                    background = Ui.round(this@GitActivity, Ui.color(this@GitActivity, R.color.cl_surface2), 10f)
                    Ui.pad(this, 10, 8, 10, 8); setTextIsSelectable(true)
                }, lp(MATCH, WRAP).m(this, 0, 12, 0, 0))
            }
            is GitProbe.Error -> if (GitFilterGuard.refused(p.text))
                showState(R.drawable.ic_cl_alert, getString(R.string.p5t_git_filter_t), getString(R.string.p5t_git_filter_b), false)
                else errorState(p.text, GitErrorText.own(p))
            is GitProbe.Repo -> {}
        }
    }

    /**
     * 1.2.42 C77-B (NEXT_POST: emu39 forced History error not in the N11 title box): a git failure on Status / History
     * is the N11 card — the fixed title, "What git said:" and git's own words in a selectable mono box that scrolls
     * sideways (was: stderr as the centred grey body). Text picked by GitErrorText.stateDetail (≤ 16 lines, ≤ 1200
     * characters) and cleaned by GitLink.shownMultiline; nothing left → the title and Try again only.
     */
    private fun errorState(raw: String, own: GitErrorText.OwnText?) {
        // 1.2.43 C78-B (rev-vc89 NIT-2): Consolu's own fallback words are a localized body, never "What git said:"
        // 1.2.44 C79-B (rev-vc90 NIT-4): decided by the parser's typed fallback ([own]), never by the text
        own?.let { showState(R.drawable.ic_cl_alert, getString(R.string.p5t_git_error_t), ownText(it), true); return }
        showState(R.drawable.ic_cl_alert, getString(R.string.p5t_git_error_t), null, true)
        val d = GitErrorText.stateDetail(raw) ?: return
        empty.extra.addView(Ui.text(this, getString(R.string.p10t_git_said), Type.CAPTION, R.color.cl_muted),
            lp(MATCH, WRAP).m(this, 0, 0, 0, 4))
        val hs = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = true; isFillViewport = true }
        hs.addView(Ui.monoText(this, GitLink.shownMultiline(d), 12f, R.color.cl_text).apply {
            setTextIsSelectable(true); background = Ui.round(this@GitActivity, Ui.color(this@GitActivity, R.color.cl_surface2), 10f)
            Ui.pad(this, 10, 8, 10, 8)
        }, ViewGroup.LayoutParams(WRAP, WRAP))
        empty.extra.addView(hs, lp(MATCH, WRAP))
    }

    /** 1.2.43 C78-B (rev-vc89 NIT-2): one of Consolu's own fallbacks (GitErrorText.own) as a localized sentence. */
    private fun ownText(o: GitErrorText.OwnText): String = when (o.kind) {
        GitErrorText.Own.TIMEOUT -> getString(R.string.p5t_git_own_timeout)
        GitErrorText.Own.NO_ANSWER ->
            if (o.exit == null) getString(R.string.p5t_git_own_none) else getString(R.string.p5t_git_own_none_exit, o.exit)
        GitErrorText.Own.FAILED ->
            if (o.exit == null) getString(R.string.p5t_git_own_failed) else getString(R.string.p5t_git_own_failed_exit, o.exit)
    }

    private fun lostState() {
        if (sessionEnded) showState(R.drawable.ic_cl_plug, getString(R.string.p5t_ended_t), getString(R.string.p5t_ended_b), false)
        else showState(R.drawable.ic_cl_plug, getString(R.string.p5t_lost_t), getString(R.string.p5t_lost_b), true)
    }

    private fun showState(icon: Int, title: String, body: String?, retry: Boolean) {
        // review-sec-vc35 NIT 2: a state card ends the load in flight, so a late result can't hide it (every caller is final).
        loadGen++
        empty.actionsBox.removeAllViews(); empty.extra.removeAllViews()
        empty.set(icon, title, body)
        if (retry) empty.action(Controls.ghost(this, getString(R.string.cl_retry), R.drawable.ic_cl_refresh) { reload() })
        empty.visibility = View.VISIBLE
    }

    private fun onSessions() {
        if (dead || !::sessionId.isInitialized) return
        val s = Backend.sessions(this).session(sessionId)
        val ended = s == null || s.state == SessionState.DISCONNECTED || s.state == SessionState.FAILED
        if (ended != sessionEnded) { sessionEnded = ended; if (ended && status == null) lostState() }
        // dev-emu-vc35 N5 (1.0): while the session reconnects, a load in flight says so instead of spinning; once it is
        // connected again, a load that was cut (or the lost card it left) runs again by itself
        val rec = s?.state == SessionState.RECONNECTING
        if (!::loadingRow.isInitialized) return
        if (rec && !reconnecting) {
            reconnecting = true
            if (loadingRow.visibility == View.VISIBLE) { loadGen++; resumeOnConnect = true; reconnectingState() }
        } else if (!rec && reconnecting) {
            reconnecting = false
            if (s?.state == SessionState.CONNECTED && resumeOnConnect) { resumeOnConnect = false; reload() }
            else if (ended) { loading(null); lostState() }
        }
    }

    // ================================================================== diff page (a file)
    private fun openDiff(e: GitEntry, badge: GitBadge) {
        val top = top()
        val (name, dirPart) = GitSections.split(e.path)
        val src = GitOpen.source(e)
        val sub = getString(when {
            e.area == GitArea.CONFLICT -> R.string.p5t_git_diff_conflict
            src == GitOpen.Source.STAGED -> R.string.p5t_git_diff_staged
            src == GitOpen.Source.UNTRACKED -> R.string.p5t_git_diff_untracked
            else -> R.string.p5t_git_diff_worktree
        })
        val page = Page(name, listOf(badgeLabel(badge), sub, dirPart.ifEmpty { getString(R.string.p5t_git_root_dir) }).joinToString(getString(R.string.cl_sep)))
        page.loading(getString(R.string.p5t_git_loading))
        val cmd = try {
            when (src) {
                GitOpen.Source.STAGED -> GitCommands.diff(top, e.path, true)
                GitOpen.Source.WORKTREE -> GitCommands.diff(top, e.path, false)
                GitOpen.Source.UNTRACKED -> GitCommands.untrackedFile(top, e.path)
            }
        } catch (x: WsArgError) { page.message(x.message ?: getString(R.string.p5t_git_error_t)); return }
        val abs = GitOpen.abs(top, e.path)
        val canOpen = GitOpen.canOpen(e)
        Backend.sessions(this).exec(sessionId, cmd.command, cmd.timeoutMs, cmd.maxOutputBytes) { out, _ ->
            if (dead || !page.open) return@exec
            page.loading(null)
            if (out == null) { page.message(getString(R.string.p5t_lost_t)); return@exec }
            if (out.timedOut) { page.message(timeoutWords()); page.openButton(abs, 1, canOpen); return@exec }
            if (src == GitOpen.Source.UNTRACKED) {
                // sec-0.5 N-1 (rev 5): a symbolic link is never followed — its target in words, no Open button
                val link = GitParser.untrackedLink(out.stdout, out.exitCode)
                if (link != null) { page.link(link); return@exec }
                when {
                    out.exitCode != 0 && out.stdout.isEmpty() -> page.error(out.stderrText())
                    out.truncated || out.stdout.size > GitCommands.MAX_UNTRACKED ->
                        page.message(getString(R.string.p5t_git_untracked_too_large, getString(R.string.p5t_git_cap_untracked)))
                    GitParser.isBinary(out.stdout) -> page.message(getString(R.string.p5t_git_binary))
                    out.stdout.isEmpty() -> page.message(getString(R.string.p5t_git_empty_file))
                    else -> { val d = UnifiedDiff.allAdded(out.stdoutText()); page.stats(d.stats.added, d.stats.removed); page.diff(d) }
                }
                page.openButton(abs, 1, canOpen)
                return@exec
            }
            // C15 F1 + review-sec-vc33 NIT 1, one decision (sec-vc34 NIT 3: GitCap.outcome, the order tools05 tests): a full
            // stdout = too large (a capped diff ends git on the cut pipe, exit ≠ 0 — never shown as an "error"); a stderr past
            // the cap with a short diff = a git error too long to show; then git's own failure; else the diff.
            val f = GitParser.failure(out.stdout, out.stderrText(), out.exitCode, top)
            when (GitCap.outcome(out.truncated, out.stdout.size, GitCommands.MAX_DIFF, f != null)) {
                GitCap.Outcome.TOO_LARGE -> {
                    page.message(getString(R.string.p5t_git_too_large, getString(R.string.p5t_git_cap_diff))); page.openButton(abs, 1, canOpen); return@exec
                }
                GitCap.Outcome.CUT_ERROR -> { page.error(null); return@exec }
                GitCap.Outcome.FAILURE -> {
                    when {
                        f is GitProbe.Error && GitFilterGuard.refused(f.text) -> page.message(getString(R.string.p5t_git_filter_b))
                        f is GitProbe.Error -> page.error(f.text, GitErrorText.own(f))
                        else -> page.error(null)
                    }
                    return@exec
                }
                GitCap.Outcome.PARSE -> {}
            }
            val text = out.stdoutText()
            val conflict = e.area == GitArea.CONFLICT
            Bg.run({ UnifiedDiff.parse(text) }) { r ->
                if (dead || !page.open) return@run
                val p = r.getOrNull()
                if (p == null) { page.error(r.exceptionOrNull()?.message); return@run }
                // M9: a conflict file says it's unmerged (+ how many conflicts the work tree marks), never "No text changes"
                if (conflict) page.unmerged(p)
                page.parsed(p, getString(if (GitOpen.unmergedNoDiff(e, p)) R.string.p10t_git_unmerged_nodiff else R.string.p5t_git_no_diff))
                val line = GitOpen.line(p)
                page.openButton(abs, line, canOpen, conflictAt = if (conflict && p.firstConflictLine > 0) line else 0)
            }
        }
    }

    // ================================================================== commit page
    private fun openShow(c: GitCommit) {
        val top = top()
        val rel = GitHistory.rel(c)?.let { relText(it) } ?: c.relTime.ifBlank { getString(R.string.p5t_unknown) }
        val relSaid = GitHistory.rel(c)?.let { relA11y(it) } ?: rel // N3 (1.0): full words for TalkBack
        val page = Page(c.subject, listOf(c.short, c.author, rel).joinToString(getString(R.string.cl_sep)),
            A11y.joinAll(this, listOf(c.short, c.author, relSaid)))
        page.loading(getString(R.string.p5t_git_show_loading))
        val cmd = try { GitCommands.show(top, c.hash) } catch (x: WsArgError) { page.message(x.message ?: getString(R.string.p5t_git_error_t)); return }
        Backend.sessions(this).exec(sessionId, cmd.command, cmd.timeoutMs, cmd.maxOutputBytes) { out, _ ->
            if (dead || !page.open) return@exec
            if (out == null) { page.loading(null); page.message(getString(R.string.p5t_lost_t)); return@exec }
            if (out.timedOut) { page.loading(null); page.message(timeoutWords()); return@exec }
            // C15 F1 + review-sec-vc33 NIT 1 via GitCap.outcome (sec-vc34 NIT 3): a full stdout = the commit page shown cut (never
            // git's "error" from the cut pipe); a stderr overflow with a short stdout = a git error; then git's own failure.
            val f0 = GitParser.failure(out.stdout, out.stderrText(), out.exitCode, top)
            val oc = GitCap.outcome(out.truncated, out.stdout.size, GitCommands.MAX_SHOW, f0 != null)
            if (oc == GitCap.Outcome.CUT_ERROR) { page.loading(null); page.error(null); return@exec }
            if (oc == GitCap.Outcome.FAILURE) { page.loading(null); val fe = f0 as? GitProbe.Error; page.error(fe?.text, GitErrorText.own(fe)); return@exec }
            val cut = oc == GitCap.Outcome.TOO_LARGE
            val text = out.stdoutText()
            Bg.run({ GitShowModel.of(text, cut) }) { r ->
                if (dead || !page.open) return@run
                page.loading(null)
                val sp = r.getOrNull()
                if (sp == null) page.error(r.exceptionOrNull()?.message) else page.show(sp)
            }
        }
    }

    /** A full-screen sub-page (W-12: no workspace bar; Back / ✕ returns to the list). */
    private inner class Page(title: String, sub: String, subA11y: String? = null) {
        val fs = FullScreen(stage, R.color.cl_bg)
        val body: LinearLayout = Ui.vbox(this@GitActivity)
        val footer: LinearLayout = Ui.vbox(this@GitActivity)
        private val loadingBox = Ui.hbox(this@GitActivity)
        private val loadingV = Ui.text(this@GitActivity, null, Type.BODY_SM, R.color.cl_text)
        var open = true

        init {
            val ctx = this@GitActivity
            val top = Ui.hbox(ctx).apply { gravity = Gravity.CENTER_VERTICAL; minimumHeight = dp(ctx, 56); Ui.pad(this, 4, 4, 8, 4) }
            top.addView(Controls.iconButton(ctx, R.drawable.ic_cl_back, getString(R.string.cl_back)) { fs.dismiss() })
            val texts = Ui.vbox(ctx)
            // P-1 (1.0): a commit subject gets 2 lines before it ellipsizes (2.0× / 360 dp); TalkBack reads it whole
            texts.addView(Ui.text(ctx, title, Type.TITLE).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END; isAccessibilityHeading = true }, lp(MATCH, WRAP))
            texts.addView(Ui.oneLine(Ui.text(ctx, sub, Type.CAPTION, R.color.cl_muted)).apply { contentDescription = subA11y }, lp(MATCH, WRAP))
            top.addView(texts, lp(0, WRAP, 1f).m(ctx, 4, 0, 0, 0))
            fs.panel.addView(top, lp(MATCH, WRAP))
            fs.panel.addView(Ui.divider(ctx), lp(MATCH, dp(ctx, 1)))
            val scroll = ScrollView(ctx).apply { isFillViewport = true }
            Ui.pad(body, 0, 8, 0, 24)
            scroll.addView(body, Ui.flp(MATCH, WRAP))
            fs.panel.addView(scroll, lp(MATCH, 0, 1f))
            Ui.pad(footer, 12, 8, 12, 8)
            footer.visibility = View.GONE
            fs.panel.addView(footer, lp(MATCH, WRAP))
            loadingBox.gravity = Gravity.CENTER_VERTICAL
            Ui.pad(loadingBox, 16, 12, 16, 12)
            loadingBox.addView(spinner(ctx, 18), lp(dp(ctx, 18), dp(ctx, 18)).m(ctx, 0, 0, 10, 0))
            loadingBox.addView(loadingV, lp(0, WRAP, 1f)) // P-2 (1.0): no live region on "Loading…" (not a final result)
            body.addView(loadingBox, lp(MATCH, WRAP))
            fs.title(title)
            fs.onDismiss = { open = false }
            fs.show()
        }

        fun loading(s: String?) { loadingBox.visibility = if (s == null) View.GONE else View.VISIBLE; loadingV.text = s }

        fun message(s: String) {
            val ctx = this@GitActivity
            body.addView(Ui.text(ctx, s, Type.BODY_SM, R.color.cl_text).apply {
                background = Ui.round(ctx, Ui.color(ctx, R.color.cl_surface2), 14f); Ui.pad(this, 12, 10, 12, 10)
                accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            }, lp(MATCH, WRAP).m(ctx, 12, 4, 12, 8))
        }

        /**
         * N11 (1.0): a git error as the fixed title plus git's own words in a scrollable mono box (never raw stderr as the page
         * body); [detail] null/blank = the title only (a stderr too long to show, a parse failure).
         */
        fun error(detail: String?, own: GitErrorText.OwnText? = null) {
            val ctx = this@GitActivity
            val card = Ui.vbox(ctx).apply { background = Ui.round(ctx, Ui.color(ctx, R.color.cl_surface2), 14f); Ui.pad(this, 12, 10, 12, 10) }
            val title = Ui.text(ctx, getString(R.string.p5t_git_error_t), Type.CARD_TITLE, R.color.cl_text).apply {
                isAccessibilityHeading = true; accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            }
            card.addView(title, lp(MATCH, WRAP))
            // 1.2.43 C78-B: the same single cut as the Status / History card (≤ 16 lines / ≤ 1200 chars + 「…」, CSI dropped);
            // Consolu's own fallback words show as a localized sentence, not under "What git said:" (rev-vc89 NIT-2)
            // 1.2.44 C79-B (rev-vc90 NIT-4): [own] = the parser's typed fallback (null for git's words and non-git text)
            if (own != null) card.addView(Ui.text(ctx, ownText(own), Type.CAPTION, R.color.cl_muted), lp(MATCH, WRAP).m(ctx, 0, 8, 0, 0))
            val d = if (own != null) null else GitErrorText.stateDetail(detail)
            if (!d.isNullOrEmpty()) {
                card.addView(Ui.text(ctx, getString(R.string.p10t_git_said), Type.CAPTION, R.color.cl_muted), lp(MATCH, WRAP).m(ctx, 0, 8, 0, 4))
                val hs = HorizontalScrollView(ctx).apply { isHorizontalScrollBarEnabled = true; isFillViewport = true }
                hs.addView(Ui.monoText(ctx, GitLink.shownMultiline(d), 12f, R.color.cl_text).apply {
                    setTextIsSelectable(true); background = Ui.round(ctx, Ui.color(ctx, R.color.cl_surface), 10f); Ui.pad(this, 10, 8, 10, 8)
                }, ViewGroup.LayoutParams(WRAP, WRAP))
                card.addView(hs, lp(MATCH, WRAP))
            }
            body.addView(card, lp(MATCH, WRAP).m(ctx, 12, 4, 12, 8))
        }

        /** N-1 (rev 5): an untracked symbolic link — where it points, in words; it is never followed or opened. */
        fun link(target: String) {
            val ctx = this@GitActivity
            val card = Ui.vbox(ctx).apply { background = Ui.round(ctx, Ui.color(ctx, R.color.cl_surface2), 14f); Ui.pad(this, 12, 10, 12, 10) }
            card.addView(Ui.text(ctx, getString(R.string.p10t_git_link_t), Type.CARD_TITLE, R.color.cl_text).apply { isAccessibilityHeading = true }, lp(MATCH, WRAP))
            val shown = GitLink.shown(target)
            card.addView(if (shown.isEmpty()) Ui.text(ctx, getString(R.string.p10t_git_link_none), Type.BODY_SM, R.color.cl_text)
                else Ui.monoText(ctx, getString(R.string.p10t_git_link_b, shown), 12.5f, R.color.cl_text).apply { setTextIsSelectable(true) },
                lp(MATCH, WRAP).m(ctx, 0, 6, 0, 0))
            card.addView(Ui.text(ctx, getString(R.string.p10t_git_link_note), Type.CAPTION, R.color.cl_muted), lp(MATCH, WRAP).m(ctx, 0, 8, 0, 0))
            card.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            body.addView(card, lp(MATCH, WRAP).m(ctx, 12, 4, 12, 8))
        }

        /** M9: a conflict file says it is unmerged, how many conflicts its work tree marks, and that the diff is combined. */
        fun unmerged(p: ParsedDiff) {
            val ctx = this@GitActivity
            val card = Ui.vbox(ctx).apply { background = Ui.round(ctx, Ui.color(ctx, R.color.cl_surface2), 14f); Ui.pad(this, 12, 10, 12, 10) }
            card.addView(Ui.text(ctx, getString(R.string.p10t_git_unmerged), Type.BODY_SM, R.color.cl_text), lp(MATCH, WRAP))
            if (p.conflictMarkers > 0) card.addView(Ui.text(ctx, Fmt.plural(this@GitActivity, R.plurals.p10t_git_conflicts_n,
                p.conflictMarkers, nf(p.conflictMarkers)), Type.LABEL, R.color.cl_text), lp(MATCH, WRAP).m(ctx, 0, 6, 0, 0))
            if (p.combined && p.diff.hunks.isNotEmpty()) card.addView(Ui.text(ctx, getString(R.string.p10t_git_combined), Type.CAPTION, R.color.cl_muted),
                lp(MATCH, WRAP).m(ctx, 0, 6, 0, 0))
            body.addView(card, lp(MATCH, WRAP).m(ctx, 12, 4, 12, 8))
        }

        fun stats(added: Int, removed: Int) {
            val ctx = this@GitActivity
            body.addView(Ui.text(ctx, getString(R.string.p5t_git_stats, added, removed), Type.LABEL, R.color.cl_muted).apply {
                contentDescription = DiffView.addedRemovedA11y(this@GitActivity, added, removed) // ed10 N14 REQUEST (1.0)
            }, lp(MATCH, WRAP).m(ctx, 16, 4, 16, 4))
        }

        fun diff(d: DiffResult) { body.addView(DiffView(this@GitActivity, d, ""), lp(MATCH, WRAP)) }

        /** One file's parsed patch: its notes, +/− counts and the read-only DiffView. */
        /** The file notes (renamed, new, deleted, mode, binary, cut) for [p]. */
        fun notesOf(p: ParsedDiff): List<String> {
            val notes = ArrayList<String>()
            p.renameFrom?.let { notes.add(getString(R.string.p5t_git_renamed, it)) }
            if (p.newFile) notes.add(getString(R.string.p5t_git_new_file))
            if (p.deleted) notes.add(getString(R.string.p5t_git_deleted_file))
            if (p.modeOnly || (p.oldMode != null && p.newMode != null)) notes.add(getString(R.string.p5t_git_mode_only, p.oldMode ?: "—", p.newMode ?: "—"))
            if (p.binary) notes.add(getString(R.string.p5t_git_binary))
            if (p.cut) notes.add(getString(R.string.p5t_git_too_large, getString(R.string.p5t_git_cap_diff)))
            return notes
        }

        /**
         * One file's diff. The diff page (default) shows notes as cards + the stats line; the commit page (N6, 1.0) passes
         * [inShow]: its file header already carries "+a −r" and the notes as a caption, so neither repeats here.
         */
        fun parsed(p: ParsedDiff, emptyMsg: String, into: LinearLayout = body, inShow: Boolean = false) {
            val ctx = this@GitActivity
            val notes = notesOf(p)
            if (!inShow) for (n in notes) into.addView(Ui.text(ctx, n, Type.BODY_SM, R.color.cl_text).apply {
                background = Ui.round(ctx, Ui.color(ctx, R.color.cl_surface2), 12f); Ui.pad(this, 12, 8, 12, 8)
            }, lp(MATCH, WRAP).m(ctx, 12, 4, 12, 4))
            if (!inShow && p.added + p.removed > 0) into.addView(Ui.text(ctx, getString(R.string.p5t_git_stats, p.added, p.removed), Type.LABEL, R.color.cl_muted).apply {
                contentDescription = DiffView.addedRemovedA11y(this@GitActivity, p.added, p.removed) // ed10 N14 REQUEST (1.0)
            }, lp(MATCH, WRAP).m(ctx, 16, 4, 16, 4))
            if (p.diff.hunks.isNotEmpty()) into.addView(DiffView(ctx, p.diff, ""), lp(MATCH, WRAP))
            else if (notes.isEmpty()) into.addView(Ui.text(ctx, emptyMsg, Type.BODY_SM, R.color.cl_muted), lp(MATCH, WRAP).m(ctx, 16, 8, 16, 8))
        }

        /** [conflictAt] > 0 (M9): the button opens the editor at the first conflict marker and says so to TalkBack. */
        fun openButton(abs: String, line: Int, can: Boolean, conflictAt: Int = 0) {
            if (!can) return
            footer.removeAllViews()
            footer.addView(Controls.primary(this@GitActivity, getString(R.string.p5t_git_open_editor), R.drawable.ic_cl_pencil) {
                EditorLauncher.open(this@GitActivity, sessionId, hostId, abs, false, line)
            }.apply { contentDescription = if (conflictAt > 0) getString(R.string.p10t_git_open_conflict_a11y, conflictAt)
                else getString(R.string.p5t_git_open_editor_a11y, line) }, lp(MATCH, WRAP))
            footer.visibility = View.VISIBLE
        }

        /** The commit page: stat block + one collapsible section per file (first file open when there are ≤ 3). */
        fun show(sp: ShowPage) {
            val ctx = this@GitActivity
            if (sp.cut) message(getString(R.string.p5t_git_show_cut, getString(R.string.p5t_git_cap_diff)))
            if (sp.stat.isNotEmpty()) {
                body.addView(Controls.section(ctx, getString(R.string.p5t_git_show_stat)), lp(MATCH, WRAP))
                body.addView(Ui.monoText(ctx, sp.stat.joinToString("\n"), 12f, R.color.cl_text).apply {
                    background = Ui.round(ctx, Ui.color(ctx, R.color.cl_surface), 14f); Ui.pad(this, 12, 10, 12, 10)
                }, lp(MATCH, WRAP).m(ctx, 12, 0, 12, 8))
            }
            if (sp.files.isEmpty()) { message(getString(R.string.p5t_git_show_none)); return }
            for ((i, f) in sp.files.withIndex()) {
                val box = Ui.vbox(ctx)
                val content = Ui.vbox(ctx)
                var built = false
                val head = Ui.hbox(ctx).apply {
                    gravity = Gravity.CENTER_VERTICAL; minimumHeight = dp(ctx, 48); Ui.pad(this, 12, 6, 12, 6)
                    background = Ui.ripple(ctx, Ui.round(ctx, Ui.color(ctx, R.color.cl_surface2), 12f), 12f)
                }
                val chev = Ui.image(ctx, R.drawable.ic_cl_chevr, R.color.cl_muted, 18)
                head.addView(chev, lp(dp(ctx, 18), dp(ctx, 18)).m(ctx, 0, 0, 8, 0))
                head.addView(Ui.oneLine(Ui.monoText(ctx, f.path, 12.5f, R.color.cl_text)).apply { ellipsize = TextUtils.TruncateAt.START }, lp(0, WRAP, 1f))
                head.addView(Ui.text(ctx, getString(R.string.p5t_git_stats, f.parsed.added, f.parsed.removed), Type.LABEL, R.color.cl_muted),
                    lp(WRAP, WRAP).m(ctx, 8, 0, 0, 0))
                Ui.quiet(chev)
                content.visibility = View.GONE
                // N6 (1.0): the file's notes (New file, Renamed…) as one caption under its header, not a floating card
                val notes = notesOf(f.parsed)
                val noteV = if (notes.isEmpty()) null else Ui.text(ctx, notes.joinToString(getString(R.string.cl_sep)), Type.CAPTION, R.color.cl_muted)
                fun setOpen(on: Boolean) {
                    if (on && !built) { parsed(f.parsed, getString(R.string.p5t_git_no_diff), content, inShow = true); built = true }
                    content.visibility = if (on) View.VISIBLE else View.GONE
                    chev.setImageDrawable(Ui.icon(ctx, if (on) R.drawable.ic_cl_chevd else R.drawable.ic_cl_chevr, R.color.cl_muted))
                    head.contentDescription = listOfNotNull(f.path, DiffView.addedRemovedA11y(this@GitActivity, f.parsed.added, f.parsed.removed),
                        notes.takeIf { it.isNotEmpty() }?.joinToString(getString(R.string.cl_a11y_join)),
                        getString(if (on) R.string.p10t_state_expanded else R.string.p10t_state_collapsed)).joinToString(getString(R.string.cl_a11y_join))
                    Ui.a11yActions(head, click = getString(if (on) R.string.p5t_collapse else R.string.p5t_expand))
                }
                head.setOnClickListener { setOpen(content.visibility != View.VISIBLE) }
                box.addView(head, lp(MATCH, WRAP).m(ctx, 12, 4, 12, if (noteV == null) 4 else 0))
                noteV?.let { Ui.quiet(it); box.addView(it, lp(MATCH, WRAP).m(ctx, 42, 2, 16, 4)) }
                box.addView(content, lp(MATCH, WRAP))
                body.addView(box, lp(MATCH, WRAP))
                setOpen(i == 0 && sp.files.size <= 3)
            }
        }
    }

    companion object {
        const val EXTRA_SESSION = "com.lulabs.consolu.extra.GIT_SESSION_ID"
        const val EXTRA_HOST = "com.lulabs.consolu.extra.GIT_HOST_ID"
        const val EXTRA_DIR = "com.lulabs.consolu.extra.GIT_DIR"
        private const val TAG_FILE = "p5t_git_file"
        private const val TAG_COMMIT = "p5t_git_commit"
        /** dev-emu-vc35 N5: how long past a command's own timeout the list waits before it shows the lost card. */
        private const val STUCK_GRACE_MS = 10_000L

        fun intent(ctx: Context, sessionId: String, hostId: String, dir: String): Intent =
            Intent(ctx, GitActivity::class.java).putExtra(EXTRA_SESSION, sessionId).putExtra(EXTRA_HOST, hostId)
                .putExtra(EXTRA_DIR, dir)
    }
}

/** Seam (C10). Owner: lane tools05. Signature fixed (REQUEST to change). */
object GitLauncher {
    /** Git status/diff/history for the repo containing [dir] (absolute remote path) on live session [sessionId]. */
    fun open(ctx: Context, sessionId: String, hostId: String, dir: String) {
        val i = GitActivity.intent(ctx, sessionId, hostId, dir)
        if (ctx !is Activity) i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ctx.startActivity(i)
    }
}

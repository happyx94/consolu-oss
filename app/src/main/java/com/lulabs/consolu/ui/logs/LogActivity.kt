package com.lulabs.consolu.ui.logs

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.Editable
import android.text.InputType
import android.text.SpannableString
import android.text.Spanned
import android.text.TextUtils
import android.text.TextWatcher
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.AbsListView
import android.widget.AdapterView
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import com.lulabs.consolu.R
import com.lulabs.consolu.core.sftp.SftpPaths
import com.lulabs.consolu.core.ssh.RawChannel
import com.lulabs.consolu.core.ssh.RawChannelEnd
import com.lulabs.consolu.core.ssh.RawChannelRequest
import com.lulabs.consolu.core.ws.LogCommands
import com.lulabs.consolu.core.ws.LogLevel
import com.lulabs.consolu.core.ws.LogLineSplitter
import com.lulabs.consolu.core.ws.LogMarker
import com.lulabs.consolu.core.ws.LogRing
import com.lulabs.consolu.core.ws.LogSource
import com.lulabs.consolu.core.ws.WsArgError
import com.lulabs.consolu.service.SessionInfo
import com.lulabs.consolu.service.SessionListener
import com.lulabs.consolu.service.SessionState
import com.lulabs.consolu.ui.common.BaseActivity
import com.lulabs.consolu.ui.common.ThemeApply
import com.lulabs.consolu.ui.files.model.RootProbe
import com.lulabs.consolu.ui.kit.AppBar
import com.lulabs.consolu.ui.kit.CSwitch
import com.lulabs.consolu.ui.kit.Controls
import com.lulabs.consolu.ui.kit.EmptyState
import com.lulabs.consolu.ui.kit.NoAutofillEditText
import com.lulabs.consolu.ui.kit.Segmented
import com.lulabs.consolu.ui.kit.Sheet
import com.lulabs.consolu.ui.kit.Type
import com.lulabs.consolu.ui.kit.Ui
import com.lulabs.consolu.ui.kit.Ui.MATCH
import com.lulabs.consolu.ui.kit.Ui.WRAP
import com.lulabs.consolu.ui.kit.Ui.dp
import com.lulabs.consolu.ui.kit.Ui.lp
import com.lulabs.consolu.ui.kit.Ui.m
import com.lulabs.consolu.ui.logs.model.LogAnchor
import com.lulabs.consolu.ui.logs.model.LogBatch
import com.lulabs.consolu.ui.logs.model.LogEnd
import com.lulabs.consolu.ui.logs.model.LogFollow
import com.lulabs.consolu.ui.logs.model.LogItem
import com.lulabs.consolu.ui.logs.model.LogLines
import com.lulabs.consolu.ui.logs.model.LogSep
import com.lulabs.consolu.ui.logs.model.LogStamp
import com.lulabs.consolu.ui.logs.model.LogWindow
import com.lulabs.consolu.ui.port.Backend
import com.lulabs.consolu.ui.workspace.WorkspaceNav
import java.io.IOException
import java.text.NumberFormat
import java.util.concurrent.atomic.AtomicBoolean
import com.lulabs.consolu.ui.common.Fmt

/*
 * Consolu 0.5 lane tools05 — log viewer (WORKSPACE_CONTRACT W-8). One openRaw Exec channel (no PTY) per follow, its
 * command from ws-core05's LogCommands.follow (tail -F / journalctl -f / docker logs -f, read-only). Reader thread →
 * core/ws LogLineSplitter → LogRing (10,000 lines AND 4 MiB) + LogBatch; the main thread drains the batch at most once
 * per frame (16 ms) and only when lines arrived, appending to LogWindow (filter + Aa + level chips) incrementally.
 * The channel closes on Stop, on a new follow (Lines / Resume / sudo), on leaving the screen (onStop; coming back resumes
 * with N = 0 + a separator) and in onDestroy. "Read with sudo" (W-3) is offered only after the follow said "@@ws noread"
 * AND FilesHub's RootProbe (`sudo -n true`, never a password prompt) succeeded; an intent with sudo=true starts as the
 * login user too and switches only after both checks pass. Pure logic: ui/logs/model (JVM-tested, perf numbers).
 */
class LogActivity : BaseActivity() {
    val navSessionId: String? get() = intent?.getStringExtra(EXTRA_SESSION)
    val navHostId: String? get() = intent?.getStringExtra(EXTRA_HOST)

    private val main = Handler(Looper.getMainLooper())
    private lateinit var sessionId: String
    private lateinit var hostId: String
    private lateinit var source: LogSource
    private var wantSudo = false
    private var backlog = LogLines.DEFAULT
    private var wrap = false
    private var dead = false
    private var sessionEnded = false
    private var sessionLive = true

    // ---- stream state
    private val ring = LogRing(MAX_LINES, MAX_BYTES)
    private val window = LogWindow()
    private val follow = LogFollow()
    private val batch = LogBatch()
    @Volatile private var gen = 0
    private var cur: Follow? = null
    private var running = false
    private var opening = false
    private var endKind: LogEnd.Kind? = null
    private var sudoOk: Boolean? = null
    private var probing = false
    private var pendingResume = false
    private var resumeOnStart = false
    private var pausedDirty = false
    /** review-sec-vc35 NIT 1: the reading position held while a filter shows 0 rows (a typo, then backspace, keeps the place). */
    private var heldAnchor = -1L
    private var heldTop = 0
    private val readAnchor = LogAnchor() // dev-phone-vc37 N9 (1.0)
    /** dev-emu-vc36 N10: the first seq that arrived after the list left the newest line (the pill re-counts from it). */
    private var sinceSeq = 0L
    private val expanded = HashSet<Long>()
    private var userScrolling = false
    private val tickPosted = AtomicBoolean(false)
    private var lastStatusMs = 0L
    private var statusPending = false

    /** One follow's reader-side state (written by the reader threads / the channel's close callback). */
    private class Follow(val my: Int, val ch: RawChannel) {
        @Volatile var marker: LogMarker? = null
        @Volatile var err: LogMarker? = null
        @Volatile var end: RawChannelEnd? = null
        @Volatile var readDone = false
        var waited = false
    }

    // ---- views
    private lateinit var bar: AppBar
    private lateinit var followBtn: ImageView
    private lateinit var filter: NoAutofillEditText
    private lateinit var clearBtn: ImageView
    private lateinit var caseChip: Controls.Chip
    private val levelChips = LinkedHashMap<LogLevel, Controls.Chip>()
    private lateinit var list: ListView
    private lateinit var pill: TextView
    private lateinit var listEmpty: TextView
    private lateinit var banner: LinearLayout
    private lateinit var bannerT: TextView
    private lateinit var bannerB: TextView
    private lateinit var bannerActions: LinearLayout
    private lateinit var empty: EmptyState
    private lateinit var statusV: TextView
    private val adapter = Rows()

    // ---- colours + tags, resolved once (index = LogLevel.ordinal)
    private val lvFg = IntArray(LogLevel.values().size)
    private val lvBg = IntArray(LogLevel.values().size)
    private val lvTag = arrayOfNulls<String>(LogLevel.values().size)
    private var cText = 0
    private var cMuted = 0
    private var tagMinW = 0
    private lateinit var tagFace: Typeface

    private val sessionListener = object : SessionListener {
        override fun onSessionsChanged(sessions: List<SessionInfo>) { main.post { onSessions() } }
    }

    private val tick = Runnable { tickPosted.set(false); if (!dead) drainTick() }
    private val statusRun = Runnable { statusPending = false; status(true) }
    private val applyFilterRun = Runnable { applyFilter() }

    override fun onCreate(savedInstanceState: Bundle?) {
        ThemeApply.apply(this)
        super.onCreate(savedInstanceState)
        WorkspaceNav.install(this)
        val sid = navSessionId; val hid = navHostId; val src = sourceOf(intent)
        if (sid.isNullOrEmpty() || hid.isNullOrEmpty() || src == null) {
            setTitle(R.string.p5t_log_file)
            stage.setContent(Ui.vbox(this)); stage.snack(getString(R.string.p5t_bad_launch))
            main.postDelayed({ finish() }, 1500); return
        }
        sessionId = sid; hostId = hid
        // W-3: always start as the login user; sudo only after "can't read" AND `sudo -n true` works
        source = if (src is LogSource.File && src.sudo) { wantSudo = true; LogSource.File(src.path, false) } else src
        resolveColours()
        // review-ux-0.5 M2: on a phone (< 600 dp) a one-line row shows only the timestamp prefix, so start wrapped;
        // ⋮ Wrap still turns it off (one line per row, tap to expand). 1.0 (tools10): the user's own Wrap choice is
        // remembered across opens (WRAP_PREFS); the width rule is only the first-run default.
        val wp = applicationContext.getSharedPreferences(WRAP_PREFS, Context.MODE_PRIVATE)
        wrap = if (wp.contains(WRAP_KEY)) wp.getBoolean(WRAP_KEY, true) else resources.configuration.screenWidthDp < 600
        stage.setContent(build())
        bindTitle()
        Backend.sessions(this).addListener(sessionListener)
        onSessions()
        if (sessionEnded) showEnded() else startFollow(backlog, false)
    }

    override fun onStart() {
        super.onStart()
        if (resumeOnStart && !dead) { resumeOnStart = false; resume() }
    }

    /** W-8: leaving the screen closes the channel; coming back resumes (N = 0 + a separator). */
    override fun onStop() {
        if (::sessionId.isInitialized && running && !isFinishing) {
            resumeOnStart = true
            closeCurrent(); running = false; endKind = LogEnd.Kind.STOPPED
            updateFollowBtn(); status(true)
        }
        super.onStop()
    }

    override fun onDestroy() {
        dead = true
        if (::sessionId.isInitialized) { Backend.sessions(this).removeListener(sessionListener); closeCurrent() }
        main.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    // ================================================================== layout
    private fun resolveColours() {
        cText = Ui.color(this, R.color.cl_text); cMuted = Ui.color(this, R.color.cl_muted)
        fun set(l: LogLevel, fg: Int, bg: Int, tag: Int) { lvFg[l.ordinal] = Ui.color(this, fg); lvBg[l.ordinal] = Ui.color(this, bg); lvTag[l.ordinal] = getString(tag) }
        set(LogLevel.ERROR, R.color.p5t_lv_err_fg, R.color.p5t_lv_err_bg, R.string.p5t_log_tag_error)
        set(LogLevel.WARN, R.color.p5t_lv_warn_fg, R.color.p5t_lv_warn_bg, R.string.p5t_log_tag_warn)
        set(LogLevel.INFO, R.color.p5t_lv_info_fg, R.color.p5t_lv_info_bg, R.string.p5t_log_tag_info)
        set(LogLevel.DEBUG, R.color.p5t_lv_debug_fg, R.color.p5t_lv_debug_bg, R.string.p5t_log_tag_debug)
        tagFace = Typeface.create(Ui.mono(this), Typeface.BOLD)
        val probe = Ui.monoText(this, "", TAG_SP).apply { typeface = tagFace }
        val widest = lvTag.filterNotNull().maxOf { probe.paint.measureText(it) }
        tagMinW = (widest + dp(this, 10)).toInt()
    }

    private fun build(): View {
        val ctx = this
        val col = Ui.vbox(ctx)
        col.setBackgroundColor(Ui.color(ctx, R.color.cl_bg))
        Ui.padForInsets(col, top = true, bottom = true, sides = true, ime = true)
        bar = AppBar(ctx).nav(R.drawable.ic_cl_back, getString(R.string.cl_back)) { finish() }
        bar.subV.ellipsize = TextUtils.TruncateAt.START
        followBtn = Controls.iconButton(ctx, R.drawable.ic_p5t_pause, getString(R.string.p5t_log_pause)) { onFollowBtn() }
        bar.action(followBtn)
        bar.action(Controls.iconButton(ctx, R.drawable.ic_cl_more, getString(R.string.cl_more)) { openMenu() })
        col.addView(bar, lp(MATCH, WRAP))

        // filter field (literal text) + Aa + level chips
        val fBox = Ui.hbox(ctx).apply {
            gravity = Gravity.CENTER_VERTICAL
            background = Ui.round(ctx, Ui.color(ctx, R.color.cl_surface2), 24f)
            minimumHeight = dp(ctx, 48)
            Ui.pad(this, 16, 0, 4, 0)
        }
        fBox.addView(Ui.image(ctx, R.drawable.ic_cl_search, R.color.cl_muted, 20).also { Ui.quiet(it) },
            lp(dp(ctx, 20), dp(ctx, 20)).m(ctx, 0, 0, 10, 0))
        filter = NoAutofillEditText(ctx).apply {
            background = null; setPadding(0, 0, 0, 0)
            textSize = 14.5f; typeface = Ui.mono(ctx)
            setTextColor(Ui.color(ctx, R.color.cl_text)); setHintTextColor(Ui.color(ctx, R.color.cl_muted))
            hint = getString(R.string.p5t_log_filter_hint)
            contentDescription = getString(R.string.p5t_log_filter_a11y)
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
        }
        fBox.addView(filter, lp(0, dp(ctx, 48), 1f))
        clearBtn = Controls.iconButton(ctx, R.drawable.ic_cl_x, getString(R.string.p5t_log_filter_clear), R.color.cl_muted) {
            filter.setText(""); filter.requestFocus()
        }
        clearBtn.visibility = View.GONE
        fBox.addView(clearBtn)
        col.addView(fBox, lp(MATCH, WRAP).m(ctx, 12, 4, 12, 0))
        filter.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) {
                clearBtn.visibility = if (s.isNullOrEmpty()) View.GONE else View.VISIBLE
                main.removeCallbacks(applyFilterRun); main.postDelayed(applyFilterRun, FILTER_DEBOUNCE_MS)
            }
        })

        val chips = Ui.hbox(ctx).apply { gravity = Gravity.CENTER_VERTICAL; Ui.pad(this, 8, 0, 8, 0) }
        caseChip = chip(getString(R.string.p5t_find_case), getString(R.string.p5t_log_case_a11y))
        chips.addView(caseChip, lp(WRAP, WRAP).m(ctx, 4, 0, 4, 0))
        for ((l, s) in listOf(LogLevel.ERROR to R.string.p5t_log_lv_error, LogLevel.WARN to R.string.p5t_log_lv_warn,
                LogLevel.INFO to R.string.p5t_log_lv_info, LogLevel.DEBUG to R.string.p5t_log_lv_debug)) {
            val c = chip(getString(s), getString(s))
            levelChips[l] = c
            chips.addView(c, lp(WRAP, WRAP).m(ctx, 4, 0, 4, 0))
        }
        col.addView(HorizontalScrollView(ctx).apply { isHorizontalScrollBarEnabled = false; addView(chips) }, lp(MATCH, WRAP))

        // banner (connection lost / ended / failed) above the list, so no line is covered
        banner = Ui.vbox(ctx).apply {
            background = Ui.round(ctx, Ui.color(ctx, R.color.cl_surface2), 14f)
            Ui.pad(this, 14, 10, 10, 6); visibility = View.GONE
        }
        bannerT = Ui.text(ctx, null, Type.ROW_TITLE).apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
        bannerB = Ui.text(ctx, null, Type.BODY_SM, R.color.cl_muted)
        bannerActions = Ui.hbox(ctx).apply { gravity = Gravity.END or Gravity.CENTER_VERTICAL }
        banner.addView(bannerT, lp(MATCH, WRAP)); banner.addView(bannerB, lp(MATCH, WRAP).m(ctx, 0, 2, 0, 0))
        banner.addView(bannerActions, lp(MATCH, WRAP).m(ctx, 0, 2, 0, 0))
        col.addView(banner, lp(MATCH, WRAP).m(ctx, 12, 4, 12, 4))
        col.addView(Ui.divider(ctx), lp(MATCH, dp(ctx, 1)))

        // the log list (terminal font) + pill + empty / state views
        val frame = FrameLayout(ctx)
        list = ListView(ctx).apply {
            divider = null; selector = android.graphics.drawable.ColorDrawable(0)
            setBackgroundColor(Ui.color(ctx, R.color.p5t_log_bg))
            clipToPadding = false; setPadding(0, dp(ctx, 4), 0, dp(ctx, 8))
            isFastScrollEnabled = true
            adapter = this@LogActivity.adapter
            // rows handle their own tap (expand) and long-press (copy): see lineView
            setOnScrollListener(object : AbsListView.OnScrollListener {
                override fun onScrollStateChanged(v: AbsListView?, s: Int) {
                    userScrolling = s != AbsListView.OnScrollListener.SCROLL_STATE_IDLE
                    if (!userScrolling) onUserScroll()
                }
                override fun onScroll(v: AbsListView?, first: Int, visible: Int, total: Int) { if (userScrolling) onUserScroll() }
            })
        }
        frame.addView(list, Ui.flp(MATCH, MATCH))
        listEmpty = Ui.text(ctx, null, Type.BODY_SM, R.color.cl_muted).apply { gravity = Gravity.CENTER; Ui.pad(this, 24, 32, 24, 32) }
        frame.addView(listEmpty, Ui.flp(MATCH, WRAP, Gravity.TOP))
        pill = Controls.smallPrimary(ctx, "") { jumpToEnd() }.apply { elevation = Ui.dpF(ctx, 4f); visibility = View.GONE }
        frame.addView(pill, Ui.flp(WRAP, WRAP, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).m(ctx, 0, 0, 0, 10))
        empty = EmptyState(ctx).apply { visibility = View.GONE; setBackgroundColor(Ui.color(ctx, R.color.cl_bg)) }
        frame.addView(empty.scrollable(), Ui.flp(MATCH, MATCH)) // S2: scrolls at 360 dp / large font instead of clipping
        col.addView(frame, lp(MATCH, 0, 1f))

        // status line ("Following · 1,234 lines · showing the last 10,000 lines")
        col.addView(Ui.divider(ctx), lp(MATCH, dp(ctx, 1)))
        // P-1 (1.0): up to 2 lines, so at 2.0× / 360 dp the match count and "n new" aren't cut off the end
        statusV = Ui.text(ctx, null, Type.CAPTION, R.color.cl_muted).apply {
            maxLines = 2; ellipsize = TextUtils.TruncateAt.END
            setBackgroundColor(Ui.color(ctx, R.color.cl_surface)); Ui.pad(this, 16, 8, 16, 8)
        }
        col.addView(statusV, lp(MATCH, WRAP))
        return col
    }

    private fun chip(label: String, a11y: String): Controls.Chip {
        val c = Controls.Chip(this, label)
        c.contentDescription = a11y
        c.setOnClickListener { c.setSelectedChip(!c.chipSelected); c.contentDescription = a11y; applyFilter() }
        return c
    }

    private fun nf(n: Long): String = NumberFormat.getIntegerInstance(resources.configuration.locales[0]).format(n)
    private fun nf(n: Int): String = nf(n.toLong())

    private fun sourceTitle(): String = when (val s = source) {
        is LogSource.File -> SftpPaths.display(s.path.trimEnd('/').substringAfterLast('/').ifEmpty { s.path })
        is LogSource.Journal -> s.unit?.let { SftpPaths.display(it) } ?: getString(R.string.p5t_log_journal)
        is LogSource.Docker -> SftpPaths.display(s.container)
    }

    private fun sourceSub(): String? = when (val s = source) {
        is LogSource.File -> SftpPaths.display(s.path) + if (s.sudo) getString(R.string.cl_sep) + getString(R.string.p5t_log_st_sudo) else ""
        is LogSource.Journal -> if (s.unit != null) getString(R.string.p5t_log_journal) else null
        is LogSource.Docker -> getString(R.string.p5t_log_docker)
    }

    private fun bindTitle() {
        bar.title(sourceTitle(), sourceSub())
        title = sourceTitle()
    }

    // ================================================================== follow lifecycle
    private fun startFollow(n: Int, resumed: Boolean) {
        if (dead) return
        closeCurrent()
        if (sessionEnded) { showEnded(); return }
        val cmd = try { LogCommands.follow(source, n) } catch (e: WsArgError) {
            running = false; showFull(R.drawable.ic_cl_alert, getString(R.string.p5t_log_failed_t), getString(R.string.p5t_log_bad_source), false)
            return
        }
        val my = ++gen
        if (resumed) { val s = LogSep.line(System.currentTimeMillis()); ring.add(s); batch.add(ring.added - 1, s); postTick() }
        running = true; opening = true; endKind = null
        hideBanner(); empty.visibility = View.GONE
        updateFollowBtn(); status(true)
        Backend.sessions(this).openRaw(sessionId, RawChannelRequest.Exec(cmd.command)) { ch, fail ->
            if (dead || my != gen) { if (ch != null) closeAsync(ch); return@openRaw }
            opening = false
            if (ch == null) {
                if (fail?.netCode == "channel_refused") end(LogEnd.Kind.FAILED, null, getString(R.string.cn_err_channel_refused))
                else end(LogEnd.Kind.LOST, null, null)
                return@openRaw
            }
            val f = Follow(my, ch)
            cur = f
            ch.setOnClosed { e -> f.end = e; main.post { checkDone(f, false) } }
            startReaders(f)
            status(true)
        }
    }

    /**
     * Reader threads: stdout → splitter → ring + batch; stderr (sudo's own errors) → only the error classifier.
     * Never sendEof here (WORKSPACE_CONTRACT §9 rev 3, R3): LogCommands.follow wraps the follow in a stdin watchdog that
     * kills it when stdin ends, so stdin stays open until close() — closing the channel is what ends the server's follow.
     */
    private fun startReaders(f: Follow) {
        Thread({
            val sp = LogLineSplitter()
            var first = true
            val sink: (String) -> Unit = sink@{ line ->
                if (f.my != gen) return@sink
                if (first) { first = false; val m = LogCommands.marker(line); if (m != null) { f.marker = m; return@sink } }
                f.err = if (line.length <= ERR_SCAN) LogCommands.errorOf(line) else null
                ring.add(line)
                batch.add(ring.added - 1, line)
                postTick()
            }
            val buf = ByteArray(16 * 1024)
            try {
                val s = f.ch.input
                while (f.my == gen) { val n = s.read(buf); if (n < 0) break; if (n > 0) sp.feed(buf, 0, n, sink) }
                sp.flush(sink)
            } catch (_: IOException) {} catch (_: RuntimeException) {}
            f.readDone = true
            main.post { checkDone(f, false) }
        }, "consolu-log-read").apply { isDaemon = true }.start()
        Thread({
            val sp = LogLineSplitter(1024)
            val sink: (String) -> Unit = { line -> LogCommands.errorOf(line)?.let { f.err = it } }
            val buf = ByteArray(4096)
            var total = 0
            try {
                val s = f.ch.stderr
                while (f.my == gen) { val n = s.read(buf); if (n < 0) break; total += n; if (n > 0 && total <= 65_536) sp.feed(buf, 0, n, sink) }
                sp.flush(sink)
            } catch (_: IOException) {} catch (_: RuntimeException) {}
        }, "consolu-log-err").apply { isDaemon = true }.start()
    }

    private fun postTick() { if (tickPosted.compareAndSet(false, true)) main.postDelayed(tick, TICK_MS) }

    /** The follow ended on its own (EOF and/or the channel closed): classify it once both are in. */
    private fun checkDone(f: Follow, force: Boolean) {
        if (dead || f.my != gen || cur !== f || !f.readDone) return
        val e = f.end
        if (e == null && !force) { if (!f.waited) { f.waited = true; main.postDelayed({ checkDone(f, true) }, EXIT_WAIT_MS) }; return }
        drainTick()
        cur = null
        closeAsync(f.ch)
        val s = Backend.sessions(this).session(sessionId)
        val lost = (e?.connectionLost ?: false) || s == null || s.state != SessionState.CONNECTED
        val exit = e?.exitStatus ?: f.ch.exitStatus
        end(LogEnd.of(f.marker, f.err, exit, lost, false), exit, null)
    }

    private fun closeCurrent() {
        gen++
        val f = cur; cur = null; opening = false
        if (f != null) closeAsync(f.ch)
    }

    private fun closeAsync(ch: RawChannel) {
        // C11 (rev 3 §9 R3): TERM first (best effort; core/ws's stdin watchdog ends the follow when the channel closes anyway).
        Thread({ try { ch.signal("TERM") } catch (_: Exception) {}; try { ch.close() } catch (_: Exception) {} }, "consolu-log-close")
            .apply { isDaemon = true }.start()
    }

    private fun stopFollow() {
        if (!running) return
        closeCurrent(); drainTick()
        end(LogEnd.Kind.STOPPED, null, null)
    }

    /** Resume after Stop / a drop / an end: N = 0 + a separator line (nothing loaded yet = a normal start). */
    private fun resume() {
        if (dead) return
        val s = Backend.sessions(this).session(sessionId)
        if (sessionEnded) { showEnded(); return }
        if (s?.state != SessionState.CONNECTED) {
            pendingResume = true
            showBanner(getString(R.string.p5t_log_waiting), null, false)
            return
        }
        pendingResume = false
        follow.follow(); refill(false)
        startFollow(if (ring.added == 0L) backlog else 0, ring.added > 0L)
        updatePill()
    }

    /** A fresh follow with the chosen backlog (Lines, Load again): the old lines go. */
    private fun reload() {
        if (dead) return
        closeCurrent()
        ring.clear(); expanded.clear(); batch.drain()
        follow.follow(); refill(false); updatePill() // review-sec-vc36 NIT 2: a stale pill must not outlive the old lines
        if (sessionEnded) { running = false; showEnded(); return }
        startFollow(backlog, false)
    }

    private fun end(k: LogEnd.Kind, exit: Int?, detail: String?) {
        running = false; opening = false; endKind = k
        updateFollowBtn(); status(true); updateListEmpty()
        val path = (source as? LogSource.File)?.path?.let { SftpPaths.display(it) } ?: sourceTitle()
        when (k) {
            LogEnd.Kind.STOPPED -> hideBanner()
            LogEnd.Kind.LOST -> if (sessionEnded) showEnded() else showBanner(getString(R.string.p5t_log_lost), null, true)
            LogEnd.Kind.ENDED -> showBanner(getString(R.string.p5t_log_ended_t), getString(R.string.p5t_log_ended_b), true)
            LogEnd.Kind.FAILED -> showBanner(getString(R.string.p5t_log_failed_t), detail ?: getString(R.string.p5t_log_failed_b, exit?.toString() ?: getString(R.string.p5t_unknown)), true)
            LogEnd.Kind.MISSING -> showFull(R.drawable.ic_cl_filetext, getString(R.string.p5t_log_missing_t), getString(R.string.p5t_log_missing_b, path), true)
            LogEnd.Kind.IS_DIR -> showFull(R.drawable.ic_cl_folder, getString(R.string.p5t_log_isdir_t), getString(R.string.p5t_log_isdir_b, path), false)
            LogEnd.Kind.NO_READ -> noRead(path)
            LogEnd.Kind.NO_JOURNAL -> showFull(R.drawable.ic_cl_info, getString(R.string.p5t_log_nojournal_t), getString(R.string.p5t_log_nojournal_b), false)
            LogEnd.Kind.NO_DOCKER -> showFull(R.drawable.ic_cl_info, getString(R.string.p5t_log_nodocker_t), getString(R.string.p5t_log_nodocker_b), false)
            LogEnd.Kind.DOCKER_NO_PERMISSION -> showFull(R.drawable.ic_cl_lock, getString(R.string.p5t_log_docker_perm_t), getString(R.string.p5t_log_docker_perm_b), true)
            LogEnd.Kind.DOCKER_DOWN -> showFull(R.drawable.ic_cl_alert, getString(R.string.p5t_log_docker_down_t), getString(R.string.p5t_log_docker_down_b), true)
            LogEnd.Kind.NO_SUCH_CONTAINER -> showFull(R.drawable.ic_cl_alert, getString(R.string.p5t_log_no_container_t), getString(R.string.p5t_log_no_container_b, sourceTitle()), true)
            LogEnd.Kind.SUDO_NEEDS_PASSWORD -> showFull(R.drawable.ic_cl_lock, getString(R.string.p5t_log_sudo_pw_t), getString(R.string.p5t_log_sudo_pw_b), false)
        }
    }

    /** "@@ws noread": plain words; when `sudo -n true` works (W-3) offer Read with sudo (or take it, if the intent asked). */
    private fun noRead(path: String) {
        showFull(R.drawable.ic_cl_lock, getString(R.string.p5t_log_noread_t), getString(R.string.p5t_log_noread_b, path), true)
        val src = source as? LogSource.File ?: return
        if (src.sudo) return
        probeSudo { ok ->
            if (dead || endKind != LogEnd.Kind.NO_READ || !LogEnd.offerSudo(LogEnd.Kind.NO_READ, true, sudoOk, src.sudo)) return@probeSudo
            if (!ok) return@probeSudo
            if (wantSudo) { wantSudo = false; useSudo(); return@probeSudo }
            empty.bodyV.text = getString(R.string.p5t_log_noread_sudo_b, path)
            empty.actionsBox.addView(Controls.primary(this, getString(R.string.p5t_log_sudo), R.drawable.ic_cl_lock) { useSudo() },
                0, lp(MATCH, WRAP).m(this, 0, 0, 0, 10))
        }
    }

    private fun probeSudo(done: (Boolean) -> Unit) {
        sudoOk?.let { done(it); return }
        if (probing) return
        probing = true
        // FilesHub's root probe (WORKSPACE_CONTRACT W-3): `sudo -n true` — never prompts, changes nothing.
        Backend.sessions(this).exec(sessionId, RootProbe.COMMAND, PROBE_TIMEOUT_MS, 4096) { out, _ ->
            probing = false
            if (dead) return@exec
            if (out != null && !out.timedOut) sudoOk = RootProbe.ok(out.exitCode, out.stdoutText())
            done(sudoOk == true)
        }
    }

    private fun useSudo() {
        val src = source as? LogSource.File ?: return
        if (!LogEnd.offerSudo(endKind ?: return, true, sudoOk, src.sudo)) return
        source = LogSource.File(src.path, true)
        bindTitle()
        reload()
    }

    private fun onSessions() {
        if (dead || !::sessionId.isInitialized) return
        val s = Backend.sessions(this).session(sessionId)
        val ended = s == null || s.state == SessionState.DISCONNECTED || s.state == SessionState.FAILED
        sessionLive = s?.state == SessionState.CONNECTED
        if (ended != sessionEnded) {
            sessionEnded = ended
            if (ended) {
                pendingResume = false
                if (running) { closeCurrent(); drainTick(); running = false; showEnded() }
                else if (endKind == LogEnd.Kind.LOST || endKind == null) showEnded()
            }
        }
        if (sessionLive && pendingResume && !sessionEnded) resume()
    }

    // ================================================================== drawing the stream
    /** Main thread, at most once per frame and only after lines arrived (no idle wakeups). */
    private fun drainTick() {
        if (!::list.isInitialized) return
        val d = batch.drain()
        if (d.count == 0 && !d.overflow) { status(false); return }
        if (!follow.rendering) { follow.onLines(d.count); pausedDirty = true; status(false); return }
        if (d.overflow) {
            refill(true)
            follow.onOverflow(d.count, window.countFrom(sinceSeq)) // review-sec-vc37 NIT 1: scrolled = re-count shown rows
        } else {
            val firstKept = synchronized(ring) { ring.added - ring.size }
            val first = list.firstVisiblePosition
            // dev-emu-vc36 N9: setSelectionFromTop measures from inside the list's top padding, so the row's top is
            // taken the same way (child.top − paddingTop); else every keep moved the place down by the padding (8 px).
            // review-sec-vc37 NIT 2: only when a first row exists (an empty list has no row top to measure: 0, not −padding).
            val top = list.getChildAt(0)?.let { it.top - list.paddingTop } ?: 0
            val delta = window.append(d.seqs, d.lines, d.count, firstKept)
            // review-sec-vc36 NIT 3: once rows show again the held place is spent (what's on screen is the place now)
            if (window.size > 0) { heldAnchor = -1L; heldTop = 0 }
            if (delta.appended == 0 && delta.removedHead == 0) { status(false); return }
            if (expanded.size > 256) expanded.removeAll { it < firstKept }
            adapter.notifyDataSetChanged()
            when (follow.onLines(delta.appended)) {
                LogFollow.Act.SCROLL_TO_END -> if (window.size > 0) list.setSelection(window.size - 1)
                LogFollow.Act.KEEP_POSITION -> if (delta.removedHead > 0 && window.size > 0) list.setSelectionFromTop((first - delta.removedHead).coerceIn(0, window.size - 1), top)
                LogFollow.Act.NONE -> {}
            }
        }
        updatePill(); updateListEmpty(); status(false)
    }

    /** Rebuilds the shown rows from the ring (filter change, overflow, un-pause); keeps the reading position when scrolled. */
    private fun refill(keepPos: Boolean) {
        val scrolled = keepPos && follow.mode == LogFollow.Mode.SCROLLED
        val seen = when {
            !scrolled -> -1L
            window.size > 0 -> window[list.firstVisiblePosition.coerceIn(0, window.size - 1)].seq
            else -> heldAnchor
        }
        val seenTop = if (scrolled && window.size == 0) heldTop else (list.getChildAt(0)?.let { it.top - list.paddingTop } ?: 0) // N9; NIT 2
        // dev-phone-vc37 N9 (1.0): while the view still sits on the stand-in for a line a filter hid, keep that hidden line
        val (anchor, top) = if (scrolled && window.size > 0) readAnchor.target(seen, seenTop) else seen to seenTop
        if (!scrolled) readAnchor.clear()
        val (snap, first) = synchronized(ring) { ring.snapshot() to (ring.added - ring.size) }
        window.refill(snap, first)
        if (window.size == 0) { heldAnchor = anchor; heldTop = top } else { heldAnchor = -1L; heldTop = 0 }
        pausedDirty = false
        adapter.notifyDataSetChanged()
        when {
            // dev-emu-vc34 M1: a filter that matches nothing while scrolled left 0 rows, and setSelectionFromTop(0) on an
            // empty list asked the adapter for row 0's id (IndexOutOfBounds → crash). With no rows there is nothing to keep.
            anchor >= 0 && window.size > 0 -> {
                val i = window.indexOfSeq(anchor).coerceIn(0, window.size - 1)
                list.setSelectionFromTop(i, top)
                readAnchor.placed(anchor, top, window[i].seq)
            }
            follow.mode == LogFollow.Mode.FOLLOW && window.size > 0 -> list.setSelection(window.size - 1)
        }
        updateListEmpty()
    }

    private fun applyFilter() {
        if (!::list.isInitialized) return
        val levels = levelChips.filterValues { it.chipSelected }.keys
        if (window.setFilter(filter.text?.toString() ?: "", caseChip.chipSelected, levels)) {
            refill(true)
            follow.recount(window.countFrom(sinceSeq)) // N10: no-op unless scrolled up
            updatePill(); status(true)
        }
    }

    private fun atBottom(): Boolean {
        val n = adapter.count
        if (n == 0) return true
        if (list.lastVisiblePosition < n - 1) return false
        val c = list.getChildAt(list.childCount - 1) ?: return true
        return c.bottom <= list.height - list.paddingBottom + dp(this, 2)
    }

    private fun onUserScroll() {
        val was = follow.mode
        follow.onScroll(atBottom())
        if (follow.mode != was) {
            if (follow.mode == LogFollow.Mode.SCROLLED) sinceSeq = window.lastSeq + 1 // N10
            updateFollowBtn(); updatePill(); status(true)
        }
    }

    private fun jumpToEnd() {
        val wasPaused = follow.mode == LogFollow.Mode.PAUSED
        follow.follow()
        if (wasPaused || pausedDirty) refill(false)
        else if (window.size > 0) list.setSelection(window.size - 1)
        updatePill(); updateFollowBtn(); status(true)
    }

    private fun onFollowBtn() {
        when {
            !running && !opening -> resume()
            // dev-emu-vc35 N1: scrolled up = not following, so the button is Follow (jump to the newest line), not Pause
            follow.mode == LogFollow.Mode.PAUSED || follow.mode == LogFollow.Mode.SCROLLED -> jumpToEnd()
            else -> { follow.pause(); updatePill(); updateFollowBtn(); status(true) }
        }
    }

    /**
     * Pause while following; Follow (ic_p10t_follow, jump to the newest line) while paused or scrolled up (dev-emu-vc35 N1);
     * Resume (▷) once the stream ended. N8 (1.0): Follow and Resume no longer share the ▷ glyph.
     */
    private fun updateFollowBtn() {
        if (!::followBtn.isInitialized) return
        val live = running || opening
        val showPause = live && follow.mode == LogFollow.Mode.FOLLOW
        followBtn.setImageDrawable(Ui.icon(this, when {
            showPause -> R.drawable.ic_p5t_pause
            live -> R.drawable.ic_p10t_follow
            else -> R.drawable.ic_p5t_play
        }, R.color.cl_text))
        followBtn.contentDescription = getString(when {
            showPause -> R.string.p5t_log_pause
            !live -> R.string.p5t_log_resume
            else -> R.string.p5t_log_follow
        })
    }

    private fun updatePill() {
        val n = follow.pill
        // dev-emu-vc35 N3: with no rows shown (a filter that matches nothing) there is nothing to jump to, and the pill sat
        // on top of 「No lines match the filter」; the count comes back with the first matching row.
        // review-sec-vc36 NIT 1: nor over a full-screen state card (ended / lost), as updateListEmpty
        if (n <= 0L || window.size == 0 || empty.visibility == View.VISIBLE) { pill.visibility = View.GONE; return }
        pill.text = Fmt.plural(this@LogActivity, R.plurals.p5t_log_new_lines, n.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(), nf(n))
        pill.contentDescription = Fmt.plural(this@LogActivity, R.plurals.p5t_log_new_a11y, n.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(), nf(n))
        pill.visibility = View.VISIBLE
    }

    private fun updateListEmpty() {
        val show = window.size == 0 && empty.visibility != View.VISIBLE && !opening
        listEmpty.visibility = if (show) View.VISIBLE else View.GONE
        if (show) listEmpty.text = getString(if (window.filtering && ring.size > 0) R.string.p5t_log_no_match else R.string.p5t_log_empty)
    }

    /** The status line, throttled to 4/s (a trailing update is always scheduled). */
    private fun status(force: Boolean) {
        if (!::statusV.isInitialized) return
        val now = SystemClock.uptimeMillis()
        if (!force && now - lastStatusMs < STATUS_EVERY_MS) {
            if (!statusPending) { statusPending = true; main.postDelayed(statusRun, STATUS_EVERY_MS - (now - lastStatusMs)) }
            return
        }
        lastStatusMs = now
        val n = ring.size
        val parts = ArrayList<String>(5)
        parts.add(when {
            opening -> getString(R.string.p5t_log_st_connecting)
            running && follow.mode == LogFollow.Mode.PAUSED -> Fmt.plural(this@LogActivity, R.plurals.p5t_log_st_paused, n, nf(n))
            running && follow.mode == LogFollow.Mode.SCROLLED -> Fmt.plural(this@LogActivity, R.plurals.p10t_log_st_scrolled, n, nf(n)) // emu35-N1
            running -> Fmt.plural(this@LogActivity, R.plurals.p5t_log_st_following, n, nf(n))
            else -> Fmt.plural(this@LogActivity, R.plurals.p5t_log_st_stopped, n, nf(n))
        })
        if (follow.mode == LogFollow.Mode.PAUSED && follow.unseen > 0) parts.add(getString(R.string.p5t_log_st_new, nf(follow.unseen)))
        if (ring.dropped > 0) parts.add(getString(R.string.p5t_log_st_dropped, nf(n)))
        if (window.filtering) {
            var shown = 0
            for (i in 0 until window.size) if (!window[i].sep) shown++
            parts.add(getString(R.string.p5t_log_st_match, nf(shown), nf(n)))
        }
        if ((source as? LogSource.File)?.sudo == true) parts.add(getString(R.string.p5t_log_st_sudo))
        statusV.text = parts.joinToString(getString(R.string.cl_sep))
    }

    // ================================================================== states
    private fun showBanner(title: String, body: String?, resumeBtn: Boolean) {
        bannerT.text = title
        bannerB.text = body; bannerB.visibility = if (body.isNullOrEmpty()) View.GONE else View.VISIBLE
        bannerActions.removeAllViews()
        if (resumeBtn) bannerActions.addView(Controls.smallPrimary(this, getString(R.string.p5t_log_resume)) { resume() })
        bannerActions.visibility = if (resumeBtn) View.VISIBLE else View.GONE
        banner.visibility = View.VISIBLE
    }

    private fun hideBanner() { if (::banner.isInitialized) banner.visibility = View.GONE }

    private fun showFull(icon: Int, title: String, body: String?, retry: Boolean) {
        empty.actionsBox.removeAllViews(); empty.extra.removeAllViews()
        empty.set(icon, title, body)
        if (retry) empty.action(Controls.ghost(this, getString(R.string.p5t_log_reload), R.drawable.ic_cl_refresh) { reload() })
        empty.visibility = View.VISIBLE
        hideBanner(); updateListEmpty(); updatePill() // review-sec-vc36 NIT 1: no pill over the card
    }

    private fun showEnded() {
        running = false; opening = false; endKind = LogEnd.Kind.LOST
        updateFollowBtn(); status(true)
        if (::empty.isInitialized) showFull(R.drawable.ic_cl_plug, getString(R.string.p5t_ended_t), getString(R.string.p5t_ended_b), false)
    }

    // ================================================================== menu (⋮)
    private fun openMenu() {
        val ctx = this
        // M9 (1.0): opened while the filter keyboard is up, the sheet sat under the IME and 停止 / 重新載入 were out of reach
        // (test phone 37r-86). The keyboard goes down first; the filter keeps its text and comes back on its next tap.
        if (::filter.isInitialized) {
            (getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager)?.hideSoftInputFromWindow(filter.windowToken, 0)
            filter.clearFocus()
        }
        val sh = Sheet(stage)
        sh.header(sourceTitle(), sourceSub())
        sh.title(getString(R.string.cl_more))
        // M9: Stop / Reload first, so the sheet's main action is in reach at 2.0× text and with a short screen
        if (running || opening) sh.body.addView(Controls.row(ctx, getString(R.string.p5t_log_stop), null, R.drawable.ic_p10t_stop)
            .onClick { sh.dismiss(); stopFollow() }, lp(MATCH, WRAP))
        else sh.body.addView(Controls.row(ctx, getString(R.string.p5t_log_reload), null, R.drawable.ic_cl_refresh)
            .onClick { sh.dismiss(); reload() }, lp(MATCH, WRAP))
        sh.body.addView(Controls.section(ctx, getString(R.string.p5t_log_lines_title)), lp(MATCH, WRAP))
        val seg = Segmented(ctx)
        seg.set(LogLines.CHOICES.map { Segmented.Seg(nf(it)) }, LogLines.CHOICES.indexOf(backlog).coerceAtLeast(0))
        seg.contentDescription = getString(R.string.p5t_log_lines_title)
        seg.onSelect = { i -> val n = LogLines.CHOICES[i]; if (n != backlog) { backlog = n; sh.dismiss(); reload() } }
        sh.body.addView(seg, lp(MATCH, WRAP).m(ctx, 16, 0, 16, 8))

        val sw = CSwitch(ctx).apply {
            isChecked = wrap; contentDescription = getString(R.string.p5t_log_wrap)
            onUserToggle = { _, on -> setWrap(on) }
        }
        sh.body.addView(Controls.row(ctx, getString(R.string.p5t_log_wrap), null, R.drawable.ic_ed_wrap).trail(sw).onClick { sw.toggle() }, lp(MATCH, WRAP))

        val src = source as? LogSource.File
        if (src != null && src.sudo) {
            sh.body.addView(Controls.row(ctx, getString(R.string.p5t_log_sudo), null, R.drawable.ic_cl_lock).sub(getString(R.string.p5t_log_sudo_note))
                .trail(Controls.badge(ctx, getString(R.string.p5t_log_st_sudo), Controls.Tone.ACCESS)), lp(MATCH, WRAP))
        } else if (src != null && LogEnd.offerSudo(endKind ?: LogEnd.Kind.STOPPED, true, sudoOk, false)) {
            sh.body.addView(Controls.row(ctx, getString(R.string.p5t_log_sudo), null, R.drawable.ic_cl_lock).sub(getString(R.string.p5t_log_sudo_note))
                .onClick { sh.dismiss(); useSudo() }, lp(MATCH, WRAP))
        }
        sh.show()
    }

    private fun setWrap(on: Boolean) {
        wrap = on; expanded.clear()
        applicationContext.getSharedPreferences(WRAP_PREFS, Context.MODE_PRIVATE).edit().putBoolean(WRAP_KEY, on).apply()
        adapter.notifyDataSetChanged()
        if (follow.mode == LogFollow.Mode.FOLLOW && window.size > 0) list.setSelection(window.size - 1)
    }

    // ================================================================== rows
    private fun toggleRow(seq: Long) {
        if (wrap) return
        if (!expanded.add(seq)) expanded.remove(seq)
        adapter.notifyDataSetChanged()
    }

    private fun copyRow(text: String) {
        (getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager)?.setPrimaryClip(ClipData.newPlainText(sourceTitle(), text))
        stage.snack(getString(R.string.p5t_log_copied))
    }

    private fun levelWord(l: LogLevel): String = getString(when (l) {
        LogLevel.ERROR -> R.string.p5t_log_lv_error
        LogLevel.WARN -> R.string.p5t_log_lv_warn
        LogLevel.INFO -> R.string.p5t_log_lv_info
        LogLevel.DEBUG -> R.string.p5t_log_lv_debug
        LogLevel.NONE -> R.string.p5t_unknown
    })

    private class Holder(val stripe: View, val tag: TextView, val tagBg: GradientDrawable, val text: TextView)

    private inner class Rows : BaseAdapter() {
        override fun getCount() = window.size
        override fun getItem(p: Int): Any = window[p]
        // dev-emu-vc34 M1: the list may ask for an id outside the rows (e.g. a selection sync right after the rows emptied).
        override fun getItemId(p: Int) = if (p in 0 until window.size) window[p].seq else AdapterView.INVALID_ROW_ID
        override fun hasStableIds() = true
        override fun getViewTypeCount() = 2
        override fun getItemViewType(p: Int) = if (window[p].sep) 1 else 0
        override fun isEnabled(p: Int) = !window[p].sep
        override fun getView(p: Int, convert: View?, parent: ViewGroup?): View =
            if (window[p].sep) sepView(convert, window[p]) else lineView(convert, window[p])
    }

    private fun lineView(convert: View?, it: LogItem): View {
        val ctx = this
        val h: Holder
        val row: LinearLayout
        val old = convert?.tag as? Holder
        if (convert is LinearLayout && old != null) { row = convert; h = old } else {
            row = Ui.hbox(ctx).apply { gravity = Gravity.TOP; minimumHeight = dp(ctx, 32); background = Ui.ripple(ctx, null, 0f) }
            val stripe = View(ctx)
            row.addView(stripe, lp(dp(ctx, 3), MATCH))
            val bg = Ui.round(ctx, 0, 4f)
            val tag = Ui.monoText(ctx, "", TAG_SP).apply {
                typeface = tagFace; gravity = Gravity.CENTER; minWidth = tagMinW; background = bg
                Ui.pad(this, 4, 1, 4, 1)
            }
            Ui.quiet(tag)
            row.addView(tag, lp(WRAP, WRAP).m(ctx, 6, 7, 8, 0))
            val text = Ui.monoText(ctx, "", TEXT_SP)
            row.addView(text, lp(0, WRAP, 1f).m(ctx, 0, 6, 10, 6))
            h = Holder(stripe, tag, bg, text)
            row.tag = h
        }
        val lv = it.level
        if (lv == LogLevel.NONE) {
            h.stripe.setBackgroundColor(0); h.tag.visibility = View.INVISIBLE
        } else {
            val fg = lvFg[lv.ordinal]
            h.stripe.setBackgroundColor(fg)
            h.tag.visibility = View.VISIBLE; h.tag.text = lvTag[lv.ordinal]; h.tag.setTextColor(fg); h.tagBg.setColor(lvBg[lv.ordinal])
        }
        h.text.setTextColor(if (lv == LogLevel.DEBUG) cMuted else cText)
        val open = wrap || it.seq in expanded
        if (open) { h.text.maxLines = Int.MAX_VALUE; h.text.ellipsize = null } else { h.text.maxLines = 1; h.text.ellipsize = TextUtils.TruncateAt.END }
        // review-ux-0.5 N17 (1.0): a leading timestamp shows as its time only, dimmed (cMuted: the DEBUG rows' measured pair);
        // a row tapped open (Wrap off) shows the raw line; Copy always copies the raw line.
        val st = if (!wrap && it.seq in expanded) null else LogStamp.of(it.text)
        val shown: CharSequence = if (st == null) it.text else SpannableString(st.time + " " + st.rest).apply {
            setSpan(ForegroundColorSpan(cMuted), 0, st.time.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        h.text.text = shown
        Ui.quiet(h.text)
        val said = shown.toString()
        row.contentDescription = if (lv == LogLevel.NONE) said else getString(R.string.p5t_log_line_a11y, levelWord(lv), said)
        val seq = it.seq; val line = it.text
        if (wrap) { row.setOnClickListener(null); row.isClickable = false } else row.setOnClickListener { toggleRow(seq) }
        row.setOnLongClickListener { copyRow(line); true }
        Ui.a11yActions(row, click = if (wrap) null else getString(if (open) R.string.p5t_log_collapse_a11y else R.string.p5t_log_expand_a11y),
            longClick = getString(R.string.p5t_log_copy_line))
        return row
    }

    private fun sepView(convert: View?, it: LogItem): View {
        val ctx = this
        val tv = (convert as? TextView)?.takeIf { v -> v.tag == TAG_SEP } ?: Ui.text(ctx, null, Type.CAPTION, R.color.p5t_sep_fg).apply {
            tag = TAG_SEP; gravity = Gravity.CENTER
            setBackgroundColor(Ui.color(ctx, R.color.p5t_sep_bg)); Ui.pad(this, 12, 6, 12, 6)
        }
        val at = LogSep.time(it.text)
        tv.text = getString(R.string.p5t_log_resumed_sep, if (at != null) com.lulabs.consolu.ui.common.Fmt.time(ctx, at) /* 1.2.13 fix69 */ else getString(R.string.p5t_unknown))
        return tv
    }

    companion object {
        const val EXTRA_SESSION = "com.lulabs.consolu.extra.LOG_SESSION_ID"
        const val EXTRA_HOST = "com.lulabs.consolu.extra.LOG_HOST_ID"
        const val EXTRA_KIND = "com.lulabs.consolu.extra.LOG_KIND"   // "file" | "journal" | "docker"
        const val EXTRA_VALUE = "com.lulabs.consolu.extra.LOG_VALUE" // path / unit (may be absent for journal) / container
        const val EXTRA_SUDO = "com.lulabs.consolu.extra.LOG_SUDO"

        private const val MAX_LINES = 10_000
        /** 1.0 (tools10): the user's ⋮ Wrap choice, remembered across opens (one boolean; nothing about any server). */
        private const val WRAP_PREFS = "consolu_logs"
        private const val WRAP_KEY = "wrap"
        private const val MAX_BYTES = 4 shl 20
        private const val TICK_MS = 16L
        private const val STATUS_EVERY_MS = 250L
        private const val FILTER_DEBOUNCE_MS = 150L
        private const val EXIT_WAIT_MS = 500L
        private const val PROBE_TIMEOUT_MS = 10_000L
        private const val ERR_SCAN = 400
        private const val TEXT_SP = 12.5f
        private const val TAG_SP = 10.5f
        private const val TAG_SEP = "p5t_log_sep"

        fun intent(ctx: Context, sessionId: String, hostId: String, src: LogSource): Intent {
            val i = Intent(ctx, LogActivity::class.java).putExtra(EXTRA_SESSION, sessionId).putExtra(EXTRA_HOST, hostId)
            when (src) {
                is LogSource.File -> i.putExtra(EXTRA_KIND, "file").putExtra(EXTRA_VALUE, src.path).putExtra(EXTRA_SUDO, src.sudo)
                is LogSource.Journal -> { i.putExtra(EXTRA_KIND, "journal"); if (src.unit != null) i.putExtra(EXTRA_VALUE, src.unit) }
                is LogSource.Docker -> i.putExtra(EXTRA_KIND, "docker").putExtra(EXTRA_VALUE, src.container)
            }
            return i
        }

        /** The source an intent carries; null when it is malformed (the screen then closes with a snack). */
        fun sourceOf(i: Intent?): LogSource? {
            val v = i?.getStringExtra(EXTRA_VALUE)
            return when (i?.getStringExtra(EXTRA_KIND)) {
                "file" -> v?.let { LogSource.File(it, i.getBooleanExtra(EXTRA_SUDO, false)) }
                "journal" -> LogSource.Journal(v)
                "docker" -> v?.let { LogSource.Docker(it) }
                else -> null
            }
        }
    }
}

/** Seam (C10). Owner: lane tools05. Signature fixed (REQUEST to change). */
object LogLauncher {
    /** Follows [source] on live session [sessionId]. Main thread; never blocks (the channel opens inside the screen). */
    fun open(ctx: Context, sessionId: String, hostId: String, source: LogSource) {
        val i = LogActivity.intent(ctx, sessionId, hostId, source)
        if (ctx !is Activity) i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ctx.startActivity(i)
    }
}

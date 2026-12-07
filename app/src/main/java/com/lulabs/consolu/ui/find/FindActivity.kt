package com.lulabs.consolu.ui.find

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.InputType
import android.text.SpannableString
import android.text.Spanned
import android.text.TextUtils
import android.text.TextWatcher
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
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
import com.lulabs.consolu.core.sftp.SftpPaths
import com.lulabs.consolu.core.ssh.RawChannel
import com.lulabs.consolu.core.ssh.RawChannelRequest
import com.lulabs.consolu.core.ws.FindCommands
import com.lulabs.consolu.core.ws.FindParser
import com.lulabs.consolu.core.ws.FindQuery
import com.lulabs.consolu.core.ws.FindResult
import com.lulabs.consolu.core.ws.WsArgError
import com.lulabs.consolu.service.SessionInfo
import com.lulabs.consolu.service.SessionListener
import com.lulabs.consolu.service.SessionState
import com.lulabs.consolu.ui.common.BaseActivity
import com.lulabs.consolu.ui.common.Bg
import com.lulabs.consolu.ui.common.ThemeApply
import com.lulabs.consolu.ui.edit.EditorLauncher
import com.lulabs.consolu.ui.find.model.FindBuffer
import com.lulabs.consolu.ui.find.model.FindEnd
import com.lulabs.consolu.ui.find.model.FindOpen
import com.lulabs.consolu.ui.find.model.FindOutcome
import com.lulabs.consolu.ui.find.model.FindRow
import com.lulabs.consolu.ui.find.model.FindRows
import com.lulabs.consolu.ui.kit.AppBar
import com.lulabs.consolu.ui.kit.Controls
import com.lulabs.consolu.ui.kit.EmptyState
import com.lulabs.consolu.ui.kit.FieldRow
import com.lulabs.consolu.ui.kit.NoAutofillEditText
import com.lulabs.consolu.ui.kit.Type
import com.lulabs.consolu.ui.kit.Ui
import com.lulabs.consolu.ui.kit.Ui.MATCH
import com.lulabs.consolu.ui.kit.Ui.WRAP
import com.lulabs.consolu.ui.kit.Ui.dp
import com.lulabs.consolu.ui.kit.Ui.lp
import com.lulabs.consolu.ui.kit.Ui.m
import com.lulabs.consolu.ui.kit.spinner
import com.lulabs.consolu.ui.port.Backend
import com.lulabs.consolu.ui.workspace.WorkspaceNav
import java.io.IOException
import java.text.NumberFormat
import java.util.concurrent.atomic.AtomicBoolean
import com.lulabs.consolu.ui.common.Fmt

/*
 * Consolu 0.5 lane tools05 — Find in folder (WORKSPACE_CONTRACT W-7). Read-only on the server: the only command is
 * FindCommands.search(q) (ws-core05's builder; rg, else grep -rn; `timeout 30`; .git excluded; never sudo, W-3).
 * Channel lifetime (A1): one openRaw Exec channel per search; Stop, the 4 MiB / 2,000-match cap, the 31 s client timer,
 * a new search and onDestroy all close it — and (1.0, N-6) closing it ends the search on the server too: FindCommands wraps
 * rg/grep in Logs' stdin watchdog, so this screen never half-closes stdin (no sendEof). Output is re-parsed off the main thread (complete lines only) at most every
 * 400 ms for progressive results; the final parse uses the channel's exit status (null when the screen cut it).
 * Pure logic (rows, sticky header, outcome + notes, buffer cap): ui/find/model/FindModel.kt, JVM-tested by
 * tools/tools05_test.sh.
 */
class FindActivity : BaseActivity() {
    val navSessionId: String? get() = intent?.getStringExtra(EXTRA_SESSION)
    val navHostId: String? get() = intent?.getStringExtra(EXTRA_HOST)

    private val main = Handler(Looper.getMainLooper())
    private lateinit var sessionId: String
    private lateinit var hostId: String
    private lateinit var root: String
    private var dead = false

    // ---- query UI
    private lateinit var query: NoAutofillEditText
    private lateinit var clearBtn: View
    private lateinit var caseChip: Controls.Chip
    private lateinit var regexChip: Controls.Chip
    private lateinit var wordChip: Controls.Chip
    private lateinit var hiddenChip: Controls.Chip
    private lateinit var moreChip: Controls.Chip
    private lateinit var globRow: FieldRow
    private lateinit var searchBtn: TextView
    private lateinit var stopBtn: TextView

    // ---- results UI
    private lateinit var headerBox: LinearLayout
    private lateinit var summaryV: TextView
    private lateinit var engineV: TextView
    private lateinit var notesV: TextView
    private lateinit var progressBox: LinearLayout
    private lateinit var progressV: TextView
    private lateinit var list: ListView
    private lateinit var sticky: FrameLayout
    private lateinit var empty: EmptyState
    private val adapter = Rows()

    // ---- search state (main thread unless noted)
    private var gen = 0
    private var channel: RawChannel? = null
    private var running = false
    private var endReason: FindEnd? = null
    private var lastQuery: FindQuery? = null
    private var result: FindResult? = null
    private var rows: List<FindRow> = emptyList()
    private val collapsed = HashSet<String>()
    private var parsing = false
    private var sessionEnded = false

    // ---- reader-thread state (guarded by bufLock)
    private val bufLock = Any()
    private var buffer = FindBuffer()
    private val err = StringBuilder()

    private val sessionListener = object : SessionListener {
        override fun onSessionsChanged(sessions: List<SessionInfo>) { main.post { onSessions() } }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        ThemeApply.apply(this)
        super.onCreate(savedInstanceState)
        WorkspaceNav.install(this)
        setTitle(R.string.p5t_find_title)
        val sid = navSessionId; val hid = navHostId; val r = intent?.getStringExtra(EXTRA_ROOT)
        if (sid.isNullOrEmpty() || hid.isNullOrEmpty() || r.isNullOrEmpty()) {
            stage.setContent(Ui.vbox(this)); stage.snack(getString(R.string.p5t_bad_launch))
            main.postDelayed({ finish() }, 1500); return
        }
        sessionId = sid; hostId = hid; root = r
        stage.setContent(build())
        Backend.sessions(this).addListener(sessionListener)
        onSessions()
        if (!sessionEnded) showIdle()
        query.requestFocus()
    }

    override fun onDestroy() {
        dead = true
        if (::sessionId.isInitialized) Backend.sessions(this).removeListener(sessionListener)
        main.removeCallbacksAndMessages(null)
        stopChannel(FindEnd.STOPPED)
        super.onDestroy()
    }

    // ================================================================== layout
    private fun build(): View {
        val ctx = this
        val col = Ui.vbox(ctx)
        col.setBackgroundColor(Ui.color(ctx, R.color.cl_bg))
        Ui.padForInsets(col, top = true, bottom = true, sides = true, ime = true)
        val bar = AppBar(ctx).nav(R.drawable.ic_cl_back, getString(R.string.cl_back)) { finish() }
            .title(getString(R.string.p5t_find_title), SftpPaths.display(root))
        bar.subV.ellipsize = TextUtils.TruncateAt.START
        col.addView(bar, lp(MATCH, WRAP))

        // query field (literal text by default; mono so spaces and symbols read exactly)
        val qBox = Ui.hbox(ctx).apply {
            gravity = Gravity.CENTER_VERTICAL
            background = Ui.round(ctx, Ui.color(ctx, R.color.cl_surface2), 24f)
            minimumHeight = dp(ctx, 48)
            Ui.pad(this, 16, 0, 4, 0)
        }
        qBox.addView(Ui.image(ctx, R.drawable.ic_cl_search, R.color.cl_muted, 22).also { Ui.quiet(it) },
            lp(dp(ctx, 22), dp(ctx, 22)).m(ctx, 0, 0, 10, 0))
        query = NoAutofillEditText(ctx).apply {
            background = null; setPadding(0, 0, 0, 0)
            textSize = 15f; typeface = Ui.mono(ctx)
            setTextColor(Ui.color(ctx, R.color.cl_text)); setHintTextColor(Ui.color(ctx, R.color.cl_muted))
            hint = getString(R.string.p5t_find_hint)
            contentDescription = getString(R.string.p5t_find_query_a11y, SftpPaths.display(root))
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
            setOnEditorActionListener { _, id, _ -> if (id == EditorInfo.IME_ACTION_SEARCH) { startSearch(); true } else false }
        }
        qBox.addView(query, lp(0, dp(ctx, 48), 1f))
        clearBtn = Controls.iconButton(ctx, R.drawable.ic_cl_x, getString(R.string.p5t_find_clear), R.color.cl_muted) {
            query.setText(""); query.requestFocus()
        }
        clearBtn.visibility = View.GONE
        qBox.addView(clearBtn)
        col.addView(qBox, lp(MATCH, WRAP).m(ctx, 12, 4, 12, 0))

        // toggles row (Aa · .* · Whole word · Hidden · More)
        val chips = Ui.hbox(ctx).apply { gravity = Gravity.CENTER_VERTICAL; Ui.pad(this, 8, 0, 8, 0) }
        caseChip = chip(R.string.p5t_find_case, R.string.p5t_find_case_a11y)
        regexChip = chip(R.string.p5t_find_regex, R.string.p5t_find_regex_a11y)
        wordChip = chip(R.string.p5t_find_word, R.string.p5t_find_word)
        hiddenChip = chip(R.string.p5t_find_hidden, R.string.p5t_find_hidden_a11y)
        moreChip = Controls.Chip(ctx, getString(R.string.p5t_find_more), null, R.drawable.ic_cl_chevd)
        moreChip.contentDescription = getString(R.string.p5t_find_more_a11y)
        for (c in listOf(caseChip, regexChip, wordChip, hiddenChip, moreChip)) chips.addView(c, lp(WRAP, WRAP).m(ctx, 4, 0, 4, 0))
        moreChip.setOnClickListener { setMore(globRow.visibility != View.VISIBLE) }
        // review-ux-0.5 N5 (1.0): a fade on the cut edge says the row scrolls (at 360 dp "More" sits past the edge)
        val hs = HorizontalScrollView(ctx).apply {
            isHorizontalScrollBarEnabled = false; isHorizontalFadingEdgeEnabled = true; setFadingEdgeLength(dp(ctx, 28)); addView(chips)
        }
        col.addView(hs, lp(MATCH, WRAP))

        globRow = FieldRow(ctx, getString(R.string.p5t_find_glob_label), mono = true)
            .hint(getString(R.string.p5t_find_glob_hint)).plainText() // fix48b (UX45-5): a glob may be 「*報告*」
        globRow.ime(EditorInfo.IME_ACTION_SEARCH) { startSearch() }
        globRow.visibility = View.GONE
        col.addView(globRow, lp(MATCH, WRAP).m(ctx, 12, 0, 12, 4))

        // Search / Stop (same slot)
        val actions = FrameLayout(ctx)
        searchBtn = Controls.primary(ctx, getString(R.string.p5t_find_search), R.drawable.ic_cl_search) { startSearch() }
        stopBtn = Controls.ghost(ctx, getString(R.string.p5t_find_stop), R.drawable.ic_p10t_stop) { stopChannel(FindEnd.STOPPED) }
        setSearchEnabled(false)
        stopBtn.visibility = View.GONE
        actions.addView(searchBtn, Ui.flp(MATCH, WRAP)); actions.addView(stopBtn, Ui.flp(MATCH, WRAP))
        col.addView(actions, lp(MATCH, WRAP).m(ctx, 12, 2, 12, 8))
        query.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) {
                clearBtn.visibility = if (s.isNullOrEmpty()) View.GONE else View.VISIBLE
                setSearchEnabled(!s.isNullOrEmpty())
            }
        })

        // progress + header (engine, "N matches in M files", notes)
        progressBox = Ui.hbox(ctx).apply { gravity = Gravity.CENTER_VERTICAL; Ui.pad(this, 16, 4, 16, 4); visibility = View.GONE }
        progressBox.addView(spinner(ctx, 18), lp(dp(ctx, 18), dp(ctx, 18)).m(ctx, 0, 0, 10, 0))
        progressV = Ui.text(ctx, null, Type.BODY_SM, R.color.cl_text)
        progressBox.addView(progressV, lp(0, WRAP, 1f))
        col.addView(progressBox, lp(MATCH, WRAP))
        headerBox = Ui.vbox(ctx).apply { Ui.pad(this, 16, 2, 16, 6); visibility = View.GONE }
        summaryV = Ui.text(ctx, null, Type.ROW_TITLE) // live region only for the final summary (show(), S3)
        engineV = Ui.text(ctx, null, Type.CAPTION, R.color.cl_muted)
        notesV = Ui.text(ctx, null, Type.CAPTION, R.color.cl_text)
        headerBox.addView(summaryV, lp(MATCH, WRAP)); headerBox.addView(engineV, lp(MATCH, WRAP).m(ctx, 0, 2, 0, 0))
        headerBox.addView(notesV, lp(MATCH, WRAP).m(ctx, 0, 4, 0, 0))
        col.addView(headerBox, lp(MATCH, WRAP))
        col.addView(Ui.divider(ctx), lp(MATCH, dp(ctx, 1)))

        // results: list + sticky file header + empty/state view
        val frame = FrameLayout(ctx)
        list = ListView(ctx).apply {
            divider = null; selector = android.graphics.drawable.ColorDrawable(0)
            setBackgroundColor(Ui.color(ctx, R.color.cl_surface))
            clipToPadding = false; setPadding(0, 0, 0, dp(ctx, 24))
            adapter = this@FindActivity.adapter
            // rows handle their own clicks (headerView / matchView), so TalkBack's ACTION_CLICK reaches them too
            setOnScrollListener(object : AbsListView.OnScrollListener {
                override fun onScrollStateChanged(v: AbsListView?, s: Int) {}
                override fun onScroll(v: AbsListView?, first: Int, visible: Int, total: Int) { updateSticky() }
            })
        }
        frame.addView(list, Ui.flp(MATCH, MATCH))
        sticky = FrameLayout(ctx).apply { visibility = View.GONE; elevation = Ui.dpF(ctx, 2f) }
        frame.addView(sticky, Ui.flp(MATCH, WRAP, Gravity.TOP))
        empty = EmptyState(ctx)
        empty.setBackgroundColor(Ui.color(ctx, R.color.cl_bg))
        frame.addView(empty.scrollable(), Ui.flp(MATCH, MATCH)) // S2: scrolls at 360 dp / large font instead of clipping
        col.addView(frame, lp(MATCH, 0, 1f))
        return col
    }

    private fun setSearchEnabled(on: Boolean) { searchBtn.isEnabled = on; searchBtn.alpha = if (on) 1f else 0.55f }

    /** A toggle chip; TalkBack reads the full name (Aa = "Match case") + checked state (Chip's delegate). */
    private fun chip(label: Int, a11y: Int): Controls.Chip {
        val c = Controls.Chip(this, getString(label))
        c.setOnClickListener { c.setSelectedChip(!c.chipSelected); c.contentDescription = getString(a11y) }
        c.contentDescription = getString(a11y)
        return c
    }

    private fun setMore(open: Boolean) {
        globRow.visibility = if (open) View.VISIBLE else View.GONE
        moreChip.labelV.text = getString(if (open) R.string.p5t_find_less else R.string.p5t_find_more)
        moreChip.setSelectedChip(open)
        moreChip.contentDescription = getString(R.string.p5t_find_more_a11y)
        if (open) globRow.focus()
    }

    // ================================================================== search
    private fun startSearch() {
        val pattern = query.text?.toString() ?: ""
        if (pattern.isEmpty() || dead) return
        if (sessionEnded) { showLost(); return }
        val glob = globRow.value.trim().ifEmpty { null }
        val q = FindQuery(root, pattern, regexChip.chipSelected, if (caseChip.chipSelected) true else null, wordChip.chipSelected,
            glob, hiddenChip.chipSelected)
        val cmd = try { FindCommands.search(q) } catch (e: WsArgError) {
            stage.snack(getString(when (e.what) {
                "pattern" -> R.string.p5t_find_arg_pattern
                "glob" -> R.string.p5t_find_arg_glob
                else -> R.string.p5t_find_arg_root
            })); return
        }
        stopChannel(FindEnd.STOPPED)
        (getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager)?.hideSoftInputFromWindow(query.windowToken, 0)
        val my = ++gen
        lastQuery = q; result = null; rows = emptyList(); collapsed.clear(); adapter.notifyDataSetChanged()
        endReason = null; running = true; parsing = false
        setRunningUi(true, 0)
        empty.visibility = View.GONE; headerBox.visibility = View.GONE; sticky.visibility = View.GONE
        Backend.sessions(this).openRaw(sessionId, RawChannelRequest.Exec(cmd.command)) { ch, fail ->
            if (dead || my != gen || !running) { if (ch != null) closeAsync(ch); return@openRaw }
            if (ch == null) {
                running = false; setRunningUi(false, 0)
                if (fail?.netCode == "channel_refused") showState(R.drawable.ic_cl_alert, getString(R.string.p5t_find_failed_t),
                    getString(R.string.cn_err_channel_refused), true)
                else showLost()
                return@openRaw
            }
            channel = ch
            read(my, ch, q, cmd.maxOutputBytes)
            main.postDelayed({ if (my == gen && running) stopChannel(FindEnd.TIMED_OUT) }, CLIENT_TIMEOUT_MS)
            main.postDelayed(object : Runnable {
                override fun run() { if (my == gen && running) { progressive(my, q); main.postDelayed(this, PARSE_EVERY_MS) } }
            }, PARSE_EVERY_MS)
        }
    }

    /** Reader threads: stdout into the 4 MiB [FindBuffer], stderr (capped 64 KiB) into [err]; on EOF → [done] on main. */
    private fun read(my: Int, ch: RawChannel, q: FindQuery, cap: Int) {
        synchronized(bufLock) { buffer = FindBuffer(cap); err.setLength(0) }
        val lost = AtomicBoolean(false)
        // exit-status arrives just before the channel closes, which can be after stdout's EOF: wait for it (≤ 1.5 s)
        val closed = java.util.concurrent.CountDownLatch(1)
        val endRef = java.util.concurrent.atomic.AtomicReference<com.lulabs.consolu.core.ssh.RawChannelEnd?>(null)
        ch.setOnClosed { end -> endRef.set(end); if (end.connectionLost) lost.set(true); closed.countDown() }
        val errT = Thread({
            val b = ByteArray(4096)
            try {
                val s = ch.stderr
                while (true) {
                    val n = s.read(b); if (n < 0) break
                    synchronized(bufLock) { if (err.length < 65_536) err.append(String(b, 0, n, Charsets.UTF_8)) }
                }
            } catch (_: IOException) {} catch (_: RuntimeException) {}
        }, "consolu-find-err")
        errT.isDaemon = true
        Thread({
            // N-6 (contract rev 5): no sendEof here any more — the search now runs under the stdin watchdog, and a half-closed
            // stdin would kill it at once (rev 3 R3: never half-close a watched channel); closing the channel ends it.
            errT.start()
            val b = ByteArray(32 * 1024)
            var capped = false
            try {
                val s = ch.input
                while (true) {
                    val n = s.read(b); if (n < 0) break
                    val ok = synchronized(bufLock) { buffer.add(b, 0, n) }
                    if (!ok) { capped = true; break }
                }
            } catch (_: IOException) {} catch (_: RuntimeException) {}
            if (capped) { try { ch.close() } catch (_: Exception) {} }
            try { errT.join(2_000) } catch (_: InterruptedException) {}
            if (!capped) { try { closed.await(1_500, java.util.concurrent.TimeUnit.MILLISECONDS) } catch (_: InterruptedException) {} }
            val exit = endRef.get()?.exitStatus ?: ch.exitStatus
            main.post {
                if (my != gen) return@post
                val why = endReason ?: when {
                    capped -> FindEnd.CAPPED
                    lost.get() && exit == null -> FindEnd.LOST
                    else -> FindEnd.EXITED
                }
                done(my, q, why, if (why == FindEnd.EXITED) exit else null)
            }
        }, "consolu-find-out").apply { isDaemon = true }.start()
    }

    /** Re-parse the complete lines so far (off main, one parse at a time). */
    private fun progressive(my: Int, q: FindQuery) {
        if (parsing) return
        parsing = true
        val bytes = synchronized(bufLock) { buffer.completeLines() }
        Bg.run({ FindParser.parse(bytes, "", null, q) }) { r ->
            parsing = false
            val res = r.getOrNull()
            if (!dead && my == gen && running && res != null) {
                if (res.total >= FindCommands.MAX_TOTAL) stopChannel(FindEnd.CAPPED)
                show(res, false)
                setRunningUi(true, res.total)
            }
        }
    }

    private fun done(my: Int, q: FindQuery, why: FindEnd, exit: Int?) {
        running = false; channel = null
        val bytes: ByteArray; val stderr: String
        synchronized(bufLock) { bytes = buffer.all(); stderr = err.toString() }
        Bg.run({ val r = FindParser.parse(bytes, stderr, exit, q); Pair(r, FindOutcome.summarize(r, exit, why, stderr)) }) { res ->
            if (dead || my != gen) return@run
            setRunningUi(false, 0)
            val v = res.getOrNull()
            if (v == null) showState(R.drawable.ic_cl_alert, getString(R.string.p5t_find_failed_t), res.exceptionOrNull()?.message, true)
            else render(v.first, v.second)
        }
    }

    /** Stop button / caps / timer / new search / onDestroy: closes the channel (off main; close() is idempotent). */
    private fun stopChannel(why: FindEnd) {
        val ch = channel
        if (ch == null) {
            if (running) { // openRaw still pending: its callback sees !running and closes the channel it gets
                endReason = why; running = false; setRunningUi(false, 0)
                if (!dead && rows.isEmpty()) showIdle()
            }
            return
        }
        if (endReason == null) endReason = why
        channel = null
        closeAsync(ch)
    }

    private fun closeAsync(ch: RawChannel) {
        Thread({ try { ch.close() } catch (_: Exception) {} }, "consolu-find-close").apply { isDaemon = true }.start()
    }

    private fun setRunningUi(on: Boolean, found: Int) {
        if (!::searchBtn.isInitialized) return
        searchBtn.visibility = if (on) View.GONE else View.VISIBLE
        stopBtn.visibility = if (on) View.VISIBLE else View.GONE
        progressBox.visibility = if (on) View.VISIBLE else View.GONE
        progressV.text = if (found > 0) getString(R.string.p5t_find_searching_n, nf(found)) else getString(R.string.p5t_find_searching)
    }

    // ================================================================== rendering
    private fun nf(n: Int): String = NumberFormat.getIntegerInstance(resources.configuration.locales[0]).format(n.toLong())

    private fun matches(n: Int) = Fmt.plural(this@FindActivity, R.plurals.p5t_find_matches, n, nf(n))

    private fun show(r: FindResult, final: Boolean) {
        result = r
        rows = FindRows.build(r, root, collapsed)
        adapter.notifyDataSetChanged()
        if (!final) empty.visibility = View.GONE
        headerBox.visibility = if (r.total > 0) View.VISIBLE else View.GONE
        val summary = getString(R.string.p5t_two, matches(r.total),
            Fmt.plural(this@FindActivity, R.plurals.p5t_find_in_files, r.files.size, nf(r.files.size)))
        // review-ux-0.5 S3: the summary is re-set every PARSE_EVERY_MS while results stream in; only the final one is
        // a live region, so TalkBack says it once at the end instead of ~2x a second during the search.
        summaryV.accessibilityLiveRegion = if (final) View.ACCESSIBILITY_LIVE_REGION_POLITE else View.ACCESSIBILITY_LIVE_REGION_NONE
        val same = summaryV.text?.toString() == summary
        summaryV.text = summary
        if (final && same && r.total > 0) summaryV.announceForAccessibility(summary)
        engineV.text = getString(if (r.engine == "rg") R.string.p5t_find_engine_rg else R.string.p5t_find_engine_grep)
        engineV.visibility = if (r.engine.isEmpty()) View.GONE else View.VISIBLE
        updateSticky()
    }

    private fun render(r: FindResult, s: FindOutcome.Summary) {
        show(r, true)
        val notes = ArrayList<String>()
        for (n in s.notes) when (n) {
            FindOutcome.Note.CAPPED -> notes.add(getString(R.string.p5t_find_note_capped))
            FindOutcome.Note.PER_FILE_CAPPED -> notes.add(getString(R.string.p5t_find_note_per_file))
            FindOutcome.Note.GITIGNORE -> {} // the engine line says it
            FindOutcome.Note.SKIPPED_PATHS -> notes.add(Fmt.plural(this@FindActivity, R.plurals.p5t_find_note_skipped, s.skipped, nf(s.skipped)))
            FindOutcome.Note.UNREADABLE -> notes.add(Fmt.plural(this@FindActivity, R.plurals.p5t_find_note_unreadable, s.unreadable, nf(s.unreadable)))
            FindOutcome.Note.STOPPED -> notes.add(getString(R.string.p5t_find_note_stopped))
            FindOutcome.Note.TIMED_OUT -> notes.add(getString(R.string.p5t_find_note_timeout))
            FindOutcome.Note.LOST -> notes.add(getString(R.string.p5t_find_note_lost))
        }
        notesV.text = notes.joinToString("\n")
        notesV.visibility = if (notes.isEmpty()) View.GONE else View.VISIBLE
        val pattern = lastQuery?.pattern ?: ""
        when (s.kind) {
            FindOutcome.Kind.RESULTS -> empty.visibility = View.GONE
            FindOutcome.Kind.NO_RESULTS -> showState(R.drawable.ic_cl_search, getString(R.string.p5t_find_none_t),
                getString(R.string.p5t_find_none_b, pattern), false, notes)
            FindOutcome.Kind.TIMEOUT -> showState(R.drawable.ic_cl_alert, getString(R.string.p5t_find_timeout_t),
                getString(R.string.p5t_find_timeout_b), true)
            FindOutcome.Kind.PERMISSION -> showState(R.drawable.ic_cl_lock, getString(R.string.p5t_find_perm_t),
                getString(R.string.p5t_find_perm_b, SftpPaths.display(root)), false)
            FindOutcome.Kind.NO_ENGINE -> showState(R.drawable.ic_cl_alert, getString(R.string.p5t_find_noengine_t),
                getString(R.string.p5t_find_noengine_b), false)
            FindOutcome.Kind.BAD_PATTERN -> {
                // review-ux-0.5 N4 (1.0): plain words as the body, the tool's own lines (pattern + caret) in a mono box
                showState(R.drawable.ic_cl_alert, getString(R.string.p5t_find_badpat_t), getString(R.string.p5t_find_badpat_b), false)
                s.detail?.let { saidBox(it) }
            }
            FindOutcome.Kind.MISSING_FOLDER -> showState(R.drawable.ic_cl_folder, getString(R.string.p5t_find_missing_t),
                getString(R.string.p5t_find_missing_b, SftpPaths.display(root)), false)
            FindOutcome.Kind.LOST -> showLost()
            FindOutcome.Kind.FAILED -> showState(R.drawable.ic_cl_alert, getString(R.string.p5t_find_failed_t), s.detail, true)
        }
    }

    private fun showIdle() {
        showState(R.drawable.ic_cl_search, getString(R.string.p5t_find_empty_t),
            getString(R.string.p5t_find_empty_b, SftpPaths.display(root)), false)
    }

    private fun showLost() {
        if (sessionEnded) showState(R.drawable.ic_cl_plug, getString(R.string.p5t_ended_t), getString(R.string.p5t_ended_b), false)
        else showState(R.drawable.ic_cl_plug, getString(R.string.p5t_lost_t), getString(R.string.p5t_lost_b), true)
    }

    private fun showState(icon: Int, title: String, body: String?, retry: Boolean, extra: List<String> = emptyList()) {
        empty.actionsBox.removeAllViews()
        empty.extra.removeAllViews()
        val b = listOfNotNull(body).plus(extra).joinToString("\n\n").ifEmpty { null }
        empty.set(icon, title, b)
        if (retry) empty.action(Controls.ghost(this, getString(R.string.cl_retry), R.drawable.ic_cl_refresh) { startSearch() })
        empty.visibility = View.VISIBLE
        if (rows.isEmpty()) headerBox.visibility = View.GONE
    }

    /**
     * review-ux-0.5 N4 (1.0): "What the search tool said:" + its lines in a left-aligned mono box that scrolls sideways, so
     * rg's caret stays under the right character (FindOutcome.badPatternBlock keeps the indentation).
     */
    private fun saidBox(text: String) {
        val ctx = this
        empty.extra.addView(Ui.text(ctx, getString(R.string.p10t_find_said), Type.CAPTION, R.color.cl_muted), lp(MATCH, WRAP).m(ctx, 0, 0, 0, 4))
        val hs = HorizontalScrollView(ctx).apply { isHorizontalScrollBarEnabled = true; isFillViewport = true }
        hs.addView(Ui.monoText(ctx, text, 12.5f, R.color.cl_text).apply {
            setTextIsSelectable(true); background = Ui.round(ctx, Ui.color(ctx, R.color.cl_surface), 10f); Ui.pad(this, 10, 8, 10, 8)
        }, ViewGroup.LayoutParams(WRAP, WRAP))
        empty.extra.addView(hs, lp(MATCH, WRAP))
    }

    private fun onSessions() {
        if (dead || !::sessionId.isInitialized) return
        val s = Backend.sessions(this).session(sessionId)
        val ended = s == null || s.state == SessionState.DISCONNECTED || s.state == SessionState.FAILED
        if (ended != sessionEnded) {
            sessionEnded = ended
            if (ended && !running && rows.isEmpty()) showLost()
        }
    }

    private fun toggle(path: String) {
        if (!collapsed.add(path)) collapsed.remove(path)
        result?.let { rows = FindRows.build(it, root, collapsed) }
        adapter.notifyDataSetChanged()
        val keep = rows.indexOfFirst { it is FindRow.Header && it.path == path }
        if (keep >= 0) list.setSelection(keep)
        stickyFor = -1
        updateSticky()
    }

    private var stickyFor = -1
    private fun updateSticky() {
        if (!::sticky.isInitialized) return
        val first = list.firstVisiblePosition
        val h = if (rows.isEmpty()) -1 else FindRows.headerAt(rows, first)
        val headerAtTop = rows.getOrNull(first) is FindRow.Header && (list.getChildAt(0)?.top ?: 0) >= 0
        if (h < 0 || headerAtTop) { sticky.visibility = View.GONE; return }
        if (h != stickyFor || sticky.childCount == 0) {
            sticky.removeAllViews()
            val hdr = rows[h] as FindRow.Header
            val v = headerView(null, hdr)
            v.setOnClickListener { toggle(hdr.path) }
            sticky.addView(v, Ui.flp(MATCH, WRAP))
            stickyFor = h
        }
        sticky.visibility = View.VISIBLE
    }

    // ================================================================== rows
    private fun headerView(convert: View?, h: FindRow.Header): View {
        val ctx = this
        val row = (convert as? LinearLayout)?.takeIf { it.tag == TAG_HEADER } ?: Ui.hbox(ctx).apply {
            tag = TAG_HEADER
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(ctx, 48)
            Ui.pad(this, 12, 6, 12, 6)
            setBackgroundColor(Ui.color(ctx, R.color.cl_surface2))
            addView(Ui.image(ctx, R.drawable.ic_cl_chevd, R.color.cl_muted, 18), lp(dp(ctx, 18), dp(ctx, 18)).m(ctx, 0, 0, 8, 0))
            addView(Ui.image(ctx, R.drawable.ic_cl_filetext, R.color.cl_muted, 18), lp(dp(ctx, 18), dp(ctx, 18)).m(ctx, 0, 0, 8, 0))
            val texts = Ui.vbox(ctx)
            texts.addView(Ui.oneLine(Ui.text(ctx, null, Type.ROW_TITLE)), lp(MATCH, WRAP))
            texts.addView(Ui.oneLine(Ui.text(ctx, null, Type.CAPTION, R.color.cl_muted)).apply {
                ellipsize = TextUtils.TruncateAt.START }, lp(MATCH, WRAP))
            addView(texts, lp(0, WRAP, 1f))
            addView(Controls.badge(ctx, "", Controls.Tone.TAG), lp(WRAP, WRAP).m(ctx, 8, 0, 0, 0))
        }
        val chev = row.getChildAt(0) as ImageView
        chev.setImageDrawable(Ui.icon(ctx, if (h.collapsed) R.drawable.ic_cl_chevr else R.drawable.ic_cl_chevd, R.color.cl_muted))
        val texts = row.getChildAt(2) as LinearLayout
        val (name, dir) = FindRows.split(h.rel)
        (texts.getChildAt(0) as TextView).text = name
        (texts.getChildAt(1) as TextView).apply { text = dir; visibility = if (dir.isEmpty()) View.GONE else View.VISIBLE }
        val countS = nf(h.count) + if (h.perFileCapped) getString(R.string.cl_sep) + getString(R.string.p5t_find_first_200) else ""
        (row.getChildAt(3) as TextView).text = countS
        Ui.quiet(chev, row.getChildAt(1))
        // P-2 (1.0): the file header is a heading and its expand state is in the label (cl_a11y_join)
        row.contentDescription = getString(R.string.p5t_find_file_a11y, h.rel, matches(h.count)) + getString(R.string.cl_a11y_join) +
            getString(if (h.collapsed) R.string.p10t_state_collapsed else R.string.p10t_state_expanded)
        row.isAccessibilityHeading = true
        // the row handles its own click (a ListView item click never reaches a clickable child, and TalkBack's
        // ACTION_CLICK goes to View.performClick because Ui.a11yActions replaces the list's item delegate)
        row.setOnClickListener { toggle(h.path) }
        Ui.a11yActions(row, click = getString(if (h.collapsed) R.string.p5t_expand else R.string.p5t_collapse))
        return row
    }

    private fun matchView(convert: View?, m: FindRow.Match): View {
        val ctx = this
        val row = (convert as? LinearLayout)?.takeIf { it.tag == TAG_MATCH } ?: Ui.hbox(ctx).apply {
            tag = TAG_MATCH
            gravity = Gravity.TOP
            minimumHeight = dp(ctx, 48)
            Ui.pad(this, 12, 8, 12, 8)
            background = Ui.ripple(ctx, null, 0f)
            addView(Ui.monoText(ctx, null, 12.5f, R.color.cl_muted).apply { gravity = Gravity.END; minWidth = dp(ctx, 40) },
                lp(WRAP, WRAP).m(ctx, 0, 0, 10, 0))
            addView(Ui.monoText(ctx, null, 13f, R.color.cl_text).apply { setLineSpacing(0f, 1.15f) }, lp(0, WRAP, 1f))
        }
        // the preview (≤ 240 chars, windowed around the match by ws-core05) wraps in full, so the match is always in view
        val p = m.m.preview
        val s = SpannableString(p)
        val a = m.m.matchStart.coerceIn(0, p.length); val b = m.m.matchEnd.coerceIn(a, p.length)
        if (b > a) {
            s.setSpan(BackgroundColorSpan(Ui.color(ctx, R.color.p5t_hl_bg)), a, b, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            s.setSpan(ForegroundColorSpan(Ui.color(ctx, R.color.p5t_hl_fg)), a, b, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            // not colour only (the highlight is 1.29:1 / 2.26:1 against the row): the match is also bold + underlined
            s.setSpan(android.text.style.StyleSpan(android.graphics.Typeface.BOLD), a, b, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            s.setSpan(android.text.style.UnderlineSpan(), a, b, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        (row.getChildAt(0) as TextView).text = m.m.line.toString()
        (row.getChildAt(1) as TextView).text = s
        Ui.quiet(row.getChildAt(0), row.getChildAt(1))
        row.contentDescription = getString(R.string.p5t_find_match_a11y, m.m.line, p)
        // review-ux-0.5 N13 (1.0): the editor opens with the match selected (ed10's col/len extras; FindOpen's rule)
        row.setOnClickListener { val t = FindOpen.of(m.m)
            EditorLauncher.open(this, sessionId, hostId, FindRows.abs(root, m.m.path), false, t.line, col = t.col, len = t.len) }
        Ui.a11yActions(row, click = getString(R.string.p5t_find_open_a11y))
        return row
    }

    private inner class Rows : BaseAdapter() {
        override fun getCount() = rows.size
        override fun getItem(p: Int): Any = rows[p]
        override fun getItemId(p: Int) = p.toLong()
        override fun getViewTypeCount() = 2
        override fun getItemViewType(p: Int) = if (rows[p] is FindRow.Header) 0 else 1
        override fun getView(p: Int, convert: View?, parent: ViewGroup?): View = when (val r = rows[p]) {
            is FindRow.Header -> headerView(convert, r)
            is FindRow.Match -> matchView(convert, r)
        }
    }

    companion object {
        const val EXTRA_SESSION = "com.lulabs.consolu.extra.FIND_SESSION_ID"
        const val EXTRA_HOST = "com.lulabs.consolu.extra.FIND_HOST_ID"
        const val EXTRA_ROOT = "com.lulabs.consolu.extra.FIND_ROOT"
        private const val TAG_HEADER = "p5t_find_header"
        private const val TAG_MATCH = "p5t_find_match"
        /** Client timer on top of the server's `timeout 30` (W-7). */
        // the client backstop = ws-core05's own (35 s): the server's `timeout 30` normally ends it first, with exit 124
        private const val CLIENT_TIMEOUT_MS = FindCommands.TIMEOUT_MS
        private const val PARSE_EVERY_MS = 400L

        fun intent(ctx: Context, sessionId: String, hostId: String, root: String): Intent =
            Intent(ctx, FindActivity::class.java).putExtra(EXTRA_SESSION, sessionId).putExtra(EXTRA_HOST, hostId)
                .putExtra(EXTRA_ROOT, root)
    }
}

/** Seam (C10). Owner: lane tools05. Signature fixed (REQUEST to change). */
object FindLauncher {
    /** Find in folder [root] (absolute remote path) on live session [sessionId]. Main thread; never blocks. */
    fun open(ctx: Context, sessionId: String, hostId: String, root: String) {
        val i = FindActivity.intent(ctx, sessionId, hostId, root)
        if (ctx !is Activity) i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ctx.startActivity(i)
    }
}

package com.lulabs.consolu.ui.files

import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.widget.AbsListView
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import com.lulabs.consolu.R
import com.lulabs.consolu.core.edit.ServerDrift
import com.lulabs.consolu.core.sftp.FsError
import com.lulabs.consolu.core.sftp.FsException
import com.lulabs.consolu.core.sftp.FsCancel
import com.lulabs.consolu.core.sftp.RemoteEntry
import com.lulabs.consolu.core.sftp.RemoteFs
import com.lulabs.consolu.ui.common.Bg
import com.lulabs.consolu.ui.files.model.FileKinds
import com.lulabs.consolu.ui.files.model.FsPath
import com.lulabs.consolu.ui.files.model.HangIndent
import com.lulabs.consolu.ui.files.model.ViewerFail
import com.lulabs.consolu.ui.kit.Controls
import com.lulabs.consolu.ui.kit.EmptyState
import com.lulabs.consolu.ui.kit.FullScreen
import com.lulabs.consolu.ui.kit.Type
import com.lulabs.consolu.ui.kit.Ui
import com.lulabs.consolu.ui.kit.Ui.MATCH
import com.lulabs.consolu.ui.kit.Ui.WRAP
import com.lulabs.consolu.ui.kit.Ui.dp
import com.lulabs.consolu.ui.kit.Ui.lp
import com.lulabs.consolu.ui.kit.Ui.m
import com.lulabs.consolu.ui.kit.spinner
import java.io.ByteArrayOutputStream
import com.lulabs.consolu.ui.common.Fmt

/*
 * Consolu 0.2 Files (lane files-ui): the read-only viewer. Text files ≤ 1 MiB, read through RemoteFs.openRead
 * off main, binary-sniffed, decoded (UTF-8, BOM-aware) and shown one line per ListView row with a line-number
 * gutter (virtualised: a 20k-line log scrolls smoothly). Wrap toggles soft-wrap; off = horizontal scroll.
 * fix11 N18: the wrap toggle is a wrap glyph with an on/off state; the subtitle names the parent folder
 * (「/etc/nginx · 27 lines」); text is selectable (long-press → copy, within one line); wrapped continuation rows hang
 * under the line's own indent, and tabs draw at 4-column stops ([HangIndent]).
 */
class FileViewer(private val a: FilesActivity, private val fs: RemoteFs, private val e: RemoteEntry) {
    companion object { const val MAX_BYTES = FileKinds.VIEW_LIMIT }

    private val fsv = FullScreen(a.stage, R.color.cl_bg)
    private val cancel = FsCancel()
    private var lines: List<String> = emptyList()
    private var wrap = true
    private val content = FrameLayout(a)
    private lateinit var wrapBtn: android.widget.ImageView
    private lateinit var subV: TextView
    private val mono: Typeface = Ui.mono(a)
    private var listV: ListView? = null

    // 1.2.25 C60-B (fix88 item 5): changed-on-server check (ServerDrift viewer rules) — baseline stat at open, one stat
    // every ServerDrift.POLL_MS while shown, a banner row between the divider and the text.
    private var baseline: com.lulabs.consolu.core.sftp.RemoteEntry? = null
    private var dismissed: ServerDrift.Stamp? = null
    private var open = false
    private var driftBusy = false
    private val driftRow = Ui.vbox(a).apply { visibility = View.GONE }
    private val driftPoll = Runnable { pollDrift() }

    fun show() {
        val ctx = a
        val bar = Ui.hbox(ctx).apply { gravity = Gravity.CENTER_VERTICAL; minimumHeight = dp(ctx, 56) }
        Ui.pad(bar, 4, 4, 4, 4)
        bar.addView(Controls.iconButton(ctx, R.drawable.ic_cl_x, a.getString(R.string.fl_viewer_close)) { close() })
        val col = Ui.vbox(ctx)
        col.addView(Ui.oneLine(Ui.text(ctx, com.lulabs.consolu.ui.files.model.Names.visible(e.name), Type.TITLE)).apply { ellipsize = android.text.TextUtils.TruncateAt.MIDDLE; isAccessibilityHeading = true })
        subV = Ui.oneLine(Ui.monoText(ctx, folder(), 12f, R.color.cl_muted)).apply {
            ellipsize = android.text.TextUtils.TruncateAt.START
        }
        col.addView(subV, lp(MATCH, WRAP).m(ctx, 0, 2, 0, 0))
        bar.addView(col, lp(0, WRAP, 1f).m(ctx, 6, 0, 6, 0))
        bar.addView(Controls.badge(ctx, a.getString(R.string.fl_viewer_readonly), Controls.Tone.TAG, R.drawable.ic_cl_lock))
        // 0.3 (lane editor-host): Edit → the editor (it opens read-only too, with a big Edit button).
        bar.addView(Controls.iconButton(ctx, R.drawable.ic_cl_pencil, a.getString(R.string.ed_edit), R.color.cl_accent_text) {
            close(); com.lulabs.consolu.ui.edit.EditorLauncher.openFromFiles(a, e)
        }, lp(dp(ctx, 48), dp(ctx, 48)).m(ctx, 4, 0, 0, 0))
        // fix11 N18a: a wrap glyph (not ☰), shown as a toggle: accent tile + checked state while wrap is on.
        wrapBtn = Controls.iconButton(ctx, R.drawable.ic_cl_list, a.getString(R.string.fl_viewer_wrap)) { toggleWrap() }
        wrapBtn.accessibilityDelegate = object : View.AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: android.view.accessibility.AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.className = android.widget.ToggleButton::class.java.name
                info.isCheckable = true; info.isChecked = wrap
            }
        }
        styleWrapBtn()
        bar.addView(wrapBtn)
        fsv.panel.addView(bar, lp(MATCH, WRAP))
        fsv.panel.addView(Ui.divider(ctx), lp(MATCH, dp(ctx, 1)))
        driftRow.background = Ui.round(ctx, Ui.color(ctx, R.color.cl_surface2), 14f)
        Ui.pad(driftRow, 12, 6, 6, 6)
        driftRow.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        fsv.panel.addView(driftRow, lp(MATCH, WRAP).m(ctx, 10, 8, 10, 0))
        fsv.panel.addView(content, lp(MATCH, 0, 1f))
        fsv.title(com.lulabs.consolu.ui.files.model.Names.visible(e.name))
        open = true
        fsv.onDismiss = { cancel.cancel(); open = false; content.removeCallbacks(driftPoll); coverFiles(false) }
        // fix100 item 1: a user close (Back, Esc, predictive back) shows the Files screen again before the exit runs
        fsv.holdClose = { coverFiles(false); false }
        loading()
        fsv.show()
        load()
    }

    private fun loading() {
        content.removeAllViews()
        val box = Ui.vbox(a).apply { gravity = Gravity.CENTER_HORIZONTAL }
        box.addView(spinner(a, 28), lp(dp(a, 28), dp(a, 28)).m(a, 0, 0, 0, 12))
        box.addView(Ui.text(a, a.getString(R.string.fl_viewer_opening, com.lulabs.consolu.ui.files.model.Names.visible(e.name)), Type.BODY_SM, R.color.cl_muted).apply { gravity = Gravity.CENTER })
        content.addView(box, Ui.flp(MATCH, WRAP, Gravity.TOP).m(a, 24, 72, 24, 0))
    }

    private fun load() {
        baseline = null
        loadGen++
        Bg.run({
            // fix88 (item 5): the stat the drift check compares against, taken BEFORE the read (a change during the read
            // then shows as a change, never hides one); a failed stat = no check for this view
            val st0 = try { fs.stat(e.path) } catch (_: Exception) { null }
            val out = ByteArrayOutputStream()
            fs.openRead(e.path).use { ins ->
                val buf = ByteArray(32 * 1024)
                while (true) {
                    if (cancel.isCancelled) break
                    val n = ins.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    if (out.size() > MAX_BYTES) throw TooBig()
                }
            }
            val b = out.toByteArray()
            if (FileKinds.looksBinary(b)) throw Binary()
            st0 to FileKinds.lines(FileKinds.decode(b))
        }) { r ->
            val v = r.getOrNull()
            if (v != null) {
                lines = v.second; render()
                baseline = v.first
                if (open && baseline != null) { content.removeCallbacks(driftPoll); content.postDelayed(driftPoll, ServerDrift.POLL_MS) }
                return@run
            }
            val x = r.exceptionOrNull()
            val msg = when (x) {
                is TooBig -> a.getString(R.string.fl_view_too_big)
                is Binary -> a.getString(R.string.fl_view_binary)
                else -> a.getString(R.string.fl_viewer_failed, com.lulabs.consolu.ui.files.model.Names.visible(e.name), FilesUi.errText(a, x))
            }
            // 1.2.38 C73-B (fix100 item 1, test phone B2): the editor's 「Couldn't open」 recovery set (ViewerFail rules)
            val kind = ViewerFail.kind(x is TooBig, x is Binary, (x as? FsException)?.error == FsError.PERMISSION_DENIED)
            val asRoot = a.asRoot
            val c = a.conn
            failed(kind, msg, ViewerFail.rootOffer(kind, asRoot, c?.rootProbe))
            if (c != null && ViewerFail.wantsProbe(kind, asRoot) && c.rootProbe == null) {
                val gen = loadGen
                com.lulabs.consolu.ui.files.FilesHub.probeRoot(c) { ok -> content.post {
                    if (!open || gen != loadGen) return@post // closed, or Try again started another read
                    val note = when (ViewerFail.note(kind, asRoot, ok, c.rootProbe)) {
                        ViewerFail.Note.NO_SUDO -> a.getString(R.string.ed_open_denied_no_sudo)
                        ViewerFail.Note.NO_ANSWER -> a.getString(R.string.fx88_root_no_answer_btn)
                        ViewerFail.Note.NONE -> ""
                    }
                    failed(kind, com.lulabs.consolu.ui.edit.EditLines.withNote(msg, note), ViewerFail.rootOffer(kind, asRoot, if (ok) true else c.rootProbe))
                } }
            } else if (c != null && ViewerFail.wantsProbe(kind, asRoot) && c.rootProbe == false) {
                failed(kind, com.lulabs.consolu.ui.edit.EditLines.withNote(msg, a.getString(R.string.ed_open_denied_no_sudo)), false)
            }
        }
    }

    /** fix100 item 1: bumped by every read; a late probe answer for an older read is dropped. */
    private var loadGen = 0

    /**
     * fix100 item 1 (test phone B2): the failure screen with the editor's recovery buttons (first = primary). It is announced
     * (polite live region) and the Files screen behind goes INVISIBLE while it shows (the EmptyState coverSiblings rule):
     * importance alone left the Files list in trees fetched with not-important views, ahead of this overlay's nodes.
     */
    private fun failed(kind: ViewerFail.Kind, msg: String, rootOffer: Boolean) {
        if (!open) return
        content.removeAllViews()
        val name = com.lulabs.consolu.ui.files.model.Names.visible(e.name)
        val st = EmptyState(a).set(R.drawable.ic_cl_alert, name, msg, R.color.cl_muted, R.color.cl_surface2)
        val acts = ViewerFail.actions(kind, rootOffer)
        for ((i, act) in acts.withIndex()) {
            val label = a.getString(when (act) {
                ViewerFail.Action.OPEN_AS_ROOT -> R.string.ed_open_as_root
                ViewerFail.Action.DOWNLOAD -> R.string.fl_act_download
                ViewerFail.Action.RETRY -> R.string.cl_retry
                ViewerFail.Action.BACK_TO_FILES -> R.string.ed_back_to_files
            })
            val icon = when (act) {
                ViewerFail.Action.OPEN_AS_ROOT -> R.drawable.ic_fl_root
                ViewerFail.Action.DOWNLOAD -> R.drawable.ic_cl_download
                else -> 0
            }
            val run: (View) -> Unit = { when (act) {
                ViewerFail.Action.OPEN_AS_ROOT -> openAsRoot()
                ViewerFail.Action.DOWNLOAD -> { close(); a.downloadOne(e) }
                ViewerFail.Action.RETRY -> { content.removeCallbacks(driftPoll); loading(); load() }
                ViewerFail.Action.BACK_TO_FILES -> close()
            } }
            st.action(if (i == 0) Controls.primary(a, label, icon, run) else Controls.ghost(a, label, icon, run))
        }
        st.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        val sc = android.widget.ScrollView(a).apply { isFillViewport = true }
        val fr = FrameLayout(a)
        fr.addView(st, Ui.flp(MATCH, WRAP, Gravity.CENTER_HORIZONTAL))
        sc.addView(fr)
        content.addView(sc, Ui.flp(MATCH, MATCH))
        coverFiles(true)
        st.sendAccessibilityEvent(android.view.accessibility.AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
    }

    /** fix100 item 1: Open as root = the editor's own root open of this file (`sudo -n sftp-server`, read-only first). */
    private fun openAsRoot() {
        val hostId = com.lulabs.consolu.ui.files.FilesHub.session(a, a.sessionId)?.host?.id
        if (hostId == null) { a.stage.snack(a.getString(R.string.ed_tab_reconnect)); return }
        close()
        com.lulabs.consolu.ui.edit.EditorLauncher.open(a, a.sessionId, hostId, e.path, true)
    }

    private fun close() { coverFiles(false); fsv.dismiss() }

    /** fix100 item 1: the Files screen under the viewer, INVISIBLE while the failure screen shows (restored on close). */
    private var covered = false
    private fun coverFiles(on: Boolean) {
        val behind = a.stage.content
        if (on && !covered && behind.visibility == View.VISIBLE) { behind.visibility = View.INVISIBLE; covered = true }
        else if (!on && covered) { covered = false; if (behind.visibility == View.INVISIBLE) behind.visibility = View.VISIBLE }
    }

    /** fix88 (item 5): one stat now (if wanted), then the next poll. */
    private fun pollDrift() {
        if (!open) return
        val base = baseline ?: return
        if (!ServerDrift.viewerPollWanted(open, content.isShown, true, driftBusy, driftRow.visibility == View.VISIBLE)) {
            content.postDelayed(driftPoll, ServerDrift.POLL_MS); return
        }
        driftBusy = true
        Bg.run<Result<com.lulabs.consolu.core.sftp.RemoteEntry?>>({
            try { Result.success(fs.stat(e.path)) } catch (x: FsException) {
                if (x.error == FsError.NO_SUCH_FILE) Result.success(null) else Result.failure(x)
            }
        }) { r ->
            driftBusy = false
            if (!open || baseline !== base) return@run
            val now = r.getOrNull()
            // a stat error other than "no such file" (connection busy / gone) says nothing about the file: try again later
            if (now != null && now.isSuccess) {
                val st = now.getOrNull()
                val kind = ServerDrift.kind(base, st)
                val stamp = ServerDrift.stamp(kind, st)
                if (ServerDrift.show(stamp, dismissed)) showDrift(kind, stamp)
            }
            content.postDelayed(driftPoll, ServerDrift.POLL_MS)
        }
    }

    private fun showDrift(kind: ServerDrift.Kind, stamp: ServerDrift.Stamp) {
        val ctx = a
        driftRow.removeAllViews()
        driftRow.addView(Ui.text(ctx, a.getString(when (kind) {
            ServerDrift.Kind.REMOVED -> R.string.fx88_view_removed
            ServerDrift.Kind.NOT_A_FILE -> R.string.fx88_view_notfile
            else -> R.string.ed_drift_changed
        }), Type.BODY_SM, R.color.cl_text), lp(MATCH, WRAP))
        val row = Ui.hbox(ctx).apply { gravity = Gravity.END or Gravity.CENTER_VERTICAL }
        for (act in ServerDrift.viewerActions(kind)) when (act) {
            ServerDrift.ViewerAction.NOT_NOW -> row.addView(Controls.textButton(ctx, a.getString(R.string.cl_not_now), R.color.cl_text, style = Type.BUTTON_SM) {
                dismissed = stamp; driftRow.visibility = View.GONE
            }, lp(WRAP, WRAP))
            ServerDrift.ViewerAction.RELOAD -> row.addView(Controls.textButton(ctx, a.getString(R.string.ed_drift_reload), style = Type.BUTTON_SM) {
                driftRow.visibility = View.GONE; dismissed = null; content.removeCallbacks(driftPoll); loading(); load()
            }, lp(WRAP, WRAP))
        }
        driftRow.addView(row, lp(MATCH, WRAP))
        driftRow.visibility = View.VISIBLE
    }

    private class TooBig : RuntimeException()
    private class Binary : RuntimeException()

    private fun toggleWrap() { wrap = !wrap; render() }

    /** fix11 N18b: the subtitle names the folder the file is in (the title already has its name). */
    private fun folder(): String = FsPath.tilde(FsPath.parent(e.path), a.conn?.home)

    private fun styleWrapBtn() {
        val ctx = a
        wrapBtn.setImageDrawable(WrapGlyph(ctx, Ui.color(ctx, if (wrap) R.color.cl_accent_text else R.color.cl_text)))
        wrapBtn.background = Ui.ripple(ctx, if (wrap) Ui.inset(ctx, Ui.round(ctx, FilesUi.tileBg(ctx, R.color.cl_accent_soft, R.color.cl_bg), 12f), 4f, 4f) else null, -1f)
        wrapBtn.contentDescription = a.getString(R.string.fl_viewer_wrap)
        wrapBtn.tooltipText = wrapBtn.contentDescription
        wrapBtn.isSelected = wrap
        wrapBtn.stateDescription = a.getString(if (wrap) R.string.fl_state_on else R.string.fl_state_off)
    }

    /**
     * fix11 N18d: a line as shown — continuation rows of a wrapped line hang under its leading whitespace (capped at
     * [HangIndent.MAX_FRAC] of the row), and tabs draw at 4-column stops so the indent and the hang agree.
     */
    private fun styled(line: String, charW: Float, rowCols: Int): CharSequence {
        val hang = if (wrap) HangIndent.hangCols(line, rowCols) else 0
        val stops = HangIndent.tabStops(line)
        if (hang == 0 && stops == 0) return line
        val sp = android.text.SpannableString(line)
        val all = android.text.Spanned.SPAN_INCLUSIVE_INCLUSIVE
        if (hang > 0) sp.setSpan(android.text.style.LeadingMarginSpan.Standard(0, Math.round(hang * charW)), 0, line.length, all)
        for (k in 1..stops) sp.setSpan(android.text.style.TabStopSpan.Standard(Math.round(k * HangIndent.TAB * charW)), 0, line.length, all)
        return sp
    }

    private fun render() {
        val ctx = a
        content.removeAllViews()
        styleWrapBtn()
        subV.text = folder() + FilesUi.sep(ctx) + Fmt.plural(a, R.plurals.fl_viewer_lines, lines.size, lines.size)
        val gutterDigits = lines.size.toString().length.coerceAtLeast(2)
        val p = android.graphics.Paint().apply { typeface = mono; textSize = Ui.dpF(ctx, 12.5f) * ctx.resources.configuration.fontScale }
        val gutterW = (p.measureText("0".repeat(gutterDigits)) + dp(ctx, 18)).toInt()
        // the text views' own paint (SP sizes scale non-linearly on Android 14+), so the hang and tab stops land on columns
        val charW = Ui.monoText(ctx, "", 12.5f, R.color.cl_text).paint.measureText("0")
        // text column width (row minus gutter and the 12 dp end margin), for the hang cap
        val listW = (if (content.width > 0) content.width else ctx.resources.displayMetrics.widthPixels) - gutterW - dp(ctx, 12)
        val rowCols = if (charW > 0f) (listW / charW).toInt() else 0
        val lv = ListView(ctx).apply {
            divider = null; dividerHeight = 0
            selector = android.graphics.drawable.ColorDrawable(0)
            isFastScrollEnabled = lines.size > 400
            clipToPadding = false
            setPadding(0, dp(ctx, 6), 0, dp(ctx, 40))
        }
        // fix11: toggling wrap keeps the reader on the same line instead of jumping back to line 1
        val keepLine = listV?.firstVisiblePosition ?: 0
        listV = lv
        var maxLen = 0
        if (!wrap) for (l in lines) if (l.length > maxLen) maxLen = l.length
        lv.adapter = object : BaseAdapter() {
            override fun getCount() = lines.size
            override fun getItem(position: Int): Any = lines[position]
            override fun getItemId(position: Int) = position.toLong()
            override fun getView(position: Int, convertView: View?, parent: android.view.ViewGroup): View {
                val row = convertView as? LinearLayout ?: Ui.hbox(ctx).also { r ->
                    r.layoutParams = AbsListView.LayoutParams(MATCH, WRAP)
                    // fix10 S8 / RC9-E01: the number sits on the FIRST row of a wrapped line (top-aligned, same line
                    // spacing as the text, so the two first baselines match), as in every editor.
                    r.gravity = Gravity.TOP
                    r.addView(Ui.monoText(ctx, "", 12.5f, R.color.cl_faint).apply {
                        gravity = Gravity.END or Gravity.TOP; Ui.pad(this, 0, 0, 10, 0); setLineSpacing(0f, 1.18f)
                    }, lp(gutterW, WRAP))
                    r.addView(Ui.monoText(ctx, "", 12.5f, R.color.cl_text).apply {
                        // fix11 N18c: selectable (long-press a word, drag the handles, Copy). Same line spacing as the
                        // gutter, so S8's first-line alignment holds. A recycled row re-arms selection on re-attach.
                        setHorizontallyScrolling(!wrap); setTextIsSelectable(true); setLineSpacing(0f, 1.18f)
                        addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                            override fun onViewAttachedToWindow(v: View) { v.isEnabled = false; v.isEnabled = true }
                            override fun onViewDetachedFromWindow(v: View) {}
                        })
                    }, lp(if (wrap) 0 else WRAP, WRAP, if (wrap) 1f else 0f).m(ctx, 0, 0, 12, 0))
                    Ui.pad(r, 0, 1, 0, 1)
                }
                (row.getChildAt(0) as TextView).text = (position + 1).toString()
                (row.getChildAt(1) as TextView).setText(styled(lines[position], charW, rowCols), TextView.BufferType.SPANNABLE)
                return row
            }
        }
        if (keepLine in 1 until lines.size) lv.setSelection(keepLine)
        if (wrap) content.addView(lv, Ui.flp(MATCH, MATCH))
        else {
            val hs = HorizontalScrollView(ctx).apply { isFillViewport = true }
            val w = gutterW + (p.measureText("M") * (maxLen + 2)).toInt().coerceAtMost(dp(ctx, 6000))
            hs.addView(lv, FrameLayout.LayoutParams(w.coerceAtLeast(ctx.resources.displayMetrics.widthPixels), MATCH))
            content.addView(hs, Ui.flp(MATCH, MATCH))
        }
    }
}

/**
 * fix11 N18a: the wrap-text glyph, drawn like the kit's stroke icons (24-unit box, 1.8 stroke, round caps): a full line,
 * a line that runs to the edge and turns back down into an arrow, and a short last line.
 */
private class WrapGlyph(ctx: android.content.Context, color: Int) : android.graphics.drawable.Drawable() {
    private val size = dp(ctx, 24)
    private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        style = android.graphics.Paint.Style.STROKE; strokeCap = android.graphics.Paint.Cap.ROUND
        strokeJoin = android.graphics.Paint.Join.ROUND; this.color = color
    }
    private val path = android.graphics.Path().apply {
        moveTo(4f, 6f); lineTo(20f, 6f)                                   // full line
        moveTo(4f, 12f); lineTo(16.5f, 12f)                               // runs to the edge…
        arcTo(android.graphics.RectF(13.5f, 12f, 19.5f, 18f), -90f, 180f, false) // …turns back
        lineTo(13f, 18f)
        moveTo(15f, 16f); lineTo(13f, 18f); lineTo(15f, 20f)              // arrow head
        moveTo(4f, 18f); lineTo(9f, 18f)                                  // short last line
    }
    override fun draw(c: android.graphics.Canvas) {
        val b = bounds
        val s = minOf(b.width(), b.height()) / 24f
        paint.strokeWidth = 1.8f
        c.save(); c.translate(b.exactCenterX() - 12f * s, b.exactCenterY() - 12f * s); c.scale(s, s)
        c.drawPath(path, paint); c.restore()
    }
    override fun getIntrinsicWidth() = size
    override fun getIntrinsicHeight() = size
    override fun setAlpha(alpha: Int) { paint.alpha = alpha; invalidateSelf() }
    override fun setColorFilter(cf: android.graphics.ColorFilter?) { paint.colorFilter = cf; invalidateSelf() }
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = android.graphics.PixelFormat.TRANSLUCENT
}


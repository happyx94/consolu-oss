package com.lulabs.consolu.ui.files

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import com.lulabs.consolu.R
import com.lulabs.consolu.core.sftp.EntryType
import com.lulabs.consolu.core.sftp.FsError
import com.lulabs.consolu.core.sftp.FsException
import com.lulabs.consolu.core.sftp.RemoteEntry
import com.lulabs.consolu.ui.files.model.FileKind
import com.lulabs.consolu.ui.files.model.FileKinds
import com.lulabs.consolu.ui.files.model.Perms
import com.lulabs.consolu.ui.files.model.Tone
import com.lulabs.consolu.ui.kit.Haptics
import com.lulabs.consolu.ui.kit.Motion
import com.lulabs.consolu.ui.kit.Type
import com.lulabs.consolu.ui.kit.Ui
import com.lulabs.consolu.ui.kit.Ui.dp
import java.time.ZoneId
import com.lulabs.consolu.ui.files.model.Fmt as FFmt

/*
 * Consolu 0.2 Files (lane files-ui): small shared pieces of the Files UI — kind tiles, the quiet mono sub-line, error
 * wording, the quick-path chip, a 4dp progress bar and a framework-only pull-to-refresh for the ListView.
 */
object FilesUi {
    /** 1.2.12 fix68 (C45-B): the fx67_text_lang marker ([com.lulabs.consolu.ui.common.Fmt.isZh]), not locales[0] == "zh". */
    fun lang(ctx: Context): FFmt.Lang =
        if (com.lulabs.consolu.ui.common.Fmt.isZh(ctx)) FFmt.Lang.ZH else FFmt.Lang.EN

    fun sep(ctx: Context): String = ctx.getString(R.string.cl_sep)

    /**
     * files10 (1.0 P-2 join family): one spoken label from its parts, joined with the kit's cl_a11y_join (EN ", ",
     * zh 「，」) instead of an ASCII ", " (which TalkBack reads oddly inside Chinese); blank parts are skipped.
     */
    fun join(ctx: Context, vararg parts: CharSequence?): String {
        val j = ctx.getString(R.string.cl_a11y_join)
        val sb = StringBuilder()
        for (p in parts) if (!p.isNullOrBlank()) { if (sb.isNotEmpty()) sb.append(j); sb.append(p) }
        return sb.toString()
    }

    /**
     * files10 (1.0 P-1, Text size Largest = 2.0× at 360 dp): a one-line label in a fixed-width slot (selection bar
     * buttons, the permission grid's column names) that would be cut ("Dow…", "Exec-ute") shrinks to fit its laid-out
     * width instead, never below 60 % of its own size. Returns [tv].
     */
    fun <T : TextView> shrinkToFit(tv: T): T {
        tv.maxLines = 1
        val base = tv.textSize
        tv.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
            val t = v as TextView
            val avail = t.width - t.paddingLeft - t.paddingRight
            val w = if (avail > 0) t.paint.measureText(t.text.toString()) else 0f
            if (avail > 0 && w > avail) {
                val next = maxOf(base * 0.6f, t.textSize * avail / w)
                if (next < t.textSize - 0.5f) t.post { t.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, next) }
            }
        }
        return tv
    }

    /** fg / bg colour ids for a kind (bg is a soft fill, composited over the row background). */
    fun colors(k: FileKind): Pair<Int, Int> {
        if (k == FileKind.LINK_BROKEN) return R.color.cl_err to R.color.cl_err_soft
        return when (FileKinds.tone(k)) {
            Tone.ACCENT -> R.color.cl_accent_text to R.color.cl_accent_soft
            Tone.INFO -> R.color.cl_info to R.color.cl_info_soft
            Tone.NEUTRAL -> R.color.cl_muted to R.color.cl_surface2
            Tone.DIM -> R.color.cl_faint to R.color.cl_surface2
            Tone.ACCESS -> R.color.cl_access to R.color.cl_access_soft
            Tone.OK -> R.color.cl_ok to R.color.cl_ok_soft
        }
    }

    fun icon(k: FileKind): Int = when (k) {
        FileKind.FOLDER, FileKind.FOLDER_LINK -> R.drawable.ic_cl_folderfill
        FileKind.CONFIG, FileKind.CODE -> R.drawable.ic_cl_filecode
        FileKind.TEXT, FileKind.LOG -> R.drawable.ic_cl_filetext
        FileKind.BACKUP -> R.drawable.ic_cl_history
        FileKind.ARCHIVE -> R.drawable.ic_fl_archive
        FileKind.IMAGE -> R.drawable.ic_fl_image
        FileKind.KEY -> R.drawable.ic_cl_key
        FileKind.BINARY -> R.drawable.ic_fl_binary
        FileKind.SPECIAL -> R.drawable.ic_fl_special
        FileKind.LINK_BROKEN -> R.drawable.ic_fl_linkbroken
    }

    /** Row bg the tiles sit on (Files list = cl_bg). Soft fills are pre-composited so pressed ripples can't thin them. */
    fun tileBg(ctx: Context, bgId: Int, under: Int = R.color.cl_bg): Int = Ui.over(Ui.color(ctx, bgId), Ui.color(ctx, under))

    /** Kind tile with an optional link badge (bottom-end, surface disc + link glyph). */
    fun tile(ctx: Context, e: RemoteEntry, sizeDp: Int = 42, radiusDp: Float = 13f, under: Int = R.color.cl_bg): KindTile =
        KindTile(ctx, sizeDp, radiusDp, under).also { it.bind(e) }

    class KindTile(ctx: Context, private val sizeDp: Int, private val radiusDp: Float, private val under: Int) : FrameLayout(ctx) {
        private val iv = ImageView(ctx)
        private val badge = ImageView(ctx)
        private var checked = false
        private var kind = FileKind.TEXT
        private var isLink = false
        init {
            val ic = (sizeDp * 0.52f).toInt()
            addView(iv, Ui.flp(dp(ctx, ic), dp(ctx, ic), Gravity.CENTER))
            val b = dp(ctx, 17)
            badge.background = Ui.oval(Ui.color(ctx, R.color.cl_surface), Ui.color(ctx, R.color.cl_line), dp(ctx, 1))
            badge.scaleType = ImageView.ScaleType.CENTER_INSIDE
            badge.setPadding(dp(ctx, 3), dp(ctx, 3), dp(ctx, 3), dp(ctx, 3))
            addView(badge, Ui.flp(b, b, Gravity.BOTTOM or Gravity.END).apply { setMargins(0, 0, -dp(ctx, 3), -dp(ctx, 3)) })
            clipChildren = false
            Ui.quiet(this)
        }
        fun bind(e: RemoteEntry) = bindKind(FileKinds.classify(e), e.type == EntryType.SYMLINK)
        /** files10 (1.0 P-3): a recycled row re-renders its tile only when the kind / link badge changed. */
        fun bindKind(k: FileKind, link: Boolean) {
            if (rendered && k == kind && link == isLink) return
            kind = k; isLink = link; render()
        }
        /** The kind of the last [bind] (the row reuses it for its name colour instead of classifying twice). */
        val boundKind: FileKind get() = kind
        fun setChecked(on: Boolean) { if (checked != on) { checked = on; render() } }
        private var rendered = false
        private fun render() {
            rendered = true
            val c = context
            if (checked) {
                // Selected: accent-text disc + surface check (≥ 4.5:1 both themes; see lane file contrast table).
                background = Ui.round(c, Ui.color(c, R.color.cl_accent_text), radiusDp)
                iv.setImageDrawable(Ui.icon(c, R.drawable.ic_cl_check_b, R.color.cl_surface))
                badge.visibility = View.GONE
                return
            }
            val (fg, bg) = colors(kind)
            background = Ui.round(c, tileBg(c, bg, under), radiusDp)
            iv.setImageDrawable(Ui.icon(c, icon(kind), fg))
            val linkShown = isLink && kind != FileKind.LINK_BROKEN
            badge.visibility = if (linkShown) View.VISIBLE else View.GONE
            if (linkShown) badge.setImageDrawable(Ui.icon(c, R.drawable.ic_fl_link_b, R.color.cl_muted))
        }
    }

    /** "2.1 KB · Nov 9 · rw-r--r-- root" (files), "Nov 2 · rwxr-xr-x root" (folders), "→ target · Nov 2" (links). */
    fun subLine(ctx: Context, e: RemoteEntry, nowMs: Long, zone: ZoneId): String {
        val s = sep(ctx)
        val date = FFmt.shortDate(e.mtimeSec, nowMs, zone, lang(ctx))
        val mode = Perms.rwx(e.permissions)
        // fix40 (SEC39-3): the owner and a link's target are server text like a name, so shown (and spoken: rowA11y reads
        // this line) through Names.visible; opening a link still goes by the raw target (FileSheet)
        val owner = com.lulabs.consolu.ui.files.model.Names.visible(FFmt.owner(e.ownerName, e.uid))
        return when {
            e.type == EntryType.SYMLINK -> {
                val t = e.linkTarget?.let { com.lulabs.consolu.ui.files.model.Names.visible(it) }
                if (t != null) ctx.getString(R.string.fl_link_arrow, t) + s + date else date + s + owner
            }
            e.isDirectoryLike -> date + s + mode + " " + owner
            e.type == EntryType.OTHER -> ctx.getString(R.string.fl_kind_special) + s + date + s + owner
            else -> FFmt.size(e.size) + s + date + s + mode + " " + owner
        }
    }

    fun kindLabel(ctx: Context, e: RemoteEntry): String = ctx.getString(when {
        e.type == EntryType.DIRECTORY -> R.string.fl_kind_folder
        e.type == EntryType.SYMLINK && e.linkTargetType == EntryType.DIRECTORY -> R.string.fl_kind_folder_link
        e.type == EntryType.SYMLINK && e.linkTargetType == null -> R.string.fl_kind_link_broken
        e.type == EntryType.SYMLINK -> R.string.fl_kind_link
        e.type == EntryType.OTHER -> R.string.fl_kind_special
        else -> R.string.fl_kind_file
    })

    fun errText(ctx: Context, t: Throwable?): String {
        val e = t as? FsException ?: return t?.message?.takeIf { it.isNotBlank() } ?: ctx.getString(R.string.fl_err_failure)
        return errText(ctx, e.error, e.message)
    }

    fun errText(ctx: Context, err: FsError?, message: String?): String = when (err) {
        FsError.NO_SUCH_FILE -> ctx.getString(R.string.fl_err_no_such_file)
        FsError.PERMISSION_DENIED -> ctx.getString(R.string.fl_err_permission)
        FsError.ALREADY_EXISTS -> ctx.getString(R.string.fl_err_exists)
        FsError.NOT_EMPTY -> ctx.getString(R.string.fl_err_not_empty)
        FsError.NOT_A_DIRECTORY -> ctx.getString(R.string.fl_err_not_dir)
        FsError.IS_A_DIRECTORY -> ctx.getString(R.string.fl_err_is_dir)
        FsError.UNSUPPORTED -> ctx.getString(R.string.fl_err_unsupported)
        FsError.CONNECTION_LOST -> ctx.getString(R.string.fl_err_connection)
        FsError.CANCELLED -> ctx.getString(R.string.fl_err_cancelled)
        FsError.NO_SPACE -> ctx.getString(R.string.fl_err_no_space)
        FsError.ROOT_UNAVAILABLE -> message?.takeIf { it.isNotBlank() } ?: ctx.getString(R.string.fl_err_root)
        FsError.PROTOCOL -> ctx.getString(R.string.fl_err_protocol)
        FsError.FAILURE -> message?.takeIf { it.isNotBlank() && it.length < 120 } ?: ctx.getString(R.string.fl_err_failure)
        null -> message?.takeIf { it.isNotBlank() } ?: ctx.getString(R.string.fl_err_failure)
    }

    /** Quick-path chip (mock .qa .chip: 32dp pill, surface + line, accent-text icon) in a 48dp touch target. */
    fun quickChip(ctx: Context, label: CharSequence, icon: Int, onTap: () -> Unit): TextView =
        Ui.text(ctx, label, Type.Style(13f, 500)).apply {
            gravity = Gravity.CENTER_VERTICAL
            minHeight = dp(ctx, 48)
            Ui.pad(this, 12, 0, 13, 0)
            maxLines = 1
            val d = Ui.icon(ctx, icon, R.color.cl_accent_text); val sz = dp(ctx, 15); d.setBounds(0, 0, sz, sz)
            setCompoundDrawablesRelative(d, null, null, null); compoundDrawablePadding = dp(ctx, 6)
            val pill = Ui.round(ctx, Ui.color(ctx, R.color.cl_surface), 16f, Ui.color(ctx, R.color.cl_line))
            background = Ui.ripple(ctx, Ui.inset(ctx, pill, 0f, 8f), 16f, true)
            isClickable = true; isFocusable = true
            setOnClickListener { Haptics.tick(it); onTap() }
        }

    /** Small numeric badge (transfers count) on an icon button: accent-text disc, surface digits. */
    fun countBadge(ctx: Context): TextView = Ui.text(ctx, null, Type.Style(10.5f, 700), R.color.cl_surface).apply {
        gravity = Gravity.CENTER
        minWidth = dp(ctx, 17); minHeight = dp(ctx, 17)
        Ui.pad(this, 4, 0, 4, 0)
        background = Ui.round(ctx, Ui.color(ctx, R.color.cl_accent_text), 9f)
        Ui.quiet(this)
    }

    /**
     * fix10b RC9-E10: the Files action sheets (folder ⋮, the + button). Same rows as ui/common/Menus.show (56dp, 22dp icon,
     * BODY label), but a long [MenuItem.note] (a sentence: 「Uses sudo on the server. No password is sent.」) renders as a
     * muted subtitle under the label instead of a trailing badge — in the badge slot it squeezed 「Browse as root」 to
     * 「B / r」. Short notes (MenuNotes.isBadge: 「On」, 「Checking sudo…」) stay badges.
     */
    fun menu(stage: com.lulabs.consolu.ui.kit.Stage, title: CharSequence?, sub: CharSequence?,
             items: List<com.lulabs.consolu.ui.common.MenuItem>): com.lulabs.consolu.ui.kit.Sheet {
        val act = stage.act
        val sh = com.lulabs.consolu.ui.kit.Sheet(stage)
        if (title != null) sh.header(title, sub)
        for ((i, it) in items.withIndex()) sh.body.addView(menuRow(sh, it).apply { tag = ROW_TAG + i }, Ui.lp(Ui.MATCH, Ui.WRAP))
        sh.body.addView(Ui.space(act, 0, 8))
        sh.show()
        return sh
    }

    /** 1.2.22 C56-B (NIT-C): [menu]'s row tags (`ROW_TAG + index`), so a screen can rebuild one row of a sheet that is up. */
    const val ROW_TAG = "consolu:menuRow:"

    /** One [menu] row for [it] (a tap closes [sh], then runs it; a disabled row explains via onDisabled). */
    private fun menuRow(sh: com.lulabs.consolu.ui.kit.Sheet, it: com.lulabs.consolu.ui.common.MenuItem): View {
        val act = sh.stage.act
        val fg = if (!it.enabled) R.color.cl_muted else if (it.destructive) R.color.cl_err else R.color.cl_text
        val row = Ui.hbox(act).apply { gravity = Gravity.CENTER_VERTICAL }
        Ui.pad(row, 22, 8, 18, 8)
        row.addView(Ui.image(act, it.icon, if (!it.enabled) R.color.cl_faint else if (it.destructive) R.color.cl_err else R.color.cl_muted, 22),
            Ui.lp(dp(act, 22), dp(act, 22)))
        val note = it.note
        val badge = com.lulabs.consolu.ui.files.model.MenuNotes.isBadge(note)
        val texts = Ui.vbox(act)
        texts.addView(Ui.text(act, it.label, Type.BODY, fg).apply { maxLines = 2 }, Ui.lp(Ui.MATCH, Ui.WRAP))
        if (note != null && !badge) texts.addView(Ui.text(act, note, Type.BODY_SM, R.color.cl_muted).apply { maxLines = 3 },
            Ui.lp(Ui.MATCH, Ui.WRAP).also { lp -> lp.topMargin = dp(act, 2) })
        row.addView(texts, Ui.lp(0, Ui.WRAP, 1f).also { lp -> lp.marginStart = dp(act, 18); lp.marginEnd = dp(act, 8) })
        if (note != null && badge) row.addView(com.lulabs.consolu.ui.kit.Controls.badge(act, note, com.lulabs.consolu.ui.kit.Controls.Tone.TAG))
        row.minimumHeight = dp(act, 56)
        Ui.clickable(row, 0f, neutral = true) { _ ->
            if (it.enabled) { sh.dismiss(); it.onTap() } else it.onDisabled?.invoke()
        }
        row.contentDescription = if (note != null) join(act, it.label, note) else it.label // files10: cl_a11y_join
        return row
    }

    /** 1.2.22 C56-B (NIT-C): replaces row [index] of a [menu] sheet with one for [item]; false when that row isn't there. */
    fun replaceRow(sh: com.lulabs.consolu.ui.kit.Sheet, index: Int, item: com.lulabs.consolu.ui.common.MenuItem): Boolean {
        val body = sh.body
        for (k in 0 until body.childCount) {
            if (body.getChildAt(k).tag != ROW_TAG + index) continue
            body.removeViewAt(k)
            body.addView(menuRow(sh, item).apply { tag = ROW_TAG + index }, k, Ui.lp(Ui.MATCH, Ui.WRAP))
            return true
        }
        return false
    }
}

/** 4dp determinate progress bar: line track, accent-text fill (≥ 3:1 on surface, both themes). */
class FlProgress(ctx: Context) : View(ctx) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val r = RectF()
    var fraction: Float? = null
        set(v) { field = v; invalidate() }
    init { Ui.quiet(this); minimumHeight = dp(ctx, 4) }
    override fun onDraw(c: Canvas) {
        val h = height.toFloat(); val w = width.toFloat(); val rad = h / 2
        p.color = Ui.color(context, R.color.cl_line)
        r.set(0f, 0f, w, h); c.drawRoundRect(r, rad, rad, p)
        val f = fraction ?: return
        p.color = Ui.color(context, R.color.cl_accent_text)
        r.set(0f, 0f, (w * f.coerceIn(0f, 1f)).coerceAtLeast(h), h); c.drawRoundRect(r, rad, rad, p)
    }
}

/**
 * Pull-to-refresh around a ListView without AndroidX: when the list is at its top and the finger drags down, an
 * indicator disc follows (resistance 0.5) and past [trigger] a release calls [onRefresh]. [setRefreshing] spins it.
 * 1.2.32 C67-B: the gesture rules live in [PullRules] (JVM-pinned, tools/fix95_test.sh); [list] may be any View (Files
 * also wraps its state card: empty folder / no match / error), and "at the top" asks the deepest scrolling child too.
 */
class PullRefresh(ctx: Context, val list: View) : FrameLayout(ctx) {
    private companion object { const val LOG = "ConsoluFiles" }
    var onRefresh: (() -> Unit)? = null
    var enabledPull = true
    private val disc = FrameLayout(ctx)
    private val arrow = ImageView(ctx)
    private val trigger = dp(ctx, 72).toFloat()
    private val slop = ViewConfiguration.get(ctx).scaledTouchSlop
    private var downY = 0f; private var downX = 0f
    private var pulling = false
    private var pull = 0f
    private var armed = false
    private var spin: ValueAnimator? = null
    var refreshing = false; private set

    init {
        addView(list, Ui.flp(Ui.MATCH, Ui.MATCH))
        disc.background = Ui.oval(Ui.color(ctx, R.color.cl_surface), Ui.color(ctx, R.color.cl_line), dp(ctx, 1))
        disc.elevation = Ui.dpF(ctx, 3f)
        arrow.setImageDrawable(Ui.icon(ctx, R.drawable.ic_cl_refresh_b, R.color.cl_accent_text))
        disc.addView(arrow, Ui.flp(dp(ctx, 20), dp(ctx, 20), Gravity.CENTER))
        val d = dp(ctx, 40)
        addView(disc, Ui.flp(d, d, Gravity.TOP or Gravity.CENTER_HORIZONTAL))
        disc.translationY = -d.toFloat() - dp(ctx, 8)
        disc.alpha = 0f
        Ui.quiet(disc)
    }

    private fun atTop(): Boolean = !canScrollUp(list)

    /** 1.2.32 C67-B: [v] or a shown child of it can still scroll up (a state card can hold a ScrollView at large text). */
    private fun canScrollUp(v: View): Boolean {
        if (v.visibility != View.VISIBLE) return false
        if (v.canScrollVertically(-1)) return true
        if (v is android.widget.AbsListView || v !is android.view.ViewGroup) return false
        for (i in 0 until v.childCount) if (canScrollUp(v.getChildAt(i))) return true
        return false
    }

    /**
     * 1.2.32 C67-B2 (rev-vc79 NIT-1): the finger the gesture follows. After the first finger lifts (ACTION_POINTER_UP) the
     * other one goes on, and its y must be measured from where IT was, not from the first finger's DOWN (a jump).
     */
    private var activeId = MotionEvent.INVALID_POINTER_ID

    /** Re-base [downX]/[downY] on the finger [activeId] follows (PullRules.track picks which one after a POINTER_UP). */
    private fun track(e: MotionEvent) {
        val up = if (e.actionMasked == MotionEvent.ACTION_POINTER_UP) e.actionIndex else -1
        val k = PullRules.track(e.findPointerIndex(activeId), up, e.pointerCount)
        if (k < 0) return
        activeId = e.getPointerId(k); downX = e.getX(k); downY = e.getY(k)
    }

    /** One MOVE before a pull: does it start one? (the same PullRules.starts check for the intercept and the card path) */
    private fun maybeStart(e: MotionEvent): Boolean {
        val k = e.findPointerIndex(activeId).let { if (it < 0) 0 else it }
        val dy = e.getY(k) - downY; val dx = e.getX(k) - downX
        if (PullRules.starts(dy, dx, slop, atTop(), enabledPull, refreshing, e.pointerCount)) {
            pulling = true; downY = e.getY(k); android.util.Log.d(LOG, "pull: start on=$which"); return true
        }
        noteDecline(PullRules.declined(dy, dx, slop, atTop(), enabledPull, refreshing, e.pointerCount))
        return false
    }

    // 1.2.38 C73-B (fix100 item 4): why a pull-shaped drag didn't pull, once per gesture (PullRules.declined)
    private val which = if (list is android.widget.AbsListView) "list" else "card"
    private var declineLogged = false
    private var offX = 0f; private var offY = 0f
    private fun noteDecline(why: String?) {
        if (why == null || declineLogged) return
        declineLogged = true
        android.util.Log.d(LOG, "pull: declined why=$why on=$which")
    }
    private fun noteOff(e: MotionEvent) {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { offX = e.x; offY = e.y; declineLogged = false }
            MotionEvent.ACTION_MOVE -> noteDecline(PullRules.declined(e.y - offY, e.x - offX, slop, atTop(), enabledPull, refreshing, e.pointerCount))
        }
    }

    override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_DOWN) declineLogged = false
        if (!enabledPull || refreshing) { noteOff(e); return false }
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { activeId = e.getPointerId(0); downY = e.y; downX = e.x; pulling = false }
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_POINTER_UP -> track(e)
            MotionEvent.ACTION_MOVE -> if (maybeStart(e)) return true
        }
        return false
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (!pulling) {
            // 1.2.32 C67-B2 (rev-vc79 MUST-1): no child took the DOWN (the empty-folder / no-match / error card is not
            // clickable), so Android hands the gesture to this view; claim it (PullRules.claimDown) or no MOVE ever comes.
            // The list path never gets here on DOWN: the ListView consumes it first. A later MOVE starts the pull through
            // the same PullRules.starts check as the intercept.
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    activeId = MotionEvent.INVALID_POINTER_ID
                    if (PullRules.claimDown(enabledPull, refreshing)) { activeId = e.getPointerId(0); downY = e.y; downX = e.x; return true }
                    // 1.2.39 C74-B (fix101 item 1): an unclaimed DOWN gets no MOVE, so say why now (P2k logged nothing)
                    noteDecline(PullRules.downDeclined(enabledPull, refreshing))
                }
                MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_POINTER_UP -> if (activeId != MotionEvent.INVALID_POINTER_ID) { track(e); return true }
                MotionEvent.ACTION_MOVE -> if (activeId != MotionEvent.INVALID_POINTER_ID) { if (!maybeStart(e)) return true }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (activeId != MotionEvent.INVALID_POINTER_ID) { activeId = MotionEvent.INVALID_POINTER_ID; return true }
            }
            if (!pulling) return super.onTouchEvent(e)
            return true // the pull just started on this MOVE (the disc follows from the next one, as on the list path)
        }
        val k = e.findPointerIndex(activeId).let { if (it < 0) 0 else it }
        // 1.2.32 C67-B2: a second finger ends the gesture for good (also after it lifts: no second pull in one gesture)
        if (e.actionMasked == MotionEvent.ACTION_POINTER_DOWN) activeId = MotionEvent.INVALID_POINTER_ID
        when (e.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                pull = PullRules.travel(e.getY(k) - downY, trigger)
                place(pull)
                val now = PullRules.armed(pull, trigger)
                if (now != armed) { armed = now; if (now) Haptics.tick(this) }
            }
            // 1.2.32 C67-B: a second finger ends the pull without refreshing (a pinch / two-finger scroll is not a pull)
            MotionEvent.ACTION_POINTER_DOWN -> { pulling = false; armed = false; settle() }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                pulling = false; activeId = MotionEvent.INVALID_POINTER_ID
                when (PullRules.release(armed, e.actionMasked == MotionEvent.ACTION_UP)) {
                    PullRules.Release.REFRESH -> { android.util.Log.d(LOG, "pull: refresh on=$which"); setRefreshing(true); onRefresh?.invoke() }
                    PullRules.Release.SETTLE -> { android.util.Log.d(LOG, "pull: settle on=$which"); settle() }
                }
                armed = false
            }
        }
        return true
    }

    private fun place(p: Float) {
        val d = disc.height.toFloat().coerceAtLeast(dp(context, 40).toFloat())
        disc.translationY = -d + p
        disc.alpha = (p / trigger).coerceIn(0f, 1f)
        arrow.rotation = p / trigger * 270f
    }

    private fun settle() {
        val d = dp(context, 48).toFloat()
        disc.animate().translationY(-d).alpha(0f).setDuration(Motion.STD).start()
    }

    fun setRefreshing(on: Boolean) {
        refreshing = on
        spin?.cancel(); spin = null
        if (on) {
            disc.animate().translationY(dp(context, 16).toFloat()).alpha(1f).setDuration(Motion.FAST).start()
            if (!Motion.reduced(this)) spin = ValueAnimator.ofFloat(0f, 360f).apply {
                duration = 900; repeatCount = ValueAnimator.INFINITE
                addUpdateListener { arrow.rotation = it.animatedValue as Float }
                start()
            }
        } else settle()
    }
}

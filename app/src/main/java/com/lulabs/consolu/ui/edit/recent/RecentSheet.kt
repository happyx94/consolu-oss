package com.lulabs.consolu.ui.edit.recent

import android.content.Context
import android.graphics.Rect
import android.os.SystemClock
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.LinearLayout
import com.lulabs.consolu.R
import com.lulabs.consolu.ui.kit.CDialog
import com.lulabs.consolu.ui.kit.Controls
import com.lulabs.consolu.ui.kit.EmptyState
import com.lulabs.consolu.ui.kit.Haptics
import com.lulabs.consolu.ui.kit.Motion
import com.lulabs.consolu.ui.kit.Sheet
import com.lulabs.consolu.ui.kit.Stage
import com.lulabs.consolu.ui.kit.Type
import com.lulabs.consolu.ui.kit.Ui
import com.lulabs.consolu.ui.kit.Ui.MATCH
import com.lulabs.consolu.ui.kit.Ui.WRAP
import com.lulabs.consolu.ui.kit.Ui.dp
import com.lulabs.consolu.ui.kit.Ui.lp
import com.lulabs.consolu.ui.kit.Ui.m

/**
 * Consolu 0.3 "Edit" (lane editor-save): "Recent files" for one host, newest first: file name, its folder (mono,
 * start-ellipsized so the end of a long path stays) and when it was opened. Tap = [onPick] (the caller opens the editor:
 * EditorLauncher.open from Files, a new file from the editor's ⋮); the ✕ removes one entry (with Undo); "Clear the
 * list" removes all after a confirm. Shown from the Files ⋮ menu and the editor's ⋮.
 *
 * nav03 (0.3): also the workspace bar's Editor tab when no editor is open ([onBrowse] = the empty state's "Browse
 * files"). RC14-E03: under a minute reads "Just now" / 「剛剛」 (RecentRules), and Undo puts the entry back with its own
 * time, i.e. in its old place.
 *
 * fix17r (RC16-P02): the Undo is the sheet's own inline row 「已移除 api.conf ・ 復原」 / "Removed api.conf · Undo",
 * pinned in the footer above "Clear the list" / Close (so it shows wherever the removed row was in a long list, and it
 * never covers Clear: the footer grows upwards). It replaces the stage snackbar (RC14-E02's lifted snack), which the
 * test phone run missed after three removals (a 6 s snack over a modal sheet, outside the sheet's own views). The row stays
 * until the next action in the sheet or ~8 s (stretched by the system's accessibility timeout), is a polite live
 * region (TalkBack reads it once), and after Undo the restored row gets the keyboard / TalkBack focus. The rules (one
 * undoable removal, stale timers, the late-tap guard) are the pure [RecentUndo]. "Clear the list" keeps its confirm and
 * has no undo (the confirm is its safeguard).
 *
 * fix20-host: RC18-E05 — [pick] hands the entry's root mode to the caller (a 600 root file opened via "Browse as root"
 * reopens as root; Undo keeps it). RC19-P04 — with ≥ ~10 rows at full height the footer (Undo row + Clear) vanished
 * after a removal: ui/kit Sheet.onMeasure starts each pass from the panel height it capped in the previous pass, so the
 * re-measure saw "not over the cap", went back to WRAP with an unweighted scroll and the footer was measured at 0 px.
 * The rows now scroll in their own capped box ([CappedScroll], [RecentRules.listMaxPx]) so the panel stays under the
 * cap, and every change here first drops a stale cap (relax()). (Stage.kt fix requested from C08.)
 */
object RecentSheet {
    /** The 0.3 entry (WorkspaceNav's Editor tab): [onPick] gets the path only (the caller picks the root mode). */
    fun show(stage: Stage, ctx: Context, hostId: String, onBrowse: (() -> Unit)? = null, onPick: (path: String) -> Unit) =
        pick(stage, ctx, hostId, onBrowse) { p, _ -> onPick(p) }

    /**
     * fix20-host (RC18-E05): [onPick] also gets the entry's root mode (true = it was opened through the root channel;
     * RecentRules.openAsRoot), so a root-only file reopens as root.
     */
    fun pick(stage: Stage, ctx: Context, hostId: String, onBrowse: (() -> Unit)? = null, asTab: Boolean = false,
             onPick: (path: String, asRoot: Boolean) -> Unit) {
        val store = RecentStore(ctx)
        val undo = RecentUndo()
        val sh = Sheet(stage)
        // ed10 (1.0, dev-emu-vc34 8-tab discoverability): from inside the editor ([asTab]) the sheet says a pick opens in a
        // new tab (the file you're in stays open), and TalkBack's click action says the same
        val head = sh.header(ctx.getString(R.string.ed_rc_title), ctx.getString(if (asTab) R.string.p10e_rc_sub_tab else R.string.ed_rc_sub),
            Controls.tile(ctx, R.drawable.ic_cl_history, R.color.cl_accent_text, R.color.cl_accent_soft, 52, 18f, 26))
        val box = Ui.vbox(ctx)
        sh.body.addView(box, lp(MATCH, WRAP))
        val undoRow = UndoRow(ctx)
        sh.footer.addView(undoRow.view, lp(MATCH, WRAP).m(ctx, 12, 4, 12, 2))
        val foot = Ui.vbox(ctx)
        sh.footer.addView(foot, lp(MATCH, WRAP))
        val rows = HashMap<String, View>()
        // fix20-host (RC19-P04): the rows scroll in their own capped box, so the footer (Undo row + Clear) is never
        // pushed off the screen; [relax] undoes the Sheet's stale cap before each change here (see listMax()).
        val listBox = CappedScroll(ctx) { listMax(ctx, sh, head) }
        fun relax() {
            val plp = sh.panel.layoutParams ?: return
            if (plp.height != WRAP) { plp.height = WRAP; sh.panel.layoutParams = plp }
        }
        undoRow.beforeChange = { relax() }

        fun render() {
            relax()
            box.removeAllViews(); foot.removeAllViews(); rows.clear(); listBox.removeAllViews()
            val items = store.entries(hostId)
            if (items.isEmpty()) {
                box.addView(EmptyState(ctx).set(R.drawable.ic_cl_history, ctx.getString(R.string.ed_rc_empty), ctx.getString(R.string.ed_rc_empty_body)),
                    lp(MATCH, WRAP))
                if (onBrowse != null) foot.addView(Controls.primary(ctx, ctx.getString(R.string.nav_rc_browse), R.drawable.ic_cl_folder) {
                    undo.end(); undoRow.hide(false); sh.dismiss(); onBrowse()
                }, lp(MATCH, WRAP).m(ctx, 16, 6, 16, 2))
                foot.addView(Controls.ghost(ctx, ctx.getString(R.string.ed_rc_close)) { undo.end(); undoRow.hide(false); sh.dismiss() },
                    lp(MATCH, WRAP).m(ctx, 16, 6, 16, 4))
                return
            }
            val card = Controls.card(ctx)
            val now = System.currentTimeMillis()
            items.forEachIndexed { i, e ->
                val path = e.path; val at = e.atMillis; val root = e.asRoot
                if (i > 0) card.addView(Ui.divider(ctx, 54), lp(MATCH, dp(ctx, 1)))
                val r = row(ctx, path, at, now, asTab, onTap = tap@{ v ->
                    if (undo.tapsBlocked(SystemClock.uptimeMillis())) return@tap
                    Haptics.tap(v)
                    undo.end(); undoRow.hide(false)
                    sh.dismiss(); onPick(path, root)
                }, onRemove = remove@{
                    if (undo.tapsBlocked(SystemClock.uptimeMillis())) return@remove
                    store.remove(hostId, path)
                    val p = undo.removed(path, at)
                    render()
                    undoRow.show(ctx.getString(R.string.fx17_rc_removed, name(path)), timeout(ctx), onUndo = {
                        undo.undo(p.token)?.let { q ->
                            // RC14-E03: its own time → its old place (RecentFiles sorts by time); fix20-host: own root mode
                            store.restore(hostId, q.path, q.atMillis, root)
                            undoRow.hide(false)
                            if (sh.isAttachedToWindow) { render(); focusRow(rows[q.path]) }
                        }
                    }, onTimeout = {
                        if (undo.expire(p.token, SystemClock.uptimeMillis())) undoRow.hide(true)
                    })
                })
                rows[path] = r
                card.addView(r, lp(MATCH, WRAP))
            }
            listBox.addView(card, android.widget.FrameLayout.LayoutParams(MATCH, WRAP))
            box.addView(listBox, Controls.cardLp(ctx, 0, 6))
            val clear = Controls.textButton(ctx, ctx.getString(R.string.ed_rc_clear), R.color.cl_muted) {
                CDialog.confirm(stage, ctx.getString(R.string.ed_rc_clear_title), ctx.getString(R.string.ed_rc_clear_body),
                    ctx.getString(R.string.ed_rc_clear_yes), destructive = true) {
                    undo.end(); undoRow.hide(false)
                    store.clear(hostId); render()
                }
            }
            foot.addView(clear, lp(MATCH, WRAP).m(ctx, 16, 2, 16, 2))
        }
        render()
        sh.show()
    }

    /**
     * fix20-host (RC19-P04): the list's height cap. Mirrors ui/kit Sheet.onMeasure's cap ((stage height − status bar) −
     * 24dp) minus everything else in the panel: handle (22dp), header (measured — it is measured before the list in the
     * same pass), the card's 6dp bottom margin, the panel's bottom padding (nav bar / keyboard + 10dp, set by
     * Sheet.applyInsets) and the footer: the Undo row is always reserved (2 lines at the current font scale, ≥ 52dp,
     * + 6dp margins) and Clear (48dp + 4dp). 16dp slack. At least 1.5 rows (108dp).
     */
    private fun listMax(ctx: Context, sh: Sheet, head: View): Int {
        val dm = ctx.resources.displayMetrics
        val stageH = (sh.parent as? View)?.height?.takeIf { it > 0 } ?: dm.heightPixels
        val bars = sh.rootWindowInsets?.getInsets(android.view.WindowInsets.Type.systemBars())
        val ime = sh.rootWindowInsets?.getInsets(android.view.WindowInsets.Type.ime())
        val top = bars?.top ?: 0
        val padBottom = sh.panel.paddingBottom.takeIf { it > 0 } ?: (Math.max(bars?.bottom ?: 0, ime?.bottom ?: 0) + dp(ctx, 10))
        val line = android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP, 13.5f * 1.15f * 1.25f, dm)
        val undoReserve = Math.max(dp(ctx, 52), (2 * line).toInt() + dp(ctx, 20)) + dp(ctx, 6)
        val chrome = dp(ctx, 22) + head.measuredHeight + dp(ctx, 6) + padBottom + dp(ctx, 16)
        return RecentRules.listMaxPx(stageH, top, dp(ctx, 24), chrome, undoReserve + dp(ctx, 52), dp(ctx, 108))
    }

    /** fix20-host (RC19-P04): a ScrollView no taller than [maxPx] (it scrolls its rows; the Sheet's own scroll stays put). */
    private class CappedScroll(ctx: Context, private val maxPx: () -> Int) : android.widget.ScrollView(ctx) {
        init {
            isFillViewport = false
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            isVerticalScrollBarEnabled = true
        }
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val max = maxPx()
            super.onMeasure(widthMeasureSpec, if (max > 0) MeasureSpec.makeMeasureSpec(max, MeasureSpec.AT_MOST) else heightMeasureSpec)
        }
    }

    /** ~8 s, or longer when the user asked the system for more time to act (Accessibility → Time to take action). */
    private fun timeout(ctx: Context): Long {
        val am = ctx.getSystemService(AccessibilityManager::class.java) ?: return RecentUndo.WINDOW_MS
        return am.getRecommendedTimeoutMillis(RecentUndo.WINDOW_MS.toInt(),
            AccessibilityManager.FLAG_CONTENT_TEXT or AccessibilityManager.FLAG_CONTENT_CONTROLS).toLong()
    }

    /** After Undo: the restored row is scrolled into the sheet's view and gets keyboard / TalkBack focus. */
    private fun focusRow(v: View?) {
        v ?: return
        v.post {
            if (!v.isAttachedToWindow) return@post
            v.requestRectangleOnScreen(Rect(0, 0, v.width, v.height), false)
            if (!v.isInTouchMode) v.requestFocus()
            val am = v.context.getSystemService(AccessibilityManager::class.java)
            if (am != null && am.isEnabled && am.isTouchExplorationEnabled)
                v.performAccessibilityAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null)
        }
    }

    private fun name(path: String) = path.trimEnd('/').substringAfterLast('/').ifEmpty { path }

    private fun folder(path: String): String {
        val p = path.trimEnd('/'); val i = p.lastIndexOf('/')
        return when { i < 0 -> "."; i == 0 -> "/"; else -> p.substring(0, i) }
    }

    private fun row(ctx: Context, path: String, at: Long, now: Long, asTab: Boolean, onTap: (View) -> Unit, onRemove: () -> Unit): View {
        // RC14-E03: "0 minutes ago" → "Just now" / 「剛剛」 under a minute (and for a clock that moved back).
        val when_ = if (RecentRules.isJustNow(at, now)) ctx.getString(R.string.nav_just_now)
            else com.lulabs.consolu.ui.common.Fmt.relative(ctx, at, now) // 1.2.13 fix69: app strings, not DateUtils
        val r = Controls.Row(ctx)
        r.title.text = name(path)
        r.title.maxLines = 2
        r.title.ellipsize = TextUtils.TruncateAt.END
        r.title.textDirection = View.TEXT_DIRECTION_LTR
        r.sub(folder(path), mono = true)
        r.sub.maxLines = 1
        r.sub.ellipsize = TextUtils.TruncateAt.START
        r.sub.textDirection = View.TEXT_DIRECTION_LTR
        val time = Ui.text(ctx, when_, Type.CAPTION, R.color.cl_muted)
        time.maxLines = if (Ui.largeText(ctx)) 2 else 1 // ux-1.0a UX10-10 (ed10): never cut silently
        time.ellipsize = TextUtils.TruncateAt.END
        r.texts.addView(time, lp(MATCH, WRAP).m(ctx, 0, 2, 0, 0))
        r.minimumHeight = dp(ctx, 72)
        r.lead(Ui.image(ctx, R.drawable.ic_cl_filecode, R.color.cl_muted, 22), 22, 16)
        r.onClick { onTap(it) }
        r.contentDescription = ctx.getString(R.string.ed_rc_row_a11y, name(path), folder(path), when_)
        val x = Controls.iconButton(ctx, R.drawable.ic_cl_x, ctx.getString(R.string.ed_rc_remove_a11y, name(path)), R.color.cl_muted) { onRemove() }
        r.trail(x)
        Ui.a11yActions(r, click = ctx.getString(if (asTab) R.string.p10e_rc_open_tab else R.string.ed_rc_open), custom = listOf(ctx.getString(R.string.ed_rc_remove) to onRemove))
        return r
    }

    /**
     * fix17r (RC16-P02): the inline Undo row (card look: surface + line border, like the list above it): undo icon,
     * 「已移除 <name>」 and the accent 「復原」 button. A polite live region: making it visible and THEN setting its text
     * makes TalkBack read "Removed api.conf, Undo" once. Hidden = GONE (no space kept).
     */
    private class UndoRow(ctx: Context) {
        val view: LinearLayout = Ui.hbox(ctx)
        private val msg = Ui.text(ctx, "", Type.BODY_SM, R.color.cl_text)
        private var onUndo: (() -> Unit)? = null
        private val btn = Controls.textButton(ctx, ctx.getString(R.string.ed_rc_undo)) { onUndo?.invoke() }
        private var expire: Runnable? = null
        /** fix20-host (RC19-P04): runs before the row appears / goes (the sheet drops its stale height cap first). */
        var beforeChange: (() -> Unit)? = null

        init {
            view.background = Ui.round(ctx, Ui.color(ctx, R.color.cl_surface), 16f, Ui.color(ctx, R.color.cl_line))
            view.gravity = Gravity.CENTER_VERTICAL
            view.minimumHeight = dp(ctx, 52)
            Ui.pad(view, 16, 2, 4, 2)
            val ic = Ui.image(ctx, R.drawable.ic_cl_undo, R.color.cl_muted, 20)
            Ui.quiet(ic)
            view.addView(ic, lp(dp(ctx, 20), dp(ctx, 20)).m(ctx, 0, 0, 12, 0))
            msg.maxLines = 2
            msg.ellipsize = TextUtils.TruncateAt.END
            view.addView(msg, lp(0, WRAP, 1f).m(ctx, 0, 8, 8, 8))
            view.addView(btn, lp(WRAP, WRAP))
            view.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            view.visibility = View.GONE
        }

        fun show(text: CharSequence, timeoutMs: Long, onUndo: () -> Unit, onTimeout: () -> Unit) {
            expire?.let { view.removeCallbacks(it) }
            this.onUndo = onUndo
            view.animate().cancel()
            view.alpha = 1f
            btn.isEnabled = true
            beforeChange?.invoke()
            view.visibility = View.VISIBLE
            msg.text = ""   // always a text change, also for a second file with the same name (another folder)
            msg.text = text // after VISIBLE: the live region announces it
            val r = Runnable { if (view.isAttachedToWindow) onTimeout() }
            expire = r
            view.postDelayed(r, timeoutMs)
            if (!view.isInTouchMode) btn.requestFocus() // keyboard: the removed row's ✕ is gone; Undo is next
        }

        fun hide(animate: Boolean) {
            expire?.let { view.removeCallbacks(it) }
            expire = null
            onUndo = null
            if (view.visibility != View.VISIBLE) return
            btn.isEnabled = false
            if (!animate || Motion.reduced(view)) { view.animate().cancel(); beforeChange?.invoke(); view.visibility = View.GONE; view.alpha = 1f; return }
            view.animate().alpha(0f).setDuration(Motion.FAST).withEndAction {
                if (onUndo == null) { beforeChange?.invoke(); view.visibility = View.GONE } // not shown again meanwhile
                view.alpha = 1f
            }.start()
        }
    }
}

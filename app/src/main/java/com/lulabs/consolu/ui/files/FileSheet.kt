package com.lulabs.consolu.ui.files

import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import com.lulabs.consolu.R
import com.lulabs.consolu.core.sftp.EntryType
import com.lulabs.consolu.core.sftp.RemoteEntry
import com.lulabs.consolu.ui.files.model.FsPath
import com.lulabs.consolu.ui.files.model.Names
import com.lulabs.consolu.ui.files.model.Perms
import com.lulabs.consolu.ui.files.model.SheetTaps
import com.lulabs.consolu.ui.files.model.WsEntryRules
import com.lulabs.consolu.ui.kit.Controls
import com.lulabs.consolu.ui.kit.Haptics
import com.lulabs.consolu.ui.kit.Motion
import com.lulabs.consolu.ui.kit.Sheet
import com.lulabs.consolu.ui.kit.TileGrid
import com.lulabs.consolu.ui.kit.TileRules
import com.lulabs.consolu.ui.kit.Type
import com.lulabs.consolu.ui.kit.Ui
import com.lulabs.consolu.ui.kit.Ui.MATCH
import com.lulabs.consolu.ui.kit.Ui.WRAP
import com.lulabs.consolu.ui.kit.Ui.dp
import com.lulabs.consolu.ui.kit.Ui.lp
import com.lulabs.consolu.ui.kit.Ui.m
import com.lulabs.consolu.ui.files.model.Fmt as FFmt

/*
 * Consolu 0.2 Files (lane files-ui): the file sheet (mock 05). Header (48dp kind tile · name 17/700 · mono
 * "path · size"), four 58dp action tiles (Edit filled, View, Terminal here, Download), then 52dp rows: Rename,
 * Copy path, Share to…, Copy to… / Move to…, Permissions & owner (trailing mono "644 · root"), Delete (err).
 * Edit opens the 0.3 editor (ui/edit/EditorActivity) for text files ≤ 1 MiB.
 */
class FileSheet(private val a: FilesActivity, private val e: RemoteEntry) {
    private val sh = Sheet(a.stage)

    fun show() {
        val ctx = a
        // header
        val head = Ui.hbox(ctx).apply { gravity = Gravity.CENTER_VERTICAL }
        Ui.pad(head, 20, 2, 20, 16)
        head.addView(FilesUi.tile(ctx, e, 48, 15f, R.color.cl_surface), lp(dp(ctx, 48), dp(ctx, 48)).m(ctx, 0, 0, 14, 0))
        val col = Ui.vbox(ctx)
        col.addView(Ui.text(ctx, Names.visible(e.name), Type.Style(17f, 700)).apply { maxLines = 2; isAccessibilityHeading = true }, lp(MATCH, WRAP))
        val sizeText = if (e.type == EntryType.FILE) FilesUi.sep(ctx) + FFmt.size(e.size) else ""
        col.addView(Ui.oneLine(Ui.monoText(ctx, FsPath.tilde(FsPath.parent(e.path), a.conn?.home) + sizeText, 12.5f, R.color.cl_muted)).apply {
            ellipsize = android.text.TextUtils.TruncateAt.START
        }, lp(MATCH, WRAP).m(ctx, 0, 3, 0, 0))
        head.addView(col, lp(0, WRAP, 1f))
        sh.body.addView(head, lp(MATCH, WRAP))
        sh.title(Names.visible(e.name))

        val broken = e.type == EntryType.SYMLINK && e.linkTargetType == null
        if (broken) {
            // fix40 (SEC39-3): the target is server text, shown through Names.visible (the Go-to-target row below opens the raw one)
            sh.body.addView(Ui.text(ctx, a.getString(R.string.fl_link_broken_note, e.linkTarget?.let { Names.visible(it) } ?: "?"), Type.BODY_SM, R.color.cl_err),
                lp(MATCH, WRAP).m(ctx, 20, 0, 20, 12))
        }

        // action tiles
        // 1.0 fix46b (dev-emu N43-1): a TileGrid — four in a row while every label fits whole, else two per row (EN at
        // Text size Largest: 「Term|inal」 / 「Downl|oad」 broke inside the word and 「here」 was cut), tiles in a row equally tall
        val tiles = TileGrid(ctx)
        Ui.pad(tiles, 12, 0, 12, 6)
        // 0.3 (lane editor-host): Edit opens the editor (read-only first, EDITOR_CONTRACT §4); a file it can't open stays
        // faded and a tap says why (too big / not text / broken link).
        val whyNotEdit = com.lulabs.consolu.ui.edit.EditorLauncher.cantEditReason(a, e)
        tiles.add(actionTile(R.drawable.ic_cl_pencil, R.string.fl_act_edit, filled = true, enabled = whyNotEdit == null,
            whyNot = whyNotEdit) {
            com.lulabs.consolu.ui.edit.EditorLauncher.openFromFiles(a, e)
        })
        tiles.add(actionTile(R.drawable.ic_cl_eye, R.string.fl_act_view, enabled = !broken) { a.view(e) })
        tiles.add(actionTile(R.drawable.ic_cl_terminal, R.string.fl_act_terminal) { a.terminalHere(FsPath.parent(e.path)) })
        tiles.add(actionTile(R.drawable.ic_cl_download, R.string.fl_act_download, enabled = !broken) { a.downloadOne(e) })
        sh.body.addView(tiles, lp(MATCH, WRAP))
        sh.body.addView(Ui.divider(ctx, 20, 20), lp(MATCH, dp(ctx, 1)).m(ctx, 0, 8, 0, 6))

        // files10 (1.0, dev-emu-vc34): with files already open in the editor, say plainly that this one joins them as a
        // tab (the 8-tab path wasn't discoverable from Edit alone). Same call as Edit (ed10's N13 contract: the task's
        // editor opens it in a new tab, or shows its tab); shown only for files the editor can open.
        if (whyNotEdit == null && FilesHub.editorTabsOpen() > 0)
            row(R.drawable.ic_cl_pencil, a.getString(R.string.p10f_open_new_tab)) { com.lulabs.consolu.ui.edit.EditorLauncher.openFromFiles(a, e) }

        // 0.5 files05 (WORKSPACE_CONTRACT §5 Files): Follow log for files under /var/log and *.log / *.out / *.err (not
        // compressed or binary logs; WsEntryRules.followable, JVM-tested). Sudo only after a refused open (W-3).
        if (WsEntryRules.followable(e)) row(R.drawable.ic_cl_activity, a.getString(R.string.p5f_follow_log)) { a.followLog(e) }
        if (e.type == EntryType.SYMLINK && e.linkTarget != null) row(R.drawable.ic_fl_link, a.getString(R.string.fl_act_link_target), trail = null) {
            val t = FsPath.normalize(e.linkTarget, FsPath.parent(e.path))
            a.go(FsPath.parent(t), highlight = t, jump = true)
        }
        row(R.drawable.ic_cl_rename, a.getString(R.string.fl_act_rename)) { a.renameDialog(e) }
        row(R.drawable.ic_fl_copypath, a.getString(R.string.fl_act_copy_path)) { a.copyPath(e.path) }
        if (!broken) row(R.drawable.ic_cl_share, a.getString(R.string.fl_act_share)) { a.share(e) }
        row(R.drawable.ic_cl_copy, a.getString(R.string.fl_act_copy_to)) { a.startPick(false, listOf(e)) }
        row(R.drawable.ic_fl_move, a.getString(R.string.fl_act_move_to)) { a.startPick(true, listOf(e)) }
        val owner = Names.visible(FFmt.owner(e.ownerName, e.uid)) // fix40 (SEC39-3): server text, display only
        row(R.drawable.ic_fl_perms, a.getString(R.string.fl_act_props), trail = Perms.octal(e.permissions) + FilesUi.sep(ctx) + owner) {
            PropsSheet(a, listOf(e)).show()
        }
        row(R.drawable.ic_cl_trash, a.getString(R.string.fl_act_delete), destructive = true) { a.confirmDelete(listOf(e)) }
        sh.body.addView(Ui.space(ctx, 0, 10))
        sh.onDismiss = {
            val f = pending; pending = null
            if (f != null && !a.isFinishing && !a.isDestroyed) f()
        }
        sh.show()
    }

    /** files10 (dev-emu-vc35 N4): the chosen action, run once the sheet is off the stage. */
    private var pending: (() -> Unit)? = null

    /**
     * files10 (dev-emu-vc35 N4, 「Follow log」's first tap closed the sheet without opening the viewer, 2 of 3): an action
     * never runs while the sheet animates — a tap during the enter animation (Motion.EMPH, the tail of the tap that opened
     * it) is ignored, and the chosen action runs from onDismiss, after the exit, so whatever it opens (a snack, a dialog,
     * the log viewer) lands on a settled stage. One action per sheet.
     */
    private fun choose(f: () -> Unit) {
        if (!SheetTaps.accept(android.os.SystemClock.uptimeMillis(), sh.openedAt, Motion.EMPH, Motion.reduced(sh), pending != null, sh.isShowing)) return
        pending = f
        sh.dismiss()
    }

    /** A tile and its label (TileGrid sizes the grid from the label). */
    private fun actionTile(icon: Int, label: Int, filled: Boolean = false, enabled: Boolean = true, badge: String? = null,
                           whyNot: String? = null, f: () -> Unit): Pair<View, TextView> {
        val ctx = a
        val box = Ui.vbox(ctx).apply { gravity = Gravity.CENTER_HORIZONTAL }
        Ui.pad(box, 2, 4, 2, 6)
        // fix11 N3 (mock 05): only the primary tile is accented; the others sit on surface2 with text-coloured icons,
        // so the eye goes to the one primary action.
        val fg = if (filled) R.color.cl_on_accent else R.color.cl_text
        val bg = if (filled) Ui.color(ctx, R.color.cl_accent) else FilesUi.tileBg(ctx, R.color.cl_surface2, R.color.cl_surface)
        val t = android.widget.FrameLayout(ctx)
        t.background = Ui.round(ctx, bg, 20f)
        t.addView(Ui.image(ctx, icon, fg, 24), Ui.flp(dp(ctx, 24), dp(ctx, 24), Gravity.CENTER))
        box.addView(t, lp(dp(ctx, 58), dp(ctx, 58)))
        // fix46b (N43-1): up to TileRules.MAX_LINES lines; TileGrid picks the columns so the label is whole in them
        val labelV = Ui.text(ctx, a.getString(label), Type.Style(12.5f, 600)).apply {
            gravity = Gravity.CENTER; maxLines = TileRules.MAX_LINES; ellipsize = android.text.TextUtils.TruncateAt.END
        }
        box.addView(labelV, lp(MATCH, WRAP).m(ctx, 0, 7, 0, 0))
        if (badge != null) box.addView(Controls.badge(ctx, badge, Controls.Tone.TAG), lp(WRAP, WRAP).m(ctx, 0, 4, 0, 0))
        box.background = Ui.ripple(ctx, null, 18f, true)
        box.isClickable = true; box.isFocusable = true
        box.contentDescription = if (badge != null) FilesUi.join(ctx, a.getString(label), badge) else a.getString(label)
        box.alpha = if (enabled) 1f else 0.38f
        // fix10 S6: a faded tile is announced as unavailable (it still answers a tap with the reject haptic).
        box.stateDescription = if (enabled) null else a.getString(R.string.fl_unavailable)
        box.setOnClickListener { if (enabled) { Haptics.tap(it); choose(f) } else { Haptics.reject(it); whyNot?.let { w -> a.stage.snack(w) } } }
        return box to labelV
    }

    private fun row(icon: Int, label: String, trail: String? = null, destructive: Boolean = false, f: () -> Unit) {
        val ctx = a
        val r = Ui.hbox(ctx).apply { gravity = Gravity.CENTER_VERTICAL }
        Ui.pad(r, 22, 0, 20, 0)
        r.minimumHeight = dp(ctx, 52)
        val c = if (destructive) R.color.cl_err else R.color.cl_muted
        r.addView(Ui.image(ctx, icon, c, 22), lp(dp(ctx, 22), dp(ctx, 22)))
        r.addView(Ui.text(ctx, label, Type.Style(15f, 400), if (destructive) R.color.cl_err else R.color.cl_text).apply { maxLines = 2 },
            lp(0, WRAP, 1f).m(ctx, 18, 0, 8, 0))
        if (trail != null) r.addView(Ui.oneLine(Ui.monoText(ctx, trail, 12.5f, R.color.cl_muted)), lp(WRAP, WRAP))
        r.contentDescription = if (trail != null) FilesUi.join(ctx, label, trail) else label
        Ui.clickable(r, 0f, neutral = true) { choose(f) }
        sh.body.addView(r, LinearLayout.LayoutParams(MATCH, WRAP))
    }
}

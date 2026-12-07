package com.lulabs.consolu.ui.files

import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import com.lulabs.consolu.R
import com.lulabs.consolu.core.sftp.TransferKind
import com.lulabs.consolu.core.sftp.TransferState
import com.lulabs.consolu.core.sftp.TransferStatus
import com.lulabs.consolu.ui.files.model.DoneLine
import com.lulabs.consolu.ui.files.model.FsPath
import com.lulabs.consolu.ui.files.model.SavedOpen
import com.lulabs.consolu.ui.kit.Controls
import com.lulabs.consolu.ui.kit.Haptics
import com.lulabs.consolu.ui.kit.Sheet
import com.lulabs.consolu.ui.kit.Type
import com.lulabs.consolu.ui.kit.Ui
import com.lulabs.consolu.ui.kit.Ui.MATCH
import com.lulabs.consolu.ui.kit.Ui.WRAP
import com.lulabs.consolu.ui.kit.Ui.dp
import com.lulabs.consolu.ui.kit.Ui.lp
import com.lulabs.consolu.ui.kit.Ui.m
import com.lulabs.consolu.ui.files.model.Fmt as FFmt
import com.lulabs.consolu.ui.common.Fmt

/*
 * Consolu 0.2 Files (lane files-ui): the Transfers sheet. One row per job of this session (root jobs included):
 * kind tile · label · "to ~/conf" · 4dp progress · "1.2 MB of 4 MB · 3.1 MB/s · 12 s left" · cancel / retry.
 * Live: re-renders on every queue update (≤ ~4/s, the queue throttles progress events).
 */
class TransfersSheet(private val a: FilesActivity, private val sessionId: String) {
    private val sh = Sheet(a.stage)
    private val listBox = Ui.vbox(a)
    private val rows = HashMap<String, Row>()
    private var unobserve: (() -> Unit)? = null
    private lateinit var clear: TextView
    private val empty = Ui.text(a, a.getString(R.string.fl_tr_empty), Type.BODY_SM, R.color.cl_muted)

    fun show() {
        val head = sh.header(a.getString(R.string.fl_tr_title), null, null)
        clear = Controls.textButton(a, a.getString(R.string.fl_tr_clear), R.color.cl_accent_text, Type.BUTTON_SM) {
            // fix11 N10: clear only this session's finished jobs (+ its root queue); the snack counts exactly what went.
            val before = FilesHub.transfers.clearFinished(sessionId)
            if (before > 0) a.stage.snack(Fmt.plural(a, R.plurals.fl_tr_removed, before, before))
        }
        // 1.0 fix46 (review-ux-vc43 UX43-1): 「Clear finished」 is the header's stackable action — at large text, when
        // 「Transfers」 wouldn't fit whole beside it (「Trans / fers」 at Largest EN), it goes on its own line under the title.
        head.stackable(clear)
        sh.body.addView(empty, lp(MATCH, WRAP).m(a, 20, 4, 20, 16))
        sh.body.addView(listBox, lp(MATCH, WRAP))
        sh.body.addView(Ui.space(a, 0, 12))
        unobserve = FilesHub.observeTransfers { render(it) }
        sh.onDismiss = { unobserve?.invoke(); unobserve = null }
        sh.show()
    }

    private fun mine(t: TransferState) = FilesHub.baseId(t.sessionId) == sessionId

    private fun render(all: List<TransferState>) {
        val list = all.filter { mine(it) }.sortedWith(compareBy<TransferState>({ !it.isActive }, { -(it.startedAtMs ?: Long.MAX_VALUE) }))
        empty.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
        clear.visibility = if (list.any { !it.isActive }) View.VISIBLE else View.GONE
        val ids = list.map { it.id }.toSet()
        for (gone in rows.keys - ids) { rows.remove(gone)?.let { listBox.removeView(it) } }
        list.forEachIndexed { i, t ->
            val r = rows.getOrPut(t.id) { Row().also { listBox.addView(it, i.coerceAtMost(listBox.childCount), lp(MATCH, WRAP)) } }
            if (listBox.indexOfChild(r) != i) { listBox.removeView(r); listBox.addView(r, i.coerceAtMost(listBox.childCount), lp(MATCH, WRAP)) }
            r.bind(t)
        }
    }

    private inner class Row : LinearLayout(a) {
        private val tile = android.widget.FrameLayout(a)
        private val icon = Ui.image(a, R.drawable.ic_cl_download, R.color.cl_accent_text, 20)
        private val title = Ui.oneLine(Ui.text(a, "", Type.Style(14.5f, 600))).apply { ellipsize = android.text.TextUtils.TruncateAt.MIDDLE }
        private val dest = Ui.oneLine(Ui.monoText(a, "", 12f, R.color.cl_muted)).apply { ellipsize = android.text.TextUtils.TruncateAt.MIDDLE } // RC12-E02: keep the verb (start) and the folder name (end)
        private val bar = FlProgress(a)
        private val status = Ui.text(a, "", Type.CAPTION, R.color.cl_muted).apply { maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END } // RC12-E02: the finish time must not be cut at 360 dp
        private val action = Controls.iconButton(a, R.drawable.ic_cl_x, "", R.color.cl_muted) { }
        private var t: TransferState? = null

        init {
            orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            Ui.pad(this, 18, 8, 6, 8)
            tile.addView(icon, Ui.flp(dp(a, 20), dp(a, 20), Gravity.CENTER))
            addView(tile, lp(dp(a, 40), dp(a, 40)).m(a, 0, 0, 12, 0))
            val c = Ui.vbox(a)
            c.addView(title, lp(MATCH, WRAP))
            c.addView(dest, lp(MATCH, WRAP).m(a, 0, 2, 0, 0))
            c.addView(bar, lp(MATCH, dp(a, 4)).m(a, 0, 7, 0, 5))
            c.addView(status, lp(MATCH, WRAP))
            addView(c, lp(0, WRAP, 1f))
            addView(action, lp(dp(a, 48), dp(a, 48)).m(a, 4, 0, 0, 0))
            action.setOnClickListener {
                val s = t ?: return@setOnClickListener
                Haptics.tap(it)
                if (s.isActive) FilesHub.transfers.cancel(s.id)
                else if (s.status == TransferStatus.FAILED || s.status == TransferStatus.CANCELLED) FilesHub.transfers.retry(s.id)
                else if (SavedOpen.canOpen(s, SavedDocs.of(s.id) != null)) a.openSaved(s.id) // fix11 N11
            }
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_NONE
        }

        fun bind(s: TransferState) {
            t = s
            val ctx = a
            val failed = s.status == TransferStatus.FAILED
            val (fg, bg) = when {
                failed -> R.color.cl_err to R.color.cl_err_soft
                s.status == TransferStatus.DONE -> R.color.cl_ok to R.color.cl_ok_soft
                s.kind == TransferKind.DELETE -> R.color.cl_muted to R.color.cl_surface2
                else -> R.color.cl_accent_text to R.color.cl_accent_soft
            }
            tile.background = Ui.round(ctx, FilesUi.tileBg(ctx, bg, R.color.cl_surface), 12f)
            icon.setImageDrawable(Ui.icon(ctx, when (s.kind) {
                TransferKind.DOWNLOAD -> R.drawable.ic_cl_download
                TransferKind.UPLOAD -> R.drawable.ic_cl_upload
                TransferKind.COPY -> R.drawable.ic_cl_copy
                TransferKind.MOVE -> R.drawable.ic_fl_move
                TransferKind.DELETE -> R.drawable.ic_cl_trash
            }, fg))
            val kindLabel = a.getString(when (s.kind) {
                TransferKind.DOWNLOAD -> R.string.fl_tr_download; TransferKind.UPLOAD -> R.string.fl_tr_upload
                TransferKind.COPY -> R.string.fl_tr_copy; TransferKind.MOVE -> R.string.fl_tr_move; TransferKind.DELETE -> R.string.fl_tr_delete
            })
            title.text = com.lulabs.consolu.ui.files.model.Names.visible(s.label) // fix10 NIT-2-01
            val home = a.conn?.home
            dest.text = kindLabel + FilesUi.sep(ctx) + when (s.kind) {
                TransferKind.DOWNLOAD -> a.getString(R.string.fl_tr_to_phone)
                TransferKind.DELETE -> FsPath.tilde(FsPath.parent(s.remotePath), home)
                else -> a.getString(R.string.fl_tr_to, FsPath.tilde(FsPath.parent(s.finalPath ?: s.remotePath), home))
            }
            val frac = if (s.totalBytes > 0) (s.doneBytes.toDouble() / s.totalBytes).toFloat() else null
            bar.visibility = if (s.isActive) View.VISIBLE else View.GONE
            bar.fraction = if (s.status == TransferStatus.RUNNING) (frac ?: 0f) else frac
            status.setTextColor(Ui.color(ctx, if (failed) R.color.cl_err else R.color.cl_muted))
            status.text = statusText(s)
            val openable = SavedOpen.canOpen(s, SavedDocs.of(s.id) != null) // fix11 N11: finished single-file download
            val label = when {
                s.isActive -> a.getString(R.string.fl_tr_cancel, com.lulabs.consolu.ui.files.model.Names.visible(s.label))
                failed || s.status == TransferStatus.CANCELLED -> a.getString(R.string.fl_tr_retry, com.lulabs.consolu.ui.files.model.Names.visible(s.label))
                openable -> a.getString(R.string.fl_tr_open_a11y, com.lulabs.consolu.ui.files.model.Names.visible(s.label))
                else -> null
            }
            action.visibility = if (label != null) View.VISIBLE else View.INVISIBLE
            action.setImageDrawable(Ui.icon(ctx, when {
                s.isActive -> R.drawable.ic_cl_x
                openable -> R.drawable.ic_cl_external
                else -> R.drawable.ic_cl_refresh
            }, when { failed -> R.color.cl_err; openable -> R.color.cl_accent_text; else -> R.color.cl_muted }))
            action.contentDescription = label
            action.tooltipText = label
            contentDescription = FilesUi.join(ctx, com.lulabs.consolu.ui.files.model.Names.visible(s.label), dest.text, status.text) // files10: cl_a11y_join
        }

        private fun statusText(s: TransferState): String {
            val sep = FilesUi.sep(a)
            return when (s.status) {
                TransferStatus.QUEUED -> a.getString(R.string.fl_tr_queued)
                TransferStatus.WAITING_FOR_CONNECTION -> a.getString(R.string.fl_tr_waiting)
                TransferStatus.RUNNING -> {
                    if (s.kind == TransferKind.DELETE) return a.getString(R.string.fl_tr_delete) + "…"
                    val sb = StringBuilder()
                    sb.append(if (s.totalBytes > 0) a.getString(R.string.fl_tr_progress, FFmt.size(s.doneBytes), FFmt.size(s.totalBytes)) else FFmt.size(s.doneBytes))
                    val m = FilesHub.speed(s.id)
                    val bps = m?.bytesPerSec()
                    if (m != null && bps != null && bps > 0) {
                        sb.append(sep).append(a.getString(R.string.fl_tr_speed, FFmt.size(bps)))
                        val eta = if (s.totalBytes > 0) m.etaSec(s.totalBytes, s.doneBytes) else null
                        if (eta != null) {
                            val e = FFmt.eta(eta)
                            sb.append(sep).append(when {
                                e.hours > 0 -> a.getString(R.string.fl_tr_eta_hm, e.hours.toInt(), e.minutes.toInt())
                                e.minutes > 0 -> a.getString(R.string.fl_tr_eta_m, e.minutes.toInt())
                                else -> a.getString(R.string.fl_tr_eta_s, e.seconds.toInt())
                            })
                        }
                    }
                    sb.toString()
                }
                TransferStatus.DONE -> {
                    // fix10b RC9-E24: 「Done · 100 MB · 37 s · avg 2.7 MB/s · 2:36 AM」 (size / time / speed when known).
                    // fix12-ui RC10-E02: a Move (server-side rename) reads 「Moved · 9:06 AM」, never 「Done · 0 B」.
                    val p = DoneLine.parts(s)
                    val sb = StringBuilder(a.getString(if (p.moved) R.string.fl_tr_moved else R.string.fl_tr_done))
                    p.size?.let { sb.append(sep).append(it) }
                    p.tookSec?.let { sec ->
                        val t = DoneLine.took(sec)
                        sb.append(sep).append(when {
                            t.hours > 0 -> a.getString(R.string.fl_tr_took_hm, t.hours.toInt(), t.minutes.toInt())
                            t.minutes > 0 -> a.getString(R.string.fl_tr_took_ms, t.minutes.toInt(), t.seconds.toInt())
                            else -> a.getString(R.string.fl_tr_took_s, t.seconds.toInt())
                        })
                    }
                    p.avgBytesPerSec?.let { sb.append(sep).append(a.getString(R.string.fl_tr_avg, FFmt.size(it))) }
                    s.finishedAtMs?.let { at -> sb.append(sep).append(com.lulabs.consolu.ui.common.Fmt.time(a, at)) /* 1.2.13 fix69 */ }
                    sb.toString()
                }
                TransferStatus.FAILED -> a.getString(R.string.fl_tr_failed, FilesUi.errText(a, s.error, s.message))
                TransferStatus.CANCELLED -> a.getString(R.string.fl_tr_cancelled)
                TransferStatus.SKIPPED -> a.getString(R.string.fl_tr_skipped)
            }
        }
    }
}

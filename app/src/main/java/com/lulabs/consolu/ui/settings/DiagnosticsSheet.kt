package com.lulabs.consolu.ui.settings

import android.os.Build
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.text.TextUtils
import com.lulabs.consolu.R
import com.lulabs.consolu.service.DropLog
import com.lulabs.consolu.service.DropRecord
import com.lulabs.consolu.service.SessionManager
import com.lulabs.consolu.ui.common.BaseActivity
import com.lulabs.consolu.ui.common.Fmt
import com.lulabs.consolu.ui.kit.Controls
import com.lulabs.consolu.ui.kit.Sheet
import com.lulabs.consolu.ui.kit.Type
import com.lulabs.consolu.ui.kit.Ui
import com.lulabs.consolu.ui.kit.Ui.MATCH
import com.lulabs.consolu.ui.kit.Ui.WRAP
import com.lulabs.consolu.ui.kit.Ui.lp
import com.lulabs.consolu.ui.kit.Ui.m
import com.lulabs.consolu.ui.port.Backend
import com.lulabs.consolu.ui.vault.VaultUi

/**
 * Settings → About → Diagnostics (lane polish03; conn03 REQUEST b). Lists the drop records SessionRegistry keeps
 * ([DropLog]: the newest 20 of every host, in an app-private file, kept across restarts), newest first: the saved host's
 * display name + how long ago, then the record's own `line()` in a selectable mono box. Copy all puts every record on
 * the clipboard (only on that tap; nothing is sent anywhere). The records were scrubbed when they were made (no host
 * address, user, path, token, terminal or file content); this sheet adds only the host label from the host list
 * ("Host not in your list" for a removed or quick-connect host). Empty state when nothing has dropped yet.
 */
class DiagnosticsSheet(private val act: BaseActivity, private val versionName: String) {
    private val sheet = Sheet(act.stage)

    fun show() {
        val records: List<DropRecord> = try {
            SessionManager.get(act).registry.dropLog.records().asReversed()
        } catch (_: RuntimeException) { emptyList() }
        val hosts = Backend.stores(act).hosts
        val labels = records.map { r -> hosts.get(r.hostId)?.displayName ?: act.getString(R.string.p3_diag_unknown_host) }
        val sub = if (records.isEmpty()) act.getString(R.string.p3_diag_sheet_sub_empty, DropLog.CAPACITY)
            // 1.2.14 (C47-B, test phone copy NIT): the header names the cap ("Up to 20 recent connection drops…" / 「最多顯示…20 次」);
            // the list itself shows how many there are. It used to say "20 recent connection drops" with 2 rows on screen.
            else Fmt.plural(act, R.plurals.p3_diag_sheet_sub, DropLog.CAPACITY, DropLog.CAPACITY)
        sheet.header(act.getString(R.string.p3_diag_title), sub,
            Controls.tile(act, R.drawable.ic_cl_history, R.color.cl_accent_text, R.color.cl_accent_soft, 52, 16f, 26))
        if (records.isEmpty()) empty()
        else {
            val now = System.currentTimeMillis()
            records.forEachIndexed { i, r -> sheet.body.addView(item(labels[i], r, now), lp(MATCH, WRAP)) }
            val head = act.getString(R.string.p3_diag_copy_header, versionName, Build.VERSION.RELEASE ?: "?", records.size)
            val text = head + "\n\n" + records.indices.joinToString("\n\n") { i -> labels[i] + "\n" + records[i].line() }
            val copy = Controls.primary(act, act.getString(R.string.p3_diag_copy_all), R.drawable.ic_cl_copy) { v ->
                VaultUi.copy(act, act.stage, act.getString(R.string.p3_diag_clip), text, v)
            }
            sheet.footer.addView(copy, lp(MATCH, WRAP).m(act, 20, 8, 20, 12))
        }
        sheet.show()
    }

    /** One record: host label + "4 min ago" on one line, the record's line in a mono box under it. */
    private fun item(label: String, r: DropRecord, now: Long): View {
        val b = Ui.vbox(act)
        Ui.pad(b, 20, 8, 20, 8)
        val top = Ui.hbox(act).apply { gravity = Gravity.CENTER_VERTICAL }
        top.addView(Ui.text(act, label, Type.ROW_TITLE).apply {
            maxLines = 1; ellipsize = TextUtils.TruncateAt.END
            isAccessibilityHeading = true
        }, lp(0, WRAP, 1f))
        val ago = act.getString(R.string.p3_diag_ago, Fmt.span(act, (now - r.atMs).coerceAtLeast(0)))
        top.addView(Ui.text(act, ago, Type.CAPTION, R.color.cl_muted), lp(WRAP, WRAP).m(act, 10, 0, 0, 0))
        b.addView(top, lp(MATCH, WRAP))
        b.addView(VaultUi.monoBox(act, r.line(), 12f, selectable = true), lp(MATCH, WRAP).m(act, 0, 6, 0, 0))
        return b
    }

    private fun empty() {
        val e = Ui.vbox(act).apply { gravity = Gravity.CENTER_HORIZONTAL }
        Ui.pad(e, 24, 8, 24, 24)
        e.addView(Controls.tile(act, R.drawable.ic_cl_check, R.color.cl_ok, R.color.cl_ok_soft, 52, 16f, 26),
            LinearLayout.LayoutParams(Ui.dp(act, 52), Ui.dp(act, 52)))
        e.addView(Ui.text(act, act.getString(R.string.p3_diag_empty_title), Type.CARD_TITLE).apply {
            gravity = Gravity.CENTER_HORIZONTAL
        }, lp(MATCH, WRAP).m(act, 0, 12, 0, 0))
        e.addView(Ui.text(act, act.getString(R.string.p3_diag_empty_body), Type.BODY_SM, R.color.cl_muted).apply {
            gravity = Gravity.CENTER_HORIZONTAL; setLineSpacing(0f, 1.2f)
        }, lp(MATCH, WRAP).m(act, 0, 4, 0, 0))
        e.isFocusable = true
        e.contentDescription = act.getString(R.string.p3_diag_empty_title) + act.getString(R.string.cl_a11y_join) +
            act.getString(R.string.p3_diag_empty_body)
        for (i in 0 until e.childCount) Ui.quiet(e.getChildAt(i))
        sheet.body.addView(e, lp(MATCH, WRAP))
    }
}

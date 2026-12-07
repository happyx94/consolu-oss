package com.lulabs.consolu.ui.settings

import android.os.Build
import android.view.Gravity
import android.view.View
import android.widget.TextView
import com.lulabs.consolu.R
import com.lulabs.consolu.core.ssh.SshSelfTest
import com.lulabs.consolu.ui.common.BaseActivity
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
import com.lulabs.consolu.ui.kit.spinner
import com.lulabs.consolu.ui.vault.VaultUi

/**
 * Settings → About → "Connection self-test" (lane ui-wire). Runs lane net's [SshSelfTest] on THIS phone's runtime, off the
 * main thread: every KEX / cipher / MAC / signature / keygen Consolu offers is instantiated locally (no network, the two
 * generated test key pairs are disposed by net). Shows one row per algorithm (OK / Failed badge on a surface card, the
 * failure's exception text under it) and a Copy button. The copied report = `SshSelfTest.report()`'s summary line,
 * one line per algorithm, then the app build "0.1.0 (2)", Android version and device model — algorithm names, OK/FAIL
 * and exception messages only, never a key, token or host.
 */
class SelfTestSheet(private val act: BaseActivity, private val versionName: String) {
    private val sheet = Sheet(act.stage)
    private val status: TextView = Ui.text(act, null, Type.BODY_SM, R.color.cl_muted).apply {
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        // 1.1 fix47 (N44-3): pinned in the footer, so a long error line can't push the buttons off: 3 lines on screen, the
        // whole text for TalkBack (an ellipsis is display only).
        maxLines = 3; ellipsize = android.text.TextUtils.TruncateAt.END
    }
    private val results = Ui.vbox(act)
    private lateinit var copyBtn: TextView
    private lateinit var againBtn: TextView
    @Volatile private var open = true
    private var running = false
    private var report: String? = null

    init {
        sheet.header(act.getString(R.string.cl_selftest_title), act.getString(R.string.cl_selftest_body),
            Controls.tile(act, R.drawable.ic_cl_shieldcheck, R.color.cl_accent_text, R.color.cl_accent_soft, 52, 16f, 26))
        // 1.1 fix47 (N44-3): the result line is PINNED in the footer, above the buttons — not at the end of the scrolling
        // header block, where at zh Largest 360 it sat exactly at the scroll area's bottom edge and, when the sheet opened
        // shorter, only 6 px of 「32 項全部正常」 showed above the footer.
        val st = Ui.hbox(act).apply { gravity = Gravity.CENTER_VERTICAL; minimumHeight = dp(act, 48) }
        st.addView(status, lp(0, WRAP, 1f))
        sheet.footer.addView(st, lp(MATCH, WRAP).m(act, 22, 4, 22, 0))
        sheet.body.addView(results, lp(MATCH, WRAP))
        // 1.0 fix46b (item 10): a PairRow — stacked at large text when 「Test again」 / 「Copy report」 would break inside a word
        val btns = com.lulabs.consolu.ui.kit.PairRow(act)
        againBtn = Controls.ghost(act, act.getString(R.string.cl_test_again), R.drawable.ic_cl_refresh) { start() }
        copyBtn = Controls.primary(act, act.getString(R.string.cl_selftest_copy), R.drawable.ic_cl_copy) { v ->
            report?.let { VaultUi.copy(act, act.stage, act.getString(R.string.cl_selftest_title), it, v) }
        }
        btns.addView(againBtn, lp(0, WRAP, 1f))
        btns.addView(copyBtn, lp(0, WRAP, 1f).m(act, 10, 0, 0, 0))
        sheet.footer.addView(btns, lp(MATCH, WRAP).m(act, 20, 4, 20, 12))
        sheet.onDismiss = { open = false }
    }

    fun show() { sheet.show(); start() }

    private fun start() {
        if (running) return
        running = true
        report = null
        setEnabled(copyBtn, false); setEnabled(againBtn, false)
        results.removeAllViews()
        val busy = Ui.hbox(act).apply { gravity = Gravity.CENTER_VERTICAL; Ui.pad(this, 22, 12, 22, 12) }
        busy.addView(spinner(act, 18), lp(dp(act, 18), dp(act, 18)))
        results.addView(busy, lp(MATCH, WRAP))
        status.text = act.getString(R.string.cl_test_running)
        status.setTextColor(Ui.color(act, R.color.cl_muted))
        val t = Thread(Runnable {
            var rows: List<SshSelfTest.Result>? = null
            var netReport: String? = null
            var error: String? = null
            try {
                rows = SshSelfTest.run()
                netReport = SshSelfTest.report()
            } catch (e: Throwable) {
                error = e.javaClass.simpleName + (e.message?.let { ": $it" } ?: "")
            }
            act.runOnUiThread {
                running = false
                if (!open || act.isFinishing || act.isDestroyed) return@runOnUiThread
                val r = rows; val n = netReport
                if (r == null || n == null) showError(error ?: "") else showRows(r, n)
            }
        }, "consolu-selftest")
        t.isDaemon = true
        t.start()
    }

    private fun showError(msg: String) {
        results.removeAllViews()
        status.text = act.getString(R.string.cl_selftest_error, msg)
        status.setTextColor(Ui.color(act, R.color.cl_err))
        setEnabled(againBtn, true)
        Haptics.reject(status)
    }

    private fun showRows(rows: List<SshSelfTest.Result>, netReport: String) {
        results.removeAllViews()
        val failed = rows.count { !it.ok }
        status.text = if (failed == 0) act.getString(R.string.cl_selftest_all_ok, rows.size)
            else act.getString(R.string.cl_selftest_some_failed, failed, rows.size)
        status.setTextColor(Ui.color(act, if (failed == 0) R.color.cl_ok else R.color.cl_err))
        // Group by kind in net's order (kex, cipher, mac, signature, keygen; "session" only if JSch itself failed).
        val kinds = LinkedHashMap<String, MutableList<SshSelfTest.Result>>()
        for (r in rows) kinds.getOrPut(r.kind) { ArrayList() }.add(r)
        for ((kind, list) in kinds) {
            results.addView(Controls.section(act, kindLabel(kind)), lp(MATCH, WRAP))
            val card = Controls.card(act)
            list.forEachIndexed { i, r ->
                if (i > 0) card.addView(Ui.divider(act, 16, 0))
                card.addView(row(r), lp(MATCH, WRAP))
            }
            results.addView(card, Controls.cardLp(act, 0, 6))
        }
        report = buildReport(rows, netReport)
        setEnabled(copyBtn, true); setEnabled(againBtn, true)
        if (failed == 0) Haptics.confirm(status) else Haptics.reject(status)
    }

    private fun row(r: SshSelfTest.Result): View {
        val row = Ui.hbox(act).apply { gravity = Gravity.CENTER_VERTICAL; minimumHeight = dp(act, 48) }
        Ui.pad(row, 16, 8, 12, 8)
        val col = Ui.vbox(act)
        // NIT-07: under its "Key generation" section the row reads "ed25519", not "keygen ed25519".
        val shown = r.name.removePrefix(r.kind + " ").ifBlank { r.name }
        col.addView(Ui.monoText(act, shown, 13f, R.color.cl_text).apply { setTextIsSelectable(false) }, lp(MATCH, WRAP))
        if (!r.ok && !r.detail.isNullOrBlank()) {
            col.addView(Ui.text(act, r.detail, Type.CAPTION, R.color.cl_muted).apply { maxLines = 3; ellipsize = android.text.TextUtils.TruncateAt.END; setLineSpacing(0f, 1.15f) }, // 1.0 P-1: full text in the row label
                lp(MATCH, WRAP).m(act, 0, 2, 0, 0))
        }
        row.addView(col, lp(0, WRAP, 1f))
        val state = act.getString(if (r.ok) R.string.cl_selftest_ok else R.string.cl_selftest_fail)
        row.addView(Controls.badge(act, state, if (r.ok) Controls.Tone.OK else Controls.Tone.ERR,
            if (r.ok) R.drawable.ic_cl_check_b else R.drawable.ic_cl_x_b), lp(WRAP, WRAP).m(act, 10, 0, 0, 0))
        row.isFocusable = true
        row.contentDescription = SettingsText.a11y(act.getString(R.string.cl_a11y_join),
            listOf(shown, state, r.detail?.takeIf { !r.ok && it.isNotBlank() }))
        Ui.quiet(col)
        return row
    }

    private fun kindLabel(kind: String): String = act.getString(when (kind) {
        "kex" -> R.string.cl_selftest_kind_kex
        "cipher" -> R.string.cl_selftest_kind_cipher
        "mac" -> R.string.cl_selftest_kind_mac
        "signature" -> R.string.cl_selftest_kind_sig
        "keygen" -> R.string.cl_selftest_kind_keygen
        else -> R.string.cl_selftest_kind_other
    })

    /**
     * Plain-text diagnostic (not localized, like net's report): net's summary line, then every row once, then the app
     * build, Android version and device model. ux-fix NIT-07: net's trailing "all OK" line and its failure lines are not
     * repeated (the rows carry them, with details), and a name that already starts with its kind ("keygen ed25519")
     * isn't prefixed twice.
     */
    private fun buildReport(rows: List<SshSelfTest.Result>, netReport: String): String {
        val sb = StringBuilder(netReport.lineSequence().firstOrNull { it.isNotBlank() }?.trim() ?: "SSH self-test").append('\n')
        for (r in rows) sb.append(reportLine(r)).append('\n')
        sb.append("Consolu ").append(versionName).append(" · Android ").append(Build.VERSION.RELEASE)
            .append(" (API ").append(Build.VERSION.SDK_INT).append(") · ")
            .append(deviceModel()).append('\n')
        return sb.toString()
    }

    private fun reportLine(r: SshSelfTest.Result): String {
        val name = if (r.name.startsWith(r.kind + " ") || r.name == r.kind) r.name else r.kind + " " + r.name
        val detail = if (!r.ok && !r.detail.isNullOrBlank()) ": " + r.detail else ""
        return (if (r.ok) "OK   " else "FAIL ") + name + detail
    }

    /** "Google Pixel 8": manufacturer + model (hardware, not personal), manufacturer once if the model repeats it. */
    private fun deviceModel(): String {
        val m = Build.MODEL.orEmpty().trim(); val b = Build.MANUFACTURER.orEmpty().trim()
        return when {
            m.isEmpty() -> b.ifEmpty { "unknown device" }
            b.isEmpty() || m.startsWith(b, ignoreCase = true) -> m
            else -> "${b.replaceFirstChar { it.uppercase() }} $m"
        }
    }

    private fun setEnabled(v: View, on: Boolean) { v.isEnabled = on; v.alpha = if (on) 1f else 0.38f }

}

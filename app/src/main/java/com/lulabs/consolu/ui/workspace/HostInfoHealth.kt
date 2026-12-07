package com.lulabs.consolu.ui.workspace

import android.content.Context
import android.graphics.Rect
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.LinearLayout
import com.lulabs.consolu.R
import com.lulabs.consolu.service.ConnHealth
import com.lulabs.consolu.service.DropRecord
import com.lulabs.consolu.ui.common.BaseActivity
import com.lulabs.consolu.ui.kit.Controls
import com.lulabs.consolu.ui.kit.Haptics
import com.lulabs.consolu.ui.kit.Motion
import com.lulabs.consolu.ui.kit.Type
import com.lulabs.consolu.ui.kit.Ui
import com.lulabs.consolu.ui.kit.Ui.MATCH
import com.lulabs.consolu.ui.kit.Ui.WRAP
import com.lulabs.consolu.ui.kit.Ui.dp
import com.lulabs.consolu.ui.kit.Ui.lp
import com.lulabs.consolu.ui.kit.Ui.m
import com.lulabs.consolu.ui.vault.VaultUi
import com.lulabs.consolu.ui.common.Fmt

/**
 * 0.3 lane polish03 (UX N15): the workspace Host info sheet's connection health.
 *  - [row]: "Connection health" in plain words — a coloured status (dot + word: Healthy / Slow to respond / Server not
 *    responding / Connected), the last reply and Access round trip, then this session's drops and Android freezes.
 *  - [diagnostics]: a collapsed "Diagnostics" expander with the raw SessionManager.health() line (conn-fix U3 / fix12) and
 *    this host's last drop records (conn03, RC12-X03), both in selectable mono boxes, plus Copy. Collapsed every time
 *    the sheet opens. Counters, timings and network/app state only — no host address, user, key, token or content.
 * The workspace forces the night kit palette (BaseActivity), so every colour here is a measured WSN pair (polish03.md).
 */
object HostInfoHealth {
    /** Android words for [ConnHealth.plain] (values/p3_strings.xml + the shared cl_secs / cl_dur_* / cl_sep). */
    class ResWords(private val c: Context) : ConnHealth.Words {
        override fun status(level: ConnHealth.Level): String = c.getString(when (level) {
            ConnHealth.Level.GOOD -> R.string.p3_health_good
            ConnHealth.Level.SLOW -> R.string.p3_health_slow
            ConnHealth.Level.SILENT -> R.string.p3_health_silent
            ConnHealth.Level.CONNECTED -> R.string.p3_health_connected
        })
        override fun lastReply(ago: String): String = c.getString(R.string.p3_health_last_reply, ago)
        override fun roundTrip(ms: Long): String = c.getString(R.string.p3_health_rtt, ms.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
        override fun keepAliveOff(): String = c.getString(R.string.p3_health_ka_off)
        override fun noDrops(): String = c.getString(R.string.p3_health_no_drops)
        override fun reconnected(n: Int): String = Fmt.plural(c, R.plurals.p3_health_reconnected, n, n)
        override fun lastDrop(ago: String): String = c.getString(R.string.p3_health_last_drop, ago)
        override fun frozen(n: Int): String = Fmt.plural(c, R.plurals.p3_health_frozen, n, n)
        override fun seconds1(s: Double): String = c.getString(R.string.cl_secs, s)
        override fun seconds(n: Int): String = c.getString(R.string.cl_dur_s, n)
        override fun minutes(n: Int): String = c.getString(R.string.cl_dur_min, n)
        override fun hours(n: Int): String = c.getString(R.string.cl_dur_h, n)
        override val sep: String get() = c.getString(R.string.cl_sep)
    }

    /** Status colour: ok / access (amber) / err, neutral text when the level can't be judged. */
    private fun levelColor(level: ConnHealth.Level): Int = when (level) {
        ConnHealth.Level.GOOD -> R.color.cl_ok
        ConnHealth.Level.SLOW -> R.color.cl_access
        ConnHealth.Level.SILENT -> R.color.cl_err
        ConnHealth.Level.CONNECTED -> R.color.cl_muted
    }

    /** The "Connection health" row (same 20 dp inset / caption label as the sheet's other rows). One TalkBack stop. */
    fun row(c: Context, h: ConnHealth): View {
        val p = h.plain(ResWords(c))
        val label = c.getString(R.string.cn_ws_info_health)
        val r = Ui.vbox(c).apply { Ui.pad(this, 20, 10, 20, 10); minimumHeight = dp(c, 48); isFocusable = true }
        r.addView(Ui.text(c, label, Type.CAPTION, R.color.cl_muted))
        val head = Ui.hbox(c).apply { gravity = Gravity.CENTER_VERTICAL }
        val dot = View(c).apply { background = Ui.oval(Ui.color(c, levelColor(h.level))) }
        head.addView(dot, lp(dp(c, 8), dp(c, 8)).m(c, 0, 0, 8, 0))
        val statusColor = if (h.level == ConnHealth.Level.CONNECTED) R.color.cl_text else levelColor(h.level)
        head.addView(Ui.text(c, p.status, Type.ROW_TITLE, statusColor), lp(0, WRAP, 1f))
        r.addView(head, lp(MATCH, WRAP).m(c, 0, 3, 0, 0))
        if (p.detail.isNotEmpty()) r.addView(Ui.text(c, p.detail, Type.BODY, R.color.cl_text), lp(MATCH, WRAP).m(c, 0, 2, 0, 0))
        if (p.history.isNotEmpty()) r.addView(Ui.text(c, p.history, Type.BODY_SM, R.color.cl_muted).apply {
            setLineSpacing(0f, 1.2f)
        }, lp(MATCH, WRAP).m(c, 0, 2, 0, 0))
        val join = c.getString(R.string.cl_a11y_join)
        r.contentDescription = listOf(label, p.status, p.detail, p.history).filter { it.isNotEmpty() }.joinToString(join)
        for (i in 0 until r.childCount) Ui.quiet(r.getChildAt(i))
        return r
    }

    /**
     * The collapsed "Diagnostics" expander, or null when there is nothing raw to show ([raw] null = not connected, and no
     * drops for this host). [drops] = this host's records, newest first (at most 5 shown, as before).
     */
    fun diagnostics(act: BaseActivity, raw: String?, drops: List<DropRecord>): View? {
        val shown = drops.take(5)
        if (raw.isNullOrBlank() && shown.isEmpty()) return null
        val c: Context = act
        val box = Ui.vbox(c)
        val title = c.getString(R.string.p3_diag_title)
        val head = Ui.hbox(c).apply { gravity = Gravity.CENTER_VERTICAL }
        Ui.pad(head, 20, 4, 16, 4)
        head.minimumHeight = dp(c, 48)
        head.addView(Ui.image(c, R.drawable.ic_cl_activity, R.color.cl_muted, 20), lp(dp(c, 20), dp(c, 20)).m(c, 0, 0, 12, 0))
        head.addView(Ui.text(c, title, Type.ROW_TITLE), lp(0, WRAP, 1f))
        val chev = Ui.image(c, R.drawable.ic_cl_chevd, R.color.cl_muted, 18)
        head.addView(chev, lp(dp(c, 18), dp(c, 18)))
        for (i in 0 until head.childCount) Ui.quiet(head.getChildAt(i))
        head.contentDescription = title
        box.addView(head, lp(MATCH, WRAP))

        val content = Ui.vbox(c).apply { visibility = View.GONE }
        Ui.pad(content, 20, 2, 20, 10)
        content.addView(Ui.text(c, c.getString(R.string.p3_diag_hint), Type.CAPTION, R.color.cl_muted).apply {
            setLineSpacing(0f, 1.15f)
        }, lp(MATCH, WRAP))
        val copy = StringBuilder()
        if (!raw.isNullOrBlank()) {
            section(c, content, c.getString(R.string.p3_diag_raw), raw)
            copy.append(c.getString(R.string.p3_diag_raw)).append('\n').append(raw)
        }
        if (shown.isNotEmpty()) {
            val lines = shown.joinToString("\n\n") { it.line() }
            section(c, content, c.getString(R.string.cn_ws_info_drops), lines)
            if (copy.isNotEmpty()) copy.append("\n\n")
            copy.append(c.getString(R.string.cn_ws_info_drops)).append('\n').append(lines)
        }
        val text = copy.toString()
        content.addView(Controls.ghost(c, c.getString(R.string.p3_diag_copy), R.drawable.ic_cl_copy) { v ->
            VaultUi.copy(c, act.stage, c.getString(R.string.p3_diag_clip), text, v)
        }, lp(WRAP, WRAP).m(c, 0, 12, 0, 0))
        box.addView(content, lp(MATCH, WRAP))

        // Same expander pattern as Settings → Licences (LicensesActivity): one focusable header, expand/collapse actions
        // and state for TalkBack, a tick, the chevron turning (instant with reduced motion).
        var open = false
        Ui.clickable(head, 0f, neutral = true) {
            open = !open
            content.visibility = if (open) View.VISIBLE else View.GONE
            Haptics.tick(it)
            val to = if (open) 180f else 0f
            chev.animate().cancel()
            if (Motion.reduced(chev)) chev.rotation = to
            else chev.animate().rotation(to).setDuration(Motion.FAST).setInterpolator(Motion.standard).start()
            // Bring the opened block into view inside the sheet's scroller.
            if (open) content.post { content.requestRectangleOnScreen(Rect(0, 0, content.width, content.height), false) }
        }
        head.accessibilityDelegate = object : View.AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.addAction(if (open) AccessibilityNodeInfo.AccessibilityAction.ACTION_COLLAPSE
                    else AccessibilityNodeInfo.AccessibilityAction.ACTION_EXPAND)
                info.stateDescription = c.getString(if (open) R.string.vs_expanded else R.string.vs_collapsed)
            }
            override fun performAccessibilityAction(host: View, action: Int, args: Bundle?): Boolean {
                if (action == AccessibilityNodeInfo.ACTION_EXPAND || action == AccessibilityNodeInfo.ACTION_COLLAPSE) {
                    host.performClick(); return true
                }
                return super.performAccessibilityAction(host, action, args)
            }
        }
        return box
    }

    /** A caption title over a selectable mono box (VaultUi.monoBox: text on surface2). */
    private fun section(c: Context, into: LinearLayout, label: String, body: String) {
        into.addView(Ui.text(c, label, Type.CAPTION, R.color.cl_muted), lp(MATCH, WRAP).m(c, 0, 12, 0, 0))
        into.addView(VaultUi.monoBox(c, body, 12f, selectable = true), lp(MATCH, WRAP).m(c, 0, 4, 0, 0))
    }
}

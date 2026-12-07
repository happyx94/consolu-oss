package com.lulabs.consolu.ui.common

import android.view.Gravity
import android.view.View
import com.lulabs.consolu.R
import com.lulabs.consolu.ui.kit.Controls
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
 * One row of an action sheet. [note] = short trailing badge (e.g. "Soon"), or, when longer than
 * [Menus.SHORT_NOTE_WIDTH], a caption line under the label; disabled rows explain via [onDisabled].
 */
class MenuItem(
    val icon: Int, val label: CharSequence, val destructive: Boolean = false, val enabled: Boolean = true,
    val note: CharSequence? = null, val onDisabled: (() -> Unit)? = null,
    /**
     * 1.2 int12 (term12 REQUEST 3, E46-3 hardening): the tap opens a text field that shows the keyboard itself (⋮ › Search).
     * The sheet then closes without hiding the keyboard first, so it isn't hidden and re-shown while the first keys are
     * typed. Opt-in; every other row keeps the usual hide on close.
     */
    val opensTextField: Boolean = false,
    val onTap: () -> Unit,
)

/**
 * Action sheet (long-press / overflow menus): a bottom sheet with an optional header line and 56dp icon rows. A sheet
 * instead of a popup: thumb-reachable on a 6.7" phone, consistent with mock 05's file sheet.
 */
object Menus {
    fun show(stage: Stage, title: CharSequence?, sub: CharSequence?, items: List<MenuItem>, tile: View? = null): Sheet {
        val act = stage.act
        val sh = Sheet(stage)
        if (title != null) sh.header(title, sub, tile)
        for (it in items) {
            val fg = if (!it.enabled) R.color.cl_muted else if (it.destructive) R.color.cl_err else R.color.cl_text
            val row = Ui.hbox(act).apply { gravity = Gravity.CENTER_VERTICAL }
            Ui.pad(row, 22, 0, 18, 0)
            row.addView(Ui.image(act, it.icon, if (!it.enabled) R.color.cl_faint else if (it.destructive) R.color.cl_err else R.color.cl_muted, 22),
                lp(dp(act, 22), dp(act, 22)))
            // 1.0 P-1 (kit10): no line cap on the label (a 2-line cap without an ellipsis cut a long label at 2.0× with no
            // sign); the sheet body scrolls.
            val labelV = Ui.text(act, it.label, Type.BODY, fg)
            val note = it.note
            if (note != null && !isShortNote(note)) {
                // review-ux-0.5 M1: a long note (a description, the command a row types) goes on its own caption line
                // under the label; as a one-line badge it squeezed the label to 0 width and cut the command mid-way.
                val col = Ui.vbox(act)
                col.addView(labelV, lp(MATCH, WRAP))
                // review-sec-vc33 NIT 2: no line cap — a 6-line cap silently cut a long unit name's command and the W-5
                // sentence ("Nothing runs until you press Enter."); the sheet body scrolls (Stage Sheet ScrollView).
                col.addView(Ui.text(act, note, Type.CAPTION, R.color.cl_muted), lp(MATCH, WRAP).m(act, 0, 2, 0, 0))
                row.addView(col, lp(0, WRAP, 1f).m(act, 18, 8, 8, 8))
            } else {
                row.addView(labelV, lp(0, WRAP, 1f).m(act, 18, 0, 8, 0))
                if (note != null) row.addView(Controls.badge(act, note, Controls.Tone.TAG))
            }
            row.minimumHeight = dp(act, 56)
            Ui.clickable(row, 0f, neutral = true) { _ ->
                if (it.enabled) { if (it.opensTextField) sh.keepImeOnDismiss(); sh.dismiss(); it.onTap() } else it.onDisabled?.invoke()
            }
            row.contentDescription = if (it.note != null) A11y.join(act, it.label, it.note) else it.label
            sh.body.addView(row, lp(MATCH, WRAP))
        }
        sh.body.addView(Ui.space(act, 0, 8))
        sh.show()
        return sh
    }

    /** Longest note shown as a trailing badge ("Soon", "On", 「即將推出」); CJK / full-width characters count 2. */
    const val SHORT_NOTE_WIDTH = 14

    /** True when [s] fits the trailing badge; anything longer is shown as a caption line under the row label. */
    fun isShortNote(s: CharSequence): Boolean {
        var w = 0
        for (ch in s) {
            w += if (ch.code >= 0x1100) 2 else 1
            if (w > SHORT_NOTE_WIDTH) return false
        }
        return true
    }
}

package com.lulabs.consolu.ui.edit

import android.content.Context
import android.text.TextUtils
import android.view.View
import com.lulabs.consolu.R
import com.lulabs.consolu.ui.common.A11y
import com.lulabs.consolu.ui.kit.Controls
import com.lulabs.consolu.ui.kit.Sheet
import com.lulabs.consolu.ui.kit.Stage
import com.lulabs.consolu.ui.kit.Ui
import com.lulabs.consolu.ui.kit.Ui.MATCH
import com.lulabs.consolu.ui.kit.Ui.WRAP
import com.lulabs.consolu.ui.kit.Ui.lp
import com.lulabs.consolu.ui.kit.Ui.m

/*
 * Lu Labs (Consolu 1.0, lane ed10, review-ux-0.5 N12): the "Open tabs (n)" sheet. At 360 dp the strip shows ~1.5 chips,
 * so all 8 tabs were only reachable by side-scrolling; this lists them all, top to bottom in strip order.
 *   Open tabs (3)                      ← headline (heading for TalkBack)
 *   nginx.conf                [✕]      ← title: the strip's label (TabRules.labels), 2 lines max, middle-ellipsized
 *   /etc/nginx · Unsaved changes        ← sub: folder (LTR, start-ellipsized) · state (Shown / Unsaved changes / Read-only)
 * Tap a row = show that tab (sheet closes). ✕ (48 × 48 dp) = close it: a clean tab closes in place and the list redraws;
 * a tab with unsaved changes closes the sheet first and asks (the editor's own Discard dialog). Rows are ≥ 64 dp
 * (Controls.Row) and grow with Text size; nothing is clipped at 2.0× / 360 dp (the title wraps to 2 lines, the folder
 * line ellipsizes from the start). TalkBack: "nginx.conf, Unsaved changes, Shown, Tab 2 of 3" (A11y.join → 「，」 in zh).
 * Colours are kit pairs only (Row title cl_text / sub cl_muted on cl_surface, ✕ cl_muted, the Shown badge = Tone.ACCENT).
 */
internal object TabsSheet {
    class Item(val id: Int, val label: String, val folder: String, val dirty: Boolean, val editing: Boolean, val active: Boolean)

    interface Host {
        fun tabItems(): List<Item>
        fun showTab(id: Int)
        /** true = the tab closed at once (it was clean); false = the caller asks first (the sheet has already closed). */
        fun closeTabFromSheet(id: Int): Boolean
    }

    fun show(stage: Stage, ctx: Context, host: Host) {
        val first = host.tabItems()
        if (first.size < 2) return
        val sh = Sheet(stage)
        val head = sh.header(ctx.getString(R.string.p10e_tabs_title, first.size), ctx.getString(R.string.p10e_tabs_sub),
            Controls.tile(ctx, R.drawable.ic_cl_layers, R.color.cl_accent_text, R.color.cl_accent_soft, 52, 18f, 26))
        val titleV = (head.getChildAt(head.childCount - 1) as? android.widget.LinearLayout)?.getChildAt(0) as? android.widget.TextView
        val card = Controls.card(ctx)
        sh.body.addView(card, Controls.cardLp(ctx, 0, 6))

        fun render() {
            val items = host.tabItems()
            if (items.size < 2) { sh.dismiss(); return }
            titleV?.text = ctx.getString(R.string.p10e_tabs_title, items.size)
            card.removeAllViews()
            for ((i, it) in items.withIndex()) card.addView(row(ctx, it, i + 1, items.size,
                onTap = { sh.dismiss(); host.showTab(it.id) },
                onClose = {
                    if (it.dirty) { sh.dismiss(); host.closeTabFromSheet(it.id) }
                    else if (host.closeTabFromSheet(it.id)) render() else sh.dismiss()
                }), lp(MATCH, WRAP))
        }
        render()
        sh.footer.addView(Controls.ghost(ctx, ctx.getString(R.string.ed_rc_close)) { sh.dismiss() }, lp(MATCH, WRAP).m(ctx, 16, 6, 16, 4))
        sh.show()
    }

    private fun row(ctx: Context, it: Item, n: Int, of: Int, onTap: () -> Unit, onClose: () -> Unit): View {
        val r = Controls.Row(ctx)
        r.title.text = it.label
        r.title.maxLines = 2
        r.title.ellipsize = TextUtils.TruncateAt.MIDDLE
        r.title.textDirection = View.TEXT_DIRECTION_LTR
        val state = when {
            it.dirty -> ctx.getString(R.string.ed_modified)
            !it.editing -> ctx.getString(R.string.ed_readonly)
            else -> null
        }
        r.sub(listOfNotNull(it.folder.ifEmpty { null }, state).joinToString(ctx.getString(R.string.cl_sep)))
        r.sub.maxLines = 1
        r.sub.ellipsize = TextUtils.TruncateAt.START
        if (it.active) r.title.setTextColor(Ui.color(ctx, R.color.cl_accent_text))
        val x = Controls.iconButton(ctx, R.drawable.ic_cl_x, ctx.getString(R.string.p5e_tab_close, it.label), R.color.cl_muted) { onClose() }
        if (it.active) {
            val shown = Controls.badge(ctx, ctx.getString(R.string.p10e_tab_shown), Controls.Tone.ACCENT)
            shown.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            val box = Ui.hbox(ctx).apply { gravity = android.view.Gravity.CENTER_VERTICAL }
            box.addView(shown, lp(WRAP, WRAP))
            box.addView(x, lp(Ui.dp(ctx, 48), Ui.dp(ctx, 48)).m(ctx, 4, 0, 0, 0))
            r.trail(box)
        } else r.trail(x)
        r.onClick { onTap() }
        r.isSelected = it.active
        r.contentDescription = A11y.join(ctx, it.label, state, if (it.active) ctx.getString(R.string.p10e_tab_shown) else null,
            ctx.getString(R.string.p10e_tab_n_of_m, n, of))
        Ui.a11yActions(r, click = ctx.getString(R.string.p5e_tab_show), custom = listOf(
            ctx.getString(R.string.p5e_tab_close, it.label) to { onClose() }))
        return r
    }
}

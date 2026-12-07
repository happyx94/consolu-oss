package com.lulabs.consolu.ui.edit

import android.annotation.SuppressLint
import android.content.Context
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.lulabs.consolu.R
import com.lulabs.consolu.ui.kit.Type
import com.lulabs.consolu.ui.kit.Ui
import com.lulabs.consolu.ui.kit.Ui.WRAP
import com.lulabs.consolu.ui.kit.Ui.dp
import com.lulabs.consolu.ui.kit.Ui.lp
import com.lulabs.consolu.ui.kit.Ui.m

/*
 * Consolu 0.5 "Workspace" (lane tabs05, WORKSPACE_CONTRACT §5 "Editor tab strip"): the editor's open files, under the app bar.
 *   [ nginx.conf ● ✕ ] [ app.yml ✕ ] [ nginx.conf · sites-available ✕ ] …   (horizontal scroll)
 * 40 dp pills in a 48 dp row; the ✕ is a 48 × 48 dp target (the row's height) inside the pill's end; the shown tab = the
 * accent pill. Long-press (or TalkBack's actions) = Close others · Close saved · Show in Files. Hidden with one tab (the
 * screen decides). Names come from [TabRules.labels]; TalkBack reads "nginx.conf, modified, tab 2 of 3".
 * Colours (WCAG, measured — lane file): name cl_text on cl_surface2 15.35 / 13.6 (light / dark), cl_on_accent on cl_accent
 * 10.11 both; the dot cl_accent_text on cl_surface2 5.13 / 9.68; ✕ cl_muted on cl_surface2 5.68 / 6.98.
 */
@SuppressLint("ViewConstructor")
internal class EditorTabStrip(ctx: Context, private val l: Listener) : HorizontalScrollView(ctx) {
    interface Listener {
        fun onTabTap(id: Int)
        fun onTabClose(id: Int)
        fun onTabMenu(id: Int, anchor: View)
        fun onTabCloseOthers(id: Int)
        fun onTabCloseSaved()
        fun onTabShowInFiles(id: Int)
    }

    class Item(val id: Int, val label: String, val dirty: Boolean, val active: Boolean)

    private val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
    private var shown: List<Item> = emptyList()

    init {
        isHorizontalScrollBarEnabled = false
        isFillViewport = false
        overScrollMode = View.OVER_SCROLL_NEVER
        setBackgroundColor(Ui.color(ctx, R.color.cl_bg))
        Ui.pad(row, 10, 0, 10, 0)
        addView(row, FrameLayout.LayoutParams(WRAP, dp(ctx, ROW_DP)))
    }

    /** Rebuilds the chips when anything shown changed; keeps the shown tab in view. */
    fun set(items: List<Item>) {
        val same = items.size == shown.size && items.indices.all { i ->
            val a = items[i]; val b = shown[i]
            a.id == b.id && a.label == b.label && a.dirty == b.dirty && a.active == b.active
        }
        if (same) return
        shown = items
        row.removeAllViews()
        for ((i, it) in items.withIndex()) row.addView(chip(it, i + 1, items.size), lp(WRAP, dp(context, ROW_DP)).m(context, 0, 0, 6, 0))
        val at = items.indexOfFirst { it.active }
        if (at >= 0) post { row.getChildAt(at)?.let { c -> if (c.left < scrollX || c.right > scrollX + width) smoothScrollTo((c.left - dp(context, 24)).coerceAtLeast(0), 0) } }
    }

    private fun chip(it: Item, n: Int, of: Int): View {
        val c = context
        val fg = Ui.color(c, if (it.active) R.color.cl_on_accent else R.color.cl_text)
        val box = LinearLayout(c).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        // the 40 dp pill inside the 48 dp row (4 dp above and below), so the ✕ keeps a 48 dp tall target
        val pill = Ui.round(c, Ui.color(c, if (it.active) R.color.cl_accent else R.color.cl_surface2), 20f)
        box.background = Ui.ripple(c, android.graphics.drawable.InsetDrawable(pill, 0, dp(c, 4), 0, dp(c, 4)), 20f, true)
        Ui.pad(box, 14, 0, 0, 0)
        val name = TextView(c).apply {
            text = it.label
            Type.apply(this, Type.Style(13.5f, if (it.active) 600 else 500))
            setTextColor(fg)
            maxLines = 1; ellipsize = TextUtils.TruncateAt.MIDDLE
            maxWidth = dp(c, MAX_NAME_DP)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        box.addView(name, lp(WRAP, WRAP))
        if (it.dirty) {
            val dot = View(c).apply {
                background = Ui.oval(Ui.color(c, if (it.active) R.color.cl_on_accent else R.color.cl_accent_text))
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            box.addView(dot, lp(dp(c, 8), dp(c, 8)).m(c, 7, 0, 0, 0))
        }
        val x = FrameLayout(c).apply {
            contentDescription = c.getString(R.string.p5e_tab_close, it.label)
            isClickable = true; isFocusable = true
            background = Ui.ripple(c, null, 20f, true)
            setOnClickListener { _ -> l.onTabClose(it.id) }
        }
        x.addView(Ui.image(c, R.drawable.ic_cl_x, if (it.active) R.color.cl_on_accent else R.color.cl_muted, 16),
            FrameLayout.LayoutParams(dp(c, 16), dp(c, 16), Gravity.CENTER))
        box.addView(x, lp(dp(c, CLOSE_DP), dp(c, ROW_DP)).m(c, 2, 0, 0, 0))
        box.isClickable = true; box.isFocusable = true
        box.isSelected = it.active
        box.contentDescription = if (it.dirty) c.getString(R.string.p5e_tab_cd_dirty, it.label, n, of) else c.getString(R.string.p5e_tab_cd, it.label, n, of)
        box.setOnClickListener { _ -> l.onTabTap(it.id) }
        box.setOnLongClickListener { v -> l.onTabMenu(it.id, v); true }
        Ui.a11yActions(box, click = c.getString(R.string.p5e_tab_show), longClick = c.getString(R.string.p5e_tab_options), custom = listOf(
            c.getString(R.string.p5e_tab_close_others) to { l.onTabCloseOthers(it.id) },
            c.getString(R.string.p5e_tab_close_saved) to { l.onTabCloseSaved() },
            c.getString(R.string.ed_show_in_files) to { l.onTabShowInFiles(it.id) },
        ))
        return box
    }

    companion object {
        const val ROW_DP = 48
        /** The ✕ target: 48 × 48 dp (the row's height; the pill itself is 40 dp tall). */
        const val CLOSE_DP = 48
        /** A long name middle-ellipsizes so ~2 chips fit a 360 dp phone. */
        const val MAX_NAME_DP = 168
    }
}

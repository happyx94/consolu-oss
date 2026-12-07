package com.lulabs.consolu.ui.workspace

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.lulabs.consolu.R
import com.lulabs.consolu.ui.kit.Haptics
import com.lulabs.consolu.ui.kit.Type
import com.lulabs.consolu.ui.kit.Ui
import com.lulabs.consolu.ui.kit.Ui.MATCH
import com.lulabs.consolu.ui.kit.Ui.WRAP
import com.lulabs.consolu.ui.kit.Ui.dp
import com.lulabs.consolu.ui.kit.Ui.lp
import com.lulabs.consolu.ui.kit.Ui.m

/**
 * Consolu 0.3 (lane nav03): the host workspace's own bottom bar; since 0.5 (WORKSPACE_CONTRACT W-12, lane glance05)
 * Terminal · Files · Editor · Glance (zh 終端機 · 檔案 · 編輯器 · 概覽). Shown on the Terminal (WorkspaceActivity), Files
 * (FilesActivity) and Glance (GlanceActivity) screens; the editor and the Find / Git / Logs sub-screens are full-screen
 * without it (mock 06). Look = mock 04 `.wbar` / base.css `.bnav`: hairline on top, 58×32 dp
 * pill (radius 16) in accent-soft with an accent-text icon and a weight-650 label when on, muted when off; 12 sp
 * labels; each tab ≥ 58 dp tall (≥ 48 dp target). TalkBack: each tab is a "tab" (TabWidget) with its selected state
 * and "n of 4" (collection info: one row, one column per tab, so the count follows [items]). The colours come from [Palette] because the terminal screen has its own (dark or
 * light workspace) chrome while Files uses the app's. What a tap does is the owner's ([onTab]; WorkspaceNav).
 */
class WorkspaceBar(ctx: Context, private val pal: Palette) : LinearLayout(ctx) {
    enum class Tab { TERMINAL, FILES, EDITOR, GLANCE }

    /** Resolved colour ints (not resource ids): bar background, top hairline, active pill, active icon, active label, off. */
    class Palette(val bg: Int, val line: Int, val pill: Int, val iconOn: Int, val textOn: Int, val muted: Int)

    private class Item(val tab: Tab, val icon: Int, val label: String, val wrap: FrameLayout, val pill: FrameLayout,
                       val iv: ImageView, val tv: TextView)

    private val items = ArrayList<Item>()
    /** 1.0 fix41: the tab labels share one fitted size. */
    private val fitGroup = com.lulabs.consolu.ui.kit.FitGroup()
    private val topLine = Paint().apply { color = pal.line }
    private var bottomInset = 0
    var selected: Tab = Tab.TERMINAL; private set
    /** A tab was tapped ([reselect] = it was already the selected one). */
    var onTab: ((tab: Tab, reselect: Boolean) -> Unit)? = null

    init {
        orientation = HORIZONTAL
        setBackgroundColor(pal.bg)
        setWillNotDraw(false)
        applyPad()
        add(Tab.TERMINAL, R.drawable.ic_cl_terminal, ctx.getString(R.string.nav_tab_terminal))
        add(Tab.FILES, R.drawable.ic_cl_folder, ctx.getString(R.string.nav_tab_files))
        add(Tab.EDITOR, R.drawable.ic_cl_filecode, ctx.getString(R.string.nav_tab_editor))
        // 0.5 seam (C10, WORKSPACE_CONTRACT W-12): the fourth tab.
        add(Tab.GLANCE, R.drawable.ic_cl_activity, ctx.getString(R.string.nav_tab_glance))
        select(Tab.TERMINAL)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        if (fitGroup.settle(this)) super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawRect(0f, 0f, width.toFloat(), Math.max(1f, Ui.dpF(context, 1f)), topLine)
    }

    /** The system gesture / navigation bar height under the bar (its background runs under it, the tabs stay above). */
    fun setBottomInset(px: Int) {
        if (px == bottomInset) return
        bottomInset = px
        applyPad()
    }

    private fun applyPad() = setPadding(0, dp(context, 6), 0, dp(context, 6) + bottomInset)

    private fun add(tab: Tab, icon: Int, label: String) {
        val ctx = context
        val col = Ui.vbox(ctx).apply { gravity = Gravity.CENTER_HORIZONTAL; minimumHeight = dp(ctx, 58) }
        val pill = FrameLayout(ctx)
        val iv = ImageView(ctx).apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }
        pill.addView(iv, Ui.flp(dp(ctx, 24), dp(ctx, 24), Gravity.CENTER))
        col.addView(pill, lp(dp(ctx, 58), dp(ctx, 32)))
        // 1.0 fix41 (dev-emu-vc39b 「Termi…」 at 2.0×; same rule as the kit's BottomNav): a fitted label (ui/kit/Fit.kt) — one line,
        // whole, all four tabs at one size (measured at the selected 650 weight), never below the phone's own font size;
        // 2 dp side margins keep ≥ 4 dp between neighbours. Ellipsis only if even that floor can't fit.
        val tv: TextView = com.lulabs.consolu.ui.kit.Fit.label(ctx, label, Type.NAV, R.color.cl_text, 1, fitGroup).apply {
            gravity = Gravity.CENTER; measureFace = Ui.font(650)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        col.addView(tv, lp(WRAP, WRAP).m(ctx, 2, 4, 2, 0))
        val wrap = FrameLayout(ctx)
        wrap.addView(col, Ui.flp(MATCH, WRAP, Gravity.CENTER_HORIZONTAL))
        wrap.background = Ui.ripple(ctx, null, -1f, true)
        wrap.isClickable = true; wrap.isFocusable = true
        wrap.minimumHeight = dp(ctx, 58)
        wrap.contentDescription = label
        // 1.0 (home10b, P-1, same rule as kit10's BottomNav): at Text size 2.0× on 360 dp an EN label may ellipsize
        // ("Termi…"); long-press shows it in full, TalkBack reads the full label from the delegate below either way.
        wrap.tooltipText = label
        val index = items.size
        wrap.setOnClickListener { v ->
            val again = selected == tab
            if (!again) Haptics.tick(v)
            onTab?.invoke(tab, again)
        }
        wrap.accessibilityDelegate = object : View.AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.className = "android.widget.TabWidget"
                info.isSelected = selected == tab
                info.contentDescription = label
                info.collectionItemInfo = AccessibilityNodeInfo.CollectionItemInfo.obtain(0, 1, index, 1, false, selected == tab)
            }
        }
        addView(wrap, lp(0, WRAP, 1f))
        items.add(Item(tab, icon, label, wrap, pill, iv, tv))
    }

    /** Marks [tab] as the screen on show (no callback). */
    fun select(tab: Tab) {
        selected = tab
        val ctx = context
        for (it in items) {
            val on = it.tab == tab
            it.pill.background = if (on) Ui.round(ctx, pal.pill, 16f) else null
            it.iv.setImageDrawable(Ui.iconC(ctx, it.icon, if (on) pal.iconOn else pal.muted))
            it.tv.setTextColor(if (on) pal.textOn else pal.muted)
            it.tv.typeface = Ui.font(if (on) 650 else 500)
            it.wrap.isSelected = on
        }
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.collectionInfo = AccessibilityNodeInfo.CollectionInfo.obtain(1, items.size, false,
            AccessibilityNodeInfo.CollectionInfo.SELECTION_MODE_SINGLE)
    }

    companion object {
        /** Bar height above the bottom inset: 6 + 58 + 6 dp (the snack / FAB lift on screens that show it). */
        const val HEIGHT_DP = 70

        /** The Files screen (app colours, either app theme). */
        fun appPalette(ctx: Context) = Palette(
            bg = Ui.color(ctx, R.color.cl_bg), line = Ui.color(ctx, R.color.cl_line),
            pill = Ui.color(ctx, R.color.cl_accent_soft), iconOn = Ui.color(ctx, R.color.cl_accent_text),
            textOn = Ui.color(ctx, R.color.cl_text), muted = Ui.color(ctx, R.color.cl_muted))

        /**
         * The terminal screen: the workspace chrome. Dark workspace = cl_ws_* with the kit's night accent tokens (the
         * screen's resources resolve night there); light workspace = term_light_* with the day accent tokens (the screen
         * forces the day there), like its app bar and chips.
         */
        fun workspacePalette(ctx: Context, dark: Boolean) = Palette(
            bg = Ui.color(ctx, if (dark) R.color.cl_ws_bg else R.color.term_light_ws_bg),
            line = Ui.color(ctx, if (dark) R.color.cl_ws_line else R.color.term_light_line),
            pill = Ui.color(ctx, R.color.cl_accent_soft), iconOn = Ui.color(ctx, R.color.cl_accent_text),
            textOn = Ui.color(ctx, if (dark) R.color.cl_ws_text else R.color.term_light_fg),
            muted = Ui.color(ctx, if (dark) R.color.cl_ws_muted else R.color.term_light_muted))
    }
}

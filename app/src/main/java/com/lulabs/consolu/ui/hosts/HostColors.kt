package com.lulabs.consolu.ui.hosts

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.ImageView
import com.lulabs.consolu.R
import com.lulabs.consolu.core.model.HostColor
import com.lulabs.consolu.ui.kit.FlowRow
import com.lulabs.consolu.ui.kit.Haptics
import com.lulabs.consolu.ui.kit.Ui
import com.lulabs.consolu.ui.kit.Ui.dp

/**
 * Lane ui04-hosts (0.4): host colours. [HostColor] → `p4h_host_*` day/night tokens (res/values{,-night}/p4h_colors.xml,
 * AA-checked: the design notes), the 4 dp card stripe, and the Host edit swatch row (9 colours + none) whose
 * selected swatch shows a check mark and a ring — never colour alone — and reads "Colour: Blue, selected" to TalkBack.
 */
object HostColors {
    fun res(c: HostColor): Int = when (c) {
        HostColor.AMBER -> R.color.p4h_host_amber
        HostColor.ORANGE -> R.color.p4h_host_orange
        HostColor.RED -> R.color.p4h_host_red
        HostColor.PINK -> R.color.p4h_host_pink
        HostColor.PURPLE -> R.color.p4h_host_purple
        HostColor.BLUE -> R.color.p4h_host_blue
        HostColor.TEAL -> R.color.p4h_host_teal
        HostColor.GREEN -> R.color.p4h_host_green
        HostColor.GRAY -> R.color.p4h_host_gray
    }

    fun name(ctx: Context, c: HostColor?): String = ctx.getString(when (c) {
        null -> R.string.p4h_color_none
        HostColor.AMBER -> R.string.p4h_color_amber
        HostColor.ORANGE -> R.string.p4h_color_orange
        HostColor.RED -> R.string.p4h_color_red
        HostColor.PINK -> R.string.p4h_color_pink
        HostColor.PURPLE -> R.string.p4h_color_purple
        HostColor.BLUE -> R.string.p4h_color_blue
        HostColor.TEAL -> R.string.p4h_color_teal
        HostColor.GREEN -> R.string.p4h_color_green
        HostColor.GRAY -> R.string.p4h_color_gray
    })

    /** The card's leading stripe (decorative: the colour name is in the card's content description). */
    fun stripe(ctx: Context, c: HostColor): View = View(ctx).apply {
        setBackgroundColor(Ui.color(ctx, res(c)))
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        isClickable = false; isFocusable = false
    }

    /**
     * ux-0.4 S5 (ux04fix): the host colour in the workspace, which has its own light/dark (terminal theme) apart from the
     * app's night mode: dark = `cl_ws_host_*` (the p4h night hexes), light = `term_light_host_*` (the p4h day hexes).
     */
    fun wsRes(c: HostColor, dark: Boolean): Int = if (dark) when (c) {
        HostColor.AMBER -> R.color.cl_ws_host_amber
        HostColor.ORANGE -> R.color.cl_ws_host_orange
        HostColor.RED -> R.color.cl_ws_host_red
        HostColor.PINK -> R.color.cl_ws_host_pink
        HostColor.PURPLE -> R.color.cl_ws_host_purple
        HostColor.BLUE -> R.color.cl_ws_host_blue
        HostColor.TEAL -> R.color.cl_ws_host_teal
        HostColor.GREEN -> R.color.cl_ws_host_green
        HostColor.GRAY -> R.color.cl_ws_host_gray
    } else when (c) {
        HostColor.AMBER -> R.color.term_light_host_amber
        HostColor.ORANGE -> R.color.term_light_host_orange
        HostColor.RED -> R.color.term_light_host_red
        HostColor.PINK -> R.color.term_light_host_pink
        HostColor.PURPLE -> R.color.term_light_host_purple
        HostColor.BLUE -> R.color.term_light_host_blue
        HostColor.TEAL -> R.color.term_light_host_teal
        HostColor.GREEN -> R.color.term_light_host_green
        HostColor.GRAY -> R.color.term_light_host_gray
    }

    /**
     * ux-0.4 S5: a small rounded pill (default 4 × 16 dp) in [colorRes], put before a host's name where its sessions and
     * commands live (workspace chip + app bar title, Sessions rows, Run on… rows). A bar, not a disc, so it never reads as
     * the status dot beside it. Decorative: callers add [a11yName] to the row's content description.
     */
    fun pillDrawable(ctx: Context, colorRes: Int, wDp: Int = 4, hDp: Int = 16): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(ctx, wDp / 2f).toFloat()
            setColor(Ui.color(ctx, colorRes))
            setSize(dp(ctx, wDp), dp(ctx, hDp))
            setBounds(0, 0, dp(ctx, wDp), dp(ctx, hDp))
        }

    fun pill(ctx: Context, colorRes: Int, wDp: Int = 4, hDp: Int = 16): View = View(ctx).apply {
        background = pillDrawable(ctx, colorRes, wDp, hDp)
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        isClickable = false; isFocusable = false
    }

    /** "Colour: Blue" for a row's content description, or null with no colour. */
    fun a11yName(ctx: Context, c: HostColor?): String? = c?.let { ctx.getString(R.string.p4h_color_a11y, name(ctx, it)) }

    /**
     * Swatch picker: "none" + the 9 colours as 44 dp circles in 48 dp targets, wrapping on narrow screens. The selected
     * one gets a 2 dp cl_text ring + a check mark (p4h_on_host on a colour, cl_text on "none"). [onPick] runs on a tap.
     */
    class Swatches(private val context: Context, initial: HostColor?, private val onPick: (HostColor?) -> Unit) {
        /** The swatch row to add to a layout (wraps to a second line at 360 dp / large font). */
        val view = FlowRow(context, 4, 4)
        private val cells = ArrayList<Pair<HostColor?, FrameLayout>>()
        var selected: HostColor? = initial
            private set

        init {
            add(null)
            for (c in HostColor.values()) add(c)
            render()
        }

        fun select(c: HostColor?) { selected = c; render() }

        private fun add(c: HostColor?) {
            val ctx = context
            val cell = FrameLayout(ctx)
            cell.minimumWidth = dp(ctx, 48); cell.minimumHeight = dp(ctx, 48)
            cell.background = Ui.ripple(ctx, null, 24f, true)
            cell.isClickable = true; cell.isFocusable = true
            cell.setOnClickListener { Haptics.tick(it); selected = c; render(); onPick(c) }
            cell.accessibilityDelegate = object : View.AccessibilityDelegate() {
                override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    info.isCheckable = true; info.isChecked = selected == c
                    info.className = android.widget.RadioButton::class.java.name
                }
            }
            cells.add(c to cell)
            view.addView(cell, android.view.ViewGroup.MarginLayoutParams(dp(ctx, 48), dp(ctx, 48)))
        }

        private fun render() {
            val ctx = context
            for ((c, cell) in cells) {
                cell.removeAllViews()
                val on = selected == c
                val dot = View(ctx)
                val g = GradientDrawable().apply { shape = GradientDrawable.OVAL }
                if (c == null) {
                    // "No colour": an outlined circle with a slash, so it never reads as a grey swatch.
                    g.setColor(Ui.color(ctx, R.color.cl_surface))
                    g.setStroke(dp(ctx, 2), Ui.color(ctx, R.color.cl_faint))
                } else g.setColor(Ui.color(ctx, res(c)))
                dot.background = g
                val size = if (on) 30 else 32
                cell.addView(dot, Ui.flp(dp(ctx, size), dp(ctx, size), Gravity.CENTER))
                if (on) {
                    val ring = View(ctx)
                    ring.background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL; setColor(0); setStroke(dp(ctx, 2), Ui.color(ctx, R.color.cl_text))
                    }
                    cell.addView(ring, Ui.flp(dp(ctx, 40), dp(ctx, 40), Gravity.CENTER))
                    val check = ImageView(ctx).apply {
                        setImageDrawable(Ui.icon(ctx, R.drawable.ic_cl_check, if (c == null) R.color.cl_text else R.color.p4h_on_host))
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    }
                    cell.addView(check, Ui.flp(dp(ctx, 18), dp(ctx, 18), Gravity.CENTER))
                } else if (c == null) {
                    val slash = ImageView(ctx).apply {
                        setImageDrawable(Ui.icon(ctx, R.drawable.ic_cl_minus, R.color.cl_faint)); rotation = -45f
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    }
                    cell.addView(slash, Ui.flp(dp(ctx, 22), dp(ctx, 22), Gravity.CENTER))
                }
                val n = name(ctx, c)
                cell.contentDescription = if (on) ctx.getString(R.string.p4h_color_a11y_selected, n) else ctx.getString(R.string.p4h_color_a11y, n)
                cell.tooltipText = n
            }
        }
    }
}

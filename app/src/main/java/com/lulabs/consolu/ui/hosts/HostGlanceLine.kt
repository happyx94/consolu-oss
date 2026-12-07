package com.lulabs.consolu.ui.hosts

import android.content.Context
import android.text.TextUtils
import android.util.TypedValue
import android.widget.TextView
import com.lulabs.consolu.R
import com.lulabs.consolu.core.ws.GlanceLine
import com.lulabs.consolu.ui.glance.GlanceFmt
import com.lulabs.consolu.ui.glance.GlanceRules
import com.lulabs.consolu.ui.glance.GlanceWords
import com.lulabs.consolu.ui.glance.HostLine
import com.lulabs.consolu.ui.kit.Ui
import com.lulabs.consolu.ui.common.Fmt

/**
 * Consolu 0.5 lane glance05 (WORKSPACE_CONTRACT §5 "Host cards"): the one muted mono line under a CONNECTED host's
 * address — `load 0.42 · mem 61% · disk 72% · up 12 d` (zh `負載 0.42・記憶體 61%・磁碟 72%・運作 12 天`). It shows the
 * longest [HostLine.variants] entry that fits its width (a warn word is never dropped); warn (disk ≥ 90 % or failed > 0)
 * = the warn words first, and (1.0 home10, N7) only they are tinted cl_err — the values after them stay muted.
 * Not a TalkBack stop of its own: the card reads [a11y] in its description.
 */
class HostGlanceLine(ctx: Context) : TextView(ctx) {
    private var variants: List<String> = emptyList()

    init {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
        typeface = Ui.mono(ctx)
        includeFontPadding = false
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        setTextColor(Ui.color(ctx, R.color.cl_muted))
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    /** null = nothing read yet: the line is GONE (no guessed values, W-13). */
    fun set(line: GlanceLine?, w: GlanceWords) {
        if (line == null) { variants = emptyList(); current = null; text = ""; visibility = GONE; return }
        variants = HostLine.variants(line, w)
        widths.clear()
        current = line; words = w
        // 1.0 (home10, N7): the line stays muted; only the warn words at its start are tinted cl_err ([HostLine.warnSpan]).
        setTextColor(Ui.color(context, R.color.cl_muted))
        visibility = VISIBLE
        shown = null
        pick(width - paddingLeft - paddingRight)
    }

    private var current: GlanceLine? = null
    private var words: GlanceWords? = null
    private var shown: String? = null

    private fun pick(avail: Int) {
        if (variants.isEmpty()) return
        // 1.2.37 C72-B (rev-vc83 NIT-3): fit by the width AS DRAWN — the [HostLine.cjkGaps] spaces scaled like on screen
        // (Layout.getDesiredWidth honours ScaleXSpan) — so a zh card shows the longest variant that really fits; ellipsize
        // END stays the backstop when even the shortest doesn't
        val p = HostLine.pickFit(variants, avail) { v -> widths.getOrPut(v) { android.text.Layout.getDesiredWidth(gapped(v), paint) } } ?: return
        if (shown == p) return
        shown = p
        val l = current; val w = words
        val warn = if (l != null && w != null) HostLine.warnSpan(l, w, p) else 0
        // 1.2.36 C71-B: a space beside a CJK word is shrunk to 0.4 of the mono cell (HostLine.cjkGaps)
        val gaps = HostLine.cjkGaps(p)
        text = if (warn <= 0 && gaps.isEmpty()) p else android.text.SpannableString(p).apply {
            if (warn > 0) setSpan(android.text.style.ForegroundColorSpan(Ui.color(context, R.color.cl_err)), 0, warn,
                android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            for (g in gaps) setSpan(android.text.style.ScaleXSpan(HostLine.GAP_SCALE), g, g + 1,
                android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }

    /** Measured widths of this line's variants (cleared with each [set]; text size and face never change). */
    private val widths = HashMap<String, Float>()

    /** [v] with only its gap spans (colour doesn't change width): what [pick] measures. */
    private fun gapped(v: String): CharSequence {
        val gaps = HostLine.cjkGaps(v)
        if (gaps.isEmpty()) return v
        return android.text.SpannableString(v).apply {
            for (g in gaps) setSpan(android.text.style.ScaleXSpan(HostLine.GAP_SCALE), g, g + 1, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        if (MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.UNSPECIFIED) {
            pick(MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight)
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    companion object {
        /** TalkBack text for the card: warn words first, then every value ("—" read as not available). */
        fun a11y(ctx: Context, line: GlanceLine, w: GlanceWords): String {
            val parts = ArrayList<String>()
            if (GlanceRules.failedWarn(line.failed)) {
                val n = line.failed ?: 0
                parts.add(Fmt.plural(ctx, R.plurals.p5g_line_failed_a11y, n, n))
            }
            if (GlanceRules.diskWarn(line.worstDiskPct)) parts.add(ctx.getString(R.string.p5g_line_disk_a11y, GlanceFmt.pct(w, line.worstDiskPct)))
            val na = ctx.getString(R.string.p5g_line_na)
            fun v(s: String?) = if (s == null || s == w.dash) na else s
            parts.add(ctx.getString(R.string.p5g_line_a11y, v(GlanceFmt.load(line.load1)), v(GlanceFmt.pct(w, line.memPct)),
                v(GlanceFmt.pct(w, line.worstDiskPct)), v(if (line.uptimeSec == null) null else GlanceFmt.duration(w, line.uptimeSec))))
            return parts.joinToString(ctx.getString(R.string.cl_a11y_join))
        }
    }
}

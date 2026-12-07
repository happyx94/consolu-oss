package com.lulabs.consolu.ui.edit.save

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.lulabs.consolu.R
import com.lulabs.consolu.ui.kit.Controls
import com.lulabs.consolu.ui.kit.FullScreen
import com.lulabs.consolu.ui.kit.Stage
import com.lulabs.consolu.ui.kit.Type
import com.lulabs.consolu.ui.kit.Ui
import com.lulabs.consolu.ui.kit.Ui.MATCH
import com.lulabs.consolu.ui.kit.Ui.WRAP
import com.lulabs.consolu.ui.kit.Ui.dp
import com.lulabs.consolu.ui.kit.Ui.lp
import com.lulabs.consolu.ui.kit.Ui.m
import com.lulabs.consolu.ui.common.Fmt

/** Consolu 0.3 "Edit" (lane editor-save): views shared by Review, the save/result sheet, Conflict and Backups. */
internal object SaveUi {
    /** Collapsed output box height in lines; "Show all N lines" opens the rest (the sheet itself scrolls). */
    const val OUTPUT_LINES = 14

    /** Full-screen page chrome (Review, read-only diff): ✕ · title · sub, a scrolling body, a pinned footer. */
    class Page(val stage: Stage, title: CharSequence) {
        val ctx: Context = stage.act
        val fs = FullScreen(stage, R.color.cl_bg)
        val titleV: TextView = Ui.text(ctx, title, Type.TITLE).apply { isAccessibilityHeading = true; maxLines = 2; ellipsize = TextUtils.TruncateAt.END }
        val subV: TextView = Ui.text(ctx, null, Type.BODY_SM, R.color.cl_muted).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END }
        val body: LinearLayout = Ui.vbox(ctx)
        val footer: LinearLayout = Ui.hbox(ctx).apply { gravity = Gravity.CENTER_VERTICAL }
        val scroll = android.widget.ScrollView(ctx).apply { isFillViewport = true; overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS }
        var onClose: (() -> Unit)? = null

        init {
            fs.title(title)
            val bar = Ui.hbox(ctx).apply { gravity = Gravity.CENTER_VERTICAL }
            Ui.pad(bar, 4, 6, 16, 6)
            val x = Controls.iconButton(ctx, R.drawable.ic_cl_x, ctx.getString(R.string.ed_sv_close)) { close() }
            bar.addView(x, lp(dp(ctx, 48), dp(ctx, 48)))
            val col = Ui.vbox(ctx)
            col.addView(titleV, lp(MATCH, WRAP))
            subV.visibility = View.GONE
            col.addView(subV, lp(MATCH, WRAP).m(ctx, 0, 2, 0, 0))
            bar.addView(col, lp(0, WRAP, 1f).m(ctx, 4, 0, 0, 0))
            fs.panel.addView(bar, lp(MATCH, WRAP))
            fs.panel.addView(Ui.divider(ctx), lp(MATCH, dp(ctx, 1)))
            Ui.pad(body, 0, 12, 0, 16)
            scroll.addView(body, Ui.flp(MATCH, WRAP))
            fs.panel.addView(scroll, lp(MATCH, 0, 1f))
            fs.panel.addView(Ui.divider(ctx), lp(MATCH, dp(ctx, 1)))
            Ui.pad(footer, 16, 10, 16, 12)
            fs.panel.addView(footer, lp(MATCH, WRAP))
            fs.onDismiss = { onClose?.invoke() }
        }

        fun sub(s: CharSequence?) { subV.text = s; subV.visibility = if (s.isNullOrEmpty()) View.GONE else View.VISIBLE }
        fun close() { fs.dismiss() }
        fun show() { fs.show() }
    }

    /** Footer pair: a ghost (left, weight 1) and a primary (right, weight 1.25), as mock 07/08. */
    fun pair(ctx: Context, row: LinearLayout, ghost: TextView?, primary: TextView?) {
        row.removeAllViews()
        if (ghost != null && primary != null && Ui.hugeText(ctx)) {
            // ed10 (1.0, P-1): at 1.5× and above (Largest 2.0×) two pills side by side leave ~140 dp each at 360 dp —
            // they stack full width, the primary on top (the row's gravity / margins stay the caller's)
            row.orientation = LinearLayout.VERTICAL
            row.addView(primary, lp(MATCH, WRAP))
            row.addView(ghost, lp(MATCH, WRAP).m(ctx, 0, 8, 0, 0))
            return
        }
        row.orientation = LinearLayout.HORIZONTAL
        if (ghost != null) { tight(ghost); row.addView(ghost, lp(0, WRAP, 1f)) }
        if (primary != null) { tight(primary); row.addView(primary, lp(0, WRAP, if (ghost != null) 1.25f else 1f).m(ctx, if (ghost != null) 10 else 0, 0, 0, 0)) }
    }

    /** Pills with 12 dp sides so "Keep editing" + "Save & check" fit one row at 360 dp (pill default: 22 dp). */
    fun tight(b: TextView) { Ui.pad(b, 12, 10, 12, 10); b.minWidth = 0; b.minimumWidth = 0 }

    /** 52 dp result tile (mock 08 .c: 18 r). */
    fun bigTile(ctx: Context, icon: Int, fg: Int, bg: Int): FrameLayout = Controls.tile(ctx, icon, fg, bg, 52, 18f, 26)

    /** 38 dp option tile on surface2 (mock 07 options card). */
    fun optTile(ctx: Context, icon: Int, fg: Int = R.color.cl_text): FrameLayout = Controls.tile(ctx, icon, fg, R.color.cl_surface2, 38, 12f, 20)

    /**
     * Mock 08 output box: always-dark term background (#0a0d11 in both themes), mono 12 sp, "$ command" prompt line in
     * muted, good lines in ok green, problem lines in err red. Collapsed to [OUTPUT_LINES] lines with "Show all"; a copy
     * button copies the prompt + output (the user's own server output; never logged).
     */
    class OutputBox(private val ctx: Context, private val stage: Stage) : LinearLayout(ctx) {
        private val tv = Ui.monoText(ctx, null, 12f, R.color.cl_ws_fg)
        private val more: TextView = Ui.text(ctx, null, Type.BUTTON_SM, R.color.cl_ws_accent)
        private val note: TextView = Ui.text(ctx, null, Type.CAPTION, R.color.cl_ws_muted)
        private var plain = ""
        private var expanded = false
        private var lines = 0

        init {
            orientation = VERTICAL
            background = Ui.round(ctx, Ui.color(ctx, R.color.cl_ws_bg), 16f)
            Ui.pad(this, 14, 6, 4, 8)
            val top = Ui.hbox(ctx).apply { gravity = Gravity.CENTER_VERTICAL }
            val label = Ui.text(ctx, ctx.getString(R.string.ed_sv_output), Type.LABEL, R.color.cl_ws_muted)
            top.addView(label, lp(0, WRAP, 1f))
            val copy = Controls.iconButton(ctx, R.drawable.ic_cl_copy, ctx.getString(R.string.ed_sv_copy_output), R.color.cl_ws_muted) { copy() }
            top.addView(copy, lp(dp(ctx, 48), dp(ctx, 48)))
            addView(top, lp(MATCH, WRAP))
            tv.setLineSpacing(0f, 1.3f)
            tv.textDirection = View.TEXT_DIRECTION_LTR
            addView(tv, lp(MATCH, WRAP).m(ctx, 0, 0, 10, 0))
            note.visibility = View.GONE
            addView(note, lp(MATCH, WRAP).m(ctx, 0, 6, 10, 0))
            more.visibility = View.GONE
            more.gravity = Gravity.CENTER_VERTICAL
            more.minHeight = dp(ctx, 48)
            Ui.clickable(more, 12f, neutral = true) { expanded = !expanded; render() }
            addView(more, lp(WRAP, WRAP))
        }

        private var prompt: String? = null
        private var body = ""

        /** [command] = what the user reads as having run (e.g. "sudo nginx -t"); [truncated] = the engine's 64 KiB cut. */
        fun set(command: String?, output: String?, truncated: Boolean) {
            prompt = command
            val (o, cut) = SaveRules.capOutput(output?.trimEnd())
            body = o
            lines = if (o.isEmpty()) 0 else o.count { it == '\n' } + 1
            plain = listOfNotNull(command?.let { "$ $it" }, o.ifEmpty { null }).joinToString("\n")
            note.text = ctx.getString(R.string.ed_sv_output_cut)
            note.visibility = if (truncated || cut) View.VISIBLE else View.GONE
            expanded = false
            render()
        }

        fun isEmpty(): Boolean = plain.isEmpty()

        private fun render() {
            val sb = SpannableStringBuilder()
            val muted = Ui.color(ctx, R.color.cl_ws_muted)
            val ok = Ui.color(ctx, R.color.cl_ws_ok)
            val err = Ui.color(ctx, R.color.cl_ws_err)
            prompt?.let {
                val s = sb.length; sb.append("$ ").append(it)
                sb.setSpan(ForegroundColorSpan(muted), s, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            val all = if (body.isEmpty()) emptyList() else body.split('\n')
            val shown = if (expanded || all.size <= OUTPUT_LINES) all else all.subList(0, OUTPUT_LINES)
            if (body.isEmpty() && prompt != null) {
                sb.append('\n')
                val s = sb.length; sb.append(ctx.getString(R.string.ed_sv_output_none))
                sb.setSpan(ForegroundColorSpan(muted), s, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            for (line in shown) {
                if (sb.isNotEmpty()) sb.append('\n')
                val s = sb.length; sb.append(line)
                when (SaveRules.tone(line)) {
                    1 -> sb.setSpan(ForegroundColorSpan(ok), s, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    -1 -> sb.setSpan(ForegroundColorSpan(err), s, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
            }
            tv.text = sb
            if (all.size > OUTPUT_LINES) {
                more.visibility = View.VISIBLE
                more.text = if (expanded) ctx.getString(R.string.ed_sv_output_less)
                    else Fmt.plural(ctx, R.plurals.ed_sv_output_all, all.size, all.size)
            } else more.visibility = View.GONE
        }

        private fun copy() {
            val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText(ctx.getString(R.string.ed_sv_output), plain))
            stage.snack(ctx.getString(R.string.ed_sv_output_copied))
        }
    }

    /** Status of one checklist / progress row. */
    enum class Mark { PENDING, RUNNING, OK, FAILED, SKIPPED, INFO }

    /**
     * A 30 dp+ checklist row (mock 08 .st): status glyph · label · muted value on the right. Wraps instead of clipping
     * (zh-TW / 360 dp / large text). Returns the row; [setMark] changes the glyph later (progress).
     */
    class StepRow(ctx: Context, label: CharSequence, value: CharSequence? = null) : LinearLayout(ctx) {
        private val glyph = FrameLayout(ctx)
        val labelV: TextView = Ui.text(ctx, label, Type.BODY_SM, R.color.cl_text)
        val valueV: TextView = Ui.text(ctx, value, Type.CAPTION, R.color.cl_muted)
        var mark: Mark = Mark.PENDING; private set

        init {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(ctx, 34)
            Ui.pad(this, 0, 4, 0, 4)
            addView(glyph, lp(dp(ctx, 22), dp(ctx, 22)).m(ctx, 0, 0, 12, 0))
            labelV.setLineSpacing(0f, 1.15f)
            addView(labelV, lp(0, WRAP, 1f))
            valueV.gravity = Gravity.END
            valueV.maxWidth = dp(ctx, 150)
            valueV.maxLines = 2
            valueV.ellipsize = TextUtils.TruncateAt.END
            if (value.isNullOrEmpty()) valueV.visibility = View.GONE
            addView(valueV, lp(WRAP, WRAP).m(ctx, 10, 0, 0, 0))
            isFocusable = true
            setMark(Mark.PENDING)
        }

        fun value(s: CharSequence?) { valueV.text = s; valueV.visibility = if (s.isNullOrEmpty()) View.GONE else View.VISIBLE; a11y() }

        fun setMark(m: Mark) {
            mark = m
            glyph.removeAllViews()
            val c = context
            val v: View = when (m) {
                Mark.PENDING -> View(c).apply { background = Ui.oval(0, Ui.color(c, R.color.cl_faint), dp(c, 2)) }
                Mark.RUNNING -> com.lulabs.consolu.ui.kit.spinner(c, 18, R.color.cl_accent_text)
                Mark.OK -> Ui.image(c, R.drawable.ic_cl_check_b, R.color.cl_ok, 20)
                Mark.FAILED -> Ui.image(c, R.drawable.ic_cl_alert_b, R.color.cl_err, 20)
                Mark.SKIPPED -> Ui.image(c, R.drawable.ic_cl_minus_b, R.color.cl_faint, 20)
                Mark.INFO -> Ui.image(c, R.drawable.ic_cl_info_b, R.color.cl_info, 20)
            }
            val sz = if (m == Mark.PENDING) dp(c, 12) else if (m == Mark.RUNNING) dp(c, 18) else dp(c, 20)
            glyph.addView(v, Ui.flp(sz, sz, Gravity.CENTER))
            Ui.quiet(v)
            labelV.setTextColor(Ui.color(c, if (m == Mark.PENDING) R.color.cl_muted else R.color.cl_text))
            a11y()
        }

        private fun a11y() {
            val c = context
            val state = c.getString(when (mark) {
                Mark.PENDING -> R.string.ed_sv_mark_pending
                Mark.RUNNING -> R.string.ed_sv_mark_running
                Mark.OK -> R.string.ed_sv_mark_ok
                Mark.FAILED -> R.string.ed_sv_mark_failed
                Mark.SKIPPED -> R.string.ed_sv_mark_skipped
                Mark.INFO -> R.string.ed_sv_mark_info
            })
            contentDescription = SaveUi.spoken(c, labelV.text, valueV.text?.takeIf { valueV.visibility == View.VISIBLE }, state) // fix40 UX39-1
        }
    }

    /**
     * 1.0 fix40 (ux-vc39 UX39-1, BUILD_BRIEF P-2): one TalkBack label from [parts], joined with `cl_a11y_join` (EN ", ",
     * zh-TW 「，」) — never the visible `cl_sep` (" · " / 「・」). A visible separator INSIDE a part ("644 · root") is read as
     * the same pause (settings10's VaultUi rule). Null / blank parts are skipped (A11y.joinAll).
     */
    fun spoken(ctx: Context, vararg parts: CharSequence?): String {
        val join = com.lulabs.consolu.ui.common.A11y.sep(ctx)
        val dot = ctx.getString(R.string.cl_sep)
        return com.lulabs.consolu.ui.common.A11y.joinAll(ctx, parts.map { p -> p?.toString()?.replace(dot, join) })
    }

    /** A plain sentence card (EOL-only, "No changes", local check result) used in Review. */
    fun note(ctx: Context, icon: Int, fg: Int, bg: Int, title: CharSequence, body: CharSequence?): LinearLayout {
        val c = Controls.card(ctx)
        val row = Ui.hbox(ctx).apply { gravity = Gravity.TOP }
        Ui.pad(row, 14, 14, 14, 14)
        row.addView(Controls.tile(ctx, icon, fg, bg, 38, 12f, 20), lp(dp(ctx, 38), dp(ctx, 38)).m(ctx, 0, 0, 12, 0))
        val col = Ui.vbox(ctx)
        col.addView(Ui.text(ctx, title, Type.ROW_TITLE), lp(MATCH, WRAP))
        if (!body.isNullOrEmpty()) col.addView(Ui.text(ctx, body, Type.BODY_SM, R.color.cl_muted).apply { setLineSpacing(0f, 1.2f) }, lp(MATCH, WRAP).m(ctx, 0, 4, 0, 0))
        row.addView(col, lp(0, WRAP, 1f))
        c.addView(row, lp(MATCH, WRAP))
        c.isFocusable = true
        c.contentDescription = spoken(ctx, title, body) // fix40 UX39-1: cl_a11y_join, not cl_sep
        return c
    }
}

package com.lulabs.consolu.ui.edit.save

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.text.Layout
import android.text.SpannableString
import android.text.Spanned
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.text.style.LeadingMarginSpan
import android.text.style.TabStopSpan
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import com.lulabs.consolu.R
import com.lulabs.consolu.core.edit.DiffKind
import com.lulabs.consolu.core.edit.DiffLine
import com.lulabs.consolu.core.edit.DiffResult
import com.lulabs.consolu.core.edit.Hunk
import com.lulabs.consolu.ui.files.model.HangIndent
import com.lulabs.consolu.ui.kit.Controls
import com.lulabs.consolu.ui.kit.Type
import com.lulabs.consolu.ui.kit.Ui
import com.lulabs.consolu.ui.kit.Ui.MATCH
import com.lulabs.consolu.ui.kit.Ui.WRAP
import com.lulabs.consolu.ui.kit.Ui.dp
import com.lulabs.consolu.ui.kit.Ui.lp
import com.lulabs.consolu.ui.kit.Ui.m
import com.lulabs.consolu.ui.common.Fmt

/**
 * Consolu 0.3 "Edit" (lane editor-save): the diff cards of Review (mock 07). One card per hunk: a header row on
 * surface2 ("lines 11–15" · language) and one TextView per diff line. The gutter (line number + −/+) is drawn by a
 * [LeadingMarginSpan] on the line's first row, so a wrapped line's continuation rows hang under its own text (its
 * leading whitespace, [HangIndent]) and never under the gutter; tabs draw at 4-column stops like the viewer. Removed
 * rows sit on err-soft with err text, added rows on ok-soft with ok text; the intraline marks (core/edit DiffLine.marks)
 * are a stronger tint of the same hue. A page holds at most [DiffPager.PAGE_LINES] rows; [showMore] appends the next.
 * Nothing here logs line text.
 *
 * Lane bidi03 (sec-0.3 SHOULD-3 "Trojan Source"): invisible, zero-width and reordering characters (C0/C1 controls,
 * LRE/RLE/PDF/LRO/RLO, the isolates, LRM/RLM/ALM, ZWSP/ZWNJ/ZWJ, WJ, BOM, Hangul fillers, TAG chars …: [InvisibleChars])
 * are drawn as ⟨U+202B⟩ tokens in cl_accent_text (inside an intraline mark they keep the mark's AA colour), so nothing
 * reorders and nothing hides; TalkBack hears "invisible character U+202B". When any hunk line holds one, a note card
 * sits above the first hunk: amber "This change contains invisible characters" if an added line has one, else info.
 */
internal class DiffView(private val ctx: Context, private val diff: DiffResult, private val lang: String) : LinearLayout(ctx) {
    private var cursor = DiffPager.Cursor()
    private val moreBox = Ui.vbox(ctx)
    private val textSp = 12.5f
    private val probe = Ui.monoText(ctx, "", textSp, R.color.cl_text)
    private val charW = probe.paint.measureText("0").coerceAtLeast(1f)
    /** Text width per row: screen − card margins (12 + 12) − gutter; computed per page from the widest number. */
    private val screenW = ctx.resources.displayMetrics.widthPixels.coerceAtMost(dp(ctx, 720))

    private val cDelBg = Ui.over(Ui.color(ctx, R.color.ed_sv_del_bg), Ui.color(ctx, R.color.cl_surface))
    private val cAddBg = Ui.over(Ui.color(ctx, R.color.ed_sv_add_bg), Ui.color(ctx, R.color.cl_surface))
    private val cDelFg = Ui.color(ctx, R.color.ed_sv_del_fg)
    private val cAddFg = Ui.color(ctx, R.color.ed_sv_add_fg)
    private val cDelMark = Ui.color(ctx, R.color.ed_sv_del_mark)
    private val cAddMark = Ui.color(ctx, R.color.ed_sv_add_mark)
    private val cDelMarkFg = Ui.color(ctx, R.color.ed_sv_del_mark_fg)
    private val cAddMarkFg = Ui.color(ctx, R.color.ed_sv_add_mark_fg)
    private val cSame = Ui.color(ctx, R.color.cl_text)
    private val cNum = Ui.color(ctx, R.color.cl_faint)
    private val cCut = Ui.color(ctx, R.color.cl_muted)
    private val cToken = Ui.color(ctx, R.color.cl_accent_text) // ⟨U+202B⟩ outside marks (bidi03; pairs in ui_contrast)

    init {
        orientation = VERTICAL
        invisibleNote()?.let { addView(it, Controls.cardLp(ctx)) } // stays first: showMore inserts before moreBox
        addView(moreBox, lp(MATCH, WRAP))
        showMore()
    }

    /** bidi03: the note above the hunks when any hunk line (all pages, the full text past a cut) holds an invisible char. */
    private fun invisibleNote(): View? {
        var lines = 0; var firstAdd = -1; var firstAny = -1
        for (h in diff.hunks) for (l in h.lines) {
            val cp = InvisibleChars.firstIn(l.text)
            if (cp < 0) continue
            lines++
            if (firstAny < 0) firstAny = cp
            if (l.kind == DiffKind.ADD && firstAdd < 0) firstAdd = cp
        }
        if (lines == 0) return null
        val added = firstAdd >= 0
        val cp = if (added) firstAdd else firstAny
        val title = ctx.getString(if (added) R.string.ed_bidi_title_added else R.string.ed_bidi_title_context)
        val body = if (added) R.plurals.ed_bidi_body_added else R.plurals.ed_bidi_body_context
        val v = if (added) SaveUi.note(ctx, R.drawable.ic_cl_alert, R.color.cl_accent_text, R.color.cl_accent_soft, title,
            Fmt.plural(ctx, body, lines, lines, InvisibleChars.token(cp)))
        else SaveUi.note(ctx, R.drawable.ic_cl_info, R.color.cl_info, R.color.cl_info_soft, title,
            Fmt.plural(ctx, body, lines, lines, InvisibleChars.token(cp)))
        v.contentDescription = SaveUi.spoken(ctx, title, // fix40 UX39-1: cl_a11y_join, not cl_sep
            Fmt.plural(ctx, body, lines, lines, ctx.getString(R.string.ed_bidi_char_a11y, InvisibleChars.codeLabel(cp))))
        return v
    }

    val shownAll: Boolean get() = DiffPager.done(diff.hunks, cursor)

    /** Appends the next page of cards (and the "Show N more" button while more remain). */
    fun showMore() {
        val (parts, next) = DiffPager.page(diff.hunks, cursor)
        val digits = DiffPager.digits(diff.hunks, parts)
        val at = indexOfChild(moreBox)
        var i = 0
        for (p in parts) {
            addView(card(diff.hunks[p.hunk], p, digits), at + i, Controls.cardLp(ctx, 0, 10))
            i++
        }
        cursor = next
        renderMore()
    }

    private fun renderMore() {
        moreBox.removeAllViews()
        if (shownAll) return
        val changed = DiffPager.changedLeft(diff.hunks, cursor)
        val label = Fmt.plural(ctx, R.plurals.ed_sv_show_more, changed, changed)
        val b = Controls.ghost(ctx, label, R.drawable.ic_cl_chevd) { showMore() }
        moreBox.addView(b, lp(MATCH, WRAP).m(ctx, 12, 0, 12, 10))
    }

    private fun card(h: Hunk, p: DiffPager.Part, digits: Int): View {
        val c = Controls.card(ctx, 18f)
        // header: "lines 11–15" · language (mock 07 .hh on surface2)
        val head = Ui.hbox(ctx).apply {
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Ui.color(ctx, R.color.cl_surface2))
            Ui.pad(this, 14, 8, 14, 8)
            minimumHeight = dp(ctx, 36)
        }
        val (a, b) = DiffPager.range(h, p)
        val where = when {
            a == 0 -> ""
            a == b -> ctx.getString(R.string.ed_sv_hunk_line, a)
            else -> ctx.getString(R.string.ed_sv_hunk_lines, a, b)
        }
        val left = Ui.monoText(ctx, if (p.continued) ctx.getString(R.string.ed_sv_hunk_continued, where) else where, 12f, R.color.cl_muted)
        Ui.oneLine(left)
        head.addView(left, lp(0, WRAP, 1f))
        if (lang.isNotEmpty()) head.addView(Ui.oneLine(Ui.text(ctx, lang, Type.LABEL, R.color.cl_muted)), lp(WRAP, WRAP).m(ctx, 10, 0, 0, 0))
        head.contentDescription = if (p.continued) ctx.getString(R.string.ed_sv_hunk_continued, where) else where
        head.isFocusable = true
        c.addView(head, lp(MATCH, WRAP))

        val gutterCols = digits + 2 // number, space, sign
        val gutterW = Math.round(charW * gutterCols) + dp(ctx, 12)
        val textW = screenW - dp(ctx, 24) - gutterW - dp(ctx, 10)
        val rowCols = (textW / charW).toInt()
        val body = Ui.vbox(ctx)
        Ui.pad(body, 0, 4, 0, 6)
        for (i in p.from until p.to) body.addView(row(h.lines[i], digits, gutterW, rowCols), lp(MATCH, WRAP))
        c.addView(body, lp(MATCH, WRAP))
        return c
    }

    private fun row(l: DiffLine, digits: Int, gutterW: Int, rowCols: Int): TextView {
        val tv = Ui.monoText(ctx, null, textSp, R.color.cl_text)
        tv.setLineSpacing(0f, 1.25f)
        Ui.pad(tv, 0, 1, 10, 1)
        val raw = l.text
        val cutAt = InvisibleChars.cutIndex(raw, DiffPager.MAX_LINE_CHARS) // whole code points (no half emoji)
        val cut = cutAt < raw.length
        val shown = if (cut) raw.substring(0, cutAt) else raw
        val more = if (cut) ctx.getString(R.string.ed_sv_line_cut, raw.length - cutAt) else ""
        val inv = InvisibleChars.map(shown) // bidi03: ⟨U+202B⟩ tokens replace invisible chars; marks map through inv.at
        val disp = inv.text
        // saveux03 N5: an empty removed / added line reads "(empty line)" in muted text instead of a bare red/green bar
        val blank = disp.isEmpty() && more.isEmpty()
        val placeholder = if (blank && l.kind != DiffKind.SAME) ctx.getString(R.string.ed_sv_diff_empty_line) else null
        val text = when { placeholder != null -> placeholder; blank -> " "; else -> disp + more }
        val sp = SpannableString(text)
        if (placeholder != null) sp.setSpan(ForegroundColorSpan(cCut), 0, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        val all = Spanned.SPAN_INCLUSIVE_EXCLUSIVE
        val fg: Int; val mark: Int; val markFg: Int; val sign: String; val bg: Int?
        when (l.kind) {
            DiffKind.DEL -> { fg = cDelFg; mark = cDelMark; markFg = cDelMarkFg; sign = "−"; bg = cDelBg }
            DiffKind.ADD -> { fg = cAddFg; mark = cAddMark; markFg = cAddMarkFg; sign = "+"; bg = cAddBg }
            DiffKind.SAME -> { fg = cSame; mark = 0; markFg = cSame; sign = " "; bg = null }
        }
        if (bg != null) tv.setBackgroundColor(bg)
        tv.setTextColor(fg)
        val marked = ArrayList<IntRange>()
        if (l.kind != DiffKind.SAME) for (r in l.marks) {
            val s = inv.at(r.first.coerceIn(0, shown.length)); val e = inv.at((r.last + 1).coerceIn(0, shown.length))
            if (e > s) {
                sp.setSpan(BackgroundColorSpan(mark), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                sp.setSpan(ForegroundColorSpan(markFg), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) // AA on the mark (see lane file)
                marked += s until e
            }
        }
        // tokens: cl_accent_text on the row (AA on surface / del / add rows); inside a mark they keep markFg (AA there)
        var t = 0
        while (t < inv.tokens.size) {
            val ts = inv.tokens[t]; val te = inv.tokens[t + 1]; t += 2
            if (marked.none { ts >= it.first && te - 1 <= it.last }) sp.setSpan(ForegroundColorSpan(cToken), ts, te, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        if (cut) sp.setSpan(ForegroundColorSpan(cCut), disp.length, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        val hang = HangIndent.hangCols(disp, rowCols)
        val num = DiffPager.number(l)
        sp.setSpan(Gutter(if (num > 0) num.toString().padStart(digits) else " ".repeat(digits), sign, gutterW,
            Math.round(hang * charW), if (l.kind == DiffKind.SAME) cNum else cCut, if (l.kind == DiffKind.SAME) cNum else fg), 0, text.length, all)
        val stops = HangIndent.tabStops(disp)
        for (k in 1..stops) sp.setSpan(TabStopSpan.Standard(gutterW + Math.round(k * HangIndent.TAB * charW)), 0, text.length, all)
        tv.text = sp
        tv.contentDescription = ctx.getString(when (l.kind) {
            DiffKind.DEL -> R.string.ed_sv_row_del_a11y
            DiffKind.ADD -> R.string.ed_sv_row_add_a11y
            DiffKind.SAME -> R.string.ed_sv_row_same_a11y
        }, num, spoken(shown, inv).let { if (it.isBlank()) ctx.getString(R.string.ed_sv_row_blank_a11y) else it })
        tv.textDirection = View.TEXT_DIRECTION_LTR
        tv.ellipsize = null
        tv.setHorizontallyScrolling(false)
        tv.breakStrategy = Layout.BREAK_STRATEGY_SIMPLE
        tv.hyphenationFrequency = Layout.HYPHENATION_FREQUENCY_NONE
        return tv
    }

    /** TalkBack text of a row: each token read as "invisible character U+202B" (bidi03). */
    private fun spoken(shown: String, inv: InvisibleChars.Mapped): String =
        if (inv.count == 0) shown
        else InvisibleChars.map(shown) { cp -> " " + ctx.getString(R.string.ed_bidi_char_a11y, InvisibleChars.codeLabel(cp)) + " " }.text

    /**
     * Draws "  13 −" in the margin of a diff line's first row; continuation rows get the gutter plus the hang indent.
     */
    private class Gutter(private val num: String, private val sign: String, private val gutterW: Int, private val hangPx: Int,
                         private val numColor: Int, private val signColor: Int) : LeadingMarginSpan {
        override fun getLeadingMargin(first: Boolean): Int = if (first) gutterW else gutterW + hangPx
        override fun drawLeadingMargin(c: Canvas, p: Paint, x: Int, dir: Int, top: Int, baseline: Int, bottom: Int,
                                       text: CharSequence, start: Int, end: Int, first: Boolean, layout: Layout?) {
            if (!first) return
            val old = p.color
            val pad = p.measureText(" ") * 0.6f
            p.color = numColor
            c.drawText(num, x + pad, baseline.toFloat(), p)
            p.color = signColor
            c.drawText(sign, x + pad + p.measureText("$num "), baseline.toFloat(), p)
            p.color = old
        }
    }

    companion object {
        /**
         * The Review breakdown (empty when nothing changed). saveux03 N9: the first item carries the unit — EN "1 line
         * changed · 2 added", zh 「修改 1 行・新增 2 行」 (verb first) — joined with cl_sep; totals elsewhere (save bar,
         * result sheet) say "N changes" / 「N 處變更」, so 行 only appears in this breakdown.
         */
        fun statsLine(ctx: Context, d: DiffResult): String {
            val s = d.stats
            return SaveRules.statItems(s.changed, s.added, s.removed).mapIndexed { i, (kind, n) ->
                if (i == 0) Fmt.plural(ctx, when (kind) {
                    0 -> R.plurals.ed_sv_stat_first_changed
                    1 -> R.plurals.ed_sv_stat_first_added
                    else -> R.plurals.ed_sv_stat_first_removed
                }, n, n)
                else ctx.getString(when (kind) {
                    0 -> R.string.ed_sv_stat_changed
                    1 -> R.string.ed_sv_stat_added
                    else -> R.string.ed_sv_stat_removed
                }, n)
            }.joinToString(ctx.getString(R.string.cl_sep))
        }

        /**
         * ed10 (1.0, review-ux-0.5 N14): spoken "+a −r" stats — EN "1 line added, 0 lines removed", zh 「新增 1 行，刪除 0 行」
         * (plurals ed_sv_stat_first_added / _removed joined by cl_a11y_join). Also offered to Git's stats rows (tools10,
         * see the design notes REQUEST) in place of p5t_git_stats_a11y's "lines added: 1, removed: 0".
         */
        fun addedRemovedA11y(ctx: Context, added: Int, removed: Int): String {
            val a = added.coerceAtLeast(0); val r = removed.coerceAtLeast(0)
            return Fmt.plural(ctx, R.plurals.ed_sv_stat_first_added, a, a) + ctx.getString(R.string.cl_a11y_join) +
                Fmt.plural(ctx, R.plurals.ed_sv_stat_first_removed, r, r)
        }
    }
}

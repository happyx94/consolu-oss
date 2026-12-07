package com.lulabs.consolu.ui.settings

import android.content.Context
import android.graphics.Paint
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import com.lulabs.consolu.R
import com.lulabs.consolu.term.KeyBarModel
import com.lulabs.consolu.term.KeyBarPrefs
import com.lulabs.consolu.term.TermKeyBar
import com.lulabs.consolu.term.TermRes
import com.lulabs.consolu.term.TermTextScale
import com.lulabs.consolu.ui.common.BaseActivity
import com.lulabs.consolu.ui.kit.CSwitch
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
import com.lulabs.consolu.ui.port.Backend
import com.lulabs.consolu.ui.vault.VaultUi
import com.lulabs.consolu.ui.common.Fmt

/**
 * Key bar editor (Settings → Key bar). Settings.keyBarLayout holds lane term's key ids in order (TermKeyBar
 * vocabulary); empty = automatic (term picks the two-row phone set, or LAYOUT_WIDE at ≥ 560 dp).
 *
 * Layout: a live preview of the bar in the terminal's colours, laid out by term's KeyBarModel exactly as the terminal
 * will draw it on this screen (rows, inverted-T arrows or the compact D-pad), then the "Compact key bar (one row)"
 * switch (term-owned KeyBarPrefs, default off), "On the bar" (ordered; 48 dp move-left / move-right buttons + switch)
 * and "More keys" (switch only). Every change is saved at once; Reset = automatic (the compact switch is kept).
 * The last key on the bar can't be switched off (an empty list would silently mean "automatic").
 * Saved layouts are read through KeyBarModel.migrate (lane ux-fix, M2): blank/duplicate/unknown ids are skipped and the
 * 0.1 editor's seeded default counts as automatic; nothing is written back until the user edits.
 */
class KeyBarEditor(private val act: BaseActivity) {
    private class Item(val id: String, var on: Boolean)

    private val sheet = Sheet(act.stage)
    private val content = Ui.vbox(act)
    private val items = ArrayList<Item>()
    private var auto = true
    /** Called after the compact switch changes (the Settings row summary shows it). */
    var onCompactChanged: (() -> Unit)? = null
    var onDismiss: (() -> Unit)?
        get() = sheet.onDismiss
        set(v) { sheet.onDismiss = v }

    init {
        sheet.header(act.getString(R.string.cl_keybar_title), act.getString(R.string.cl_keybar_body),
            Controls.tile(act, R.drawable.ic_cl_keyboard, R.color.cl_accent_text, R.color.cl_accent_soft, 52, 16f, 26))
        sheet.body.addView(content, lp(MATCH, WRAP))
        val reset = Controls.ghost(act, act.getString(R.string.cl_keybar_reset), R.drawable.ic_cl_undo) { reset() }
        sheet.footer.addView(reset, lp(MATCH, WRAP).m(act, 16, 4, 16, 12))
        load(Backend.stores(act).settings.get().keyBarLayout)
        render()
    }

    fun show() = sheet.show()

    /** Settings changed elsewhere: reload unless it's our own write. */
    fun sync() {
        val cur = Backend.stores(act).settings.get().keyBarLayout
        if ((KeyBarModel.migrate(cur) ?: emptyList<String>()) != savedLayout()) { load(cur); render() }
    }

    private fun load(layout: List<String>) {
        items.clear()
        val migrated: List<String>? = KeyBarModel.migrate(layout)
        auto = migrated == null
        val on = migrated ?: tokens(TermKeyBar.LAYOUT_PHONE)
        for (id in on) items.add(Item(id, true))
        for (id in UNIVERSE) if (on.none { it == id }) items.add(Item(id, false))
    }

    private fun savedLayout(): List<String> = if (auto) emptyList() else items.filter { it.on }.map { it.id }

    private fun save() {
        auto = false
        val layout = items.filter { it.on }.map { it.id }
        Backend.stores(act).settings.update { it.copy(keyBarLayout = layout) }
    }

    private fun reset() {
        Haptics.confirm(content)
        Backend.stores(act).settings.update { it.copy(keyBarLayout = emptyList()) }
        load(emptyList()); render()
        VaultUi.announce(content, act.getString(R.string.vs_keybar_reset_done))
    }

    // ------------------------------------------------------------------------------------------------ render
    private fun render() {
        content.removeAllViews()
        val plan = previewPlan()
        content.addView(preview(plan), lp(MATCH, WRAP).m(act, 12, 0, 12, 4))
        var note = act.getString(if (auto) R.string.vs_keybar_auto_note else R.string.vs_keybar_custom_note)
        if (plan.rows > 1) note += " " + act.getString(R.string.term_kb_wrap_note)
        content.addView(Ui.text(act, note, Type.CAPTION, R.color.cl_muted).apply { setLineSpacing(0f, 1.2f) },
            lp(MATCH, WRAP).m(act, 22, 6, 22, 4))

        // Compact (one row): term-owned pref, open terminals follow it live.
        val compactCard = Controls.card(act)
        val compactSw = CSwitch(act)
        compactSw.isChecked = KeyBarPrefs.isCompact(act)
        compactSw.contentDescription = act.getString(R.string.term_kb_compact_title)
        compactSw.onUserToggle = { _, v ->
            KeyBarPrefs.setCompact(act, v)
            onCompactChanged?.invoke()
            content.postDelayed({ render() }, 180)
        }
        val compactRow = Controls.row(act, act.getString(R.string.term_kb_compact_title), act.getString(R.string.term_kb_compact_desc))
        compactRow.trail(compactSw)
        compactRow.onClick { compactSw.performClick() }
        compactCard.addView(compactRow, lp(MATCH, WRAP))
        content.addView(compactCard, Controls.cardLp(act, 6, 4))

        val on = items.filter { it.on }
        val off = items.filter { !it.on }
        // RC3-06: keys that are switched on but this bar doesn't show (compact Auto keeps 7 keys; a long custom set
        // may not fit) say so on their row instead of silently missing from the preview.
        val shown = plan.cells.map { it.id }.toSet()
        hiddenHint = act.getString(if (plan.compact) R.string.term_kb_not_in_compact else R.string.term_kb_not_on_screen)
        hidden = on.map { it.id }.filter { it !in shown }.toSet()
        content.addView(Controls.section(act, act.getString(R.string.vs_keybar_on)), lp(MATCH, WRAP))
        val onCard = Controls.card(act)
        on.forEachIndexed { i, it ->
            if (i > 0) onCard.addView(Ui.divider(act, 72, 0))
            onCard.addView(row(it, i, on.size), lp(MATCH, WRAP))
        }
        content.addView(onCard, Controls.cardLp(act))
        content.addView(Controls.section(act, act.getString(R.string.vs_keybar_more)), lp(MATCH, WRAP))
        if (off.isEmpty()) {
            content.addView(Ui.text(act, act.getString(R.string.vs_keybar_all_on), Type.BODY_SM, R.color.cl_muted),
                lp(MATCH, WRAP).m(act, 22, 0, 22, 16))
        } else {
            val offCard = Controls.card(act)
            off.forEachIndexed { i, it ->
                if (i > 0) offCard.addView(Ui.divider(act, 72, 0))
                offCard.addView(row(it, -1, 0), lp(MATCH, WRAP))
            }
            content.addView(offCard, Controls.cardLp(act, 0, 12))
        }
    }

    /** RC3-06: ids that are on but not drawn by the current plan, and the hint their rows show. */
    private var hidden: Set<String> = emptySet()
    private var hiddenHint = ""

    /** How the terminal lays the bar out on this screen (full width; Automatic picks its set like term does). */
    private fun previewPlan(): KeyBarModel.Plan {
        val compact = KeyBarPrefs.isCompact(act)
        val w = Ui.widthDp(act).toFloat()
        val ids = if (auto) tokens(KeyBarModel.autoSpec(w, Ui.isLandscape(act), compact)) else items.filter { it.on }.map { it.id }
        return KeyBarModel.plan(ids, w, compact)
    }

    /** The bar as the terminal will draw it, scaled to the sheet (ws tokens: the terminal is always dark). Each key
     *  keeps its share of the width, so rows, the inverted-T arrows and the D-pad look as they will. */
    private fun preview(plan: KeyBarModel.Plan): View {
        val box = Ui.vbox(act)
        box.background = Ui.round(act, Ui.color(act, R.color.cl_ws_bg), 14f)
        Ui.pad(box, 0, 6, 0, 6)
        val pad = KeyBarModel.PAD_SIDE_DP
        for (r in 0 until plan.rows) {
            val row = Ui.hbox(act).apply { gravity = Gravity.CENTER_VERTICAL }
            var x = 0f
            fun space(w: Float) { if (w > 0.5f) row.addView(View(act), lp(0, dp(act, 36), w)) }
            space(pad); x = pad
            for (cell in plan.row(r)) {
                space(cell.x - x)
                // 1.0 settings10r2 (UX10-8): a minimum height, not a fixed 36 dp, so a cell grows if its label needs it.
                val cv = cellView(cell).apply { minimumHeight = dp(act, SettingsText.KEYCAP_MIN_H_DP) }
                row.addView(cv, lp(0, WRAP, cell.w))
                x = cell.x + cell.w
            }
            space(plan.widthDp - x)
            box.addView(row, lp(MATCH, WRAP).m(act, 0, if (r == 0) 0 else 4, 0, 0))
        }
        val ids = plan.cells.map { it.id }.distinct()
        box.contentDescription = act.getString(R.string.vs_keybar_preview_a11y, ids.joinToString(act.getString(R.string.cl_a11y_join)) { name(act, it) })
        box.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        for (i in 0 until box.childCount) Ui.quiet(box.getChildAt(i))
        return box
    }

    private fun cellView(cell: KeyBarModel.Cell): View = when (cell.kind) {
        KeyBarModel.K_LEFT -> capIcon(ARROW_ICONS[0])
        KeyBarModel.K_UP -> capIcon(ARROW_ICONS[1])
        KeyBarModel.K_DOWN -> capIcon(ARROW_ICONS[2])
        KeyBarModel.K_RIGHT -> capIcon(ARROW_ICONS[3])
        KeyBarModel.K_DPAD -> capIcon(R.drawable.term_ic_dpad) // RC3-06: one glyph, as the terminal draws its D-pad
        else -> if (cell.id == "kbd") capIcon(R.drawable.ic_cl_keyboard)
            else if (cell.id == KeyBarModel.SNIP) capIcon(R.drawable.ic_cl_snippet) // 0.4 net04: Snippets key
            else cap(capLabel(act, cell.id), isLiteral(cell.id)).apply { contentDescription = name(act, cell.id) }
    }

    /**
     * 1.0 P-1 (settings10, settings10r2 UX10-8): the preview is a scaled picture of the bar (each key its share of the width,
     * cells at least 36 dp tall). Its cap labels are sized exactly like the terminal's key bar: TermKeyBar's 13 sp / 15 sp
     * through term10's TermRes.cappedSpPx(…, TermTextScale.KEY_LABEL_MAX) — they follow Text size up to 1.3× — and a label
     * still wider than its cell shrinks to fit (≥ 70 %, TermTextScale.fit) before it ellipsizes at the end, as the terminal
     * does. The picture stays one TalkBack item listing every key ([preview]); each cap keeps the key's full name as its
     * description (quiet), and the rows below carry the readable, fully scaled names.
     */
    private fun cap(label: CharSequence, mono: Boolean): TextView {
        val px = TermRes.cappedSpPx(act, if (mono) SettingsText.KEYCAP_MONO_SP else SettingsText.KEYCAP_PREVIEW_SANS_SP, TermTextScale.KEY_LABEL_MAX)
        return FitCapText(act, px).apply {
            text = label
            if (mono) typeface = Ui.mono(act)
            else Type.apply(this, Type.Style(SettingsText.KEYCAP_PREVIEW_SANS_SP, 600))
            setTextSize(TypedValue.COMPLEX_UNIT_PX, px)
            setTextColor(Ui.color(act, R.color.cl_ws_chip_text))
            includeFontPadding = false
            gravity = Gravity.CENTER
            Ui.oneLine(this)
            Ui.pad(this, 2, 0, 2, 0)
            background = Ui.round(act, Ui.color(act, R.color.cl_ws_chip), 8f, Ui.color(act, R.color.cl_ws_chip_line))
            Ui.quiet(this)
        }
    }

    /**
     * 1.0 settings10r2 (UX10-8): a preview cap label that shrinks to fit its cell like TermKeyBar's keys
     * (TermTextScale.fit, never below FIT_MIN_FRACTION of [basePx]); what still doesn't fit ellipsizes at the end. Fitted
     * only on an EXACTLY width (the weight pass), so a WRAP pre-measure never flips the size back and forth.
     */
    private class FitCapText(ctx: Context, private val basePx: Float) : TextView(ctx) {
        private val probe = Paint()
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            if (View.MeasureSpec.getMode(widthMeasureSpec) == View.MeasureSpec.EXACTLY) {
                val room = (View.MeasureSpec.getSize(widthMeasureSpec) - compoundPaddingLeft - compoundPaddingRight).toFloat()
                probe.set(paint); probe.textSize = basePx
                val s = TermTextScale.fit(basePx, probe.measureText(text.toString()), room, basePx * TermTextScale.FIT_MIN_FRACTION)
                if (s != textSize) setTextSize(TypedValue.COMPLEX_UNIT_PX, s)
            }
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        }
    }

    private fun capIcon(res: Int): View = Controls.tile(act, res, R.color.cl_ws_chip_text, R.color.cl_ws_chip, 36, 8f, 18).apply {
        background = Ui.round(act, Ui.color(act, R.color.cl_ws_chip), 8f, Ui.color(act, R.color.cl_ws_chip_line))
    }

    private fun row(item: Item, index: Int, count: Int): View {
        val r = Ui.hbox(act).apply { gravity = Gravity.CENTER_VERTICAL }
        Ui.pad(r, 12, 4, 4, 4)
        r.minimumHeight = dp(act, 56)
        // Key cap (surface2 box; mono for literal characters).
        // RC3-06: the arrow pad is an icon (the text 「←↑↓→」 wrapped and clipped in the 48 dp tile, worse at 1.3x).
        val icon = when (item.id) {
            "kbd" -> R.drawable.ic_cl_keyboard; "arrows" -> R.drawable.term_ic_dpad; KeyBarModel.SNIP -> R.drawable.ic_cl_snippet; else -> 0
        }
        val capV = if (icon != 0) Ui.image(act, icon, R.color.cl_text, if (icon == R.drawable.term_ic_dpad) 22 else 20).apply {
            scaleType = android.widget.ImageView.ScaleType.CENTER
        } else (if (isLiteral(item.id)) Ui.monoText(act, capLabel(act, item.id), SettingsText.KEYCAP_MONO_SP, R.color.cl_text)
            else Ui.text(act, capLabel(act, item.id), Type.Style(SettingsText.KEYCAP_ROW_SANS_SP, 600), R.color.cl_text)).apply {
            gravity = Gravity.CENTER
            // 1.0 settings10r2 (UX10-8): the cap is a picture of the key, sized like the terminal's key bar (capped sp:
            // follows Text size up to 1.3×); one line ending in "…" past KEYCAP_ROW_MAX_W_DP (0.5 was one line with no
            // ellipsis: a hard cut), so the key's name beside it keeps its room; the full name is its description.
            setTextSize(TypedValue.COMPLEX_UNIT_PX, TermRes.cappedSpPx(act,
                if (isLiteral(item.id)) SettingsText.KEYCAP_MONO_SP else SettingsText.KEYCAP_ROW_SANS_SP, TermTextScale.KEY_LABEL_MAX))
            Ui.oneLine(this)
            maxWidth = dp(act, SettingsText.KEYCAP_ROW_MAX_W_DP)
            contentDescription = name(act, item.id)
        }
        capV.background = Ui.round(act, Ui.color(act, R.color.cl_surface2), 10f)
        Ui.quiet(capV)
        // 1.0 P-1 (settings10): a text cap grows (min 48 x 36 dp) instead of clipping "PgUp" / 「片段」 in a fixed 48 x 36 dp
        // box at 2.0x; icon caps keep the fixed box.
        if (icon != 0) r.addView(capV, lp(dp(act, 48), dp(act, SettingsText.KEYCAP_MIN_H_DP)))
        else {
            capV.minimumWidth = dp(act, 48); capV.minimumHeight = dp(act, SettingsText.KEYCAP_MIN_H_DP)
            Ui.pad(capV, 6, 2, 6, 2)
            r.addView(capV, lp(WRAP, WRAP))
        }
        // 1.0 P-1 (settings10): names and the hint wrap freely (maxLines = 2 without an ellipsis clipped at 2.0x / 360 dp).
        val nameV = Ui.text(act, name(act, item.id), Type.BODY, R.color.cl_text)
        Ui.quiet(nameV)
        val nm = name(act, item.id)
        val notShown = item.on && item.id in hidden
        if (notShown) {
            val col = Ui.vbox(act)
            col.addView(nameV, lp(MATCH, WRAP))
            val hintV = Ui.text(act, hiddenHint, Type.CAPTION, R.color.cl_muted)
            Ui.quiet(hintV)
            col.addView(hintV, lp(MATCH, WRAP).m(act, 0, 2, 0, 0))
            r.addView(col, lp(0, WRAP, 1f).m(act, 12, 0, 4, 0))
        } else {
            r.addView(nameV, lp(0, WRAP, 1f).m(act, 12, 0, 4, 0))
        }
        if (item.on) {
            val left = Controls.iconButton(act, R.drawable.ic_cl_chevl, act.getString(R.string.cl_keybar_move_up, nm), R.color.cl_muted) { move(item, -1) }
            val right = Controls.iconButton(act, R.drawable.ic_cl_chevr, act.getString(R.string.cl_keybar_move_down, nm), R.color.cl_muted) { move(item, +1) }
            setEnabled(left, index > 0); setEnabled(right, index < count - 1)
            r.addView(left); r.addView(right)
        }
        val sw = CSwitch(act)
        sw.isChecked = item.on
        sw.contentDescription = if (notShown) act.getString(R.string.term_kb_hidden_a11y, nm, hiddenHint) else nm
        sw.onUserToggle = { s, v -> toggle(item, v, s) }
        r.addView(sw)
        return r
    }

    private fun setEnabled(v: View, on: Boolean) { v.isEnabled = on; v.alpha = if (on) 1f else 0.3f }

    private fun move(item: Item, d: Int) {
        val on = items.filter { x -> x.on }
        val i = on.indexOf(item); val j = i + d
        if (i < 0 || j < 0 || j >= on.size) return
        val a = items.indexOf(on[i]); val b = items.indexOf(on[j])
        items[a] = on[j]; items[b] = on[i]
        Haptics.tick(content)
        save(); render()
        VaultUi.announce(content, act.getString(R.string.vs_keybar_moved, name(act, item.id), j + 1, on.size))
    }

    private fun toggle(item: Item, v: Boolean, sw: CSwitch) {
        if (!v && items.count { x -> x.on } <= 1) {
            sw.isChecked = true
            Haptics.reject(sw)
            act.stage.snack(act.getString(R.string.vs_keybar_need_one))
            return
        }
        item.on = v
        // Newly enabled keys go to the end of the bar; disabled ones join "More keys" in catalogue order.
        items.remove(item)
        if (v) {
            val lastOn = items.indexOfLast { x -> x.on }
            items.add(lastOn + 1, item)
        } else {
            val off = items.filter { x -> !x.on }.map { x -> x.id }
            val rank = UNIVERSE.indexOf(item.id).let { r -> if (r < 0) Int.MAX_VALUE else r }
            val before = off.indexOfFirst { id -> UNIVERSE.indexOf(id).let { r -> if (r < 0) Int.MAX_VALUE else r } > rank }
            if (before < 0) items.add(item) else items.add(items.indexOfFirst { x -> x.id == off[before] }, item)
        }
        save()
        // Re-render after the switch animation so the toggle is seen before the row moves.
        content.postDelayed({ render() }, 180)
    }

    companion object {
        /** Keys the editor offers, in catalogue order (TermKeyBar.LAYOUT_WIDE + del / ins + 0.4 net04's Snippets key, off by default). */
        val UNIVERSE: List<String> = (tokens(TermKeyBar.LAYOUT_WIDE) + listOf("del", "ins", KeyBarModel.SNIP)).distinct()

        private fun tokens(spec: String): List<String> = spec.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }

        /** Same glyphs lane term draws for the arrow keys (left, up, down, right). */
        private val ARROW_ICONS = intArrayOf(R.drawable.ic_cl_chevl, R.drawable.ic_cl_chevu, R.drawable.ic_cl_chevd, R.drawable.ic_cl_chevr)

        private val LITERALS = setOf("|", "/", "~", "-")
        private fun isLiteral(id: String) = id in LITERALS || (id.length == 1 && !id[0].isLetterOrDigit())

        fun capLabel(ctx: Context, id: String): String = when (id) {
            "esc" -> ctx.getString(R.string.vs_cap_esc)
            "tab" -> ctx.getString(R.string.vs_cap_tab)
            "ctrl" -> ctx.getString(R.string.vs_cap_ctrl)
            "alt" -> ctx.getString(R.string.vs_cap_alt)
            "home" -> ctx.getString(R.string.vs_cap_home)
            "end" -> ctx.getString(R.string.vs_cap_end)
            "pgup" -> ctx.getString(R.string.vs_cap_pgup)
            "pgdn" -> ctx.getString(R.string.vs_cap_pgdn)
            "del" -> ctx.getString(R.string.vs_cap_del)
            "ins" -> ctx.getString(R.string.vs_cap_ins)
            KeyBarModel.SNIP -> ctx.getString(R.string.cn_key_snip)
            else -> if (id.length >= 2 && id[0] == 'f' && id.substring(1).all { it.isDigit() }) id.uppercase() else id
        }

        /** Spoken / listed name (lane term's a11y strings, read-only). */
        fun name(ctx: Context, id: String): String = when (id) {
            "esc" -> ctx.getString(R.string.term_key_esc)
            "tab" -> ctx.getString(R.string.term_key_tab)
            "ctrl" -> ctx.getString(R.string.term_key_ctrl)
            "alt" -> ctx.getString(R.string.term_key_alt)
            "home" -> ctx.getString(R.string.term_key_home)
            "end" -> ctx.getString(R.string.term_key_end)
            "pgup" -> ctx.getString(R.string.term_key_pgup)
            "pgdn" -> ctx.getString(R.string.term_key_pgdn)
            "del" -> ctx.getString(R.string.term_key_del)
            "ins" -> ctx.getString(R.string.term_key_ins)
            "arrows" -> ctx.getString(R.string.vs_keybar_arrows)
            "kbd" -> ctx.getString(R.string.term_kb_toggle)
            KeyBarModel.SNIP -> ctx.getString(R.string.cn_key_snip_name)
            else -> ctx.getString(R.string.term_key_char, capLabel(ctx, id))
        }

        /** Settings row value: "Automatic" or "9 keys" (+ " · one row" when compact). Reads through migrate. */
        fun summary(ctx: Context, layout: List<String>): String {
            val ids = KeyBarModel.migrate(layout)
            val base = if (ids == null) ctx.getString(R.string.vs_keybar_auto)
                else Fmt.plural(ctx, R.plurals.vs_keybar_count, ids.size, ids.size)
            return if (KeyBarPrefs.isCompact(ctx)) ctx.getString(R.string.term_kb_summary_compact, base) else base
        }
    }
}

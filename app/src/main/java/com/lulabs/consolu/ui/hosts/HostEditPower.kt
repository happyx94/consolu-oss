package com.lulabs.consolu.ui.hosts

import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.lulabs.consolu.R
import com.lulabs.consolu.core.model.ForwardSpec
import com.lulabs.consolu.core.model.Host
import com.lulabs.consolu.data.AppStores
import com.lulabs.consolu.ui.common.BaseActivity
import com.lulabs.consolu.ui.common.Fmt
import com.lulabs.consolu.ui.kit.Controls
import com.lulabs.consolu.ui.kit.FieldGroup
import com.lulabs.consolu.ui.kit.FieldRow
import com.lulabs.consolu.ui.kit.FlowRow
import com.lulabs.consolu.ui.kit.Haptics
import com.lulabs.consolu.ui.kit.Sheet
import com.lulabs.consolu.ui.kit.Type
import com.lulabs.consolu.ui.kit.Ui
import com.lulabs.consolu.ui.kit.Ui.MATCH
import com.lulabs.consolu.ui.kit.Ui.WRAP
import com.lulabs.consolu.ui.kit.Ui.dp
import com.lulabs.consolu.ui.kit.Ui.lp
import com.lulabs.consolu.ui.kit.Ui.m

/*
 * Lane ui04-hosts (0.4): the Host edit sections added for "Power" — Jump route hops, tags, port forwards — as small
 * view holders the activity places (HostEditActivity keeps the state machine, save and validation).
 */

/** Inline error line under a section (cl_err caption, announced when set). */
internal fun sectionError(act: BaseActivity): TextView = Ui.text(act, null, Type.CAPTION, R.color.cl_err).apply {
    setLineSpacing(0f, 1.2f)
    visibility = View.GONE
    accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
}

internal fun TextView.showError(msg: CharSequence?) {
    text = msg
    visibility = if (msg.isNullOrEmpty()) View.GONE else View.VISIBLE
}

/**
 * Route = Jump: the "Via" hops (P-5: 1–3 saved hosts, none of them on a Jump route, never this host), a live chain line
 * "Phone → bastion → target", reorder / remove per hop, "Add jump host" → a sheet of the hosts that can be a hop.
 */
internal class JumpSection(private val act: BaseActivity, private val stores: AppStores, private val selfId: String,
                           private val targetLabel: () -> String, private val onChange: () -> Unit) {
    val view: LinearLayout = Ui.vbox(act)
    private val card = FieldGroup(act)
    private val chain = Ui.text(act, null, Type.BODY_SM, R.color.cl_text).apply { setLineSpacing(0f, 1.2f) }
    private val rows = Ui.vbox(act)
    private val addRow = Controls.Row(act)
    private val hopWarn = Ui.text(act, null, Type.CAPTION, R.color.cl_accent_text).apply { setLineSpacing(0f, 1.2f); visibility = View.GONE }
    var via: List<String> = emptyList()
        private set

    init {
        val head = Ui.hbox(act).apply { gravity = Gravity.CENTER_VERTICAL }
        Ui.pad(head, 16, 12, 16, 12)
        head.addView(Ui.image(act, R.drawable.ic_cl_hop, R.color.cl_accent_text, 18), lp(dp(act, 18), dp(act, 18)))
        head.addView(chain, lp(0, WRAP, 1f).m(act, 10, 0, 0, 0))
        head.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        card.add(head)
        card.add(rows)
        addRow.title.text = act.getString(R.string.p4h_jump_add)
        addRow.lead(Controls.tile(act, R.drawable.ic_cl_plus, R.color.cl_accent_text, R.color.cl_accent_soft, 36, 12f, 18), 36, 12)
        addRow.onClick { pickSheet() }
        card.add(addRow)
        view.addView(card, lp(MATCH, WRAP))
        view.addView(hopWarn, lp(MATCH, WRAP).m(act, 10, 6, 10, 0))
    }

    fun set(v: List<String>) { via = v; render() }

    /** Re-draws hops + chain; call when the name / address changes too (the chain line ends with the target). */
    fun render() {
        rows.removeAllViews()
        via.forEachIndexed { i, id -> rows.addView(hopRow(i, id, stores.hosts.get(id)), lp(MATCH, WRAP)) }
        refreshChain()
        val full = via.size >= JumpChain.MAX
        addRow.sub(act.getString(if (full) R.string.p4h_jump_add_full else R.string.p4h_jump_add_sub, JumpChain.MAX), false)
        addRow.isEnabled = !full
        addRow.alpha = if (full) 0.6f else 1f
        addRow.contentDescription = act.getString(R.string.p4h_jump_add) + act.getString(R.string.cl_a11y_join) + addRow.sub.text
        // P-5: a host other hosts jump through can't use a Jump route itself (said here, refused on save).
        val users = stores.hosts.usingAsHop(selfId)
        if (users.isNotEmpty()) {
            hopWarn.text = act.getString(R.string.p4h_jump_is_hop_warn, users.joinToString(act.getString(R.string.p4h_list_sep)) { it.displayName })
            hopWarn.visibility = View.VISIBLE
        } else hopWarn.visibility = View.GONE
    }

    /** Only the chain line "Phone → bastion → target" (cheap; the activity calls it as the name / address is typed). */
    fun refreshChain() {
        val hops = via.map { stores.hosts.get(it)?.displayName ?: act.getString(R.string.p4h_jump_missing_short) }
        val parts = listOf(act.getString(R.string.p4h_jump_phone)) + hops + targetLabel()
        chain.text = if (via.isEmpty()) act.getString(R.string.p4h_jump_chain_empty) else parts.joinToString(" → ")
        chain.contentDescription = if (via.isEmpty()) chain.text
            else act.getString(R.string.p4h_jump_chain_a11y, parts.joinToString(act.getString(R.string.p4h_jump_chain_a11y_sep)))
    }

    /**
     * One hop (ux-0.4 N16, polish04): number and name sit on the buttons' 48 dp band; the hop's "address · Cloudflare" line
     * runs UNDER the name and the buttons, so it no longer shares the narrow space beside them (at 360 dp with 2+ hops: 140 dp
     * before, 268 dp now). Both lines ellipsize at the end. The children keep the old order (number, name, address, buttons),
     * so TalkBack still reads name, address, Move up, Move down, Remove; the buttons keep their 48 dp height.
     */
    private fun hopRow(i: Int, id: String, h: Host?): View {
        val r = FrameLayout(act)
        Ui.pad(r, 12, 6, 4, 6)
        r.minimumHeight = dp(act, 60)
        val band = dp(act, 48) // the buttons' height; the number and the name are centred on it
        val textStart = 28 + 12 // number (28 dp) + gap
        val num = Ui.text(act, (i + 1).toString(), Type.Style(13f, 700), R.color.cl_accent_text).apply {
            gravity = Gravity.CENTER
            background = Ui.round(act, Ui.over(Ui.color(act, R.color.cl_accent_soft), Ui.color(act, R.color.cl_surface)), 14f)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        r.addView(num, Ui.flp(dp(act, 28), dp(act, 28), Gravity.START or Gravity.TOP).m(act, 0, 10, 0, 0))
        val many = via.size > 1
        val buttonsW = if (many) 44 + 44 + 48 else 48
        val title = if (h != null) Ui.oneLine(Ui.text(act, h.displayName, Type.ROW_TITLE))
            else Ui.oneLine(Ui.text(act, act.getString(R.string.p4h_jump_missing), Type.ROW_TITLE, R.color.cl_err))
        title.gravity = Gravity.START or Gravity.CENTER_VERTICAL
        r.addView(title, Ui.flp(MATCH, band, Gravity.START or Gravity.TOP).m(act, textStart, 0, buttonsW + 4, 0))
        if (h != null) {
            val addr = Ui.oneLine(Ui.monoText(act, Fmt.address(h) + routeSuffix(h), 12f, R.color.cl_muted))
            // Right under the name's line (grows with the font scale), never above the 24 dp icons' bottom edge (band − 12 dp).
            val top = maxOf(band - dp(act, 12), (band + title.lineHeight) / 2 + dp(act, 2))
            r.addView(addr, Ui.flp(MATCH, WRAP, Gravity.START or Gravity.TOP).also {
                it.setMargins(dp(act, textStart), top, dp(act, 12), 0)
            })
        }
        val name = h?.displayName ?: act.getString(R.string.p4h_jump_missing_short)
        val up = Controls.iconButton(act, R.drawable.ic_cl_chevu, act.getString(R.string.p4h_jump_up_a11y, name), R.color.cl_muted) {
            via = JumpChain.move(via, i, -1); render(); onChange(); rows.getChildAt(i - 1)?.requestFocus()
        }
        val down = Controls.iconButton(act, R.drawable.ic_cl_chevd, act.getString(R.string.p4h_jump_down_a11y, name), R.color.cl_muted) {
            via = JumpChain.move(via, i, +1); render(); onChange()
        }
        val rm = Controls.iconButton(act, R.drawable.ic_cl_x, act.getString(R.string.p4h_jump_remove_a11y, name), R.color.cl_muted) {
            Haptics.tick(rows); via = JumpChain.remove(via, i); render(); onChange()
        }
        // Keep the columns aligned: a hop that can't move that way shows an empty slot, not a dead button.
        up.visibility = if (i > 0) View.VISIBLE else View.INVISIBLE
        down.visibility = if (i < via.size - 1) View.VISIBLE else View.INVISIBLE
        val buttons = Ui.hbox(act)
        if (many) { buttons.addView(up, lp(dp(act, 44), band)); buttons.addView(down, lp(dp(act, 44), band)) }
        buttons.addView(rm, lp(dp(act, 48), band))
        r.addView(buttons, Ui.flp(WRAP, band, Gravity.END or Gravity.TOP))
        return r
    }

    /** " · Cloudflare" for a hop that goes through Access (the chain's first leg starts there). */
    private fun routeSuffix(h: Host): String =
        if (HostTiles.isAccess(h)) act.getString(R.string.cl_sep) + act.getString(R.string.cl_route_cf_short) else ""

    private fun pickSheet() {
        if (via.size >= JumpChain.MAX) { Haptics.reject(addRow); return }
        val sh = Sheet(act.stage)
        sh.header(act.getString(R.string.p4h_jump_pick_title), act.getString(R.string.p4h_jump_pick_sub))
        val list = JumpChain.candidates(stores.hosts.all(), selfId, via)
        if (list.isEmpty()) {
            sh.body.addView(Ui.text(act, act.getString(R.string.p4h_jump_pick_empty), Type.BODY_SM, R.color.cl_muted).apply {
                setLineSpacing(0f, 1.25f)
            }, lp(MATCH, WRAP).m(act, 24, 0, 24, 18))
        } else {
            val g = FieldGroup(act)
            for (h in list) {
                val row = Controls.Row(act)
                row.title.text = h.displayName
                row.sub(Fmt.address(h) + routeSuffix(h), true)
                row.lead(HostTiles.tile(act, h, 36, 12f, 18), 36, 12)
                row.onClick { sh.dismiss(); via = JumpChain.add(via, h.id); render(); onChange() }
                g.add(row)
            }
            sh.body.addView(g, FieldGroup.lpCard(act, 14))
        }
        sh.show()
    }
}

/** Tags: chips with remove, an "Add a tag" field (≤ 8 tags, ≤ 24 characters; commas split), suggestions in use elsewhere. */
internal class TagsSection(private val act: BaseActivity, private val stores: AppStores, private val onChange: () -> Unit) {
    val view: LinearLayout = Ui.vbox(act)
    private val card = FieldGroup(act)
    private val chips = FlowRow(act, 6, 2)
    private val chipsBox = FrameLayout(act)
    private val field = FieldRow(act, act.getString(R.string.p4h_tags_add_label))
        .input(android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS)
        .hint(act.getString(R.string.p4h_tags_add_hint))
    private val sugg = FlowRow(act, 6, 2)
    private val suggBox = Ui.vbox(act)
    var tags: List<String> = emptyList()
        private set

    init {
        Ui.pad(chipsBox, 12, 8, 12, 8)
        chipsBox.addView(chips, Ui.flp(MATCH, WRAP))
        card.add(chipsBox)
        field.trail(Controls.smallPrimary(act, act.getString(R.string.cl_add)) { addTyped() })
        // fix19 table: an ime(DONE, add) field, like the group sheet's "New group".
        field.ime(EditorInfo.IME_ACTION_DONE) { addTyped() }
        field.edit.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) { field.error(null); renderSuggestions() }
        })
        card.add(field)
        Ui.pad(suggBox, 12, 4, 12, 8)
        suggBox.addView(Ui.text(act, act.getString(R.string.p4h_tags_suggest), Type.LABEL, R.color.cl_muted), lp(MATCH, WRAP).m(act, 4, 4, 0, 2))
        suggBox.addView(sugg, lp(MATCH, WRAP))
        card.add(suggBox)
        view.addView(card, lp(MATCH, WRAP))
    }

    fun set(t: List<String>) { tags = t; render() }

    private fun addTyped() {
        val r = HostTags.addAll(tags, field.value)
        if (r.added.isNotEmpty()) { tags = r.tags; field.setValue(""); render(); onChange(); Haptics.tick(field) }
        when (r.status) {
            HostTags.Status.OK -> {}
            HostTags.Status.EMPTY -> if (r.added.isEmpty()) field.error(act.getString(R.string.p4h_tags_err_empty))
            HostTags.Status.TOO_LONG -> field.error(act.getString(R.string.p4h_tags_err_long, HostTags.MAX_LEN))
            HostTags.Status.DUPLICATE -> field.error(act.getString(R.string.p4h_tags_err_dup))
            HostTags.Status.FULL -> field.error(act.getString(R.string.p4h_tags_err_full, HostTags.MAX_TAGS))
        }
        if (r.status != HostTags.Status.OK) Haptics.reject(field)
    }

    private fun render() {
        chips.removeAllViews()
        if (tags.isEmpty()) {
            chips.addView(Ui.text(act, act.getString(R.string.p4h_tags_none), Type.BODY_SM, R.color.cl_muted).apply {
                minHeight = dp(act, 40); gravity = Gravity.CENTER_VERTICAL; Ui.pad(this, 4, 0, 4, 0)
            }, android.view.ViewGroup.MarginLayoutParams(WRAP, WRAP))
        }
        for (t in tags) chips.addView(tagChip(t), android.view.ViewGroup.MarginLayoutParams(WRAP, WRAP))
        field.helper(act.getString(R.string.p4h_tags_count, tags.size, HostTags.MAX_TAGS))
        field.setEnabledField(tags.size < HostTags.MAX_TAGS)
        renderSuggestions()
    }

    private fun renderSuggestions() {
        sugg.removeAllViews()
        val list = if (tags.size >= HostTags.MAX_TAGS) emptyList() else HostTags.suggest(stores.hosts.tags(), tags, field.value)
        for (s in list) sugg.addView(suggestChip(s), android.view.ViewGroup.MarginLayoutParams(WRAP, WRAP))
        suggBox.visibility = if (list.isEmpty()) View.GONE else View.VISIBLE
        // The hairline above the suggestions goes with them.
        (card.getChildAt(card.indexOfChild(suggBox) - 1))?.visibility = suggBox.visibility
    }

    /** "web ×" pill (32 dp) inside a 48 dp target; tap removes. */
    private fun tagChip(t: String): View {
        val pill = Ui.text(act, t, Type.BADGE, R.color.cl_text).apply {
            gravity = Gravity.CENTER_VERTICAL; maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            Ui.pad(this, 12, 0, 8, 0); minHeight = dp(act, 32)
            background = Ui.round(act, Ui.color(act, R.color.cl_surface2), 16f)
            val d = Ui.icon(act, R.drawable.ic_cl_x, R.color.cl_muted); val sz = dp(act, 14); d.setBounds(0, 0, sz, sz)
            setCompoundDrawablesRelative(null, null, d, null); compoundDrawablePadding = dp(act, 6)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        return target(pill, act.getString(R.string.p4h_tags_remove_a11y, t)) {
            Haptics.tick(pill); tags = tags.filter { it != t }; render(); onChange()
        }
    }

    private fun suggestChip(t: String): View {
        val pill = Ui.text(act, act.getString(R.string.p4h_tags_suggest_chip, t), Type.BADGE, R.color.cl_accent_text).apply {
            gravity = Gravity.CENTER_VERTICAL; maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            Ui.pad(this, 12, 0, 12, 0); minHeight = dp(act, 32)
            background = Ui.round(act, Ui.over(Ui.color(act, R.color.cl_accent_soft), Ui.color(act, R.color.cl_surface)), 16f)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        return target(pill, act.getString(R.string.p4h_tags_add_a11y, t)) {
            val r = HostTags.add(tags, t)
            if (r.status == HostTags.Status.OK) { tags = r.tags; field.setValue(""); render(); onChange(); Haptics.tick(pill) }
            else Haptics.reject(pill)
        }
    }

    private fun target(pill: View, desc: String, onTap: () -> Unit): View = FrameLayout(act).apply {
        minimumHeight = dp(act, 48)
        addView(pill, Ui.flp(WRAP, WRAP, Gravity.CENTER_VERTICAL))
        background = Ui.ripple(act, null, 16f, true)
        isClickable = true; isFocusable = true
        contentDescription = desc
        setOnClickListener { onTap() }
    }
}

/** Port forwards: one row per forward ("Local 8080 → localhost:80" / "SOCKS 1080"), tap = edit sheet, "Add port forward". */
internal class ForwardsSection(private val act: BaseActivity, private val onChange: () -> Unit) {
    val view: LinearLayout = Ui.vbox(act)
    private val card = FieldGroup(act)
    val error: TextView = sectionError(act)
    var forwards: List<ForwardSpec> = emptyList()
        private set

    init {
        view.addView(card, lp(MATCH, WRAP))
        view.addView(error, lp(MATCH, WRAP).m(act, 10, 6, 10, 0))
    }

    fun set(f: List<ForwardSpec>) { forwards = f; render() }

    private fun render() {
        card.removeAllViews()
        for (f in forwards) {
            val row = Controls.Row(act)
            row.title.text = HostForwards.title(act, f)
            row.title.typeface = Ui.mono(act)
            HostForwards.sub(act, f)?.let { row.sub(it, false) }
            row.lead(Controls.tile(act, if (f.kind == com.lulabs.consolu.core.model.ForwardKind.DYNAMIC) R.drawable.ic_cl_globe else R.drawable.ic_p4h_forward,
                R.color.cl_info, R.color.cl_info_soft, 36, 12f, 18), 36, 12)
            row.trail(Ui.image(act, R.drawable.ic_cl_chevr, R.color.cl_faint, 18))
            row.onClick { edit(f) }
            row.contentDescription = HostForwards.a11y(act, f)
            card.add(row)
        }
        val add = Controls.Row(act)
        add.title.text = act.getString(R.string.p4h_fwd_add)
        val full = forwards.size >= ForwardSpec.MAX_PER_HOST
        add.sub(act.getString(if (full) R.string.p4h_fwd_add_full else R.string.p4h_fwd_add_sub, ForwardSpec.MAX_PER_HOST), false)
        add.lead(Controls.tile(act, R.drawable.ic_cl_plus, R.color.cl_accent_text, R.color.cl_accent_soft, 36, 12f, 18), 36, 12)
        add.onClick {
            if (forwards.size >= ForwardSpec.MAX_PER_HOST) { Haptics.reject(add); return@onClick }
            HostForwards.editSheet(act, null, forwards, onSave = { s -> forwards = forwards + s; render(); onChange(); error.showError(null) })
        }
        add.alpha = if (full) 0.6f else 1f
        card.add(add)
    }

    private fun edit(f: ForwardSpec) {
        HostForwards.editSheet(act, f, forwards, onSave = { s ->
            forwards = forwards.map { if (it.id == f.id) s else it }; render(); onChange(); error.showError(null)
        }, onDelete = {
            val before = forwards
            forwards = forwards.filter { it.id != f.id }; render(); onChange()
            act.stage.snack(act.getString(R.string.p4h_fwd_deleted, HostForwards.title(act, f)), act.getString(R.string.cl_undo), 8_000L,
                onAction = { forwards = before; render(); onChange() })
        })
    }
}

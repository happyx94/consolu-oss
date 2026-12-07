package com.lulabs.consolu.ui.importer

import android.content.Context
import android.view.Gravity
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.TextView
import com.lulabs.consolu.R
import com.lulabs.consolu.core.model.Route
import com.lulabs.consolu.core.power.ImportItem
import com.lulabs.consolu.core.power.ImportPlan
import com.lulabs.consolu.ui.common.BaseActivity
import com.lulabs.consolu.ui.common.Fmt
import com.lulabs.consolu.ui.files.model.Names
import com.lulabs.consolu.ui.hosts.HostBadges
import com.lulabs.consolu.ui.hosts.HostSnacks
import com.lulabs.consolu.ui.kit.Controls
import com.lulabs.consolu.ui.kit.FieldGroup
import com.lulabs.consolu.ui.kit.FieldRow
import com.lulabs.consolu.ui.kit.FlowRow
import com.lulabs.consolu.ui.kit.Haptics
import com.lulabs.consolu.ui.kit.Type
import com.lulabs.consolu.ui.kit.Ui
import com.lulabs.consolu.ui.kit.Ui.MATCH
import com.lulabs.consolu.ui.kit.Ui.WRAP
import com.lulabs.consolu.ui.kit.Ui.dp
import com.lulabs.consolu.ui.kit.Ui.lp
import com.lulabs.consolu.ui.kit.Ui.m
import com.lulabs.consolu.ui.kit.groupLabel
import com.lulabs.consolu.ui.port.Backend

/**
 * Lane ui04-hosts (0.4, POWER_CONTRACT §4): the Import preview. One row per alias: checkbox, name, address, route badge
 * (Jump names its hops), "Already in Hosts" for duplicates (unchecked), a "N notes" chip that expands into plain-words
 * warnings, an inline User field for rows without one. File-level notes + the ignored-keywords summary sit above the
 * list. "Import N hosts" (pinned footer) saves them in one write → snackbar with Undo that removes exactly those hosts.
 *
 * Dependencies (lane decision D6): checking a row also checks the new hosts it jumps through; unchecking a row unchecks
 * the rows that jump through it. [ImportPlan.resolve] still adds any missing hop (reported, never silently).
 */
object ImportPreview {
    class Source(val label: String, val skippedKeys: Int = 0, val includedFiles: Int = 0)

    /** Ignored keywords named in the file-level note; the rest are counted (secfix04). */
    private const val MAX_KEYWORDS_SHOWN = 12

    /** secfix04 I-4: an alias as shown — hidden characters (bidi overrides, zero-width, controls) drawn as U+FFFD. */
    private fun shown(alias: String): String = Names.visible(alias)

    private class RowState(val item: ImportItem) {
        var checked = false
        lateinit var box: CheckBoxView
        var user: FieldRow? = null
        /** ux-0.4 N9 (ux04fix): "Adds a second copy" under a duplicate's address, shown while it is ticked. */
        var dupNote: TextView? = null
        lateinit var row: View
    }

    fun show(act: BaseActivity, plan: ImportPlan, source: Source, onImported: () -> Unit = {}) {
        val c: Context = act
        val zh = Fmt.isZh(c)
        val page = ImportPage(act.stage, c.getString(R.string.p4h_imp_title))
        val rows = LinkedHashMap<String, RowState>()
        val importable = plan.items.filter { it.valid || it.needsUser }
        page.sub(Fmt.plural(c, R.plurals.p4h_imp_found, plan.items.size, plan.items.size, source.label))

        // ---- file-level notes + ignored keywords
        val notes = ArrayList<String>()
        for (w in plan.warnings.distinctBy { it.code }) notes.add(w.message(zh))
        if (source.skippedKeys > 0) notes.add(Fmt.plural(c, R.plurals.p4h_imp_keys_skipped, source.skippedKeys, source.skippedKeys))
        if (source.includedFiles > 0) notes.add(Fmt.plural(c, R.plurals.p4h_imp_included, source.includedFiles, source.includedFiles))
        if (plan.ignoredKeywords.isNotEmpty()) {
            val sorted = plan.ignoredKeywords.entries.sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key.lowercase() })
            // secfix04: a long tail is summarised ("…, and N more") so the note stays one short card.
            var list = sorted.take(MAX_KEYWORDS_SHOWN)
                .joinToString(c.getString(R.string.p4h_list_sep)) { if (it.value > 1) c.getString(R.string.p4h_imp_kw_count, it.key, it.value) else it.key }
            val rest = sorted.size - MAX_KEYWORDS_SHOWN
            if (rest > 0) list = Fmt.plural(c, R.plurals.p4h_imp_kw_more, rest, list, rest)
            notes.add(c.getString(R.string.p4h_imp_ignored, list))
        }
        // secfix04 I-2: lines whose first word isn't a keyword are only counted — never echoed (could be any file's text).
        if (plan.unreadableLines > 0) notes.add(Fmt.plural(c, R.plurals.p4h_imp_unreadable, plan.unreadableLines, plan.unreadableLines))
        if (notes.isNotEmpty()) {
            val card = Ui.vbox(c).apply {
                background = Ui.round(c, Ui.color(c, R.color.cl_surface), Ui.R_FIELD, Ui.color(c, R.color.cl_line))
                Ui.pad(this, 16, 12, 16, 12)
            }
            for (n in notes) card.addView(bullet(c, n), lp(MATCH, WRAP).m(c, 0, 2, 0, 2))
            page.body.addView(card, FieldGroup.lpCard(c, 6))
        }

        if (plan.items.isEmpty()) {
            page.body.addView(Ui.text(c, c.getString(R.string.p4h_imp_none), Type.BODY, R.color.cl_muted).apply {
                gravity = Gravity.CENTER; setLineSpacing(0f, 1.25f)
            }, lp(MATCH, WRAP).m(c, 32, 40, 32, 0))
            page.footer.addView(Controls.ghost(c, c.getString(R.string.cl_close)) { page.close() }, lp(MATCH, WRAP))
            page.show()
            return
        }

        page.body.addView(groupLabel(c, c.getString(R.string.p4h_imp_hosts_label)), lp(MATCH, WRAP))
        val list = FieldGroup(c)
        page.body.addView(list, FieldGroup.lpCard(c, 0))

        val cta = Controls.primary(c, "") { }
        fun count(): Int = rows.values.count { it.checked }
        fun renderCta() {
            val n = count()
            cta.text = if (n == 0) c.getString(R.string.p4h_imp_cta_none) else Fmt.plural(c, R.plurals.p4h_imp_cta, n, n)
            cta.isEnabled = n > 0
            cta.alpha = if (n > 0) 1f else 0.5f
        }
        fun setChecked(alias: String, on: Boolean, cascade: Boolean) {
            val st = rows[alias] ?: return
            if (st.checked == on) return
            st.checked = on
            st.box.set(on)
            st.user?.visibility = if (on) View.VISIBLE else View.GONE
            st.dupNote?.visibility = if (on) View.VISIBLE else View.GONE // ux-0.4 N9
            if (!cascade) return
            if (on) st.item.viaAliases.forEach { setChecked(it, true, true) }
            else rows.values.filter { alias in it.item.viaAliases }.forEach { setChecked(it.item.alias, false, true) }
        }

        for (item in plan.items) {
            val st = RowState(item)
            rows[item.alias] = st
            st.row = itemRow(c, plan, item, st, onToggle = { on ->
                val deps = if (on) emptyList() else rows.values.filter { it.checked && item.alias in it.item.viaAliases }.map { it.item.alias }
                setChecked(item.alias, on, true); renderCta(); Haptics.tick(list)
                // D6: say which rows went with it (they jump through this one), so nothing changes silently.
                if (deps.isNotEmpty()) act.stage.snack(c.getString(R.string.p4h_imp_deps_off, deps.joinToString(c.getString(R.string.p4h_list_sep)) { shown(it) }, shown(item.alias)))
            })
            list.add(st.row)
        }
        // Defaults: everything importable that isn't a duplicate (and not a needs-user hop nobody selected? those stay on:
        // the user field shows and asks). secfix04 I-3: a host whose proxy couldn't be used (it would connect directly)
        // starts unchecked; its row says so.
        for (item in importable) if (item.duplicateOf == null && !item.downgraded) setChecked(item.alias, true, false)
        renderCta()

        cta.setOnClickListener {
            // Users typed inline; a checked needs-user row without one is the only blocker (asked right there).
            val users = HashMap<String, String>()
            var firstMissing: FieldRow? = null
            for (st in rows.values) {
                val f = st.user ?: continue
                f.error(null)
                if (!st.checked) continue
                val u = f.value.trim()
                if (u.isEmpty()) { f.error(c.getString(R.string.p4h_imp_user_needed)); if (firstMissing == null) firstMissing = f }
                else if (u.any { it.isWhitespace() || it == '@' }) { f.error(c.getString(R.string.cl_err_user_required)); if (firstMissing == null) firstMissing = f }
                else users[st.item.alias] = u
            }
            val fm = firstMissing
            if (fm != null) {
                Haptics.reject(cta)
                fm.edit.requestFocus()
                page.scroll.post { page.scroll.smoothScrollTo(0, (top(fm, page.body) - dp(c, 24)).coerceAtLeast(0)) }
                return@setOnClickListener
            }
            val selected = rows.values.filter { it.checked }.map { it.item.alias }
            val sel = plan.resolve(selected, users)
            // A hop added only because a selected host goes through it, still without a user, can't be saved.
            val blank = sel.hosts.filter { it.username.isBlank() }
            if (blank.isNotEmpty()) {
                for (a in sel.autoAdded) setChecked(a, true, false)
                renderCta()
                Haptics.reject(cta)
                act.stage.snack(c.getString(R.string.p4h_imp_hop_needs_user, blank.joinToString(c.getString(R.string.p4h_list_sep)) { it.displayName }))
                return@setOnClickListener
            }
            val stores = Backend.stores(c)
            val saved = stores.hosts.saveAll(sel.hosts)
            val ids = saved.map { it.id }
            Haptics.confirm(cta)
            page.close()
            onImported()
            HostSnacks.show(act, Fmt.plural(c, R.plurals.p4h_imp_done, ids.size, ids.size), c.getString(R.string.cl_undo),
                onAction = { stores.hosts.removeAll(ids) })
        }
        page.footer.addView(cta, lp(MATCH, WRAP))
        page.show()
    }

    private fun top(v: View, root: View): Int {
        var y = 0; var p: View? = v
        while (p != null && p !== root) { y += p.top; p = p.parent as? View }
        return y
    }

    private fun bullet(c: Context, s: CharSequence): View {
        val r = Ui.hbox(c).apply { gravity = Gravity.TOP }
        // 1.0 P-1 (settings10): the bullet column grows with Text size (min 14 dp) instead of a fixed 14 dp.
        r.addView(Ui.text(c, "•", Type.BODY_SM, R.color.cl_muted).apply {
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO; minWidth = dp(c, 14); setPadding(0, 0, dp(c, 4), 0)
        }, lp(WRAP, WRAP))
        r.addView(Ui.text(c, s, Type.BODY_SM, R.color.cl_text).apply { setLineSpacing(0f, 1.2f) }, lp(0, WRAP, 1f))
        return r
    }

    /** One alias: [✓] name / address · badges · "2 notes ▾" + inline user field + expandable warnings. */
    private fun itemRow(c: Context, plan: ImportPlan, item: ImportItem, st: RowState, onToggle: (Boolean) -> Unit): View {
        val wrap = Ui.vbox(c)
        val head = Ui.hbox(c).apply { gravity = Gravity.TOP }
        Ui.pad(head, 6, 10, 14, 10)
        head.minimumHeight = dp(c, 64)
        val usable = item.valid || item.needsUser
        st.box = CheckBoxView(c)
        val boxFrame = FrameLayout(c)
        boxFrame.addView(st.box, Ui.flp(dp(c, 22), dp(c, 22), Gravity.CENTER))
        head.addView(boxFrame, lp(dp(c, 48), dp(c, 44)))
        val col = Ui.vbox(c)
        col.addView(Ui.oneLine(Ui.text(c, shown(item.alias), Type.ROW_TITLE)), lp(MATCH, WRAP))
        col.addView(Ui.oneLine(Ui.monoText(c, item.host.address, 12.5f, R.color.cl_muted)), lp(MATCH, WRAP).m(c, 0, 2, 0, 0))
        // ux-0.4 N9 (ux04fix): ticking a duplicate saves a second host — say so while it is ticked (starts unticked).
        if (item.duplicateOf != null) {
            val dn = Ui.text(c, c.getString(R.string.p4h_imp_dup_adds), Type.CAPTION, R.color.cl_access).apply {
                setLineSpacing(0f, 1.2f); visibility = View.GONE; accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            }
            st.dupNote = dn
            col.addView(dn, lp(MATCH, WRAP).m(c, 0, 4, 0, 0))
        }
        // ux-0.4 N10 (ux04fix): why a row can't be imported, inline (first note); the toggle keeps all of them.
        if (!usable) item.warnings.firstOrNull()?.let { w ->
            col.addView(Ui.text(c, w.message(Fmt.isZh(c)), Type.CAPTION, R.color.cl_err).apply { setLineSpacing(0f, 1.2f) },
                lp(MATCH, WRAP).m(c, 0, 4, 0, 0))
        }
        // secfix04 I-3: said on the row itself, not only inside the collapsed notes.
        if (item.downgraded) col.addView(Ui.text(c, c.getString(R.string.p4h_imp_direct_warn), Type.CAPTION, R.color.cl_err).apply {
            setLineSpacing(0f, 1.2f)
        }, lp(MATCH, WRAP).m(c, 0, 4, 0, 0))
        val badges = FlowRow(c, 6, 6)
        badges.addView(HostBadges.route(c, item.host), android.view.ViewGroup.MarginLayoutParams(WRAP, WRAP))
        val via = (item.host.route as? Route.Jump)?.via.orEmpty()
        val viaNames = via.map { id -> plan.items.firstOrNull { it.host.id == id }?.alias?.let { shown(it) } ?: Backend.stores(c).hosts.get(id)?.displayName ?: "?" }
        if (viaNames.isNotEmpty()) badges.addView(Controls.badge(c, c.getString(R.string.p4h_imp_via, viaNames.joinToString(" → ")), Controls.Tone.TAG),
            android.view.ViewGroup.MarginLayoutParams(WRAP, WRAP))
        if (item.duplicateOf != null) badges.addView(Controls.badge(c, c.getString(R.string.p4h_imp_dup), Controls.Tone.TAG, R.drawable.ic_cl_copy),
            android.view.ViewGroup.MarginLayoutParams(WRAP, WRAP))
        if (item.fromProxyJump) badges.addView(Controls.badge(c, c.getString(R.string.p4h_imp_from_jump), Controls.Tone.TAG),
            android.view.ViewGroup.MarginLayoutParams(WRAP, WRAP))
        if (item.host.forwards.isNotEmpty()) badges.addView(Controls.badge(c,
            Fmt.plural(c, R.plurals.p4h_imp_forwards, item.host.forwards.size, item.host.forwards.size), Controls.Tone.INFO,
            R.drawable.ic_p4h_forward), android.view.ViewGroup.MarginLayoutParams(WRAP, WRAP))
        if (!usable) badges.addView(Controls.badge(c, c.getString(R.string.p4h_imp_cant), Controls.Tone.ERR, R.drawable.ic_cl_alert),
            android.view.ViewGroup.MarginLayoutParams(WRAP, WRAP))
        col.addView(badges, lp(MATCH, WRAP).m(c, 0, 8, 0, 0))
        head.addView(col, lp(0, WRAP, 1f).m(c, 2, 0, 0, 0))
        wrap.addView(head, lp(MATCH, WRAP))

        // Warnings: "2 notes ▾" → plain-words list (detail appended when it helps: the keyword / file / value).
        val warns = item.warnings
        val zh = Fmt.isZh(c)
        if (warns.isNotEmpty()) {
            val box = Ui.vbox(c).apply { visibility = View.GONE }
            Ui.pad(box, 56, 0, 16, 10)
            for (w in warns) box.addView(bullet(c, w.message(zh) + (if (w.detail.isNotBlank() && w.detail.length <= 80) c.getString(R.string.p4h_imp_detail, w.detail) else "")),
                lp(MATCH, WRAP).m(c, 0, 2, 0, 2))
            val toggle = Controls.textButton(c, Fmt.plural(c, R.plurals.p4h_imp_notes, warns.size, warns.size), R.color.cl_accent_text, Type.BADGE) { v ->
                val open = box.visibility != View.VISIBLE
                box.visibility = if (open) View.VISIBLE else View.GONE
                v.stateDescription = c.getString(if (open) R.string.p4h_imp_notes_open else R.string.p4h_imp_notes_closed)
            }
            toggle.stateDescription = c.getString(R.string.p4h_imp_notes_closed)
            toggle.gravity = Gravity.CENTER_VERTICAL or Gravity.START
            col.addView(toggle, lp(WRAP, WRAP))
            wrap.addView(box, lp(MATCH, WRAP))
        }

        if (item.needsUser) {
            val f = FieldRow(c, c.getString(R.string.p4h_imp_user_label), mono = true).plainAscii().hint(c.getString(R.string.p4h_imp_user_hint))
                .ime(android.view.inputmethod.EditorInfo.IME_ACTION_DONE) // fix19 default listener: Enter hides the keyboard
            f.helper(c.getString(R.string.p4h_imp_user_helper))
            f.visibility = View.GONE
            st.user = f
            val holder = FrameLayout(c)
            holder.addView(f, Ui.flp(MATCH, WRAP))
            Ui.pad(holder, 44, 0, 4, 6)
            wrap.addView(holder, lp(MATCH, WRAP))
        }

        // The row (not the 22 dp box) is the 48 dp+ target; TalkBack reads it as one checkbox.
        if (usable) {
            Ui.clickable(head, 0f, neutral = true) { onToggle(!st.checked) }
            head.accessibilityDelegate = object : View.AccessibilityDelegate() {
                override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    info.className = android.widget.CheckBox::class.java.name
                    info.isCheckable = true
                    info.isChecked = st.checked
                }
            }
        } else {
            st.box.disabled()
            head.isClickable = false
        }
        val desc = listOfNotNull(shown(item.alias), item.host.address,
            HostBadges.routeA11y(c, item.host) { id -> plan.items.firstOrNull { it.host.id == id }?.alias?.let { shown(it) } ?: Backend.stores(c).hosts.get(id)?.displayName },
            if (item.downgraded) c.getString(R.string.p4h_imp_direct_warn) else null,
            if (item.duplicateOf != null) c.getString(R.string.p4h_imp_dup) else null,
            if (!usable) c.getString(R.string.p4h_imp_cant) else null,
            if (warns.isNotEmpty()) Fmt.plural(c, R.plurals.p4h_imp_notes, warns.size, warns.size) else null,
        ).joinToString(c.getString(R.string.cl_a11y_join))
        head.contentDescription = desc
        Ui.quiet(col); Ui.quiet(boxFrame)
        return wrap
    }
}

/** A 22 dp check box drawn like the kit (no AndroidX): off = outline, on = accent fill + check; the row speaks the state. */
internal class CheckBoxView(ctx: Context) : FrameLayout(ctx) {
    private val mark = Ui.image(ctx, R.drawable.ic_cl_check, R.color.cl_on_accent, 16)
    private var on = false

    init {
        addView(mark, Ui.flp(dp(ctx, 16), dp(ctx, 16), Gravity.CENTER))
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        set(false)
    }

    fun set(v: Boolean) {
        on = v
        // On: cl_accent fill with a cl_accent_text edge (the edge carries the 3:1 against the card in light theme).
        background = if (v) Ui.round(context, Ui.color(context, R.color.cl_accent), 6f, Ui.color(context, R.color.cl_accent_text), 1.5f)
            else Ui.round(context, Ui.color(context, R.color.cl_surface), 6f, Ui.color(context, R.color.cl_muted), 2f)
        mark.visibility = if (v) View.VISIBLE else View.INVISIBLE
    }

    fun disabled() {
        background = Ui.round(context, Ui.color(context, R.color.cl_surface2), 6f, Ui.color(context, R.color.cl_line))
        mark.visibility = View.INVISIBLE
    }
}

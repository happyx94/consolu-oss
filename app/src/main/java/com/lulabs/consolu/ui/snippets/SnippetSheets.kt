package com.lulabs.consolu.ui.snippets

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.SystemClock
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import com.lulabs.consolu.R
import com.lulabs.consolu.core.model.Host
import com.lulabs.consolu.core.model.Snippet
import com.lulabs.consolu.core.power.SnippetTemplate
import com.lulabs.consolu.service.ConnectFailure
import com.lulabs.consolu.service.ExecOutput
import com.lulabs.consolu.service.FailureCause
import com.lulabs.consolu.service.SessionState
import com.lulabs.consolu.ui.common.BaseActivity
import com.lulabs.consolu.ui.common.Fmt
import com.lulabs.consolu.ui.hosts.HostColors
import com.lulabs.consolu.ui.hosts.HostTiles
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
import com.lulabs.consolu.ui.kit.spinner
import com.lulabs.consolu.ui.port.Backend

/** Lane ui04-power (0.4): shared snippet actions (Snippets tab + editor + workspace). */
object SnippetActions {
    /** Delete + Undo snack (restores the exact snippet, usage counters included). */
    fun delete(act: BaseActivity, s: Snippet) {
        val st = Backend.stores(act).snippets
        if (!st.delete(s.id)) return
        Haptics.confirm(act.stage)
        act.stage.snack(act.getString(R.string.p4p_snip_deleted), act.getString(R.string.cl_undo), 8000L, onAction = {
            if (st.get(s.id) == null) st.upsert(s)
        })
    }

    /** A saved copy "<name> (copy)" (SnippetStore.duplicate), with an Edit action on the snack. */
    fun duplicate(act: BaseActivity, s: Snippet) {
        val copy = try { Backend.stores(act).snippets.duplicate(s.id, act.getString(R.string.p4p_snip_copy_suffix)) } catch (e: Exception) { null }
        if (copy == null) { act.stage.snack(act.getString(R.string.p4p_snip_save_failed)); return }
        act.stage.snack(act.getString(R.string.p4p_snip_duplicated), act.getString(R.string.cl_edit), 8000L, onAction = {
            Backend.stores(act).snippets.get(copy.id)?.let { SnippetEditor.open(act, it) }
        })
    }

    /**
     * "Run on…": the hosts this snippet is for, connected ones first. A host with a CONNECTED session runs it once
     * (variables sheet first when it has any) and shows the output; the others are greyed "Connect first" (a tap offers
     * Connect, never connects by itself).
     */
    fun runOn(act: BaseActivity, s: Snippet) {
        val c = act
        val sm = Backend.sessions(c)
        val sessions = sm.sessions()
        val saved = Backend.stores(c).hosts.sorted().filter { s.appliesTo(it.id) }
        // Quick-connect sessions (hosts that aren't saved) can run global snippets too.
        val adHoc = if (s.isGlobal) sessions.filter { it.isLive && saved.none { h -> h.id == it.host.id } }.map { it.host }.distinctBy { it.id } else emptyList()
        fun liveId(h: Host): String? = sessions.lastOrNull { it.host.id == h.id && it.state == SessionState.CONNECTED }?.id
        val all = (saved + adHoc).sortedWith(compareBy<Host>({ liveId(it) == null }, { it.displayName.lowercase() }))
        val sh = Sheet(act.stage)
        sh.header(c.getString(R.string.p4p_run_title, s.name), c.getString(R.string.p4p_run_sub))
        if (all.none { liveId(it) != null }) {
            val note = Ui.vbox(c)
            Ui.pad(note, 24, 0, 24, 10)
            note.addView(Ui.text(c, c.getString(R.string.p4p_run_none_title), Type.ROW_TITLE), lp(MATCH, WRAP))
            note.addView(Ui.text(c, c.getString(R.string.p4p_run_none_body), Type.BODY_SM, R.color.cl_muted).apply { setLineSpacing(0f, 1.2f) },
                lp(MATCH, WRAP).m(c, 0, 4, 0, 0))
            sh.body.addView(note, lp(MATCH, WRAP))
        }
        val card = Controls.card(c)
        all.forEachIndexed { i, h ->
            if (i > 0) card.addView(Ui.divider(c, 68), lp(MATCH, Math.max(1, dp(c, 1f))))
            val sid = liveId(h)
            val row = Ui.hbox(c).apply { gravity = Gravity.CENTER_VERTICAL; minimumHeight = dp(c, 64) }
            Ui.pad(row, 14, 10, 14, 10)
            row.addView(HostTiles.tile(c, h, 40, 13f, 20), lp(dp(c, 40), dp(c, 40)).m(c, 0, 0, 14, 0))
            val texts = Ui.vbox(c)
            // ux-0.4 S5 (ux04fix): the host colour pill before the name, so "this is prod" shows where the command runs.
            val nameV = Ui.oneLine(Ui.text(c, h.displayName, Type.ROW_TITLE))
            h.color?.let { hc ->
                nameV.setCompoundDrawablesRelative(HostColors.pillDrawable(c, HostColors.res(hc)), null, null, null)
                nameV.compoundDrawablePadding = dp(c, 8)
            }
            val nameA11y = listOfNotNull(h.displayName, HostColors.a11yName(c, h.color)).joinToString(c.getString(R.string.cl_a11y_join))
            texts.addView(nameV, lp(MATCH, WRAP))
            texts.addView(Ui.oneLine(Ui.monoText(c, Fmt.address(h), 12.5f, R.color.cl_muted)), lp(MATCH, WRAP).m(c, 0, 2, 0, 0))
            row.addView(texts, lp(0, WRAP, 1f))
            if (sid != null) {
                row.addView(Ui.image(c, R.drawable.ic_p4p_play, R.color.cl_accent_text, 20), lp(dp(c, 20), dp(c, 20)).m(c, 8, 0, 6, 0))
                row.contentDescription = nameA11y + c.getString(R.string.cl_a11y_join) + c.getString(R.string.cl_state_connected)
                Ui.clickable(row, 0f, true) {
                    Haptics.tap(it); sh.dismiss()
                    SnippetSheets.runOnce(act, s, h, sid)
                }
            } else {
                // Greyed but still a target: muted texts (≥ 4.5:1 on surface, no alpha fade) + "Connect first".
                (texts.getChildAt(0) as TextView).setTextColor(Ui.color(c, R.color.cl_muted))
                row.addView(Ui.text(c, c.getString(R.string.p4p_run_connect_first), Type.CAPTION, R.color.cl_muted), lp(WRAP, WRAP).m(c, 8, 0, 4, 0))
                row.contentDescription = nameA11y + c.getString(R.string.cl_a11y_join) + c.getString(R.string.p4p_run_connect_first)
                Ui.clickable(row, 0f, true) {
                    Haptics.reject(it)
                    act.stage.snack(c.getString(R.string.p4p_run_connect_snack, h.displayName), c.getString(R.string.cl_connect),
                        onAction = { sh.dismiss(); act.flow.connect(h) })
                }
            }
            Ui.quiet(texts)
            card.addView(row, lp(MATCH, WRAP))
        }
        if (all.isNotEmpty()) sh.body.addView(card, Controls.cardLp(c, 0, 10))
        sh.footer.addView(Controls.ghost(c, c.getString(R.string.cl_cancel)) { sh.dismiss() }, lp(MATCH, WRAP).m(c, 20, 4, 20, 10))
        sh.show()
    }
}

/**
 * Lane ui04-power (0.4): the snippet sheets — the workspace picker, the variables sheet (live preview, Insert / Run),
 * the one-off exec run + output sheet. Nothing ever runs without a tap on Run (P-6); Insert never presses Enter.
 */
object SnippetSheets {
    /**
     * Builtins for [h] (POWER_CONTRACT §3): host.name / host.address / host.user / host.port — each one shell word
     * (sec-0.4 SN-2: [SnippetText.quoteBuiltins]), for the terminal, the preview and the one-off exec alike.
     * ux-0.4 S2 (ux04fix): host.address = the bare [Host.hostname] (was [Host.address] = user@host[:port]).
     */
    fun builtins(h: Host): Map<String, String> =
        SnippetText.quoteBuiltins(SnippetTemplate.builtinsFor(h.displayName, h.hostname, h.username, h.port))

    /** The mono "Will type" box (surface2, 12 r; cl_text on surface2: 15.6:1 light / 12.9:1 dark, lane file). */
    fun previewBox(c: Context): TextView = Ui.monoText(c, null, 13f, R.color.cl_text).apply {
        background = Ui.round(c, Ui.color(c, R.color.cl_surface2), 12f)
        Ui.pad(this, 14, 10, 14, 10)
        setLineSpacing(0f, 1.15f)
        maxLines = 12; ellipsize = TextUtils.TruncateAt.END
    }

    enum class Mode { TERMINAL, EXEC }

    // ------------------------------------------------------------------------------------------------ picker
    /**
     * The workspace picker for [host] (POWER_CONTRACT §4): search; this host's snippets, then global ones, each by last
     * use. A tap does the snippet's own action (Insert, or Run when "Run on tap") — through the variables sheet when it
     * has variables or would run line by line; ⋮ always opens that sheet. [bracketed] = the terminal has bracketed
     * paste on NOW; [type] types the rendered text ([run] = then Enter; the last flag = whether the user was told each
     * line runs — sec-0.4 SN-3, so the typing side can ask again when the shell's paste mode changed since).
     */
    fun picker(act: BaseActivity, host: Host, bracketed: () -> Boolean, type: (Snippet, String, Boolean, Boolean) -> Unit): Sheet {
        val c = act
        val st = Backend.stores(c).snippets
        val sh = Sheet(act.stage)
        sh.header(c.getString(R.string.p4p_ws_snippets), c.getString(R.string.p4p_pick_sub, host.displayName))
        val search = SnipSearch(c, noAutoFocus = true)
        val list = Ui.vbox(c)
        val ordered = st.forHost(host.id)
        if (ordered.size > 4) sh.body.addView(search, lp(MATCH, WRAP).m(c, 16, 0, 16, 6))
        sh.body.addView(list, lp(MATCH, WRAP))

        fun use(s: Snippet, run: Boolean) {
            val rendered = SnippetTemplate.render(s.body, emptyMap(), builtins(host))
            sh.dismiss()
            // A direct tap only happens when it doesn't run line by line (needsSheet) — nothing was promised otherwise.
            type(s, rendered, run, false)
        }
        /** The variables sheet; what it told the user (its "Runs N lines" note) travels with the tap (SN-3). */
        fun sheet(s: Snippet) = sheetFor(act, s, host, bracketed(), type)
        fun open(s: Snippet) {
            if (SnippetText.needsSheet(s, bracketed()) ) {
                sh.dismiss()
                sheet(s)
            } else use(s, s.sendEnter)
        }
        fun row(s: Snippet): View {
            val r = Ui.hbox(c).apply { gravity = Gravity.CENTER_VERTICAL; minimumHeight = dp(c, 64) }
            Ui.pad(r, 14, 8, 4, 8)
            r.addView(Controls.tile(c, R.drawable.ic_cl_snippet, R.color.cl_accent_text, R.color.cl_accent_soft, 36, 12f, 18),
                lp(dp(c, 36), dp(c, 36)).m(c, 0, 0, 12, 0))
            val t = Ui.vbox(c)
            val titleRow = Ui.hbox(c).apply { gravity = Gravity.CENTER_VERTICAL }
            titleRow.addView(Ui.oneLine(Ui.text(c, s.name, Type.ROW_TITLE)), lp(0, WRAP, 1f))
            if (s.sendEnter) titleRow.addView(Controls.badge(c, c.getString(R.string.p4p_snip_badge_run), Controls.Tone.ACCENT, R.drawable.ic_p4p_play),
                lp(WRAP, WRAP).m(c, 6, 0, 0, 0))
            t.addView(titleRow, lp(MATCH, WRAP))
            t.addView(Ui.oneLine(Ui.monoText(c, SnippetText.firstLine(s.body), 12.5f, R.color.cl_muted)), lp(MATCH, WRAP).m(c, 0, 2, 0, 0))
            r.addView(t, lp(0, WRAP, 1f))
            val more = Controls.iconButton(c, R.drawable.ic_cl_more, c.getString(R.string.p4p_pick_more, s.name), R.color.cl_muted) {
                Haptics.tap(it); sh.dismiss(); sheet(s)
            }
            r.addView(more, lp(dp(c, 48), dp(c, 48)))
            Ui.quiet(t)
            r.contentDescription = listOf(s.name, SnippetText.firstLine(s.body)).joinToString(c.getString(R.string.cl_a11y_join))
            Ui.clickable(r, 0f, true) { Haptics.tap(it); open(s) }
            Ui.a11yActions(r, click = c.getString(if (s.sendEnter) R.string.p4p_run else R.string.p4p_insert))
            return r
        }
        fun render(q: String) {
            list.removeAllViews()
            val (own, global) = SnippetText.forPicker(ordered, host.id, q)
            if (own.isEmpty() && global.isEmpty()) {
                val box = Ui.vbox(c)
                Ui.pad(box, 24, 4, 24, 12)
                box.addView(Ui.text(c, if (q.isNotEmpty()) c.getString(R.string.p4p_snip_none_match, q) else c.getString(R.string.p4p_pick_empty_title),
                    Type.ROW_TITLE), lp(MATCH, WRAP))
                if (q.isEmpty()) box.addView(Ui.text(c, c.getString(R.string.p4p_pick_empty_body), Type.BODY_SM, R.color.cl_muted)
                    .apply { setLineSpacing(0f, 1.2f) }, lp(MATCH, WRAP).m(c, 0, 4, 0, 0))
                list.addView(box, lp(MATCH, WRAP))
                return
            }
            fun section(title: String, items: List<Snippet>) {
                if (items.isEmpty()) return
                list.addView(Controls.section(c, title), lp(MATCH, WRAP))
                val card = Controls.card(c)
                items.forEachIndexed { i, s ->
                    if (i > 0) card.addView(Ui.divider(c, 62), lp(MATCH, Math.max(1, dp(c, 1f))))
                    card.addView(row(s), lp(MATCH, WRAP))
                }
                list.addView(card, Controls.cardLp(c, 0, 6))
            }
            section(c.getString(R.string.p4p_pick_host), own)
            section(c.getString(R.string.p4p_pick_global), global)
        }
        search.onQuery = { q -> render(q.trim()) }
        render("")
        sh.footer.addView(Controls.ghost(c, c.getString(R.string.p4p_snip_new), R.drawable.ic_cl_plus) {
            sh.dismiss(); SnippetEditor.open(act, null)
        }, lp(MATCH, WRAP).m(c, 20, 4, 20, 10))
        sh.show()
        return sh
    }

    // ------------------------------------------------------------------------------------------- variables
    /**
     * [s]'s variables sheet in TERMINAL mode (live preview, Insert / Run) — the picker's ⋮ and, since ux04fix (sec-0.4 SN-5),
     * a long-press on its suggestion-row chip. [bracketed] = the terminal's paste mode NOW; what the sheet told the user
     * (its "Runs N lines" note) travels with the tap as [type]'s last flag (SN-3).
     */
    fun sheetFor(act: BaseActivity, s: Snippet, host: Host, bracketed: Boolean, type: (Snippet, String, Boolean, Boolean) -> Unit): Sheet =
        vars(act, s, host, Mode.TERMINAL, bracketed) { text, run -> type(s, text, run, SnippetText.plan(text, bracketed).runsEachLine) }

    /**
     * The variables sheet: one field per variable (defaults prefilled), builtins filled from [host], a live mono preview.
     * TERMINAL: Insert (no Enter) + Run; a multi-line text without bracketed paste says "Runs N lines" (each line runs
     * as it's typed). EXEC: Run only. Run needs every variable without a default filled in; Insert doesn't (the text
     * waits at the prompt). Fields: fix19 FieldRow Enter rules (Next, the last one hides the keyboard — never runs).
     */
    fun vars(act: BaseActivity, s: Snippet, host: Host, mode: Mode, bracketed: Boolean, done: (String, Boolean) -> Unit): Sheet {
        val c = act
        val sh = Sheet(act.stage)
        val vs = SnippetTemplate.variables(s.body)
        val builtinsUsed = SnippetTemplate.spans(s.body).filter { it.builtin }.map { it.name }.distinct()
        sh.header(s.name, when {
            mode == Mode.EXEC -> c.getString(R.string.p4p_run_vars_sub, host.displayName)
            vs.isNotEmpty() -> c.getString(R.string.p4p_var_sub)
            else -> c.getString(R.string.p4p_pick_sub, host.displayName)
        })
        val fields = ArrayList<Pair<SnippetTemplate.Var, FieldRow>>()
        if (vs.isNotEmpty()) {
            val g = FieldGroup(c)
            for (v in vs) {
                val f = FieldRow(c, v.name, mono = true).plainText() // fix48b (UX45-5): values may be Chinese text
                if (!v.default.isNullOrEmpty()) { f.setValue(v.default); f.hint(c.getString(R.string.p4p_var_default, v.default)) }
                g.add(f)
                fields.add(v to f)
            }
            sh.body.addView(g, FieldGroup.lpCard(c, 6))
        }
        if (builtinsUsed.isNotEmpty()) {
            val b = builtins(host)
            sh.body.addView(Ui.text(c, c.getString(R.string.p4p_var_builtins,
                builtinsUsed.joinToString(c.getString(R.string.p4p_list_join)) { "$it = ${b[it] ?: ""}" }), Type.CAPTION, R.color.cl_muted)
                .apply { setLineSpacing(0f, 1.2f) }, lp(MATCH, WRAP).m(c, 24, 2, 24, 6))
        }
        // ux-0.4 N2: Run on… (EXEC) runs it outside the terminal — "Will run", not "Will type".
        sh.body.addView(Ui.text(c, c.getString(if (mode == Mode.EXEC) R.string.p4p_var_preview_run else R.string.p4p_var_preview), Type.LABEL,
            R.color.cl_muted), lp(MATCH, WRAP).m(c, 24, 6, 24, 6))
        val preview = previewBox(c)
        preview.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        sh.body.addView(preview, lp(MATCH, WRAP).m(c, 20, 0, 20, 8))
        val note = Ui.hbox(c).apply { gravity = Gravity.TOP }
        val noteIcon = Ui.image(c, R.drawable.ic_cl_info, R.color.cl_accent_text, 16)
        val noteText = Ui.text(c, null, Type.BODY_SM, R.color.cl_text).apply { setLineSpacing(0f, 1.2f) }
        note.addView(noteIcon, lp(dp(c, 16), dp(c, 16)).m(c, 0, 2, 0, 0))
        note.addView(noteText, lp(0, WRAP, 1f).m(c, 8, 0, 0, 0))
        note.visibility = View.GONE
        sh.body.addView(note, lp(MATCH, WRAP).m(c, 24, 2, 24, 10))

        val b = builtins(host)
        fun values(): Map<String, String> = fields.filter { it.second.value.isNotEmpty() }.associate { (v, f) -> v.name to f.value }
        fun rendered(): String = SnippetTemplate.render(s.body, values(), b)
        fun update() {
            val plan = SnippetText.plan(rendered(), bracketed)
            preview.text = plan.text.ifEmpty { " " }
            if (mode == Mode.TERMINAL && plan.runsEachLine) {
                note.visibility = View.VISIBLE
                val head = c.getString(R.string.p4p_var_runs_n, plan.lines)
                val sp = android.text.SpannableStringBuilder(head).append("\n").append(c.getString(R.string.p4p_var_runs_n_body))
                sp.setSpan(android.text.style.StyleSpan(android.graphics.Typeface.BOLD), 0, head.length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                noteText.text = sp
            } else if (mode == Mode.TERMINAL && plan.paste) {
                note.visibility = View.VISIBLE
                noteText.text = c.getString(R.string.p4p_var_paste_ok)
            } else note.visibility = View.GONE
        }
        for ((_, f) in fields) f.edit.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(t: CharSequence?, a: Int, b2: Int, n: Int) {}
            override fun onTextChanged(t: CharSequence?, a: Int, b2: Int, n: Int) {}
            override fun afterTextChanged(e: Editable?) { update() }
        })
        update()

        fun go(run: Boolean) {
            if (run) {
                var first: FieldRow? = null
                for ((v, f) in fields) if (v.default == null && f.value.isEmpty()) { f.error(c.getString(R.string.p4p_var_needed)); if (first == null) first = f }
                if (first != null) { Haptics.reject(preview); first.edit.requestFocus(); return }
            }
            Haptics.confirm(preview)
            val text = rendered()
            sh.dismiss()
            done(text, run)
        }
        if (mode == Mode.TERMINAL) {
            val row = Ui.hbox(c)
            row.addView(Controls.ghost(c, c.getString(R.string.p4p_insert)) { go(false) }, lp(0, WRAP, 1f).m(c, 0, 0, 8, 0))
            row.addView(Controls.primary(c, c.getString(R.string.p4p_run), R.drawable.ic_p4p_play) { go(true) }, lp(0, WRAP, 1f))
            sh.footer.addView(row, lp(MATCH, WRAP).m(c, 20, 4, 20, 10))
        } else {
            sh.footer.addView(Controls.primary(c, c.getString(R.string.p4p_run), R.drawable.ic_p4p_play) { go(true) }, lp(MATCH, WRAP).m(c, 20, 4, 20, 10))
        }
        sh.show()
        return sh
    }

    // ---------------------------------------------------------------------------------------- exec + output
    /** Run on…: variables first (EXEC mode) when the body has any, then [exec]. */
    fun runOnce(act: BaseActivity, s: Snippet, host: Host, sessionId: String) {
        if (SnippetTemplate.variables(s.body).isNotEmpty()) vars(act, s, host, Mode.EXEC, false) { text, _ -> exec(act, s, host, sessionId, text) }
        else exec(act, s, host, sessionId, SnippetTemplate.render(s.body, emptyMap(), builtins(host)))
    }

    /**
     * One-off exec (SessionManager.exec, 30 s) of [command] on [sessionId], shown in an output sheet: exit status,
     * duration, stdout + stderr (together at most 256 KiB, cut on a UTF-8 boundary, "Output cut at 256 KB"), Copy, Run
     * again. A sheet closed while running drops the result.
     */
    fun exec(act: BaseActivity, s: Snippet, host: Host, sessionId: String, command: String) {
        val c = act
        val sm = Backend.sessions(c)
        val sh = Sheet(act.stage)
        sh.header(s.name, c.getString(R.string.p4p_out_on, host.displayName))
        val status = Ui.hbox(c).apply { gravity = Gravity.CENTER_VERTICAL }
        val content = Ui.vbox(c)
        sh.body.addView(status, lp(MATCH, WRAP).m(c, 20, 0, 20, 8))
        sh.body.addView(content, lp(MATCH, WRAP))
        var lastText = ""
        var open = true
        sh.onDismiss = { open = false }
        val copy = Controls.ghost(c, c.getString(R.string.p4p_out_copy), R.drawable.ic_cl_copy) {
            if (lastText.isEmpty()) return@ghost
            val cm = c.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val clip = ClipData.newPlainText(s.name, lastText)
            // Command output can hold anything: keep it out of the clipboard preview (as the editor does).
            clip.description.extras = android.os.PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
            cm.setPrimaryClip(clip)
            act.stage.snack(c.getString(R.string.cl_copied))
        }
        lateinit var again: TextView
        // 1.0 fix46b (item 10): a PairRow — stacked at large text when 「Copy output」 / 「Run again」 would break inside a word
        val row = com.lulabs.consolu.ui.kit.PairRow(c)
        row.addView(copy, lp(0, WRAP, 1f).m(c, 0, 0, 8, 0))
        lateinit var start: () -> Unit
        again = Controls.primary(c, c.getString(R.string.p4p_out_run_again), R.drawable.ic_p4p_play) { start() }
        row.addView(again, lp(0, WRAP, 1f))
        sh.footer.addView(row, lp(MATCH, WRAP).m(c, 20, 4, 20, 10))

        fun block(label: String, text: String, labelColor: Int) {
            content.addView(Ui.text(c, label, Type.LABEL, labelColor), lp(MATCH, WRAP).m(c, 24, 4, 24, 6))
            val tv = Ui.monoText(c, text, 12.5f, R.color.cl_text).apply {
                background = Ui.round(c, Ui.color(c, R.color.cl_surface2), 12f)
                Ui.pad(this, 14, 10, 14, 10)
                setLineSpacing(0f, 1.12f)
                setTextIsSelectable(true)
            }
            content.addView(tv, lp(MATCH, WRAP).m(c, 20, 0, 20, 10))
        }
        fun show(out: ExecOutput?, fail: com.lulabs.consolu.service.ConnectFailure?, ms: Long) {
            status.removeAllViews(); content.removeAllViews()
            copy.isEnabled = true; again.isEnabled = true; copy.alpha = 1f; again.alpha = 1f
            if (out == null) {
                val title = c.getString(R.string.p4p_out_failed_title)
                val body = if (fail == null || fail.reason == FailureCause.CONNECTION_DROPPED) c.getString(R.string.p4p_out_failed_dropped)
                    else c.getString(R.string.p4p_out_failed_other, fail.message ?: "")
                status.addView(Controls.badge(c, title, Controls.Tone.ERR), lp(WRAP, WRAP))
                content.addView(Ui.text(c, body, Type.BODY_SM, R.color.cl_text).apply { setLineSpacing(0f, 1.2f) }, lp(MATCH, WRAP).m(c, 24, 0, 24, 10))
                lastText = ""
                copy.isEnabled = false; copy.alpha = 0.55f
                return
            }
            val (o, e, cut) = SnippetText.capBoth(out.stdout, out.stderr)
            val so = SnippetText.plainOutput(String(o, Charsets.UTF_8)).trimEnd('\n')
            val se = SnippetText.plainOutput(String(e, Charsets.UTF_8)).trimEnd('\n')
            val badges = FlowRow(c, 6, 6)
            when {
                out.timedOut -> badges.addView(Controls.badge(c, c.getString(R.string.p4p_out_timeout, (SnippetText.EXEC_TIMEOUT_MS / 1000).toInt()), Controls.Tone.ERR))
                out.exitCode != null -> badges.addView(Controls.badge(c, c.getString(R.string.p4p_out_exit, out.exitCode),
                    if (out.exitCode == 0) Controls.Tone.OK else Controls.Tone.ERR))
                out.exitSignal != null -> badges.addView(Controls.badge(c, c.getString(R.string.p4p_out_signal, out.exitSignal), Controls.Tone.ERR))
            }
            badges.addView(Controls.badge(c, Fmt.ms(c, ms), Controls.Tone.TAG))
            if (cut || out.truncated) badges.addView(Controls.badge(c, c.getString(R.string.p4p_out_truncated), Controls.Tone.TAG))
            status.addView(badges, lp(MATCH, WRAP))
            if (so.isEmpty() && se.isEmpty()) {
                content.addView(Ui.text(c, c.getString(R.string.p4p_out_empty), Type.BODY_SM, R.color.cl_muted), lp(MATCH, WRAP).m(c, 24, 0, 24, 10))
            }
            if (so.isNotEmpty()) block(c.getString(R.string.p4p_out_stdout), so, R.color.cl_muted)
            if (se.isNotEmpty()) block(c.getString(R.string.p4p_out_stderr), se, R.color.cl_err)
            lastText = listOf(so, se).filter { it.isNotEmpty() }.joinToString("\n")
            if (lastText.isEmpty()) { copy.isEnabled = false; copy.alpha = 0.55f }
        }
        start = {
            status.removeAllViews(); content.removeAllViews()
            status.addView(spinner(c, 18), lp(dp(c, 18), dp(c, 18)).m(c, 4, 0, 10, 0))
            status.addView(Ui.text(c, c.getString(R.string.p4p_run_running, host.displayName), Type.BODY_SM, R.color.cl_muted)
                .apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }, lp(0, WRAP, 1f))
            copy.isEnabled = false; again.isEnabled = false; copy.alpha = 0.55f; again.alpha = 0.55f
            Backend.stores(c).snippets.markUsed(s.id)
            val t0 = SystemClock.elapsedRealtime()
            val live = sm.session(sessionId)
            if (live == null || live.state != SessionState.CONNECTED) show(null, null, 0)
            // net04 R2-net (landed): the engine stops reading once a stream passes 256 KiB (ExecOutput.truncated, exit null);
            // capBoth then keeps stdout + stderr within 256 KiB together for the view.
            else sm.exec(sessionId, command, SnippetText.EXEC_TIMEOUT_MS, SnippetText.OUTPUT_CAP) { out, fail ->
                if (open) show(out, fail, SystemClock.elapsedRealtime() - t0)
            }
        }
        sh.show()
        start()
    }
}

package com.lulabs.consolu.ui.snippets

import android.text.Editable
import android.text.InputType
import android.text.Spanned
import android.text.TextWatcher
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.accessibility.AccessibilityEvent
import android.widget.ScrollView
import android.widget.TextView
import com.lulabs.consolu.R
import com.lulabs.consolu.core.model.Snippet
import com.lulabs.consolu.core.model.SnippetProblem
import com.lulabs.consolu.core.power.SnippetTemplate
import com.lulabs.consolu.data.newId
import com.lulabs.consolu.ui.common.BaseActivity
import com.lulabs.consolu.ui.common.Fmt
import com.lulabs.consolu.ui.kit.AppBar
import com.lulabs.consolu.ui.kit.CDialog
import com.lulabs.consolu.ui.kit.CSwitch
import com.lulabs.consolu.ui.kit.Controls
import com.lulabs.consolu.ui.kit.FieldGroup
import com.lulabs.consolu.ui.kit.FieldRow
import com.lulabs.consolu.ui.kit.FlowRow
import com.lulabs.consolu.ui.kit.Haptics
import com.lulabs.consolu.ui.kit.Motion
import com.lulabs.consolu.ui.kit.Overlay
import com.lulabs.consolu.ui.kit.Stage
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
 * Lane ui04-power (0.4): full-window overlay whose close (Back, ×, predictive back) can be held by [canClose] — the
 * snippet editor asks before dropping edits. Same look and motion as kit FullScreen (which is final).
 */
internal class EditorScreen(stage: Stage) : Overlay(stage) {
    private val ctx = stage.act
    val panel = Ui.vbox(ctx)
    var canClose: () -> Boolean = { true }
    var onCloseHeld: () -> Unit = {}
    private var forced = false

    init {
        panel.setBackgroundColor(Ui.color(ctx, R.color.cl_bg))
        panel.isClickable = true
        panel.isFocusable = false
        addView(panel, Ui.flp(MATCH, MATCH))
        panel.accessibilityPaneTitle = ctx.getString(R.string.cl_dialog_pane)
    }

    fun title(s: CharSequence) { panel.accessibilityPaneTitle = s }

    override fun dismiss() {
        if (!forced && !canClose()) { onCloseHeld(); return }
        super.dismiss()
    }

    /** Closes without asking (after Save / Discard / Delete). */
    fun close() { forced = true; dismiss() }

    override fun applyInsets(insets: WindowInsets) {
        val i = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
        panel.setPadding(i.left, i.top, i.right, i.bottom)
    }

    override fun animateIn() {
        scrim.alpha = 1f
        if (Motion.reduced(this)) { panel.sendAccessibilityEvent(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED); return }
        panel.alpha = 0f; panel.translationY = Ui.dpF(ctx, 24f)
        panel.animate().alpha(1f).translationY(0f).setDuration(Motion.STD).setInterpolator(Motion.decel)
            .withEndAction { panel.sendAccessibilityEvent(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) }.start()
    }

    override fun animateOut(end: () -> Unit) {
        panel.animate().cancel()
        if (Motion.reduced(this)) { end(); return }
        panel.animate().alpha(0f).translationY(Ui.dpF(ctx, 24f)).setDuration(Motion.FAST).setInterpolator(Motion.accel)
            .withEndAction(end).start()
    }

    override fun onBackProgress(p: Float) { panel.translationX = Ui.dpF(ctx, 24f) * p; panel.alpha = 1f - 0.25f * p }
    override fun onBackCancel() { panel.animate().translationX(0f).alpha(1f).setDuration(Motion.FAST).start() }
}

/**
 * Lane ui04-power (0.4): the snippet add / edit screen (POWER_CONTRACT §4). Name; multi-line monospace command with
 * `{{var}}` / `{{var:default}}` tokens highlighted live (accent for asked variables, info blue for builtins); a line
 * naming the variables it will ask for; "Show on" host chips (none = every host); Run on tap (= [Snippet.sendEnter]).
 * Save in the app bar and as a thumb-height button at the bottom; leaving with edits asks first.
 * Enter (fix19 FieldRow rules): Name → Next to the command; the command is multi-line, so Enter is a new line there.
 */
object SnippetEditor {
    private class VarFg(c: Int) : ForegroundColorSpan(c)
    private class VarBg(c: Int) : BackgroundColorSpan(c)

    /**
     * Opens on [act]'s stage. [existing] = edit it; else a new snippet, prefilled from [draft] when given (e.g. a
     * workspace "New snippet" for one host). [onSaved] runs after the store took it.
     */
    fun open(act: BaseActivity, existing: Snippet?, draft: Snippet? = null, onSaved: ((Snippet) -> Unit)? = null) {
        val c = act
        val stores = Backend.stores(c)
        val start = existing ?: draft
        val screen = EditorScreen(act.stage)
        val titleText = c.getString(if (existing == null) R.string.p4p_edit_title_new else R.string.p4p_edit_title)
        screen.title(titleText)

        val bar = AppBar(c).nav(R.drawable.ic_cl_x, c.getString(R.string.cl_close)) { screen.dismiss() }.title(titleText)
        screen.panel.addView(bar, lp(MATCH, WRAP))
        val scroll = ScrollView(c).apply { isFillViewport = true; overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS }
        val col = Ui.vbox(c)
        scroll.addView(col, Ui.flp(MATCH, WRAP))
        screen.panel.addView(scroll, lp(MATCH, 0, 1f))

        // --- name + command
        val name = FieldRow(c, c.getString(R.string.p4p_edit_name)).hint(c.getString(R.string.p4p_edit_name_hint))
            .input(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES)
        name.edit.filters = arrayOf(android.text.InputFilter.LengthFilter(Snippet.MAX_NAME_CHARS))
        val body = FieldRow(c, c.getString(R.string.p4p_edit_body), mono = true).multiline(5)
            // A command: no auto-capitals, no suggestions / autocorrect (multiline() sets CAP_SENTENCES for prose).
            .input(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS)
            .hint(c.getString(R.string.p4p_edit_body_hint))
            .helper(c.getString(R.string.p4p_edit_body_help))
        body.edit.minLines = 5; body.edit.maxLines = 14
        body.edit.gravity = Gravity.TOP or Gravity.START
        body.edit.setHorizontallyScrolling(false)
        body.edit.textSize = 13.5f
        val g1 = FieldGroup(c)
        g1.add(name); g1.add(body)
        col.addView(g1, FieldGroup.lpCard(c, 6).m(c, 12, 8, 12, 6))

        val varsLine = Ui.text(c, null, Type.BODY_SM, R.color.cl_muted).apply { setLineSpacing(0f, 1.2f) }
        varsLine.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        col.addView(varsLine, lp(MATCH, WRAP).m(c, 24, 2, 24, 2))
        val sizeLine = Ui.text(c, null, Type.CAPTION, R.color.cl_muted)
        col.addView(sizeLine, lp(MATCH, WRAP).m(c, 24, 2, 24, 4))

        // --- hosts
        col.addView(groupLabel(c, c.getString(R.string.p4p_edit_hosts)), lp(MATCH, WRAP))
        val hosts = stores.hosts.sorted()
        val known = hosts.map { it.id }.toSet()
        val selected = LinkedHashSet((start?.hostIds ?: emptyList()).filter { it in known })
        val hostsCard = Controls.card(c)
        val flow = FlowRow(c, 6, 2)
        Ui.pad(flow, 8, 6, 8, 6)
        hostsCard.addView(flow, lp(MATCH, WRAP))
        val hostsSub = Ui.text(c, null, Type.CAPTION, R.color.cl_muted).apply { setLineSpacing(0f, 1.2f) }
        Ui.pad(hostsSub, 16, 0, 16, 12)
        hostsCard.addView(hostsSub, lp(MATCH, WRAP))
        col.addView(hostsCard, Controls.cardLp(c, 0, 6))
        val chips = ArrayList<Pair<String?, Controls.Chip>>()
        fun syncChips() {
            for ((id, chip) in chips) chip.setSelectedChip(if (id == null) selected.isEmpty() else id in selected)
            hostsSub.text = c.getString(if (hosts.isEmpty()) R.string.p4p_edit_hosts_none_saved else R.string.p4p_edit_hosts_sub)
        }
        val every = Controls.Chip(c, c.getString(R.string.p4p_edit_hosts_all), null, R.drawable.ic_cl_globe)
        every.setOnClickListener { Haptics.tick(it); selected.clear(); syncChips() }
        chips.add(null to every); flow.addView(every)
        for (h in hosts) {
            val chip = Controls.Chip(c, h.displayName)
            chip.labelV.maxWidth = dp(c, 220); chip.labelV.maxLines = 1; chip.labelV.ellipsize = android.text.TextUtils.TruncateAt.END
            chip.setOnClickListener { Haptics.tick(it); if (!selected.remove(h.id)) selected.add(h.id); syncChips() }
            chips.add(h.id to chip); flow.addView(chip)
        }
        syncChips()

        // --- run on tap
        val runSw = CSwitch(c)
        runSw.isChecked = start?.sendEnter ?: false
        val g3 = FieldGroup(c).add(act.flow.switchRow(c.getString(R.string.p4p_edit_run_on_tap), c.getString(R.string.p4p_edit_run_on_tap_desc), runSw))
        col.addView(g3, FieldGroup.lpCard(c, 8).m(c, 12, 10, 12, 8))

        if (existing != null) {
            col.addView(Controls.danger(c, c.getString(R.string.p4p_edit_delete), R.drawable.ic_cl_trash) {
                screen.close()
                SnippetActions.delete(act, existing)
            }, lp(MATCH, WRAP).m(c, 20, 8, 20, 8))
        }
        col.addView(Ui.space(c, 0, 16))

        // --- bottom Save (thumb reach; stays above the keyboard: the screen pads for the IME)
        val bottom = Ui.vbox(c).apply { setBackgroundColor(Ui.color(c, R.color.cl_bg)) }
        bottom.addView(View(c).apply { setBackgroundColor(Ui.color(c, R.color.cl_line)); Ui.quiet(this) }, lp(MATCH, Math.max(1, dp(c, 1) / 2)))
        lateinit var save: () -> Unit
        val saveBtn = Controls.primary(c, c.getString(R.string.cl_save)) { save() }
        bottom.addView(saveBtn, lp(MATCH, WRAP).m(c, 16, 8, 16, 8))
        screen.panel.addView(bottom, lp(MATCH, WRAP))
        bar.action(Controls.textButton(c, c.getString(R.string.cl_save), R.color.cl_accent_text) { save() })

        // --- live highlight + variables line
        val accentFg = Ui.color(c, R.color.cl_accent_text)
        val accentBg = Ui.over(Ui.color(c, R.color.cl_accent_soft), Ui.color(c, R.color.cl_surface))
        val infoFg = Ui.color(c, R.color.cl_info)
        val infoBg = Ui.over(Ui.color(c, R.color.cl_info_soft), Ui.color(c, R.color.cl_surface))
        val join = c.getString(R.string.p4p_list_join)
        fun refresh(e: Editable) {
            for (s in e.getSpans(0, e.length, VarFg::class.java)) e.removeSpan(s)
            for (s in e.getSpans(0, e.length, VarBg::class.java)) e.removeSpan(s)
            val text = e.toString()
            val spans = SnippetTemplate.spans(text)
            for (sp in spans) {
                e.setSpan(VarFg(if (sp.builtin) infoFg else accentFg), sp.start, sp.end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                e.setSpan(VarBg(if (sp.builtin) infoBg else accentBg), sp.start, sp.end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            val vars = SnippetTemplate.variables(text)
            val builtins = spans.filter { it.builtin }.map { it.name }.distinct()
            val lines = ArrayList<String>()
            lines.add(if (vars.isEmpty()) c.getString(R.string.p4p_edit_vars_none)
                else c.getString(R.string.p4p_edit_vars, vars.joinToString(join) { v -> if (v.default.isNullOrEmpty()) v.name else "${v.name} (${v.default})" }))
            if (builtins.isNotEmpty()) lines.add(c.getString(R.string.p4p_edit_vars_builtin, builtins.joinToString(join)))
            varsLine.text = lines.joinToString("\n")
            val bytes = SnippetText.bodyBytes(text)
            sizeLine.visibility = if (bytes > Snippet.MAX_BODY_BYTES / 2) View.VISIBLE else View.GONE
            sizeLine.text = c.getString(R.string.p4p_edit_size, Fmt.size(c, bytes.toLong()))
            sizeLine.setTextColor(Ui.color(c, if (bytes > Snippet.MAX_BODY_BYTES) R.color.cl_err else R.color.cl_muted))
        }
        body.edit.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, n: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, n: Int) {}
            override fun afterTextChanged(s: Editable?) { if (s != null) refresh(s) }
        })

        if (start != null) {
            name.setValue(if (existing == null && draft != null) draft.name else start.name)
            body.edit.setText(start.body)
        }
        body.edit.text?.let { refresh(it) }

        val initName = name.value; val initBody = body.value; val initHosts = selected.toSet(); val initRun = runSw.isChecked
        fun dirty() = name.value != initName || body.value != initBody || selected.toSet() != initHosts || runSw.isChecked != initRun ||
            (existing == null && draft != null)

        save = {
            name.error(null); body.error(null)
            val zh = Fmt.isZh(c)
            val s = Snippet(
                id = existing?.id ?: newId(),
                name = name.value.trim(),
                body = SnippetText.bodyForSave(body.value),
                hostIds = hosts.map { it.id }.filter { it in selected },
                sendEnter = runSw.isChecked,
                createdAt = existing?.createdAt ?: 0L,
                updatedAt = existing?.updatedAt ?: 0L,
                lastUsedAt = existing?.lastUsedAt,
                useCount = existing?.useCount ?: 0,
            )
            val problems = s.validate()
            if (problems.isNotEmpty()) {
                var first: FieldRow? = null
                for (p in problems) {
                    val f = when (p) { SnippetProblem.NAME_EMPTY, SnippetProblem.NAME_TOO_LONG -> name; else -> body }
                    if (f.errorV.visibility != View.VISIBLE) f.error(if (zh) p.zhTW else p.en)
                    if (first == null) first = f
                }
                Haptics.reject(saveBtn)
                first?.edit?.requestFocus()
            } else {
                val stored = try { stores.snippets.save(s) } catch (e: Exception) { null }
                if (stored == null) {
                    Haptics.reject(saveBtn)
                    act.stage.snack(c.getString(R.string.p4p_snip_save_failed))
                } else {
                    Haptics.confirm(saveBtn)
                    screen.close()
                    act.stage.snack(c.getString(R.string.p4p_snip_saved))
                    onSaved?.invoke(stored)
                }
            }
        }

        screen.canClose = { !dirty() }
        screen.onCloseHeld = {
            CDialog(act.stage).title(c.getString(R.string.cl_discard_title)).message(c.getString(R.string.p4p_edit_discard_body)).apply {
                action(c.getString(R.string.cl_keep_editing))
                action(c.getString(R.string.cl_discard), primary = true, destructive = true) { screen.close() }
                show()
            }
        }
        screen.show()
        // A new snippet starts in Name with the keyboard up; an edit opens at rest (the user picks the field).
        if (existing == null) name.edit.postDelayed({ if (screen.isAttachedToWindow) name.focus() }, Motion.STD + 80)
    }
}

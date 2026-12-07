package com.lulabs.consolu.ui.edit.save

import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.TypefaceSpan
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.LinearLayout
import android.widget.TextView
import com.lulabs.consolu.R
import com.lulabs.consolu.core.edit.CheckMode
import com.lulabs.consolu.core.edit.Decoded
import com.lulabs.consolu.core.edit.DiffResult
import com.lulabs.consolu.core.edit.LineDiff
import com.lulabs.consolu.core.edit.Opened
import com.lulabs.consolu.core.edit.SaveOptions
import com.lulabs.consolu.core.edit.SaveResult
import com.lulabs.consolu.core.edit.Step
import com.lulabs.consolu.core.edit.StepStatus
import com.lulabs.consolu.core.edit.TextCodec
import com.lulabs.consolu.core.edit.ValidatorSpec
import com.lulabs.consolu.core.edit.Validators
import com.lulabs.consolu.ui.common.MenuItem
import com.lulabs.consolu.ui.common.Menus
import com.lulabs.consolu.ui.edit.EditSession
import com.lulabs.consolu.ui.kit.CDialog
import com.lulabs.consolu.ui.kit.CSwitch
import com.lulabs.consolu.ui.kit.Controls
import com.lulabs.consolu.ui.kit.FieldRow
import com.lulabs.consolu.ui.kit.Haptics
import com.lulabs.consolu.ui.kit.Segmented
import com.lulabs.consolu.ui.kit.Type
import com.lulabs.consolu.ui.kit.Ui
import com.lulabs.consolu.ui.kit.Ui.MATCH
import com.lulabs.consolu.ui.kit.Ui.WRAP
import com.lulabs.consolu.ui.kit.Ui.dp
import com.lulabs.consolu.ui.kit.Ui.lp
import com.lulabs.consolu.ui.kit.Ui.m
import com.lulabs.consolu.ui.kit.spinner

/**
 * Consolu 0.3 "Edit" (lane editor-save; EDITOR_CONTRACT §4 + §7, D-7..D-12): Review (mock 07) → save with a ticking
 * step list → the result sheet (mock 08), the conflict sheet (D-12) or a blocked sheet. Server work runs through
 * [EditSession.io] (one background executor, result on main); nothing here logs file content.
 */
object SaveFlow {
    /**
     * Shows Review over the editor, runs SaveEngine.save with progress, then the result sheet or the conflict sheet;
     * calls session.onBaseline(...) after a save or restore. onKeepEditing = the user went back to the editor without
     * saving; onSaved = the file on the server now holds [newText] (Review is closed by then).
     */
    fun review(session: EditSession, newText: String, localCheck: Step?, errorAt: com.lulabs.consolu.ui.edit.ErrorJump.At? = null,
               onGoTo: ((com.lulabs.consolu.ui.edit.ErrorJump.At) -> Unit)? = null, onKeepEditing: () -> Unit, onSaved: () -> Unit) {
        Review(session, newText, localCheck, onKeepEditing, onSaved, errorAt, onGoTo).show()
    }

    /**
     * Read-only diff page (Backups → View: the backup → the current version). [subPrefix] replaces the file name in the
     * sub line (saveux03: the backup's time); [action] adds a primary footer button next to Close (Backups: Restore —
     * it gets the page so it can close it once the restore landed). [sameText] = the note when both texts match.
     */
    internal fun viewOnly(session: EditSession, title: CharSequence, old: String, new: String, subPrefix: String? = null,
                          action: Pair<CharSequence, (SaveUi.Page) -> Unit>? = null, sameText: CharSequence? = null) {
        val page = SaveUi.Page(session.stage, title)
        val ctx = session.act
        val head = subPrefix ?: SaveRules.basename(session.opened.path)
        page.sub(head)
        page.body.addView(spinner(ctx, 28), lp(dp(ctx, 28), dp(ctx, 28)).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = dp(ctx, 40) })
        val close = Controls.primary(ctx, ctx.getString(R.string.ed_sv_close)) { page.close() }
        if (action != null) SaveUi.pair(ctx, page.footer, Controls.ghost(ctx, ctx.getString(R.string.ed_sv_close)) { page.close() },
            Controls.primary(ctx, action.first) { action.second(page) })
        else SaveUi.pair(ctx, page.footer, null, close)
        page.show()
        session.io({ LineDiff.diff(old, new) }) { r ->
            page.body.removeAllViews()
            val d = r.getOrNull()
            if (d == null) { diffFailed(ctx, page.body); return@io }
            page.sub(listOf(head, DiffView.statsLine(ctx, d)).filter { it.isNotEmpty() }.joinToString(ctx.getString(R.string.cl_sep)))
            diffBody(ctx, page.body, d, session.langLabel, sameText ?: ctx.getString(R.string.ed_sv_same_as_server))
        }
    }

    /**
     * saveux03 S8: the conflict's "View changes". Default tab "What changed on the server" = the text you opened → the
     * server's text now (only the other side's edits); second tab "Server version → yours" = the server's text → your
     * text (what Overwrite would do). Both diffs are computed once, off the main thread.
     */
    internal fun conflictView(session: EditSession, opened: String, theirs: String, yours: String) {
        val ctx = session.act
        val titles = listOf(ctx.getString(R.string.ed_sv_conflict_changes_title), ctx.getString(R.string.ed_sv_conflict_diff_title))
        val page = SaveUi.Page(session.stage, titles[0])
        val name = SaveRules.basename(session.opened.path)
        page.sub(name)
        val seg = Segmented(ctx)
        seg.set(listOf(Segmented.Seg(ctx.getString(R.string.ed_sv_conflict_seg_server)), Segmented.Seg(ctx.getString(R.string.ed_sv_conflict_seg_yours))), 0)
        page.body.addView(seg, lp(MATCH, WRAP).m(ctx, 16, 0, 16, 12))
        val area = Ui.vbox(ctx)
        page.body.addView(area, lp(MATCH, WRAP))
        SaveUi.pair(ctx, page.footer, null, Controls.primary(ctx, ctx.getString(R.string.ed_sv_close)) { page.close() })
        val diffs = arrayOfNulls<DiffResult>(2)
        var failed = false
        fun render(i: Int) {
            page.titleV.text = titles[i]
            page.fs.title(titles[i])
            area.removeAllViews()
            val d = diffs[i]
            when {
                failed -> { page.sub(name); diffFailed(ctx, area) }
                d == null -> { page.sub(name); area.addView(spinner(ctx, 28), lp(dp(ctx, 28), dp(ctx, 28)).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = dp(ctx, 28) }) }
                else -> {
                    page.sub(listOf(name, DiffView.statsLine(ctx, d)).filter { it.isNotEmpty() }.joinToString(ctx.getString(R.string.cl_sep)))
                    diffBody(ctx, area, d, session.langLabel,
                        ctx.getString(if (i == 0) R.string.ed_sv_conflict_server_same else R.string.ed_sv_same_as_server))
                }
            }
        }
        seg.onSelect = { render(it) }
        render(0)
        page.show()
        session.io({ Pair(LineDiff.diff(opened, theirs), LineDiff.diff(theirs, yours)) }) { r ->
            r.onSuccess { (a, b) -> diffs[0] = a; diffs[1] = b }.onFailure { failed = true }
            render(seg.selected.coerceAtLeast(0))
        }
    }

    private fun diffFailed(ctx: android.content.Context, into: LinearLayout) {
        into.addView(SaveUi.note(ctx, R.drawable.ic_cl_alert, R.color.cl_err, R.color.cl_err_soft,
            ctx.getString(R.string.ed_sv_diff_failed), null), Controls.cardLp(ctx))
    }

    /** Identical → [same] note; only line endings differ → the EOL note; else the diff cards. */
    private fun diffBody(ctx: android.content.Context, into: LinearLayout, d: DiffResult, lang: String, same: CharSequence) {
        when {
            d.identical && !d.eolOnlyChange -> into.addView(SaveUi.note(ctx, R.drawable.ic_cl_check, R.color.cl_ok, R.color.cl_ok_soft, same, null), Controls.cardLp(ctx))
            d.hunks.isEmpty() -> into.addView(SaveUi.note(ctx, R.drawable.ic_cl_info, R.color.cl_info, R.color.cl_info_soft,
                ctx.getString(R.string.ed_sv_eol_only), ctx.getString(R.string.ed_sv_eol_only_body)), Controls.cardLp(ctx))
            else -> into.addView(DiffView(ctx, d, lang), lp(MATCH, WRAP))
        }
    }
}

/** Review (mock 07) and the save run behind it. One instance per "Review & save" tap. */
internal class Review(
    val s: EditSession, val newText: String, private val localCheck: Step?,
    private val onKeepEditing: () -> Unit, private val onSaved: () -> Unit,
    /** 1.2.18 C52-B: where the failed LOCAL check points (null = it passed / no line) and the editor's jump there. */
    val errorAt: com.lulabs.consolu.ui.edit.ErrorJump.At? = null,
    private val onGoTo: ((com.lulabs.consolu.ui.edit.ErrorJump.At) -> Unit)? = null,
) {
    val ctx = s.act
    val stage = s.stage
    private val prefs = SavePrefs(ctx)
    /** The baseline this Review diffs against and saves over (a conflict / reload replaces it). */
    var opened: Opened = s.opened
    val name: String get() = SaveRules.basename(opened.path)
    private val page = SaveUi.Page(stage, ctx.getString(R.string.ed_sv_review_title))
    private val main = Handler(Looper.getMainLooper())

    private enum class End { OPEN, KEEP_EDITING, SAVED }
    private var end = End.OPEN
    private var diff: DiffResult? = null

    // options (mock 07 "When you save")
    private val specs: List<ValidatorSpec> = try { Validators.pickFor(opened) } catch (_: Throwable) { emptyList() } // real path + link path (a link into /etc/nginx counts)
    private val serverSpecs = SaveRules.serverChecks(specs)
    private val localSpec = SaveRules.localSpec(specs)
    private val templates = LinkedHashMap<String, String>().apply {
        for (v in serverSpecs) put(v.id, prefs.command(s.hostId, v.id) ?: v.command)
    }
    private var backupOn = true
    private var checkOn = true
    private var reloadOn = serverSpecs.firstOrNull { it.reload != null }?.let { prefs.offerReload(s.hostId, it.id) } ?: false
    // secfix03 (sec-0.3 SHOULD-1): the engine's rule — needsRoot, or a check that prefers sudo (sshd -t / nginx -t on a
    // user-owned file); one flag for the run options, the Review command display and the reload.
    private val sudo: Boolean get() = Validators.checksNeedSudo(opened, specs)
    /** A LOCAL check counts only when the editor bundle actually ran it (OK / FAILED result passed in). */
    private val localRan: Boolean = localCheck != null && (localCheck.status == StepStatus.OK || localCheck.status == StepStatus.FAILED)
    private val hasChecks: Boolean get() = serverSpecs.isNotEmpty() || localRan

    private lateinit var checkRow: Controls.Row
    private var reloadRow: Controls.Row? = null
    private var localRow: View? = null
    private lateinit var saveBtn: TextView

    fun show() {
        page.onClose = { if (end == End.OPEN) { end = End.KEEP_EDITING; onKeepEditing() } }
        page.sub(name)
        page.body.addView(spinner(ctx, 28), lp(dp(ctx, 28), dp(ctx, 28)).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = dp(ctx, 48) })
        page.body.addView(Ui.text(ctx, ctx.getString(R.string.ed_sv_comparing), Type.BODY_SM, R.color.cl_muted).apply { gravity = Gravity.CENTER },
            lp(MATCH, WRAP).m(ctx, 24, 12, 24, 0))
        SaveUi.pair(ctx, page.footer, Controls.ghost(ctx, ctx.getString(R.string.ed_sv_keep_editing)) { keepEditing() }, null)
        page.show()
        val old = (opened.decoded as? Decoded.Text)?.text ?: ""
        s.io({ LineDiff.diff(old, newText) }) { r ->
            val d = r.getOrNull()
            if (d == null) { failedDiff(); return@io }
            diff = d
            build(d)
        }
    }

    private fun keepEditing() { if (end == End.OPEN) { end = End.KEEP_EDITING; page.close(); onKeepEditing() } }

    /** 1.2.18 C52-B: "Go to line N" — back to the editor at the failed check's line (nothing saved); null = no line. */
    fun goToError(): Boolean {
        val at = errorAt ?: return false
        val go = onGoTo ?: return false
        if (end != End.OPEN) return false
        end = End.KEEP_EDITING; page.close(); go(at)
        return true
    }
    /** The "Go to line N" label, or null when the failed check gave no line. */
    fun goToLabel(): String? = if (errorAt != null && onGoTo != null && localCheck?.status == StepStatus.FAILED)
        ctx.getString(R.string.ed_check_goto, errorAt.line) else null

    private fun failedDiff() {
        page.body.removeAllViews()
        page.body.addView(SaveUi.note(ctx, R.drawable.ic_cl_alert, R.color.cl_err, R.color.cl_err_soft,
            ctx.getString(R.string.ed_sv_diff_failed), ctx.getString(R.string.ed_sv_diff_failed_body)), Controls.cardLp(ctx))
        buildOptions()
        footer(identical = false)
    }

    private fun build(d: DiffResult) {
        page.body.removeAllViews()
        val stats = DiffView.statsLine(ctx, d)
        page.sub(listOf(name, stats).filter { it.isNotEmpty() }.joinToString(ctx.getString(R.string.cl_sep)))
        val identical = d.identical && !d.eolOnlyChange
        if (identical) {
            page.body.addView(SaveUi.note(ctx, R.drawable.ic_cl_check, R.color.cl_ok, R.color.cl_ok_soft,
                ctx.getString(R.string.ed_sv_no_changes), ctx.getString(R.string.ed_sv_no_changes_body)), Controls.cardLp(ctx))
            footer(identical = true)
            return
        }
        if (d.eolOnlyChange) page.body.addView(SaveUi.note(ctx, R.drawable.ic_cl_info, R.color.cl_info, R.color.cl_info_soft,
            ctx.getString(R.string.ed_sv_eol_only), ctx.getString(R.string.ed_sv_eol_only_body)), Controls.cardLp(ctx))
        if (d.hunks.isNotEmpty()) page.body.addView(DiffView(ctx, d, s.langLabel), lp(MATCH, WRAP))
        buildOptions()
        footer(identical = false)
    }

    // ------------------------------------------------------------------------------------------------ options card
    private fun buildOptions() {
        page.body.addView(Controls.section(ctx, ctx.getString(R.string.ed_sv_when_you_save)), lp(MATCH, WRAP))
        val card = Controls.card(ctx)
        val e = opened.entry
        // 1.0 fix41 (fix40's REQUEST, SEC39-3 class): server owner / group names shown through Names.visible (display only; the
        // write keeps e.uid / e.gid and the raw names)
        val owner = com.lulabs.consolu.ui.files.model.Names.visible(SaveRules.owner(e.ownerName, e.groupName, e.uid, e.gid))
        val mode = SaveRules.octal(e.mode)
        // Write (info row): with sudo when the root channel writes (D-11).
        card.addView(optRow(if (opened.viaRoot) R.drawable.ic_cl_lock else R.drawable.ic_cl_filetext,
            ctx.getString(if (opened.viaRoot) R.string.ed_sv_opt_sudo else R.string.ed_sv_opt_write),
            ctx.getString(R.string.ed_sv_opt_kept, owner, mode), mono = false), lp(MATCH, WRAP))
        card.addView(Ui.divider(ctx, 66), lp(MATCH, dp(ctx, 1)))
        // Keep a backup (switch, on).
        val bdir = ctx.getString(if (opened.viaRoot) R.string.ed_sv_backup_dir_root else R.string.ed_sv_backup_dir_user)
        val bRow = optRow(R.drawable.ic_cl_history, ctx.getString(R.string.ed_sv_opt_backup), ctx.getString(R.string.ed_sv_opt_backup_sub, bdir), mono = false)
        val bSw = CSwitch(ctx).apply { isChecked = backupOn; contentDescription = ctx.getString(R.string.ed_sv_opt_backup) }
        bSw.onUserToggle = { sw, on ->
            backupOn = on; Haptics.toggle(sw, on)
            bRow.sub(if (on) ctx.getString(R.string.ed_sv_opt_backup_sub, bdir) else ctx.getString(R.string.ed_sv_opt_backup_off))
            refreshChecks() // saveux03 S7: "one tap restores if it fails" depends on the backup
        }
        bRow.trail(bSw)
        bRow.onClick { bSw.performClick() }
        card.addView(bRow, lp(MATCH, WRAP))
        card.addView(Ui.divider(ctx, 66), lp(MATCH, dp(ctx, 1)))
        // Check the config (switch + editable command, or "No checker for this file type").
        checkRow = optRow(R.drawable.ic_cl_shieldcheck, ctx.getString(R.string.ed_sv_opt_check), null, mono = true)
        if (!hasChecks) {
            checkRow.sub(ctx.getString(R.string.ed_sv_opt_check_none))
            checkRow.sub.typeface = Ui.font(400)
            checkOn = false
        } else {
            val cSw = CSwitch(ctx).apply { isChecked = checkOn; contentDescription = ctx.getString(R.string.ed_sv_opt_check) }
            cSw.onUserToggle = { sw, on -> checkOn = on; Haptics.toggle(sw, on); refreshChecks() }
            checkRow.trail(cSw)
            if (serverSpecs.isNotEmpty()) {
                checkRow.onClick { editCommand() }
                Ui.a11yActions(checkRow, click = ctx.getString(R.string.ed_sv_edit_command))
                val pen = Ui.icon(ctx, R.drawable.ic_cl_pencil_b, R.color.cl_muted)
                val sz = dp(ctx, 14); pen.setBounds(0, 0, sz, sz)
                checkRow.sub.setCompoundDrawablesRelative(null, null, pen, null)
                checkRow.sub.compoundDrawablePadding = dp(ctx, 6)
            } else checkRow.onClick { cSw.performClick() }
        }
        card.addView(checkRow, lp(MATCH, WRAP))
        // Then offer a reload (switch), when the server check has a reload.
        val rs = serverSpecs.firstOrNull { it.reload != null }
        if (rs != null) {
            card.addView(Ui.divider(ctx, 66), lp(MATCH, dp(ctx, 1)))
            val r = optRow(R.drawable.ic_cl_refresh, ctx.getString(R.string.ed_sv_opt_reload), null, mono = true)
            val rSw = CSwitch(ctx).apply { isChecked = reloadOn; contentDescription = ctx.getString(R.string.ed_sv_opt_reload) }
            rSw.onUserToggle = { sw, on -> reloadOn = on; Haptics.toggle(sw, on); prefs.setOfferReload(s.hostId, rs.id, on) }
            r.trail(rSw)
            r.onClick { if (rSw.isEnabled) rSw.performClick() }
            reloadRow = r
            card.addView(r, lp(MATCH, WRAP))
        }
        page.body.addView(card, Controls.cardLp(ctx))
        // The LOCAL JSON/YAML/TOML result from the editor bundle: its own row (with line/col from the parser).
        localCheck?.takeIf { it.status == StepStatus.OK || it.status == StepStatus.FAILED }?.let { lc ->
            val fmt = localSpec?.local?.name ?: s.langLabel
            val ok = lc.status == StepStatus.OK
            val body = if (ok) ctx.getString(R.string.ed_sv_local_ok_sub)
                else listOfNotNull(lc.detail ?: lc.output, ctx.getString(R.string.ed_sv_local_blocks)).joinToString("\n")
            val v = SaveUi.note(ctx, if (ok) R.drawable.ic_cl_check else R.drawable.ic_cl_alert,
                if (ok) R.color.cl_ok else R.color.cl_err, if (ok) R.color.cl_ok_soft else R.color.cl_err_soft,
                ctx.getString(if (ok) R.string.ed_sv_local_ok else R.string.ed_sv_local_bad, fmt), body)
            localRow = v
            page.body.addView(v, Controls.cardLp(ctx))
            // 1.2.18 C52-B: a failed parse that names a line → straight there (end-aligned under its note)
            if (!ok) goToLabel()?.let { label ->
                val go = Controls.textButton(ctx, label, style = Type.BUTTON_SM) { goToError() }
                val wrap = LinearLayout(ctx).apply { gravity = Gravity.END }
                wrap.addView(go, lp(WRAP, WRAP))
                page.body.addView(wrap, lp(MATCH, WRAP).m(ctx, 16, 0, 16, 4))
            }
        }
        refreshChecks()
    }

    private fun optRow(icon: Int, title: CharSequence, sub: CharSequence?, mono: Boolean): Controls.Row {
        val r = Controls.Row(ctx)
        r.title.text = title
        Type.apply(r.title, Type.ROW_TITLE)
        r.title.setTextColor(Ui.color(ctx, R.color.cl_text))
        r.sub(sub, mono)
        r.sub.setLineSpacing(0f, 1.15f)
        r.lead(SaveUi.optTile(ctx, icon), 38, 12)
        return r
    }

    private fun commandLines(): String = serverSpecs.joinToString("\n") {
        SaveRules.display(templates[it.id] ?: it.command, opened.realPath, SaveRules.parent(opened.realPath), ctx.getString(R.string.ed_sv_temp_label), sudo, ctx.getString(R.string.ed_sv_cmd_or))
    }

    private fun reloadLine(): String? {
        val rs = serverSpecs.firstOrNull { it.reload != null }?.reload ?: return null
        return SaveRules.display(rs.command, opened.realPath, SaveRules.parent(opened.realPath), ctx.getString(R.string.ed_sv_temp_label), sudo, ctx.getString(R.string.ed_sv_cmd_or))
    }

    private fun refreshChecks() {
        if (hasChecks) {
            val server = serverSpecs.isNotEmpty()
            if (checkOn && server) {
                // saveux03 S7: the command line(s) in mono, then when the check runs (muted, regular font) — "Save & check"
                // otherwise reads as if every check guarded the write.
                val sb = SpannableStringBuilder(commandLines())
                sb.setSpan(TypefaceSpan(Ui.mono(ctx)), 0, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                for (w in SaveRules.checkTiming(serverSpecs, backupOn)) {
                    sb.append('\n').append(ctx.getString(when (w) {
                        SaveRules.CheckWhen.PRE -> R.string.ed_sv_check_when_pre
                        SaveRules.CheckWhen.POST -> R.string.ed_sv_check_when_post
                        SaveRules.CheckWhen.POST_NO_BACKUP -> R.string.ed_sv_check_when_post_nobackup
                    }))
                }
                checkRow.sub(sb)
            } else checkRow.sub(if (checkOn) ctx.getString(R.string.ed_sv_opt_check_local, localSpec?.local?.name ?: s.langLabel)
                else ctx.getString(R.string.ed_sv_opt_check_off))
            checkRow.sub.typeface = Ui.font(400)
        }
        reloadRow?.let { r ->
            val on = checkOn
            r.alpha = if (on) 1f else 0.55f
            (r.trailing as? CSwitch)?.isEnabled = on
            r.sub(if (on) reloadLine() else ctx.getString(R.string.ed_sv_opt_reload_needs_check))
            r.sub.typeface = if (on) Ui.mono(ctx) else Ui.font(400)
        }
        localRow?.alpha = if (checkOn) 1f else 0.55f
        if (::saveBtn.isInitialized) refreshSaveBtn()
    }

    private fun localBlocks(): Boolean = checkOn && localCheck?.status == StepStatus.FAILED

    private fun refreshSaveBtn() {
        val checking = checkOn && hasChecks
        // 1.2.20 C54-B (rev-vc66 NIT-5): a failed local check no longer greys Save out (alpha 0.5 read as "disabled" while a
        // tap still opens the blocked sheet): full alpha, the danger pill (cl_err on cl_err_soft, alert icon), an honest
        // label, and TalkBack hears what the tap does. Back to the accent pill once the check passes or is switched off.
        val look = SaveTapRule.look(checking, localBlocks())
        val blocked = look == SaveTapRule.Look.BLOCKED
        saveBtn.alpha = SaveTapRule.alpha(look)
        saveBtn.text = ctx.getString(when (look) {
            SaveTapRule.Look.BLOCKED -> R.string.ed_sv_save_blocked
            SaveTapRule.Look.SAVE_AND_CHECK -> R.string.ed_sv_save_check
            SaveTapRule.Look.SAVE -> R.string.ed_sv_save
        })
        val fg = if (blocked) R.color.cl_err else R.color.cl_on_accent
        saveBtn.setTextColor(Ui.color(ctx, fg))
        val d = Ui.icon(ctx, if (blocked) R.drawable.ic_cl_alert else R.drawable.ic_cl_check, fg)
        val sz = dp(ctx, 20); d.setBounds(0, 0, sz, sz)
        saveBtn.setCompoundDrawablesRelative(d, null, null, null)
        saveBtn.background = Ui.ripple(ctx, Ui.round(ctx, Ui.color(ctx, if (blocked) R.color.cl_err_soft else R.color.cl_accent), 26f), 26f, !blocked)
        saveBtn.contentDescription = if (blocked) ctx.getString(R.string.ed_sv_save_blocked_a11y) else null
        // 1.2.21 C55-B (rev-vc67 NIT-3): TalkBack says what the tap does — "Double-tap to show why", not the label again
        if (blocked) Ui.a11yActions(saveBtn, click = ctx.getString(R.string.ed_sv_save_blocked_click)) else Ui.a11yActions(saveBtn)
    }

    private fun footer(identical: Boolean) {
        if (identical) {
            SaveUi.pair(ctx, page.footer, null, Controls.primary(ctx, ctx.getString(R.string.ed_sv_keep_editing)) { keepEditing() })
            return
        }
        saveBtn = Controls.primary(ctx, ctx.getString(R.string.ed_sv_save_check), R.drawable.ic_cl_check) { onSaveTap() }
        SaveUi.pair(ctx, page.footer, Controls.ghost(ctx, ctx.getString(R.string.ed_sv_keep_editing)) { keepEditing() }, saveBtn)
        refreshSaveBtn()
    }

    private fun onSaveTap() {
        // 1.2.19 C53-B (scope f): a failed local check opens the blocked sheet (its "Go to line N" included) without saving
        val lc = localCheck
        if (SaveTapRule.onSaveTap(checkOn, lc?.status == StepStatus.FAILED) == SaveTapRule.Tap.SHOW_LOCAL_BLOCKED && lc != null) {
            Haptics.reject(saveBtn)
            SaveSheet(this, emptyList(), force = false, backup = backupOn).showLocalBlocked(lc)
            return
        }
        Haptics.confirm(saveBtn)
        run(force = false, backup = backupOn)
    }

    // ------------------------------------------------------------------------------------------------ edit command
    private fun editCommand() {
        if (serverSpecs.size > 1) {
            Menus.show(stage, ctx.getString(R.string.ed_sv_edit_command), null, serverSpecs.map { v ->
                MenuItem(R.drawable.ic_cl_terminal, v.label, note = templates[v.id]) { editCommand(v) }
            })
        } else serverSpecs.firstOrNull()?.let { editCommand(it) }
    }

    private fun editCommand(v: ValidatorSpec) {
        val d = CDialog(stage).title(ctx.getString(R.string.ed_sv_edit_command_title, v.label))
        val f = FieldRow(ctx, ctx.getString(R.string.ed_sv_edit_command_label), mono = true)
        f.input(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or InputType.TYPE_TEXT_FLAG_MULTI_LINE)
        f.setValue(templates[v.id] ?: v.command)
        val modeHelp = ctx.getString(when (v.mode) {
            CheckMode.PRE_SAVE_TEMP -> R.string.ed_sv_edit_command_pre
            else -> R.string.ed_sv_edit_command_post
        })
        f.helper(listOf(ctx.getString(R.string.ed_sv_edit_command_help), modeHelp,
            ctx.getString(if (sudo) R.string.ed_sv_edit_command_sudo else R.string.ed_sv_edit_command_nosudo)).joinToString("\n"))
        d.custom.addView(f, lp(MATCH, WRAP))
        d.action(ctx.getString(R.string.ed_sv_edit_command_reset), dismissOnTap = false) { f.setValue(v.command) }
        d.action(ctx.getString(R.string.cl_cancel))
        d.action(ctx.getString(R.string.ed_sv_edit_command_save), primary = true) {
            val t = f.value.trim().ifEmpty { v.command }
            templates[v.id] = t
            prefs.setCommand(s.hostId, v.id, t, v.command)
            refreshChecks()
        }
        f.ime(EditorInfo.IME_ACTION_DONE)
        d.show()
    }

    // ------------------------------------------------------------------------------------------------ save run
    /** Runs SaveEngine.save; [force] = D-12 Overwrite; [backup] = the switch (or false for "Save without a backup"). */
    fun run(force: Boolean, backup: Boolean) {
        val checks = if (checkOn) specs else emptyList()
        val overrides = HashMap<String, String>()
        if (checkOn) for (v in serverSpecs) templates[v.id]?.takeIf { it != v.command }?.let { overrides[v.id] = it }
        val opts = SaveOptions(
            backup = backup, checks = checks, commandOverrides = overrides,
            localCheck = if (checkOn) localCheck else null, sudoForChecks = sudo, force = force,
        )
        val pre = checkOn && serverSpecs.any { it.mode == CheckMode.PRE_SAVE_TEMP }
        val post = checkOn && serverSpecs.any { it.mode == CheckMode.POST_SAVE }
        val planned = SaveRules.plannedSteps(local = opts.localCheck != null, pre = pre, backup = backup, post = post)
        val sheet = SaveSheet(this, planned, force, backup)
        sheet.showProgress()
        val base = opened
        s.io({ s.engine.save(base, newText, opts) { id -> main.post { sheet.at(id) } } }) { r ->
            r.fold({ res -> handle(sheet, res) }, { t -> sheet.showError(t) })
        }
    }

    private fun handle(sheet: SaveSheet, res: SaveResult) {
        when (res) {
            is SaveResult.Saved -> {
                s.onBaseline(res.reopened)
                opened = res.reopened
                end = End.SAVED
                page.close()
                onSaved()
                sheet.showSaved(res, diff)
            }
            is SaveResult.Blocked -> when (res.reason) {
                com.lulabs.consolu.core.edit.Block.CONFLICT -> {
                    sheet.dismiss()
                    if (alreadyOnServer(res.theirs)) recoverAlreadySaved() else ConflictSheet.show(this, res)
                }
                else -> sheet.showBlocked(res)
            }
        }
    }

    /** After a dropped connection during WRITE, the retry's CONFLICT may just be our own write landing: same bytes. */
    private fun alreadyOnServer(theirs: ByteArray?): Boolean {
        val t = theirs ?: return false
        val dt = opened.decoded as? Decoded.Text ?: return false
        return try { TextCodec.encode(newText, dt).contentEquals(t) } catch (_: Throwable) { false }
    }

    private fun recoverAlreadySaved() {
        val path = opened.path; val root = opened.viaRoot
        s.io({ s.engine.open(path, root) }) { r ->
            r.onSuccess { o ->
                s.onBaseline(o); opened = o
                end = End.SAVED
                page.close()
                onSaved()
                stage.snack(ctx.getString(R.string.ed_sv_already_saved))
            }.onFailure { stage.snack(ctx.getString(R.string.ed_sv_reopen_failed)) }
        }
    }

    /** Conflict "Reload": the server copy becomes the baseline; the user's text is discarded (after a confirm). */
    fun reloadFromServer() {
        val path = opened.path; val root = opened.viaRoot
        s.io({ s.engine.open(path, root) }) { r ->
            r.onSuccess { o ->
                s.onBaseline(o); opened = o
                end = End.KEEP_EDITING
                page.close()
                onKeepEditing()
                stage.snack(ctx.getString(R.string.ed_sv_reloaded_file))
            }.onFailure { stage.snack(ctx.getString(R.string.ed_sv_reopen_failed)) }
        }
    }

    /** The "Keep a backup" switch as the user left it (conflict Overwrite keeps their choice). */
    fun backupWanted(): Boolean = backupOn

    /** saveux03 S5: there is a POST_SAVE check to run again after "Restore previous". */
    fun canRecheck(): Boolean = checkOn && Recheck.specs(serverSpecs).isNotEmpty()

    /**
     * saveux03 S5: the same POST_SAVE check(s) as this save — same commands (overrides), same sudo rule (secfix03
     * SHOULD-1, on the restored file), same timeout — on [o] after a restore, through SaveEngine.check (the save's own
     * runCheck). Blocking: call inside [EditSession.io].
     */
    fun recheck(o: Opened): List<Step> {
        val overrides = HashMap<String, String>()
        for (v in serverSpecs) templates[v.id]?.takeIf { it != v.command }?.let { overrides[v.id] = it }
        return s.engine.check(o, SaveOptions(backup = false, checks = Recheck.specs(serverSpecs), commandOverrides = overrides,
            sudoForChecks = Validators.checksNeedSudo(o, specs)))
    }

    /** Blocked sheet "Keep editing": leave Review for the editor (text kept). */
    fun backToEditor() = keepEditing()

    // the result sheet needs these
    fun reloadSpecFor(res: SaveResult.Saved) = if (reloadOn && checkOn) res.reload else null
    fun checkTool(): String = serverSpecs.firstOrNull()?.let { SaveRules.shortTool(templates[it.id] ?: it.command) } ?: ""
    /** The tool's name for titles ("Saved, and nginx likes it"): ValidatorSpec.tool ("nginx", "sshd", "JSON"…). */
    fun checkLabel(): String = serverSpecs.firstOrNull()?.tool ?: (localSpec?.tool ?: "")
    fun checkId(): String? = serverSpecs.firstOrNull()?.id
    /** saveux03 S5: the spec behind a check step (for the service name in "nginx keeps running the old one"). */
    fun checkSpec(id: String?): ValidatorSpec? = serverSpecs.firstOrNull { it.id == id } ?: serverSpecs.firstOrNull()
    /** "JSON" / "YAML" / "TOML" (the LOCAL check's format), else the language label. */
    fun localFormat(): String = localSpec?.local?.name ?: s.langLabel
    fun checkDisplay(id: String?): String? {
        val v = serverSpecs.firstOrNull { it.id == id } ?: serverSpecs.firstOrNull() ?: return null
        return SaveRules.display(templates[v.id] ?: v.command, opened.realPath, SaveRules.parent(opened.realPath), ctx.getString(R.string.ed_sv_temp_label), sudo, ctx.getString(R.string.ed_sv_cmd_or))
    }
    fun reloadDisplay(spec: com.lulabs.consolu.core.edit.ReloadSpec, o: Opened): String =
        SaveRules.display(spec.command, o.realPath, SaveRules.parent(o.realPath), ctx.getString(R.string.ed_sv_temp_label), Validators.checksNeedSudo(o, specs), ctx.getString(R.string.ed_sv_cmd_or))
    val sudoWrites: Boolean get() = opened.viaRoot
}

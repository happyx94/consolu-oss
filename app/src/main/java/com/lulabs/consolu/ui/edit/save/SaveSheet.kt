package com.lulabs.consolu.ui.edit.save

import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import com.lulabs.consolu.R
import com.lulabs.consolu.core.edit.Block
import com.lulabs.consolu.core.edit.DiffResult
import com.lulabs.consolu.core.edit.ExecOutcome
import com.lulabs.consolu.core.edit.ReloadSpec
import com.lulabs.consolu.core.edit.SaveResult
import com.lulabs.consolu.core.edit.Step
import com.lulabs.consolu.core.edit.StepId
import com.lulabs.consolu.core.edit.StepStatus
import com.lulabs.consolu.ui.common.Fmt
import com.lulabs.consolu.ui.kit.CDialog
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
import com.lulabs.consolu.ui.kit.spinner

/**
 * Consolu 0.3 "Edit" (lane editor-save): one sheet per save run. First the ticking step list (D-10 order: checking for
 * changes on the server → [local check] → [pre-check] → backing up → writing → [post-check] → verifying); then, in the
 * same sheet, the result (mock 08) or a blocked state. There is no Cancel: SaveEngine has no cancel hook (REQUEST in the
 * lane file) and every server step is bounded by its timeout; Back is off while it runs.
 */
internal class SaveSheet(private val rv: Review, private val planned: List<StepId>, private val force: Boolean,
                         private val backup: Boolean) {
    private val ctx = rv.ctx
    private val stage = rv.stage
    private val sheet = Sheet(stage)
    private val rows = LinkedHashMap<StepId, SaveUi.StepRow>()
    private var titleV: TextView? = null
    // saveux03 S5/S6: the result header's tile + sub, the "what state is the server in" line, the last restore failure row
    private var tileV: View? = null
    private var subV: TextView? = null
    private var bodyV: TextView? = null
    private var failRow: SaveUi.StepRow? = null

    // ------------------------------------------------------------------------------------------------ progress
    fun showProgress() {
        sheet.cancelable = false
        header(spinnerTile(), ctx.getString(R.string.ed_sv_saving_title, com.lulabs.consolu.ui.files.model.Names.visible(rv.name)), null)
        val list = Ui.vbox(ctx)
        Ui.pad(list, 22, 0, 22, 6)
        for (id in planned) {
            val r = SaveUi.StepRow(ctx, stepLabel(id))
            rows[id] = r
            list.addView(r, lp(MATCH, WRAP))
        }
        sheet.body.addView(list, lp(MATCH, WRAP))
        val note = Ui.text(ctx, ctx.getString(R.string.ed_sv_saving_keep_open), Type.CAPTION, R.color.cl_muted).apply { gravity = Gravity.CENTER }
        sheet.footer.addView(note, lp(MATCH, WRAP).m(ctx, 22, 6, 22, 8))
        sheet.show()
    }

    /** SaveEngine progress: [id] started. Earlier planned rows tick to done; the final result replaces them anyway. */
    fun at(id: StepId) {
        val idx = planned.indexOf(id)
        if (idx < 0) return
        for ((k, row) in rows) {
            val i = planned.indexOf(k)
            if (i < idx && (row.mark == SaveUi.Mark.PENDING || row.mark == SaveUi.Mark.RUNNING)) row.setMark(SaveUi.Mark.OK)
        }
        rows[id]?.setMark(SaveUi.Mark.RUNNING)
    }

    fun dismiss() { sheet.cancelable = true; sheet.dismiss() }

    private fun stepLabel(id: StepId): String = when (id) {
        StepId.CONFLICT -> ctx.getString(R.string.ed_sv_step_conflict)
        StepId.LOCAL_CHECK -> ctx.getString(R.string.ed_sv_step_local, rv.localFormat())
        StepId.PRE_CHECK, StepId.POST_CHECK -> ctx.getString(R.string.ed_sv_step_check, rv.checkTool())
        StepId.BACKUP -> ctx.getString(R.string.ed_sv_step_backup)
        StepId.WRITE -> ctx.getString(if (rv.sudoWrites) R.string.ed_sv_step_write_sudo else R.string.ed_sv_step_write)
        StepId.VERIFY -> ctx.getString(R.string.ed_sv_step_verify)
    }

    // ------------------------------------------------------------------------------------------------ chrome
    private fun reset() {
        sheet.body.removeAllViews(); sheet.footer.removeAllViews(); rows.clear()
        sheet.cancelable = true
        tileV = null; subV = null; bodyV = null; failRow = null
    }

    private fun header(tile: View, title: CharSequence, sub: CharSequence?) {
        val row = Ui.hbox(ctx).apply { gravity = Gravity.CENTER_VERTICAL }
        Ui.pad(row, 20, 2, 20, 14)
        row.addView(tile, lp(dp(ctx, 52), dp(ctx, 52)).m(ctx, 0, 0, 14, 0))
        tileV = tile
        val col = Ui.vbox(ctx)
        val t = Ui.text(ctx, title, Type.HEADLINE).apply {
            isAccessibilityHeading = true
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            setLineSpacing(0f, 1.1f)
        }
        titleV = t
        col.addView(t, lp(MATCH, WRAP))
        if (!sub.isNullOrEmpty()) col.addView(Ui.text(ctx, sub, Type.BODY_SM, R.color.cl_muted).apply { setLineSpacing(0f, 1.2f); subV = this },
            lp(MATCH, WRAP).m(ctx, 0, 4, 0, 0))
        row.addView(col, lp(0, WRAP, 1f))
        sheet.body.addView(row, lp(MATCH, WRAP))
        sheet.title(title)
    }

    private fun spinnerTile(): View = android.widget.FrameLayout(ctx).apply {
        background = Ui.round(ctx, Ui.color(ctx, R.color.cl_accent_soft), 18f)
        addView(spinner(ctx, 26, R.color.cl_accent_text), Ui.flp(dp(ctx, 26), dp(ctx, 26), Gravity.CENTER))
        Ui.quiet(this)
    }

    /** saveux03 S5: swaps the result tile in place (restore → ok / err / info). */
    private fun setTile(v: View) {
        val old = tileV ?: return
        val p = old.parent as? LinearLayout ?: return
        val i = p.indexOfChild(old)
        val l = old.layoutParams
        p.removeViewAt(i); p.addView(v, i, l)
        tileV = v
    }

    private fun setTitle(t: CharSequence) { titleV?.text = t; sheet.title(t) }

    private fun okTile() = SaveUi.bigTile(ctx, R.drawable.ic_cl_check, R.color.cl_ok, R.color.cl_ok_soft)
    private fun errTile(icon: Int = R.drawable.ic_cl_alert) = SaveUi.bigTile(ctx, icon, R.color.cl_err, R.color.cl_err_soft)
    private fun infoTile(icon: Int = R.drawable.ic_cl_info) = SaveUi.bigTile(ctx, icon, R.color.cl_info, R.color.cl_info_soft)

    private fun output(command: String?, step: Step?): SaveUi.OutputBox? {
        if (step == null || (step.output.isNullOrEmpty() && command == null)) return null
        val box = SaveUi.OutputBox(ctx, stage)
        box.set(command, step.output, step.truncated)
        sheet.body.addView(box, lp(MATCH, WRAP).m(ctx, 16, 0, 16, 12))
        return box
    }

    private fun checklist(): LinearLayout {
        val list = Ui.vbox(ctx)
        Ui.pad(list, 22, 0, 22, 4)
        sheet.body.addView(list, lp(MATCH, WRAP))
        return list
    }

    private fun linkButton(label: CharSequence, onTap: () -> Unit): TextView =
        Ui.text(ctx, label, Type.BUTTON_SM, R.color.cl_muted).apply {
            textSize = 14f
            gravity = Gravity.CENTER
            minHeight = dp(ctx, 48)
            Ui.pad(this, 16, 0, 16, 0)
            Ui.clickable(this, 24f, neutral = true) { onTap() }
        }

    private fun footerRow(): LinearLayout = Ui.hbox(ctx).apply { gravity = Gravity.CENTER_VERTICAL; Ui.pad(this, 16, 4, 16, 4) }

    // ------------------------------------------------------------------------------------------------ result: saved
    fun showSaved(res: SaveResult.Saved, diff: DiffResult?) {
        reset()
        val failed = SaveRules.failedCheck(res.steps)
        val missing = SaveRules.missingCheck(res.steps)
        val passed = SaveRules.passedChecks(res.steps)
        val localOk = res.steps.firstOrNull { it.id == StepId.LOCAL_CHECK && it.status == StepStatus.OK }
        val label = rv.checkLabel()
        val tool = rv.checkTool()
        val title = when {
            res.unchanged -> ctx.getString(R.string.ed_sv_saved_unchanged)
            res.postCheckFailed -> ctx.getString(R.string.ed_sv_saved_post_failed, tool)
            missing != null -> ctx.getString(R.string.ed_sv_saved_no_tool, label)
            passed.isNotEmpty() -> ctx.getString(R.string.ed_sv_saved_ok, label)
            localOk != null -> ctx.getString(R.string.ed_sv_saved_local_ok, rv.localFormat())
            else -> ctx.getString(R.string.ed_sv_saved)
        }
        val tile = when {
            res.postCheckFailed -> errTile()
            missing != null || res.unchanged -> infoTile()
            else -> okTile()
        }
        val n = diff?.changeBlocks ?: 0 // ed10: places changed, like the editor's status (one line split = 1 change)
        val subParts = ArrayList<String>()
        subParts += com.lulabs.consolu.ui.files.model.Names.visible(rv.name)
        if (n > 0 && !res.unchanged) subParts += Fmt.plural(ctx, R.plurals.ed_sv_n_changes, n, n)
        subParts += ctx.getString(if (res.backupPath != null) R.string.ed_sv_backup_kept else R.string.ed_sv_backup_none)
        header(tile, title, subParts.joinToString(ctx.getString(R.string.cl_sep)))
        if (res.postCheckFailed) {
            Haptics.reject(sheet)
            // saveux03 S5: say what state the server is in, and don't let a stray Back / scrim tap / swipe close it — the
            // broken config is live; only "Keep & fix" or "Restore previous" leave this state.
            bodyV = Ui.text(ctx, ctx.getString(R.string.ed_sv_post_failed_body, SaveRules.serviceName(rv.checkSpec(failed?.validatorId))),
                Type.BODY_SM, R.color.cl_text).apply { setLineSpacing(0f, 1.2f) }
            sheet.body.addView(bodyV, lp(MATCH, WRAP).m(ctx, 22, 0, 22, 12))
            sheet.cancelable = false
        } else Haptics.confirm(sheet)

        val shownCheck = failed ?: passed.firstOrNull()
        val box = output(shownCheck?.let { rv.checkDisplay(it.validatorId) }, shownCheck)
        val list = checklist()
        doneRows(list, res.steps, res)
        // footer
        val reload = if (res.postCheckFailed) null else rv.reloadSpecFor(res)
        val row = footerRow()
        sheet.footer.addView(row, lp(MATCH, WRAP))
        val restorable = res.backupPath != null
        if (res.postCheckFailed) {
            val keep = Controls.ghost(ctx, ctx.getString(R.string.ed_sv_keep_fix)) { dismiss() }
            if (restorable) {
                lateinit var undo: TextView
                undo = Controls.primary(ctx, ctx.getString(R.string.ed_sv_restore_previous), R.drawable.ic_cl_undo) {
                    restoreInPlace(res, box, list, listOf(keep, undo), undo, ctx.getString(R.string.ed_sv_restore_previous))
                }
                SaveUi.pair(ctx, row, keep, undo)
            } else {
                SaveUi.pair(ctx, row, null, Controls.primary(ctx, ctx.getString(R.string.ed_sv_keep_fix)) { dismiss() })
                sheet.footer.addView(Ui.text(ctx, ctx.getString(R.string.ed_sv_no_backup_to_restore), Type.CAPTION, R.color.cl_muted).apply { gravity = Gravity.CENTER },
                    lp(MATCH, WRAP).m(ctx, 22, 4, 22, 4))
            }
        } else if (reload != null) {
            val notNow = Controls.ghost(ctx, ctx.getString(R.string.ed_sv_not_now)) { dismiss() }
            lateinit var go: TextView
            go = Controls.primary(ctx, reloadLabel(reload), R.drawable.ic_cl_refresh) { reloadNow(reload, res, go, row, box, list) }
            SaveUi.pair(ctx, row, notNow, go)
            if (restorable) {
                lateinit var link: TextView
                link = linkButton(ctx.getString(R.string.ed_sv_restore_link)) { confirmRestore(res) { restoreInPlace(res, box, list, listOf(link, notNow, go), null, null) } }
                sheet.footer.addView(link, lp(MATCH, WRAP))
            }
        } else {
            val done = Controls.primary(ctx, ctx.getString(R.string.ed_sv_done)) { dismiss() }
            SaveUi.pair(ctx, row, null, done)
            if (restorable && !res.unchanged) {
                lateinit var link: TextView
                link = linkButton(ctx.getString(R.string.ed_sv_restore_link)) { confirmRestore(res) { restoreInPlace(res, box, list, listOf(link, done), null, null) } }
                sheet.footer.addView(link, lp(MATCH, WRAP))
            }
        }
    }

    /** Mock 08 checklist with real values: Written (with sudo) · 644 · root; Backup saved · name; Config check passed · 0.2 s. */
    private fun doneRows(list: LinearLayout, steps: List<Step>, saved: SaveResult.Saved?) {
        for (st in steps) {
            val r: SaveUi.StepRow? = when (st.id) {
                StepId.CONFLICT -> null
                StepId.WRITE -> when (st.status) {
                    StepStatus.OK -> {
                        val e = saved?.reopened?.entry
                        // 1.0 fix41 (SEC39-3 class): the server's owner name through Names.visible (display only)
                        val v = e?.let { SaveRules.octal(it.mode) + ctx.getString(R.string.cl_sep) +
                            com.lulabs.consolu.ui.files.model.Names.visible(it.ownerName ?: if (it.uid == 0) "root" else it.uid.toString()) }
                        SaveUi.StepRow(ctx, ctx.getString(if (rv.sudoWrites) R.string.ed_sv_done_written_sudo else R.string.ed_sv_done_written), v).also { it.setMark(SaveUi.Mark.OK) }
                    }
                    StepStatus.SKIPPED -> SaveUi.StepRow(ctx, ctx.getString(R.string.ed_sv_done_write_skipped)).also { it.setMark(SaveUi.Mark.INFO) }
                    StepStatus.FAILED -> SaveUi.StepRow(ctx, ctx.getString(R.string.ed_sv_done_write_failed)).also { it.setMark(SaveUi.Mark.FAILED) }
                    else -> null
                }
                StepId.BACKUP -> when (st.status) {
                    StepStatus.OK -> SaveUi.StepRow(ctx, ctx.getString(R.string.ed_sv_done_backup), saved?.backupPath?.let { SaveRules.basename(it) }).also { it.setMark(SaveUi.Mark.OK) }
                    StepStatus.SKIPPED -> SaveUi.StepRow(ctx, ctx.getString(R.string.ed_sv_done_backup_off)).also { it.setMark(SaveUi.Mark.SKIPPED) }
                    StepStatus.FAILED -> SaveUi.StepRow(ctx, ctx.getString(R.string.ed_sv_done_backup_failed)).also { it.setMark(SaveUi.Mark.FAILED) }
                    else -> null
                }
                StepId.LOCAL_CHECK -> when (st.status) {
                    StepStatus.OK -> SaveUi.StepRow(ctx, ctx.getString(R.string.ed_sv_done_local_ok, rv.localFormat()), Fmt.ms(ctx, st.ms)).also { it.setMark(SaveUi.Mark.OK) }
                    StepStatus.FAILED -> SaveUi.StepRow(ctx, ctx.getString(R.string.ed_sv_done_local_bad, rv.localFormat())).also { it.setMark(SaveUi.Mark.FAILED) }
                    else -> null
                }
                StepId.PRE_CHECK, StepId.POST_CHECK -> when (st.status) {
                    StepStatus.OK -> SaveUi.StepRow(ctx, ctx.getString(R.string.ed_sv_done_check_ok), Fmt.ms(ctx, st.ms)).also { it.setMark(SaveUi.Mark.OK) }
                    StepStatus.FAILED -> SaveUi.StepRow(ctx, ctx.getString(R.string.ed_sv_done_check_bad, rv.checkTool()),
                        st.exit?.let { ctx.getString(R.string.ed_sv_exit, it) } ?: Fmt.ms(ctx, st.ms)).also { it.setMark(SaveUi.Mark.FAILED) }
                    StepStatus.NOT_AVAILABLE -> SaveUi.StepRow(ctx, ctx.getString(R.string.ed_sv_done_check_missing, rv.checkLabel())).also { it.setMark(SaveUi.Mark.INFO) }
                    StepStatus.SKIPPED -> null
                }
                StepId.VERIFY -> when (st.status) {
                    StepStatus.FAILED -> SaveUi.StepRow(ctx, ctx.getString(R.string.ed_sv_done_verify_bad)).also { it.setMark(SaveUi.Mark.FAILED) }
                    else -> null
                }
            }
            if (r != null) list.addView(r, lp(MATCH, WRAP))
        }
    }

    private fun reloadLabel(spec: ReloadSpec): String =
        if (spec.id.contains("compose") || spec.id.contains("apply") || rv.checkId() == "compose") ctx.getString(R.string.ed_sv_apply)
        else ctx.getString(R.string.ed_sv_reload_tool, rv.checkLabel().ifEmpty { spec.label })

    private fun reloadNow(spec: ReloadSpec, res: SaveResult.Saved, btn: TextView, row: LinearLayout, box0: SaveUi.OutputBox?, list: LinearLayout) {
        btn.isEnabled = false; btn.alpha = 0.6f
        btn.text = ctx.getString(R.string.ed_sv_reloading)
        // secfix03 (sec-0.3 SHOULD-1): same flag as the checks and the Review display (SaveFlow.sudo / reloadDisplay).
        val sudo = try { com.lulabs.consolu.core.edit.Validators.checksNeedSudo(res.reopened, com.lulabs.consolu.core.edit.Validators.pickFor(res.reopened)) }
            catch (_: Throwable) { SaveRules.needsRoot(res.reopened) }
        rv.s.io({ rv.s.engine.reload(spec, res.reopened, sudo) }) { r ->
            r.onSuccess { out ->
                val box = box0 ?: SaveUi.OutputBox(ctx, stage).also { b ->
                    val at = sheet.body.indexOfChild(list).coerceAtLeast(0)
                    sheet.body.addView(b, at, lp(MATCH, WRAP).m(ctx, 16, 0, 16, 12))
                }
                box.set(rv.reloadDisplay(spec, res.reopened), combined(out), out.truncated)
                val ok = out.exit == 0 && !out.timedOut
                val v = when {
                    out.timedOut -> ctx.getString(R.string.ed_sv_timed_out)
                    ok -> Fmt.ms(ctx, out.ms)
                    else -> out.exit?.let { ctx.getString(R.string.ed_sv_exit, it) } ?: Fmt.ms(ctx, out.ms)
                }
                val sr = SaveUi.StepRow(ctx, ctx.getString(if (ok) R.string.ed_sv_done_reloaded else R.string.ed_sv_done_reload_failed, reloadLabel(spec)), v)
                sr.setMark(if (ok) SaveUi.Mark.OK else SaveUi.Mark.FAILED)
                list.addView(sr, lp(MATCH, WRAP))
                titleV?.text = ctx.getString(if (ok) R.string.ed_sv_reloaded_title else R.string.ed_sv_reload_failed_title, rv.checkLabel().ifEmpty { spec.label })
                if (ok) Haptics.confirm(btn) else Haptics.reject(btn)
                SaveUi.pair(ctx, row, null, Controls.primary(ctx, ctx.getString(R.string.ed_sv_done)) { dismiss() })
            }.onFailure {
                btn.isEnabled = true; btn.alpha = 1f; btn.text = reloadLabel(spec)
                stage.snack(ctx.getString(R.string.ed_sv_reload_unreachable))
            }
        }
    }

    private fun combined(o: ExecOutcome): String =
        listOf(o.stderr.trimEnd(), o.stdout.trimEnd()).filter { it.isNotEmpty() }.joinToString("\n")

    private fun confirmRestore(res: SaveResult.Saved, go: () -> Unit) {
        val bp = res.backupPath ?: return
        CDialog.confirm(stage, ctx.getString(R.string.ed_sv_restore_confirm_title),
            ctx.getString(R.string.ed_sv_restore_confirm_body, SaveRules.basename(bp)), ctx.getString(R.string.ed_sv_restore)) { go() }
    }

    /**
     * saveux03 S5/S6: restore in this sheet instead of closing it with a snack. A step row ticks "Restoring…" →
     * "Restored the previous version · <backup>", then the same POST_SAVE check runs again on the restored file
     * ("nginx -t passed · 0.2 s" / "still finds a problem" / "Couldn't run … again"), the title and tile follow, and the
     * footer becomes Done. A failure is a step row too, worded by what is known: lost connection → "check Backups";
     * anything else happens before the atomic rename → "The server still has the version you just saved." The footer
     * comes back for another try. [busy] are disabled meanwhile; [btn] (with [btnLabel]) shows "Restoring…".
     */
    private fun restoreInPlace(res: SaveResult.Saved, box0: SaveUi.OutputBox?, list: LinearLayout, busy: List<TextView>, btn: TextView?, btnLabel: String?) {
        val bp = res.backupPath ?: return
        failRow?.let { list.removeView(it) }
        failRow = null
        for (b in busy) { b.isEnabled = false; b.alpha = 0.6f }
        btn?.text = ctx.getString(R.string.ed_sv_restoring)
        val step = SaveUi.StepRow(ctx, ctx.getString(R.string.ed_sv_restoring)).apply {
            setMark(SaveUi.Mark.RUNNING); accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        list.addView(step, lp(MATCH, WRAP))
        rv.s.io({ rv.s.engine.restore(res.reopened, bp) }) { r ->
            r.onSuccess { o ->
                rv.s.onBaseline(o)
                rv.opened = o
                step.labelV.text = ctx.getString(R.string.ed_sv_restored)
                step.value(SaveRules.basename(bp))
                step.setMark(SaveUi.Mark.OK)
                val bv = bodyV
                if (bv != null) bv.text = ctx.getString(R.string.ed_sv_restored_body)
                else sheet.body.addView(Ui.text(ctx, ctx.getString(R.string.ed_sv_restored_body), Type.BODY_SM, R.color.cl_text)
                    .apply { setLineSpacing(0f, 1.2f); bodyV = this }, 1.coerceAtMost(sheet.body.childCount), lp(MATCH, WRAP).m(ctx, 22, 0, 22, 12))
                subV?.text = com.lulabs.consolu.ui.files.model.Names.visible(rv.name)
                setTitle(ctx.getString(R.string.ed_sv_restored))
                if (rv.canRecheck()) recheckAfterRestore(o, box0, list)
                else { setTile(okTile()); Haptics.confirm(step); finishRestore() }
            }.onFailure { t ->
                val lost = RestoreRules.lost(t)
                step.labelV.text = ctx.getString(if (lost) R.string.ed_sv_restore_lost else R.string.ed_sv_restore_failed)
                step.setMark(if (lost) SaveUi.Mark.INFO else SaveUi.Mark.FAILED)
                failRow = step
                for (b in busy) { b.isEnabled = true; b.alpha = 1f }
                if (btn != null && btnLabel != null) btn.text = btnLabel
                Haptics.reject(step)
            }
        }
    }

    private fun recheckAfterRestore(o: com.lulabs.consolu.core.edit.Opened, box0: SaveUi.OutputBox?, list: LinearLayout) {
        val tool = rv.checkTool()
        val step = SaveUi.StepRow(ctx, ctx.getString(R.string.ed_sv_recheck_running, tool)).apply {
            setMark(SaveUi.Mark.RUNNING); accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        list.addView(step, lp(MATCH, WRAP))
        rv.s.io({ rv.recheck(o) }) { r ->
            val v = r.getOrNull()?.let { Recheck.verdict(it) }
            when (v?.status) {
                StepStatus.OK, StepStatus.FAILED -> {
                    val ok = v.status == StepStatus.OK
                    val box = box0 ?: SaveUi.OutputBox(ctx, stage).also { b ->
                        sheet.body.addView(b, sheet.body.indexOfChild(list).coerceAtLeast(0), lp(MATCH, WRAP).m(ctx, 16, 0, 16, 12))
                    }
                    box.set(rv.checkDisplay(v.validatorId), v.output, v.truncated)
                    step.labelV.text = ctx.getString(if (ok) R.string.ed_sv_recheck_ok else R.string.ed_sv_recheck_bad, tool)
                    step.value(if (ok) Fmt.ms(ctx, v.ms) else v.exit?.let { ctx.getString(R.string.ed_sv_exit, it) } ?: Fmt.ms(ctx, v.ms))
                    step.setMark(if (ok) SaveUi.Mark.OK else SaveUi.Mark.FAILED)
                    if (!ok) setTitle(ctx.getString(R.string.ed_sv_restored_title_bad, tool))
                    setTile(if (ok) okTile() else errTile())
                    if (ok) Haptics.confirm(step) else Haptics.reject(step)
                }
                else -> { // NOT_AVAILABLE, or the connection dropped: the restore itself landed
                    step.labelV.text = ctx.getString(R.string.ed_sv_recheck_none, tool)
                    step.value(null)
                    step.setMark(SaveUi.Mark.INFO)
                    setTile(infoTile())
                    Haptics.confirm(step)
                }
            }
            finishRestore()
        }
    }

    /** The restore landed: one way out (Done), and the sheet can be dismissed again. */
    private fun finishRestore() {
        sheet.cancelable = true
        sheet.footer.removeAllViews()
        val row = footerRow()
        SaveUi.pair(ctx, row, null, Controls.primary(ctx, ctx.getString(R.string.ed_sv_done)) { dismiss() })
        sheet.footer.addView(row, lp(MATCH, WRAP))
    }

    // ------------------------------------------------------------------------------------------------ result: blocked
    /**
     * 1.2.19 C53-B (scope f): "Save and check" tapped while the local check failed — the PRE_CHECK_FAILED sheet from the
     * local step alone (title "Not saved: the <format> check failed", the parser line, "Go to line N" when it names one).
     * No save ran: nothing on the server changed.
     */
    fun showLocalBlocked(local: Step) {
        showBlocked(SaveResult.Blocked(steps = listOf(local), reason = Block.PRE_CHECK_FAILED, theirs = null, message = ""))
        sheet.show()
    }

    fun showBlocked(res: SaveResult.Blocked) {
        reset()
        val back = { dismiss() }
        val keep = { dismiss(); rv.backToEditor() }
        val row = footerRow()
        when (res.reason) {
            Block.PRE_CHECK_FAILED -> {
                val local = res.steps.firstOrNull { it.id == StepId.LOCAL_CHECK && it.status == StepStatus.FAILED }
                val pre = res.steps.firstOrNull { it.id == StepId.PRE_CHECK && it.status == StepStatus.FAILED }
                val title = if (pre == null && local != null) ctx.getString(R.string.ed_sv_not_saved_local, rv.localFormat())
                    else ctx.getString(R.string.ed_sv_not_saved_check, rv.checkTool())
                header(errTile(), title, ctx.getString(R.string.ed_sv_untouched))
                if (pre != null) output(rv.checkDisplay(pre.validatorId), pre)
                else if (local != null) output(null, Step(local.id, local.status, local.ms, null, local.detail ?: local.output, null))
                Haptics.reject(sheet)
                // 1.2.18 C52-B: a failed local parse that names a line → "Go to line N" takes its place (keeps editing there)
                val goTo = if (pre == null && local != null) rv.goToLabel() else null
                SaveUi.pair(ctx, row, Controls.ghost(ctx, ctx.getString(R.string.ed_sv_back_to_review)) { back() },
                    if (goTo != null) Controls.primary(ctx, goTo) { dismiss(); if (!rv.goToError()) rv.backToEditor() }
                    else Controls.primary(ctx, ctx.getString(R.string.ed_sv_keep_editing)) { keep() })
            }
            Block.BACKUP_FAILED -> {
                header(errTile(), ctx.getString(R.string.ed_sv_not_saved_backup), ctx.getString(R.string.ed_sv_untouched_backup,
                    ctx.getString(if (rv.opened.viaRoot) R.string.ed_sv_backup_dir_root else R.string.ed_sv_backup_dir_user)))
                detail(res.message)
                SaveUi.pair(ctx, row, Controls.ghost(ctx, ctx.getString(R.string.ed_sv_save_without_backup)) {
                    CDialog.confirm(stage, ctx.getString(R.string.ed_sv_save_without_backup_title), ctx.getString(R.string.ed_sv_save_without_backup_body),
                        ctx.getString(R.string.ed_sv_save_without_backup_yes), destructive = true) { dismiss(); rv.run(force, backup = false) }
                }, Controls.primary(ctx, ctx.getString(R.string.ed_sv_keep_editing)) { keep() })
            }
            Block.WRITE_FAILED -> {
                header(errTile(), ctx.getString(R.string.ed_sv_not_saved_write), ctx.getString(R.string.ed_sv_untouched))
                detail(res.message)
                SaveUi.pair(ctx, row, Controls.ghost(ctx, ctx.getString(R.string.cl_retry)) { dismiss(); rv.run(force, backup) },
                    Controls.primary(ctx, ctx.getString(R.string.ed_sv_keep_editing)) { keep() })
            }
            Block.PERMISSION_DENIED -> {
                val e = rv.opened.entry
                // 1.0 fix41 (SEC39-3 class): display only
                val owner = com.lulabs.consolu.ui.files.model.Names.visible(e.ownerName ?: if (e.uid == 0) "root" else e.uid.toString())
                header(errTile(R.drawable.ic_cl_lock), ctx.getString(R.string.ed_sv_cant_save), ctx.getString(R.string.ed_sv_no_sudo, owner))
                SaveUi.pair(ctx, row, Controls.ghost(ctx, ctx.getString(R.string.ed_sv_back_to_review)) { back() },
                    Controls.primary(ctx, ctx.getString(R.string.ed_sv_keep_editing)) { keep() })
            }
            Block.CONNECTION_LOST -> {
                val unknown = res.writeOutcomeUnknown
                header(infoTile(R.drawable.ic_cl_wifioff), ctx.getString(if (unknown) R.string.ed_sv_lost_writing else R.string.ed_sv_lost),
                    ctx.getString(if (unknown) R.string.ed_sv_lost_writing_body else R.string.ed_sv_lost_body))
                SaveUi.pair(ctx, row, Controls.ghost(ctx, ctx.getString(R.string.ed_sv_keep_editing)) { keep() },
                    Controls.primary(ctx, ctx.getString(R.string.cl_retry), R.drawable.ic_cl_refresh) { dismiss(); rv.run(force, backup) })
            }
            Block.CONFLICT -> { // handled by ConflictSheet; never shown here
                header(infoTile(), ctx.getString(R.string.ed_sv_conflict_title), null)
                SaveUi.pair(ctx, row, null, Controls.primary(ctx, ctx.getString(R.string.ed_sv_back_to_review)) { back() })
            }
        }
        if (res.steps.any { it.id != StepId.CONFLICT }) doneRows(checklist(), res.steps, null)
        sheet.footer.addView(row, lp(MATCH, WRAP))
    }

    /** The engine's plain English sentence (no file content) as a muted detail line. */
    private fun detail(msg: String?) {
        if (msg.isNullOrBlank()) return
        sheet.body.addView(Ui.text(ctx, msg, Type.CAPTION, R.color.cl_muted).apply { setLineSpacing(0f, 1.2f) },
            lp(MATCH, WRAP).m(ctx, 22, 0, 22, 12))
    }

    /** SaveEngine threw instead of returning a result (it shouldn't): edits are kept; Try again. */
    fun showError(t: Throwable) {
        reset()
        val io = t is java.io.IOException
        header(infoTile(if (io) R.drawable.ic_cl_wifioff else R.drawable.ic_cl_alert),
            ctx.getString(if (io) R.string.ed_sv_lost else R.string.ed_sv_error), ctx.getString(R.string.ed_sv_lost_body))
        val row = footerRow()
        SaveUi.pair(ctx, row, Controls.ghost(ctx, ctx.getString(R.string.ed_sv_keep_editing)) { dismiss(); rv.backToEditor() },
            Controls.primary(ctx, ctx.getString(R.string.cl_retry), R.drawable.ic_cl_refresh) { dismiss(); rv.run(force, backup) })
        sheet.footer.addView(row, lp(MATCH, WRAP))
    }
}

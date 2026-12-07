package com.lulabs.consolu.ui.edit.save

import com.lulabs.consolu.R
import com.lulabs.consolu.core.edit.Decoded
import com.lulabs.consolu.core.edit.SaveResult
import com.lulabs.consolu.core.edit.TextCodec
import com.lulabs.consolu.ui.kit.CDialog
import com.lulabs.consolu.ui.kit.Controls
import com.lulabs.consolu.ui.kit.Haptics
import com.lulabs.consolu.ui.kit.Sheet
import com.lulabs.consolu.ui.kit.Ui
import com.lulabs.consolu.ui.kit.Ui.MATCH
import com.lulabs.consolu.ui.kit.Ui.WRAP
import com.lulabs.consolu.ui.kit.Ui.dp
import com.lulabs.consolu.ui.kit.Ui.lp
import com.lulabs.consolu.ui.kit.Ui.m

/**
 * Consolu 0.3 "Edit" (lane editor-save; D-12): the file changed on the server after it was opened. Your text is never
 * thrown away without a confirm.
 *
 * Lane saveux03 (ux-0.3 S8/S9, secfix03's REQUEST): the sheet says what actually happened — [ConflictRules.reason]
 * reads SaveEngine's ConflictKind (its sentence only as a fallback, never shown raw) — and offers only what can work ([ConflictRules.plan]):
 *  - changed (or a file appeared): View changes (default tab = what the server changed: opened → theirs; second tab =
 *    server → yours), Overwrite (force; the confirm states the real backup state: "The server's version is saved as a
 *    backup first" / "Keep a backup is off: the server's version will be lost"), Reload the file;
 *  - removed: Save it again (force, re-creates the file);
 *  - only the owner / permissions changed (the text is what you opened): Save again (a normal save: the engine re-checks
 *    against the server as it is now; the file keeps its current mode);
 *  - replaced by a link, by a non-file, or the link you opened now points elsewhere: no write action at all (a link
 *    that wasn't there at open time is never written through — secfix03 MUST-1 — and a forced save would write the old
 *    target); Back to review or Keep editing, your text kept.
 */
internal object ConflictSheet {
    fun show(rv: Review, res: SaveResult.Blocked) {
        val ctx = rv.ctx
        val stage = rv.stage
        val sh = Sheet(stage)
        val plan = ConflictRules.plan(ConflictRules.reason(res.conflict, res.message, res.theirs), res.theirs, rv.opened.bytes)
        val (title, body) = when (plan.reason) {
            ConflictReason.CHANGED, ConflictReason.APPEARED -> R.string.ed_sv_conflict_title to R.string.ed_sv_conflict_body
            ConflictReason.REMOVED -> R.string.ed_sv_conflict_gone_title to R.string.ed_sv_conflict_gone_body
            ConflictReason.REPLACED_BY_LINK -> R.string.ed_sv_conflict_link_title to R.string.ed_sv_conflict_link_body
            ConflictReason.NOT_A_FILE -> R.string.ed_sv_conflict_notfile_title to R.string.ed_sv_conflict_notfile_body
            ConflictReason.LINK_MOVED -> R.string.ed_sv_conflict_linkmoved_title to R.string.ed_sv_conflict_linkmoved_body
            ConflictReason.OWNER_MODE -> R.string.ed_sv_conflict_owner_title to R.string.ed_sv_conflict_owner_body
        }
        val icon = when (plan.reason) {
            ConflictReason.REPLACED_BY_LINK, ConflictReason.LINK_MOVED -> R.drawable.ic_fl_link
            ConflictReason.OWNER_MODE -> R.drawable.ic_cl_lock
            else -> R.drawable.ic_cl_alert
        }
        sh.header(ctx.getString(title), ctx.getString(body, rv.name), SaveUi.bigTile(ctx, icon, R.color.cl_accent_text, R.color.cl_accent_soft))
        Haptics.reject(sh)
        val card = Controls.card(ctx)
        fun divider() { if (card.childCount > 0) card.addView(Ui.divider(ctx, 54), lp(MATCH, dp(ctx, 1))) }
        val theirs = res.theirs
        if (plan.view && theirs != null) {
            divider()
            card.addView(Controls.row(ctx, ctx.getString(R.string.ed_sv_conflict_view), ctx.getString(R.string.ed_sv_conflict_view_sub), R.drawable.ic_cl_eye)
                .onClick { viewChanges(rv, theirs) }.trail(Controls.chevron(ctx)), lp(MATCH, WRAP))
        }
        if (plan.overwrite) {
            divider()
            card.addView(Controls.row(ctx, ctx.getString(R.string.ed_sv_conflict_overwrite), ctx.getString(R.string.ed_sv_conflict_overwrite_sub),
                R.drawable.ic_cl_upload, R.color.cl_err).onClick {
                    val backup = rv.backupWanted()
                    CDialog.confirm(stage, ctx.getString(R.string.ed_sv_conflict_overwrite_confirm),
                        ctx.getString(if (backup) R.string.ed_sv_conflict_overwrite_confirm_backup else R.string.ed_sv_conflict_overwrite_confirm_nobackup),
                        ctx.getString(R.string.ed_sv_conflict_overwrite), destructive = true) {
                        sh.dismiss(); rv.run(force = true, backup = backup)
                    }
                }, lp(MATCH, WRAP))
        }
        if (plan.saveAgain) {
            divider()
            card.addView(Controls.row(ctx, ctx.getString(R.string.ed_sv_conflict_save_again), ctx.getString(R.string.ed_sv_conflict_save_again_sub),
                R.drawable.ic_cl_upload, R.color.cl_err).onClick {
                    CDialog.confirm(stage, ctx.getString(R.string.ed_sv_conflict_save_again_confirm), ctx.getString(R.string.ed_sv_conflict_save_again_confirm_body),
                        ctx.getString(R.string.ed_sv_conflict_save_again)) {
                        sh.dismiss(); rv.run(force = true, backup = rv.backupWanted())
                    }
                }, lp(MATCH, WRAP))
        }
        if (plan.saveOwner) {
            // the text on the server is what was opened: a normal save (no force) re-checks against the server as it is now
            divider()
            card.addView(Controls.row(ctx, ctx.getString(R.string.ed_sv_conflict_save_owner), ctx.getString(R.string.ed_sv_conflict_save_owner_sub),
                R.drawable.ic_cl_upload).onClick { sh.dismiss(); rv.run(force = false, backup = rv.backupWanted()) }, lp(MATCH, WRAP))
        }
        if (plan.reload) {
            divider()
            card.addView(Controls.row(ctx, ctx.getString(R.string.ed_sv_conflict_reload), ctx.getString(R.string.ed_sv_conflict_reload_sub), R.drawable.ic_cl_download)
                .onClick {
                    CDialog.confirm(stage, ctx.getString(R.string.ed_sv_conflict_reload_confirm), ctx.getString(R.string.ed_sv_conflict_reload_confirm_body),
                        ctx.getString(R.string.ed_sv_conflict_reload_yes), destructive = true) { sh.dismiss(); rv.reloadFromServer() }
                }, lp(MATCH, WRAP))
        }
        if (card.childCount > 0) sh.body.addView(card, Controls.cardLp(ctx, 0, 6))
        val row = Ui.hbox(ctx).apply { gravity = android.view.Gravity.CENTER_VERTICAL }
        if (plan.writes || plan.reload) {
            SaveUi.pair(ctx, row, null, Controls.ghost(ctx, ctx.getString(R.string.ed_sv_back_to_review)) { sh.dismiss() })
        } else {
            // nothing can be written here: back to Review, or straight to the editor (text kept either way)
            SaveUi.pair(ctx, row, Controls.ghost(ctx, ctx.getString(R.string.ed_sv_back_to_review)) { sh.dismiss() },
                Controls.primary(ctx, ctx.getString(R.string.ed_sv_keep_editing)) { sh.dismiss(); rv.backToEditor() })
        }
        sh.footer.addView(row, lp(MATCH, WRAP).m(ctx, 16, 6, 16, 4))
        sh.show()
    }

    /** Decodes off the main thread (the server copy can be up to 16 MiB), then opens the two-tab diff (S8). */
    private fun viewChanges(rv: Review, theirs: ByteArray) {
        val mine = (rv.opened.decoded as? Decoded.Text)?.text ?: ""
        rv.s.io({ if (theirs.size > TextCodec.EDIT_LIMIT) null else (TextCodec.decode(theirs) as? Decoded.Text)?.text }) { r ->
            val t = r.getOrNull()
            if (t == null) { rv.stage.snack(rv.ctx.getString(R.string.ed_sv_conflict_cant_show)); return@io }
            SaveFlow.conflictView(rv.s, mine, t, rv.newText)
        }
    }
}

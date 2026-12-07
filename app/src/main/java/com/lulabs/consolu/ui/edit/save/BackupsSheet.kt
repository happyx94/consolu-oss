package com.lulabs.consolu.ui.edit.save

import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.StyleSpan
import android.view.Gravity
import android.view.View
import com.lulabs.consolu.R
import com.lulabs.consolu.core.edit.BackupInfo
import com.lulabs.consolu.core.edit.Decoded
import com.lulabs.consolu.core.edit.TextCodec
import com.lulabs.consolu.ui.common.Fmt
import com.lulabs.consolu.ui.edit.EditSession
import com.lulabs.consolu.ui.kit.CDialog
import com.lulabs.consolu.ui.kit.Controls
import com.lulabs.consolu.ui.kit.EmptyState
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
import java.text.DateFormat

/**
 * Consolu 0.3 "Edit" (lane editor-save; D-7): the backups of the open file, newest first (time relative + absolute,
 * size) → Restore with a confirm → SaveEngine.restore → session.onBaseline. The empty state says where backups live:
 * ~/.consolu/backups/ (root saves: /root/.consolu/backups/), outside the config folder so nginx & co never load them;
 * the newest 10 are kept. Reads off main via [EditSession.io].
 *
 * Lane saveux03 (ux-0.3 S10/S6): each row has View (the eye button, or a tap on the row) → a read-only diff "Backup →
 * current version" with Restore in its footer; a backup whose bytes match the current version is marked "Same as now"
 * (only same-size backups are read, within a 2 MiB budget). Backups are read through [BackupRead] — the restore gates,
 * plus never reading the login user's home on the root channel. A failed restore keeps the sheet open with an error
 * card at the top that says what is known ("The file on the server wasn't changed." / lost connection → check again).
 */
object BackupsSheet {
    fun show(session: EditSession, onRestored: () -> Unit) {
        val ctx = session.act
        val stage = session.stage
        val sh = Sheet(stage)
        val opened = session.opened
        // 1.0 fix46b (F43b-1): the file name in the sub-line is never broken inside a token (「…-confi / g-name…」 at Largest
        // zh): whole when it breaks after . - _ : @ / \ or a space, else middle-ellipsized (NameFit; the full sub-line is the
        // TalkBack text). The name is server text, shown through Names.visible (display only; the raw path still drives I/O).
        val name = com.lulabs.consolu.ui.files.model.Names.visible(SaveRules.basename(opened.path))
        sh.header(ctx.getString(R.string.ed_sv_backups_title), ctx.getString(R.string.ed_sv_backups_sub, name),
            Controls.tile(ctx, R.drawable.ic_cl_history, R.color.cl_accent_text, R.color.cl_accent_soft, 52, 18f, 26), subName = name)
        val box = Ui.vbox(ctx)
        sh.body.addView(box, lp(MATCH, WRAP))
        val close = Controls.ghost(ctx, ctx.getString(R.string.ed_sv_close)) { sh.dismiss() }
        sh.footer.addView(close, lp(MATCH, WRAP).m(ctx, 16, 6, 16, 4))

        fun loading() {
            box.removeAllViews()
            box.addView(spinner(ctx, 26), lp(dp(ctx, 26), dp(ctx, 26)).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = dp(ctx, 16); bottomMargin = dp(ctx, 24) })
        }

        fun empty() {
            box.removeAllViews()
            val where = ctx.getString(if (opened.viaRoot) R.string.ed_sv_backup_dir_root else R.string.ed_sv_backup_dir_user)
            box.addView(EmptyState(ctx).set(R.drawable.ic_cl_history, ctx.getString(R.string.ed_sv_backups_empty),
                ctx.getString(R.string.ed_sv_backups_empty_body, where)), lp(MATCH, WRAP))
        }

        fun failed(load: () -> Unit) {
            box.removeAllViews()
            val es = EmptyState(ctx).set(R.drawable.ic_cl_alert, ctx.getString(R.string.ed_sv_backups_failed), ctx.getString(R.string.ed_sv_backups_failed_body),
                R.color.cl_err, R.color.cl_err_soft)
            es.action(Controls.ghost(ctx, ctx.getString(R.string.cl_retry)) { load() })
            box.addView(es, lp(MATCH, WRAP))
        }

        var errCard: View? = null
        fun restoreFailed(t: Throwable) {
            errCard?.let { box.removeView(it) }
            val lost = RestoreRules.lost(t)
            val c = SaveUi.note(ctx, if (lost) R.drawable.ic_cl_wifioff else R.drawable.ic_cl_alert, R.color.cl_err, R.color.cl_err_soft,
                ctx.getString(if (lost) R.string.ed_sv_restore_lost_title else R.string.ed_sv_backups_restore_failed),
                ctx.getString(if (lost) R.string.ed_sv_restore_lost_body else R.string.ed_sv_backups_restore_failed_body))
            c.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            box.addView(c, 0, Controls.cardLp(ctx, 0, 8))
            errCard = c
            Haptics.reject(c)
        }

        fun restore(b: BackupInfo, after: () -> Unit = {}) {
            CDialog.confirm(stage, ctx.getString(R.string.ed_sv_backups_restore_title),
                ctx.getString(R.string.ed_sv_backups_restore_body, absolute(ctx, b.savedAtMillis)), ctx.getString(R.string.ed_sv_restore)) {
                val cur = session.opened
                session.io({ session.engine.restore(cur, b.path) }) { r ->
                    r.onSuccess { o ->
                        session.onBaseline(o)
                        after()
                        sh.dismiss()
                        stage.snack(ctx.getString(R.string.ed_sv_backups_restored, relative(ctx, b.savedAtMillis, inSentence = true)))
                        onRestored()
                    }.onFailure { t -> after(); restoreFailed(t) }
                }
            }
        }

        /** Backup → current version (read-only), with Restore in the footer. Read by SaveEngine.readBackup (restore's gates). */
        fun view(b: BackupInfo) {
            val cur = session.opened
            val now = (cur.decoded as? Decoded.Text)?.text
            if (now == null) { stage.snack(ctx.getString(R.string.ed_sv_backup_cant_show)); return }
            session.io({
                val bytes = try { session.engine.readBackup(cur, b.path, TextCodec.EDIT_LIMIT) } catch (t: Throwable) {
                    if (BackupRead.unreadable(t)) null else throw t
                }
                bytes?.let { (TextCodec.decode(it) as? Decoded.Text)?.text }
            }) { r ->
                val old = r.getOrNull()
                if (old == null) { stage.snack(ctx.getString(R.string.ed_sv_backup_cant_show)); return@io }
                SaveFlow.viewOnly(session, ctx.getString(R.string.ed_sv_backup_diff_title), old, now,
                    subPrefix = relative(ctx, b.savedAtMillis),
                    action = ctx.getString(R.string.ed_sv_restore) to { page: SaveUi.Page -> restore(b) { page.close() } },
                    sameText = ctx.getString(R.string.ed_sv_backups_same))
            }
        }

        fun list(l: Listed) {
            box.removeAllViews()
            errCard = null
            val items = l.items
            if (items.isEmpty()) { empty(); return }
            val card = Controls.card(ctx)
            // View needs the current version as text (the diff's right side); then every listed backup can be tried
            val canView = session.opened.decoded is Decoded.Text
            items.forEachIndexed { i, b ->
                if (i > 0) card.addView(Ui.divider(ctx, 54), lp(MATCH, dp(ctx, 1)))
                val base = absolute(ctx, b.savedAtMillis) + ctx.getString(R.string.cl_sep) + Fmt.size(ctx, b.size)
                // fix20-host (UX S10b): where the backup came from, first in the line; untagged (older) backups: none
                val origin = originLabel(ctx, b.origin)
                val meta = if (origin == null) base else origin + ctx.getString(R.string.cl_sep) + base
                val same = b.path in l.same
                val sub: CharSequence = if (!same) meta else SpannableStringBuilder().apply {
                    append(ctx.getString(R.string.ed_sv_backups_same))
                    setSpan(StyleSpan(android.graphics.Typeface.BOLD), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    append(ctx.getString(R.string.cl_sep)).append(meta)
                }
                val row = Controls.row(ctx, relative(ctx, b.savedAtMillis), sub, R.drawable.ic_cl_history)
                val trail = Ui.hbox(ctx).apply { gravity = Gravity.CENTER_VERTICAL }
                if (canView) {
                    val eye = Controls.iconButton(ctx, R.drawable.ic_cl_eye,
                        ctx.getString(R.string.ed_sv_backups_view_a11y, absolute(ctx, b.savedAtMillis)), R.color.cl_muted) { view(b) }
                    trail.addView(eye)
                }
                val btn = Ui.text(ctx, ctx.getString(R.string.ed_sv_restore), Type.BUTTON_SM, R.color.cl_accent_text).apply {
                    gravity = Gravity.CENTER; minHeight = dp(ctx, 48); Ui.pad(this, 12, 0, 12, 0)
                }
                Ui.clickable(btn, 24f) { restore(b) }
                btn.contentDescription = ctx.getString(R.string.ed_sv_backups_restore_a11y, absolute(ctx, b.savedAtMillis))
                trail.addView(btn)
                // ux-vc39 UX39-3 (1.0 fix40, P-1): at 1.5× text and above on a phone-width screen (Fields.addPair's rule)
                // the eye + Restore trail gets its own line under the texts, start-aligned with the title's column, so the
                // relative time ("13 minutes ago") has the whole row width instead of ~80 dp at 2.0× / 360 dp
                val stackTrail = Ui.hugeText(ctx) && Ui.widthDp(ctx) in 1 until 600
                if (stackTrail) row.texts.addView(trail, lp(WRAP, WRAP).m(ctx, 0, 4, 0, 0)) else row.trail(trail)
                // the row opens View when the backup can be shown (Restore stays one tap away on the button); else Restore
                // (set after the trail is placed, so Row.onClick's quietPassive also covers a trail inside row.texts)
                if (canView) row.onClick { view(b) } else row.onClick { restore(b) }
                // ux-1.0a UX10-1 (MUST) + P-1 (ed10): Controls.Row sets no ellipsize, so a cut line showed no "…" — both
                // lines ellipsize END and get more lines at Large / Largest; TalkBack still reads the full text
                val large = Ui.largeText(ctx)
                row.title.maxLines = if (large) 2 else 1
                row.title.ellipsize = android.text.TextUtils.TruncateAt.END
                row.sub.maxLines = if (large) 6 else 3
                row.sub.ellipsize = android.text.TextUtils.TruncateAt.END
                card.addView(row, lp(MATCH, WRAP))
            }
            box.addView(card, Controls.cardLp(ctx, 0, 8))
            val where = ctx.getString(if (opened.viaRoot) R.string.ed_sv_backup_dir_root else R.string.ed_sv_backup_dir_user)
            box.addView(Ui.text(ctx, ctx.getString(R.string.ed_sv_backups_where, where), Type.CAPTION, R.color.cl_muted).apply { setLineSpacing(0f, 1.2f) },
                lp(MATCH, WRAP).m(ctx, 22, 2, 22, 8))
        }

        fun load() {
            loading()
            val cur = session.opened
            session.io({
                val items = session.engine.backups(cur)
                // saveux03 S10: which backups match the current version ("Same as now"), read by SaveEngine.readBackup
                // (restore's gates). An extra only: a backup that can't be read just isn't marked; only a dropped
                // connection fails the load.
                val same = HashSet<String>()
                for (p in BackupRead.sameCandidates(items.map { it.path to it.size }, cur.bytes.size)) {
                    val bytes = try { session.engine.readBackup(cur, p, TextCodec.EDIT_LIMIT) } catch (t: Throwable) {
                        if (BackupRead.unreadable(t)) null else throw t
                    }
                    if (bytes != null && bytes.contentEquals(cur.bytes)) same += p
                }
                Listed(items, same)
            }) { r -> r.onSuccess { list(it) }.onFailure { failed { load() } } }
        }
        load()
        sh.show()
    }

    private class Listed(val items: List<BackupInfo>, val same: Set<String>)

    /** fix20-host (UX S10b): the row's origin words; null for an untagged (pre-0.4) backup. */
    private fun originLabel(ctx: android.content.Context, o: com.lulabs.consolu.core.edit.BackupOrigin?): String? = when (o) {
        null -> null
        com.lulabs.consolu.core.edit.BackupOrigin.SAVE -> ctx.getString(R.string.ed_sv_bk_origin_save)
        com.lulabs.consolu.core.edit.BackupOrigin.RESTORE -> ctx.getString(R.string.ed_sv_bk_origin_restore)
        com.lulabs.consolu.core.edit.BackupOrigin.OVERWRITE -> ctx.getString(R.string.ed_sv_bk_origin_overwrite)
    }

    /** RC14-E03 (lane nav03): under a minute old, or "in the future" after the clock moved back, reads "Just now" /
     *  「剛剛」 (RecentRules, same rule as the Recent sheet) instead of DateUtils' "0 minutes ago". [inSentence] lower-cases
     *  that one phrase for the restored snack ("…from just now"); zh has no case, so it is unchanged. */
    private fun relative(ctx: android.content.Context, ms: Long, inSentence: Boolean = false): String {
        val now = System.currentTimeMillis()
        if (com.lulabs.consolu.ui.edit.recent.RecentRules.isJustNow(ms, now)) {
            val s = ctx.getString(R.string.nav_just_now)
            return if (inSentence) s.replaceFirstChar { it.lowercaseChar() } else s
        }
        // 1.2.13 fix69 (C46-B): the app's own EN / zh-TW words (Fmt.relative), not DateUtils (system resources).
        return Fmt.relative(ctx, ms, now)
    }

    private fun absolute(ctx: android.content.Context, ms: Long): String {
        // 1.2.13 fix69 (C46-B): in the text language (Fmt.textLocale), not locales[0].
        return Fmt.dateTime(ctx, ms, DateFormat.MEDIUM, DateFormat.MEDIUM)
    }
}

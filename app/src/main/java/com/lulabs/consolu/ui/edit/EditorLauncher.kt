package com.lulabs.consolu.ui.edit

import android.content.Context
import android.content.Intent
import com.lulabs.consolu.R
import com.lulabs.consolu.core.sftp.EntryType
import com.lulabs.consolu.core.sftp.RemoteEntry
import com.lulabs.consolu.ui.files.FilesActivity
import com.lulabs.consolu.ui.files.FilesHub
import com.lulabs.consolu.ui.files.model.FileKinds

/**
 * Opens the editor (lane editor-host, EDITOR_CONTRACT §7). [line] = 1-based line to put the caret on (e.g. from a check
 * that named a line). ed10 (1.0, ux05-N13): with a [line], [col] = 1-based column in UTF-16 units and [len] = how many
 * chars to select from there (Find: col = matchStart + 1, len = matchEnd - matchStart); null / ≤ 0 = the line's start,
 * caret only. The editor clamps both to that line and shows the selection in read-only too.
 * EditorActivity is not exported: only this explicit intent reaches it.
 */
object EditorLauncher {
    const val EXTRA_SESSION = "sessionId"
    const val EXTRA_HOST = "hostId"
    const val EXTRA_PATH = "path"
    const val EXTRA_ROOT = "asRoot"
    const val EXTRA_LINE = "line"
    const val EXTRA_COL = "col"
    const val EXTRA_LEN = "len"
    /** 1.2.45 C80-B (phone report 1.2.44 F2): set by the Editor tab's kept tab set — a restore, not the user's open (no Recent stamp). */
    const val EXTRA_RESTORE = "tabSetRestore"

    fun open(ctx: Context, sessionId: String, hostId: String, path: String, asRoot: Boolean, line: Int? = null,
             col: Int? = null, len: Int? = null, restore: Boolean = false) {
        val i = Intent(ctx, EditorActivity::class.java)
            .putExtra(EXTRA_SESSION, sessionId)
            .putExtra(EXTRA_HOST, hostId)
            .putExtra(EXTRA_PATH, path)
            .putExtra(EXTRA_ROOT, asRoot)
        if (restore) i.putExtra(EXTRA_RESTORE, true)
        if (line != null && line > 0) {
            i.putExtra(EXTRA_LINE, line)
            if (col != null && col > 1) i.putExtra(EXTRA_COL, col)
            if (len != null && len > 0) i.putExtra(EXTRA_LEN, len)
        }
        if (ctx !is android.app.Activity) i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        // nav03 (E05) + tabs05 (W-10): one editor per task, its files in tabs — from another screen the task's editor
        // comes to the front and opens this file in a tab (WorkspaceNav.openEditor); inside the editor the new intent
        // reaches its onNewIntent the same way (SINGLE_TOP), so `line` (Find's matches) works for both.
        if (ctx is android.app.Activity && ctx !is EditorActivity) {
            com.lulabs.consolu.ui.workspace.WorkspaceNav.openEditor(ctx, hostId, path, asRoot, file = i) { ctx.startActivity(i) }
            return
        }
        if (ctx is EditorActivity) i.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
        ctx.startActivity(i)
    }

    /**
     * Files entry (file sheet Edit tile, viewer Edit button): why [e] can't open in the editor, or null when it can.
     * Same gate as the 0.2 viewer (regular file or link to one, ≤ 1 MiB, not an archive / image / binary by name); the
     * editor still sniffs the bytes itself (BINARY / NOT_UTF8 refusals).
     */
    fun cantEditReason(ctx: Context, e: RemoteEntry): String? {
        if (e.type == EntryType.SYMLINK && e.linkTargetType == null) return ctx.getString(R.string.ed_cant_edit_link)
        if (FileKinds.canView(e)) return null
        val fileLike = e.type == EntryType.FILE || (e.type == EntryType.SYMLINK && e.linkTargetType == EntryType.FILE)
        return ctx.getString(if (fileLike && e.size > FileKinds.VIEW_LIMIT) R.string.ed_cant_edit_big else R.string.ed_cant_edit_kind)
    }

    /** Opens [e] from the Files screen (its session, its root mode); a refusal or a gone session says why instead. */
    fun openFromFiles(a: FilesActivity, e: RemoteEntry) {
        cantEditReason(a, e)?.let { a.stage.snack(it); return }
        val hostId = FilesHub.session(a, a.sessionId)?.host?.id
        if (hostId == null) { a.stage.snack(a.getString(R.string.ed_tab_reconnect)); return } // fix20-host (RC19-E01)
        open(a, a.sessionId, hostId, e.path, a.asRoot)
    }
}

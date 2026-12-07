package com.lulabs.consolu.ui.files

import android.app.Activity
import android.content.Context
import android.content.Intent

/*
 * Consolu 0.2 entry contract (coordinator C02, Nov 11, 2026). Owner from now on: lane files-ui (it replaces this body).
 * Callers: lane term-polish (workspace Files button, terminal "Show in Files"). Keep the signature; ask the coordinator
 * to change it.
 */
object FilesEntry {
    /**
     * Opens the Files screen for live session [sessionId] at [path] (absolute remote path; null = this host's last
     * folder, else the login home). Safe to call from the main thread; never blocks.
     *
     * files-ui: just starts [FilesActivity] (SINGLE_TOP: an open Files screen for the same session jumps to [path];
     * another session switches it). A file path opens its folder with the file highlighted. The SFTP channel opens
     * inside the screen (FilesHub), so this returns at once.
     *
     * fix10 RC9-E04: [path] may also be the prompt's "~" or "~/sub/dir" form; the screen expands it with the SFTP home
     * once the channel is open (FsPath.expandTilde). Anything else that isn't absolute is dropped, as before.
     *
     * fix10b RC9-E22: CLEAR_TOP|SINGLE_TOP — a Files screen already in the task (e.g. below the workspace after "Open
     * terminal here") is brought back with onNewIntent instead of stacking a second one; the workspace above it closes.
     * Its sessions keep running (TermSessions / FilesHub hold them, not the screens).
     */
    fun open(ctx: Context, sessionId: String, path: String?) {
        val i = FilesActivity.intent(ctx, sessionId, path?.takeIf { it.startsWith("/") || it == "~" || it.startsWith("~/") })
        // 0.3 nav03 (E05): REORDER_TO_FRONT instead of CLEAR_TOP — an existing Files screen comes to the front WITHOUT
        // closing the screens above it (the terminal keeps its place, an open editor its buffer); Back from Files goes to
        // Hosts (WorkspaceNav.leaveToHome). REORDER_TO_FRONT is ignored with CLEAR_TOP, so CLEAR_TOP must not be added.
        i.removeFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
        i.addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        if (ctx !is Activity) i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ctx.startActivity(i)
    }
}

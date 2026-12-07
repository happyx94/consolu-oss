package com.lulabs.consolu.ui.workspace

import android.app.Activity
import android.content.Context
import android.content.Intent

/*
 * Consolu 0.2 entry contract (coordinator C02, Nov 11, 2026). Owner: lane term-polish.
 * Caller: lane files-ui ("Open terminal here" on a folder). Keep the signature; ask the coordinator to change it.
 */
object WorkspaceEntry {
    /**
     * Brings the workspace for [sessionId] to the front and moves its terminal into [path]: when the shell is at a
     * prompt, types `cd -- '<path>'` + Enter (quoted safely); otherwise shows a short hint and copies the command.
     * Safe to call from the main thread.
     *
     * term-polish: the workspace (singleTop) gets [sessionId] + [path] in its intent and decides on arrival, once that
     * session's terminal is on screen ([WorkspaceActivity.EXTRA_CD]). term/CdCommand quotes the path and refuses one
     * with control characters (a newline would run what follows it). From a non-activity context the intent also gets
     * FLAG_ACTIVITY_NEW_TASK.
     *
     * fix10b RC9-E22: never a second workspace stacked on top — the existing one comes back through onNewIntent (it
     * selects [sessionId] and takes EXTRA_CD).
     *
     * 0.3 conn03 (RC12-E05): REORDER_TO_FRONT instead of CLEAR_TOP: the existing workspace moves to the front WITHOUT
     * finishing the screens above it, so Back from the terminal returns to the folder the user came from (Files), not
     * past it. With no workspace in the task a new one starts on top, as before. (REORDER_TO_FRONT is ignored when
     * CLEAR_TOP is set, so CLEAR_TOP must not be added here.)
     */
    fun openTerminalAt(ctx: Context, sessionId: String, path: String) {
        val i = WorkspaceActivity.intent(ctx, sessionId).putExtra(WorkspaceActivity.EXTRA_CD, path)
        i.removeFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
        i.addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        if (ctx !is Activity) i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ctx.startActivity(i)
    }

    /**
     * C10 0.5 seam (WORKSPACE_CONTRACT W-5 "Type in terminal"; callers: Glance's unit/container sheets, Git's dubious-ownership
     * message). Brings the workspace for [sessionId] to the front (same flags as [openTerminalAt]) and TYPES [command] into its
     * terminal with NO Enter, once that session is connected, on screen and at an empty shell prompt; otherwise a snack says
     * nothing was typed (no clipboard fallback). [command] must come from a core/ws builder (already quoted) and must pass
     * [typeable]: one line, no control, bidi or zero-width characters, ≤ [MAX_TYPE] chars; anything else is refused on arrival.
     * Safe to call from the main thread.
     */
    fun typeInTerminal(ctx: Context, sessionId: String, command: String) {
        val i = WorkspaceActivity.intent(ctx, sessionId).putExtra(WorkspaceActivity.EXTRA_TYPE, command)
        i.removeFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
        i.addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        if (ctx !is Activity) i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ctx.startActivity(i)
    }

    const val MAX_TYPE = 1024

    /** True when [command] is one plain line that can be typed without running or hiding anything (pure; JVM-testable). */
    fun typeable(command: String): Boolean {
        if (command.isBlank() || command.length > MAX_TYPE) return false
        for (ch in command) {
            val c = ch.code
            if (c < 0x20 || c == 0x7f || c in 0x80..0x9f) return false          // C0 (incl. tab, CR, LF), DEL, C1
            if (c in 0x200b..0x200f || c in 0x202a..0x202e || c in 0x2066..0x2069 || c == 0xfeff || c == 0x061c) return false
        }
        return true
    }
}
